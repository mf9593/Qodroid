package com.pocketnt.app;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.view.Display;
import android.view.Window;
import android.view.WindowManager;

/** The display's fastest way to show at its present size: Windows is told of it, and Android is asked for it. */
final class Refresh {
    private Refresh() {}

    private static Display.Mode fastest(Display d) {
        Display.Mode now = d.getMode(), best = now;
        for (Display.Mode m : d.getSupportedModes())
            if (m.getPhysicalWidth() == now.getPhysicalWidth() && m.getPhysicalHeight() == now.getPhysicalHeight()
                    && m.getRefreshRate() > best.getRefreshRate()) best = m;
        return best;
    }

    /** Pictures a second of the phone's own screen. */
    static int rate(Context ctx) {
        Display d = ctx.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
        return d == null ? 60 : Math.round(fastest(d).getRefreshRate());
    }

    /** Android otherwise may show a window at 60. */
    @SuppressWarnings("deprecation")  // Context.getDisplay() is not there on Android 10
    static void prefer(Window w) {
        WindowManager.LayoutParams p = w.getAttributes();
        p.preferredDisplayModeId = fastest(w.getWindowManager().getDefaultDisplay()).getModeId();
        w.setAttributes(p);
    }
}
