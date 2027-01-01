package com.pocketnt.app;

import android.content.Context;
import android.graphics.Color;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** The keys of a PC that a phone's keyboard has not, in a row above it. Ctrl and the like wait for the next key. */
final class KeyRow extends HorizontalScrollView {
    private static final int COPY = -100, PASTE = -101;
    private static final String[] NAMES = {"Esc", "Tab", "Ctrl", "Alt", "Shift", "Win", "^C", "^V", "←", "↑", "↓", "→", "Del", "Home", "End",
        "PgUp", "PgDn", "F1", "F2", "F3", "F4", "F5", "F6", "F7", "F8", "F9", "F10", "F11", "F12"};
    private static final int[] KEYS = {0x1B, 0x09, -PanelView.CTRL, -PanelView.ALT, -PanelView.SHIFT, -PanelView.WIN,
        COPY, PASTE, 0x25, 0x26, 0x28, 0x27, 0x2E, 0x24, 0x23, 0x21, 0x22,
        0x70, 0x71, 0x72, 0x73, 0x74, 0x75, 0x76, 0x77, 0x78, 0x79, 0x7A, 0x7B};

    private final List<TextView> buttons = new ArrayList<>();
    private final PanelView panel;
    private int ink;

    KeyRow(Context ctx, PanelView panel) {
        super(ctx);
        setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(ctx);
        float d = getResources().getDisplayMetrics().density;
        for (int i = 0; i < KEYS.length; i++) {
            int key = KEYS[i];
            TextView t = key != -PanelView.WIN ? new TextView(ctx) : new TextView(ctx) {
                @Override protected void onDraw(android.graphics.Canvas canvas) {
                    drawWinKey(this, canvas);
                }
            };
            t.setText(NAMES[i]);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            t.setGravity(Gravity.CENTER);
            t.setMinWidth(Math.round(44 * d));
            t.setPadding(Math.round(10 * d), 0, Math.round(10 * d), 0);
            t.setFocusable(false);
            t.setOnClickListener(v -> {
                if (key == COPY) panel.combo(0x11, 0x43);
                else if (key == PASTE) panel.combo(0x11, 0x56);
                else if (key == -PanelView.WIN && (panel.latched() & PanelView.WIN) != 0) {
                    panel.latch(PanelView.WIN);
                    panel.press(0x5B);
                } else if (key < 0) panel.latch(-key);
                else panel.press(key);
            });
            buttons.add(t);
            row.addView(t, new LinearLayout.LayoutParams(-2, -1));
        }
        addView(row, new LayoutParams(-2, -1));
        this.panel = panel;
        panel.onLatched(this::showLatched);
        color();
        setVisibility(View.GONE);
    }

    static void drawWinKey(TextView key, android.graphics.Canvas canvas) {
        float cx = key.getWidth() / 2f, cy = key.getHeight() / 2f;
        float size = Math.min(7 * key.getResources().getDisplayMetrics().density, Math.min(cx, cy) * .66f);
        // A centered, single-line TextView can have a large negative scroll offset.
        cx += key.getScrollX();
        cy += key.getScrollY();
        float gap = Math.max(.5f, size / 10);
        android.graphics.Paint paint = key.getPaint();
        paint.setColor(key.getCurrentTextColor());
        canvas.drawRect(cx - size, cy - size, cx - gap, cy - gap, paint);
        canvas.drawRect(cx + gap, cy - size, cx + size, cy - gap, paint);
        canvas.drawRect(cx - size, cy + gap, cx - gap, cy + size, paint);
        canvas.drawRect(cx + gap, cy + gap, cx + size, cy + size, paint);
    }

    /** In the colours of now. */
    void color() {
        setBackgroundColor(getContext().getColor(R.color.keys));
        ink = getContext().getColor(R.color.ink);
        for (TextView t : buttons) t.setTextColor(ink);
        showLatched();
    }

    private void showLatched() {
        for (int i = 0; i < KEYS.length; i++) {
            if (KEYS[i] >= 0) continue;
            boolean latched = (panel.latched() & -KEYS[i]) != 0;
            buttons.get(i).setBackgroundColor(latched ? 0xFF0067C0 : 0);
            buttons.get(i).setTextColor(latched ? Color.WHITE : ink);
        }
    }
}
