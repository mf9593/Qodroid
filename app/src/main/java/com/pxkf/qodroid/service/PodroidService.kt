/*
 * Podroid - Rootless Podman for Android
 * Copyright (C) 2024-2026 Podroid contributors
 *
 * Foreground service that hosts the QEMU process for Podroid.
 * Holds a WakeLock to prevent the device from sleeping while the VM runs.
 */
package com.pxkf.qodroid.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Environment
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.pxkf.qodroid.MainActivity
import com.pxkf.qodroid.PodroidApplication
import com.pxkf.qodroid.R
import com.pxkf.qodroid.data.repository.PortForwardRepository
import com.pxkf.qodroid.data.repository.SettingsRepository
import com.pxkf.qodroid.engine.ftp.FtpServer
import com.pxkf.qodroid.engine.VmConfig
import com.pxkf.qodroid.engine.VmEngine
import com.pxkf.qodroid.engine.VmState
import com.pxkf.qodroid.engine.usb.UsbPassthroughManager
import com.pxkf.qodroid.util.NetworkUtils
import com.pxkf.qodroid.x11.X11Constants
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import java.io.File
import javax.inject.Inject

/**
 * Runs [action], swallowing a denied foreground-service start instead of
 * letting it crash the caller. Both a cold [VmControlReceiver] dispatch and
 * a guest-requested [PodroidService.scheduleRestart] can call
 * [PodroidService.start] outside a foreground context, where Android may
 * deny it with a [android.app.ForegroundServiceStartNotAllowedException]
 * (API 31+, extends [IllegalStateException]; pre-31 the same denial surfaces
 * as a plain [IllegalStateException] from `startService()`). Never silent:
 * logs one warning naming the cure (launch Podroid so its START_VM activity
 * intent runs in the foreground, or exempt the app from battery
 * optimization).
 */
private fun runIgnoringBackgroundFgsDenial(tag: String, action: () -> Unit) {
    try {
        action()
    } catch (e: IllegalStateException) {
        val backgroundFgsDenied = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            e is android.app.ForegroundServiceStartNotAllowedException
        Log.w(
            tag,
            "could not start/stop the VM from the background " +
                "(${if (backgroundFgsDenied) "foreground service start disallowed" else e.message}) - " +
                "launch Podroid so its START_VM activity intent runs in the foreground, " +
                "or exempt the app from battery optimization",
            e,
        )
    }
}

@AndroidEntryPoint
class PodroidService : Service() {

    @Inject lateinit var engine: VmEngine
    @Inject lateinit var portForwardRepository: PortForwardRepository
    @Inject lateinit var settingsRepository: SettingsRepository
    @Inject lateinit var usbPassthroughManager: UsbPassthroughManager
    @Inject lateinit var notificationPoster: com.pxkf.qodroid.engine.hostbridge.AndroidNotificationPoster
    @Inject lateinit var headlessModeManager: com.pxkf.qodroid.engine.hostbridge.HeadlessModeManager
    @Inject lateinit var vncStatusMonitor: com.pxkf.qodroid.engine.VncStatusMonitor
    private var hostRequestServer: com.pxkf.qodroid.engine.hostbridge.HostRequestServer? = null
    private var ftpServer: FtpServer? = null

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var notificationJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    /**
     * Whether THIS service instance has armed the long-lived state observers
     * (host bridge / VNC status / USB). A rebuilt instance (system recycled the
     * old one while the engine kept the VM running) starts false and must re-arm
     * them; a double-tap on the SAME instance must NOT subscribe twice, so
     * launchPodroid() sets it true and the already-active branch checks it.
     */
    private var observersArmed = false

    private var notificationBuilder: NotificationCompat.Builder? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                // Android 14+ (API 34) requires the foregroundServiceType argument
                // when the manifest declares foregroundServiceType="specialUse";
                // otherwise Android throws MissingForegroundServiceTypeException.
                val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                } else {
                    0
                }
                // Non-fatal diagnostic: on API 33+ a missing POST_NOTIFICATIONS
                // grant makes the persistent notification (and its Stop action)
                // invisible while the WakeLock is held. We do NOT gate VM start on
                // this, just log so the invisible-notification state is
                // diagnosable. (The setup screen requests the permission.)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
                    Log.w(TAG, "POST_NOTIFICATIONS not granted; foreground notification " +
                        "and its Stop action will be invisible while the VM holds the WakeLock")
                }
                // Doze / battery-optimization kill is the classic "lock the phone,
                // VM dies" culprit. Diagnose (do not auto-prompt) so a repeated
                // mid-boot death is attributable without pestering the user.
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
                    !pm.isIgnoringBatteryOptimizations(packageName)) {
                    Log.w(TAG, "Not ignoring battery optimizations — the VM may be " +
                        "killed when the device enters Doze (lock/background)")
                }
                // Always (re-)assert foreground within the start window — required
                // even on a redundant ACTION_START so the system doesn't fault us
                // for not calling startForeground.
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    buildNotification("Starting VM..."),
                    fgType,
                )
                // De-dup: if the VM is already active, do NOT re-acquire/relaunch.
                // launchPodroid relaunches the observers (resetting their
                // seenActive latch); doing that on a double-tap could strand the
                // teardown path. The engine's own start() is also a no-op here.
                val alreadyActive = engine.state.value is VmState.Starting ||
                    engine.state.value is VmState.Running
                // ALWAYS hold the wakelock for a running VM, even when this is a
                // REBUILT service instance (system recycled the old one while the
                // engine — a process singleton — kept the VM alive, then the user
                // reopened the app). The old instance's onDestroy() already
                // released ITS wakelock, and this new instance holds none, so
                // skipping the acquire here would leave the running VM with no
                // partial wakelock and let the CPU suspend (and the VM stall)
                // whenever the screen turns off. acquireWakeLock() is idempotent.
                acquireWakeLock()
                if (!alreadyActive) {
                    launchPodroid()
                } else {
                    // Re-arm the notification ticker so the persistent
                    // notification tracks the still-running VM. Do NOT relaunch
                    // the full launch path (see de-dup note above) — but a REBUILT
                    // instance also lost its state observers (host bridge / VNC
                    // status / USB), which only run for the VM's lifetime and were
                    // armed by the previous instance. Re-arm them here, guarded by
                    // observersArmed so a same-instance double-tap doesn't subscribe
                    // twice.
                    startNotificationUpdates()
                    armRuntimeObservers()
                }
            }
            ACTION_STOP, ACTION_FORCE_STOP -> {
                val wasActive = engine.state.value is VmState.Starting ||
                    engine.state.value is VmState.Running
                if (intent?.action == ACTION_FORCE_STOP) engine.forceStop() else engine.stop()
                if (wasActive) {
                    // engine.stop() kicks off an async best-effort guest flush
                    // (AVF syncAndWait, up to 8s) on the engine's own scope and
                    // returns immediately. Releasing the partial WakeLock here
                    // would let the CPU suspend mid-flush with the screen off,
                    // defeating the deliberate ext4 sync. Keep it held; the
                    // shutdown observer runs teardown() (release + stopSelf) once
                    // the engine reaches Stopped/Error.
                    //
                    // A rebuilt Service instance receiving STOP (engine still
                    // Running from the old instance) never armed the observers;
                    // without this it would keep the wake lock + foreground
                    // notification forever.
                    if (notificationJob == null) startNotificationUpdates()
                    serviceScope.launch {
                        engine.state.first {
                            it is VmState.Stopped || it is VmState.Error || it is VmState.Idle
                        }
                        teardown()
                    }
                    Log.d(TAG, "ACTION_STOP: VM active — deferring teardown to state observer")
                } else {
                    // Stop while idle (e.g. a fresh service spun up only to stop):
                    // no terminal transition will arrive, so release + stop now so
                    // this doesn't linger as a started-but-never-foregrounded orphan.
                    releaseWakeLock()
                    stopForegroundCompat()
                    stopSelf()
                }
            }
            else -> {
                // Null action happens on a START_STICKY restart after the system
                // killed the service/process while the VM was still active. If
                // the engine is still Starting/Running (process survived an app
                // kill and the restarted service should adopt it), re-assert
                // foreground + WakeLock + observers instead of immediately
                // stopSelf-ing and leaving QEMU unprotected. Otherwise stop so a
                // stray started-but-not-foregrounded service doesn't linger.
                val state = engine.state.value
                val active = state is VmState.Starting || state is VmState.Running
                if (!active && !hasSurvivingQemu()) {
                    stopSelf()
                } else {
                    val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                    } else {
                        0
                    }
                    ServiceCompat.startForeground(
                        this,
                        NOTIFICATION_ID,
                        buildNotification(if (active) "VM is running" else "Starting VM..."),
                        fgType,
                    )
                    acquireWakeLock()
                    if (active) {
                        startNotificationUpdates()
                        armRuntimeObservers()
                    } else {
                        // Process was killed with QEMU still alive (adoptable
                        // pid file): run the normal launch path, whose engine
                        // start() adopts the surviving QEMU instead of forking.
                        launchPodroid()
                    }
                }
            }
        }
        // START_STICKY: if the system kills the service (and app) while the VM
        // is running, restart it so the QEMU process's lifetime stays tied to
        // a live foreground service as much as Android allows. The engine's
        // adopt path (tryAdoptExistingQemu) can re-attach a surviving QEMU.
        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        notificationJob?.cancel()
        hostRequestServer?.stop()
        stopFtpShare()
        usbPassthroughManager.stop()
        releaseWakeLock()
        serviceScope.cancel()
    }

    /**
     * Expose Downloads to the guest over FTP (ftp://10.0.2.2:2121/).
     *
     * Loopback-only: the listener binds 127.0.0.1, so only SLIRP's user-net
     * backend can reach it — nothing on the LAN. Stops with the service.
     */
    private suspend fun maybeStartFtpShare() {
        stopFtpShare()
        val enabled = runCatching { settingsRepository.getFtpShareEnabledSnapshot() }
            .getOrDefault(false)
        if (!enabled) return
        val downloads = Environment.getExternalStoragePublicDirectory(
            Environment.DIRECTORY_DOWNLOADS
        )
        if (downloads == null || !downloads.isDirectory) {
            Log.w(TAG, "FTP share skipped: Downloads unavailable")
            return
        }
        runCatching {
            FtpServer(
                rootDir = downloads,
                port = SettingsRepository.FTP_PORT,
            ).also { it.start() }
        }.onSuccess {
            ftpServer = it
            Log.i(TAG, "FTP share up at ${it.guestUrl()}")
        }.onFailure {
            Log.w(TAG, "FTP share failed to start: ${it.message}")
        }
    }

    private fun stopFtpShare() {
        ftpServer?.stop()
        ftpServer = null
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        // Keep the VM alive across a recents-swipe: the guest is an independent
        // process (QEMU) and the foreground service owns it, so closing the app
        // window must NOT tear down a running VM — otherwise a lock/background
        // gesture that dismisses the task would silently kill the boot.
        // (The user explicitly stops the VM from the home screen.)
        val vmActive = engine.state.value is VmState.Starting ||
            engine.state.value is VmState.Running
        if (!vmActive) {
            releaseWakeLock()
            stopForegroundCompat()
            stopSelf()
        }
    }

    private fun acquireWakeLock() {
        if (wakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "Podroid::VmWakeLock"
            ).apply {
                @SuppressLint("WakelockTimeout")
                acquire() // VM must run indefinitely — timeout would kill it
            }
            Log.d(TAG, "WakeLock acquired")
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let {
            if (it.isHeld) {
                it.release()
                Log.d(TAG, "WakeLock released")
            }
        }
        wakeLock = null
    }

    private fun startNotificationUpdates() {
        notificationJob?.cancel()
        notificationJob = serviceScope.launch {
            launch { observeStateForNotification() }
            launch { observeStateForShutdown() }
        }
    }

    /** True when the launcher's pid file still points at a live QEMU process. */
    private fun hasSurvivingQemu(): Boolean = runCatching {
        val pid = File(filesDir, "qemu.pid").readText().trim().toInt()
        if (pid <= 0 || !File("/proc/$pid").exists()) return@runCatching false
        File("/proc/$pid/cmdline").readBytes().toString(Charsets.UTF_8)
            .contains("libqemu-system-")
    }.getOrDefault(false)

    /** Arm the host-bridge/VNC/USB state collectors once per service instance. */
    private fun armRuntimeObservers() {
        if (observersArmed) return
        observersArmed = true
        serviceScope.launch { observeStateForHostBridge() }
        serviceScope.launch { observeVncStatus() }
        serviceScope.launch {
            if (runCatching { settingsRepository.getUsbPassthroughEnabledSnapshot() }
                    .getOrDefault(false)
            ) {
                observeStateForUsb()
            }
        }
    }

    /** Updates the notification text from a combined view of state + bootStage. */
    private suspend fun observeStateForNotification() {
        combine(engine.state, engine.bootStage) { state, stage -> state to stage }
            .collect { (state, stage) ->
                when (state) {
                    is VmState.Running  -> updateNotification("VM is running")
                    is VmState.Starting -> updateNotification(stage.ifEmpty { "Starting VM..." })
                    else -> {} // Terminal states handled by the shutdown observer
                }
            }
    }

    /**
     * Releases the wakelock and stops the service when the VM reaches a
     * terminal state.
     *
     * `Error`/`Stopped` are treated as always-actionable: an engine that goes
     * straight to `Error` without ever emitting `Starting` (e.g. a missing QEMU
     * binary), or a conflated `Idle→Starting→Error` that the Main collector only
     * observes as `Error`, must still release the no-timeout WakeLock and stop
     * the foreground service. The `seenActive` latch exists only to skip the
     * initial `Idle` replay before the VM has been launched, so the guard now
     * gates `Idle` alone — terminal failures are never silently swallowed.
     */
    private suspend fun observeStateForShutdown() {
        var seenActive = false
        // The engine is a process-lifetime @Singleton, so its StateFlow replays
        // the PRIOR cycle's retained terminal state (Stopped/Error) the instant
        // this fresh collector subscribes — before the engine.start() that
        // launchPodroid is about to run flips it to Starting. Acting on that
        // replayed value would teardown (stopSelf → onDestroy → serviceScope
        // .cancel) the very start we are kicking off, cancelling it as "Job was
        // cancelled" and leaving a new stale Error that poisons the next attempt
        // too — so the VM never restarts until the process is killed. Consume the
        // first emission as a baseline; only act on transitions that follow it.
        var baselineConsumed = false
        engine.state.collect { state ->
            if (!baselineConsumed) {
                baselineConsumed = true
                if (state is VmState.Starting || state is VmState.Running) seenActive = true
                return@collect
            }
            when (state) {
                is VmState.Starting, is VmState.Running -> seenActive = true
                is VmState.Idle -> {
                    if (!seenActive) return@collect
                    teardown()
                }
                is VmState.Stopped, is VmState.Error -> teardown()
            }
        }
    }

    /** Release the WakeLock, drop the foreground notification, and stop. */
    private fun teardown() {
        releaseWakeLock()
        stopForegroundCompat()
        stopSelf()
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= 33) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION") stopForeground(true)
        }
    }

    /**
     * Arms USB passthrough once the VM is Running and tears it down when the VM
     * reaches a terminal state. Only launched when the feature is enabled, so
     * the BroadcastReceiver is live strictly while a VM session is up.
     */
    private suspend fun observeStateForUsb() {
        engine.state.collect { state ->
            when (state) {
                is VmState.Running -> usbPassthroughManager.start()
                is VmState.Stopped, is VmState.Idle, is VmState.Error ->
                    usbPassthroughManager.stop()
                else -> {}
            }
        }
    }

    private fun ensureHostBridge(): com.pxkf.qodroid.engine.hostbridge.HostRequestServer {
        hostRequestServer?.let { return it }
        val dispatcher = com.pxkf.qodroid.engine.hostbridge.HostRequestDispatcher(
            notifications = notificationPoster,
            addForward = { portForwardRepository.addRule(it) },
            removeForward = { portForwardRepository.removeRule(it) },
            listForwards = { portForwardRepository.getRulesSnapshot() },
            clearForwards = { portForwardRepository.clearRules() },
            openUrl = { handleOpenUrl(it) },
            power = { handlePowerRequest(it) },
            setHeadless = { handleHeadlessRequest(it) },
            setContainerCount = { settingsRepository.setLastContainerCount(it) },
        )
        return com.pxkf.qodroid.engine.hostbridge.HostRequestServer(
            openTransport = { engine.openHostTransport() },
            dispatcher = dispatcher,
            scope = serviceScope,
        ).also { hostRequestServer = it }
    }

    /** Always-on: starts the guest host bridge on Running, stops it on terminal. */
    private suspend fun observeStateForHostBridge() {
        engine.state.collect { state ->
            when (state) {
                is VmState.Running -> ensureHostBridge().start()
                is VmState.Stopped, is VmState.Idle, is VmState.Error -> {
                    hostRequestServer?.stop()
                    // Drop server mode so the black overlay doesn't linger over a
                    // stopped/crashed VM with no indication it died.
                    headlessModeManager.setActive(false)
                }
                else -> {}
            }
        }
    }

    /**
     * Keep the VNC status light pointed at whatever server should exist right
     * now. Combines the VM state, the boot mode and the switch: any of the three
     * can change what "VNC is on" means, and getting that wrong shows a healthy
     * VM as broken (or vice versa).
     */
    private suspend fun observeVncStatus() {
        combine(
            engine.state,
            settingsRepository.vncEnabled,
            settingsRepository.vmMode,
            settingsRepository.linuxBootMode,
        ) { state, enabled, mode, bootMode ->
            com.pxkf.qodroid.engine.VncStatusMonitor.portFor(mode, bootMode, enabled, state)
        }.collect { port -> vncStatusMonitor.watch(port) }
    }

    private fun launchPodroid() {
        serviceScope.launch {
            startNotificationUpdates()
            withContext(Dispatchers.IO) {
                try {
                    // Asset extraction now runs off the main thread; the engine
                    // reads vmlinuz/initrd/squashfs synchronously in start(), so
                    // we MUST block here until extraction has fully completed or
                    // the VM could launch against a partial/missing file.
                    (application as? PodroidApplication)?.awaitAssetsReady()

                    val rules = portForwardRepository.getRulesSnapshot().toMutableList()
                    val sshEnabled = settingsRepository.getSshEnabledSnapshot()

                    // Auto-inject SSH port forward when SSH is enabled
                    if (sshEnabled && rules.none { it.hostPort == SSH_HOST_PORT }) {
                        rules.add(com.pxkf.qodroid.data.repository.PortForwardRule(SSH_HOST_PORT, 22, "tcp"))
                    }

                    // Always-on X11 viewer forwards. These are implicit, not user-managed —
                    // they back the in-app screen toggle and never appear in the PortForward UI.
                    // loopbackOnly = bind 127.0.0.1: the in-app viewer dials loopback, and
                    // Xvnc runs with no auth + PulseAudio streams raw PCM, so binding 0.0.0.0
                    // would hand any device on the same Wi-Fi a no-password root X session.
                    //
                    // Linux guest only. A Windows guest has no x11vnc to forward to, so these
                    // forwarded a port that nothing inside the guest ever listens on — the
                    // viewer connected, got silence, and read as a broken display. Windows is
                    // served by QEMU's own -vnc server on 5901 instead.
                    //
                    // The VNC forward additionally honours the VNC switch. Without that the
                    // switch reported "off" while 5900 kept being forwarded, which is worse
                    // than no switch at all. Audio stays unconditional: it is a separate
                    // stream and has no switch of its own.
                    if (settingsRepository.getVmModeSnapshot() != com.pxkf.qodroid.engine.VmMode.WINDOWS) {
                        if (settingsRepository.getVncEnabledSnapshot() &&
                            rules.none { it.hostPort == X11Constants.VNC_PORT }
                        ) {
                            rules.add(com.pxkf.qodroid.data.repository.PortForwardRule(X11Constants.VNC_PORT, X11Constants.VNC_PORT, "tcp", loopbackOnly = true))
                        }
                        if (rules.none { it.hostPort == X11Constants.AUDIO_PORT }) {
                            rules.add(com.pxkf.qodroid.data.repository.PortForwardRule(X11Constants.AUDIO_PORT, X11Constants.AUDIO_PORT, "tcp", loopbackOnly = true))
                        }
                    }

                    // Windows mode must use its own extras slot: the shared
                    // default carries ARM-tuned -cpu/-accel overrides that were
                    // never meant for a Windows guest and clobber the CPU the
                    // user picked on the hardware page.
                    val vmMode = settingsRepository.getVmModeSnapshot()
                    val qemuExtraArgs = if (vmMode == com.pxkf.qodroid.engine.VmMode.WINDOWS)
                        settingsRepository.getWindowsQemuExtraArgsSnapshot()
                    else
                        settingsRepository.getQemuExtraArgsSnapshot()

                    // Boot-time guest framebuffer. virtio-gpu advertises this as
                    // its preferred EDID timing, and a Windows ARM64 guest only
                    // reads display modes when its virtio-gpu driver initialises
                    // — an RFB SetDesktopSize later is ignored. Resolve the same
                    // policy the viewer uses against the phone's own screen so
                    // the desktop boots at the right aspect (no side bars).
                    val x11 = settingsRepository.getX11SettingsSnapshot()
                    val dm = resources.displayMetrics
                    val guestTarget = com.pxkf.qodroid.x11.ResolutionPolicy.target(
                        x11, dm.widthPixels, dm.heightPixels,
                    )

                    val config = VmConfig(
                        ramMb = settingsRepository.getVmRamMbSnapshot(),
                        cpus = settingsRepository.getVmCpusSnapshot(),
                        lowPowerMode = settingsRepository.getLowPowerModeSnapshot(),
                        sshEnabled = sshEnabled,
                        vncEnabled = settingsRepository.getVncEnabledSnapshot(),
                        vncExpose = settingsRepository.getVncExposeSnapshot(),
                        uefiEnabled = settingsRepository.getUefiEnabledSnapshot(),
                        vmMode = vmMode,
                        // The home-page architecture selector must reach the engine.
                        // Without this, VmConfig.arch stayed at its ARM64 default and
                        // the x86_64 switch silently booted an ARM64 VM (q35/OVMF
                        // never used, win10.qcow2 wouldn't boot).
                        arch = settingsRepository.getVmArchSnapshot(),
                        customImagePath = settingsRepository.getCustomImagePathSnapshot(),
                        linuxBootMode = settingsRepository.getLinuxBootModeSnapshot(),
                        linuxDiskPath = settingsRepository.getLinuxDiskPathSnapshot(),
                        linuxIsoPath = settingsRepository.getLinuxIsoPathSnapshot(),
                        windowsIsoPath = settingsRepository.getWindowsIsoPathSnapshot(),
                        windowsDriverIsoPath = settingsRepository.getWindowsDriverIsoPathSnapshot(),
                        bootFromIso = settingsRepository.getBootFromIsoSnapshot(),
                        dnsServers = NetworkUtils.dnsServers(this@PodroidService),
                        storageSizeGb = settingsRepository.getStorageSizeGbSnapshot(),
                        storageAccessEnabled = settingsRepository.getStorageAccessEnabledSnapshot(),
                        ftpShareEnabled = settingsRepository.getFtpShareEnabledSnapshot(),
                        virtioFsEnabled = settingsRepository.getQemuVirtioFsSnapshot(),
                        qemuExtraArgs = qemuExtraArgs,
                        kernelExtraCmdline = settingsRepository.getKernelExtraCmdlineSnapshot(),
                        verboseLogging = settingsRepository.getAvfVerboseLoggingSnapshot(),
                        x11Dpi = settingsRepository.getX11DpiSnapshot(),
                        guestDisplayW = guestTarget.w.coerceAtMost(4096),
                        guestDisplayH = guestTarget.h.coerceAtMost(4096),
                        x11DisplayBackend = settingsRepository.getX11DisplayBackendSnapshot(),
                        usbPassthroughEnabled = settingsRepository.getUsbPassthroughEnabledSnapshot(),
                        bandwidthMbps = settingsRepository.getBandwidthMbpsSnapshot(),
                        cpuModel = settingsRepository.getQemuCpuModelSnapshot(),
                        machineType = settingsRepository.getQemuMachineTypeSnapshot(),
                        diskInterface = settingsRepository.getQemuDiskInterfaceSnapshot(),
                        isoInterface = settingsRepository.getQemuIsoInterfaceSnapshot(),
                        diskCache = settingsRepository.getQemuDiskCacheSnapshot(),
                        diskAio = settingsRepository.getQemuDiskAioSnapshot(),
                        diskDiscard = settingsRepository.getQemuDiskDiscardSnapshot(),
                        diskDetectZeroes = settingsRepository.getQemuDiskDetectZeroesSnapshot(),
                        secondDiskPath = settingsRepository.getSecondDiskPathSnapshot(),
                        secondDiskInterface = settingsRepository.getQemuSecondDiskInterfaceSnapshot(),
                        nicModel = settingsRepository.getQemuNicModelSnapshot(),
                        vgaModel = settingsRepository.getQemuVgaModelSnapshot(),
                        gpuMode = settingsRepository.getQemuGpuModeSnapshot(),
                        neptuneLabEnabled = settingsRepository.getQemuNeptuneLabSnapshot(),
                        usbController = settingsRepository.getQemuUsbControllerSnapshot(),
                        usbTablet = settingsRepository.getQemuUsbTabletSnapshot(),
                        tcgThread = settingsRepository.getQemuTcgThreadSnapshot(),
                        tbSizeMb = settingsRepository.getQemuTbSizeMbSnapshot(),
                        qemuDns = settingsRepository.getQemuDnsSnapshot(),
                        qemuTimeSync = settingsRepository.getQemuTimeSyncSnapshot(),
                        qemuAccel = settingsRepository.getQemuAccelSnapshot(),
                        highmem = settingsRepository.getQemuHighmemSnapshot(),
                        soundCard = settingsRepository.getQemuSoundCardSnapshot(),
                        bindCores = settingsRepository.getQemuBindCoresSnapshot(),
                        ioPollEnabled = settingsRepository.getQemuIoPollSnapshot(),
                    )
                    serviceScope.launch { observeStateForHostBridge() }
                    serviceScope.launch { observeVncStatus() }
                    if (config.usbPassthroughEnabled) {
                        serviceScope.launch { observeStateForUsb() }
                    }
                    observersArmed = true
                    maybeStartFtpShare()
                    engine.start(rules, config)
                } catch (c: CancellationException) {
                    throw c // a stop/teardown cancelled this launch; not a start failure
                } catch (e: Exception) {
                    Log.e(TAG, "QEMU failed to start", e)
                    // A Service-side throw here (failed asset extraction, a
                    // snapshot read, or engine.start()) can happen before the
                    // engine state ever leaves Idle. In that window the shutdown
                    // observer's seenActive latch is still false, so its Idle
                    // branch returns without teardown and nothing releases the
                    // no-timeout WakeLock or drops the foreground notification.
                    // Tear down here so a start failure cleans itself up.
                    // teardown() is idempotent (releaseWakeLock guards on isHeld),
                    // and this only runs on a thrown exception, never the success
                    // path. Hop back to Main since teardown touches the service.
                    withContext(Dispatchers.Main) { teardown() }
                }
            }
        }
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Podroid Service",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = "Shows the status of the Podman VM"
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(channel)
    }

    /**
     * Lazily build (and cache) the NotificationCompat.Builder + its PendingIntents
     * once per service lifetime. Boot streams ~5 state-change emits per second, so
     * recreating the Builder + two PendingIntents on every emit is pure churn.
     * After the first call, updateNotification() just mutates contentText on the
     * cached builder.
     */
    private fun getOrCreateNotificationBuilder(): NotificationCompat.Builder {
        notificationBuilder?.let { return it }

        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, PodroidService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setSmallIcon(R.drawable.ic_vm_notification)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(R.drawable.ic_stop, "Stop", stopIntent)
        notificationBuilder = builder
        return builder
    }

    private fun buildNotification(status: String): Notification {
        return getOrCreateNotificationBuilder()
            .setContentText(status)
            .build()
    }

    private fun updateNotification(status: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, buildNotification(status))
    }

    private fun handleOpenUrl(url: String): String {
        val uri = runCatching { android.net.Uri.parse(url) }.getOrNull()
        if (uri == null || uri.scheme?.lowercase() !in setOf("http", "https")) {
            return com.pxkf.qodroid.engine.hostbridge.HostProtocol.err("only http/https URLs are allowed")
        }
        return try {
            val intent = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            applicationContext.startActivity(intent)
            com.pxkf.qodroid.engine.hostbridge.HostProtocol.ok()
        } catch (e: Throwable) {
            com.pxkf.qodroid.engine.hostbridge.HostProtocol.err("no app available to open this URL")
        }
    }

    // HostRequestDispatcher.handleHeadless already rejects any action other
    // than on/off/status before calling this, so the else branch here can
    // never run.
    private fun handleHeadlessRequest(action: String): String = when (action) {
        "on" -> { headlessModeManager.setActive(true); com.pxkf.qodroid.engine.hostbridge.HostProtocol.ok() }
        "off" -> { headlessModeManager.setActive(false); com.pxkf.qodroid.engine.hostbridge.HostProtocol.ok() }
        "status" -> com.pxkf.qodroid.engine.hostbridge.HostProtocol.ok(if (headlessModeManager.active.value) "on" else "off")
        else -> error("unreachable: action=$action")
    }

    // Reply returned now; the stop/restart is posted to the main looper so the
    // bridge flushes the response before the VM (and this service) tear down. The
    // Handler callbacks capture the app-scoped engine + applicationContext (NOT
    // `this`), so they survive this service's death.
    // HostRequestDispatcher.handlePower already rejects any action other than
    // stop/restart/status before calling this, so the else branch here can
    // never run.
    private fun handlePowerRequest(action: String): String {
        val proto = com.pxkf.qodroid.engine.hostbridge.HostProtocol
        return when (action) {
            // Map explicitly, not via javaClass.simpleName: R8 obfuscates class
            // names in release builds, so simpleName returns garbage like "wc2".
            "status" -> proto.ok(when (engine.state.value) {
                is VmState.Idle -> "idle"
                is VmState.Starting -> "starting"
                is VmState.Running -> "running"
                is VmState.Stopped -> "stopped"
                is VmState.Error -> "error"
            })
            "stop" -> {
                val ctx = applicationContext
                android.os.Handler(android.os.Looper.getMainLooper())
                    .postDelayed({ PodroidService.stop(ctx) }, 300)
                proto.ok()
            }
            "restart" -> { scheduleRestart(); proto.ok() }
            else -> error("unreachable: action=$action")
        }
    }

    private fun scheduleRestart() {
        val ctx = applicationContext
        val eng = engine
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        main.postDelayed({
            PodroidService.stop(ctx)
            var tries = 0
            val poll = object : Runnable {
                override fun run() {
                    val s = eng.state.value
                    // Only Stopped/Error are genuine terminals after engine.stop().
                    // Idle is the engine's pre-start normalized state, so treating
                    // it as terminal could fire start() during a teardown blip.
                    val terminal = s is VmState.Stopped || s is VmState.Error
                    when {
                        terminal -> runIgnoringBackgroundFgsDenial(TAG) { PodroidService.start(ctx) }
                        tries++ >= 40 -> {
                            Log.w(TAG, "restart: VM did not reach a stopped state in time (state=$s); starting anyway")
                            runIgnoringBackgroundFgsDenial(TAG) { PodroidService.start(ctx) }
                        }
                        else -> main.postDelayed(this, 250)
                    }
                }
            }
            main.postDelayed(poll, 500)
        }, 300)
    }

    companion object {
        private const val TAG = "PodroidService"
        private const val CHANNEL_ID = "podroid_service"
        private const val NOTIFICATION_ID = 1001

        const val ACTION_START   = "com.pxkf.qodroid.action.START"
        const val ACTION_STOP    = "com.pxkf.qodroid.action.STOP"
        const val ACTION_FORCE_STOP = "com.pxkf.qodroid.action.FORCE_STOP"
        const val SSH_HOST_PORT  = 9922

        fun start(context: Context) {
            val intent = Intent(context, PodroidService::class.java).apply {
                action = ACTION_START
            }
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            context.startService(Intent(context, PodroidService::class.java).apply {
                action = ACTION_STOP
            })
        }

        /** Hard kill: SIGKILL the emulator now (the "pull the cord" button). */
        fun forceStop(context: Context) {
            context.startService(Intent(context, PodroidService::class.java).apply {
                action = ACTION_FORCE_STOP
            })
        }
    }
}

/**
 * Boot autostart + Tasker/automation intent entry point (#78). Exported with no
 * required permission (see the manifest declaration): automation apps can't hold
 * custom permissions, and every action here only starts/stops the VM through
 * [PodroidService]'s own companion, so there's nothing privileged to gate. Kept
 * dumb on purpose - no work beyond dispatching to the existing start()/stop().
 *
 * Fix round (device-observed): a cold background receiver may NOT be allowed
 * to start the foreground service - Android denies it with
 * "Background started FGS: Disallowed" and throws
 * ForegroundServiceStartNotAllowedException (API 31+, extends
 * IllegalStateException; pre-31 the same denial surfaces as a plain
 * IllegalStateException from startService()). BOOT_COMPLETED itself is
 * platform-exempt, but START_VM/STOP_VM fired cold are not. [dispatch] keeps
 * every call here from crashing the receiver process on that denial.
 */
class VmControlReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> {
                // The DataStore read is async; goAsync() keeps the receiver
                // (and process) alive long enough for it to complete, since a
                // BroadcastReceiver's onReceive is normally torn down the
                // instant it returns.
                val pending = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        val settingsRepository = SettingsRepository(context.applicationContext)
                        if (settingsRepository.getAutostartOnBootSnapshot()) {
                            dispatch { PodroidService.start(context.applicationContext) }
                        }
                    } finally {
                        pending.finish()
                    }
                }
            }
            ACTION_START_VM -> dispatch { PodroidService.start(context.applicationContext) }
            ACTION_STOP_VM  -> dispatch { PodroidService.stop(context.applicationContext) }
        }
    }

    /** See [runIgnoringBackgroundFgsDenial] for what this guards against. */
    private fun dispatch(action: () -> Unit) = runIgnoringBackgroundFgsDenial(TAG, action)

    companion object {
        private const val TAG = "VmControlReceiver"
        const val ACTION_START_VM = "com.pxkf.qodroid.action.START_VM"
        const val ACTION_STOP_VM  = "com.pxkf.qodroid.action.STOP_VM"
    }


}
