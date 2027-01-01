package com.pocketnt.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

/**
 * The dock of the virtual mouse: the left and the right button, with the wheel between them.
 * Pressing a button presses it at the pointer; sliding while it is held drags, as a mouse does.
 * Dragging the wheel scrolls, and holding it there goes on scrolling; a tap is the middle button.
 * A tap on the small keyboard shows or hides the phone's one, for programs that do not say where text goes.
 * The grip beside them moves the dock, and a tap on it folds the dock to a small button, since the gestures on the
 * desktop do without it (PanelView). A tap on that one brings it back.
 */
final class MouseDock extends View {
    private final PanelView panel;
    private final float density;
    private final int touchSlop;
    private final String leftLabel, rightLabel;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF bg = new RectF(), leftRect = new RectF(), rightRect = new RectF(), wheelRect = new RectF(), gripRect = new RectF(), keysRect = new RectF();
    private final Path clip = new Path();

    private int activeId = -1;
    private int buttonBit;                 // the button a finger holds, 0 for none
    private int held;                      // buttons shown held: 1 left, 2 right
    private boolean dragging;
    private float downX, downY, lastX, lastY;

    private final SharedPreferences prefs;
    private int back, edge, ink, key, wheel, ridge;  // colours
    private boolean folded, onGrip, onKeys, moving;
    private float placeX, placeY;          // where in the room it has, 0 to 1
    private float gripX, gripY;            // on the screen, when the finger was last seen

    private boolean onWheel;
    private boolean wheelScrolling;
    private float wheelStartY, wheelCurY, wheelLastY;
    private long wheelLastEventAt, wheelLastMoveAt, wheelLastTickAt;
    private float wheelVelEma, wheelOffset;

    MouseDock(Context ctx, PanelView panel) {
        super(ctx);
        this.panel = panel;
        density = ctx.getResources().getDisplayMetrics().density;
        touchSlop = ViewConfiguration.get(ctx).getScaledTouchSlop();
        leftLabel = ctx.getString(R.string.pnt_mouse_left);
        rightLabel = ctx.getString(R.string.pnt_mouse_right);
        fill.setStyle(Paint.Style.FILL);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeJoin(Paint.Join.ROUND);
        line.setStrokeCap(Paint.Cap.ROUND);
        text.setTextAlign(Paint.Align.CENTER);
        text.setTextSize(13 * ctx.getResources().getDisplayMetrics().scaledDensity);
        setFocusable(false);
        setFocusableInTouchMode(false);
        setContentDescription(ctx.getString(R.string.pnt_mouse_dock));
        prefs = ctx.getSharedPreferences("app", Context.MODE_PRIVATE);
        folded = prefs.getBoolean("dock folded", false);
        placeX = prefs.getFloat("dock x", 0.5f);
        placeY = prefs.getFloat("dock y", 0.9f);
        addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> place());
        color();
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        setMeasuredDimension(resolveSize(Math.round(dp(folded ? 44 : 246)), widthSpec), resolveSize(Math.round(dp(folded ? 44 : 60)), heightSpec));
    }

    /** Where the user has put it, also after the phone was turned. */
    void place() {
        View in = (View) getParent();
        if (in == null) return;
        setTranslationX(placeX * Math.max(0, in.getWidth() - getWidth()) - getLeft());
        setTranslationY(placeY * Math.max(0, in.getHeight() - getHeight()) - getTop());
    }

    private void moveBy(float dx, float dy) {
        View in = (View) getParent();
        if (in == null) return;
        placeX = part(getX() + dx, in.getWidth() - getWidth());
        placeY = part(getY() + dy, in.getHeight() - getHeight());
        place();
    }

    private static float part(float at, float room) {
        return room <= 0 ? 0 : Math.max(0, Math.min(1, at / room));
    }

    private void fold(boolean on) {
        folded = on;
        requestLayout();
        invalidate();
    }

    private void keep() {
        prefs.edit().putBoolean("dock folded", folded).putFloat("dock x", placeX).putFloat("dock y", placeY).apply();
    }

    private void layout() {
        bg.set(0, 0, getWidth(), getHeight());
        if (folded) {
            gripRect.set(bg);
            leftRect.setEmpty();
            wheelRect.setEmpty();
            rightRect.setEmpty();
            keysRect.setEmpty();
            return;
        }
        float pad = dp(8), gap = dp(6), wheelW = dp(26), keysW = dp(36), top = dp(8);
        gripRect.set(0, 0, dp(40), getHeight());
        float side = Math.max(0, (getWidth() - gripRect.right - pad - wheelW - keysW - 3 * gap) / 2);
        float bottom = getHeight() - top;
        leftRect.set(gripRect.right, top, gripRect.right + side, bottom);
        wheelRect.set(leftRect.right + gap, top, leftRect.right + gap + wheelW, bottom);
        rightRect.set(wheelRect.right + gap, top, wheelRect.right + gap + side, bottom);
        keysRect.set(rightRect.right + gap, top, rightRect.right + gap + keysW, bottom);
    }

    /** In the colours of now. */
    void color() {
        back = getContext().getColor(R.color.dock);
        edge = getContext().getColor(R.color.dock_line);
        ink = getContext().getColor(R.color.dock_ink);
        key = getContext().getColor(R.color.dock_key);
        wheel = getContext().getColor(R.color.dock_wheel);
        ridge = getContext().getColor(R.color.dock_ridge);
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        layout();
        float round = dp(22);
        fill.setColor(back);
        canvas.drawRoundRect(bg, round, round, fill);
        line.setColor(edge);
        line.setStrokeWidth(dp(1));
        canvas.drawRoundRect(bg, round, round, line);
        if (folded) {
            drawMouse(canvas);
            return;
        }
        drawGrip(canvas);
        drawButton(canvas, leftRect, leftLabel, (held & 1) != 0);
        drawButton(canvas, rightRect, rightLabel, (held & 2) != 0);
        drawWheel(canvas);
        drawKeys(canvas);
    }

    /** A round button with an arrow that folds the dock, and below it the dots of what can be dragged. */
    private void drawGrip(Canvas canvas) {
        float x = gripRect.centerX(), y = dp(23), arm = dp(4.5f);
        fill.setColor(onGrip ? 0xFF60A5FA : ink);
        canvas.drawCircle(x, y, dp(13), fill);
        line.setColor(back | 0xFF000000);
        line.setStrokeWidth(dp(2.4f));
        canvas.drawLine(x - arm, y - arm / 2, x, y + arm / 2, line);
        canvas.drawLine(x, y + arm / 2, x + arm, y - arm / 2, line);
        fill.setColor(ink);
        for (int i = -1; i <= 1; i++) canvas.drawCircle(x + dp(7) * i, dp(47), dp(2), fill);
    }

    /** The folded dock: a small mouse. */
    private void drawMouse(Canvas canvas) {
        float x = getWidth() / 2f, y = getHeight() / 2f, w = dp(7), h = dp(11);
        line.setColor(ink);
        line.setStrokeWidth(dp(2));
        canvas.drawRoundRect(x - w, y - h, x + w, y + h, w, w, line);
        canvas.drawLine(x, y - dp(6), x, y - dp(2), line);
    }

    private void drawButton(Canvas canvas, RectF r, String label, boolean down) {
        float round = dp(18);
        fill.setColor(down ? 0x663B82F6 : key);
        canvas.drawRoundRect(r, round, round, fill);
        line.setColor(down ? 0xAA60A5FA : edge);
        line.setStrokeWidth(dp(1));
        canvas.drawRoundRect(r, round, round, line);
        text.setColor(ink);
        Paint.FontMetrics fm = text.getFontMetrics();
        canvas.drawText(label, r.centerX(), r.centerY() - (fm.ascent + fm.descent) / 2f, text);
    }

    /** The button for the phone's keyboard: a small one. */
    private void drawKeys(Canvas canvas) {
        float round = dp(18), x = keysRect.centerX(), y = keysRect.centerY(), w = dp(10), h = dp(7);
        fill.setColor(onKeys ? 0x663B82F6 : key);
        canvas.drawRoundRect(keysRect, round, round, fill);
        line.setColor(onKeys ? 0xAA60A5FA : edge);
        line.setStrokeWidth(dp(1));
        canvas.drawRoundRect(keysRect, round, round, line);
        line.setColor(ink);
        line.setStrokeWidth(dp(1.6f));
        canvas.drawRoundRect(x - w, y - h, x + w, y + h, dp(2.5f), dp(2.5f), line);
        canvas.drawLine(x - dp(4), y + dp(3), x + dp(4), y + dp(3), line);
        fill.setColor(ink);
        for (int row = 0; row < 2; row++)
            for (int i = -1; i <= 1; i++) canvas.drawCircle(x + dp(5) * i, y - dp(3.5f) + dp(3.2f) * row, dp(0.9f), fill);
    }

    private void drawWheel(Canvas canvas) {
        float round = wheelRect.width() / 2f;
        fill.setColor(onWheel ? 0x553B82F6 : wheel);
        canvas.drawRoundRect(wheelRect, round, round, fill);
        line.setColor(onWheel ? 0xAA60A5FA : edge);
        line.setStrokeWidth(dp(onWheel ? 1.4f : 1f));
        canvas.drawRoundRect(wheelRect, round, round, line);
        // Ridges that move with the scroll.
        canvas.save();
        clip.reset();
        clip.addRoundRect(wheelRect, round, round, Path.Direction.CW);
        canvas.clipPath(clip);
        line.setColor(ridge);
        line.setStrokeWidth(dp(1.2f));
        float step = dp(6), span = dp(24);
        float start = wheelRect.top + ((wheelOffset % span) + span) % span - span;
        for (float y = start; y < wheelRect.bottom; y += step)
            canvas.drawLine(wheelRect.left + dp(4), y, wheelRect.right - dp(4), y, line);
        canvas.restore();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                layout();
                float x = e.getX(), y = e.getY();
                if (leftRect.contains(x, y)) pressButton(1, x, y);
                else if (rightRect.contains(x, y)) pressButton(2, x, y);
                else if (wheelRect.contains(x, y)) pressWheel(y);
                else if (keysRect.contains(x, y)) {
                    onKeys = true;
                    invalidate();
                } else if (gripRect.contains(x, y)) {
                    onGrip = true;
                    moving = false;
                    gripX = e.getRawX();
                    gripY = e.getRawY();
                    invalidate();
                } else return false;
                activeId = e.getPointerId(0);
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (onGrip) {  // on the screen, as the dock itself moves
                    float dx = e.getRawX() - gripX, dy = e.getRawY() - gripY;
                    if (!moving && Math.hypot(dx, dy) < touchSlop) return true;
                    moving = true;
                    moveBy(dx, dy);
                    gripX = e.getRawX();
                    gripY = e.getRawY();
                    return true;
                }
                int index = activeId >= 0 ? e.findPointerIndex(activeId) : -1;
                if (index < 0) return true;
                float x = e.getX(index), y = e.getY(index);
                if (buttonBit != 0) moveButton(x, y);
                else if (onWheel) moveWheel(y);
                return true;
            }
            case MotionEvent.ACTION_POINTER_UP:
                if (e.getPointerId(e.getActionIndex()) == activeId) {
                    if (onKeys && !keysRect.contains(e.getX(e.getActionIndex()), e.getY(e.getActionIndex()))) onKeys = false;
                    finish(true);
                }
                return true;
            case MotionEvent.ACTION_UP:
                if (onKeys && !keysRect.contains(e.getX(), e.getY())) onKeys = false;  // slid off it
                finish(true);
                return true;
            case MotionEvent.ACTION_CANCEL:
                finish(false);
                return true;
            default:
                return true;
        }
    }

    private void pressButton(int bit, float x, float y) {
        buttonBit = bit;
        held |= bit;
        dragging = false;
        downX = lastX = x;
        downY = lastY = y;
        panel.mouseButtonDown(bit);
        invalidate();
    }

    private void moveButton(float x, float y) {
        if (!dragging) {
            if (Math.hypot(x - downX, y - downY) < touchSlop) return;
            dragging = true;
            lastX = x;
            lastY = y;
            return;
        }
        float dx = x - lastX, dy = y - lastY;
        lastX = x;
        lastY = y;
        if (dx != 0 || dy != 0) panel.mouseDrag(dx, dy);
    }

    private void pressWheel(float y) {
        onWheel = true;
        wheelScrolling = false;
        wheelStartY = wheelCurY = wheelLastY = y;
        long now = SystemClock.uptimeMillis();
        wheelLastEventAt = wheelLastMoveAt = wheelLastTickAt = now;
        wheelVelEma = 0;
        invalidate();
    }

    private void moveWheel(float y) {
        float dy = y - wheelLastY;
        wheelCurY = y;
        long now = SystemClock.uptimeMillis();
        if (!wheelScrolling) {
            if (Math.abs(y - wheelStartY) < dp(4)) return;
            wheelScrolling = true;
            wheelLastTickAt = now;
            postOnAnimation(wheelAuto);
        }
        long gap = now - wheelLastEventAt;
        wheelLastEventAt = now;
        if (gap > 90) wheelVelEma = 0;
        if (Math.abs(dy) >= 0.5f) {
            wheelLastMoveAt = now;
            float dt = Math.max(4, Math.min(80, gap));
            float inst = Math.abs(dy) / density / dt;
            wheelVelEma = wheelVelEma > 0 ? wheelVelEma * 0.6f + inst * 0.4f : inst;
        }
        wheelLastY = y;
        wheelOffset += dy;
        float dirGain = dy > 0 ? 1.45f : 1f;
        panel.dockWheel(dy * 2.2f * dirGain * wheelAccel(wheelVelEma));
        invalidate();
    }

    private final Runnable wheelAuto = this::autoWheel;

    /** A wheel held past its travel keeps scrolling, the further the faster. */
    private void autoWheel() {
        if (!onWheel || !wheelScrolling || !isAttachedToWindow()) return;
        long now = SystemClock.uptimeMillis();
        float dt = Math.min(0.05f, Math.max(0f, (now - wheelLastTickAt) / 1000f));
        wheelLastTickAt = now;
        float offsetDp = (wheelCurY - wheelStartY) / density;
        float absOffset = Math.abs(offsetDp) * (offsetDp > 0 ? 1.35f : 1f);
        if (absOffset >= 20 && now - wheelLastMoveAt >= 280 && dt > 0) {
            float excess = Math.min(48, absOffset - 20);
            float speed = 110 + excess * 9;  // dp a second
            float step = (float) Math.signum(offsetDp) * speed * dt;
            wheelOffset = (wheelOffset + step * density) % dp(24);
            panel.dockWheel(step * density);
            invalidate();
        }
        postOnAnimation(wheelAuto);
    }

    private static float wheelAccel(float speedDpPerMs) {
        float t = Math.max(0, Math.min(1, (speedDpPerMs - 0.18f) / 1.32f));
        t = t * t * (3 - 2 * t);
        return 1 + 1.4f * t;
    }

    private void finish(boolean up) {
        if (onGrip) {
            onGrip = false;
            if (up && !moving) fold(!folded);
            keep();
        }
        if (onKeys) {
            onKeys = false;
            if (up) panel.toggleKeyboard();
        }
        if (buttonBit != 0) {
            int bit = buttonBit;
            buttonBit = 0;
            held &= ~bit;
            dragging = false;
            panel.mouseButtonUp(bit);
        }
        if (onWheel) {
            boolean tap = up && !wheelScrolling;
            onWheel = false;
            wheelScrolling = false;
            if (tap) panel.clickButton(4);
        }
        activeId = -1;
        invalidate();
    }

    private float dp(float v) {
        return v * density;
    }

    @Override
    protected void onDetachedFromWindow() {
        finish(false);
        super.onDetachedFromWindow();
    }
}
