import Foundation

/// 局域网发现：用 Bonjour / mDNS 发布 `_nearvoice._udp` 并浏览同网段的其他设备。
/// 只负责「换 IP」——拿到 IP 后，语音和在线状态都走 UDP 单播。
/// 这个方案不需要 Apple 的多播授权（Bonjour 是例外），免费签名也能用。
final class LanLink: NSObject, NetServiceDelegate, NetServiceBrowserDelegate {
    static let serviceType = "_nearvoice._udp."
    static let advertisePort: Int32 = 40112

    private var service: NetService?
    private var browser: NetServiceBrowser?
    private var instanceName = ""
    private var myName = "设备"
    private var peers: [String: (ip: String, last: TimeInterval)] = [:]   // name -> ip
    private var resolving: Set<String> = []
    private var sweepTimer: Timer?
    private var running = false

    /// 在线设备集合变化时回调（主线程）
    var onChange: (() -> Void)?

    var ips: [String] { peers.values.map { $0.ip } }
    var count: Int { peers.count }

    // MARK: - 开始 / 停止

    func start(myName: String) {
        stop()
        running = true
        self.myName = myName
        instanceName = Self.makeInstanceName(myName)
        publish()
        browse()

        let t = Timer(timeInterval: 3.0, repeats: true) { [weak self] _ in self?.sweep() }
        RunLoop.main.add(t, forMode: .common)
        sweepTimer = t
    }

    func stop() {
        running = false
        sweepTimer?.invalidate()
        sweepTimer = nil
        service?.stop()
        service = nil
        browser?.stop()
        browser = nil
        resolving.removeAll()
        peers.removeAll()
    }

    func rename(_ name: String) {
        guard running, name != myName else { return }
        myName = name
        instanceName = Self.makeInstanceName(name)
        service?.stop()
        service = nil
        publish()
    }

    private static func makeInstanceName(_ name: String) -> String {
        var base = name.replacingOccurrences(of: ".", with: "_")
        base = base.replacingOccurrences(of: " ", with: "_")
        if base.count > 20 { base = String(base.prefix(20)) }
        let hex = String(format: "%04X", Int.random(in: 0...0xFFFF))
        return "\(base)-\(hex)"
    }

    private func publish() {
        let s = NetService(domain: "local.", type: Self.serviceType, name: instanceName, port: Self.advertisePort)
        s.delegate = self
        let txt = NetService.data(fromTXTRecord: [
            "n": Data(myName.utf8),
            "v": Data("1".utf8)
        ])
        s.setTXTRecord(txt)
        s.publish()
        service = s
    }

    private func browse() {
        let b = NetServiceBrowser()
        b.delegate = self
        b.searchForServices(ofType: Self.serviceType, inDomain: "local.")
        browser = b
    }

    // MARK: - 学习 / 保活

    /// 从收到的 UDP 包学习一个对端（mDNS 没发现时兜底）
    func learn(ip: String, name: String) {
        guard !ip.hasPrefix("127."), !Self.isLocalIP(ip) else { return }
        if peers[name]?.ip == ip { return }
        if peers[name] == nil {
            peers[name] = (ip, Date().timeIntervalSince1970)
            onChange?()
        }
    }

    func touch(ip: String) {
        for (k, v) in peers where v.ip == ip {
            peers[k] = (v.ip, Date().timeIntervalSince1970)
        }
    }

    private func sweep() {
        let now = Date().timeIntervalSince1970
        var changed = false
        for (k, v) in peers where now - v.last > 15 {
            peers.removeValue(forKey: k)
            changed = true
        }
        if changed { onChange?() }
    }

    // MARK: - NetServiceDelegate

    func netServiceDidPublish(_ sender: NetService) {
        NSLog("NV-LAN published \(sender.name)")
    }

    func netService(_ sender: NetService, didNotPublish errorDict: [String: NSNumber]) {
        NSLog("NV-LAN publish failed \(errorDict)")
    }

    func netServiceDidResolveAddress(_ sender: NetService) {
        resolving.remove(sender.name)
        guard sender.name != instanceName else { return }
        var name = sender.name
        if let txt = sender.txtRecordData() {
            let entry = NetService.dictionary(fromTXTRecord: txt)
            if let nData = entry["n"], let s = String(data: nData, encoding: .utf8), !s.isEmpty {
                name = s
            }
        }
        guard let ip = Self.firstIPv4(sender.addresses) else { return }
        guard !Self.isLocalIP(ip) else { return }
        let known = peers[name]
        if known == nil {
            peers[name] = (ip, Date().timeIntervalSince1970)
            NSLog("NV-LAN peer up \(name) \(ip)")
            onChange?()
        } else if known?.ip != ip {
            peers[name] = (ip, Date().timeIntervalSince1970)
            onChange?()
        } else {
            peers[name] = (ip, Date().timeIntervalSince1970)
        }
    }

    func netService(_ sender: NetService, didNotResolve errorDict: [String: NSNumber]) {
        resolving.remove(sender.name)
    }

    // MARK: - NetServiceBrowserDelegate

    func netServiceBrowser(_ browser: NetServiceBrowser, didFind service: NetService, moreComing: Bool) {
        guard service.name != instanceName else { return }
        guard !resolving.contains(service.name) else { return }
        resolving.insert(service.name)
        service.delegate = self
        service.resolve(withTimeout: 5)
    }

    func netServiceBrowser(_ browser: NetServiceBrowser, didRemove service: NetService, moreComing: Bool) {
        if let hit = peers.first(where: { $0.key == service.name }) {
            peers.removeValue(forKey: hit.key)
            onChange?()
        }
    }

    func netServiceBrowser(_ browser: NetServiceBrowser, didNotSearch errorDict: [String: NSNumber]) {
        NSLog("NV-LAN search failed \(errorDict)")
    }

    // MARK: - 工具

    private static func firstIPv4(_ addresses: [Data]?) -> String? {
        guard let addresses = addresses else { return nil }
        for data in addresses {
            let ip: String? = data.withUnsafeBytes { raw -> String? in
                guard let base = raw.baseAddress else { return nil }
                let family = base.assumingMemoryBound(to: sockaddr.self).pointee.sa_family
                guard family == sa_family_t(AF_INET) else { return nil }
                let sin = base.assumingMemoryBound(to: sockaddr_in.self).pointee
                var addr = sin.sin_addr
                var buf = [CChar](repeating: 0, count: Int(INET_ADDRSTRLEN))
                guard inet_ntop(AF_INET, &addr, &buf, socklen_t(INET_ADDRSTRLEN)) != nil else { return nil }
                return String(cString: buf)
            }
            if let ip = ip, !ip.hasPrefix("127.") { return ip }
        }
        return nil
    }

    static func isLocalIP(_ ip: String) -> Bool {
        var addrs: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&addrs) == 0, let first = addrs else { return false }
        defer { freeifaddrs(addrs) }
        var cur: UnsafeMutablePointer<ifaddrs>? = first
        while let p = cur {
            let ifa = p.pointee
            if let sa = ifa.ifa_addr, sa.pointee.sa_family == UInt8(AF_INET) {
                let sin = UnsafeRawPointer(sa).assumingMemoryBound(to: sockaddr_in.self).pointee
                var a = sin.sin_addr
                var buf = [CChar](repeating: 0, count: Int(INET_ADDRSTRLEN))
                if inet_ntop(AF_INET, &a, &buf, socklen_t(INET_ADDRSTRLEN)) != nil {
                    if String(cString: buf) == ip { return true }
                }
            }
            cur = ifa.ifa_next
        }
        return false
    }
}
