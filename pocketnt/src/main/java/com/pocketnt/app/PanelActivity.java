package com.pocketnt.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.hardware.input.InputManager;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.LocaleList;
import android.os.Looper;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.window.OnBackInvokedDispatcher;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;

/** What the desktop and the windows of single programs have in common: the panel, its bar and the keys. */
abstract class PanelActivity extends Activity implements Link.Listener {
    protected Session session;
    protected PanelView panel;
    protected FrameLayout bar;
    private LinearLayout barPages;
    private TextView barClose;
    private ScrollView barFrame;
    private LinearLayout front, more;  // the pages of the bar: what everyone needs, and the rest
    private MouseDock mouseDock;
    private ScreenKeys screenKeys;
    private WinKeyboard winKeyboard;
    boolean keyboardShown;  // Android's
    protected final Handler main = new Handler(Looper.getMainLooper());
    private boolean shown;
    private static boolean keepsCrashes;
    private LocaleList language;
    private String theme;
    private TextView handle;
    private KeyRow keys;
    private SoftKeys soft;
    private LinearLayout externalBar;
    private final java.util.List<TextView> externalChips = new java.util.ArrayList<>();
    private LinearLayout externalTop;
    private TextView externalReturn;
    private int externalLeftInset;
    private TextView externalResolution;
    private TextView externalStatus, externalKeysButton, externalSoftButton, externalImeButton;
    private TextView externalPadButton, externalNumButton, externalHideButton, externalGrip;
    private ExternalKeyboard externalKeys;
    private boolean wantsExternalKeys, useSoft, useNumbers, rightHidden, compactExternal;

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(Older.themed(base));
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        session = Session.get(this);
        language = getResources().getConfiguration().getLocales();
        theme = theme(getResources().getConfiguration());
        session.setTheme(theme);
        if (!keepsCrashes) Report.keepCrashes(getApplicationContext());
        keepsCrashes = true;
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::onBackPressed);
        }
    }

    /**
     * Another language does not make a new activity, as it would by itself: without the old one Windows would be turned
     * off, or its program started once more.
     */
    @Override
    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        keyboardColors();
        if (!theme(c).equals(theme)) {
            theme = theme(c);
            session.setTheme(theme);
            onLook();
        }
        if (c.getLocales().equals(language)) return;
        language = c.getLocales();
        onLook();
        Language.changed(this, session);
    }

    /** Android's theme, or the one chosen for this app, by the name that the shell knows it by (shell/ui.cpp). */
    private static String theme(Configuration c) {
        return (c.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES ? "dark" : "light";
    }

    /** What stays on the screen is to be in another language, or to have other colours. */
    protected void onLook() {
        if (panel == null) return;
        handle.setContentDescription(getString(R.string.pnt_bar_handle));
        colorBar();
        keys.color();
        mouseDock.color();
        screenKeys.color();
        if (winKeyboard != null) winKeyboard.color();
        colorKeyboardButton();
        colorModeButton();
        bar.setVisibility(View.GONE);
        makeBar();
        matchModeButton();
        matchWinKeyboard();
    }

    private void colorBar() {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(getColor(R.color.bar));
        bg.setStroke(dp(1), getColor(R.color.bar_line));
        bg.setCornerRadius(dp(12));
        bar.setBackground(bg);
        bar.setClipToOutline(true);
        barClose.setContentDescription(getString(R.string.pnt_close));
        barClose.setTextColor(getColor(R.color.ink));
        GradientDrawable corner = new GradientDrawable();
        corner.setColor((getColor(R.color.ink) & 0xFFFFFF) | 0x16000000);
        float radius = dp(12);
        corner.setCornerRadii(new float[] {0, 0, radius, radius, 0, 0, radius, radius});
        barClose.setBackground(new InsetDrawable(corner, 0, dp(1), dp(1), 0));
        barFrame.setLayoutDirection(getResources().getConfiguration().getLayoutDirection());
        GradientDrawable grip = new GradientDrawable();
        grip.setColor(getColor(R.color.grip));
        grip.setStroke(dp(1), getColor(R.color.grip_line));
        float r = dp(8);
        grip.setCornerRadii(new float[] {0, 0, r, r, r, r, 0, 0});
        handle.setTextColor(getColor(R.color.ink));
        handle.setBackground(new InsetDrawable(grip, -dp(1), 0, dp(12), 0));
        handle.setPadding(0, 0, dp(12), dp(4));  // after the background, which brings its own
    }

    /** What the bar has, in the language of now. */
    protected abstract void fillBar();

    protected void makeBar() {
        barPages.removeAllViews();
        front = page();
        more = page();
        TextView back = line(R.string.pnt_more, R.drawable.ic_menu_back, () -> showMore(false));
        back.setTypeface(back.getTypeface(), android.graphics.Typeface.BOLD);
        back.setContentDescription(getString(R.string.pnt_back));
        more.addView(back);
        more.addView(rule());
        fillBar();
        barTile(R.string.pnt_sleep_label, R.drawable.ic_menu_sleep, 0xFF4656A1, () -> session.sleep.show(this));
        front.addView(rule());
        front.addView(line(R.string.pnt_more, R.drawable.ic_menu_more, () -> showMore(true)));
        View card = card();
        if (card != null) front.addView(card);
        showMore(false);
    }

    /** What the bar's first page has at its end, null for nothing. */
    protected View card() {
        return null;
    }

    private LinearLayout page() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        barPages.addView(l, new LinearLayout.LayoutParams(-1, -2));
        return l;
    }

    private View rule() {
        View v = new View(this);
        v.setBackgroundColor(getColor(R.color.bar_rule));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(1));
        lp.setMargins(dp(4), dp(6), dp(4), dp(6));
        v.setLayoutParams(lp);
        return v;
    }

    private void showMore(boolean on) {
        front.setVisibility(on ? View.GONE : View.VISIBLE);
        more.setVisibility(on ? View.VISIBLE : View.GONE);
        barFrame.scrollTo(0, 0);
    }

    boolean isShown() {
        return shown;
    }

    @Override
    protected void onStart() {
        super.onStart();
        getSystemService(InputManager.class).registerInputDeviceListener(devices, null);
        matchCapture();
        shown = true;
        session.sleep.visibilityChanged();
        if (panel != null) {
            panel.setSmoothWhenZoomed(savedSmoothZoom());
            panel.setStretched(savedStretch());
            panel.setZoomable(savedZoom());
            panel.setThreeFingerMenu(savedThreeFingerMenu());
            screenKeys.read();
            if (winKeyboard != null) {
                winKeyboard.read();
                matchWinKeyboard();
            }
            panel.post(this::onSize);
        }
    }

    /** Android ends what is on a display with the display: on that of Phone Link, when the computer disconnects. The user has closed nothing then. */
    boolean displayGone() {
        return !getWindowManager().getDefaultDisplay().isValid();
    }

    @Override
    protected void onStop() {
        getSystemService(InputManager.class).unregisterInputDeviceListener(devices);
        super.onStop();
        shown = false;
        onSize();
        session.sleep.visibilityChanged();
    }

    /** The panel has another size, or is seen again or no more. */
    protected abstract void onSize();

    /** Where this activity's input goes, null while there is nothing. */
    protected abstract Link link();

    /** The clipboard may only be read while the window has the focus. */
    @Override
    public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) session.nowAt(this);  // also during the setup: the focus does not come again when the desktop takes its place
        if (panel == null) return;
        if (!focused) {
            if (externalKeys != null) externalKeys.release();
            screenKeys.release();
            if (winKeyboard != null) winKeyboard.release();
            if (soft != null) soft.reset();
            panel.releaseKeys();
            if (session.gamepads() != null) session.gamepads().release();
            return;
        }
        Older.hideBars(getWindow());  // Android may have shown them again meanwhile
        keyboardColors();
        session.sendClipboard();
        if (link() != null) link().focus();
        matchCapture();
    }

    // ---- A mouse or trackpad for Windows alone ----

    private TextView captureButton;
    private TextView keysButton;  // the same for a keyboard with keys: its letters do not go to Android's input method first
    private boolean held;  // a game turns its view with the mouse, which would stop at the edge of the screen

    private boolean wantsCapture() {
        return getSharedPreferences("app", MODE_PRIVATE).getBoolean("capture", false);
    }

    /** Android gives the pointer to one window that has the focus, and takes it back with the focus. */
    protected void matchCapture() {
        if (panel == null) return;
        boolean on = (wantsCapture() || held || isExternalOutputActive()) && hasWindowFocus() && bar.getVisibility() != View.VISIBLE && hasMouse();
        if (on && !panel.hasPointerCapture()) {
            // From 17 on Android makes a mouse out of a trackpad, unless asked for its fingers.
            // View.POINTER_CAPTURE_MODE_ABSOLUTE and the int overload are API 37; the
            // Qodroid app module still compiles against API 36.1, so reach them by reflection.
            if (Build.VERSION.SDK_INT >= 37) requestAbsolutePointerCapture(panel);
            else panel.requestPointerCapture();
        } else if (!on && panel.hasPointerCapture()) panel.releasePointerCapture();
        if (captureButton == null) return;
        final boolean keys = getSharedPreferences("app", MODE_PRIVATE).getBoolean("keys_windows", false);
        panel.keysForWindows(keys);
        keysButton.setVisibility(PanelView.hasKeyboard() ? View.VISIBLE : View.GONE);
        keysButton.setText(keys ? "\u2713 " + getString(R.string.pnt_bar_keys) : getString(R.string.pnt_bar_keys));
        captureButton.setVisibility(hasMouse() ? View.VISIBLE : View.GONE);
        captureButton.setText(wantsCapture() ? "\u2713 " + getString(R.string.pnt_bar_capture) : getString(R.string.pnt_bar_capture));
    }

    /** View.POINTER_CAPTURE_MODE_ABSOLUTE (API 37) via reflection for older compile SDKs. */
    private static void requestAbsolutePointerCapture(View view) {
        try {
            View.class.getMethod("requestPointerCapture", int.class).invoke(view, 1);
        } catch (ReflectiveOperationException | RuntimeException e) {
            view.requestPointerCapture();
        }
    }

    /** Whether the desktop is currently projected onto an external display. */
    protected boolean isExternalOutputActive() {
        return false;
    }

    /** Switches between the external display and the phone screen. */
    protected void onSwitchDisplayPressed() {
    }

    // One that is connected while the desktop is there counts, too.
    private final InputManager.InputDeviceListener devices = new InputManager.InputDeviceListener() {
        @Override
        public void onInputDeviceAdded(int id) {
            matchCapture();
        }

        @Override
        public void onInputDeviceRemoved(int id) {
            matchCapture();
        }

        @Override
        public void onInputDeviceChanged(int id) {
            matchCapture();
        }
    };

    private static boolean hasMouse() {
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice d = InputDevice.getDevice(id);
            // Once it is ours alone, a mouse is one with SOURCE_MOUSE_RELATIVE instead.
            if (d != null && !d.isVirtual() && (d.supportsSource(InputDevice.SOURCE_MOUSE) || d.supportsSource(InputDevice.SOURCE_MOUSE_RELATIVE) || d.supportsSource(InputDevice.SOURCE_TOUCHPAD))) return true;
        }
        return false;
    }

    protected void addCaptureButton() {
        captureButton = barButton(R.string.pnt_bar_capture, R.drawable.ic_menu_capture, () -> {
            boolean on = !wantsCapture();
            getSharedPreferences("app", MODE_PRIVATE).edit().putBoolean("capture", on).apply();
            matchCapture();
            Toast.makeText(this, on ? R.string.pnt_capture_on : R.string.pnt_capture_off, Toast.LENGTH_LONG).show();
        });
        keysButton = barButton(R.string.pnt_bar_keys, R.drawable.ic_menu_keyboard, () -> {
            final var settings = getSharedPreferences("app", MODE_PRIVATE);
            settings.edit().putBoolean("keys_windows", !settings.getBoolean("keys_windows", false)).apply();
            matchCapture();
        });
        matchCapture();
    }

    /** Game controllers are for Windows, but for while a menu of the app is open, which they can walk through. */
    private Gamepads gamepads() {
        return panel != null && panel.isShown() && bar.getVisibility() != View.VISIBLE ? session.gamepads() : null;
    }

    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent e) {
        Gamepads pads = gamepads();
        return (pads != null && pads.motion(e)) || super.dispatchGenericMotionEvent(e);
    }

    private static final int KEY_ESC = 1;  // Linux' number of the key
    private long escaped;                  // when Esc was last pressed or let go on a keyboard

    /** Whether Back is only the Esc of a keyboard, which Windows got already. */
    protected boolean backIsEscape() {
        return SystemClock.uptimeMillis() - escaped < 300;
    }

    /** What is typed on a keyboard is for Windows, also when a button had the focus or nothing had. */
    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (PanelView.fromKeyboard(e) && e.getScanCode() == KEY_ESC) {
            // Some phones make Back of it, or send Back as well.
            escaped = SystemClock.uptimeMillis();
            if (e.getKeyCode() == KeyEvent.KEYCODE_BACK)
                e = new KeyEvent(e.getDownTime(), e.getEventTime(), e.getAction(), KeyEvent.KEYCODE_ESCAPE, e.getRepeatCount(), e.getMetaState(),
                        e.getDeviceId(), e.getScanCode(), e.getFlags(), e.getSource());
        }
        Gamepads pads = gamepads();
        if (pads != null && pads.key(e)) return true;
        if (panel != null && panel.isShown() && !panel.hasFocus() && bar.getVisibility() != View.VISIBLE && PanelView.fromKeyboard(e))
            panel.requestFocus();
        return super.dispatchKeyEvent(e);
    }

    /** Win, Alt+Tab and the like come to Windows, where Android can leave them to an app (from 17 on). */
    private void captureKeys() {
        if (Build.VERSION.SDK_INT < 37) return;
        WindowManager.LayoutParams at = getWindow().getAttributes();
        at.setKeyboardCaptureEnabled(true);
        getWindow().setAttributes(at);
    }

    protected static final String PREF_DISPLAY_SCALE = "display_scale_percent";
    protected static final String PREF_SMOOTH_ZOOM = "display_smooth_zoom", PREF_ZOOM = "display_zoom",
            PREF_THREE_FINGER_MENU = "three_finger_menu";
    protected static final String PREF_RES_SCALE = "display_res_percent";
    protected static final String PREF_RES_W = "display_res_w";
    protected static final String PREF_RES_H = "display_res_h";
    protected static final int MIN_SCALE_PERCENT = 100;
    protected static final int MAX_SCALE_PERCENT = 350;
    /** Saved display scale percent (0 = Auto, or 100..350). */
    protected int savedDisplayScale() {
        int pct = getSharedPreferences("app", MODE_PRIVATE).getInt(PREF_DISPLAY_SCALE, 0);
        if (pct <= 0) return 0;
        return Math.max(MIN_SCALE_PERCENT, Math.min(MAX_SCALE_PERCENT, pct));
    }

    /** Whether zoomed/scaled frames use bilinear filtering (1:1 frames always stay crisp). */
    /** Whether a picture of another shape than the screen is stretched over all of it. */
    protected boolean savedStretch() {
        return getSharedPreferences("app", MODE_PRIVATE).getBoolean("display_stretch", false);
    }

    protected boolean savedSmoothZoom() {
        return getSharedPreferences("app", MODE_PRIVATE).getBoolean(PREF_SMOOTH_ZOOM, true);
    }

    /** Whether two fingers zoom the picture. They scroll in any case. */
    protected boolean savedZoom() {
        return getSharedPreferences("app", MODE_PRIVATE).getBoolean(PREF_ZOOM, true);
    }

    /** Whether a three-finger tap toggles the menu bar. Disabled by default. */
    protected boolean savedThreeFingerMenu() {
        return getSharedPreferences("app", MODE_PRIVATE).getBoolean(PREF_THREE_FINGER_MENU, false);
    }

    protected boolean portrait() {
        return getResources().getConfiguration().orientation == Configuration.ORIENTATION_PORTRAIT;
    }

    protected String displayProfile() {
        return portrait() ? "portrait " : "landscape ";
    }

    /** A display setting saved before profiles existed remains the fallback for both orientations. */
    protected int displayValue(String key, int fallback) {
        SharedPreferences prefs = getSharedPreferences("app", MODE_PRIVATE);
        return prefs.getInt(displayProfile() + key, prefs.getInt(key, fallback));
    }

    /** Saved render resolution percent (100 = Native, 75, 50, 35, 25, or 0 = Custom WxH). */
    protected int savedResScale() {
        int r = displayValue(PREF_RES_SCALE, 100);
        if (r == 0 || r == 25 || r == 35 || r == 50 || r == 75 || r == 100) return r;
        return 100;
    }

    protected int savedCustomResW() {
        return Math.max(320, Math.min(4096, displayValue(PREF_RES_W, 1280)));
    }

    protected int savedCustomResH() {
        return Math.max(240, Math.min(4096, displayValue(PREF_RES_H, 720)));
    }

    /** How large Windows shows things: on a phone's screen about twice as large as on a monitor, so that they can be touched. */
    protected float scale() {
        if ((getResources().getConfiguration().uiMode & Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_DESK) return 1;
        return Math.max(1, getResources().getDisplayMetrics().density / 1.4f);
    }

    /** Automatic DPI for this screen when no custom display scale is chosen. */
    protected int autoDpi() {
        if (Gpu.unfit()) return 96;  // the CPU draws everything: fewer pixels matter more than sharp ones
        if (isExternalOutputActive()) {
            int w = session != null ? session.external().rawWidth() : 0;
            if (w >= 3200) return 192;
            if (w >= 2400) return 120;
            return 96;
        }
        return Math.min(480, 24 * (int) (4 * scale() + 0.25f));
    }

    /** The DPI for the current display, including automatic scaling at reduced resolutions. */
    protected int configuredDpi() {
        int pct = savedDisplayScale();
        if (pct > 0) return Math.max(96, Math.min(480, Math.round(96f * pct / 100f)));
        int baseDpi = autoDpi();
        int res = savedResScale();
        if (res == 0) {
            int pw = (panel != null && panel.getWidth() > 0) ? panel.getWidth() : getResources().getDisplayMetrics().widthPixels;
            int ph = (panel != null && panel.getHeight() > 0) ? panel.getHeight() : getResources().getDisplayMetrics().heightPixels;
            float ratio = Math.min(1f, Math.min(savedCustomResW() / (float) Math.max(1, pw), savedCustomResH() / (float) Math.max(1, ph)));
            return Math.max(96, Math.min(480, Math.round(baseDpi * ratio)));
        }
        if (res < 100) return Math.max(96, Math.min(480, Math.round(baseDpi * res / 100f)));
        return baseDpi;
    }

    /** The DPI for Windows, in the steps it has itself, so that a pixel of its is one of the screen: text is sharp then. */
    protected int desktopDpi() {
        int running = session.dpi();
        if (running > 0) return running;
        Gpu.decide(this);
        return configuredDpi();
    }

    /** Windows' pixels for the panel. */
    protected int[] desktopSize() {
        if (panel == null) return new int[] {0, 0};
        int w = panel.getWidth(), h = panel.getHeight();
        if (w <= 0 || h <= 0) return new int[] {0, 0};
        int resPct = savedResScale();
        if (resPct == 0) resPct = 100;  // Custom WxH applies to the main desktop, not popped-out windows
        boolean custom = savedDisplayScale() > 0;
        if (custom) {
            int rw = Math.round(w * resPct / 100f), rh = Math.round(h * resPct / 100f);
            return new int[] {Math.max(320, rw), Math.max(240, rh)};
        }
        float each = Math.max(1, scale() * 96 / autoDpi());
        if (each < 1.2f) each = 1;  // things are a little larger or smaller, but sharp
        int rw = Math.round(w / each * resPct / 100f), rh = Math.round(h / each * resPct / 100f);
        return new int[] {Math.max(320, rw), Math.max(240, rh)};
    }

    /** The largest size of a shape such as 16:9 within another one, turned like that. A shape of 0:0 is any. */
    static int[] shaped(int w, int h, int across, int down) {
        if (across <= 0 || down <= 0 || w <= 0 || h <= 0) return new int[] {w, h};
        if (h > w) {  // upright
            int turned = across;
            across = down;
            down = turned;
        }
        if ((long) w * down > (long) h * across) w = Math.round(h * (float) across / down);
        else h = Math.round(w * (float) down / across);
        return new int[] {w, h};
    }

    /**
     * How far from the sides things have to stay, in Windows' pixels, so that the round corners of the screen do not
     * cut the clock, Start or a window's buttons. 0 on a screen, or in a part of it, that has none.
     */
    protected int edge() {
        WindowInsets in = panel.getRootWindowInsets();
        int[] size = desktopSize();
        if (in == null || size[0] <= 0) return 0;
        if (clear.left > 0 && clear.right > 0) return 0;  // the panel itself is already inside the corners
        double scale = Math.min(panel.getWidth() / (double) size[0], panel.getHeight() / (double) size[1]), r = Older.corner(in) / scale;
        // The lowest line of the clock is 8 pixels above the edge, and the taskbar leaves 12 beside it anyway, at 96 DPI.
        // Black bars around the desktop keep it from the corners, too.
        double beside = Math.max(0, panel.getWidth() / scale - size[0]) / 2, below = Math.max(0, panel.getHeight() / scale - size[1]) / 2;
        double unit = desktopDpi() / 96.0, up = Math.max(0, r - below - 8 * unit);
        return (int) Math.max(0, Math.ceil(r - Math.sqrt(r * r - up * up) - beside - 12 * unit));
    }

    // ---- The camera and Android's gesture bar ----

    private Insets clear = Insets.NONE;  // what the panel leaves free, if the user wants so
    private int beside;                  // and what it leaves free at the left and the right for another reason

    protected boolean staysClear() {
        return getSharedPreferences("app", MODE_PRIVATE).getBoolean("stay clear", false);
    }

    protected void keepClear(WindowInsets in) {
        boolean wide = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        if (in == null || !staysClear()) clear = Insets.NONE;
        else if (wide) clear = Older.landscapeEdges(in, dp(16), dp(28));
        else clear = Insets.max(Older.camera(in), Insets.of(0, 0, 0, Older.navigation(in)));
        if (winKeyboard != null) winKeyboard.setBottomInset(clear.bottom);
        sideCamera = wide && in != null ? Older.camera(in) : Insets.NONE;
        placeShortcuts(sideCamera);
        placePanel(beside);
    }

    private LinearLayout shortcuts;
    private View phoneControl;

    /** Use the space opposite a camera hole, only when there is room for three touch targets. */
    private void placeShortcuts(Insets cut) {
        if (shortcuts == null) return;
        boolean left = cut.right > 0 && cut.left == 0;
        boolean right = cut.left > 0 && cut.right == 0;
        if (clear.left < dp(36) || !(left || right) || keyboardShown || isExternalOutputActive()
                || bar.getVisibility() == View.VISIBLE || taskbarButton() == 0 || panel.getHeight() < dp(200)) {
            shortcuts.setVisibility(View.GONE);
            return;
        }
        FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) shortcuts.getLayoutParams();
        int gravity = (left ? Gravity.LEFT : Gravity.RIGHT) | Gravity.CENTER_VERTICAL;
        if (p.width != clear.left || p.gravity != gravity) {
            p.width = clear.left;
            p.gravity = gravity;
            shortcuts.setLayoutParams(p);
        }
        boolean canProject = this instanceof MainActivity && panel.getHeight() >= dp(248)
                && ExternalOutput.externalDisplays(this).length > 0;
        phoneControl.setVisibility(canProject ? View.VISIBLE : View.GONE);
        shortcuts.setVisibility(View.VISIBLE);
    }

    private Insets sideCamera = Insets.NONE;

    private View shortcut(int icon, int label, Runnable action) {
        android.widget.ImageButton b = new android.widget.ImageButton(this, null, android.R.attr.borderlessButtonStyle);
        b.setImageResource(icon);
        b.setContentDescription(getString(label));
        b.setFocusable(false);
        b.setOnClickListener(v -> action.run());
        shortcuts.addView(b, new LinearLayout.LayoutParams(-1, dp(48)));
        return b;
    }

    /** Puts the panel where it is to be. False if it was there already. */
    protected boolean placePanel(int beside) {
        this.beside = beside;
        FrameLayout.LayoutParams at = (FrameLayout.LayoutParams) panel.getLayoutParams();
        // The touchpad receives gestures through the transparent area of the controls.
        // Its hit area must reach both edges even when the phone desktop has safe margins.
        boolean pad = panel.isExternalTouchpad();
        int left = pad ? 0 : clear.left + beside, right = pad ? 0 : clear.right + beside;
        int top = pad ? 0 : clear.top, bottom = pad ? 0 : clear.bottom;
        if (Math.abs(at.leftMargin - left) <= 4 && Math.abs(at.rightMargin - right) <= 4 && at.topMargin == top && at.bottomMargin == bottom) return false;
        at.setMargins(left, top, right, bottom);
        // Later: this can be within a layout, as when the phone is turned, which would forget it.
        panel.post(() -> {
            if (panel == null) return;
            panel.setLayoutParams(at);
            panel.post(this::onSize);
        });
        return true;
    }

    // ---- The panel ----

    protected void showPanel() {
        captureKeys();
        FrameLayout frame = new FrameLayout(this);
        frame.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);  // the bar is at the left edge in every language
        frame.setBackgroundColor(Color.BLACK);
        panel = new PanelView(this);
        panel.setPointerSize(pointerSize());
        panel.setSmoothWhenZoomed(savedSmoothZoom());
        panel.setStretched(savedStretch());
        panel.setZoomable(savedZoom());
        panel.setThreeFingerMenu(savedThreeFingerMenu());
        frame.addView(panel, new FrameLayout.LayoutParams(-1, -1));
        addExternalBar(frame);
        shortcuts = new LinearLayout(this);
        shortcuts.setOrientation(LinearLayout.VERTICAL);
        shortcuts.setVisibility(View.GONE);
        shortcut(R.drawable.ic_menu_more, R.string.pnt_bar_handle, () -> showBar(true));
        shortcut(R.drawable.ic_menu_keyboard, R.string.pnt_bar_keyboard, () -> panel.toggleKeyboard());
        shortcut(R.drawable.ic_pc_key, R.string.pnt_bar_home_key, () -> panel.press(0x5B));
        phoneControl = shortcut(R.drawable.ic_menu_external, R.string.pnt_external_controls, this::onSwitchDisplayPressed);
        phoneControl.setVisibility(View.GONE);
        frame.addView(shortcuts, new FrameLayout.LayoutParams(-2, -2));
        panel.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != or - ol || b - t != ob - ot) onSize();
        });

        bar = new FrameLayout(this);
        barPages = new LinearLayout(this);
        barPages.setOrientation(LinearLayout.VERTICAL);
        barPages.setPadding(dp(8), dp(8), dp(8), dp(8));
        bar.setVisibility(View.GONE);
        ScrollView all = new ScrollView(this) {  // for a low screen
            @Override
            protected void onMeasure(int w, int h) {
                super.onMeasure(MeasureSpec.makeMeasureSpec(Math.min(dp(330), MeasureSpec.getSize(w)), MeasureSpec.EXACTLY), h);
            }
        };
        barFrame = all;
        all.addView(barPages);
        bar.addView(all, new FrameLayout.LayoutParams(-2, -2));
        // Keep the close button attached to the corner when the menu scrolls.
        barClose = text("\u00D7", 23, getColor(R.color.ink));
        barClose.setGravity(Gravity.CENTER);
        barClose.setIncludeFontPadding(false);
        barClose.setFocusable(false);
        barClose.setOnClickListener(v -> showBar(false));
        bar.addView(barClose, new FrameLayout.LayoutParams(dp(32), dp(32), Gravity.TOP | Gravity.RIGHT));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, Gravity.START | Gravity.CENTER_VERTICAL);
        lp.setMargins(dp(24), dp(8), dp(6), dp(8));
        frame.addView(bar, lp);
        // The bar would cover a part of the desktop: a handle at the edge shows and hides it, by a tap or drawn out.
        handle = text("\u203A", 16, getColor(R.color.ink));
        handle.setGravity(Gravity.CENTER);
        colorBar();
        handle.setContentDescription(getString(R.string.pnt_bar_handle));
        handle.setOnClickListener(v -> showBar(bar.getVisibility() != View.VISIBLE));
        handle.setOnTouchListener(new View.OnTouchListener() {
            private float from;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    from = e.getRawX();
                    handle.setAlpha(1);
                }
                if (e.getActionMasked() == MotionEvent.ACTION_CANCEL) quietHandle();
                if (e.getActionMasked() != MotionEvent.ACTION_UP) return true;
                float way = e.getRawX() - from;
                if (Math.abs(way) < dp(12)) v.performClick();
                else showBar(way > 0);
                return true;
            }
        });
        frame.addView(handle, new FrameLayout.LayoutParams(dp(26), dp(56), Gravity.LEFT | Gravity.CENTER_VERTICAL));
        // Drawing it out is not Android's gesture to go back.
        handle.addOnLayoutChangeListener((v, l, t, right, b, ol, ot, oldRight, ob) ->
                v.setSystemGestureExclusionRects(java.util.Collections.singletonList(new android.graphics.Rect(0, 0, right - l, b - t))));
        quietHandle();
        panel.onTouched(() -> {
            if (bar.getVisibility() == View.VISIBLE) barLeft = SystemClock.uptimeMillis();
            showBar(false);
        });
        panel.onThreeFingerTap(() -> {
            if (bar.getVisibility() == View.VISIBLE) showBar(false);
            else if (SystemClock.uptimeMillis() - barLeft > 380) showBar(true);
        });

        soft = new SoftKeys(this, panel);
        frame.addView(soft, new FrameLayout.LayoutParams(-2, -2));
        keys = new KeyRow(this, panel);
        FrameLayout.LayoutParams kp = new FrameLayout.LayoutParams(-1, dp(40), Gravity.BOTTOM);
        frame.addView(keys, kp);

        winKeyboard = new WinKeyboard(frame, panel);
        winKeyboard.onChanged(this::matchWinKeyboard);

        addKeyboardButton(frame);
        addModeButton(frame);

        MouseDock dock = new MouseDock(this, panel);
        mouseDock = dock;
        frame.addView(dock, new FrameLayout.LayoutParams(-2, -2, Gravity.START | Gravity.TOP));
        frame.addOnLayoutChangeListener((v, l, t, right, b, ol, ot, oldRight, ob) -> {
            if (right - l == oldRight - ol && b - t == ob - ot) return;
            dock.post(dock::place);
            keyboardButton.post(() -> placeKeyboardButton());
            modeButton.post(() -> placeModeButton());
            screenKeys.place();
            winKeyboard.post(winKeyboard::place);
            placeShortcuts(sideCamera);
        });
        dock.setVisibility(View.GONE);
        screenKeys = new ScreenKeys(frame, panel, () -> session.gamepads());

        panel.onKeyboard(height -> {
            if (height > 0 && !soft.hasFocus()) soft.giveWay();
            if (height == 0 && keyboardShown) soft.release();
            keys.setVisibility(height > 0 ? View.VISIBLE : View.GONE);
            keys.setTranslationY(-height - clear.bottom);  // upright, the panel ends above Android's own bar
            keyboardShown = height > 0;
            placeShortcuts(sideCamera);
            if (panel.isExternalTouchpad()) matchExternalKeys();
            else {
                matchKeyboardButton();
                refreshMouseDock();
            }
            matchWinKeyboard();
            return height > 0 ? dp(40) : 0;
        });
        panel.onMouseMode(this::refreshMouseDock);
        panel.onPointerSeen((x, y) -> {
            if (x + panel.getX() == pointerX && y + panel.getY() == pointerY) return;
            pointerX = x + panel.getX();
            pointerY = y + panel.getY();
            matchButtons();
        });
        restSoon();
        refreshMouseDock();

        frame.setOnApplyWindowInsetsListener((v, in) -> {
            // The camera can cover the bar even when Windows uses the whole screen. The handle stays at the edge, above the camera.
            Insets cam = Older.camera(in);
            bar.setTranslationX(cam.left);
            if (externalBar != null) {
                LinearLayout.LayoutParams elp = (LinearLayout.LayoutParams) externalTop.getLayoutParams();
                int corner = (int) Math.ceil(Older.corner(in) * .30);
                externalLeftInset = Math.max(Older.covered(in).left, corner);
                matchCastInset();
                int edge = Math.max(Math.max(cam.left, cam.right), corner);
                elp.setMargins(edge + dp(4), cam.top + dp(5), edge + dp(4), 0);
                externalTop.setLayoutParams(elp);
            }
            v.post(() -> {  // once the size is known
                handle.setTranslationY(besideCamera(in, v.getHeight()));
            });
            keepClear(in);
            return v.onApplyWindowInsets(in);
        });
        Older.wholeScreen(getWindow());
        Refresh.prefer(getWindow());
        setContentView(frame);
        Older.hideBars(getWindow());
        panel.requestFocus();
        matchAwake();
    }

    // ---- The buttons on the desktop: hidden, as the pointer, until the screen is touched, and see-through while the pointer is near ----

    private static final float KEYBOARD_BUTTON = .75f, SEE_THROUGH = .25f;
    private static final int REST_MS = 4000;
    private float pointerX = -1e6f, pointerY = -1e6f;
    private boolean resting, waking;
    private final Runnable rest = () -> {
        if (panel == null) return;  // the setup took its place
        resting = true;
        panel.hidePointer(true);
        matchButtons();
    };

    private void restSoon() {
        panel.removeCallbacks(rest);
        panel.postDelayed(rest, REST_MS);
    }

    private void matchButtons() {
        mouseDock.setAlpha(resting ? 0 : nearPointer(mouseDock) ? SEE_THROUGH : 1);
        if (!keyboardButton.isPressed()) keyboardButton.setAlpha(resting ? 0 : nearPointer(keyboardButton) ? SEE_THROUGH : KEYBOARD_BUTTON);
        if (modeButton != null && !modeButton.isPressed())
            modeButton.setAlpha(resting ? 0 : nearPointer(modeButton) ? SEE_THROUGH : KEYBOARD_BUTTON);
    }

    private boolean nearPointer(View v) {
        return within(v, pointerX, pointerY, dp(24));
    }

    private static boolean within(View v, float x, float y, float around) {
        return x > v.getX() - around && x < v.getX() + v.getWidth() + around && y > v.getY() - around && y < v.getY() + v.getHeight() + around;
    }

    /** A touch shows the buttons. One on a button that was hidden does no more than that. */
    @Override
    public boolean dispatchTouchEvent(MotionEvent e) {
        if (panel == null || mouseDock == null) return super.dispatchTouchEvent(e);
        int what = e.getActionMasked();
        if (what == MotionEvent.ACTION_DOWN) {
            waking = resting && (mouseDock.isShown() && within(mouseDock, e.getX(), e.getY(), 0)
                    || keyboardButton.isShown() && within(keyboardButton, e.getX(), e.getY(), 0)
                    || modeButton != null && modeButton.isShown() && within(modeButton, e.getX(), e.getY(), 0));
            resting = false;
            panel.hidePointer(false);
            panel.removeCallbacks(rest);
            matchButtons();
        } else if (what == MotionEvent.ACTION_UP || what == MotionEvent.ACTION_CANCEL) restSoon();
        return waking || super.dispatchTouchEvent(e);
    }

    // ---- The button for the keyboard ----

    private android.widget.ImageView keyboardButton;
    private TextView keyboardButtonSwitch, backSwitch;

    private boolean wantsKeyboardButton() {
        return getSharedPreferences("app", MODE_PRIVATE).getBoolean("keyboard button", false);
    }

    /** Opens the keyboard, which then does not come by itself, and which Android's Back closes. For who wants it. It can be drawn to where it is not in the way. */
    private void addKeyboardButton(FrameLayout frame) {
        android.widget.ImageView b = new android.widget.ImageView(this);
        keyboardButton = b;
        b.setPadding(dp(10), dp(10), dp(10), dp(10));
        b.setAlpha(KEYBOARD_BUTTON);
        b.setOnClickListener(v -> panel.toggleKeyboard());
        int slop = android.view.ViewConfiguration.get(this).getScaledTouchSlop();
        b.setOnTouchListener(new View.OnTouchListener() {
            private float fromX, fromY, x, y;
            private boolean drawn;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        fromX = e.getRawX();
                        fromY = e.getRawY();
                        x = v.getX();
                        y = v.getY();
                        drawn = false;
                        v.setPressed(true);
                        v.setAlpha(1);
                        break;
                    case MotionEvent.ACTION_MOVE:
                        float dx = e.getRawX() - fromX, dy = e.getRawY() - fromY;
                        if (!drawn && Math.hypot(dx, dy) < slop) break;
                        drawn = true;
                        float w = frame.getWidth() - v.getWidth(), h = frame.getHeight() - v.getHeight();
                        v.setX(Math.max(0, Math.min(w, x + dx)));
                        v.setY(Math.max(0, Math.min(h, y + dy)));
                        break;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        v.setPressed(false);
                        matchButtons();
                        if (drawn) getSharedPreferences("app", MODE_PRIVATE).edit()
                                .putFloat("keyboard button x", v.getX() / Math.max(1, frame.getWidth() - v.getWidth()))
                                .putFloat("keyboard button y", v.getY() / Math.max(1, frame.getHeight() - v.getHeight())).apply();
                        else if (e.getActionMasked() == MotionEvent.ACTION_UP) v.performClick();
                }
                return true;
            }
        });
        frame.addView(b, new FrameLayout.LayoutParams(dp(44), dp(44), Gravity.LEFT | Gravity.TOP));
        colorKeyboardButton();
        matchKeyboardButton();
    }

    private void colorKeyboardButton() {
        GradientDrawable back = new GradientDrawable();
        back.setColor(getColor(R.color.bar));
        back.setStroke(dp(1), getColor(R.color.dock_line));
        back.setCornerRadius(dp(12));
        keyboardButton.setBackground(back);
        android.graphics.drawable.Drawable d = getDrawable(R.drawable.ic_menu_keyboard).mutate();
        d.setTint(getColor(R.color.ink));
        keyboardButton.setImageDrawable(d);
        keyboardButton.setContentDescription(getString(R.string.pnt_bar_keyboard));
    }

    /** At the right, above the taskbar, until the user puts it elsewhere. */
    private void placeKeyboardButton() {
        if (keyboardButton == null) return;
        View frame = (View) keyboardButton.getParent();
        int w = frame.getWidth() - dp(44), h = frame.getHeight() - dp(44);
        if (w <= 0 || h <= 0) return;
        android.content.SharedPreferences p = getSharedPreferences("app", MODE_PRIVATE);
        keyboardButton.setX(p.contains("keyboard button x") ? p.getFloat("keyboard button x", 1) * w : w - dp(10));
        keyboardButton.setY(p.contains("keyboard button y") ? p.getFloat("keyboard button y", 1) * h : h - dp(52));
    }

    private boolean softShown() {
        return soft != null && soft.getVisibility() == View.VISIBLE;
    }

    void keyboardColors() {
        if (soft != null) soft.refreshTheme();
        if (externalKeys == null || panel == null || !panel.isExternalTouchpad()) return;
        boolean light = SoftKeys.light(this);
        externalKeys.colors(light);
        panel.touchpadColors(light);
        GradientDrawable bar = (GradientDrawable) externalTop.getBackground();
        bar.setColor(light ? 0xFFF3F3F3 : 0xFF202020);
        bar.setStroke(dp(1), light ? 0xFFD0D0D0 : 0xFF3A3A3A);
        externalStatus.setTextColor(light ? 0xFF5D5D5D : 0xFFC5C5C5);
        externalResolution.setTextColor(light ? 0xFF1B1B1B : 0xFFFFFFFF);
        for (TextView button : externalChips) {
            boolean accent = button.isSelected() || button == externalReturn;
            int ink = light && !accent ? 0xFF1B1B1B : Color.WHITE;
            button.setTextColor(ink);
            button.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(ink));
            GradientDrawable bg = (GradientDrawable) button.getBackground();
            bg.setColor(accent ? (button == externalReturn ? 0xFF0067C0 : 0xFF005A9E)
                    : light ? 0xFFE5E5E5 : 0xFF333333);
        }
    }

    void softChanged() {
        if (panel.isExternalTouchpad() && externalKeys != null) {
            matchExternalKeys();
            return;
        }
        matchKeyboardButton();
        refreshMouseDock();
    }

    private void matchKeyboardButton() {
        panel.keyboardOnlyAsked(wantsKeyboardButton() || softShown() || (winKeyboard != null && winKeyboard.wanted()));
        boolean win = winKeyboard != null && winKeyboard.showing();
        keyboardButton.setVisibility(!externalKeysShown() && wantsKeyboardButton() && !keyboardShown && !softShown() && !win ? View.VISIBLE : View.GONE);
        if (keyboardButtonSwitch == null) return;
        keyboardButtonSwitch.setText(wantsKeyboardButton() ? "\u2713 " + getString(R.string.pnt_keyboard_button) : getString(R.string.pnt_keyboard_button));
        backSwitch.setText(backOpensKeyboard() ? "\u2713 " + getString(R.string.pnt_keyboard_back) : getString(R.string.pnt_keyboard_back));
    }

    /** What opens the keyboard, besides a tap where text goes. */
    protected void addKeyboardSwitches() {
        barTile(R.string.pnt_soft_title, R.drawable.ic_menu_keyboard, 0xFF186D63, () -> soft.toggle());
        keyboardButtonSwitch = barButton(R.string.pnt_keyboard_button, R.drawable.ic_menu_keyboard, () -> {
            getSharedPreferences("app", MODE_PRIVATE).edit().putBoolean("keyboard button", !wantsKeyboardButton()).apply();
            matchKeyboardButton();
        });
        backSwitch = barButton(R.string.pnt_keyboard_back, R.drawable.ic_menu_back, () -> {
            boolean on = !backOpensKeyboard();
            getSharedPreferences("app", MODE_PRIVATE).edit().putBoolean("keyboard back", on).apply();
            matchKeyboardButton();
            if (on) Toast.makeText(this, R.string.pnt_keyboard_back_on, Toast.LENGTH_LONG).show();
        });
        matchKeyboardButton();
    }

    private boolean backOpensKeyboard() {
        return getSharedPreferences("app", MODE_PRIVATE).getBoolean("keyboard back", false);
    }

    /** Whether Back was for the keyboard: for who wants no button on the screen. With a keyboard of their own it leaves the app as ever. */
    protected boolean backForKeyboard() {
        if (softShown()) {
            soft.close();
            return true;
        }
        if (panel == null || !panel.isShown() || link() == null || !backOpensKeyboard()) return false;
        Configuration c = getResources().getConfiguration();
        if (c.keyboard == Configuration.KEYBOARD_QWERTY && c.hardKeyboardHidden == Configuration.HARDKEYBOARDHIDDEN_NO) return false;
        panel.showKeyboard(!keyboardShown);  // an open keyboard mostly takes Back for itself
        return true;
    }

    /** How far the handle goes from the middle of the left edge, so that the camera is not on it. */
    private float besideCamera(WindowInsets in, int height) {
        android.view.DisplayCutout cut = in.getDisplayCutout();
        if (cut == null || height == 0) return 0;
        android.graphics.Rect hole = cut.getBoundingRectLeft();
        int half = dp(28), gap = dp(8), middle = height / 2;
        if (hole.isEmpty() || hole.bottom + gap < middle - half || hole.top - gap > middle + half) return 0;
        int above = hole.top - gap - half;
        return (above >= half ? above : hole.bottom + gap + half) - middle;
    }

    // ---- External display touchpad control bar ----

    private void addExternalBar(FrameLayout frame) {
        externalChips.clear();
        LinearLayout top = externalTop = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setClickable(true);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(0, dp(4), dp(4), dp(4));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xE6202020);
        bg.setStroke(dp(1), 0xFF3A3A3A);
        bg.setCornerRadius(dp(14));
        top.setBackground(bg);

        LinearLayout left = new LinearLayout(this);
        left.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout right = new LinearLayout(this);
        right.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        LinearLayout info = new LinearLayout(this);
        info.setGravity(Gravity.CENTER);
        top.addView(left, new LinearLayout.LayoutParams(0, -2, 1));
        top.addView(info, new LinearLayout.LayoutParams(0, -2, .52f));
        top.addView(right, new LinearLayout.LayoutParams(0, -2, 1));

        externalKeysButton = externalChip(getString(R.string.pnt_external_keys), R.drawable.ic_menu_keys, () -> chooseLeft(false));
        externalSoftButton = externalChip(getString(R.string.pnt_external_soft), R.drawable.ic_menu_keyboard, () -> chooseLeft(true));
        left.addView(externalKeysButton);
        left.addView(externalSoftButton);
        externalImeButton = externalChip("IME", R.drawable.ic_menu_language, () -> {
            soft.close();
            panel.showKeyboard(!keyboardShown);
        });
        externalImeButton.setContentDescription(getString(R.string.pnt_bar_keyboard));
        left.addView(externalImeButton);
        externalReturn = externalChip(getString(R.string.pnt_external_return_short), R.drawable.ic_external_phone, this::onSwitchDisplayPressed);
        left.addView(externalReturn);
        TextView menu = externalChip("", R.drawable.ic_external_menu, () -> showBar(bar.getVisibility() != View.VISIBLE));
        menu.setContentDescription(getString(R.string.pnt_bar_handle));
        left.addView(menu, 0);

        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(dp(4), 0, dp(4), 0);
        externalStatus = text("", 10, 0xFFBCCCDC);
        externalStatus.setSingleLine(true);
        externalStatus.setHorizontallyScrolling(false);
        externalStatus.setGravity(Gravity.CENTER);
        externalStatus.setIncludeFontPadding(false);
        externalStatus.setAutoSizeTextTypeUniformWithConfiguration(8, 10, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        externalStatus.setEllipsize(android.text.TextUtils.TruncateAt.END);
        info.addView(externalStatus, new LinearLayout.LayoutParams(-1, dp(14)));
        externalResolution = text("", 11, 0xFFF1F5F9);
        externalResolution.setGravity(Gravity.CENTER);
        externalResolution.setSingleLine(true);
        externalResolution.setIncludeFontPadding(false);
        GradientDrawable dot = new GradientDrawable();
        dot.setShape(GradientDrawable.OVAL);
        dot.setColor(0xFF22C55E);
        dot.setBounds(0, 0, dp(6), dp(6));
        externalResolution.setCompoundDrawablePadding(dp(4));
        externalResolution.setCompoundDrawables(dot, null, null, null);
        info.addView(externalResolution, new LinearLayout.LayoutParams(-2, dp(14)));

        externalGrip = externalChip("", 0, null);
        externalGrip.setPadding(dp(3), dp(4), dp(3), dp(4));
        externalGrip.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_external_resize, 0, 0, 0);
        externalGrip.setContentDescription(getString(R.string.pnt_external_resize));
        externalGrip.setOnTouchListener((v, event) -> externalKeys != null && externalKeys.resize(v, event));
        right.addView(externalGrip);
        externalPadButton = externalChip(getString(R.string.pnt_external_pad), R.drawable.ic_external_pad, () -> chooseRight(false));
        externalNumButton = externalChip(getString(R.string.pnt_external_num), R.drawable.ic_external_num, () -> chooseRight(true));
        right.addView(externalPadButton);
        right.addView(externalNumButton);
        externalHideButton = externalChip("", 0, () -> {
            rightHidden = !rightHidden;
            matchExternalKeys();
        });
        right.addView(externalHideButton);
        top.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            boolean narrow = r - l < dp(674);
            if (compactExternal != narrow) {
                compactExternal = narrow;
                v.post(this::matchExternalKeys);
            }
        });

        externalKeys = null;
        externalBar = new LinearLayout(this);
        externalBar.setOrientation(LinearLayout.VERTICAL);
        externalBar.setVisibility(View.GONE);
        externalBar.addView(top, new LinearLayout.LayoutParams(-1, -2));
        frame.addView(externalBar, new FrameLayout.LayoutParams(-1, -1, Gravity.TOP));
    }

    private void setChipIcon(TextView button, int icon) {
        android.graphics.drawable.Drawable d = getDrawable(icon);
        d.setBounds(0, 0, dp(16), dp(16));
        button.setCompoundDrawables(d, null, null, null);
    }

    private TextView externalChip(String label, int icon, Runnable action) {
        TextView b = text(label, 11, Color.WHITE);
        b.setCompoundDrawablePadding(label.isEmpty() && icon != 0 ? 0 : dp(3));
        if (icon != 0) setChipIcon(b, icon);
        b.setSingleLine(true);
        b.setPadding(dp(4), dp(8), dp(4), dp(8));
        b.setGravity(Gravity.CENTER);
        b.setFocusable(false);
        GradientDrawable bg = new GradientDrawable();
        externalChips.add(b);
        bg.setCornerRadius(dp(9));
        b.setBackground(bg);
        if (action != null) b.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.leftMargin = dp(3);
        b.setLayoutParams(lp);
        return b;
    }

    protected void updateExternalUi(boolean active, String name, int w, int h) {
        if (panel == null) return;
        if (active && !panel.isExternalTouchpad()) {
            wantsExternalKeys = true;
            if (externalKeys == null) {
                externalKeys = new ExternalKeyboard(this, panel);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, 0, 1);
                lp.topMargin = dp(4);
                externalBar.addView(externalKeys, lp);
                matchCastInset();
            }
            useSoft = useNumbers = rightHidden = false;
            if (soft != null) soft.close();
            panel.showKeyboard(false);
        }
        panel.setExternalTouchpad(active, name, w, h, session.external());
        placePanel(beside);
        if (externalBar != null) {
            externalBar.setVisibility(active ? View.VISIBLE : View.GONE);
            if (active && externalStatus != null) {
                String label = (name != null && !name.isEmpty()) ? name : getString(R.string.pnt_bar_external);
                externalStatus.setText(label);
                externalResolution.setVisibility(w > 0 && h > 0 ? View.VISIBLE : View.GONE);
                externalResolution.setText(w + " \u00D7 " + h);
            }
        }
        matchAwake();
        matchCapture();
        matchExternalKeys();
    }

    void matchCastInset() {
        if (externalKeys != null) externalKeys.setLeftInset(externalLeftInset);
    }

    private boolean externalKeysShown() {
        return externalKeys != null && externalKeys.getVisibility() == View.VISIBLE;
    }

    private void chooseLeft(boolean softKeys) {
        if (compactExternal && externalKeysShown()) softKeys = !useSoft;
        wantsExternalKeys = compactExternal || !externalKeysShown() || useSoft != softKeys;
        useSoft = softKeys;
        if (wantsExternalKeys) {
            soft.close();
            panel.showKeyboard(false);
        }
        matchExternalKeys();
    }

    private void chooseRight(boolean num) {
        if (compactExternal && !rightHidden) num = !useNumbers;
        useNumbers = num;
        rightHidden = false;
        if (!externalKeysShown()) {
            wantsExternalKeys = true;
            soft.close();
            panel.showKeyboard(false);
        }
        matchExternalKeys();
    }

    private void markChoice(TextView button, boolean active, boolean visible) {
        button.setVisibility(visible ? View.VISIBLE : View.GONE);
        button.setSelected(active);
    }

    private void matchExternalKeys() {
        if (panel == null || externalKeys == null) return;
        boolean show = panel.isExternalTouchpad() && wantsExternalKeys && !keyboardShown && !softShown();
        if (!show) externalKeys.release();
        externalKeys.setVisibility(show ? View.VISIBLE : View.GONE);
        externalKeys.showSoft(show && useSoft);
        externalKeys.showNumbers(useNumbers);
        externalKeys.showRight(!rightHidden);
        markChoice(externalKeysButton, show && !useSoft, !compactExternal || !useSoft);
        markChoice(externalSoftButton, show && useSoft, !compactExternal || useSoft);
        markChoice(externalPadButton, !rightHidden && !useNumbers, !compactExternal || !useNumbers);
        markChoice(externalNumButton, !rightHidden && useNumbers, !compactExternal || useNumbers);
        externalImeButton.setVisibility(compactExternal ? View.GONE : View.VISIBLE);
        externalGrip.setVisibility(show && !rightHidden ? View.VISIBLE : View.GONE);
        externalHideButton.setVisibility(show ? View.VISIBLE : View.GONE);
        setChipIcon(externalHideButton, rightHidden ? R.drawable.ic_external_show : R.drawable.ic_external_hide);
        externalHideButton.setText(rightHidden ? R.string.pnt_external_expand : R.string.pnt_external_hide);
        panel.setSplitTouchpad(show);
        keyboardColors();
        matchKeyboardButton();
        matchHandle();
        refreshMouseDock();
    }

    /** On the desktop the taskbar's button opens the bar, and the handle is there only while that cannot be reached. */
    void matchHandle() {
        placeShortcuts(sideCamera);
        if (handle != null) handle.setVisibility(!externalKeysShown() && (isExternalOutputActive() || (taskbarButton() == 0 && !starting())) ? View.VISIBLE : View.GONE);
    }

    /** The taskbar will be there in a moment. */
    protected boolean starting() {
        return false;
    }

    /** See Session.menuButton. */
    protected int taskbarButton() {
        return 0;
    }

    /** Hardly to be seen, once the user knows it: the taskbar has a button for the bar too. */
    private void quietHandle() {
        handle.setAlpha(getSharedPreferences("app", MODE_PRIVATE).getBoolean("knows the bar", false) ? .4f : 1);
    }

    private long barLeft;  // when a touch beside the bar hid it
    private View hint;

    protected void showBar(boolean on) {
        if (on && soft != null) soft.close();
        if (on && externalKeys != null) externalKeys.release();
        if (on) showMore(false);
        bar.setVisibility(on ? View.VISIBLE : View.GONE);
        refreshMouseDock();  // it would lie on the bar
        matchCapture();
        if (on) handle.setAlpha(1);
        else quietHandle();
        matchHandle();
        if (!on) return;
        if (hint != null) ((ViewGroup) hint.getParent()).removeView(hint);
        hint = null;
        getSharedPreferences("app", MODE_PRIVATE).edit().putBoolean("knows the bar", true).apply();
    }

    /** The taskbar's button for the bar was tapped. That touch has hidden it if it was there. */
    void menuAsked() {
        if (panel != null && SystemClock.uptimeMillis() - barLeft > 1000) showBar(true);
    }

    /** Starts a program of Windows, with its arguments after tabs. */
    void launch(String program) {
        Link l = session.link();
        if (l != null) l.start(program);
    }

    /** A 32-bit program was started, and Windows' part for them is not there: what that means, and what may help. */
    void wrongProcessor(String program) {
        if (isFinishing()) return;
        if (Programs32.working()) {  // it says how far that is
            Programs32.show(this);
            return;
        }
        int sep = Math.max(program.lastIndexOf('\\'), program.lastIndexOf('/'));
        String shown = sep >= 0 ? program.substring(sep + 1) : program;
        boolean hasPath = program.length() > 3 && program.charAt(1) == ':' && (program.charAt(2) == '\\' || program.charAt(2) == '/');
        AlertDialog.Builder d = new AlertDialog.Builder(this).setTitle(R.string.pnt_x86_title).setMessage(getString(R.string.pnt_x86_about, shown))
                .setNegativeButton(R.string.pnt_close, null);
        if (hasPath) d.setPositiveButton(R.string.pnt_x86_unpack, (dlg, which) -> Programs.unpack(this, session.kernel.root(), program));
        if (Programs32.missing(session.kernel)) d.setNeutralButton(R.string.pnt_add32_add, (dlg, which) -> Programs32.show(this));
        d.show();
    }

    /** A program could not start without this file, and would otherwise end without a word. */
    void missingFile(String program, String file) {
        if (isFinishing()) return;
        new AlertDialog.Builder(this).setTitle(R.string.pnt_missing_title).setMessage(getString(R.string.pnt_missing_about, program, file))
                .setNegativeButton(R.string.pnt_close, null).show();
    }

    /** Says where the bar is, until the user has opened it once. */
    protected void showHint() {
        if (panel == null || hint != null || getSharedPreferences("app", MODE_PRIVATE).getBoolean("knows the bar", false)) return;
        TextView t = text(getString(R.string.pnt_bar_hint), 14, Color.WHITE);
        t.setPadding(dp(14), dp(10), dp(14), dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xF01565C0);
        bg.setCornerRadius(dp(10));
        t.setBackground(bg);
        t.setOnClickListener(v -> showBar(true));
        FrameLayout.LayoutParams at;
        if (taskbarButton() > 0) {  // above the button
            at = new FrameLayout.LayoutParams(-2, -2, Gravity.LEFT | Gravity.BOTTOM);
            at.leftMargin = Math.max(dp(8), panel.getWidth() * taskbarButton() / 1000 - dp(24));
            at.bottomMargin = dp(60);
        } else {
            at = new FrameLayout.LayoutParams(-2, -2, Gravity.LEFT | Gravity.CENTER_VERTICAL);
            at.leftMargin = dp(28);
            t.setTranslationY(handle.getTranslationY());
        }
        ((ViewGroup) panel.getParent()).addView(t, at);
        hint = t;
        main.postDelayed(() -> t.setVisibility(View.GONE), 15000);
    }

    // ---- The screen stays on ----

    /** Only while this is in front, so the phone's own setting stays as it is. */
    void matchAwake() {
        if (panel == null) return;  // the setup looks after it itself
        // While projecting to an external display, let the phone screen turn off normally; the external Presentation stays awake.
        if (session.awake() && !isExternalOutputActive()) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (awakeButton != null) awakeButton.setText(session.wantsAwake() ? "\u2713 " + getString(R.string.pnt_bar_awake) : getString(R.string.pnt_bar_awake));
    }

    private TextView awakeButton;

    protected void addAwakeButton() {
        awakeButton = barTile(R.string.pnt_bar_awake, R.drawable.ic_menu_awake, 0xFFB7791F, () -> {
            session.wantAwake(!session.wantsAwake());
            Toast.makeText(this, session.wantsAwake() ? R.string.pnt_awake_on : R.string.pnt_awake_off, Toast.LENGTH_LONG).show();
        });
        matchAwake();
    }

    /** The bar's mouse button: touches become a trackpad with a pointer, or the desktop is touched directly. */
    protected void toggleMouseMode() {
        if (panel == null) return;
        panel.toggleMouse();
        Toast.makeText(this, panel.mouseMode() ? R.string.pnt_mouse_mode_on : R.string.pnt_touch_mode_on, Toast.LENGTH_SHORT).show();
        refreshMouseDock();
    }

    private boolean winKeyboardShowing() {
        return winKeyboard != null && winKeyboard.wanted() && !keyboardShown && bar != null && bar.getVisibility() != View.VISIBLE;
    }

    private void refreshMouseDock() {
        if (panel == null) return;
        matchScreenKeys();
        if (mouseDock != null) {
            mouseDock.setVisibility(!externalKeysShown() && panel.mouseMode() && wantsDock() && !keyboardShown && !softShown() && !winKeyboardShowing() && bar.getVisibility() != View.VISIBLE ? View.VISIBLE : View.GONE);
        }
        matchMouseTile();
        if (dockButton != null) {
            dockButton.setVisibility(panel.mouseMode() ? View.VISIBLE : View.GONE);
            if (pointerButton != null) {
                pointerButton.setVisibility(panel.mouseMode() ? View.VISIBLE : View.GONE);
                pointerButton.setText(getString(R.string.pnt_pointer_size, pointerSize()));
            }
            dockButton.setText(wantsDock() ? "\u2713 " + getString(R.string.pnt_mouse_dock) : getString(R.string.pnt_mouse_dock));
        }
        matchModeButton();
        matchWinKeyboard();
    }

    private TextView mouseTile;

    /** The bar's tile for the mouse / touch mode, with the state of now. */
    protected TextView addMouseTile() {
        mouseTile = barTile(R.string.pnt_mouse_mode, R.drawable.ic_menu_mouse, 0xFF7A4FD0, this::toggleMouseMode);
        matchMouseTile();
        return mouseTile;
    }

    private void matchMouseTile() {
        if (mouseTile == null || panel == null) return;
        mouseTile.setText((panel.mouseMode() ? "\u2713 " : "") + getString(R.string.pnt_mouse_mode));
    }

    private TextView dockButton, screenKeysButton, modeButtonSwitch, winKeyboardButton;

    // ---- The touch / mouse switch on the screen ----

    private TextView modeButton;

    private boolean wantsModeButton() {
        return getSharedPreferences("app", MODE_PRIVATE).getBoolean("mode button", false);
    }

    /** Shows the mode of now and switches between touching the desktop directly and the virtual mouse. It can be drawn elsewhere. */
    private void addModeButton(FrameLayout frame) {
        TextView b = new TextView(this);
        modeButton = b;
        b.setPadding(dp(12), dp(9), dp(12), dp(9));
        b.setGravity(Gravity.CENTER_VERTICAL);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        b.setSingleLine(true);
        b.setEllipsize(android.text.TextUtils.TruncateAt.END);
        b.setAlpha(KEYBOARD_BUTTON);
        b.setFocusable(false);
        b.setOnClickListener(v -> toggleMouseMode());
        int slop = android.view.ViewConfiguration.get(this).getScaledTouchSlop();
        b.setOnTouchListener(new View.OnTouchListener() {
            private float fromX, fromY, x, y;
            private boolean drawn;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        fromX = e.getRawX();
                        fromY = e.getRawY();
                        x = v.getX();
                        y = v.getY();
                        drawn = false;
                        v.setPressed(true);
                        v.setAlpha(1);
                        break;
                    case MotionEvent.ACTION_MOVE:
                        float dx = e.getRawX() - fromX, dy = e.getRawY() - fromY;
                        if (!drawn && Math.hypot(dx, dy) < slop) break;
                        drawn = true;
                        float w = frame.getWidth() - v.getWidth(), h = frame.getHeight() - v.getHeight();
                        v.setX(Math.max(0, Math.min(w, x + dx)));
                        v.setY(Math.max(0, Math.min(h, y + dy)));
                        break;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        v.setPressed(false);
                        matchButtons();
                        if (drawn) getSharedPreferences("app", MODE_PRIVATE).edit()
                                .putFloat("mode button x", v.getX() / Math.max(1, frame.getWidth() - v.getWidth()))
                                .putFloat("mode button y", v.getY() / Math.max(1, frame.getHeight() - v.getHeight())).apply();
                        else if (e.getActionMasked() == MotionEvent.ACTION_UP) v.performClick();
                }
                return true;
            }
        });
        frame.addView(b, new FrameLayout.LayoutParams(-2, -2, Gravity.LEFT | Gravity.TOP));
        colorModeButton();
        matchModeButton();
    }

    private void colorModeButton() {
        if (modeButton == null || panel == null) return;
        boolean on = panel.mouseMode();
        GradientDrawable back = new GradientDrawable();
        back.setColor(on ? 0xFF7A4FD0 : getColor(R.color.bar));
        back.setStroke(dp(1), on ? 0xFF7A4FD0 : getColor(R.color.dock_line));
        back.setCornerRadius(dp(12));
        modeButton.setBackground(back);
        int ink = on ? Color.WHITE : getColor(R.color.ink);
        modeButton.setTextColor(ink);
        android.graphics.drawable.Drawable d = getDrawable(R.drawable.ic_menu_mouse).mutate();
        d.setTint(ink);
        d.setBounds(0, 0, dp(18), dp(18));
        modeButton.setCompoundDrawablesRelative(d, null, null, null);
        modeButton.setCompoundDrawablePadding(dp(6));
    }

    /** At the upper right, until the user puts it elsewhere. */
    private void placeModeButton() {
        if (modeButton == null) return;
        View frame = (View) modeButton.getParent();
        if (frame == null) return;
        int w = frame.getWidth() - modeButton.getWidth(), h = frame.getHeight() - modeButton.getHeight();
        if (w <= 0 || h <= 0) return;
        android.content.SharedPreferences p = getSharedPreferences("app", MODE_PRIVATE);
        modeButton.setX(p.contains("mode button x") ? p.getFloat("mode button x", 1) * w : w - dp(10));
        modeButton.setY(p.contains("mode button y") ? p.getFloat("mode button y", 0) * h : dp(10));
    }

    private void matchModeButton() {
        if (modeButton == null || panel == null) return;
        boolean on = panel.mouseMode();
        modeButton.setText(getString(on ? R.string.pnt_mouse_mode : R.string.pnt_touch_mode));
        modeButton.setContentDescription(getString(R.string.pnt_mode_switch));
        colorModeButton();
        modeButton.setVisibility(wantsModeButton() && !keyboardShown && bar.getVisibility() != View.VISIBLE ? View.VISIBLE : View.GONE);
        if (modeButtonSwitch != null)
            modeButtonSwitch.setText(wantsModeButton() ? "\u2713 " + getString(R.string.pnt_mode_button) : getString(R.string.pnt_mode_button));
    }

    /** Shows or hides the touch / mouse switch on the screen. */
    protected void addModeButtonSwitch() {
        modeButtonSwitch = barButton(R.string.pnt_mode_button, R.drawable.ic_menu_mouse, () -> {
            getSharedPreferences("app", MODE_PRIVATE).edit().putBoolean("mode button", !wantsModeButton()).apply();
            matchModeButton();
        });
        matchModeButton();
    }

    private void matchScreenKeys() {
        if (screenKeys == null) return;  // the bar is made first
        screenKeys.match(!externalKeysShown() && !keyboardShown && !softShown() && !winKeyboardShowing() && bar.getVisibility() != View.VISIBLE);
        if (screenKeysButton != null) screenKeysButton.setText(screenKeys.wanted() ? "\u2713 " + getString(R.string.pnt_screen_keys) : getString(R.string.pnt_screen_keys));
    }

    /** Single keys on the desktop, with or without the virtual mouse. */
    protected void addScreenKeysButton() {
        screenKeysButton = barButton(R.string.pnt_screen_keys, R.drawable.ic_menu_keys, () -> screenKeys.choose(this, this::matchScreenKeys));
        matchScreenKeys();
    }

    /** The Windows-style keyboard over the desktop, with or without Android's own. */
    protected void addWinKeyboardButton() {
        winKeyboardButton = barButton(R.string.pnt_win_keyboard, R.drawable.ic_menu_keyboard, () -> {
            if (winKeyboard != null) winKeyboard.toggle();
        });
        matchWinKeyboard();
    }

    private void matchWinKeyboard() {
        if (winKeyboard == null) return;
        winKeyboard.match(!keyboardShown && bar != null && bar.getVisibility() != View.VISIBLE);
        if (winKeyboardButton != null) {
            String label = getString(R.string.pnt_win_keyboard);
            winKeyboardButton.setText(winKeyboard.wanted() ? "\u2713 " + label : label);
        }
        matchKeyboardButton();
        matchScreenKeys();
    }

    private boolean wantsDock() {
        return getSharedPreferences("app", MODE_PRIVATE).getBoolean("dock shown", true);
    }

    /** Shows or hides the buttons of the virtual mouse, whose gestures do without them. It is there while that mouse is on. */
    protected void addDockButton() {
        dockButton = barButton(R.string.pnt_mouse_dock, R.drawable.ic_menu_dock, () -> {
            boolean on = !wantsDock();
            getSharedPreferences("app", MODE_PRIVATE).edit().putBoolean("dock shown", on).apply();
            refreshMouseDock();
            if (!on) Toast.makeText(this, R.string.pnt_mouse_dock_off, Toast.LENGTH_LONG).show();
        });
        // The pointer's size, one after the other.
        pointerButton = barButton(R.string.pnt_pointer_size, R.drawable.ic_menu_mouse, () -> {
            int now = pointerSize(), next = now == 100 ? 75 : now == 75 ? 50 : now == 50 ? 150 : 100;
            getSharedPreferences("app", MODE_PRIVATE).edit().putInt("pointer size", next).apply();
            if (panel != null) panel.setPointerSize(next);
            session.external().syncSettings();
            refreshMouseDock();
        });
        refreshMouseDock();
    }

    private TextView pointerButton;

    private int pointerSize() {
        return getSharedPreferences("app", MODE_PRIVATE).getInt("pointer size", 100);
    }

    // ---- What the session tells us (on the link's thread) ----

    @Override
    public void onFrame(Bitmap frame) {
        PanelView p = panel;
        if (p != null) p.show(frame);
    }

    @Override
    public void onCaret(Rect caret, Rect window) {
        main.post(() -> {
            if (panel != null) panel.setCaret(caret, window);
        });
    }

    @Override
    public void onTouchKind(boolean drags, int x, int y) {
        main.post(() -> {
            if (panel != null) panel.setTouchKind(drags, x, y);
        });
    }

    @Override
    public void onPointerShape(int shape) {
        main.post(() -> {
            if (panel != null) panel.setPointerShape(shape);
        });
    }

    @Override
    public void onCursor(int x, int y, int buttons) {
        main.post(() -> {
            if (panel != null) panel.setCursor(x, y, buttons);
        });
    }

    @Override
    public void onCursorClip(Rect clip) {
        main.post(() -> {
            if (panel != null) panel.setCursorClip(clip);
        });
    }

    @Override
    public void onPointerHeld(boolean held) {
        main.post(() -> {
            if (this.held == held) return;
            this.held = held;
            matchCapture();
        });
    }

    void askForMicrophone() {
        if (!isDestroyed() && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[] {Manifest.permission.RECORD_AUDIO}, 1);
    }

    // ---- Small view helpers ----

    protected void showLog() {
        StringBuilder sb = new StringBuilder();
        File log = session.kernel.log();
        try (FileInputStream in = new FileInputStream(log)) {
            long skip = Math.max(0, log.length() - 16384);
            in.skip(skip);
            sb.append(Link.readAll(in));
        } catch (IOException e) {
            sb.append(e.getMessage());
        }
        TextView t = text(sb.toString(), 11, getColor(R.color.log_ink));
        t.setTypeface(android.graphics.Typeface.MONOSPACE);
        t.setTextIsSelectable(true);
        ScrollView s = new ScrollView(this);
        s.setBackgroundColor(getColor(R.color.back));
        s.addView(t);
        new AlertDialog.Builder(this).setTitle(R.string.pnt_log_title).setView(s)
                .setNeutralButton(R.string.pnt_help_report, (d, w) -> Report.show(this))
                .setPositiveButton(R.string.pnt_close, null).show();
    }

    /** Windows did not start, or ended. `again` is null where there is nothing to try. */
    protected void showLost(int title, String why, Runnable again) {
        if (isDestroyed() || isFinishing()) return;
        AlertDialog.Builder b = new AlertDialog.Builder(this).setTitle(title).setMessage(why).setCancelable(false)
                .setNegativeButton(R.string.pnt_close, (d, w) -> finishAndRemoveTask());
        if (again != null) b.setPositiveButton(R.string.pnt_lost_again, (d, w) -> again.run());
        boolean killed = title == R.string.pnt_lost_title && session.kernel.wasKilled();
        AlertDialog d = b.setNeutralButton(killed ? R.string.pnt_kept_what : R.string.pnt_help_report, null).show();
        // What it opens is above it, and leads back to it.
        d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
            if (killed) Kept.show(this);
            else Report.show(this);
        });
    }

    protected TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        return t;
    }

    /** On the bar's first page: a large icon in a colour of its own, as on a phone's home screen. Three are in a row. */
    protected TextView barTile(int label, int icon, int color, Runnable r) {
        GradientDrawable back = new GradientDrawable();
        back.setColor(color);
        back.setCornerRadius(dp(12));
        android.graphics.drawable.LayerDrawable d = new android.graphics.drawable.LayerDrawable(
                new android.graphics.drawable.Drawable[] {back, getDrawable(icon)});
        d.setLayerInset(1, dp(11), dp(11), dp(11), dp(11));
        d.setBounds(0, 0, dp(48), dp(48));
        TextView t = pressed(text(getString(label), 13, getColor(R.color.ink)), () -> {
            showBar(false);
            r.run();
        });
        t.setCompoundDrawables(null, d, null, null);
        t.setCompoundDrawablePadding(dp(7));
        t.setPadding(dp(4), dp(10), dp(4), dp(8));
        t.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout row = front.getChildCount() == 0 ? null : (LinearLayout) front.getChildAt(front.getChildCount() - 1);
        if (row == null || row.getChildCount() == 3) {
            row = new LinearLayout(this);
            row.setWeightSum(3);
            row.setBaselineAligned(false);
            front.addView(row, new LinearLayout.LayoutParams(-1, -2));
        }
        row.addView(t, new LinearLayout.LayoutParams(0, -1, 1));
        return t;
    }

    /** On the bar's other page. */
    protected TextView barButton(int label, int icon, Runnable r) {
        TextView t = line(label, icon, () -> {
            showBar(false);
            r.run();
        });
        more.addView(t);
        return t;
    }

    protected TextView line(int label, int icon, Runnable r) {
        TextView t = pressed(text(getString(label), 14, getColor(R.color.ink)), r);
        android.graphics.drawable.Drawable d = getDrawable(icon).mutate();
        d.setTint(getColor(R.color.ink));
        d.setBounds(0, 0, dp(20), dp(20));
        t.setCompoundDrawablesRelative(d, null, null, null);
        t.setCompoundDrawablePadding(dp(14));
        t.setPadding(dp(12), dp(6), dp(12), dp(6));
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setMinHeight(dp(46));
        t.setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
        return t;
    }

    protected TextView pressed(TextView t, Runnable r) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(Color.WHITE);
        shape.setCornerRadius(dp(8));
        t.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(getColor(R.color.bar_rule)), null, shape));
        t.setOnClickListener(v -> r.run());
        t.setFocusable(false);
        return t;
    }

    protected int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
