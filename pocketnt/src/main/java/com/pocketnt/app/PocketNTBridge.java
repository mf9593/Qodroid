package com.pocketnt.app;

import android.content.Context;

/**
 * Small public surface Qodroid uses to apply policies inside the embedded
 * PocketNT session without starting a second kernel on the same rootfs.
 */
public final class PocketNTBridge {
    private PocketNTBridge() { }

    /** Whether the embedded Windows session is currently running. */
    public static boolean isSessionRunning(Context context) {
        return Session.active();
    }

    /**
     * Starts a program inside the active Windows session. {@code program}
     * follows the Link protocol: arguments are separated by tabs.
     */
    public static boolean runInActiveSession(String program) {
        return Session.runInActiveSession(program);
    }
}
