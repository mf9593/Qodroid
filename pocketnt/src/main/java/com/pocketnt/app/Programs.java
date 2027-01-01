package com.pocketnt.app;

import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Programs that are known to work, installed with one tap. Each comes from its maker's own site, in the version that Newest
 * finds, or else in the one that is here; res/raw/get.cmd then installs it inside Windows, in a window the user sees.
 */
final class Programs {
    private static final class Program {
        final String id, name, address, file, exe, sha256;
        final int what;
        final int mb, needs;  // the download, and the space installing takes

        Program(String id, String name, int what, String file, String exe, int mb, int needs, String sha256, String address) {
            this.id = id;
            this.name = name;
            this.what = what;
            this.file = file;
            this.exe = exe;
            this.mb = mb;
            this.needs = needs;
            this.sha256 = sha256;
            this.address = address;
        }
    }

    private static final Program EDGE = new Program("edge", "Microsoft Edge", R.string.pnt_program_browser,
            "", "Microsoft/Edge/Application/msedge.exe", 0, 0, null, null);

    private static final Program SEVEN_ZIP = new Program("7zip", "7-Zip", R.string.pnt_program_archives, SevenZip.FILE, SevenZip.EXE,
            2, 10, SevenZip.SHA256, SevenZip.ADDRESS);

    /** OpenSSH for Windows (arm64), the client: unpacked into System32\OpenSSH by get.cmd, where ssh gets it from. */
    private static final Program OPENSSH = new Program("openssh", "OpenSSH", R.string.pnt_program_ssh, "openssh.zip", "",
            5, 20, "698c6aec31c1dd0fb996206e8741f4531a97355686b5431ef347d531b07fcd42",
            "https://github.com/PowerShell/Win32-OpenSSH/releases/download/10.0.0.0p2-Preview/OpenSSH-ARM64.zip");

    private static final Program[] BASICS = {
        EDGE,
        new Program("chrome", "Google Chrome", R.string.pnt_program_browser, "chrome.msi", "Google/Chrome/Application/chrome.exe",
                171, 1500, null, "https://dl.google.com/dl/chrome/install/googlechromestandaloneenterprise_arm64.msi"),  // the newest: always another one
        new Program("vlc", "VLC", R.string.pnt_program_video, "vlc.7z", "VideoLAN/VLC/vlc.exe",
                34, 350, "4c448ca4995bafc4954a4c929bc7dad756eb0a234afc9d58946ad05b8fe51389", "https://download.videolan.org/pub/videolan/vlc/3.0.24/winarm64/vlc-3.0.24-winarm64.7z"),
        new Program("notepadpp", "Notepad++", R.string.pnt_program_text, "notepadpp.zip", "Notepad++/notepad++.exe",
                8, 60, "de0c5d1f15ccbdeac05421e1c282cb3d7e2da97bac674efa576d8ace04a5f20b", "https://github.com/notepad-plus-plus/notepad-plus-plus/releases/download/v8.9.9.1/npp.8.9.9.1.portable.arm64.zip"),
        SEVEN_ZIP,
    };

    private static final Program[] EVERYDAY = {
        new Program("everything", "Everything", R.string.pnt_program_find, "everything.zip", "Everything/Everything.exe",
                2, 10, "23dca1a64574bf30c9988bbaf5f1d201a0ec7ee9a15e12270ae92a52183cccc8", "https://www.voidtools.com/Everything-1.4.1.1032.ARM64.zip"),
        OPENSSH,
    };

    private final PanelActivity a;
    private final File root;
    private volatile boolean cancelled;

    private Programs(PanelActivity a, File root) {
        this.a = a;
        this.root = root;
    }

    static void show(MainActivity a, File root) {
        new Programs(a, root).show();
    }

    /** The programs in a 32-bit installer. 7-Zip takes them out, and is asked for if it is not there. */
    static void unpack(PanelActivity a, File root, String installer) {
        Programs all = new Programs(a, root);
        Runnable go = () -> a.launch("pntshell.exe\tunpack\t" + installer);
        if (SevenZip.there(root)) go.run();
        else all.ask(SEVEN_ZIP, go);  // the shell installs what was downloaded (shell/files.cpp)
    }

    private boolean has(Program p) {
        if (p == OPENSSH) return new File(root, "Windows/System32/OpenSSH/ssh.exe").isFile();
        return new File(root, "Program Files/" + p.exe).isFile()
                || new File(root, "Program Files (x86)/" + p.exe).isFile();
    }

    private void show() {
        List<CharSequence> rows = new ArrayList<>();
        List<Program> of = new ArrayList<>();  // null for a heading
        list(R.string.pnt_programs_basics, BASICS, rows, of);
        list(R.string.pnt_programs_everyday, EVERYDAY, rows, of);
        new AlertDialog.Builder(a).setTitle(R.string.pnt_bar_programs).setAdapter(new Rows(a, rows, of), (d, i) -> ask(of.get(i), null))
                .setNegativeButton(R.string.pnt_close, null).show();
    }

    private void list(int heading, Program[] programs, List<CharSequence> rows, List<Program> of) {
        rows.add(a.getString(heading));
        of.add(null);
        for (Program p : programs) {
            rows.add(MainActivity.twoLines(a.getString(p.what),
                    p.name + " \u00b7 " + (has(p) ? a.getString(R.string.pnt_program_there) : a.getString(R.string.pnt_program_size, p.mb))));
            of.add(p);
        }
    }

    /** What can be chosen, below headings that cannot. */
    private static final class Rows extends ArrayAdapter<CharSequence> {
        private final List<Program> of;

        Rows(Context ctx, List<CharSequence> rows, List<Program> of) {
            super(ctx, android.R.layout.select_dialog_item, rows);
            this.of = of;
        }

        @Override
        public boolean areAllItemsEnabled() {
            return false;
        }

        @Override
        public boolean isEnabled(int i) {
            return of.get(i) != null;
        }

        @Override
        public int getViewTypeCount() {
            return 2;
        }

        @Override
        public int getItemViewType(int i) {
            return isEnabled(i) ? 0 : 1;
        }

        @Override
        public View getView(int i, View old, ViewGroup parent) {
            TextView t = (TextView) super.getView(i, old, parent);
            if (old != null) return t;
            t.setTextSize(18);
            if (isEnabled(i)) return t;
            t.setTextAppearance(android.R.style.TextAppearance_DeviceDefault_Small);
            t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
            t.setMinHeight(0);
            t.setPadding(t.getPaddingLeft(), t.getPaddingLeft() / 2, t.getPaddingRight(), 0);
            t.setAccessibilityHeading(true);
            return t;
        }
    }

    private void ask(Program p, Runnable then) {
        if (p.address == null) {  // comes with Windows (Microsoft Edge)
            new AlertDialog.Builder(a).setTitle(p.name).setMessage(R.string.pnt_program_builtin)
                    .setPositiveButton(R.string.pnt_program_open, (d, w) -> a.launch("C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe"))
                    .setNegativeButton(R.string.pnt_cancel, null).show();
            return;
        }
        String from = Newest.host(p.id, p.address);
        new AlertDialog.Builder(a).setTitle(p.name).setMessage(a.getString(R.string.pnt_program_about, from, p.mb, p.needs))
                .setPositiveButton(has(p) ? R.string.pnt_program_again : R.string.pnt_program_get, (d, w) -> get(p, then))
                .setNegativeButton(R.string.pnt_cancel, null).show();
    }

    @SuppressWarnings("deprecation")
    private void get(Program p, Runnable then) {
        if (root.getUsableSpace() < (p.needs + p.mb) * 1_000_000L) {
            fail(p, a.getString(R.string.pnt_program_space, p.needs + p.mb));
            return;
        }
        ProgressDialog shown = new ProgressDialog(a);
        shown.setTitle(p.name);
        shown.setMessage(a.getString(R.string.pnt_program_loading));
        shown.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
        shown.setMax(p.mb);
        shown.setProgressNumberFormat("%1d / %2d MB");
        shown.setCancelable(false);
        shown.setButton(AlertDialog.BUTTON_NEGATIVE, a.getString(R.string.pnt_cancel), (d, w) -> cancelled = true);
        shown.show();
        cancelled = false;
        Flow flow = new Flow();
        android.os.Handler main = new android.os.Handler(a.getMainLooper());
        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (a.isDestroyed() || !shown.isShowing()) return;
                main.postDelayed(this, 1000);
                flow.look();
                Integer wrong = flow.problem(a);
                shown.setMessage(a.getString(wrong != null ? wrong : R.string.pnt_program_loading));
            }
        }, 1000);
        new Thread(() -> {
            String wrong = null, line = null;
            try {
                File to = new File(SevenZip.folder(a, root), p.file);
                String first = p == SEVEN_ZIP ? "" : SevenZip.first(a, root, (done, all) -> !cancelled);
                Newest.get(a, p.id, p.address, p.sha256, to, (done, all) -> {
                    flow.at(done);
                    if (all > 0) shown.setMax((int) (all >> 20));
                    shown.setProgress((int) (done >> 20));
                    return !cancelled;
                });
                line = first + SevenZip.install(p.id);
            } catch (IOException e) {
                wrong = String.valueOf(e.getMessage());
            }
            String why = wrong, run = line;
            a.runOnUiThread(() -> {
                if (a.isDestroyed()) return;
                shown.dismiss();
                if (cancelled) return;
                if (why != null) {
                    new AlertDialog.Builder(a).setTitle(a.getString(R.string.pnt_program_failed, p.name)).setMessage(why)
                            .setPositiveButton(R.string.pnt_net_retry, (d, w) -> get(p, then))
                            .setNegativeButton(R.string.pnt_close, null).show();
                    return;
                }
                if (then != null) then.run();
                else if (p == OPENSSH) {
                    // The shell gives cmd a visible console. Keep it at the prompt after get.cmd runs ssh.
                    a.launch("pntshell.exe\trun\tC:\\Windows\\System32\\cmd.exe\t/k " + run);
                } else a.launch("C:\\Windows\\System32\\cmd.exe\t/c\t" + run);
            });
        }, "pocketnt-program").start();
    }

    private void fail(Program p, String why) {
        new AlertDialog.Builder(a).setTitle(a.getString(R.string.pnt_program_failed, p.name)).setMessage(why)
                .setPositiveButton(R.string.pnt_close, null).show();
    }
}
