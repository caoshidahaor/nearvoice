import Foundation
import MultipeerConnectivity

/// iOS ↔ iOS 无路由器直连：MultipeerConnectivity（Wi-Fi Aware/AWDL + 蓝牙）。
/// 只能连苹果设备；和安卓互通请用局域网模式。
/// 消息格式：首字节 0x01 + 640 字节音频包；0x02 + "名字|是否说话"。
final class MultipeerLink: NSObject {
    static let serviceType = "nearvoice"     // ≤15 字符，小写

    private var session: MCSession?
    private var advertiser: MCNearbyServiceAdvertiser?
    private var browser: MCNearbyServiceBrowser?
    private var peerID: MCPeerID?
    private var myName = "设备"
    private(set) var peerNames: [String] = []

    var onPeersChanged: (([String]) -> Void)?
    var onAudio: ((Data) -> Void)?
    var onPresence: ((String, Bool) -> Void)?
    var onStatus: ((String) -> Void)?

    func start(myName: String) {
        stop()
        self.myName = myName
        var display = myName
        if display.count > 30 { display = String(display.prefix(30)) }
        let pid = MCPeerID(displayName: display)
        peerID = pid

        let s = MCSession(peer: pid, securityIdentity: nil, encryptionPreference: .none)
        s.delegate = self
        session = s

        let adv = MCNearbyServiceAdvertiser(peer: pid, discoveryInfo: ["n": myName], serviceType: Self.serviceType)
        adv.delegate = self
        adv.startAdvertisingPeer()
        advertiser = adv

        let br = MCNearbyServiceBrowser(peer: pid, serviceType: Self.serviceType)
        br.delegate = self
        br.startBrowsingForPeers()
        browser = br

        onStatus?("直连：正在寻找附近设备…")
    }

    func stop() {
        advertiser?.stopAdvertisingPeer()
        advertiser = nil
        browser?.stopBrowsingForPeers()
        browser = nil
        session?.disconnect()
        session = nil
        peerID = nil
        peerNames = []
    }

    private var connectedPeers: [MCPeerID] { session?.connectedPeers ?? [] }

    func sendAudio(_ packet: Data) {
        guard let s = session, !s.connectedPeers.isEmpty else { return }
        var payload = Data([0x01])
        payload.append(packet)
        try? s.send(payload, toPeers: s.connectedPeers, with: .unreliable)
    }

    func sendPresence(name: String, tx: Bool) {
        guard let s = session, !s.connectedPeers.isEmpty else { return }
        var payload = Data([0x02])
        payload.append(Data("\(name)|\(tx ? 1 : 0)".utf8))
        try? s.send(payload, toPeers: s.connectedPeers, with: .reliable)
    }

    private func notifyPeers() {
        let names = connectedPeers.map { $0.displayName }
        peerNames = names
        DispatchQueue.main.async { self.onPeersChanged?(names) }
    }
}

extension MultipeerLink: MCSessionDelegate {
    func session(_ session: MCSession, peer peerID: MCPeerID, didChange state: MCSessionState) {
        notifyPeers()
        if state == .connected {
            DispatchQueue.main.async { self.onStatus?("直连：已连接 \(peerID.displayName)") }
        }
    }

    func session(_ session: MCSession, didReceive data: Data, fromPeer peerID: MCPeerID) {
        guard let first = data.first else { return }
        let body = data.dropFirst()
        if first == 0x01 {
            let d = Data(body)
            DispatchQueue.main.async { self.onAudio?(d) }
        } else if first == 0x02 {
            guard let text = String(data: Data(body), encoding: .utf8) else { return }
            let parts = text.split(separator: "|", omittingEmptySubsequences: false)
            guard parts.count >= 2 else { return }
            let name = String(parts[0])
            let tx = parts[1] == "1"
            DispatchQueue.main.async { self.onPresence?(name, tx) }
        }
    }

    func session(_ session: MCSession, didReceive stream: InputStream, withName streamName: String, fromPeer peerID: MCPeerID) {}
    func session(_ session: MCSession, didStartReceivingResourceWithName resourceName: String, fromPeer peerID: MCPeerID, with progress: Progress) {}
    func session(_ session: MCSession, didFinishReceivingResourceWithName resourceName: String, fromPeer peerID: MCPeerID, at localURL: URL?, withError error: Error?) {}
}

extension MultipeerLink: MCNearbyServiceAdvertiserDelegate {
    func advertiser(_ advertiser: MCNearbyServiceAdvertiser,
                    didReceiveInvitationFromPeer peerID: MCPeerID,
                    withContext context: Data?,
                    invitationHandler: @escaping (Bool, MCSession?) -> Void) {
        invitationHandler(true, session)
    }
}

extension MultipeerLink: MCNearbyServiceBrowserDelegate {
    func browser(_ browser: MCNearbyServiceBrowser, foundPeer peerID: MCPeerID, withDiscoveryInfo info: [String: String]?) {
        guard let s = session else { return }
        guard !s.connectedPeers.contains(peerID) else { return }
        browser.invitePeer(peerID, to: s, withContext: nil, timeout: 10)
    }

    func browser(_ browser: MCNearbyServiceBrowser, lostPeer peerID: MCPeerID) {
        notifyPeers()
    }
}
