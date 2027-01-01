package com.pocketnt.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/** Where users find the project and each other. */
final class Help {
    private static final String DISCORD = "https://discord.gg/GJquA7AbEs";
    private static final String TELEGRAM = "https://t.me/pocketnt";

    private Help() { }

    static void show(Activity a) {
        List<CharSequence> names = new ArrayList<>();
        List<Runnable> does = new ArrayList<>();
        names.add(a.getString(R.string.pnt_help_report));
        does.add(() -> Report.show(a));
        if (Gpu.fits()) {
            boolean off = Gpu.unwanted(a);
            names.add(a.getString(off ? R.string.pnt_gpu_on : R.string.pnt_gpu_off));
            does.add(() -> {
                Gpu.want(a, off);
                Toast.makeText(a, R.string.pnt_gpu_next_start, Toast.LENGTH_LONG).show();
            });
        }
        names.add(a.getString(R.string.pnt_kept_title));
        does.add(() -> Kept.show(a));
        names.add(a.getString(R.string.pnt_help_discord));
        does.add(() -> open(a, DISCORD));
        names.add(a.getString(R.string.pnt_help_telegram));
        does.add(() -> open(a, TELEGRAM));
        names.add(a.getString(R.string.pnt_about));
        does.add(() -> About.show(a));
        new AlertDialog.Builder(a).setTitle(R.string.pnt_help)
                .setItems(names.toArray(new CharSequence[0]), (d, i) -> does.get(i).run())
                .setNegativeButton(R.string.pnt_close, null).show();
    }

    /** Opens a web page in the browser, or the app that has it. False if there is none. */
    static boolean open(Activity a, String page) {
        try {
            a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(page)));
            return true;
        } catch (RuntimeException e) {
            Toast.makeText(a, a.getString(R.string.pnt_error_no_browser, page), Toast.LENGTH_LONG).show();
            return false;
        }
    }

    /** Opens the page in the browser, also if another app takes the site's addresses: GitHub's has no forms once there is a title. */
    static boolean browse(Activity a, String page) {
        try {
            Intent browser = new Intent(Intent.ACTION_VIEW, Uri.fromParts("https", "", null)).addCategory(Intent.CATEGORY_BROWSABLE);
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(page));
            i.setSelector(browser);
            a.startActivity(i);
            return true;
        } catch (RuntimeException e) {  // a Huawei phone without one that fits throws an AndroidRuntimeException
            return open(a, page);
        }
    }
}
