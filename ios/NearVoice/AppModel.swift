import Foundation
import SwiftUI
import Combine
import UIKit

struct NvPeer: Identifiable, Equatable {
    let name: String
    var tx: Bool
    var last: Date
    var id: String { name }
}

enum NvTransport: String, CaseIterable, Identifiable {
    case lan = "局域网"
    case direct = "直连"

    var id: String { rawValue }

    var hint: String {
        switch self {
        case .lan: return "同一 Wi-Fi（可与安卓互通）"
        case .direct: return "无路由器（仅 iOS 之间）"
        }
    }
}

/// 业务中枢：模式切换、在线名单、麦克风、语音收发。
final class AppModel: ObservableObject {
    static let audioPort: UInt16 = 40111
    static let presencePort: UInt16 = 40112

    @Published var myName: String
    @Published var transport: NvTransport
    @Published var peers: [NvPeer] = []
    @Published var status = "启动中…"
    @Published var micOn = false
    @Published var connected = false
    @Published var micAllowed = true
    @Published var hint = ""
    @Published var hintUntil = Date.distantPast

    private let audio = AudioEngine()
    private let lan = LanLink()
    private let mpc = MultipeerLink()
    private var audioSock: UDPSocket?
    private var presenceSock: UDPSocket?
    private var learned: Set<String> = []
    private var presenceTimer: Timer?
    private var tickTimer: Timer?
    private var started = false

    init() {
        let d = UserDefaults.standard
        myName = d.string(forKey: "nv.name") ?? AppModel.defaultName()
        transport = NvTransport(rawValue: d.string(forKey: "nv.transport") ?? "") ?? .lan
    }

    // MARK: - 启动

    func bootstrap() {
        guard !started else { return }
        started = true
        audio.onFrame = { [weak self] packet in self?.sendAudio(packet) }
        audio.requestPermission { [weak self] ok in
            guard let self = self else { return }
            self.micAllowed = ok
            self.audio.start()
            self.openSockets()
            self.wireTransports()
            self.applyTransport()
            self.startTimers()
            if !ok { self.showHint("没有麦克风权限，只能收听") }
        }
    }

    private func openSockets() {
        let a = UDPSocket(port: AppModel.audioPort)
        a.start { [weak self] data, ip in self?.onAudioPacket(data, ip) }
        audioSock = a

        let p = UDPSocket(port: AppModel.presencePort)
        p.start { [weak self] data, ip in self?.onPresencePacket(data, ip) }
        presenceSock = p

        if !a.isOpen { NSLog("NV audio socket bind failed") }
        if !p.isOpen { NSLog("NV presence socket bind failed") }
    }

    private func wireTransports() {
        lan.onChange = { [weak self] in self?.refreshConnected() }
        mpc.onPeersChanged = { [weak self] _ in self?.refreshConnected() }
        mpc.onAudio = { [weak self] data in self?.audio.play(data) }
        mpc.onPresence = { [weak self] name, tx in self?.markPeer(name, tx: tx) }
        mpc.onStatus = { [weak self] s in self?.status = s }
    }

    private func startTimers() {
        let pt = Timer(timeInterval: 1.5, repeats: true) { [weak self] _ in self?.sendPresence() }
        RunLoop.main.add(pt, forMode: .common)
        presenceTimer = pt

        let tt = Timer(timeInterval: 0.5, repeats: true) { [weak self] _ in self?.tick() }
        RunLoop.main.add(tt, forMode: .common)
        tickTimer = tt
    }

    // MARK: - 模式

    func setTransport(_ t: NvTransport) {
        guard t != transport else { return }
        transport = t
        UserDefaults.standard.set(t.rawValue, forKey: "nv.transport")
        applyTransport()
    }

    private func applyTransport() {
        lan.stop()
        mpc.stop()
        learned.removeAll()
        peers.removeAll()
        micOn = false
        audio.setMicOn(false)

        switch transport {
        case .lan:
            lan.start(myName: myName)
            status = "局域网：正在发现同一 Wi-Fi 下的设备…"
        case .direct:
            mpc.start(myName: myName)
            status = "直连：正在寻找附近设备…"
        }
        refreshConnected()
    }

    // MARK: - 发送

    private func lanTargets() -> Set<String> {
        var s = Set(lan.ips)
        s.formUnion(learned)
        return s
    }

    private func sendAudio(_ packet: Data) {
        switch transport {
        case .lan:
            for ip in lanTargets() {
                audioSock?.send(packet, to: ip, port: AppModel.audioPort)
            }
        case .direct:
            mpc.sendAudio(packet)
        }
    }

    private func sendPresence() {
        let safe = AppModel.sanitize(myName)
        switch transport {
        case .lan:
            let payload = Data("NV|\(safe)|\(micOn ? 1 : 0)".utf8)
            for ip in lanTargets() {
                presenceSock?.send(payload, to: ip, port: AppModel.presencePort)
            }
        case .direct:
            mpc.sendPresence(name: safe, tx: micOn)
        }
    }

    // MARK: - 接收

    private func onAudioPacket(_ data: Data, _ ip: String) {
        guard transport == .lan else { return }
        lan.touch(ip: ip)
        audio.play(data)
    }

    private func onPresencePacket(_ data: Data, _ ip: String) {
        guard transport == .lan else { return }
        guard let text = String(data: data, encoding: .utf8), text.hasPrefix("NV|") else { return }
        let parts = text.split(separator: "|", omittingEmptySubsequences: false)
        guard parts.count >= 3 else { return }
        let name = AppModel.sanitize(String(parts[1]))
        guard !name.isEmpty, name != AppModel.sanitize(myName) else { return }
        learned.insert(ip)
        lan.learn(ip: ip, name: name)
        markPeer(name, tx: parts[2] == "1")
    }

    private func markPeer(_ name: String, tx: Bool) {
        if let i = peers.firstIndex(where: { $0.name == name }) {
            peers[i].tx = tx
            peers[i].last = Date()
        } else {
            peers.append(NvPeer(name: name, tx: tx, last: Date()))
            peers.sort { $0.name < $1.name }
        }
        refreshConnected()
    }

    private func tick() {
        let now = Date()
        let before = peers.count
        peers.removeAll { now.timeIntervalSince($0.last) > 6 }
        if peers.count != before { refreshConnected() }
        // 说话人标记：没人再说就自动清掉，防止对端异常退出后一直显示"说话中"
        if let i = peers.firstIndex(where: { $0.tx && now.timeIntervalSince($0.last) > 4 }) {
            peers[i].tx = false
        }
    }

    private func refreshConnected() {
        let now = !peers.isEmpty || !lan.ips.isEmpty || !mpc.peerNames.isEmpty
        if now != connected { connected = now }
        if now {
            if transport == .lan, status.hasPrefix("局域网：") {
                status = "已连接（局域网）"
            }
        } else {
            status = transport == .lan ? "局域网：等待设备…" : "直连：等待设备…"
        }
    }

    // MARK: - 麦克风

    func toggleMic() {
        guard connected else {
            showHint("还没连上对方，稍等")
            return
        }
        guard micAllowed else {
            showHint("麦克风权限被拒绝")
            return
        }
        micOn.toggle()
        audio.setMicOn(micOn)
        sendPresence()
    }

    // MARK: - 名字 / 提示

    func rename(_ raw: String) {
        let name = AppModel.sanitize(raw)
        guard !name.isEmpty else { return }
        myName = name
        UserDefaults.standard.set(name, forKey: "nv.name")
        if transport == .lan {
            lan.rename(name)
        } else {
            applyTransport()
        }
        showHint("名字已改为 \(name)")
    }

    func showHint(_ s: String) {
        hint = s
        hintUntil = Date().addingTimeInterval(2.6)
    }

    var speakingName: String? {
        peers.first(where: { $0.tx && !micOn })?.name
    }

    // MARK: - 工具

    static func sanitize(_ s: String) -> String {
        var t = s.replacingOccurrences(of: "|", with: "/")
        t = t.trimmingCharacters(in: .whitespacesAndNewlines)
        if t.count > 20 { t = String(t.prefix(20)) }
        return t
    }

    static func defaultName() -> String {
        let d = UserDefaults.standard
        var id = d.string(forKey: "nv.deviceId")
        if id == nil {
            let s = UUID().uuidString.replacingOccurrences(of: "-", with: "")
            id = String(s.suffix(4)).uppercased()
            d.set(id, forKey: "nv.deviceId")
        }
        let pad = UIDevice.current.userInterfaceIdiom == .pad
        return "\(pad ? "iPad" : "手机")-\(id ?? "0000")"
    }
}
