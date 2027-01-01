package com.pocketnt.app;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** A file from its maker's site. It is there under its name only when it is whole. */
final class Download {
    interface Progress {
        /** False to give up. `all` is 0 where the server does not say. */
        boolean at(long done, long all);
    }

    private Download() { }

    private static final int TRIES = 10, FIRST = 3;  // without anything new in between; for the first piece

    /** The server answered, and not with the file. */
    private static final class Refused extends IOException {
        Refused(String why) {
            super(why);
        }
    }

    private static final class Cancelled extends IOException {
        Cancelled() {
            super("cancelled");
        }
    }

    /** Not for the main thread. sha256 is null for a file that is always the newest. */
    static void get(Context ctx, String address, String sha256, File to, Progress progress) throws IOException {
        File part = new File(to.getPath() + ".part");
        try (OutputStream out = new FileOutputStream(part)) {
            MessageDigest sum = MessageDigest.getInstance("SHA-256");
            long[] at = {0, 0};  // done, all
            String[] which = {null};
            // Phones lose their connection, or change from Wi-Fi to the mobile network: it goes on from where it was.
            int offline = 0;
            for (int tries = 0; ; tries++) {
                long before = at[0];
                try {
                    more(address, out, sum, at, which, progress);
                    if (at[1] == 0 || at[0] == at[1]) break;
                    throw new IOException(ctx.getString(R.string.pnt_program_broken));
                } catch (Cancelled | Refused e) {
                    throw e;
                } catch (IOException e) {
                    Log.i(Kernel.TAG, "download: " + e);
                    if (at[0] > before) tries = offline = 0;
                    if (!Flow.online(ctx) && offline++ < 200) tries--;  // for ten minutes
                    // Without a name for this version of the file, its rest cannot be asked for.
                    if (at[0] > 0 && which[0] == null || tries >= (at[0] == 0 ? FIRST : TRIES))
                        throw new IOException(ctx.getString(R.string.pnt_program_broken), e);
                    for (int i = 0; i < 6; i++) {
                        Thread.sleep(500);
                        if (!progress.at(at[0], at[1])) throw new Cancelled();
                    }
                }
            }
            StringBuilder hex = new StringBuilder();
            for (byte x : sum.digest()) hex.append(String.format("%02x", x));
            if (sha256 != null && !sha256.contentEquals(hex)) throw new IOException(ctx.getString(R.string.pnt_program_broken));
            if (!part.renameTo(to)) throw new IOException("rename " + part);
        } catch (NoSuchAlgorithmException | InterruptedException e) {
            throw new IOException(e);
        } finally {
            part.delete();
        }
    }

    /** From at[0] on. `which` is what the server calls this version of the file: another one is not a rest of it. */
    private static void more(String address, OutputStream out, MessageDigest sum, long[] at, String[] which, Progress progress) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(address).openConnection();
        try {
            c.setRequestProperty("User-Agent", "PocketNT");
            c.setRequestProperty("Accept-Encoding", "identity");
            if (at[0] > 0) {
                c.setRequestProperty("Range", "bytes=" + at[0] + "-");
                c.setRequestProperty("If-Range", which[0]);
            }
            c.setConnectTimeout(20000);
            c.setReadTimeout(30000);
            int code = c.getResponseCode();
            if (code != (at[0] > 0 ? HttpURLConnection.HTTP_PARTIAL : HttpURLConnection.HTTP_OK)) {
                String why = new URL(address).getHost() + ": " + code;
                throw code >= 500 ? new IOException(why) : new Refused(why);  // a server in trouble may recover
            }
            if (at[0] == 0) {
                at[1] = Math.max(c.getContentLengthLong(), 0);
                String tag = c.getHeaderField("ETag");
                which[0] = tag != null && !tag.startsWith("W/") ? tag : c.getHeaderField("Last-Modified");
            }
            try (InputStream in = c.getInputStream()) {
                byte[] b = new byte[1 << 16];
                for (int n; (n = in.read(b)) > 0; ) {
                    out.write(b, 0, n);
                    sum.update(b, 0, n);
                    at[0] += n;
                    if (!progress.at(at[0], at[1])) throw new Cancelled();
                }
            }
        } finally {
            c.disconnect();
        }
    }
}
