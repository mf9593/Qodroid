package com.pocketnt.app;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.View;

/**
 * Draws the pointer of the virtual mouse itself, in a square of 24 by 24 units, from the shapes
 * Windows names with IDC_ numbers. Each shape has a hot spot, the point that sits on the pointer.
 * The shapes are our own: a dark pointer or a white one with a dark edge, whichever stands out.
 */
final class CursorArt {
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mark = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF oval = new RectF();

    private static final int ARROW = 0, TEXT = 1, CROSS = 2, RESIZE = 3, MOVE = 4, NO = 5, HAND = 6, WAIT = 7, BUSY = 8;
    private static final int DARK = 0xFF111114, WHITE = 0xFFFFFFFF, RED = 0xFFF87171, GREY = 0xFFC4C4CC;

    CursorArt() {
        fill.setStyle(Paint.Style.FILL);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeJoin(Paint.Join.ROUND);
        line.setStrokeCap(Paint.Cap.ROUND);
        mark.setStyle(Paint.Style.STROKE);
        mark.setStrokeCap(Paint.Cap.ROUND);
    }

    /**
     * Draws `shape` (an IDC_ number) with its hot spot at (x, y). `size` is the 24-unit square in
     * pixels, and `press` shrinks the pointer a little while a button is down.
     */
    void draw(Canvas c, int shape, float x, float y, float size, float press) {
        int kind;
        float hx, hy;
        int rotate = 0;
        switch (shape) {
            case 0:
                return;
            case 32513:  // IDC_IBEAM
                kind = TEXT; hx = 12; hy = 12; break;
            case 32514:  // IDC_WAIT
                kind = WAIT; hx = 12; hy = 12; break;
            case 32515:  // IDC_CROSS
                kind = CROSS; hx = 12; hy = 12; break;
            case 32642:  // IDC_SIZENWSE
                kind = RESIZE; rotate = 45; hx = 12; hy = 12; break;
            case 32643:  // IDC_SIZENESW
                kind = RESIZE; rotate = -45; hx = 12; hy = 12; break;
            case 32644:  // IDC_SIZEWE
                kind = RESIZE; hx = 12; hy = 12; break;
            case 32645:  // IDC_SIZENS
                kind = RESIZE; rotate = 90; hx = 12; hy = 12; break;
            case 32646:  // IDC_SIZEALL
                kind = MOVE; hx = 12; hy = 12; break;
            case 32648:  // IDC_NO
                kind = NO; hx = 12; hy = 12; break;
            case 32649:  // IDC_HAND
                kind = HAND; hx = 10.4f; hy = 3.2f; break;
            case 32650:  // IDC_APPSTARTING
                kind = BUSY; hx = 4.4f; hy = 2.2f; break;
            default:  // IDC_ARROW, the help one, and a program's own cursors
                kind = ARROW; hx = 4.4f; hy = 2.2f; break;
        }
        c.save();
        c.translate(x, y);
        c.scale(size / 24f * press, size / 24f * press);
        c.translate(-hx, -hy);
        if (rotate != 0) c.rotate(rotate, 12, 12);
        switch (kind) {
            case TEXT: text(c); break;
            case CROSS: cross(c); break;
            case RESIZE: resize(c); break;
            case MOVE: move(c); break;
            case NO: no(c); break;
            case HAND: hand(c); break;
            case WAIT: ring(c, 12, 12, 7.5f, 2.6f); break;
            case BUSY: arrow(c); ring(c, 22.2f, 7.5f, 4.2f, 1.8f); break;
            default: arrow(c); break;
        }
        c.restore();
    }

    /** Has the view draw again soon while `shape` is one that turns, unless the user wants no animations. */
    static void turn(View view, int shape) {
        if ((shape == 32514 || shape == 32650) && ValueAnimator.areAnimatorsEnabled()) view.postInvalidateDelayed(50);
    }

    private void ring(Canvas c, float x, float y, float r, float width) {
        oval.set(x - r, y - r, x + r, y + r);
        line.setColor(WHITE);
        line.setStrokeWidth(width + 1.65f);
        c.drawOval(oval, line);
        line.setColor(GREY);
        line.setStrokeWidth(width);
        c.drawOval(oval, line);
        line.setColor(DARK);
        c.drawArc(oval, SystemClock.uptimeMillis() % 1200 * 0.3f, 110, false, line);
    }

    private void arrow(Canvas c) {
        path.reset();
        path.moveTo(4.5f, 2f);
        path.lineTo(4.5f, 19.4f);
        path.lineTo(9f, 15.1f);
        path.lineTo(12f, 21.2f);
        path.lineTo(14.5f, 20f);
        path.lineTo(11.6f, 14.1f);
        path.lineTo(17.6f, 14.1f);
        path.close();
        fill.setColor(DARK);
        line.setColor(WHITE);
        line.setStrokeWidth(1.65f);
        c.drawPath(path, fill);
        c.drawPath(path, line);
    }

    /** Lines in white with a dark core, which stand out on anything. */
    private void outlined(Canvas c) {
        line.setColor(WHITE);
        line.setStrokeWidth(3.4f);
        c.drawPath(path, line);
        line.setColor(DARK);
        line.setStrokeWidth(1.5f);
        c.drawPath(path, line);
    }

    private void text(Canvas c) {
        path.reset();
        path.moveTo(8.5f, 4.5f);
        path.lineTo(15.5f, 4.5f);
        path.moveTo(8.5f, 19.5f);
        path.lineTo(15.5f, 19.5f);
        path.moveTo(12f, 4.5f);
        path.lineTo(12f, 19.5f);
        outlined(c);
    }

    private void cross(Canvas c) {
        path.reset();
        path.moveTo(12f, 3.5f);
        path.lineTo(12f, 20.5f);
        path.moveTo(3.5f, 12f);
        path.lineTo(20.5f, 12f);
        outlined(c);
    }

    private void resize(Canvas c) {
        path.reset();
        path.moveTo(2.5f, 12f);
        path.lineTo(7f, 8f);
        path.lineTo(7f, 10.9f);
        path.lineTo(17f, 10.9f);
        path.lineTo(17f, 8f);
        path.lineTo(21.5f, 12f);
        path.lineTo(17f, 16f);
        path.lineTo(17f, 13.1f);
        path.lineTo(7f, 13.1f);
        path.lineTo(7f, 16f);
        path.close();
        darkFill(c, 1.4f);
    }

    private void move(Canvas c) {
        path.reset();
        path.moveTo(12f, 2.5f);
        path.lineTo(15.2f, 5.8f);
        path.lineTo(12.9f, 5.8f);
        path.lineTo(12.9f, 10.8f);
        path.lineTo(18.2f, 10.8f);
        path.lineTo(18.2f, 8.8f);
        path.lineTo(21.5f, 12f);
        path.lineTo(18.2f, 15.2f);
        path.lineTo(18.2f, 13.2f);
        path.lineTo(12.9f, 13.2f);
        path.lineTo(12.9f, 18.2f);
        path.lineTo(15.2f, 18.2f);
        path.lineTo(12f, 21.5f);
        path.lineTo(8.8f, 18.2f);
        path.lineTo(11.1f, 18.2f);
        path.lineTo(11.1f, 13.2f);
        path.lineTo(5.8f, 13.2f);
        path.lineTo(5.8f, 15.2f);
        path.lineTo(2.5f, 12f);
        path.lineTo(5.8f, 8.8f);
        path.lineTo(5.8f, 10.8f);
        path.lineTo(11.1f, 10.8f);
        path.lineTo(11.1f, 5.8f);
        path.lineTo(8.8f, 5.8f);
        path.close();
        darkFill(c, 1.25f);
    }

    private void darkFill(Canvas c, float width) {
        fill.setColor(DARK);
        line.setColor(WHITE);
        line.setStrokeWidth(width);
        c.drawPath(path, fill);
        c.drawPath(path, line);
    }

    private void no(Canvas c) {
        oval.set(4.5f, 4.5f, 19.5f, 19.5f);
        fill.setColor(0xE6111114);
        line.setColor(WHITE);
        line.setStrokeWidth(1.7f);
        c.drawOval(oval, fill);
        c.drawOval(oval, line);
        mark.setColor(RED);
        mark.setStrokeWidth(2f);
        c.drawLine(7.6f, 7.6f, 16.4f, 16.4f, mark);
    }

    private void hand(Canvas c) {
        path.reset();
        path.moveTo(9.1f, 11.2f);
        path.lineTo(9.1f, 4.6f);
        path.cubicTo(9.1f, 3.1f, 11.6f, 3.1f, 11.6f, 4.6f);
        path.lineTo(11.6f, 9.5f);
        path.lineTo(12.1f, 9.5f);
        path.lineTo(12.1f, 4f);
        path.cubicTo(12.1f, 2.5f, 14.6f, 2.5f, 14.6f, 4f);
        path.lineTo(14.6f, 9.5f);
        path.lineTo(15.1f, 9.5f);
        path.lineTo(15.1f, 5f);
        path.cubicTo(15.1f, 3.5f, 17.6f, 3.5f, 17.6f, 5f);
        path.lineTo(17.6f, 10.3f);
        path.lineTo(18.1f, 10.3f);
        path.lineTo(18.1f, 7.1f);
        path.cubicTo(18.1f, 5.6f, 20.5f, 5.6f, 20.5f, 7.1f);
        path.lineTo(20.5f, 14.3f);
        path.cubicTo(20.5f, 18.1f, 18f, 20.6f, 14.4f, 20.6f);
        path.lineTo(12.5f, 20.6f);
        path.cubicTo(10.3f, 20.6f, 8.7f, 19.6f, 7.6f, 17.7f);
        path.lineTo(5.3f, 13.8f);
        path.cubicTo(4.6f, 12.6f, 6.3f, 11.4f, 7.5f, 12.5f);
        path.lineTo(9.1f, 14.4f);
        path.close();
        fill.setColor(WHITE);
        line.setColor(DARK);
        line.setStrokeWidth(1.15f);
        c.drawPath(path, fill);
        c.drawPath(path, line);
        mark.setColor(DARK);
        mark.setStrokeWidth(0.9f);
        c.drawLine(11.9f, 9.7f, 11.9f, 12.2f, mark);
        c.drawLine(14.6f, 9.7f, 14.6f, 12.1f, mark);
        c.drawLine(17.4f, 10.5f, 17.4f, 12.4f, mark);
    }
}
