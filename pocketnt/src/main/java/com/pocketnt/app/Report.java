package com.pocketnt.app;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.text.InputFilter;
import android.text.InputType;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.inputmethod.EditorInfo;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.io.RandomAccessFile;
import java.io.StringWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * What somebody else needs to know to find a mistake on this phone: the phone, its GPU, how Windows started and ended, and
 * the log. What is shown is short enough for a form; the file with it has the whole logs, of the sessions before too. The
 * user sees it before it goes anywhere, and is the one who sends it. Names of the user's files and web addresses are taken
 * out.
 */
final class Report {
    private static final String NEW_ISSUE = "https://github.com/everettjf/PocketNT/issues/new";
    private static final int HEAD = 6000, KEY = 12000, TAIL = 14000;  // of the log; GitHub takes 65536 characters
    private static final int MOST = 3 << 20;  // of a log in the file, from its beginning and from its end; GitHub takes 25 MB
    private static final String FOLDER = WindowsImage.FOLDER;
    private static final int MAX_KEY_ENTRIES = 256;

    private Report() { }

    static void show(Activity a) {
        Gpu.ask(a, () -> {
            if (!a.isDestroyed()) show(a, text(a));
        });
    }

    private static void show(Activity a, String report) {
        TextView t = new TextView(a);
        t.setText(report);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        t.setTypeface(Typeface.MONOSPACE);
        t.setTextColor(a.getColor(R.color.log_ink));
        t.setTextIsSelectable(true);
        int pad = Math.round(16 * a.getResources().getDisplayMetrics().density);
        t.setPadding(pad, pad / 2, pad, pad / 2);
        ScrollView s = new ScrollView(a);
        s.setBackgroundColor(a.getColor(R.color.back));
        s.addView(t);
        new AlertDialog.Builder(a).setTitle(R.string.pnt_report_title).setView(s)
                .setPositiveButton(R.string.pnt_report_github, (d, w) -> save(a, report, (file, name) -> {
                    a.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("PocketNT", "```\n" + report + "\n```"));
                    title(a, file == null ? a.getString(R.string.pnt_report_copied) : a.getString(R.string.pnt_report_attach, FOLDER + "/" + name));
                }))
                .setNeutralButton(R.string.pnt_report_share, (d, w) -> save(a, report, (file, name) -> {
                    Intent i = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, "PocketNT");
                    if (file == null) i.putExtra(Intent.EXTRA_TEXT, report);
                    else i.putExtra(Intent.EXTRA_STREAM, file).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            .setClipData(ClipData.newRawUri(name, file));
                    a.startActivity(Intent.createChooser(i, null));
                }))
                .setNegativeButton(R.string.pnt_close, null).show();
    }

    /** Asks for the title of the report, since most came without one, and opens the form that fits. */
    private static void title(Activity a, String message) {
        int pad = Math.round(24 * a.getResources().getDisplayMetrics().density);
        EditText what = new EditText(a);
        what.setHint(R.string.pnt_report_example);
        what.setContentDescription(a.getString(R.string.pnt_report_what));
        what.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        what.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        what.setFilters(new InputFilter[]{new InputFilter.LengthFilter(100)});
        CheckBox program = new CheckBox(a);
        program.setText(R.string.pnt_report_program);
        TextView about = new TextView(a);
        about.setText(message);
        about.setPadding(0, pad / 2, 0, 0);
        LinearLayout all = new LinearLayout(a);
        all.setOrientation(LinearLayout.VERTICAL);
        all.setPadding(pad, pad / 4, pad, 0);
        all.addView(what);
        all.addView(program);
        all.addView(about);
        ScrollView s = new ScrollView(a);
        s.addView(all);
        AlertDialog d = new AlertDialog.Builder(a).setTitle(R.string.pnt_report_what).setView(s)
                .setPositiveButton(R.string.pnt_report_open, (e, x) -> Help.browse(a, form(a, what.getText().toString().trim(), program.isChecked())))
                .setNegativeButton(R.string.pnt_close, null).create();
        d.setCanceledOnTouchOutside(false);
        d.show();
    }

    // ---- The file ----

    private interface Saved {
        void at(Uri file, String name);
    }

    /** Writes the report with the whole logs into a file in the phone's Download folder; null if that does not work. */
    private static void save(Activity a, String report, Saved then) {
        Context ctx = a.getApplicationContext();
        Kernel kernel = Session.get(a).kernel;
        String name = "PocketNT-" + Updates.version(ctx) + "-" + Build.MODEL.replaceAll("[^A-Za-z0-9-]+", "-") + "-"
                + new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new java.util.Date()) + ".txt";
        new Thread(() -> {
            Uri file = null;
            try {
                file = write(ctx, name, report, kernel);
            } catch (IOException | RuntimeException e) {
                android.util.Log.i(Kernel.TAG, "the report is not saved: " + e);
            }
            Uri f = file;
            a.runOnUiThread(() -> {
                if (!a.isDestroyed()) then.at(f, name);
            });
        }, "report").start();
    }

    private static Uri write(Context ctx, String name, String report, Kernel kernel) throws IOException {
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        v.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain");
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, FOLDER);
        Uri file = ctx.getContentResolver().insert(MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), v);
        if (file == null) throw new IOException(FOLDER);
        try (OutputStream to = ctx.getContentResolver().openOutputStream(file)) {
            if (to == null) throw new IOException(FOLDER);
            Writer out = new BufferedWriter(new OutputStreamWriter(to, StandardCharsets.UTF_8));
            out.write(report);
            if (kernel.crashes().isFile()) {
                out.write("\n\n======== Programs that ended by a mistake ========\n");
                copy(new FileInputStream(kernel.crashes()), kernel.crashes().length(), out);
            }
            for (int i = 0; i < Kernel.LOGS; i++) {
                if (!kernel.log(i).isFile()) continue;
                out.write("\n\n======== Windows, " + (i == 0 ? "the last start" : "started " + i + " before that") + " ========\n");
                copy(new FileInputStream(kernel.log(i)), kernel.log(i).length(), out);
            }
            // What Android and its drivers said to this app, and what the app said.
            out.write("\n\n======== Android ========\n");
            Process logcat = new ProcessBuilder("logcat", "-d", "-t", "3000", "-v", "time").redirectErrorStream(true).start();
            copy(logcat.getInputStream(), 0, out);
            out.flush();
        } catch (IOException | RuntimeException e) {
            ctx.getContentResolver().delete(file, null, null);
            throw e;
        }
        return file;
    }

    /** Line by line, without what is the user's own. Of one that is too long the middle is left out. */
    private static void copy(InputStream from, long size, Writer out) throws IOException {
        try (BufferedReader in = new BufferedReader(new InputStreamReader(from, StandardCharsets.UTF_8))) {
            long at = 0, skipped = 0;
            for (String line; (line = in.readLine()) != null; ) {
                at += line.length() + 1;
                if (at > MOST && at < size - MOST) {
                    skipped++;
                    continue;
                }
                if (skipped > 0) out.write("... " + skipped + " lines left out\n");
                skipped = 0;
                out.write(clean(line));
                out.write('\n');
            }
        }
    }

    /** The project's form for a program or for the phone, with the title and the lines about the phone filled in. */
    private static String form(Context ctx, String title, boolean program) {
        SharedPreferences prefs = ctx.getSharedPreferences("app", Context.MODE_PRIVATE);
        String phone = phone() + ", Android " + Build.VERSION.RELEASE, language = prefs.getString("windows language", "");
        String version = Updates.version(ctx) + (language.isEmpty() ? "" : ", Windows " + prefs.getString("windows version", "of an unknown version") + " " + language);
        Uri.Builder b = Uri.parse(NEW_ISSUE).buildUpon().appendQueryParameter("template", program ? "program.yml" : "device.yml");
        if (!title.isEmpty()) b.appendQueryParameter("title", title);
        if (program) b.appendQueryParameter("version", version + ", " + phone);
        else b.appendQueryParameter("phone", phone).appendQueryParameter("chip", chip() + ", " + Gpu.name()).appendQueryParameter("version", version);
        return b.build().toString();
    }

    private static String phone() {
        return Build.MODEL.toLowerCase(Locale.ROOT).startsWith(Build.MANUFACTURER.toLowerCase(Locale.ROOT))
                ? Build.MODEL : Build.MANUFACTURER + " " + Build.MODEL;
    }

    private static String chip() {
        return Older.chip();
    }

    private static String text(Activity a) {
        Session session = Session.get(a);
        Kernel kernel = session.kernel;
        ActivityManager am = a.getSystemService(ActivityManager.class);
        ActivityManager.MemoryInfo memory = new ActivityManager.MemoryInfo();
        am.getMemoryInfo(memory);
        SharedPreferences prefs = a.getSharedPreferences("app", Context.MODE_PRIVATE);  // no version: PocketNT 0.1.2 or older installed it
        DisplayMetrics m = a.getResources().getDisplayMetrics();
        StringBuilder b = new StringBuilder();
        line(b, "PocketNT", Updates.version(a) + ", in " + a.getResources().getConfiguration().getLocales().get(0).toLanguageTag());
        line(b, "Phone", phone() + ", " + chip());
        VulkanDrivers.Entry vkDriver = VulkanDrivers.activeEntry(a);
        if (vkDriver != null) line(b, "Vulkan driver", vkDriver.name + " (" + vkDriver.library.getName() + ")");
        String vkFallback = VulkanDrivers.lastFallback(a);
        if (vkFallback != null) line(b, "Driver fallback", vkFallback);
        line(b, "Android", Build.VERSION.RELEASE + " (" + Build.VERSION.SDK_INT + "), patch " + Build.VERSION.SECURITY_PATCH + ", " + Build.DISPLAY);
        line(b, "Linux", System.getProperty("os.version") + ", pages of " + Kernel.pageSize());
        line(b, "Memory", gb(memory.availMem) + " free of " + gb(memory.totalMem) + (memory.lowMemory ? ", low" : ""));
        line(b, "Storage", gb(a.getFilesDir().getUsableSpace()) + " free");
        line(b, "Screen", m.widthPixels + " x " + m.heightPixels + ", " + m.densityDpi + " dpi");
        line(b, "Windows", !kernel.installed() ? "not installed" : prefs.getString("windows version", "version not noted") + ", "
                + prefs.getString("windows language", "?")
                + (kernel.hasDriveD() ? ", with drive D:" : ""));
        String setup = prefs.getString("setup story", "");
        if (!setup.isEmpty() && !setup.equals("done")) line(b, "Setup", setup);
        line(b, "Session", kernel.story());
        b.append("\nGraphics\n").append(Gpu.text()).append('\n');
        String ends = ends(a);
        if (!ends.isEmpty()) b.append("\nThe app ended before\n").append(ends);
        String crashes = end(kernel.crashes(), 12000);
        if (!crashes.isEmpty()) b.append("\nPrograms that ended by a mistake, the newest last\n").append(crashes);
        String before = end(kernel.log(1), 3000);
        if (!before.isEmpty()) b.append("\nThe end of the log before this one\n").append(memory(kernel.log(1))).append(before);
        String log = log(kernel.log());
        if (!log.isEmpty()) b.append("\nLog\n").append(log);
        return clean(b.toString().trim());
    }

    private static void line(StringBuilder b, String name, String what) {
        b.append(String.format("%-9s", name)).append(what).append('\n');
    }

    private static String gb(long bytes) {
        return String.format(Locale.ROOT, "%.1f GB", bytes / 1e9);
    }

    /** How the app's own processes ended, but for those the user closed. */
    private static String ends(Context ctx) {
        StringBuilder b = new StringBuilder();
        Older.ends(ctx, b);
        try {
            b.append(new String(Files.readAllBytes(crashFile(ctx).toPath()), StandardCharsets.UTF_8));
        } catch (IOException ignored) {
            // it never crashed
        }
        return b.toString();
    }

    /** The last lines of a file, as many as fit in. */
    static String end(File f, int most) {
        try (RandomAccessFile in = new RandomAccessFile(f, "r")) {
            long size = in.length();
            if (size == 0) return "";
            byte[] b = readBytes(in, Math.max(0, size - most), (int) Math.min(size, most));
            int from = size > most ? firstNewline(b) + 1 : 0;
            String s = new String(b, from, b.length - from, StandardCharsets.UTF_8);
            return s.endsWith("\n") ? s : s + "\n";
        } catch (IOException e) {
            return "";  // there is none
        }
    }

    /** How memory went down in that session: the last few lines about it. */
    private static String memory(File f) {
        java.util.ArrayDeque<String> last = new java.util.ArrayDeque<>();
        try (BufferedReader in = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            for (String line; (line = in.readLine()) != null; ) {
                if (!line.contains("[memory]")) continue;
                last.add(line + "\n");
                if (last.size() > 8) last.remove();
            }
        } catch (IOException e) {
            return "";
        }
        return String.join("", last);
    }

    private static String log(File f) {
        try (RandomAccessFile in = new RandomAccessFile(f, "r")) {
            long size = in.length();
            if (size <= HEAD + TAIL) return new String(readBytes(in, 0, (int) size), StandardCharsets.UTF_8);

            // Slice on raw '\n' byte boundaries so multi-byte UTF-8 characters are never split.
            byte[] headRaw = readBytes(in, 0, HEAD);
            int headEnd = lastNewline(headRaw);
            if (headEnd <= 0) headEnd = headRaw.length;

            int tailMax = (int) Math.min(TAIL, size - headEnd);
            long tailRawStart = size - tailMax;
            byte[] tailRaw = readBytes(in, tailRawStart, tailMax);
            int tailSkip = firstNewline(tailRaw);
            long tailStart = tailSkip >= 0 && tailSkip + 1 < tailRaw.length ? tailRawStart + tailSkip + 1 : tailRawStart;
            int tailOffset = (int) (tailStart - tailRawStart);

            String head = new String(headRaw, 0, headEnd, StandardCharsets.UTF_8);
            String tail = new String(tailRaw, tailOffset, tailRaw.length - tailOffset, StandardCharsets.UTF_8);
            long skipped = Math.max(0, tailStart - headEnd);
            String key = extractKeyLines(in, headEnd, tailStart, KEY);

            StringBuilder out = new StringBuilder(head.length() + key.length() + tail.length() + 128);
            out.append(head);
            if (!head.endsWith("\n")) out.append('\n');
            out.append("... ").append(skipped).append(" bytes omitted");
            if (!key.isEmpty()) out.append(" (key lines below) ...\n").append(key).append("\n... tail ...\n");
            else out.append(" ...\n");
            out.append(tail);
            return out.toString();
        } catch (IOException e) {
            return "";
        }
    }

    private static byte[] readBytes(RandomAccessFile in, long at, int n) throws IOException {
        byte[] b = new byte[n];
        in.seek(at);
        in.readFully(b);
        return b;
    }

    private static int lastNewline(byte[] b) {
        for (int i = b.length - 1; i >= 0; i--) if (b[i] == '\n') return i + 1;
        return -1;
    }

    private static int firstNewline(byte[] b) {
        for (int i = 0; i < b.length; i++) if (b[i] == '\n') return i;
        return -1;
    }

    /** A line of the log without its process and its time. */
    static String plain(String line) {
        return stripPidPrefix(line).replaceFirst("^ *\\d{1,4}\\.\\d{3} ", "");
    }

    private static String stripPidPrefix(String line) {
        if (line.length() < 4 || line.charAt(0) != '<') return line;
        int i = 1;
        while (i < line.length() && line.charAt(i) >= '0' && line.charAt(i) <= '9') i++;
        if (i == 1 || i >= line.length() || line.charAt(i) != '>') return line;
        i++;
        while (i < line.length() && line.charAt(i) == ' ') i++;
        return line.substring(i);
    }

    private static String normalizeKey(String line) {
        String s = plain(line);
        // Group unimplemented syscall lines by name+id so varying pointer/handle args do not eat the cap.
        int impl = s.indexOf(" is not implemented (");
        if (impl > 0) return s.substring(0, impl + " is not implemented".length());
        return s;
    }

    /** Whether a line in the skipped middle should be kept in a report. */
    static boolean isKeyLine(String line) {
        if (line.isEmpty()) return false;
        if (line.contains("[exception]") || line.contains("[memory]") || line.contains("[crash]") || line.contains("[fastfail]")
                || line.contains("[hard error]") || line.contains("[display]")
                || line.contains("terminating with") || line.contains("[gpu]")
                || line.contains("[log] detail limit reached")
                || line.contains("is not implemented") || line.contains("not supported")
                || line.contains("Permission denied") || line.contains("access denied")
                || line.contains("[process] started ")) {
            return true;
        }
        int exit = line.indexOf("exit status ");
        if (exit >= 0 && !line.endsWith("0x0") && !line.endsWith(" 0")) return true;
        int exited = line.indexOf("exited with ");
        return exited >= 0 && !line.endsWith("0x0") && !line.endsWith(" 0");
    }

    /** Streams the omitted range and keeps deduplicated key lines with repeat counts. */
    static String extractKeyLines(RandomAccessFile in, long from, long to, int maxBytes) throws IOException {
        if (to <= from || maxBytes <= 0) return "";
        Map<String, Integer> counts = new LinkedHashMap<>();
        boolean capped = false;
        byte[] chunk = new byte[16384];
        byte[] lineBuf = new byte[512];
        int lineLen = 0;
        in.seek(from);
        long left = to - from;
        while (left > 0) {
            int n = in.read(chunk, 0, (int) Math.min(chunk.length, left));
            if (n <= 0) break;
            left -= n;
            for (int i = 0; i < n; i++) {
                byte b = chunk[i];
                if (b == '\n') {
                    if (lineLen > 0) {
                        String line = new String(lineBuf, 0, lineLen, StandardCharsets.UTF_8);
                        lineLen = 0;
                        if (isKeyLine(line)) {
                            String norm = normalizeKey(line);
                            Integer prev = counts.get(norm);
                            if (prev != null) counts.put(norm, prev + 1);
                            else if (counts.size() < MAX_KEY_ENTRIES) counts.put(norm, 1);
                            else capped = true;
                        }
                    }
                } else if (b != '\r' && lineLen < lineBuf.length) {
                    lineBuf[lineLen++] = b;
                }
            }
        }
        if (lineLen > 0) {
            String line = new String(lineBuf, 0, lineLen, StandardCharsets.UTF_8);
            if (isKeyLine(line)) {
                String norm = normalizeKey(line);
                Integer prev = counts.get(norm);
                if (prev != null) counts.put(norm, prev + 1);
                else if (counts.size() < MAX_KEY_ENTRIES) counts.put(norm, 1);
                else capped = true;
            }
        }
        if (counts.isEmpty()) return "";
        StringBuilder out = new StringBuilder();
        int used = 0;
        for (Map.Entry<String, Integer> e : counts.entrySet()) {
            String row = e.getValue() > 1 ? e.getKey() + " (x" + e.getValue() + ")\n" : e.getKey() + "\n";
            int len = row.getBytes(StandardCharsets.UTF_8).length;
            if (used + len > maxBytes) {
                capped = true;
                break;
            }
            out.append(row);
            used += len;
        }
        if (capped) out.append("... (more key lines omitted)\n");
        return out.toString().trim();
    }

    private static final String REST = "[^\"'<>|\\r\\n]*";
    private static final Pattern WEB = Pattern.compile("(?i)(https?|ftp)://[^\\s\"'<>]*"),
            MAIL = Pattern.compile("[\\w.+-]+@[\\w-]+\\.[\\w.-]+"),
            OWN = Pattern.compile("(?i)(Users[\\\\/]+user[\\\\/]+(?:Desktop|Documents|Downloads|Pictures|Music|Videos))[\\\\/]" + REST),
            DRIVE = Pattern.compile("(?i)\\bD:[\\\\/]" + REST),
            STORAGE = Pattern.compile("(/storage/emulated/\\d+|/sdcard)/" + REST);

    /** Without the names of the user's files, web addresses and mail addresses. A log has a hundred thousand lines, and most have none. */
    static String clean(String s) {
        if (s.contains("://")) s = WEB.matcher(s).replaceAll("$1://...");
        if (s.indexOf('@') >= 0) s = MAIL.matcher(s).replaceAll("...@...");
        if (s.indexOf(':') >= 0 || s.indexOf('\\') >= 0 || s.indexOf('/') >= 0) {
            if (has(s, "user")) s = OWN.matcher(s).replaceAll("$1/...");
            if (has(s, "d:")) s = DRIVE.matcher(s).replaceAll("D:/...");
            if (s.contains("/storage/") || s.contains("/sdcard")) s = STORAGE.matcher(s).replaceAll("$1/...");
        }
        return s;
    }

    /** Whether it is in there, in capitals or not. */
    private static boolean has(String s, String what) {
        for (int i = 0, n = s.length() - what.length(); i <= n; i++) if (s.regionMatches(true, i, what, 0, what.length())) return true;
        return false;
    }

    // ---- The app's own mistakes ----

    private static File crashFile(Context ctx) {
        return new File(ctx.getFilesDir(), "crash.txt");
    }

    /** Keeps what the app stumbled over for the next report. */
    static void keepCrashes(Context ctx) {
        File to = crashFile(ctx);
        Thread.UncaughtExceptionHandler before = Thread.getDefaultUncaughtExceptionHandler();
        String version = Updates.version(ctx);
        Thread.setDefaultUncaughtExceptionHandler((thread, e) -> {
            StringWriter w = new StringWriter();
            e.printStackTrace(new PrintWriter(w));
            String s = version + ", " + thread.getName() + ": " + w;
            try {
                Files.write(to.toPath(), s.substring(0, Math.min(s.length(), 6000)).getBytes(StandardCharsets.UTF_8));
            } catch (IOException ignored) {
                // then not
            }
            if (before != null) before.uncaughtException(thread, e);
        });
    }
}
