import Foundation

/// 裸 UDP socket：绑定固定端口、非阻塞、按数据报收发。
/// 用 BSD socket 而不是 Network.framework，是为了和安卓端的
/// 「裸 PCM 640 字节 / 20ms + 固定端口」完全对齐。
final class UDPSocket {
    private var fd: Int32 = -1
    private var source: DispatchSourceRead?
    private let queue = DispatchQueue(label: "nv.udp", qos: .userInitiated)
    private var handler: ((Data, String) -> Void)?
    let port: UInt16

    init(port: UInt16) {
        self.port = port
        fd = socket(AF_INET, SOCK_DGRAM, IPPROTO_UDP)
        guard fd >= 0 else { return }

        var yes: Int32 = 1
        setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &yes, socklen_t(MemoryLayout<Int32>.size))
        setsockopt(fd, SOL_SOCKET, SO_BROADCAST, &yes, socklen_t(MemoryLayout<Int32>.size))

        var addr = sockaddr_in()
        addr.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        addr.sin_family = sa_family_t(AF_INET)
        addr.sin_port = port.bigEndian
        addr.sin_addr.s_addr = INADDR_ANY

        let r: Int32 = withUnsafePointer(to: &addr) { p in
            p.withMemoryRebound(to: sockaddr.self, capacity: 1) { sa in
                bind(fd, sa, socklen_t(MemoryLayout<sockaddr_in>.size))
            }
        }
        if r != 0 {
            close(fd)
            fd = -1
            return
        }
        let flags = fcntl(fd, F_GETFL, 0)
        _ = fcntl(fd, F_SETFL, flags | O_NONBLOCK)
    }

    deinit { closeSocket() }

    var isOpen: Bool { fd >= 0 }

    func start(_ handler: @escaping (Data, String) -> Void) {
        guard fd >= 0, source == nil else { return }
        self.handler = handler
        let src = DispatchSource.makeReadSource(fileDescriptor: fd, queue: queue)
        src.setEventHandler { [weak self] in self?.drain() }
        src.resume()
        source = src
    }

    private func drain() {
        guard fd >= 0 else { return }
        var buf = [UInt8](repeating: 0, count: 2048)
        while true {
            var addr = sockaddr_in()
            var len = socklen_t(MemoryLayout<sockaddr_in>.size)
            let n: Int = buf.withUnsafeMutableBytes { raw in
                withUnsafeMutablePointer(to: &addr) { p in
                    p.withMemoryRebound(to: sockaddr.self, capacity: 1) { sa in
                        recvfrom(fd, raw.baseAddress, raw.count, 0, sa, &len)
                    }
                }
            }
            if n <= 0 { break }
            var host = [CChar](repeating: 0, count: Int(INET_ADDRSTRLEN))
            var a = addr.sin_addr
            inet_ntop(AF_INET, &a, &host, socklen_t(INET_ADDRSTRLEN))
            let ip = String(cString: host)
            let data = Data(bytes: buf, count: n)
            let cb = handler
            DispatchQueue.main.async { cb?(data, ip) }
        }
    }

    func send(_ data: Data, to ip: String, port: UInt16) {
        guard fd >= 0, !data.isEmpty else { return }
        var addr = sockaddr_in()
        addr.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        addr.sin_family = sa_family_t(AF_INET)
        addr.sin_port = port.bigEndian
        guard inet_pton(AF_INET, ip, &addr.sin_addr) == 1 else { return }
        data.withUnsafeBytes { raw in
            _ = withUnsafePointer(to: &addr) { p in
                p.withMemoryRebound(to: sockaddr.self, capacity: 1) { sa in
                    sendto(fd, raw.baseAddress, data.count, 0, sa, socklen_t(MemoryLayout<sockaddr_in>.size))
                }
            }
        }
    }

    func closeSocket() {
        source?.cancel()
        source = nil
        if fd >= 0 {
            close(fd)
            fd = -1
        }
    }
}
