package com.pocketnt.app;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;

/**
 * What is seen while the app starts: the Android robot comes up, a window opens in its body, and four panes fly in and
 * fill it. It ends on the picture of the app's icon, and goes when what is behind it is ready; a touch sends it away.
 *
 * The picture is a function of the time alone, in units of its own: the robot stands on y = 349, its middle at x = 200.
 *
 * The Android robot is reproduced or modified from work created and shared by Google and used according to terms
 * described in the Creative Commons 3.0 Attribution License.
 */
final class StartView extends View {
    private static final float MIDDLE = 200, FLOOR = 349, WINDOW_Y = 238, PANE_W = 52, PANE_H = 44, GAP = 6;
    /** When the window is whole and the light has gone over it. */
    private static final float WHOLE = 2.7f, END = 5, WAVE = 2.93f, FADE = 0.3f;
    /** For each pane its side, when it is in its place, and how it is turned when it comes. */
    private static final float[][] PANES = {{-1, -1, 1.15f, -80}, {1, -1, 1.4f, 70}, {-1, 1, 1.65f, 60}, {1, 1, 1.9f, -70}};
    /** From when on the eyes look where. */
    private static final float[][] LOOKS = {{.7f, -7, -6}, {1, 7, -6}, {1.25f, -7, 5}, {1.5f, 7, 5}, {1.95f, 0, 8}, {2.75f, 0, 0}};

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint feeler = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint back = new Paint();
    private final Shader head = down(98, 168), torso = down(176, 300), arm = down(177, 263), leg = down(307, 349);
    private final Shader[] glass = {pane(0xFF6FDCFF, 0xFF35B1FB), pane(0xFF3BB6FD, 0xFF1A8CF3), pane(0xFF3BB6FD, 0xFF1A8CF3),
            pane(0xFF1F93F6, 0xFF0A5FD6)};
    private final Path skull = new Path(), body = new Path(), panes = new Path(), light = new Path();
    private final boolean moves = ValueAnimator.areAnimatorsEnabled();
    private long since;        // when the first picture was drawn
    private boolean ready;
    private float leaving = -1;  // since when, in seconds

    StartView(Context c) {
        super(c);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        skull.addArc(130, 98, 270, 238, 180, 180);
        skull.close();
        body.addRoundRect(130, 176, 270, 300, new float[] {0, 0, 0, 0, 22, 22, 22, 22}, Path.Direction.CW);
        for (float[] p : PANES) {
            float x = homeX(p), y = homeY(p);
            panes.addRoundRect(x - PANE_W / 2, y - PANE_H / 2, x + PANE_W / 2, y + PANE_H / 2, 8, 8, Path.Direction.CW);
        }
        light.moveTo(0, 170);
        light.lineTo(34, 170);
        light.lineTo(-6, 310);
        light.lineTo(-40, 310);
        light.close();
        feeler.setColor(0xFF5DF0A0);
        feeler.setStrokeWidth(7);
        feeler.setStrokeCap(Paint.Cap.ROUND);
    }

    /** What is behind this can be seen; from any thread. */
    void ready() {
        post(() -> ready = true);
    }

    private static Shader down(float top, float bottom) {
        return new LinearGradient(0, top, 0, bottom, 0xFF5DF0A0, 0xFF2FC774, Shader.TileMode.CLAMP);
    }

    private static Shader pane(int from, int to) {
        return new LinearGradient(-PANE_W / 2, -PANE_H / 2, PANE_W / 2, PANE_H / 2, from, to, Shader.TileMode.CLAMP);
    }

    private static float homeX(float[] p) {
        return MIDDLE + p[0] * (PANE_W + GAP) / 2;
    }

    private static float homeY(float[] p) {
        return WINDOW_Y + p[1] * (PANE_H + GAP) / 2;
    }

    /** How far t is from a to b, 0 to 1. */
    private static float part(float t, float a, float b) {
        return Math.max(0, Math.min(1, (t - a) / (b - a)));
    }

    /** The same with a soft start and end. */
    private static float soft(float t, float a, float b) {
        float x = part(t, a, b);
        return x * x * (3 - 2 * x);
    }

    private static float mix(float a, float b, float k) {
        return a + (b - a) * k;
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        back.setShader(new LinearGradient(0, 0, w * .6f, h, 0xFF12408F, 0xFF061540, Shader.TileMode.CLAMP));
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (e.getAction() == MotionEvent.ACTION_DOWN && leaving < 0) leaving = seconds();
        invalidate();
        return true;
    }

    private float seconds() {
        return since == 0 ? 0 : (SystemClock.uptimeMillis() - since) / 1000f;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (since == 0) since = SystemClock.uptimeMillis();
        float now = seconds();
        if (leaving < 0 && ready && (now >= WHOLE || !moves)) leaving = now;
        if (leaving >= 0) {
            setAlpha(1 - part(now, leaving, leaving + FADE));
            if (now >= leaving + FADE) {
                post(() -> {
                    if (getParent() instanceof ViewGroup) ((ViewGroup) getParent()).removeView(this);
                });
                return;
            }
        }
        canvas.drawPaint(back);
        // Windows may take its time: then the robot waves again now and then.
        float t = now;
        if (t > END) t = Math.min(END, WAVE + (t - END) % 5);
        float unit = Math.min(getHeight() * .35f, getWidth() * .5f) / 270;
        canvas.save();
        canvas.translate(getWidth() / 2f, getHeight() / 2f);
        canvas.scale(unit, unit);
        canvas.translate(-MIDDLE, -217);
        robot(canvas, moves ? t : END, getWidth() / unit, getHeight() / unit);
        canvas.restore();
        postInvalidateOnAnimation();
    }

    private void robot(Canvas c, float t, float width, float height) {
        float up = part(t, 0, .55f) - 1;
        float below = (height / 2 + 160) * -(2.7f * up * up * up + 1.7f * up * up);
        // Each pane that arrives gives it a small push.
        float pushX = 0, pushY = 0, squeeze = 0;
        for (float[] p : PANES) {
            float d = t - p[2];
            if (d <= 0) continue;
            float k = (float) (Math.exp(-9 * d) * Math.cos(20 * d));
            pushX -= p[0] * 5 * k;
            pushY -= p[1] * 3 * k;
            squeeze += .02f * k;
        }
        c.translate(MIDDLE + pushX, FLOOR + below + pushY);
        c.scale(1 + squeeze, 1 - squeeze);
        c.translate(-MIDDLE, -FLOOR);

        c.drawLine(163, 110, 149, 85, feeler);
        c.drawLine(237, 110, 251, 85, feeler);
        paint.setColor(0xFFFFFFFF);  // its alpha counts for the shaders too
        paint.setShader(head);
        c.drawPath(skull, paint);
        paint.setShader(torso);
        c.drawPath(body, paint);
        paint.setShader(leg);
        c.drawRoundRect(155, 307, 183, FLOOR, 11, 11, paint);
        c.drawRoundRect(217, 307, 245, FLOOR, 11, 11, paint);
        float open = soft(t, .65f, .9f), out = 16 * (open - soft(t, 2, 2.3f));
        float wave = soft(t, WAVE, 3.25f) * (1 - soft(t, 4.15f, 4.5f));
        float hand = 150 * wave + (float) Math.sin((t - 3.25f) * 14) * 14 * wave * part(t, 3.25f, 3.35f);
        arm(c, 113, out);
        arm(c, 287, -out - hand);

        float lookX = 0, lookY = 0;
        for (float[] l : LOOKS) {
            float k = soft(t, l[0], l[0] + .16f);
            lookX = mix(lookX, l[1], k);
            lookY = mix(lookY, l[2], k);
        }
        float eye = t > 2.68f && t < 2.78f || t > 3.6f && t < 3.7f ? 1 : 7.5f;
        paint.setShader(null);
        paint.setColor(0xFFFFFFFF);
        c.drawOval(164.5f + lookX, 134 + lookY - eye, 179.5f + lookX, 134 + lookY + eye, paint);
        c.drawOval(220.5f + lookX, 134 + lookY - eye, 235.5f + lookX, 134 + lookY + eye, paint);

        float hole = soft(t, .62f, .9f), w = (PANE_W + GAP * 1.5f) * hole, h = (PANE_H + GAP * 1.5f) * hole;
        paint.setColor(0xFF08225F);
        c.drawRoundRect(MIDDLE - w, WINDOW_Y - h, MIDDLE + w, WINDOW_Y + h, 13 * hole, 13 * hole, paint);
        for (int i = 0; i < PANES.length; i++) {
            float[] p = PANES[i];
            float k = soft(t, p[2] - .5f, p[2]), d = t - p[2];
            if (k <= 0) continue;
            float s = d > 0 ? 1 + .13f * (float) (Math.exp(-9 * d) * Math.cos(20 * d)) : mix(1.35f, 1, k);
            c.save();
            c.translate(mix(MIDDLE + p[0] * (width / 2 + 50), homeX(p), k),
                    mix(WINDOW_Y + p[1] * height * .4f, homeY(p), k) - (d < 0 ? 40 * (float) Math.sin(Math.PI * k) : 0));
            c.rotate(mix(p[3], 0, k));
            c.scale(s, s);
            paint.setColor(0xFFFFFFFF);
            paint.setShader(glass[i]);
            c.drawRoundRect(-PANE_W / 2, -PANE_H / 2, PANE_W / 2, PANE_H / 2, 8, 8, paint);
            c.restore();
        }
        paint.setShader(null);
        float shine = part(t, 2.1f, WHOLE);
        if (shine > 0 && shine < 1) {
            c.save();
            c.clipPath(panes);
            c.translate(mix(90, 310, shine), 0);
            paint.setColor(0x99FFFFFF);
            c.drawPath(light, paint);
            c.restore();
        }
    }

    private void arm(Canvas c, float x, float turned) {
        c.save();
        c.rotate(turned, x, 190);
        paint.setColor(0xFFFFFFFF);
        paint.setShader(arm);
        c.drawRoundRect(x - 12.5f, 177, x + 12.5f, 263, 12.5f, 12.5f, paint);
        c.restore();
    }
}
