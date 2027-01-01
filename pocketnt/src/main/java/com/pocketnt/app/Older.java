package com.pocketnt.app;

import android.Manifest;
import android.app.Activity;
import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.app.UiModeManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Insets;
import android.os.Build;
import android.os.CombinedVibration;
import android.os.Environment;
import android.os.VibrationEffect;
import android.os.VibratorManager;
import android.view.DisplayCutout;
import android.view.InputDevice;
import android.view.RoundedCorner;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;

/** What Android 10 and 11 do in another way than later ones, or not at all. The rest of the app does not have to know. */
@SuppressWarnings("deprecation")  // the old ways are what this is for
final class Older {
    private static final boolean TEN = Build.VERSION.SDK_INT < 30, BEFORE_TWELVE = Build.VERSION.SDK_INT < 31;

    private Older() {}

    // ---- The screen ----

    /** The window reaches below Android's bars. Before its content is set. */
    static void wholeScreen(Window w) {
        // Beside the camera, too. Without this, Android 11 to 14 leave a black bar there in landscape.
        WindowManager.LayoutParams p = w.getAttributes();
        p.layoutInDisplayCutoutMode = TEN ? WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                : WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        w.setAttributes(p);
        if (!TEN) {
            w.setDecorFitsSystemWindows(false);
            return;
        }
        // A window with this flag does not hear of the keyboard; hideBars() does the same without it.
        w.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        add(w, View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    /** Android's bars go, and come for a moment with a swipe. After the content is set. */
    static void hideBars(Window w) {
        if (TEN) {
            add(w, View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
            return;
        }
        WindowInsetsController c = w.getInsetsController();
        if (c == null) return;
        c.hide(WindowInsets.Type.systemBars());
        c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
    }

    /** The colour of what is in Android's bars. After the content is set. */
    static void colourBars(Window w, boolean dark) {
        if (TEN) {
            if (!dark) add(w, View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
            return;
        }
        WindowInsetsController c = w.getInsetsController();
        int light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        if (c != null) c.setSystemBarsAppearance(dark ? 0 : light, light);
    }

    private static void add(Window w, int flags) {
        View v = w.getDecorView();
        v.setSystemUiVisibility(v.getSystemUiVisibility() | flags);
    }

    static Insets camera(WindowInsets in) {
        if (!TEN) return in.getInsets(WindowInsets.Type.displayCutout());
        DisplayCutout c = in.getDisplayCutout();
        return c == null ? Insets.NONE : Insets.of(c.getSafeInsetLeft(), c.getSafeInsetTop(), c.getSafeInsetRight(), c.getSafeInsetBottom());
    }

    /** The height of the keyboard, 0 without one. */
    static int keyboard(WindowInsets in) {
        if (!TEN) return in.getInsets(WindowInsets.Type.ime()).bottom;
        int bottom = in.getSystemWindowInsets().bottom;
        return bottom > in.getStableInsets().bottom ? bottom : 0;
    }

    /** The height of Android's own bar at the lower edge, whether it shows or not. */
    static int navigation(WindowInsets in) {
        return TEN ? in.getStableInsets().bottom : in.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()).bottom;
    }

    /** The navigation bar may be hidden or on either side. Ignore the IME here. */
    static Insets landscapeEdges(WindowInsets in, int floor, int gestureLimit) {
        Insets nav = TEN ? in.getStableInsets() : in.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars());
        Insets gestures = in.getSystemGestureInsets();
        Insets cut = camera(in);
        int side = Math.max(Math.max(nav.left, nav.right), Math.max(nav.bottom, floor));
        side = Math.max(side, Math.min(gestureLimit, Math.max(gestures.left, gestures.right)));
        side = Math.max(side, Math.max(cut.left, cut.right));

        // In a round corner of radius r, (r - x)^2 + (r - y)^2 must not exceed r^2.
        // Share the inset between the two axes unless the cutout already covers most of it.
        double r = corner(in);
        side = Math.max(side, (int) Math.ceil(r * (1 - Math.sqrt(.5))));
        double dx = Math.max(0, r - side);
        int end = (int) Math.ceil(r - Math.sqrt(r * r - dx * dx));
        return Insets.of(side, Math.max(end, cut.top), side, Math.max(end, Math.max(cut.bottom, nav.bottom)));
    }

    /** All that covers the window's sides: bars, camera and keyboard. */
    static Insets covered(WindowInsets in) {
        return TEN ? Insets.max(in.getSystemWindowInsets(), camera(in))
                : in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
    }

    static WindowInsets consumed(WindowInsets in) {
        return TEN ? in.consumeSystemWindowInsets() : WindowInsets.CONSUMED;
    }

    /** The largest radius of the screen's corners. Before Android 12 nobody says it. */
    static int corner(WindowInsets in) {
        if (BEFORE_TWELVE) return 0;
        int r = 0;
        for (int at : new int[] {RoundedCorner.POSITION_TOP_LEFT, RoundedCorner.POSITION_TOP_RIGHT,
                RoundedCorner.POSITION_BOTTOM_LEFT, RoundedCorner.POSITION_BOTTOM_RIGHT}) {
            RoundedCorner c = in.getRoundedCorner(at);
            if (c != null) r = Math.max(r, c.getRadius());
        }
        return r;
    }

    // ---- The theme ----

    /** The app is light or dark, or as Android is: one of UiModeManager's. */
    static void theme(Activity a, int mode) {
        if (BEFORE_TWELVE) a.recreate();  // themed() is asked again
        else a.getSystemService(UiModeManager.class).setApplicationNightMode(mode);  // onConfigurationChanged() follows
    }

    /** For attachBaseContext(): before Android 12 no app has a theme of its own, but an activity can. */
    static Context themed(Context base) {
        if (!BEFORE_TWELVE) return base;
        int mode = base.getSharedPreferences("app", Context.MODE_PRIVATE).getInt("theme", UiModeManager.MODE_NIGHT_AUTO);
        if (mode == UiModeManager.MODE_NIGHT_AUTO) return base;
        Configuration c = new Configuration(base.getResources().getConfiguration());
        c.uiMode = c.uiMode & ~Configuration.UI_MODE_NIGHT_MASK
                | (mode == UiModeManager.MODE_NIGHT_YES ? Configuration.UI_MODE_NIGHT_YES : Configuration.UI_MODE_NIGHT_NO);
        return base.createConfigurationContext(c);
    }

    // ---- The phone's files ----

    /** Whether Windows may use them, as drive D:. */
    static boolean mayUseFiles(Context ctx) {
        return TEN ? ctx.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
                : Environment.isExternalStorageManager();
    }

    /** Asks for them with Android 10's question. False on others, which have a page in the settings for it. */
    static boolean askForFiles(Activity a) {
        if (TEN) a.requestPermissions(new String[] {Manifest.permission.WRITE_EXTERNAL_STORAGE}, 3);
        return TEN;
    }

    // ---- For reports ----

    static String chip() {
        return BEFORE_TWELVE ? Build.HARDWARE + " " + Build.BOARD : Build.SOC_MANUFACTURER + " " + Build.SOC_MODEL;
    }

    private static String ending(int reason) {
        switch (reason) {
            case ApplicationExitInfo.REASON_SIGNALED: return "a signal";
            case ApplicationExitInfo.REASON_LOW_MEMORY: return "ANDROID ENDED IT: MEMORY WAS SHORT";
            case ApplicationExitInfo.REASON_CRASH: return "the app crashed";
            case ApplicationExitInfo.REASON_CRASH_NATIVE: return "the app crashed in a library";
            case ApplicationExitInfo.REASON_ANR: return "the app did not answer";
            case ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE: return "ANDROID ENDED IT: IT USED TOO MUCH";
            case ApplicationExitInfo.REASON_DEPENDENCY_DIED: return "what it needs has ended";
            case ApplicationExitInfo.REASON_OTHER: return "the phone ended it";
            case 16: return "an update";  // REASON_PACKAGE_UPDATED, of Android 14
            default: return "?";
        }
    }

    /** How the app's own processes ended, but for those the user closed. Android 10 does not say. */
    static void ends(Context ctx, StringBuilder b) {
        if (TEN) return;
        for (ApplicationExitInfo e : ctx.getSystemService(ActivityManager.class).getHistoricalProcessExitReasons(ctx.getPackageName(), 0, 8)) {
            switch (e.getReason()) {
                case ApplicationExitInfo.REASON_USER_REQUESTED: case ApplicationExitInfo.REASON_USER_STOPPED:
                case ApplicationExitInfo.REASON_EXIT_SELF: case ApplicationExitInfo.REASON_PERMISSION_CHANGE:
                    continue;
                default:
            }
            b.append(new java.util.Date(e.getTimestamp()).toInstant()).append(" reason ").append(e.getReason())
                    .append(" (").append(ending(e.getReason())).append("), status ").append(e.getStatus()).append(", ").append(e.getDescription())
                    .append(e.getImportance() <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE ? ", in use" : ", in the background")
                    .append(e.getRss() > 0 ? ", " + (e.getRss() >> 10) + " MB without Windows' programs" : "")
                    .append(e.getProcessName() == null || e.getProcessName().equals(ctx.getPackageName()) ? "" : ", " + e.getProcessName()).append('\n');
        }
    }

    // ---- Game controllers ----

    /** Lets each of its two motors turn as strong as asked for. False if it has no two, or Android does not tell them apart. */
    static boolean shake(InputDevice d, int strong, int weak, int ms) {
        if (BEFORE_TWELVE) return false;
        VibratorManager all = d.getVibratorManager();
        int[] ids = all.getVibratorIds();
        if (ids.length < 2) return false;
        if (strong == 0 && weak == 0) {
            all.cancel();
            return true;
        }
        CombinedVibration.ParallelCombination both = CombinedVibration.startParallel();
        if (strong > 0) both.addVibrator(ids[0], VibrationEffect.createOneShot(ms, strong));
        if (weak > 0) both.addVibrator(ids[1], VibrationEffect.createOneShot(ms, weak));
        all.vibrate(both.combine());
        return true;
    }
}
