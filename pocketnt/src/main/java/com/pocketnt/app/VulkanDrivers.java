package com.pocketnt.app;

import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.system.ErrnoException;
import android.system.Os;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Manages optional custom Vulkan drivers (such as Mesa Turnip / AdrenoTools .zip packages or standalone
 * ARM64 .so libraries) stored in app-private executable storage so Android's linker can dlopen() them.
 * The chosen driver is handed to pntgpu and pntvk via POCKETNT_VULKAN_DRIVER when Windows starts.
 */
final class VulkanDrivers {
    static final int PICK = 3;  // request code for ACTION_OPEN_DOCUMENT

    private static final String PREF_KEY = "vulkan driver";
    private static final String PREF_FALLBACK = "vulkan driver fallback";
    private static final String PREF_FAILED_ID = "vulkan driver failed id";
    private static final String PREF_FAILED_REASON = "vulkan driver failed reason";
    private static final String SYSTEM_ID = "system";
    private static final String DIR_NAME = "vulkan_drivers";
    private static final String MANIFEST = "driver.json";
    private static final long MAX_ZIP_BYTES = 128L << 20;
    private static final long MAX_UNCOMPRESSED_BYTES = 256L << 20;
    private static final long MAX_SINGLE_ENTRY_BYTES = 128L << 20;
    private static final long MAX_META_BYTES = 256L << 10;
    private static final int MAX_ZIP_ENTRIES = 64;
    private static final int ELF_CLASS_64 = 2;
    private static final int ELF_DATA_LSB = 1;
    private static final int ET_DYN = 3;
    private static final int EM_AARCH64 = 183;

    private static final String[] KNOWN_LIBS = {
        "libvulkan_freedreno.so",
        "vulkan.adreno.so",
        "libvulkan_turnip.so",
        "libvulkan_custom.so",
    };

    static final class Entry {
        final String id;
        final String name;
        final String details;
        final File library;

        Entry(String id, String name, String details, File library) {
            this.id = id;
            this.name = name;
            this.details = details;
            this.library = library;
        }
    }

    private VulkanDrivers() { }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences("app", Context.MODE_PRIVATE);
    }

    private static File rootDir(Context ctx) {
        return new File(ctx.getFilesDir(), DIR_NAME);
    }

    /** Active driver id ("system", a managed entry id, or "" if the user has never changed it). */
    static String activeId(Context ctx) {
        String id = prefs(ctx).getString(PREF_KEY, "");
        if (id == null || id.isEmpty() || SYSTEM_ID.equals(id)) return id == null ? "" : id;
        if (findById(ctx, id) == null) return SYSTEM_ID;
        return id;
    }

    /**
     * Value for POCKETNT_VULKAN_DRIVER: absolute path to the chosen custom .so, "system" when the user
     * explicitly picked the phone's built-in driver, or null when left untouched.
     */
    static String envValue(Context ctx) {
        String id = prefs(ctx).getString(PREF_KEY, "");
        if (id == null || id.isEmpty()) return null;
        if (SYSTEM_ID.equals(id)) return SYSTEM_ID;
        Entry e = findById(ctx, id);
        return e != null ? e.library.getAbsolutePath() : SYSTEM_ID;
    }

    /** Short name shown under "GPU driver" in the menu and in diagnostic reports. */
    static String activeLabel(Context ctx) {
        Entry e = activeEntry(ctx);
        return e != null ? e.name : ctx.getString(R.string.pnt_driver_system);
    }

    /** Active custom driver entry, or null when using the system driver. */
    static Entry activeEntry(Context ctx) {
        String id = prefs(ctx).getString(PREF_KEY, "");
        if (id == null || id.isEmpty() || SYSTEM_ID.equals(id)) return null;
        return findById(ctx, id);
    }

    /** Last automatic fallback summary ("Name (reason)"), or null if none. */
    static String lastFallback(Context ctx) {
        String s = prefs(ctx).getString(PREF_FALLBACK, "");
        return (s == null || s.isEmpty()) ? null : s;
    }

    private static void clearFallback(Context ctx) {
        prefs(ctx).edit()
                .remove(PREF_FALLBACK)
                .remove(PREF_FAILED_ID)
                .remove(PREF_FAILED_REASON)
                .apply();
    }

    /**
     * Reverts from a broken custom driver to Android's system driver and records the reason for
     * Report.java and the GPU driver dialog. Uses commit() so the revert survives an immediate crash.
     */
    static void fallbackToSystem(Context ctx, Entry failed, String reason) {
        String cleanReason = (reason == null || reason.trim().isEmpty()) ? "startup failed" : reason.trim();
        String summary = failed.name + " (" + cleanReason + ")";
        prefs(ctx).edit()
                .putString(PREF_KEY, SYSTEM_ID)
                .putString(PREF_FALLBACK, summary)
                .putString(PREF_FAILED_ID, failed.id)
                .putString(PREF_FAILED_REASON, cleanReason)
                .commit();
        Log.w(Kernel.TAG, "custom Vulkan driver failed, reverted to system: " + summary);
    }

    /** The phone's own driver from now on, if the chosen one has crashed or hung twice before it drew anything (vk_loader.cpp counts). */
    static void giveUp(Context ctx) {
        Entry active = activeEntry(ctx);
        if (active == null || tries(active).length() < 2) return;
        fallbackToSystem(ctx, active, "it ended twice before it drew anything");
        Gpu.reset(ctx);
    }

    private static File tries(Entry e) {
        return new File(e.library.getParentFile(), "tries");
    }

    private static Entry findById(Context ctx, String id) {
        if (id == null || id.isEmpty() || SYSTEM_ID.equals(id)) return null;
        if (id.contains("/") || id.contains("\\") || id.contains("..") || id.indexOf('\0') >= 0) return null;
        return readEntry(new File(rootDir(ctx), id));
    }

    static List<Entry> list(Context ctx) {
        List<Entry> out = new ArrayList<>();
        File[] dirs = rootDir(ctx).listFiles();
        if (dirs == null) return out;
        for (File dir : dirs) {
            Entry e = readEntry(dir);
            if (e != null) out.add(e);
        }
        out.sort(Comparator.comparing(e -> e.name.toLowerCase(Locale.ROOT)));
        return out;
    }

    private static Entry readEntry(File dir) {
        if (!dir.isDirectory()) return null;
        File manifest = new File(dir, MANIFEST);
        if (!manifest.isFile()) return null;
        try {
            JSONObject obj = new JSONObject(new String(Files.readAllBytes(manifest.toPath()), StandardCharsets.UTF_8));
            String libName = obj.optString("library", "");
            if (libName.isEmpty() || libName.contains("/") || libName.contains("\\")
                    || libName.contains("..") || libName.indexOf('\0') >= 0) return null;
            File lib = new File(dir, libName);
            if (!lib.isFile()) return null;
            String name = obj.optString("name", libName).trim();
            if (name.isEmpty()) name = libName;
            String version = obj.optString("version", "").trim();
            String author = obj.optString("author", "").trim();
            StringBuilder details = new StringBuilder();
            if (!version.isEmpty()) details.append(version);
            if (!author.isEmpty()) {
                if (details.length() > 0) details.append(" · ");
                details.append(author);
            }
            if (details.length() == 0) details.append(libName);
            return new Entry(dir.getName(), name, details.toString(), lib);
        } catch (IOException | JSONException e) {
            Log.i(Kernel.TAG, "driver manifest unreadable in " + dir.getName() + ": " + e);
            return null;
        }
    }

    static void show(MainActivity a) {
        Entry active = activeEntry(a);
        show(a, active != null ? active.id : SYSTEM_ID);
    }

    private static void show(MainActivity a, String initialSelection) {
        if (a.isDestroyed()) return;
        List<Entry> imported = list(a);
        Entry current = activeEntry(a);
        String currentId = current != null ? current.id : SYSTEM_ID;
        String[] selected = {initialSelection != null ? initialSelection : currentId};
        boolean[] mustRestart = {false};

        SharedPreferences sp = prefs(a);
        String lastFallback = lastFallback(a);
        String failedId = sp.getString(PREF_FAILED_ID, "");
        String failedReason = sp.getString(PREF_FAILED_REASON, "");

        float d = a.getResources().getDisplayMetrics().density;
        int pad = Math.round(20 * d);
        int rowPadV = Math.round(10 * d);
        int iconSize = Math.round(20 * d);
        int ink = a.getColor(R.color.ink);
        int faint = a.getColor(R.color.faint);
        int ruleColor = a.getColor(R.color.bar_rule);

        LinearLayout listBox = new LinearLayout(a);
        listBox.setOrientation(LinearLayout.VERTICAL);
        listBox.setPadding(pad, Math.round(8 * d), pad, Math.round(8 * d));

        TextView note = new TextView(a);
        note.setText(R.string.pnt_driver_about);
        note.setTextColor(faint);
        note.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        note.setPadding(0, 0, 0, Math.round(10 * d));
        listBox.addView(note);

        if (lastFallback != null) {
            TextView warn = new TextView(a);
            warn.setText(a.getString(R.string.pnt_driver_fallback_notice, lastFallback));
            warn.setTextColor(0xFFD97706);
            warn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            warn.setPadding(0, 0, 0, Math.round(10 * d));
            listBox.addView(warn);
        }

        List<RadioButton> radios = new ArrayList<>();
        List<String> radioIds = new ArrayList<>();
        Runnable syncRadios = () -> {
            for (int i = 0; i < radios.size(); i++) radios.get(i).setChecked(radioIds.get(i).equals(selected[0]));
        };

        AlertDialog[] holder = new AlertDialog[1];

        // Row builder for system driver and each imported package.
        java.util.function.BiConsumer<String, Entry> addRow = (id, entry) -> {
            LinearLayout row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, rowPadV, 0, rowPadV);

            RadioButton radio = new RadioButton(a);
            radio.setClickable(false);
            radio.setFocusable(false);
            radios.add(radio);
            radioIds.add(id);
            row.addView(radio);

            LinearLayout labels = new LinearLayout(a);
            labels.setOrientation(LinearLayout.VERTICAL);
            labels.setPadding(Math.round(8 * d), 0, Math.round(8 * d), 0);

            TextView title = new TextView(a);
            title.setText(entry == null ? a.getString(R.string.pnt_driver_system) : entry.name);
            title.setTextColor(ink);
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            labels.addView(title);

            TextView sub = new TextView(a);
            String subText = entry == null ? a.getString(R.string.pnt_driver_system_about) : entry.details;
            if (entry != null && entry.id.equals(failedId) && !failedReason.isEmpty()) {
                subText = subText + " · " + failedReason;
            }
            sub.setText(subText);
            sub.setTextColor(faint);
            sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            labels.addView(sub);

            row.addView(labels, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            row.setOnClickListener(v -> {
                selected[0] = id;
                syncRadios.run();
            });

            if (entry != null) {
                ImageView del = new ImageView(a);
                Drawable trash = a.getDrawable(R.drawable.ic_menu_clean);
                if (trash != null) {
                    trash = trash.mutate();
                    trash.setTintList(ColorStateList.valueOf(faint));
                    del.setImageDrawable(trash);
                }
                del.setContentDescription(a.getString(R.string.pnt_driver_remove));
                int hit = Math.round(40 * d);
                int inset = (hit - iconSize) / 2;
                del.setPadding(inset, inset, inset, inset);
                del.setOnClickListener(v -> confirmRemove(a, entry, () -> {
                    boolean wasActive = entry.id.equals(currentId);
                    if (entry.id.equals(failedId)) clearFallback(a);
                    if (wasActive) {
                        prefs(a).edit().putString(PREF_KEY, SYSTEM_ID).apply();
                                        Gpu.reset(a);
                        a.matchDriver();
                        mustRestart[0] = true;
                    }
                    if (holder[0] != null) holder[0].dismiss();
                    String nextSel = entry.id.equals(selected[0]) ? SYSTEM_ID : selected[0];
                    if (wasActive) {
                        new AlertDialog.Builder(a)
                                .setMessage(R.string.pnt_driver_restart_message)
                                .setPositiveButton(R.string.pnt_drive_restart, (d2, w2) -> a.restart())
                                .setNegativeButton(R.string.pnt_later, (d2, w2) -> show(a, nextSel))
                                .show();
                    } else {
                        show(a, nextSel);
                    }
                }));
                row.addView(del, new LinearLayout.LayoutParams(hit, hit));
            }

            listBox.addView(row);

            View divider = new View(a);
            divider.setBackgroundColor(ruleColor);
            listBox.addView(divider, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, Math.round(d))));
        };

        addRow.accept(SYSTEM_ID, null);
        for (Entry e : imported) addRow.accept(e.id, e);
        syncRadios.run();

        ScrollView scroll = new ScrollView(a);
        scroll.addView(listBox);

        AlertDialog dialog = new AlertDialog.Builder(a)
                .setTitle(R.string.pnt_bar_driver)
                .setView(scroll)
                .setNeutralButton(R.string.pnt_driver_import, (d1, w1) -> pick(a))
                .setNegativeButton(R.string.pnt_cancel, null)
                .setPositiveButton(R.string.pnt_driver_apply_restart, (d1, w1) -> {
                    String next = selected[0];
                    boolean changed = mustRestart[0] || !next.equals(currentId);
                    if (!changed) return;
                    clearFallback(a);
                    Entry e = findById(a, next);
                    if (e != null) {
                        tries(e).delete();
                        new File(tries(e).getParentFile(), "works").delete();
                    }
                    prefs(a).edit().putString(PREF_KEY, next).commit();
                    Gpu.reset(a);
                    a.matchDriver();
                    a.restart();
                })
                .create();
        holder[0] = dialog;
        dialog.show();
    }

    private static void confirmRemove(MainActivity a, Entry entry, Runnable onRemoved) {
        new AlertDialog.Builder(a)
                .setTitle(R.string.pnt_driver_remove)
                .setMessage(a.getString(R.string.pnt_driver_remove_confirm, entry.name))
                .setPositiveButton(R.string.pnt_driver_remove, (d, w) -> {
                    Kernel.deleteTree(entry.library.getParentFile());
                    onRemoved.run();
                })
                .setNegativeButton(R.string.pnt_cancel, null)
                .show();
    }

    private static void pick(MainActivity a) {
        // AdrenoTools packages are .zip archives and standalone drivers are .so binaries; many file managers do not
        // assign a consistent MIME type to .so files, so offer all files.
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*");
        try {
            a.startActivityForResult(i, PICK);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(a, R.string.pnt_error_no_chooser, Toast.LENGTH_LONG).show();
        }
    }

    @SuppressWarnings("deprecation")  // matches Cleanup.java progress dialog style
    static void picked(MainActivity a, Uri uri) {
        ProgressDialog wait = ProgressDialog.show(a, null, a.getString(R.string.pnt_driver_importing), true, false);
        new Thread(() -> {
            try {
                Entry entry = importUri(a, uri);
                a.runOnUiThread(() -> {
                    wait.dismiss();
                    if (a.isDestroyed()) return;
                    Toast.makeText(a, a.getString(R.string.pnt_driver_imported, entry.name), Toast.LENGTH_SHORT).show();
                    show(a, entry.id);
                });
            } catch (IOException | RuntimeException e) {  // the latter from whoever gives the file, or for a name that is not UTF-8
                Log.i(Kernel.TAG, "driver import failed: " + e);
                a.runOnUiThread(() -> {
                    wait.dismiss();
                    if (a.isDestroyed()) return;
                    Toast.makeText(a, a.getString(R.string.pnt_driver_import_failed, e.getMessage()), Toast.LENGTH_LONG).show();
                    show(a);
                });
            }
        }, "pocketnt-driver-import").start();
    }

    private static Entry importUri(Context ctx, Uri uri) throws IOException {
        String fileName = WindowsFiles.nameOf(ctx, uri);
        if (fileName == null || fileName.isEmpty()) fileName = "driver";
        File tmp = File.createTempFile("vkdriver-", ".tmp", ctx.getCacheDir());
        try {
            copyUri(ctx, uri, tmp);
            byte[] magic = new byte[4];
            try (InputStream in = new FileInputStream(tmp)) {
                if (in.read(magic) < 4) throw new IOException(ctx.getString(R.string.pnt_driver_bad_file));
            }
            boolean isZip = magic[0] == 'P' && magic[1] == 'K' && magic[2] == 3 && magic[3] == 4;
            boolean isElf = magic[0] == 0x7f && magic[1] == 'E' && magic[2] == 'L' && magic[3] == 'F';
            if (!isZip && !isElf) throw new IOException(ctx.getString(R.string.pnt_driver_bad_file));

            File base = rootDir(ctx);
            if (!base.isDirectory() && !base.mkdirs()) throw new IOException("cannot create " + base);
            File[] left = base.listFiles((d, n) -> n.startsWith(".staging-"));  // of an import that was ended
            if (left != null) for (File f : left) Kernel.deleteTree(f);
            File stage = new File(base, ".staging-" + System.nanoTime());
            if (!stage.mkdirs()) throw new IOException("cannot create " + stage);
            try {
                JSONObject meta = isZip ? extractZip(ctx, tmp, stage, fileName) : importSingleSo(ctx, tmp, stage, fileName);
                String libName = meta.optString("library", "");
                File mainLib = new File(stage, libName);
                if (!mainLib.isFile() || Files.isSymbolicLink(mainLib.toPath()) || !isArm64Elf(mainLib)) {
                    throw new IOException(ctx.getString(R.string.pnt_driver_not_arm64));
                }
                chmodSoFiles(stage);
                Files.write(new File(stage, MANIFEST).toPath(), meta.toString(2).getBytes(StandardCharsets.UTF_8));

                String slug = sanitizeSlug(meta.optString("name", fileName));
                String id = System.currentTimeMillis() + "-" + slug;
                File dest = new File(base, id);
                if (!stage.renameTo(dest)) throw new IOException("rename failed");
                Entry entry = readEntry(dest);
                if (entry == null) throw new IOException(ctx.getString(R.string.pnt_driver_bad_file));
                return entry;
            } catch (IOException | JSONException | RuntimeException e) {
                Kernel.deleteTree(stage);
                if (e instanceof IOException) throw (IOException) e;
                throw new IOException(e.getMessage(), e);
            }
        } finally {
            tmp.delete();
        }
    }

    private static void copyUri(Context ctx, Uri uri, File dst) throws IOException {
        try (InputStream in = ctx.getContentResolver().openInputStream(uri);
             FileOutputStream out = new FileOutputStream(dst)) {
            if (in == null) throw new IOException(ctx.getString(R.string.pnt_error_open));
            byte[] buf = new byte[65536];
            long total = 0;
            for (int n; (n = in.read(buf)) > 0; ) {
                total += n;
                if (total > MAX_ZIP_BYTES) throw new IOException(ctx.getString(R.string.pnt_driver_bad_file));
                out.write(buf, 0, n);
            }
        }
    }

    /**
     * Unpacks only meta.json and ARM64 ELF64 shared libraries (*.so) from a driver archive using ZipFile.
     * ZipFile reads the central directory directly so unrelated entries are never inflated, and every
     * extracted stream is strictly bounded by actual decompressed bytes to stop zip bombs and forged headers.
     */
    private static JSONObject extractZip(Context ctx, File zipFile, File stage, String fileName) throws IOException, JSONException {
        JSONObject adrenoMeta = null;
        boolean sawMeta = false;
        List<String> extractedSo = new ArrayList<>();
        Set<String> seenLower = new HashSet<>();
        if (Files.isSymbolicLink(stage.toPath())) throw new IOException(ctx.getString(R.string.pnt_driver_bad_file));
        String stagePrefix = stage.getCanonicalPath() + File.separator;
        long totalOut = 0;
        int entries = 0;
        try (ZipFile zf = new ZipFile(zipFile)) {
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                ZipEntry ze = en.nextElement();
                if (++entries > MAX_ZIP_ENTRIES) throw new IOException(ctx.getString(R.string.pnt_driver_bad_file));
                if (ze.isDirectory()) continue;

                String raw = ze.getName().replace('\\', '/');
                if (raw.isEmpty() || raw.startsWith("/") || raw.indexOf('\0') >= 0 || raw.indexOf(':') >= 0) {
                    throw new IOException(ctx.getString(R.string.pnt_driver_bad_file));
                }
                for (String seg : raw.split("/")) {
                    if (seg.equals("..")) throw new IOException(ctx.getString(R.string.pnt_driver_bad_file));
                }

                int slash = raw.lastIndexOf('/');
                String base = slash >= 0 ? raw.substring(slash + 1) : raw;
                if (!isSafeLeafName(base)) continue;

                String lower = base.toLowerCase(Locale.ROOT);
                boolean isMeta = lower.equals("meta.json");
                boolean isSo = lower.endsWith(".so");
                // Unrelated files (READMEs, __MACOSX, padding) are never decompressed at all.
                if (!isMeta && !isSo) continue;

                long declared = ze.getSize();
                if (declared > MAX_SINGLE_ENTRY_BYTES) throw new IOException(ctx.getString(R.string.pnt_driver_bad_file));

                File outFile = new File(stage, isMeta ? "meta.json" : base);
                if (!outFile.getCanonicalPath().startsWith(stagePrefix) || Files.isSymbolicLink(outFile.toPath())) {
                    throw new IOException(ctx.getString(R.string.pnt_driver_bad_file));
                }

                if (isMeta) {
                    if (sawMeta) continue;
                    sawMeta = true;
                    long room = Math.min(MAX_META_BYTES, MAX_UNCOMPRESSED_BYTES - totalOut);
                    if (room <= 0) throw new IOException(ctx.getString(R.string.pnt_driver_bad_file));
                    byte[] bytes;
                    try (InputStream in = zf.getInputStream(ze)) {
                        bytes = readLimited(in, room);
                    }
                    totalOut += bytes.length;
                    Files.write(outFile.toPath(), bytes);
                    try {
                        adrenoMeta = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
                    } catch (JSONException ignored) {
                        // Fall back to .so filename detection if meta.json is malformed.
                    }
                } else {
                    if (!seenLower.add(lower) || outFile.exists()) continue;
                    long room = Math.min(MAX_SINGLE_ENTRY_BYTES, MAX_UNCOMPRESSED_BYTES - totalOut);
                    if (room <= 0) throw new IOException(ctx.getString(R.string.pnt_driver_bad_file));
                    long written;
                    try (InputStream in = zf.getInputStream(ze)) {
                        written = writeLimited(in, outFile, room);
                    }
                    totalOut += written;
                    // Reject ZIP symlink stubs, non-ELF payloads, and non-ARM64 binaries.
                    if (Files.isSymbolicLink(outFile.toPath()) || !isArm64Elf(outFile)) {
                        outFile.delete();
                        continue;
                    }
                    extractedSo.add(base);
                }
            }
        }
        if (extractedSo.isEmpty()) throw new IOException(ctx.getString(R.string.pnt_driver_bad_file));

        String mainSo = pickMainLibrary(adrenoMeta, extractedSo);
        if (mainSo == null) throw new IOException(ctx.getString(R.string.pnt_driver_bad_file));

        String fallbackName = stripExtension(fileName);
        String name = adrenoMeta != null ? adrenoMeta.optString("name", "").trim() : "";
        if (name.isEmpty()) name = fallbackName;
        String version = adrenoMeta != null ? adrenoMeta.optString("driverVersion", "").trim() : "";
        String author = adrenoMeta != null ? adrenoMeta.optString("author", "").trim() : "";
        String description = adrenoMeta != null ? adrenoMeta.optString("description", "").trim() : "";

        JSONObject meta = new JSONObject();
        meta.put("name", line(name));
        meta.put("version", line(version));
        meta.put("author", line(author));
        meta.put("description", line(description));
        meta.put("library", mainSo);
        return meta;
    }

    private static boolean isSafeLeafName(String name) {
        if (name.isEmpty() || name.length() > 128 || name.equals(".") || name.equals("..")) return false;
        if (name.contains("/") || name.contains("\\") || name.contains("..")) return false;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c < 0x20 || c == 0x7f) return false;
        }
        return true;
    }

    private static JSONObject importSingleSo(Context ctx, File tmp, File stage, String fileName) throws IOException, JSONException {
        if (!isArm64Elf(tmp)) throw new IOException(ctx.getString(R.string.pnt_driver_not_arm64));
        String safe = fileName.replace('/', '_').replace('\\', '_').replace('\0', '_');
        if (!isSafeLeafName(safe)) safe = "driver.so";
        if (!safe.toLowerCase(Locale.ROOT).endsWith(".so")) safe += ".so";
        File dst = new File(stage, safe);
        if (!dst.getCanonicalPath().startsWith(stage.getCanonicalPath() + File.separator)) {
            throw new IOException(ctx.getString(R.string.pnt_driver_bad_file));
        }
        Files.copy(tmp.toPath(), dst.toPath());
        JSONObject meta = new JSONObject();
        meta.put("name", line(stripExtension(fileName)));
        meta.put("version", "");
        meta.put("author", "");
        meta.put("description", "");
        meta.put("library", safe);
        return meta;
    }

    private static String pickMainLibrary(JSONObject adrenoMeta, List<String> soFiles) {
        if (adrenoMeta != null) {
            String lib = adrenoMeta.optString("libraryName", "").trim();
            if (isSafeLeafName(lib)) {
                for (String f : soFiles) if (f.equals(lib)) return f;
            }
        }
        for (String known : KNOWN_LIBS) {
            for (String f : soFiles) if (f.equals(known)) return f;
        }
        List<String> preferred = new ArrayList<>();
        List<String> fallback = new ArrayList<>();
        for (String f : soFiles) {
            String lo = f.toLowerCase(Locale.ROOT);
            if (lo.contains("vulkan") || lo.contains("turnip") || lo.contains("freedreno") || lo.contains("adreno")) {
                preferred.add(f);
            } else if (!isCompanionLib(lo)) {
                fallback.add(f);
            }
        }
        Collections.sort(preferred);
        Collections.sort(fallback);
        if (!preferred.isEmpty()) return preferred.get(0);
        if (!fallback.isEmpty()) return fallback.get(0);
        return null;
    }

    private static boolean isCompanionLib(String lo) {
        return lo.startsWith("libc++") || lo.startsWith("libdrm") || lo.startsWith("libzstd")
                || lo.startsWith("libexpat") || lo.startsWith("libllvm") || lo.startsWith("libgsl");
    }

    /** Verifies 64-bit little-endian ARM64 ELF shared object (ET_DYN, EM_AARCH64). */
    private static boolean isArm64Elf(File f) throws IOException {
        byte[] hdr = new byte[20];
        try (InputStream in = new FileInputStream(f)) {
            if (in.read(hdr) < 20) return false;
        }
        if (hdr[0] != 0x7f || hdr[1] != 'E' || hdr[2] != 'L' || hdr[3] != 'F') return false;
        if ((hdr[4] & 0xFF) != ELF_CLASS_64) return false;
        if ((hdr[5] & 0xFF) != ELF_DATA_LSB) return false;
        int type = (hdr[16] & 0xFF) | ((hdr[17] & 0xFF) << 8);
        if (type != ET_DYN) return false;
        int machine = (hdr[18] & 0xFF) | ((hdr[19] & 0xFF) << 8);
        return machine == EM_AARCH64;
    }

    private static void chmodSoFiles(File dir) {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (!f.isFile() || !f.getName().toLowerCase(Locale.ROOT).endsWith(".so")) continue;
            try {
                Os.chmod(f.getAbsolutePath(), 0444);
            } catch (ErrnoException e) {
                Log.i(Kernel.TAG, "chmod failed for " + f + ": " + e);
            }
        }
    }

    private static byte[] readLimited(InputStream in, long limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        long total = 0;
        for (int n; (n = in.read(buf)) > 0; ) {
            total += n;
            if (total > limit) throw new IOException("entry too large");
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static long writeLimited(InputStream in, File dst, long limit) throws IOException {
        long total = 0;
        try (FileOutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[65536];
            for (int n; (n = in.read(buf)) > 0; ) {
                total += n;
                if (total > limit) throw new IOException("archive too large");
                out.write(buf, 0, n);
            }
        }
        return total;
    }

    /** Of what a package says about itself: one short line. */
    private static String line(String s) {
        String t = s.replaceAll("\\s+", " ").trim();
        return t.length() > 80 ? t.substring(0, 80) : t;
    }

    private static String stripExtension(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".zip")) return name.substring(0, name.length() - 4);
        if (lower.endsWith(".so")) return name.substring(0, name.length() - 3);
        return name;
    }

    private static String sanitizeSlug(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length() && b.length() < 32; i++) {
            char c = Character.toLowerCase(s.charAt(i));
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) b.append(c);
            else if (b.length() > 0 && b.charAt(b.length() - 1) != '-') b.append('-');
        }
        String raw = b.toString();
        int end = raw.length();
        while (end > 0 && raw.charAt(end - 1) == '-') end--;
        return end > 0 ? raw.substring(0, end) : "driver";
    }
}
