package com.pocketnt.app;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** The Oh My Term keyboard runs offline. Only key strokes and committed text go to Windows. */
final class SoftKeys extends FrameLayout {
    private static final String SOURCE = "https://github.com/oh-my-term/oh-my-term";
    private static final String THEME = "keyboard theme";
    static final String CAST_SAFE_LEFT = "external keyboard safe left";
    private static final String AUTO = "portrait soft keyboard";
    private static final String PREFERRED = "prefer built in keyboard";
    private final ClipboardManager clipboard;
    private final ClipboardManager.OnPrimaryClipChangedListener changed = this::refreshClipboard;
    private final PanelActivity host;
    private final PanelView panel;
    private final SharedPreferences prefs;
    private final RectF keys = new RectF();
    private WebView web;
    private boolean portrait;
    private final boolean embedded;

    SoftKeys(PanelActivity host, PanelView panel) {
        this(host, panel, false);
    }

    SoftKeys(PanelActivity host, PanelView panel, boolean embedded) {
        super(host);
        this.embedded = embedded;
        this.host = host;
        clipboard = host.getSystemService(ClipboardManager.class);
        this.panel = panel;
        prefs = host.getSharedPreferences("app", Context.MODE_PRIVATE);
        setVisibility(GONE);
        if (embedded) return;
        panel.onBuiltInKeyboard(this::openPreferred);
        panel.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            LayoutParams lp = (LayoutParams) getLayoutParams();
            if (lp.width != r - l || lp.height != b - t || lp.leftMargin != l || lp.topMargin != t) {
                lp.width = r - l;
                lp.height = b - t;
                lp.leftMargin = l;
                lp.topMargin = t;
                setLayoutParams(lp);
            }
            boolean upright = getResources().getConfiguration().orientation == Configuration.ORIENTATION_PORTRAIT;
            if (portrait == upright) return;
            portrait = upright;
            reserve(0);
            if (host instanceof MainActivity && prefs.getBoolean(AUTO, false)) {
                if (portrait) post(() -> {
                    if (portrait && !host.isExternalOutputActive() && isAttachedToWindow() && getVisibility() != VISIBLE) toggle();
                });
            }
        });
    }

    // Let touches outside the keyboard and its popups through to PanelView.
    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (!embedded && event.getActionMasked() == MotionEvent.ACTION_DOWN
                && !keys.contains(event.getX() / getWidth(), event.getY() / getHeight())) return false;
        return super.dispatchTouchEvent(event);
    }

    private boolean openPreferred() {
        if (!prefs.getBoolean(PREFERRED, false)) return false;
        boolean visible = getVisibility() == VISIBLE;
        toggle();
        return visible || getVisibility() == VISIBLE;
    }

    // The Android and Windows clips already mirror each other through Session.
    // Only read text for the open history panel. No background polling.
    private void refreshClipboard() {
        if (web != null && isShown() && host.hasWindowFocus())
            web.evaluateJavascript("window.refreshClipboard?.()", null);
    }

    void toggle() {
        if (getVisibility() == VISIBLE) {
            close();
            return;
        }
        if (web == null) {
            try {
                load();
            } catch (IOException | RuntimeException error) {
                dispose();
                Toast.makeText(host, error.toString(), Toast.LENGTH_LONG).show();
                return;
            }
        }
        panel.showKeyboard(false);
        setVisibility(VISIBLE);
        clipboard.addPrimaryClipChangedListener(changed);
        web.evaluateJavascript("window.refreshKeys?.()", null);
        if (!embedded) host.softChanged();
        panel.requestFocus();
    }

    // Independent of the Windows desktop theme. 0 follows Android, 1 is light, 2 is dark.
    static boolean light(Context context) {
        int mode = context.getSharedPreferences("app", Context.MODE_PRIVATE).getInt(THEME, 0);
        if (mode != 0) return mode == 1;
        Configuration system = android.content.res.Resources.getSystem().getConfiguration();
        return (system.uiMode & Configuration.UI_MODE_NIGHT_MASK) != Configuration.UI_MODE_NIGHT_YES;
    }

    void refreshTheme() {
        if (web != null) web.evaluateJavascript("window.refreshKeyboardTheme?.()", null);
    }

    void reset() {
        if (web != null) web.evaluateJavascript("window.resetKeys?.()", null);
    }

    void close() {
        if (getVisibility() != VISIBLE) return;
        giveWay();
        release();
    }

    /** Nothing covers the place below the desktop any more, unless this keyboard is what comes next. */
    void release() {
        if (getVisibility() != VISIBLE) reserve(0);
    }

    /** Android's keyboard takes the place of this one, which stays reserved until that one goes, too. */
    void giveWay() {
        if (getVisibility() != VISIBLE) return;
        reset();
        clipboard.removePrimaryClipChangedListener(changed);
        setVisibility(GONE);
        if (!embedded) host.softChanged();
        panel.requestFocus();
    }

    private void dispose() {
        if (web == null) return;
        clipboard.removePrimaryClipChangedListener(changed);
        removeView(web);
        web.destroy();
        web = null;
    }

    @Override protected void onDetachedFromWindow() {
        dispose();
        super.onDetachedFromWindow();
    }

    private void load() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream in = getResources().openRawResource(R.raw.omta)) {
            byte[] buffer = new byte[16384];
            int n;
            while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
        }
        web = new WebView(host);
        WebSettings settings = web.getSettings();
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setBlockNetworkLoads(true);
        settings.setDomStorageEnabled(true);
        settings.setJavaScriptEnabled(true);
        web.setWebChromeClient(new android.webkit.WebChromeClient());
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return true;
            }
        });
        web.setBackgroundColor(Color.TRANSPARENT);
        web.setVerticalScrollBarEnabled(false);
        web.setHorizontalScrollBarEnabled(false);
        web.addJavascriptInterface(new Input(), "Phone");
        addView(web, new LayoutParams(-1, -1));
        web.loadDataWithBaseURL("https://keyboard.invalid/", out.toString(StandardCharsets.UTF_8.name()),
                "text/html", "UTF-8", null);
    }

    // Only a portrait dock reserves space. Keep it while Android's keyboard is there instead, so that
    // Windows does not change its resolution twice. Closing, rotation or a floating keyboard clears it.
    private void reserve(int height) {
        if (embedded || height == panel.getPaddingBottom() || !(host instanceof MainActivity)) return;
        panel.setPadding(0, 0, 0, height);
        panel.post(host::onSize);
    }

    private final class Input {
        private void active(Runnable action) {
            post(() -> {
                if (web != null && isShown() && host.hasWindowFocus()) action.run();
            });
        }

        @JavascriptInterface public boolean embedded() { return embedded; }

        @JavascriptInterface public void bounds(float docked, boolean landscape, float l, float t, float r, float b) {
            post(() -> {
                if (embedded || web == null || landscape != (getWidth() > getHeight())) return;
                keys.set(l, t, r, b);
                if (portrait && !landscape && isShown() && docked >= 0 && docked < 1)
                    reserve(Math.round(docked * panel.getHeight()));
            });
        }

        @JavascriptInterface public void press(int vk, int mask) {
            if (vk < 1 || vk > 254 || mask < 0 || mask > 15) return;
            active(() -> {
                if (panel.latched() != mask) panel.latch(panel.latched() ^ mask);
                panel.press(vk);
            });
        }

        @JavascriptInterface public void text(String text) {
            if (text != null) active(() -> panel.softText(text));
        }

        @JavascriptInterface public void hide() {
            active(SoftKeys.this::close);
        }

        @JavascriptInterface public void ime() {
            active(() -> {
                giveWay();
                panel.showKeyboard(true);
                postDelayed(() -> {  // it may not come, as with a keyboard with keys
                    if (!host.keyboardShown) release();
                }, 1500);
            });
        }

        @JavascriptInterface public boolean castSafeLeft() {
            return prefs.getBoolean(CAST_SAFE_LEFT, true);
        }

        @JavascriptInterface public void setCastSafeLeft(boolean on) {
            active(() -> {
                prefs.edit().putBoolean(CAST_SAFE_LEFT, on).apply();
                host.matchCastInset();
            });
        }

        @JavascriptInterface public int keyboardTheme() { return prefs.getInt(THEME, 0); }
        @JavascriptInterface public boolean lightKeyboard() { return light(host); }
        @JavascriptInterface public void setKeyboardTheme(int mode) {
            if (mode < 0 || mode > 2) return;
            active(() -> {
                prefs.edit().putInt(THEME, mode).apply();
                host.keyboardColors();
            });
        }

        @JavascriptInterface public boolean autoOpen() { return prefs.getBoolean(AUTO, false); }
        @JavascriptInterface public void setAutoOpen(boolean on) {
            active(() -> prefs.edit().putBoolean(AUTO, on).apply());
        }

        @JavascriptInterface public boolean preferred() { return prefs.getBoolean(PREFERRED, false); }
        @JavascriptInterface public void setPreferred(boolean on) {
            active(() -> prefs.edit().putBoolean(PREFERRED, on).apply());
        }

        @JavascriptInterface public String readClipboard() {
            ClipData data = clipboard.getPrimaryClip();
            if (data == null || data.getItemCount() == 0) return "";
            CharSequence text = data.getItemAt(0).getText();
            return text == null || text.length() > 100000 ? "" : text.toString();
        }

        @JavascriptInterface public void paste(String text) {
            if (text == null || text.isEmpty() || text.length() > 100000) return;
            active(() -> {
                clipboard.setPrimaryClip(ClipData.newPlainText("PocketNT", text));
                host.session.sendClipboard();
                panel.combo(0x11, 0x56);
            });
        }

        @JavascriptInterface public void about() {
            active(() -> new AlertDialog.Builder(host).setTitle(host.getString(R.string.pnt_soft_title) + " · Oh My Term")
                    .setMessage(host.getString(R.string.pnt_soft_credit) + "\n" + SOURCE + "\n\n"
                            + host.getString(R.string.pnt_soft_win))
                    .setPositiveButton("Oh My Term", (d, w) -> Help.open(host, SOURCE))
                    .setNegativeButton(R.string.pnt_close, null).show());
        }
    }
}
