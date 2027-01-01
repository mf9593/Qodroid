package com.pocketnt.app;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Build;
import android.os.SystemClock;
import android.text.InputType;
import android.view.HapticFeedbackConstants;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.PointerIcon;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;
import android.view.inputmethod.InputMethodSubtype;
import android.widget.OverScroller;

import java.util.Map;
import java.util.TreeMap;
import java.util.function.IntUnaryOperator;

/**
 * Shows the Windows desktop the session host composes and turns touches and keys into
 * its input events. The desktop is letterboxed into the view; touch coordinates are mapped
 * back into desktop pixels.
 *
 * A tap clicks. A finger that moves scrolls, or drags where there is something to take hold of, such
 * as a title bar, which the host tells; after a long press it always drags, and a long press alone is
 * the right button. Two fingers scroll, and zoom. A mouse, a pen and a keyboard work as on a PC. Text
 * an input method is still composing is drawn at the caret; where no caret is known, Windows gets it as it comes.
 */
final class PanelView extends View {
    private Link link;
    private Runnable touched = () -> { };
    private Runnable threeFingerTap = () -> { };
    private final Paint paint = new Paint();
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint padPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private boolean smoothWhenZoomed = true;
    private boolean externalTouchpad;
    private boolean savedMouseBeforeExternal;
    private String externalDisplayLabel = "";
    private int externalDesktopW, externalDesktopH;
    private ExternalOutput externalSync;
    private boolean padTouching;
    private float padRippleX = -1, padRippleY = -1;
    private final RectF padRect = new RectF();
    private final RectF dst = new RectF();
    private final int slop;
    private volatile Bitmap shown;
    private final Rect caret = new Rect(), caretWindow = new Rect();
    private String composing = "";
    private String typed;  // how much of it Windows has already, null where it is drawn here
    private String sent = "";  // what the keyboard has committed where the caret is
    private float unit = 1;  // how many of Windows' pixels one at 96 DPI is
    private final CursorArt cursorArt = new CursorArt();

    PanelView(Context ctx) {
        super(ctx);
        fling = new OverScroller(ctx);
        slop = ViewConfiguration.get(ctx).getScaledTouchSlop();
        mouseMode = ctx.getSharedPreferences("app", Context.MODE_PRIVATE).getBoolean("mouse mode", false);
        setFocusable(true);
        setFocusableInTouchMode(true);
        setBackgroundColor(Color.BLACK);
    }

    /** Input goes to this link from now on, to a Windows of this DPI. */
    void attach(Link l, int dpi) {
        link = l;
        displayDpi(dpi);
    }

    void displayDpi(int dpi) {
        unit = dpi / 96f;
        invalidate();
    }

    private boolean zoomable = true;  // with two fingers
    private boolean threeFingerMenu;  // disabled by default; opt-in via display settings

    void setZoomable(boolean on) {
        zoomable = on;
        if (on || zoom == 1) return;
        zoom = 1;
        panX = panY = 0;
        invalidate();
    }

    void setThreeFingerMenu(boolean on) {
        threeFingerMenu = on;
    }

    /** When true, zoomed or scaled frames use bilinear filtering; 1:1 frames always stay crisp. */
    private boolean stretched;

    /** Whether the picture fills the view also when it has another shape. */
    void setStretched(boolean on) {
        if (stretched == on) return;
        stretched = on;
        invalidate();
    }

    void setSmoothWhenZoomed(boolean smooth) {
        if (smoothWhenZoomed == smooth) return;
        smoothWhenZoomed = smooth;
        invalidate();
    }

    /** Runs on each touch of the desktop. */
    void onTouched(Runnable r) {
        touched = r;
    }

    /** Runs on a quick three-finger tap (shows or hides the menu bar). */
    void onThreeFingerTap(Runnable r) {
        threeFingerTap = r;
    }

    /** Switches the phone view into a dedicated touchpad surface while outputting to an external display. */
    void setExternalTouchpad(boolean on, String displayName, int w, int h, ExternalOutput out) {
        externalSync = on ? out : null;
        externalDisplayLabel = displayName == null ? "" : displayName;
        externalDesktopW = w;
        externalDesktopH = h;
        if (on != externalTouchpad) {
            if (on) {
                savedMouseBeforeExternal = mouseMode;
                zoom = 1;
                panX = panY = 0;
                externalTouchpad = true;
                removeCallbacks(matchKeyboard);
                if (byItself && keyboardWanted) {
                    byItself = false;
                    showKeyboard(false);
                }
                applyMouseMode(true, false);
                syncExternalCursor();
            } else {
                externalTouchpad = false;
                padTouching = false;
                if (out != null) out.onComposing("");
                applyMouseMode(savedMouseBeforeExternal, false);
            }
        } else if (on) {
            syncExternalCursor();
        }
        invalidate();
    }

    boolean isExternalTouchpad() {
        return externalTouchpad;
    }

    private void syncExternalCursor() {
        ExternalOutput out = externalSync;
        if (externalTouchpad && out != null && cursorKnown && cursorX >= 0 && cursorY >= 0) {
            out.updateLocalCursor(cursorX, cursorY, virtualButtons, clickPulseUntil);
        }
    }

    /** Shows this frame; called from the link's thread each time a part of it changed. */
    void show(Bitmap b) {
        shown = b;
        if (!externalTouchpad) postInvalidateOnAnimation();
    }

    void setCaret(Rect r, Rect window) {
        caret.set(r);
        caretWindow.set(window);
        invalidate();
        removeCallbacks(matchKeyboard);
        postDelayed(matchKeyboard, 250);  // it goes and comes as the focus moves
    }

    @Override
    public WindowInsets onApplyWindowInsets(WindowInsets insets) {
        // From this view's own lower edge, which may not be the screen's.
        int below = getLayoutParams() instanceof ViewGroup.MarginLayoutParams ? ((ViewGroup.MarginLayoutParams) getLayoutParams()).bottomMargin : 0;
        keyboardHeight = Math.max(0, Older.keyboard(insets) - below);
        if (keyboardHeight > 0) keyboardHeight += onKeyboard.applyAsInt(keyboardHeight);
        else onKeyboard.applyAsInt(0);
        if (keyboardWanted && shownKeyboard && keyboardHeight == 0) keyboardWanted = byItself = false;  // swiped away
        shownKeyboard = keyboardHeight > 0;
        invalidate();
        return insets;
    }

    /** A program that does not show where its caret is would seem to get nothing until the input method is done. */
    private void compose(String s) {
        if (typed == null && caret.isEmpty() && !s.isEmpty()) typed = "";
        if (typed != null) retype(s);
        composing = s;
        if (s.isEmpty()) typed = null;
        if (externalTouchpad && externalSync != null) externalSync.onComposing(typed == null ? composing : "");
        invalidate();
    }

    /** The input method is done, and this is what came of it. */
    private void composed(String s) {
        if (typed != null) retype(s);
        else type(s);
        composing = "";
        typed = null;
        sent += s;
        if (sent.length() > 400) sent = sent.substring(sent.length() - 200);
        if (externalTouchpad && externalSync != null) externalSync.onComposing("");
        invalidate();
    }

    /**
     * The input method takes up again the last `length` characters that it has committed, to go on with them: after "example." some do so to
     * make "example.com" of it. Windows has them already, and only what changes is typed.
     */
    private boolean again(int length) {
        if (link == null) return false;
        if (!composing.isEmpty()) composed(composing);
        if (length <= 0 || length > sent.length()) return false;
        String s = sent.substring(sent.length() - length);
        for (int i = 0; i < length; i++) if (Character.isWhitespace(s.charAt(i))) return false;
        sent = sent.substring(0, sent.length() - length);
        typed = composing = s;
        return true;
    }

    /** Makes s of what Windows has. */
    private void retype(String s) {
        int same = 0;
        while (same < typed.length() && same < s.length() && typed.charAt(same) == s.charAt(same)) same++;
        if (same > 0 && Character.isHighSurrogate(typed.charAt(same - 1))) same--;
        for (int i = typed.codePointCount(same, typed.length()); i > 0; i--) link.press(8);
        if (same < s.length()) type(s.substring(same));
        typed = s;
    }

    private void type(String s) {
        // Return arrives as "\n" from some keyboards; Windows edits want a key press.
        if (latched != 0 && s.length() == 1 && typeKey(s.charAt(0))) return;
        String[] lines = s.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            if (!lines[i].isEmpty()) link.text(lines[i]);
            if (i < lines.length - 1) link.press(13);
        }
    }

    /** What is being composed belongs where the input is before the touch, which may give it to something else. */
    @Override
    public boolean dispatchTouchEvent(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN && !composing.isEmpty() && link != null) {
            composed(composing);
            getContext().getSystemService(InputMethodManager.class).restartInput(this);
        }
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) sent = "";  // the caret may be elsewhere now
        return super.dispatchTouchEvent(e);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (externalTouchpad) {
            updateDst();
            drawTouchpad(canvas);
            pointerSeen.at(-1e6f, -1e6f);
            return;
        }
        Bitmap b = shown;
        if (b == null || getWidth() <= 0 || getHeight() <= 0) return;
        float scale = updateDst();
        Link.draw(canvas, b, dst, paint);
        if (link != null) link.drawDirect(canvas, dst.left, dst.top, dst.width() / b.getWidth(), dst.height() / b.getHeight(), paint);
        if (!composing.isEmpty() && typed == null) drawComposing(canvas, scale);
        if (ownPointer() && (!pointerHidden || hasPointerCapture())) drawCursor(canvas);
        tellPointer();
    }

    private boolean splitTouchpad, lightPad;

    void touchpadColors(boolean light) {
        lightPad = light;
        invalidate();
    }

    void setSplitTouchpad(boolean split) {
        splitTouchpad = split;
        invalidate();
    }

    private void drawTouchpad(Canvas canvas) {
        int vw = getWidth(), vh = getHeight();
        if (vw <= 0 || vh <= 0) return;
        canvas.drawColor(lightPad ? 0xFFE3EAF1 : 0xFF0A0D12);
        float margin = dp(12);
        float topPad = dp(58);
        float bottomPad = keyboardHeight > 0 ? keyboardHeight + dp(10) : margin;
        if (!splitTouchpad && vh - topPad - bottomPad > dp(48)) {
            padRect.set(margin, topPad, vw - margin, vh - bottomPad);
            float radius = dp(18);
            padPaint.setStyle(Paint.Style.FILL);
            padPaint.setColor(lightPad ? 0xFFFAFAFA : 0xFF1A1A1A);
            canvas.drawRoundRect(padRect, radius, radius, padPaint);
            padPaint.setStyle(Paint.Style.STROKE);
            padPaint.setStrokeWidth(dp(1));
            padPaint.setColor(lightPad ? 0xFFD0D0D0 : 0xFF333333);
            canvas.drawRoundRect(padRect, radius, radius, padPaint);

            float cx = padRect.centerX();
            float cy = padRect.centerY();
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setColor(lightPad ? 0xFF374B60 : 0xCC94A3B8);
            textPaint.setTextSize(dp(14));
            String title = externalDisplayLabel.isEmpty()
                    ? getContext().getString(R.string.pnt_external_touchpad_title)
                    : externalDisplayLabel + (externalDesktopW > 0 && externalDesktopH > 0
                    ? " \u00B7 " + externalDesktopW + " \u00D7 " + externalDesktopH : "");
            canvas.drawText(title, cx, cy - dp(10), textPaint);
            textPaint.setColor(lightPad ? 0xFF53677B : 0x8064748B);
            textPaint.setTextSize(dp(12));
            canvas.drawText(getContext().getString(R.string.pnt_external_touchpad_hint), cx, cy + dp(14), textPaint);
            textPaint.setTextAlign(Paint.Align.LEFT);
        }
        if (padTouching && padRippleX >= 0 && padRippleY >= 0) {
            padPaint.setStyle(Paint.Style.FILL);
            padPaint.setColor(0x283B82F6);
            canvas.drawCircle(padRippleX, padRippleY, dp(28), padPaint);
            padPaint.setStyle(Paint.Style.STROKE);
            padPaint.setStrokeWidth(dp(1.5f));
            padPaint.setColor(0x6660A5FA);
            canvas.drawCircle(padRippleX, padRippleY, dp(28), padPaint);
        }
    }

    /** Fits the frame into the view, with zoom and pan; the same rectangle maps touches to the desktop. */
    private float updateDst() {
        Bitmap b = shown;
        int bw = b != null ? b.getWidth() : externalDesktopW;
        int bh = b != null ? b.getHeight() : externalDesktopH;
        if (bw <= 0 || bh <= 0 || getWidth() <= 0 || getHeight() <= 0) return 0;
        if (externalTouchpad) {
            float scale = Math.min(getWidth() / (float) bw, getHeight() / (float) bh);
            float w = bw * scale, h = bh * scale;
            float left = (getWidth() - w) / 2f, top = (getHeight() - h) / 2f;
            dst.set(left, top, left + w, top + h);
            return scale;
        }
        // With a height of its own the desktop in landscape lies under the keyboard and its key row. Keep
        // its scale, pan and touch mapping, including an explicit height cap.
        boolean upright = portrait();
        int covered = upright || typingHeight == 0 ? keyboardHeight : 0;
        boolean docked = upright && getPaddingBottom() > 0;
        if (docked || (typingHeight > 0 && (typingHeight < 100 || covered > 0))) {
            // Fixed heights stay at the top even as the IME animates. Only Auto tracks its inset.
            int available = desktopHeight(typingHeight);
            if (typingHeight % 100 == 0 && covered > 0)
                available = Math.max(1, Math.min(available, getHeight() - covered));
            float scale = Math.min(getWidth() / (float) bw, available / (float) bh);
            float left = (getWidth() - bw * scale) / 2;
            dst.set(left, 0, left + bw * scale, bh * scale);
            paint.setFilterBitmap(smoothWhenZoomed);
            return scale;
        }
        float scale = zoom * Math.min(getWidth() / (float) bw, getHeight() / (float) bh);
        float w = bw * scale, h = bh * scale;
        if (stretched) {
            w = zoom * getWidth();
            h = zoom * getHeight();
            scale = h / bh;
        }
        float overX = Math.max(0, (w - getWidth()) / 2f), overY = Math.max(0, (h - getHeight()) / 2f);
        panX = Math.max(-overX, Math.min(overX, panX));
        panY = Math.max(-overY, Math.min(overY, panY));
        float left = (getWidth() - w) / 2f + panX, top = (getHeight() - h) / 2f + panY;
        // Above the soft keyboard, enough of the desktop slides up to keep the caret (or taskbar) in sight.
        if (covered > 0) {
            float visibleBottom = getHeight() - covered;
            if (!caret.isEmpty()) {
                float below = top + (caret.bottom + 24 * unit) * scale - visibleBottom;
                if (below > 0) top -= below;
            } else if (top + h > visibleBottom) {
                top = Math.max(0, visibleBottom - h);
            }
        }
        boolean exactOneToOne = Math.abs(scale - 1f) < 0.005f && Math.abs(w / bw - 1f) < 0.005f;
        if (exactOneToOne) {
            float rl = Math.round(left), rt = Math.round(top);
            dst.set(rl, rt, rl + bw, rt + bh);
        } else {
            dst.set(left, top, left + w, top + h);
        }
        paint.setFilterBitmap(!exactOneToOne && smoothWhenZoomed);
        return scale;
    }

    private int pointerSize = 100;

    /** How large the pointer is drawn, in percent. */
    void setPointerSize(int percent) {
        pointerSize = percent;
        invalidate();
    }

    /** The pointer Windows has, drawn where it is on the desktop; our own, since a phone shows none. */
    private void drawCursor(Canvas canvas) {
        Bitmap b = shown;
        if (!cursorKnown || b == null || dst.width() == 0 || dst.height() == 0 || cursorX < 0 || cursorY < 0 || cursorShape == 0) return;
        clampCursor();
        float x = dst.left + cursorX * dst.width() / b.getWidth();
        float y = dst.top + cursorY * dst.height() / b.getHeight();
        if (x < -dp(24) || y < -dp(24) || x > getWidth() + dp(24) || y > getHeight() + dp(24)) return;
        float z = Math.min(1f, Math.max(0f, (zoom - 1f) / 2f));
        float size = dp(26 + 6 * z) * pointerSize / 100;  // as large as Android's own for a mouse, unless the user wants another
        boolean pressed = virtualButtons != 0 || SystemClock.uptimeMillis() < clickPulseUntil;
        cursorArt.draw(canvas, cursorShape, x, y, size, pressed ? 0.9f : 1f);
        CursorArt.turn(this, cursorShape);
    }

    interface PointerSeen {
        /** Where the pointer is drawn, in this view; far away when none is. */
        void at(float x, float y);
    }

    private boolean pointerHidden;

    /** The virtual mouse's pointer is not drawn while nobody touches the screen, as over a video. A real mouse's stays. */
    void hidePointer(boolean on) {
        if (on == pointerHidden) return;
        pointerHidden = on;
        invalidate();
    }

    private PointerSeen pointerSeen = (x, y) -> { };

    void onPointerSeen(PointerSeen p) { pointerSeen = p; }

    private void tellPointer() {
        Bitmap b = shown;
        if (!ownPointer() || !cursorKnown || b == null || cursorX < 0 || cursorY < 0) pointerSeen.at(-1e6f, -1e6f);
        else pointerSeen.at(dst.left + cursorX * dst.width() / b.getWidth(), dst.top + cursorY * dst.height() / b.getHeight());
    }

    /** What the input method composes, underlined at the caret, as Windows shows it inline. */
    private void drawComposing(Canvas canvas, float scale) {
        Rect at = caret.isEmpty() ? new Rect(0, 0, 1, (int) (20 * unit)) : caret;
        textPaint.setTextSize(at.height() * 0.8f * scale);
        Paint.FontMetrics m = textPaint.getFontMetrics();
        float w = textPaint.measureText(composing);
        float x = Math.max(dst.left, Math.min(dst.left + at.left * dst.width() / shown.getWidth(), dst.right - w));
        float top = dst.top + at.top * scale, bottom = dst.top + at.bottom * scale;
        textPaint.setColor(Color.WHITE);
        canvas.drawRect(x, top, x + w, bottom, textPaint);
        textPaint.setColor(Color.BLACK);
        canvas.drawText(composing, x, (top + bottom - m.ascent - m.descent) / 2f, textPaint);
        canvas.drawRect(x, bottom - Math.max(1, scale), x + w, bottom, textPaint);
    }

    private float toDesktopX(float x) {
        Bitmap b = shown;
        if (b == null || dst.width() == 0) return x;
        return (x - dst.left) * b.getWidth() / dst.width();
    }

    private float toDesktopY(float y) {
        Bitmap b = shown;
        if (b == null || dst.height() == 0) return y;
        return (y - dst.top) * b.getHeight() / dst.height();
    }

    // ---- Fingers ----

    private enum Doing { NOTHING, WAITING, SCROLLING, DRAGGING, HELD, TWO, ZOOMING }

    private Doing doing = Doing.NOTHING;
    private float downX, downY;    // where the finger went down, in the view
    private float atX, atY;        // the last place, in the view
    private long downTime, twoDownTime;
    private float zoom = 1, panX, panY;
    private float span, span0;     // between two fingers
    private float leftX, leftY;    // of a scroll, less than a step, in desktop pixels
    private boolean sideways;
    private int kindX = -1, kindY = -1;
    private boolean kindDrags;
    private float tapX, tapY;
    private long tapTime;
    private VelocityTracker speed;
    private final OverScroller fling;
    private float flungX, flungY;
    private final Runnable longPress = this::onLongPress;
    private final Runnable decide = this::decide;

    /** A line of text is about 18 pixels high and scrolls by a third of a notch. */
    private static final float STEP = 4.5f;
    private static final int STEP_WHEEL = 10;  // smooth sub-notch wheel ticks

    void setTouchKind(boolean drags, int x, int y) {
        kindDrags = drags;
        kindX = x;
        kindY = y;
        if (doing == Doing.WAITING && Math.hypot(atX - downX, atY - downY) > slop) decide();
    }

    private void onLongPress() {
        if (doing != Doing.WAITING) return;
        doing = Doing.HELD;
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
    }

    private void press(float x, float y, int buttons) {
        link.pointer((int) toDesktopX(x), (int) toDesktopY(y), buttons);
    }

    private void startDrag() {
        doing = Doing.DRAGGING;
        removeCallbacks(longPress);
        press(downX, downY, 0);
        press(downX, downY, 1);
        press(atX, atY, 1);
    }

    /** The finger has moved: takes hold of what is there, or scrolls. The host knows which. */
    private void decide() {
        removeCallbacks(decide);
        if (doing != Doing.WAITING || link == null) return;
        boolean known = kindX == (int) toDesktopX(downX) && kindY == (int) toDesktopY(downY);
        if (!known && SystemClock.uptimeMillis() - downTime < 200) {
            postDelayed(decide, 30);
            return;
        }
        removeCallbacks(longPress);
        if (known && kindDrags) {
            startDrag();
            return;
        }
        doing = Doing.SCROLLING;
        sideways = Math.abs(atX - downX) > Math.abs(atY - downY);
        leftX = leftY = 0;
        scroll(atX - downX, atY - downY);
    }

    /** Moves the content along with the finger: the wheel turned away moves it down. */
    private void scroll(float dx, float dy) {
        Bitmap b = shown;
        if (b == null || link == null) return;
        updateDst();
        if (dst.width() == 0) return;
        float each = b.getWidth() / dst.width(), step = STEP * unit;
        if (sideways) leftX += dx * each;
        else leftY += dy * each;
        int nx = (int) (leftX / step), ny = (int) (leftY / step);
        leftX -= nx * step;
        leftY -= ny * step;
        if (ny != 0) link.wheel(ny * STEP_WHEEL);
        if (nx != 0) link.wheelSideways(-nx * STEP_WHEEL);
    }

    @Override
    public void computeScroll() {
        if (!fling.computeScrollOffset()) return;
        scroll(fling.getCurrX() - flungX, fling.getCurrY() - flungY);
        flungX = fling.getCurrX();
        flungY = fling.getCurrY();
        postInvalidateOnAnimation();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (link == null) return true;
        if (e.isFromSource(InputDevice.SOURCE_MOUSE)) return onMouse(e);
        if (e.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS) return onPen(e);
        if (mouseMode) {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN && hardwarePointer) {
                hardwarePointer = false;
                invalidate();
            }
            return onTouchMouse(e);
        }
        if (multiActive) return onMultiGesture(e);
        if (e.getActionMasked() == MotionEvent.ACTION_POINTER_DOWN && e.getPointerCount() >= 3) {
            startMultiGesture(e);
            return true;
        }
        float x = e.getX(), y = e.getY();
        // Not only for a finger that comes: it may have come before there was anything to touch.
        if (speed == null) speed = VelocityTracker.obtain();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                requestFocus();
                touched.run();
                fling.forceFinished(true);
                speed.clear();
                speed.addMovement(e);
                downX = atX = x;
                downY = atY = y;
                downTime = SystemClock.uptimeMillis();
                doing = Doing.WAITING;
                press(x, y, 0);  // what is there says what a finger does
                postDelayed(longPress, ViewConfiguration.getLongPressTimeout());
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
                removeCallbacks(longPress);
                removeCallbacks(decide);
                if (doing == Doing.DRAGGING) press(atX, atY, 0);
                if (doing != Doing.SCROLLING) doing = Doing.TWO;
                twoDownTime = e.getEventTime();
                span = span0 = spanOf(e);
                atX = downX = average(e, true);
                atY = downY = average(e, false);
                return true;
            case MotionEvent.ACTION_MOVE:
                speed.addMovement(e);
                if (e.getPointerCount() > 1) {
                    twoFingers(e);
                    return true;
                }
                switch (doing) {
                    case WAITING:
                        atX = x;
                        atY = y;
                        if (Math.hypot(x - downX, y - downY) > slop) decide();
                        return true;
                    case HELD:
                        atX = x;
                        atY = y;
                        if (Math.hypot(x - downX, y - downY) > slop) startDrag();
                        return true;
                    case DRAGGING:
                        press(x, y, 1);
                        break;
                    case SCROLLING:
                        scroll(x - atX, y - atY);
                        break;
                    default:
                        return true;
                }
                atX = x;
                atY = y;
                return true;
            case MotionEvent.ACTION_POINTER_UP:
                if (doing == Doing.TWO && e.getPointerCount() == 2 && e.getEventTime() - twoDownTime < 300)
                    click(downX, downY, 2);  // a tap with two fingers
                if (doing == Doing.SCROLLING && e.getPointerCount() == 2) {
                    // Re-anchor to the remaining finger so scrolling continues smoothly without a jump.
                    int keep = e.getActionIndex() == 0 ? 1 : 0;
                    atX = e.getX(keep);
                    atY = e.getY(keep);
                    speed.clear();
                } else if (doing != Doing.SCROLLING) {
                    doing = Doing.NOTHING;
                }
                return true;
            case MotionEvent.ACTION_UP:
                removeCallbacks(longPress);
                removeCallbacks(decide);
                switch (doing) {
                    case WAITING:
                        tap(x, y);
                        break;
                    case HELD:
                        click(downX, downY, 2);
                        break;
                    case DRAGGING:
                        press(x, y, 1);
                        press(x, y, 0);
                        break;
                    case SCROLLING:
                        speed.computeCurrentVelocity(1000);
                        flungX = flungY = 0;
                        fling.fling(0, 0, sideways ? (int) speed.getXVelocity() : 0, sideways ? 0 : (int) speed.getYVelocity(),
                                -100000, 100000, -100000, 100000);
                        postInvalidateOnAnimation();
                        break;
                    default:
                }
                doing = Doing.NOTHING;
                return true;
            case MotionEvent.ACTION_CANCEL:
                removeCallbacks(longPress);
                removeCallbacks(decide);
                if (doing == Doing.DRAGGING) press(atX, atY, 0);
                doing = Doing.NOTHING;
                return true;
            default:
                return true;
        }
    }

    private void click(float x, float y, int button) {
        link.click((int) toDesktopX(x), (int) toDesktopY(y), button);
    }

    private void tap(float x, float y) {
        long now = SystemClock.uptimeMillis();
        // The second tap of a double click is where the first was.
        if (now - tapTime < 400 && Math.hypot(x - tapX, y - tapY) < slop * 3) {
            x = tapX;
            y = tapY;
        }
        tapX = x;
        tapY = y;
        tapTime = now;
        click(x, y, 1);
        removeCallbacks(matchKeyboard);
        postDelayed(matchKeyboard, 250);
    }

    /** Fingers apart zoom, together they scroll, or move what is zoomed. */
    private void twoFingers(MotionEvent e) {
        if (doing != Doing.TWO && doing != Doing.ZOOMING && doing != Doing.SCROLLING) return;
        float x = average(e, true), y = average(e, false), now = spanOf(e);
        if (doing == Doing.TWO) {
            // Two fingers that scroll are never quite as fast as each other: it is a zoom only where they mostly go apart or together.
            float apart = Math.abs(now - span0), along = (float) Math.hypot(x - downX, y - downY);
            if (zoomable && apart > slop * 2 && apart > along * 1.5f) {
                doing = Doing.ZOOMING;
            } else if (along > slop && (!zoomable || apart <= along * 1.5f)) {
                doing = zoom > 1 ? Doing.ZOOMING : Doing.SCROLLING;
                sideways = Math.abs(x - downX) > Math.abs(y - downY);
                leftX = leftY = 0;
            } else {
                return;
            }
            span = now;
        }
        if (doing == Doing.SCROLLING) {
            scroll(x - atX, y - atY);
        } else {
            float before = zoom;
            zoom = Math.max(1, Math.min(5, zoom * now / Math.max(1, span)));
            if (zoom < 1.05f && now < span) zoom = 1;
            // What is between the fingers stays there.
            float fromX = atX - getWidth() / 2f - panX, fromY = atY - getHeight() / 2f - panY;
            panX = x - getWidth() / 2f - fromX * zoom / before;
            panY = y - getHeight() / 2f - fromY * zoom / before;
            invalidate();
        }
        span = now;
        atX = x;
        atY = y;
    }

    private static float spanOf(MotionEvent e) {
        return e.getPointerCount() < 2 ? 1 : (float) Math.hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1));
    }

    private static float average(MotionEvent e, boolean horizontal) {
        return horizontal ? (e.getX(0) + e.getX(1)) / 2 : (e.getY(0) + e.getY(1)) / 2;
    }

    // ---- Multi-finger Windows touchpad gestures (3- and 4-finger) ----

    private static final int VK_TAB = 0x09, VK_SHIFT = 0x10, VK_MENU = 0x12, VK_LWIN = 0x5B;
    private static final int VK_LEFT = 0x25, VK_UP = 0x26, VK_RIGHT = 0x27, VK_DOWN = 0x28;
    private static final int VK_D = 0x44, VK_S = 0x53, VK_N = 0x4E;

    private boolean multiActive, multiFired, multiMoved;
    private int multiMax;
    private float multiStartX, multiStartY;
    private long multiStartTime;

    private void startMultiGesture(MotionEvent e) {
        removeCallbacks(longPress);
        removeCallbacks(decide);
        if (doing == Doing.DRAGGING) press(atX, atY, 0);
        doing = Doing.NOTHING;
        multiActive = true;
        multiFired = false;
        multiMoved = false;
        multiMax = e.getPointerCount();
        multiStartX = averageAll(e, true);
        multiStartY = averageAll(e, false);
        multiStartTime = SystemClock.uptimeMillis();
    }

    private boolean onMultiGesture(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_POINTER_DOWN:
                if (e.getPointerCount() > multiMax) {
                    multiMax = e.getPointerCount();
                    if (!multiFired) {
                        multiStartX = averageAll(e, true);
                        multiStartY = averageAll(e, false);
                    }
                }
                return true;
            case MotionEvent.ACTION_MOVE: {
                if (multiFired || e.getPointerCount() < 3) return true;
                float dx = averageAll(e, true) - multiStartX;
                float dy = averageAll(e, false) - multiStartY;
                float dist = (float) Math.hypot(dx, dy);
                if (dist > dp(16)) multiMoved = true;
                if (zoom <= 1.05f && dist >= dp(48)) {
                    multiFired = true;
                    boolean horiz = Math.abs(dx) > Math.abs(dy);
                    swipe(multiMax, horiz, horiz ? dx : dy);
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
                if (!multiFired && !multiMoved && SystemClock.uptimeMillis() - multiStartTime < 380) {
                    if (multiMax >= 4) sendChord(VK_LWIN, 0, VK_N);
                    else if (threeFingerMenu) {
                        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                        threeFingerTap.run();
                    } else sendChord(VK_LWIN, 0, VK_S);
                }
                resetMultiGesture();
                return true;
            case MotionEvent.ACTION_CANCEL:
                resetMultiGesture();
                return true;
            default:
                return true;
        }
    }

    /** Three or four fingers went this way, on the screen or on a trackpad. */
    private void swipe(int fingers, boolean sidewards, float way) {
        if (fingers >= 4) {
            if (sidewards) sendChord(VK_LWIN, 0, way < 0 ? VK_LEFT : VK_RIGHT);
            else sendChord(VK_LWIN, 0, way < 0 ? VK_UP : VK_DOWN);
        } else {
            if (sidewards) sendChord(VK_MENU, way < 0 ? VK_SHIFT : 0, VK_TAB);
            else sendChord(VK_LWIN, 0, way < 0 ? VK_TAB : VK_D);
        }
    }

    private void resetMultiGesture() {
        multiActive = false;
        multiFired = false;
        multiMoved = false;
        multiMax = 0;
        doing = Doing.NOTHING;
    }

    private void sendChord(int mod1, int mod2, int vk) {
        if (link == null) return;
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        if (mod1 != 0) link.key(mod1, true);
        if (mod2 != 0) link.key(mod2, true);
        link.key(vk, true);
        link.key(vk, false);
        if (mod2 != 0) link.key(mod2, false);
        if (mod1 != 0) link.key(mod1, false);
    }

    private static float averageAll(MotionEvent e, boolean horizontal) {
        float sum = 0;
        int n = e.getPointerCount();
        for (int i = 0; i < n; i++) sum += horizontal ? e.getX(i) : e.getY(i);
        return sum / Math.max(1, n);
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    // ---- A pen and a mouse ----

    /** A pen points where it is, and presses when it touches. */
    private boolean onPen(MotionEvent e) {
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            requestFocus();
            touched.run();
        }
        if (!hardwarePointer) {
            hardwarePointer = true;
            if (mouseMode) invalidate();
        }
        boolean down = action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE;
        boolean second = (e.getButtonState() & MotionEvent.BUTTON_STYLUS_PRIMARY) != 0;
        press(e.getX(), e.getY(), down ? second ? 2 : 1 : 0);
        if (action == MotionEvent.ACTION_UP) {
            tapX = e.getX();
            tapY = e.getY();
            tapTime = SystemClock.uptimeMillis();
            postDelayed(matchKeyboard, 250);
        }
        return true;
    }

    // Two fingers on a trackpad come as a finger of a mouse that moves with no button down.
    private float padX, padY, padPinch, wheelUp, wheelRight;

    private boolean onTrackpad(MotionEvent e) {
        int action = e.getActionMasked(), fingers = e.getPointerCount();
        boolean moves = action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE;
        if (!moves || e.getButtonState() != 0 || e.getToolType(0) != MotionEvent.TOOL_TYPE_FINGER) return false;
        if (action == MotionEvent.ACTION_DOWN) {
            padPinch = 0;
            fling.forceFinished(true);
        } else if (Build.VERSION.SDK_INT >= 34 && e.getClassification() == MotionEvent.CLASSIFICATION_PINCH) {
            // Windows' own trackpads turn the wheel with Ctrl for this.
            for (int i = 0; i < e.getHistorySize(); i++) pinch(e.getHistoricalAxisValue(MotionEvent.AXIS_GESTURE_PINCH_SCALE_FACTOR, i));
            pinch(e.getAxisValue(MotionEvent.AXIS_GESTURE_PINCH_SCALE_FACTOR));
        } else if (fingers == 1) {
            float dx = e.getX() - padX, dy = e.getY() - padY;
            for (int way = 0; way < 2; way++) {
                sideways = way == 1;
                scroll(dx, dy);
            }
        }
        padX = e.getX();
        padY = e.getY();
        return true;
    }

    private void pinch(float by) {
        if (by <= 0) return;
        padPinch += (float) (Math.log(by) / Math.log(1.1));
        int steps = (int) padPinch;
        if (steps == 0) return;
        padPinch -= steps;
        link.key(0x11, true);
        link.wheel(steps * 120);
        link.key(0x11, false);
    }

    /** A mouse: its buttons are the desktop's, and it is followed while none is down too. */
    private boolean onMouse(MotionEvent e) {
        if (link == null) return true;
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            requestFocus();
            touched.run();
        }
        if (!hardwarePointer) {
            hardwarePointer = true;
            if (mouseMode) invalidate();
        }
        if (action == MotionEvent.ACTION_SCROLL) {
            // Some turn by less than one of these at a time. More than one is Android's doing, which speeds a wheel up for its own
            // lists: Windows' programs go three lines for each, and would go by whole screens.
            wheelUp += Math.max(-1, Math.min(1, e.getAxisValue(MotionEvent.AXIS_VSCROLL))) * 120;
            wheelRight += Math.max(-1, Math.min(1, e.getAxisValue(MotionEvent.AXIS_HSCROLL))) * 120;
            int up = (int) wheelUp, right = (int) wheelRight;
            wheelUp -= up;
            wheelRight -= right;
            if (up != 0) link.wheel(up);
            if (right != 0) link.wheelSideways(right);
            return true;
        }
        if (onTrackpad(e)) return true;
        float dx = toDesktopX(e.getX()), dy = toDesktopY(e.getY());
        int buttons = buttonsOf(e);
        if (externalTouchpad) {
            cursorX = dx;
            cursorY = dy;
            cursorKnown = true;
            virtualButtons = buttons;
            clampCursor();
            syncExternalCursor();
        }
        link.cause = Link.nameOf(e);
        link.pointer((int) dx, (int) dy, buttons);
        return true;
    }

    private static int buttonsOf(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_CANCEL) return 0;
        int pressed = e.getButtonState(), buttons = 0;
        if ((pressed & MotionEvent.BUTTON_PRIMARY) != 0) buttons |= 1;
        if ((pressed & MotionEvent.BUTTON_SECONDARY) != 0) buttons |= 2;
        if ((pressed & MotionEvent.BUTTON_TERTIARY) != 0) buttons |= 4;
        return buttons;
    }

    // ---- A mouse or trackpad that is captured ----
    //
    // Android then keeps nothing for itself: no gestures of its own with three and four fingers, and no edge that the
    // pointer stops at or opens something. A mouse says how far it went, a trackpad where its fingers are.

    private float movedX, movedY;           // how far it went that is not said yet
    private int padMost;                    // fingers since the first came
    private boolean padMoved, padSwiped;
    private float padDownX, padDownY;
    private long padDownTime;

    @Override
    public void onPointerCaptureChange(boolean captured) {
        super.onPointerCaptureChange(captured);
        padMost = 0;
        if (captured) {
            ensureCursor();
        } else if (virtualButtons != 0) {
            virtualButtons = 0;
            sendCursor();
        }
        invalidate();
    }

    @Override
    public boolean onCapturedPointerEvent(MotionEvent e) {
        if (link == null || shown == null) return true;
        ensureCursor();
        link.cause = Link.nameOf(e);
        if (e.isFromSource(InputDevice.SOURCE_TOUCHPAD)) return onCapturedTrackpad(e);
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_SCROLL) return onMouse(e);
        float dx = 0, dy = 0;
        if (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_HOVER_MOVE) {
            // A fast mouse has moved several times since the last event.
            for (int i = 0; i < e.getHistorySize(); i++) {
                dx += e.getHistoricalX(i);
                dy += e.getHistoricalY(i);
            }
            dx += e.getX();
            dy += e.getY();
        }
        moveCaptured(dx, dy, buttonsOf(e));
        return true;
    }

    /** Moves the pointer by this much of the view. */
    private void moveCaptured(float dx, float dy, int buttons) {
        updateDst();
        if (dst.width() == 0 || dst.height() == 0) return;
        dx *= (float) shown.getWidth() / dst.width();
        dy *= (float) shown.getHeight() / dst.height();
        cursorX += dx;
        cursorY += dy;
        clampCursor();
        keepCursorInView();
        virtualButtons = buttons;
        sendMoved(dx, dy);
        invalidate();
    }

    private boolean onCapturedTrackpad(MotionEvent e) {
        int action = e.getActionMasked(), fingers = e.getPointerCount(), buttons = buttonsOf(e);
        // Once across the trackpad is a little more than once across the screen.
        InputDevice.MotionRange across = e.getDevice() == null ? null : e.getDevice().getMotionRange(MotionEvent.AXIS_X, InputDevice.SOURCE_TOUCHPAD);
        float scale = across == null || across.getRange() <= 0 ? 1 : getWidth() * 1.15f / across.getRange();
        float x = averageAll(e, true) * scale, y = averageAll(e, false) * scale;
        switch (action) {
            case MotionEvent.ACTION_DOWN:
                padMost = 0;
                padMoved = padSwiped = false;
                padDownTime = SystemClock.uptimeMillis();
                fling.forceFinished(true);
                requestFocus();
                touched.run();
                // fall through
            case MotionEvent.ACTION_POINTER_DOWN:
                padMost = Math.max(padMost, fingers);
                padDownX = x;
                padDownY = y;
                break;
            case MotionEvent.ACTION_MOVE: {
                float dx = x - padX, dy = y - padY;
                if (Math.hypot(x - padDownX, y - padDownY) > dp(6)) padMoved = true;
                if (buttons != 0 || padMost == 1) {
                    if (padMoved) moveCaptured(dx, dy, buttons);
                } else if (fingers == 2 && padMost == 2) {
                    if (padMoved)
                        for (int way = 0; way < 2; way++) {
                            sideways = way == 1;
                            scroll(dx, dy);
                        }
                } else if (fingers >= 3 && !padSwiped && Math.hypot(x - padDownX, y - padDownY) >= dp(48)) {
                    padSwiped = true;
                    boolean sidewards = Math.abs(x - padDownX) > Math.abs(y - padDownY);
                    swipe(padMost, sidewards, sidewards ? x - padDownX : y - padDownY);
                }
                break;
            }
            case MotionEvent.ACTION_POINTER_UP: {
                // Where the others are, so that the pointer does not jump.
                float sumX = 0, sumY = 0;
                for (int i = 0; i < fingers; i++) {
                    if (i == e.getActionIndex()) continue;
                    sumX += e.getX(i);
                    sumY += e.getY(i);
                }
                x = sumX / (fingers - 1) * scale;
                y = sumY / (fingers - 1) * scale;
                break;
            }
            case MotionEvent.ACTION_UP:
                if (virtualButtons == 0 && buttons == 0 && !padMoved && SystemClock.uptimeMillis() - padDownTime < 250) {
                    if (padMost <= 2) virtualClick(padMost == 2 ? MB_RIGHT : MB_LEFT);
                    else sendChord(VK_LWIN, 0, padMost == 3 ? VK_S : VK_N);
                }
                break;
            default:
        }
        padX = x;
        padY = y;
        if (buttons != virtualButtons) moveCaptured(0, 0, buttons);
        return true;
    }

    @Override
    public boolean onGenericMotionEvent(MotionEvent e) {
        if (e.isFromSource(InputDevice.SOURCE_MOUSE)) return onMouse(e);
        if (link != null && e.isFromSource(InputDevice.SOURCE_STYLUS) && e.getActionMasked() == MotionEvent.ACTION_HOVER_MOVE) {
            if (!hardwarePointer) {
                hardwarePointer = true;
                if (mouseMode) invalidate();
            }
            press(e.getX(), e.getY(), 0);
            return true;
        }
        return super.onGenericMotionEvent(e);
    }

    private int pointer = PointerIcon.TYPE_ARROW;

    /** The desktop has no pointer of its own: Android's takes the shape Windows wants. */
    void setPointerShape(int shape) {
        cursorShape = shape;
        if (ownPointer()) invalidate();
        switch (shape) {
            case 0: pointer = PointerIcon.TYPE_NULL; break;
            case 32513: pointer = PointerIcon.TYPE_TEXT; break;
            case 32514:
            case 32650: pointer = PointerIcon.TYPE_WAIT; break;
            case 32515: pointer = PointerIcon.TYPE_CROSSHAIR; break;
            case 32642: pointer = PointerIcon.TYPE_TOP_LEFT_DIAGONAL_DOUBLE_ARROW; break;
            case 32643: pointer = PointerIcon.TYPE_TOP_RIGHT_DIAGONAL_DOUBLE_ARROW; break;
            case 32644: pointer = PointerIcon.TYPE_HORIZONTAL_DOUBLE_ARROW; break;
            case 32645: pointer = PointerIcon.TYPE_VERTICAL_DOUBLE_ARROW; break;
            case 32646: pointer = PointerIcon.TYPE_ALL_SCROLL; break;
            case 32648: pointer = PointerIcon.TYPE_NO_DROP; break;
            case 32649: pointer = PointerIcon.TYPE_HAND; break;
            case 32651: pointer = PointerIcon.TYPE_HELP; break;
            default: pointer = PointerIcon.TYPE_ARROW;
        }
        setPointerIcon(PointerIcon.getSystemIcon(getContext(), pointer));
    }

    @Override
    public PointerIcon onResolvePointerIcon(MotionEvent e, int index) {
        return PointerIcon.getSystemIcon(getContext(), pointer);
    }

    // ---- The virtual mouse ----
    //
    // With the mouse on, a finger on the desktop is a trackpad for a pointer of our own, drawn
    // over the picture where Windows has it: a tap clicks there, a long press holds the left
    // button to drag, two fingers scroll or zoom, and a tap with two fingers is the right
    // button. A dock at the bottom holds the buttons and the wheel. An outside mouse and a pen
    // still point as themselves.

    private static final int MB_LEFT = 1, MB_RIGHT = 2;
    private static final int M_NONE = 0, M_ONE = 1, M_TWO = 2, M_SCROLL = 3, M_PINCH = 4, M_PAN = 5, M_TWO_DRAG = 6, M_DONE = 7;

    private boolean mouseMode;
    private boolean hardwarePointer;           // a mouse or a pen points
    private int cursorShape = 1;               // Windows' IDC_* number, as the host last told
    private boolean cursorKnown;               // the pointer has been somewhere but the corner
    private float cursorX = -1, cursorY = -1;  // in desktop pixels
    private int virtualButtons;
    private long cursorMovedAt;                // ms when a finger last moved it
    private long lastLocalCursor;              // ms when we last moved the pointer ourselves
    private long clickPulseUntil;
    private boolean mouseTouching;
    private float mouseSpeed;                  // eased finger speed, in dp a millisecond
    private long mouseMoveAt;
    private int mDoing = M_NONE;
    private int mThreeMax;
    private long mTwoDownTime, mThreeDownTime;
    private float mDownX, mDownY, mLastX, mLastY, mSpan, mSpan0;
    private boolean mMoved, mDragHeld, mVbSideways;
    private final Runnable mLongPress = this::onMouseLongPress;
    private final Runnable mTwoLongPress = this::onMouseTwoLongPress;
    private final Runnable unpulse = this::invalidate;
    private Runnable mouseModeChanged = () -> { };

    boolean mouseMode() { return mouseMode; }

    void onMouseMode(Runnable r) { mouseModeChanged = r; }

    void toggleMouse() {
        if (externalTouchpad) return;  // external output always uses touchpad/mouse mode
        applyMouseMode(!mouseMode, true);
    }

    private void applyMouseMode(boolean on, boolean persist) {
        if (on == mouseMode) {
            mouseModeChanged.run();
            return;
        }
        if (!on) releaseVirtualMouse();
        mouseMode = on;
        if (persist) getContext().getSharedPreferences("app", Context.MODE_PRIVATE).edit().putBoolean("mouse mode", on).apply();
        removeCallbacks(longPress);
        removeCallbacks(decide);
        removeCallbacks(mLongPress);
        removeCallbacks(mTwoLongPress);
        resetMultiGesture();
        fling.forceFinished(true);
        doing = Doing.NOTHING;
        mDoing = M_NONE;
        mouseTouching = false;
        if (on) {
            hardwarePointer = false;
            virtualButtons = 0;
            ensureCursor();
            sendCursor();
        }
        mouseModeChanged.run();
        invalidate();
    }

    /** The host says where the pointer is. While our own gesture drives it, its word is a little behind. */
    void setCursor(int x, int y, int buttons) {
        if (x != 0 || y != 0) cursorKnown = true;
        if ((mouseMode || hasPointerCapture()) && (mouseTouching || mDoing != M_NONE || SystemClock.uptimeMillis() - lastLocalCursor < 120)) return;
        cursorX = x;
        cursorY = y;
        clampCursor();
        if (ownPointer()) invalidate();
    }

    /** Whether the pointer is drawn here: Android shows none for a finger, nor for a mouse that is captured. */
    private boolean ownPointer() {
        return hasPointerCapture() || mouseMode && !hardwarePointer;
    }

    private void ensureCursor() {
        Bitmap b = shown;
        if (b == null) return;
        if (!cursorKnown) {
            cursorX = b.getWidth() / 2f;
            cursorY = b.getHeight() / 2f;
            cursorKnown = true;
        }
        clampCursor();
    }

    /** A mouse that goes on at the left or the upper edge gets here with less than 0: that is the edge, not a pointer nobody knows. */
    private void clampCursor() {
        Bitmap b = shown;
        if (b == null || !cursorKnown) return;
        cursorX = Math.max(0, Math.min(b.getWidth() - 1, cursorX));
        cursorY = Math.max(0, Math.min(b.getHeight() - 1, cursorY));
        if (cursorClip == null || cursorClip.isEmpty()) return;
        cursorX = Math.max(cursorClip.left, Math.min(cursorClip.right - 1, cursorX));
        cursorY = Math.max(cursorClip.top, Math.min(cursorClip.bottom - 1, cursorY));
    }

    private Rect cursorClip;  // where the pointer can go, as the host said last

    void setCursorClip(Rect clip) {
        cursorClip = clip;
        clampCursor();
        if (ownPointer()) invalidate();
    }

    private void sendCursor() {
        if (link == null || cursorX < 0 || cursorY < 0) return;
        link.pointer(Math.round(cursorX), Math.round(cursorY), virtualButtons);
        lastLocalCursor = SystemClock.uptimeMillis();
        syncExternalCursor();
    }

    /** The same for a mouse that went this far, in pixels of the screen. */
    private void sendMoved(float dx, float dy) {
        if (link == null || cursorX < 0 || cursorY < 0) return;
        movedX += dx;  // what is less than a pixel counts the next time
        movedY += dy;
        int byX = Math.round(movedX), byY = Math.round(movedY);
        movedX -= byX;
        movedY -= byY;
        link.pointer(Math.round(cursorX), Math.round(cursorY), virtualButtons, byX, byY);
        lastLocalCursor = SystemClock.uptimeMillis();
        syncExternalCursor();
    }

    /** Moves the pointer by a finger's travel in the view; faster fingers go further. */
    private void moveCursorBy(float dx, float dy) {
        Bitmap b = shown;
        if (b == null || link == null) return;
        updateDst();
        if (dst.width() == 0 || dst.height() == 0) return;
        long now = SystemClock.uptimeMillis();
        float travel = (float) Math.hypot(dx, dy);
        if (travel > 0) {
            long gap = mouseMoveAt == 0 ? 0 : now - mouseMoveAt;
            if (gap > 80) mouseSpeed = 0;
            else if (gap > 0) {
                float dt = Math.max(4, Math.min(80, gap));
                float speed = travel / getResources().getDisplayMetrics().density / dt;
                mouseSpeed = mouseSpeed > 0 ? mouseSpeed * 0.55f + speed * 0.45f : speed;
            }
            mouseMoveAt = now;
        } else {
            mouseMoveAt = now;
            mouseSpeed = 0;
        }
        float gain = 1 + 0.6f * smooth((mouseSpeed - 0.35f) / 1.15f);
        float sx = b.getWidth() / dst.width(), sy = b.getHeight() / dst.height();
        cursorX += dx * sx * gain;
        cursorY += dy * sy * gain;
        cursorMovedAt = now;
        clampCursor();
        keepCursorInView();
        sendMoved(dx * sx * gain, dy * sy * gain);
        invalidate();
    }

    private static float smooth(float t) {
        t = Math.max(0, Math.min(1, t));
        return t * t * (3 - 2 * t);
    }

    /** With the desktop zoomed in, the view follows the pointer, as the picture of a remote desktop does. */
    private void keepCursorInView() {
        if (zoom <= 1.01f) return;
        Bitmap b = shown;
        if (b == null) return;
        updateDst();
        if (dst.width() == 0 || dst.height() == 0) return;
        float sx = dst.left + cursorX * dst.width() / b.getWidth();
        float sy = dst.top + cursorY * dst.height() / b.getHeight();
        float margin = Math.min(dp(24), Math.min(getWidth() * 0.12f, getHeight() * 0.12f));
        float right = getWidth() - margin, bottom = Math.max(margin, getHeight() - margin - dp(96));
        float dx = 0, dy = 0;
        if (sx < margin) dx = margin - sx;
        else if (sx > right) dx = right - sx;
        if (sy < margin) dy = margin - sy;
        else if (sy > bottom) dy = bottom - sy;
        if (dx != 0 || dy != 0) {
            panX += dx;
            panY += dy;
            updateDst();
        }
    }

    /** The pointer stays on what of the desktop is visible. */
    private void clampCursorToVisible() {
        Bitmap b = shown;
        if (b == null) return;
        updateDst();
        if (dst.width() == 0 || dst.height() == 0) return;
        float left = Math.max(0, (0 - dst.left) * b.getWidth() / dst.width());
        float right = Math.min(b.getWidth() - 1, (getWidth() - dst.left) * b.getWidth() / dst.width());
        float top = Math.max(0, (0 - dst.top) * b.getHeight() / dst.height());
        float bottom = Math.min(b.getHeight() - 1, (getHeight() - dst.top) * b.getHeight() / dst.height());
        if (right >= left) cursorX = Math.max(left, Math.min(right, cursorX));
        if (bottom >= top) cursorY = Math.max(top, Math.min(bottom, cursorY));
    }

    private void pulseCursor() {
        clickPulseUntil = SystemClock.uptimeMillis() + 55;
        removeCallbacks(unpulse);
        postDelayed(unpulse, 80);
        syncExternalCursor();
        postInvalidateOnAnimation();
    }

    /** Presses a button at the pointer and lets it go. A left click in a field brings the keyboard. */
    private void clickAtCursor(int bit) {
        virtualClick(bit);
        if (bit != MB_LEFT) return;
        Bitmap b = shown;
        if (b != null) {
            updateDst();
            if (dst.width() > 0 && dst.height() > 0) {
                tapX = dst.left + cursorX * dst.width() / b.getWidth();
                tapY = dst.top + cursorY * dst.height() / b.getHeight();
            }
        }
        tapTime = SystemClock.uptimeMillis();
        removeCallbacks(matchKeyboard);
        postDelayed(matchKeyboard, 250);
    }

    private void virtualClick(int bit) {
        ensureCursor();
        pulseCursor();
        int before = virtualButtons;
        virtualButtons = before | bit;
        sendCursor();
        virtualButtons = before;
        sendCursor();
        invalidate();
    }

    /** A button the dock holds down: 1 left, 2 right, 4 middle. */
    void mouseButtonDown(int bit) {
        if (!mouseMode) return;
        ensureCursor();
        virtualButtons |= bit;
        pulseCursor();
        sendCursor();
        invalidate();
    }

    void mouseButtonUp(int bit) {
        if ((virtualButtons & bit) == 0) return;
        virtualButtons &= ~bit;
        sendCursor();
        invalidate();
    }

    /** A finger that holds a dock button and slides: the pointer goes with it, and the button stays down. */
    void mouseDrag(float dx, float dy) {
        if (!mouseMode) return;
        ensureCursor();
        moveCursorBy(dx, dy);
    }

    void clickButton(int bit) {
        if (!mouseMode) return;
        clickAtCursor(bit);
    }

    /** The dock's wheel: dy is how far the finger went down the screen, in view pixels. It turns as a mouse's: pulled down, the page goes on. */
    void dockWheel(float dy) {
        if (!mouseMode) return;
        sideways = false;
        scroll(0, -dy);
    }

    private void releaseVirtualMouse() {
        removeCallbacks(mLongPress);
        removeCallbacks(mTwoLongPress);
        removeCallbacks(clickAfterAll);
        awayAt = 0;
        if (virtualButtons != 0) {
            virtualButtons = 0;
            if (link != null && cursorX >= 0 && cursorY >= 0) {
                link.pointer(Math.round(cursorX), Math.round(cursorY), 0);
                lastLocalCursor = SystemClock.uptimeMillis();
            }
        }
        mDragHeld = false;
        mDoing = M_NONE;
        mouseTouching = false;
        syncExternalCursor();
        invalidate();
    }

    private void onMouseLongPress() {
        if (mDoing != M_ONE || mMoved || mDragHeld) return;
        mDragHeld = true;
        virtualButtons |= MB_LEFT;
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        sendCursor();
        invalidate();
    }

    /** Holding two fingers briefly in pointer mode engages left-button drag for moving windows or files. */
    private void onMouseTwoLongPress() {
        if (mDoing != M_TWO || mMoved || mDragHeld) return;
        mDragHeld = true;
        mDoing = M_TWO_DRAG;
        virtualButtons |= MB_LEFT;
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        sendCursor();
        invalidate();
    }

    private void releaseDrag() {
        if (mDragHeld && (virtualButtons & MB_LEFT) != 0) {
            virtualButtons &= ~MB_LEFT;
            sendCursor();
            invalidate();
        }
        mDragHeld = false;
    }

    /** A finger on the desktop with the mouse on: a trackpad for the pointer. */
    private boolean onTouchMouse(MotionEvent e) {
        if (link == null) return true;
        if (externalTouchpad && multiActive) {
            int act = e.getActionMasked();
            if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                padTouching = false;
                invalidate();
            }
            return onMultiGesture(e);
        }
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                requestFocus();
                touched.run();
                fling.forceFinished(true);
                updateDst();
                ensureCursor();
                mouseTouching = true;
                mouseSpeed = 0;
                mouseMoveAt = 0;
                mDownX = mLastX = e.getX();
                mDownY = mLastY = e.getY();
                if (externalTouchpad) {
                    padTouching = true;
                    padRippleX = e.getX();
                    padRippleY = e.getY();
                }
                mMoved = false;
                mDragHeld = false;
                mDoing = M_ONE;
                sendCursor();
                postDelayed(mLongPress, 480);
                invalidate();
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
                removeCallbacks(mLongPress);
                removeCallbacks(mTwoLongPress);
                if (e.getPointerCount() >= 3) {
                    if (mDragHeld) releaseDrag();
                    if (externalTouchpad) {
                        mDoing = M_NONE;
                        mouseTouching = false;
                        startMultiGesture(e);
                        return true;
                    }
                    mDownX = mLastX = averageAll(e, true);
                    mDownY = mLastY = averageAll(e, false);
                    if (mDoing != M_PAN) {
                        mThreeDownTime = e.getEventTime();
                        mThreeMax = e.getPointerCount();
                        mMoved = false;
                    } else {
                        mThreeMax = Math.max(mThreeMax, e.getPointerCount());
                    }
                    mDoing = M_PAN;
                    return true;
                }
                if (mDoing == M_SCROLL || mDoing == M_TWO_DRAG) {
                    mSpan = mSpan0 = spanOf(e);
                    mLastX = averageAll(e, true);
                    mLastY = averageAll(e, false);
                    return true;
                }
                if (mDragHeld) releaseDrag();
                mSpan = mSpan0 = spanOf(e);
                mDownX = mLastX = averageAll(e, true);
                mDownY = mLastY = averageAll(e, false);
                mTwoDownTime = e.getEventTime();
                mMoved = false;
                mDoing = M_TWO;
                postDelayed(mTwoLongPress, 320);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (externalTouchpad) {
                    padRippleX = averageAll(e, true);
                    padRippleY = averageAll(e, false);
                }
                if (mDoing == M_PAN || e.getPointerCount() >= 3) {
                    panMouse(e);
                    return true;
                }
                if (mDoing == M_TWO_DRAG) {
                    float x = e.getPointerCount() > 1 ? averageAll(e, true) : e.getX();
                    float y = e.getPointerCount() > 1 ? averageAll(e, false) : e.getY();
                    float dx = x - mLastX, dy = y - mLastY;
                    if (dx != 0 || dy != 0) moveCursorBy(dx, dy);
                    mLastX = x;
                    mLastY = y;
                    if (externalTouchpad) invalidate();
                    return true;
                }
                if (e.getPointerCount() > 1) {
                    twoFingersMouse(e);
                    return true;
                }
                if (mDoing == M_SCROLL) {
                    float x = e.getX(), y = e.getY();
                    sideways = mVbSideways;
                    scroll(x - mLastX, y - mLastY);
                    mLastX = x;
                    mLastY = y;
                    if (externalTouchpad) invalidate();
                    return true;
                }
                if (mDoing == M_ONE) {
                    float x = e.getX(), y = e.getY();
                    float dx = x - mLastX, dy = y - mLastY;
                    if (!mMoved && Math.hypot(x - mDownX, y - mDownY) > dp(3)) {
                        mMoved = true;
                        removeCallbacks(mLongPress);
                        if (awayAt != 0) {  // a tap still waits: it is for where the pointer was
                            removeCallbacks(clickAfterAll);
                            clickAfterAll.run();
                        }
                        dx = x - mDownX;
                        dy = y - mDownY;
                    }
                    if (mMoved && (dx != 0 || dy != 0)) moveCursorBy(dx, dy);
                    mLastX = x;
                    mLastY = y;
                }
                if (externalTouchpad) invalidate();
                return true;
            case MotionEvent.ACTION_POINTER_UP:
                removeCallbacks(mTwoLongPress);
                if (mDoing == M_TWO && !mMoved && e.getPointerCount() == 2 && e.getEventTime() - mTwoDownTime < 350)
                    clickAtCursor(MB_RIGHT);
                if ((mDoing == M_SCROLL || mDoing == M_TWO_DRAG) && e.getPointerCount() == 2) {
                    int keep = e.getActionIndex() == 0 ? 1 : 0;
                    mLastX = e.getX(keep);
                    mLastY = e.getY(keep);
                    return true;
                }
                if (mDoing == M_PAN && !mMoved && mThreeMax == 3 && e.getEventTime() - mThreeDownTime < 380) {
                    if (threeFingerMenu) {
                        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                        threeFingerTap.run();
                    }
                    mDoing = M_DONE;
                    return true;
                }
                if (mDoing == M_PINCH || mDoing == M_PAN) {
                    // What is visible changed: keep the pointer on it.
                    clampCursorToVisible();
                    sendCursor();
                    invalidate();
                }
                mDoing = M_DONE;
                return true;
            case MotionEvent.ACTION_UP:
                removeCallbacks(mLongPress);
                removeCallbacks(mTwoLongPress);
                if (mDoing == M_ONE) {
                    if (mMoved || mDragHeld) releaseDrag();
                    else tapMouse(e.getX(), e.getY(), e.getEventTime());
                } else if (mDragHeld) {
                    releaseDrag();
                }
                mDoing = M_NONE;
                mThreeMax = 0;
                mDragHeld = false;
                mouseTouching = false;
                if (externalTouchpad) {
                    padTouching = false;
                    invalidate();
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
                removeCallbacks(mLongPress);
                removeCallbacks(mTwoLongPress);
                releaseDrag();
                mDoing = M_NONE;
                mThreeMax = 0;
                mDragHeld = false;
                mouseTouching = false;
                if (externalTouchpad) {
                    padTouching = false;
                    invalidate();
                }
                return true;
            default:
                return true;
        }
    }

    // Two taps away from a pointer that has been left alone open what is under the finger. Its first tap waits for the second, so that
    // nothing is clicked at the pointer; right after the pointer was moved, taps are for what it points at.
    private float awayX, awayY;
    private long awayAt;
    private final Runnable clickAfterAll = () -> {
        awayAt = 0;
        clickAtCursor(MB_LEFT);
    };

    private void tapMouse(float x, float y, long now) {
        if (externalTouchpad) {
            clickAtCursor(MB_LEFT);
            return;
        }
        if (awayAt != 0 && Math.hypot(x - awayX, y - awayY) < dp(40)) {
            awayAt = 0;
            removeCallbacks(clickAfterAll);
            cursorX = toDesktopX(x);
            cursorY = toDesktopY(y);
            clampCursor();
            cursorMovedAt = SystemClock.uptimeMillis();
            sendCursor();
            clickAtCursor(MB_LEFT);
            clickAtCursor(MB_LEFT);
            return;
        }
        awayAt = 0;
        Bitmap b = shown;
        boolean away = false;
        if (b != null && dst.width() > 0 && SystemClock.uptimeMillis() - cursorMovedAt > 2000) {
            float atX = dst.left + cursorX * dst.width() / b.getWidth(), atY = dst.top + cursorY * dst.height() / b.getHeight();
            away = Math.hypot(x - atX, y - atY) > dp(64);
        }
        if (!away) {
            clickAtCursor(MB_LEFT);
            return;
        }
        awayX = x;
        awayY = y;
        awayAt = now;
        postDelayed(clickAfterAll, 300);
    }

    /** Two fingers: apart they zoom the desktop in the view, together they turn the wheel. */
    private void twoFingersMouse(MotionEvent e) {
        float x = averageAll(e, true), y = averageAll(e, false), now = spanOf(e);
        if (mDoing == M_TWO) {
            float spread = Math.abs(now - mSpan0);
            float travel = (float) Math.hypot(x - mDownX, y - mDownY);
            if (Math.max(spread, travel) < dp(12)) return;
            removeCallbacks(mTwoLongPress);
            mMoved = true;
            if (!zoomable && travel < dp(12)) return;
            if (!externalTouchpad && zoomable && spread >= travel * 0.7f && spread >= dp(10)) {
                mDoing = M_PINCH;
            } else {
                mDoing = M_SCROLL;
                mVbSideways = Math.abs(x - mDownX) > Math.abs(y - mDownY);
                leftX = leftY = 0;
            }
            mSpan = now;
        }
        if (mDoing == M_SCROLL) {
            sideways = mVbSideways;
            scroll(x - mLastX, y - mLastY);
        } else if (mDoing == M_PINCH) {
            float before = zoom;
            zoom = Math.max(1, Math.min(5, zoom * now / Math.max(1, mSpan)));
            if (zoom < 1.05f && now < mSpan) zoom = 1;
            // What is between the fingers stays there.
            float fromX = mLastX - getWidth() / 2f - panX, fromY = mLastY - getHeight() / 2f - panY;
            panX = x - getWidth() / 2f - fromX * zoom / before;
            panY = y - getHeight() / 2f - fromY * zoom / before;
            updateDst();
            clampCursorToVisible();
            invalidate();
        }
        mSpan = now;
        mLastX = x;
        mLastY = y;
    }

    /** Three fingers move a zoomed desktop about in the view. */
    private void panMouse(MotionEvent e) {
        float x = averageAll(e, true), y = averageAll(e, false);
        if (mDoing != M_PAN) {
            mDoing = M_PAN;
            mDownX = mLastX = x;
            mDownY = mLastY = y;
            mThreeDownTime = e.getEventTime();
            mThreeMax = e.getPointerCount();
            mMoved = false;
            return;
        }
        if (!mMoved && Math.hypot(x - mDownX, y - mDownY) > dp(12)) mMoved = true;
        float dx = x - mLastX, dy = y - mLastY;
        if (mMoved && zoom > 1.01f && (dx != 0 || dy != 0)) {
            panX += dx;
            panY += dy;
            updateDst();
            clampCursorToVisible();
            invalidate();
        }
        mLastX = x;
        mLastY = y;
    }

    // ---- Keyboard ----

    private boolean keyboardWanted, shownKeyboard;
    private int keyboardHeight;
    private int typingHeight;

    private boolean portrait() {
        return getResources().getConfiguration().orientation == Configuration.ORIENTATION_PORTRAIT;
    }

    // Ignore any pending portrait padding during a turn to landscape. IME
    // insets are transient and never change the resolution Windows sees.
    int desktopHeight(int percent) {
        if (percent % 100 == 0) return portrait() ? Math.max(1, getHeight() - getPaddingBottom()) : getHeight();
        return Math.max(1, getHeight() * percent / 100);
    }

    /** A percentage of the panel in the current orientation. Zero keeps the usual pan to the caret. */
    void typingHeight(int percent) {
        typingHeight = Math.max(0, Math.min(100, percent));
        invalidate();
    }

    private boolean byItself;  // it came up for a text field, and goes with it
    private boolean onlyAsked;
    private final Runnable matchKeyboard = this::matchKeyboard;
    private IntUnaryOperator onKeyboard = h -> 0;

    /** Called with the keyboard's height, 0 without one: says how much more is covered above it. */
    void onKeyboard(IntUnaryOperator r) {
        onKeyboard = r;
    }

    /** With a button for the keyboard on the screen it comes and goes only as the user asks. */
    void keyboardOnlyAsked(boolean on) {
        onlyAsked = on;
    }

    private java.util.function.BooleanSupplier builtIn = () -> false;

    void onBuiltInKeyboard(java.util.function.BooleanSupplier action) {
        builtIn = action;
    }

    void toggleKeyboard() {
        if (!keyboardWanted && builtIn.getAsBoolean()) return;
        byItself = false;
        showKeyboard(!keyboardWanted);
    }

    void showKeyboard(boolean show) {
        InputMethodManager imm = getContext().getSystemService(InputMethodManager.class);
        keyboardWanted = show;
        if (show) {
            requestFocus();
            imm.restartInput(this);
            imm.showSoftInput(this, 0);
        } else {
            imm.hideSoftInputFromWindow(getWindowToken(), 0);
        }
    }

    /** The keyboard comes up when the user has touched a text field, and goes when it loses the caret. */
    private void matchKeyboard() {
        Configuration c = getResources().getConfiguration();
        boolean keys = c.keyboard == Configuration.KEYBOARD_QWERTY && c.hardKeyboardHidden == Configuration.HARDKEYBOARDHIDDEN_NO;
        composeKeys(keys && !externalTouchpad && !keysForWindows && !caret.isEmpty() && composes());
        if (onlyAsked || externalTouchpad || keys) return;
        if (caret.isEmpty()) {
            if (byItself && keyboardWanted) showKeyboard(false);
            byItself = false;
        } else if (!keyboardWanted && SystemClock.uptimeMillis() - tapTime < 2500
                && caretWindow.contains((int) toDesktopX(tapX), (int) toDesktopY(tapY))) {
            byItself = true;
            tapTime = 0;
            showKeyboard(true);
        }
    }

    private boolean keysForWindows;  // no letter of a keyboard with keys goes to Android's input method

    void keysForWindows(boolean on) {
        keysForWindows = on;
        matchKeyboard();
    }

    static boolean hasKeyboard() {
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice d = InputDevice.getDevice(id);
            if (d != null && !d.isVirtual() && d.getKeyboardType() == InputDevice.KEYBOARD_TYPE_ALPHABETIC) return true;
        }
        return false;
    }

    private boolean composingKeys;  // the letters of a keyboard with keys go to the input method first, and none is on the screen

    private void composeKeys(boolean on) {
        if (composingKeys == on) return;
        if (!on && !composing.isEmpty() && link != null) composed(composing);
        composingKeys = on;
        if (!keyboardWanted) getContext().getSystemService(InputMethodManager.class).restartInput(this);
    }

    /** Whether the input method makes characters of several letters. Those that do not say their language may. */
    private boolean composes() {
        InputMethodSubtype s = getContext().getSystemService(InputMethodManager.class).getCurrentInputMethodSubtype();
        String tag = s == null ? "" : s.getLanguageTag().isEmpty() ? s.getLocale() : s.getLanguageTag();
        return tag.isEmpty() || tag.matches("(?i)(zh|cmn|yue|wuu|nan|hak|bo|ii|ug|ja|ko|vi|th|km|lo|my|am|ti|si|hi|bn|mr|ne|gu|pa|ta|te|kn|ml|or|as|sa|ur)([-_].*)?");
    }

    /** Without a wish for the keyboard a tap on the desktop is only a click. */
    @Override
    public boolean onCheckIsTextEditor() {
        return keyboardWanted || composingKeys;
    }

    @Override
    public InputConnection onCreateInputConnection(EditorInfo out) {
        if (!keyboardWanted && !composingKeys) return null;
        out.inputType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
        out.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN | EditorInfo.IME_FLAG_NO_EXTRACT_UI
                | EditorInfo.IME_ACTION_NONE;
        sent = "";
        return new BaseInputConnection(this, false) {
            // What the keyboard composes (pinyin, word suggestions) is drawn at the caret
            // and sent once the keyboard commits it; without a caret it is sent at once.
            @Override
            public boolean setComposingText(CharSequence text, int newCursorPosition) {
                compose(text.toString());
                return true;
            }

            @Override
            public boolean finishComposingText() {
                if (!composing.isEmpty()) composed(composing);
                return true;
            }

            @Override
            public boolean setComposingRegion(int start, int end) {
                return again(Math.abs(end - start));
            }

            @Override
            public boolean commitText(CharSequence text, int newCursorPosition) {
                composed(text.toString());
                return true;
            }

            @Override
            public boolean deleteSurroundingText(int before, int after) {
                // The preedit is drawn locally. Surrounding text belongs to Windows.
                if (before < 0 || after < 0 || link == null) return false;
                sent = after > 0 ? "" : sent.substring(0, Math.max(0, sent.length() - before));
                for (int i = 0; i < before; i++) link.press(8);
                for (int i = 0; i < after; i++) link.press(46);
                return true;
            }

            @Override
            public boolean sendKeyEvent(KeyEvent event) {
                if (event.getAction() == KeyEvent.ACTION_DOWN) {
                    int c = event.getUnicodeChar();
                    if (event.getKeyCode() == KeyEvent.KEYCODE_DEL) sent = sent.substring(0, Math.max(0, sent.length() - 1));
                    else if (c > 32) sent += new String(Character.toChars(c));
                    else if (!KeyEvent.isModifierKey(event.getKeyCode())) sent = "";
                }
                if (event.getAction() == KeyEvent.ACTION_DOWN) PanelView.this.onKeyDown(event.getKeyCode(), event);
                if (event.getAction() == KeyEvent.ACTION_UP) PanelView.this.onKeyUp(event.getKeyCode(), event);
                return true;
            }
        };
    }

    private final Map<Integer, Integer> held = new TreeMap<>();  // Android's code and the key that is down

    /** Whether it comes from a keyboard with letters that is a thing of its own, not from one on the screen. */
    static boolean fromKeyboard(KeyEvent e) {
        InputDevice d = e.getDevice();
        return d != null && !d.isVirtual() && d.getKeyboardType() == InputDevice.KEYBOARD_TYPE_ALPHABETIC;
    }

    private static boolean commandHeld(KeyEvent e) {
        return e.isCtrlPressed() || e.isMetaPressed() || e.isAltPressed();
    }

    /** Leave physical Ctrl+Space, Meta+Space and Alt+Space to Android, including the IME. */
    static boolean layoutSwitchChord(KeyEvent e) {
        return e.getKeyCode() == KeyEvent.KEYCODE_SPACE && commandHeld(e) && fromKeyboard(e);
    }

    /** Take hardware modifiers in either order, even during composition. Give the IME ordinary text when it is open. */
    @Override
    public boolean onKeyPreIme(int keyCode, KeyEvent event) {
        if (link == null || !fromKeyboard(event) || event.isSystem()) return super.onKeyPreIme(keyCode, event);
        final boolean first = (keyboardWanted || composingKeys) && !keysForWindows && composes();  // the input method has the first look
        final boolean shift = keyCode == KeyEvent.KEYCODE_SHIFT_LEFT || keyCode == KeyEvent.KEYCODE_SHIFT_RIGHT;
        // Shift is for both: a tap of it alone switches many input methods between two scripts.
        if (event.getAction() == KeyEvent.ACTION_UP) return held.containsKey(keyCode) && onKeyUp(keyCode, event) && !(shift && first);
        if (keyCode == KeyEvent.KEYCODE_SPACE && event.isCtrlPressed() && event.isAltPressed()) {
            if (event.getRepeatCount() == 0) {
                link.key(0, true);
                toggleKeyboard();
            }
            return true;
        }
        if (layoutSwitchChord(event)) {
            link.key(0, true);  // cancel a tap of Alt or a pending Windows chord even if the IME takes Space
            removeCallbacks(matchKeyboard);
            postDelayed(matchKeyboard, 500);  // the next one may be of another kind
            return false;
        }
        // Either key can come first. If the IME takes Shift, Windows only sees Alt or Ctrl.
        if (shift) return onKeyDown(keyCode, event) && !first;
        if (keyCode == KeyEvent.KEYCODE_ALT_LEFT || keyCode == KeyEvent.KEYCODE_ALT_RIGHT
                || keyCode == KeyEvent.KEYCODE_CTRL_LEFT || keyCode == KeyEvent.KEYCODE_CTRL_RIGHT)
            return onKeyDown(keyCode, event);
        if (!composing.isEmpty() || virtualKey(keyCode) == 0) return false;
        // Some show what they compose in a window of their own and do not tell: Backspace, Esc and the arrows may be for that.
        // What they do not want comes to onKeyDown.
        if (first && !commandHeld(event) && (keyCode == KeyEvent.KEYCODE_DEL || keyCode == KeyEvent.KEYCODE_ESCAPE || keyCode == KeyEvent.KEYCODE_ENTER
                || (keyCode >= KeyEvent.KEYCODE_DPAD_UP && keyCode <= KeyEvent.KEYCODE_DPAD_RIGHT)
                || keyCode == KeyEvent.KEYCODE_PAGE_UP || keyCode == KeyEvent.KEYCODE_PAGE_DOWN)) return false;
        if ((keyboardWanted || composingKeys) && !keysForWindows && !commandHeld(event)
                && (keyCode == KeyEvent.KEYCODE_SPACE || keyCode == KeyEvent.KEYCODE_CAPS_LOCK || event.getUnicodeChar() != 0))
            return false;
        return onKeyDown(keyCode, event);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (link == null) return super.onKeyDown(keyCode, event);
        // Shift, which Windows has already when the input method lets it through.
        if (fromKeyboard(event) && event.getRepeatCount() == 0 && held.containsKey(keyCode)
                && (keyCode == KeyEvent.KEYCODE_SHIFT_LEFT || keyCode == KeyEvent.KEYCODE_SHIFT_RIGHT)) return true;
        if (handleKeyDown(link, held, keyCode, event)) return true;
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (link != null && handleKeyUp(link, held, keyCode)) return true;
        return super.onKeyUp(keyCode, event);
    }

    static boolean handleKeyDown(Link link, Map<Integer, Integer> held, int keyCode, KeyEvent event) {
        // Without Num Lock these are arrows and the like: Android sends those when nobody takes the digits.
        if (keyCode >= KeyEvent.KEYCODE_NUMPAD_0 && keyCode <= KeyEvent.KEYCODE_NUMPAD_DOT && keyCode != KeyEvent.KEYCODE_NUMPAD_DIVIDE
                && keyCode != KeyEvent.KEYCODE_NUMPAD_MULTIPLY && keyCode != KeyEvent.KEYCODE_NUMPAD_SUBTRACT
                && keyCode != KeyEvent.KEYCODE_NUMPAD_ADD && !event.isNumLockOn()) return false;
        // Android handles Ctrl+Space as an unhandled key. Leave Space out of Windows and let Android see it.
        if (layoutSwitchChord(event)) return false;
        int vk = virtualKey(keyCode);
        // Right Alt can supply an AltGr character on the default layout.
        boolean command = event.isCtrlPressed() || event.isMetaPressed()
                || (event.getMetaState() & KeyEvent.META_ALT_LEFT_ON) != 0;
        int ch = event.getUnicodeChar();
        if (ch > 0 && !command && (vk == 0 || ch > 0xFFFF)) {
            link.text(new String(Character.toChars(ch)));
            return true;
        }
        if (vk == 0) return false;
        held.put(keyCode, vk);
        link.key(vk, true, ch > 0 && !command && usCharacter(keyCode, false) != 0 ? ch : 0);
        return true;
    }

    static boolean handleKeyUp(Link link, Map<Integer, Integer> held, int keyCode) {
        Integer vk = held.remove(keyCode);
        if (vk == null) return false;
        link.key(vk, false);
        return true;
    }

    // ---- Keys that the soft keyboard has not (KeyRow, WinKeyboard) ----

    static final int SHIFT = 1, CTRL = 2, ALT = 4, WIN = 8;
    private int latched;  // held for the next key
    private final java.util.List<Runnable> latchedListeners = new java.util.ArrayList<>();

    void onLatched(Runnable r) {
        latchedListeners.add(r);
    }

    private void notifyLatched() {
        for (Runnable r : latchedListeners) r.run();
    }

    int latched() {
        return latched;
    }

    void softText(String text) {
        if (link != null) link.text(text);
    }

    void latch(int which) {
        latched ^= which;
        notifyLatched();
    }

    /**
     * A key of the Windows-style screen keyboard: its virtual-key code, the character it types on a
     * US layout (0 for keys that are not characters), and whether Shift is held for it. Ctrl, Alt and
     * Win latched from KeyRow or the screen keyboard go with it, and the latches are used up.
     */
    void keyPress(int vk, int ch, boolean shift) {
        if (link == null) return;
        boolean ctrl = (latched & CTRL) != 0, alt = (latched & ALT) != 0, win = (latched & WIN) != 0;
        boolean sh = shift || (latched & SHIFT) != 0;
        if (ctrl) link.key(0x11, true);
        if (alt) link.key(0x12, true);
        if (win) link.key(0x5B, true);
        if (sh) link.key(0x10, true);
        // The character goes along when no Ctrl or Alt is down, so a layout other than Windows' own cannot change it.
        if (ch != 0 && !ctrl && !alt) link.key(vk, true, ch);
        else link.key(vk, true);
        link.key(vk, false);
        if (sh) link.key(0x10, false);
        if (win) link.key(0x5B, false);
        if (alt) link.key(0x12, false);
        if (ctrl) link.key(0x11, false);
        if (latched != 0) {
            latched = 0;
            notifyLatched();
        }
    }

    /** A key that lies on the desktop (ScreenKeys) goes down or up. */
    void screenKey(int vk, boolean down) {
        if (link != null) link.key(vk, down);
    }

    /** Presses a key with what is held for it. */
    void press(int vk) {
        if (link == null) return;
        int[][] all = {{CTRL, 0x11}, {ALT, 0x12}, {SHIFT, 0x10}, {WIN, 0x5B}};
        for (int[] m : all) if ((latched & m[0]) != 0) link.key(m[1], true);
        link.press(vk);
        for (int[] m : all) if ((latched & m[0]) != 0) link.key(m[1], false);
        if (latched != 0) {
            latched = 0;
            notifyLatched();
        }
    }

    /** Presses a key with a modifier and whatever the row latched for it, once. */
    void combo(int modVk, int vk) {
        if (link == null) return;
        int[][] all = {{CTRL, 0x11}, {ALT, 0x12}, {SHIFT, 0x10}, {WIN, 0x5B}};
        boolean[] down = new boolean[all.length];
        for (int i = 0; i < all.length; i++)
            if ((latched & all[i][0]) != 0 || all[i][1] == modVk) {
                down[i] = true;
                link.key(all[i][1], true);
            }
        link.press(vk);
        for (int i = 0; i < all.length; i++) if (down[i]) link.key(all[i][1], false);
        if (latched != 0) {
            latched = 0;
            notifyLatched();
        }
    }

    /** Types a character as the key that has it, so that it can go with Ctrl and the like. */
    private boolean typeKey(char c) {
        int vk = 0;
        if (Character.toUpperCase(c) >= 'A' && Character.toUpperCase(c) <= 'Z') vk = Character.toUpperCase(c);
        else if (c >= '0' && c <= '9') vk = c;
        else if (c == ' ') vk = 0x20;
        else if (c == '\n') vk = 0x0D;
        else if (PLAIN.indexOf(c) >= 0) vk = MARK_KEYS[PLAIN.indexOf(c)];
        if (vk == 0) return false;
        press(vk);
        return true;
    }

    /** The window lost the focus: what was held will not be seen going up. */
    void releaseKeys() {
        for (int vk : held.values()) link.key(vk, false);
        held.clear();
        releaseVirtualMouse();
    }

    private static final String PLAIN = ",./;'[]\\-=`", SHIFTED = "<>?:\"{}|_+~";
    private static final int[] MARKS = {
        KeyEvent.KEYCODE_COMMA, KeyEvent.KEYCODE_PERIOD, KeyEvent.KEYCODE_SLASH, KeyEvent.KEYCODE_SEMICOLON,
        KeyEvent.KEYCODE_APOSTROPHE, KeyEvent.KEYCODE_LEFT_BRACKET, KeyEvent.KEYCODE_RIGHT_BRACKET,
        KeyEvent.KEYCODE_BACKSLASH, KeyEvent.KEYCODE_MINUS, KeyEvent.KEYCODE_EQUALS, KeyEvent.KEYCODE_GRAVE,
    };
    private static final int[] MARK_KEYS = {0xBC, 0xBE, 0xBF, 0xBA, 0xDE, 0xDB, 0xDD, 0xDC, 0xBD, 0xBB, 0xC0};

    /** What a key types on a US keyboard, 0 for keys that are not characters. */
    private static int usCharacter(int keyCode, boolean shift) {
        if (keyCode >= KeyEvent.KEYCODE_A && keyCode <= KeyEvent.KEYCODE_Z)
            return (shift ? 'A' : 'a') + keyCode - KeyEvent.KEYCODE_A;
        if (keyCode >= KeyEvent.KEYCODE_0 && keyCode <= KeyEvent.KEYCODE_9)
            return (shift ? ")!@#$%^&*(" : "0123456789").charAt(keyCode - KeyEvent.KEYCODE_0);
        if (keyCode == KeyEvent.KEYCODE_SPACE) return ' ';
        for (int i = 0; i < MARKS.length; i++)
            if (MARKS[i] == keyCode) return (shift ? SHIFTED : PLAIN).charAt(i);
        return 0;
    }

    /** Windows' code of a key, 0 if it has none here. */
    private static int virtualKey(int keyCode) {
        if (keyCode >= KeyEvent.KEYCODE_A && keyCode <= KeyEvent.KEYCODE_Z) return 'A' + keyCode - KeyEvent.KEYCODE_A;
        if (keyCode >= KeyEvent.KEYCODE_0 && keyCode <= KeyEvent.KEYCODE_9) return '0' + keyCode - KeyEvent.KEYCODE_0;
        if (keyCode >= KeyEvent.KEYCODE_F1 && keyCode <= KeyEvent.KEYCODE_F12) return 0x70 + keyCode - KeyEvent.KEYCODE_F1;
        if (keyCode >= KeyEvent.KEYCODE_NUMPAD_0 && keyCode <= KeyEvent.KEYCODE_NUMPAD_9) return 0x60 + keyCode - KeyEvent.KEYCODE_NUMPAD_0;
        for (int i = 0; i < MARKS.length; i++)
            if (MARKS[i] == keyCode) return MARK_KEYS[i];
        switch (keyCode) {
            case KeyEvent.KEYCODE_DEL: return 0x08;
            case KeyEvent.KEYCODE_TAB: return 0x09;
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_ENTER: return 0x0D;
            case KeyEvent.KEYCODE_SHIFT_LEFT: return 0xA0;
            case KeyEvent.KEYCODE_SHIFT_RIGHT: return 0xA1;
            case KeyEvent.KEYCODE_CTRL_LEFT: return 0xA2;
            case KeyEvent.KEYCODE_CTRL_RIGHT: return 0xA3;
            case KeyEvent.KEYCODE_ALT_LEFT: return 0x12;
            case KeyEvent.KEYCODE_ALT_RIGHT: return 0xA5;  // VK_RMENU: with AltGr layouts it types characters
            case KeyEvent.KEYCODE_BREAK: return 0x13;
            case KeyEvent.KEYCODE_ESCAPE: return 0x1B;
            case KeyEvent.KEYCODE_SPACE: return 0x20;
            case KeyEvent.KEYCODE_PAGE_UP: return 0x21;
            case KeyEvent.KEYCODE_PAGE_DOWN: return 0x22;
            case KeyEvent.KEYCODE_MOVE_END: return 0x23;
            case KeyEvent.KEYCODE_MOVE_HOME: return 0x24;
            case KeyEvent.KEYCODE_DPAD_LEFT: return 0x25;
            case KeyEvent.KEYCODE_DPAD_UP: return 0x26;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return 0x27;
            case KeyEvent.KEYCODE_DPAD_DOWN: return 0x28;
            case KeyEvent.KEYCODE_SYSRQ: return 0x2C;
            case KeyEvent.KEYCODE_INSERT: return 0x2D;
            case KeyEvent.KEYCODE_FORWARD_DEL: return 0x2E;
            case KeyEvent.KEYCODE_META_LEFT:
            case KeyEvent.KEYCODE_META_RIGHT: return 0x5B;
            case KeyEvent.KEYCODE_MENU: return 0x5D;
            case KeyEvent.KEYCODE_SCROLL_LOCK: return 0x91;
            case KeyEvent.KEYCODE_NUMPAD_MULTIPLY: return 0x6A;
            case KeyEvent.KEYCODE_NUMPAD_ADD: return 0x6B;
            case KeyEvent.KEYCODE_NUMPAD_SUBTRACT: return 0x6D;
            case KeyEvent.KEYCODE_NUMPAD_DOT: return 0x6E;
            case KeyEvent.KEYCODE_NUMPAD_DIVIDE: return 0x6F;
            default: return 0;
        }
    }
}
