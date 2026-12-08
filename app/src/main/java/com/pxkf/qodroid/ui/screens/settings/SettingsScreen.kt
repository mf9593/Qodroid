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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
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
import com.pxkf.qodroid.data.repository.MAX_PORT_FORWARD_RULES
import com.pxkf.qodroid.data.repository.PortForwardRepository
import com.pxkf.qodroid.data.repository.PortForwardRule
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
    embedded: Boolean = false,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val ui by viewModel.uiState.collectAsStateWithLifecycle()
    val portForwardRules by viewModel.portForwardRules.collectAsStateWithLifecycle()
    val vmState by viewModel.vmState.collectAsStateWithLifecycle()
    val exportError by viewModel.exportError.collectAsStateWithLifecycle()
    val portForwardPartialWarning by viewModel.portForwardPartialWarning.collectAsStateWithLifecycle()
    val usbPassthrough by viewModel.usbPassthroughEnabled.collectAsStateWithLifecycle()
    val autostartOnBoot by viewModel.autostartOnBoot.collectAsStateWithLifecycle()
    val autoCheckUpdates by viewModel.autoCheckUpdates.collectAsStateWithLifecycle()
    val clearQemuLogOnBoot by viewModel.clearQemuLogOnBoot.collectAsStateWithLifecycle()

    // rememberSaveable: changing the language calls activity.recreate(), which
    // would otherwise silently close any open dialog and collapse Advanced.
    var advancedExpanded by rememberSaveable { mutableStateOf(false) }
    var showAddDialog by rememberSaveable { mutableStateOf(false) }
    var showResetDialog by rememberSaveable { mutableStateOf(false) }
    var showLanguageDialog by rememberSaveable { mutableStateOf(false) }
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
                    darkTheme = ui.darkTheme,
                    onDarkThemeChange = viewModel::setDarkTheme,
                    dynamicColorEnabled = ui.dynamicColorEnabled,
                    onDynamicColorChange = viewModel::setDynamicColorEnabled,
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
                val virtioFs by viewModel.virtioFsEnabled.collectAsStateWithLifecycle()
                DownloadsSharingRow(
                    enabled = ui.storageAccessEnabled,
                    vmNotRunning = vmNotRunning,
                    vmMode = ui.vmMode,
                    virtioFsOn = virtioFs,
                    onToggle = { viewModel.setStorageAccessEnabled(it) },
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

                // No About section: build identity, the log actions and the
                // docs link all live on the About page now, one tap away from
                // the top bar on every page including this one.

                Spacer(Modifier.height(PodroidTokens.Spacing.XL2))
            }
        }
    }

    if (showAddDialog) {
        AddPortForwardDialog(
            onDismiss = { showAddDialog = false },
            tableFull = portForwardRules.size >= MAX_PORT_FORWARD_RULES,
            onAdd = { hostPort, guestPort, protocol ->
                // Only close the dialog when the rule was actually added.
                // addPortForward returns false if the (hostPort, protocol) pair
                // already exists; in that case the dialog stays open with an error.
                val added = viewModel.addPortForward(hostPort, guestPort, protocol)
                if (added) showAddDialog = false
                added
            },
        )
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
}

@Composable
private fun AppearanceSection(
    darkTheme: Boolean,
    onDarkThemeChange: (Boolean) -> Unit,
    dynamicColorEnabled: Boolean,
    onDynamicColorChange: (Boolean) -> Unit,
) {
    PodroidSectionLabel(stringResource(R.string.appearance))
    PodroidListRow(
        label = stringResource(R.string.dark_theme),
        onClick = { onDarkThemeChange(!darkTheme) },
        rightSlot = {
            PodroidSwitch(
                checked = darkTheme,
                onCheckedChange = onDarkThemeChange,
            )
        },
    )
    PodroidListRow(
        label = stringResource(R.string.dynamic_color),
        onClick = { onDynamicColorChange(!dynamicColorEnabled) },
        rightSlot = {
            PodroidSwitch(
                checked = dynamicColorEnabled,
                onCheckedChange = onDynamicColorChange,
            )
        },
    )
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

@Composable
private fun PortForwardSection(
    rules: List<PortForwardRule>,
    sshEnabled: Boolean,
    onAdd: () -> Unit,
    onRemove: (PortForwardRule) -> Unit,
    onClean: () -> Unit,
) {
    var showCleanConfirm by remember { mutableStateOf(false) }

    PodroidListRow(
        label = stringResource(R.string.port_forwards_count, rules.size),
        rightSlot = {
            Row(horizontalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.SM)) {
                if (rules.isNotEmpty()) {
                    PodroidInlineAction(
                        label = stringResource(R.string.port_forwards_clean),
                        onClick = { showCleanConfirm = true },
                    )
                }
                PodroidInlineAction(label = stringResource(R.string.add_btn), onClick = onAdd)
            }
        },
    )

    // The forwards Podroid sets up itself. They never appear in the rule list
    // because they are not user rules, which left people reading netstat in the
    // guest and guessing what had claimed a port, or trying to add a rule on one
    // and getting a refusal with no visible reason.
    ReservedForwardRow(
        hostPort = PodroidService.SSH_HOST_PORT,
        guestPort = 22,
        purpose = stringResource(
            if (sshEnabled) R.string.port_forward_purpose_ssh else R.string.port_forward_purpose_ssh_off
        ),
        dimmed = !sshEnabled,
    )
    ReservedForwardRow(
        hostPort = X11Constants.VNC_PORT,
        guestPort = X11Constants.VNC_PORT,
        purpose = stringResource(R.string.port_forward_purpose_vnc),
        dimmed = false,
    )
    ReservedForwardRow(
        hostPort = X11Constants.QEMU_VNC_PORT,
        guestPort = null,
        purpose = stringResource(R.string.port_forward_purpose_vnc_qemu),
        dimmed = false,
    )
    ReservedForwardRow(
        hostPort = X11Constants.AUDIO_PORT,
        guestPort = X11Constants.AUDIO_PORT,
        purpose = stringResource(R.string.port_forward_purpose_audio),
        dimmed = false,
    )
    LazyColumn(
        modifier = Modifier.heightIn(max = 360.dp),
    ) {
        items(rules, key = { "${it.protocol}:${it.hostPort}" }) { rule ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = PodroidTokens.Spacing.SM),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "${rule.hostPort} → ${rule.guestPort} (${rule.protocol})",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontFamily = PodroidTokens.mono(),
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { onRemove(rule) }) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = stringResource(R.string.remove),
                        tint = MaterialTheme.colorScheme.error,
                    )
                }
            }
            HorizontalDivider(
                color = MaterialTheme.colorScheme.outline,
                thickness = 1.dp,
            )
        }
    }

    if (showCleanConfirm) {
        AlertDialog(
            onDismissRequest = { showCleanConfirm = false },
            title = { Text(stringResource(R.string.port_forwards_clean_confirm_title)) },
            text = { Text(stringResource(R.string.port_forwards_clean_confirm_body, rules.size)) },
            confirmButton = {
                TextButton(onClick = {
                    onClean()
                    showCleanConfirm = false
                }) {
                    Text(stringResource(R.string.port_forwards_clean_confirm_btn), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showCleanConfirm = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

/** One of Podroid's own forwards: shown for reference, with no delete action. */
@Composable
private fun ReservedForwardRow(
    hostPort: Int,
    guestPort: Int?,
    purpose: String,
    dimmed: Boolean,
) {
    val tint = MaterialTheme.colorScheme.onSurfaceVariant
        .copy(alpha = if (dimmed) 0.5f else 1f)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = PodroidTokens.Spacing.SM),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = if (guestPort == null) "$hostPort (tcp)"
                   else "$hostPort → $guestPort (tcp)",
            style = MaterialTheme.typography.bodyMedium,
            color = tint,
            fontFamily = PodroidTokens.mono(),
        )
        Text(
            text = purpose,
            style = MaterialTheme.typography.bodySmall,
            color = tint,
        )
    }
    HorizontalDivider(
        color = MaterialTheme.colorScheme.outline,
        thickness = 1.dp,
    )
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
    vmMode: VmMode,
    virtioFsOn: Boolean,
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
    // The share is virtio-9p, and virtio-win ships no 9p client driver — a
    // Windows guest never sees the `downloads` tag. Say so instead of letting the
    // switch look functional. When virtiofs is opted in the Windows guest has a
    // real transport (WinFsp + viofs), so this warning does not apply.
    //
    // Otherwise state where the folder actually appears: the switch alone never
    // told the user that it lands at /mnt/downloads, so there was nothing to
    // type in the guest. Both backends use the same path (QEMU virtio-9p,
    // AVF's vsock 9p2000.L server).
    if (vmMode == VmMode.WINDOWS && !virtioFsOn) {
        Text(
            text = stringResource(R.string.downloads_sharing_windows_unsupported),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
    } else {
        Text(
            text = stringResource(R.string.downloads_sharing_mount_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
    }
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
private fun AddPortForwardDialog(
    onDismiss: () -> Unit,
    // The repository refuses rules past its ceiling. Checking here too keeps the
    // message truthful: without it a refusal would surface as "already forwarded".
    tableFull: Boolean,
    // Returns true if the rule was added, false if it was a duplicate.
    // The dialog shows an error and stays open on false.
    onAdd: (hostPort: Int, guestPort: Int, protocol: String) -> Boolean,
) {
    var hostPort by remember { mutableStateOf("") }
    var guestPort by remember { mutableStateOf("") }
    var protocol by remember { mutableStateOf("tcp") }
    var error by remember { mutableStateOf<String?>(null) }
    val invalidPortsMsg = stringResource(R.string.enter_valid_ports)
    val context = LocalContext.current

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.add_port_forward)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = hostPort,
                    onValueChange = { hostPort = it; error = null },
                    label = { Text(stringResource(R.string.android_port)) },
                    placeholder = { Text(stringResource(R.string.e_g_8080)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = guestPort,
                    onValueChange = { guestPort = it; error = null },
                    label = { Text(stringResource(R.string.vm_port)) },
                    placeholder = { Text(stringResource(R.string.e_g_80)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("tcp", "udp", "both").forEach { proto ->
                        FilterChip(
                            selected = protocol == proto,
                            onClick = { protocol = proto },
                            label = {
                                Text(
                                    proto.uppercase(),
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            },
                            shape = RoundedCornerShape(PodroidTokens.Radius.Chip),
                            colors = PodroidChipColors(),
                        )
                    }
                }
                if (error != null) {
                    Text(
                        text = error!!,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val hp = hostPort.toIntOrNull()
                val gp = guestPort.toIntOrNull()
                if (hp == null || gp == null || hp !in 1..65535 || gp !in 1..65535) {
                    error = invalidPortsMsg
                    return@TextButton
                }
                if (hp in PortForwardRepository.RESERVED_HOST_PORTS) {
                    error = context.getString(R.string.port_reserved, hp)
                    return@TextButton
                }
                if (tableFull) {
                    error = context.getString(R.string.port_forward_table_full, MAX_PORT_FORWARD_RULES)
                    return@TextButton
                }
                val added = onAdd(hp, gp, protocol)
                if (!added) error = context.getString(R.string.port_already_forwarded, hp, protocol.uppercase())
            }) {
                Text(stringResource(R.string.add))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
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
