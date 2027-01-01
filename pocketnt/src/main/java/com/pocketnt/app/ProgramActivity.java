package com.pocketnt.app;

import android.app.ActivityManager;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.Bitmap;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;

/**
 * One window of a Windows program, as an Android window of its own: with its own card among the recent
 * apps, in split screen, and from a shortcut on the home screen. Not exported: only this app, and the
 * shortcuts the user made with it, can have programs started.
 */
public final class ProgramActivity extends PanelActivity {
    private static final String RUN = "com.pocketnt.app.RUN", PROGRAM = "program",
            TARGET = "target", NAME = "name";  // of one from the list of programs

    private long hwnd;
    private Link view;
    private View waiting;
    private AlertDialog late;  // no window yet
    private boolean free;  // the window goes on without this activity

    /** Shows a window that is there, or goes to where it is shown. */
    static void open(Context from, long hwnd) {
        from.startActivity(new Intent(from, ProgramActivity.class).setData(Uri.parse("pocketnt://window/" + hwnd))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT));
    }

    long hwnd() {
        return hwnd;
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        session.attach(this);
        Uri data = getIntent().getData();
        String program = getIntent().getStringExtra(PROGRAM);
        if (data != null && "window".equals(data.getHost()) && session.running()) {
            Session.Window w = session.window(Long.parseLong(data.getLastPathSegment()));
            if (w != null) {
                makePanel();
                show(w);
                return;
            }
        }
        if (program == null || !session.kernel.installed()) {  // of a Windows that ended
            finishAndRemoveTask();
            return;
        }
        String target = getIntent().getStringExtra(TARGET), name = getIntent().getStringExtra(NAME);
        Session.Window there = target == null ? null : session.windowOf(target);
        if (there != null) {  // as Android does with an app that runs
            session.bringUp(this, there.hwnd);
            finishAndRemoveTask();
            return;
        }
        makePanel();
        TextView t = text(getString(R.string.pnt_starting, name != null ? name : program.substring(program.lastIndexOf('\\') + 1)), 16, 0xFFCFD8DC);
        waiting = t;
        ((FrameLayout) panel.getParent()).addView(t, 1, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        panel.post(() -> Gpu.ask(this, () -> {
            if (isDestroyed() || panel == null) return;
            try {
                boolean ran = session.running();
                int[] size = desktopSize();
                session.start(Math.max(size[0], size[1]), Math.min(Math.max(size[0], size[1]), Math.max(600, Math.min(size[0], size[1]))), desktopDpi());
                session.startFor(this, program, target != null ? target : program);
                main.postDelayed(noWindow, ran ? 20000 : 60000);
            } catch (IOException e) {
                showLost(R.string.pnt_not_started, e.getMessage(), null);
            }
        }));
    }

    /** A program can fail to start, or go on in a window that was there: then none comes, and nothing tells. */
    private final Runnable noWindow = this::askToWait;

    private void askToWait() {
        if (hwnd != 0 || isFinishing() || isDestroyed() || !session.running()) return;
        String name = getIntent().getStringExtra(NAME), program = getIntent().getStringExtra(PROGRAM);
        if (name == null) name = program.substring(program.lastIndexOf('\\') + 1);
        late = new AlertDialog.Builder(this).setMessage(getString(R.string.pnt_no_window_yet, name)).setCancelable(false)
                .setPositiveButton(R.string.pnt_slow_wait, (d, w) -> main.postDelayed(noWindow, 20000))
                .setNegativeButton(R.string.pnt_bar_desktop, (d, w) -> toDesktop()).show();
    }

    private void makePanel() {
        showPanel();
        makeBar();
    }

    @Override
    protected void fillBar() {
        barTile(R.string.pnt_bar_desktop, R.drawable.ic_menu_display, 0xFFC2410C, this::toDesktop);
        barTile(R.string.pnt_bar_keyboard, R.drawable.ic_menu_keyboard, 0xFF0067C0, () -> panel.toggleKeyboard());
        addMouseTile();
        barTile(R.string.pnt_bar_shortcut, R.drawable.ic_menu_home, 0xFF0F7B4F, this::addShortcut);
        addAwakeButton();

        addWinKeyboardButton();
        addKeyboardSwitches();
        addModeButtonSwitch();
        addScreenKeysButton();
        addDockButton();
        addCaptureButton();
    }

    /** The window is there. */
    void show(Session.Window w) {
        hwnd = w.hwnd;
        main.removeCallbacks(noWindow);
        if (late != null) late.dismiss();
        if (waiting != null) waiting.setVisibility(View.GONE);
        describe(w);
        int[] size = desktopSize();
        view = new Link(session.kernel.socket(), hwnd, size[0], size[1], this);
        panel.attach(view, desktopDpi());
        if (hasWindowFocus()) view.focus();
        panel.post(this::onSize);
    }

    /** The card among the recent apps. */
    void describe(Session.Window w) {
        setTitle(w.title);
        setTaskDescription(new ActivityManager.TaskDescription(w.title, w.icon));
    }

    @Override
    protected Link link() {
        return view;
    }

    @Override
    protected void onSize() {
        if (view == null) return;
        if (!isShown()) {  // the desktop, or another program, has the screen for itself
            view.size(0, 0);
            return;
        }
        // The window has buttons in its corners. Beside it the screen stays black.
        int[] size = desktopSize();
        int side = size[0] > 0 ? edge() * panel.getWidth() / size[0] : 0;
        if (placePanel(side)) return;
        if (size[0] > 0) view.size(size[0], size[1]);
    }

    private void toDesktop() {
        free = true;
        startActivity(new Intent(this, MainActivity.class).setAction(Intent.ACTION_MAIN));
        finishAndRemoveTask();
    }

    private void addShortcut() {
        Session.Window w = session.window(hwnd);
        if (w == null) return;
        makeShortcut(this, w);
    }

    /** Starts a program in a window of its own. */
    static Intent starter(Context ctx, String program) {
        return new Intent(RUN, Uri.parse("pocketnt://program/" + Uri.encode(program)), ctx, ProgramActivity.class)
                .putExtra(PROGRAM, program).addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
    }

    /** The same for one from the list of programs, which the shell opens: a shortcut can have arguments. */
    static Intent starter(Context ctx, WindowsApps.App a) {
        return starter(ctx, "pntshell.exe\tstart\t" + a.path).putExtra(TARGET, a.target).putExtra(NAME, a.name);
    }

    static void makeShortcut(Context ctx, Session.Window w) {
        String name = w.file().replaceAll("(?i)\\.exe$", "");
        // "Untitled - Notepad": the program's name is mostly the last part.
        String[] parts = w.title.split(" [-–—] ");
        String label = parts.length > 1 ? parts[parts.length - 1] : name;
        pin(ctx, w.program, label, w.icon, starter(ctx, w.program));
    }

    /** Start by itself, which the app's own icon offers when it is held, and which can have one of its own. */
    private static ShortcutInfo apps(Context ctx) {
        return new ShortcutInfo.Builder(ctx, "start").setShortLabel(ctx.getString(R.string.pnt_apps_title))
                .setLongLabel(ctx.getString(R.string.pnt_apps_title)).setIcon(Icon.createWithResource(ctx, R.drawable.ic_start))
                .setIntent(new Intent(Intent.ACTION_MAIN, null, ctx, AppsActivity.class)).build();
    }

    static void offerApps(Context ctx) {
        ShortcutManager m = ctx.getSystemService(ShortcutManager.class);
        try {
            if (m != null) m.setDynamicShortcuts(java.util.Collections.singletonList(apps(ctx)));
        } catch (IllegalStateException e) {  // before the phone is unlocked for the first time
            android.util.Log.i(Kernel.TAG, "shortcuts: " + e);
        }
    }

    static void pinApps(Context ctx) {
        pin(ctx, apps(ctx));
    }

    /** Start's icon among Android's apps. Its class keeps the name of the package it is written in, also in an app with another id. */
    private static ComponentName listed(Context ctx) {
        return new ComponentName(ctx, "com.pocketnt.app.StartIcon");
    }

    static boolean appsListed(Context ctx) {
        return ctx.getPackageManager().getComponentEnabledSetting(listed(ctx)) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
    }

    /** Android keeps this, also when the app is updated. */
    static void listApps(Context ctx, boolean on) {
        ctx.getPackageManager().setComponentEnabledSetting(listed(ctx),
                on ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED : PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, PackageManager.DONT_KILL_APP);
    }

    private static void pin(Context ctx, ShortcutInfo what) {
        ShortcutManager m = ctx.getSystemService(ShortcutManager.class);
        if (m == null || !m.isRequestPinShortcutSupported()) Toast.makeText(ctx, R.string.pnt_no_shortcuts, Toast.LENGTH_LONG).show();
        else m.requestPinShortcut(what, null);
    }

    static void pin(Context ctx, String program, String label, Bitmap picture, Intent i) {
        Icon icon = picture == null ? Icon.createWithResource(ctx, R.drawable.pnt_ic_launcher)
                : Icon.createWithBitmap(Bitmap.createScaledBitmap(picture, 144, 144, true));
        pin(ctx, new ShortcutInfo.Builder(ctx, "program:" + program).setShortLabel(label)
                .setLongLabel(label).setIcon(icon).setIntent(i).build());
    }

    @Override
    public void onWindowGone() {
        main.post(this::finishAndRemoveTask);
    }

    @Override
    public void onWindowMinimized() {
        main.post(() -> moveTaskToBack(true));
    }

    @Override
    public void onBackPressed() {
        if (backIsEscape()) return;
        if (bar != null && bar.getVisibility() == View.VISIBLE) bar.setVisibility(View.GONE);
        else if (backForKeyboard()) return;
        else moveTaskToBack(true);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        main.removeCallbacks(noWindow);
        if (late != null) late.dismiss();
        // Its card was swiped away: the window closes, as with its button.
        if (isFinishing() && !displayGone() && !free && hwnd != 0 && session.link() != null) session.link().closeWindow(hwnd);
        if (view != null) view.close();
        session.detach(this);
    }
}
