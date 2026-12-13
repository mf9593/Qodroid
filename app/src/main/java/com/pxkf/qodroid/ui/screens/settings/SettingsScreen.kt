package com.pxkf.qodroid.ui.screens.settings

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.GetContent
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.TextButton
import androidx.compose.material3.windowsizeclass.WindowHeightSizeClass
import androidx.compose.material3.windowsizeclass.WindowSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pxkf.qodroid.BuildConfig
import com.pxkf.qodroid.R
import com.pxkf.qodroid.PodroidApplication
import com.pxkf.qodroid.engine.EngineSelection
import com.pxkf.qodroid.engine.VmMode
import com.pxkf.qodroid.engine.VmState
import com.pxkf.qodroid.engine.VncStatus
import com.pxkf.qodroid.engine.avf.AvfDiagnostics
import com.pxkf.qodroid.service.PodroidService
import com.pxkf.qodroid.x11.X11Constants
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.withContext
import com.pxkf.qodroid.ui.components.AdaptiveContainer
import com.pxkf.qodroid.ui.components.PodroidDestructiveButton
import com.pxkf.qodroid.ui.components.PodroidGhostButton
import com.pxkf.qodroid.ui.components.PodroidInlineAction
import com.pxkf.qodroid.ui.components.PodroidListRow
import com.pxkf.qodroid.ui.components.VmBandwidthChips
import com.pxkf.qodroid.ui.components.VmCpuChips
import com.pxkf.qodroid.ui.components.VmRamChips
import com.pxkf.qodroid.ui.components.PodroidChipColors
import com.pxkf.qodroid.ui.components.PodroidSectionLabel
import com.pxkf.qodroid.ui.components.PodroidSwitch
import com.pxkf.qodroid.ui.components.PodroidTopBar
import com.pxkf.qodroid.ui.theme.PodroidTokens
import com.pxkf.qodroid.ui.theme.PodroidAccentPalettes
import com.pxkf.qodroid.data.repository.LanguageManager

@Composable
private fun languageDisplayName(language: String, systemDefaultLanguage: String): String {
    val effectiveLang = if (language == "auto") systemDefaultLanguage else language
    return when (effectiveLang) {
        LanguageManager.LANGUAGE_ZH -> stringResource(R.string.language_zh)
        LanguageManager.LANGUAGE_EN -> stringResource(R.string.language_en)
        else -> stringResource(R.string.system_default)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    windowSizeClass: WindowSizeClass,
    onNavigateBack: () -> Unit,
    onLanguageChanged: () -> Unit = {},
    onNavigateToPortForward: () -> Unit = {},
    onNavigateToPackageManager: () -> Unit = {},
    onNavigateToQemuSettings: () -> Unit = {},
    onNavigateToDiskImageTool: () -> Unit = {},
    onNavigateToAbout: () -> Unit = {},
    embedded: Boolean = false,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val ui by viewModel.uiState.collectAsStateWithLifecycle()
    val vmState by viewModel.vmState.collectAsStateWithLifecycle()
    val exportError by viewModel.exportError.collectAsStateWithLifecycle()
    val portForwardPartialWarning by viewModel.portForwardPartialWarning.collectAsStateWithLifecycle()
    val usbPassthrough by viewModel.usbPassthroughEnabled.collectAsStateWithLifecycle()
    val autostartOnBoot by viewModel.autostartOnBoot.collectAsStateWithLifecycle()
    val lowPowerMode by viewModel.lowPowerMode.collectAsStateWithLifecycle()
    val autoCheckUpdates by viewModel.autoCheckUpdates.collectAsStateWithLifecycle()
    val clearQemuLogOnBoot by viewModel.clearQemuLogOnBoot.collectAsStateWithLifecycle()

    // rememberSaveable: changing the language calls activity.recreate(), which
    // would otherwise silently close any open dialog and collapse Advanced.
    var advancedExpanded by rememberSaveable { mutableStateOf(false) }
    var showResetDialog by rememberSaveable { mutableStateOf(false) }
    var showLanguageDialog by rememberSaveable { mutableStateOf(false) }
    var showColorSchemeDialog by rememberSaveable { mutableStateOf(false) }
    var showThemeModeSheet by rememberSaveable { mutableStateOf(false) }
    var avfReportText by rememberSaveable { mutableStateOf<String?>(null) }
    // Not rememberSaveable: this flag only tracks the in-flight avfScope coroutine
    // below, which is cancelled on activity.recreate(); restoring a saved `true`
    // would permanently disable the diagnostic button since nothing would ever
    // clear it back to false.
    var avfRunning by remember { mutableStateOf(false) }
    val avfScope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val vmNotRunning = vmState !is VmState.Running && vmState !is VmState.Starting

    val vncStatus by viewModel.vncStatus.collectAsStateWithLifecycle()
    // The status carries the port it is actually watching, so the UI never has
    // to re-derive "which port applies to this mode" and risk disagreeing with
    // the monitor that produced it.
    val vncStatusText = when (val s = vncStatus) {
        VncStatus.Off -> stringResource(R.string.vnc_status_off)
        VncStatus.Waiting -> stringResource(R.string.vnc_status_waiting)
        is VncStatus.Listening -> stringResource(R.string.vnc_status_listening, s.port)
        is VncStatus.Failed -> stringResource(R.string.vnc_status_failed)
    }

    // Reactive: a backend swap (or the async first pick resolving after this
    // screen is already composed) must update the AVF diagnostic dialog and
    // the USB row without a re-navigation. A `remember { }` with no key used
    // to cache these forever, including a pre-first-pick QEMU seed (#66).
    val activeBackendId by viewModel.activeBackendIdFlow.collectAsStateWithLifecycle()
    val isUsbPassthroughAvailable = activeBackendId == "qemu"
    val backendFallback by viewModel.backendFallback.collectAsStateWithLifecycle()

    val runAvfDiagnostic: () -> Unit = {
        if (!avfRunning) {
            avfRunning = true
            avfReportText = ctx.getString(R.string.probing_avf)
            avfScope.launch {
                val probe = AvfDiagnostics.probe(ctx)
                val smoke = if (probe.featureSupported && probe.managePermissionGranted) {
                    withContext(Dispatchers.IO) { AvfDiagnostics.runSmokeTest(ctx) }
                } else null
                avfReportText = probe.copy(
                    smokeTestResult = smoke,
                    activeBackend = activeBackendId,
                ).pretty()
                avfRunning = false
            }
        }
    }

    // Re-sync the persisted storageAccessEnabled flag against the real OS grant on
    // every resume (user may have denied all-files-access on the system screen we
    // sent them to, but the DataStore flag still reads true).
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                !Environment.isExternalStorageManager()
            ) {
                viewModel.setStorageAccessEnabled(false)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(exportError) {
        val msg = exportError ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.clearExportError()
    }
    LaunchedEffect(portForwardPartialWarning) {
        val msg = portForwardPartialWarning ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.clearPortForwardPartialWarning()
    }

    Scaffold(
        topBar = {
            // Pager pages get the shared bar from the host; only the standalone
            // (NavGraph) destination draws its own, with a back affordance.
            if (!embedded) {
                PodroidTopBar(
                    title = stringResource(R.string.settings),
                    navigationIcon = {
                        IconButton(onClick = onNavigateBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                        }
                    },
                    actions = {
                        IconButton(onClick = onNavigateToAbout) {
                            Icon(Icons.Default.Info, contentDescription = stringResource(R.string.settings_about))
                        }
                        IconButton(onClick = onNavigateToPortForward) {
                            Icon(
                                painter = painterResource(R.drawable.ic_ethernet_port),
                                contentDescription = stringResource(R.string.port_forward_page_title),
                            )
                        }
                    },
                )
            }
        },
        // Same reason: the host already pads once, for every page.
        contentWindowInsets = if (embedded) WindowInsets(0) else ScaffoldDefaults.contentWindowInsets,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        val isCompactHeight = windowSizeClass.heightSizeClass == WindowHeightSizeClass.Compact
        AdaptiveContainer(
            windowSizeClass = windowSizeClass,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            maxWidth = if (isCompactHeight) 900 else 600,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = PodroidTokens.Spacing.XL),
            ) {
                // ── APPEARANCE ────────────────────────────────────────
                AppearanceSection(
                    themeMode = ui.themeMode,
                    onThemeModeClick = { showThemeModeSheet = true },
                    dynamicColorEnabled = ui.dynamicColorEnabled,
                    colorSchemeId = ui.colorScheme,
                    onColorSchemeClick = { showColorSchemeDialog = true },
                )

                // ── LANGUAGE ───────────────────────────────────────────
                LanguageSection(
                    language = ui.language,
                    systemDefaultLanguage = ui.systemDefaultLanguage,
                    onClick = { showLanguageDialog = true },
                )

                // ── VM RESOURCES ──────────────────────────────────────
                VmResourcesSection(
                    vmNotRunning = vmNotRunning,
                    lowPowerMode = lowPowerMode,
                    onLowPowerModeChange = viewModel::setLowPowerMode,
                    loadBalanceEnabled = ui.loadBalanceEnabled,
                    onLoadBalanceChange = viewModel::setLoadBalanceEnabled,
                    vmRamMb = ui.vmRamMb,
                    onVmRamChange = viewModel::setVmRamMb,
                    vmCpus = ui.vmCpus,
                    onVmCpusChange = viewModel::setVmCpus,
                    bandwidthMbps = ui.bandwidthMbps,
                    onBandwidthChange = viewModel::setBandwidthMbps,
                    autostartOnBoot = autostartOnBoot,
                    onAutostartChange = viewModel::setAutostartOnBoot,
                    autoCheckUpdates = autoCheckUpdates,
                    onAutoCheckUpdatesChange = viewModel::setAutoCheckUpdates,
                    clearLogOnBoot = clearQemuLogOnBoot,
                    onClearLogOnBootChange = viewModel::setClearQemuLogOnBoot,
                )

                // ── NETWORK ───────────────────────────────────────────
                PodroidSectionLabel(stringResource(R.string.network))
                PodroidListRow(
                    label = stringResource(R.string.phone_ip),
                    value = viewModel.phoneIp,
                    mono = true,
                )
                PodroidListRow(
                    label = stringResource(R.string.ssh),
                    onClick = { if (vmNotRunning) viewModel.setSshEnabled(!ui.sshEnabled) },
                    rightSlot = {
                        PodroidSwitch(
                            checked = ui.sshEnabled,
                            onCheckedChange = { viewModel.setSshEnabled(it) },
                            enabled = vmNotRunning,
                        )
                    },
                )
                // VNC. Lives under Network because it is a listener, and it has a
                // live status rather than a saved value: whether the socket is
                // actually open is the only part of this the user cannot infer
                // from the switch, and "the VM is running" does not imply it.
                PodroidListRow(
                    label = stringResource(R.string.vnc_title),
                    value = vncStatusText,
                    onClick = { if (vmNotRunning) viewModel.setVncEnabled(!ui.vncEnabled) },
                    rightSlot = {
                        PodroidSwitch(
                            checked = ui.vncEnabled,
                            onCheckedChange = { viewModel.setVncEnabled(it) },
                            enabled = vmNotRunning,
                        )
                    },
                )

                // ── STORAGE / SHARING ─────────────────────────────────
                PodroidSectionLabel(stringResource(R.string.storage))
                DownloadsSharingRow(
                    enabled = ui.storageAccessEnabled,
                    vmNotRunning = vmNotRunning,
                    onToggle = { viewModel.setStorageAccessEnabled(it) },
                )
                // 9p and FTP are mutually exclusive transports for the same
                // Downloads folder (the ViewModel forces one off when the other
                // is turned on), so say so inline — otherwise a user who just
                // watched FTP flip itself off has no idea why.
                Text(
                    text = stringResource(R.string.share_mutual_exclusive_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
                // ── virtiofs (vhost-user-fs): HIDDEN from the UI on purpose ──
                // It is the better transport for a LINUX guest (the kernel has
                // virtiofs natively) but it costs a vhost-user daemon and, for
                // Windows, WinFsp + the viofs driver -- and on device
                // 2026-12-02 the Windows guest never got a drive letter out of
                // it even with both installed (virtiofsd saw zero file ops).
                // 9p (default) and FTP cover every guest without extra drivers,
                // so this is opt-in-through-config only from now on.
                // FTP share: the guest reaches it at ftp://10.0.2.2:2121/ (SLIRP
                // passes the port through unchanged). Works for every guest OS —
                // unlike the 9p share above, which Windows cannot mount at all.
                val ftpShare by viewModel.ftpShareEnabled.collectAsStateWithLifecycle()
                PodroidListRow(
                    label = stringResource(R.string.ftp_share_label),
                    onClick = { viewModel.setFtpShareEnabled(!ftpShare) },
                    rightSlot = {
                        PodroidSwitch(
                            checked = ftpShare,
                            onCheckedChange = { viewModel.setFtpShareEnabled(it) },
                        )
                    },
                )
                if (ftpShare) {
                    Text(
                        text = stringResource(R.string.ftp_share_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
                PodroidListRow(
                    label = stringResource(R.string.qemu_settings_title),
                    value = stringResource(R.string.qemu_settings_hint),
                    trailing = "›",
                    valueMaxLines = 1,
                    onClick = onNavigateToQemuSettings,
                )
                PodroidListRow(
                    label = stringResource(R.string.disk_image_tool_title),
                    value = stringResource(R.string.disk_image_tool_pick_source),
                    trailing = "›",
                    valueMaxLines = 1,
                    onClick = onNavigateToDiskImageTool,
                )
                UsbPassthroughRow(
                    enabled = usbPassthrough,
                    vmNotRunning = vmNotRunning,
                    available = isUsbPassthroughAvailable,
                    activeBackendId = activeBackendId,
                    onToggle = { viewModel.setUsbPassthroughEnabled(it) },
                )
                Spacer(Modifier.height(PodroidTokens.Spacing.MD))
                PodroidDestructiveButton(
                    text = stringResource(R.string.reset_vm),
                    onClick = { showResetDialog = true },
                )

                // ── LINUX SYSTEM ──────────────────────────────────────
                PodroidSectionLabel(stringResource(R.string.settings_linux_system))
                Spacer(Modifier.height(PodroidTokens.Spacing.SM))
                var hasLinuxRefresh by remember { mutableStateOf(0) }
                val importContext = LocalContext.current
                val hasLinux = remember(hasLinuxRefresh) {
                    PodroidApplication.hasLinuxAssets(importContext)
                }
                Text(
                    text = if (hasLinux) stringResource(R.string.settings_linux_imported)
                           else stringResource(R.string.settings_linux_not_imported),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (hasLinux) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = PodroidTokens.Spacing.MD),
                )
                Spacer(Modifier.height(PodroidTokens.Spacing.SM))

                // Single-package "Restore Linux system": the user picks ONE
                // .tar.gz bundle (vmlinuz-virt + initrd.img + alpine-rootfs.squashfs)
                // and the app extracts all three — no multi-file selection. A
                // missing member is surfaced via a status line rather than a
                // silent partial import.
                //
                // The import itself runs in SettingsViewModel on IO: the archive
                // is hundreds of MB (gzip + write + fsync), and doing it in this
                // callback froze the whole settings UI until it completed.
                val linuxImport by viewModel.linuxImport.collectAsStateWithLifecycle()
                val importing = linuxImport is SettingsViewModel.LinuxImportState.Importing
                val archiveLauncher = rememberLauncherForActivityResult(GetContent()) { uri ->
                    if (uri == null) return@rememberLauncherForActivityResult
                    viewModel.importLinuxSystem(uri)
                }
                androidx.compose.runtime.LaunchedEffect(linuxImport) {
                    if (linuxImport !is SettingsViewModel.LinuxImportState.Importing &&
                        linuxImport !is SettingsViewModel.LinuxImportState.Idle
                    ) {
                        hasLinuxRefresh++
                    }
                }
                importStatusOf(linuxImport, importContext)?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = when (linuxImport) {
                            is SettingsViewModel.LinuxImportState.Failed -> MaterialTheme.colorScheme.error
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.padding(horizontal = PodroidTokens.Spacing.MD),
                    )
                }

                PodroidGhostButton(
                    text = stringResource(
                        if (importing) R.string.settings_linux_importing
                        else R.string.settings_restore_linux
                    ),
                    enabled = !importing,
                    onClick = { archiveLauncher.launch("application/gzip") },
                )
                Spacer(Modifier.height(PodroidTokens.Spacing.XS))
                Text(
                    text = stringResource(R.string.settings_restore_linux_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = PodroidTokens.Spacing.MD),
                )
                Spacer(Modifier.height(PodroidTokens.Spacing.LG))

                // ── ADVANCED ──────────────────────────────────────────
                // Lifecycle-aware, matching the rest of the screen. Declared
                // before the block that consumes it.
                val avfVerbose by viewModel.avfVerboseLogging.collectAsStateWithLifecycle()
                PodroidSectionLabel(stringResource(R.string.advanced))
                Spacer(Modifier.height(PodroidTokens.Spacing.SM))
                PodroidGhostButton(
                    text = if (advancedExpanded) stringResource(R.string.hide_advanced) else stringResource(R.string.show_advanced),
                    onClick = { advancedExpanded = !advancedExpanded },
                )
                if (advancedExpanded) {
                    PodroidSectionLabel(stringResource(R.string.backend))
                    Spacer(Modifier.height(PodroidTokens.Spacing.SM))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(horizontal = PodroidTokens.Spacing.MD),
                    ) {
                        EngineSelection.entries.forEach { sel ->
                            FilterChip(
                                selected = ui.engineSelection == sel,
                                onClick = { viewModel.setEngineSelection(sel) },
                                enabled = vmNotRunning,
                                label = {
                                    Text(
                                        when (sel) {
                                            EngineSelection.AUTO -> stringResource(R.string.auto)
                                            EngineSelection.AVF  -> stringResource(R.string.avf_kvm)
                                            EngineSelection.QEMU -> stringResource(R.string.qemu_tcg)
                                        },
                                        fontFamily = FontFamily.Monospace,
                                    )
                                },
                                shape = RoundedCornerShape(PodroidTokens.Radius.Chip),
                                colors = PodroidChipColors(),
                            )
                        }
                    }
                    // Annotate, don't disable: the user may grant AVF permissions
                    // later, so the chip stays selectable while explaining why the
                    // VM is actually running on QEMU right now.
                    if (ui.engineSelection == EngineSelection.AVF && backendFallback != null) {
                        Spacer(Modifier.height(PodroidTokens.Spacing.XS))
                        Text(
                            text = stringResource(R.string.backend_avf_unavailable, backendFallback ?: ""),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(horizontal = PodroidTokens.Spacing.MD),
                        )
                    }
                    Spacer(Modifier.height(PodroidTokens.Spacing.MD))
                    AdvancedFieldsBlock(
                        isWindowsMode = ui.vmMode == com.pxkf.qodroid.engine.VmMode.WINDOWS,
                        qemuExtraArgs = ui.qemuExtraArgs,
                        windowsQemuExtraArgs = ui.windowsQemuExtraArgs,
                        kernelExtraCmdline = ui.kernelExtraCmdline,
                        onQemuChange = viewModel::setQemuExtraArgs,
                        onWindowsQemuChange = viewModel::setWindowsQemuExtraArgs,
                        onKernelChange = viewModel::setKernelExtraCmdline,
                        onQemuReset = viewModel::resetQemuExtraArgs,
                        onWindowsQemuReset = viewModel::resetWindowsQemuExtraArgs,
                        onKernelReset = viewModel::resetKernelExtraCmdline,
                        enabled = vmNotRunning,
                    )

                    // AVF diagnostics belong with the backend they describe, so
                    // they moved here from the About section rather than to the
                    // About page — those tools only mean anything for an AVF VM.
                    Spacer(Modifier.height(PodroidTokens.Spacing.MD))
                    AvfDiagnosticsBlock(
                        avfVerboseLogging = avfVerbose,
                        onAvfVerboseLoggingChange = viewModel::setAvfVerboseLogging,
                        avfRunning = avfRunning,
                        onRunAvfDiagnostic = runAvfDiagnostic,
                    )
                }

                // ── MORE ─────────────────────────────────────────────
                // About and Status used to live here as list rows (and before
                // that as top-bar icons on every page, which crowded the title).
                // They now sit in the title bars where they're used daily: Status
                // on the Home bar, About on the Settings bar — one tap, no list.

                Spacer(Modifier.height(PodroidTokens.Spacing.XL2))
            }
        }
    }

    avfReportText?.let { report ->
        Dialog(
            onDismissRequest = { avfReportText = null },
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
        ) {
            val dialogView = LocalView.current
            DisposableEffect(dialogView) {
                val dialogWindow = (dialogView.parent as? DialogWindowProvider)?.window
                if (dialogWindow != null) {
                    WindowCompat.getInsetsController(dialogWindow, dialogWindow.decorView)
                        .isAppearanceLightStatusBars = true
                }
                onDispose { }
            }
            AvfLogScreen(
                report = report,
                onClose = { avfReportText = null },
            )
        }
    }

    if (showResetDialog) {
        ResetVmDialog(
            onConfirm = {
                viewModel.resetVm()
                showResetDialog = false
            },
            onDismiss = { showResetDialog = false },
        )
    }

    if (showLanguageDialog) {
        LanguagePickerDialog(
            selectedLanguage = ui.language,
            onSelect = { code ->
                avfScope.launch {
                    viewModel.setLanguage(code)
                    showLanguageDialog = false
                    onLanguageChanged()
                }
            },
            onDismiss = { showLanguageDialog = false },
        )
    }

    if (showColorSchemeDialog) {
        ColorSchemePickerDialog(
            selectedId = ui.colorScheme,
            dynamicColorEnabled = ui.dynamicColorEnabled,
            onSelect = { id ->
                viewModel.setDynamicColorEnabled(false)
                viewModel.setColorScheme(id)
                showColorSchemeDialog = false
            },
            onDynamicColor = {
                viewModel.setDynamicColorEnabled(true)
                showColorSchemeDialog = false
            },
            onDismiss = { showColorSchemeDialog = false },
        )
    }
    if (showThemeModeSheet) {
        ThemeModeSheet(
            selected = ui.themeMode,
            onSelect = { mode ->
                viewModel.setThemeMode(mode)
                showThemeModeSheet = false
            },
            onDismiss = { showThemeModeSheet = false },
        )
    }
}

@Composable
private fun AppearanceSection(
    themeMode: com.pxkf.qodroid.data.repository.ThemeMode,
    onThemeModeClick: () -> Unit,
    dynamicColorEnabled: Boolean,
    colorSchemeId: String,
    onColorSchemeClick: () -> Unit,
) {
    PodroidSectionLabel(stringResource(R.string.appearance))
    // A picker sheet rather than three inline chips: the row stays compact at
    // every font scale, and the sheet can spell out "follow system".
    PodroidListRow(
        label = stringResource(R.string.dark_theme),
        value = themeModeLabel(themeMode),
        onClick = onThemeModeClick,
    )
    // Dynamic colour lives INSIDE the palette picker (Material You is one more
    // palette, not a separate switch), so the value line shows which one wins.
    PodroidListRow(
        label = stringResource(R.string.color_scheme),
        value = if (dynamicColorEnabled) stringResource(R.string.color_scheme_dynamic)
                else accentPaletteDisplayName(colorSchemeId),
        onClick = onColorSchemeClick,
    )
}

@Composable
private fun themeModeLabel(mode: com.pxkf.qodroid.data.repository.ThemeMode): String =
    stringResource(
        when (mode) {
            com.pxkf.qodroid.data.repository.ThemeMode.LIGHT -> R.string.theme_light
            com.pxkf.qodroid.data.repository.ThemeMode.DARK -> R.string.theme_dark
            com.pxkf.qodroid.data.repository.ThemeMode.SYSTEM -> R.string.theme_system
        },
    )

/** Light / dark / follow-system sheet, modeled on the other pickers. */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun ThemeModeSheet(
    selected: com.pxkf.qodroid.data.repository.ThemeMode,
    onSelect: (com.pxkf.qodroid.data.repository.ThemeMode) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = stringResource(R.string.dark_theme),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(
                    start = PodroidTokens.Spacing.LG,
                    end = PodroidTokens.Spacing.LG,
                    top = PodroidTokens.Spacing.SM,
                    bottom = PodroidTokens.Spacing.SM,
                ),
            )
            listOf(
                com.pxkf.qodroid.data.repository.ThemeMode.LIGHT to R.string.theme_light,
                com.pxkf.qodroid.data.repository.ThemeMode.DARK to R.string.theme_dark,
                com.pxkf.qodroid.data.repository.ThemeMode.SYSTEM to R.string.theme_system,
            ).forEach { (mode, labelRes) ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelect(mode) }
                        .padding(
                            horizontal = PodroidTokens.Spacing.LG,
                            vertical = PodroidTokens.Spacing.MD,
                        ),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(labelRes),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    if (selected == mode) {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
            Spacer(Modifier.height(PodroidTokens.Spacing.LG))
        }
    }
}

@Composable
private fun LanguageSection(
    language: String,
    systemDefaultLanguage: String,
    onClick: () -> Unit,
) {
    PodroidSectionLabel(stringResource(R.string.language_label))
    PodroidListRow(
        label = stringResource(R.string.language_label),
        value = languageDisplayName(language, systemDefaultLanguage),
        onClick = onClick,
    )
}

@Composable
private fun VmResourcesSection(
    vmNotRunning: Boolean,
    lowPowerMode: Boolean,
    onLowPowerModeChange: (Boolean) -> Unit,
    loadBalanceEnabled: Boolean,
    onLoadBalanceChange: (Boolean) -> Unit,
    vmRamMb: Int,
    onVmRamChange: (Int) -> Unit,
    vmCpus: Int,
    onVmCpusChange: (Int) -> Unit,
    bandwidthMbps: Int,
    onBandwidthChange: (Int) -> Unit,
    autostartOnBoot: Boolean,
    onAutostartChange: (Boolean) -> Unit,
    autoCheckUpdates: Boolean,
    onAutoCheckUpdatesChange: (Boolean) -> Unit,
    clearLogOnBoot: Boolean,
    onClearLogOnBootChange: (Boolean) -> Unit,
) {
    PodroidSectionLabel(stringResource(R.string.vm_resources))
    if (!vmNotRunning) {
        Text(
            text = stringResource(R.string.stop_vm_to_change),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(top = PodroidTokens.Spacing.SM),
        )
    }
    // Power-saving mode sits ABOVE load balance because they both bound the vCPU
    // count and users read them as a pair. They are NOT mutually exclusive:
    //   * load balance is a one-time preset that SETS the stored cpu/ram/bandwidth
    //     values (its CPU pick is host-cores/2, capped at 4) and needs the VM
    //     stopped to change;
    //   * power-saving mode is a RUNTIME cap — at boot effCpus = min(stored, 4) —
    //     plus an X11 30 fps limit, and can be toggled anytime.
    // With both on there is no conflict: power-saving is simply the final
    // ceiling applied after whatever load balance stored, so the effective vCPU
    // count is min(stored, 4) either way.
    PodroidListRow(
        label = stringResource(R.string.low_power_mode),
        onClick = { onLowPowerModeChange(!lowPowerMode) },
        rightSlot = {
            PodroidSwitch(
                checked = lowPowerMode,
                onCheckedChange = onLowPowerModeChange,
            )
        },
    )
    Text(
        text = stringResource(R.string.low_power_mode_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(
            start = PodroidTokens.Spacing.MD,
            end = PodroidTokens.Spacing.MD,
            top = PodroidTokens.Spacing.XS,
        ),
    )
    PodroidListRow(
        label = stringResource(R.string.load_balance),
        onClick = { if (vmNotRunning) onLoadBalanceChange(!loadBalanceEnabled) },
        rightSlot = {
            PodroidSwitch(
                checked = loadBalanceEnabled,
                onCheckedChange = onLoadBalanceChange,
                enabled = vmNotRunning,
            )
        },
    )
    VmRamChips(
        currentMb = vmRamMb,
        onChange = onVmRamChange,
        enabled = vmNotRunning && !loadBalanceEnabled,
    )
    VmCpuChips(
        currentCpus = vmCpus,
        onChange = onVmCpusChange,
        enabled = vmNotRunning && !loadBalanceEnabled,
    )
    Text(
        text = stringResource(R.string.vm_cpus_windows_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(
            start = PodroidTokens.Spacing.MD,
            end = PodroidTokens.Spacing.MD,
            top = PodroidTokens.Spacing.XS,
        ),
    )
    VmBandwidthChips(
        currentMbps = bandwidthMbps,
        onChange = onBandwidthChange,
        enabled = vmNotRunning && !loadBalanceEnabled,
    )
    PodroidListRow(
        label = stringResource(R.string.autostart_on_boot),
        onClick = { onAutostartChange(!autostartOnBoot) },
        rightSlot = {
            PodroidSwitch(
                checked = autostartOnBoot,
                onCheckedChange = onAutostartChange,
            )
        },
    )
    Text(
        text = stringResource(R.string.autostart_on_boot_desc),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(
            start = PodroidTokens.Spacing.MD,
            end = PodroidTokens.Spacing.MD,
            bottom = PodroidTokens.Spacing.SM,
        ),
    )
    PodroidListRow(
        label = stringResource(R.string.auto_check_updates),
        onClick = { onAutoCheckUpdatesChange(!autoCheckUpdates) },
        rightSlot = {
            PodroidSwitch(
                checked = autoCheckUpdates,
                onCheckedChange = onAutoCheckUpdatesChange,
            )
        },
    )
    Text(
        text = stringResource(R.string.auto_check_updates_desc),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(
            start = PodroidTokens.Spacing.MD,
            end = PodroidTokens.Spacing.MD,
            bottom = PodroidTokens.Spacing.SM,
        ),
    )
    PodroidListRow(
        label = stringResource(R.string.clear_qemu_log_on_boot),
        onClick = { onClearLogOnBootChange(!clearLogOnBoot) },
        rightSlot = {
            PodroidSwitch(
                checked = clearLogOnBoot,
                onCheckedChange = onClearLogOnBootChange,
            )
        },
    )
    Text(
        text = stringResource(R.string.clear_qemu_log_on_boot_desc),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(
            start = PodroidTokens.Spacing.MD,
            end = PodroidTokens.Spacing.MD,
            bottom = PodroidTokens.Spacing.SM,
        ),
    )
}

@Composable
private fun AvfDiagnosticsBlock(
    avfVerboseLogging: Boolean,
    onAvfVerboseLoggingChange: (Boolean) -> Unit,
    avfRunning: Boolean,
    onRunAvfDiagnostic: () -> Unit,
) {
    PodroidSectionLabel(stringResource(R.string.avf_diagnostics))
    PodroidListRow(
        label = stringResource(R.string.verbose_avf_logging),
        onClick = { onAvfVerboseLoggingChange(!avfVerboseLogging) },
        rightSlot = {
            PodroidSwitch(
                checked = avfVerboseLogging,
                onCheckedChange = onAvfVerboseLoggingChange,
            )
        },
    )
    PodroidGhostButton(
        text = if (avfRunning) stringResource(R.string.running_avf_diagnostic)
        else stringResource(R.string.avf_diagnostic),
        onClick = onRunAvfDiagnostic,
    )
}
@Composable
private fun ResetVmDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.reset_vm_description)) },
        text = {
            Text(stringResource(R.string.reset_vm_text))
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(R.string.reset_everything), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LanguagePickerDialog(
    selectedLanguage: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        // Theme tokens, not a fixed white/dark surface: the sheet follows the
        // active Material theme (light/dark + dynamic color) like the rest of
        // the UI.
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = stringResource(R.string.language_label),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(
                    start = PodroidTokens.Spacing.LG,
                    end = PodroidTokens.Spacing.LG,
                    top = PodroidTokens.Spacing.SM,
                    bottom = PodroidTokens.Spacing.SM,
                ),
            )
            listOf(
                "auto" to stringResource(R.string.system_default),
                "zh" to stringResource(R.string.language_zh),
                "en" to stringResource(R.string.language_en),
            ).forEach { (code, label) ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelect(code) }
                        .padding(
                            horizontal = PodroidTokens.Spacing.LG,
                            vertical = PodroidTokens.Spacing.MD,
                        ),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    if (selectedLanguage == code) {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
            Spacer(Modifier.height(PodroidTokens.Spacing.LG))
        }
    }
}

/**
 * Accent-palette picker, modeled on [LanguagePickerDialog]. Each row shows a
 * color swatch (the palette's accent + tertiary) next to its display name, so
 * the user picks by eye rather than by name. Selecting applies instantly — no
 * recreate — because the palette is consumed entirely inside Compose.
 */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun ColorSchemePickerDialog(
    selectedId: String,
    dynamicColorEnabled: Boolean,
    onSelect: (String) -> Unit,
    onDynamicColor: () -> Unit,
    onDismiss: () -> Unit,
) {
    val supportsDynamic = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = stringResource(R.string.color_scheme),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(
                    start = PodroidTokens.Spacing.LG,
                    end = PodroidTokens.Spacing.LG,
                    top = PodroidTokens.Spacing.SM,
                    bottom = PodroidTokens.Spacing.SM,
                ),
            )
            // Material You: one more "palette", first because it wins over any
            // fixed palette when selected. Android 12+ only; older devices show
            // it disabled with the reason.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = supportsDynamic) { onDynamicColor() }
                    .padding(
                        horizontal = PodroidTokens.Spacing.LG,
                        vertical = PodroidTokens.Spacing.MD,
                    ),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary),
                )
                Spacer(Modifier.width(PodroidTokens.Spacing.MD))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.dynamic_color),
                        style = MaterialTheme.typography.bodyLarge,
                        color = if (supportsDynamic) MaterialTheme.colorScheme.onSurface
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = stringResource(
                            if (supportsDynamic) R.string.color_scheme_dynamic_hint
                            else R.string.color_scheme_dynamic_unavailable
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (dynamicColorEnabled && supportsDynamic) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            PodroidAccentPalettes.forEach { palette ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelect(palette.id) }
                        .padding(
                            horizontal = PodroidTokens.Spacing.LG,
                            vertical = PodroidTokens.Spacing.MD,
                        ),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                ) {
                    // Two overlapping dots: the accent (large) + the tertiary
                    // (small, lower-right) preview the combination at a glance.
                    // The outer dot is sized to bodyLarge's line height (~24dp) so
                    // this row's height matches the text-only picker rows (e.g.
                    // LanguagePickerDialog) — a taller swatch would pad the row
                    // out and make this sheet's vertical rhythm differ from the
                    // other pickers.
                    Box(contentAlignment = Alignment.BottomEnd) {
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .background(palette.accent),
                        )
                        Box(
                            modifier = Modifier
                                .size(11.dp)
                                .clip(CircleShape)
                                .background(palette.tertiary),
                        )
                    }
                    Spacer(Modifier.width(PodroidTokens.Spacing.MD))
                    Text(
                        text = accentPaletteDisplayName(palette.id),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    if (!dynamicColorEnabled && selectedId == palette.id) {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
            Spacer(Modifier.height(PodroidTokens.Spacing.LG))
        }
    }
}

/**
 * Display name for an accent palette id. Palette ids are persisted literals, so
 * they live in code (not strings.xml) — the human label is what gets translated.
 */
@Composable
private fun accentPaletteDisplayName(id: String): String = when (id) {
    "green" -> stringResource(R.string.color_scheme_green)
    "blue" -> stringResource(R.string.color_scheme_blue)
    "purple" -> stringResource(R.string.color_scheme_purple)
    "amber" -> stringResource(R.string.color_scheme_amber)
    "rose" -> stringResource(R.string.color_scheme_rose)
    "cyan" -> stringResource(R.string.color_scheme_cyan)
    else -> stringResource(R.string.color_scheme_green)
}

/**
 * Mirrors the setup wizard's storage-access toggle: turn it on and, if needed,
 * jump straight to the system MANAGE_EXTERNAL_STORAGE grant screen.
 *
 * Works on both backends: QEMU shares Downloads via in-process virtio-9p, AVF
 * via an in-process 9p2000.L server the guest mounts over vsock
 * (AvfDownloadsShare) — no SharedPath, no privileged system-app install needed.
 * Only gated on the VM being stopped, since the share is wired up at boot.
 */
@Composable
private fun DownloadsSharingRow(
    enabled: Boolean,
    vmNotRunning: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val canManageAllFiles = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
    val writeStoragePermLauncher = rememberLauncherForActivityResult(RequestPermission()) { _ -> }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.R)
    fun openAllFilesAccessSettings() {
        context.startActivity(
            Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:${context.packageName}"),
            )
        )
    }

    fun toggleDownloadsSharing(checked: Boolean) {
        onToggle(checked)
        if (checked) {
            if (canManageAllFiles && !Environment.isExternalStorageManager()) {
                openAllFilesAccessSettings()
            } else if (!canManageAllFiles &&
                ContextCompat.checkSelfPermission(
                    context, android.Manifest.permission.WRITE_EXTERNAL_STORAGE
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                writeStoragePermLauncher.launch(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
        }
    }

    PodroidListRow(
        label = stringResource(R.string.downloads_sharing),
        onClick = { if (vmNotRunning) toggleDownloadsSharing(!enabled) },
        rightSlot = {
            PodroidSwitch(
                checked = enabled,
                onCheckedChange = { checked -> toggleDownloadsSharing(checked) },
                enabled = vmNotRunning,
            )
        },
    )
    // State where the folder actually appears: the switch alone never told the
    // user that it lands at /mnt/downloads, so there was nothing to type in the
    // guest. Both backends use the same path (QEMU virtio-9p, AVF's vsock
    // 9p2000.L server). Shown unconditionally — even on Windows, where the guest
    // has no 9p client driver and reaches the folder over FTP instead.
    Text(
        text = stringResource(R.string.downloads_sharing_mount_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
    )
}

/**
 * Mirrors [DownloadsSharingRow] for USB device passthrough. Permission is asked
 * per-device at attach time (no upfront system grant), so this is just an opt-in
 * switch. Adds a USB controller to the QEMU launch line, so it's only editable
 * while the VM is stopped. Disabled on AVF: that backend has no QMP channel and
 * cannot pass a device through.
 */
@Composable
private fun UsbPassthroughRow(
    enabled: Boolean,
    vmNotRunning: Boolean,
    available: Boolean,
    activeBackendId: String,
    onToggle: (Boolean) -> Unit,
) {
    PodroidListRow(
        label = stringResource(R.string.usb_passthrough_settings_label),
        onClick = { if (vmNotRunning && available) onToggle(!(enabled && available)) },
        rightSlot = {
            PodroidSwitch(
                checked = enabled && available,
                onCheckedChange = onToggle,
                enabled = vmNotRunning && available,
            )
        },
    )
    Text(
        text = if (available) {
            stringResource(R.string.usb_passthrough_settings_description_available)
        } else {
            stringResource(R.string.usb_passthrough_settings_description_unavailable, activeBackendId)
        },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(
            start = PodroidTokens.Spacing.MD,
            end = PodroidTokens.Spacing.MD,
            bottom = PodroidTokens.Spacing.SM,
        ),
    )
}

@Composable
private fun AdvancedFieldsBlock(
    isWindowsMode: Boolean,
    qemuExtraArgs: String,
    windowsQemuExtraArgs: String,
    kernelExtraCmdline: String,
    onQemuChange: (String) -> Unit,
    onWindowsQemuChange: (String) -> Unit,
    onKernelChange: (String) -> Unit,
    onQemuReset: () -> Unit,
    onWindowsQemuReset: () -> Unit,
    onKernelReset: () -> Unit,
    enabled: Boolean,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.MD),
        modifier = Modifier.padding(
            top = PodroidTokens.Spacing.SM,
            bottom = PodroidTokens.Spacing.MD,
        ),
    ) {
        if (!enabled) {
            Text(
                text = stringResource(R.string.stop_vm_before_edit),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        // One field, two stored sets: the boot profile decides which is shown
        // and edited, so the box always matches the VM that will start.
        AdvancedTextSetting(
            label = stringResource(
                if (isWindowsMode) R.string.extra_windows_qemu_args else R.string.extra_qemu_args
            ),
            helper = stringResource(
                if (isWindowsMode) R.string.windows_qemu_args_helper else R.string.qemu_args_helper
            ),
            value = if (isWindowsMode) windowsQemuExtraArgs else qemuExtraArgs,
            enabled = enabled,
            onValueChange = if (isWindowsMode) onWindowsQemuChange else onQemuChange,
            onReset = if (isWindowsMode) onWindowsQemuReset else onQemuReset,
            minLines = 4,
        )
        AdvancedTextSetting(
            label = stringResource(R.string.extra_kernel_cmdline),
            helper = stringResource(R.string.kernel_cmdline_helper),
            value = kernelExtraCmdline,
            enabled = enabled,
            onValueChange = onKernelChange,
            onReset = onKernelReset,
            minLines = 2,
        )
    }
}

@Composable
private fun AdvancedTextSetting(
    label: String,
    helper: String,
    value: String,
    enabled: Boolean,
    onValueChange: (String) -> Unit,
    onReset: () -> Unit,
    minLines: Int,
) {
    // Editing is local; we only persist when the field loses focus. Avoids
    // round-tripping every keystroke through DataStore on a multi-line config field.
    // Don't reset local edits on every external emit — only sync when the upstream
    // value actually drifts from what we have buffered (e.g. a Reset tap).
    val localState = remember { mutableStateOf(value) }
    var localValue by localState
    LaunchedEffect(value) {
        if (localValue != value) localValue = value
    }
    var hadFocus by remember { mutableStateOf(false) }

    // Commit a pending edit on dispose: persistence only happens on focus loss,
    // but pressing system back while the field is still focused disposes the
    // composable without a focus-change event, silently dropping the edit.
    // rememberUpdatedState so onDispose sees the latest buffered/upstream values.
    val currentUpstream by rememberUpdatedState(value)
    val currentOnValueChange by rememberUpdatedState(onValueChange)
    DisposableEffect(Unit) {
        onDispose {
            if (hadFocus && localState.value != currentUpstream) {
                currentOnValueChange(localState.value)
            }
        }
    }
    var showResetConfirm by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = localValue,
            onValueChange = { localValue = it },
            label = { Text(label) },
            enabled = enabled,
            singleLine = false,
            minLines = minLines,
            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { state ->
                    if (state.isFocused) {
                        hadFocus = true
                    } else if (hadFocus && localValue != value) {
                        onValueChange(localValue)
                    }
                },
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = helper,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { showResetConfirm = true }, enabled = enabled) {
                Text(stringResource(R.string.reset))
            }
        }
    }

    if (showResetConfirm) {
        AlertDialog(
            onDismissRequest = { showResetConfirm = false },
            title = { Text(stringResource(R.string.reset_field_confirm_title, label)) },
            text = { Text(stringResource(R.string.reset_field_confirm_body)) },
            confirmButton = {
                TextButton(onClick = {
                    onReset()
                    showResetConfirm = false
                }) {
                    Text(stringResource(R.string.reset), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetConfirm = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

/** Status line for the Linux payload import; null while idle. */
private fun importStatusOf(
    state: SettingsViewModel.LinuxImportState,
    context: android.content.Context,
): String? = when (state) {
    SettingsViewModel.LinuxImportState.Idle -> null
    SettingsViewModel.LinuxImportState.Importing -> context.getString(R.string.settings_linux_importing)
    SettingsViewModel.LinuxImportState.Done -> context.getString(R.string.settings_linux_import_ok)
    SettingsViewModel.LinuxImportState.Failed -> context.getString(R.string.settings_linux_import_failed)
    is SettingsViewModel.LinuxImportState.Missing -> context.getString(
        R.string.settings_linux_import_missing, state.files.joinToString(", ")
    )
}
