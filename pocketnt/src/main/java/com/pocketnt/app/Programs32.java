package com.pocketnt.app;

import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.util.Log;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * What Windows needs for 32-bit programs, for those who installed it with a PocketNT before 0.2.5, and .NET Framework for x64 programs
 * with the lists that sign Windows' files, for those with one before 0.2.6. It comes from the image
 * Windows was made from: at once if that is still on the phone, else from Microsoft's server, once the user agreed.
 *
 * Also the part that speaks text, which a PocketNT before 0.5.3 left out: only if the image is still on the phone, without a word.
 */
final class Programs32 {
    // On the phone, and of the image: it has the files in pieces with many others. The second ones are without the part for 32-bit programs.
    private static final long SIZE = 1_800_000_000L, DOWNLOAD = 3_800_000_000L, NET_SIZE = 600_000_000L, NET_DOWNLOAD = 2_100_000_000L, SPEECH_SIZE = 500_000_000L;

    private static volatile boolean working, cancelled;
    private static volatile Process process;
    private static volatile int percent;

    private Programs32() { }

    private static File last(Kernel k) {
        return new File(k.root(), "Windows/SysWOW64/ntdll.dll");
    }

    static boolean missing(Kernel k) {
        return k.installed() && (!last(k).isFile() || onlyNet(k));
    }

    /** Whether 32-bit programs run, and only x64 ones that need .NET do not. */
    private static boolean onlyNet(Kernel k) {
        return last(k).isFile() && !net(k.root()).isFile();
    }

    private static File net(File root) {
        return new File(root, "Windows/Microsoft.NET/Framework64/v4.0.30319/mscoreei.dll");
    }

    static int title(Kernel k) {
        return onlyNet(k) ? R.string.pnt_add_net : R.string.pnt_bar_32;
    }

    static boolean working() {
        return working;
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences("app", Context.MODE_PRIVATE);
    }

    /** The image this Windows is from; null if it is of another version, or was made on a computer. */
    private static WindowsImage image(Context ctx) {
        if (!WindowsImage.VERSION.equals(prefs(ctx).getString("windows version", null))) return null;
        WindowsImage i = WindowsImage.of(prefs(ctx).getString("windows language", "en"));
        return i.x86 == null ? null : i;
    }

    /** At the start, with the desktop there. True if it has something to say. */
    static boolean look(MainActivity a) {
        Kernel k = a.session.kernel;
        if (working) return false;
        if (!missing(k)) {
            speech(a);
            return false;
        }
        WindowsImage image = image(a);
        if (image == null) return false;
        Uri here = image.here(a);
        if (here != null && k.root().getUsableSpace() > (onlyNet(k) ? NET_SIZE : SIZE)) {
            begin(a, image, here);
            return false;
        }
        if (prefs(a).getBoolean(onlyNet(k) ? "told of net" : "told of 32", false)) return false;
        show(a);
        return true;
    }

    private static File sapi(File root) {
        return new File(root, "Windows/SysWOW64/Speech/Common/sapi.dll");
    }

    /** Lets Windows speak: programs ended that asked it to, as they expect this part everywhere. */
    private static void speech(MainActivity a) {
        Kernel k = a.session.kernel;
        Context ctx = a.getApplicationContext();
        SharedPreferences p = prefs(ctx);
        if (!k.installed() || sapi(k.root()).isFile() || !WindowsImage.VERSION.equals(p.getString("windows version", null))) return;
        WindowsImage image = WindowsImage.of(p.getString("windows language", "en"));
        Uri here = image.here(a);
        if (here == null || k.root().getUsableSpace() < SPEECH_SIZE) return;
        working = true;
        cancelled = false;
        percent = 0;
        new Thread(() -> {
            File made = new File(ctx.getFilesDir(), "speech.new");
            try (ParcelFileDescriptor f = ctx.getContentResolver().openFileDescriptor(here, "r")) {
                if (f == null || (!made.isDirectory() && !made.mkdirs())) throw new IOException("mkdir " + made);
                unpack(ctx, k, null, f, made, "speech");
                File mark = new File(made, sapi(k.root()).getPath().substring(k.root().getPath().length() + 1)), aside = new File(made, "sapi.dll");
                if (mark.isFile() && !mark.renameTo(aside)) throw new IOException("rename " + mark);  // the file sapi() looks at goes last
                move(new File(made, "Windows"), new File(k.root(), "Windows"));
                if (!aside.renameTo(sapi(k.root()))) throw new IOException("rename " + aside);
                Kernel.deleteTree(made);
                Log.i(Kernel.TAG, "the part that speaks is there");
            } catch (IOException | InterruptedException | RuntimeException e) {
                Log.i(Kernel.TAG, "the part that speaks", e);  // the next start tries again, with what is there
            }
            process = null;
            working = false;
        }, "pocketnt-speech").start();
    }

    /** Asks, or says how far it is. */
    static void show(PanelActivity a) {
        if (working) {
            new AlertDialog.Builder(a).setTitle(title(a.session.kernel)).setMessage(a.getString(R.string.pnt_add32_working, percent))
                    .setPositiveButton(R.string.pnt_next, null)
                    .setNegativeButton(R.string.pnt_add32_stop, (d, w) -> cancel()).show();
            return;
        }
        WindowsImage image = image(a);
        if (image == null) {
            new AlertDialog.Builder(a).setTitle(title(a.session.kernel)).setMessage(R.string.pnt_add32_again).setPositiveButton(R.string.pnt_next, null).show();
            return;
        }
        Uri here = image.here(a);
        boolean net = onlyNet(a.session.kernel);
        String size = gb(net ? NET_SIZE : SIZE), text = here == null
                ? a.getString(net ? R.string.pnt_add_net_download : R.string.pnt_add32_download, gb(net ? NET_DOWNLOAD : DOWNLOAD), size)
                : a.getString(net ? R.string.pnt_add_net_here : R.string.pnt_add32_here, size);
        new AlertDialog.Builder(a).setTitle(title(a.session.kernel)).setMessage(text)
                .setPositiveButton(R.string.pnt_add32_add, (d, w) -> begin(a, image, here))
                .setNegativeButton(R.string.pnt_later, (d, w) -> d.cancel())
                .setOnCancelListener(d -> prefs(a).edit().putBoolean(net ? "told of net" : "told of 32", true).apply()).show();
    }

    static void cancel() {
        cancelled = true;
        Process p = process;
        if (p != null) p.destroy();
    }

    private static void begin(PanelActivity a, WindowsImage image, Uri here) {
        Kernel k = a.session.kernel;
        Context ctx = a.getApplicationContext();
        boolean net = onlyNet(k);
        long free = k.root().getUsableSpace(), size = net ? NET_SIZE : SIZE;
        if (free < size) {
            Toast.makeText(ctx, ctx.getString(R.string.pnt_error_space, gb(size), gb(free)), Toast.LENGTH_LONG).show();
            return;
        }
        if (working) return;
        working = true;
        cancelled = false;
        percent = 0;
        Toast.makeText(ctx, net ? R.string.pnt_add_net_begins : R.string.pnt_add32_begins, Toast.LENGTH_LONG).show();
        new Thread(() -> {
            String said = null;
            try {
                add(ctx, k, image, here);
                said = ctx.getString(net ? R.string.pnt_add_net_done : R.string.pnt_add32_done);
            } catch (InterruptedException e) {
                Log.i(Kernel.TAG, "the 32-bit part: stopped");
            } catch (WindowsImage.Gone e) {
                said = ctx.getString(R.string.pnt_error_gone);
            } catch (WindowsImage.NoConnection e) {
                said = ctx.getString(R.string.pnt_error_connection);
            } catch (WindowsImage.Damaged e) {
                said = ctx.getString(net ? R.string.pnt_add_net_failed : R.string.pnt_add32_failed, ctx.getString(R.string.pnt_program_broken));
            } catch (IOException | RuntimeException e) {
                Log.i(Kernel.TAG, "the 32-bit part", e);
                said = ctx.getString(net ? R.string.pnt_add_net_failed : R.string.pnt_add32_failed, e.getMessage());
            }
            process = null;
            working = false;
            String s = said;
            if (s != null) new Handler(Looper.getMainLooper()).post(() -> Toast.makeText(ctx, s, Toast.LENGTH_LONG).show());
        }, "pocketnt-32").start();
    }

    private static long told;

    /** It goes on by itself; the user is told now and then why it takes so long. */
    private static synchronized void weak(Context ctx) {
        long now = android.os.SystemClock.elapsedRealtime();
        if (told != 0 && now - told < 5 * 60_000) return;
        told = now;
        int say = Flow.online(ctx) ? R.string.pnt_net_silent : R.string.pnt_net_none;
        new Handler(Looper.getMainLooper()).post(() -> Toast.makeText(ctx, say, Toast.LENGTH_LONG).show());
    }

    private static void add(Context ctx, Kernel k, WindowsImage image, Uri here) throws IOException, InterruptedException {
        File made = new File(ctx.getFilesDir(), "x86.new");  // what an earlier try left there is used
        if (!made.isDirectory() && !made.mkdirs()) throw new IOException("mkdir " + made);
        if (here != null) {
            try (ParcelFileDescriptor f = ctx.getContentResolver().openFileDescriptor(here, "r")) {
                if (f == null) throw new IOException(ctx.getString(R.string.pnt_error_open));
                unpack(ctx, k, image, f, made, "x86");
            }
        } else {
            try (RemoteImage r = new RemoteImage(ctx, image, () -> !cancelled, () -> weak(ctx))) {
                try {
                    unpack(ctx, k, image, r.file, made, "x86");
                } catch (IOException e) {
                    if (r.gone) throw new WindowsImage.Gone();
                    if (r.lost) throw new WindowsImage.NoConnection();
                    throw e;
                }
            }
        }
        // The files by which missing() knows go last. One that Windows has already was not unpacked again.
        File[] marks = {last(k), net(k.root())}, asides = {new File(made, "ntdll.dll"), new File(made, "mscoreei.dll")};
        for (int i = 0; i < marks.length; i++) {
            if (marks[i].isFile()) continue;
            File f = new File(made, marks[i].getPath().substring(k.root().getPath().length() + 1));
            if (!f.isFile() && !asides[i].isFile()) throw new IOException(asides[i].getName());
            if (f.isFile() && !f.renameTo(asides[i])) throw new IOException("rename " + f);
        }
        for (String top : new String[] {"Windows", "Program Files (x86)"}) move(new File(made, top), new File(k.root(), top));
        k.updatePrograms();
        for (int i = 0; i < marks.length; i++) if (!marks[i].isFile() && !asides[i].renameTo(marks[i])) throw new IOException("rename " + asides[i]);
        Kernel.deleteTree(made);
    }

    /** `image` is null for a file on the phone, which the user chose: there is no number to compare. */
    private static void unpack(Context ctx, Kernel k, WindowsImage image, ParcelFileDescriptor f, File made, String part) throws IOException, InterruptedException {
        long[] total = {0};
        boolean[] right = {false}, other = {false};
        String edition = null;
        for (String line : Unpacker.run(ctx, f, Programs32::wanted, null, "list", "-")) {
            String[] v = line.split("\t", -1);
            if (v.length >= 7 && v[1].equals(WindowsImage.EDITION) && v[6].equals("Client") && v[4].equals("12")) edition = v[0];
        }
        if (edition == null) throw new WindowsImage.Damaged();
        Consumer<String> each = line -> {
            // The connection is not encrypted. This number stands for all that is unpacked.
            if (line.startsWith("contents ")) other[0] = !(right[0] = image == null || line.substring(9).equals(image.x86));
            else if (line.startsWith("total ")) total[0] = Long.parseLong(line.substring(6));
            else if (line.startsWith("done ") && total[0] > 0) percent = (int) (Long.parseLong(line.substring(5)) * 100 / total[0]);
            Process p = process;
            if (!right[0] && p != null) p.destroy();
        };
        try {
            Unpacker.run(ctx, f, Programs32::wanted, each, "add", "-", edition, made.getAbsolutePath(), part, k.root().getAbsolutePath());
        } catch (IOException e) {  // that of a process that was ended says nothing
            if (other[0]) throw new WindowsImage.Damaged();
            throw e;
        }
        if (!right[0]) throw new WindowsImage.Damaged();
    }

    private static boolean wanted(Process p) {
        process = p;
        return !cancelled;
    }

    /** What is there already stays: it may be a program's, or newer. */
    private static void move(File from, File to) throws IOException {
        if (!from.exists()) return;
        if (!to.exists()) {
            if (!from.renameTo(to)) throw new IOException("rename " + from);
            return;
        }
        File[] all = from.isDirectory() && to.isDirectory() ? from.listFiles() : null;
        if (all != null) for (File f : all) move(f, new File(to, f.getName()));
    }

    private static String gb(long bytes) {
        return String.format(Locale.getDefault(), "%.1f GB", bytes / 1e9);
    }
}
