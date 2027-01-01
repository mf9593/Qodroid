package com.pocketnt.app;

import android.graphics.Bitmap;
import android.graphics.ColorSpace;
import android.hardware.HardwareBuffer;
import android.os.Build;
import android.util.Log;

/**
 * Receives GPU-backed AHardwareBuffer swapchain slots from the session host over a
 * companion SEQPACKET socket and wraps them as zero-copy hardware Bitmaps (API 28+).
 */
final class DirectFrame {
    private static final boolean LOADED;

    static {
        boolean ok = false;
        if (Build.VERSION.SDK_INT >= 28) {
            try {
                System.loadLibrary("pntbuf");
                ok = true;
            } catch (Throwable t) {
                Log.i(Kernel.TAG, "direct frame unavailable: " + t.getMessage());
            }
        }
        LOADED = ok;
    }

    static final class Swapchain {
        final int id;
        final HardwareBuffer[] buffers;
        final Bitmap[] bitmaps;

        Swapchain(int id, HardwareBuffer[] buffers, Bitmap[] bitmaps) {
            this.id = id;
            this.buffers = buffers;
            this.bitmaps = bitmaps;
        }

        void close() {
            for (HardwareBuffer hb : buffers) {
                if (hb != null) {
                    try {
                        hb.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
    }

    private DirectFrame() { }

    static boolean available() {
        return LOADED;
    }

    static int connect(String sessionName, long viewHwnd) {
        if (!LOADED || sessionName == null || sessionName.isEmpty()) return -1;
        return nativeConnect(sessionName + ".ahb", viewHwnd);
    }

    static Swapchain receive(int sockFd, int swapId, int count) {
        if (!LOADED || sockFd < 0 || count <= 0 || count > 8 || Build.VERSION.SDK_INT < 28) return null;
        HardwareBuffer[] bufs = new HardwareBuffer[count];
        Bitmap[] maps = new Bitmap[count];
        ColorSpace srgb = ColorSpace.get(ColorSpace.Named.SRGB);
        for (int i = 0; i < count; i++) {
            HardwareBuffer hb = nativeRecv(sockFd);
            if (hb == null) {
                for (int j = 0; j < i; j++) bufs[j].close();
                return null;
            }
            Bitmap b = Bitmap.wrapHardwareBuffer(hb, srgb);
            if (b == null) {
                hb.close();
                for (int j = 0; j < i; j++) bufs[j].close();
                return null;
            }
            bufs[i] = hb;
            maps[i] = b;
        }
        return new Swapchain(swapId, bufs, maps);
    }

    static void close(int sockFd) {
        if (LOADED && sockFd >= 0) nativeClose(sockFd);
    }

    private static native int nativeConnect(String abstractName, long viewHwnd);
    private static native HardwareBuffer nativeRecv(int sockFd);
    private static native void nativeClose(int sockFd);
}
