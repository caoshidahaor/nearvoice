package com.zrd.nearvoice;

import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.util.Log;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayDeque;
import java.util.Enumeration;

/**
 * 语音引擎：16kHz 单声道 PCM16，20ms 一包（640 字节）走 UDP。
 * 发包目标：Wi-Fi Direct 网段的广播地址；接收绑定 0.0.0.0:PORT。
 * 半双工：开麦时不播放，关麦时播放收到的包。
 */
public class VoiceEngine {
    private final android.content.Context ctx;

    VoiceEngine(android.content.Context c) { ctx = c; }
    static final String TAG = "NV-VOICE";
    static final int PORT = 40111;
    static final int SR = 16000;
    static final int FRAME = 640;          // 20ms PCM16 mono
    static final int MAX_QUEUE = 25;

    private volatile boolean running = false;
    private volatile boolean isGo = false;
    private volatile String goIp = null;
    private int rxCount = 0;
    private final java.util.Set<String> peerIps = java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<String, Boolean>());
    private volatile boolean txing = false;
    private Thread rxThread, txThread, playThread;

    /** 局域网模式：只发单播给已知 IP，不发广播、不转发（iOS 收不到广播） */
    private volatile boolean lan = false;
    private volatile java.util.function.Supplier<java.util.List<String>> lanPeers;

    private AudioRecord rec;
    private AudioTrack track;
    private DatagramSocket sock;
    private InetAddress bcast;

    private final ArrayDeque<byte[]> queue = new ArrayDeque<>();
    private volatile long lastRx = 0;

    void setNetwork(boolean go, String ip) { isGo = go; goIp = ip; }

    void setLan(boolean on, java.util.function.Supplier<java.util.List<String>> peers) {
        lan = on;
        lanPeers = peers;
    }

    /** 局域网模式下要发给谁：mDNS 发现的 + 从收到的包学到的一起算 */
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

    synchronized void start() {
        if (running) return;
        running = true;
        try {
            android.media.AudioManager am = (android.media.AudioManager) ctx.getSystemService(android.content.Context.AUDIO_SERVICE);
            // v2.0：不再自动调整音量（原来会把媒体音量拉到 90%），保持系统原设置
            am.setSpeakerphoneOn(true);
        } catch (Throwable ignored) { }
        try {
            sock = new DatagramSocket(PORT);
            sock.setBroadcast(true);
            bcast = findBroadcast();
            Log.i(TAG, "udp " + PORT + " bcast=" + (bcast == null ? "null" : bcast.getHostAddress()));
        } catch (Throwable t) {
            Log.e(TAG, "socket fail", t);
            running = false;
            return;
        }

        rxThread = new Thread(this::rxLoop, "nv-rx");
        rxThread.start();
        playThread = new Thread(this::playLoop, "nv-play");
        playThread.start();
    }

    synchronized void stop() {
        running = false;
        txing = false;
        try { if (rec != null) { rec.stop(); rec.release(); rec = null; } } catch (Throwable ignored) { }
        try { if (track != null) { track.stop(); track.release(); track = null; } } catch (Throwable ignored) { }
        try { if (sock != null) sock.close(); } catch (Throwable ignored) { }
        sock = null;
        synchronized (queue) { queue.clear(); }
        rxThread = playThread = txThread = null;
    }

    void setTxing(boolean on) {
        if (!running) return;
        if (on == txing) return;
        txing = on;
        if (on) {
            startTx();
        } else {
            stopTx();
        }
    }

    void stopPlaybackTemporarily() {
        synchronized (queue) { queue.clear(); }
    }

    boolean receiving() {
        return System.currentTimeMillis() - lastRx < 400;
    }

    // ---------------- 发送 ----------------


    /** 把通信音频强制切到本机扬声器（绕过蓝牙回路） */
    private void forceLocalDevice(android.media.AudioManager am) {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                for (android.media.AudioDeviceInfo d : am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)) {
                    if (d.getType() == android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) {
                        boolean ok = am.setCommunicationDevice(d);
                        NVLog.log(TAG, "setCommunicationDevice speaker -> " + ok);
                        break;
                    }
                }
            }
        } catch (Throwable t) {
            NVLog.err(TAG, "forceLocalDevice", t);
        }
    }
    private void startTx() {
        if (txThread != null) return;
        txThread = new Thread(() -> {
            try {
                int min = AudioRecord.getMinBufferSize(SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
                int bufSize = Math.max(min, FRAME * 8);
                rec = new AudioRecord(MediaRecorder.AudioSource.MIC, SR,
                        AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufSize);
                if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
                    Log.e(TAG, "AudioRecord init fail");
                    rec = null;
                    return;
                }
                try {
                    android.media.AudioManager am0 = (android.media.AudioManager) ctx.getSystemService(android.content.Context.AUDIO_SERVICE);
                    for (android.media.AudioDeviceInfo d : am0.getDevices(android.media.AudioManager.GET_DEVICES_INPUTS)) {
                        if (d.getType() == android.media.AudioDeviceInfo.TYPE_BUILTIN_MIC) {
                            rec.setPreferredDevice(d);
                            break;
                        }
                    }
                } catch (Throwable ignored) { }
                rec.startRecording();
                NVLog.log(TAG, "tx recording start");
                byte[] buf = new byte[FRAME];
                while (running && txing) {
                    int n = rec.read(buf, 0, FRAME);
                    if (n != FRAME) continue;
                    sendToAll(buf);
                }
                try { rec.stop(); rec.release(); } catch (Throwable ignored) { }
                rec = null;
                Log.i(TAG, "tx stopped");
            } catch (Throwable t) {
                Log.e(TAG, "tx error", t);
            } finally {
                txThread = null;
            }
        }, "nv-tx");
        txThread.start();
    }

    private void stopTx() {
        // tx 线程自己会在 txing=false 时退出
    }

    private InetAddress getLoopbackAddr() {
        try { return InetAddress.getByName("127.0.0.1"); } catch (Throwable t) { return null; }
    }

    // ---------------- 接收 ----------------


    /** 按角色发：组主发给所有已知客户端；客户端发给组主；兜底广播 */
    private void sendToAll(byte[] buf) {
        try {
            DatagramSocket s = sock;
            if (s == null) return;
            if (lan) {
                for (String ip : lanTargets()) {
                    try {
                        s.send(new DatagramPacket(buf, buf.length, InetAddress.getByName(ip), PORT));
                    } catch (Throwable ignored) { }
                }
                return;
            }
            if (isGo) {
                for (String ip : peerIps) {
                    try {
                        s.send(new DatagramPacket(buf, buf.length, InetAddress.getByName(ip), PORT));
                    } catch (Throwable ignored) { }
                }
            } else if (goIp != null) {
                s.send(new DatagramPacket(buf, buf.length, InetAddress.getByName(goIp), PORT));
            }
            if (bcast != null) {
                try { s.send(new DatagramPacket(buf, buf.length, bcast, PORT)); } catch (Throwable ignored) { }
            }
        } catch (Throwable ignored) { }
    }

    /** 收到包后记住来源，组主据此转发 */
    private void rememberPeer(java.net.InetAddress addr) {
        if (addr == null) return;
        String ip = addr.getHostAddress();
        if (ip == null || ip.startsWith("127.")) return;
        peerIps.add(ip);
    }

    /** 组主把客户端语音转发给其它成员 */
    private void forwardAudio(DatagramPacket p) {
        try {
            DatagramSocket s = sock;
            if (s == null) return;
            String from = p.getAddress() == null ? null : p.getAddress().getHostAddress();
            byte[] d = new byte[p.getLength()];
            System.arraycopy(p.getData(), p.getOffset(), d, 0, p.getLength());
            for (String ip : peerIps) {
                if (ip.equals(from)) continue;
                try { s.send(new DatagramPacket(d, d.length, InetAddress.getByName(ip), PORT)); } catch (Throwable ignored) { }
            }
        } catch (Throwable ignored) { }
    }
    private void rxLoop() {
        byte[] buf = new byte[1024];
        while (running) {
            try {
                DatagramSocket s = sock;
                if (s == null) break;
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                s.receive(p);
                if (rxCount++ % 50 == 0) NVLog.log(TAG, "rx pkt from " + p.getAddress() + " len=" + p.getLength() + " txing=" + txing);
                if (lan) rememberPeer(p.getAddress());
                if (!txing && p.getLength() > 0) {
                    lastRx = System.currentTimeMillis();
                    byte[] d = new byte[p.getLength()];
                    System.arraycopy(p.getData(), p.getOffset(), d, 0, p.getLength());
                    synchronized (queue) {
                        if (queue.size() >= MAX_QUEUE) queue.pollFirst();
                        queue.offerLast(d);
                    }
                }
            } catch (Throwable t) {
                if (running) Log.w(TAG, "rx: " + t);
            }
        }
    }

    private void playLoop() {
        try {
            int min = AudioTrack.getMinBufferSize(SR, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
            track = new AudioTrack(AudioManager.STREAM_VOICE_CALL, SR, AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, Math.max(min, FRAME * 8), AudioTrack.MODE_STREAM);
            // 明确指到本机扬声器，避免被蓝牙耳返抢走
            try {
                android.media.AudioManager am = (android.media.AudioManager) ctx.getSystemService(android.content.Context.AUDIO_SERVICE);
                for (android.media.AudioDeviceInfo d : am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)) {
                    if (d.getType() == android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) {
                        track.setPreferredDevice(d);
                        NVLog.log(TAG, "speaker preferred");
                        break;
                    }
                }
            } catch (Throwable ignored) { }
            track.play();
            NVLog.log(TAG, "player started");
            while (running) {
                if (txing) { sleep(10); continue; }
                byte[] d;
                synchronized (queue) {
                    d = queue.pollFirst();
                }
                if (d == null) {
                    sleep(5);
                    continue;
                }
                track.write(d, 0, d.length);
            }
            try { track.stop(); track.release(); } catch (Throwable ignored) { }
            track = null;
        } catch (Throwable t) {
            Log.e(TAG, "play error", t);
        }
    }

    private static void sleep(int ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
    }

    // ---------------- 广播地址 ----------------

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
