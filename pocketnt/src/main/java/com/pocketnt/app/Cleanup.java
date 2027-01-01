package com.pocketnt.app;

import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import android.text.format.Formatter;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * Frees space: Windows' temporary files, what browsers keep of pages, and prepared images of programs that are gone or
 * were updated (kernel/src/image.cpp). Nothing of the user's is among it, and all of it is made again when it is needed. Windows
 * is off meanwhile, since its programs do not expect their files to go.
 */
final class Cleanup {
    private static final String[] BROWSERS = {"Microsoft/Edge/User Data", "Google/Chrome/User Data", "Mozilla/Firefox/Profiles"};
    private static final String[] KEPT = {"Cache", "Code Cache", "GPUCache", "DawnGraphiteCache", "DawnWebGPUCache", "cache2", "startupCache"};

    private Cleanup() { }

    @SuppressWarnings("deprecation")  // a dialog that shows that it works
    static void show(MainActivity a) {
        File root = a.session.kernel.root();
        ProgressDialog wait = ProgressDialog.show(a, null, a.getString(R.string.pnt_clean_looking), true, false);
        new Thread(() -> {
            long found = go(root, false);
            a.runOnUiThread(() -> {
                if (a.isDestroyed()) return;
                wait.dismiss();
                AlertDialog.Builder b = new AlertDialog.Builder(a).setTitle(R.string.pnt_bar_clean);
                if (found < 1 << 20) b.setMessage(R.string.pnt_clean_nothing).setNegativeButton(R.string.pnt_close, null);
                else b.setMessage(a.getString(R.string.pnt_clean_about, Formatter.formatShortFileSize(a, found)))
                        .setPositiveButton(R.string.pnt_bar_clean, (d, w) -> clean(a, root)).setNegativeButton(R.string.pnt_cancel, null);
                b.show();
            });
        }, "pocketnt-clean").start();
    }

    @SuppressWarnings("deprecation")
    private static void clean(MainActivity a, File root) {
        a.session.stop();
        ProgressDialog wait = ProgressDialog.show(a, null, a.getString(R.string.pnt_clean_doing), true, false);
        new Thread(() -> {
            long freed = go(root, true);
            a.runOnUiThread(() -> {
                Toast.makeText(a, a.getString(R.string.pnt_clean_done, Formatter.formatShortFileSize(a, freed)), Toast.LENGTH_LONG).show();
                if (a.isDestroyed()) return;
                wait.dismiss();
                a.launch(null);
            });
        }, "pocketnt-clean").start();
    }

    /** How much there is, and away with it if that is wanted. */
    private static long go(File root, boolean delete) {
        long all = inside(new File(root, "Windows/Temp"), delete);
        for (File user : list(new File(root, "Users"))) {
            File local = new File(user, "AppData/Local");
            if (link(user) || !local.isDirectory()) continue;
            all += inside(new File(local, "Temp"), delete);
            for (String browser : BROWSERS)
                for (File profile : list(new File(local, browser)))
                    for (String cache : KEPT) all += inside(new File(profile, cache), delete);
        }
        for (File image : list(new File(root.getPath() + ".images"))) {
            if (!stale(image)) continue;
            long size = image.length();
            if (!delete || image.delete()) all += size;
        }
        return all;
    }

    private static File[] list(File folder) {
        File[] all = folder.listFiles();
        return all != null ? all : new File[0];
    }

    /** What is in a folder, which itself stays. Links are not followed: they may lead to the phone's own files. */
    private static long inside(File folder, boolean delete) {
        if (link(folder)) return 0;
        long all = 0;
        for (File f : list(folder)) {
            if (!link(f)) all += f.isDirectory() ? inside(f, delete) : f.length();
            if (delete) f.delete();
        }
        return all;
    }

    private static boolean link(File f) {
        try {
            return OsConstants.S_ISLNK(Os.lstat(f.getPath()).st_mode);
        } catch (ErrnoException e) {
            return true;  // nothing to go into
        }
    }

    /** Whether the file that an image was made from is gone or another one now: the image's last page tells which it was. */
    private static boolean stale(File image) {
        if (!image.getName().matches("[0-9a-f]{16}")) return false;
        try (RandomAccessFile in = new RandomAccessFile(image, "r")) {
            byte[] page = new byte[4096];
            in.seek(Math.max(0, in.length() - page.length));
            in.readFully(page);
            // struct Origin: magic, base, device, inode, size, changed (2), image's size, length of the path; then the path
            ByteBuffer b = ByteBuffer.wrap(page).order(ByteOrder.LITTLE_ENDIAN);
            if (!new String(page, 0, 6, StandardCharsets.US_ASCII).equals("PNTIMG") && !new String(page, 0, 6, StandardCharsets.US_ASCII).equals("PNTIMP")) return false;
            long inode = b.getLong(24), size = b.getLong(32);
            int length = b.getInt(60);
            if (length <= 0 || length > page.length - 64) return false;
            StructStat now = Os.stat(new String(page, 64, length, StandardCharsets.UTF_8));
            return now.st_ino != inode || now.st_size != size;
        } catch (ErrnoException e) {
            return e.errno == OsConstants.ENOENT || e.errno == OsConstants.ENOTDIR;
        } catch (IOException e) {
            return false;
        }
    }
}
