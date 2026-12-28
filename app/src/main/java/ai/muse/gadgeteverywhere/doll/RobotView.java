package ai.muse.gadgeteverywhere.doll;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

import ai.muse.gadgeteverywhere.AppSettings;
import ai.muse.gadgeteverywhere.R;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * 桌面寵物機器人（fork.5：使用者提供的正面造型圖，奶油色圓頭＋耳機）：
 * - RobotMood 情緒狀態機不變，表情改以 transform 動畫呈現：待機浮動、
 *   眨眼壓縮、揮手搖晃、驚醒/摸頭彈跳、說話脈動、睡覺傾斜冒 Z
 * - 心情字幕泡泡（我在呢／巡邏中／嗨！…）、tap-to-pet、閒置主動行為
 * 走動位移由 OverlayService 控制，這裡負責姿態與心情狀態機。
 */
public class RobotView extends View {

    enum Mood { IDLE, MOVING, WAVING, DANCING, SHY, CURIOUS, EXCITED, THINKING, SPEAKING, SLEEP }

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private Bitmap robotBitmap;
    private boolean dog = true; // fork.7: Saint Bernard puppy by default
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
        String character = AppSettings.INSTANCE.read(c)
                .optString(DollOverlay.CHARACTER_KEY, DollOverlay.CHARACTER_DOG);
        loadCharacter(c, character);
    }

    private void loadCharacter(Context c, String character) {
        dog = !DollOverlay.CHARACTER_ROBOT.equals(character);
        robotBitmap = BitmapFactory.decodeResource(c.getResources(),
                dog ? R.drawable.doll_dog : R.drawable.doll_robot);
    }

    /** Switch character in place (settings toggle, no service restart). */
    public void setCharacter(String character) {
        boolean wantDog = !DollOverlay.CHARACTER_ROBOT.equals(character);
        if (wantDog == dog && robotBitmap != null) return;
        loadCharacter(getContext(), character);
        pet();
        invalidate();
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
            setMood(Mood.EXCITED, 2200, dog ? "汪！太棒了！" : "太棒了！");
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
        hearts.removeIf(h -> now - h[0] > 1600);
        notes.removeIf(n -> now - n[0] > 1800);
    }

    @Override protected void onDraw(Canvas cv) {
        long now = System.currentTimeMillis();
        updateState(now);
        float w = getWidth(), h = getHeight();
        float cx = w / 2f;

        // Transform animation over the still front-view artwork: idle
        // float, blink squash, wave rock, startle/pet bounce, speech pulse.
        // The puppy sits on the ground: gentler breathing bob, and its
        // happy states rock side to side like a wagging tail.
        float bob = walking
                ? -Math.abs((float) Math.sin(now / 130.0)) * h * 0.02f
                : (float) Math.sin(now / (dog ? 900.0 : 700.0)) * h * (dog ? 0.007f : 0.012f);
        float tilt = dog && mood == Mood.IDLE ? (float) Math.sin(now / 1100.0) * 1.5f : 0f;
        float scaleX = 1f, scaleY = 1f;
        switch (mood) {
            case WAVING:
                tilt = (float) Math.sin(now / (dog ? 110.0 : 140.0)) * (dog ? 6f : 7f);
                bob -= Math.abs((float) Math.sin(now / 220.0)) * h * (dog ? 0.03f : 0.02f);
                break;
            case DANCING:
                tilt = (float) Math.sin(now / (dog ? 150.0 : 180.0)) * 8f;
                bob -= Math.abs((float) Math.sin(now / 180.0)) * h * 0.035f;
                break;
            case EXCITED:
                tilt = dog ? (float) Math.sin(now / 120.0) * 5f : 0f;
                bob -= Math.abs((float) Math.sin(now / 150.0)) * h * (dog ? 0.055f : 0.045f);
                break;
            case SPEAKING: {
                float pulse = (float) Math.sin(now / 90.0) * 0.015f;
                scaleX = 1f + pulse;
                scaleY = 1f - pulse;
                break;
            }
            case SHY:
                tilt = -5f;
                scaleX = scaleY = 0.96f;
                break;
            case CURIOUS:
                tilt = 8f;
                break;
            case THINKING:
                tilt = (float) Math.sin(now / 600.0) * 4f;
                break;
            case SLEEP:
                tilt = 5f;
                scaleY = 1f + (float) Math.sin(now / 900.0) * 0.01f;
                break;
            default:
                break;
        }
        // Blink: a brief vertical squash stands in for eyelids.
        if (blinkStart >= 0) {
            float t = (now - blinkStart) / 240f;
            if (t < 1f) scaleY *= 1f - (float) Math.sin(t * Math.PI) * 0.05f;
        }
        // Pet/startle spring.
        if (tapAt > 0) {
            float t = (now - tapAt) / 1000f;
            if (t < 0.9f) {
                float spring = (float) (Math.sin(t * 18) * Math.exp(-t * 5.5) * 0.07);
                scaleX *= 1f + spring;
                scaleY *= 1f - spring;
            }
        }
        if (walking) tilt += facing * 3f;

        // Fit the artwork inside the view, anchored to the bottom.
        float availW = w * 0.96f, availH = h * 0.94f;
        float fit = Math.min(availW / robotBitmap.getWidth(), availH / robotBitmap.getHeight());
        float dw = robotBitmap.getWidth() * fit, dh = robotBitmap.getHeight() * fit;
        RectF dst = new RectF(cx - dw / 2, h - dh, cx + dw / 2, h);

        cv.save();
        cv.translate(lookX * w * 0.02f, bob);
        cv.scale(scaleX, scaleY, cx, h);
        cv.rotate(tilt, cx, h * 0.9f);
        cv.drawBitmap(robotBitmap, null, dst, bitmapPaint);
        cv.restore();

        float headTop = h - dh;
        drawHearts(cv, cx, headTop, now);
        drawNotes(cv, cx, headTop, now);
        if (mood == Mood.SLEEP) drawZzz(cv, cx + dw * 0.42f, headTop, now);
        if (now < captionUntil && !caption.isEmpty()) drawCaption(cv, cx, now);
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
