package com.pocketnt.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Build;
import android.os.Bundle;

/**
 * All there is of the app before Android 10. An app that asks for a newer Android cannot be installed, and what Android says
 * then is "There was a problem parsing the package", which tells nobody what is wrong. So it can be installed, and says it.
 * Nothing else of the app is used there: this has to do with what Android 8 has.
 */
public final class OldAndroid extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        new AlertDialog.Builder(this).setTitle(R.string.pnt_old_title).setMessage(getString(R.string.pnt_old_about, Build.VERSION.RELEASE))
                .setPositiveButton(R.string.pnt_close, null)
                .setOnDismissListener(d -> finish()).show();
    }
}
