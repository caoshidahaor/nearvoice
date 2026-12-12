package com.zrd.nearvoice;

import android.util.Log;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 在线状态广播（UDP 40112）：每台设备周期性广播 "NV|<名字>|<是否在说话>"。
 * 用于显示在线成员、谁正在说话，并避免多台设备名字撞车。
 */
public class Presence {
    static final String TAG = "NV-PRES";
    static final int PORT = 40112;

    public static class Peer {
        public String name;
        public boolean tx;
        public long seen;
    }

    private volatile String myName;
    private final Map<String, Peer> peers = new HashMap<>();
    private volatile boolean running = false;
    private DatagramSocket sock;
    private InetAddress bcast;
    private Thread rx, tx;
    private volatile boolean myTx = false;
    private volatile boolean isGo = false;
    private volatile String goIp = null;
    /** 局域网模式：只发单播，不发广播、不转发 */
    private volatile boolean lan = false;
    private volatile java.util.function.Supplier<java.util.List<String>> lanPeers;
    /** 收到对端包时回调，用于局域网模式刷新存活 / 学习 IP */
    private volatile PeerSeen onPeerSeen;

    public interface PeerSeen {
        void onSeen(InetAddress addr, String name);
    }
    private final java.util.Set<String> peerIps = java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<String, Boolean>());

    Presence(String name) {
        myName = sanitize(name);
    }

    void setNetwork(boolean go, String ip) { isGo = go; goIp = ip; }

    void setLan(boolean on, java.util.function.Supplier<java.util.List<String>> peers) {
        lan = on;
        lanPeers = peers;
    }

    void setPeerSeen(PeerSeen cb) { onPeerSeen = cb; }

    private java.util.List<String> lanTargets() {
        java.util.List<String> out = new java.util.ArrayList<>();
        java.util.function.Supplier<java.util.List<String>> sp = lanPeers;
        if (sp != null) {
            try {
                java.util.List<String> l = sp.get();
                if (l != null) out.addAll(l);
            } catch (Throwable ignored) { }
        }
        for (String ip : peerIps) if (!out.contains(ip)) out.add(ip);
        return out;
    }

    void start() {
        if (running) return;
        if (sock != null && !sock.isClosed()) {
            running = true;
            startThreads();
            Log.i(TAG, "presence reuse socket");
            return;
        }
        running = true;
        try {
            sock = new DatagramSocket(PORT);
            sock.setBroadcast(true);
            bcast = findBroadcast();
        } catch (Throwable t) {
            NVLog.err(TAG, "socket fail", t);
            running = false;
            return;
        }
        startThreads();
        NVLog.log(TAG, "presence up name=" + myName + " go=" + isGo + " goIp=" + goIp + " sock=" + (sock != null));
    }

    private void startThreads() {
        rx = new Thread(this::rxLoop, "nv-pres-rx");
        rx.start();
        tx = new Thread(this::txLoop, "nv-pres-tx");
        tx.start();
    }

    void stop() {
        running = false;
        try { if (sock != null) sock.close(); } catch (Throwable ignored) { }
        sock = null;
    }

    void setTx(boolean on) {
        myTx = on;
    }

    void setName(String n) { myName = sanitize(n); }

    String myName() {
        return myName;
    }

    /** 当前在线成员（不含自己），已过期的不返回 */
    List<Peer> peers() {
        long now = System.currentTimeMillis();
        List<Peer> list = new ArrayList<>();
        synchronized (peers) {
            List<String> dead = new ArrayList<>();
            for (Peer p : peers.values()) {
                if (now - p.seen > 6000) {
                    dead.add(p.name);
                } else {
                    list.add(p);
                }
            }
            for (String d : dead) peers.remove(d);
        }
        return list;
    }

    /** 正在说话的人名，没有返回 null */
    String speaking() {
        for (Peer p : peers()) {
            if (p.tx) return p.name;
        }
        return null;
    }

    private void txLoop() {
        byte[] last = new byte[0];
        while (running) {
            try {
                String s = "NV|" + myName + "|" + (myTx ? "1" : "0");
                byte[] d = s.getBytes("UTF-8");
                sendToAll(d);
            } catch (Throwable t) {
                if (running) Log.w(TAG, "tx: " + t);
            }
            try { Thread.sleep(1500); } catch (InterruptedException ignored) { }
        }
    }


    /** 按角色发：组主发给所有已知成员；成员发给组主 */
    private void sendToAll(byte[] d) {
        try {
            DatagramSocket sk = sock;
            if (sk == null) return;
            if (lan) {
                for (String ip : lanTargets()) {
                    try { sk.send(new DatagramPacket(d, d.length, InetAddress.getByName(ip), PORT)); } catch (Throwable ignored) { }
                }
                return;
            }
            if (isGo) {
                for (String ip : peerIps) {
                    try { sk.send(new DatagramPacket(d, d.length, InetAddress.getByName(ip), PORT)); } catch (Throwable ignored) { }
                }
            } else if (goIp != null) {
                sk.send(new DatagramPacket(d, d.length, InetAddress.getByName(goIp), PORT));
            }
            if (bcast != null) {
                try { sk.send(new DatagramPacket(d, d.length, bcast, PORT)); } catch (Throwable ignored) { }
            }
            NVLog.log(TAG, "tx go=" + isGo + " goIp=" + goIp + " peers=" + peerIps.size() + " bcast=" + bcast);
        } catch (Throwable t) {
            NVLog.err(TAG, "tx fail", t);
        }
    }

    /** 组主把收到的包转发给其它成员（A→B→C 的中继） */
    private void forward(DatagramPacket p) {
        try {
            DatagramSocket sk = sock;
            if (sk == null) return;
            String from = p.getAddress() == null ? null : p.getAddress().getHostAddress();
            byte[] d = new byte[p.getLength()];
            System.arraycopy(p.getData(), p.getOffset(), d, 0, p.getLength());
            for (String ip : peerIps) {
                if (ip.equals(from)) continue;
                try { sk.send(new DatagramPacket(d, d.length, InetAddress.getByName(ip), PORT)); } catch (Throwable ignored) { }
            }
        } catch (Throwable ignored) { }
    }
    private void rememberPeer(InetAddress addr) {
        if (addr == null) return;
        String ip = addr.getHostAddress();
        if (ip == null || ip.startsWith("127.")) return;
        peerIps.add(ip);
    }
    private void rxLoop() {
        byte[] buf = new byte[512];
        while (running) {
            try {
                DatagramSocket sk = sock;
                if (sk == null) break;
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                sk.receive(p);
                rememberPeer(p.getAddress());
                String from = p.getAddress() == null ? "?" : p.getAddress().getHostAddress();
                String s = new String(p.getData(), p.getOffset(), p.getLength(), "UTF-8");
                if (isGo && !lan) forward(p);
                NVLog.log(TAG, "rx from " + from + " raw=[" + s + "]");
                if (!s.startsWith("NV|")) continue;
                String[] parts = s.split("\\|");
                if (parts.length < 3) continue;
                String name = sanitize(parts[1]);
                if (name.isEmpty() || name.equals(myName)) continue;
                PeerSeen seenCb = onPeerSeen;
                if (seenCb != null) {
                    try { seenCb.onSeen(p.getAddress(), name); } catch (Throwable ignored) { }
                }
                boolean tx = "1".equals(parts[2]);
                synchronized (peers) {
                    Peer pe = peers.get(name);
                    if (pe == null) {
                        pe = new Peer();
                        pe.name = name;
                        peers.put(name, pe);
                    }
                    pe.tx = tx;
                    pe.seen = System.currentTimeMillis();
                }
            } catch (Throwable t) {
                if (running) Log.w(TAG, "rx: " + t);
            }
        }
    }

    static String sanitize(String s) {
        if (s == null) return "";
        s = s.replace("|", "/").trim();
        return s.length() > 20 ? s.substring(0, 20) : s;
    }

    private InetAddress findBroadcast() {
        InetAddress best = null;
        int bestScore = -1;
        try {
            Enumeration<NetworkInterface> ifs = NetworkInterface.getNetworkInterfaces();
            while (ifs.hasMoreElements()) {
                NetworkInterface nif = ifs.nextElement();
                if (nif.isLoopback() || !nif.isUp()) continue;
                String n = nif.getName();
                if (n == null) continue;
                for (java.net.InterfaceAddress ia : nif.getInterfaceAddresses()) {
                    InetAddress b = ia.getBroadcast();
                    if (b == null) continue;
                    String host = b.getHostAddress();
                    int score = 0;
                    if (n.startsWith("p2p")) score += 4;                 // 优先 P2P 网卡
                    if (host.startsWith("192.168.43.") || host.startsWith("192.168.49.")) score += 2;
                    if (score > bestScore) {
                        bestScore = score;
                        best = b;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return best;
    }
}