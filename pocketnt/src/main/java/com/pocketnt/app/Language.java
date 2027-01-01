package com.pocketnt.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.LocaleConfig;
import android.app.LocaleManager;
import android.content.Context;
import android.content.res.Configuration;
import android.os.Build;
import android.os.LocaleList;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;

/**
 * The language of the app, which need not be the phone's, nor that of Windows. Android keeps the choice and has the same
 * one in its settings, from Android 13 on; before, the app follows the phone.
 */
final class Language {
    private Language() { }

    static boolean canChoose() {
        return Build.VERSION.SDK_INT >= 33;
    }

    /** Asks for one of those in xml/locales_config.xml. */
    static void choose(Activity a) {
        LocaleManager m = a.getSystemService(LocaleManager.class);
        LocaleList known = new LocaleConfig(a).getSupportedLocales(), chosen = m.getApplicationLocales();
        TreeMap<String, Locale> all = new TreeMap<>();  // by their names in themselves; Android has them in no order
        for (int i = 0; known != null && i < known.size(); i++) {
            Configuration c = new Configuration();
            c.setLocales(new LocaleList(known.get(i)));
            all.put(a.createConfigurationContext(c).getString(R.string.pnt_language_name), known.get(i));
        }
        List<String> names = new ArrayList<>(all.keySet());
        int now = 0;
        for (int i = 0; i < names.size() && !chosen.isEmpty(); i++)
            if (same(all.get(names.get(i)), chosen.get(0))) now = i + 1;
        names.add(0, a.getString(R.string.pnt_language_phone));
        new AlertDialog.Builder(a).setTitle(a.getString(R.string.pnt_language_sign, a.getString(R.string.pnt_language_app)))
                .setSingleChoiceItems(names.toArray(new String[0]), now, (d, i) -> {
                    d.dismiss();
                    m.setApplicationLocales(i == 0 ? LocaleList.getEmptyLocaleList() : new LocaleList(all.get(names.get(i))));
                })
                .setNegativeButton(R.string.pnt_cancel, null).show();
    }

    /** Chinese is two of our languages, one for each way to write it; of the others the country does not matter. */
    private static boolean same(Locale ours, Locale chosen) {
        return ours.getLanguage().equals(chosen.getLanguage())
                && (ours.getScript().isEmpty() || ours.getScript().equals(script(chosen)));
    }

    /** Hant or Hans for Chinese, also where only the country says so. */
    static String script(Locale l) {
        if (!l.getScript().isEmpty() || !l.getLanguage().equals("zh")) return l.getScript();
        return Arrays.asList("TW", "HK", "MO").contains(l.getCountry()) ? "Hant" : "Hans";
    }

    /** What a notification that is there says does not change by itself. */
    static void changed(Context ctx, Session session) {
        if (session.running()) SessionService.start(ctx.getApplicationContext());
    }
}
