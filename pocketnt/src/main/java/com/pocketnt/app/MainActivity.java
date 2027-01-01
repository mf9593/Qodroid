package com.pocketnt.app;

import android.Manifest;
import android.app.AlertDialog;
import android.app.UiModeManager;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.hardware.usb.UsbManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.SpannableString;
import android.text.style.RelativeSizeSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.EditText;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** The Windows desktop, and before there is one, its setup. */
public final class MainActivity extends PanelActivity {
    private Setup setup;
    private volatile StartView start;  // over everything while the app starts
    private long firstFrame;
    private volatile boolean seen;       // the desktop, since the session was started

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        KeyboardLayouts.ensureDefaults(this);
        turn();
        boolean fresh = state == null && !session.running();
        session.attach(this);
        pretend(getIntent());
        // `adb shell am start -S -n com.pocketnt.app/.MainActivity --ez import true`
        // (re)imports a pushed rootfs.tar, replacing an installed root.
        boolean reimport = getIntent().getBooleanExtra("import", false) && session.kernel.importTar().isFile();
        // `setup true` opens the Windows-image setup page even when a rootfs exists.
        boolean choose = getIntent().getBooleanExtra("setup", false);
        boolean installed = session.kernel.installed();
        session.kernel.tidy();
        if (installed && !reimport && !choose) {
            showDesktop();
        } else {
            session.kernel.killStrays();
            showSetup(reimport, !reimport && choose && installed);
        }
        if (fresh) {
            StartView v = new StartView(this);
            addContentView(v, new ViewGroup.LayoutParams(-1, -1));
            if (setup != null) v.ready();
            else start = v;
        }
    }

    /** The desktop can be seen once something is on it; a black one counts after a while. */
    @Override
    public void onFrame(Bitmap frame) {
        super.onFrame(frame);
        if (seen || session.hasShell()) return;
        long now = SystemClock.uptimeMillis();
        if (firstFrame == 0) firstFrame = now;
        boolean seen = now - firstFrame > 3000;
        for (int i = 1; i < 8 && !seen; i++)
            seen = (frame.getPixel(frame.getWidth() * i / 8, frame.getHeight() / 2) & 0xFFFFFF) != 0;
        if (seen) seen();
    }

    /** With a shell, the desktop is there when its taskbar is. */
    @Override
    public void onShell() {
        if (!seen) seen();
    }

    private void seen() {
        seen = true;
        session.kernel.hasDesktop();
        main.postDelayed(this::onSeen, 200);  // it draws itself first
    }

    @Override
    protected boolean starting() {
        return SystemClock.uptimeMillis() < handleFrom;
    }

    private long handleFrom;  // when the handle may show that the taskbar did not come

    @Override
    protected int taskbarButton() {
        return session == null ? 0 : session.menuButton();
    }

    /** The desktop is there: time for what the user should know. */
    private void onSeen() {
        main.removeCallbacks(tooLong);
        StartView v = start;
        if (v != null) v.ready();
        start = null;
        main.postDelayed(() -> {
            if (isDestroyed() || panel == null) return;
            showHint();
            if (Programs32.look(this)) return;
            SharedPreferences prefs = getSharedPreferences("app", MODE_PRIVATE);
            String told = Gpu.name();
            if (Gpu.fits() || told.equals(prefs.getString("told of gpu", null))) return;
            prefs.edit().putString("told of gpu", told).apply();
            new AlertDialog.Builder(this).setTitle(R.string.pnt_gpu_title).setMessage(R.string.pnt_gpu_about)
                    .setPositiveButton(R.string.pnt_next, null)
                    .setNeutralButton(R.string.pnt_help_report, (d, w) -> Report.show(this)).show();
        }, 2000);
    }

    /** No desktop yet. On a slow phone the first start takes its time, so this only asks. */
    private final Runnable tooLong = this::askToWait;

    private void askToWait() {
        if (isDestroyed() || seen || !session.running()) return;
        if (!isShown()) {  // nothing is drawn while nobody looks
            main.postDelayed(tooLong, PATIENCE);
            return;
        }
        AlertDialog d = new AlertDialog.Builder(this).setTitle(R.string.pnt_slow_title).setMessage(R.string.pnt_slow_about)
                .setCancelable(false)
                .setPositiveButton(R.string.pnt_slow_wait, (x, w) -> main.postDelayed(tooLong, PATIENCE))
                .setNeutralButton(R.string.pnt_help_report, null).show();
        d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> Report.show(this));
    }

    private static final int PATIENCE = 60000;

    @Override
    protected void onResume() {
        super.onResume();
        if (!askedForStorage) return;
        askedForStorage = false;
        if (Older.mayUseFiles(this) && panel != null && session.running() && !session.kernel.hasDriveD())
            new AlertDialog.Builder(this).setMessage(R.string.pnt_drive_about)
                    .setPositiveButton(R.string.pnt_drive_restart, (d, w) -> restart())
                    .setNegativeButton(R.string.pnt_later, null).show();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        main.removeCallbacks(tooLong);
        if (setup != null) setup.cancel();
        if (usbReceiverRegistered) {
            try {
                unregisterReceiver(usbReceiver);
            } catch (IllegalArgumentException ignored) {
            }
            usbReceiverRegistered = false;
        }
        session.detach(this);
    }

    // ---- Setup ----

    /** `again` replaces the Windows there is, and can still go back to it. */
    private void showSetup(boolean reimport, boolean again) {
        setup = new Setup(this, session.kernel, () -> {
            setup = null;
            showDesktop();
            if (!Older.mayUseFiles(this)) askForStorage();
        }, !again ? null : () -> {
            setup = null;
            showDesktop();
        });
        panel = null;
        bar = null;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(setup.view());
        if (reimport) setup.importTar();
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        if (request == Setup.PICK && setup != null) setup.picked(data.getData());
        else if (request == VulkanDrivers.PICK) VulkanDrivers.picked(this, data.getData());
    }

    // ---- The desktop ----

    private void showDesktop() {
        showPanel();
        panel.typingHeight(typingHeight());
        makeBar();
        ProgramActivity.offerApps(this);
        if (session.external().isActive()) {
            onExternalOutputChanged(true, session.external().displayName(),
                    session.external().targetWidth(), session.external().targetHeight());
        }
        // Once the view has its size, so the display can match it.
        String first = program(getIntent());
        panel.post(() -> launch(first, () -> receive(getIntent())));
    }

    private TextView externalTile;

    @Override
    protected boolean isExternalOutputActive() {
        return session != null && session.external().isActive();
    }

    @Override
    protected void onSwitchDisplayPressed() {
        session.external().toggle(this);
    }

    void onExternalOutputChanged(boolean active, String displayName, int w, int h) {
        main.post(() -> {
            if (isDestroyed() || panel == null) return;
            updateExternalUi(active, displayName, w, h);
            matchExternalTile();
            if (!active) {
                if (session.link() != null && session.link().frame() != null) {
                    panel.show(session.link().frame());
                }
                onSize();
            }
        });
    }

    private void matchExternalTile() {
        if (externalTile == null) return;
        externalTile.setText(isExternalOutputActive() ? R.string.pnt_bar_external_phone : R.string.pnt_bar_external);
    }

    @Override
    protected void fillBar() {
        barTile(R.string.pnt_bar_programs, R.drawable.ic_menu_programs, 0xFF0F7B4F, () -> Programs.show(this, session.kernel.root()));
        barTile(R.string.pnt_bar_keyboard, R.drawable.ic_menu_keyboard, 0xFF0067C0, () -> panel.toggleKeyboard());
        addMouseTile();
        barTile(R.string.pnt_bar_display, R.drawable.ic_menu_display, 0xFFC2410C, this::showDisplaySettings);
        externalTile = barTile(R.string.pnt_bar_external, R.drawable.ic_menu_external, 0xFF0284C7, this::onSwitchDisplayPressed);
        addAwakeButton();
        barTile(R.string.pnt_help, R.drawable.ic_menu_help, 0xFF0E7490, () -> Help.show(this));
        matchExternalTile();

        addWinKeyboardButton();
        addKeyboardSwitches();
        addModeButtonSwitch();
        barButton(R.string.pnt_keyboard_layouts, R.drawable.ic_menu_keyboard, () -> KeyboardLayouts.show(this));
        addScreenKeysButton();
        addDockButton();
        barButton(R.string.pnt_bar_own_window, R.drawable.ic_menu_window, this::popOut);
        barButton(R.string.pnt_bar_shortcut, R.drawable.ic_menu_home, () -> {
            Session.Window w = session.frontWindow();
            if (w == null) Toast.makeText(this, R.string.pnt_no_window, Toast.LENGTH_SHORT).show();
            else ProgramActivity.makeShortcut(this, w);
        });
        barButton(R.string.pnt_bar_start_home, R.drawable.ic_menu_programs, () -> ProgramActivity.pinApps(this));
        addStartSwitch();
        View storage = barButton(R.string.pnt_bar_storage, R.drawable.ic_menu_storage, this::askForStorage);
        storage.setVisibility(Older.mayUseFiles(this) ? View.GONE : View.VISIBLE);
        driveScopeButton = barButton(R.string.pnt_bar_drive_scope, R.drawable.ic_menu_storage, this::chooseDriveScope);
        driveScopeButton.setVisibility(Older.mayUseFiles(this) ? View.VISIBLE : View.GONE);
        matchDriveScope();
        barButton(R.string.pnt_bar_features, R.drawable.ic_menu_features, () -> Services.show(this));
        driverLine = barButton(R.string.pnt_bar_driver, R.drawable.ic_menu_chip, () -> VulkanDrivers.show(this));
        matchDriver();
        if (Programs32.missing(session.kernel)) barButton(Programs32.title(session.kernel), R.drawable.ic_menu_chip, () -> Programs32.show(this));
        usbLine = barButton(R.string.pnt_bar_usb_optical, R.drawable.ic_menu_features, this::connectUsbOptical);
        addCaptureButton();
        if (Language.canChoose()) barButton(R.string.pnt_language_app, R.drawable.ic_menu_language, () -> Language.choose(this));
        barButton(R.string.pnt_bar_clean, R.drawable.ic_menu_clean, () -> Cleanup.show(this));
        barButton(R.string.pnt_bar_log, R.drawable.ic_menu_log, this::showLog);
        barButton(R.string.pnt_bar_again, R.drawable.ic_menu_again, () -> showSetup(false, true));
        barButton(R.string.pnt_about, R.drawable.ic_menu_about, () -> About.show(this))
                .setText(twoLines(getString(R.string.pnt_about), About.version(this)));
    }

    @Override
    protected void showBar(boolean on) {
        if (on) matchDriver();
        if (on && usbLine != null) usbLine.setVisibility(UsbOptical.findDrives(this).isEmpty() ? View.GONE : View.VISIBLE);
        super.showBar(on);
    }

    private TextView driverLine;

    void matchDriver() {
        if (driverLine != null)
            driverLine.setText(twoLines(getString(R.string.pnt_bar_driver), VulkanDrivers.activeLabel(this)));
    }

    /** Whether Start has an icon among Android's apps. */
    private void addStartSwitch() {
        startSwitch = barButton(R.string.pnt_bar_start_listed, R.drawable.ic_menu_programs, () -> {
            ProgramActivity.listApps(this, !ProgramActivity.appsListed(this));
            matchStartSwitch();
        });
        matchStartSwitch();
    }

    private void matchStartSwitch() {
        String text = getString(R.string.pnt_bar_start_listed);
        startSwitch.setText(ProgramActivity.appsListed(this) ? "\u2713 " + text : text);
    }

    private TextView startSwitch;

    @Override
    protected void onLook() {
        super.onLook();
        if (setup != null) setup.onLook();
    }

    /** The window in front becomes an Android window. */
    private void popOut() {
        Session.Window w = session.frontWindow();
        if (w == null) Toast.makeText(this, R.string.pnt_no_window, Toast.LENGTH_SHORT).show();
        else session.bringUp(this, w.hwnd);
    }

    @Override
    protected Link link() {
        return session.link();
    }

    @Override
    protected void onSize() {
        if (panel == null || !session.isDesktop(this)) return;  // the other one is seen, though this one stops
        if (session.running() && panel.getWidth() > 0 && panel.getHeight() > 0)
            session.displayDpi(configuredDpi());
        if (session.external().isActive()) {
            session.external().syncSize();
            return;
        }
        int[] size = isShown() ? desktopSize() : new int[] {0, 0};
        session.showDesktop(size[0], size[1], edge());
    }

    /** Ends Windows and starts it again. */
    void restart() {
        session.stop();
        launch(null);
    }

    /** An entry of a list: what it is, and below in small letters more about it. */
    static CharSequence twoLines(String first, String second) {
        SpannableString s = new SpannableString(first + "\n" + second);
        s.setSpan(new RelativeSizeSpan(0.75f), first.length() + 1, s.length(), 0);
        return s;
    }

    /** Has Windows run, and starts a program if there is one to start. */
    @Override
    void launch(String program) {
        launch(program, null);
    }

    private void launch(String program, Runnable then) {
        Gpu.ask(this, () -> {
            if (isDestroyed() || panel == null) return;
            matchDriver();
            if (!start(program)) return;
            if (then != null) then.run();
        });
    }

    private boolean start(String program) {
        int[] size = desktopSize();
        try {
            onSize();
            if (!session.running()) {
                seen = false;
                firstFrame = 0;
                main.removeCallbacks(tooLong);
                main.postDelayed(tooLong, PATIENCE);
                handleFrom = SystemClock.uptimeMillis() + 15000;
                matchHandle();
                main.postDelayed(this::matchHandle, 15100);
            } else if (!seen && session.kernel.desktopSeen()) {
                seen();  // by another one of us
            }
            session.start(Math.max(size[0], 640), Math.max(size[1], 400), desktopDpi());
        } catch (IOException e) {
            leaveStart();
            showLost(R.string.pnt_not_started, e.getMessage(), Kernel.unfit(this) == null ? () -> launch(null) : null);
            return false;
        }
        panel.attach(session.link(), desktopDpi());
        // What is on the display already does not come again by itself.
        if (session.link().frame() != null) panel.show(session.link().frame());
        if (hasWindowFocus()) session.link().focus();
        if (program != null) session.link().start(program);
        session.external().checkAutoConnect();
        askForNotifications();
        return true;
    }

    private void leaveStart() {
        main.removeCallbacks(tooLong);
        StartView v = start;
        if (v != null) v.ready();
        start = null;
    }

    /** Once: the notification that leads back to Windows, and turns it off. */
    void askForNotifications() {
        SharedPreferences prefs = getSharedPreferences("app", MODE_PRIVATE);
        if (Build.VERSION.SDK_INT < 33 || prefs.getBoolean("asked for notifications", false)
                || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return;
        prefs.edit().putBoolean("asked for notifications", true).apply();
        requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, 2);
    }

    void onLost(String why) {
        leaveStart();
        showLost(R.string.pnt_lost_title, why, () -> launch(null));
    }

    /** Back hides the bar; without it, and unless it is for the keyboard, it leaves the app with Windows still running. */
    @Override
    public void onBackPressed() {
        if (session.running() && backIsEscape()) return;
        if (bar != null && bar.getVisibility() == View.VISIBLE) bar.setVisibility(View.GONE);
        else if (setup != null && setup.goBack()) return;
        else if (backForKeyboard()) return;
        else if (setup != null && setup.working() || session.running()) moveTaskToBack(true);
        else finish();
    }

    // ---- Files from and to other apps ----

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (panel == null) return;  // still setting up
        if (intent.getBooleanExtra("setup", false)) {
            intent.removeExtra("setup");
            showSetup(false, session.kernel.installed());
            return;
        }
        String program = program(intent);
        launch(program, () -> receive(intent));
    }

    /** A program to start: for development only, as any app could ask for it. */
    private String program(Intent intent) {
        boolean debug = (getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0;
        String alone = debug ? intent.getStringExtra("own") : null;
        if (alone != null) startActivity(ProgramActivity.starter(this, alone));
        return debug ? intent.getStringExtra("run") : null;
    }

    /** For development only: how it is on another phone, or with another version. */
    private void pretend(Intent intent) {
        if ((getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) == 0) return;
        Gpu.pretend = intent.getStringExtra("gpu");
        Updates.pretendCurrent = intent.getStringExtra("version");
    }

    private void receive(Intent intent) {
        if ((intent.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return;  // done before
        String action = String.valueOf(intent.getAction());
        List<Uri> files = new ArrayList<>();
        switch (action) {
            case Intent.ACTION_VIEW:
                if (intent.getData() != null) files.add(intent.getData());
                break;
            case Intent.ACTION_SEND: {
                Uri one = intent.getParcelableExtra(Intent.EXTRA_STREAM);
                CharSequence text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
                if (one != null) files.add(one);
                else if (text != null) {
                    session.link().clipboard(text.toString());
                    Toast.makeText(this, R.string.pnt_text_brought, Toast.LENGTH_LONG).show();
                }
                break;
            }
            case Intent.ACTION_SEND_MULTIPLE: {
                List<Uri> some = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
                if (some != null) files.addAll(some);
                break;
            }
            default:
        }
        files.removeIf(java.util.Objects::isNull);
        setIntent(new Intent());
        if (files.isEmpty()) return;
        boolean open = action.equals(Intent.ACTION_VIEW);
        String name = WindowsFiles.nameOf(this, files.get(0));
        if (!open || WindowsFiles.harmless(name)) {
            bring(files, open);
            return;
        }
        // Another app can send a program here without the user's doing.
        new AlertDialog.Builder(this).setTitle(getString(R.string.pnt_open_title, name))
                .setMessage(R.string.pnt_open_about)
                .setPositiveButton(R.string.pnt_open_button, (d, w) -> bring(files, true)).setNegativeButton(R.string.pnt_cancel, null).show();
    }

    private void bring(List<Uri> files, boolean open) {
        Link to = session.link();
        boolean driveD = session.kernel.hasDriveD();
        new Thread(() -> {
            try {
                String last = null;
                for (Uri f : files) last = WindowsFiles.bring(this, f, driveD);
                to.start("pntshell.exe\t" + (open ? "run" : "show") + "\t" + last);
            } catch (IOException e) {
                main.post(() -> Toast.makeText(this, e.getMessage(), Toast.LENGTH_LONG).show());
            }
        }, "pocketnt-files").start();
    }

    private boolean usbReceiverRegistered;
    private View usbLine;  // only while a drive is there
    private UsbOptical.Drive pendingUsbDrive;

    private final BroadcastReceiver usbReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (!UsbOptical.ACTION_PERMISSION.equals(intent.getAction())) return;
            UsbOptical.Drive drive = pendingUsbDrive;
            pendingUsbDrive = null;
            if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false) && drive != null) {
                openUsbOptical(drive);
            } else {
                Toast.makeText(MainActivity.this, R.string.pnt_usb_denied, Toast.LENGTH_SHORT).show();
            }
        }
    };

    private void connectUsbOptical() {
        List<UsbOptical.Drive> drives = UsbOptical.findDrives(this);
        if (drives.isEmpty()) {
            Toast.makeText(this, R.string.pnt_usb_none, Toast.LENGTH_LONG).show();
            return;
        }
        UsbOptical.Drive drive = drives.get(0);
        if (UsbOptical.hasPermission(this, drive)) {
            openUsbOptical(drive);
            return;
        }
        if (!usbReceiverRegistered) {
            IntentFilter filter = new IntentFilter(UsbOptical.ACTION_PERMISSION);
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(usbReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            else registerReceiver(usbReceiver, filter);
            usbReceiverRegistered = true;
        }
        pendingUsbDrive = drive;
        UsbOptical.requestPermission(this, drive);
    }

    private void openUsbOptical(UsbOptical.Drive drive) {
        new Thread(() -> {
            UsbOptical.OpenDrive opened = UsbOptical.open(this, drive);
            if (opened == null) {
                main.post(() -> Toast.makeText(this, R.string.pnt_usb_failed, Toast.LENGTH_LONG).show());
                return;
            }
            UsbOpticalBridge bridge = new UsbOpticalBridge(opened);
            try {
                boolean ready = bridge.start();
                session.kernel.setUsbBridge(bridge);
                main.post(() -> {
                    Toast.makeText(this,
                            getString(ready ? R.string.pnt_usb_connected : R.string.pnt_usb_no_disc, bridge.label()),
                            Toast.LENGTH_LONG).show();
                    if (panel == null || !session.running() || isFinishing()) return;
                    new AlertDialog.Builder(this).setTitle(R.string.pnt_bar_usb_optical).setMessage(R.string.pnt_usb_again)
                            .setPositiveButton(R.string.pnt_drive_restart, (d, w) -> {
                                session.stop();
                                launch(null);
                            }).setNegativeButton(R.string.pnt_later, null).show();
                });
            } catch (IOException e) {
                bridge.close();
                main.post(() -> Toast.makeText(this, R.string.pnt_usb_failed, Toast.LENGTH_LONG).show());
            }
        }, "pocketnt-usb-open").start();
    }

    private TextView driveScopeButton;

    private String driveScope() {
        return getSharedPreferences("app", MODE_PRIVATE).getString(WindowsFiles.PREF_DRIVE_SCOPE, WindowsFiles.SCOPE_DOWNLOADS);
    }

    private void matchDriveScope() {
        if (driveScopeButton != null) driveScopeButton.setText(WindowsFiles.SCOPE_SHARED.equals(driveScope())
                ? R.string.pnt_drive_scope_shared : R.string.pnt_drive_scope_downloads);
    }

    private void chooseDriveScope() {
        boolean shared = WindowsFiles.SCOPE_SHARED.equals(driveScope());
        new AlertDialog.Builder(this).setTitle(R.string.pnt_drive_scope_title)
                .setMessage(R.string.pnt_drive_scope_about)
                .setSingleChoiceItems(new CharSequence[] {
                        getString(R.string.pnt_drive_scope_downloads),
                        getString(R.string.pnt_drive_scope_shared)}, shared ? 1 : 0, (d, w) -> {
                    d.dismiss();
                    String chosen = w == 1 ? WindowsFiles.SCOPE_SHARED : WindowsFiles.SCOPE_DOWNLOADS;
                    if (chosen.equals(driveScope())) return;
                    new AlertDialog.Builder(this).setMessage(R.string.pnt_drive_about)
                            .setPositiveButton(R.string.pnt_drive_restart, (dd, ww) -> {
                                getSharedPreferences("app", MODE_PRIVATE).edit().putString(WindowsFiles.PREF_DRIVE_SCOPE, chosen).apply();
                                matchDriveScope();
                                restart();
                            })
                            .setNegativeButton(R.string.pnt_later, null).show();
                })
                .setNegativeButton(R.string.pnt_cancel, null).show();
    }

    private boolean askedForStorage;

    private void askForStorage() {
        new AlertDialog.Builder(this).setTitle(R.string.pnt_bar_storage)
                .setMessage(R.string.pnt_storage_about)
                .setPositiveButton(R.string.pnt_storage_allow, (d, w) -> {
                    askedForStorage = true;
                    if (Older.askForFiles(this)) return;
                    try {
                        startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                Uri.parse("package:" + getPackageName())));
                    } catch (ActivityNotFoundException e) {
                        startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                    }
                })
                .setNegativeButton(R.string.pnt_storage_not_now, null).show();
    }

    private static final int[] SCALE_PRESETS = {0, 100, 125, 150, 175, 200, 225, 250, 300};
    private static final int SCALE_STEP = 5;
    private static final String PREF_THEME = "theme";
    static final String PREF_SHAPE = "display_shape";
    static final int[][] SHAPES = {{0, 0}, {16, 9}, {16, 10}, {4, 3}};

    /** The shape of the desktop: an index into SHAPES, of which the first is the screen's own. */
    private int shape() {
        int i = displayValue(PREF_SHAPE, 0);
        return i > 0 && i < SHAPES.length ? i : 0;
    }

    /** Only here: a program in a window of Android's own fills that. */
    @Override
    protected int[] desktopSize() {
        if (savedResScale() == 0) {
            if (panel == null || panel.getWidth() <= 0 || panel.getHeight() <= 0) return new int[] {0, 0};
            return new int[] {savedCustomResW(), savedCustomResH()};
        }
        int[] all = super.desktopSize(), shape = SHAPES[shape()];
        if (all[0] <= 0 || all[1] <= 0) return all;
        // With a fixed height and the screen's own shape keep the full width and text size.
        // Opening an IME never changes the resolution of Windows.
        if (shape[0] == 0 && panel != null && panel.getHeight() > 0)
            all[1] = Math.round(all[1] * (panel.desktopHeight(typingHeight()) / (float) panel.getHeight()));
        int[] out = shaped(all[0], all[1], shape[0], shape[1]);
        return new int[] {Math.max(320, out[0]), Math.max(240, out[1])};
    }

    /** How the desktop lies: 0 on its side, 1 upright, 2 as the phone is held. */
    private int lies() {
        SharedPreferences p = getSharedPreferences("app", MODE_PRIVATE);
        return p.getInt("lies", p.getBoolean("turns", false) ? 2 : 0);  // "turns": until 0.2.8
    }

    private void turn() {
        int how = lies();
        setRequestedOrientation(how == 2 ? ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR : how == 1 ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                : ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
    }

    private TextView caption(Context ctx, int label) {
        TextView t = new TextView(ctx);
        t.setText(label);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        t.setAlpha(0.75f);
        return t;
    }

    private static final String TYPING_HEIGHT = "typing height";

    private int typingHeight() {
        return displayValue(TYPING_HEIGHT, 0);
    }

    @Override
    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        if (panel == null) return;
        panel.typingHeight(typingHeight());
        panel.post(this::onSize);
    }

    private void showDisplaySettings() {
        // A sensor turn while the dialog is open must not overwrite the other orientation.
        String profile = displayProfile();
        String orientation = getString(portrait() ? R.string.pnt_display_upright : R.string.pnt_display_landscape);
        int[] heightChoice = {typingHeight()};
        final int[] chosen = {savedDisplayScale()};
        final int autoDpi = autoDpi();
        final int autoPct = Math.round(autoDpi * 100f / 96f);

        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        Context dlgCtx = builder.getContext();

        ScrollView scroll = new ScrollView(dlgCtx);
        LinearLayout root = new LinearLayout(dlgCtx);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        root.setPadding(pad, dp(12), pad, dp(8));
        scroll.addView(root);

        TextView valueLabel = new TextView(dlgCtx);
        valueLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        root.addView(valueLabel);

        SeekBar slider = new SeekBar(dlgCtx);
        slider.setMax((MAX_SCALE_PERCENT - MIN_SCALE_PERCENT) / SCALE_STEP);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(8);
        slp.bottomMargin = dp(12);
        root.addView(slider, slp);

        root.addView(caption(dlgCtx, R.string.pnt_display_presets));

        List<TextView> chips = new ArrayList<>();
        int perRow = 3;
        LinearLayout row = null;
        for (int i = 0; i < SCALE_PRESETS.length; i++) {
            if (i % perRow == 0) {
                row = new LinearLayout(dlgCtx);
                row.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rlp.topMargin = dp(6);
                root.addView(row, rlp);
            }
            int preset = SCALE_PRESETS[i];
            TextView chip = new TextView(dlgCtx);
            chip.setText(preset == 0 ? getString(R.string.pnt_display_auto) : preset + "%");
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(dp(8), dp(8), dp(8), dp(8));
            chip.setTag(preset);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i % perRow != 0) clp.leftMargin = dp(6);
            row.addView(chip, clp);
            chips.add(chip);
        }

        final int defaultChipColor = valueLabel.getCurrentTextColor();
        final boolean[] updatingSlider = {false};
        final Runnable[] refreshResRef = {null};
        Runnable refresh = () -> {
            int pct = chosen[0];
            if (pct == 0) {
                valueLabel.setText(getString(R.string.pnt_display_scale_auto_value, autoPct, autoDpi));
            } else {
                int dpi = Math.max(96, Math.min(480, Math.round(96f * pct / 100f)));
                valueLabel.setText(getString(R.string.pnt_display_scale_custom_value, pct, dpi));
            }
            updatingSlider[0] = true;
            int sliderPct = pct == 0 ? Math.max(MIN_SCALE_PERCENT, Math.min(MAX_SCALE_PERCENT, autoPct)) : pct;
            slider.setProgress(Math.round((sliderPct - MIN_SCALE_PERCENT) / (float) SCALE_STEP));
            updatingSlider[0] = false;

            for (TextView chip : chips) {
                boolean active = ((Integer) chip.getTag()) == pct;
                GradientDrawable bg = new GradientDrawable();
                bg.setCornerRadius(dp(8));
                bg.setColor(active ? 0xFF1A73E8 : 0x26808080);
                chip.setBackground(bg);
                chip.setTextColor(active ? Color.WHITE : defaultChipColor);
            }
            if (refreshResRef[0] != null) refreshResRef[0].run();
        };

        for (TextView chip : chips) {
            chip.setOnClickListener(v -> {
                chosen[0] = (Integer) v.getTag();
                refresh.run();
            });
        }

        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (updatingSlider[0] || !fromUser) return;
                chosen[0] = MIN_SCALE_PERCENT + progress * SCALE_STEP;
                refresh.run();
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) { }

            @Override
            public void onStopTrackingTouch(SeekBar bar) { }
        });

        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(16);
        root.addView(caption(dlgCtx, R.string.pnt_display_lies), blp);
        RadioGroup ways = new RadioGroup(dlgCtx);
        int[] wayNames = {R.string.pnt_display_landscape, R.string.pnt_display_upright, R.string.pnt_display_turn};
        for (int i = 0; i < wayNames.length; i++) {
            RadioButton b = new RadioButton(dlgCtx);
            b.setId(i + 1);
            b.setText(wayNames[i]);
            ways.addView(b);
        }
        ways.check(lies() + 1);
        root.addView(ways);

        root.addView(caption(dlgCtx, R.string.pnt_display_shape), blp);
        RadioGroup shapes = new RadioGroup(dlgCtx);
        for (int i = 0; i < SHAPES.length; i++) {
            RadioButton b = new RadioButton(dlgCtx);
            b.setId(i + 1);
            b.setText(i == 0 ? getString(R.string.pnt_shape_screen) : SHAPES[i][0] + ":" + SHAPES[i][1]);
            shapes.addView(b);
        }
        shapes.check(shape() + 1);
        root.addView(shapes);

        root.addView(caption(dlgCtx, R.string.pnt_display_theme), blp);
        // Android keeps the choice, but does not tell it: so it is kept here too.
        int theme = getSharedPreferences("app", MODE_PRIVATE).getInt(PREF_THEME, UiModeManager.MODE_NIGHT_AUTO);
        RadioGroup themes = new RadioGroup(dlgCtx);
        int[] modes = {UiModeManager.MODE_NIGHT_AUTO, UiModeManager.MODE_NIGHT_NO, UiModeManager.MODE_NIGHT_YES};
        int[] modeNames = {R.string.pnt_theme_android, R.string.pnt_theme_light, R.string.pnt_theme_dark};
        for (int i = 0; i < modes.length; i++) {
            RadioButton b = new RadioButton(dlgCtx);
            b.setId(i + 1);
            b.setText(modeNames[i]);
            themes.addView(b);
            if (modes[i] == theme) themes.check(i + 1);
        }
        root.addView(themes);

        TextView resLabel = new TextView(dlgCtx);
        resLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        resLabel.setAlpha(0.75f);
        LinearLayout.LayoutParams rllp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rllp.topMargin = dp(14);
        root.addView(resLabel, rllp);

        final int[] resChosen = {savedResScale()};
        int[] resPresets = {100, 75, 50, 35, 25, 0};
        String[] resNames = {getString(R.string.pnt_display_res_native), "75%", "50%", "35%", "25%", getString(R.string.pnt_display_res_custom)};
        List<TextView> resChips = new ArrayList<>();

        LinearLayout customResRow = new LinearLayout(dlgCtx);
        customResRow.setOrientation(LinearLayout.HORIZONTAL);
        customResRow.setGravity(Gravity.CENTER_VERTICAL);
        EditText customW = new EditText(dlgCtx);
        customW.setInputType(InputType.TYPE_CLASS_NUMBER);
        customW.setText(String.valueOf(savedCustomResW()));
        customW.setHint("1280");
        customW.setGravity(Gravity.CENTER);
        TextView times = new TextView(dlgCtx);
        times.setText(" \u00D7 ");
        times.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        EditText customH = new EditText(dlgCtx);
        customH.setInputType(InputType.TYPE_CLASS_NUMBER);
        customH.setText(String.valueOf(savedCustomResH()));
        customH.setHint("720");
        customH.setGravity(Gravity.CENTER);
        customResRow.addView(customW, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        customResRow.addView(times);
        customResRow.addView(customH, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Runnable refreshRes = () -> {
            boolean ext = isExternalOutputActive() && session.external().rawWidth() > 0 && session.external().rawHeight() > 0;
            int pw = ext ? session.external().rawWidth() : ((panel != null && panel.getWidth() > 0) ? panel.getWidth() : getResources().getDisplayMetrics().widthPixels);
            int ph = ext ? session.external().rawHeight() : ((panel != null && panel.getHeight() > 0) ? panel.getHeight() : getResources().getDisplayMetrics().heightPixels);
            int rw, rh;
            if (resChosen[0] == 0) {
                int tw = savedCustomResW(), th = savedCustomResH();
                try { tw = Integer.parseInt(customW.getText().toString().trim()); } catch (Exception ignored) {}
                try { th = Integer.parseInt(customH.getText().toString().trim()); } catch (Exception ignored) {}
                rw = Math.max(320, Math.min(4096, tw));
                rh = Math.max(240, Math.min(4096, th));
            } else {
                float each = (ext || chosen[0] != 0) ? 1f : Math.max(1f, scale() * 96f / autoDpi);
                if (each < 1.2f) each = 1f;
                rw = Math.max(320, Math.min(3840, Math.round(pw / each * resChosen[0] / 100f)));
                rh = Math.max(240, Math.min(3840, Math.round(ph / each * resChosen[0] / 100f)));
                int shIdx = shapes.getCheckedRadioButtonId() - 1;
                if (!ext && shIdx == 0 && panel != null && panel.getHeight() > 0)
                    rh = Math.max(240, Math.round(rh * (panel.desktopHeight(heightChoice[0]) / (float) ph)));
                if (shIdx > 0 && shIdx < SHAPES.length) {
                    int[] sh = shaped(rw, rh, SHAPES[shIdx][0], SHAPES[shIdx][1]);
                    rw = Math.max(320, Math.min(3840, sh[0]));
                    rh = Math.max(240, Math.min(3840, sh[1]));
                }
            }
            resLabel.setText(getString(R.string.pnt_display_res_label, rw, rh));
            customResRow.setVisibility(resChosen[0] == 0 ? View.VISIBLE : View.GONE);
            for (int i = 0; i < resPresets.length; i++) {
                boolean active = resChosen[0] == resPresets[i];
                GradientDrawable bg = new GradientDrawable();
                bg.setCornerRadius(dp(8));
                bg.setColor(active ? 0xFF1A73E8 : 0x26808080);
                resChips.get(i).setBackground(bg);
                resChips.get(i).setTextColor(active ? Color.WHITE : defaultChipColor);
            }
        };

        LinearLayout resRow = null;
        for (int i = 0; i < resPresets.length; i++) {
            if (i % 3 == 0) {
                resRow = new LinearLayout(dlgCtx);
                resRow.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rrlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rrlp.topMargin = dp(6);
                root.addView(resRow, rrlp);
            }
            final int rp = resPresets[i];
            TextView rc = new TextView(dlgCtx);
            rc.setText(resNames[i]);
            rc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            rc.setGravity(Gravity.CENTER);
            rc.setPadding(dp(8), dp(8), dp(8), dp(8));
            rc.setOnClickListener(v -> {
                resChosen[0] = rp;
                refreshRes.run();
            });
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i % 3 > 0) clp.leftMargin = dp(6);
            resRow.addView(rc, clp);
            resChips.add(rc);
        }
        LinearLayout.LayoutParams crlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        crlp.topMargin = dp(8);
        root.addView(customResRow, crlp);
        refreshResRef[0] = refreshRes;
        TextWatcher resWatcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence cs, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence cs, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable e) { refreshRes.run(); }
        };
        customW.addTextChangedListener(resWatcher);
        customH.addTextChangedListener(resWatcher);
        shapes.setOnCheckedChangeListener((g, id) -> refreshRes.run());
        refreshRes.run();

        CheckBox smoothBox = new CheckBox(dlgCtx);
        smoothBox.setText(R.string.pnt_display_smooth_zoom);
        smoothBox.setChecked(savedSmoothZoom());
        root.addView(smoothBox, blp);

        TextView smoothNote = new TextView(dlgCtx);
        smoothNote.setText(R.string.pnt_display_smooth_zoom_about);
        smoothNote.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        smoothNote.setAlpha(0.75f);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nlp.topMargin = dp(4);
        root.addView(smoothNote, nlp);

        CheckBox stretchBox = new CheckBox(dlgCtx);
        stretchBox.setText(R.string.pnt_display_stretch);
        stretchBox.setChecked(savedStretch());
        root.addView(stretchBox, blp);

        TextView stretchNote = new TextView(dlgCtx);
        stretchNote.setText(R.string.pnt_display_stretch_about);
        stretchNote.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        stretchNote.setAlpha(0.75f);
        root.addView(stretchNote, nlp);

        CheckBox zoomBox = new CheckBox(dlgCtx);
        zoomBox.setText(R.string.pnt_display_zoom);
        zoomBox.setChecked(savedZoom());

        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = dp(12);
        root.addView(zoomBox, tlp);

        CheckBox threeFingerMenuBox = new CheckBox(dlgCtx);
        threeFingerMenuBox.setText(R.string.pnt_display_three_finger_menu);
        threeFingerMenuBox.setChecked(savedThreeFingerMenu());
        root.addView(threeFingerMenuBox, tlp);

        CheckBox clearBox = new CheckBox(dlgCtx);
        clearBox.setText(R.string.pnt_display_clear);
        clearBox.setChecked(staysClear());
        root.addView(clearBox, tlp);

        CheckBox fit = new CheckBox(dlgCtx);
        fit.setText(R.string.pnt_typing_fit);
        fit.setChecked(typingHeight() > 0);
        root.addView(fit, 0, tlp);
        TextView heightLabel = caption(dlgCtx, R.string.pnt_typing_auto);
        root.addView(heightLabel, 1);
        SeekBar height = new SeekBar(dlgCtx);
        height.setMin(20);
        height.setMax(100);
        height.setProgress(fit.isChecked() ? typingHeight() : 100);
        height.setContentDescription(getString(R.string.pnt_typing_fit));
        root.addView(height, 2, slp);
        Runnable heightChanged = () -> {
            heightChoice[0] = fit.isChecked() ? height.getProgress() : 0;
            refreshRes.run();
            height.setEnabled(fit.isChecked());
            heightLabel.setText(!portrait() && heightChoice[0] == 100
                    ? getString(R.string.pnt_typing_overlay)
                    : !fit.isChecked() ? getString(R.string.pnt_typing_pan)
                    : height.getProgress() == 100 ? getString(R.string.pnt_typing_auto)
                    : getString(R.string.pnt_typing_percent, height.getProgress()));
        };
        height.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar b, int value, boolean user) { heightChanged.run(); }
            public void onStartTrackingTouch(SeekBar b) {}
            public void onStopTrackingTouch(SeekBar b) {}
        });
        fit.setOnCheckedChangeListener((button, on) -> heightChanged.run());
        heightChanged.run();

        CheckBox autoExternalBox = new CheckBox(dlgCtx);
        autoExternalBox.setText(R.string.pnt_display_external_auto);
        autoExternalBox.setChecked(ExternalOutput.isAutoEnabled(this));
        root.addView(autoExternalBox, tlp);

        TextView autoExternalNote = new TextView(dlgCtx);
        autoExternalNote.setText(R.string.pnt_display_external_auto_about);
        autoExternalNote.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        autoExternalNote.setAlpha(0.75f);
        root.addView(autoExternalNote, nlp);

        CheckBox fillExternalBox = new CheckBox(dlgCtx);
        fillExternalBox.setText(R.string.pnt_display_external_fill);
        fillExternalBox.setChecked(ExternalOutput.isFillEnabled(this));
        root.addView(fillExternalBox, tlp);

        TextView fillExternalNote = new TextView(dlgCtx);
        fillExternalNote.setText(R.string.pnt_display_external_fill_about);
        fillExternalNote.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        fillExternalNote.setAlpha(0.75f);
        root.addView(fillExternalNote, nlp);

        TextView gpu = new TextView(dlgCtx);
        gpu.setText(Gpu.unfit() ? getString(R.string.pnt_display_no_gpu) : getString(R.string.pnt_display_gpu, Gpu.name()));
        gpu.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        root.addView(gpu, blp);

        refresh.run();

        builder
                .setTitle(getString(R.string.pnt_bar_display) + " · " + orientation)
                .setView(scroll)
                .setPositiveButton(R.string.pnt_display_apply, (d, w) -> {
                    boolean smooth = smoothBox.isChecked();
                    int cw = savedCustomResW(), ch = savedCustomResH();
                    try { cw = Math.max(320, Math.min(4096, Integer.parseInt(customW.getText().toString().trim()))); } catch (Exception ignored) {}
                    try { ch = Math.max(240, Math.min(4096, Integer.parseInt(customH.getText().toString().trim()))); } catch (Exception ignored) {}
                    int mode = modes[themes.getCheckedRadioButtonId() - 1];
                    getSharedPreferences("app", MODE_PRIVATE).edit()
                            .putInt(PREF_DISPLAY_SCALE, chosen[0])
                            .putInt(profile + PREF_RES_SCALE, resChosen[0])
                            .putInt(profile + PREF_RES_W, cw)
                            .putInt(profile + PREF_RES_H, ch)
                            .putBoolean(PREF_SMOOTH_ZOOM, smooth)
                            .putBoolean("display_stretch", stretchBox.isChecked())
                            .putInt(PREF_THEME, mode)
                            .putInt(profile + PREF_SHAPE, shapes.getCheckedRadioButtonId() - 1)
                            .putBoolean(PREF_ZOOM, zoomBox.isChecked())
                            .putBoolean(PREF_THREE_FINGER_MENU, threeFingerMenuBox.isChecked())
                            .putInt("lies", ways.getCheckedRadioButtonId() - 1)
                            .putInt(profile + TYPING_HEIGHT, heightChoice[0])
                            .putBoolean("stay clear", clearBox.isChecked())
                            .apply();
                    boolean autoExt = autoExternalBox.isChecked();
                    ExternalOutput.setAutoEnabled(this, autoExt);
                    ExternalOutput.setFillEnabled(this, fillExternalBox.isChecked());
                    Older.theme(MainActivity.this, mode);
                    if (panel != null) panel.typingHeight(typingHeight());
                    if (panel != null) panel.setSmoothWhenZoomed(smooth);
                    if (panel != null) panel.setZoomable(savedZoom());
                    if (panel != null) panel.setThreeFingerMenu(savedThreeFingerMenu());
                    if (panel != null) panel.setStretched(savedStretch());
                    session.external().syncSettings();
                    turn();
                    if (panel != null) keepClear(panel.getRootWindowInsets());
                    if (autoExt && !session.external().isActive()) {
                        session.external().checkAutoConnect();
                    }
                    onSize();  // the shape or external resolution
                })
                .setNegativeButton(R.string.pnt_cancel, null)
                .show();
    }
}
