package com.pocketnt.app;

import android.content.Context;
import android.net.ConnectivityManager;
import android.os.SystemClock;

import java.util.ArrayDeque;
import java.util.Locale;

/** How a download goes: what the thread at work tells is turned into what the user should know, also while nothing comes. */
final class Flow {
    private static final long STALLED = 4000, WINDOW = 10000, WEAK = 300_000;  // ms, ms, bytes in a second

    /** The user does not want to wait for the next try. */
    volatile boolean now;
    /** A connection that may cost money will do. */
    volatile boolean paid;

    private volatile long at = -1, moved = SystemClock.elapsedRealtime();
    private final ArrayDeque<long[]> seen = new ArrayDeque<>();  // time and bytes, once a second: of the main thread

    /** From the thread at work, often. */
    void at(long done) {
        if (done == at) return;
        at = done;
        moved = SystemClock.elapsedRealtime();
    }

    static boolean online(Context ctx) {
        return ctx.getSystemService(ConnectivityManager.class).getActiveNetwork() != null;
    }

    static boolean metered(Context ctx) {
        ConnectivityManager net = ctx.getSystemService(ConnectivityManager.class);
        return net.getActiveNetwork() != null && net.isActiveNetworkMetered();
    }

    boolean stalled() {
        return SystemClock.elapsedRealtime() - moved > STALLED;
    }

    /** Once a second, before the two below. */
    void look() {
        long t = SystemClock.elapsedRealtime(), done = at;
        if (done < 0) return;
        if (!seen.isEmpty() && (done < seen.peekLast()[1] || stalled())) seen.clear();  // from its start again, or after a break
        seen.add(new long[] {t, done});
        while (t - seen.peekFirst()[0] > WINDOW) seen.removeFirst();
    }

    /** Bytes in a second, -1 while that is not known. */
    long speed() {
        if (seen.size() < 3) return -1;
        long[] a = seen.peekFirst(), b = seen.peekLast();
        return (b[1] - a[1]) * 1000 / Math.max(1, b[0] - a[0]);
    }

    /** " · 3.2 MB/s", or nothing. */
    String speedText() {
        long s = speed();
        return s <= 0 || stalled() ? "" : String.format(Locale.getDefault(), " \u00b7 %.1f MB/s", s / 1e6);
    }

    /** What is wrong with the connection, null if it is good enough. */
    Integer problem(Context ctx) {
        if (stalled()) return online(ctx) ? R.string.pnt_net_silent : R.string.pnt_net_none;
        return seen.size() >= 9 && speed() < WEAK ? R.string.pnt_net_weak : null;
    }
}
