package com.pocketnt.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;

/** Phone-side controls for a projected desktop. The touchpad passes touches through to PanelView. */
final class ExternalKeyboard extends LinearLayout {
    private final PanelView panel;
    private final SharedPreferences prefs;
    private final Board keyboard, number;
    private final FrameLayout left, right;
    private final TextView pad;
    private final PanelActivity host;
    private SoftKeys soft;
    private final ArrayList<Key> keys = new ArrayList<>();
    private float share;
    private float start, initial;

    ExternalKeyboard(PanelActivity context, PanelView panel) {
        super(context);
        host = context;
        this.panel = panel;
        prefs = context.getSharedPreferences("app", Context.MODE_PRIVATE);
        share = prefs.getFloat("external keyboard share", .71f);
        keyboard = new Board(false);
        left = new FrameLayout(context);
        left.setClickable(true);
        left.addView(keyboard);
        addView(left, new LayoutParams(0, -1, share));

        right = new FrameLayout(context);
        LayoutParams end = new LayoutParams(0, -1, 1 - share);
        end.leftMargin = dp(5);
        addView(right, end);
        pad = new TextView(context);
        pad.setText(R.string.pnt_external_pad_gestures);
        pad.setGravity(Gravity.CENTER);
        pad.setTextSize(12);
        pad.setPadding(dp(6), 0, dp(6), 0);
        pad.setLineSpacing(dp(5), 1);
        right.addView(pad);
        number = new Board(true);
        right.addView(number);
        showNumbers(false);
    }

    private int dp(int n) {
        return Math.round(n * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable round(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radius));
        return d;
    }

    void colors(boolean light) {
        pad.setTextColor(light ? 0xFF5D5D5D : 0xFFA0A0A0);
        GradientDrawable surface = round(light ? 0x99FFFFFF : 0x662B2B2B, 14);
        surface.setStroke(dp(1), light ? 0xFFD0D0D0 : 0xFF3A3A3A);
        pad.setBackground(surface);
        for (Key key : keys) key.colors(light);
        if (soft != null) soft.refreshTheme();
    }

    void setLeftInset(int inset) {
        // Keep the split in place. Toggling the inset changes only the two keyboards.
        int padding = prefs.getBoolean(SoftKeys.CAST_SAFE_LEFT, true) ? inset : 0;
        left.setPadding(padding, 0, 0, 0);
    }

    void showSoft(boolean on) {
        if (on && soft == null) {
            soft = new SoftKeys(host, panel, true);
            left.addView(soft);
        }
        if (on) {
            keyboard.release();
            if (soft.getVisibility() != VISIBLE) soft.toggle();
        } else if (soft != null) soft.close();
        keyboard.setVisibility(on && soft.getVisibility() == VISIBLE ? GONE : VISIBLE);
    }

    void showRight(boolean show) {
        if (!show) number.release();
        right.setVisibility(show ? VISIBLE : GONE);
    }

    void showNumbers(boolean numbers) {
        if (!numbers) number.release();
        number.setVisibility(numbers ? VISIBLE : GONE);
        pad.setVisibility(numbers ? GONE : VISIBLE);
    }

    boolean resize(View v, MotionEvent e) {
        float pos = e.getRawX();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                start = pos;
                initial = share;
                v.setPressed(true);
                break;
            case MotionEvent.ACTION_MOVE:
                float extent = getWidth();
                if (extent > 0) {
                    share = Math.max(.54f, Math.min(.80f, initial + (pos - start) / extent));
                    applyShare();
                }
                break;
            case MotionEvent.ACTION_UP:
                prefs.edit().putFloat("external keyboard share", share).apply();
                v.setPressed(false);
                break;
            case MotionEvent.ACTION_CANCEL:
                share = initial;
                applyShare();
                v.setPressed(false);
                break;
        }
        return true;
    }

    private void applyShare() {
        ((LayoutParams) left.getLayoutParams()).weight = share;
        ((LayoutParams) right.getLayoutParams()).weight = 1 - share;
        requestLayout();
    }

    @Override protected void onMeasure(int w, int h) {
        boolean wide = MeasureSpec.getSize(w) >= MeasureSpec.getSize(h);
        if (wide != (getOrientation() == HORIZONTAL)) {
            setOrientation(wide ? HORIZONTAL : VERTICAL);
            left.setLayoutParams(new LayoutParams(wide ? 0 : -1, wide ? -1 : 0, share));
            LayoutParams end = new LayoutParams(wide ? 0 : -1, wide ? -1 : 0, 1 - share);
            if (wide) end.leftMargin = dp(5);
            else end.topMargin = dp(5);
            right.setLayoutParams(end);
        }
        super.onMeasure(w, h);
    }

    void release() {
        for (Key key : keys) key.release();
        if (soft != null) soft.reset();
    }

    @Override protected void onDetachedFromWindow() {
        release();
        super.onDetachedFromWindow();
    }

    /** ANSI widths in key units. Each cap has its own touch target for multi-finger chords. */
    private final class Board extends ViewGroup {
        final float columns, rows;
        float x, y;

        Board(boolean numeric) {
            super(ExternalKeyboard.this.getContext());
            setClickable(true);  // gaps must not send mouse clicks
            columns = numeric ? 4 : 18.12f;
            rows = numeric ? 5 : 6;
            if (numeric) {
                key("Num", 0x90); key("/", 0x6F); key("*", 0x6A); key("-", 0x6D);
                for (int row = 1; row <= 3; row++) {
                    at(0, row);
                    for (int n = 10 - 3 * row; n <= 12 - 3 * row; n++) key("" + n, 0x60 + n);
                    if (row == 1) key("+", 0x6B, 1, 2);
                    if (row == 3) key("Enter", 0x0D, 1, 2);
                }
                at(0, 4); key("0", 0x60, 2); key(".", 0x6E);
                return;
            }
            key("Esc", 0x1B, 1.75f);
            for (int i = 0; i < 12; i++) {
                if (i % 4 == 0) x += i == 0 ? .25f : .5f;
                key("F" + (i + 1), 0x70 + i);
            }
            at(15.12f, 0); key("PrtSc", 0x2C); key("ScrLk", 0x91); key("Pause", 0x13);
            at(0, 1); key("`", 0xC0); letters("1234567890");
            key("-", 0xBD); key("=", 0xBB); key("Bksp", 0x08, 2);
            at(15.12f, 1); key("Ins", 0x2D); key("Home", 0x24); key("PgUp", 0x21);
            at(0, 2); key("Tab", 9, 1.5f); letters("QWERTYUIOP");
            key("[", 0xDB); key("]", 0xDD); key("\\", 0xDC, 1.5f);
            at(15.12f, 2); key("Del", 0x2E); key("End", 0x23); key("PgDn", 0x22);
            at(0, 3); key("Caps", 0x14, 1.75f); letters("ASDFGHJKL");
            key(";", 0xBA); key("'", 0xDE); key("Enter", 0x0D, 2.25f);
            at(0, 4); key("Shift", 0xA0, 2.25f); letters("ZXCVBNM");
            key(",", 0xBC); key(".", 0xBE); key("/", 0xBF); key("Shift", 0xA1, 2.75f);
            at(16.12f, 4); key("↑", 0x26);
            float space = 6.25f * .67f, side = (15 - space) / 7;
            at(0, 5); key("Ctrl", 0xA2, side); key("Win", 0x5B, side); key("Alt", 0xA4, side);
            key("Space", 0x20, space); key("Alt", 0xA5, side); key("Win", 0x5C, side);
            key("Menu", 0x5D, side); key("Ctrl", 0xA3, side);
            at(15.12f, 5); key("←", 0x25); key("↓", 0x28); key("→", 0x27);
        }

        void at(float x, float y) { this.x = x; this.y = y; }
        void letters(String s) {
            for (char c : s.toCharArray()) key(String.valueOf(c), c);
        }
        void key(String label, int vk) { key(label, vk, 1); }
        void key(String label, int vk, float w) { key(label, vk, w, 1); }
        void key(String label, int vk, float w, float h) {
            Key key = new Key(label, vk, x, y, w, h);
            addView(key);
            keys.add(key);
            x += w;
        }

        void release() {
            for (int i = 0; i < getChildCount(); i++) ((Key) getChildAt(i)).release();
        }

        @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
            float unit = getWidth() / columns, row = getHeight() / rows;
            for (int i = 0; i < getChildCount(); i++) {
                Key k = (Key) getChildAt(i);
                int left = Math.round(k.x * unit), top = Math.round(k.y * row);
                int right = Math.round((k.x + k.w) * unit), bottom = Math.round((k.y + k.h) * row);
                k.fit(right - left, bottom - top);
                k.measure(MeasureSpec.makeMeasureSpec(right - left, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(bottom - top, MeasureSpec.EXACTLY));
                k.layout(left, top, right, bottom);
            }
        }
    }

    private final class Key extends TextView implements Runnable {
        final int vk;
        final float x, y, w, h;
        final int size;
        int color, ink;
        final boolean modifier;
        final GradientDrawable cap;
        boolean down, held, used;

        Key(String label, int vk, float x, float y, float w, float h) {
            super(ExternalKeyboard.this.getContext());
            this.vk = vk;
            this.x = x; this.y = y; this.w = w; this.h = h;
            modifier = (vk >= 0xA0 && vk <= 0xA5) || vk == 0x5B || vk == 0x5C;
            boolean single = label.length() == 1;
            size = single ? 16 : 12;
            cap = round(color, 6);
            setBackground(new android.graphics.drawable.InsetDrawable(cap, dp(1)));
            setGravity(Gravity.CENTER);
            setSingleLine();
            setTextDirection(TEXT_DIRECTION_LTR);
            setText(label);
            setClickable(true);
        }

        void colors(boolean light) {
            boolean single = getText().length() == 1;
            ink = light && vk != 13 ? 0xFF1B1B1B : 0xFFFFFFFF;
            color = vk == 13 ? 0xFF0067C0 : light ? (single ? 0xFFFFFFFF : 0xFFE5E5E5)
                    : (single ? 0xFF3B3B3B : 0xFF2B2B2B);
            if (!down) {
                setTextColor(ink);
                cap.setColor(color);
            }
        }

        @Override protected void onDraw(android.graphics.Canvas canvas) {
            if (vk == 0x5B || vk == 0x5C) KeyRow.drawWinKey(this, canvas);
            else super.onDraw(canvas);
        }

        void fit(int width, int height) {
            float natural = getPaint().measureText(getText().toString()) / getTextSize();
            float px = Math.min(dp(size), Math.min(height * .56f, (width - dp(5)) / natural));
            setTextSize(TypedValue.COMPLEX_UNIT_PX, Math.max(1, (int) px));
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (down) {
                        release();  // second tap releases a latched modifier, including a lone Win
                        break;
                    }
                    held = down = true;
                    used = false;
                    setTextColor(0xFFFFFFFF);
                    cap.setColor(0xFF0067C0);
                    setSelected(true);
                    if (!modifier) for (Key k : keys) if (k.modifier && k.down) k.used = true;
                    panel.screenKey(vk, true);
                    if (!modifier && vk != 0x14 && vk != 0x90 && vk != 0x91) postDelayed(this, 440);
                    break;
                case MotionEvent.ACTION_UP:
                    held = false;
                    if (!modifier || used) release();
                    if (!modifier) for (Key k : keys) if (k.used && !k.held) k.release();
                    break;
                case MotionEvent.ACTION_CANCEL:
                    release();
                    break;
            }
            return true;
        }

        @Override public boolean performClick() {
            if (down) release();
            else panel.press(vk);
            return super.performClick();
        }

        @Override public void run() {
            if (!down) return;
            panel.screenKey(vk, true);
            postDelayed(this, 55);
        }

        void release() {
            if (!down) return;
            removeCallbacks(this);
            panel.screenKey(vk, false);
            down = held = used = false;
            setSelected(false);
            setTextColor(ink);
            cap.setColor(color);
        }
    }
}
