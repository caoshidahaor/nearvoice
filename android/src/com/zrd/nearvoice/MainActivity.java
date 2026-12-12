package com.zrd.nearvoice;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.KeyEvent;
import android.view.WindowManager;

import java.util.ArrayList;
import java.util.List;

/**
 * 近场对讲：Wi-Fi Direct 直连（无路由器），UDP 传 16k 单声道语音。
 * 交互：单击触摸板 / 点屏幕按钮 = 开麦；再次单击 = 关麦。
 */
public class MainActivity extends Activity {
    static final String TAG = "NearVoice";
    static final int REQ = 1001;

    HudView hud;
    P2pLink p2p;
    LanLink lan;
    Presence presence;
    String myName;
    int mode = M_JOIN;
    /** v2.0 只保留三种模式；原版「自动」和「加入」行为本来就一样，合并成「成员」 */
    static final int M_JOIN = 0;   // 成员：Wi-Fi Direct，自动找组主加入（默认）
    static final int M_HUB = 1;    // 中心节点：自己建组，成员通过它中转
    static final int M_LAN = 2;    // 局域网：同一 Wi-Fi，和 iOS 互通
    static final String[] MODE_NAMES = {"成员", "中心节点", "局域网"};
    static final int MODE_COUNT = 3;
    VoiceEngine voice;
    final Handler ui = new Handler(Looper.getMainLooper());

    // 状态
    String connState = "启动中…";
    boolean connected = false;
    boolean isGo = false;
    boolean micOn = false;
    int peerCount = 0;
    String hint = "";
    long hintUntil = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        NVLog.init(this);
        NVLog.log("NV", "=== app start, model=" + Build.MODEL + " app v2.0");
        myName = buildName();
        // 测试/遥控：--es mode join|hub|lan
        if (getIntent() != null && getIntent().hasExtra("mode")) {
            String mv = String.valueOf(getIntent().getStringExtra("mode")).toLowerCase();
            mode = "hub".equals(mv) ? M_HUB : ("lan".equals(mv) ? M_LAN : M_JOIN);
            getSharedPreferences("nv", MODE_PRIVATE).edit().putInt("mode2", mode).apply();
        }
        mode = getSharedPreferences("nv", MODE_PRIVATE).getInt("mode2", M_JOIN);
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        hud = new HudView(this, this);
        setContentView(hud);
        hud.startIntro();

        requestPerms();
        enableWifiIfGlasses();
        ui.postDelayed(this::startStack, 1800);
    }

    private void requestPerms() {
        List<String> need = new ArrayList<>();
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.RECORD_AUDIO);
        }
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES) != PackageManager.PERMISSION_GRANTED) {
                need.add(Manifest.permission.NEARBY_WIFI_DEVICES);
            }
        }
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.ACCESS_FINE_LOCATION);
        }
        if (!need.isEmpty()) {
            requestPermissions(need.toArray(new String[0]), REQ);
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        boolean ok = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
        if (!ok) showHint("没有麦克风权限，无法通话");
    }


    /** 眼镜端：启动时自动打开 WiFi（手机端不动用户设置） */
    @SuppressWarnings("deprecation")
    private boolean wifiWasOnBefore = true;
    private boolean wifiAutoEnabled = false;

    private void enableWifiIfGlasses() {
        try {
            android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager)
                    getApplicationContext().getSystemService(WIFI_SERVICE);
            if (wm != null) {
                wifiWasOnBefore = wm.isWifiEnabled();
                if (!wifiWasOnBefore) {
                    wifiAutoEnabled = wm.setWifiEnabled(true);
                    NVLog.log("NV", "auto enable wifi -> " + wifiAutoEnabled);
                }
            }
        } catch (Throwable t) {
            NVLog.err("NV", "enable wifi fail", t);
        }
    }

    /** 退出时：如果是 App 自己开的 WiFi，就关回去 */
    private void restoreWifiIfNeeded() {
        if (!wifiAutoEnabled) return;
        try {
            android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager)
                    getApplicationContext().getSystemService(WIFI_SERVICE);
            boolean ok = wm != null && wm.setWifiEnabled(false);
            NVLog.log("NV", "auto disable wifi on exit -> " + ok);
            wifiAutoEnabled = false;
        } catch (Throwable t) {
            NVLog.err("NV", "disable wifi fail", t);
        }
    }
    /** 开场动画播完（扫光结束）时由 HudView 回调 */
    void onIntroFinished() {
        hud.postInvalidate();
    }

    void startStack() {
        voice = new VoiceEngine(this);
        final P2pLink.Listener listener = new P2pLink.Listener() {
            @Override
            public void onState(String s) {
                connState = s;
                hud.postInvalidate();
            }

            @Override
            public void onConnected(boolean groupOwner, String goIp) {
                connected = true;
                isGo = groupOwner;
                if (mode == M_LAN) {
                    connState = "已连接（局域网）";
                    hud.postInvalidate();
                    return;
                }
                connState = groupOwner ? "已连接（房主）" : "已连接（成员）";
                voice.start();
                voice.setNetwork(groupOwner, goIp);
                if (presence == null) presence = new Presence(myName);
                presence.setNetwork(groupOwner, goIp);
                presence.start();
                voice.setTxing(false);
                hud.postInvalidate();
            }

            @Override
            public void onPeers(int n) {
                peerCount = n;
                hud.postInvalidate();
            }

            @Override
            public void onDisconnected() {
                connected = false;
                micOn = false;
                if (mode == M_LAN) {
                    if (voice != null) voice.setTxing(false);
                    if (presence != null) presence.setTx(false);
                    connState = "局域网：等待设备…";
                    hud.postInvalidate();
                    return;
                }
                if (voice != null) {
                    voice.setTxing(false);
                    voice.stop();
                }
                if (presence != null) { presence.stop(); presence = null; }
                connState = "已断开，重新寻找…";
                hud.postInvalidate();
            }
        };

        if (mode == M_LAN) {
            // 局域网模式：语音和在线状态立刻启动（只监听），不依赖"先连上再启动"，
            // 这样谁先发现谁都能立刻互相呼到。
            voice.setLan(true, this::lanIps);
            voice.setNetwork(true, null);
            voice.start();
            presence = new Presence(myName);
            presence.setLan(true, this::lanIps);
            presence.setPeerSeen(new Presence.PeerSeen() {
                public void onSeen(java.net.InetAddress addr, String name) {
                    LanLink l = lan;
                    if (l != null) l.learn(addr, name);
                }
            });
            presence.start();
            lan = new LanLink(this, listener);
            lan.setName(myName);
            lan.start();
        } else {
            voice.setLan(false, null);
            p2p = new P2pLink(this, listener);
            p2p.setMode(mode == M_HUB ? P2pLink.MODE_HUB : P2pLink.MODE_JOIN);
            p2p.start();
        }
    }

    /** 局域网模式下当前发现的设备 IP（给语音/在线状态用） */
    java.util.List<String> lanIps() {
        return lan == null ? new java.util.ArrayList<String>() : lan.ips();
    }


    /** 开/关麦 */

    /** 切换角色：自动 / 中心节点 / 加入 */

    /** 在「中心节点」和「成员」之间切换 */
    /** 设备名带 glass 的（眼镜）固定当成员，不显示换角色 */
    static boolean isGlassDevice() {
        return Build.MODEL != null && Build.MODEL.toLowerCase().contains("glass");
    }

    void toggleRole() {
        mode = (mode + 1) % MODE_COUNT;
        getSharedPreferences("nv", MODE_PRIVATE).edit().putInt("mode2", mode).apply();
        NVLog.log("NV", "toggle role -> " + MODE_NAMES[mode]);
        applyMode();
    }
    void cycleMode(int dir) {
        mode = (mode + (dir > 0 ? 1 : MODE_COUNT - 1)) % MODE_COUNT;
        getSharedPreferences("nv", MODE_PRIVATE).edit().putInt("mode2", mode).apply();
        NVLog.log("NV", "cycle mode -> " + MODE_NAMES[mode]);
        applyMode();
    }

    void applyMode() {
        if (p2p != null) { p2p.stop(); p2p = null; }
        if (lan != null) { lan.stop(); lan = null; }
        connected = false;
        micOn = false;
        isGo = false;
        if (voice != null) { voice.setTxing(false); voice.stop(); }
        if (presence != null) { presence.stop(); presence = null; }
        connState = "模式：" + MODE_NAMES[mode];
        startStack();
    }
    void toggleMic() {
        if (!connected) {
            showHint("还没连上对方，稍等");
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPerms();
            return;
        }
        micOn = !micOn;
        voice.setTxing(micOn);
        if (presence != null) presence.setTx(micOn);
        if (micOn) voice.stopPlaybackTemporarily();
        Log.i(TAG, "mic " + (micOn ? "ON" : "OFF"));
        hud.postInvalidate();
    }

    void showHint(String s) {
        hint = s;
        hintUntil = System.currentTimeMillis() + 2500;
        hud.postInvalidate();
        ui.postDelayed(hud::postInvalidate, 2600);
    }


    /** 本机名字：眼镜用设备唯一 ID，手机用可自定义的名字 */
    String buildName() {
        android.content.SharedPreferences sp = getSharedPreferences("nv", MODE_PRIVATE);
        String saved = sp.getString("myname", null);
        if (saved != null && saved.trim().length() > 0) return saved.trim();
        return defaultName();
    }

    String defaultName() {
        String id = android.provider.Settings.Secure.getString(getContentResolver(),
                android.provider.Settings.Secure.ANDROID_ID);
        String shortId = id == null ? "0000" : id.substring(Math.max(0, id.length() - 4)).toUpperCase();
        String model = Build.MODEL == null ? "" : Build.MODEL.toLowerCase();
        boolean glasses = model.contains("glass");
        return (glasses ? "眼镜-" : "手机-") + shortId;
    }

    /** 手机上改名 */
    void editName() {
        final android.widget.EditText et = new android.widget.EditText(this);
        et.setText(myName);
        et.setTextSize(14);
        et.setSingleLine(true);
        new android.app.AlertDialog.Builder(this)
                .setTitle("我的名字")
                .setView(et)
                .setPositiveButton("保存", new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int w) {
                        String v = Presence.sanitize(et.getText().toString());
                        if (v.isEmpty()) v = defaultName();
                        myName = v;
                        getSharedPreferences("nv", MODE_PRIVATE).edit().putString("myname", v).apply();
                        if (presence != null) presence.setName(v);
                        if (lan != null) lan.setName(v);
                        hud.postInvalidate();
                    }
                })
                .setNeutralButton("恢复默认", new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int w) {
                        myName = defaultName();
                        getSharedPreferences("nv", MODE_PRIVATE).edit().remove("myname").apply();
                        if (presence != null) presence.setName(myName);
                        if (lan != null) lan.setName(myName);
                        hud.postInvalidate();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    List<Presence.Peer> peers() {
        return presence == null ? new ArrayList<Presence.Peer>() : presence.peers();
    }

    String speakingName() {
        return presence == null ? null : presence.speaking();
    }
    /**
     * 按键：眼镜镜腿触摸板只给 单击(ENTER/DPAD_CENTER)、前滑(DPAD_RIGHT)、
     * 后滑(DPAD_LEFT)、返回(BACK) 四个输入，没有触屏也没有上下滑。
     * 手机接键盘/遥控时走同一套逻辑。
     */
    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        if (!hud.isIntroDone()) {
            if (code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_DPAD_CENTER) {
                hud.skipIntro();
                return true;
            }
        }
        // 长按（repeat>0）不重复触发，避免一按就来回切
        if (e.getRepeatCount() > 0) {
            if (code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_DPAD_CENTER
                    || code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                return true;
            }
        }
        if (code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_DPAD_CENTER) {
            NVLog.log("NV", "key 单击 -> 开关麦");
            toggleMic();
            return true;
        }
        if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {          // 前滑
            NVLog.log("NV", "key 前滑 -> 下一个模式");
            cycleMode(1);
            return true;
        }
        if (code == KeyEvent.KEYCODE_DPAD_LEFT) {           // 后滑
            NVLog.log("NV", "key 后滑 -> 上一个模式");
            cycleMode(-1);
            return true;
        }
        if (code == KeyEvent.KEYCODE_BACK) {
            if (micOn) {
                toggleMic();
                return true;
            }
            finish();
            return true;
        }
        return super.onKeyDown(code, e);
    }

    @Override
    protected void onDestroy() {
        restoreWifiIfNeeded();
        super.onDestroy();
        try { if (voice != null) voice.stop(); } catch (Throwable ignored) { }
        try { if (p2p != null) p2p.stop(); } catch (Throwable ignored) { }
        try { if (lan != null) lan.stop(); } catch (Throwable ignored) { }
    }
}
