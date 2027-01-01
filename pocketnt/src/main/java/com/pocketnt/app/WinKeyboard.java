package com.pocketnt.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * A full physical PC keyboard layout drawn over the desktop, next to Android's own soft keyboard:
 * navigation keys, the number row with Fn for F1 to F12, Tab/QWERTY/Caps/Shift rows and a bottom row
 * with Ctrl, Win, Alt, Space and Menu. Its keys go to Windows through {@link PanelView#keyPress}:
 * characters as their keys on a US layout, Ctrl and Alt waiting for the next key as in
 * {@link KeyRow}, left and right Shift for one key or, tapped twice, locked, and Caps Lock toggling
 * the case of letters only. The keyboard lies at the bottom of the desktop; its top grip drags it up
 * or down, and a tap on the grip docks it at the bottom again. Whether it is shown and how high it
 * lies are kept.
 */
final class WinKeyboard extends LinearLayout {
    private static final String PREF_SHOWN = "win keyboard shown", PREF_LIFT = "win keyboard lift";
    private static final int KIND_CHAR = 0, KIND_PLAIN = 1, KIND_SHIFT = 2, KIND_CTRL = 3, KIND_ALT = 4,
            KIND_WIN = 5, KIND_FN = 6, KIND_CAPS = 7;
    private static final int REPEAT_AFTER_MS = 420, REPEAT_MS = 45, DOUBLE_TAP_MS = 380;

    private final FrameLayout frame;
    private final PanelView panel;
    private final SharedPreferences prefs;
    private final float density;
    private final int slop;
    private final List<Key> keys = new ArrayList<>();
    private final View pill;
    private final TextView hide;
    private final LinearLayout numberRow, fnRow;
    private boolean shift, shiftLocked, caps, fn;
    private long lastShiftTap;
    private boolean room;
    private float lift;
    private int insetBottom;
    private Runnable onChanged = () -> { };

    WinKeyboard(FrameLayout frame, PanelView panel) {
        super(frame.getContext());
        this.frame = frame;
        this.panel = panel;
        Context ctx = frame.getContext();
        prefs = ctx.getSharedPreferences("app", Context.MODE_PRIVATE);
        density = ctx.getResources().getDisplayMetrics().density;
        slop = ViewConfiguration.get(ctx).getScaledTouchSlop();
        setOrientation(VERTICAL);
        setClickable(true);
        setFocusable(false);
        setElevation(dp(10));
        setPadding(dp(4), dp(2), dp(4), dp(6));
        setContentDescription(ctx.getString(R.string.pnt_win_keyboard));

        // The grip: drag up and down, or tap to dock at the bottom; the arrow hides the keyboard.
        FrameLayout head = new FrameLayout(ctx);
        head.setClickable(true);
        head.setContentDescription(ctx.getString(R.string.pnt_win_keyboard_dock));
        pill = new View(ctx);
        head.addView(pill, new FrameLayout.LayoutParams(dp(44), dp(4), Gravity.CENTER));
        hide = new TextView(ctx);
        hide.setText("\u25BE");
        hide.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        hide.setGravity(Gravity.CENTER);
        hide.setFocusable(false);
        hide.setContentDescription(ctx.getString(R.string.pnt_win_keyboard_hide));
        hide.setOnClickListener(v -> show(false));
        head.addView(hide, new FrameLayout.LayoutParams(dp(40), FrameLayout.LayoutParams.MATCH_PARENT, Gravity.END));
        head.setOnClickListener(v -> dock());
        head.setOnTouchListener(new View.OnTouchListener() {
            private float fromY, fromLift;
            private boolean moved;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        fromY = e.getRawY();
                        fromLift = lift;
                        moved = false;
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        float dy = fromY - e.getRawY();
                        if (!moved && Math.abs(dy) < slop) return true;
                        moved = true;
                        lift = Math.max(0f, Math.min(1f, fromLift + dy / Math.max(1, maxLift())));
                        place();
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                        if (!moved) v.performClick();
                        else keepLift();
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        if (moved) keepLift();
                        return true;
                }
                return true;
            }
        });
        addView(head, new LayoutParams(LayoutParams.MATCH_PARENT, dp(20)));

        // Navigation keys, as on the right side of a PC keyboard.
        LinearLayout nav = addRow(32);
        plain(nav, "Esc", 0x1B, false);
        plain(nav, "Del", 0x2E, true);
        plain(nav, "Home", 0x24, true);
        plain(nav, "End", 0x23, true);
        plain(nav, "PgUp", 0x21, true);
        plain(nav, "PgDn", 0x22, true);
        plain(nav, "\u2190", 0x25, true);
        plain(nav, "\u2191", 0x26, true);
        plain(nav, "\u2193", 0x28, true);
        plain(nav, "\u2192", 0x27, true);

        // The number row of a physical PC keyboard; Fn turns it into F1 to F12.
        numberRow = addRow(38);
        chr(numberRow, "`", "~", '`', '~', 0xC0, false);
        chr(numberRow, "1", "!", '1', '!', '1', false);
        chr(numberRow, "2", "@", '2', '@', '2', false);
        chr(numberRow, "3", "#", '3', '#', '3', false);
        chr(numberRow, "4", "$", '4', '$', '4', false);
        chr(numberRow, "5", "%", '5', '%', '5', false);
        chr(numberRow, "6", "^", '6', '^', '6', false);
        chr(numberRow, "7", "&", '7', '&', '7', false);
        chr(numberRow, "8", "*", '8', '*', '8', false);
        chr(numberRow, "9", "(", '9', '(', '9', false);
        chr(numberRow, "0", ")", '0', ')', '0', false);
        chr(numberRow, "-", "_", '-', '_', 0xBD, false);
        chr(numberRow, "=", "+", '=', '+', 0xBB, false);
        Key numberBack = plain(numberRow, "\u232B", 0x08, true, 1.6f);
        describe(numberBack, R.string.pnt_win_kb_backspace);

        fnRow = addRow(38);
        for (int i = 1; i <= 12; i++) plain(fnRow, "F" + i, 0x6F + i, false);
        Key fnBack = plain(fnRow, "\u232B", 0x08, true, 1.6f);
        describe(fnBack, R.string.pnt_win_kb_backspace);
        fnRow.setVisibility(GONE);

        LinearLayout qRow = addRow(38);
        Key tab = plain(qRow, "Tab", 0x09, false, 1.5f);
        describe(tab, R.string.pnt_win_kb_tab);
        for (char c : "qwertyuiop".toCharArray()) letter(qRow, c);
        chr(qRow, "[", "{", '[', '{', 0xDB, false);
        chr(qRow, "]", "}", ']', '}', 0xDD, false);
        chr(qRow, "\\", "|", '\\', '|', 0xDC, false);

        LinearLayout aRow = addRow(38);
        Key capsKey = special(aRow, "Caps", KIND_CAPS, 1.8f);
        describe(capsKey, R.string.pnt_win_kb_caps);
        for (char c : "asdfghjkl".toCharArray()) letter(aRow, c);
        chr(aRow, ";", ":", ';', ':', 0xBA, false);
        chr(aRow, "'", "\"", '\'', '"', 0xDE, false);
        Key enter = plain(aRow, "Enter", 0x0D, false, 1.8f);
        describe(enter, R.string.pnt_win_kb_enter);

        LinearLayout zRow = addRow(38);
        Key leftShift = special(zRow, "Shift", KIND_SHIFT, 2.2f);
        describe(leftShift, R.string.pnt_win_kb_shift);
        for (char c : "zxcvbnm".toCharArray()) letter(zRow, c);
        chr(zRow, ",", "<", ',', '<', 0xBC, false);
        chr(zRow, ".", ">", '.', '>', 0xBE, false);
        chr(zRow, "/", "?", '/', '?', 0xBF, false);
        Key rightShift = special(zRow, "Shift", KIND_SHIFT, 2.2f);
        describe(rightShift, R.string.pnt_win_kb_shift);

        LinearLayout bottomRow = addRow(38);
        Key fnKey = special(bottomRow, "Fn", KIND_FN, 1.0f);
        describe(fnKey, R.string.pnt_win_kb_fn);
        Key ctrl1 = special(bottomRow, "Ctrl", KIND_CTRL, 1.3f);
        describe(ctrl1, R.string.pnt_win_kb_ctrl);
        Key win1 = special(bottomRow, "Win", KIND_WIN, 1.1f);
        describe(win1, R.string.pnt_win_kb_win);
        Key alt1 = special(bottomRow, "Alt", KIND_ALT, 1.2f);
        describe(alt1, R.string.pnt_win_kb_alt);
        Key space = addKey(bottomRow, "Space", "Space", ' ', ' ', 0x20, KIND_CHAR, false, false, false, 4.5f);
        describe(space, R.string.pnt_win_kb_space);
        Key alt2 = special(bottomRow, "Alt", KIND_ALT, 1.2f);
        describe(alt2, R.string.pnt_win_kb_alt);
        Key win2 = special(bottomRow, "Win", KIND_WIN, 1.1f);
        describe(win2, R.string.pnt_win_kb_win);
        Key menu = plain(bottomRow, "Menu", 0x5D, false, 1.1f);
        describe(menu, R.string.pnt_win_kb_menu);
        Key ctrl2 = special(bottomRow, "Ctrl", KIND_CTRL, 1.3f);
        describe(ctrl2, R.string.pnt_win_kb_ctrl);

        panel.onLatched(this::refreshKeys);
        addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (isShown() && (r - l != or - ol || b - t != ob - ot)) place();
        });
        frame.addView(this, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
        lift = clampLift(prefs.getFloat(PREF_LIFT, 0f));
        setVisibility(GONE);
        color();
    }

    /** Called when the keyboard is shown or hidden, so the window can keep one keyboard at a time. */
    void onChanged(Runnable r) {
        onChanged = r;
    }

    boolean wanted() {
        return prefs.getBoolean(PREF_SHOWN, false);
    }

    boolean showing() {
        return getVisibility() == VISIBLE;
    }

    void toggle() {
        show(!wanted());
    }

    void show(boolean on) {
        if (on == wanted()) return;
        if (on) {
            panel.showKeyboard(false);  // one keyboard at a time
            shift = false;
            shiftLocked = false;
            lastShiftTap = 0;
            caps = false;
        } else {
            release();
        }
        prefs.edit().putBoolean(PREF_SHOWN, on).apply();
        if (on) {
            panel.requestFocus();
            refreshKeys();
        }
        onChanged.run();
    }

    /** Whether it may be seen now: not while Android's own keyboard or the bar is over the desktop. */
    void match(boolean room) {
        this.room = room;
        boolean on = room && wanted();
        if (!on) release();
        setVisibility(on ? VISIBLE : GONE);
        if (on) {
            refreshKeys();
            post(this::place);
        }
    }

    /** From what was kept: another window of PocketNT may have changed it. */
    void read() {
        lift = clampLift(prefs.getFloat(PREF_LIFT, 0f));
        release();
        refreshKeys();
        post(this::place);
    }

    /** How much Android's bar at the bottom takes from the desktop. */
    void setBottomInset(int px) {
        if (insetBottom == px) return;
        insetBottom = px;
        place();
    }

    /** The colours and the language of now. */
    void color() {
        Context ctx = getContext();
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(ctx.getColor(R.color.kb_panel));
        bg.setStroke(dp(1), ctx.getColor(R.color.kb_panel_line));
        bg.setCornerRadius(dp(14));
        setBackground(bg);
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setColor(ctx.getColor(R.color.kb_grip));
        pillBg.setCornerRadius(dp(2));
        pill.setBackground(pillBg);
        hide.setTextColor(ctx.getColor(R.color.kb_key_ink));
        refreshKeys();
    }

    /** No key stays pressed when its finger is not seen going up. */
    void release() {
        for (Key k : keys) k.stop();
        if (shift && !shiftLocked) {
            shift = false;
            refreshKeys();
        }
    }

    /** Its place on the screen: 0 docked at the bottom, 1 at the top. */
    void place() {
        setTranslationY(-Math.round(lift * maxLift()) - insetBottom);
    }

    private int maxLift() {
        return Math.max(0, frame.getHeight() - getHeight() - insetBottom);
    }

    private static float clampLift(float v) {
        return Math.max(0f, Math.min(1f, v));
    }

    private void keepLift() {
        prefs.edit().putFloat(PREF_LIFT, lift).apply();
    }

    /** A tap on the grip: back to the bottom edge. */
    private void dock() {
        lift = 0;
        keepLift();
        place();
    }

    private boolean shiftActive() {
        return shift || shiftLocked || (panel.latched() & PanelView.SHIFT) != 0;
    }

    private void onShift() {
        long now = SystemClock.uptimeMillis();
        if (shiftLocked) {
            shiftLocked = false;
            shift = false;
        } else if (shift && now - lastShiftTap <= DOUBLE_TAP_MS) {
            shift = false;
            shiftLocked = true;  // tapped twice: stays down, as Caps Lock
        } else {
            shift = !shift;
        }
        lastShiftTap = now;
        refreshKeys();
    }

    /** Shift that was for one key is done with it. */
    private void afterKey() {
        if (shift) {
            shift = false;
            refreshKeys();
        }
    }

    private void toggleFn() {
        fn = !fn;
        numberRow.setVisibility(fn ? GONE : VISIBLE);
        fnRow.setVisibility(fn ? VISIBLE : GONE);
        refreshKeys();
        post(this::place);
    }

    private void refreshKeys() {
        for (Key k : keys) k.refresh();
    }

    private void describe(Key k, int res) {
        k.setContentDescription(getContext().getString(res));
    }

    private LinearLayout addRow(int height) {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBaselineAligned(false);
        row.setClipChildren(false);
        LayoutParams lp = new LayoutParams(LayoutParams.MATCH_PARENT, dp(height));
        lp.topMargin = dp(3);
        addView(row, lp);
        return row;
    }

    private Key addKey(LinearLayout row, String label, String shiftLabel, int ch, int shiftCh, int vk, int kind,
                       boolean letter, boolean special, boolean repeat, float weight) {
        Key k = new Key(label, shiftLabel, ch, shiftCh, vk, kind, letter, special, repeat);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, weight);
        lp.setMarginStart(dp(1));
        lp.setMarginEnd(dp(1));
        row.addView(k, lp);
        keys.add(k);
        return k;
    }

    private void letter(LinearLayout row, char c) {
        char up = Character.toUpperCase(c);
        chr(row, String.valueOf(c), String.valueOf(up), c, up, up, true);
    }

    private Key chr(LinearLayout row, String label, String shiftLabel, char ch, char shiftCh, int vk, boolean letter) {
        return addKey(row, label, shiftLabel, ch, shiftCh, vk, KIND_CHAR, letter, false, false, 1f);
    }

    private Key plain(LinearLayout row, String label, int vk, boolean repeat) {
        return addKey(row, label, label, 0, 0, vk, KIND_PLAIN, false, true, repeat, 1f);
    }

    private Key plain(LinearLayout row, String label, int vk, boolean repeat, float weight) {
        return addKey(row, label, label, 0, 0, vk, KIND_PLAIN, false, true, repeat, weight);
    }

    private Key special(LinearLayout row, String label, int kind, float weight) {
        return addKey(row, label, label, 0, 0, 0, kind, false, true, false, weight);
    }

    private int dp(float v) {
        return Math.round(v * density);
    }

    private final class Key extends TextView {
        final int kind, vk, ch, shiftCh;
        final String label, shiftLabel;
        final boolean letter, special, repeat;
        private boolean pressed;

        private final Runnable again = new Runnable() {
            @Override
            public void run() {
                if (!pressed) return;
                fire();
                postDelayed(this, REPEAT_MS);
            }
        };

        Key(String label, String shiftLabel, int ch, int shiftCh, int vk, int kind, boolean letter, boolean special, boolean repeat) {
            super(frame.getContext());
            this.label = label;
            this.shiftLabel = shiftLabel;
            this.ch = ch;
            this.shiftCh = shiftCh;
            this.vk = vk;
            this.kind = kind;
            this.letter = letter;
            this.special = special;
            this.repeat = repeat;
            setGravity(Gravity.CENTER);
            setSingleLine(true);
            setMaxLines(1);
            setIncludeFontPadding(false);
            setPadding(0, 0, 0, 0);
            setFocusable(false);
            setClickable(true);
            setText(label);
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            setAutoSizeTextTypeUniformWithConfiguration(6, 15, 1, TypedValue.COMPLEX_UNIT_SP);
            refresh();
        }

        void refresh() {
            boolean active = false;
            if (kind == KIND_CHAR) {
                boolean upper = letter ? (shiftActive() ^ caps) : shiftActive();
                setText(upper ? shiftLabel : label);
            } else {
                active = kind == KIND_SHIFT && shiftActive()
                        || kind == KIND_CAPS && caps
                        || kind == KIND_CTRL && (panel.latched() & PanelView.CTRL) != 0
                        || kind == KIND_ALT && (panel.latched() & PanelView.ALT) != 0
                        || kind == KIND_FN && fn;
            }
            Context ctx = getContext();
            GradientDrawable bg = new GradientDrawable();
            int fill, ink;
            if (active) {
                fill = ctx.getColor(R.color.accent);
                ink = ctx.getColor(R.color.on_accent);
            } else if (pressed) {
                fill = ctx.getColor(R.color.kb_key_down);
                ink = ctx.getColor(R.color.kb_key_ink);
            } else {
                fill = ctx.getColor(special ? R.color.kb_key_special : R.color.kb_key);
                ink = ctx.getColor(R.color.kb_key_ink);
            }
            bg.setColor(fill);
            bg.setStroke(dp(1), active ? fill : ctx.getColor(R.color.kb_key_line));
            bg.setCornerRadius(dp(6));
            setBackground(bg);
            setTextColor(ink);
        }

        void fire() {
            switch (kind) {
                case KIND_SHIFT:
                    onShift();
                    break;
                case KIND_CTRL:
                    panel.latch(PanelView.CTRL);
                    break;
                case KIND_ALT:
                    panel.latch(PanelView.ALT);
                    break;
                case KIND_WIN:
                    panel.press(0x5B);
                    break;
                case KIND_FN:
                    toggleFn();
                    break;
                case KIND_CAPS:
                    caps = !caps;
                    refreshKeys();
                    break;
                case KIND_CHAR: {
                    boolean sh = letter ? (shiftActive() ^ caps) : shiftActive();
                    panel.keyPress(vk, sh ? shiftCh : ch, sh);
                    afterKey();
                    break;
                }
                case KIND_PLAIN:
                    panel.keyPress(vk, 0, shiftActive());
                    afterKey();
                    break;
            }
        }

        void stop() {
            removeCallbacks(again);
            if (pressed) {
                pressed = false;
                refresh();
            }
        }

        @Override
        public boolean performClick() {
            super.performClick();
            return true;
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    pressed = true;
                    refresh();
                    fire();
                    removeCallbacks(again);
                    if (repeat) postDelayed(again, REPEAT_AFTER_MS);
                    return true;
                case MotionEvent.ACTION_UP:
                    performClick();
                    stop();
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    stop();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    return true;
            }
            return true;
        }
    }
}
