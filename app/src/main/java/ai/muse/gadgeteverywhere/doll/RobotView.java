package ai.muse.gadgeteverywhere.doll;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * 桌面寵物機器人（輪式底盤＋雙臂，參考 XIAO-Robot-Lab 的 Spark 設計語言）：
 * - RobotMood 情緒系統：每種心情有專屬眼睛顏色（cyan/mint/pink/amber/blue/sleep）
 * - 心情字幕泡泡（我在呢／巡邏中／嗨！…）、tap-to-pet、閒置主動行為
 *   （揮手、好奇歪頭、思考、跳舞）、久未互動睡覺冒 Z
 * 走動位移由 OverlayService 控制，這裡負責姿態、表情與心情狀態機。
 */
public class RobotView extends View {

    enum Mood { IDLE, MOVING, WAVING, DANCING, SHY, CURIOUS, EXCITED, THINKING, SPEAKING, SLEEP }

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Random rnd = new Random();

    private Mood mood = Mood.IDLE;
    private long moodUntil = 0;
    private boolean walking = false;
    private int facing = 1;
    private long lastInteract = System.currentTimeMillis();
    private long nextIdleAct = System.currentTimeMillis() + 4000;
    private long nextBlink = System.currentTimeMillis() + 1600;
    private long blinkStart = -1;
    private float lookX = 0f, lookTx = 0f;
    private long nextLook = 0;
    private long tapAt = -1;
    private String caption = "";
    private long captionUntil = 0;
    private float wheelAngle = 0f;
    private final List<long[]> hearts = new ArrayList<>();
    private final List<long[]> notes = new ArrayList<>();

    private boolean paused = false; // 螢幕關閉暫停動畫迴圈（省電）

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (paused) return;
            invalidate();
            postDelayed(this, 33);
        }
    };

    public void setPaused(boolean p) {
        paused = p;
        removeCallbacks(ticker);
        if (!p) post(ticker);
    }

    public RobotView(Context c) {
        super(c);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        removeCallbacks(ticker);
        if (!paused) post(ticker);
        setMood(Mood.WAVING, 1800, "嗨！我在呢");
    }

    @Override protected void onDetachedFromWindow() {
        removeCallbacks(ticker);
        super.onDetachedFromWindow();
    }

    public void setWalking(boolean w, int dir) {
        walking = w;
        if (dir != 0) facing = dir;
        if (w) {
            if (mood != Mood.MOVING) setMood(Mood.MOVING, Long.MAX_VALUE / 2, "巡邏中");
        } else if (mood == Mood.MOVING) {
            setMood(Mood.IDLE, 0, "");
            nextIdleAct = System.currentTimeMillis() + 2500 + rnd.nextInt(3000);
        }
    }

    public boolean isBusy() { // 摸頭/說話/睡覺時暫停走動
        return mood == Mood.SLEEP || mood == Mood.EXCITED || mood == Mood.SHY
                || mood == Mood.SPEAKING;
    }

    /** 思考中（等 API 回覆）。 */
    public void thinking() {
        lastInteract = System.currentTimeMillis();
        walking = false;
        setMood(Mood.THINKING, 60000, "");
        captionUntil = 0;
        invalidate();
    }

    /** 說話：嘴巴開合，持續時間依字數；文字由 OverlayService 的對話泡泡顯示。 */
    public void say(String text) {
        lastInteract = System.currentTimeMillis();
        walking = false;
        long dur = Math.max(2500, Math.min(12000, text.length() * 180L));
        setMood(Mood.SPEAKING, dur, "");
        captionUntil = 0;
        invalidate();
    }

    /** A card arrived: wave at the person. */
    public void wave() {
        lastInteract = System.currentTimeMillis();
        walking = false;
        setMood(Mood.WAVING, 2200, "");
        invalidate();
    }

    /** An alarm is ringing: startle awake and bounce. */
    public void wakeUp() {
        long now = System.currentTimeMillis();
        lastInteract = now;
        tapAt = now;
        walking = false;
        setMood(Mood.EXCITED, 4000, "起床囉！");
        invalidate();
    }

    /** tap-to-pet：興奮或害羞＋彈跳＋冒愛心；睡著時驚醒。 */
    public void pet() {
        long now = System.currentTimeMillis();
        lastInteract = now;
        tapAt = now;
        walking = false;
        if (mood == Mood.SLEEP) {
            setMood(Mood.EXCITED, 2200, "醒了醒了！");
        } else if (rnd.nextBoolean()) {
            setMood(Mood.EXCITED, 2200, "太棒了！");
        } else {
            setMood(Mood.SHY, 2200, "害羞啦");
        }
        for (int i = 0; i < 5; i++) {
            hearts.add(new long[]{now + i * 90L, rnd.nextInt(61) - 30});
        }
        invalidate();
    }

    private void setMood(Mood m, long durationMs, String cap) {
        mood = m;
        moodUntil = System.currentTimeMillis() + durationMs;
        if (cap != null && !cap.isEmpty()) {
            caption = cap;
            captionUntil = System.currentTimeMillis() + 2400;
        }
    }

    private int eyeColor() {
        switch (mood) {
            case WAVING: case DANCING: return Color.rgb(0x39, 0xE8, 0xA0); // mint (dancing->pink below)
            case SHY: return Color.rgb(0xFF, 0x82, 0xAE);                  // pink
            case EXCITED: return Color.rgb(0xFF, 0xC5, 0x4F);              // amber
            case CURIOUS: case THINKING: return Color.rgb(0x6E, 0xAB, 0xFF); // think blue
            case SLEEP: return Color.rgb(0x6B, 0x85, 0xBA);                // sleep
            default: return Color.rgb(0x56, 0xF6, 0xEC);                   // cyan
        }
    }

    private void updateState(long now) {
        // 心情到期回 IDLE（MOVING 由 service 控制）
        if (mood != Mood.IDLE && mood != Mood.MOVING && mood != Mood.SLEEP && now > moodUntil) {
            setMood(Mood.IDLE, 0, "");
            nextIdleAct = now + 3000 + rnd.nextInt(4000);
        }
        // 久未互動睡覺
        if (mood != Mood.SLEEP && now - lastInteract > 90_000) {
            walking = false;
            setMood(Mood.SLEEP, Long.MAX_VALUE / 2, "呼呼大睡中");
        }
        // 閒置主動行為（ProactiveEngine 概念）
        if (mood == Mood.IDLE && !walking && now >= nextIdleAct) {
            int pick = rnd.nextInt(4);
            if (pick == 0) setMood(Mood.WAVING, 1800, "嗨！");
            else if (pick == 1) setMood(Mood.CURIOUS, 2400, "那是什麼？");
            else if (pick == 2) setMood(Mood.THINKING, 2600, "思考中…");
            else {
                setMood(Mood.DANCING, 3200, "一起搖擺！");
                for (int i = 0; i < 6; i++) notes.add(new long[]{now + i * 420L, rnd.nextInt(81) - 40});
            }
        }
        // 眨眼
        if (blinkStart < 0 && now >= nextBlink) blinkStart = now;
        if (blinkStart >= 0 && now - blinkStart > 240) {
            blinkStart = -1;
            nextBlink = now + 1600 + rnd.nextInt(2600);
        }
        // 眼珠游移（注視感）；走動時看行進方向
        if (walking) {
            lookTx = facing * 0.8f;
        } else if (now >= nextLook) {
            nextLook = now + 1400 + rnd.nextInt(2200);
            lookTx = (rnd.nextFloat() * 2f - 1f) * 0.7f;
        }
        lookX += (lookTx - lookX) * 0.08f;
        if (walking) wheelAngle += facing * 14f;
        hearts.removeIf(h -> now - h[0] > 1600);
        notes.removeIf(n -> now - n[0] > 1800);
    }

    @Override protected void onDraw(Canvas cv) {
        long now = System.currentTimeMillis();
        updateState(now);
        float w = getWidth(), h = getHeight();
        float cx = w / 2f;

        float bob = walking
                ? Math.abs((float) Math.sin(now / 130.0)) * -h * 0.008f
                : (float) Math.sin(now / 700.0) * h * 0.006f;
        float tilt = 0f;
        if (mood == Mood.CURIOUS) tilt = 7f;
        if (mood == Mood.DANCING) tilt = (float) Math.sin(now / 180.0) * 6f;
        if (mood == Mood.SLEEP) tilt = 4f;

        float scale = 1f;
        if (tapAt > 0) {
            float t = (now - tapAt) / 1000f;
            if (t < 0.9f) scale = 1f + (float) (Math.sin(t * 18) * Math.exp(-t * 5.5) * 0.07);
        }

        float headW = w * 0.84f, headH = h * 0.40f;
        float headCy = h * 0.36f + bob;
        RectF head = new RectF(cx - headW / 2, headCy - headH / 2, cx + headW / 2, headCy + headH / 2);

        // 心情光暈（secondary aura）
        int aura = eyeColor();
        p.setStyle(Paint.Style.FILL);
        p.setColor(aura);
        p.setAlpha(36);
        cv.drawCircle(cx, headCy, headW * 0.62f, p);
        p.setAlpha(255);

        cv.save();
        cv.translate(0, bob);
        cv.scale(scale, scale, cx, h * 0.55f);
        cv.rotate(tilt, cx, headCy + headH * 0.6f);

        drawBody(cv, cx, head, now);
        drawHead(cv, cx, head, now);
        cv.restore();

        drawHearts(cv, cx, head.top, now);
        drawNotes(cv, cx, head.top, now);
        if (mood == Mood.SLEEP) drawZzz(cv, cx + headW * 0.42f, head.top, now);
        if (now < captionUntil && !caption.isEmpty()) drawCaption(cv, cx, now);
    }

    private void drawBody(Canvas cv, float cx, RectF head, long now) {
        float w = getWidth(), h = getHeight();
        float neckY = head.bottom - h * 0.01f;
        float baseY = h * 0.86f;

        // 雙臂（伺服手臂）：揮手/跳舞舉起，走動輕擺
        float armSwing = walking ? (float) Math.sin(now / 130.0) * w * 0.03f : 0f;
        drawArm(cv, cx - w * 0.30f, neckY + h * 0.04f, -1, armSwing, now);
        drawArm(cv, cx + w * 0.30f, neckY + h * 0.04f, 1, -armSwing, now);

        // 軀幹
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.rgb(226, 232, 240));
        RectF torso = new RectF(cx - w * 0.24f, neckY, cx + w * 0.24f, baseY);
        cv.drawRoundRect(torso, w * 0.09f, w * 0.09f, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(w * 0.012f);
        p.setColor(Color.rgb(148, 163, 184));
        cv.drawRoundRect(torso, w * 0.09f, w * 0.09f, p);
        p.setStyle(Paint.Style.FILL);
        // 胸口狀態燈（心情色）
        p.setColor(eyeColor());
        cv.drawCircle(cx, neckY + h * 0.10f, w * 0.045f, p);
        p.setAlpha(90);
        cv.drawCircle(cx, neckY + h * 0.10f, w * 0.075f, p);
        p.setAlpha(255);

        // 輪式底盤
        p.setColor(Color.rgb(71, 85, 105));
        Path base = new Path();
        base.moveTo(cx - w * 0.26f, baseY);
        base.lineTo(cx + w * 0.26f, baseY);
        base.lineTo(cx + w * 0.34f, h * 0.94f);
        base.lineTo(cx - w * 0.34f, h * 0.94f);
        base.close();
        cv.drawPath(base, p);
        drawWheel(cv, cx - w * 0.24f, h * 0.945f, w * 0.085f);
        drawWheel(cv, cx + w * 0.24f, h * 0.945f, w * 0.085f);
    }

    private void drawWheel(Canvas cv, float cx, float cy, float r) {
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.rgb(30, 41, 59));
        cv.drawCircle(cx, cy, r, p);
        p.setColor(Color.rgb(148, 163, 184));
        cv.drawCircle(cx, cy, r * 0.38f, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(r * 0.22f);
        p.setStrokeCap(Paint.Cap.ROUND);
        for (int i = 0; i < 3; i++) {
            double a = Math.toRadians(wheelAngle + i * 120);
            cv.drawLine(cx, cy, cx + (float) Math.cos(a) * r * 0.82f,
                    cy + (float) Math.sin(a) * r * 0.82f, p);
        }
        p.setStyle(Paint.Style.FILL);
    }

    private void drawArm(Canvas cv, float shoulderX, float shoulderY, int side,
                         float swing, long now) {
        float w = getWidth(), h = getHeight();
        float handX, handY;
        boolean raise = (mood == Mood.WAVING && side > 0) || mood == Mood.DANCING;
        if (raise) {
            float wave = (float) Math.sin(now / 110.0) * w * 0.05f;
            handX = shoulderX + side * w * 0.14f + wave;
            handY = shoulderY - h * 0.17f;
        } else if (mood == Mood.SHY) {
            handX = shoulderX - side * w * 0.10f; // 手收向胸前
            handY = shoulderY + h * 0.10f;
        } else {
            handX = shoulderX + side * w * 0.07f + swing;
            handY = shoulderY + h * 0.16f;
        }
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(w * 0.055f);
        p.setColor(Color.rgb(100, 116, 139));
        float elbowX = (shoulderX + handX) / 2 + side * w * 0.04f;
        float elbowY = (shoulderY + handY) / 2;
        cv.drawLine(shoulderX, shoulderY, elbowX, elbowY, p);
        cv.drawLine(elbowX, elbowY, handX, handY, p);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.rgb(148, 163, 184));
        cv.drawCircle(shoulderX, shoulderY, w * 0.05f, p); // 肩關節
        cv.drawCircle(elbowX, elbowY, w * 0.04f, p);       // 肘關節
        p.setColor(Color.rgb(226, 232, 240));
        cv.drawCircle(handX, handY, w * 0.05f, p);         // 手
    }

    private void drawHead(Canvas cv, float cx, RectF head, long now) {
        float w = getWidth(), h = getHeight();
        // 天線＋LED（心情色）
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(w * 0.03f);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setColor(Color.rgb(148, 163, 184));
        float sway = (float) Math.sin(now / 500.0) * w * 0.02f;
        cv.drawLine(cx, head.top, cx + sway, head.top - h * 0.07f, p);
        p.setStyle(Paint.Style.FILL);
        p.setColor(eyeColor());
        cv.drawCircle(cx + sway, head.top - h * 0.085f, w * 0.04f, p);
        p.setAlpha(90);
        cv.drawCircle(cx + sway, head.top - h * 0.085f, w * 0.065f, p);
        p.setAlpha(255);

        // 耳側圓盤
        p.setColor(Color.rgb(100, 116, 139));
        cv.drawCircle(head.left, head.centerY(), w * 0.055f, p);
        cv.drawCircle(head.right, head.centerY(), w * 0.055f, p);
        p.setColor(eyeColor());
        cv.drawCircle(head.left, head.centerY(), w * 0.025f, p);
        cv.drawCircle(head.right, head.centerY(), w * 0.025f, p);

        // 頭殼
        p.setColor(Color.rgb(241, 245, 249));
        cv.drawRoundRect(head, head.width() * 0.26f, head.width() * 0.26f, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(w * 0.012f);
        p.setColor(Color.rgb(148, 163, 184));
        cv.drawRoundRect(head, head.width() * 0.26f, head.width() * 0.26f, p);
        p.setStyle(Paint.Style.FILL);

        // OLED 臉部螢幕（深黑）
        float pad = head.width() * 0.08f;
        RectF scr = new RectF(head.left + pad, head.top + head.height() * 0.11f,
                head.right - pad, head.bottom - head.height() * 0.11f);
        p.setColor(Color.rgb(0x03, 0x04, 0x08));
        cv.drawRoundRect(scr, head.width() * 0.20f, head.width() * 0.20f, p);

        drawFace(cv, scr, now);
    }

    private void drawFace(Canvas cv, RectF scr, long now) {
        float w = getWidth();
        int eye = eyeColor();
        if (mood == Mood.DANCING) eye = Color.rgb(0xFF, 0x82, 0xAE);
        float eyeY = scr.centerY() - scr.height() * 0.08f;
        float eyeDX = scr.width() * 0.22f;
        float lx = lookX * scr.width() * 0.05f;
        float ly = (mood == Mood.SHY ? scr.height() * 0.06f
                : mood == Mood.THINKING ? -scr.height() * 0.06f : 0f);

        float blink = 0f;
        if (blinkStart >= 0) {
            float t = (now - blinkStart) / 240f;
            if (t < 1f) blink = (float) Math.sin(t * Math.PI);
        }

        for (int s = -1; s <= 1; s += 2) {
            float ex = scr.centerX() + s * eyeDX + lx;
            float ey = eyeY + ly;
            // 眼睛光暈
            p.setStyle(Paint.Style.FILL);
            p.setColor(eye);
            p.setAlpha(70);
            cv.drawCircle(ex, ey, w * 0.075f, p);
            p.setAlpha(255);
            p.setColor(eye);
            switch (mood) {
                case WAVING:
                case DANCING:
                case EXCITED: { // ^ ^ 開心眼
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(w * 0.032f);
                    p.setStrokeCap(Paint.Cap.ROUND);
                    RectF arc = new RectF(ex - w * 0.07f, ey - w * 0.015f, ex + w * 0.07f, ey + w * 0.12f);
                    cv.drawArc(arc, 200, 140, false, p);
                    p.setStyle(Paint.Style.FILL);
                    break;
                }
                case SHY: { // 小小彎眼
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(w * 0.028f);
                    p.setStrokeCap(Paint.Cap.ROUND);
                    RectF arc = new RectF(ex - w * 0.05f, ey - w * 0.04f, ex + w * 0.05f, ey + w * 0.05f);
                    cv.drawArc(arc, 20, 140, false, p);
                    p.setStyle(Paint.Style.FILL);
                    break;
                }
                case SLEEP: { // — — 閉眼
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(w * 0.028f);
                    p.setStrokeCap(Paint.Cap.ROUND);
                    cv.drawLine(ex - w * 0.055f, ey, ex + w * 0.055f, ey, p);
                    p.setStyle(Paint.Style.FILL);
                    break;
                }
                case CURIOUS: { // 一大一小
                    float r = (s > 0 ? w * 0.058f : w * 0.038f);
                    cv.drawCircle(ex, ey, r, p);
                    p.setColor(Color.WHITE);
                    cv.drawCircle(ex + r * 0.3f, ey - r * 0.3f, r * 0.32f, p);
                    break;
                }
                default: { // 膠囊眼＋眨眼
                    float ew = w * 0.052f;
                    float eh = w * 0.10f * (1f - blink * 0.92f);
                    cv.drawRoundRect(new RectF(ex - ew / 2, ey - eh / 2, ex + ew / 2, ey + eh / 2),
                            ew / 2, ew / 2, p);
                    if (blink < 0.5f) {
                        p.setColor(Color.WHITE);
                        cv.drawCircle(ex + ew * 0.18f, ey - eh * 0.22f, w * 0.015f, p);
                    }
                }
            }
        }

        // 腮紅（害羞/跳舞）
        if (mood == Mood.SHY || mood == Mood.DANCING) {
            p.setStyle(Paint.Style.FILL);
            p.setColor(Color.argb(150, 255, 130, 174));
            float by = eyeY + scr.height() * 0.22f;
            cv.drawOval(new RectF(scr.centerX() - eyeDX * 1.5f - w * 0.045f, by - w * 0.025f,
                    scr.centerX() - eyeDX * 1.5f + w * 0.045f, by + w * 0.025f), p);
            cv.drawOval(new RectF(scr.centerX() + eyeDX * 1.5f - w * 0.045f, by - w * 0.025f,
                    scr.centerX() + eyeDX * 1.5f + w * 0.045f, by + w * 0.025f), p);
        }

        // 嘴
        float mx = scr.centerX() + lx * 0.6f;
        float my = scr.centerY() + scr.height() * 0.20f;
        p.setColor(eye);
        switch (mood) {
            case WAVING:
            case DANCING:
            case EXCITED: {
                p.setStyle(Paint.Style.FILL);
                RectF mouth = new RectF(mx - w * 0.065f, my - w * 0.04f, mx + w * 0.065f, my + w * 0.08f);
                cv.drawArc(mouth, 0, 180, true, p);
                break;
            }
            case SPEAKING: { // 嘴巴開合
                p.setStyle(Paint.Style.FILL);
                float open = 0.35f + 0.65f * Math.abs((float) Math.sin(now / 90.0));
                RectF mouth = new RectF(mx - w * 0.05f, my - w * 0.02f,
                        mx + w * 0.05f, my + w * 0.02f + w * 0.07f * open);
                cv.drawRoundRect(mouth, w * 0.04f, w * 0.04f, p);
                break;
            }
            case CURIOUS:
                p.setStyle(Paint.Style.FILL);
                cv.drawCircle(mx, my + w * 0.015f, w * 0.032f, p);
                break;
            case THINKING: { // 思考點點
                p.setStyle(Paint.Style.FILL);
                int dots = (int) ((now / 350) % 3) + 1;
                for (int i = 0; i < dots; i++) {
                    cv.drawCircle(mx + (i - 1) * w * 0.055f, my, w * 0.02f, p);
                }
                break;
            }
            case SLEEP: {
                p.setStyle(Paint.Style.FILL);
                float r = w * 0.024f + (float) Math.sin(now / 700.0) * w * 0.007f;
                cv.drawCircle(mx, my + w * 0.015f, r, p);
                break;
            }
            case SHY: {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(w * 0.024f);
                p.setStrokeCap(Paint.Cap.ROUND);
                RectF arc = new RectF(mx - w * 0.04f, my - w * 0.05f, mx + w * 0.04f, my + w * 0.03f);
                cv.drawArc(arc, 25, 130, false, p);
                p.setStyle(Paint.Style.FILL);
                break;
            }
            default: {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(w * 0.026f);
                p.setStrokeCap(Paint.Cap.ROUND);
                RectF arc = new RectF(mx - w * 0.05f, my - w * 0.065f, mx + w * 0.05f, my + w * 0.035f);
                cv.drawArc(arc, 25, 130, false, p);
                p.setStyle(Paint.Style.FILL);
            }
        }
    }

    private void drawCaption(Canvas cv, float cx, long now) {
        float w = getWidth();
        p.setStyle(Paint.Style.FILL);
        p.setTextSize(w * 0.115f);
        p.setTextAlign(Paint.Align.CENTER);
        float tw = p.measureText(caption);
        float bw = tw + w * 0.16f, bh = w * 0.20f;
        float bx = Math.max(2, Math.min(cx - bw / 2, w - bw - 2));
        float by = 2f;
        // 淡入淡出
        long remain = captionUntil - now;
        int alpha = remain < 400 ? (int) (255 * remain / 400f) : 235;
        p.setColor(Color.rgb(0x0E, 0x12, 0x1B));
        p.setAlpha(alpha);
        cv.drawRoundRect(new RectF(bx, by, bx + bw, by + bh), bh / 2, bh / 2, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.5f);
        p.setColor(eyeColor());
        p.setAlpha(alpha);
        cv.drawRoundRect(new RectF(bx, by, bx + bw, by + bh), bh / 2, bh / 2, p);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.rgb(0xF7, 0xF9, 0xFD));
        p.setAlpha(alpha);
        Paint.FontMetrics fm = p.getFontMetrics();
        cv.drawText(caption, bx + bw / 2, by + bh / 2 - (fm.ascent + fm.descent) / 2, p);
        p.setAlpha(255);
        p.setTextAlign(Paint.Align.LEFT);
    }

    private void drawHeart(Canvas cv, float cx, float cy, float s, int color, int alpha) {
        Path path = new Path();
        path.moveTo(cx, cy + s * 0.85f);
        path.cubicTo(cx - s * 1.5f, cy - s * 0.1f, cx - s * 0.75f, cy - s * 1.15f, cx, cy - s * 0.35f);
        path.cubicTo(cx + s * 0.75f, cy - s * 1.15f, cx + s * 1.5f, cy - s * 0.1f, cx, cy + s * 0.85f);
        path.close();
        p.setStyle(Paint.Style.FILL);
        p.setColor(color);
        p.setAlpha(alpha);
        cv.drawPath(path, p);
        p.setAlpha(255);
    }

    private void drawHearts(Canvas cv, float cx, float topY, long now) {
        for (long[] hrt : hearts) {
            float t = (now - hrt[0]) / 1600f;
            if (t < 0 || t > 1) continue;
            float x = cx + hrt[1] * (getWidth() / 300f) + (float) Math.sin(t * 6) * 6f;
            float y = topY - t * getHeight() * 0.22f;
            drawHeart(cv, x, y, getWidth() * 0.045f * (0.7f + t * 0.5f),
                    Color.rgb(255, 130, 174), (int) (255 * (1f - t)));
        }
    }

    private void drawNotes(Canvas cv, float cx, float topY, long now) {
        p.setStyle(Paint.Style.FILL);
        p.setTextAlign(Paint.Align.CENTER);
        for (long[] n : notes) {
            float t = (now - n[0]) / 1800f;
            if (t < 0 || t > 1) continue;
            float x = cx + n[1] * (getWidth() / 300f);
            float y = topY - t * getHeight() * 0.26f;
            p.setTextSize(getWidth() * 0.16f);
            p.setColor(Color.rgb(255, 130, 174));
            p.setAlpha((int) (255 * (1f - t)));
            cv.drawText("♪", x, y, p);
        }
        p.setAlpha(255);
        p.setTextAlign(Paint.Align.LEFT);
    }

    private void drawZzz(Canvas cv, float x, float y, long now) {
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.rgb(0x6B, 0x85, 0xBA));
        for (int i = 0; i < 3; i++) {
            float phase = ((now / 900f) + i * 0.33f) % 1f;
            p.setTextSize(getWidth() * (0.10f + i * 0.04f));
            p.setAlpha((int) (230 * (1f - phase)));
            cv.drawText("Z", x + i * getWidth() * 0.09f,
                    y - phase * getHeight() * 0.10f - i * getHeight() * 0.05f, p);
        }
        p.setAlpha(255);
    }
}
