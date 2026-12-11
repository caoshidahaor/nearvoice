import AVFoundation
import Foundation

/// 音频引擎：采集麦克风 → 转成 16kHz 单声道 PCM16 → 切成 640 字节（20ms）包；
/// 反过来把收到的包塞给播放节点。
/// 和安卓端 VoiceEngine 的线格式完全一致。
final class AudioEngine {
    static let sampleRate: Double = 16000
    static let packetBytes = 640          // 20ms，PCM16 单声道
    static let packetFrames = 320

    private let engine = AVAudioEngine()
    private let player = AVAudioPlayerNode()
    private let pcm: AVAudioFormat
    private var converter: AVAudioConverter?
    private var pending = Data()

    private(set) var isRunning = false
    private(set) var micOn = false
    private var prebuffer: [Data] = []
    private let lock = NSLock()

    /// 采到一个 640 字节包就回调（交给网络层发出去）
    var onFrame: ((Data) -> Void)?

    init() {
        pcm = AVAudioFormat(commonFormat: .pcmFormatInt16,
                            sampleRate: AudioEngine.sampleRate,
                            channels: 1,
                            interleaved: true)!
    }

    // MARK: - 权限

    func requestPermission(_ done: @escaping (Bool) -> Void) {
        if #available(iOS 17.0, *) {
            AVAudioApplication.requestRecordPermission { ok in
                DispatchQueue.main.async { done(ok) }
            }
        } else {
            AVAudioSession.sharedInstance().requestRecordPermission { ok in
                DispatchQueue.main.async { done(ok) }
            }
        }
    }

    // MARK: - 启动

    func start() {
        guard !isRunning else { return }
        let session = AVAudioSession.sharedInstance()
        do {
            // 扬声器外放：不选蓝牙，避免安卓那边踩过的「蓝牙回授」坑
            try session.setCategory(.playAndRecord,
                                    mode: .default,
                                    options: [.defaultToSpeaker, .allowBluetoothA2DP])
            try session.setActive(true)
            try session.setPreferredSampleRate(AudioEngine.sampleRate)
        } catch {
            NSLog("NV audio session: \(error)")
        }

        engine.attach(player)
        engine.connect(player, to: engine.mainMixerNode, format: pcm)

        let input = engine.inputNode
        let inFmt = input.outputFormat(forBus: 0)
        guard inFmt.channelCount > 0, inFmt.sampleRate > 0 else {
            NSLog("NV audio: no input format")
            return
        }
        converter = AVAudioConverter(from: inFmt, to: pcm)
        converter?.sampleRateConverterQuality = AVAudioQuality.medium.rawValue
        guard converter != nil else {
            NSLog("NV audio: converter init failed")
            return
        }

        input.installTap(onBus: 0, bufferSize: 1024, format: inFmt) { [weak self] buffer, _ in
            self?.handleInput(buffer)
        }

        engine.prepare()
        do {
            try engine.start()
        } catch {
            NSLog("NV audio start: \(error)")
            input.removeTap(onBus: 0)
            return
        }
        player.play()
        isRunning = true
        NotificationCenter.default.addObserver(self,
                                              selector: #selector(onInterruption(_:)),
                                              name: AVAudioSession.interruptionNotification,
                                              object: nil)
    }

    func stop() {
        guard isRunning else { return }
        isRunning = false
        micOn = false
        engine.inputNode.removeTap(onBus: 0)
        player.stop()
        engine.stop()
        lock.lock(); prebuffer.removeAll(); lock.unlock()
        try? AVAudioSession.sharedInstance().setActive(false)
    }

    @objc private func onInterruption(_ note: Notification) {
        guard let info = note.userInfo,
              let raw = info[AVAudioSessionInterruptionTypeKey] as? UInt,
              let type = AVAudioSession.InterruptionType(rawValue: raw) else { return }
        if type == .ended {
            try? AVAudioSession.sharedInstance().setActive(true)
            if !engine.isRunning { try? engine.start() }
            player.play()
        }
    }

    // MARK: - 麦克风开关（半双工）

    func setMicOn(_ on: Bool) {
        guard isRunning else { return }
        micOn = on
        lock.lock()
        prebuffer.removeAll()
        lock.unlock()
        if on {
            player.stop()
            player.play()
        }
    }

    // MARK: - 采集

    private func handleInput(_ buffer: AVAudioPCMBuffer) {
        guard isRunning, micOn, let conv = converter else { return }
        let inRate = buffer.format.sampleRate
        guard inRate > 0 else { return }
        let ratio = AudioEngine.sampleRate / inRate
        let cap = AVAudioFrameCount(Double(buffer.frameLength) * ratio) + 64
        guard let out = AVAudioPCMBuffer(pcmFormat: pcm, frameCapacity: cap) else { return }

        var supplied = false
        var err: NSError?
        let status = conv.convert(to: out, error: &err) { (_, outStatus: UnsafeMutablePointer<AVAudioConverterInputStatus>) -> AVAudioBuffer? in
            if supplied {
                outStatus.pointee = .noDataNow
                return nil
            }
            supplied = true
            outStatus.pointee = .haveData
            return buffer
        }
        guard status == .haveData, out.frameLength > 0, let ch = out.int16ChannelData else { return }
        pending.append(Data(bytes: ch[0], count: Int(out.frameLength) * 2))

        while pending.count >= AudioEngine.packetBytes {
            let packet = pending.prefix(AudioEngine.packetBytes)
            pending.removeFirst(AudioEngine.packetBytes)
            onFrame?(Data(packet))
        }
    }

    // MARK: - 播放

    /// 收到一包就丢进来。攒够 2 帧（40ms）再开始播，抵消网络抖动。
    func play(_ data: Data) {
        guard isRunning, !micOn, data.count >= 2 else { return }
        lock.lock()
        prebuffer.append(data)
        let ready = prebuffer.count >= 2
        var out: [Data] = []
        if ready {
            out = prebuffer
            prebuffer.removeAll()
        }
        lock.unlock()
        for d in out { schedule(d) }
    }

    private func schedule(_ data: Data) {
        let frames = AVAudioFrameCount(data.count / 2)
        guard let buf = AVAudioPCMBuffer(pcmFormat: pcm, frameCapacity: frames),
              let ch = buf.int16ChannelData else { return }
        buf.frameLength = frames
        data.withUnsafeBytes { raw in
            if let base = raw.baseAddress {
                memcpy(ch[0], base, data.count)
            }
        }
        player.scheduleBuffer(buf, completionHandler: nil)
    }
}
