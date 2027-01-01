package com.pocketnt.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Whether the phone's GPU can draw for Windows. A program of its own finds out (driver/gpu, --probe), since a driver
 * may crash or hang; the answer is kept until the app or Android changes, unless it was no. Without the GPU, Windows'
 * own software renderer draws what needs Direct3D, and everything else is as before.
 */
final class Gpu {
    /** For development: no phone's GPU, but this answer. */
    static String pretend;

    private static final int SECONDS = 10;
    private static String text;                 // what the program said, null until it was asked
    private static List<Runnable> waiting;      // while it is asked

    private Gpu() { }

    /** Runs this on the main thread once the answer is there, at once if it is already. Main thread. */
    static void ask(Context ctx, Runnable then) {
        VulkanDrivers.giveUp(ctx);
        if (text != null) {
            then.run();
            return;
        }
        SharedPreferences prefs = ctx.getSharedPreferences("app", Context.MODE_PRIVATE);
        if (pretend == null && version(ctx).equals(prefs.getString("gpu asked", null))) {
            text = prefs.getString("gpu", "");
            then.run();
            return;
        }
        if (waiting != null) {
            waiting.add(then);
            return;
        }
        waiting = new ArrayList<>();
        waiting.add(then);
        Context app = ctx.getApplicationContext();
        new Thread(() -> {
            String said;
            if (pretend != null) {
                said = pretend;
            } else {
                VulkanDrivers.Entry custom = VulkanDrivers.activeEntry(app);
                if (custom != null) {
                    said = probe(app, custom.library.getAbsolutePath(), true);
                    if (!said.endsWith("\nok")) {
                        // Custom driver crashed (SIGSEGV/SIGABRT/SIGBUS), hung, or failed --probe:
                        // revert to Android's system driver once and re-probe so Windows starts cleanly.
                        VulkanDrivers.fallbackToSystem(app, custom, failureReason(said));
                        said = probe(app, "system", false);
                    }
                } else {
                    said = probe(app, VulkanDrivers.envValue(app), false);
                }
            }
            Log.i(Kernel.TAG, "gpu: " + said.replace('\n', ' '));
            final String answer = said;
            new Handler(Looper.getMainLooper()).post(() -> {
                text = answer;
                if (pretend == null && fits()) prefs.edit().putString("gpu asked", version(app)).putString("gpu", answer).apply();
                List<Runnable> all = waiting;
                waiting = null;
                for (Runnable r : all) r.run();
            });
        }, "pocketnt-gpu").start();
    }

    /** What an answer is good for. */
    private static String version(Context ctx) {
        return Updates.version(ctx) + " " + Build.FINGERPRINT + " " + VulkanDrivers.activeId(ctx);
    }

    /** Clears the cached probe so the newly selected Vulkan driver is probed on the next start. */
    static void reset(Context ctx) {
        text = null;
        ctx.getSharedPreferences("app", Context.MODE_PRIVATE).edit().remove("gpu asked").remove("gpu").apply();
    }

    static boolean fits() {
        return text != null && text.endsWith("\nok");
    }

    /** Whether only the ways to draw of older versions of Vulkan give the right picture. */
    static boolean old() {
        return text != null && text.contains("\n[gpu] draws the older way\n");
    }

    /** Whether Windows has to do without it, because it does not fit or the user wants so. False until it is known. */
    static boolean unfit() {
        return text != null && (!fits() || off);
    }

    private static boolean off;  // as Windows was started

    /** Whether the user turned it off: a GPU can fit, and its driver still draw something wrong. */
    static boolean unwanted(Context ctx) {
        return ctx.getSharedPreferences("app", Context.MODE_PRIVATE).getBoolean("gpu off", false);
    }

    static void want(Context ctx, boolean on) {
        ctx.getSharedPreferences("app", Context.MODE_PRIVATE).edit().putBoolean("gpu off", !on).commit();
    }

    /** Before Windows starts: what the user wants counts from now on. */
    static void decide(Context ctx) {
        off = unwanted(ctx);
    }

    /** Everything it said. */
    static String text() {
        return text == null ? "not asked" : off ? text + "\nturned off by the user" : text;
    }

    /** Its name, or what there is instead. */
    static String name() {
        for (String line : text().split("\n")) if (line.startsWith("gpu ")) return line.substring(4);
        return "?";
    }

    private static String failureReason(String said) {
        if (said == null || said.isEmpty()) return "probe failed";
        String[] lines = said.split("\n");
        for (int i = lines.length - 1; i >= 0; i--) {
            String line = lines[i].trim();
            if (line.startsWith("no ")) return line.substring(3).trim();
            if (line.startsWith("no:")) return line.substring(3).trim();
        }
        return "probe failed";
    }

    private static String probe(Context ctx, String vkDriver, boolean strict) {
        StringBuilder said = new StringBuilder();
        Process p;
        try {
            ProcessBuilder pb = new ProcessBuilder(new File(ctx.getApplicationInfo().nativeLibraryDir, "libpntgpu.so").getAbsolutePath(), "--probe")
                    .redirectErrorStream(true);
            if (vkDriver != null) pb.environment().put("POCKETNT_VULKAN_DRIVER", vkDriver);
            if (strict) pb.environment().put("POCKETNT_VULKAN_STRICT", "1");
            p = pb.start();
        } catch (IOException e) {
            return "no " + e.getMessage();
        }
        Thread reader = new Thread(() -> {
            try (BufferedReader in = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                for (String line; (line = in.readLine()) != null; )
                    synchronized (said) {
                        if (said.length() < 4000) said.append(line).append('\n');
                    }
            } catch (IOException ignored) {
                // it was ended
            }
        }, "pocketnt-gpu-says");
        reader.start();
        String end = null;
        try {
            if (!p.waitFor(SECONDS, TimeUnit.SECONDS)) {
                end = "no answer after " + SECONDS + " seconds";
                p.destroyForcibly();
            }
            reader.join(1000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        synchronized (said) {
            if (end == null && p.exitValue() > 128) end = "no it crashed, signal " + (p.exitValue() - 128);
            if (end != null) said.append(end);
            return said.toString().trim();
        }
    }
}
