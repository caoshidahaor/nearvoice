package com.zrd.nearvoice;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 局域网模式：不建 Wi-Fi Direct 组，所有设备连同一个 Wi-Fi（通常是手机热点）。
 * 用 mDNS（Bonjour，服务类型 _nearvoice._udp）互相发现，拿到 IP 后
 * 语音（UDP 40111）和在线状态（UDP 40112）全部走单播。
 *
 * 这样做是因为 iOS 收不到 UDP 广播（需要 Apple 单独授权），
 * 而 mDNS 在所有 iOS 上都能用且不需要任何授权。
 */
public class LanLink {
    static final String TAG = "NV-LAN";
    static final String SERVICE_TYPE = "_nearvoice._udp";

    private static final long STALE_MS = 12000;

    public static class Peer {
        public String name = "";
        public InetAddress addr;
        public long seen;
    }

    private final MainActivity act;
    private final P2pLink.Listener cb;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final Map<String, Peer> peers = new ConcurrentHashMap<>();
    /** NsdManager 的 resolve 必须串行，否则会抛 FAILURE_ALREADY_ACTIVE */
    private final ExecutorService resolveQueue = Executors.newSingleThreadExecutor();

    private NsdManager nsd;
    private NsdManager.RegistrationListener reg;
    private NsdManager.DiscoveryListener disc;
    private boolean started = false;
    private boolean discovering = false;
    private boolean wasConnected = false;
    private String myName = "设备";
    private String instanceName;   // 固定不变，用来过滤掉自己发布的记录

    private final Runnable reDiscover = new Runnable() {
        public void run() {
            if (!started) return;
            sweep();
            if (!discovering) discover();
            h.postDelayed(this, 8000);
        }
    };

    LanLink(MainActivity a, P2pLink.Listener l) {
        act = a;
        cb = l;
    }

    void setName(String n) {
        if (n == null || n.isEmpty()) return;
        myName = n;
        if (started) {
            instanceName = null;
            register();
        }
    }

    void start() {
        if (started) return;
        instanceName = buildInstanceName();
        nsd = (NsdManager) act.getSystemService(Context.NSD_SERVICE);
        if (nsd == null) {
            cb.onState("此设备不支持局域网发现");
            return;
        }
        started = true;
        cb.onState("局域网：正在发现设备…");
        register();
        discover();
        h.postDelayed(reDiscover, 6000);
    }

    // ---------------- 发布自己 ----------------

    private void register() {
        if (instanceName == null) instanceName = buildInstanceName();
        if (reg != null) {
            try { nsd.unregisterService(reg); } catch (Throwable ignored) { }
            reg = null;
        }
        try {
            NsdServiceInfo info = new NsdServiceInfo();
            info.setServiceName(instanceName);
            info.setServiceType(SERVICE_TYPE);
            info.setPort(40112);
            info.setAttribute("n", Presence.sanitize(myName));
            info.setAttribute("v", "1");
            reg = new NsdManager.RegistrationListener() {
                public void onServiceRegistered(NsdServiceInfo i) {
                    NVLog.log(TAG, "registered as " + i.getServiceName());
                }
                public void onRegistrationFailed(NsdServiceInfo i, int code) {
                    NVLog.log(TAG, "register failed " + code);
                }
                public void onServiceUnregistered(NsdServiceInfo i) { }
                public void onUnregistrationFailed(NsdServiceInfo i, int code) { }
            };
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, reg);
        } catch (Throwable t) {
            NVLog.err(TAG, "register", t);
        }
    }

    private void republish() {
        register();
    }

    private String buildInstanceName() {
        String base = Presence.sanitize(myName).replace('.', '_').replace(' ', '_');
        String hex = Integer.toHexString((int) (System.nanoTime() & 0xFFFF)).toUpperCase();
        while (hex.length() < 4) hex = "0" + hex;
        return base + "-" + hex;
    }

    // ---------------- 发现别人 ----------------

    private void discover() {
        if (!started || discovering || nsd == null) return;
        try {
            disc = new NsdManager.DiscoveryListener() {
                public void onStartDiscoveryFailed(String type, int code) {
                    NVLog.log(TAG, "start discovery failed " + code);
                    discovering = false;
                    cb.onState("局域网发现失败(" + code + ")，确认 Wi-Fi 已连接");
                }
                public void onStopDiscoveryFailed(String type, int code) {
                    discovering = false;
                }
                public void onDiscoveryStarted(String type) {
                    discovering = true;
                    NVLog.log(TAG, "discovery started");
                }
                public void onDiscoveryStopped(String type) {
                    discovering = false;
                }
                public void onServiceFound(NsdServiceInfo info) {
                    NVLog.log(TAG, "found " + info.getServiceName() + " " + info.getServiceType());
                    if (!sameType(info.getServiceType())) {
                        NVLog.log(TAG, "skip type " + info.getServiceType());
                        return;
                    }
                    if (info.getServiceName() != null && info.getServiceName().equals(instanceName)) {
                        Log.i(TAG, "skip self");
                        return;
                    }
                    resolve(info);
                }
                public void onServiceLost(NsdServiceInfo info) {
                    NVLog.log(TAG, "lost " + info.getServiceName());
                }
            };
            nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, disc);
        } catch (Throwable t) {
            discovering = false;
            NVLog.err(TAG, "discover", t);
        }
    }

    private void resolve(final NsdServiceInfo info) {
        resolveQueue.execute(new Runnable() {
            public void run() {
                try {
                    nsd.resolveService(info, new NsdManager.ResolveListener() {
                        public void onResolveFailed(NsdServiceInfo i, int code) {
                            NVLog.log(TAG, "resolve failed " + code + " " + i.getServiceName());
                        }
                        public void onServiceResolved(NsdServiceInfo i) {
                            onPeerResolved(i);
                        }
                    });
                } catch (Throwable t) {
                    NVLog.err(TAG, "resolve", t);
                }
            }
        });
    }

    private static boolean sameType(String a) {
        if (a == null) return false;
        String x = a.toLowerCase().trim();
        while (x.endsWith(".")) x = x.substring(0, x.length() - 1);
        return x.equals(SERVICE_TYPE);
    }

    private void onPeerResolved(NsdServiceInfo i) {
        InetAddress a = i.getHost();
        if (a == null) return;
        String ip = a.getHostAddress();
        if (ip == null || ip.startsWith("127.")) return;
        String name = "";
        try {
            byte[] n = i.getAttributes() == null ? null : i.getAttributes().get("n");
            if (n != null) name = Presence.sanitize(new String(n, "UTF-8"));
        } catch (Throwable ignored) { }
        if (name.isEmpty()) name = i.getServiceName() == null ? ip : i.getServiceName();
        // 自己发布的那条也会被 mDNS 搜到，按名字和 IP 都过滤掉，避免自己跟自己说话
        if (name.equals(myName)) return;
        if (isMyIp(ip)) return;

        Peer p = peers.get(name);
        if (p == null) {
            p = new Peer();
            p.name = name;
            peers.put(name, p);
            NVLog.log(TAG, "peer up " + name + " " + ip);
        }
        p.addr = a;
        p.seen = System.currentTimeMillis();
        notifyChanged();
    }

    private static String localIp() {
        try {
            java.util.Enumeration<java.net.NetworkInterface> ifs = java.net.NetworkInterface.getNetworkInterfaces();
            while (ifs.hasMoreElements()) {
                java.net.NetworkInterface ni = ifs.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                String n = ni.getName();
                if (n != null && !n.startsWith("wlan")) continue;
                for (java.net.InterfaceAddress ia : ni.getInterfaceAddresses()) {
                    InetAddress a = ia.getAddress();
                    if (a != null && a.getAddress().length == 4) return a.getHostAddress();
                }
            }
        } catch (Throwable ignored) { }
        return null;
    }

    private static boolean isMyIp(String ip) {
        String mine = localIp();
        return mine != null && mine.equals(ip);
    }

    /** 从收到的 UDP 包学习一个对端（mDNS 没发现时也有救） */
    void learn(InetAddress addr, String name) {
        if (addr == null) return;
        String ip = addr.getHostAddress();
        if (ip == null || ip.startsWith("127.") || isMyIp(ip)) return;
        if (name == null || name.isEmpty()) name = "设备-" + ip.substring(ip.lastIndexOf('.') + 1);
        if (name.equals(myName)) return;
        Peer p = peers.get(name);
        if (p == null) {
            p = new Peer();
            p.name = name;
            p.addr = addr;
            peers.put(name, p);
            NVLog.log(TAG, "learn peer " + name + " " + ip);
            notifyChanged();
        } else if (p.addr == null || !ip.equals(p.addr.getHostAddress())) {
            p.addr = addr;
        }
        p.seen = System.currentTimeMillis();
    }

    /** 收到对端 UDP（在线状态/语音）时刷新存活时间，避免 mDNS 只报一次就被判掉线 */
    void touch(InetAddress addr) {
        if (addr == null) return;
        String ip = addr.getHostAddress();
        if (ip == null) return;
        for (Peer p : peers.values()) {
            if (p.addr != null && ip.equals(p.addr.getHostAddress())) {
                p.seen = System.currentTimeMillis();
                return;
            }
        }
    }

    /** 供 VoiceEngine / Presence 取当前对端 IP */
    List<String> ips() {
        List<String> out = new ArrayList<>();
        for (Peer p : peers.values()) {
            if (p.addr != null) out.add(p.addr.getHostAddress());
        }
        return out;
    }

    int count() {
        return peers.size();
    }

    /** 清掉超过 STALE_MS 没刷新的对端 */
    private void sweep() {
        long now = System.currentTimeMillis();
        for (Map.Entry<String, Peer> e : peers.entrySet()) {
            if (now - e.getValue().seen > STALE_MS) {
                NVLog.log(TAG, "peer down " + e.getKey());
                peers.remove(e.getKey());
            }
        }
        notifyChanged();
    }

    private void notifyChanged() {
        final int n = peers.size();
        h.post(new Runnable() {
            public void run() {
                cb.onPeers(n);
                if (n > 0 && !wasConnected) {
                    wasConnected = true;
                    cb.onState("已连接（局域网）");
                    cb.onConnected(true, null);
                } else if (n == 0 && wasConnected) {
                    wasConnected = false;
                    cb.onState("局域网：等待设备…");
                    cb.onDisconnected();
                }
            }
        });
    }

    void stop() {
        started = false;
        h.removeCallbacksAndMessages(null);
        try { if (disc != null) nsd.stopServiceDiscovery(disc); } catch (Throwable ignored) { }
        try { if (reg != null) nsd.unregisterService(reg); } catch (Throwable ignored) { }
        disc = null;
        reg = null;
        peers.clear();
        wasConnected = false;
        try { resolveQueue.shutdownNow(); } catch (Throwable ignored) { }
        Log.i(TAG, "stopped");
    }
}
