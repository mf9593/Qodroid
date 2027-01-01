package com.pxkf.qodroid.ui.screens.pocketnt

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import com.pxkf.qodroid.ui.components.PodroidListRow
import com.pxkf.qodroid.ui.components.PodroidPrimaryButton
import com.pxkf.qodroid.ui.components.PodroidSectionLabel
import com.pxkf.qodroid.ui.components.PodroidTopBar
import com.pxkf.qodroid.ui.theme.PodroidTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Qodroid entry screen for the embedded PocketNT engine (Windows programs
 * without a full VM). It reports the hard requirements and the state of the
 * Windows image/rootfs, then opens PocketNT's own setup/desktop activity.
 */
@Composable
fun PocketNTScreen(onNavigateBack: () -> Unit) {
    val context = LocalContext.current
    // Re-read filesystem checks whenever the screen resumes (returning from
    // PocketNT setup after an install must flip "not installed" to "installed").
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
    val images = remember(refresh) { PocketNTHost.existingImages() }
    val ieInstalled = remember(refresh) { PocketNTHost.internetExplorerInstalled(context) }

    val scope = rememberCoroutineScope()
    var featureRunning by remember { mutableStateOf(false) }
    var featureOkay by remember { mutableStateOf(true) }
    var featureMessage by remember { mutableStateOf<String?>(null) }

    Scaffold(
        contentWindowInsets = ScaffoldDefaults.contentWindowInsets,
        topBar = {
            PodroidTopBar(
                title = stringResource(R.string.pocketnt_title),
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.back),
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(
                    horizontal = PodroidTokens.Spacing.MD,
                    vertical = PodroidTokens.Spacing.SM,
                ),
            verticalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.SM),
        ) {
            Text(
                text = stringResource(R.string.pocketnt_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            PodroidSectionLabel(stringResource(R.string.pocketnt_compat_section))
            PodroidListRow(
                label = stringResource(R.string.pocketnt_compat_label),
                value = if (unsupported == null) {
                    stringResource(R.string.pocketnt_compat_ok)
                } else {
                    stringResource(R.string.pocketnt_compat_failed)
                },
                divider = false,
            )
            if (unsupported != null) {
                Text(
                    text = unsupported,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = PodroidTokens.Spacing.XS),
                )
            }

            PodroidSectionLabel(stringResource(R.string.pocketnt_image_section))
            if (images.isEmpty()) {
                Text(
                    text = stringResource(R.string.pocketnt_image_none),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = PodroidTokens.Spacing.XS),
                )
            } else {
                images.forEach { file ->
                    val gb = file.length() / 1_000_000_000.0
                    PodroidListRow(
                        label = file.name,
                        value = String.format(java.util.Locale.ROOT, "%.1f GB", gb),
                        valueMaxLines = 1,
                    )
                }
            }
            Text(
                text = stringResource(R.string.pocketnt_image_rule),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = PodroidTokens.Spacing.XS),
            )

            PodroidSectionLabel(stringResource(R.string.pocketnt_rootfs_section))
            PodroidListRow(
                label = stringResource(R.string.pocketnt_rootfs_label),
                value = if (installed) {
                    stringResource(R.string.pocketnt_rootfs_installed)
                } else {
                    stringResource(R.string.pocketnt_rootfs_missing)
                },
                divider = false,
            )

            PodroidSectionLabel(stringResource(R.string.pocketnt_custom_section))
            PodroidListRow(
                label = stringResource(R.string.pocketnt_custom_ie_label),
                value = if (ieInstalled) {
                    stringResource(R.string.pocketnt_custom_loaded)
                } else {
                    stringResource(R.string.pocketnt_custom_not_loaded)
                },
                divider = false,
            )
            Text(
                text = stringResource(R.string.pocketnt_custom_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = PodroidTokens.Spacing.XS),
            )
            PodroidGhostButton(
                text = when {
                    featureRunning -> stringResource(R.string.pocketnt_custom_loading)
                    ieInstalled -> stringResource(R.string.pocketnt_custom_reload_ie)
                    else -> stringResource(R.string.pocketnt_custom_load_ie)
                },
                onClick = {
                    scope.launch {
                        featureRunning = true
                        featureMessage = null
                        val result = withContext(Dispatchers.IO) {
                            PocketNTHost.loadInternetExplorer(context)
                        }
                        featureRunning = false
                        featureOkay = result.ok
                        if (result.ok) {
                            refresh++
                            featureMessage = result.detail
                                ?: context.getString(R.string.pocketnt_custom_ie_ok)
                        } else {
                            featureMessage = context.getString(
                                R.string.pocketnt_custom_ie_fail,
                                result.detail ?: "",
                            )
                        }
                    }
                },
                enabled = unsupported == null && installed && !featureRunning,
            )
            if (featureMessage != null) {
                Text(
                    text = featureMessage.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (featureOkay) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = PodroidTokens.Spacing.XS),
                )
            }

            Spacer(Modifier.height(PodroidTokens.Spacing.XS))
            PodroidPrimaryButton(
                text = stringResource(R.string.pocketnt_open),
                onClick = { PocketNTHost.launch(context) },
                enabled = unsupported == null,
            )
            Spacer(Modifier.height(PodroidTokens.Spacing.XS))
            PodroidGhostButton(
                text = stringResource(R.string.pocketnt_choose_image),
                onClick = { PocketNTHost.launchSetup(context) },
                enabled = unsupported == null,
            )
            Text(
                text = stringResource(R.string.pocketnt_notes),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = PodroidTokens.Spacing.XS),
            )
            Spacer(Modifier.height(PodroidTokens.Spacing.LG))
        }
    }
}
