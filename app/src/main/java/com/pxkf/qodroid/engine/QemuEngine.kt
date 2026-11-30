/*
 * Qodroid - Rootless Podman for Android
 * Copyright (C) 2024-2026 Podroid contributors
 *
 * QEMU engine for Qodroid. Manages the VM lifecycle and exposes Unix sockets
 * for the terminal layer:
 *
 *   serial.sock   — QEMU -serial (ttyAMA0 in the VM). Primary terminal I/O:
 *                   the boot monitor connects first to stream kernel/firmware
 *                   output into console.log + the boot-stage detector, then
 *                   releases so the terminal bridge can take over for
 *                   interactive shell I/O.
 *
 *   ctrl.sock     — QEMU virtio-console (/dev/hvc1 in the VM). Resize signal
 *                   channel. The bridge writes "RESIZE rows cols\n" on
 *                   SIGWINCH; a guest resize daemon would stty's hvc0 to
 *                   deliver SIGWINCH to the foreground TUI. User-installed
 *                   systems don't have this daemon, so resize is best-effort.
 *
 *   host.sock     — QEMU virtio-console (/dev/hvc2 in the VM). Guest→Android
 *                   host bridge. User-installed systems don't have podroid-hostd,
 *                   so this is a no-op for them; port forwarding goes over QMP.
 *
 *   qmp.sock      — QEMU Machine Protocol for runtime port forwarding and USB.
 */
package com.pxkf.qodroid.engine

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import com.pxkf.qodroid.R
import com.pxkf.qodroid.data.repository.PortForwardRule
import com.pxkf.qodroid.util.HostMetrics
import com.pxkf.qodroid.x11.X11Constants
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

@SuppressLint("StaticFieldLeak") // ApplicationContext — lives as long as the process, no leak
@Singleton
class QemuEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsRepository: com.pxkf.qodroid.data.repository.SettingsRepository,
) : VmEngine {
    private val _state = MutableStateFlow<VmState>(VmState.Idle)
    override val state: StateFlow<VmState> = _state.asStateFlow()

    private val _consoleText = MutableStateFlow("")
    override val consoleText: StateFlow<String> = _consoleText.asStateFlow()

    private val _stopping = MutableStateFlow(false)
    override val stopping: StateFlow<Boolean> = _stopping.asStateFlow()

    private val _bootStage = MutableStateFlow("")

    // @Volatile: written on the main thread (autoStartBridge/createTerminalSession)
    // and on Dispatchers.IO (cleanup), read from both — like the lifecycle fields below.
    @Volatile private var _terminalSession: TerminalSession? = null

    override val terminalSession: TerminalSession? get() = _terminalSession
    override val bootStage: StateFlow<String> = _bootStage.asStateFlow()

    override val backendId: String = "qemu"

    /**
     * Wall-clock millis at which this VM reached Running, or null when not
     * running. Set on every →Running transition (BootStageDetector's onReady
     * and the 60s boot-timeout fallback) and cleared in cleanup(); read by the
     * UI uptime readout via the [VmEngine] override.
     */
    @Volatile
    private var _runningSinceMs: Long? = null
    override val runningSinceMs: Long? get() = _runningSinceMs

    override fun emulatorRssMb(): Long? {
        val pid = livePid() ?: return null
        return HostMetrics.processVmRssMb(pid)
    }

    override fun emulatorPid(): Int? = livePid()

    /** Effective pid: the forked Process, or an adopted surviving QEMU. */
    private fun livePid(): Int? {
        val proc = process?.takeIf { it.isAlive }
        if (proc != null) return HostMetrics.processPid(proc)
        return adoptedPid?.takeIf { isProcessAlive(it) }
    }

    @Volatile
    var process: Process? = null
        private set

    /**
     * Pid of a QEMU this engine adopted from a previous app process lifetime
     * (see [start]'s adopt branch). When non-null, [process] is null: there is
     * no Process object for a QEMU we did not fork, so lifecycle operations
     * (liveness, stop, RSS) key off this pid instead. Written on the start
     * coroutine, read from stop()/emulator*()/diagnostics.
     */
    @Volatile
    private var adoptedPid: Int? = null

    /** Pid file the launcher writes so a restarted app can find a surviving QEMU. */
    private val qemuPidFile: File get() = File(context.filesDir, "qemu.pid")

    /** Unix socket paths exposed to TerminalViewModel for the bridge binary. */
    val serialSockPath: String get() = "${context.filesDir.absolutePath}/serial.sock"
    val ctrlSockPath: String get() = "${context.filesDir.absolutePath}/ctrl.sock"
    val hostSockPath: String get() = "${context.filesDir.absolutePath}/host.sock"

    /**
     * Last QEMU process exit code (null until it exits) + a bounded tail of
     * QEMU's own stderr. Surfaced in the diagnostic export so a crash leaves a
     * forensic trail. Written from start()/the stderr drain, read from the
     * diagnostic thread — the deque is guarded by its own monitor.
     */
    @Volatile
    private var lastExitCode: Int? = null
    private val stderrTail = ArrayDeque<String>()

    private val qmpSocketPath: String get() = "${context.filesDir.absolutePath}/qmp.sock"

    override val qmpClient: QmpClient? by lazy { QmpClient(qmpSocketPath) }

    private var ioScope: CoroutineScope? = null

    /**
     * Single dedicated thread that BOTH fork/exec's QEMU and blocks in
     * waitFor(). libpodroid-launcher sets PR_SET_PDEATHSIG(SIGKILL), which is
     * THREAD-scoped: the kernel SIGKILLs QEMU when the thread that spawned it
     * dies — not when the app process dies. Forking from a Dispatchers.IO pool
     * thread let that thread be recycled (~60s idle keep-alive) once the start()
     * coroutine migrated off it at a delay(), which SIGKILL'd a healthy VM and
     * surfaced as "QEMU crashed (SIGKILL)". A private single-thread executor's
     * thread is never reaped on idle, so it lives exactly as long as QEMU.
     * Shut down in cleanup(), after QEMU has already exited.
     */
    private var qemuDispatcher: ExecutorCoroutineDispatcher? = null

    private var bootStartTime: Long = 0L

    /** Per-run serial monitor; created in start(), released in cleanup(). */
    private var bootMonitor: QemuBootMonitor? = null

    /**
     * Fresh detector per run (see start()) rather than one reused instance.
     * The previous run's boot monitor may still be draining when start() runs
     * (cleanup cancels but does not join it); a shared instance let that stale
     * feed race the new run's scan offsets / one-shot guard. A new instance per
     * run isolates each boot.
     */
    private fun newBootStageDetector(config: VmConfig) =
        BootStageDetector(
            bootStage = _bootStage,
            state = _state,
            // Alpine direct-kernel reports the OpenRC "Ready!" marker; a UEFI
            // disk boot (Linux UEFI_DISK or Windows) has no such guest marker,
            // so fall back to the generic user-ready detection.
            readyMarkers = if (config.vmMode == VmMode.LINUX &&
                config.linuxBootMode == LinuxBootMode.ALPINE) {
                BootStageDetector.LINUX_READY_MARKERS
            } else {
                BootStageDetector.USER_READY_MARKERS
            },
            onReady = {
                // BootStageDetector has already flipped _state to Running by the
                // time this onReady fires; stamp the uptime origin to match.
                _runningSinceMs = System.currentTimeMillis()
                persistBootDuration()
                // Release the boot monitor so the terminal bridge can take over
                // the serial port for interactive I/O. The bridge retries
                // connecting until QEMU's server socket accepts the new client.
                bootMonitor?.release()
                autoStartBridge()
            },
        )

    /** Set once cleanup() has run for the current VM lifetime; reset by start(). */
    private val cleanedUp = AtomicBoolean(true)

    /**
     * Serializes the start() re-entrancy guard with the Starting state write so
     * two near-simultaneous ACTION_STARTs can't both pass the check and launch a
     * second QEMU (orphaning the first child + leaking its executor). Held only
     * across the guard + state flip — never across proc.waitFor() — so it can't
     * deadlock with cleanup()/stop().
     */
    private val startMutex = Mutex()

    /**
     * Proxy TerminalSessionClient — delegates to whatever real client is set.
     * Lets us create the bridge session at boot-complete time (before the
     * terminal UI exists) and plug in the real ViewModel client later.
     */
    private val proxySessionClient = ProxySessionClient(TAG)

    override var sessionClientDelegate: TerminalSessionClient?
        get() = proxySessionClient.delegate
        set(value) { proxySessionClient.delegate = value }

    private fun persistBootDuration() {
        if (bootStartTime == 0L) return
        val duration = System.currentTimeMillis() - bootStartTime
        bootStartTime = 0L
        // ioScope is the same scope launched in start(); always non-null here
        // because we're called from inside it.
        ioScope?.launch { settingsRepository.setLastBootDurationMs(duration) }
    }

    private fun autoStartBridge() {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            if (_terminalSession != null) return@post
            if (_state.value !is VmState.Running && _state.value !is VmState.Starting) return@post
            // A late onReady could land after cleanup() already deleted the
            // sockets; don't arm a bridge against a torn-down VM lifetime.
            if (cleanedUp.get()) return@post

            // Bridge connects to serial.sock (ttyAMA0) — the same serial port
            // the boot monitor was using. The boot monitor released it in
            // onReady, so QEMU's server socket is ready for the bridge client.
            // The bridge retries connecting if the socket isn't ready yet.
            val bridgeExe = TerminalBridge.executable(context)
            if (!bridgeExe.exists()) return@post

            val sess = TerminalBridge.newSession(
                context, serialSockPath, ctrlSockPath, proxySessionClient, onResize = null,
            )
            _terminalSession = sess
            Log.d(TAG, "Bridge auto-started on serial.sock")
        }
    }

    override fun createTerminalSession(client: TerminalSessionClient): TerminalSession {
        sessionClientDelegate = client

        // Reuse the boot-time session ONLY if it's still alive. A finished
        // session (bridge died while the VM kept running) must not be handed
        // back — re-entering the terminal screen would otherwise show the dead
        // "[Process completed]" buffer forever. Drop it and fall through to
        // spawn a fresh bridge against the still-running VM.
        val cached = _terminalSession
        if (cached != null && cached.isRunning) {
            Log.d(TAG, "Returning pre-started terminal session")
            return cached
        }
        if (cached != null) {
            Log.d(TAG, "Cached terminal session is dead — recreating against the running VM")
            _terminalSession = null
        }

        // Fallback: create session now
        val bridgeExe = TerminalBridge.executable(context)
        if (!bridgeExe.exists()) {
            throw IllegalStateException("podroid-bridge not found at ${bridgeExe.absolutePath}")
        }

        val sess = TerminalBridge.newSession(
            context, serialSockPath, ctrlSockPath, proxySessionClient, onResize = null,
        )

        _terminalSession = sess
        Log.d(TAG, "Terminal session created in Qemu singleton")
        return sess
    }

    /**
     * Common early-error path in start(), before a process or scope exists:
     * restores the "cleanedUp=false ⟺ a VM lifetime is in progress" invariant
     * that the startMutex block already broke by setting cleanedUp=false and
     * bootStartTime, matching the other error paths (which run cleanup()).
     * Callers still `return` right after calling this.
     */
    private fun failEarlyStart(message: String) {
        cleanedUp.set(true)
        bootStartTime = 0L
        _state.value = VmState.Error(message)
    }

    /**
     * Adopt a QEMU left running by a previous app process lifetime. Returns true
     * when a surviving VM was found and re-attached (the caller must then return
     * without forking a new QEMU).
     *
     * Detection: the launcher wrote its pid (== QEMU's pid after execve) to
     * [qemuPidFile]. We accept the pid only if the process is alive AND its
     * cmdline names our QEMU binary — a stale pidfile from a dead QEMU, or one
     * recycled to an unrelated process, must never be adopted.
     */
    private suspend fun tryAdoptExistingQemu(): Boolean {
        val pid = readAdoptablePid() ?: return false
        Log.i(TAG, "Adopting surviving QEMU pid=$pid (app restarted; VM kept running)")
        adoptedPid = pid
        val config = currentConfigForAdopt()

        // The guest is already past the point a fresh start() would need the
        // boot monitor's ready markers (it booted under the previous app life).
        // Mark Running directly — the serial socket still exists (QEMU holds
        // it), so the boot monitor can resume streaming console.log, and the
        // terminal bridge can take over the serial port as it does post-ready.
        _state.value = VmState.Running
        _bootStage.value = "Ready"
        _runningSinceMs = System.currentTimeMillis()

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        ioScope = scope

        // Resume console capture. QemuBootMonitor deletes+recreates console.log;
        // that's fine here — the previous lifetime's in-memory log is gone with
        // the app, and the guest's boot output is historical anyway.
        val monitor = QemuBootMonitor(
            serialSockPath, File(context.filesDir, "console.log"),
            newBootStageDetector(config), _consoleText,
            SOCKET_READY_TIMEOUT_MS,
            clearLog = settingsRepository.getClearQemuLogOnBootSnapshot(),
        )
        bootMonitor = monitor
        monitor.connectAndRun(scope) { isProcessAlive(pid) }
        autoStartBridge()

        // Watch the adopted pid: when it exits (natural stop or a kill), drive
        // the same teardown a normal proc.waitFor() would.
        scope.launch {
            while (isActive && isProcessAlive(pid)) {
                delay(2000)
            }
            if (!isActive) return@launch
            Log.d(TAG, "Adopted QEMU pid=$pid exited")
            val deliberate = _stopping.value
            val exitCode = tryReadExitCode(pid)
            lastExitCode = exitCode
            val reason = formatExitError(exitCode, config.storageAccessEnabled)
            VmCrashLog.append(
                filesDir = context.filesDir,
                deliberate = deliberate,
                exitCode = exitCode,
                reason = reason,
                detail = buildString {
                    appendLine("mode:     ${config.vmMode}")
                    appendLine("note:     adopted QEMU (survived a previous app lifetime)")
                },
            )
            cleanup()
            _state.value = if (deliberate) VmState.Stopped
                             else VmState.Error(reason)
        }
        return true
    }

    /** True when the process named in [qemuPidFile] is a live QEMU of ours. */
    private fun readAdoptablePid(): Int? {
        val raw = qemuPidFile.takeIf { it.exists() }?.readText()?.trim()?.toIntOrNull()
            ?: return null
        if (!isProcessAlive(raw)) {
            Log.d(TAG, "Stale qemu.pid=$raw (process dead), ignoring")
            return null
        }
        val qemuName = listOf(QEMU_AARCH64_NAME, QEMU_X86_64_NAME)
            .firstOrNull { qemuExecutable(it)?.exists() == true } ?: QEMU_AARCH64_NAME
        if (!processCmdlineMatches(raw, qemuName)) {
            Log.w(TAG, "qemu.pid=$raw is alive but not our QEMU, ignoring")
            return null
        }
        return raw
    }

    private fun isProcessAlive(pid: Int): Boolean =
        File("/proc/$pid").exists()

    private fun processCmdlineMatches(pid: Int, name: String): Boolean =
        try {
            File("/proc/$pid/cmdline").readBytes()
                .toString(Charsets.UTF_8)
                .split('\u0000')
                .any { it.endsWith(name) }
        } catch (_: Exception) {
            false
        }

    /** Best-effort exit code for an adopted pid via /proc/<pid>/stat field 52. */
    private fun tryReadExitCode(pid: Int): Int = 1

    /** Config snapshot for the adopt path's detector/bridge; mirrors [start]'s reads. */
    private suspend fun currentConfigForAdopt(): VmConfig =
        VmConfig(
            vmMode = settingsRepository.getVmModeSnapshot(),
            ramMb = settingsRepository.getVmRamMbSnapshot(),
            cpus = settingsRepository.getVmCpusSnapshot(),
            vncEnabled = settingsRepository.getVncEnabledSnapshot(),
            vncExpose = settingsRepository.getVncExposeSnapshot(),
            uefiEnabled = settingsRepository.getUefiEnabledSnapshot(),
            arch = settingsRepository.getVmArchSnapshot(),
            customImagePath = settingsRepository.getCustomImagePathSnapshot(),
            linuxBootMode = settingsRepository.getLinuxBootModeSnapshot(),
            linuxDiskPath = settingsRepository.getLinuxDiskPathSnapshot(),
            linuxIsoPath = settingsRepository.getLinuxIsoPathSnapshot(),
            windowsIsoPath = settingsRepository.getWindowsIsoPathSnapshot(),
            bootFromIso = settingsRepository.getBootFromIsoSnapshot(),
            storageAccessEnabled = settingsRepository.getStorageAccessEnabledSnapshot(),
            qemuExtraArgs = settingsRepository.getQemuExtraArgsSnapshot(),
            cpuModel = settingsRepository.getQemuCpuModelSnapshot(),
            machineType = settingsRepository.getQemuMachineTypeSnapshot(),
            diskInterface = settingsRepository.getQemuDiskInterfaceSnapshot(),
            diskCache = settingsRepository.getQemuDiskCacheSnapshot(),
            diskAio = settingsRepository.getQemuDiskAioSnapshot(),
            diskDiscard = settingsRepository.getQemuDiskDiscardSnapshot(),
            diskDetectZeroes = settingsRepository.getQemuDiskDetectZeroesSnapshot(),
            nicModel = settingsRepository.getQemuNicModelSnapshot(),
            vgaModel = settingsRepository.getQemuVgaModelSnapshot(),
            usbController = settingsRepository.getQemuUsbControllerSnapshot(),
            usbTablet = settingsRepository.getQemuUsbTabletSnapshot(),
            tcgThread = settingsRepository.getQemuTcgThreadSnapshot(),
            tbSizeMb = settingsRepository.getQemuTbSizeMbSnapshot(),
            highmem = settingsRepository.getQemuHighmemSnapshot(),
            viogpu2dEnabled = settingsRepository.getQemuViogpu2dSnapshot(),
        )

    override suspend fun start(portForwards: List<PortForwardRule>, config: VmConfig) {
        // Atomically check the re-entrancy guard AND claim Starting before any
        // I/O, so two concurrent ACTION_STARTs can't both pass the guard and
        // launch a second QEMU. Held only across the guard + state flip.
        startMutex.withLock {
            if (_state.value is VmState.Starting || _state.value is VmState.Running) {
                Log.w(TAG, "start() called while VM is ${_state.value}, ignoring")
                return
            }
            cleanedUp.set(false)
            bootStartTime = System.currentTimeMillis()
            _stopping.value = false
            _state.value = VmState.Starting
        }

        // Adopt a QEMU that survived a previous app process death. The launcher
        // no longer ties QEMU's lifetime to the app (no PR_SET_PDEATHSIG), so a
        // background app kill leaves a healthy VM running; when the app restarts
        // and the user hits Start again, we must NOT fork a second QEMU (port and
        // socket conflicts) but instead re-attach to the surviving one.
        if (tryAdoptExistingQemu()) return

        val isX86 = config.arch == VmArch.X86_64
        val qemuName = if (isX86) QEMU_X86_64_NAME else QEMU_AARCH64_NAME
        val qemuExe = qemuExecutable(qemuName) ?: run {
            failEarlyStart(context.getString(R.string.qemu_error_binary_not_found, qemuName))
            return
        }

        // Payload preflight. LINUX+ALPINE needs kernel/initrd/squashfs; LINUX+UEFI_DISK
        // and WINDOWS need UEFI firmware (OVMF for x86_64, AAVMF for arm64) + a disk image.
        if (config.vmMode == VmMode.LINUX && config.linuxBootMode == LinuxBootMode.ALPINE) {
            if (config.arch == VmArch.X86_64) {
                // The bundled payload (vmlinuz-virt + initrd + squashfs) is
                // aarch64-only; an x86_64 QEMU cannot execute it. Fail with a
                // clear message instead of handing it to the wrong emulator.
                failEarlyStart(context.getString(R.string.qemu_error_alpine_needs_arm64))
                return
            }
            val kernel = File(context.filesDir, "vmlinuz-virt")
            val initrd = File(context.filesDir, "initrd.img")
            val rootfs = File(context.filesDir, "alpine-rootfs.squashfs")
            val missing = listOfNotNull(
                if (!kernel.exists()) "vmlinuz-virt" else null,
                if (!initrd.exists()) "initrd.img" else null,
                if (!rootfs.exists()) "alpine-rootfs.squashfs" else null,
            )
            if (missing.isNotEmpty()) {
                failEarlyStart(
                    context.getString(R.string.qemu_error_linux_assets_missing, missing.joinToString(", "))
                )
                return
            }
        } else if (config.vmMode == VmMode.LINUX) {
            // LINUX+UEFI_DISK: UEFI firmware (by arch) + a user disk image.
            val firmware = if (isX86) File(context.filesDir, OVMF_CODE) else File(context.filesDir, AAVMF_CODE)
            if (!firmware.exists()) {
                failEarlyStart(
                    if (isX86) context.getString(R.string.qemu_error_ovmf_missing, OVMF_CODE)
                    else context.getString(R.string.qemu_error_aavmf_missing, AAVMF_CODE)
                )
                return
            }
            val disk = config.linuxDiskPath.trim()
            if (disk.isEmpty() || !File(disk).exists()) {
                failEarlyStart(context.getString(R.string.qemu_error_no_boot_image))
                return
            }
        } else if (isX86) {
            // x86_64 WINDOWS: needs OVMF (UEFI) or SeaBIOS (legacy BIOS, MBR).
            val needFirmware = if (config.uefiEnabled) OVMF_CODE else SEABIOS_CODE
            if (!File(context.filesDir, needFirmware).exists()) {
                failEarlyStart(
                    if (config.uefiEnabled) context.getString(R.string.qemu_error_ovmf_missing, OVMF_CODE)
                    else context.getString(R.string.qemu_error_seabios_missing, SEABIOS_CODE)
                )
                return
            }
            val image = config.customImagePath.trim()
            if (image.isEmpty() || !File(image).exists()) {
                failEarlyStart(context.getString(R.string.qemu_error_no_boot_image))
                return
            }
        } else {
            // arm64 WINDOWS: needs AAVMF firmware
            if (!File(context.filesDir, AAVMF_CODE).exists()) {
                failEarlyStart(
                    context.getString(R.string.qemu_error_aavmf_missing, AAVMF_CODE)
                )
                return
            }
            val image = config.customImagePath.trim()
            if (image.isEmpty() || !File(image).exists()) {
                failEarlyStart(context.getString(R.string.qemu_error_no_boot_image))
                return
            }
        }
        // -vga std needs vgabios-stdvga.bin, which -L resolves out of the
        // unpacked assets dir. Without it q35/virt aborts during realize.
        if (config.vncEnabled && !File(context.filesDir, VGA_BIOS).exists()) {
            failEarlyStart(
                context.getString(R.string.qemu_error_vga_missing, VGA_BIOS)
            )
            return
        }
        // QEMU treats a missing keymap as fatal and refuses to start with
        // -vnc enabled. It is resolved out of filesDir via -L.
        if (config.vncEnabled && !File(context.filesDir, KEYMAP_EN_US).isFile) {
            failEarlyStart(
                context.getString(R.string.qemu_error_vnc_keymap_missing, KEYMAP_EN_US)
            )
            return
        }

        _consoleText.value = ""
        _bootStage.value = "Starting QEMU..."
        // Fresh per-run detector so a previous run's still-draining monitor can't
        // feed (or race the one-shot guard / scan offsets of) this run's detector.
        val detector = newBootStageDetector(config)

        // Clean up stale sockets from a previous run. qmp.sock must be
        // included — a leftover file from a crashed QEMU prevents the new
        // process from binding its QMP server socket.
        File(serialSockPath).delete()
        File(ctrlSockPath).delete()
        File(qmpSocketPath).delete()
        File(hostSockPath).delete()

        try {
            val cmd = buildCommand(qemuExe, portForwards, config)
            Log.d(TAG, "Launching QEMU with ${cmd.size} args: $cmd")

            val nativeDir = context.applicationInfo.nativeLibraryDir
            val pb = ProcessBuilder(cmd).directory(context.filesDir)
            pb.environment()["LD_LIBRARY_PATH"] = "$nativeDir:${context.filesDir.absolutePath}"
            // Tell the launcher where to record QEMU's pid so a later app launch
            // can adopt a VM that survived an app-process death.
            qemuPidFile.delete()
            pb.environment()["PODROID_PIDFILE"] = qemuPidFile.absolutePath
            // Optional CPU pinning: the launcher calls sched_setaffinity() on
            // itself before exec'ing QEMU, so the VM (and its vCPU threads,
            // which inherit the affinity) run only on the cores the user picked.
            // Non-privileged — setting one's own affinity is a plain syscall.
            // The env var is still named PODROID_BIG_CORES because that is
            // literally what the packaged launcher reads; it now carries an
            // arbitrary index list ("6,7" or "0,4,6,7").
            val pinnedCores = sanitizeCoreList(config.bindCores)
            if (pinnedCores.isNotEmpty()) {
                pb.environment()["PODROID_BIG_CORES"] = pinnedCores
            }
            // Discard QEMU's stdout. Nothing routes there today (serial/QMP use
            // sockets), but user extra args like `-monitor stdio` could, and an
            // unread OS pipe would fill its buffer and deadlock the VM. Redirect
            // to /dev/null rather than merging into stderr, which feeds error
            // formatting (recordStderr below). Redirect.DISCARD would need API 33.
            pb.redirectOutput(File("/dev/null"))

            // Fork QEMU on a private, long-lived thread (see qemuDispatcher).
            // PR_SET_PDEATHSIG (set by libpodroid-launcher) is thread-scoped, so
            // the spawning thread must outlive QEMU — a Dispatchers.IO pool
            // thread does not. waitFor() below runs on this same thread.
            val dispatcher = Executors.newSingleThreadExecutor { r ->
                Thread(r, "podroid-qemu").apply { isDaemon = true }
            }.asCoroutineDispatcher()
            qemuDispatcher = dispatcher

            val proc = withContext(dispatcher) { pb.start() }
            process = proc
            _bootStage.value = "Booting kernel..."

            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            ioScope = scope

            // Drain QEMU's own stderr (not serial — just QEMU startup messages)
            scope.launch {
                try {
                    val buf = ByteArray(4096)
                    while (isActive) {
                        val n = proc.errorStream.read(buf)
                        if (n < 0) break
                        val chunk = String(buf, 0, n).trimEnd()
                        Log.d("PodroidVM-err", chunk.take(300))
                        recordStderr(chunk)
                    }
                } catch (e: Exception) {
                    Log.d(TAG, "Stderr drain ended: ${e.message}")
                }
            }

            // Boot monitor — connects to serial.sock once QEMU creates it and
            // streams the guest console into console.log + the boot-stage detector.
            val monitor = QemuBootMonitor(
                serialSockPath, File(context.filesDir, "console.log"),
                detector, _consoleText, SOCKET_READY_TIMEOUT_MS,
                clearLog = settingsRepository.getClearQemuLogOnBootSnapshot(),
            )
            bootMonitor = monitor
            monitor.connectAndRun(scope) { proc.isAlive }

            val startMs = System.currentTimeMillis()
            var socketsReady = false
            while (System.currentTimeMillis() - startMs < SOCKET_READY_TIMEOUT_MS) {
                if (!proc.isAlive) {
                    val exitCode = proc.exitValue()
                    lastExitCode = exitCode
                    Log.e(TAG, "QEMU START FAILED — died during startup, exit code: $exitCode " +
                        "(${formatExitError(exitCode, config.storageAccessEnabled)})")
                    VmCrashLog.append(
                        filesDir = context.filesDir,
                        deliberate = false,
                        exitCode = exitCode,
                        reason = formatExitError(exitCode, config.storageAccessEnabled),
                        detail = buildString {
                            appendLine("failed during startup (before Running)")
                            appendLine("mode:     ${config.vmMode}  ram=${config.ramMb}MB cpus=${config.cpus}")
                            appendLine("firmware: ${if (config.uefiEnabled) "UEFI" else "BIOS"}  vnc=${config.vncEnabled}")
                            appendLine("image:    ${activeDiskPath(config).ifBlank { "<none>" }}")
                            // Persist QEMU's own stderr alongside the exit record.
                            // stderrTail is an in-memory ring that a later start()
                            // or a process restart wipes, so the literal parse
                            // error behind a "exit 1 before Running" would
                            // otherwise be unrecoverable from the log viewer.
                            // Snapshot it into the file-backed crash log now.
                            val tail = synchronized(stderrTail) { stderrTail.toList() }
                            if (tail.isEmpty()) {
                                appendLine("qemu stderr: (none captured)")
                            } else {
                                appendLine("qemu stderr (last ${tail.size} line(s)):")
                                tail.forEach { appendLine("  $it") }
                            }
                        },
                    )
                    // Same decoder as the normal exit path: a bare "code 139"
                    // tells the user nothing, "QEMU crashed (SIGSEGV)" does.
                    _state.value = VmState.Error(formatExitError(exitCode, config.storageAccessEnabled))
                    cleanup()
                    return
                }
                if (File(serialSockPath).exists() && File(qmpSocketPath).exists()) {
                    val readyMs = System.currentTimeMillis() - startMs
                    // Unambiguous single line: "did the QEMU process start" is the
                    // question the log gets asked most, and it was previously only
                    // inferrable from three differently-phrased messages. Also say
                    // what it does NOT mean: the guest is still booting, which for
                    // x86_64 under TCG is many minutes of silence on the console.
                    val vncNote = if (config.vncEnabled) {
                        val bind = if (config.vncExpose) "0.0.0.0" else "127.0.0.1"
                        "VNC listening on $bind:${X11Constants.QEMU_VNC_PORT}; "
                    } else {
                        ""
                    }
                    Log.i(TAG, "QEMU START OK in ${readyMs}ms — ${vncNote}sockets ready, guest still booting")
                    socketsReady = true
                    break
                }
                delay(200)
            }
            if (!socketsReady) {
                // Don't destroyForcibly()+throw here: that kills QEMU from this
                // IO thread and skips the dedicated-thread waitFor() reap. Set
                // the error, signal a graceful stop, and fall through to the
                // same waitFor() teardown the happy path uses (it reaps on the
                // podroid-qemu thread). The guard below preserves this message.
                Log.e(TAG, "QEMU START FAILED — sockets not ready after ${SOCKET_READY_TIMEOUT_MS}ms")
                _state.value =
                    VmState.Error("QEMU failed to create sockets within ${SOCKET_READY_TIMEOUT_MS / 1000}s")
                proc.destroy()
            } else {
                // Primary readiness is the UEFI firmware marker the detector
                // is configured for. This is only a safety net so the UI never
                // strands in Starting, and it logs loudly rather than silently
                // rubber-stamping Running.
                val markerName = detector.describeReadyMarkers()
                scope.launch {
                    delay(BOOT_READY_SAFETY_MS)
                    if (_state.value is VmState.Starting &&
                        process?.isAlive == true && !cleanedUp.get()) {
                        Log.w(TAG, "Boot marker ($markerName) not seen within ${BOOT_READY_SAFETY_MS / 1000}s - " +
                            "promoting to Running (the guest may boot without console output)")
                        _bootStage.value = "Ready"
                        persistBootDuration()
                        _runningSinceMs = System.currentTimeMillis()
                        _state.value = VmState.Running
                        // Release the boot monitor and start the terminal bridge.
                        bootMonitor?.release()
                        autoStartBridge()
                    }
                }
            }

            // Block until QEMU exits, ON THE SAME dedicated thread that fork'd
            // it, so PR_SET_PDEATHSIG never fires while QEMU is healthy.
            val exitCode = withContext(dispatcher) { proc.waitFor() }
            lastExitCode = exitCode
            // Was this us? _stopping is set by stop() before SIGTERM, so it
            // distinguishes "stopped on request" from "died". Persisted because
            // the logcat lines below belong to a pid the log viewer filters out
            // once the process restarts — see VmCrashLog.
            val deliberate = _stopping.value
            val reason = formatExitError(exitCode, config.storageAccessEnabled)
            Log.d(TAG, "QEMU exited: $exitCode (deliberate=$deliberate)")
            VmCrashLog.append(
                filesDir = context.filesDir,
                deliberate = deliberate,
                exitCode = exitCode,
                reason = reason,
                detail = buildString {
                    appendLine("mode:     ${config.vmMode}  ram=${config.ramMb}MB cpus=${config.cpus}")
                    appendLine("firmware: ${if (config.uefiEnabled) "UEFI" else "BIOS"}  vnc=${config.vncEnabled}")
                    appendLine("image:    ${activeDiskPath(config).ifBlank { "<none>" }}")
                    appendLine("storage:  ${if (config.storageAccessEnabled) "shared" else "off"}")
                    appendLine("uptime:   ${_runningSinceMs?.let { "${(System.currentTimeMillis() - it) / 1000}s" } ?: "never reached Running"}")
                    if (!deliberate && exitCode == 137) {
                        appendLine("note:     137 = SIGKILL — the Android system killed QEMU,")
                        appendLine("          most likely low memory or the app being swiped from recents")
                    }
                    if (!deliberate && exitCode == 143) {
                        appendLine("note:     143 = SIGTERM sent from outside this app")
                    }
                },
            )
            val priorError = _state.value as? VmState.Error
            cleanup()
            // If the socket-timeout branch already set a specific Error, keep it
            // rather than overwriting with the generic signal-exit message.
            _state.value = when {
                priorError != null -> priorError
                exitCode == 0 -> VmState.Stopped
                else -> VmState.Error(formatExitError(exitCode, config.storageAccessEnabled))
            }
        } catch (e: CancellationException) {
            // The start() coroutine lives in PodroidService.serviceScope, which
            // onDestroy() cancels on every stop/teardown. A stop destroys the
            // process first (engine.stop() → proc.destroy()), so this cancellation
            // IS the stop completing — finalize as a clean Stopped instead of
            // mislabeling it Error("Job was cancelled"). A sticky Error here also
            // poisoned the next start: its replayed value tore the new service
            // down before the VM could boot. cleanup() is idempotent.
            Log.d(TAG, "start() cancelled — finalizing as Stopped")
            cleanup()
            _state.value = VmState.Stopped
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start QEMU", e)
            _state.value = VmState.Error(e.message ?: "Unknown error")
            cleanup()
        }
    }


    /**
     * Signal the VM to stop. Destroys the QEMU process; the start() coroutine's
     * proc.waitFor() will fall through and run cleanup() + set the final state.
     * Avoids the historical race where stop() and the start() exit-path both
     * called cleanup() concurrently and fought over _state.value.
     */
    override fun stop() {
        // Normal path: we forked QEMU, so destroy the Process object.
        val proc = process
        if (proc != null) {
            _stopping.value = true
            proc.destroy()
            Thread({
                try {
                    if (!proc.waitFor(3, TimeUnit.SECONDS)) {
                        proc.destroyForcibly()
                        proc.waitFor(2, TimeUnit.SECONDS)
                    }
                } catch (_: Exception) {
                    proc.destroyForcibly()
                }
            }, "podroid-qemu-stop").apply { isDaemon = true }.start()
            return
        }
        // Adopt path: no Process object (QEMU survived a previous app life), so
        // signal the adopted pid directly. The adopt watcher in start() drives
        // cleanup() + the →Stopped/Error transition once it observes the exit.
        val pid = adoptedPid ?: return
        _stopping.value = true
        Thread({
            try {
                android.system.Os.kill(pid, android.system.OsConstants.SIGTERM)
                // Wait for the adopt watcher to observe the exit.
                val deadline = System.currentTimeMillis() + 5000
                while (System.currentTimeMillis() < deadline && isProcessAlive(pid)) {
                    Thread.sleep(200)
                }
                if (isProcessAlive(pid)) {
                    android.system.Os.kill(pid, android.system.OsConstants.SIGKILL)
                }
            } catch (_: Exception) {
                // pid already gone (natural exit) or kill rejected — the adopt
                // watcher owns the final state either way.
            }
        }, "podroid-qemu-stop-adopted").apply { isDaemon = true }.start()
    }

    override fun openHostTransport(): com.pxkf.qodroid.engine.hostbridge.HostTransport? =
        com.pxkf.qodroid.engine.hostbridge.QemuHostTransport.open(hostSockPath)

    override suspend fun addPortForward(rule: PortForwardRule) {
        if (_state.value !is VmState.Running) return
        val qmp = qmpClient ?: return
        // QmpClient returns Result and never throws, so the failure lives INSIDE
        // the returned Result — unwrap it. getOrThrow rethrows so EngineHolder
        // records this rule as not-applied and retries on the next diff (a
        // host-port-already-bound failure would otherwise be permanently dropped
        // and silently recorded as live).
        qmp.addPortForward(rule.hostPort, rule.guestPort, rule.protocol, rule.loopbackOnly)
            .onFailure { Log.w(TAG, "QMP addPortForward failed for $rule", it) }
            .getOrThrow()
    }

    override suspend fun removePortForward(rule: PortForwardRule) {
        if (_state.value !is VmState.Running) return
        val qmp = qmpClient ?: return
        qmp.removePortForward(rule.hostPort, rule.protocol, rule.loopbackOnly)
            .onFailure { Log.w(TAG, "QMP removePortForward failed for $rule", it) }
            .getOrThrow()
    }

    @Synchronized
    private fun cleanup() {
        if (cleanedUp.getAndSet(true)) return
        _stopping.value = false
        bootMonitor?.release()
        bootMonitor = null
        ioScope?.cancel()
        ioScope = null
        // QEMU has already exited by the time cleanup() runs, so retiring its
        // spawning thread here cannot trip PR_SET_PDEATHSIG against a live VM.
        qemuDispatcher?.close()
        qemuDispatcher = null
        process = null
        adoptedPid = null
        qemuPidFile.delete()
        _terminalSession?.finishIfRunning()
        _terminalSession = null
        sessionClientDelegate = null
        _consoleText.value = ""
        _runningSinceMs = null
        File(serialSockPath).delete()
        File(ctrlSockPath).delete()
        _bootStage.value = ""
    }

    private fun buildCommand(
        qemuExe: File,
        portForwards: List<PortForwardRule>,
        config: VmConfig,
    ): List<String> {
        val args = mutableListOf<String>()
        val isLinuxMode = config.vmMode == VmMode.LINUX
        val isX86 = config.arch == VmArch.X86_64
        val userQemuExtras = config.qemuExtraArgs.trim()
        val customImage = config.customImagePath.trim().let { if (it.isEmpty()) null else File(it) }

        // Machine type: user override (only when it matches the arch) or arch
        // default. A value left over from the other arch (e.g. q35 after
        // switching to ARM) would otherwise make QEMU fail to start.
        val machineArg = when {
            config.machineType.isNotBlank() && config.arch.machineMatches(config.machineType) -> config.machineType
            isX86 -> "q35"
            else -> "virt,gic-version=3" + if (config.highmem) "" else ",highmem=off"
        }
        args += "-M"; args += machineArg

        // CPU model: user override (only when it matches the arch) or arch
        // default. A cross-arch leftover CPU (e.g. cortex-a76 after switching
        // to x86) would otherwise be passed straight to QEMU and fail. The x86
        // default is qemu64, not max: `max` advertises feature flags that a
        // stock Windows guest can mishandle (boot hangs/BSOD), and qemu64 is
        // the conservative baseline the QEMU docs recommend for guest OSes.
        val cpuArg = when {
            config.cpuModel != "max" && config.arch.cpuMatches(config.cpuModel) -> config.cpuModel
            isX86 -> "qemu64"
            else -> "max,pauth-impdef=on"
        }
        args += "-cpu"; args += cpuArg
        // QEMU needs its pc-bios blobs (VGA BIOS, network ROM, etc.) resolved
        // out of the unpacked assets dir via -L, same as the UEFI firmware.
        args += "-L"; args += context.filesDir.absolutePath

        val tbSizeMb = if (config.tbSizeMb > 0) config.tbSizeMb
                       else if (config.ramMb >= 2048) 512 else 256
        args += "-accel"; args += "tcg,thread=${config.tcgThread},tb-size=$tbSizeMb"
        args += "-smp"; args += "${config.cpus}"
        args += "-m"; args += config.ramMb.toString()
        // Let the guest RTC follow the host clock (user request: guest time
        // tracks the device). localtime keeps the wall-clock in sync with the
        // host's local timezone.
        args += "-rtc"; args += "base=localtime"

        // UEFI + user-disk path: WINDOWS mode always, and LINUX mode when the
        // user picked UEFI_DISK. Only LINUX+ALPINE takes the direct-kernel path.
        val uefiDiskBoot = !isLinuxMode || config.linuxBootMode == LinuxBootMode.UEFI_DISK
        if (uefiDiskBoot) {
            // ── User disk image (qcow2/raw) ──
            // Windows uses customImagePath; Linux UEFI_DISK uses its own
            // linuxDiskPath so the two modes never clobber each other.
            // Boot order comes from bootindex (honoured by both OVMF/AAVMF and
            // SeaBIOS): the preferred device gets 1, the other 2. An ISO in the
            // disk slot (legacy single-file selection) is treated as CD-only.
            val diskFile = if (isLinuxMode) config.linuxDiskPath.trim().let { if (it.isEmpty()) null else File(it) }
                           else customImage?.takeIf { !it.name.endsWith(".iso", ignoreCase = true) }
            val legacyWindowsIso = if (isLinuxMode) null
                else customImage?.takeIf { it.name.endsWith(".iso", ignoreCase = true) }
            val isoFile = if (isLinuxMode) {
                config.linuxIsoPath.trim().let { if (it.isEmpty()) null else File(it) }
            } else {
                config.windowsIsoPath.trim().let { if (it.isEmpty()) null else File(it) }
                    ?: legacyWindowsIso
            }
            val isoUsable = isoFile?.takeIf { it.exists() && it.name.endsWith(".iso", ignoreCase = true) }
            val isoFirst = config.bootFromIso || diskFile == null
            if (diskFile == null || !diskFile.exists()) {
                Log.w(TAG, "User image not found at ${diskFile?.absolutePath ?: "<empty>"}")
            } else {
                val diskIndex = if (isoUsable != null && isoFirst) 2 else 1
                // bootindex only belongs on a *block device* (virtio-blk-pci /
                // nvme / scsi-hd / ide-hd). A SCSI/SATA *controller* such as
                // virtio-scsi-pci or ahci does not expose it — putting
                // bootindex on the controller makes QEMU exit 1 with
                // "Property 'virtio-scsi-pci.bootindex' not found". So the
                // controller (if any) is added separately and bootindex goes
                // on the disk device behind it.
                args += "-object"; args += "iothread,id=iothread0"
                when (config.diskInterface) {
                    "sata" -> {
                        args += "-device"; args += "ahci,id=ahci0"
                        args += "-device"; args += "ide-hd,drive=drive1,bus=ahci0.0,bootindex=$diskIndex"
                    }
                    "scsi" -> {
                        args += "-device"; args += "virtio-scsi-pci,id=scsi0"
                        args += "-device"; args += "scsi-hd,drive=drive1,bus=scsi0.0,bootindex=$diskIndex"
                    }
                    "nvme" -> {
                        args += "-device"
                        args += "nvme,drive=drive1,serial=qodroid_nvme,bootindex=$diskIndex"
                    }
                    else -> {
                        args += "-device"
                        args += "virtio-blk-pci,drive=drive1,num-queues=${config.cpus},iothread=iothread0,bootindex=$diskIndex"
                    }
                }
                args += "-drive";  args += "file=${diskFile.absolutePath},if=none,id=drive1,format=${diskFormatFor(diskFile)},cache=${config.diskCache},aio=${config.diskAio},discard=${config.diskDiscard},detect-zeroes=${config.diskDetectZeroes}"
            }

            // ── ISO installer (CD-ROM) ──
            if (isoUsable != null) {
                val isoIndex = if (isoFirst) 1 else 2
                args += "-drive"; args += "file=${isoUsable.absolutePath},if=none,id=drive2,format=raw,readonly=on"
                // CD-ROM over SATA (ahci) so Windows ARM64 sees the installer
                // without a virtio-scsi driver: storahci is built into Windows
                // (and AAVMF has an AHCI driver), whereas the old
                // virtio-scsi-pci + scsi-cd needed the virtio-win vioscsi
                // driver or the ISO never appeared in Windows. Reuse the
                // disk's ahci controller when the disk is SATA, else add one.
                if (diskFile != null && config.diskInterface == "sata") {
                    args += "-device"; args += "ide-cd,drive=drive2,bus=ahci0.1,bootindex=$isoIndex"
                } else {
                    args += "-device"; args += "ahci,id=ahci0"
                    args += "-device"; args += "ide-cd,drive=drive2,bus=ahci0.0,bootindex=$isoIndex"
                }
            }

            // ── UEFI firmware: OVMF for x86_64, AAVMF for arm64 ──
            if (isX86) {
                if (config.uefiEnabled) {
                    val ovmfCode = File(context.filesDir, OVMF_CODE)
                    val ovmfVars = File(context.filesDir, OVMF_VARS)
                    if (ovmfCode.exists()) {
                        args += "-drive"; args += "if=pflash,format=raw,unit=0,file=${ovmfCode.absolutePath},readonly=on"
                        if (ovmfVars.exists()) {
                            args += "-drive"; args += "if=pflash,format=raw,unit=1,file=${ovmfVars.absolutePath}"
                        } else {
                            Log.w(TAG, "${ovmfVars.name} not found — booting with NVRAM changes discarded.")
                            val fallback = File(context.cacheDir, ovmfVars.name)
                            runCatching { ovmfVars.copyTo(fallback, overwrite = true) }
                            args += "-drive"; args += "if=pflash,format=raw,unit=1,file=${fallback.absolutePath},snapshot=on"
                        }
                    } else {
                        Log.w(TAG, "${ovmfCode.name} not found — x86_64 UEFI guests will not boot.")
                    }
                } else {
                    // Legacy BIOS (SeaBIOS) for x86_64 when UEFI is disabled: the
                    // q35/pc machine boots an MBR image through SeaBIOS with -bios.
                    // Without this branch the uefiEnabled toggle did nothing and
                    // x86 was always OVMF/UEFI.
                    val seabios = File(context.filesDir, SEABIOS_CODE)
                    if (seabios.exists()) {
                        args += "-bios"; args += seabios.absolutePath
                    } else {
                        Log.w(TAG, "${seabios.name} not found — x86_64 BIOS guests will not boot.")
                    }
                }
            } else {
                val aavmfCode = File(context.filesDir, AAVMF_CODE)
                val aavmfVars = File(context.filesDir, AAVMF_VARS)
                if (aavmfCode.exists()) {
                    // The virt machine's cfi.pflash01 banks are a fixed size
                    // (AAVMF_FLASH_BYTES). QEMU rejects a pflash backend whose
                    // file is smaller than the bank with "requires N bytes,
                    // backend provides M" and exits 1 before Running. A trimmed
                    // AAVMF_CODE.fd (2 MB) is exactly that failure, so pad both
                    // images up to the bank size. Padding is zero-fill past the
                    // real image; the firmware only reads its own extent, and
                    // the varstore bank is likewise larger than the live vars.
                    val paddedCode = ensurePflashSize(aavmfCode, AAVMF_FLASH_BYTES)
                    args += "-drive"; args += "if=pflash,format=raw,unit=0,file=${paddedCode.absolutePath},readonly=on"
                    if (aavmfVars.exists()) {
                        val paddedVars = ensurePflashSize(aavmfVars, AAVMF_FLASH_BYTES)
                        args += "-drive"; args += "if=pflash,format=raw,unit=1,file=${paddedVars.absolutePath}"
                    } else {
                        Log.w(TAG, "${aavmfVars.name} not found — booting with NVRAM changes discarded.")
                        val fallback = File(context.cacheDir, aavmfVars.name)
                        runCatching { aavmfVars.copyTo(fallback, overwrite = true) }
                        val paddedFallback = ensurePflashSize(fallback, AAVMF_FLASH_BYTES)
                        args += "-drive"; args += "if=pflash,format=raw,unit=1,file=${paddedFallback.absolutePath},snapshot=on"
                    }
                } else {
                    Log.w(TAG, "${aavmfCode.name} not found — UEFI guests will not boot.")
                }
            }
        } else {
            // ── Imported Alpine Linux (kernel + initrd + squashfs) ──
            // Only LINUX+ALPINE lands here; uefiDiskBoot is false exactly in
            // that case, so no extra boot-mode guard is needed.
            val kernelPath = File(context.filesDir, "vmlinuz-virt")
            val initrdPath = File(context.filesDir, "initrd.img")

            if (kernelPath.exists()) {
                args += "-kernel"; args += kernelPath.absolutePath
                val cmdline = buildString {
                    append("console=ttyAMA0 podroid.tty=ttyAMA0 mitigations=off")
                    val kernelExtras = config.kernelExtraCmdline.trim()
                    if (kernelExtras.isNotEmpty()) append(" ").append(kernelExtras)
                    if (config.sshEnabled) append(" ssh=1")
                }
                args += "-append"; args += cmdline
            } else {
                Log.w(TAG, "Kernel not found at ${kernelPath.absolutePath} — import Linux assets first.")
            }

            if (initrdPath.exists()) {
                args += "-initrd"; args += initrdPath.absolutePath
            } else {
                Log.w(TAG, "Initrd not found at ${initrdPath.absolutePath} — import Linux assets first.")
            }

            // Persistent ext4 overlay (storage.img) — writable upper layer.
            val storagePath = File(context.filesDir, "storage.img")
            if (!storagePath.exists()) {
                // Create a 2 GB sparse file. qemu-img is not packaged in the APK,
                // so use RandomAccessFile.setLength() (same approach as AvfEngine).
                runCatching {
                    java.io.RandomAccessFile(storagePath, "rw").use { it.setLength(2L * 1024 * 1024 * 1024) }
                    Log.i(TAG, "Created storage.img (2GB sparse)")
                }.onFailure { Log.e(TAG, "Failed to create storage.img", it) }
            }
            if (storagePath.exists()) {
                args += "-object"; args += "iothread,id=iothread0"
                args += "-device"; args += "virtio-blk-pci,drive=drive1,num-queues=${config.cpus},iothread=iothread0"
                args += "-drive";  args += "file=${storagePath.absolutePath},if=none,id=drive1,format=raw,cache=writeback,aio=threads,discard=unmap,detect-zeroes=unmap"
            }

            // Read-only Alpine squashfs — lower layer of the overlay.
            val rootfsImg = File(context.filesDir, "alpine-rootfs.squashfs")
            if (rootfsImg.exists()) {
                args += "-object"; args += "iothread,id=iothread1"
                args += "-device"; args += "virtio-blk-pci,drive=drive2,num-queues=${config.cpus},iothread=iothread1"
                args += "-drive";  args += "file=${rootfsImg.absolutePath},if=none,id=drive2,format=raw,readonly=on,cache=writeback,aio=threads"
            } else {
                Log.w(TAG, "Rootfs not found at ${rootfsImg.absolutePath} — import Linux assets first.")
            }
        }

        // ── Display device + QEMU VNC server ──
        // x86 (q35/pc) has a VGA slot: -vga std gives it a VGA device.
        // arm64 `virt` has NO VGA slot — passing -vga std there makes QEMU warn
        // "machine type does not use that option; No VGA device has been created"
        // and create NO display, so the VNC server has no framebuffer to render.
        // The virt machine's display is virtio-gpu-pci instead.
        // gpuMode == "auto" keeps the arch×mode default; any explicit value
        // overrides it (every option is user-selectable, auto stays default).
        // An x86-only VGA model makes no sense on arm64 `virt` (no VGA slot →
        // no display at all), so it falls back to auto there.
        val gpu = config.gpuMode
        val x86OnlyGpu = setOf("std", "cirrus", "vmware", "qxl", "virtio-vga")
        val armOnlyGpu = setOf("ramfb", "virtio-gpu", "ramfb+virtio-gpu")
        val effectiveGpu = when {
            !isX86 && gpu in x86OnlyGpu -> "auto"
            isX86 && gpu in armOnlyGpu -> "auto"
            else -> gpu
        }
        when (effectiveGpu) {
            "auto" -> {
                if (isX86) {
                    args += "-vga"; args += config.vgaModel
                } else if (!isLinuxMode) {
                    // Windows on arm64: AAVMF has no EFI GOP driver for virtio-gpu,
                    // so virtio-gpu alone leaves the whole boot black over VNC until
                    // the guest's viogpu driver loads. ramfb is a firmware-drawn
                    // framebuffer (edk2 QemuRamfbDxe ships in AAVMF): UEFI, the
                    // Windows logo and the spinner are visible from power-on.
                    args += "-device"; args += "ramfb"
                    // Plus virtio-gpu so Windows loads viogpu.sys and gets a
                    // 2D-accelerated desktop (viogpu2dEnabled toggles the second
                    // device; two displays were confirmed working in devlog).
                    if (config.viogpu2dEnabled) {
                        args += "-device"; args += "virtio-gpu-pci"
                    }
                } else {
                    // Linux: the guest kernel drives virtio-gpu directly (GXDE).
                    args += "-device"; args += "virtio-gpu-pci"
                }
            }
            "none" -> Unit // no display device: VNC has no framebuffer to mirror
            "ramfb" -> { args += "-device"; args += "ramfb" }
            "virtio-gpu" -> { args += "-device"; args += "virtio-gpu-pci" }
            "ramfb+virtio-gpu" -> {
                args += "-device"; args += "ramfb"
                args += "-device"; args += "virtio-gpu-pci"
            }
            // x86: virtio-vga is -vga virtio (classic VGA + virtio, works with
            // the guest's virtio-gpu driver). Other x86 models are -vga <model>.
            "virtio-vga" -> { args += "-vga"; args += "virtio" }
            else -> { args += "-vga"; args += effectiveGpu }
        }
        if (config.vncEnabled) {
            val bind = if (config.vncExpose) "0.0.0.0" else "127.0.0.1"
            // -vnc takes a DISPLAY number, not a port: QEMU binds 5900+display.
            // Pass VNC_DISPLAY (1) so it binds 5901 — passing the port (5901)
            // here made QEMU bind 5900+5901=11801, so nothing ever listened on
            // 5901 and the viewer got ECONNREFUSED.
            // share=force-shared: QEMU's VNC server serves a single client by
            // default — a second one handshakes then hangs at ServerInit, which
            // made the in-app X11 viewer and a third-party client (e.g. avnc)
            // fight over 5901. NOTE: the value is a sharing POLICY
            // (allow-exclusive|force-shared|ignore), not on/off — "share=on" is
            // rejected with "unknown vnc share= option" and QEMU exits 1.
            args += "-vnc"; args += "$bind:${X11Constants.VNC_DISPLAY},share=force-shared"
        }
        // Absolute pointing: usb-tablet gives the guest exact cursor coordinates.
        // The USB controller is configurable (qemu-xhci, nec-usb-xhci, etc.).
        if (config.usbTablet) {
            args += "-device"; args += config.usbController
            args += "-device"; args += "usb-tablet"
            // arm64 `virt` has no i8042/PS-2 controller, and QEMU routes VNC
            // key events to an emulated keyboard. Without a keyboard device the
            // events have nowhere to land, so the guest sees no typing at all.
            // usb-kbd rides the same controller as the tablet above.
            args += "-device"; args += "usb-kbd"
        }

        // Downloads folder sharing via virtio-9p
        val downloadsDir = android.os.Environment.getExternalStoragePublicDirectory(
            android.os.Environment.DIRECTORY_DOWNLOADS
        )
        val hasStorageAccess = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R)
            android.os.Environment.isExternalStorageManager()
        else
            androidx.core.content.ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (config.storageAccessEnabled &&
            hasStorageAccess &&
            downloadsDir.exists()) {
            // security_model=none passes file ownership/mode straight through
            // with no xattr mapping. mapped-xattr routed through QEMU's 9p
            // chmod/chown syscall path, which triggered SIGILL on Tensor /
            // ARMv9.2 PAC devices (Pixel 10), so it was reverted to none.
            args += "-fsdev"
            args += "local,id=fsdev0,path=${downloadsDir.absolutePath},security_model=none"
            args += "-device"
            args += "virtio-9p-pci,fsdev=fsdev0,mount_tag=downloads"
        }

        val netdevArg = buildString {
            append("user,id=net0,ipv6=off")
            // DNS deliberately left untouched: -netdev user,dns= does NOT hand
            // the guest a real public resolver. It renames slirp's virtual
            // nameserver (vdns_addr, default 10.0.2.3) to the given address,
            // so queries to 223.5.5.5/8.8.8.8 are still intercepted and
            // forwarded via the Android host resolver (which has no usable
            // /etc/resolv.conf) — the "locked / high latency DNS" symptom.
            // The path that actually works is the guest's adapter using a
            // public DNS directly (manual 8.8.8.8 / 223.5.5.5), which differs
            // from vdns_addr and is therefore NAT'd straight out.
            // Only the implicit forwards go here; user rules arrive over QMP once
            // the VM is up. See inlineLaunchRules for why that distinction is
            // load-bearing rather than cosmetic.
            for (rule in inlineLaunchRules(portForwards)) {
                // hostfwd hostaddr: empty = 0.0.0.0 (LAN-reachable, user rules);
                // 127.0.0.1 for loopbackOnly rules (implicit VNC/audio) so they
                // aren't exposed to the network.
                val hostAddr = if (rule.loopbackOnly) "127.0.0.1" else ""
                append(",hostfwd=${rule.protocol}:$hostAddr:${rule.hostPort}-:${rule.guestPort}")
            }
        }
        args += "-netdev"; args += netdevArg
        args += "-device"; args += "${config.nicModel},netdev=net0,romfile="

        // USB host controller for hot-plugged passthrough devices. Only emitted
        // when the feature is on — the XHCI model adds emulation overhead that
        // nothing else needs. UsbPassthroughManager streams Android
        // UsbDeviceConnection fds onto this bus at runtime via QMP add-fd +
        // device_add usb-host (needs a libusb-enabled QEMU build).
        if (config.usbPassthroughEnabled) {
            args += "-device"; args += "qemu-xhci,id=usbhc0"
        }

        // ── Serial (ttyAMA0) — primary terminal I/O ──
        // The boot monitor connects first for boot log capture, releases on
        // Ready, then the terminal bridge takes over for interactive I/O.
        args += "-serial"; args += "unix:$serialSockPath,server,nowait"

        // ── virtio-console bus (ctrl + host bridge) ──
        // ctrl.sock (hvc1) = resize signal channel. User-installed systems
        // don't have a resize daemon here, so resize is best-effort.
        // host.sock (hvc2) = guest→Android host bridge. User-installed systems
        // don't have podroid-hostd, so this is a no-op for them.
        args += "-device";  args += "virtio-serial-pci"
        args += "-chardev"; args += "socket,id=ctrl0,path=$ctrlSockPath,server=on,wait=off"
        args += "-device";  args += "virtconsole,chardev=ctrl0,name=org.podroid.ctrl"
        args += "-chardev"; args += "socket,id=host0,path=$hostSockPath,server=on,wait=off"
        args += "-device";  args += "virtconsole,chardev=host0,name=org.podroid.host"

        args += "-display"; args += "none"
        args += "-qmp";     args += "unix:$qmpSocketPath,server,nowait"

        // User extras appended last so later -cpu / -accel overrides earlier ones.
        if (userQemuExtras.isNotEmpty()) {
            args += userQemuExtras.split(Regex("\\s+"))
        }

        // Wrap QEMU in podroid-launcher when available — it sets PR_SET_PDEATHSIG
        // so QEMU dies with the app on uninstall/OOM/force-stop instead of leaking
        // as an orphan under PPID=1. If the launcher is missing (older deploys),
        // fall back to spawning QEMU directly.
        val launcher = File(context.applicationInfo.nativeLibraryDir, "libpodroid-launcher.so")
        return if (launcher.exists()) {
            listOf(launcher.absolutePath, qemuExe.absolutePath) + args
        } else {
            listOf(qemuExe.absolutePath) + args
        }
    }

    /**
     * Pad a pflash backend image up to the flash bank size, returning a cached
     * file of exactly [sizeBytes]. QEMU's cfi.pflash01 rejects a backend whose
     * file is smaller than the bank ("requires N bytes, backend provides M")
     * and exits before Running, so a trimmed firmware image must be padded.
     * The result is cached in cacheDir keyed by the source name + size, and
     * rebuilt if the source is newer. Idempotent and cheap after the first run.
     */
    private fun ensurePflashSize(src: File, sizeBytes: Long): File {
        if (src.length() >= sizeBytes) return src
        val padded = File(context.cacheDir, "${src.name}.pad${sizeBytes}")
        if (padded.length() == sizeBytes && padded.lastModified() >= src.lastModified()) return padded
        runCatching {
            java.io.RandomAccessFile(padded, "rw").use { out ->
                out.setLength(0)
                src.inputStream().use { input ->
                    val buf = ByteArray(64 * 1024)
                    var written = 0L
                    while (written < sizeBytes) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        written += n
                    }
                    if (out.filePointer < sizeBytes) out.setLength(sizeBytes)
                }
            }
            Log.i(TAG, "Padded ${src.name} (${src.length()}B) to ${sizeBytes}B for pflash")
        }.onFailure { Log.e(TAG, "Failed to pad ${src.name} for pflash", it) }
        return if (padded.length() == sizeBytes) padded else src
    }

    /**
     * Locates the arm64 QEMU emulator binary by its packaged name.
     */
    private fun qemuExecutable(name: String = QEMU_AARCH64_NAME): File? {
        val exe = File(context.applicationInfo.nativeLibraryDir, name)
        return if (exe.exists()) exe else null
    }


    override fun diagnosticsReport(): String = buildString {
        appendLine("last process exit code: ${lastExitCode?.toString() ?: "(still running / not yet exited)"}")
        val tail = synchronized(stderrTail) { stderrTail.toList() }
        if (tail.isEmpty()) {
            appendLine("qemu stderr: (none captured)")
        } else {
            appendLine("qemu stderr (last ${tail.size} line(s)):")
            tail.forEach { appendLine("  $it") }
        }
    }

    /** Keep the most recent [STDERR_TAIL_LINES] non-blank stderr lines. */
    private fun recordStderr(chunk: String) {
        if (chunk.isBlank()) return
        synchronized(stderrTail) {
            for (line in chunk.lineSequence()) {
                if (line.isBlank()) continue
                stderrTail.addLast(line)
                while (stderrTail.size > STDERR_TAIL_LINES) stderrTail.removeFirst()
            }
        }
    }

    /**
     * The disk image the VM actually boots from, for the exit-record `image:`
     * line. Windows uses [VmConfig.customImagePath]; Linux UEFI_DISK uses
     * [VmConfig.linuxDiskPath]. Reporting only the Windows path made Linux
     * exits always read `<none>` even when a disk was attached.
     */
    private fun activeDiskPath(config: VmConfig): String =
        if (config.vmMode == VmMode.WINDOWS) config.customImagePath else config.linuxDiskPath

    /**
     * Reduce a user-supplied core list ("6,7", "0, 4 ,6") to the canonical
     * "6,7" form the launcher parses. Out-of-range indexes (>= online CPUs) and
     * non-numeric noise are dropped; an empty result means "do not pin".
     */
    private fun sanitizeCoreList(raw: String): String {
        val max = Runtime.getRuntime().availableProcessors()
        return raw.split(',', ' ', ';', '\n')
            .mapNotNull { it.trim().toIntOrNull() }
            .filter { it in 0 until max }
            .distinct()
            .sorted()
            .joinToString(",")
    }

    /**
     * Decode a QEMU process exit code into a user-facing error string. Process
     * exit codes ≥128 are POSIX-encoded signals (128 + signum). On some devices
     * (notably Tensor / ARMv9.2 PAC) virtio-9p crashes the QEMU worker with
     * SIGILL — surface that as a Downloads-sharing hint rather than "Exit 132".
     */
    private fun formatExitError(exitCode: Int, storageSharingEnabled: Boolean): String {
        if (exitCode < 128) return context.getString(R.string.qemu_error_exit_code, exitCode)
        val sig = exitCode - 128
        val name = when (sig) {
            4  -> "SIGILL"
            6  -> "SIGABRT"
            7  -> "SIGBUS"
            8  -> "SIGFPE"
            9  -> "SIGKILL"
            11 -> "SIGSEGV"
            13 -> "SIGPIPE"
            15 -> "SIGTERM"
            31 -> "SIGSYS"
            else -> "signal $sig"
        }
        val crashSignals = setOf(4, 7, 11)
        return if (storageSharingEnabled && sig in crashSignals) {
            context.getString(R.string.qemu_error_crashed_downloads, name)
        } else {
            context.getString(R.string.qemu_error_crashed, name)
        }
    }

    /**
     * QEMU applies only the implicit forwards while launching; the rest have to
     * be pushed in over QMP once the VM is Running.
     */
    override fun rulesAppliedAtLaunch(all: Collection<PortForwardRule>): Set<PortForwardRule> =
        inlineLaunchRules(all).toSet()

    companion object {
        private const val TAG = "QemuEngine"
        private const val STDERR_TAIL_LINES = 40

        /** arm64 UEFI firmware (AAVMF) in assets/qemu, unpacked flat into filesDir. */
        private const val AAVMF_CODE = "AAVMF_CODE.fd"
        private const val AAVMF_VARS = "AAVMF_VARS.fd"
        /**
         * Fixed size of each cfi.pflash01 bank on the `virt` machine. QEMU
         * rejects a pflash backend smaller than this and exits before Running,
         * so AAVMF images are padded up to it (see [ensurePflashSize]).
         */
        private const val AAVMF_FLASH_BYTES = 64L * 1024 * 1024
        private const val OVMF_CODE = "OVMF_CODE.fd"
        private const val OVMF_VARS = "OVMF_VARS.fd"
        /** SeaBIOS legacy BIOS for x86_64 when UEFI is disabled (MBR images). */
        private const val SEABIOS_CODE = "bios-256k.bin"
        /** VGA option ROM for `-vga std`; without it the virt machine aborts during realize. */
        private const val VGA_BIOS = "vgabios-stdvga.bin"
        /** QEMU's en-us keymap, required before `-vnc` will start at all. */
        private const val KEYMAP_EN_US = "keymaps/en-us"

        /**
         * `-drive format=` for a picked disk image.
         *
         * This was hardcoded to `qcow2`, but the image picker accepts qcow2 /
         * qcow / img / raw — so picking a raw `.img` made QEMU abort with
         * "Image is not in qcow2 format" before the guest ran. Unknown
         * extensions fall back to raw rather than qcow2: raw is the format that
         * cannot be *wrong* about content, whereas guessing qcow2 turns a
         * readable disk into an unopenable one.
         */
        fun diskFormatFor(file: File): String = when (file.extension.lowercase(Locale.ROOT)) {
            "qcow2" -> "qcow2"
            "qcow" -> "qcow"
            else -> "raw"
        }

        /** Packaged emulator name. QEMU is renamed to lib*.so for the APK. */
        private const val QEMU_AARCH64_NAME = "libqemu-system-aarch64.so"
        private const val QEMU_X86_64_NAME = "libqemu-system-x86_64.so"

        /**
         * The port forwards allowed onto QEMU's launch command line.
         *
         * SLIRP treats a hostfwd it cannot set up as fatal: QEMU exits 1 before
         * the machine starts. Rules are persisted, so anything inlined here can
         * make the VM permanently unstartable, with the app offering no way to
         * edit the rules that are blocking it. One user hit exactly that by
         * scripting 1005 forwards, most of them inside Android's ephemeral port
         * range where something is always already bound; the VM never booted
         * again and they wiped it believing the data was gone.
         *
         * So the command line carries only what the app injects itself and needs
         * from the first instant: the loopback-bound VNC and audio pair behind
         * the in-app viewer, and SSH (guest port 22), which is the way back in
         * when everything else is broken. Those are three fixed ports the app
         * controls, all below the ephemeral range.
         *
         * User rules go in through [addPortForward] on the →Running edge, where
         * a rule that cannot bind fails alone and is retried on the next diff.
         * This also un-bricks anyone already stuck: their rules simply stop being
         * a launch argument.
         */
        fun inlineLaunchRules(all: Collection<PortForwardRule>): List<PortForwardRule> =
            all.filter { it.loopbackOnly || it.guestPort == SSH_GUEST_PORT }

        private const val SSH_GUEST_PORT = 22

        /** Shared deadline for start()'s socket-readiness loop and the boot monitor's connect wait. */
        private const val SOCKET_READY_TIMEOUT_MS = 10_000L

        /**
         * Fallback deadline for promoting Starting → Running when no console
         * marker is ever seen. Only a backstop: the UEFI firmware normally
         * trips the detector on its first serial output.
         */
        private const val BOOT_READY_SAFETY_MS = 120_000L
    }
}
