package com.pocketnt.app;

import android.app.Activity;
import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * The version of the PocketNT engine that is embedded in Qodroid. It ships and updates with the host app, so there is no
 * standalone update check or download link.
 */
final class Updates {
    private static final int MOST_NOTES = 1 << 20;

    /** For development: this is the version, not the one of the app. */
    static String pretendCurrent;

    private Updates() { }

    static String version(Context ctx) {
        if (pretendCurrent != null) return pretendCurrent;
        return "0.6.0";
    }

    /** Embedded into Qodroid: remove any old cached standalone update package. */
    static void look(Activity a) {
        new File(a.getCacheDir(), "PocketNT-update.apk").delete();
    }

    static String read(String address) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(address).openConnection();
        try {
            c.setRequestProperty("User-Agent", "PocketNT");
            c.setConnectTimeout(10000);
            c.setReadTimeout(10000);
            if (c.getResponseCode() != 200) throw new IOException(c.getURL().getHost() + ": " + c.getResponseCode());
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream all = new ByteArrayOutputStream();
                byte[] b = new byte[1 << 14];
                for (int n; all.size() < MOST_NOTES && (n = in.read(b)) > 0; ) all.write(b, 0, n);
                return all.toString("UTF-8");
            }
        } finally {
            c.disconnect();
        }
    }
}
