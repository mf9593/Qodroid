package com.pocketnt.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.view.Gravity;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** What this app is, and which version of it. */
final class About {
    private static final String SITE = "https://pocketnt.com", SOURCE = "https://github.com/everettjf/PocketNT";

    private About() { }

    static String version(Activity a) {
        return a.getString(R.string.pnt_about_version, Updates.version(a));
    }

    static void show(Activity a) {
        AlertDialog.Builder b = new AlertDialog.Builder(a);
        CharSequence[] names = {a.getString(R.string.pnt_about_site), a.getString(R.string.pnt_about_source),
                a.getString(R.string.pnt_about_license)};
        b.setCustomTitle(head(a, b)).setItems(names, (d, i) -> {
            Help.open(a, i == 0 ? SITE : i == 1 ? SOURCE : SOURCE + "/blob/main/LICENSE");
        }).setNegativeButton(R.string.pnt_close, null).show();
    }

    private static LinearLayout head(Activity a, AlertDialog.Builder b) {
        float dp = a.getResources().getDisplayMetrics().density;
        ImageView icon = new ImageView(b.getContext());
        icon.setImageDrawable(a.getApplicationInfo().loadIcon(a.getPackageManager()));
        TextView name = new TextView(b.getContext());
        name.setText(R.string.pnt_app_name);
        name.setTextSize(20);
        name.setTypeface(name.getTypeface(), Typeface.BOLD);
        name.setTextColor(a.getColor(R.color.ink));
        TextView version = new TextView(b.getContext());
        version.setText(a.getString(R.string.pnt_about_build, version(a), build(a)));
        version.setTextSize(14);
        version.setTextColor(a.getColor(R.color.faint));
        LinearLayout words = new LinearLayout(b.getContext());
        words.setOrientation(LinearLayout.VERTICAL);
        words.addView(name);
        words.addView(version);
        LinearLayout head = new LinearLayout(b.getContext());
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(Math.round(24 * dp), Math.round(20 * dp), Math.round(24 * dp), Math.round(8 * dp));
        head.addView(icon, new LinearLayout.LayoutParams(Math.round(52 * dp), Math.round(52 * dp)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
        lp.setMarginStart(Math.round(16 * dp));
        head.addView(words, lp);
        return head;
    }

    private static long build(Activity a) {
        try {
            return a.getPackageManager().getPackageInfo(a.getPackageName(), 0).getLongVersionCode();
        } catch (PackageManager.NameNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }
}
