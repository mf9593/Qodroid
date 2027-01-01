package com.pocketnt.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;

import java.util.ArrayList;
import java.util.List;

/**
 * What helps where Android ends Windows. Since Android 12 it allows some 32 processes besides the apps' own ones, for all apps
 * together, and ends those above that. From 14 on there is a switch for it in the developer options, which are hidden until
 * somebody asks for them. Makers of phones have limits of their own, for the battery's sake. All of it is the user's to change:
 * this opens the right page and says what to look for there.
 */
final class Kept {
    private static final String MORE = "https://pocketnt.com/docs/use#when-android-ends-windows";

    private Kept() { }

    static void show(Activity a) {
        List<CharSequence> names = new ArrayList<>();
        List<Runnable> does = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 34) {
            boolean hidden = Settings.Global.getInt(a.getContentResolver(), Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 0;
            if (hidden) {
                names.add(MainActivity.twoLines(a.getString(R.string.pnt_kept_phone), a.getString(R.string.pnt_kept_phone_about)));
                does.add(() -> open(a, new Intent(Settings.ACTION_DEVICE_INFO_SETTINGS)));
            }
            names.add(MainActivity.twoLines(a.getString(R.string.pnt_kept_developer), a.getString(R.string.pnt_kept_developer_about)));
            does.add(() -> {
                Intent i = new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS);
                Bundle at = new Bundle();  // Android's own Settings app goes to the switch and lights it up
                at.putString(":settings:fragment_args_key", "disable_phantom_process_monitor");
                i.putExtra(":settings:show_fragment_args", at).putExtra(":settings:fragment_args_key", "disable_phantom_process_monitor");
                open(a, i);
            });
        }
        names.add(MainActivity.twoLines(a.getString(R.string.pnt_kept_battery), a.getString(R.string.pnt_kept_battery_about)));
        does.add(() -> open(a, new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", a.getPackageName(), null))));
        names.add(a.getString(R.string.pnt_kept_more));
        does.add(() -> Help.open(a, MORE));
        AlertDialog d = new AlertDialog.Builder(a).setTitle(R.string.pnt_kept_title)
                .setItems(names.toArray(new CharSequence[0]), null)
                .setNegativeButton(R.string.pnt_close, null).show();
        // It stays while the user goes to the settings and back: there may be a second step.
        d.getListView().setOnItemClickListener((list, v, i, id) -> does.get(i).run());
    }

    private static void open(Activity a, Intent i) {
        try {
            a.startActivity(i);
        } catch (ActivityNotFoundException | SecurityException e) {
            Help.open(a, MORE);
        }
    }
}
