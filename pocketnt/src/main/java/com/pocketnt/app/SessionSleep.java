package com.pocketnt.app;

import android.app.AlarmManager;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

/** Main thread only. The desktop and the separate program activities share one power state. */
final class SessionSleep {
    private static final String DELAY = "sleep after seconds";
    private static final int[] SECONDS = {0, 3, 30, 60, 300, 600, 1800};
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Context app;
    private final Session session;
    private final SharedPreferences prefs;
    private final Runnable timeout = this::onTimeout;
    private final AlarmManager alarms;
    private final PendingIntent alarm;
    private long deadline;
    private boolean asleep, requested;

    SessionSleep(Context app, Session session) {
        this.app = app;
        this.session = session;
        alarms = app.getSystemService(AlarmManager.class);
        Intent intent = new Intent(app, SessionService.class).setAction(SessionService.SLEEP_TIMEOUT);
        alarm = PendingIntent.getService(app, 4, intent, PendingIntent.FLAG_IMMUTABLE);
        prefs = app.getSharedPreferences("app", Context.MODE_PRIVATE);
    }

    boolean asleep() {
        return asleep;
    }

    boolean pending() {
        return deadline != 0;
    }

    private int delay() {
        return prefs.getInt(DELAY, 0);
    }

    boolean keep() {
        return asleep || requested || delay() > 0;
    }

    private void cancel() {
        if (deadline == 0) return;
        deadline = 0;
        main.removeCallbacks(timeout);
        alarms.cancel(alarm);
    }

    void onTimeout() {
        // A delivery already in flight may refer to an earlier trip to the background.
        if (deadline != 0 && SystemClock.elapsedRealtime() >= deadline) sleep(false);
    }

    void ended() {
        cancel();
        asleep = requested = false;
    }

    void visibilityChanged() {
        if (!session.running()) return;
        if (session.visiblePanel() != null || session.external().isActive()) {
            if (pending()) {
                cancel();
                refresh();
            }
            requested = false;
            if (asleep) setAsleep(false);
        } else if (!asleep) {
            if (requested) sleep(true);
            else if (delay() > 0 && deadline == 0) {
                long wait = 1000L * delay();
                deadline = SystemClock.elapsedRealtime() + wait;
                main.postDelayed(timeout, wait);
                // Some phones freeze even foreground services. Give Android a
                // second way to deliver the timeout, without waking the phone.
                try {
                    alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME, deadline, alarm);
                } catch (SecurityException e) {
                    Log.i(Kernel.TAG, "sleep timer limited", e);
                }
                refresh();
            }
        }
    }

    void request() {
        if (!session.running() || asleep) return;
        PanelActivity visible = session.visiblePanel();
        if (session.external().isActive() || (visible != null && session.anotherVisible(visible))) {
            Toast.makeText(app, R.string.pnt_sleep_visible, Toast.LENGTH_LONG).show();
            return;
        }
        if (visible == null) {
            sleep(true);
            return;
        }
        // Let the activity release held keys and hide the display before stopping the guest.
        requested = true;
        if (!visible.moveTaskToBack(true)) {
            requested = false;
            Toast.makeText(app, R.string.pnt_sleep_visible, Toast.LENGTH_LONG).show();
        }
    }

    private void sleep(boolean manual) {
        requested = false;
        if (!session.running() || asleep || session.visiblePanel() != null || session.external().isActive()) return;
        if (!manual && delay() == 0) return;
        cancel();
        setAsleep(true);
    }

    private void setAsleep(boolean on) {
        if (!session.link().signalGroup(on)) {
            Toast.makeText(app, R.string.pnt_sleep_failed, Toast.LENGTH_LONG).show();
            return;
        }
        asleep = on;
        Log.i(Kernel.TAG, on ? "Windows sleeping" : "Windows resumed");
        refresh();
    }

    private void refresh() {
        SessionService service = SessionService.instance();
        if (service != null) service.refresh();
    }

    void show(PanelActivity a) {
        String[] options = new String[SECONDS.length];
        int selected = 0;
        for (int i = 0; i < SECONDS.length; ++i) {
            int s = SECONDS[i];
            options[i] = s == 0 ? a.getString(R.string.pnt_sleep_never) :
                    s < 60 ? a.getString(R.string.pnt_sleep_seconds, s) :
                    s == 60 ? a.getString(R.string.pnt_sleep_minute) : a.getString(R.string.pnt_sleep_minutes, s / 60);
            if (s == delay()) selected = i;
        }
        ScrollView scroll = new ScrollView(a);
        LinearLayout body = new LinearLayout(a);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(a.dp(24), a.dp(12), a.dp(24), a.dp(8));
        scroll.addView(body);
        Spinner delay = new Spinner(a, Spinner.MODE_DIALOG);
        delay.setPrompt(a.getString(R.string.pnt_sleep_title));
        ArrayAdapter<String> entries = new ArrayAdapter<>(a, android.R.layout.simple_spinner_item, options);
        entries.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        delay.setAdapter(entries);
        delay.setSelection(selected);
        body.addView(delay, -1, a.dp(48));
        TextView explanation = new TextView(a);
        explanation.setPadding(0, a.dp(8), 0, 0);
        explanation.setText(R.string.pnt_sleep_about);
        if (!a.getSystemService(NotificationManager.class).areNotificationsEnabled())
            explanation.append("\n\n" + a.getString(R.string.pnt_sleep_no_notification));
        body.addView(explanation);
        Runnable apply = () -> {
            prefs.edit().putInt(DELAY, SECONDS[delay.getSelectedItemPosition()]).apply();
            visibilityChanged();
        };
        new AlertDialog.Builder(a).setTitle(R.string.pnt_sleep_title)
                .setView(scroll)
                .setPositiveButton(android.R.string.ok, (d, w) -> apply.run())
                .setNegativeButton(android.R.string.cancel, null)
                .setNeutralButton(R.string.pnt_sleep_now, (d, w) -> {
                    apply.run();
                    request();
                }).show();
    }
}
