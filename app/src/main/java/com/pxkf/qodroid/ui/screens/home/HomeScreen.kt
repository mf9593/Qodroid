package com.pxkf.qodroid.ui.screens.home

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.MonitorHeart
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.windowsizeclass.WindowHeightSizeClass
import androidx.compose.material3.windowsizeclass.WindowSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import android.os.Environment
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

import java.io.File
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pxkf.qodroid.BuildConfig
import com.pxkf.qodroid.R
import com.pxkf.qodroid.engine.LinuxBootMode
import com.pxkf.qodroid.engine.VmArch
import com.pxkf.qodroid.engine.VmMode
import com.pxkf.qodroid.engine.VmState
import com.pxkf.qodroid.engine.avf.AvfFailureGuidance
import com.pxkf.qodroid.pocketnt.PocketNTHost
import com.pxkf.qodroid.service.PodroidService
import com.pxkf.qodroid.ui.components.AdaptiveContainer
import com.pxkf.qodroid.ui.components.PermissionRows
import com.pxkf.qodroid.ui.components.PodroidDestructiveButton
import com.pxkf.qodroid.ui.components.PodroidGhostButton
import com.pxkf.qodroid.ui.components.PodroidListRow
import com.pxkf.qodroid.ui.components.PodroidListRow
import com.pxkf.qodroid.ui.components.PodroidPrimaryButton
import com.pxkf.qodroid.ui.components.PodroidSectionLabel
import com.pxkf.qodroid.ui.components.PodroidStatus
import com.pxkf.qodroid.ui.components.PodroidStatusColors
import com.pxkf.qodroid.ui.components.PodroidSwitch
import com.pxkf.qodroid.ui.components.PodroidTopBar
import com.pxkf.qodroid.ui.components.rememberFloatingNavBottomInset
import com.pxkf.qodroid.ui.theme.PodroidTokens
import com.pxkf.qodroid.ui.theme.podroidGlassBorder
import com.pxkf.qodroid.ui.theme.podroidGlassFill
import com.pxkf.qodroid.util.AppPermission
import com.pxkf.qodroid.util.AppPermissions
import com.pxkf.qodroid.util.CpuTemperatureReader
import com.pxkf.qodroid.util.isGranted
import com.pxkf.qodroid.util.missing
import com.pxkf.qodroid.util.openAppDetailsSettings
import com.pxkf.qodroid.util.requestBatteryOptimizationExemption

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    windowSizeClass: WindowSizeClass,
    onNavigateToTerminal: () -> Unit,
    onNavigateToX11: () -> Unit = {},
    onNavigateToStatus: () -> Unit,
    onNavigateToDisk: () -> Unit,
    onNavigateToPortForward: () -> Unit,
    onNavigateToPackageManager: () -> Unit = {},
    onNavigateToQemuSettings: () -> Unit = {},
    onNavigateToPocketNT: () -> Unit = {},
    embedded: Boolean = false,
    hasStorageAccess: Boolean = true,
    onRequestStorageAccess: () -> Unit = {},
    viewModel: HomeViewModel = hiltViewModel(),
) {
    // Declared here (not inside the layout) so the picker survives the
    // recompose that confirming a selection causes.
    var showImagePicker by remember { mutableStateOf(false) }
    // Which boot profile opened the create-image dialog; null = closed. Drives
    // both the dialog's on-disk format default and which settings field the
    // created path is written to.
    var createImageTarget by remember { mutableStateOf<HomeViewModel.ImageTarget?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }
    val imageCreateMessage by viewModel.imageCreateMessage.collectAsStateWithLifecycle()
    var showLinuxDiskPicker by remember { mutableStateOf(false) }
    var showLinuxIsoPicker by remember { mutableStateOf(false) }
    var showWindowsIsoPicker by remember { mutableStateOf(false) }
    var showDriverIsoPicker by remember { mutableStateOf(false) }
    // Reachable from inside the disk chooser: the library is a shortcut, never
    // a restriction, so browsing files stays one tap away even when empty.
    var showCustomImagePicker by remember { mutableStateOf(false) }
    var showLinuxCustomPicker by remember { mutableStateOf(false) }
    // Optional second data disk (mode-agnostic: works for Windows and Linux).
    var showSecondDiskPicker by remember { mutableStateOf(false) }
    var showSecondDiskCustomPicker by remember { mutableStateOf(false) }
    // Graceful ACPI shutdown vs. hard teardown get separate confirmations, so
    // the destructive one can say plainly that it equals pulling the cord.
    var showPowerOffConfirm by remember { mutableStateOf(false) }
    var showForceStopConfirm by remember { mutableStateOf(false) }
    var powerOffMessage by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val floatingNavInset = rememberFloatingNavBottomInset()
    // Battery temperature: driven by the registered ACTION_BATTERY_CHANGED
    // receiver below (no per-second sticky-broadcast polling). The pre-start gate
    // still re-reads it fresh at the moment of the tap.
    var showHighTempWarning by remember { mutableStateOf(false) }
    var pendingHighTemp by remember { mutableStateOf(0f) }
    val batteryTempC = rememberBatteryTemperatureC()
    // CPU core temperature: the hottest thermal zone, sampled once a second so the
    // readout tracks throttling while the VM runs. No root / no permission needed.
    val cpuTempC = rememberCpuTemperatureC()
    // Start is gated on temperature: a hot phone ramps every core under VM load, so
    // surface the risk and let the user decide rather than silently cooking the device.
    val tempGatedStart: () -> Unit = {
        val temp = readBatteryTemperatureC(context)
        if (temp >= HIGH_TEMP_THRESHOLD_C) {
            pendingHighTemp = temp
            showHighTempWarning = true
        } else {
            viewModel.startPodroid()
        }
    }
    val vmState by viewModel.vmState.collectAsStateWithLifecycle()
    val bootStage by viewModel.bootStage.collectAsStateWithLifecycle()
    val updateInfo by viewModel.updateInfo.collectAsStateWithLifecycle()
    val meta by viewModel.meta.collectAsStateWithLifecycle()
    val uptimeTick by viewModel.uptimeTicker.collectAsStateWithLifecycle()
    val showAvfHint by viewModel.showAvfHint.collectAsStateWithLifecycle()
    val showBackendFallbackBanner by viewModel.backendFallbackBanner.collectAsStateWithLifecycle()
    val avfBootFailure by viewModel.avfBootFailure.collectAsStateWithLifecycle()
    val avfFailureAdvice by viewModel.avfFailureAdvice.collectAsStateWithLifecycle()
    val avfNetWorkaroundFailed by viewModel.avfNetWorkaroundFailed.collectAsStateWithLifecycle()
    val stopping by viewModel.stopping.collectAsStateWithLifecycle()
    val vmMode by viewModel.vmMode.collectAsStateWithLifecycle()
    val vmArch by viewModel.vmArch.collectAsStateWithLifecycle()
    val pocketntSelected by viewModel.pocketntSelected.collectAsStateWithLifecycle()
    val customImagePath by viewModel.customImagePath.collectAsStateWithLifecycle()
    val secondDiskPath by viewModel.secondDiskPath.collectAsStateWithLifecycle()
    // The second data disk is QEMU-only (see attachSecondDisk); hide the slot on
    // AVF where picking a drive would silently do nothing.
    val activeBackendId by viewModel.backendId.collectAsStateWithLifecycle()
    val secondDiskAvailable = activeBackendId != "avf"
    val linuxBootMode by viewModel.linuxBootMode.collectAsStateWithLifecycle()
    val showBootOrder = !pocketntSelected && (vmMode == VmMode.WINDOWS ||
        (vmMode == VmMode.LINUX && linuxBootMode == LinuxBootMode.UEFI_DISK))
    val linuxDiskPath by viewModel.linuxDiskPath.collectAsStateWithLifecycle()
    val registeredDisks by viewModel.registeredDisks.collectAsStateWithLifecycle()
    val linuxIsoPath by viewModel.linuxIsoPath.collectAsStateWithLifecycle()
    val windowsIsoPath by viewModel.windowsIsoPath.collectAsStateWithLifecycle()
    val windowsDriverIsoPath by viewModel.windowsDriverIsoPath.collectAsStateWithLifecycle()
    val bootFromIso by viewModel.bootFromIso.collectAsStateWithLifecycle()
    val vncEnabled by viewModel.vncEnabled.collectAsStateWithLifecycle()
    val vncExpose by viewModel.vncExpose.collectAsStateWithLifecycle()
    val uefiEnabled by viewModel.uefiEnabled.collectAsStateWithLifecycle()
    val vncStatus by viewModel.vncStatus.collectAsStateWithLifecycle()
    val guestHung by viewModel.guestHungSuspected.collectAsStateWithLifecycle()

    val isRunning  = vmState is VmState.Running
    val isStarting = vmState is VmState.Starting
    // Stop is asynchronous: the engine stays Running/Starting until teardown
    // finishes, so gate the indicator on the engine's stopping signal while the
    // state is still active. The instant state goes terminal, this falls back to
    // normal Stopped/Error rendering regardless of signal/state flip ordering.
    val isStopping = stopping && (isRunning || isStarting)
    // The boot profile is read once, when the VM starts, so the selector is
    // pointless (and misleading) while a VM is up or coming up.
    val showBootMode = !isRunning && !isStarting && !isStopping
    val vmNotRunning = showBootMode
    // A live VM always owns the Home status/actions; PocketNT mode takes over
    // as soon as the VM is idle and the architecture row has PocketNT selected.
    val pocketntMode = pocketntSelected && showBootMode
    val uptimeLabel = viewModel.uptimeLabel(uptimeTick)
    // Cache the ConnectivityManager binder call so it doesn't re-run on every
    // 1 Hz tick or incidental recomposition, but refresh it on ON_RESUME so a
    // Wi-Fi / hotspot change (the headline SSH use case) shows the new address
    // instead of a stale one for the screen's lifetime.
    var phoneIp by remember { mutableStateOf(viewModel.phoneIp()) }
    // Bumped on ON_RESUME (and after a grant attempt) so the missing-permissions
    // list is re-read from the live OS grant state, e.g. after the user comes
    // back from the system settings screen.
    var permissionsGrantVersion by remember { mutableIntStateOf(0) }
    var pocketntRefresh by remember { mutableIntStateOf(0) }
    val missingPermissions = remember(permissionsGrantVersion) { AppPermissions.missing(context) }
    var permissionsCardDismissed by rememberSaveable { mutableStateOf(false) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                phoneIp = viewModel.phoneIp()
                permissionsGrantVersion++
                pocketntRefresh++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    // Re-read on resume so an install done inside PocketNT flips the Home
    // status from "setup needed" to "ready" when the user comes back.
    val pocketntUnsupported = remember(pocketntRefresh) { PocketNTHost.unsupportedReason(context) }
    val pocketntInstalled = remember(pocketntRefresh) { PocketNTHost.rootfsInstalled(context) }
    val pocketntImages = remember(pocketntRefresh) { PocketNTHost.existingImages() }

    val notifPermLauncher = rememberLauncherForActivityResult(RequestPermission()) { granted ->
        if (!granted) {
            val activity = context as? Activity
            if (activity != null &&
                !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.POST_NOTIFICATIONS)
            ) {
                AppPermissions.openAppDetailsSettings(context)
            }
        }
        permissionsGrantVersion++
    }
    fun grantPermission(permission: AppPermission) {
        when (permission) {
            AppPermission.NOTIFICATIONS -> notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            AppPermission.BATTERY_OPTIMIZATION -> AppPermissions.requestBatteryOptimizationExemption(context)
        }
    }

    updateInfo?.let { info ->
        AlertDialog(
            onDismissRequest = { viewModel.dismissUpdate() },
            icon  = { Icon(Icons.Default.SystemUpdate, contentDescription = stringResource(R.string.update_available)) },
            title = { Text(stringResource(R.string.update_available)) },
            text  = { Text(stringResource(R.string.version_available, info.latestVersion, BuildConfig.VERSION_NAME)) },
            confirmButton = {
                TextButton(onClick = {
                    // Guard against ActivityNotFoundException (no browser) or a
                    // blank/malformed releaseUrl from the remote JSON source.
                    // Surface a toast on failure so the tap isn't a silent no-op.
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(info.releaseUrl)))
                    }.onFailure {
                        android.widget.Toast.makeText(
                            context,
                            context.getString(R.string.update_open_failed),
                            android.widget.Toast.LENGTH_LONG,
                        ).show()
                    }
                    viewModel.dismissUpdate()
                }) { Text(stringResource(R.string.download)) }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissUpdate() }) { Text(stringResource(R.string.later)) }
            },
        )
    }

    // A guest that hangs on its way out keeps QEMU alive and "running": the
    // screen is black, no ACPI poweroff arrives, so nothing ever ends the VM.
    // Offer the way out instead of leaving the user with a dead picture.
    if (guestHung && vmState is VmState.Running) {
        AlertDialog(
            onDismissRequest = { viewModel.dismissGuestHungNotice() },
            icon  = { Icon(Icons.Default.Warning, contentDescription = null) },
            title = { Text(stringResource(R.string.guest_hung_title)) },
            text  = { Text(stringResource(R.string.guest_hung_message)) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.dismissGuestHungNotice()
                    viewModel.forceStopVm()
                }) { Text(stringResource(R.string.guest_hung_force_stop)) }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissGuestHungNotice() }) {
                    Text(stringResource(R.string.guest_hung_keep_waiting))
                }
            },
        )
    }

    // Graceful shutdown: the ACPI power button, the same call the X11 floating
    // menu makes. Windows has no X11 session, so this is the only place that
    // guest can reach a clean shutdown from.
    if (showPowerOffConfirm) {
        AlertDialog(
            onDismissRequest = { showPowerOffConfirm = false },
            icon  = { Icon(Icons.Default.PowerSettingsNew, contentDescription = null) },
            title = { Text(stringResource(R.string.home_power_off)) },
            text  = { Text(stringResource(R.string.home_power_off_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    showPowerOffConfirm = false
                    viewModel.powerOffGuest { _, msg -> powerOffMessage = msg }
                }) { Text(stringResource(R.string.ok)) }
            },
            dismissButton = {
                TextButton(onClick = { showPowerOffConfirm = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    // Hard teardown: QEMU is killed without telling the guest, so the wording
    // says plainly what that costs before the tap commits.
    if (showForceStopConfirm) {
        AlertDialog(
            onDismissRequest = { showForceStopConfirm = false },
            icon  = { Icon(Icons.Default.Warning, contentDescription = null) },
            title = { Text(stringResource(R.string.home_force_stop)) },
            text  = { Text(stringResource(R.string.home_force_stop_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    showForceStopConfirm = false
                    viewModel.forceStopVm()
                }) { Text(stringResource(R.string.ok)) }
            },
            dismissButton = {
                TextButton(onClick = { showForceStopConfirm = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    // Pre-start thermal gate: VM bring-up ramps every core and can push an already-hot
    // phone into throttling or worse, so block the start and make the risk explicit.
    if (showHighTempWarning) {
        AlertDialog(
            onDismissRequest = { showHighTempWarning = false },
            icon  = { Icon(Icons.Default.Warning, contentDescription = null) },
            title = { Text(stringResource(R.string.home_high_temp_title)) },
            text  = { Text(stringResource(R.string.home_high_temp_message, pendingHighTemp)) },
            confirmButton = {
                TextButton(onClick = {
                    showHighTempWarning = false
                    viewModel.startPodroid()
                }) { Text(stringResource(R.string.home_high_temp_continue)) }
            },
            dismissButton = {
                TextButton(onClick = { showHighTempWarning = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    Scaffold(
        // Embedded in the home pager: HomePagerHost already pads the status
        // bar once, so the Scaffold must not add its own system-bar inset —
        // otherwise the content gets a double gap below the (removed) top bar.
        contentWindowInsets = if (embedded) {
            WindowInsets(0)
        } else {
            ScaffoldDefaults.contentWindowInsets
        },
        topBar = if (embedded) {
            {}
        } else {
            {
                PodroidTopBar(
                    title = stringResource(R.string.app_name),
                    actions = {
                        IconButton(onClick = onNavigateToStatus) {
                            Icon(Icons.Default.MonitorHeart, contentDescription = stringResource(R.string.status_page_title))
                        }
                        IconButton(onClick = onNavigateToQemuSettings) {
                            Icon(Icons.Default.Build, contentDescription = stringResource(R.string.home_action_qemu))
                        }
                    },
                )
            }
        },
        containerColor = Color.Transparent,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
    ) { innerPadding ->
        val isCompactHeight = windowSizeClass.heightSizeClass == WindowHeightSizeClass.Compact
        AdaptiveContainer(
            windowSizeClass = windowSizeClass,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            maxWidth = if (isCompactHeight) 900 else 600,
        ) {
            if (isCompactHeight) {
                // Landscape phone / split-screen: two independent columns.
                // The VM status card sits at the top of the left column with the
                // mode/architecture card directly below it, leaving the right
                // action stack more vertical room. Both columns scroll on their
                // own so neither side pushes the other away.
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = PodroidTokens.Spacing.XL2, vertical = PodroidTokens.Spacing.MD),
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                    ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .padding(end = PodroidTokens.Spacing.XL2)
                            .verticalScroll(rememberScrollState()),
                        // Same spacing contract as the portrait branch: the
                        // cards above used to carry their own bottom padding,
                        // which double-stacked under a spacedBy column.
                        verticalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.MD),
                    ) {
                        if (missingPermissions.isNotEmpty() && !permissionsCardDismissed) {
                            PermissionsNeededCard(
                                permissions = missingPermissions,
                                onGrant = ::grantPermission,
                                onDismiss = { permissionsCardDismissed = true },
                            )
                        }
                        if (showAvfHint) {
                            AvfHintBanner(onDismiss = { viewModel.dismissAvfHint() })
                        }
                        if (showBackendFallbackBanner) {
                            AvfFallbackBanner()
                        }
                        HomeHeroCard {
                            if (pocketntMode) {
                                PocketNTHomeStatus(
                                    unsupported = pocketntUnsupported,
                                    installed = pocketntInstalled,
                                )
                            } else {
                                HomeStatusBlock(
                                    isStarting, isRunning, isStopping, vmState, bootStage, meta, uptimeLabel,
                                    batteryTempC = batteryTempC,
                                    cpuTempC = cpuTempC,
                                    avfBootFailure = avfBootFailure,
                                    avfFailureAdvice = avfFailureAdvice,
                                    avfNetWorkaroundFailed = avfNetWorkaroundFailed,
                                    onUseOneCore = { viewModel.useOneCoreAndRetry() },
                                    onSwitchToQemu = { viewModel.switchToQemuAndRetry() },
                                    onRetry = { viewModel.restartVm() },
                                    vmMode = vmMode,
                                    vmArch = vmArch,
                                )
                                HomeDataSection(
                                    isRunning, isStopping, vmState, meta, phoneIp, vmArch,
                                    onNavigateToPortForward,
                                )
                            }
                        }
                        if (showBootMode) {
                            HomeModeCard(
                                selected = vmMode,
                                selectedArch = vmArch,
                                customImagePath = customImagePath,
                                onSelect = viewModel::setVmMode,
                                onSelectArch = viewModel::setVmArch,
                                pocketntSelected = pocketntMode,
                                onSelectPocketNT = { viewModel.setPocketntSelected(true) },
                                linuxBootMode = linuxBootMode,
                                isX86 = vmArch == VmArch.X86_64,
                                onSelectLinuxBootMode = viewModel::setLinuxBootMode,
                                showBootOrder = showBootOrder,
                                bootFromIso = bootFromIso,
                                bootOrderEnabled = vmNotRunning,
                                onBootFromIsoChange = viewModel::setBootFromIso,
                                compact = true,
                            )
                        }
                        if (showBootMode && pocketntMode) {
                            HomeHeroCard {
                                PocketNTHomeDetails(
                                    unsupported = pocketntUnsupported,
                                    installed = pocketntInstalled,
                                    images = pocketntImages,
                                )
                            }
                        }
                        if (showBootMode && !pocketntMode) {
                            if (vmMode == VmMode.WINDOWS) {
                                WindowsBootOptions(
                                    customImagePath = customImagePath,
                                    windowsIsoPath = windowsIsoPath,
                                    driverIsoPath = windowsDriverIsoPath,
                                    vncEnabled = vncEnabled,
                                    vncExpose = vncExpose,
                                    uefiEnabled = uefiEnabled,
                                    vmNotRunning = vmNotRunning,
                                    isWindowsMode = true,
                                    isX86 = vmArch == VmArch.X86_64,
                                    vncStatus = vncStatus,
                                    onPickImage = { showImagePicker = true },
                                    onCreateImage = { createImageTarget = HomeViewModel.ImageTarget.WINDOWS },
                                    onPickIso = { showWindowsIsoPicker = true },
                                    onPickDriverIso = { showDriverIsoPicker = true },
                                    onRemoveImage = { viewModel.setCustomImage("") },
                                    onRemoveIso = { viewModel.setWindowsIso("") },
                                    onRemoveDriverIso = { viewModel.setWindowsDriverIso("") },
                                    onVncChange = viewModel::setVncEnabled,
                                    onVncExposeChange = viewModel::setVncExpose,
                                    onUefiChange = viewModel::setUefiEnabled,
                                    hasSecondDiskSlot = secondDiskAvailable,
                                    // Second DATA disk, inline under the boot disk and above the
                                    // ISO. QEMU-only: hidden on AVF, where the drive would
                                    // never be attached.
                                    secondDiskSlot = if (secondDiskAvailable) {
                                        {
                                            SecondDiskOptions(
                                                secondDiskPath = secondDiskPath,
                                                onPick = { showSecondDiskPicker = true },
                                                onRemove = { viewModel.setSecondDisk("") },
                                            inCard = false,
                                            )
                                        }
                                    } else {
                                        {}
                                    },
                                )
                            }
                            LinuxBootOptions(
                                isLinuxMode = vmMode == VmMode.LINUX,
                                linuxBootMode = linuxBootMode,
                                linuxDiskPath = linuxDiskPath,
                                linuxIsoPath = linuxIsoPath,
                                isX86 = vmArch == VmArch.X86_64,
                                vmNotRunning = vmNotRunning,
                                onSelectBootMode = viewModel::setLinuxBootMode,
                                onPickDisk = { showLinuxDiskPicker = true },
                                onCreateDisk = { createImageTarget = HomeViewModel.ImageTarget.LINUX },
                                onPickIso = { showLinuxIsoPicker = true },
                                onRemoveDisk = { viewModel.setLinuxDisk("") },
                                onRemoveIso = { viewModel.setLinuxIso("") },
                                // Second DATA disk, inline under the boot disk and above the
                                // ISO. QEMU-only: hidden on AVF, where the drive would
                                // never be attached.
                                secondDiskSlot = if (secondDiskAvailable) {
                                    {
                                        SecondDiskOptions(
                                            secondDiskPath = secondDiskPath,
                                            onPick = { showSecondDiskPicker = true },
                                            onRemove = { viewModel.setSecondDisk("") },
                                        )
                                    }
                                } else {
                                    {}
                                },
                            )
                        }
                        Spacer(Modifier.height(if (embedded) floatingNavInset else 0.dp))
                        }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.SM),
                    ) {
                        HomeActionButtons(
                            isRunning = isRunning,
                            isStarting = isStarting,
                            isStopping = isStopping,
                            vmState = vmState,
                            isWindowsMode = vmMode == VmMode.WINDOWS,
                            pocketntMode = pocketntMode,
                            pocketntSupported = pocketntUnsupported == null,
                            onOpenPocketNT = { PocketNTHost.launch(context) },
                            onOpenPocketNTDetails = onNavigateToPocketNT,
                            onStart = tempGatedStart,
                            onStop = { viewModel.stopVm() },
                            onForceStop = { showForceStopConfirm = true },
                            onPowerOff = { showPowerOffConfirm = true },
                            onRestart = { viewModel.restartVm() },
                            onOpenTerminal = onNavigateToTerminal,
                            onOpenX11 = onNavigateToX11,
                            onBackup = onNavigateToDisk,
                            onStatus = onNavigateToStatus,
                        )
                        Spacer(Modifier.height(if (embedded) floatingNavInset else 0.dp))
                    }
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = PodroidTokens.Spacing.XL)
                        // Top spacing for the first card. HomeScreen is hosted
                        // inside the pager (embedded = true), where the shared top
                        // bar absorbs the status-bar inset and the pager content
                        // area has no top padding - without this the first card
                        // sits flush against the bar. A plain top padding (rather
                        // than a Spacer) so it does not double-stack with the
                        // spacedBy arrangement below.
                        .padding(
                            top = if (embedded) PodroidTokens.Spacing.LG
                            else PodroidTokens.Spacing.XL
                        ),
                    verticalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.MD),
                ) {
                    if (missingPermissions.isNotEmpty() && !permissionsCardDismissed) {
                        PermissionsNeededCard(
                            permissions = missingPermissions,
                            onGrant = ::grantPermission,
                            onDismiss = { permissionsCardDismissed = true },
                        )
                    }
                    if (showAvfHint) {
                        AvfHintBanner(onDismiss = { viewModel.dismissAvfHint() })
                    }
                    if (showBackendFallbackBanner) {
                        AvfFallbackBanner()
                    }
                    HomeHeroCard {
                        if (pocketntMode) {
                            PocketNTHomeStatus(
                                unsupported = pocketntUnsupported,
                                installed = pocketntInstalled,
                            )
                        } else {
                            HomeStatusBlock(
                                isStarting = isStarting,
                                isRunning = isRunning,
                                isStopping = isStopping,
                                vmState = vmState,
                                bootStage = bootStage,
                                meta = meta,
                                uptimeLabel = uptimeLabel,
                                batteryTempC = batteryTempC,
                                cpuTempC = cpuTempC,
                                avfBootFailure = avfBootFailure,
                                avfFailureAdvice = avfFailureAdvice,
                                avfNetWorkaroundFailed = avfNetWorkaroundFailed,
                                onUseOneCore = { viewModel.useOneCoreAndRetry() },
                                onSwitchToQemu = { viewModel.switchToQemuAndRetry() },
                                onRetry = { viewModel.restartVm() },
                                vmMode = vmMode,
                                vmArch = vmArch,
                            )
                            HomeDataSection(
                                isRunning, isStopping, vmState, meta, phoneIp, vmArch,
                                onNavigateToPortForward,
                            )
                        }
                    }
                    if (showBootMode) {
                        HomeModeCard(
                            selected = vmMode,
                            selectedArch = vmArch,
                            customImagePath = customImagePath,
                            onSelect = viewModel::setVmMode,
                            onSelectArch = viewModel::setVmArch,
                            pocketntSelected = pocketntMode,
                            onSelectPocketNT = { viewModel.setPocketntSelected(true) },
                            linuxBootMode = linuxBootMode,
                            isX86 = vmArch == VmArch.X86_64,
                            onSelectLinuxBootMode = viewModel::setLinuxBootMode,
                            showBootOrder = showBootOrder,
                            bootFromIso = bootFromIso,
                            bootOrderEnabled = vmNotRunning,
                            onBootFromIsoChange = viewModel::setBootFromIso,
                        )
                    }
                    if (showBootMode && pocketntMode) {
                        HomeHeroCard {
                            PocketNTHomeDetails(
                                unsupported = pocketntUnsupported,
                                installed = pocketntInstalled,
                                images = pocketntImages,
                            )
                        }
                    }
                    if (showBootMode && !pocketntMode) {
                        if (vmMode == VmMode.WINDOWS) {
                            WindowsBootOptions(
                                customImagePath = customImagePath,
                                windowsIsoPath = windowsIsoPath,
                                driverIsoPath = windowsDriverIsoPath,
                                vncEnabled = vncEnabled,
                                vncExpose = vncExpose,
                                uefiEnabled = uefiEnabled,
                                vmNotRunning = vmNotRunning,
                                isWindowsMode = true,
                                isX86 = vmArch == VmArch.X86_64,
                                vncStatus = vncStatus,
                                onPickImage = { showImagePicker = true },
                                onCreateImage = { createImageTarget = HomeViewModel.ImageTarget.WINDOWS },
                                onPickIso = { showWindowsIsoPicker = true },
                                onPickDriverIso = { showDriverIsoPicker = true },
                                onRemoveImage = { viewModel.setCustomImage("") },
                                onRemoveIso = { viewModel.setWindowsIso("") },
                                onRemoveDriverIso = { viewModel.setWindowsDriverIso("") },
                                onVncChange = viewModel::setVncEnabled,
                                onVncExposeChange = viewModel::setVncExpose,
                                onUefiChange = viewModel::setUefiEnabled,
                                hasSecondDiskSlot = secondDiskAvailable,
                                // Second DATA disk, inline under the boot disk and above the
                                // ISO. QEMU-only: hidden on AVF, where the drive would
                                // never be attached.
                                secondDiskSlot = if (secondDiskAvailable) {
                                    {
                                        SecondDiskOptions(
                                            secondDiskPath = secondDiskPath,
                                            onPick = { showSecondDiskPicker = true },
                                            onRemove = { viewModel.setSecondDisk("") },
                                            inCard = false,
                                        )
                                    }
                                } else {
                                    {}
                                },
                            )
                        }
                        LinuxBootOptions(
                            isLinuxMode = vmMode == VmMode.LINUX,
                            linuxBootMode = linuxBootMode,
                            linuxDiskPath = linuxDiskPath,
                            linuxIsoPath = linuxIsoPath,
                            isX86 = vmArch == VmArch.X86_64,
                            vmNotRunning = vmNotRunning,
                            onSelectBootMode = viewModel::setLinuxBootMode,
                            onPickDisk = { showLinuxDiskPicker = true },
                            onCreateDisk = { createImageTarget = HomeViewModel.ImageTarget.LINUX },
                            onPickIso = { showLinuxIsoPicker = true },
                            onRemoveDisk = { viewModel.setLinuxDisk("") },
                            onRemoveIso = { viewModel.setLinuxIso("") },
                            // Second DATA disk, inline under the boot disk and above the
                            // ISO. QEMU-only: hidden on AVF, where the drive would
                            // never be attached.
                            secondDiskSlot = if (secondDiskAvailable) {
                                {
                                    SecondDiskOptions(
                                        secondDiskPath = secondDiskPath,
                                        onPick = { showSecondDiskPicker = true },
                                        onRemove = { viewModel.setSecondDisk("") },
                                    )
                                }
                            } else {
                                {}
                            },
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    HomeActionButtons(
                        isRunning = isRunning,
                        isStarting = isStarting,
                        isStopping = isStopping,
                        vmState = vmState,
                        isWindowsMode = vmMode == VmMode.WINDOWS,
                        pocketntMode = pocketntMode,
                        pocketntSupported = pocketntUnsupported == null,
                        onOpenPocketNT = { PocketNTHost.launch(context) },
                        onOpenPocketNTDetails = onNavigateToPocketNT,
                        onStart = tempGatedStart,
                        onStop = { viewModel.stopVm() },
                        onForceStop = { showForceStopConfirm = true },
                        onPowerOff = { showPowerOffConfirm = true },
                        onRestart = { viewModel.restartVm() },
                        onOpenTerminal = onNavigateToTerminal,
                        onOpenX11 = onNavigateToX11,
                        onBackup = onNavigateToDisk,
                        onStatus = onNavigateToStatus,
                    )
                    Spacer(
                        Modifier.height(
                            if (embedded) floatingNavInset
                            else PodroidTokens.Spacing.XL
                        )
                    )
                }
            }
        }
    }

    // Image picker as a dialog: the image is one of the settings that decide
    // what boots, so it belongs next to the mode chips and the display switch
    // rather than on a separate page the user has to navigate to.
    if (showImagePicker) {
        DiskChooserDialog(
            disks = registeredDisks,
            selectedPath = customImagePath,
            onSelect = { path ->
                viewModel.setCustomImage(path)
                showImagePicker = false
            },
            onPickCustom = {
                showImagePicker = false
                showCustomImagePicker = true
            },
            onDismiss = { showImagePicker = false },
        )
    }
    if (showCustomImagePicker) {
        ImagePickerDialog(
            startDir = remember {
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                    ?: File("/sdcard")
            },
            selectedPath = customImagePath,
            hasStorageAccess = hasStorageAccess,
            onRequestStorageAccess = onRequestStorageAccess,
            onDismiss = { showCustomImagePicker = false },
            onSelect = { path ->
                viewModel.setCustomImage(path)
                showCustomImagePicker = false
            },
        )
    }
    // Second data disk: same picker as the first disk, writes to its own
    // per-arch settings key. The disk library is offered as a shortcut, never
    // a restriction.
    if (showSecondDiskPicker) {
        DiskChooserDialog(
            disks = registeredDisks,
            selectedPath = secondDiskPath,
            onSelect = { path ->
                viewModel.setSecondDisk(path)
                showSecondDiskPicker = false
            },
            onPickCustom = { showSecondDiskPicker = false; showSecondDiskCustomPicker = true },
            onDismiss = { showSecondDiskPicker = false },
        )
    }
    if (showSecondDiskCustomPicker) {
        ImagePickerDialog(
            startDir = remember {
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                    ?: File("/sdcard")
            },
            selectedPath = secondDiskPath,
            hasStorageAccess = hasStorageAccess,
            onRequestStorageAccess = onRequestStorageAccess,
            onDismiss = { showSecondDiskCustomPicker = false },
            onSelect = { path ->
                viewModel.setSecondDisk(path)
                showSecondDiskCustomPicker = false
            },
        )
    }

    createImageTarget?.let { target ->
        CreateImageDialog(
            onCreate = { path, sizeGb, format ->
                viewModel.createDiskImage(path, sizeGb, format, target)
                createImageTarget = null
            },
            onDismiss = { createImageTarget = null },
        )
    }

    // Surface create-image success/failure; the blank-path guard keeps the
    // message readable (a full path can wrap three lines in a snackbar).
    LaunchedEffect(imageCreateMessage) {
        val msg = imageCreateMessage ?: return@LaunchedEffect
        val text = when (msg) {
            is HomeViewModel.ImageCreateResult.Created ->
                context.getString(R.string.create_image_created, File(msg.path).name, msg.sizeGb)
            is HomeViewModel.ImageCreateResult.Failed ->
                context.getString(R.string.create_image_failed, msg.reason)
        }
        snackbarHostState.showSnackbar(text)
        viewModel.clearImageCreateMessage()
    }

    // Surface the ACPI-shutdown outcome. The failure text carries QEMU's own
    // reason verbatim — e.g. the AVF backend has no QMP to send it on.
    LaunchedEffect(powerOffMessage) {
        val msg = powerOffMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        powerOffMessage = null
    }

    // Linux UEFI_DISK pickers reuse the same dialog; each writes its own
    // independent field so Linux and Windows selections never clobber.
    if (showLinuxDiskPicker) {
        DiskChooserDialog(
            disks = registeredDisks,
            selectedPath = linuxDiskPath,
            onSelect = { path ->
                viewModel.setLinuxDisk(path)
                showLinuxDiskPicker = false
            },
            onPickCustom = {
                showLinuxDiskPicker = false
                showLinuxCustomPicker = true
            },
            onDismiss = { showLinuxDiskPicker = false },
        )
    }
    if (showLinuxCustomPicker) {
        ImagePickerDialog(
            startDir = remember {
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                    ?: File("/sdcard")
            },
            selectedPath = linuxDiskPath,
            hasStorageAccess = hasStorageAccess,
            onRequestStorageAccess = onRequestStorageAccess,
            onDismiss = { showLinuxCustomPicker = false },
            onSelect = { path ->
                viewModel.setLinuxDisk(path)
                showLinuxCustomPicker = false
            },
        )
    }
    if (showLinuxIsoPicker) {
        ImagePickerDialog(
            startDir = remember {
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                    ?: File("/sdcard")
            },
            selectedPath = linuxIsoPath,
            hasStorageAccess = hasStorageAccess,
            onRequestStorageAccess = onRequestStorageAccess,
            onDismiss = { showLinuxIsoPicker = false },
            onSelect = { path ->
                viewModel.setLinuxIso(path)
                showLinuxIsoPicker = false
            },
        )
    }
    if (showWindowsIsoPicker) {
        ImagePickerDialog(
            startDir = remember {
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                    ?: File("/sdcard")
            },
            selectedPath = windowsIsoPath,
            hasStorageAccess = hasStorageAccess,
            onRequestStorageAccess = onRequestStorageAccess,
            onDismiss = { showWindowsIsoPicker = false },
            onSelect = { path ->
                viewModel.setWindowsIso(path)
                showWindowsIsoPicker = false
            },
        )
    }
    if (showDriverIsoPicker) {
        ImagePickerDialog(
            startDir = remember {
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                    ?: File("/sdcard")
            },
            selectedPath = windowsDriverIsoPath,
            hasStorageAccess = hasStorageAccess,
            onRequestStorageAccess = onRequestStorageAccess,
            onDismiss = { showDriverIsoPicker = false },
            onSelect = { path ->
                viewModel.setWindowsDriverIso(path)
                showDriverIsoPicker = false
            },
        )
    }
}

@Composable
private fun PermissionsNeededCard(
    permissions: List<AppPermission>,
    onGrant: (AppPermission) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    Card(
        modifier = Modifier
            .fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Column(
            modifier = Modifier.padding(PodroidTokens.Spacing.MD),
            verticalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.SM),
        ) {
            Text(
                stringResource(R.string.permissions_needed),
                style = MaterialTheme.typography.titleSmall,
            )
            PermissionRows(
                permissions = permissions,
                isGranted = { it.isGranted(context) },
                onGrant = onGrant,
            )
            Row(
                horizontalArrangement = Arrangement.End,
                modifier = Modifier.fillMaxWidth(),
            ) {
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.not_now))
                }
            }
        }
    }
}

@Composable
private fun AvfHintBanner(onDismiss: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Column(
            modifier = Modifier.padding(PodroidTokens.Spacing.MD),
            verticalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.SM),
        ) {
            Text(
                stringResource(R.string.avf_available),
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                stringResource(R.string.avf_hint_needs_pc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(R.string.avf_grant_commands),
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodySmall,
            )
            Row(
                horizontalArrangement = Arrangement.End,
                modifier = Modifier.fillMaxWidth(),
            ) {
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.dismiss))
                }
            }
        }
    }
}

/** Passive - no dismiss, no actions - just says why AVF (the selected
 *  backend) is not what's actually running. See #66. */
@Composable
private fun AvfFallbackBanner() {
    Card(
        modifier = Modifier
            .fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Text(
            text = stringResource(R.string.backend_fallback_banner),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(PodroidTokens.Spacing.MD),
        )
    }
}

@Composable
private fun HomeHeroCard(content: @Composable () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(PodroidTokens.Radius.Card),
        color = Color.Transparent,
        border = BorderStroke(1.dp, podroidGlassBorder()),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Box(
            modifier = Modifier.background(
                Brush.linearGradient(
                    listOf(
                        podroidGlassFill(0.62f),
                        podroidGlassFill(0.42f),
                    )
                )
            )
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                content()
            }
        }
    }
}

@Composable
private fun HomeControlsCard(content: @Composable () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(PodroidTokens.Radius.Card),
        color = Color.Transparent,
        border = BorderStroke(1.dp, podroidGlassBorder()),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Box(
            modifier = Modifier.background(
                Brush.linearGradient(
                    listOf(
                        podroidGlassFill(0.54f),
                        podroidGlassFill(0.36f),
                    )
                )
            )
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                content()
            }
        }
    }
}

@Composable
private fun HomeStatusBlock(
    isStarting: Boolean,
    isRunning: Boolean,
    isStopping: Boolean,
    vmState: VmState,
    bootStage: String,
    meta: HomeMeta,
    uptimeLabel: String?,
    batteryTempC: Float,
    cpuTempC: Float,
    avfBootFailure: Boolean = false,
    avfFailureAdvice: AvfFailureGuidance.Advice = AvfFailureGuidance.Advice.SWITCH_TO_QEMU,
    avfNetWorkaroundFailed: Boolean = false,
    onUseOneCore: () -> Unit = {},
    onSwitchToQemu: () -> Unit = {},
    onRetry: () -> Unit = {},
    // What the VM is: the arch + guest OS picked on this page. The selector is
    // hidden once the VM is up, so this is the only place the live configuration
    // stays readable while it boots or runs.
    vmMode: VmMode = VmMode.LINUX,
    vmArch: VmArch = VmArch.ARM64,
) {
    // The giant status word below is what should dominate; this stays a plain
    // body-size label in the muted colour, just marking what the block is.
    Text(
        text = stringResource(R.string.vm_status),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 0.dp),
    )
    val statusText = when {
        isStopping -> stringResource(R.string.status_stopping)
        isStarting -> stringResource(R.string.status_starting)
        isRunning  -> stringResource(R.string.status_running)
        else       -> stringResource(R.string.status_stopped)
    }
    val statusColor = when {
        isStopping -> MaterialTheme.colorScheme.tertiary
        isRunning  -> MaterialTheme.colorScheme.primary
        isStarting -> MaterialTheme.colorScheme.tertiary
        else       -> MaterialTheme.colorScheme.onSurface
    }
    AnimatedContent(targetState = statusText to statusColor, label = "home_vm_status") { (text, color) ->
        Text(
            text = text,
            // displayLarge carries font padding (extra ascent/descent), which made
            // the gap above this word visibly smaller than the gap below it.
            // Drop the font padding and pad symmetrically instead, so the block
            // reads as one evenly spaced stack.
            style = MaterialTheme.typography.displayLarge.copy(
                platformStyle = PlatformTextStyle(includeFontPadding = false),
            ),
            color = color,
            modifier = Modifier.padding(vertical = PodroidTokens.Spacing.SM),
        )
    }
    // Configuration readout: the same arch + boot-mode pair the selector below
    // offers, so "what am I actually running" is answerable without stopping the
    // VM to reveal the chips. Monospace like the chips, one line, never wraps.
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = PodroidTokens.Spacing.XS),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.XS),
    ) {
        HomeConfigValue(
            text = if (vmArch == VmArch.X86_64) "x86_64" else "ARM64",
            emphasized = true,
        )
        Text(
            text = "+",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        HomeConfigValue(
            text = stringResource(
                if (vmMode == VmMode.WINDOWS) R.string.dual_terminal_windows
                else R.string.dual_terminal_linux
            ),
            emphasized = false,
        )
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isStopping) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.tertiary,
                )
                Spacer(Modifier.width(PodroidTokens.Spacing.SM))
                Text(
                    text = stringResource(R.string.stopping_vm),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            val (dot, label) = when {
                isRunning  -> PodroidStatusColors.Running  to (uptimeLabel ?: stringResource(R.string.up))
                isStarting -> PodroidStatusColors.Starting to bootStage.ifEmpty { stringResource(R.string.status_starting) }
                else       -> PodroidStatusColors.Stopped  to stringResource(R.string.status_idle)
            }
            PodroidStatus(label = label, dotColor = dot)
        }
        Text(
            text = meta.resourcesLabel,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    // The three hardware readings (model, battery temp, CPU temp) are one
    // compact group: each is a key/value line with a 1 px divider underneath,
    // exactly like the network list below, but with XS vertical padding instead
    // of the list row's 12 dp so the group stays tight. Wrapped in a Column with
    // no spacedBy so the host's MD gap doesn't separate a row from its divider.
    Column {
        if (meta.cpuModel.isNotEmpty()) {
            HomeInfoRow(
                label = stringResource(R.string.home_cpu_model_label),
                value = meta.cpuModel,
                valueColor = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        HomeBatteryTempRow(tempC = batteryTempC)
        HomeCpuTempRow(tempC = cpuTempC)
    }
    if (avfNetWorkaroundFailed) {
        Spacer(Modifier.height(PodroidTokens.Spacing.MD))
        Text(
            text = stringResource(R.string.avf_net_workaround_failed),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
        )
    }
    if (vmState is VmState.Error) {
        Spacer(Modifier.height(PodroidTokens.Spacing.MD))
        PodroidSectionLabel(stringResource(R.string.error_title))
        Text(
            text = vmState.message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
        )
        if (avfBootFailure) {
            Spacer(Modifier.height(PodroidTokens.Spacing.MD))
            Text(
                text = stringResource(
                    if (avfFailureAdvice == AvfFailureGuidance.Advice.TRY_ONE_CORE)
                        R.string.avf_boot_failed_try_one_core
                    else
                        R.string.avf_boot_failed_switch_qemu
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(PodroidTokens.Spacing.SM))
            if (avfFailureAdvice == AvfFailureGuidance.Advice.TRY_ONE_CORE) {
                PodroidPrimaryButton(
                    text = stringResource(R.string.avf_action_use_one_core),
                    onClick = onUseOneCore,
                )
                Spacer(Modifier.height(PodroidTokens.Spacing.SM))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.SM)) {
                PodroidGhostButton(
                    text = stringResource(R.string.avf_action_switch_qemu),
                    onClick = onSwitchToQemu,
                    modifier = Modifier.weight(1f),
                )
                PodroidGhostButton(
                    text = stringResource(R.string.avf_action_retry),
                    onClick = onRetry,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
    // Starting state: the meta row already shows the amber dot + boot-stage
    // text, which is the canonical boot indicator. No need for a separate ring.
}

@Composable
private fun PocketNTHomeStatus(
    unsupported: String?,
    installed: Boolean,
) {
    val ready = unsupported == null && installed
    val statusText = when {
        unsupported != null -> stringResource(R.string.pocketnt_status_unsupported)
        ready -> stringResource(R.string.pocketnt_status_ready)
        else -> stringResource(R.string.pocketnt_status_setup)
    }
    val statusColor = when {
        unsupported != null -> MaterialTheme.colorScheme.error
        ready -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.tertiary
    }
    Text(
        text = stringResource(R.string.pocketnt_home_title),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 0.dp),
    )
    Text(
        text = statusText,
        style = MaterialTheme.typography.displayLarge.copy(
            platformStyle = PlatformTextStyle(includeFontPadding = false),
        ),
        color = statusColor,
        modifier = Modifier.padding(vertical = PodroidTokens.Spacing.SM),
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = PodroidTokens.Spacing.XS),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.XS),
    ) {
        HomeConfigValue(text = "ARM64", emphasized = true)
        Text(
            text = "+",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        HomeConfigValue(text = "PocketNT", emphasized = false)
    }
}

@Composable
private fun PocketNTHomeDetails(
    unsupported: String?,
    installed: Boolean,
    images: List<File>,
) {
    PodroidSectionLabel(stringResource(R.string.pocketnt_compat_section))
    PodroidListRow(
        label = stringResource(R.string.pocketnt_compat_label),
        value = if (unsupported == null) stringResource(R.string.pocketnt_compat_ok)
        else stringResource(R.string.pocketnt_compat_failed),
        verticalPadding = PodroidTokens.Spacing.MD,
        minHeight = 0.dp,
    )
    if (unsupported != null) {
        Text(
            text = unsupported,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
    PodroidListRow(
        label = stringResource(R.string.pocketnt_rootfs_label),
        value = if (installed) stringResource(R.string.pocketnt_rootfs_installed)
        else stringResource(R.string.pocketnt_rootfs_missing),
        valueMaxLines = 2,
        verticalPadding = PodroidTokens.Spacing.MD,
        minHeight = 0.dp,
    )
    PodroidSectionLabel(stringResource(R.string.pocketnt_image_section))
    if (images.isEmpty()) {
        Text(
            text = stringResource(R.string.pocketnt_image_none),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    } else {
        images.forEach { file ->
            PodroidListRow(
                label = file.name,
                value = String.format(java.util.Locale.ROOT, "%.1f GB", file.length() / 1_000_000_000.0),
                mono = true,
                valueMaxLines = 1,
                verticalPadding = PodroidTokens.Spacing.MD,
                minHeight = 0.dp,
            )
        }
    }
}

@Composable
private fun HomeDataSection(
    isRunning: Boolean,
    isStopping: Boolean,
    vmState: VmState,
    meta: HomeMeta,
    phoneIp: String,
    vmArch: VmArch,
    onNavigateToPortForward: () -> Unit,
) {
    val showStarting = vmState is VmState.Starting
    val showError = vmState is VmState.Error
    if (showStarting || showError || isStopping) return
    if (isRunning) {
        PodroidSectionLabel(stringResource(R.string.network))
        // Same divider air as the hardware block above: MD = 12 dp (36 px on
        // this density), i.e. between the old 8 dp and the 16 dp the 48 dp
        // min-height used to add.
        Column {
            PodroidListRow(
                label = stringResource(R.string.phone_ip),
                value = phoneIp,
                mono = true,
                verticalPadding = PodroidTokens.Spacing.MD,
                minHeight = 0.dp,
            )
            PodroidListRow(
                label = stringResource(R.string.bandwidth_limit),
                value = if (meta.bandwidthMbps <= 0) stringResource(R.string.bandwidth_unlimited)
                        else "${meta.bandwidthMbps} Mbps",
                mono = true,
                verticalPadding = PodroidTokens.Spacing.MD,
                minHeight = 0.dp,
            )
            PodroidListRow(
                label = stringResource(R.string.port_forwards),
                value = if (meta.portForwardCount == 0) stringResource(R.string.none)
                        else "${meta.portForwardCount} ${stringResource(R.string.active)}",
                trailing = "›",
                onClick = onNavigateToPortForward,
                verticalPadding = PodroidTokens.Spacing.MD,
                minHeight = 0.dp,
            )
        }
    } else {
        // Same divider spacing as the hardware block above: MD vertical padding
        // with no extra min-height, so text sits 36 px from the line.
        PodroidSectionLabel(stringResource(R.string.last_session))
        Column {
            if (meta.lastBootDurationMs > 0L) {
                PodroidListRow(
                    label = stringResource(
                        if (meta.lastBootDurationFirmwareOnly) R.string.firmware_ready_in
                        else R.string.booted_in
                    ),
                    value = formatBootDuration(meta.lastBootDurationMs),
                    verticalPadding = PodroidTokens.Spacing.MD,
                    minHeight = 0.dp,
                )
            }
            PodroidListRow(
                label = stringResource(R.string.build),
                value = "v${BuildConfig.VERSION_NAME} · ${if (vmArch == VmArch.X86_64) "x86_64" else "AArch64"} · QEMU ${if (vmArch == VmArch.X86_64) BuildConfig.QEMU_VERSION_X86_64 else BuildConfig.QEMU_VERSION_AARCH64}",
                mono = true,
                verticalPadding = PodroidTokens.Spacing.MD,
                minHeight = 0.dp,
            )
            PodroidListRow(
                label = stringResource(R.string.port_forwards),
                value = stringResource(R.string.port_forward_view),
                trailing = "›",
                onClick = onNavigateToPortForward,
                verticalPadding = PodroidTokens.Spacing.MD,
                minHeight = 0.dp,
            )
        }
    }
}

private fun formatBootDuration(ms: Long): String {
    val totalSec = (ms / 1000).coerceAtLeast(0)
    return if (totalSec >= 60) {
        val m = totalSec / 60
        val s = totalSec % 60
        if (s == 0L) "${m}m" else "${m}m ${s}s"
    } else {
        val tenths = (ms / 100) % 10
        if (tenths == 0L) "${totalSec}s" else "${totalSec}.${tenths}s"
    }
}

/**
 * One-tap guest login plus the note about the default credentials.
 *
 * The note is on purpose: `passwd` inside the guest does change the password,
 * and doing so breaks this button, the Files tab and every other host-side
 * command — all of them authenticate with the image's built-in credential. A
 * user who renames the password and then finds the Files tab empty has no way
 * to connect the two events from the UI.
 *
 * The hint is grey rather than red: "not logged in yet" is an ordinary
 * intermediate state with an obvious next step, and the Home page reserves red
 * for the VM genuinely failing.
 */
@Composable
private fun HomeActionButtons(
    isRunning: Boolean,
    isStarting: Boolean,
    isStopping: Boolean,
    vmState: VmState,
    isWindowsMode: Boolean,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onForceStop: () -> Unit,
    onPowerOff: () -> Unit,
    onRestart: () -> Unit,
    onOpenTerminal: () -> Unit,
    onOpenX11: () -> Unit,
    onBackup: () -> Unit,
    onStatus: () -> Unit,
    pocketntMode: Boolean = false,
    pocketntSupported: Boolean = true,
    onOpenPocketNT: () -> Unit = {},
    onOpenPocketNTDetails: () -> Unit = {},
) {
    // All primary VM actions (start / open preview / stop / restart) live in
    // the same glass card, so the stopped state ("启动虚拟机") and the running
    // state ("停止虚拟机" etc.) share one consistent control surface instead of
    // mixing a bare capsule above a card with the other buttons inside it.
    Column(modifier = Modifier.fillMaxWidth()) {
        HomeControlsCard {
            when {
                pocketntMode -> {
                    PodroidPrimaryButton(
                        text = stringResource(R.string.pocketnt_open),
                        onClick = onOpenPocketNT,
                        enabled = pocketntSupported,
                    )
                    Spacer(Modifier.height(PodroidTokens.Spacing.MD))
                    PodroidGhostButton(
                        text = stringResource(R.string.pocketnt_home_details),
                        onClick = onOpenPocketNTDetails,
                    )
                }
                isStopping -> {
                    // Teardown in progress: one disabled affordance so the user can't
                    // double-stop or start over a stop that's already running. The
                    // spinner lives in the status block above.
                    PodroidPrimaryButton(
                        text = stringResource(R.string.stopping_action),
                        onClick = {},
                        enabled = false,
                    )
                }
                isRunning -> {
                    // A Windows guest has no terminal, so the primary action opens the
                    // X11 preview (which is how you actually see the desktop) instead
                    // of dropping into an empty terminal.
                    PodroidPrimaryButton(
                        text = stringResource(
                            if (isWindowsMode) R.string.windows_x11_preview_open
                            else R.string.open_terminal
                        ),
                        onClick = if (isWindowsMode) onOpenX11 else onOpenTerminal,
                    )
                    Spacer(Modifier.height(PodroidTokens.Spacing.MD))
                    // Stop ladder, safest first:
                    //   停止虚拟机 = SIGTERM QEMU, guest journal handles it
                    //   强制停止  = SIGKILL (pull the cord) for a stuck guest
                    PodroidGhostButton(
                        text = stringResource(R.string.home_stop_vm),
                        onClick = onStop,
                    )
                    Spacer(Modifier.height(PodroidTokens.Spacing.LG))
                    PodroidDestructiveButton(
                        text = stringResource(R.string.home_force_stop),
                        onClick = onForceStop,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(PodroidTokens.Spacing.SM))
                    HomeQuickActions(onBackup = onBackup, onStatus = onStatus)
                    Spacer(Modifier.height(PodroidTokens.Spacing.SM))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.MD),
                    ) {
                        PodroidGhostButton(
                            text = stringResource(R.string.home_power_off),
                            onClick = onPowerOff,
                            modifier = Modifier.weight(1f),
                        )
                        PodroidGhostButton(
                            text = stringResource(R.string.restart),
                            onClick = onRestart,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                isStarting -> {
                    PodroidDestructiveButton(
                        text = stringResource(R.string.home_force_stop),
                        onClick = onForceStop,
                    )
                }
                vmState is VmState.Error -> {
                    PodroidPrimaryButton(
                        text = stringResource(R.string.try_again),
                        onClick = onStart,
                    )
                    Spacer(Modifier.height(PodroidTokens.Spacing.MD))
                    HomeQuickActions(onBackup = onBackup, onStatus = onStatus)
                }
                else -> {
                    PodroidPrimaryButton(
                        text = stringResource(R.string.start_vm),
                        onClick = onStart,
                    )
                    Spacer(Modifier.height(PodroidTokens.Spacing.MD))
                    HomeQuickActions(onBackup = onBackup, onStatus = onStatus)
                }
            }
        }
    }
}

@Composable
private fun HomeQuickActions(
    onBackup: () -> Unit,
    onStatus: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.MD),
    ) {
        PodroidGhostButton(
            text = stringResource(R.string.home_action_backup),
            onClick = onBackup,
            modifier = Modifier.weight(1f),
        )
        PodroidGhostButton(
            text = stringResource(R.string.home_action_status),
            onClick = onStatus,
            modifier = Modifier.weight(1f),
        )
    }
}

/** Above this battery temperature (°C) a start is gated behind a risk confirmation. */
private const val HIGH_TEMP_THRESHOLD_C = 45f

/** Refresh period for the CPU thermal readout (sysfs has no change notification). */
private const val TEMP_REFRESH_MS = 1_000L

/** CPU hotspot above this (°C) sustained VM performance is likely throttled. */
private const val HIGH_CPU_TEMP_THRESHOLD_C = 75f

/**
 * Live battery temperature (°C) from the registered sticky battery-changed
 * broadcast. The broadcast's sticky value seeds the initial reading and every
 * later update arrives through [BroadcastReceiver.onReceive] — no 1 Hz poll.
 */
@Composable
private fun rememberBatteryTemperatureC(): Float {
    val context = LocalContext.current
    var tempC by remember { mutableStateOf(Float.MIN_VALUE) }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                val fresh = intentBatteryTemperatureC(intent)
                if (fresh != Float.MIN_VALUE) tempC = fresh
            }
        }
        val sticky = ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        val initial = intentBatteryTemperatureC(sticky)
        if (initial != Float.MIN_VALUE) tempC = initial
        onDispose { runCatching { context.unregisterReceiver(receiver) } }
    }
    return tempC
}

/**
 * One compact key/value line of the hardware group: label flush left (strong
 * text), value flush right (muted or semantic), and the same 1 px `outline`
 * divider the network list below draws. Its own vertical padding (MD = 12 dp)
 * is the air the divider gets on both sides, so the three readings (model /
 * battery temp / CPU temp) stay a tight block.
 */
/**
 * One value of the Home configuration readout ("ARM64 + Linux"): monospace like
 * the arch/mode chips it echoes, in a small rounded surface so the pair reads as
 * a badge rather than as part of the status sentence above it.
 */
@Composable
private fun HomeConfigValue(text: String, emphasized: Boolean) {
    Surface(
        shape = RoundedCornerShape(PodroidTokens.Radius.Chip),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = if (emphasized) MaterialTheme.colorScheme.onSurface
        else MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(
                horizontal = PodroidTokens.Spacing.SM,
                vertical = 2.dp,
            ),
        )
    }
}

@Composable
private fun HomeInfoRow(
    label: String,
    value: String,
    valueColor: Color,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = PodroidTokens.Spacing.MD),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                color = valueColor,
                textAlign = TextAlign.End,
            )
        }
        HorizontalDivider(
            color = MaterialTheme.colorScheme.outline,
            thickness = 1.dp,
        )
    }
}

/**
 * Battery temperature as one key/value line: label flush left, reading flush right so
 * the number stays aligned while its width changes.
 */
@Composable
private fun HomeBatteryTempRow(
    tempC: Float,
    modifier: Modifier = Modifier,
) {
    val hasReading = tempC != Float.MIN_VALUE
    HomeInfoRow(
        label = stringResource(R.string.home_battery_temp_label),
        value = if (hasReading) {
            stringResource(R.string.home_battery_temp_value, String.format("%.1f", tempC))
        } else {
            stringResource(R.string.home_battery_temp_unknown)
        },
        valueColor = if (hasReading && tempC >= HIGH_TEMP_THRESHOLD_C) {
            MaterialTheme.colorScheme.error
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        modifier = modifier,
    )
}

/**
 * Battery temperature in whole degrees Celsius, read from the sticky battery-changed
 * broadcast (no permission, no polling). Returns a sentinel below any real reading
 * when the intent or extra is unavailable so the thermal gate stays open rather than
 * blocking a start on missing data.
 */
private fun readBatteryTemperatureC(context: Context): Float {
    val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        ?: return Float.MIN_VALUE
    return intentBatteryTemperatureC(intent)
}

/** BatteryManager.EXTRA_TEMPERATURE is tenths of a degree Celsius. */
private fun intentBatteryTemperatureC(intent: Intent?): Float {
    val tenths = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        ?: Int.MIN_VALUE
    if (tenths == Int.MIN_VALUE) return Float.MIN_VALUE
    return tenths / 10f
}

/**
 * Live hottest-CPU-core temperature (°C). A short timer drives the read because
 * sysfs has no change notification; disk I/O runs off the Main dispatcher.
 */
@Composable
private fun rememberCpuTemperatureC(): Float {
    var tempC by remember { mutableStateOf(Float.MIN_VALUE) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // RESUMED-scoped: this scans the cached CPU thermal zones every second,
    // which has no business running while the app is backgrounded.
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                val fresh = withContext(Dispatchers.IO) { CpuTemperatureReader.readCpuTemperatureC() }
                if (fresh != Float.MIN_VALUE) tempC = fresh
                delay(TEMP_REFRESH_MS)
            }
        }
    }
    return tempC
}

/** The CPU hotspot line: reading flush right, state hint in a theme color. */
@Composable
private fun HomeCpuTempRow(
    tempC: Float,
    modifier: Modifier = Modifier,
) {
    val hasReading = tempC != Float.MIN_VALUE
    val isHot = hasReading && tempC >= HIGH_CPU_TEMP_THRESHOLD_C
    HomeInfoRow(
        label = stringResource(R.string.home_cpu_temp_label),
        value = when {
            !hasReading -> stringResource(R.string.home_cpu_temp_unknown)
            isHot -> stringResource(R.string.home_cpu_temp_high, String.format("%.1f", tempC))
            else -> stringResource(R.string.home_cpu_temp_normal, String.format("%.1f", tempC))
        },
        valueColor = if (isHot) {
            MaterialTheme.colorScheme.error
        } else {
            MaterialTheme.colorScheme.primary
        },
        modifier = modifier,
    )
}
