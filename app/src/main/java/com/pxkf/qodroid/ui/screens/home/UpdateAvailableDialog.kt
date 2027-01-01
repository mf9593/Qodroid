package com.pxkf.qodroid.ui.screens.home

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.pxkf.qodroid.BuildConfig
import com.pxkf.qodroid.R
import com.pxkf.qodroid.data.repository.UpdateInfo

/**
 * App-wide "update available" dialog.
 *
 * Hosted above the NavHost so an automatic startup check or a manual About-page
 * check opens the same dialog on whichever page the user is currently viewing,
 * instead of living inside one destination's composition.
 */
@Composable
fun UpdateAvailableDialog(
    info: UpdateInfo?,
    onDismiss: () -> Unit,
) {
    info ?: return
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.SystemUpdate, contentDescription = stringResource(R.string.update_available)) },
        title = { Text(stringResource(R.string.update_available)) },
        text = { Text(stringResource(R.string.version_available, info.latestVersion, BuildConfig.VERSION_NAME)) },
        confirmButton = {
            TextButton(onClick = {
                // Guard against ActivityNotFoundException (no browser) or a
                // blank/malformed releaseUrl from the remote JSON source.
                // Surface a toast on failure so the tap isn't a silent no-op.
                runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(info.releaseUrl)))
                }.onFailure {
                    Toast.makeText(
                        context,
                        context.getString(R.string.update_open_failed),
                        Toast.LENGTH_LONG,
                    ).show()
                }
                onDismiss()
            }) { Text(stringResource(R.string.download)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.later)) }
        },
    )
}
