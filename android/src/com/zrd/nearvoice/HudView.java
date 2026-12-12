package com.zrd.nearvoice;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

/**
 * 自适应界面：所有尺寸都按「屏幕短边」B = min(w,h) 的比例算，
 * 所以眼镜（480×380 / 480×640）、手机（1160×2700）、平板都能用。
 * 窄屏（w < 600）走 HUD 大字排版（触摸板操作），宽屏走按钮排版。
 */
public class HudView extends View {
    final MainActivity act;
    final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    static final int C = 0xFF00FF66;
    static final int C_DIM = 0x9900FF66;

    private final RectF phoneBtn = new RectF();
    private final RectF renameBtn = new RectF();
    private final RectF roleBtn = new RectF();

    private final boolean isGlass = android.os.Build.MODEL != null && android.os.Build.MODEL.toLowerCase().contains("glass");
    private long introStart = 0;
    private long creditStart = 0;
    private boolean introDone = false;

    HudView(Context c, MainActivity a) {
        super(c);
        act = a;
        p.setTypeface(android.graphics.Typeface.MONOSPACE);
    }

    /** 短边（像素），所有字号/间距都按它的比例算 */
    private static float base(int w, int h) { return Math.max(1f, Math.min(w, h)); }

    private static float clampf(float v, float lo, float hi) { return v < lo ? lo : (v > hi ? hi : v); }

    void startIntro() {
        introStart = System.currentTimeMillis();
        introDone = false;
        creditStart = 0;
        invalidate();
    }

    void skipIntro() {
        introDone = true;
        if (creditStart == 0) creditStart = System.currentTimeMillis();
        invalidate();
    }

    boolean isIntroDone() { return introDone; }

    @Override
    protected void onDraw(Canvas cv) {
        int w = getWidth(), h = getHeight();
        boolean compact = w < 600;

        if (!introDone) {
            drawIntro(cv, w, h, compact);
            postInvalidateOnAnimation();
            return;
        }

        cv.drawColor(Color.BLACK);
        drawMain(cv, w, h, compact);
    }

    /**
     * 主界面：从上到下一行行排，剩下的中间区域放状态大字。
     * 手机/平板在底部加一个开麦按钮，眼镜用触摸板不加按钮。
     */
    private void drawMain(Canvas cv, int w, int h, boolean compact) {
        float B = base(w, h);
        float pad = B * 0.030f;
        float tiny = B * (compact ? 0.030f : 0.026f);   // 小字
        float mid = B * (compact ? 0.038f : 0.032f);    // 中字
        float big = B * (compact ? 0.100f : 0.095f);    // 状态大字

        // ---- 顶部信息 ----
        float y = pad + tiny;
        p.setTextAlign(Paint.Align.LEFT);
        p.setColor(C_DIM);
        p.setTextSize(tiny);
        cv.drawText("近场对讲", pad, y, p);
        p.setTextAlign(Paint.Align.RIGHT);
        cv.drawText(act.peers().size() + " 人在线", w - pad, y, p);
        p.setTextAlign(Paint.Align.LEFT);

        y += tiny * 1.55f;
        p.setColor(C);
        cv.drawText("本机 " + act.myName + "  [" + MainActivity.MODE_NAMES[act.mode] + "]", pad, y, p);

        y += mid * 1.30f;
        p.setColor(act.connected ? C : C_DIM);
        p.setTextSize(mid);
        cv.drawText(act.connState, pad, y, p);

        java.util.List<Presence.Peer> ps = act.peers();
        if (!ps.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < ps.size() && i < 3; i++) {
                if (i > 0) sb.append("、");
                sb.append(ps.get(i).name);
            }
            y += tiny * 1.55f;
            p.setColor(C_DIM);
            p.setTextSize(tiny);
            cv.drawText(sb.toString(), pad, y, p);
        }

        // ---- 底部：提示 / 按钮 ----
        float hintY = h - pad * 0.75f;
        float btnH = compact ? 0 : Math.min(B * 0.15f, h * 0.16f);
        float bottomReserve = pad + tiny * 1.4f;
        if (btnH > 0) bottomReserve += btnH + pad;

        // ---- 宽屏：模式/改名按钮放在头部文字下方，避免和「N 人在线」撞车 ----
        float topBtnW = 0, topBtnH = 0, topBtnY = 0;
        if (!compact) {
            topBtnW = Math.min(B * 0.30f, w * 0.26f);
            topBtnH = Math.min(B * 0.062f, 56f);
            topBtnY = y + tiny * 1.15f;
            roleBtn.set(w - pad - topBtnW * 2 - pad * 0.5f, topBtnY,
                    w - pad - topBtnW - pad * 0.5f, topBtnY + topBtnH);
            renameBtn.set(w - pad - topBtnW, topBtnY, w - pad, topBtnY + topBtnH);
        }

        // ---- 中间状态区 ----
        float regionTop = y + tiny * 0.8f;
        if (!compact && topBtnH > 0) regionTop = topBtnY + topBtnH + tiny * 0.6f;
        float regionBottom = h - bottomReserve;
        if (regionBottom < regionTop + big) regionBottom = regionTop + big * 1.6f;
        float cy = (regionTop + regionBottom) / 2f + big * 0.34f;   // 大字基线

        p.setTextAlign(Paint.Align.CENTER);
        String speaker = act.speakingName();
        if (speaker != null && !act.micOn) {
            p.setColor(C);
            p.setTextSize(Math.max(big * 0.58f, mid));
            cv.drawText("◀ " + speaker + " 说话中", w / 2f, cy - big * 0.86f, p);
        }

        if (act.micOn) {
            p.setColor(C);
            p.setTextSize(big);
            cv.drawText("正在说话", w / 2f, cy, p);
            p.setColor(C_DIM);
            p.setTextSize(mid * 0.86f);
            cv.drawText(compact ? "再单击一次关麦" : "再点一次关麦", w / 2f, cy + big * 0.62f, p);
        } else {
            p.setColor(C);
            p.setTextSize(big);
            cv.drawText(act.connected ? "待机" : "等待连接", w / 2f, cy, p);
            p.setTextSize(mid * 0.86f);
            p.setColor(C_DIM);
            cv.drawText(act.connected ? (compact ? "单击触摸板开麦" : "点下方按钮开麦")
                            : (act.mode == MainActivity.M_LAN ? "连上同一 Wi-Fi 后自动出现" : "正在建立直连…"),
                    w / 2f, cy + big * 0.62f, p);
        }

        p.setTextAlign(Paint.Align.LEFT);

        if (!compact) {
            float bw = Math.min(w * 0.62f, B * 0.90f);
            float bh = btnH;
            float left = (w - bw) / 2f;
            float top = h - pad - tiny * 1.4f - bh;
            phoneBtn.set(left, top, left + bw, top + bh);
            float r = B * 0.024f;
            p.setStyle(Paint.Style.FILL);
            p.setColor(act.micOn ? C : 0x2200FF66);
            cv.drawRoundRect(phoneBtn, r, r, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, B * 0.0035f));
            p.setColor(C);
            cv.drawRoundRect(phoneBtn, r, r, p);
            p.setStyle(Paint.Style.FILL);
            p.setTextAlign(Paint.Align.CENTER);
            p.setColor(act.micOn ? 0xFF000000 : C);
            p.setTextSize(big * 0.42f);
            cv.drawText(act.micOn ? "关 麦" : "开 麦", w / 2f, top + bh / 2f + big * 0.15f, p);

            drawSmallButton(cv, roleBtn, MainActivity.MODE_NAMES[act.mode], C, B);
            drawSmallButton(cv, renameBtn, "改名", C_DIM, B);
            p.setTextAlign(Paint.Align.LEFT);
        }

        // 底部提示（眼镜只有 单击 / 前滑 / 后滑 / 返回）
        p.setColor(C_DIM);
        p.setTextSize(tiny);
        p.setTextAlign(Paint.Align.CENTER);
        String tip;
        if (compact && isGlass) {
            tip = "单击 开麦/关麦   前滑/后滑 换模式   返回 退出";
        } else if (compact) {
            tip = "单击 开麦/关麦   前滑/后滑 换模式   返回 退出";
        } else {
            tip = "点按钮开麦 / 前滑后滑或在顶部换模式 / 返回退出";
        }
        cv.drawText(tip, w / 2f, hintY, p);
        p.setTextAlign(Paint.Align.LEFT);

        if (act.hint != null && System.currentTimeMillis() < act.hintUntil) {
            p.setColor(C);
            p.setTextSize(mid);
            p.setTextAlign(Paint.Align.CENTER);
            cv.drawText(act.hint, w / 2f, h - bottomReserve - mid * 1.4f, p);
            p.setTextAlign(Paint.Align.LEFT);
        }

        // 扫光后的署名
        if (creditStart > 0) {
            float ct = (System.currentTimeMillis() - creditStart) / 1000f;
            if (ct < 2.2f) {
                float a;
                if (ct < 0.4f) a = ct / 0.4f;
                else if (ct < 1.6f) a = 1f;
                else a = 1f - (ct - 1.6f) / 0.6f;
                p.setColor(fade(C, a));
                p.setTextAlign(Paint.Align.CENTER);
                p.setTextSize(big * 0.5f);
                cv.drawText("made by：caoshidahaor/张睿达", w / 2f, h * 0.66f, p);
                p.setTextAlign(Paint.Align.LEFT);
                postInvalidateDelayed(33);
            }
        }

        if (act.connected || act.micOn || speaker != null) {
            postInvalidateDelayed(400);
        }
    }

    private void drawSmallButton(Canvas cv, RectF r, String label, int color, float B) {
        float rad = B * 0.012f;
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1f, B * 0.003f));
        p.setColor(color);
        cv.drawRoundRect(r, rad, rad, p);
        p.setStyle(Paint.Style.FILL);
        p.setTextAlign(Paint.Align.CENTER);
        p.setColor(color);
        p.setTextSize(clampf(r.height() * 0.42f, 8f, B * 0.04f));
        cv.drawText(label, r.centerX(), r.centerY() + r.height() * 0.15f, p);
    }

    private static float clamp01(float v) { return v < 0 ? 0 : (v > 1 ? 1 : v); }
    private static float easeOut(float v) { v = clamp01(v); return 1 - (1 - v) * (1 - v); }
    private static float easeInOut(float v) { v = clamp01(v); return v < 0.5f ? 2 * v * v : 1 - 2 * (1 - v) * (1 - v); }
    private static int fade(int color, float a) { return (color & 0x00FFFFFF) | (((int) (255 * clamp01(a))) << 24); }

    /** 开场：竖线 → 分级日志从线展开 → 收束 → 扫光 → 署名 */
    private void drawIntro(Canvas cv, int w, int h, boolean compact) {
        long now = System.currentTimeMillis();
        float t = (now - introStart) / 1000f;
        cv.drawColor(Color.BLACK);

        float B = base(w, h);
        float revealStart = 2.95f;
        if (t >= revealStart + 0.32f + 0.9f) {
            if (creditStart == 0) {
                creditStart = now;
                introDone = true;
                act.onIntroFinished();
            }
        }

        float railX = B * 0.050f;
        float rightEdge = w - B * 0.040f;

        // 竖线
        float prog = easeOut((t - 0.10f) / 1.0f);
        p.setStrokeWidth(Math.max(1f, B * 0.0025f));
        p.setColor(fade(C, 0.26f * clamp01(t / 0.25f)));
        cv.drawLine(railX, 0, railX, h, p);
        p.setColor(fade(C, 0.85f * clamp01(t / 0.25f)));
        cv.drawLine(railX, 0, railX, h * prog, p);

        // 标识
        float la = easeOut((t - 0.05f) / 0.5f);
        if (la > 0) {
            p.setColor(fade(C, 0.95f * la));
            p.setTextSize(B * 0.030f);
            p.setTextAlign(Paint.Align.LEFT);
            cv.drawText("NEAR VOICE", railX + B * 0.026f, B * 0.095f, p);
            p.setColor(fade(C, 0.5f * la));
            p.setTextSize(B * 0.018f);
            cv.drawText("近场对讲  v1.1", railX + B * 0.026f, B * 0.132f, p);
        }

        String[] txt = {"/BOOT NEAR VOICE", "局域网 / P2P 双通道", "音频引擎 16k", "在线状态 40112", "麦克风 / 扬声器"};
        float[] at = {0.72f, 0.98f, 1.24f, 1.50f, 1.76f};
        float top = B * 0.16f;
        float rowH = B * 0.095f;
        for (int i = 0; i < txt.length; i++) {
            float a = easeOut((t - at[i]) / 0.45f);
            if (a <= 0) continue;
            float ly = top + i * rowH;
            float front = railX + B * 0.016f + (rightEdge - railX - B * 0.016f) * a;
            cv.save();
            cv.clipRect(railX, ly - B * 0.032f, front, ly + B * 0.080f);
            p.setStrokeWidth(Math.max(1f, B * 0.0025f));
            p.setColor(fade(C, 0.7f * a));
            cv.drawLine(railX, ly - B * 0.008f, railX + B * 0.016f, ly - B * 0.008f, p);
            p.setColor(fade(C, 0.9f * a));
            p.setTextSize(B * 0.024f);
            cv.drawText(txt[i], railX + B * 0.026f, ly, p);
            p.setTextAlign(Paint.Align.RIGHT);
            p.setColor(fade(C, 0.8f * a));
            p.setTextSize(B * 0.020f);
            cv.drawText("OK", rightEdge, ly, p);
            p.setTextAlign(Paint.Align.LEFT);
            cv.restore();
        }

        // 收束 + 扫光
        float colStart = revealStart;
        float sweepStart = colStart + 0.32f;
        if (t >= sweepStart) {
            float pr = clamp01((t - sweepStart) / 0.9f);
            float e = easeInOut(pr);
            float sweepX = -B * 0.08f + (w + B * 0.08f) * e;
            drawMain(cv, w, h, compact);
            p.setColor(Color.BLACK);
            cv.drawRect(sweepX, 0, w, h, p);
            p.setColor(fade(C, 0.10f));
            cv.drawRect(sweepX - B * 0.032f, 0, sweepX + B * 0.010f, h, p);
            p.setColor(fade(C, 0.30f));
            cv.drawRect(sweepX - B * 0.008f, 0, sweepX + B * 0.005f, h, p);
            p.setColor(fade(C, 0.97f));
            cv.drawRect(sweepX, 0, sweepX + B * 0.006f, h, p);
        } else if (t >= colStart) {
            float c = easeInOut(clamp01((t - colStart) / 0.32f));
            p.setColor(fade(C, 0.5f * c));
            cv.drawRect(0, 0, w, h, p);
            p.setColor(Color.BLACK);
            float x = w * c;
            cv.drawRect(0, 0, x, h, p);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (e.getAction() == MotionEvent.ACTION_UP) {
            if (!introDone) {
                skipIntro();
                return true;
            }
            if (roleBtn.contains(e.getX(), e.getY())) {
                act.toggleRole();
                return true;
            }
            if (phoneBtn.contains(e.getX(), e.getY())) {
                act.toggleMic();
                return true;
            }
            if (renameBtn.contains(e.getX(), e.getY())) {
                act.editName();
                return true;
            }
        }
        return true;
    }
}
