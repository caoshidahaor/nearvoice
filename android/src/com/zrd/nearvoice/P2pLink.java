package com.zrd.nearvoice;

import android.annotation.SuppressLint;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.wifi.p2p.WifiP2pConfig;
import android.net.wifi.p2p.WifiP2pDevice;
import android.net.wifi.p2p.WifiP2pDeviceList;
import android.net.wifi.p2p.WifiP2pInfo;
import android.net.wifi.p2p.WifiP2pManager;
import android.os.Build;
import android.os.Looper;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;

/**
 * Wi-Fi Direct 直连（无路由器）。
 * 角色不再自动选举：中心节点由用户/参数显式指定（MODE_HUB），其它设备 MODE_JOIN。
 * 这样不会出现两台设备同时建组、互相看不见的情况。
 */
public class P2pLink {
    static final String TAG = "NV-P2P";

    public interface Listener {
        void onState(String s);
        void onConnected(boolean groupOwner, String goIp);
        void onPeers(int n);
        void onDisconnected();
    }

    static final int MODE_AUTO = 0, MODE_HUB = 1, MODE_JOIN = 2;
    private int mode = MODE_AUTO;

    private final MainActivity act;
    private final Listener cb;
    private WifiP2pManager mgr;
    private WifiP2pManager.Channel ch;
    private BroadcastReceiver rx;
    private boolean started = false;
    private boolean connecting = false;
    private boolean connected = false;
    private String myP2pName = null;
    private final boolean isGlass = Build.MODEL != null && Build.MODEL.toLowerCase().contains("glass");
    private final android.os.Handler h = new android.os.Handler(Looper.getMainLooper());

    private final Runnable reDiscover = new Runnable() {
        public void run() {
            if (!started) return;
            if (!connected) discover();
            requestInfo();
            h.postDelayed(this, 15000);
        }
    };

    private final Runnable connectTimeout = new Runnable() {
        public void run() {
            if (connected) return;
            Log.w(TAG, "connect timeout, reset");
            connecting = false;
            clearGroup();
            discover();
        }
    };

    P2pLink(MainActivity a, Listener l) {
        act = a;
        cb = l;
    }

    void setMode(int m) { mode = m; }

    int getMode() { return mode; }

    @SuppressLint("MissingPermission")
    void start() {
        mgr = (WifiP2pManager) act.getSystemService(Context.WIFI_P2P_SERVICE);
        if (mgr == null) {
            cb.onState("此设备不支持 Wi-Fi Direct");
            return;
        }
        ch = mgr.initialize(act, Looper.getMainLooper(), null);

        rx = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                handle(i);
            }
        };
        IntentFilter f = new IntentFilter();
        f.addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION);
        f.addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION);
        f.addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION);
        f.addAction(WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION);
        act.registerReceiver(rx, f);
        started = true;

        if (mode == MODE_HUB) {
            cb.onState("作为中心节点，等待加入…");
            // 不能紧接 removeGroup 建组，否则会 BUSY(2)
            h.postDelayed(new Runnable() {
                public void run() { createHub(); }
            }, 1200);
        } else {
            clearGroup();
            cb.onState(isGlass ? "正在寻找中心节点…" : "正在寻找附近的设备…");
            discover();
        }
        h.postDelayed(reDiscover, 8000);
    }

    private void clearGroup() {
        try {
            mgr.removeGroup(ch, new WifiP2pManager.ActionListener() {
                public void onSuccess() { }
                public void onFailure(int r) { }
            });
        } catch (Throwable ignored) { }
    }

    @SuppressLint("MissingPermission")
    private void createHub() {
        try {
            mgr.createGroup(ch, new WifiP2pManager.ActionListener() {
                public void onSuccess() {
                    NVLog.log(TAG, "createGroup ok");
                    cb.onState("中心节点已就绪，等待加入…");
                    discover();
                }

                public void onFailure(int r) {
                    NVLog.log(TAG, "createGroup failed " + r);
                    discover();
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "createGroup: " + t);
        }
    }

    @SuppressLint("MissingPermission")
    private void discover() {
        try {
            mgr.discoverPeers(ch, new WifiP2pManager.ActionListener() {
                public void onSuccess() { Log.i(TAG, "discoverPeers ok"); }
                public void onFailure(int reason) { Log.w(TAG, "discoverPeers failed " + reason); }
            });
        } catch (Throwable ignored) { }
    }

    @SuppressLint("MissingPermission")
    private void requestInfo() {
        try {
            mgr.requestConnectionInfo(ch, new WifiP2pManager.ConnectionInfoListener() {
                public void onConnectionInfoAvailable(WifiP2pInfo info) {
                    if (info == null) return;
                    if (info.groupFormed && !connected) {
                    if (mode == MODE_JOIN && info.isGroupOwner) {
                        NVLog.log(TAG, "join mode but became GO, dissolve");
                        clearGroup();
                        connecting = false;
                        h.postDelayed(reDiscover, 4000);
                        return;
                    }
                        connected = true;
                        connecting = false;
                        h.removeCallbacks(connectTimeout);
                        String ip = info.groupOwnerAddress == null ? null : info.groupOwnerAddress.getHostAddress();
                        NVLog.log(TAG, "connected(poll) go=" + info.isGroupOwner + " ip=" + ip);
                        cb.onConnected(info.isGroupOwner, ip);
                    }
                }
            });
        } catch (Throwable ignored) { }
    }

    @SuppressLint("MissingPermission")
    private void handle(Intent i) {
        String a = i.getAction();
        if (WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION.equals(a)) {
            WifiP2pDevice me = i.getParcelableExtra(WifiP2pManager.EXTRA_WIFI_P2P_DEVICE);
            if (me != null) myP2pName = me.deviceName;
        } else if (WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION.equals(a)) {
            int st = i.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, -1);
            if (st != WifiP2pManager.WIFI_P2P_STATE_ENABLED) cb.onState("请打开 Wi-Fi");
        } else if (WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION.equals(a)) {
            mgr.requestPeers(ch, new WifiP2pManager.PeerListListener() {
                public void onPeersAvailable(WifiP2pDeviceList list) {
                    if (list == null) return;
                    List<WifiP2pDevice> peers = new ArrayList<>(list.getDeviceList());
                    cb.onPeers(peers.size());
                    NVLog.log(TAG, "peers=" + peers.size());
                    // 中心节点只等待，不主动连；成员优先连「本身就是组主」的设备
                    if (mode == MODE_HUB || connecting || connected) return;
                    WifiP2pDevice target = null;
                    WifiP2pDevice anyFree = null;
                    for (WifiP2pDevice d : peers) {
                        boolean free = d.status == WifiP2pDevice.AVAILABLE || d.status == WifiP2pDevice.INVITED;
                        if (!free) continue;
                        boolean isGo = false;
                        try { isGo = d.isGroupOwner(); } catch (Throwable ignored) { }
                        NVLog.log(TAG, "peer " + d.deviceName + " status=" + d.status + " go=" + isGo);
                        if (isGo && target == null) target = d;
                        if (anyFree == null) anyFree = d;
                    }
                    if (target == null) target = anyFree;
                    if (target != null) {
                        NVLog.log(TAG, "initiating connect to " + target.deviceName);
                        connectTo(target);
                    }
                }
            });
        } else if (WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION.equals(a)) {
            requestInfo();
            try {
                mgr.requestConnectionInfo(ch, new WifiP2pManager.ConnectionInfoListener() {
                    public void onConnectionInfoAvailable(WifiP2pInfo info) {
                        if (info == null) return;
                        if (info.groupFormed) {
                            if (!connected) {
                                connected = true;
                                connecting = false;
                                h.removeCallbacks(connectTimeout);
                                String ip = info.groupOwnerAddress == null ? null : info.groupOwnerAddress.getHostAddress();
                                NVLog.log(TAG, "connected go=" + info.isGroupOwner + " ip=" + ip);
                                cb.onConnected(info.isGroupOwner, ip);
                            }
                        } else if (connected) {
                            connected = false;
                            connecting = false;
                            Log.w(TAG, "link lost, rescan");
                            cb.onDisconnected();
                            h.removeCallbacks(connectTimeout);
                            h.postDelayed(reDiscover, 2000);
                        }
                    }
                });
            } catch (Throwable ignored) { }
        }
    }

    @SuppressLint("MissingPermission")
    private void connectTo(WifiP2pDevice d) {
        connecting = true;
        h.removeCallbacks(connectTimeout);
        h.postDelayed(connectTimeout, 12000);
        try {
            WifiP2pConfig cfg = new WifiP2pConfig();
            cfg.deviceAddress = d.deviceAddress;
            cfg.wps.setup = android.net.wifi.WpsInfo.PBC;
            mgr.connect(ch, cfg, new WifiP2pManager.ActionListener() {
                public void onSuccess() {
                    Log.i(TAG, "connect ok");
                    cb.onState("正在连接…");
                }

                public void onFailure(int reason) {
                    Log.w(TAG, "connect failed " + reason);
                    connecting = false;
                    cb.onState("连接失败(" + reason + ")，继续寻找");
                }
            });
        } catch (Throwable t) {
            connecting = false;
            Log.w(TAG, "connect: " + t);
        }
    }

    void stop() {
        h.removeCallbacksAndMessages(null);
        if (rx != null && started) {
            try { act.unregisterReceiver(rx); } catch (Throwable ignored) { }
        }
        started = false;
    }
}
