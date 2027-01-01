package com.pxkf.qodroid.ui.screens.terminal

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.pxkf.qodroid.R
import com.pxkf.qodroid.pocketnt.PocketNTHost
import com.pxkf.qodroid.ui.components.PodroidGhostButton
import com.pxkf.qodroid.ui.components.PodroidPrimaryButton
import com.pxkf.qodroid.ui.components.PodroidStatus
import com.pxkf.qodroid.ui.components.PodroidStatusColors
import com.pxkf.qodroid.ui.theme.PodroidTokens

/**
 * Win Desktop (PocketNT) pane of the terminal page.
 *
 * Mirrors WindowsBootScreen's role for the embedded NT runtime: it reports
 * readiness and puts the launch action ("Open Win Desktop") in the pane
 * itself, so the terminal tab's primary action points at PocketNT instead of
 * starting the QEMU/AVF VM when Win Desktop is the selected boot profile.
 */
@Composable
fun PocketNTBootScreen(
    onNavigateToDetails: () -> Unit = {},
) {
    val context = LocalContext.current
    // Re-read filesystem checks on resume so returning from PocketNT setup
    // flips "setup needed" to "ready" without leaving the terminal tab.
    var refresh by remember { mutableIntStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refresh++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val unsupported = remember(refresh) { PocketNTHost.unsupportedReason(context) }
    val installed = remember(refresh) { PocketNTHost.rootfsInstalled(context) }

    val statusLabel = when {
        unsupported != null -> stringResource(R.string.pocketnt_status_unsupported)
        installed -> stringResource(R.string.pocketnt_status_ready)
        else -> stringResource(R.string.pocketnt_status_setup)
    }
    val statusColor = when {
        unsupported != null -> MaterialTheme.colorScheme.error
        installed -> PodroidStatusColors.Running
        else -> PodroidStatusColors.Starting
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
    ) {
        PodroidStatus(label = statusLabel, dotColor = statusColor)
        Spacer(Modifier.height(PodroidTokens.Spacing.MD))
        Text(
            text = stringResource(R.string.pocketnt_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (unsupported != null) {
            Spacer(Modifier.height(PodroidTokens.Spacing.SM))
            Text(
                text = unsupported,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        Spacer(Modifier.height(PodroidTokens.Spacing.MD))
        PodroidPrimaryButton(
            text = stringResource(R.string.pocketnt_open),
            onClick = { PocketNTHost.launch(context) },
            enabled = unsupported == null,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(PodroidTokens.Spacing.SM))
        PodroidGhostButton(
            text = stringResource(R.string.pocketnt_home_details),
            onClick = onNavigateToDetails,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(PodroidTokens.Spacing.MD))
        Text(
            text = stringResource(R.string.pocketnt_notes),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
