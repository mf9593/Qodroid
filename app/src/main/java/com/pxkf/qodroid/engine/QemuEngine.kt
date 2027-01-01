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
import com.pxkf.qodroid.BuildConfig
import com.pxkf.qodroid.R
import com.pxkf.qodroid.data.repository.PortForwardRule
import com.pxkf.qodroid.data.repository.SettingsRepository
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
import java.util.concurrent.atomic.AtomicLong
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
     * The guest looks hung: exactly one vCPU host thread spinning at ~100%
     * while every other vCPU thread is parked, held for a minute.
     *
     * That is the signature of a Windows guest stuck on its way out. The guest
     * turns its display off (black framebuffer), never reaches ACPI S5, so
     * QEMU keeps reporting `running`, sends no SHUTDOWN event and the process
     * never exits — the UI strands on the last frame with nothing to react to.
     * Measured on device 2026-12-02: vCPU 0 burnt 5s of CPU per 5s of wall
     * clock for minutes while vCPU 1-3 did not advance a single tick.
     *
     * UI hint only: the engine never acts on it, because a false positive
     * (a single-threaded guest workload) must not be able to kill a VM.
     */
    private val _guestHungSuspected = MutableStateFlow(false)
    val guestHungSuspected: StateFlow<Boolean> = _guestHungSuspected.asStateFlow()

    @Volatile private var guestHungDismissed = false

    /** User chose "keep waiting": stop re-raising the hint for this boot. */
    fun dismissGuestHungNotice() {
        guestHungDismissed = true
        _guestHungSuspected.value = false
    }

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
        if (proc != null) {
            // Primary: reflect Process.pid(). On some Android releases this method
            // is not reachable, and processPid returns null — fall through to the
            // pid file rather than giving up (a null here made emulatorPid() null,
            // which the Status page misreads as "AVF-only" and hides the CPU-load
            // graph even though the QEMU process is alive and busy).
            HostMetrics.processPid(proc)?.let { return it }
        }
        // Fallback: the launcher-recorded pid file, valid for both a freshly
        // forked QEMU and an adopted surviving one. Liveness-checked so a stale
        // file (QEMU exited) doesn't report a dead pid.
        readPidFile()?.takeIf { isProcessAlive(it) }?.let { return it }
        return adoptedPid?.takeIf { isProcessAlive(it) }
    }

    @Volatile
    var process: Process? = null
        private set

    /** The virtiofsd backend process for vhost-user-fs sharing (null when off). */
    private var virtioFsdProcess: Process? = null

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
    /** Boot duration scope for [config]: only Alpine reaches a guest "Ready!"
     *  marker; Windows / UEFI disk boots stop at a firmware banner (or the
     *  safety timeout), so their duration is firmware-ready only. */
    private fun bootDurationScopeFor(config: VmConfig): String =
        if (config.vmMode == VmMode.LINUX && config.linuxBootMode == LinuxBootMode.ALPINE) {
            SettingsRepository.BOOT_DURATION_SCOPE_GUEST
        } else {
            SettingsRepository.BOOT_DURATION_SCOPE_FIRMWARE
        }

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
                persistBootDuration(bootDurationScopeFor(config))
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
     * Monotonic id of the current VM run. A start() coroutine from an older
     * run may still be unwinding after stop() already moved the state to a
     * terminal value and a newer start() began; it must never clean up or
     * overwrite the newer run's fields/state.
     */
    private val runSequence = AtomicLong(0)
    @Volatile private var currentRunId = 0L
    // Sticky for the lifetime of a run: once stop()/forceStop() is requested,
    // a later watchdog teardown clearing _stopping must not turn the same
    // run's exit into an abnormal crash in the start()/adopt exit handlers.
    @Volatile private var currentRunDeliberateStop = false
    private fun isCurrentRun(runId: Long): Boolean = runId == currentRunId
    private fun isRunAborted(runId: Long): Boolean = runId != currentRunId || cleanedUp.get()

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

    private fun persistBootDuration(scope: String) {
        if (bootStartTime == 0L) return
        val duration = System.currentTimeMillis() - bootStartTime
        bootStartTime = 0L
        // ioScope is the same scope launched in start(); always non-null here
        // because we're called from inside it.
        ioScope?.launch { settingsRepository.setLastBootDurationMs(duration, scope) }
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
    private fun failEarlyStart(runId: Long, message: String) {
        if (!isCurrentRun(runId)) return
        cleanedUp.set(true)
        bootStartTime = 0L
        _stopping.value = false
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
    private suspend fun tryAdoptExistingQemu(runId: Long): Boolean {
        val pid = readAdoptablePid() ?: return false
        Log.i(TAG, "Adopting surviving QEMU pid=$pid (app restarted; VM kept running)")
        val config = currentConfigForAdopt()

        // The guest is already past the point a fresh start() would need the
        // boot monitor's ready markers (it booted under the previous app life).
        // Mark Running directly — the serial socket still exists (QEMU holds
        // it), so the boot monitor can resume streaming console.log, and the
        // terminal bridge can take over the serial port as it does post-ready.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        synchronized(this) {
            if (isRunAborted(runId)) return false
            adoptedPid = pid
            _state.value = VmState.Running
            _bootStage.value = "Ready"
            _runningSinceMs = System.currentTimeMillis()
            ioScope = scope
        }

        // Resume console capture. QemuBootMonitor deletes+recreates console.log;
        // that's fine here — the previous lifetime's in-memory log is gone with
        // the app, and the guest's boot output is historical anyway.
        val clearLog = settingsRepository.getClearQemuLogOnBootSnapshot()
        if (clearLog) VmCrashLog.clear(context.filesDir)
        // Do NOT connect the boot monitor on the adopt path. serial.sock is a
        // SINGLE-client unix socket, and an adopted guest has already finished
        // booting — it emits no new bytes, so the monitor's ready-marker scan can
        // never complete and its onReady (which is what releases the port back for
        // the terminal bridge on a cold start) never fires. Connecting here would
        // let the monitor grab serial.sock and hold it forever, starving the bridge
        // and leaving the adopted VM's terminal intermittently dead. The bridge owns
        // the serial port exclusively instead; console.log just isn't re-captured on
        // an adopted run (there's no new boot output to capture).
        bootMonitor = null
        scope.watchForGuestHang()
        autoStartBridge()

        // Watch the adopted pid: when it exits (natural stop or a kill), drive
        // the same teardown a normal proc.waitFor() would.
        scope.launch {
            while (isActive && isProcessAlive(pid)) {
                delay(2000)
            }
            if (!isActive || !isCurrentRun(runId)) return@launch
            Log.d(TAG, "Adopted QEMU pid=$pid exited")
            val deliberate = currentRunDeliberateStop || _stopping.value
            val exitCode = tryReadExitCode(pid)
            lastExitCode = exitCode
            val reason = if (exitCode == null) {
                context.getString(R.string.qemu_error_exit_unknown)
            } else {
                formatExitError(exitCode, config.storageAccessEnabled, deliberate)
            }
            VmCrashLog.append(
                filesDir = context.filesDir,
                deliberate = deliberate,
                exitCode = exitCode ?: -1,
                reason = reason,
                detail = buildString {
                    appendLine("mode:     ${config.vmMode}")
                    appendLine("note:     adopted QEMU (survived a previous app lifetime)")
                },
            )
            cleanup(runId)
            if (!isCurrentRun(runId)) return@launch
            _stopping.value = false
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
        if (!isOurQemuPid(raw)) {
            Log.w(TAG, "qemu.pid=$raw is alive but not our QEMU, ignoring")
            return null
        }
        return raw
    }

    /**
     * True when [pid] is a live QEMU of ours, judged by its cmdline.
     *
     * The surviving QEMU could be either the aarch64 or the x86_64 binary.
     * Match the pid's cmdline against EACH candidate rather than picking the
     * first existing .so (both normally exist, so that always chose aarch64 and
     * a live x86_64 VM then failed the check -> was never adopted -> start()
     * forked a second QEMU over it, conflicting on host ports and sockets).
     *
     * Every caller that is about to SIGKILL a pid taken from the pid file must
     * go through this: `isProcessAlive` alone also says "yes" for a pid the
     * kernel has recycled to an unrelated app, which is how a teardown path can
     * kill somebody else's process.
     */
    private fun isOurQemuPid(pid: Int): Boolean =
        isProcessAlive(pid) && listOf(QEMU_AARCH64_NAME, QEMU_X86_64_NAME, NeptuneGpuLab.QEMU)
            .any { name -> qemuExecutable(name)?.exists() == true && processCmdlineMatches(pid, name) }

    private fun isProcessAlive(pid: Int): Boolean =
        File("/proc/$pid").exists()

    /**
     * PID of the QEMU we own, read from the pid file the launcher writes at
     * startup ([PODROID_PIDFILE]). Authoritative for a live emulator this app
     * forked OR adopted, and independent of [Process.pid()] reflection — which
     * is not reachable on every Android release (the fork path's primary source).
     */
    private fun readPidFile(): Int? = runCatching {
        qemuPidFile.takeIf { it.exists() }?.readText()?.trim()?.toIntOrNull()
    }.getOrNull()?.takeIf { it > 0 }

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
    /**
     * Best-effort read of an already-dead process's wait status from
     * `/proc/<pid>/stat` field 52 (exit_code). Valid only while the dead task is
     * still a zombie — once its parent reaps it the entry vanishes and there is
     * nothing to read.
     *
     * The old stub returned a fabricated `1`, which [formatExitError] reported as
     * "exit code 1" and permanently masked the real cause of death for an adopted
     * QEMU. Now we decode the real status when readable.
     *
     * `/proc/<pid>/stat` field 52 is the raw kernel `exit_code`, which is NOT a
     * plain exit code nor `128+signal`:
     *   - normal exit(N) → (N & 0xff) << 8   (e.g. exit(7) → 1792)
     *   - killed by signal S → S             (e.g. SIGKILL → 9)
     * We decode it into the 0..127 (exit code) / 128+sig (signal) shape that
     * [formatExitError] expects: if the low 7 bits (WTERMSIG) are non-zero it was
     * signal-killed → 128 + that; otherwise the exit code is (status >> 8) & 0xff.
     * Parsing skips past the parenthesised `comm` field, which may itself contain
     * spaces/parens, then counts fields from `state`.
     */
    private fun tryReadExitCode(pid: Int): Int? {
        return try {
            val stat = File("/proc/$pid/stat").readText()
            val closeParen = stat.lastIndexOf(')')
            if (closeParen < 0) return null
            val fields = stat.substring(closeParen + 2).split(' ')
            // fields[0] is `state` (field 3); exit_code is field 52 => index 52-3 = 49.
            val raw = fields.getOrNull(49)?.trim()?.toIntOrNull() ?: return null
            val wtermsig = raw and 0x7f
            if (wtermsig != 0) {
                // Killed by a signal: report as 128 + signal (SIGKILL=9 → 137).
                128 + wtermsig
            } else {
                (raw shr 8) and 0xff
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Conservative BOOT-phase stall watchdog (the SVE-model case).
     *
     * The Running-phase [watchForGuestHang] cannot help a guest that never
     * reaches Ready: models with SVE (a710/a64fx/neoverse-v1/v2) trap on the
     * first SVE instruction this henge build's translator doesn't implement, so
     * every vCPU spins at 100% while the serial console stays at 0 bytes — the
     * guest burns battery and heats the phone forever without booting. Detects
     * exactly that shape and force-stops with an explanation.
     *
     * Narrow on purpose so a slow boot is never killed: only while Starting, only
     * after [BOOT_STALL_MIN_MS], requires ALL vCPUs near-100% for several samples
     * AND console.log still 0 bytes (any real boot prints kernel lines early).
     * Windows is excluded (VNC display, no PL011 console to judge silence by).
     */
    private fun CoroutineScope.watchForBootStall(config: VmConfig) {
        if (!(config.vmMode == VmMode.LINUX && config.linuxBootMode == LinuxBootMode.ALPINE)) return
        launch {
            var strikes = 0
            var prev: Map<String, Long> = emptyMap()
            while (isActive && !cleanedUp.get()) {
                delay(BOOT_STALL_SAMPLE_MS)
                if (_state.value !is VmState.Starting) { strikes = 0; prev = emptyMap(); continue }
                val startedMs = bootStartTime
                if (startedMs <= 0L || System.currentTimeMillis() - startedMs < BOOT_STALL_MIN_MS) continue
                val pid = livePid() ?: continue
                val consoleLen = runCatching { File(context.filesDir, "console.log").length() }.getOrDefault(0L)
                if (consoleLen > 0L) { strikes = 0; continue }
                val ticks = readVcpuThreadTicks(pid)
                if (ticks.isEmpty()) continue
                val before = prev
                prev = ticks.toMap()
                if (before.isEmpty() || before.size != ticks.size) continue
                val perSample = BOOT_STALL_SAMPLE_MS / (1000 / CLK_TCK)
                val allBusy = ticks.all { (name, now) ->
                    val was = before[name] ?: return@all false
                    (now - was) >= perSample * BOOT_STALL_BUSY_PCT
                }
                strikes = if (allBusy) strikes + 1 else 0
                if (strikes >= BOOT_STALL_STRIKES && !cleanedUp.get()) {
                    Log.w(
                        TAG,
                        "Boot stalled: all ${ticks.size} vCPUs pinned, console.log still 0 bytes " +
                            "after ${BOOT_STALL_MIN_MS / 1000}s — likely an SVE CPU model this henge " +
                            "build cannot translate. Force-stopping.",
                    )
                    _state.value = VmState.Error(
                        context.getString(R.string.boot_stall_error, BOOT_STALL_MIN_MS / 1000),
                    )
                    stop()
                    return@launch
                }
            }
        }
    }

    /**
     * Feeds [guestHungSuspected] from /proc. One readdir plus one small read
     * per vCPU thread every [GUEST_HANG_SAMPLE_MS] — cheap enough to run for
     * the whole VM lifetime. Samples are skipped unless the VM is Running, so
     * booting (vCPUs busy unevenly) and paused states never look like a hang.
     *
     * Also works for TCG: QEMU names vCPU threads "CPU <n>/<Accel>" either way.
     */
    private fun CoroutineScope.watchForGuestHang() {
        launch {
            var prev: Map<String, Long> = emptyMap()
            var prevIo = -1L
            var strikes = 0
            var wedgedStrikes = 0
            var lastFrame: String? = null
            var frameStill = 0
            while (isActive && !cleanedUp.get() && !guestHungDismissed) {
                delay(GUEST_HANG_SAMPLE_MS)
                if (_state.value !is VmState.Running) {
                    strikes = 0
                    wedgedStrikes = 0
                    prev = emptyMap()
                    prevIo = -1L
                    lastFrame = null
                    frameStill = 0
                    continue
                }
                // A Windows boot spends long stretches CPU-bound with no I/O,
                // and reaches Running via the boot-ready safety timeout, so the
                // spin signature alone fires on a merely slow boot. Only start
                // suspecting a hang well after boot would have finished.
                val upMs = _runningSinceMs?.let { System.currentTimeMillis() - it }
                if (upMs == null || upMs < GUEST_HANG_MIN_UPTIME_MS) {
                    strikes = 0
                    prev = emptyMap()
                    prevIo = -1L
                    continue
                }
                val pid = livePid()
                val sample = if (pid != null) readVcpuThreadTicks(pid) else emptyList()
                // Disk progress across the sample window: a booting/working guest
                // keeps touching its disks, a guest wedged on its way out does
                // not. Cheap: two reads of /proc/<pid>/io.
                val ioNow = if (pid != null) readProcessIoBytes(pid) else -1L
                val ioProgress = prevIo >= 0 && ioNow > prevIo
                prevIo = ioNow
                val before = prev
                prev = sample.toMap()
                // Ticks are CLK_TCK (100Hz on every Android arm64 kernel), so a
                // thread using a whole core for the interval burns ~interval/10.
                val ticksPerSample = GUEST_HANG_SAMPLE_MS / (1000 / CLK_TCK)
                if (sample.size < 2 || before.size != sample.size) continue
                val spinning = sample.count { (name, now) ->
                    val old = before[name] ?: return@count false
                    (now - old) >= ticksPerSample * GUEST_HANG_BUSY_PCT
                }
                val parked = sample.count { (name, now) ->
                    val old = before[name] ?: return@count false
                    (now - old) <= ticksPerSample * GUEST_HANG_IDLE_PCT
                }
                val hung = spinning == 1 && parked == sample.size - 1 && !ioProgress
                strikes = if (hung) strikes + 1 else 0

                // Second shape (see GUEST_WEDGED_BUSY_PCT): nothing parked, but
                // the guest stopped repainting. Confirmed by hashing two QMP
                // screendumps — the only signal that distinguishes "busy" from
                // "wedged" when every core is pinned and no I/O is moving.
                val allBusy = sample.count { (name, now) ->
                    val old = before[name] ?: return@count false
                    (now - old) >= ticksPerSample * GUEST_WEDGED_BUSY_PCT
                } == sample.size
                wedgedStrikes = if (allBusy && !ioProgress) wedgedStrikes + 1 else 0
                if (wedgedStrikes >= GUEST_WEDGED_STRIKES && !_guestHungSuspected.value) {
                    val frame = captureFrameHash()
                    if (frame != null) {
                        if (frame == lastFrame) frameStill++ else { frameStill = 0; lastFrame = frame }
                        if (frameStill >= GUEST_WEDGED_FRAME_STILL) {
                            Log.w(
                                TAG,
                                "Guest looks wedged: all ${sample.size} vCPU threads pinned for " +
                                    "${wedgedStrikes * GUEST_HANG_SAMPLE_MS / 1000}s with no disk I/O " +
                                    "and an unchanged framebuffer (guest ran an x86 binary?)",
                            )
                            _guestHungSuspected.value = true
                        }
                    }
                } else if (!allBusy) {
                    frameStill = 0
                    lastFrame = null
                }
                if (strikes >= GUEST_HANG_STRIKES && !_guestHungSuspected.value) {
                    Log.w(
                        TAG,
                        "Guest looks hung: 1 of ${sample.size} vCPU threads at ~100% for " +
                            "${GUEST_HANG_STRIKES * GUEST_HANG_SAMPLE_MS / 1000}s while the " +
                            "rest are parked (shutdown/hibernate stuck?)",
                    )
                    _guestHungSuspected.value = true
                } else if (!hung && _guestHungSuspected.value) {
                    // Recovered on its own — take the hint back.
                    _guestHungSuspected.value = false
                }
            }
        }
    }

    /** read_bytes + write_bytes of [pid] — the guest's disk progress signal. */
    private fun readProcessIoBytes(pid: Int): Long = try {
        File("/proc/$pid/io").readLines().sumOf { line ->
            if (line.startsWith("read_bytes:") || line.startsWith("write_bytes:")) {
                line.substringAfter(':').trim().toLongOrNull() ?: 0L
            } else {
                0L
            }
        }
    } catch (_: Exception) {
        -1L
    }

    /**
     * MD5 of the current guest framebuffer, or null if the dump failed.
     * Goes through cacheDir, which QEMU (same uid) can write and we can read;
     * ~2.6 MB for 1280x720, deleted as soon as it is hashed.
     */
    private suspend fun captureFrameHash(): String? = runCatching {
        val probe = File(context.cacheDir, "hangprobe.ppm")
        val client = qmpClient ?: return null
        client.screendump(probe.absolutePath).getOrThrow()
        if (!probe.exists()) return null
        val md = java.security.MessageDigest.getInstance("MD5")
        probe.inputStream().use { ins ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = ins.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        probe.delete()
        md.digest().joinToString("") { "%02x".format(it) }
    }.getOrNull()

    /**
     * (thread name, utime+stime) for every vCPU host thread of [pid].
     *
     * The thread name holds a space and a slash ("CPU 0/Henge"), which breaks
     * naive whitespace field counting, so fields are counted from the *last*
     * ')' — utime/stime are fields 14/15, i.e. tokens 11/12 after it.
     */
    private fun readVcpuThreadTicks(pid: Int): List<Pair<String, Long>> = try {
        File("/proc/$pid/task").list()?.mapNotNull { tid ->
            val line = runCatching { File("/proc/$pid/task/$tid/stat").readText() }.getOrNull()
                ?: return@mapNotNull null
            val close = line.lastIndexOf(')')
            if (close <= 0) return@mapNotNull null
            val name = line.substring(line.indexOf('(') + 1, close)
            if (!name.startsWith("CPU ")) return@mapNotNull null
            val fields = line.substring(close + 1).trim().split(' ')
            if (fields.size < 13) return@mapNotNull null
            name to ((fields[11].toLongOrNull() ?: 0L) + (fields[12].toLongOrNull() ?: 0L))
        }?.sortedBy { it.first } ?: emptyList()
    } catch (_: Exception) {
        emptyList()
    }

    /** Config snapshot for the adopt path's detector/bridge; mirrors [start]'s reads. */
    private suspend fun currentConfigForAdopt(): VmConfig =
        VmConfig(
            vmMode = settingsRepository.getVmModeSnapshot(),
            ramMb = settingsRepository.getVmRamMbSnapshot(),
            cpus = settingsRepository.getVmCpusSnapshot(),
            lowPowerMode = settingsRepository.getLowPowerModeSnapshot(),
            vncEnabled = settingsRepository.getVncEnabledSnapshot(),
            vncExpose = settingsRepository.getVncExposeSnapshot(),
            uefiEnabled = settingsRepository.getUefiEnabledSnapshot(),
            arch = settingsRepository.getVmArchSnapshot(),
            customImagePath = settingsRepository.getCustomImagePathSnapshot(),
            linuxBootMode = settingsRepository.getLinuxBootModeSnapshot(),
            linuxDiskPath = settingsRepository.getLinuxDiskPathSnapshot(),
            linuxIsoPath = settingsRepository.getLinuxIsoPathSnapshot(),
            windowsIsoPath = settingsRepository.getWindowsIsoPathSnapshot(),
            windowsDriverIsoPath = settingsRepository.getWindowsDriverIsoPathSnapshot(),
            bootFromIso = settingsRepository.getBootFromIsoSnapshot(),
            storageAccessEnabled = settingsRepository.getStorageAccessEnabledSnapshot(),
            ftpShareEnabled = settingsRepository.getFtpShareEnabledSnapshot(),
            qemuExtraArgs = settingsRepository.getQemuExtraArgsSnapshot(),
            cpuModel = settingsRepository.getQemuCpuModelSnapshot(),
            machineType = settingsRepository.getQemuMachineTypeSnapshot(),
            diskInterface = settingsRepository.getQemuDiskInterfaceSnapshot(),
            isoInterface = settingsRepository.getQemuIsoInterfaceSnapshot(),
            diskCache = settingsRepository.getQemuDiskCacheSnapshot(),
            diskAio = settingsRepository.getQemuDiskAioSnapshot(),
            diskDiscard = settingsRepository.getQemuDiskDiscardSnapshot(),
            diskDetectZeroes = settingsRepository.getQemuDiskDetectZeroesSnapshot(),
            ioPollEnabled = settingsRepository.getQemuIoPollSnapshot(),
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
            virtioFsEnabled = settingsRepository.getQemuVirtioFsSnapshot(),
            soundCard = settingsRepository.getQemuSoundCardSnapshot(),
        )

    override suspend fun start(portForwards: List<PortForwardRule>, config: VmConfig) {
        // Atomically check the re-entrancy guard AND claim Starting before any
        // I/O, so two concurrent ACTION_STARTs can't both pass the guard and
        // launch a second QEMU. Held only across the guard + state flip.
        val runId: Long
        startMutex.withLock {
            if (_state.value is VmState.Starting || _state.value is VmState.Running) {
                Log.w(TAG, "start() called while VM is ${_state.value}, ignoring")
                return
            }
            // A previous run may have entered a terminal state while its start
            // coroutine is still parked in waitFor(). Reap its resources now so
            // this new run starts from clean fields; the old coroutine's cleanup
            // is rejected by the run-id guard below.
            cleanup()
            runId = runSequence.incrementAndGet()
            currentRunId = runId
            currentRunDeliberateStop = false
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
        if (isRunAborted(runId)) return
        if (tryAdoptExistingQemu(runId)) return
        if (isRunAborted(runId)) return

        val isX86 = config.arch == VmArch.X86_64
        val neptune = NeptuneGpuLab.enabled(config.arch, config.vmMode, config.gpuMode, config.neptuneLabEnabled)
        val qemuName = when {
            neptune -> NeptuneGpuLab.QEMU
            isX86 -> QEMU_X86_64_NAME
            else -> QEMU_AARCH64_NAME
        }
        val qemuExe = qemuExecutable(qemuName) ?: run {
            failEarlyStart(runId, context.getString(R.string.qemu_error_binary_not_found, qemuName))
            return
        }

        // Payload preflight. LINUX+ALPINE needs kernel/initrd/squashfs; LINUX+UEFI_DISK
        // and WINDOWS need UEFI firmware (OVMF for x86_64, AAVMF for arm64) + a disk image.
        if (config.vmMode == VmMode.LINUX && config.linuxBootMode == LinuxBootMode.ALPINE) {
            if (config.arch == VmArch.X86_64) {
                // The bundled payload (vmlinuz-virt + initrd + squashfs) is
                // aarch64-only; an x86_64 QEMU cannot execute it. Fail with a
                // clear message instead of handing it to the wrong emulator.
                failEarlyStart(runId, context.getString(R.string.qemu_error_alpine_needs_arm64))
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
                failEarlyStart(runId,
                    context.getString(R.string.qemu_error_linux_assets_missing, missing.joinToString(", "))
                )
                return
            }
        } else if (config.vmMode == VmMode.LINUX) {
            // LINUX+UEFI_DISK: UEFI firmware (by arch) + a user disk image.
            val firmware = if (isX86) File(context.filesDir, OVMF_CODE) else File(context.filesDir, AAVMF_CODE)
            if (!firmware.exists()) {
                failEarlyStart(runId,
                    if (isX86) context.getString(R.string.qemu_error_ovmf_missing, OVMF_CODE)
                    else context.getString(R.string.qemu_error_aavmf_missing, AAVMF_CODE)
                )
                return
            }
            // No user disk is allowed: with an empty linuxDiskPath the engine
            // mounts only the firmware, so the guest drops to the UEFI firmware
            // interface (boot manager / UEFI Shell). That is a valid, watchable
            // state — the firmware still writes BdsDxe / UEFI Shell markers to the
            // serial console, so BootStageDetector flips to Running and the VNC
            // viewer shows the firmware screen. An ISO in the CD-ROM slot still
            // boots first (isoFirst) when a disk is absent, so installing a distro
            // straight from an ISO with no disk pre-selected also works. Only a
            // *missing firmware* is fatal here; a missing disk is not.
            val disk = config.linuxDiskPath.trim()
            if (disk.isNotEmpty() && !File(disk).exists()) {
                failEarlyStart(runId, context.getString(R.string.qemu_error_no_boot_image))
                return
            }
        } else if (isX86) {
            // x86_64 WINDOWS: needs OVMF (UEFI) or SeaBIOS (legacy BIOS, MBR).
            val needFirmware = if (config.uefiEnabled) OVMF_CODE else SEABIOS_CODE
            if (!File(context.filesDir, needFirmware).exists()) {
                failEarlyStart(runId,
                    if (config.uefiEnabled) context.getString(R.string.qemu_error_ovmf_missing, OVMF_CODE)
                    else context.getString(R.string.qemu_error_seabios_missing, SEABIOS_CODE)
                )
                return
            }
            val image = config.customImagePath.trim()
            if (image.isEmpty() || !File(image).exists()) {
                failEarlyStart(runId, context.getString(R.string.qemu_error_no_boot_image))
                return
            }
        } else {
            // arm64 WINDOWS: needs AAVMF firmware
            if (!File(context.filesDir, AAVMF_CODE).exists()) {
                failEarlyStart(runId,
                    context.getString(R.string.qemu_error_aavmf_missing, AAVMF_CODE)
                )
                return
            }
            val image = config.customImagePath.trim()
            if (image.isEmpty() || !File(image).exists()) {
                failEarlyStart(runId, context.getString(R.string.qemu_error_no_boot_image))
                return
            }
        }
        // -vga std needs vgabios-stdvga.bin, which -L resolves out of the
        // unpacked assets dir. Without it q35/virt aborts during realize.
        if (config.vncEnabled && !File(context.filesDir, VGA_BIOS).exists()) {
            failEarlyStart(runId,
                context.getString(R.string.qemu_error_vga_missing, VGA_BIOS)
            )
            return
        }
        // QEMU treats a missing keymap as fatal and refuses to start with
        // -vnc enabled. It is resolved out of filesDir via -L.
        if (config.vncEnabled && !File(context.filesDir, KEYMAP_EN_US).isFile) {
            failEarlyStart(runId,
                context.getString(R.string.qemu_error_vnc_keymap_missing, KEYMAP_EN_US)
            )
            return
        }

        if (isRunAborted(runId)) return
        // Stale arm64 NVRAM boot options from a previous ISO attempt make
        // EDK2 report "Invalid Parameter" / "No bootable option" and hang on
        // its splash. ISO boots are one-shot installer sessions, so start
        // from the pristine varstore every time.
        resetAavmfVarsForIsoBoot(config)
        if (isRunAborted(runId)) return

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
            if (isRunAborted(runId)) return
            val cmd = buildCommand(qemuExe, portForwards, config)
            Log.d(TAG, "Launching QEMU with ${cmd.size} args: $cmd")

            // virtiofsd must be listening before QEMU's vhost-user-fs-pci device
            // realizes and connects to the socket, so start the daemon first and
            // fail fast if it cannot come up. Runs off the Main dispatcher (this
            // start() coroutine is on serviceScope/Main) because it waits up to 8s.
            if (shouldStartVirtioFs(config)) {
                val vfsProc = withContext(Dispatchers.IO) { startVirtioFsDaemon() }
                if (vfsProc == null) {
                    failEarlyStart(runId, context.getString(R.string.virtiofs_start_failed))
                    return
                }
                val accepted = synchronized(this) {
                    if (isRunAborted(runId)) {
                        false
                    } else {
                        virtioFsdProcess = vfsProc
                        true
                    }
                }
                if (!accepted) {
                    runCatching { vfsProc.destroy() }
                    return
                }
            }

            val nativeDir = context.applicationInfo.nativeLibraryDir
            val pb = ProcessBuilder(cmd).directory(context.filesDir)
            pb.environment()["LD_LIBRARY_PATH"] = "$nativeDir:${context.filesDir.absolutePath}"
            if (neptune) pb.environment().putAll(NeptuneGpuLab.env(context))
            // Tell the launcher where to record QEMU's pid so a later app launch
            // can adopt a VM that survived an app-process death.
            qemuPidFile.delete()
            pb.environment()["PODROID_PIDFILE"] = qemuPidFile.absolutePath
            // libslirp's upstream resolver. Its Android build cannot read
            // /etc/resolv.conf (there is none), so the vendored copy takes the
            // resolver from this variable instead. Leave it unset and
            // get_dns_addr() fails, which does not merely break lookups:
            // sotranslate_out4() then treats slirp's virtual nameserver
            // (10.0.2.3) as untranslatable and drops every packet sent to it
            // with EPERM, so a guest that uses the DHCP-supplied resolver has
            // no DNS at all. The Alpine guest dodges this because podroid.dns=
            // on its kernel cmdline points it at a real resolver; Windows has
            // no equivalent, which is why Windows had no working DNS.
            pb.environment()["SLIRP_DNS_SERVER"] = resolvedDns(config)
            // Route-A memfd display backend: when x11-debug.conf selects
            // `display=memfd`, tell QEMU's memfd backend which loopback port the
            // app's viewer is listening on so it streams raw frames there instead
            // of relying on the RFB/ZRLE VNC path. Absent the flag the var stays
            // unset and the backend is fully inert (it early-returns in
            // memfd_display_early_init), so this is zero-risk for normal use.
            if (memfdDisplayEnabled(config)) {
                pb.environment()["QEMU_MEMFD_PORT"] = X11Constants.MEMFD_PORT.toString()
            }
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
            // Henge engine knobs (accel/henge/engine/core/machine.c reads these
            // from the environment at init). HV_SUPERBLOCKS asks the translator
            // to emit superblocks instead of one block per basic block; it is
            // off by default upstream, so this is an A/B experiment.
            // Debug builds also apply files/henge-debug.conf (HV_* knobs and the
            // stats interval); release builds apply hengeEnv only.
            for ((k, v) in hengeEnv) {
                pb.environment()[k] = v
            }
            if (BuildConfig.DEBUG) {
                for ((k, v) in HengeDebugConfig.read(context).env) {                    pb.environment()[k] = v
                }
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
            val launchAllowed = synchronized(this) {
                if (isRunAborted(runId)) {
                    false
                } else {
                    qemuDispatcher = dispatcher
                    true
                }
            }
            if (!launchAllowed) {
                runCatching { dispatcher.close() }
                return
            }

            val proc = withContext(dispatcher) { pb.start() }
            val accepted = synchronized(this) {
                if (isRunAborted(runId)) {
                    false
                } else {
                    process = proc
                    true
                }
            }
            if (!accepted) {
                // stop() raced the fork: never publish this process into the
                // shared fields; make sure it is dead and retire its dispatcher.
                runCatching { proc.destroyForcibly() }
                runCatching { dispatcher.close() }
                return
            }
            // Debug-only stderr mirror: start every boot with a clean file (the
            // drain below appends QEMU's stderr there; logcat is useless here).
            if (BuildConfig.DEBUG) {
                runCatching { File(context.filesDir, HENGE_STDERR_LOG).delete() }
            }
            _bootStage.value = "Booting kernel..."

            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val scopeAccepted = synchronized(this) {
                if (isRunAborted(runId)) {
                    false
                } else {
                    ioScope = scope
                    true
                }
            }
            if (!scopeAccepted) {
                scope.cancel()
                runCatching { proc.destroyForcibly() }
                runCatching { dispatcher.close() }
                return
            }

            // Drain QEMU's own stderr (not serial — just QEMU startup messages)
            scope.launch {
                // Debug builds mirror stderr to one persistent buffered writer:
                // on this device logcat's main buffer keeps almost nothing
                // readable (logcat -g reported ~92 B), so the engine's HV_STATS
                // dump would otherwise be unreachable. Release never writes the
                // file. logcat is throttled to at most once per second in both
                // build types so a chatty QEMU cannot spend boot time logging.
                val debugLog = if (BuildConfig.DEBUG) {
                    runCatching {
                        File(context.filesDir, HENGE_STDERR_LOG)
                            .bufferedWriter(Charsets.UTF_8, 16 * 1024)
                    }.getOrNull()
                } else {
                    null
                }
                try {
                    val buf = ByteArray(4096)
                    var lastLogNs = 0L
                    while (isActive) {
                        val n = proc.errorStream.read(buf)
                        if (n < 0) break
                        val chunk = String(buf, 0, n).trimEnd()
                        if (chunk.isNotEmpty()) {
                            recordStderr(chunk)
                            val now = System.nanoTime()
                            if (now - lastLogNs >= STDERR_LOG_INTERVAL_NS) {
                                lastLogNs = now
                                Log.d("PodroidVM-err", chunk.take(300))
                                if (debugLog != null) debugLog.flush()
                            }
                            if (debugLog != null) {
                                runCatching {
                                    debugLog.write(chunk)
                                    debugLog.write("\n")
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.d(TAG, "Stderr drain ended: ${e.message}")
                } finally {
                    if (debugLog != null) runCatching {
                        debugLog.flush()
                        debugLog.close()
                    }
                }
            }

            // Boot monitor — connects to serial.sock once QEMU creates it and
            // streams the guest console into console.log + the boot-stage detector.
            val clearLog = settingsRepository.getClearQemuLogOnBootSnapshot()
            if (clearLog) VmCrashLog.clear(context.filesDir)
            val monitor = QemuBootMonitor(
                serialSockPath, File(context.filesDir, "console.log"),
                detector, _consoleText, SOCKET_READY_TIMEOUT_MS,
                clearLog = clearLog,
            )
            val monitorAccepted = synchronized(this) {
                if (isRunAborted(runId)) {
                    false
                } else {
                    bootMonitor = monitor
                    true
                }
            }
            if (!monitorAccepted) {
                runCatching { monitor.release() }
                scope.cancel()
                return
            }
            monitor.connectAndRun(scope) { proc.isAlive }
            scope.watchForGuestHang()
            scope.watchForBootStall(config)

            val startMs = System.currentTimeMillis()
            var socketsReady = false
            while (System.currentTimeMillis() - startMs < SOCKET_READY_TIMEOUT_MS) {
                if (isRunAborted(runId)) return
                if (!proc.isAlive) {
                    if (isRunAborted(runId)) return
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
                    if (!isCurrentRun(runId)) return
                    _state.value = VmState.Error(formatExitError(exitCode, config.storageAccessEnabled))
                    cleanup(runId)
                    if (isCurrentRun(runId)) _stopping.value = false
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
            if (isRunAborted(runId)) return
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
                    if (isCurrentRun(runId) && _state.value is VmState.Starting &&
                        process?.isAlive == true && !cleanedUp.get()) {
                        Log.w(TAG, "Boot marker ($markerName) not seen within ${BOOT_READY_SAFETY_MS / 1000}s - " +
                            "promoting to Running (the guest may boot without console output)")
                        _bootStage.value = "Ready"
                        persistBootDuration(bootDurationScopeFor(config))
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
            if (!isCurrentRun(runId)) return
            lastExitCode = exitCode
            // Was this us? The sticky deliberate flag (plus _stopping) is set by
            // stop()/forceStop() before any kill, so it distinguishes "stopped
            // on request" from "died" even if a watchdog already ran cleanup.
            val deliberate = currentRunDeliberateStop || _stopping.value
            val reason = formatExitError(exitCode, config.storageAccessEnabled, deliberate)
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
                    // 137 (system SIGKILL) is spelled out by qemu_error_killed now.
                    if (!deliberate && exitCode == 143) {
                        appendLine("note:     143 = SIGTERM sent from outside this app")
                    }
                },
            )
            val priorError = _state.value as? VmState.Error
            cleanup(runId)
            if (!isCurrentRun(runId)) return
            _stopping.value = false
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
            if (!isCurrentRun(runId)) return
            Log.d(TAG, "start() cancelled — finalizing as Stopped")
            cleanup(runId)
            if (isCurrentRun(runId)) {
                _stopping.value = false
                _state.value = VmState.Stopped
            }
        } catch (e: Exception) {
            if (!isCurrentRun(runId)) return
            Log.e(TAG, "Failed to start QEMU", e)
            _state.value = VmState.Error(e.message ?: "Unknown error")
            cleanup(runId)
            if (isCurrentRun(runId)) _stopping.value = false
        }
    }


    /**
     * Signal the VM to stop. Destroys the QEMU process; the start() coroutine's
     * proc.waitFor() will fall through and run cleanup() + set the final state.
     * Avoids the historical race where stop() and the start() exit-path both
     * called cleanup() concurrently and fought over _state.value.
     */
    override fun stop() {
        currentRunDeliberateStop = true
        val stopRunId = currentRunId
        // Normal path: we forked QEMU, so destroy the Process object.
        val proc = process
        if (proc != null) {
            // Snapshot THIS run's pid now; re-reading qemu.pid after the wait can
            // see a newer run's QEMU (old coroutine vs new start race) and kill it.
            val pidSnapshot = HostMetrics.processPid(proc) ?: readPidFile()?.takeIf { isOurQemuPid(it) }
            _stopping.value = true
            armStopWatchdog(stopRunId)
            proc.destroy()
            Thread({
                try {
                    if (!proc.waitFor(3, TimeUnit.SECONDS)) {
                        proc.destroyForcibly()
                        // destroyForcibly() on the Java Process can be unreliable for
                        // a setsid()-detached QEMU; if it still hasn't reaped, hit the
                        // real PID captured at stop() time with SIGKILL (launcher
                        // execve preserves the PID). This lets a normal stop finish
                        // in seconds instead of waiting out the 10s watchdog.
                        if (!proc.waitFor(2, TimeUnit.SECONDS)) {
                            if (pidSnapshot != null && isOurQemuPid(pidSnapshot)) {
                                Log.w(TAG, "stop: SIGKILL real QEMU pid=$pidSnapshot")
                                runCatching { android.system.Os.kill(pidSnapshot, android.system.OsConstants.SIGKILL) }
                            }
                        }
                    }
                } catch (_: Exception) {
                    proc.destroyForcibly()
                }
            }, "podroid-qemu-stop").apply { isDaemon = true }.start()
            return
        }
        // Adopt/orphan path: no Process object. Prefer the adopted pid, but fall
        // back to the launcher's pid file: after a process death adoption may
        // never have run, and the old `adoptedPid ?: return` made Stop silently
        // do nothing while QEMU kept running (the "force stop does not work"
        // report). The pid file is authoritative for a live emulator this app
        // forked OR adopted (see readPidFile).
        // Validate the adopted pid through the SAME guard readAdoptablePid()
        // applies: after the guest QEMU exits, the kernel can recycle its pid
        // within the ~2s window before the adopt watcher notices, and this path
        // SIGTERM/SIGKILLs `pid` below. cleanup() already validates before
        // killing; without this, stop()/forceStop() were the one kill path that
        // could signal an unrelated process.
        val adopted = adoptedPid?.takeIf { isOurQemuPid(it) }
        // Fall back to the launcher's pid file, but ONLY through the validated
        // lookup: a bare readPidFile() + isProcessAlive() would accept a pid
        // that has since been recycled by an unrelated process, and stop()/
        // forceStop() SIGKILL it. readAdoptablePid() also matches the cmdline
        // against our QEMU binary, which is the guard adoption already uses.
        val pid = adopted ?: readAdoptablePid()
        if (pid == null) {
            // Nothing left to signal: no Process object, no adopted pid and no
            // live QEMU in the pid file. A Running/Starting state here means the
            // emulator is already gone, so finalize instead of leaving the UI
            // stuck on "running" with a dead VM (that was the other half of the
            // "stop does nothing" report).
            finalizeIfGone()
            return
        }
        _stopping.value = true
        armStopWatchdog(stopRunId)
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
                // A pid-file-only orphan has no adopt watcher, so nobody else
                // will finish the teardown: wait for the kill to land and do it.
                if (adopted == null) {
                    val gone = System.currentTimeMillis() + 3000
                    while (System.currentTimeMillis() < gone && isProcessAlive(pid)) {
                        Thread.sleep(100)
                    }
                    if (isCurrentRun(stopRunId) &&
                        (_state.value is VmState.Running || _state.value is VmState.Starting)) {
                        cleanup(stopRunId)
                        if (isCurrentRun(stopRunId)) {
                            _stopping.value = false
                            _state.value = VmState.Stopped
                        }
                    }
                }
            } catch (_: Exception) {
                // pid already gone (natural exit) or kill rejected — the adopt
                // watcher owns the final state either way.
            }
        }, "podroid-qemu-stop-adopted").apply { isDaemon = true }.start()
    }

    /**
     * Hard teardown for the "pull the cord" button: SIGKILL the emulator at
     * once, no SIGTERM grace and no guest flush. Falls back to the same pid
     * sources as [stop] (Process object → adopted pid → launcher pid file), so
     * it also works when adoption never ran.
     */
    override fun forceStop() {
        currentRunDeliberateStop = true
        val forceRunId = currentRunId
        val proc = process
        // Same validation as stop(): the adopted pid must pass isOurQemuPid()
        // before it is signalled — never SIGKILL a pid the kernel recycled to
        // an unrelated process.
        val adopted = adoptedPid?.takeIf { isOurQemuPid(it) }
        // Same validated fallback as stop(): never SIGKILL a recycled pid.
        val pid = adopted ?: readAdoptablePid()
        if (proc == null && pid == null) {
            finalizeIfGone()
            return
        }
        _stopping.value = true
        armStopWatchdog(forceRunId)
        proc?.let { runCatching { it.destroyForcibly() } }
        pid?.let { runCatching { android.system.Os.kill(it, android.system.OsConstants.SIGKILL) } }
        Thread({
            val deadline = System.currentTimeMillis() + 3000
            while (System.currentTimeMillis() < deadline && pid != null && isProcessAlive(pid)) {
                Thread.sleep(100)
            }
            if (isCurrentRun(forceRunId) &&
                (_state.value is VmState.Running || _state.value is VmState.Starting)) {
                cleanup(forceRunId)
                if (isCurrentRun(forceRunId)) {
                    _stopping.value = false
                    _state.value = VmState.Stopped
                }
            }
        }, "podroid-qemu-force-stop").apply { isDaemon = true }.start()
    }

    /**
     * No process handle, no adopted pid, no live QEMU in the pid file: the
     * emulator is already gone, so drop the stale Running/Starting state and
     * tear the rest down. Idempotent ([cleanup] is guarded).
     */
    private fun finalizeIfGone() {
        val st = _state.value
        if (st !is VmState.Running && st !is VmState.Starting) return
        Log.w(TAG, "stop: no live QEMU (no process, no adopted pid, no pid file) — finalizing as Stopped")
        cleanup()
        _stopping.value = false
        _state.value = VmState.Stopped
    }

    /**
     * Arm a bounded watchdog after [stop]. The normal path drives the terminal
     * state via proc.waitFor() → cleanup() → Stopped/Error, and clears
     * [_stopping] there. But if QEMU is wedged in an uninterruptible state (heavy
     * disk I/O during a Windows install is the classic case), SIGTERM/SIGKILL can
     * be pending and waitFor() may never return — so [_stopping] never clears and
     * the UI sits on "shutting down" forever with no recovery. After
     * [STOP_WATCHDOG_MS], if we still haven't torn down, force it (mirrors
     * AvfEngine's stop watchdog). Guarded by cleanedUp so a normal teardown that
     * already ran wins and the watchdog is a no-op. Idempotent via cleanup().
     */
    private fun armStopWatchdog(ownerRunId: Long = currentRunId) {
        Thread({
            try {
                Thread.sleep(STOP_WATCHDOG_MS)
            } catch (_: InterruptedException) {
                return@Thread
            }
            if (!isCurrentRun(ownerRunId) || cleanedUp.get()) return@Thread
            val st = _state.value
            if (st is VmState.Running || st is VmState.Starting) {
                Log.w(
                    TAG,
                    "stop watchdog: QEMU still ${st::class.simpleName} after ${STOP_WATCHDOG_MS}ms " +
                        "— forcing teardown (process likely stuck in uninterruptible I/O)",
                )
                cleanup(ownerRunId)
                if (isCurrentRun(ownerRunId)) {
                    _stopping.value = false
                    _state.value = VmState.Stopped
                }
            }
        }, "podroid-qemu-stop-watchdog").apply { isDaemon = true }.start()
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
    private fun cleanup(ownerRunId: Long? = null) {
        if (ownerRunId != null && ownerRunId != currentRunId) return
        if (cleanedUp.getAndSet(true)) return
        // GUARANTEE the real QEMU is dead before we drop our handle to it. The
        // normal teardown is driven by proc.waitFor() returning (process already
        // gone), but two paths can reach cleanup() with the process STILL ALIVE:
        //   - the stop watchdog firing while QEMU is wedged/slow to die, and
        //   - an abnormal cancel that lands here without the kill thread winning.
        // If we only null `process` (the old behaviour) the QEMU survives as an
        // orphan: state reads Stopped yet the process keeps holding the SLIRP
        // hostfwd ports (4713/5900/9922), so the NEXT start fails with
        // "Could not set up host forwarding rule". Force-kill here so every
        // teardown path truly reaps it. destroyForcibly()/SIGKILL are no-ops when
        // the process is already gone, so this is safe on the normal path too.
        process?.let { p ->
            if (p.isAlive) {
                Log.w(TAG, "cleanup: force-killing still-alive QEMU")
                runCatching { p.destroyForcibly() }
            }
        }
        // Belt-and-suspenders: podroid-launcher execve()s QEMU (PID preserved) and
        // setsid()s it into its own session, which can make the Java Process
        // object's destroyForcibly() unreliable. Kill the real PID recorded in
        // qemu.pid directly (SIGKILL cannot be ignored by an S-state process).
        qemuPidFile.takeIf { it.exists() }?.let { f ->
            val pid = runCatching { f.readText().trim().toInt() }.getOrNull()
            // Validate through isOurQemuPid(), not a bare isProcessAlive(): this
            // runs on every teardown (including the watchdog and the "already
            // gone" path) and a stale pid file whose pid was recycled would
            // otherwise SIGKILL an unrelated process.
            if (pid != null && pid > 0 && isOurQemuPid(pid)) {
                Log.w(TAG, "cleanup: SIGKILL real QEMU pid=$pid from qemu.pid")
                runCatching { android.system.Os.kill(pid, android.system.OsConstants.SIGKILL) }
            }
        }
        adoptedPid?.let { pid ->
            // Same guard as the pid-file kill above: the adopted QEMU may have
            // exited and its pid been recycled before we got here.
            if (isOurQemuPid(pid)) {
                Log.w(TAG, "cleanup: force-killing still-alive adopted QEMU pid=$pid")
                runCatching { android.system.Os.kill(pid, android.system.OsConstants.SIGKILL) }
            }
        }
        // NOTE: _stopping is deliberately left alone here. The start() exit
        // path reads it AFTER cleanup() to tell a requested stop from a crash;
        // clearing it before the SIGKILL lands mislabels watchdog/force-stop
        // teardown as an abnormal exit. start() resets it for the next run.
        _guestHungSuspected.value = false
        guestHungDismissed = false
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
        // QEMU is gone; tear down the virtiofsd backend and its socket.
        virtioFsdProcess?.destroy()
        virtioFsdProcess = null
        File(context.filesDir, "virtiofsd.sock").delete()
    }

    /** Socket path shared by QEMU's vhost-user-fs chardev and the virtiofsd daemon. */
    private fun virtioFsSocketPath(): String =
        File(context.filesDir, "virtiofsd.sock").absolutePath

    /**
     * False: virtiofs is disabled engine-wide. [buildCommand] pins
     * `useVirtioFs = false` (9p is the shipped fallback), so starting the daemon
     * would only spawn a process QEMU never connects to. Keep both gates in sync
     * when virtiofs is re-enabled; the eligibility checks that used to live here
     * (`config.virtioFsEnabled`, storage access granted, Downloads writable)
     * belong back at this point then.
     */
    @Suppress("UNUSED_PARAMETER")
    private fun shouldStartVirtioFs(config: VmConfig): Boolean = false

    /**
     * Start the virtiofsd backend and wait for its vhost-user socket. Returns the
     * process, or null when the binary is missing or the socket never appears.
     * virtiofsd runs as a non-root child: Android app processes have no
     * capabilities, so --sandbox=none is required (chroot needs CAP_SYS_CHROOT)
     * and --seccomp=none is a no-op on Android (no libseccomp).
     */
    private fun startVirtioFsDaemon(): Process? {
        val exe = File(context.applicationInfo.nativeLibraryDir, "libvirtiofsd.so")
        if (!exe.exists()) {
            Log.e(TAG, "virtiofsd: $exe missing")
            return null
        }
        val downloadsDir = android.os.Environment.getExternalStoragePublicDirectory(
            android.os.Environment.DIRECTORY_DOWNLOADS)
        File(context.filesDir, "virtiofsd.sock").delete()
        val cmd = listOf(
            exe.absolutePath,
            "--socket-path=${virtioFsSocketPath()}",
            "--shared-dir=${downloadsDir.absolutePath}",
            "--sandbox=none",
            "--seccomp=none",
            // Android kernels are built without CONFIG_FHANDLE, so the
            // name_to_handle_at() syscall returns ENOSYS and virtiofsd's
            // default --inode-file-handles=prefer aborts at startup. Disable
            // file handles entirely; virtiofsd then uses O_PATH FDs instead.
            "--inode-file-handles=never",
            // SELinux blocks untrusted_app from reading /proc/sys/fs/nr_open,
            // so leave the app's RLIMIT_NOFILE unchanged instead of letting
            // virtiofsd probe the sysctl (patched virtiofsd honors this before
            // reading nr_open).
            "--rlimit-nofile=0",
        )
        val proc = try {
            // Redirect stderr to a file so a startup failure is diagnosable via
            // run-as <pkg> cat files/virtiofsd.log (logcat is shell-restricted).
            val pb = ProcessBuilder(cmd).directory(context.filesDir)
            pb.redirectError(File(context.filesDir, "virtiofsd.log"))
            pb.start()
        } catch (e: Exception) {
            Log.e(TAG, "virtiofsd: failed to start", e)
            return null
        }
        // QEMU's vhost-user-fs-pci connects once the socket file exists.
        val deadline = System.currentTimeMillis() + 8000
        while (System.currentTimeMillis() < deadline) {
            if (!proc.isAlive) {
                Log.e(TAG, "virtiofsd: exited early (${proc.exitValue()})")
                return null
            }
            if (File(context.filesDir, "virtiofsd.sock").exists()) return proc
            Thread.sleep(100)
        }
        Log.e(TAG, "virtiofsd: socket not ready within 8s")
        return null
    }

    /**
     * The resolver slirp should use upstream, and the one handed to the guest.
     * The user's explicit choice wins; "auto" means "follow the host", which is
     * [VmConfig.dnsServers] (the device's own resolvers); a public resolver is
     * the last resort so the guest is never left without one.
     */
    private fun resolvedDns(config: VmConfig): String {
        val configured = config.qemuDns.trim()
        val picked = when {
            configured.isNotEmpty() && configured != "auto" ->
                configured.split(',', ' ', ';').firstOrNull { it.isNotBlank() }?.trim()
            else -> config.dnsServers.firstOrNull()
        }
        return picked?.takeIf { it.isNotEmpty() } ?: "223.5.5.5"
    }

    /**
     * True when the user selected the Route-A memfd display backend in the X11
     * settings. Only meaningful when QEMU owns the display (Windows / UEFI_DISK);
     * for an Alpine guest the engine ignores it, since that desktop is seen
     * through the guest's own Xvnc which the memfd backend never touches.
     */
    private fun memfdDisplayEnabled(config: VmConfig): Boolean =
        config.x11DisplayBackend == com.pxkf.qodroid.x11.DisplayBackend.MEMFD &&
            !NeptuneGpuLab.enabled(config.arch, config.vmMode, config.gpuMode, config.neptuneLabEnabled) &&
            (config.vmMode == VmMode.WINDOWS || config.linuxBootMode == LinuxBootMode.UEFI_DISK)

    private fun buildCommand(
        qemuExe: File,
        portForwards: List<PortForwardRule>,
        config: VmConfig,
    ): List<String> {
        val args = mutableListOf<String>()
        val isLinuxMode = config.vmMode == VmMode.LINUX
        val isX86 = config.arch == VmArch.X86_64
        // Power-saving mode caps the vCPU count: under TCG fewer vCPU threads is
        // markedly less heat. Used for both -smp and the virtio-blk queue count
        // so the two stay consistent.
        // Power-saving mode caps at 4; otherwise the stored count is used for
        // every guest. Windows with 8 was re-tested and is usable; a killed
        // 8-vCPU boot (exit 137) is host memory pressure, not a vCPU limit.
        val effCpus = if (config.lowPowerMode) minOf(config.cpus, LOW_POWER_CPUS) else config.cpus
        // ISO-on-USB boot is emitted at the end, after a XHCI bus exists.
        var isoUsbIndex: Int? = null
        // Henge is an ARM64→ARM64 direct-translation accelerator: it cannot
        // execute an x86_64 guest, so a stored "henge" quietly degrades to
        // TCG when the arch selector is on x86_64.
        val useHenge = config.qemuAccel == "henge" && !isX86
        // AuroraVM engine patches are bundled for arm64. Debug builds may opt in
        // to NVMe IOThreads / CQ inline via files/henge-debug.conf; release
        // builds use the stock main-loop NVMe path (all fields default off).
        val debugEngine = if (BuildConfig.DEBUG) HengeDebugConfig.read(context) else HengeDebugConfig.DEFAULT
        // aio=native needs a QEMU built with libaio (`--enable-linux-aio`), and
        // QEMU treats a missing one as a fatal option error — it exits 1 at
        // option-parse time, before printing anything to the console, so the VM
        // would just never boot. Both bundled builds link libaio statically and
        // honour the option, but the probe stays: it is the only thing standing
        // between a future libaio-less rebuild and a dead Start button.
        val effAio = if (config.diskAio == "native" && !QemuCapabilities.supportsNativeAio(qemuExe)) {
            Log.w(TAG, "native AIO is not compiled into ${qemuExe.name}; using aio=threads")
            "threads"
        } else {
            config.diskAio
        }
        // `-cpu` / `-accel` are engine-owned: they are emitted below, per boot
        // mode. A stored copy (the shipped default carried one until QEMU
        // 11.1.3) would be passed a second time and the CPU property lookup
        // fails — `can't apply global max-arm-cpu.sve=off: Property not found`
        // (qom/object.c:446) — after which QEMU exits 1 and the VM never boots.
        val userQemuExtras = EngineOwnedArgs.drop(config.qemuExtraArgs.trim())
        val customImage = config.customImagePath.trim().let { if (it.isEmpty()) null else File(it) }

        // Machine type: user override (only when it matches the arch) or arch
        // default. A value left over from the other arch (e.g. q35 after
        // switching to ARM) would otherwise make QEMU fail to start.
        //
        // Henge pins its own validated machine string instead: GICv3 is
        // mandatory (GICv2 secondary-CPU handshakes hang), its=off keeps PCI
        // devices on INTx (the engine-validated interrupt path), and
        // virtualization=off because the engine does not model EL2.
        // Downloads sharing state, computed once and shared by the machine
        // string (vhost-user needs memory-backend=mem) and the device section.
        val downloadsDir = android.os.Environment.getExternalStoragePublicDirectory(
            android.os.Environment.DIRECTORY_DOWNLOADS
        )
        val hasStorageAccess = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R)
            android.os.Environment.isExternalStorageManager()
        else
            androidx.core.content.ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        // A Windows guest has no 9p client driver at all, so the share is pure
        // dead weight there: one more unknown device in Device Manager and an
        // fsdev the host sets up for nobody. Only the Alpine guest mounts it
        // (podroid-bootstrap: mount -t 9p -o trans=virtio ... /mnt/downloads).
        //
        // Also skipped when FTP sharing is enabled: both serve the same
        // Downloads folder, and virtio-9p crashes QEMU (SIGILL) on ARMv9.2/PAC
        // devices (Snapdragon 8 Elite, Tensor) while the FTP server is pure
        // app-side and device-free. If FTP is on, 9p is redundant AND a crash
        // risk, so it never gets added.
        val shareDownloads = config.storageAccessEnabled && hasStorageAccess &&
            !config.ftpShareEnabled &&
            downloadsDir.exists() && config.vmMode != VmMode.WINDOWS
        // virtiofs is DISABLED here even if the stored setting says otherwise
        // (the toggle is hidden from the UI as of 2.0.2). Two hard blockers,
        // both verified on device 2026-12-02:
        //  * Windows guest: with WinFsp + the viofs driver installed there is
        //    still no drive letter, and virtiofsd logs zero file operations.
        //  * Alpine guest: podroid_kernel.config has CONFIG_FUSE_FS=y but NO
        //    CONFIG_VIRTIO_FS, so `mount -t virtiofs` cannot work at all; the
        //    only mount script the guest ships is the 9p one
        //    (podroid-bootstrap: mount -t 9p -o trans=virtio ... /mnt/downloads).
        // A virtiofs device with no guest-side mount is worse than useless: it
        // pins the whole VM to a memfd backend and silently loses the share.
        // Kept as a plain literal: flipping it back also needs the guest-side
        // mount, so this is not just an unset flag.
        val useVirtioFs = false

        val machineArg = when {
            useHenge -> "virt,gic-version=3,its=off,virtualization=off"
            config.machineType.isNotBlank() && config.arch.machineMatches(config.machineType) -> config.machineType
            isX86 -> "q35"
            else -> "virt,gic-version=3" + if (config.highmem) "" else ",highmem=off"
        }
        val machineArgFinal = if (useVirtioFs) "$machineArg,memory-backend=mem" else machineArg
        args += "-M"; args += machineArgFinal

        // SMBIOS type 4 is the Processor Information table. On arm64 Windows
        // there is no CPUID brand string: it fills ProcessorNameString from
        // this table's "Processor Version", and QEMU's default is the machine
        // type -- CPU-Z showed "virt-11.1". The MIDR already says Qualcomm
        // 0x51/0x002, so name the same part here (no comma: -smbios splits on
        // them). Remove this and the name reverts to the machine type.
        args += "-smbios"
        args += "type=4,manufacturer=Qualcomm,version=Snapdragon 8 Elite (Oryon)"

        // CPU model: user override (only when it matches the arch) or arch
        // default. A cross-arch leftover CPU (e.g. cortex-a76 after switching
        // to x86) would otherwise be passed straight to QEMU and fail. The x86
        // default is qemu64, not max: `max` advertises feature flags that a
        // stock Windows guest can mishandle (boot hangs/BSOD), and qemu64 is
        // the conservative baseline the QEMU docs recommend for guest OSes.
        //
        // Henge executes guest code 1:1 on the host core, so the model is a
        // promise about which instructions the guest may emit. a53/a57 are the
        // ARMv8.0 baseline; a76 adds ARMv8.2 (LSE atomics, which the translator
        // does implement) and is the fastest of the three — measured 2026-12-03
        // with sysbench cpu, 4 vCPU: a76 = 2073 single / 7859 four-thread,
        // a53 = 2060 / 7301, a57 = 1317 / 4404.
        //
        // Earlier notes claimed a76 "deadlocked UEFI-booted guests". That was a
        // misdiagnosis: the 720p custom AAVMF firmware of 2026-12-02 was missing
        // its virtio-blk driver, so no firmware could see the Windows disk —
        // a53 hung exactly the same way. With the stock firmware, a76 boots
        // Windows to the OOBE screen (verified). So a76 is allowed on every
        // henge boot path and is the default.
        val hengeCpuPool = ARM64_ALPINE_HENGE_CPUS
        val hengeDefaultCpu = "cortex-a53"
        // "auto" (and the legacy "max"/empty default) resolves to a53 for EVERY
        // boot mode. Measured 2026-12-04 on GXDE with henge, 4 vCPU, 7-Zip Tot:
        //   a53 3675 > a72 3022 > a57 2802, while a55/a76/neoverse-n1 all die
        //   with Xorg SIGILL. The divider is the architecture level: every
        //   ARMv8.2+ model crashes on a desktop guest, every ARMv8.0 model runs.
        // Re-measured 2026-12-11: the ARMv8.2+ models ALSO hang a Windows arm64
        // guest (bootmgfw.efi loads, then bootmgr stalls with disk I/O at zero),
        // and they are NOT faster than a53 even on headless Alpine — sysbench
        // cpu 20000, 4 vCPU: a53 1510 single / 5382 4-core vs a76 1526 / 5440,
        // a ~1% noise gap with a76 running ~13 C hotter. With no boot path where
        // they boot AND win, a55/a76/neoverse-n1 are filtered out of the picker
        // entirely (see ARM64_ARMV82_HENGE_CPUS), and a53 — fastest of the
        // surviving ARMv8.0 set — is the default everywhere. The old note here
        // ("a76 = 7758, 2.1x a53 on Alpine") compared a76's Alpine sysbench
        // against a53's DESKTOP 7-Zip and was wrong.
        // Explicit user choices are honoured verbatim; a saved config naming a
        // filtered-out model falls back to a53 via hengeCpuPool below.
        val cpuArg = when {
            useHenge -> {
                val requested = config.cpuModel
                val resolved = if (requested.isBlank() || requested == "auto" || requested == "max") {
                    hengeDefaultCpu
                } else {
                    requested
                }
                resolved.takeIf { it in hengeCpuPool } ?: hengeDefaultCpu
            }
            // TCG shares the SAME qemu binary as henge, which compiles in the
            // full ARM64_VIRT_CPUS set. Validating by VmArch.cpuMatches alone
            // would let any model through, so this check is defence in depth: it
            // keeps passing every model the binary actually has today, and if the
            // whitelist ever shrinks again it falls through to the generic max
            // model instead of letting QEMU abort with "Invalid CPU model".
            config.cpuModel != "max" &&
                config.arch == VmArch.ARM64 &&
                config.cpuModel in ARM64_QEMU_COMPILED_CPUS -> config.cpuModel
            isX86 -> "qemu64"
            else -> "max,pauth-impdef=on"
        }
        args += "-cpu"; args += cpuArg
        // QEMU needs its pc-bios blobs (VGA BIOS, network ROM, etc.) resolved
        // out of the unpacked assets dir via -L, same as the UEFI firmware.
        args += "-L"; args += context.filesDir.absolutePath

        val tbSizeMb = if (config.tbSizeMb > 0) config.tbSizeMb
                       else if (config.ramMb >= 2048) 512 else 256
        // Henge runs its own JIT (jit-mb defaults to 256 inside the
        // accelerator); the TCG thread/tb-size knobs don't apply to it.
        if (useHenge) {
            // jit-mb needs the local QEMU patch that registers the QOM property
            // (accel/henge/henge-accel.c only had a comment before, so passing
            // it made QEMU abort with "Property 'henge-accel.jit-mb' not found").
            // The arena is a lazily committed RWX mmap: the value only costs
            // address space until the translator fills it.
            //
            // Measured on a Windows 11 guest: at the engine's 256 MB default the
            // arena fills within ~50 s of boot and every full flush retranslates
            // 200k+ blocks (34 flushes by 150 s, 94% of them capacity-driven).
            // 512 MB cut that to 6 in the same window for +300 MB RSS, so bigger
            // guests get the larger arena and small ones keep the default.
            // Debug builds may override both the size and the stats interval from
            // files/henge-debug.conf; release always uses the rule below.
            val jitMb = if (config.ramMb >= HENGE_BIG_ARENA_RAM_MB) HENGE_BIG_ARENA_MB else HENGE_ARENA_MB
            args += "-accel"; args += if (BuildConfig.DEBUG) {
                HengeDebugConfig.read(context, jitMb).accelArg
            } else {
                HengeDebugConfig.accelArgFor(jitMb, 0)
            }
        } else {
            args += "-accel"; args += "tcg,thread=${config.tcgThread},tb-size=$tbSizeMb"
        }
        args += "-smp"; args += "${effCpus}"
        args += "-m"; args += config.ramMb.toString()
        // Debug A/B (files/henge-debug.conf MEM_PREALLOC=1): touch all guest RAM
        // at startup so boot does not fault it in page by page. Costs the full
        // 4 GB up front; release builds never set it.
        if (BuildConfig.DEBUG && HengeDebugConfig.read(context).memPrealloc) {
            args += "-mem-prealloc"
        }
        // vhost-user (virtiofs) requires the guest RAM to be a shared memory
        // backend so the daemon can access it; memfd keeps it in RAM, no file.
        if (useVirtioFs) {
            args += "-object"; args += "memory-backend-memfd,id=mem,size=${config.ramMb}M,share=on"
        }
        // RTC base differs per guest. Linux reads the RTC as UTC. Windows on
        // x86_64 follows the old PC convention (RTC = local time), but Windows
        // on arm64 treats the RTC as UTC, the same way UEFI/AAVMF does on real
        // arm64 machines. Handing `localtime` to an arm64 Windows guest makes it
        // add the timezone a second time: measured on SM8850, host 13:46 CST
        // showed up as 21:46 (+8 h, minutes/seconds still right).
        // clock=host keeps the RTC following the host clock, so a suspended or
        // recovered VM does not drift; clock=vm lets the guest free-run.
        args += "-rtc"
        val rtcBase = if (isLinuxMode || config.arch == VmArch.ARM64) "base=utc"
                      else "base=localtime"
        args += rtcBase + if (config.qemuTimeSync) ",clock=host" else ",clock=vm"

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
            // iothread0 is only referenced by virtio-blk / virtio-scsi. sata,
            // nvme and usb disks never take an iothread, so creating it
            // unconditionally burns one thread (plus its poll settings) for
            // nothing in those modes. Create it only when a virtio disk will
            // actually use it, and remember whether it exists so the optional
            // second disk and the virtio-scsi CD-ROM don't reference a missing
            // id ("iothread id not found" aborts QEMU at startup).
            val secondDiskReady = config.secondDiskPath.trim()
                .let { it.isNotEmpty() && File(it).exists() }
            val iothread0Needed = isVirtioDiskBus(config.diskInterface) ||
                (secondDiskReady && isVirtioDiskBus(config.secondDiskInterface))
            if (iothread0Needed) {
                args += "-object"; args += iothreadSpec("iothread0", config.ioPollEnabled)
            }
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
                // iothread0 was already created above (only when a virtio disk
                // needs it), so the virtio branches below can reference it.
                when (config.diskInterface) {
                    "sata" -> {
                        args += "-device"; args += "ahci,id=ahci0"
                        args += "-device"; args += "ide-hd,drive=drive1,bus=ahci0.0,bootindex=$diskIndex"
                    }
                    "scsi" -> {
                        // QEMU defaults virtio-scsi to ONE command queue
                        // (VIRTIO_SCSI_AUTO_NUM_QUEUES -> 1 in
                        // hw/scsi/virtio-scsi.c), and without iothread= every
                        // request is drained on the main loop thread — the main
                        // loop also runs the display/VNC timers, so a guest that
                        // touches its disk visibly stutters. Give it the same
                        // queue count as the virtio-blk branch and pin it to the
                        // disk iothread so I/O leaves the main thread.
                        args += "-device"
                        args += "virtio-scsi-pci,id=scsi0,num_queues=${blkQueues(effCpus)},iothread=iothread0"
                        args += "-device"; args += "scsi-hd,drive=drive1,bus=scsi0.0,bootindex=$diskIndex"
                    }
                    "nvme" -> {
                        val nvmeThread = buildString {
                            if (!isX86) {
                                val requestedWorkers = debugEngine.resolveNvmeIoThreads()
                                if (requestedWorkers > 0) {
                                    repeat(requestedWorkers) { index ->
                                        val id = "nvmeio$index"
                                        args += "-object"
                                        args += "iothread,id=$id,poll-max-ns=0"
                                        val property = if (index == 0) "iothread" else "aurora-iothread${index + 1}"
                                        append(",$property=$id")
                                    }
                                    if (requestedWorkers > 1) {
                                        args += "-object"
                                        args += "iothread,id=nvmequeue,poll-max-ns=0"
                                        append(",aurora-queue-iothread=nvmequeue")
                                    }
                                }
                                if (debugEngine.nvmeCqInline) append(",aurora-cq-inline=on")
                                debugEngine.nvmeIoQueues?.let { append(",max_ioqpairs=$it") }
                            }
                        }
                        args += "-device"
                        args += "nvme,drive=drive1,serial=qodroid_nvme,bootindex=$diskIndex$nvmeThread"
                    }
                    "usb" -> {
                        // USB mass storage for the SYSTEM disk. Windows ARM64's
                        // setup environment ships an inbox USB mass-storage driver
                        // (it already reads the installer + virtio-win ISOs off
                        // usb-storage), so a disk on this bus is visible and
                        // installable with NO virtio/NVMe driver to load. This is
                        // the免驱 fallback when nothing else is recognised.
                        //   - qemu-xhci,id=usbhc-disk: its own controller (same
                        //     pattern as the ISO's usbhc-iso) so the UEFI firmware
                        //     enumerates it.
                        //   - removable=off: usb-storage defaults to REMOVABLE,
                        //     which makes Windows Setup refuse to install to it
                        //     ("Windows cannot be installed to this disk"). Fixed
                        //     presentation = a normal fixed USB hard disk.
                        args += "-device"; args += "qemu-xhci,id=usbhc-disk"
                        args += "-device"
                        args += "usb-storage,drive=drive1,bus=usbhc-disk.0,removable=off,bootindex=$diskIndex"
                    }
                    else -> {
                        args += "-device"
                        args += "virtio-blk-pci,drive=drive1,num-queues=${blkQueues(effCpus)},iothread=iothread0,bootindex=$diskIndex"
                    }
                }
                args += "-drive";  args += "file=${diskFile.absolutePath},if=none,id=drive1,format=${diskFormatFor(diskFile)},cache=${config.diskCache},aio=$effAio,discard=${config.diskDiscard},detect-zeroes=${config.diskDetectZeroes}"
            }

            // ── ISO installer (CD-ROM) ──
            if (isoUsable != null) {
                val isoIndex = if (isoFirst) 1 else 2
                // media=cdrom is REQUIRED for the usb-storage path: without it
                // QEMU presents the drive as a USB HARD DISK, not a CD-ROM. UEFI
                // can still boot it from the El Torito sectors (WinPE starts), but
                // the guest then treats it as a raw disk and cannot mount the
                // ISO9660 filesystem — so Setup reads only the boot part and
                // reports "missing media driver" / can't find install.wim. With
                // media=cdrom the usb-storage device is a proper USB CD-ROM whose
                // ISO9660 is mounted. (Harmless for the scsi-cd / ide-cd branches,
                // which are CD devices regardless.)
                args += "-drive"; args += "file=${isoUsable.absolutePath},if=none,id=drive2,format=raw,media=cdrom,readonly=on"
                // arm64 UEFI firmware (AAVMF) has no AHCI driver: an ide-cd on
                // ahci0 is invisible to it, so BdsDxe reports "No bootable
                // option" and the custom 720p firmware hangs on its Tianocore
                // "Start boot option" splash. USB mass storage is enumerated as
                // FS0 with the ISO's EFI image, which the firmware can read.
                // auto therefore picks USB on arm64 (AHCI CD on x86_64, where
                // OVMF enumerates it fine); the user can force either bus.
                val isoIf = config.isoInterface
                val isoOnUsb = isoIf == "usb" || (isoIf != "sata" && isoIf != "scsi" && !isX86)
                when {
                    isoOnUsb -> {
                        // Device is emitted after XHCI creation below -
                        // device_add before its bus exists fails with
                        // "No 'usb-bus' bus found".
                        isoUsbIndex = isoIndex
                    }
                    isoIf == "scsi" -> {
                        // The CD-ROM gets its own virtio-scsi HBA. num_queues=2
                        // keeps Setup's parallel readahead from serialising on a
                        // single command queue; the disc takes no iothread of its
                        // own, but reuse iothread0 when the disk already created
                        // it so CD reads leave the QEMU main loop too.
                        args += "-device"
                        args += if (iothread0Needed) {
                            "virtio-scsi-pci,id=isoscsi,num_queues=2,iothread=iothread0"
                        } else {
                            "virtio-scsi-pci,id=isoscsi,num_queues=2"
                        }
                        args += "-device"; args += "scsi-cd,drive=drive2,bus=isoscsi.0,bootindex=$isoIndex"
                    }
                    diskFile != null && config.diskInterface == "sata" -> {
                        args += "-device"; args += "ide-cd,drive=drive2,bus=ahci0.1,bootindex=$isoIndex"
                    }
                    else -> {
                        args += "-device"; args += "ahci,id=ahci0"
                        args += "-device"; args += "ide-cd,drive=drive2,bus=ahci0.0,bootindex=$isoIndex"
                    }
                }
            }

            // ── Optional second ISO (a second CD-ROM, any ISO) ──
            // Attached as a USB CD so it's readable without any guest storage
            // driver — e.g. virtio-win.iso for Setup's "Load driver". Independent
            // of the installer ISO's bus, so it works however the media is
            // attached.
            val driverIso = config.windowsDriverIsoPath.trim()
                .takeIf { it.isNotEmpty() }?.let { File(it) }
                ?.takeIf { it.exists() && it.name.endsWith(".iso", ignoreCase = true) }
            if (driverIso != null) {
                args += "-drive";  args += "file=${driverIso.absolutePath},if=none,id=drive3,format=raw,media=cdrom,readonly=on"
                args += "-device"; args += "qemu-xhci,id=usbhc-drv"
                args += "-device"; args += "usb-storage,drive=drive3,bus=usbhc-drv.0"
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

            // ── Optional second data disk (both arches, any bus) ──
            // Attached independently of the primary disk: a first-time install
            // with only an ISO (or firmware-only boot) must still see the data
            // disk the user configured. drive4 keeps the first disk/ISOs separate.
            attachSecondDisk(args, config, effCpus, effAio, iothread0Present = iothread0Needed)
        } else {
            // ── Imported Alpine Linux (kernel + initrd + squashfs) ──
            // Only LINUX+ALPINE lands here; uefiDiskBoot is false exactly in
            // that case, so no extra boot-mode guard is needed.
            val kernelPath = File(context.filesDir, "vmlinuz-virt")
            val initrdPath = File(context.filesDir, "initrd.img")

            if (kernelPath.exists()) {
                args += "-kernel"; args += kernelPath.absolutePath
                val cmdline = buildString {
                    // kpti=off: KPTI survives mitigations=off (dmesg: "kernel
                    // page table isolation forced ON by KASLR"), and on arm64 it
                    // puts a TTBR0 switch on every syscall. Under henge each one
                    // saves/restores ~106 TLB entries and bumps the branch-cache
                    // salt: engine stats showed 33K switches/s and 213K/s
                    // dead-salt IJC fills during sysbench, both gone with
                    // kpti=off. Measured on real work: 3000 fork+exec 17s vs
                    // 18-19s, 50MB gzip 3s vs 3-4s, find 2s vs 3-4s. The VM is
                    // local and single-tenant, so the isolation buys nothing
                    // here; drop "kpti=off" to get the hardening back.
                    append("console=ttyAMA0 podroid.tty=ttyAMA0 mitigations=off kpti=off")
                    // podroid-network reads this and writes /etc/resolv.conf;
                    // slirp's own 10.0.2.3 forwarder is unusable on Android.
                    // "auto" (or empty) hands over the host's own resolvers, which
                    // is what the guest needs on networks with local DNS.
                    val configured = config.qemuDns.trim()
                    val dns = if (configured.isEmpty() || configured == "auto") {
                        config.dnsServers.joinToString(",")
                    } else {
                        configured
                    }
                    if (dns.isNotEmpty()) append(" podroid.dns=").append(dns)
                    val kernelExtras = config.kernelExtraCmdline.trim()
                    if (kernelExtras.isNotEmpty()) append(" ").append(kernelExtras)
                    if (config.sshEnabled) append(" ssh=1")
                    // Guest-side egress cap: podroid-network reads this and runs
                    // `tc qdisc tbf` (build-rootfs podroid-network:150). AVF did
                    // this but QEMU forgot to inject it, so the bandwidth limit
                    // silently did nothing on the QEMU backend. Only affects the
                    // built-in Alpine guest (the only one that runs that service).
                    if (config.bandwidthMbps > 0) {
                        append(" podroid.bandwidth=").append(config.bandwidthMbps)
                    }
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
            val storagePath = ensureStorageImage(config.storageSizeGb)
            if (storagePath.exists()) {
                args += "-object"; args += iothreadSpec("iothread0", config.ioPollEnabled)
                args += "-device"; args += "virtio-blk-pci,drive=drive1,num-queues=${blkQueues(effCpus)},iothread=iothread0"
                args += "-drive";  args += "file=${storagePath.absolutePath},if=none,id=drive1,format=raw,cache=${config.diskCache},aio=$effAio,discard=${config.diskDiscard},detect-zeroes=${config.diskDetectZeroes}"
            }

            // Read-only Alpine squashfs — lower layer of the overlay.
            val rootfsImg = File(context.filesDir, "alpine-rootfs.squashfs")
            if (rootfsImg.exists()) {
                args += "-object"; args += "iothread,id=iothread1"
                args += "-device"; args += "virtio-blk-pci,drive=drive2,num-queues=${blkQueues(effCpus)},iothread=iothread1"
                args += "-drive";  args += "file=${rootfsImg.absolutePath},if=none,id=drive2,format=raw,readonly=on,cache=${config.diskCache},aio=$effAio"
            } else {
                Log.w(TAG, "Rootfs not found at ${rootfsImg.absolutePath} — import Linux assets first.")
            }

            // ── Optional second data disk (Alpine direct-boot path) ──
            // drive4 is free here too (drive1 = overlay storage, drive2 = rootfs).
            // iothread0 only exists when storage.img does, so tell the helper —
            // its virtio-blk branch must not reference a missing iothread.
            attachSecondDisk(args, config, effCpus, effAio, iothread0Present = storagePath.exists())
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
        val neptune = NeptuneGpuLab.enabled(config.arch, config.vmMode, gpu, config.neptuneLabEnabled)
        val x86OnlyGpu = setOf("std", "cirrus", "vmware", "qxl", "virtio-vga")
        val armOnlyGpu = setOf("ramfb", "virtio-gpu", "ramfb+virtio-gpu")
        val effectiveGpu = when {
            // "virtio-gpu-gl" was dropped in 2.0.3: with Venus compute still
            // non-executing it gives no 3D acceleration but still reserves
            // hostmem=2G, so a value stored by an earlier build (or set-gpu)
            // falls back to auto rather than emitting a bogus "-vga" model.
            gpu == "virtio-gpu-gl" -> "auto"
            gpu == NeptuneGpuLab.MODE && !neptune -> "auto"
            !isX86 && gpu in x86OnlyGpu -> "auto"
            isX86 && gpu in armOnlyGpu -> "auto"
            else -> gpu
        }
        // Boot-time guest framebuffer size for every virtio-gpu variant. The
        // device advertises it through EDID's preferred timing, so a guest whose
        // display driver reads modes once at init (Windows ARM64's
        // virtio-gpu display-only driver) starts at the phone's own aspect
        // instead of QEMU's 1280x800 default — which is what produced the
        // permanent left/right black bars.
        val gpuSize = if (config.guestDisplayW >= 320 && config.guestDisplayH >= 240)
            ",xres=${config.guestDisplayW},yres=${config.guestDisplayH}" else ""
        val virtioGpuPci = "virtio-gpu-pci$gpuSize"
        when (effectiveGpu) {
            "auto" -> {
                if (isX86) {
                    args += "-vga"; args += config.vgaModel
                } else if (!isLinuxMode) {
                    // Windows on arm64: SINGLE display — bare ramfb. ramfb is the
                    // firmware framebuffer the VNC/memfd server mirrors (display0)
                    // and the one a Windows guest renders to with no driver in play,
                    // so the desktop always lands where the viewer is looking and
                    // pointer input works.
                    //
                    // We deliberately do NOT attach a second virtio-gpu here any
                    // more. A dual-display Windows guest spreads the desktop across
                    // two monitors; once viogpu.sys promotes virtio-gpu to primary,
                    // ramfb (the only display the VNC mirrors) becomes the extended
                    // screen and every mouse/key event lands on the unmirrored
                    // primary — the "desktop shows but the mouse is dead" bug.
                    // Dual GPU is still available as the explicit "ramfb+virtio-gpu"
                    // selection for those who want the resizable/2D device and
                    // accept single-display use.
                    //
                    // NOTE: ramfb's resolution is NOT settable from the command
                    // line. "-device ramfb" exposes NO xres/yres/display props
                    // (QEMU aborts with "Property 'ramfb.yres' not found" —
                    // verified 2026-12-09). Those props belong to the separate
                    // "ramfb-standalone" device, which this build does not use.
                    // ramfb's resolution is set by whoever writes the fw_cfg
                    // "etc/ramfb" file: the AAVMF GraphicsConsoleDxe at boot
                    // (720p via the firmware patch), locked after first write
                    // on QEMU 4.1+. So bare "-device ramfb" is correct.
                    args += "-device"; args += "ramfb"
                } else {
                    // Linux: the guest kernel drives virtio-gpu directly, the VNC
                    // mirrors display0 (= virtio-gpu) and the desktop renders
                    // there. SINGLE display — no ramfb fallback in auto (an
                    // imported UEFI image lacking the virtio-gpu driver should
                    // pick the explicit "ramfb+virtio-gpu" for that). ALPINE
                    // boots its own Xvnc on 5900 and the app never views the QEMU
                    // framebuffer, so it needs no ramfb anyway.
                    args += "-device"; args += virtioGpuPci
                }
            }
            "none" -> Unit // no display device: VNC has no framebuffer to mirror
            "ramfb" -> { args += "-device"; args += "ramfb" }
            "virtio-gpu" -> { args += "-device"; args += virtioGpuPci }
            "ramfb+virtio-gpu" -> {
                args += "-device"; args += "ramfb"
                args += "-device"; args += virtioGpuPci
            }
            NeptuneGpuLab.MODE -> {
                args += "-device"; args += NeptuneGpuLab.DEVICE
                args += "-device"; args += "ramfb,id=ramfb"
            }
            // x86: virtio-vga is -vga virtio (classic VGA + virtio, works with
            // the guest's virtio-gpu driver). Other x86 models are -vga <model>.
            "virtio-vga" -> { args += "-vga"; args += "virtio" }
            else -> { args += "-vga"; args += effectiveGpu }
        }
        if (config.vncEnabled) {
            val bind = if (config.vncExpose && !neptune) "0.0.0.0" else "127.0.0.1"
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
            val display = if (neptune) NeptuneGpuLab.VNC_OPTIONS else ""
            args += "-vnc"; args += "$bind:${X11Constants.VNC_DISPLAY}$display,share=force-shared"
        }
        // Absolute pointing: usb-tablet gives the guest exact cursor coordinates.
        // The USB controller is configurable (qemu-xhci, nec-usb-xhci, etc.).
        // One controller serves both the tablet/keyboard and USB passthrough:
        // emitting two qemu-xhci buses gave the guest two root hubs for no
        // reason. When passthrough is on, this controller takes the id the
        // passthrough manager looks up and the later block is skipped.
        val usbCtlId = if (config.usbPassthroughEnabled) "usbhc0" else null
        if (config.usbTablet) {
            args += "-device"
            args += if (usbCtlId != null) "${config.usbController},id=$usbCtlId"
                     else config.usbController
            args += "-device"; args += "usb-tablet"
            // arm64 `virt` has no i8042/PS-2 controller, and QEMU routes VNC
            // key events to an emulated keyboard. Without a keyboard device the
            // events have nowhere to land, so the guest sees no typing at all.
            // usb-kbd rides the same controller as the tablet above.
            args += "-device"; args += "usb-kbd"
        }

        // Downloads folder sharing. virtiofs (vhost-user-fs) when opted in,
        // else virtio-9p.
        if (shareDownloads) {
            if (useVirtioFs) {
                val vfsSock = File(context.filesDir, "virtiofsd.sock").absolutePath
                args += "-chardev"; args += "socket,id=char0,path=$vfsSock"
                args += "-device"; args += "vhost-user-fs-pci,chardev=char0,tag=downloads"
            } else {
                // security_model=none passes file ownership/mode straight through
                // with no xattr mapping. mapped-xattr routed through QEMU's 9p
                // chmod/chown syscall path, which triggered SIGILL on Tensor /
                // ARMv9.2 PAC devices (Pixel 10), so it was reverted to none.
                args += "-fsdev"
                args += "local,id=fsdev0,path=${downloadsDir.absolutePath},security_model=none"
                args += "-device"
                args += "virtio-9p-pci,fsdev=fsdev0,mount_tag=downloads"
            }
        }

        // Sound card. "aaudio" is the vendored QEMU's Android backend (AAudio,
        // API 26+), the only one compiled in; it plays only - capture is not
        // implemented, so every option below uses a playback-only model.
        //
        // Every sound device MUST name the audiodev explicitly: passing
        // -audiodev sets default_audio = 0 (system/vl.c), which stops QEMU
        // creating the implicit default backend, and an unnamed device then
        // fails with "no default audio driver available".
        //
        // Both bundled QEMU builds (arm64 and x86_64) compile the aaudio backend
        // unconditionally (audio/meson.build adds aaudio.c to audio_ss rather than
        // audio_modules), and the Audiodriver enum in qapi/audio.json accepts
        // 'aaudio' on both. There is no TCG/x86 audio combination that would need
        // skipping here — emit the audiodev on every arch.
        if (config.soundCard != "none") {
            args += "-audiodev"; args += "aaudio,id=snd0"
            when (config.soundCard) {
                // intel-hda is the one Windows drives without virtio-win.
                // hda-output rather than hda-duplex: the duplex codec also
                // opens an ADC, which this backend cannot provide (QEMU then
                // warns "Can not open `adc'" on every start).
                "intel-hda" -> {
                    args += "-device"; args += "intel-hda"
                    args += "-device"; args += "hda-output,audiodev=snd0"
                }
                "virtio-sound" -> {
                    args += "-device"; args += "virtio-sound-pci,audiodev=snd0"
                }
                "usb-audio" -> {
                    // Needs an xHCI controller of its own: buildCommand only
                    // emits one when USB passthrough is enabled.
                    args += "-device"; args += "qemu-xhci,id=usbhc-audio"
                    args += "-device"; args += "usb-audio,bus=usbhc-audio.0,audiodev=snd0"
                }
                "ac97" -> {
                    args += "-device"; args += "AC97,audiodev=snd0"
                }
            }
        }

        val netdevArg = buildString {
            append("user,id=net0,ipv6=off")
            // Hand the guest a concrete resolver. slirp's own default
            // (10.0.2.3) is only useful when get_dns_addr() can resolve
            // upstream - see the SLIRP_DNS_SERVER note where the QEMU
            // environment is set up - and on this device the guest reported no
            // DNS server at all, so make it explicit and make the app's DNS
            // setting actually reach Windows.
            append(",dns=").append(resolvedDns(config))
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
        if (config.usbPassthroughEnabled && !config.usbTablet) {
            args += "-device"; args += "qemu-xhci,id=usbhc0"
        }

        // arm64 installer ISO: dedicated XHCI bus + USB mass storage. The
        // drive was declared with the other block devices above; the device
        // must come after a USB controller or QEMU aborts at realize time.
        isoUsbIndex?.let { index ->
            args += "-device"; args += "qemu-xhci,id=usbhc-iso"
            args += "-device"; args += "usb-storage,drive=drive2,bus=usbhc-iso.0,bootindex=$index"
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

        // With the Venus no-GL patch, virtio-gpu-gl in venus mode does NOT need
        // an OpenGL display backend — it runs with display_opengl=0, routing 2D
        // through pixman and 3D through virglrenderer's render server. So we
        // keep `-display none` even for 3D (the earlier egl-headless,gl=on attempt
        // crashed with "egl: not available on this platform" — Android has no
        // GBM/DRM rendernode). The patched QEMU simply bypasses the
        // display_opengl check when venus=on. Every path keeps the lightweight
        // `none`; `-vnc` still mirrors the ramfb scanout.
        args += "-display"; args += "none"
        args += "-qmp";     args += "unix:$qmpSocketPath,server,nowait"

        // User extras appended last; `-cpu` / `-accel` were already stripped
        // above because the engine owns them.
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
     * Returns the persistent ext4 overlay image, creating it at the requested
     * size or growing it in place.
     *
     * Growing is safe and is what makes the storage-size setting mean anything:
     * the guest runs `resize2fs /dev/vda` on every boot (init-podroid), so a
     * larger backing file expands the filesystem on the next start. Never shrink —
     * the ext4 filesystem inside would be truncated past its last block and
     * become unrecoverable.
     *
     * qemu-img is not packaged in the APK, so sizing uses
     * RandomAccessFile.setLength(), which keeps the file sparse on f2fs/ext4.
     */
    private fun ensureStorageImage(storageSizeGb: Int): File =
        com.pxkf.qodroid.util.StorageImage.ensure(context.filesDir, storageSizeGb)

    /**
     * Restore the pristine arm64 varstore before an ISO boot. AAVMF_VARS.fd
     * survives updates and keeps every Boot#### entry the firmware wrote on
     * earlier runs, including entries for ISOs and disks that are no longer
     * attached. EDK2 then tries those dead entries first, logs "Invalid
     * Parameter" / "No bootable option or device was found", and the custom
     * firmware sits on its Tianocore splash. Rebuilding the boot options from
     * the current QEMU devices is the only reliable recovery.
     *
     * ONLY when this run actually boots from the ISO. Once the guest OS is
     * installed and the user boots the disk (bootFromIso=false with a disk
     * present), wiping the varstore every start would discard the
     * installer-written Windows/Linux boot entry and any user NVRAM settings.
     * The condition mirrors buildCommand's `isoFirst = bootFromIso || diskFile==null`:
     * reset iff booting the ISO first (explicit, or because there is no disk yet).
     * Linux+Alpine is a direct-kernel boot with no UEFI firmware at all, so it is
     * skipped too.
     */
    private fun resetAavmfVarsForIsoBoot(config: VmConfig) {
        if (config.arch == VmArch.X86_64) return
        // Direct-kernel Alpine boot has no UEFI firmware — nothing to reset.
        if (config.vmMode == VmMode.LINUX && config.linuxBootMode == LinuxBootMode.ALPINE) return
        val isLinux = config.vmMode == VmMode.LINUX
        val customImage = if (isLinux) null
            else config.customImagePath.trim().let { if (it.isEmpty()) null else File(it) }
        // Match buildCommand's disk/ISO split: a legacy single-file Windows
        // selection ending in .iso is the installer ISO (never a disk), while
        // other images are the boot disk.
        val isoFile = if (isLinux) {
            config.linuxIsoPath.trim().takeIf { it.isNotEmpty() }?.let { File(it) }
        } else {
            config.windowsIsoPath.trim().takeIf { it.isNotEmpty() }?.let { File(it) }
                ?: customImage?.takeIf { it.name.endsWith(".iso", ignoreCase = true) }
        }
        if (isoFile == null || !isoFile.exists() ||
            !isoFile.name.endsWith(".iso", ignoreCase = true)) return
        val diskFile = if (isLinux) {
            config.linuxDiskPath.trim().takeIf { it.isNotEmpty() }?.let { File(it) }
        } else {
            customImage?.takeIf { !it.name.endsWith(".iso", ignoreCase = true) }
        }
        // Boot the ISO first only when explicitly asked, or when no disk exists
        // yet (first install). If a disk is present and bootFromIso is off, the
        // disk is the boot target — do NOT wipe its NVRAM boot entry.
        val diskPresent = diskFile != null && diskFile.exists()
        if (!config.bootFromIso && diskPresent) return
        val vars = File(context.filesDir, AAVMF_VARS)
        runCatching {
            context.assets.open("qemu/$AAVMF_VARS").use { input ->
                java.io.FileOutputStream(vars).use { out -> input.copyTo(out) }
            }
            Log.i(TAG, "Reset $AAVMF_VARS before ISO boot")
        }.onFailure { Log.w(TAG, "Could not reset $AAVMF_VARS", it) }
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
    private fun formatExitError(
        exitCode: Int,
        storageSharingEnabled: Boolean,
        deliberate: Boolean = false,
    ): String {
        // A stop we asked for, or a SIGKILL from Android (low memory / recents
        // cleanup, OneKeyClean), is not a crash: calling it one made normal
        // stops show up in the crash log and sent users hunting for a bug.
        if (deliberate) return context.getString(R.string.qemu_error_stopped)
        if (exitCode == 137) return context.getString(R.string.qemu_error_killed)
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
        /** vCPU ceiling applied when power-saving mode is on. */
        private const val LOW_POWER_CPUS = 4

        /**
         * Henge engine knobs (accel/henge/engine/core/machine.c reads these from
         * the environment). Empty on purpose: HV_SUPERBLOCKS=1 was measured and
         * is a REGRESSION on a Windows guest — 7-Zip 26.06 arm64, cortex-a53,
         * same 4 threads, same dict sizes:
         *   compressing  R/U 2249/2145/1982/1861  ->  1676/1508/1511/1322  (-25%)
         *   decompressing R/U 2343/2336/2378/2346 ->  1663/1633/1627/1698  (-30%)
         * (i.e. Tot rating ~7685 -> ~5000). Off is also the upstream default.
         */
        private val hengeEnv: Map<String, String> = emptyMap()

        /**
         * `-accel` argument for henge. jit-mb is reachable only because of the
         * local QEMU patch that registers the QOM property; A/B runs:
         *   8 vCPU + jit 256 (this) vs 8 vCPU + jit 512, both 7-Zip 26.06.
         */
        private const val hengeAccelArg = "henge"
        /** JIT arena sizes (MB): `jit-mb`. See the -accel comment in buildCommand. */
        private const val HENGE_ARENA_MB = 256
        private const val HENGE_BIG_ARENA_MB = 512
        /** Guest RAM from which the larger arena is worth its ~300 MB of RSS. */
        private const val HENGE_BIG_ARENA_RAM_MB = 3072
        private const val STDERR_TAIL_LINES = 40
        private const val STDERR_LOG_INTERVAL_NS = 1_000_000_000L

        /**
         * Debug-only mirror of QEMU's stderr inside filesDir. Holds the henge
         * engine's HV_STATS dump (and any QEMU warnings) for `run-as cat` on a
         * device whose logcat buffer is unusable. Never written in release.
         */
        private const val HENGE_STDERR_LOG = "henge-stderr.log"

        /**
         * How long [stop] waits for the normal proc.waitFor() teardown before
         * [armStopWatchdog] forces a Stopped transition. Longer than the kill
         * thread's own 3s+2s escalation, so this only fires if QEMU is genuinely
         * wedged in uninterruptible I/O and cannot be reaped.
         */
        private const val STOP_WATCHDOG_MS = 10_000L

        /** Guest-hang watchdog: sample period, strike count (= ~1 min), thresholds. */
        private const val GUEST_HANG_SAMPLE_MS = 10_000L
        private const val GUEST_HANG_STRIKES = 6
        private const val GUEST_HANG_BUSY_PCT = 0.80
        /** No suspicion before the guest has been Running this long (boot is slow). */
        private const val GUEST_HANG_MIN_UPTIME_MS = 10 * 60 * 1000L
        /** Wedged shape: every vCPU this busy, no I/O, for this many samples. */
        private const val GUEST_WEDGED_BUSY_PCT = 0.70
        private const val GUEST_WEDGED_STRIKES = 6
        /** ...and this many identical framebuffer dumps (≈30s apart). */
        private const val GUEST_WEDGED_FRAME_STILL = 2
        private const val GUEST_HANG_IDLE_PCT = 0.05
        private const val CLK_TCK = 100
        /** Boot-stall watchdog (SVE-model hang): silence + all-pinned thresholds. */
        private const val BOOT_STALL_SAMPLE_MS = 10_000L
        private const val BOOT_STALL_MIN_MS = 90_000L
        private const val BOOT_STALL_BUSY_PCT = 0.80
        private const val BOOT_STALL_STRIKES = 3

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
            "vmdk" -> "vmdk"
            "vdi" -> "vdi"
            "vhdx" -> "vhdx"
            "vhd" -> "vpc"
            // raw stays the fallback for unknown extensions: it is the format
            // that cannot be *wrong* about content (see the comment above).
            else -> "raw"
        }

        /**
         * virtio-blk queue count for a guest with [cpus] vCPUs.
         *
         * Capped at 4: every one of those queues is served by the *same* single
         * iothread, so queues past ~4 only add request interleaving on one
         * worker. Measured on device 2026-12-05 (fio 4k randrw, qd32, 4 jobs,
         * same guest): 8 vCPU/8 queues gave 10.1k read IOPS and 708 fsync
         * IOPS, while 4 vCPU/4 queues gave 22.1k and 1013 — the extra queues
         * were the regression, not the extra vCPUs.
         */
        fun blkQueues(cpus: Int): Int = cpus.coerceIn(1, 4)

        /**
         * True when [bus] is one of the virtio disk buses (`virtio-blk` — also
         * the fallback for any unrecognized value — or `virtio-scsi`). Those are
         * the ONLY disk buses that reference `iothread0`: sata, nvme and usb
         * mass storage have no iothread property, so `buildCommand` must not
         * create one for them.
         */
        fun isVirtioDiskBus(bus: String): Boolean =
            bus != "sata" && bus != "nvme" && bus != "usb"

        /**
         * Appends the optional second data disk (`config.secondDiskPath`) on the
         * bus in `config.secondDiskInterface`. Called from BOTH the UEFI path and
         * the Alpine direct-boot path, so it must not assume any controller from
         * the first disk exists — it creates its own controller instance with a
         * distinct id, which is harmless even when the first disk uses the same
         * bus (QEMU allows several AHCI / virtio-scsi controllers).
         *
         * Drive id is `drive4`: `drive1`–`drive3` are taken by the first disk and
         * the installer/driver ISOs on the UEFI path, and by the overlay/rootfs on
         * the Alpine path. No `bootindex` is emitted — the second disk is data
         * only, so the first disk always stays the boot device.
         *
         * The virtio-blk branch pins the device to `iothread0`, but that iothread
         * is NOT always present: the UEFI path creates it unconditionally, while
         * the Alpine direct-boot path creates it only when storage.img exists.
         * Callers pass [iothread0Present]; when false the device is emitted
         * without an iothread rather than referencing one that was never added
         * (which would abort QEMU with "iothread id not found"). The other buses
         * never use an iothread.
         */
        fun attachSecondDisk(
            args: MutableList<String>,
            config: VmConfig,
            effCpus: Int,
            effAio: String,
            iothread0Present: Boolean,
        ) {
            val path = config.secondDiskPath.trim()
            if (path.isEmpty()) return
            val file = File(path)
            if (!file.exists()) {
                Log.w(TAG, "Second disk not found at $path — skipping.")
                return
            }
            val format = diskFormatFor(file)
            when (config.secondDiskInterface) {
                "sata" -> {
                    args += "-device"; args += "ahci,id=ahci-sec"
                    args += "-device"; args += "ide-hd,drive=drive4,bus=ahci-sec.0"
                }
                "scsi" -> {
                    // Same reasoning as the system disk above: QEMU's default is
                    // a single command queue handled by the main loop. Use the
                    // measured-best queue count and, when the UEFI path created
                    // it, the shared disk iothread (queues then run in that
                    // thread instead of the main loop).
                    args += "-device"
                    args += if (iothread0Present) {
                        "virtio-scsi-pci,id=scsi-sec,num_queues=${blkQueues(effCpus)},iothread=iothread0"
                    } else {
                        "virtio-scsi-pci,id=scsi-sec,num_queues=${blkQueues(effCpus)}"
                    }
                    args += "-device"; args += "scsi-hd,drive=drive4,bus=scsi-sec.0"
                }
                "nvme" -> {
                    args += "-device"; args += "nvme,drive=drive4,serial=qodroid_nvme2"
                }
                "usb" -> {
                    args += "-device"; args += "qemu-xhci,id=usbhc-disk2"
                    args += "-device"; args += "usb-storage,drive=drive4,bus=usbhc-disk2.0,removable=off"
                }
                // "virtio-blk" and anything unrecognized: the fast default. Only
                // pin it to iothread0 when that iothread was actually created —
                // the Alpine direct-boot path creates it only when storage.img
                // exists, so referencing it unconditionally would abort QEMU with
                // "iothread id not found". Without it, fall back to a plain
                // virtio-blk device on QEMU's default (small) polling.
                else -> {
                    args += "-device"
                    args += if (iothread0Present) {
                        "virtio-blk-pci,drive=drive4,num-queues=${blkQueues(effCpus)},iothread=iothread0"
                    } else {
                        "virtio-blk-pci,drive=drive4,num-queues=${blkQueues(effCpus)}"
                    }
                }
            }
            args += "-drive"
            args += "file=${file.absolutePath},if=none,id=drive4,format=$format,cache=${config.diskCache},aio=$effAio,discard=${config.diskDiscard},detect-zeroes=${config.diskDetectZeroes}"
        }

        /**
         * `-object` spec for a disk iothread. With [poll] it enables aggressive
         * busy-polling (a 100µs poll window that grows x2) so the worker re-arms
         * without a sleep/wakeup round-trip between back-to-back requests — this
         * targets the LOW-queue-depth random-I/O latency wall (CPU idles 88%
         * waiting). It burns CPU/heat, so it is opt-in ("low-latency I/O"), off by
         * default; without it the iothread keeps QEMU's default (small) polling.
         */
        fun iothreadSpec(id: String, poll: Boolean): String =
            if (poll) "iothread,id=$id,poll-max-ns=100000,poll-grow=2,poll-shrink=0"
            else "iothread,id=$id"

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
