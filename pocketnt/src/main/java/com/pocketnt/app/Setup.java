package com.pocketnt.app;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.ConnectivityManager;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.os.StatFs;
import android.provider.DocumentsContract;
import android.provider.Settings;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * The first screens: the language, the license, the file with Windows, from Microsoft's server or from the user, and
 * then the work. libpntsetup.so (setup/ in the repository) reads the file and unpacks what PocketNT uses.
 */
final class Setup {
    static final int PICK = 2;  // the request code of the file chooser
    private static final String TERMS = "https://www.microsoft.com/useterms";
    private static final long ROOT = 7_700_000_000L;  // the files of Windows, with some room to start

    private enum Page { LANGUAGE, AGREE, GET, WORK, READY }

    private final MainActivity activity;
    private final Kernel kernel;
    private final Runnable done, back;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final SharedPreferences prefs;

    private Page page;
    private WindowsImage image;
    private ScrollView scroll;
    private String problem;            // why the work stopped, for the page with the file
    private boolean problemIsSpace;
    private Uri kept;                  // the app's own copy of the file Windows was made from

    private volatile Process process;
    private volatile boolean cancelled, working;
    private volatile boolean discard;  // the user does not want the rest of the download

    /** `back` leads to the Windows there is already, null if there is none. */
    Setup(MainActivity activity, Kernel kernel, Runnable done, Runnable back) {
        this.activity = activity;
        this.kernel = kernel;
        this.done = done;
        this.back = back;
        prefs = activity.getSharedPreferences("app", Context.MODE_PRIVATE);
        String language = prefs.getString("windows language", null);
        image = language != null ? WindowsImage.of(language)
                : WindowsImage.of(activity.getResources().getConfiguration().getLocales().get(0));
    }

    boolean working() {
        return working;
    }

    View view() {
        scroll = new ScrollView(activity);
        scroll.setFillViewport(true);
        scroll.setFitsSystemWindows(true);
        // After an interrupted download the user has been through the first pages.
        boolean goOn = back == null && prefs.getBoolean("terms accepted", false) && image.part(activity) > 0;
        int ended = prefs.getInt("setup step", -1);
        if (ended >= 0 && prefs.getBoolean("terms accepted", false)) {
            // A step without an end: the app was gone before it.
            story(-1, "ended by Android " + prefs.getString("setup story", ""));
            fail(string(R.string.pnt_setup_killed, string(STEPS[Math.min(ended, 2)])), false);
        } else {
            show(goOn ? Page.GET : Page.LANGUAGE);
        }
        return scroll;
    }

    /** The Back button. False if there is no page before this one. */
    boolean goBack() {
        if (working || page == Page.LANGUAGE && back == null || page == Page.READY) return false;
        if (page == Page.LANGUAGE) back.run();
        else show(page == Page.AGREE ? Page.LANGUAGE : Page.AGREE);
        return true;
    }

    /** The app has another language or theme now. The page at work goes on as it is. */
    void onLook() {
        if (page != Page.WORK) show(page);
    }

    private int color(int id) {
        return activity.getColor(id);
    }

    // ---- The pages ----

    private LinearLayout col;

    private void show(Page p) {
        if (p != Page.GET) problem = null;
        page = p;
        scroll.setBackgroundColor(color(R.color.back));
        col = new LinearLayout(activity);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_VERTICAL);
        int side = Math.max(dp(32), (activity.getResources().getDisplayMetrics().widthPixels - dp(640)) / 2);
        col.setPadding(side, dp(20), side, dp(20));
        switch (p) {
            case LANGUAGE: language(); break;
            case AGREE: agree(); break;
            case GET: get(); break;
            case WORK: work(); break;
            case READY: ready(); break;
        }
        scroll.removeAllViews();
        scroll.addView(col);
    }

    private void language() {
        if (Language.canChoose()) {
            Button b = button(R.string.pnt_language_name, v -> Language.choose(activity));
            b.setText(string(R.string.pnt_language_sign, b.getText()));
            b.setContentDescription(string(R.string.pnt_language_app) + ": " + string(R.string.pnt_language_name));
            LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(-2, -2);
            at.gravity = Gravity.END;
            col.addView(b, at);
        }
        title(back == null ? R.string.pnt_language_title : R.string.pnt_again_title);
        about(string(back == null ? R.string.pnt_language_about : R.string.pnt_again_about));
        String unfit = Kernel.unfit(activity);
        if (unfit != null) card().addView(text(unfit, 15, R.color.warning));  // better to know before the download
        Button choice = button(R.string.pnt_get_change, v -> chooseWindows());
        choice.setText(image.name + "  \u25BE");
        choice.setContentDescription(string(R.string.pnt_get_change) + ": " + image.name);
        LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(-2, -2);
        at.setMarginStart(-around(choice));
        col.addView(choice, at);
        TextView note = text(string(R.string.pnt_language_note), 13, R.color.faint);
        note.setPadding(0, dp(4), 0, dp(16));
        col.addView(note);
        Button next = mainButton(R.string.pnt_next, v -> {
            prefs.edit().putString("windows language", image.language).apply();
            show(Page.AGREE);
        });
        if (back == null) row(col, next, button(R.string.pnt_help, v -> Help.show(activity)));
        else row(col, next, button(R.string.pnt_again_back, v -> back.run()));
    }

    /** All languages there are images in: a list that scrolls. */
    private void chooseWindows() {
        String[] names = new String[WindowsImage.ALL.length];
        for (int i = 0; i < names.length; i++) names[i] = WindowsImage.ALL[i].name;
        new AlertDialog.Builder(activity).setTitle(R.string.pnt_get_change)
                .setSingleChoiceItems(names, Arrays.asList(WindowsImage.ALL).indexOf(image), (d, i) -> {
                    d.dismiss();
                    image = WindowsImage.ALL[i];
                    show(Page.LANGUAGE);
                })
                .setNegativeButton(R.string.pnt_cancel, null).show();
    }

    private void agree() {
        title(R.string.pnt_agree_title);
        LinearLayout card = card();
        card.addView(text(string(R.string.pnt_agree_windows), 15, R.color.ink));
        TextView space = text(string(R.string.pnt_agree_space, gb(needed()), gb(free())), 15, needed() > free() ? R.color.warning : R.color.faint);
        space.setPadding(0, dp(6), 0, 0);
        card.addView(space);
        CheckBox box = new CheckBox(activity);
        box.setText(string(R.string.pnt_agree_box));
        box.setTextColor(color(R.color.ink));
        box.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        box.setMinHeight(dp(48));
        box.setChecked(prefs.getBoolean("terms accepted", false));
        col.addView(box);
        TextView first = text("", 13, R.color.warning);
        first.setPadding(0, 0, 0, dp(8));
        first.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        col.addView(first);
        box.setOnCheckedChangeListener((b, on) -> first.setText(""));
        row(col, mainButton(R.string.pnt_next, v -> {
            if (!box.isChecked()) {
                first.setText(string(R.string.pnt_agree_first));
                return;
            }
            prefs.edit().putBoolean("terms accepted", true).apply();
            show(Page.GET);
        }), button(R.string.pnt_agree_read, v -> open(TERMS)), button(R.string.pnt_back, v -> goBack()));
    }

    private void get() {
        title(R.string.pnt_get_title);
        about(string(R.string.pnt_get_about, image.version, image.name));
        if (problem != null) {
            LinearLayout card = card();
            TextView t = text(problem, 15, R.color.warning);
            t.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            card.addView(t);
            Button report = button(R.string.pnt_help_report, v -> Report.show(activity));
            if (problemIsSpace) row(card, button(R.string.pnt_error_space_button, v ->
                    start(new Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS), null)), report);
            else row(card, report);
        }
        Uri here = image.here(activity);
        long part = here != null ? 0 : image.part(activity);
        if (here != null) {
            option(string(R.string.pnt_get_here), string(R.string.pnt_get_here_about, WindowsImage.FOLDER, gb(image.size)),
                    mainButton(R.string.pnt_get_here_button, v -> begin(here, true)));
        } else if (part > 0) {
            option(string(R.string.pnt_get_download), string(R.string.pnt_get_part_about, gb(part), gb(image.size)),
                    mainButton(R.string.pnt_get_part_button, v -> askForData()));
        } else {
            option(string(R.string.pnt_get_download), string(R.string.pnt_get_download_about, gb(image.size)),
                    mainButton(R.string.pnt_get_download_button, v -> askForData()));
        }
        option(string(R.string.pnt_get_own), string(R.string.pnt_get_own_about),
                button(R.string.pnt_get_own_link, v -> {
                    activity.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newRawUri("Windows", Uri.parse(image.url)));
                    toast(R.string.pnt_link_copied);
                }), button(R.string.pnt_get_own_button, v -> pick()));
        Button change = button(R.string.pnt_get_change, v -> show(Page.LANGUAGE));
        if (kernel.importTar().isFile()) row(col, button(R.string.pnt_get_tar, v -> importTar()), change);
        else row(col, change);
    }

    // The three lines of the page at work, and what is behind them.
    private final TextView[] amounts = new TextView[3];
    private final ProgressBar[] bars = new ProgressBar[3];
    private TextView net;  // what is wrong with the connection
    private Button pause, again;
    private boolean downloads;
    private volatile Flow flow;
    private String amount = "";  // of the download

    private void work() {
        title(R.string.pnt_work_title);
        about(string(R.string.pnt_work_about));
        int[] names = STEPS;
        LinearLayout card = card();
        for (int i = 0; i < 3; i++) {
            LinearLayout line = new LinearLayout(activity);
            line.setPadding(0, dp(4), 0, 0);
            line.addView(text(string(names[i]), 15, R.color.ink), new LinearLayout.LayoutParams(0, -2, 1));
            line.addView(amounts[i] = text("", 15, R.color.faint));
            bars[i] = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
            bars[i].setMax(1000);
            bars[i].setProgressTintList(ColorStateList.valueOf(color(R.color.accent)));
            if (i == 0 && !downloads) continue;
            card.addView(line);
            card.addView(bars[i], new LinearLayout.LayoutParams(-1, -2));
        }
        card.addView(net = text("", 15, R.color.warning));
        net.setPadding(0, dp(8), 0, 0);
        net.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        net.setVisibility(View.GONE);
        again = button(R.string.pnt_net_retry, v -> {
            Flow f = flow;
            if (f == null) return;
            if (Flow.metered(activity)) f.paid = true;  // the button says so
            f.now = true;
        });
        again.setVisibility(View.GONE);
        pause = button(R.string.pnt_work_pause, v -> cancel());
        Button cancel = button(R.string.pnt_cancel, v -> stop());
        if (downloads) row(col, pause, cancel, again);  // last: the others stay where they are
        else row(col, cancel);
        main.removeCallbacks(watch);
        if (downloads) watch.run();
    }

    /** Nothing calls while nothing comes: this looks by itself. */
    private final Runnable watch = new Runnable() {
        @Override
        public void run() {
            if (page != Page.WORK || !working) return;
            main.postDelayed(this, 1000);
            Flow f = flow;
            boolean on = downloading && f != null;
            Integer wrong = null;
            boolean costs = false;
            if (on) {
                f.look();
                wrong = f.problem(activity);
                costs = f.stalled() && !f.paid && Flow.metered(activity);
                if (!amount.isEmpty()) amounts[0].setText(amount + f.speedText());
            }
            String say = costs ? string(R.string.pnt_metered_about, gb(image.size - image.part(activity))) : wrong == null ? "" : string(wrong);
            if (!say.contentEquals(net.getText())) net.setText(say);
            net.setVisibility(say.isEmpty() ? View.GONE : View.VISIBLE);
            again.setText(string(costs ? R.string.pnt_metered_button : R.string.pnt_net_retry));
            again.setVisibility(on && f.stalled() ? View.VISIBLE : View.GONE);
        }
    };

    private void ready() {
        title(R.string.pnt_ready_title);
        about(string(R.string.pnt_ready_about));
        LinearLayout card = card();
        for (int s : new int[] {R.string.pnt_ready_tap, R.string.pnt_ready_scroll, R.string.pnt_ready_bar}) {
            TextView t = text(string(s), 15, R.color.ink);
            t.setPadding(0, dp(3), 0, dp(3));
            card.addView(t);
        }
        if (kept != null) {
            LinearLayout line = card();
            TextView t = text(string(R.string.pnt_ready_kept, WindowsImage.FOLDER, gb(image.size)), 14, R.color.faint);
            line.addView(t);
            Button[] delete = {null};
            delete[0] = button(R.string.pnt_ready_delete, v -> {
                WindowsImage.delete(activity, kept);
                kept = null;
                t.setText(string(R.string.pnt_ready_deleted));
                delete[0].setVisibility(View.GONE);
            });
            row(line, delete[0]);
        }
        row(col, mainButton(R.string.pnt_ready_open, v -> done.run()));
    }

    // ---- What the buttons do ----

    private void askForData() {
        ConnectivityManager net = activity.getSystemService(ConnectivityManager.class);
        metered = false;
        if (net.getActiveNetwork() == null || !net.isActiveNetworkMetered()) {
            begin(null, true);
            return;
        }
        new AlertDialog.Builder(activity).setTitle(string(R.string.pnt_metered_title))
                .setMessage(string(R.string.pnt_metered_about, gb(image.size - image.part(activity))))
                .setPositiveButton(R.string.pnt_metered_button, (d, w) -> {
                    metered = true;
                    begin(null, true);
                }).setNegativeButton(R.string.pnt_cancel, null).show();
    }

    private boolean metered;  // the user agreed to a connection that may cost money

    private void pick() {
        // Image files have no type of their own that every file manager knows.
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                .putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildDocumentUri(
                        "com.android.externalstorage.documents", "primary:" + WindowsImage.FOLDER));
        try {
            activity.startActivityForResult(i, PICK);
        } catch (ActivityNotFoundException e) {
            fail(string(R.string.pnt_error_no_chooser), false);
        }
    }

    /** The file the user chose. */
    void picked(Uri file) {
        if (working || page != Page.GET) return;
        long size = WindowsImage.sizeOf(activity, file);
        WindowsImage is = WindowsImage.ofSize(size);
        if (is == null) {
            fail(size < 0 ? string(R.string.pnt_error_open) : string(R.string.pnt_error_other_file, WindowsImage.VERSION), false);
            return;
        }
        if (is == image) {
            begin(file, false);
            return;
        }
        new AlertDialog.Builder(activity).setTitle(string(R.string.pnt_other_file_title, is))
                .setMessage(string(R.string.pnt_other_file_about, image, is))
                .setPositiveButton(R.string.pnt_install, (d, w) -> {
                    image = is;
                    begin(file, false);
                }).setNegativeButton(R.string.pnt_cancel, null).show();
    }

    private void stop() {
        if (!downloading) {
            cancel();
            return;
        }
        new AlertDialog.Builder(activity).setTitle(string(R.string.pnt_discard_title)).setMessage(string(R.string.pnt_discard_about))
                .setPositiveButton(R.string.pnt_discard_button, (d, w) -> {
                    if (!downloading) return;  // complete by now
                    discard = true;
                    cancel();
                }).setNegativeButton(R.string.pnt_back, null).show();
    }

    private void fail(String why, boolean space) {
        problem = why;
        problemIsSpace = space;
        show(Page.GET);
    }

    private long needed() {
        return ROOT + (image.here(activity) != null ? 0 : image.size - Math.min(image.size, image.part(activity)));
    }

    private long free() {
        return new StatFs(activity.getFilesDir().getPath()).getAvailableBytes();
    }

    // ---- The work ----

    private static Setup current;

    /** The user closed the app. */
    static void abandon() {
        if (current != null) current.cancel();
    }

    /** Ends the work; what was downloaded stays. */
    void cancel() {
        cancelled = true;
        Process p = process;
        if (p != null) p.destroy();
    }

    private volatile boolean downloading;

    /** Installs from this file, or from Microsoft's if it is null. `ours` is a file of the app's own. */
    private void begin(Uri file, boolean ours) {
        long need = ROOT + (file != null ? 0 : image.size - Math.min(image.size, image.part(activity)));
        if (need > free()) {
            fail(string(R.string.pnt_error_space, gb(need), gb(free())), true);
            return;
        }
        prefs.edit().putString("windows language", image.language).apply();
        activity.askForNotifications();
        kept = null;
        WindowsImage from = image;
        Flow way = new Flow();
        way.paid = metered;
        flow = way;
        amount = "";
        run(file == null, () -> {
            Uri f = file;
            if (f == null) {
                downloading = true;
                f = from.download(activity, way, (at, of, waiting) -> {
                    way.at(at);
                    return progress(0, at, of, waiting);
                });
                downloading = false;
                main.post(() -> pause.setVisibility(View.GONE));
            }
            try {
                from.check(activity, f, (at, of, waiting) -> progress(1, at, of, waiting));
            } catch (WindowsImage.Damaged e) {
                if (ours) WindowsImage.delete(activity, f);
                throw e;
            }
            if (file == null) WindowsImage.publish(activity, f);
            install(f, edition(f));
            prefs.edit().putString("windows version", from.version).apply();
            if (ours) kept = f;
        });
    }

    private String edition(Uri file) throws IOException, InterruptedException {
        for (String line : tool(file, null, "list", "-")) {
            String[] f = line.split("\t", -1);  // index, id, name, language, architecture, build, type
            if (f.length >= 7 && f[1].equals(WindowsImage.EDITION) && f[6].equals("Client") && f[4].equals("12")) return f[0];
        }
        throw new IOException(string(R.string.pnt_error_other_file, WindowsImage.VERSION));
    }

    private void install(Uri file, String edition) throws IOException, InterruptedException {
        File tmp = fresh();
        long[] total = {0};
        tool(file, line -> {
            if (line.startsWith("total ")) total[0] = Long.parseLong(line.substring(6));
            else if (line.startsWith("done ") && total[0] > 0) progress(2, Long.parseLong(line.substring(5)), total[0], false);
        }, "install", "-", edition, tmp.getAbsolutePath(), "--edge");
        kernel.replaceRoot(tmp);
    }

    private long shown;

    private static final int[] STEPS = {R.string.pnt_work_download, R.string.pnt_work_check, R.string.pnt_work_install};
    private volatile int step, told;  // of STEPS, and how far, in %

    /** For the report, and for the next start if the app is ended. `at` is of STEPS, -1 when nothing goes on. */
    private void story(int at, String what) {
        prefs.edit().putInt("setup step", at).putString("setup story", what).apply();
    }

    /** Called by the thread at work, often. */
    private boolean progress(int line, long at, long of, boolean waiting) {
        long now = System.nanoTime();
        if (now - shown > 300e6 || at == of) {
            shown = now;
            int percent = (int) (at * 100 / of);
            if (line != step || Math.abs(percent - told) >= 5) {
                step = line;
                told = percent;
                story(line, "at " + new String[] {"download", "check", "install"}[line] + ", " + percent + " %, with " + gb(free()) + " of storage left");
            }
            String amount = string(R.string.pnt_work_amount, gb(at), gb(of));
            main.post(() -> {
                if (page != Page.WORK) return;
                for (int i = 0; i < line; i++) {
                    bars[i].setProgress(1000);
                    amounts[i].setText("✓");
                }
                bars[line].setProgress((int) (at * 1000 / of));
                if (line == 0) this.amount = amount;
                amounts[line].setText(line == 0 && flow != null ? amount + flow.speedText() : amount);
            });
            SessionService.progress(activity, percent, waiting ? R.string.pnt_work_waiting : STEPS[line]);
        }
        return !cancelled;
    }

    private List<String> tool(Uri file, Consumer<String> each, String... args) throws IOException, InterruptedException {
        try (ParcelFileDescriptor f = activity.getContentResolver().openFileDescriptor(file, "r")) {
            if (f == null) throw new IOException(activity.getString(R.string.pnt_error_open));
            return Unpacker.run(activity, f, p -> {
                process = p;
                return !cancelled;
            }, each, args);
        } catch (java.io.FileNotFoundException | SecurityException e) {
            throw new IOException(activity.getString(R.string.pnt_error_open) + " " + e.getMessage());
        } finally {
            process = null;
        }
    }

    // ---- A root made on a computer ----

    void importTar() {
        run(false, () -> {
            File tar = kernel.importTar(), tmp = fresh();
            Process p = process = new ProcessBuilder("/system/bin/tar", "-xf", tar.getAbsolutePath(), "-C",
                    tmp.getAbsolutePath()).redirectErrorStream(true).start();
            String out;
            try {
                out = Link.readAll(p.getInputStream());
            } catch (IOException e) {
                out = e.getMessage();
            }
            int code = p.waitFor();
            process = null;
            if (cancelled) throw new InterruptedException();
            if (code != 0) throw new IOException("tar: " + out);
            kernel.replaceRoot(tmp);
            prefs.edit().putString("windows version", "from rootfs.tar").apply();
            if (!tar.delete()) tar.deleteOnExit();
        });
    }

    // ---- Both ----

    private File fresh() throws IOException {
        File tmp = kernel.newRoot();
        Kernel.deleteTree(tmp);
        if (!tmp.mkdirs()) throw new IOException("mkdir " + tmp);
        return tmp;
    }

    private interface Work {
        void run() throws IOException, InterruptedException;
    }

    private void run(boolean download, Work work) {
        if (back != null) activity.session.stop();  // its files are about to go
        working = true;
        current = this;
        cancelled = discard = false;
        downloads = download;
        problem = null;
        WindowsImage from = image;
        activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        SessionService.startSetup(activity);
        step = download ? 0 : 1;
        told = 0;
        story(step, "at the start");
        show(Page.WORK);
        new Thread(() -> {
            // The screen may go off once the user is elsewhere; the processor should not.
            PowerManager.WakeLock awake = activity.getSystemService(PowerManager.class)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PocketNT:setup");
            awake.acquire(6 * 3600 * 1000L);
            String why = null;
            boolean space = false, ok = false;
            Exception reason = null;
            try {
                work.run();
                ok = true;
            } catch (InterruptedException e) {
                reason = e;
                if (discard) from.delete(activity);
            } catch (WindowsImage.Gone e) {
                reason = e;
                why = string(R.string.pnt_error_gone);
            } catch (WindowsImage.NoConnection e) {
                reason = e;
                why = string(R.string.pnt_error_connection);
            } catch (WindowsImage.Damaged e) {
                reason = e;
                why = string(R.string.pnt_error_damaged);
            } catch (IOException | RuntimeException e) {
                Log.i(Kernel.TAG, "setup", e);
                reason = e;
                space = free() < 100_000_000;
                why = space ? string(R.string.pnt_error_space, gb(ROOT), gb(free())) : string(R.string.pnt_error_setup, string(STEPS[step]) + ": " + e.getMessage());
            }
            process = null;
            downloading = false;
            story(-1, ok ? "done" : (reason instanceof InterruptedException ? "stopped by the user " : "stopped by " + reason + " ") + prefs.getString("setup story", ""));
            if (!ok) Kernel.deleteTree(kernel.newRoot());
            awake.release();
            boolean finished = ok, isSpace = space;
            String message = why;
            main.post(() -> {
                working = false;
                SessionService.stop(activity);
                if (activity.isDestroyed()) return;
                activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                if (finished) show(Page.READY);
                else if (message != null) fail(message, isSpace);
                else show(Page.GET);
                if (!activity.isShown() && (finished || message != null))
                    SessionService.tell(activity, finished ? string(R.string.pnt_ready_title) : message);
            });
        }, "pocketnt-setup").start();
    }

    // ---- Small view helpers ----

    private String string(int id, Object... with) {
        return activity.getString(id, with);
    }

    private static String gb(long bytes) {
        return String.format(Locale.getDefault(), "%.1f GB", bytes / 1e9);
    }

    private void toast(int id) {
        Toast.makeText(activity, id, Toast.LENGTH_SHORT).show();
    }

    private void open(String page) {
        Help.open(activity, page);
    }

    private void start(Intent i, String otherwise) {
        try {
            activity.startActivity(i);
        } catch (ActivityNotFoundException e) {
            if (otherwise != null) Toast.makeText(activity, otherwise, Toast.LENGTH_LONG).show();
        }
    }

    private void title(int id) {
        TextView t = text(string(id), 26, R.color.ink);
        t.setAccessibilityHeading(true);
        col.addView(t);
    }

    private void about(String s) {
        TextView t = text(s, 15, R.color.faint);
        t.setPadding(0, dp(4), 0, dp(12));
        col.addView(t);
    }

    private LinearLayout card() {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(12), dp(16), dp(12));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color(R.color.card));
        bg.setCornerRadius(dp(12));
        card.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(4);
        lp.bottomMargin = dp(8);
        col.addView(card, lp);
        return card;
    }

    /** A card with a name and a line about it at the left, and its buttons at the right. */
    private void option(String name, String about, Button... buttons) {
        LinearLayout card = card(), words = new LinearLayout(activity);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        words.setOrientation(LinearLayout.VERTICAL);
        TextView n = text(name, 16, R.color.ink);
        n.setTypeface(Typeface.DEFAULT_BOLD);
        words.addView(n);
        words.addView(text(about, 14, R.color.faint));
        card.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        for (Button b : buttons) add(card, b);
    }

    private void row(LinearLayout to, Button... buttons) {
        LinearLayout row = new LinearLayout(activity);
        for (Button b : buttons) add(row, b);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(4);
        to.addView(row, lp);
    }

    private void add(LinearLayout to, Button b) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMarginStart(to.getChildCount() > 0 ? dp(4) : -around(b));
        to.addView(b, lp);
    }

    /** The empty space around a button: 4 dp on most phones, none on Samsung's, where a button moved by it is cut off. */
    private static int around(Button b) {
        Drawable d = b.getBackground();
        int space = d.getOpticalInsets().left;
        if (d instanceof LayerDrawable && ((LayerDrawable) d).getNumberOfLayers() > 0) {  // the space is that of the shape in the ripple
            LayerDrawable all = (LayerDrawable) d;
            space = Math.max(space, all.getLayerInsetLeft(0) + all.getDrawable(0).getOpticalInsets().left);
        }
        return space;
    }

    private TextView text(String s, int sp, int colorId) {
        TextView t = new TextView(activity);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color(colorId));
        return t;
    }

    private Button button(int label, View.OnClickListener l) {
        Button b = new Button(activity);
        b.setText(string(label));
        b.setAllCaps(false);
        b.setTextColor(color(R.color.ink));
        b.setBackgroundTintList(ColorStateList.valueOf(color(R.color.button)));
        b.setOnClickListener(l);
        return b;
    }

    /** The one most people want. */
    private Button mainButton(int label, View.OnClickListener l) {
        Button b = button(label, l);
        b.setTextColor(color(R.color.on_accent));
        b.setBackgroundTintList(ColorStateList.valueOf(color(R.color.accent)));
        return b;
    }

    private int dp(int v) {
        return Math.round(v * activity.getResources().getDisplayMetrics().density);
    }
}
