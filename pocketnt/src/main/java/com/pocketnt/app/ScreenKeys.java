package com.pocketnt.app;

import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * Keys that lie on the desktop, for games and programs that need a few of them and not a whole keyboard. The user chooses
 * which, and puts each where it is wanted. A key is down for as long as a finger is on it, several at once.
 */
final class ScreenKeys {
    private static final int[] SIZES = {48, 60, 76};
    private static final float SEE_THROUGH = .65f;
    private static final int REPEAT_AFTER_MS = 500, REPEAT_MS = 40;
    private static final String PREF_GAMEPAD = "virtual gamepad shown";

    private static final List<String> NAMES = new ArrayList<>();
    private static final List<Integer> CODES = new ArrayList<>();

    private static void known(String name, int vk) {
        NAMES.add(name);
        CODES.add(vk);
    }

    static {
        for (char c : "WASD".toCharArray()) known(String.valueOf(c), c);
        known("↑", 0x26);
        known("←", 0x25);
        known("↓", 0x28);
        known("→", 0x27);
        known("Space", 0x20);
        known("Shift", 0x10);
        known("Ctrl", 0x11);
        known("Alt", 0x12);
        known("Enter", 0x0D);
        known("Esc", 0x1B);
        known("Tab", 0x09);
        known("Backspace", 0x08);
        known("Del", 0x2E);
        for (char c = 'A'; c <= 'Z'; c++) if ("WASD".indexOf(c) < 0) known(String.valueOf(c), c);
        for (char c = '0'; c <= '9'; c++) known(String.valueOf(c), c);
        for (int i = 1; i <= 12; i++) known("F" + i, 0x6F + i);
    }

    private final FrameLayout frame;
    private final PanelView panel;
    private final SharedPreferences prefs;
    private final float density;
    private final List<Key> keys = new ArrayList<>();
    private final VirtualGamepad gamepad;
    private final TextView done;
    private boolean virtualPadOn;
    private boolean moving;    // the user puts them in place
    private boolean room;      // nothing else is over the desktop

    ScreenKeys(FrameLayout frame, PanelView panel, Supplier<Gamepads> gamepads) {
        this.frame = frame;
        this.panel = panel;
        Context ctx = frame.getContext();
        prefs = ctx.getSharedPreferences("app", Context.MODE_PRIVATE);
        density = ctx.getResources().getDisplayMetrics().density;
        gamepad = new VirtualGamepad(frame, prefs, density, gamepads);
        done = new TextView(ctx);
        done.setGravity(Gravity.CENTER);
        done.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        done.setPadding(dp(18), dp(12), dp(18), dp(12));
        done.setOnClickListener(v -> move(false));
        done.setVisibility(View.GONE);
        FrameLayout.LayoutParams at = new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_HORIZONTAL | Gravity.TOP);
        at.topMargin = dp(24);
        frame.addView(done, at);
        read();
    }

    /** From what was kept: also another window of PocketNT may have changed it. */
    void read() {
        release();
        for (Key k : keys) frame.removeView(k);
        keys.clear();
        virtualPadOn = prefs.getBoolean(PREF_GAMEPAD, false);
        for (String one : prefs.getString("screen keys", "").split(";")) {
            String[] part = one.split(":");
            if (part.length != 4) continue;
            try {
                int which = CODES.indexOf(Integer.parseInt(part[0]));
                if (which >= 0) add(which, Float.parseFloat(part[1]), Float.parseFloat(part[2]), Integer.parseInt(part[3]));
            } catch (NumberFormatException e) {
                // not one of ours
            }
        }
        gamepad.read();
        color();
        match(room);
    }

    private void keep() {
        StringBuilder all = new StringBuilder();
        for (Key k : keys) all.append(k.vk).append(':').append(k.placeX).append(':').append(k.placeY).append(':').append(k.size).append(';');
        prefs.edit().putString("screen keys", all.toString()).putBoolean(PREF_GAMEPAD, virtualPadOn).apply();
    }

    boolean wanted() {
        return prefs.getBoolean("screen keys shown", false) && (!keys.isEmpty() || virtualPadOn);
    }

    private Key add(int which, float x, float y, int size) {
        Key k = new Key(NAMES.get(which), CODES.get(which));
        k.placeX = Math.max(0, Math.min(1, x));
        k.placeY = Math.max(0, Math.min(1, y));
        k.size = Math.max(0, Math.min(SIZES.length - 1, size));
        keys.add(k);
        frame.addView(k, new FrameLayout.LayoutParams(k.side(), k.side(), Gravity.LEFT | Gravity.TOP));
        k.place();
        return k;
    }

    /** Whether they can be there now: not over the menu, and not with the keyboard. */
    void match(boolean room) {
        this.room = room;
        boolean on = room && wanted();
        if (!on) release();
        if (!room) moving = false;
        for (Key k : keys) k.setVisibility(on ? View.VISIBLE : View.GONE);
        gamepad.match(on && virtualPadOn, on && moving, wanted() && virtualPadOn);
        done.setVisibility(on && moving ? View.VISIBLE : View.GONE);
        if (on && moving) done.bringToFront();
        for (Key k : keys) k.color();
    }

    /** The screen has another size, or was turned. */
    void place() {
        for (Key k : keys) k.place();
        gamepad.place();
    }

    /** In the colours and the language of now. */
    void color() {
        GradientDrawable back = new GradientDrawable();
        back.setColor(0xFF0067C0);
        back.setCornerRadius(dp(12));
        done.setBackground(back);
        done.setTextColor(0xFFFFFFFF);
        done.setText(R.string.pnt_screen_keys_done);
        for (Key k : keys) k.color();
        gamepad.color();
    }

    /** No key stays down when its finger is not seen going up. */
    void release() {
        for (Key k : keys) k.down(false);
        gamepad.release();
    }

    private void move(boolean on) {
        release();
        moving = on;
        if (!on) keep();
        match(room);
    }

    /** Which keys (or virtual gamepad) there are, and then where. */
    void choose(Context ctx, Runnable changed) {
        String[] items = new String[CODES.size() + 1];
        boolean[] picked = new boolean[items.length];
        items[0] = ctx.getString(R.string.pnt_virtual_gamepad);
        picked[0] = virtualPadOn;
        for (int i = 0; i < CODES.size(); i++) items[i + 1] = NAMES.get(i);
        for (Key k : keys) picked[CODES.indexOf(k.vk) + 1] = true;
        AlertDialog.Builder d = new AlertDialog.Builder(ctx).setTitle(R.string.pnt_screen_keys)
                .setMultiChoiceItems(items, picked, (dlg, which, checked) -> picked[which] = checked)
                .setNegativeButton(R.string.pnt_cancel, null)
                .setPositiveButton(R.string.pnt_screen_keys_place, (dlg, which) -> {
                    boolean[] on = new boolean[CODES.size()];
                    System.arraycopy(picked, 1, on, 0, on.length);
                    take(on);
                    virtualPadOn = picked[0];
                    boolean any = !keys.isEmpty() || virtualPadOn;
                    prefs.edit().putBoolean("screen keys shown", any).putBoolean(PREF_GAMEPAD, virtualPadOn).apply();
                    move(any);
                    keep();
                    changed.run();
                });
        if (wanted()) d.setNeutralButton(R.string.pnt_screen_keys_hide, (dlg, which) -> {
            prefs.edit().putBoolean("screen keys shown", false).apply();
            changed.run();
        });
        d.show();
    }

    private void take(boolean[] on) {
        for (int i = keys.size() - 1; i >= 0; i--) {
            Key k = keys.get(i);
            if (on[CODES.indexOf(k.vk)]) continue;
            k.down(false);
            frame.removeView(k);
            keys.remove(i);
        }
        for (int i = 0; i < on.length; i++) {
            if (!on[i]) continue;
            boolean there = false;
            for (Key k : keys) there |= k.vk == CODES.get(i);
            if (!there) findPlace(add(i, 0, 0, 1));
        }
    }

    /** W, A, S and D begin at the left and the arrows at the right, as they lie on a keyboard. The others take what is free. */
    private void findPlace(Key k) {
        int step = dp(SIZES[1] + 8), edge = dp(16), low = frame.getHeight() - dp(64) - step;
        int right = frame.getWidth() - edge - step;
        int column, row = 0;
        boolean arrow = k.vk >= 0x25 && k.vk <= 0x28;
        if (k.vk == 'W' || k.vk == 0x26) {
            column = 1;
            row = 1;
        } else column = k.vk == 'A' || k.vk == 0x25 ? 0 : k.vk == 'S' || k.vk == 0x28 ? 1 : k.vk == 'D' || k.vk == 0x27 ? 2 : -1;
        if (column >= 0 && k.putAt(arrow ? right - (2 - column) * step : edge + column * step, low - row * step)) return;
        for (int y = low; y >= 0; y -= step)
            for (int x = right; x >= edge; x -= step)
                if (k.putAt(x, y)) return;
        k.placeX = k.placeY = .5f;  // no room: on top of the others, to be drawn away
        k.place();
    }

    private int dp(float v) {
        return Math.round(v * density);
    }

    private final class Key extends TextView {
        final int vk;
        int size = 1;
        float placeX, placeY;  // where in the room it has, 0 to 1
        private boolean down, drawn;
        private float fromX, fromY, x, y;

        Key(String name, int vk) {
            super(frame.getContext());
            this.vk = vk;
            setText(name);
            setContentDescription(name);
            setGravity(Gravity.CENTER);
            setMaxLines(1);
            setPadding(dp(3), 0, dp(3), 0);
            setAutoSizeTextTypeUniformWithConfiguration(7, 18, 1, TypedValue.COMPLEX_UNIT_SP);
            setFocusable(false);
        }

        int side() {
            return dp(SIZES[size]);
        }

        void place() {
            setX(placeX * Math.max(0, frame.getWidth() - side()));
            setY(placeY * Math.max(0, frame.getHeight() - side()));
        }

        private void at(float x, float y) {
            float w = frame.getWidth() - side(), h = frame.getHeight() - side();
            placeX = w <= 0 ? 0 : Math.max(0, Math.min(1, x / w));
            placeY = h <= 0 ? 0 : Math.max(0, Math.min(1, y / h));
            place();
        }

        /** Whether it is free there. */
        boolean putAt(int x, int y) {
            if (x < 0 || y < 0) return false;
            for (Key k : keys)
                if (k != this && x < k.getX() + k.side() && k.getX() < x + side() && y < k.getY() + k.side() && k.getY() < y + side()) return false;
            at(x, y);
            return true;
        }

        void color() {
            GradientDrawable back = new GradientDrawable();
            back.setColor(down ? 0xFF3B82F6 : getContext().getColor(R.color.dock));
            back.setStroke(dp(moving ? 2 : 1), moving ? 0xFF3B82F6 : getContext().getColor(R.color.dock_line));
            back.setCornerRadius(dp(12));
            setBackground(back);
            setTextColor(down ? 0xFFFFFFFF : getContext().getColor(R.color.dock_ink));
            setAlpha(moving || down ? 1 : SEE_THROUGH);
        }

        /** A key that is held comes again and again, as on a keyboard. */
        private final Runnable again = new Runnable() {
            @Override
            public void run() {
                if (!down) return;
                panel.screenKey(vk, true);
                postDelayed(this, REPEAT_MS);
            }
        };

        void down(boolean on) {
            if (on == down) return;
            down = on;
            panel.screenKey(vk, on);
            removeCallbacks(again);
            if (on && (vk < 0x10 || vk > 0x12)) postDelayed(again, REPEAT_AFTER_MS);
            color();
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            int what = e.getActionMasked();
            if (!moving) {
                if (what == MotionEvent.ACTION_DOWN) down(true);
                else if (what == MotionEvent.ACTION_UP || what == MotionEvent.ACTION_CANCEL) down(false);
                return true;
            }
            switch (what) {
                case MotionEvent.ACTION_DOWN:
                    fromX = e.getRawX();
                    fromY = e.getRawY();
                    x = getX();
                    y = getY();
                    drawn = false;
                    break;
                case MotionEvent.ACTION_MOVE:
                    float dx = e.getRawX() - fromX, dy = e.getRawY() - fromY;
                    if (!drawn && Math.hypot(dx, dy) < ViewConfiguration.get(getContext()).getScaledTouchSlop()) break;
                    drawn = true;
                    at(x + dx, y + dy);
                    break;
                case MotionEvent.ACTION_UP:
                    if (!drawn) {  // another size, around the same middle
                        float half = side() / 2f;
                        size = (size + 1) % SIZES.length;
                        ViewGroup.LayoutParams p = getLayoutParams();
                        p.width = p.height = side();
                        setLayoutParams(p);
                        at(x + half - side() / 2f, y + half - side() / 2f);
                    }
                    keep();
                    break;
                case MotionEvent.ACTION_CANCEL:
                    keep();
            }
            return true;
        }
    }
}
