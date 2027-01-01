package com.pxkf.qodroid.ui.screens.home

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.DialogProperties
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.pxkf.qodroid.BuildConfig
import com.pxkf.qodroid.R
import com.pxkf.qodroid.ui.components.PodroidGhostButton
import com.pxkf.qodroid.ui.components.PodroidTopBar
import com.pxkf.qodroid.ui.theme.PodroidTokens
import java.io.File
import com.pxkf.qodroid.ui.components.PodroidListRow
import com.pxkf.qodroid.ui.components.PodroidSectionLabel

/**
 * About page (pager page 5): app version, link to the official site, a manual
 * update check (reusing HomeViewModel's update channel so the same dialog /
 * dismissal semantics apply), and a feature list.
 */
@Composable
fun AboutScreen(
    onCheckUpdates: () -> Unit,
    onNavigateBack: () -> Unit = {},
    onNavigateToChangelog: () -> Unit = {},
    onNavigateToDocs: () -> Unit = {},
    updateInfo: com.pxkf.qodroid.data.repository.UpdateInfo? = null,
    updateNotice: Int? = null,
    onDismissUpdate: () -> Unit = {},
    onConsumeUpdateNotice: () -> Unit = {},
) {
    val context = LocalContext.current
    var licenseAsset by remember { mutableStateOf<String?>(null) }

    // Manual update-check feedback lives on this page, not on Home: a tap on
    // "Check for updates" here must answer here. New version -> dialog; already
    // latest or failed -> toast.
    updateNotice?.let { res ->
        android.widget.Toast.makeText(context, res, android.widget.Toast.LENGTH_LONG).show()
        onConsumeUpdateNotice()
    }

    updateInfo?.let { info ->
        AlertDialog(
            onDismissRequest = onDismissUpdate,
            icon  = { Icon(Icons.Default.SystemUpdate, contentDescription = stringResource(R.string.update_available)) },
            title = { Text(stringResource(R.string.update_available)) },
            text  = { Text(stringResource(R.string.version_available, info.latestVersion, BuildConfig.VERSION_NAME)) },
            confirmButton = {
                TextButton(onClick = {
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(info.releaseUrl)))
                    }.onFailure {
                        android.widget.Toast.makeText(
                            context,
                            context.getString(R.string.update_open_failed),
                            android.widget.Toast.LENGTH_LONG,
                        ).show()
                    }
                    onDismissUpdate()
                }) { Text(stringResource(R.string.download)) }
            },
            dismissButton = {
                TextButton(onClick = onDismissUpdate) { Text(stringResource(R.string.later)) }
            },
        )
    }

    licenseAsset?.let { asset ->
        LicenseDialog(
            title = stringResource(
                if (asset == POCKETNT_LICENSE_ASSET) R.string.about_opensource_pocketnt_license_title
                else R.string.about_opensource_license_title,
            ),
            assetName = asset,
            onClose = { licenseAsset = null },
        )
    }


    // Second-level destination, so it carries its own bar and back affordance
    // (it used to be a pager page with no bar of its own, which is only correct
    // for a host that draws one).
    Scaffold(
        topBar = {
            PodroidTopBar(
                title = stringResource(R.string.about_title),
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
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(innerPadding)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // ── Versions ──────────────────────────────────────────────────
        // Everything that identifies a build, in one place. It used to be split
        // across this page (app version only) and Settings' About section, so
        // half the answers were behind a tab you had to find.
        PodroidSectionLabel(stringResource(R.string.about_versions))
        PodroidListRow(
            label = stringResource(R.string.version_label),
            value = "v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
            mono = true,
        )
        // Both QEMU targets ship in one APK; show each version and fall back to
        // "not bundled" when a build omits one binary (the strings existed but
        // the x86_64 row was never rendered).
        val qemuCtx = LocalContext.current
        val haveAarch64Qemu = remember {
            File(qemuCtx.applicationInfo.nativeLibraryDir, "libqemu-system-aarch64.so").exists()
        }
        val haveX86Qemu = remember {
            File(qemuCtx.applicationInfo.nativeLibraryDir, "libqemu-system-x86_64.so").exists()
        }
        PodroidListRow(
            label = stringResource(R.string.about_qemu_aarch64),
            value = if (haveAarch64Qemu) BuildConfig.QEMU_VERSION_AARCH64
                    else stringResource(R.string.about_qemu_absent),
            mono = haveAarch64Qemu,
        )
        PodroidListRow(
            label = stringResource(R.string.about_qemu_x86_64),
            value = if (haveX86Qemu) BuildConfig.QEMU_VERSION_X86_64
                    else stringResource(R.string.about_qemu_absent),
            mono = haveX86Qemu,
        )
        PodroidListRow(
            label = stringResource(R.string.architecture),
            value = "AArch64",
            mono = true,
        )
        PodroidListRow(
            label = stringResource(R.string.linux_distro),
            value = stringResource(R.string.about_distro_value),
            mono = true,
        )
        Spacer(Modifier.height(PodroidTokens.Spacing.SM))
        Text(
            text = stringResource(R.string.about_versions_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // The change list is long and is only ever read on purpose, so it lives
        // on its own page rather than as a block here.
        PodroidGhostButton(
            text = stringResource(R.string.about_changelog_title),
            onClick = onNavigateToChangelog,
            modifier = Modifier.fillMaxWidth(),
        )

        // The in-app docs page holds the commands a user actually has to type.
        PodroidGhostButton(
            text = stringResource(R.string.about_docs_title),
            onClick = onNavigateToDocs,
            modifier = Modifier.fillMaxWidth(),
        )

        // Official website
        PodroidGhostButton(
            text = stringResource(R.string.about_visit_website),
            onClick = {
                val url = context.getString(R.string.about_website_url)
                runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )

        // The built-in Alpine rootfs and the Windows virtio drivers both ship
        // outside the APK (together they are >1 GB), so the page links to the
        // download instead of leaving users to hunt for it. The Alpine URL is
        // templated with the running version, so each release tag carries its
        // own assets and no hard-coded URL goes stale.
        PodroidGhostButton(
            text = stringResource(R.string.about_download_alpine),
            onClick = {
                val url = context.getString(R.string.about_download_alpine_url, BuildConfig.VERSION_NAME)
                openExternal(context, url)
            },
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = stringResource(R.string.about_download_alpine_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        PodroidGhostButton(
            text = stringResource(R.string.about_download_virtio),
            onClick = {
                val url = context.getString(R.string.about_download_virtio_url)
                openExternal(context, url)
            },
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = stringResource(R.string.about_download_virtio_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // Manual update check. `onCheckUpdates` reuses HomeViewModel's
        // refreshUpdateCheck() which surfaces the existing update dialog.
        PodroidGhostButton(
            text = stringResource(R.string.about_check_updates),
            onClick = onCheckUpdates,
            modifier = Modifier.fillMaxWidth(),
        )
        // Share the same material out of the app. Was in Settings' About
        // section; everything that reports on the build now lives here.
        // No documentation button: the guide lived on a separate GitHub Pages
        // URL that no longer matches the website shown below, and a second link
        // to somewhere else was worse than none. The website row is the single
        // place the app points users outward.

        // Feature highlights
        Spacer(Modifier.height(4.dp))
        PodroidSectionLabel(stringResource(R.string.about_features_title))
        FeatureRow(
            icon = { Icon(Icons.Default.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
            text = stringResource(R.string.about_feature_vm),
        )
        FeatureRow(
            icon = { Icon(Icons.Default.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
            text = stringResource(R.string.about_feature_terminal),
        )
        FeatureRow(
            icon = { Icon(Icons.Default.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
            text = stringResource(R.string.about_feature_x11),
        )
        FeatureRow(
            icon = { Icon(Icons.Default.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
            text = stringResource(R.string.about_feature_containers),
        )

        // Open source attribution. This is a modified fork, so the upstream
        // is credited inside the app. The license text is bundled rather than
        // linked to, so it stays readable offline and states exactly which
        // terms this binary was built under.
        PodroidSectionLabel(stringResource(R.string.about_opensource_title))
        Text(
            text = stringResource(R.string.about_opensource_body),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        PodroidListRow(
            label = stringResource(R.string.about_opensource_upstream),
            value = stringResource(R.string.about_opensource_upstream_value),
        )
        PodroidListRow(
            label = stringResource(R.string.about_opensource_repository),
            value = stringResource(R.string.about_opensource_repository_value),
            mono = true,
            onClick = {
                val url = context.getString(R.string.about_opensource_repository_url)
                runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                }
            },
        )
        PodroidListRow(
            label = stringResource(R.string.about_opensource_license),
            value = stringResource(R.string.about_opensource_license_value),
            mono = true,
        )
        PodroidListRow(
            label = stringResource(R.string.about_opensource_copyright),
            value = stringResource(R.string.about_opensource_copyright_value),
        )
        PodroidGhostButton(
            text = stringResource(R.string.about_opensource_view_license),
            onClick = { licenseAsset = QODROID_LICENSE_ASSET },
            modifier = Modifier.fillMaxWidth(),
        )

        // Embedded PocketNT carries its own GPL-3.0 terms; both are listed so
        // the combined build's attribution stays complete and offline-readable.
        PodroidSectionLabel(stringResource(R.string.about_opensource_pocketnt_title))
        PodroidListRow(
            label = stringResource(R.string.about_opensource_upstream),
            value = stringResource(R.string.about_opensource_pocketnt_upstream_value),
        )
        PodroidListRow(
            label = stringResource(R.string.about_opensource_pocketnt_version),
            value = stringResource(R.string.about_opensource_pocketnt_version_value),
            mono = true,
        )
        PodroidListRow(
            label = stringResource(R.string.about_opensource_repository),
            value = stringResource(R.string.about_opensource_pocketnt_repository_value),
            mono = true,
            onClick = {
                val url = context.getString(R.string.about_opensource_pocketnt_repository_url)
                openExternal(context, url)
            },
        )
        PodroidListRow(
            label = stringResource(R.string.about_opensource_license),
            value = stringResource(R.string.about_opensource_pocketnt_license_value),
            mono = true,
        )
        PodroidGhostButton(
            text = stringResource(R.string.about_opensource_pocketnt_view_license),
            onClick = { licenseAsset = POCKETNT_LICENSE_ASSET },
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(Modifier.height(12.dp))
        Text(
            text = stringResource(R.string.about_website_url),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(24.dp))
    }
    }
}

@Composable
private fun FeatureRow(
    icon: @Composable () -> Unit,
    text: String,
) {
    androidx.compose.foundation.layout.Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
    ) {
        icon()
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

/**
 * The bundled copy of the upstream license.
 *
 * Shown from the About page rather than linked to: GPL v2 requires the
 * license terms to travel with the binary, and a link only reaches them
 * with a network. The text is read once per dialog and cannot render
 * empty without a fallback.
 */
@Composable
private fun LicenseDialog(
    title: String,
    assetName: String,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    // The fallback must be read at composable level: a lambda nested inside
    // remember is not itself composable, so stringResource cannot be called
    // within it.
    val licenseFallback = stringResource(R.string.about_opensource_license_unavailable)
    val license = remember(assetName) {
        runCatching {
            context.assets.open(assetName).bufferedReader().use { it.readText() }
        }.getOrElse { licenseFallback }
    }
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .padding(PodroidTokens.Spacing.LG)
                .fillMaxSize(),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(
                        horizontal = PodroidTokens.Spacing.LG,
                        vertical = PodroidTokens.Spacing.XL,
                    ),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                )
                Spacer(Modifier.height(PodroidTokens.Spacing.MD))
                Text(
                    text = license,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .verticalScroll(rememberScrollState()),
                )
                Spacer(Modifier.height(PodroidTokens.Spacing.MD))
                PodroidGhostButton(
                    text = stringResource(R.string.about_opensource_license_close),
                    onClick = onClose,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/**
 * Opens [url] in whatever app handles it, telling the user when nothing does —
 * a silent no-op looks like a broken button.
 */
private fun openExternal(context: android.content.Context, url: String) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }.onFailure {
        android.widget.Toast.makeText(
            context,
            context.getString(R.string.update_open_failed),
            android.widget.Toast.LENGTH_LONG,
        ).show()
    }
}

private const val QODROID_LICENSE_ASSET = "LICENSE.txt"
private const val POCKETNT_LICENSE_ASSET = "LICENSE-POCKETNT.txt"

/** Guide URL removed with the documentation button; see the note there. */
