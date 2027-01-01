package com.pocketnt.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import java.util.function.Supplier;

/**
 * On-screen virtual XInput gamepad overlay styled as translucent dark-glass Xbox controls:
 * LT/LB/L3 (top-left), RT/RB/R3 (top-right), Left Stick + D-pad (bottom-left),
 * Right Stick + ABXY (bottom-right), and BACK/START Xbox capsules (bottom-center).
 * Shares placement/resize mode and visibility rules with ScreenKeys.
 */
final class VirtualGamepad {
    private static final float[] SCALES = {0.82f, 1.0f, 1.22f};
    private static final float IDLE_ALPHA = 0.78f;
    private static final float DEADZONE = 0.08f;

    // XInput button bitmasks (matches Gamepads.java).
    private static final int BTN_DPAD_UP = 0x1;
    private static final int BTN_DPAD_DOWN = 0x2;
    private static final int BTN_DPAD_LEFT = 0x4;
    private static final int BTN_DPAD_RIGHT = 0x8;
    private static final int BTN_START = 0x10;
    private static final int BTN_BACK = 0x20;
    private static final int BTN_LS = 0x40;
    private static final int BTN_RS = 0x80;
    private static final int BTN_LB = 0x100;
    private static final int BTN_RB = 0x200;
    private static final int BTN_A = 0x1000;
    private static final int BTN_B = 0x2000;
    private static final int BTN_X = 0x4000;
    private static final int BTN_Y = 0x8000;

    // Versioned key so upgraded installs receive the dual-stick reference layout cleanly.
    private static final String PREF_LAYOUT = "virtual gamepad layout v2";

    private static final int STROKE_IDLE = 0x66FFFFFF;
    private static final int STROKE_ACTIVE = 0xE6FFFFFF;
    private static final int STROKE_MOVE = 0xFF3B82F6;
    private static final int FILL_TOP_IDLE = 0xA8242830;
    private static final int FILL_BOT_IDLE = 0x99090B0F;
    private static final int FILL_TOP_ON = 0xCC4B5568;
    private static final int FILL_BOT_ON = 0xBB1F2633;

    private final FrameLayout frame;
    private final SharedPreferences prefs;
    private final float density;
    private final Supplier<Gamepads> gamepads;
    private final Cluster[] clusters;

    private boolean moving;
    private boolean connected;

    private int dpadBits, abxyBits, menuBits, shoulderBits, thumbBits;
    private int ltValue, rtValue;
    private int lxValue, lyValue, rxValue, ryValue;

    VirtualGamepad(FrameLayout frame, SharedPreferences prefs, float density, Supplier<Gamepads> gamepads) {
        this.frame = frame;
        this.prefs = prefs;
        this.density = density;
        this.gamepads = gamepads;
        Context ctx = frame.getContext();
        clusters = new Cluster[] {
                new ShoulderCluster(ctx, "lt", 88, 86, 0.03f, 0.06f, true),
                new ShoulderCluster(ctx, "rt", 88, 86, 0.97f, 0.06f, false),
                new ThumbCluster(ctx, "l3", 44, 44, 0.03f, 0.34f, "L3", BTN_LS),
                new ThumbCluster(ctx, "r3", 44, 44, 0.97f, 0.34f, "R3", BTN_RS),
                new StickCluster(ctx, "ls", 128, 128, 0.06f, 0.80f, true),
                new DpadCluster(ctx, "dp", 110, 110, 0.25f, 0.78f),
                new StickCluster(ctx, "rs", 128, 128, 0.74f, 0.80f, false),
                new AbxyCluster(ctx, "ab", 132, 132, 0.95f, 0.78f),
                new MenuCluster(ctx, "mn", 176, 38, 0.50f, 0.84f),
        };
        for (Cluster c : clusters) {
            c.setVisibility(View.GONE);
            frame.addView(c, new FrameLayout.LayoutParams(c.w(), c.h(), Gravity.LEFT | Gravity.TOP));
        }
        read();
    }

    void read() {
        String saved = prefs.getString(PREF_LAYOUT, "");
        if (!saved.isEmpty()) {
            for (String item : saved.split(";")) {
                String[] parts = item.split(":");
                if (parts.length != 4) continue;
                for (Cluster c : clusters) {
                    if (!c.id.equals(parts[0])) continue;
                    try {
                        c.placeX = clamp01(Float.parseFloat(parts[1]));
                        c.placeY = clamp01(Float.parseFloat(parts[2]));
                        c.size = Math.max(0, Math.min(SCALES.length - 1, Integer.parseInt(parts[3])));
                        ViewGroup.LayoutParams p = c.getLayoutParams();
                        p.width = c.w();
                        p.height = c.h();
                        c.setLayoutParams(p);
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }
        place();
        color();
    }

    private void keep() {
        StringBuilder sb = new StringBuilder();
        for (Cluster c : clusters) {
            sb.append(c.id).append(':').append(c.placeX).append(':').append(c.placeY).append(':').append(c.size).append(';');
        }
        prefs.edit().putString(PREF_LAYOUT, sb.toString()).apply();
    }

    void place() {
        for (Cluster c : clusters) c.place();
    }

    void color() {
        for (Cluster c : clusters) {
            c.setAlpha(moving || c.active() ? 1f : IDLE_ALPHA);
            c.invalidate();
        }
    }

    void match(boolean show, boolean moving, boolean keepConnected) {
        this.moving = moving;
        if (!show || moving) release();
        setConnected(keepConnected);
        for (Cluster c : clusters) {
            c.setVisibility(show ? View.VISIBLE : View.GONE);
            c.setAlpha(moving || c.active() ? 1f : IDLE_ALPHA);
            c.invalidate();
        }
    }

    void setConnected(boolean on) {
        connected = on;
        Gamepads g = gamepads.get();
        if (g != null) g.setVirtual(on);
    }

    void release() {
        boolean changed = (dpadBits | abxyBits | menuBits | shoulderBits | thumbBits | ltValue | rtValue
                | lxValue | lyValue | rxValue | ryValue) != 0;
        dpadBits = abxyBits = menuBits = shoulderBits = thumbBits = 0;
        ltValue = rtValue = 0;
        lxValue = lyValue = rxValue = ryValue = 0;
        for (Cluster c : clusters) {
            c.resetInput();
            c.setAlpha(moving ? 1f : IDLE_ALPHA);
            c.invalidate();
        }
        if (changed) pushState();
    }

    private void pushState() {
        if (!connected) return;
        Gamepads g = gamepads.get();
        if (g == null) return;
        int buttons = dpadBits | abxyBits | menuBits | shoulderBits | thumbBits;
        g.setVirtualState(buttons, ltValue, rtValue, lxValue, lyValue, rxValue, ryValue);
    }

    private int dp(float v) {
        return Math.round(v * density);
    }

    private static float clamp01(float v) {
        return Math.max(0f, Math.min(1f, v));
    }

    private static int axis(float norm) {
        return Math.max(-32768, Math.min(32767, Math.round(norm < 0 ? norm * 32768f : norm * 32767f)));
    }

    private static void drawCenteredText(Canvas canvas, String text, float cx, float cy, Paint paint) {
        Paint.FontMetrics fm = paint.getFontMetrics();
        canvas.drawText(text, cx, cy - (fm.ascent + fm.descent) / 2f, paint);
    }

    /** Builds a rounded polygon path using quadratic Bézier corners for clean hardware-accelerated rendering. */
    private static void buildRoundedPoly(Path path, float[] xs, float[] ys, float radius) {
        path.reset();
        int n = xs.length;
        for (int i = 0; i < n; i++) {
            int prev = (i + n - 1) % n;
            int next = (i + 1) % n;
            float dx1 = xs[prev] - xs[i], dy1 = ys[prev] - ys[i];
            float dx2 = xs[next] - xs[i], dy2 = ys[next] - ys[i];
            float l1 = (float) Math.hypot(dx1, dy1);
            float l2 = (float) Math.hypot(dx2, dy2);
            float r = Math.min(radius, Math.min(l1, l2) * 0.45f);
            float sx = xs[i] + dx1 / Math.max(1e-3f, l1) * r;
            float sy = ys[i] + dy1 / Math.max(1e-3f, l1) * r;
            float ex = xs[i] + dx2 / Math.max(1e-3f, l2) * r;
            float ey = ys[i] + dy2 / Math.max(1e-3f, l2) * r;
            if (i == 0) path.moveTo(sx, sy);
            else path.lineTo(sx, sy);
            path.quadTo(xs[i], ys[i], ex, ey);
        }
        path.close();
    }

    private abstract class Cluster extends View {
        final String id;
        final float baseW, baseH;
        int size = 1;
        float placeX, placeY;

        final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final RectF tmpRect = new RectF();
        final Path tmpPath = new Path();

        private float fromX, fromY, startX, startY;
        private boolean dragged;

        Cluster(Context ctx, String id, float baseW, float baseH, float defaultX, float defaultY) {
            super(ctx);
            this.id = id;
            this.baseW = baseW;
            this.baseH = baseH;
            this.placeX = defaultX;
            this.placeY = defaultY;
            setFocusable(false);
            linePaint.setStyle(Paint.Style.STROKE);
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setFakeBoldText(true);
            textPaint.setColor(0xF5FFFFFF);
        }

        int w() {
            return dp(baseW * SCALES[size]);
        }

        int h() {
            return dp(baseH * SCALES[size]);
        }

        void place() {
            setX(placeX * Math.max(0, frame.getWidth() - w()));
            setY(placeY * Math.max(0, frame.getHeight() - h()));
        }

        void at(float x, float y) {
            float mw = frame.getWidth() - w(), mh = frame.getHeight() - h();
            placeX = mw <= 0 ? 0f : clamp01(x / mw);
            placeY = mh <= 0 ? 0f : clamp01(y / mh);
            place();
        }

        int rim(boolean down) {
            return moving ? STROKE_MOVE : (down ? STROKE_ACTIVE : STROKE_IDLE);
        }

        float rimWidth(boolean down) {
            return dp(moving ? 2f : (down ? 1.6f : 1.1f));
        }

        abstract boolean active();

        abstract void resetInput();

        abstract void handleInput(MotionEvent e);

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (!moving) {
                handleInput(e);
                setAlpha(active() ? 1f : IDLE_ALPHA);
                return true;
            }
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    fromX = e.getRawX();
                    fromY = e.getRawY();
                    startX = getX();
                    startY = getY();
                    dragged = false;
                    break;
                case MotionEvent.ACTION_MOVE:
                    float dx = e.getRawX() - fromX, dy = e.getRawY() - fromY;
                    if (!dragged && Math.hypot(dx, dy) < ViewConfiguration.get(getContext()).getScaledTouchSlop()) break;
                    dragged = true;
                    at(startX + dx, startY + dy);
                    break;
                case MotionEvent.ACTION_UP:
                    if (!dragged) {
                        float cx = startX + w() / 2f, cy = startY + h() / 2f;
                        size = (size + 1) % SCALES.length;
                        ViewGroup.LayoutParams p = getLayoutParams();
                        p.width = w();
                        p.height = h();
                        setLayoutParams(p);
                        at(cx - w() / 2f, cy - h() / 2f);
                    }
                    keep();
                    break;
                case MotionEvent.ACTION_CANCEL:
                    keep();
                    break;
            }
            return true;
        }
    }

    /** Angled dark-glass shoulder paddles: LT over LB on the left, RT over RB on the right. */
    private final class ShoulderCluster extends Cluster {
        private final boolean left;
        private boolean topDown, botDown;
        private final Path topPath = new Path();
        private final Path botPath = new Path();
        private Shader topIdle, topOn, botIdle, botOn;
        private float topCenterY, botCenterY;

        ShoulderCluster(Context ctx, String id, float baseW, float baseH, float x, float y, boolean left) {
            super(ctx, id, baseW, baseH, x, y);
            this.left = left;
        }

        @Override
        boolean active() {
            return topDown || botDown;
        }

        @Override
        void resetInput() {
            topDown = botDown = false;
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            float pad = dp(2);
            float gap = dp(10);
            float ph = (h - 2 * pad - gap) / 2f;
            float slant = w * 0.14f;
            float rad = dp(9);

            float tTop = pad, tBot = pad + ph;
            float[] tx = left ? new float[] {pad + slant, w - pad, w - pad, pad}
                    : new float[] {pad, w - pad - slant, w - pad, pad};
            float[] ty = {tTop, tTop, tBot, tBot};
            buildRoundedPoly(topPath, tx, ty, rad);
            topCenterY = (tTop + tBot) / 2f;

            float bTop = tBot + gap, bBot = h - pad;
            float[] bx = left ? new float[] {pad, w - pad, w - pad, pad + slant}
                    : new float[] {pad, w - pad, w - pad - slant, pad};
            float[] by = {bTop, bTop, bBot, bBot};
            buildRoundedPoly(botPath, bx, by, rad);
            botCenterY = (bTop + bBot) / 2f;

            topIdle = new LinearGradient(0, tTop, 0, tBot, FILL_TOP_IDLE, FILL_BOT_IDLE, Shader.TileMode.CLAMP);
            topOn = new LinearGradient(0, tTop, 0, tBot, FILL_TOP_ON, FILL_BOT_ON, Shader.TileMode.CLAMP);
            botIdle = new LinearGradient(0, bTop, 0, bBot, FILL_TOP_IDLE, FILL_BOT_IDLE, Shader.TileMode.CLAMP);
            botOn = new LinearGradient(0, bTop, 0, bBot, FILL_TOP_ON, FILL_BOT_ON, Shader.TileMode.CLAMP);
        }

        @Override
        void handleInput(MotionEvent e) {
            int action = e.getActionMasked();
            int skip = (action == MotionEvent.ACTION_POINTER_UP || action == MotionEvent.ACTION_UP) ? e.getActionIndex() : -1;
            boolean nt = false, nb = false;
            if (action != MotionEvent.ACTION_CANCEL) {
                float mid = getHeight() / 2f;
                for (int i = 0; i < e.getPointerCount(); i++) {
                    if (i == skip) continue;
                    if (e.getY(i) < mid) nt = true;
                    else nb = true;
                }
            }
            if (nt != topDown || nb != botDown) {
                topDown = nt;
                botDown = nb;
                if (left) {
                    ltValue = topDown ? 255 : 0;
                    shoulderBits = botDown ? (shoulderBits | BTN_LB) : (shoulderBits & ~BTN_LB);
                } else {
                    rtValue = topDown ? 255 : 0;
                    shoulderBits = botDown ? (shoulderBits | BTN_RB) : (shoulderBits & ~BTN_RB);
                }
                pushState();
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float cx = getWidth() / 2f;
            textPaint.setTextSize(getHeight() * 0.165f);

            fillPaint.setShader(topDown ? topOn : topIdle);
            canvas.drawPath(topPath, fillPaint);
            fillPaint.setShader(null);
            linePaint.setColor(rim(topDown));
            linePaint.setStrokeWidth(rimWidth(topDown));
            canvas.drawPath(topPath, linePaint);
            textPaint.setColor(topDown ? 0xFFFFFFFF : 0xE6FFFFFF);
            drawCenteredText(canvas, left ? "LT" : "RT", cx, topCenterY, textPaint);

            fillPaint.setShader(botDown ? botOn : botIdle);
            canvas.drawPath(botPath, fillPaint);
            fillPaint.setShader(null);
            linePaint.setColor(rim(botDown));
            linePaint.setStrokeWidth(rimWidth(botDown));
            canvas.drawPath(botPath, linePaint);
            textPaint.setColor(botDown ? 0xFFFFFFFF : 0xE6FFFFFF);
            drawCenteredText(canvas, left ? "LB" : "RB", cx, botCenterY, textPaint);
        }
    }

    /** Circular dark-glass L3 / R3 stick-click buttons. */
    private final class ThumbCluster extends Cluster {
        private final String label;
        private final int bit;
        private boolean down;
        private Shader idleGrad, onGrad;

        ThumbCluster(Context ctx, String id, float baseW, float baseH, float x, float y, String label, int bit) {
            super(ctx, id, baseW, baseH, x, y);
            this.label = label;
            this.bit = bit;
        }

        @Override
        boolean active() {
            return down;
        }

        @Override
        void resetInput() {
            down = false;
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            idleGrad = new LinearGradient(0, 0, 0, h, FILL_TOP_IDLE, FILL_BOT_IDLE, Shader.TileMode.CLAMP);
            onGrad = new LinearGradient(0, 0, 0, h, FILL_TOP_ON, FILL_BOT_ON, Shader.TileMode.CLAMP);
        }

        @Override
        void handleInput(MotionEvent e) {
            int action = e.getActionMasked();
            int skip = (action == MotionEvent.ACTION_POINTER_UP || action == MotionEvent.ACTION_UP) ? e.getActionIndex() : -1;
            boolean next = action != MotionEvent.ACTION_CANCEL && e.getPointerCount() > (skip >= 0 ? 1 : 0);
            if (next != down) {
                down = next;
                thumbBits = down ? (thumbBits | bit) : (thumbBits & ~bit);
                pushState();
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            float r = Math.min(cx, cy) - dp(2);
            fillPaint.setShader(down ? onGrad : idleGrad);
            canvas.drawCircle(cx, cy, r, fillPaint);
            fillPaint.setShader(null);
            linePaint.setColor(rim(down));
            linePaint.setStrokeWidth(rimWidth(down));
            canvas.drawCircle(cx, cy, r, linePaint);
            textPaint.setTextSize(r * 0.72f);
            textPaint.setColor(down ? 0xFFFFFFFF : 0xE6FFFFFF);
            drawCenteredText(canvas, label, cx, cy, textPaint);
        }
    }

    /** Soft radial-gradient analog thumbstick supporting Left (LX/LY) and Right (RX/RY) axes. */
    private final class StickCluster extends Cluster {
        private final boolean isLeft;
        private int activePointer = -1;
        private float knobX, knobY;
        private Shader baseGrad, knobIdleGrad, knobOnGrad;
        private float cachedKnobR;

        StickCluster(Context ctx, String id, float baseW, float baseH, float x, float y, boolean isLeft) {
            super(ctx, id, baseW, baseH, x, y);
            this.isLeft = isLeft;
        }

        @Override
        boolean active() {
            return activePointer != -1;
        }

        @Override
        void resetInput() {
            activePointer = -1;
            knobX = knobY = 0f;
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            float cx = w / 2f, cy = h / 2f;
            float r = Math.max(1f, Math.min(cx, cy) - dp(2));
            baseGrad = new RadialGradient(cx, cy, r,
                    new int[] {0x40101218, 0x802B303A, 0xB3161A20},
                    new float[] {0f, 0.72f, 1f},
                    Shader.TileMode.CLAMP);
            cachedKnobR = r * 0.36f;
            knobIdleGrad = new RadialGradient(-cachedKnobR * 0.18f, -cachedKnobR * 0.22f, cachedKnobR * 1.15f,
                    0xB88E94A0, 0xA0484E58, Shader.TileMode.CLAMP);
            knobOnGrad = new RadialGradient(-cachedKnobR * 0.18f, -cachedKnobR * 0.22f, cachedKnobR * 1.15f,
                    0xE6B8BEC8, 0xD05A6270, Shader.TileMode.CLAMP);
        }

        private void setAxes(int x, int y) {
            if (isLeft) {
                if (x == lxValue && y == lyValue) return;
                lxValue = x;
                lyValue = y;
            } else {
                if (x == rxValue && y == ryValue) return;
                rxValue = x;
                ryValue = y;
            }
            pushState();
        }

        private void updateKnob(float x, float y) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            float maxR = Math.max(1f, Math.min(cx, cy) * 0.56f);
            float dx = (x - cx) / maxR, dy = (y - cy) / maxR;
            float dist = (float) Math.hypot(dx, dy);
            if (dist > 1f) {
                dx /= dist;
                dy /= dist;
                dist = 1f;
            }
            knobX = dx;
            knobY = dy;
            int nx = 0, ny = 0;
            if (dist > DEADZONE) {
                float scaled = (dist - DEADZONE) / (1f - DEADZONE);
                nx = axis(dx / dist * scaled);
                ny = axis(-dy / dist * scaled);  // XInput +Y is up
            }
            setAxes(nx, ny);
            invalidate();
        }

        @Override
        void handleInput(MotionEvent e) {
            int action = e.getActionMasked();
            int idx = e.getActionIndex();
            switch (action) {
                case MotionEvent.ACTION_DOWN:
                case MotionEvent.ACTION_POINTER_DOWN:
                    if (activePointer == -1) {
                        activePointer = e.getPointerId(idx);
                        updateKnob(e.getX(idx), e.getY(idx));
                    }
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (activePointer != -1) {
                        int pi = e.findPointerIndex(activePointer);
                        if (pi >= 0) updateKnob(e.getX(pi), e.getY(pi));
                    }
                    break;
                case MotionEvent.ACTION_POINTER_UP:
                    if (e.getPointerId(idx) == activePointer) {
                        resetInput();
                        setAxes(0, 0);
                        invalidate();
                    }
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    resetInput();
                    setAxes(0, 0);
                    invalidate();
                    break;
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            float baseR = Math.min(cx, cy) - dp(2);
            float travelR = Math.min(cx, cy) * 0.56f;
            float knobR = cachedKnobR;

            fillPaint.setShader(baseGrad);
            canvas.drawCircle(cx, cy, baseR, fillPaint);
            fillPaint.setShader(null);
            linePaint.setColor(moving ? STROKE_MOVE : (active() ? 0x80FFFFFF : 0x38FFFFFF));
            linePaint.setStrokeWidth(dp(moving ? 2f : 1f));
            canvas.drawCircle(cx, cy, baseR, linePaint);

            float kx = cx + knobX * travelR, ky = cy + knobY * travelR;
            canvas.save();
            canvas.translate(kx, ky);
            fillPaint.setShader(active() ? knobOnGrad : knobIdleGrad);
            canvas.drawCircle(0f, 0f, knobR, fillPaint);
            fillPaint.setShader(null);
            linePaint.setColor(active() ? 0xCCFFFFFF : 0x44FFFFFF);
            linePaint.setStrokeWidth(dp(1f));
            canvas.drawCircle(0f, 0f, knobR, linePaint);
            canvas.restore();
        }
    }

    /** Four inward-pointing pentagon arrow wedges with translucent glass outlines. */
    private final class DpadCluster extends Cluster {
        private int held;
        private final Path upPath = new Path(), downPath = new Path(), leftPath = new Path(), rightPath = new Path();

        DpadCluster(Context ctx, String id, float baseW, float baseH, float x, float y) {
            super(ctx, id, baseW, baseH, x, y);
        }

        @Override
        boolean active() {
            return held != 0;
        }

        @Override
        void resetInput() {
            held = 0;
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            float cx = w / 2f, cy = h / 2f;
            float s = Math.min(w, h);
            float pad = dp(3);
            float halfW = s * 0.135f;
            float tip = s * 0.13f;
            float shoulder = s * 0.27f;
            float rad = dp(4.5f);

            // Up wedge (tip points down toward center)
            buildRoundedPoly(upPath,
                    new float[] {cx - halfW, cx + halfW, cx + halfW, cx, cx - halfW},
                    new float[] {pad, pad, cy - shoulder, cy - tip, cy - shoulder}, rad);
            // Down wedge (tip points up)
            buildRoundedPoly(downPath,
                    new float[] {cx, cx + halfW, cx + halfW, cx - halfW, cx - halfW},
                    new float[] {cy + tip, cy + shoulder, h - pad, h - pad, cy + shoulder}, rad);
            // Left wedge (tip points right)
            buildRoundedPoly(leftPath,
                    new float[] {pad, cx - shoulder, cx - tip, cx - shoulder, pad},
                    new float[] {cy - halfW, cy - halfW, cy, cy + halfW, cy + halfW}, rad);
            // Right wedge (tip points left)
            buildRoundedPoly(rightPath,
                    new float[] {cx + tip, cx + shoulder, w - pad, w - pad, cx + shoulder},
                    new float[] {cy, cy - halfW, cy - halfW, cy + halfW, cy + halfW}, rad);
        }

        @Override
        void handleInput(MotionEvent e) {
            int action = e.getActionMasked();
            int skip = (action == MotionEvent.ACTION_POINTER_UP || action == MotionEvent.ACTION_UP) ? e.getActionIndex() : -1;
            int next = 0;
            if (action != MotionEvent.ACTION_CANCEL) {
                float cx = getWidth() / 2f, cy = getHeight() / 2f;
                float dead = Math.min(cx, cy) * 0.20f;
                for (int i = 0; i < e.getPointerCount(); i++) {
                    if (i == skip) continue;
                    float dx = e.getX(i) - cx, dy = e.getY(i) - cy;
                    if (Math.hypot(dx, dy) < dead) continue;
                    double deg = Math.toDegrees(Math.atan2(dy, dx));
                    if (deg >= -157.5 && deg <= -22.5) next |= BTN_DPAD_UP;
                    if (deg >= 22.5 && deg <= 157.5) next |= BTN_DPAD_DOWN;
                    if (deg >= 112.5 || deg <= -112.5) next |= BTN_DPAD_LEFT;
                    if (deg >= -67.5 && deg <= 67.5) next |= BTN_DPAD_RIGHT;
                }
            }
            if (next != held) {
                held = dpadBits = next;
                pushState();
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            drawWedge(canvas, upPath, (held & BTN_DPAD_UP) != 0);
            drawWedge(canvas, downPath, (held & BTN_DPAD_DOWN) != 0);
            drawWedge(canvas, leftPath, (held & BTN_DPAD_LEFT) != 0);
            drawWedge(canvas, rightPath, (held & BTN_DPAD_RIGHT) != 0);
        }

        private void drawWedge(Canvas canvas, Path path, boolean down) {
            fillPaint.setColor(down ? 0xCC60A5FA : 0x7014171D);
            canvas.drawPath(path, fillPaint);
            linePaint.setColor(rim(down));
            linePaint.setStrokeWidth(rimWidth(down));
            canvas.drawPath(path, linePaint);
        }
    }

    /** Sleek monochrome dark-glass Xbox ABXY diamond with subtle accent glow on press. */
    private final class AbxyCluster extends Cluster {
        private int held;

        AbxyCluster(Context ctx, String id, float baseW, float baseH, float x, float y) {
            super(ctx, id, baseW, baseH, x, y);
        }

        @Override
        boolean active() {
            return held != 0;
        }

        @Override
        void resetInput() {
            held = 0;
        }

        private float radius() {
            return Math.min(getWidth(), getHeight()) * 0.18f;
        }

        private float offset() {
            return Math.min(getWidth(), getHeight()) * 0.30f;
        }

        @Override
        void handleInput(MotionEvent e) {
            int action = e.getActionMasked();
            int skip = (action == MotionEvent.ACTION_POINTER_UP || action == MotionEvent.ACTION_UP) ? e.getActionIndex() : -1;
            int next = 0;
            if (action != MotionEvent.ACTION_CANCEL) {
                float cx = getWidth() / 2f, cy = getHeight() / 2f;
                float off = offset();
                float hitR = radius() * 1.40f;
                float[][] pts = {
                        {cx, cy - off, BTN_Y},
                        {cx - off, cy, BTN_X},
                        {cx + off, cy, BTN_B},
                        {cx, cy + off, BTN_A},
                };
                for (int i = 0; i < e.getPointerCount(); i++) {
                    if (i == skip) continue;
                    float px = e.getX(i), py = e.getY(i);
                    for (float[] pt : pts) {
                        if (Math.hypot(px - pt[0], py - pt[1]) <= hitR) next |= (int) pt[2];
                    }
                }
            }
            if (next != held) {
                held = abxyBits = next;
                pushState();
                invalidate();
            }
        }

        private final Shader[] idleFace = new Shader[4];
        private final Shader[] onFace = new Shader[4];
        private static final int[] ACCENTS = {0xFFEAB308, 0xFF3B82F6, 0xFFEF4444, 0xFF22C55E};

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            float cx = w / 2f, cy = h / 2f;
            float s = Math.min(w, h);
            float off = s * 0.30f;
            float r = Math.max(1f, s * 0.18f);
            float[] fx = {cx, cx - off, cx + off, cx};
            float[] fy = {cy - off, cy, cy, cy + off};
            for (int i = 0; i < 4; i++) {
                idleFace[i] = new RadialGradient(fx[i], fy[i] - r * 0.25f, r * 1.25f,
                        FILL_TOP_IDLE, FILL_BOT_IDLE, Shader.TileMode.CLAMP);
                onFace[i] = new RadialGradient(fx[i], fy[i] - r * 0.25f, r * 1.25f,
                        (ACCENTS[i] & 0x00FFFFFF) | 0xD8000000, 0xCC181C24, Shader.TileMode.CLAMP);
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            float off = offset();
            float r = radius();
            textPaint.setTextSize(r * 0.88f);
            drawFace(canvas, 0, cx, cy - off, r, "Y", (held & BTN_Y) != 0);
            drawFace(canvas, 1, cx - off, cy, r, "X", (held & BTN_X) != 0);
            drawFace(canvas, 2, cx + off, cy, r, "B", (held & BTN_B) != 0);
            drawFace(canvas, 3, cx, cy + off, r, "A", (held & BTN_A) != 0);
        }

        private void drawFace(Canvas canvas, int idx, float cx, float cy, float r, String label, boolean down) {
            fillPaint.setShader(down ? onFace[idx] : idleFace[idx]);
            canvas.drawCircle(cx, cy, r, fillPaint);
            fillPaint.setShader(null);
            linePaint.setColor(moving ? STROKE_MOVE : (down ? 0xEEFFFFFF : 0x55FFFFFF));
            linePaint.setStrokeWidth(dp(moving ? 2f : (down ? 1.6f : 1.0f)));
            canvas.drawCircle(cx, cy, r, linePaint);
            textPaint.setColor(0xF5FFFFFF);
            drawCenteredText(canvas, label, cx, cy, textPaint);
        }
    }

    /** Bottom-center Xbox BACK (View icon) and START (Menu icon) capsule buttons. */
    private final class MenuCluster extends Cluster {
        private boolean backDown, startDown;
        private Shader idleGrad, onGrad;

        MenuCluster(Context ctx, String id, float baseW, float baseH, float x, float y) {
            super(ctx, id, baseW, baseH, x, y);
        }

        @Override
        boolean active() {
            return backDown || startDown;
        }

        @Override
        void resetInput() {
            backDown = startDown = false;
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            idleGrad = new LinearGradient(0, 0, 0, h, FILL_TOP_IDLE, FILL_BOT_IDLE, Shader.TileMode.CLAMP);
            onGrad = new LinearGradient(0, 0, 0, h, FILL_TOP_ON, FILL_BOT_ON, Shader.TileMode.CLAMP);
        }

        @Override
        void handleInput(MotionEvent e) {
            int action = e.getActionMasked();
            int skip = (action == MotionEvent.ACTION_POINTER_UP || action == MotionEvent.ACTION_UP) ? e.getActionIndex() : -1;
            boolean nb = false, ns = false;
            if (action != MotionEvent.ACTION_CANCEL) {
                float mid = getWidth() / 2f;
                for (int i = 0; i < e.getPointerCount(); i++) {
                    if (i == skip) continue;
                    if (e.getX(i) < mid) nb = true;
                    else ns = true;
                }
            }
            if (nb != backDown || ns != startDown) {
                backDown = nb;
                startDown = ns;
                menuBits = (backDown ? BTN_BACK : 0) | (startDown ? BTN_START : 0);
                pushState();
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight(), pad = dp(2);
            float gap = dp(18);
            float pillW = (w - 2 * pad - gap) / 2f;
            float pillH = h - 2 * pad;
            float rad = pillH / 2f;
            textPaint.setTextSize(pillH * 0.34f);

            // Left capsule: Xbox View / BACK (BTN_BACK)
            tmpRect.set(pad, pad, pad + pillW, pad + pillH);
            drawPill(canvas, tmpRect, rad, backDown, "BACK", true);

            // Right capsule: Xbox Menu / START (BTN_START)
            tmpRect.set(pad + pillW + gap, pad, w - pad, pad + pillH);
            drawPill(canvas, tmpRect, rad, startDown, "START", false);
        }

        private void drawPill(Canvas canvas, RectF rect, float rad, boolean down, String label, boolean viewIcon) {
            fillPaint.setShader(down ? onGrad : idleGrad);
            canvas.drawRoundRect(rect, rad, rad, fillPaint);
            fillPaint.setShader(null);
            linePaint.setColor(rim(down));
            linePaint.setStrokeWidth(rimWidth(down));
            canvas.drawRoundRect(rect, rad, rad, linePaint);

            float pillH = rect.height();
            float iconR = pillH * 0.16f;
            float iconW = iconR * 2f;
            float iconGap = pillH * 0.16f;
            float textW = textPaint.measureText(label);
            float startX = rect.centerX() - (iconW + iconGap + textW) / 2f;
            float cy = rect.centerY();
            int fg = down ? 0xFFFFFFFF : 0xE6FFFFFF;

            if (viewIcon) drawViewIcon(canvas, startX + iconR, cy, iconR, fg);
            else drawMenuIcon(canvas, startX + iconR, cy, iconR, fg);

            textPaint.setColor(fg);
            drawCenteredText(canvas, label, startX + iconW + iconGap + textW / 2f, cy, textPaint);
        }

        private void drawViewIcon(Canvas canvas, float cx, float cy, float s, int color) {
            linePaint.setColor(color);
            linePaint.setStrokeWidth(Math.max(dp(1f), s * 0.24f));
            linePaint.setStrokeJoin(Paint.Join.MITER);
            // Draw only the visible outer L-outline of the back square so glass stays translucent.
            float bl = cx - s, bt = cy - s, br = cx + s * 0.30f, bb = cy + s * 0.30f;
            float fl = cx - s * 0.30f, ft = cy - s * 0.30f, fr = cx + s, fb = cy + s;
            tmpPath.reset();
            tmpPath.moveTo(fl, bb);
            tmpPath.lineTo(bl, bb);
            tmpPath.lineTo(bl, bt);
            tmpPath.lineTo(br, bt);
            tmpPath.lineTo(br, ft);
            canvas.drawPath(tmpPath, linePaint);
            tmpRect.set(fl, ft, fr, fb);
            canvas.drawRect(tmpRect, linePaint);
        }

        private void drawMenuIcon(Canvas canvas, float cx, float cy, float s, int color) {
            linePaint.setColor(color);
            linePaint.setStrokeWidth(Math.max(dp(1.1f), s * 0.26f));
            linePaint.setStrokeCap(Paint.Cap.ROUND);
            float dy = s * 0.65f;
            canvas.drawLine(cx - s, cy - dy, cx + s, cy - dy, linePaint);
            canvas.drawLine(cx - s, cy, cx + s, cy, linePaint);
            canvas.drawLine(cx - s, cy + dy, cx + s, cy + dy, linePaint);
            linePaint.setStrokeCap(Paint.Cap.BUTT);
        }
    }
}
