/*
 * Qodroid - Rootless Podman for Android
 * Copyright (C) 2024-2026 Podroid contributors
 */
package com.pxkf.qodroid.ui.screens.x11

import android.content.Context
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pxkf.qodroid.BuildConfig
import com.pxkf.qodroid.data.repository.SettingsRepository
import com.pxkf.qodroid.x11.AudioStreamer
import com.pxkf.qodroid.x11.DamageTracker
import com.pxkf.qodroid.x11.DisplayBackend
import com.pxkf.qodroid.x11.EncodingPolicy
import com.pxkf.qodroid.x11.KeyStroke
import com.pxkf.qodroid.x11.MemfdClient
import com.pxkf.qodroid.x11.MemfdFrame
import com.pxkf.qodroid.x11.PresetOrientation
import com.pxkf.qodroid.x11.ResolutionMode
import com.pxkf.qodroid.x11.ResolutionPolicy
import com.pxkf.qodroid.x11.ResolutionPreset
import com.pxkf.qodroid.x11.RfbDebugSnapshot
import com.pxkf.qodroid.x11.RfbProtocolException
import com.pxkf.qodroid.x11.RotationLock
import com.pxkf.qodroid.x11.TouchMode
import com.pxkf.qodroid.x11.VncClient
import com.pxkf.qodroid.x11.VncRect
import com.pxkf.qodroid.x11.VncSize
import com.pxkf.qodroid.x11.X11Constants
import com.pxkf.qodroid.x11.X11Keysym
import com.pxkf.qodroid.x11.X11Settings
import com.pxkf.qodroid.x11.ZrleDecoder
import com.pxkf.qodroid.x11.keysymForCodePoint
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import com.pxkf.qodroid.engine.LinuxBootMode
import com.pxkf.qodroid.engine.NeptuneGpuLab
import com.pxkf.qodroid.engine.VmMode
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import javax.inject.Inject

/** Why an RFB session ended; the screen maps this to a localized string. */
enum class X11Failure { Refused, Timeout, Closed, Dropped, Protocol }

sealed interface X11ConnectionState {
    object Disconnected : X11ConnectionState
    object Connecting : X11ConnectionState
    object Connected : X11ConnectionState
    /** [reason] is null when the failure had no recognizable cause. */
    data class Failed(val reason: X11Failure?) : X11ConnectionState
}

/**
 * State of a memfd session's INPUT channel. memfd only carries display frames;
 * pointer/key input rides a separate RFB socket to QEMU's -vnc. The screen
 * surfaces [Blocked] and [Failed] as a visible hint — before this both were
 * silent: the viewer showed a working picture while every touch/key was dropped.
 */
sealed interface MemfdInputState {
    /** No memfd session is running. */
    object Idle : MemfdInputState
    /** Dialing QEMU's -vnc for input (retried while QEMU is still starting). */
    object Connecting : MemfdInputState
    /** Input channel established. */
    object Ready : MemfdInputState
    /** QEMU's VNC switch is off, so nothing listens on its -vnc port: touch/
     *  keyboard cannot work until the switch is enabled and the VM restarted. */
    object Blocked : MemfdInputState
    /** Retries exhausted; QEMU's -vnc port never answered. */
    object Failed : MemfdInputState
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class X11ViewModel @Inject constructor(
    private val settings: SettingsRepository,
    private val engine: com.pxkf.qodroid.engine.EngineHolder,
    @ApplicationContext private val context: Context,
) : ViewModel() {

    private val _connection = MutableStateFlow<X11ConnectionState>(X11ConnectionState.Disconnected)
    val connection: StateFlow<X11ConnectionState> = _connection.asStateFlow()

    val x11Settings = settings.x11Settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), X11Settings())

    /** Power-saving mode: caps the viewer's present FPS to reduce decode/draw heat. */
    val lowPowerMode = settings.lowPowerMode.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val _fbSize = MutableStateFlow(VncSize(X11Constants.FB_WIDTH, X11Constants.FB_HEIGHT))
    val fbSize: StateFlow<VncSize> = _fbSize.asStateFlow()

    val cursor = MutableStateFlow(android.graphics.Point(X11Constants.FB_WIDTH / 2, X11Constants.FB_HEIGHT / 2))

    @Volatile private var fbW = X11Constants.FB_WIDTH
    @Volatile private var fbH = X11Constants.FB_HEIGHT
    @Volatile var framebuffer: IntArray = IntArray(fbW * fbH); private set
    // Dedicated lock object so synchronized() is never on the reassigned framebuffer field.
    private val fbLock = Any()
    @Volatile private var scratch: IntArray = IntArray(fbW * fbH)
    private val zrle = ZrleDecoder()
    @Volatile private var screenId = 0
    @Volatile private var desiredW = 0; @Volatile private var desiredH = 0
    // Guarded by fbLock, like framebuffer itself.
    private val damageTracker = DamageTracker()

    // Fullscreen black-frame smoother (memfd only). When the single-card ramfb
    // display surface is invalidated — e.g. a right-click context menu forces a
    // full desktop redraw — QEMU briefly sends a frame-wide rectangle of all
    // black pixels before the real content follows. Rendering it makes the
    // desktop "flash" for a second even though nothing actually changed state.
    // While we HAVE shown real content, drop a frame-wide all-black rect and
    // keep the last good frame; only if such frames keep coming for
    // [MEMFD_BLACK_SKIP_MAX] consecutive frames do we believe the screen is
    // genuinely black (shutdown / screensaver) and let it through. Guarded by
    // fbLock (only touched from MemfdClient's single decode thread).
    private var blackSkipCount = 0
    private var hasShownContent = false

    // Renderer hook: invoked outside fbLock after each recorded update so the
    // renderer can schedule a redraw without the read loop depending on a
    // StateFlow (which conflates and can silently drop damage between ticks).
    @Volatile var onFrame: (() -> Unit)? = null

    /** Atomically hands the current framebuffer, its dimensions, and the drained
     *  pending damage to [block] under fbLock. */
    fun <T> withFrame(block: (fb: IntArray, fbW: Int, fbH: Int, damage: List<VncRect>) -> T): T =
        synchronized(fbLock) { block(framebuffer, fbW, fbH, damageTracker.drain()) }

    /**
     * Like [withFrame], but only drains damage when the framebuffer still has
     * [expectedPixels] entries. A resize can land between the renderer's peek
     * and the lock; returning false leaves the invalidateAll damage pending for
     * the frame after the Bitmap catches up instead of silently dropping it.
     */
    fun withFrameIfSize(
        expectedPixels: Int,
        block: (fb: IntArray, fbW: Int, fbH: Int, damage: List<VncRect>) -> Unit,
    ): Boolean = synchronized(fbLock) {
        if (framebuffer.size != expectedPixels) return@synchronized false
        block(framebuffer, fbW, fbH, damageTracker.drain())
        true
    }

    /**
     * Decide whether a decoded memfd frame is a transient frame-wide all-black
     * rect that we should drop (return true) instead of blitting. See the
     * [blackSkipCount] comment. Only a rect covering the WHOLE framebuffer is
     * eligible, and only once real content has been shown; the black frames must
     * persist for [MEMFD_BLACK_SKIP_MAX] consecutive frames before a genuine
     * blackout (shutdown/screensaver) is allowed to render.
     */
    private fun shouldDropBlackFlash(frame: MemfdFrame): Boolean {
        val fullscreen = frame.x == 0 && frame.y == 0 &&
            frame.w == frame.frameWidth && frame.h == frame.frameHeight
        if (!fullscreen || !isAllBlack(frame)) {
            // Real content (or a normal partial update): remember we have a good
            // frame on screen and reset the black streak.
            hasShownContent = true
            blackSkipCount = 0
            return false
        }
        if (!hasShownContent) return false // boot / resolution change from black
        if (blackSkipCount < MEMFD_BLACK_SKIP_MAX) {
            blackSkipCount++
            return true // transient invalidation flash — keep the last good frame
        }
        // Persistently black: it's a real blackout, let it through.
        blackSkipCount = 0
        hasShownContent = false
        return false
    }

    /** True if every sampled pixel of [frame] has zero R/G/B (black, any alpha). */
    private fun isAllBlack(frame: MemfdFrame): Boolean {
        val p = frame.pixels
        // Sample with a stride (not every pixel) — enough to tell black from real
        // content without a full scan on the decode thread.
        var i = 0
        while (i < p.size) {
            if (p[i] and 0x00FFFFFF != 0) return false
            i += MEMFD_BLACK_SAMPLE_STRIDE
        }
        return true
    }

    // Debug-only (BuildConfig.DEBUG) stats for the once-per-second X11Stats log
    // assembled in X11SurfaceRenderer. Written from the single-threaded read loop
    // in connect(), read and reset from the render thread via debugSnapshotAndReset().
    private val debugStats = X11DebugStats()
    // Effective present mode for the current session: whether the renderer
    // should try a hardware canvas, read from x11-debug.conf's present= key
    // (debug builds only; release always stays sw).
    @Volatile var debugPresentHw: Boolean = false; private set

    /** Debug-only: atomically snapshots and resets (bytesRead, updates, copyNanos, rxNanos). */
    fun debugSnapshotAndReset(): RfbDebugSnapshot = debugStats.snapshotAndReset()

    private val audio = AudioStreamer()
    private var sessionJob: Job? = null
    // memfd input side-channel: dials QEMU's -vnc for pointer/key while memfd
    // carries only the display. Non-null only while a memfd session is live.
    private var inputJob: Job? = null
    @Volatile private var rfbOut: OutputStream? = null
    @Volatile private var rfbSocket: Socket? = null
    private val memfdInputLock = Any()
    private var memfdInputGeneration = 0L
    @Volatile private var memfdSessionToken = 0L
    @Volatile private var memfdPendingSocket: Socket? = null
    // Route-A memfd frame source; non-null only while a memfd session is live.
    @Volatile private var memfdClient: MemfdClient? = null
    // Direct (memfd) backend only carries the live DESKTOP frame stream; during
    // the firmware/BIOS/boot-menu phase QEMU sends nothing, so the viewer sits
    // black. After a short grace period with no frame we raise a one-line hint
    // ("boot screen needs VNC"), cleared the instant the first real frame lands.
    private val _memfdBootHint = MutableStateFlow(false)
    val memfdBootHint: StateFlow<Boolean> = _memfdBootHint.asStateFlow()
    @Volatile private var memfdGotFrame = false
    private var memfdHintJob: Job? = null
    // Input-channel state for the memfd session (see [MemfdInputState]). Driven
    // by startMemfdInput(); reset to Idle by stopMemfd().
    private val _memfdInputState = MutableStateFlow<MemfdInputState>(MemfdInputState.Idle)
    val memfdInputState: StateFlow<MemfdInputState> = _memfdInputState.asStateFlow()
    // Set once a ZRLE session fails with a protocol/decode error; every later
    // session in this ViewModel's lifetime advertises Raw only.
    @Volatile private var zrleDisabled = false

    // All post-handshake RFB output (pointer, key, SetDesktopSize, and the
    // recurring FramebufferUpdateRequest from the read loop) flows through one
    // serialized writer coroutine on this dispatcher. Pointer/key events only
    // enqueue a tiny command instead of allocating a coroutine per event; the
    // actor writes messages atomically in FIFO order, coalesces consecutive
    // same-button pointer moves, and owns socket close so queued releases always
    // flush first. (The initial handshake/negotiate/first-update writes run
    // directly before Connected, where no concurrent write is possible yet.)
    private val rfbDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1)

    private sealed interface RfbWrite {
        class Raw(val out: OutputStream, val block: (OutputStream) -> Unit) : RfbWrite
        class Pointer(val out: OutputStream, val x: Int, val y: Int, val mask: Int) : RfbWrite
        class Key(val out: OutputStream, val keysym: Int, val down: Boolean) : RfbWrite
        class Strokes(val out: OutputStream, val strokes: List<KeyStroke>) : RfbWrite
        class Paste(val out: OutputStream, val text: String) : RfbWrite
        class Close(val socket: Socket) : RfbWrite
    }

    private val rfbWrites = Channel<RfbWrite>(Channel.UNLIMITED)
    // Owned separately from viewModelScope: onCleared() cancels viewModelScope
    // immediately after disconnect() queues the held-button release + socket
    // close, and the actor must survive long enough to drain those final ops.
    private val rfbWriterScope = CoroutineScope(SupervisorJob() + rfbDispatcher)
    @Volatile private var rfbWriterStarted = false

    private fun ensureRfbWriter() {
        if (rfbWriterStarted) return
        synchronized(rfbWrites) {
            if (rfbWriterStarted) return
            rfbWriterStarted = true
            rfbWriterScope.launch { runRfbWriter() }
        }
    }

    private suspend fun runRfbWriter() {
        val deferred = ArrayDeque<RfbWrite>()
        try {
            while (true) {
                val op = if (deferred.isNotEmpty()) {
                    deferred.removeFirst()
                } else {
                    rfbWrites.receiveCatching().getOrNull() ?: break
                }
                when (op) {
                    is RfbWrite.Raw -> runCatching { op.block(op.out) }
                    is RfbWrite.Pointer -> {
                        var cur: RfbWrite.Pointer = op
                        while (true) {
                            val next = rfbWrites.tryReceive().getOrNull() ?: break
                            if (next is RfbWrite.Pointer && next.mask == cur.mask && next.out === cur.out) {
                                cur = next
                            } else {
                                deferred.addFirst(next)
                                break
                            }
                        }
                        runCatching { VncClient.sendPointer(cur.out, cur.x, cur.y, cur.mask) }
                    }
                    is RfbWrite.Key -> runCatching { VncClient.sendKey(op.out, op.keysym, op.down) }
                    is RfbWrite.Strokes -> {
                        var n = 0
                        for (s in op.strokes) {
                            val ok = runCatching { VncClient.sendKey(op.out, s.keysym, s.down) }.isSuccess
                            if (!ok) break
                            n++
                            if (n < op.strokes.size) {
                                val pause = if (n % KEY_BURST == 0) KEY_BURST_PAUSE_MS else KEY_STROKE_PAUSE_MS
                                // Keep pointer input responsive during typing delays:
                                // process any queued pointer moves, deferring other
                                // command types so keys/close stay ordered.
                                pauseWithPointerDrain(pause, deferred)
                            }
                        }
                    }
                    is RfbWrite.Paste -> runCatching {
                        VncClient.sendCutText(op.out, op.text)
                        VncClient.sendKey(op.out, X11Keysym.Control_L, down = true)
                        VncClient.sendKey(op.out, keysymForCodePoint('v'.code), down = true)
                        VncClient.sendKey(op.out, keysymForCodePoint('v'.code), down = false)
                        VncClient.sendKey(op.out, X11Keysym.Control_L, down = false)
                    }
                    is RfbWrite.Close -> runCatching { op.socket.close() }
                }
            }
        } catch (_: CancellationException) {
            // Writer scope torn down; pending socket closes are handled by the
            // connect() finally / disconnect() fallback paths.
        }
    }

    private suspend fun pauseWithPointerDrain(ms: Long, deferred: ArrayDeque<RfbWrite>) {
        val deadline = System.nanoTime() + ms * 1_000_000L
        while (true) {
            while (true) {
                val next = rfbWrites.tryReceive().getOrNull() ?: break
                if (next is RfbWrite.Pointer) {
                    runCatching { VncClient.sendPointer(next.out, next.x, next.y, next.mask) }
                } else {
                    deferred.addLast(next)
                    break
                }
            }
            val left = deadline - System.nanoTime()
            if (left <= 0L) return
            delay(((left + 999_999L) / 1_000_000L).coerceAtMost(5L))
        }
    }

    /** Submit a blocking RFB write onto the serialized writer (never blocks the caller). */
    private fun submitRfb(block: (OutputStream) -> Unit) {
        val out = rfbOut ?: return
        ensureRfbWriter()
        rfbWrites.trySend(RfbWrite.Raw(out, block))
    }

    /** Queue a socket close behind all previously submitted RFB writes. */
    private fun submitClose(sock: Socket) {
        ensureRfbWriter()
        rfbWrites.trySend(RfbWrite.Close(sock))
    }

    /** Keyboard writes are serialized by the single actor in FIFO order. */
    private fun submitKey(block: (OutputStream) -> Unit) {
        val out = rfbOut ?: return
        ensureRfbWriter()
        rfbWrites.trySend(RfbWrite.Raw(out, block))
    }

    /**
     * Classifies an RFB/socket exception. Deliberately returns a type and not a
     * string: the injected application context is not wrapped by
     * MainActivity.attachBaseContext, so getString here would follow the system
     * locale instead of the in-app language setting. The screen resolves the
     * text with stringResource, which does follow it.
     */
    private fun failureReason(e: Exception): X11Failure? = when (e) {
        is java.net.SocketTimeoutException -> X11Failure.Timeout
        is java.net.ConnectException -> X11Failure.Refused
        is java.io.EOFException -> X11Failure.Closed
        is RfbProtocolException -> X11Failure.Protocol
        is java.net.SocketException -> X11Failure.Dropped
        else -> null
    }

    fun connect() {
        if (sessionJob?.isActive == true) return
        // Stamp this attempt FIRST so a torn-down predecessor waking on its IO
        // thread sees a stale epoch immediately and can't clobber this attempt's
        // Connecting/Connected state.
        val epoch = ++sessionEpoch
        _connection.value = X11ConnectionState.Connecting
        // Route-A memfd backend: when the user picks MEMFD in the X11 settings,
        // swap the RFB/ZRLE path for QEMU's raw-frame stream. Only reachable when
        // QEMU owns the display (Windows / UEFI_DISK); the engine ignores the
        // setting for an Alpine guest, which is seen through its own Xvnc.
        // x11Settings is a StateFlow seeded with X11Settings() (displayBackend=VNC)
        // and filled asynchronously from DataStore, so reading .value on the instant
        // connect() runs races the async fill and can wrongly take the VNC path.
        // Resolve the backend inside a coroutine that awaits the first real emission
        // (timeout fallback keeps VNC usable if DataStore somehow never emits), then
        // dispatch to the matching session — without blocking the caller's thread.
        sessionJob = viewModelScope.launch {
            val persisted = withTimeoutOrNull(2000) {
                settings.x11Settings.first()
            }
            val vmMode = withTimeoutOrNull(2000) { settings.vmMode.first() }
            val bootMode = withTimeoutOrNull(2000) { settings.linuxBootMode.first() }
            val requested = persisted?.displayBackend ?: x11Settings.value.displayBackend
            // The engine's memfd backend only exists for Windows / UEFI_DISK.
            // An Alpine guest is seen through its own Xvnc on 5900, so honouring
            // a stored MEMFD selection here would open a listener on 5902 that
            // nothing ever connects to — the viewer sits on a blank screen while
            // a manual VNC client on 5900 works. Force the RFB path there.
            val neptune = vmMode == VmMode.WINDOWS && withTimeoutOrNull(2000) {
                NeptuneGpuLab.enabled(
                    settings.vmArch.first(), vmMode, settings.qemuGpuMode.first(),
                    settings.qemuNeptuneLab.first(),
                )
            } == true
            val backend = if (neptune || (vmMode == VmMode.LINUX && bootMode == LinuxBootMode.ALPINE)) {
                DisplayBackend.VNC
            } else {
                requested
            }
            connectResolved(backend, epoch)
        }
    }

    /** Manual VNC jump target, for the "address" field in the X11 settings. */
    @Volatile private var addressOverride: InetSocketAddress? = null
    private val _vncAddress = MutableStateFlow("")
    val vncAddress: StateFlow<String> = _vncAddress.asStateFlow()

    /**
     * Monotonic session id, bumped by [connect] for every new attempt. A VNC
     * session's teardown (finally) only resets the shared rfb socket / connection
     * state when it is still the current epoch. Without this, a reconnect
     * (connectToAddress does disconnect() then connect()) races: the old session,
     * cancelled but still parked in a blocking socket read, wakes up AFTER the
     * replacement has opened its socket and nulls the new rfbSocket + flips the
     * UI back to Disconnected — the "press Connect, nothing changes, must reopen
     * the viewer" bug. Incremented on the main thread only.
     */
    @Volatile private var sessionEpoch = 0

    fun connectToAddress(host: String, port: Int) {
        if (port !in 1..65535) return
        val h = host.trim().ifBlank { "127.0.0.1" }
        // createUnresolved does no DNS lookup, so this stays safe on the main
        // thread (the click handler). Resolution happens in connectResolved's
        // Dispatchers.IO session when Socket.connect() actually dials.
        addressOverride = InetSocketAddress.createUnresolved(h, port)
        disconnect()
        connect()
    }

    /** Dispatch to the memfd or RFB session for [backend]. Runs on [viewModelScope]. */
    private fun connectResolved(backend: DisplayBackend, epoch: Int) {
        if (backend == DisplayBackend.MEMFD) {
            connectMemfd()
            return
        }
        sessionJob = viewModelScope.launch(Dispatchers.IO) {
            // Runs at most twice: a ZRLE session that fails with a protocol error
            // is torn down as usual and immediately retried once with Raw on a new
            // socket, without reporting Failed.
            var retryWithRaw: Boolean
            do {
                retryWithRaw = false
                var sessionUsedZrle = false
                val sock = Socket()
                try {
                    rfbSocket = sock
                    // 5900 is the Alpine guest's own Xvnc; a Windows guest has none and is
                    // served by QEMU's built-in -vnc on 5901. Dialing the wrong one
                    // connects to a forwarded port nothing answers on.
                    val vmModeForSession = settings.vmMode.first()
                    val port = X11Constants.vncPortFor(
                        vmModeForSession,
                        settings.linuxBootMode.first(),
                    )
                    val target = addressOverride ?: InetSocketAddress("127.0.0.1", port)
                    _vncAddress.value = "${target.hostString}:${target.port}"
                    sock.connect(target, 2000)
                    val rawInp = sock.getInputStream()
                    // Debug-only (BuildConfig.DEBUG): counts bytes read off the RFB
                    // socket for the X11Stats log; never wrapped in a release build.
                    val counted: InputStream = if (BuildConfig.DEBUG) {
                        CountingInputStream(rawInp) { n -> debugStats.addBytes(n) }
                    } else rawInp
                    // One buffered DataInputStream for the whole session: avoids
                    // a fresh wrapper per FramebufferUpdate and cuts syscalls on
                    // multi-rect/text messages.
                    val inp = DataInputStream(BufferedInputStream(counted, 64 * 1024))
                    val out = sock.getOutputStream()
                    rfbOut = out
                    // Each RFB session is a fresh zlib stream; reset the ZRLE inflater
                    // before the read loop so a reconnect doesn't feed a finished/leftover
                    // inflater (which yields corrupt output or DataFormatException).
                    zrle.reset()

                    // ZRLE is opt-in only (debug build + x11-debug.conf). The
                    // release default is Raw: on-device testing found no
                    // interactive improvement from ZRLE, and Raw keeps the
                    // "no screen corruption" baseline. A ZRLE session that hits
                    // a protocol error falls back to Raw for the rest of the
                    // ViewModel's lifetime (see EncodingPolicy).
                    val wantZrle = if (BuildConfig.DEBUG) {
                        val cfg = X11DebugConfig.read(context)
                        debugPresentHw = cfg.presentHw
                        Log.d("X11Stats", "debug-config encoding=${cfg.encodingName} present=${if (cfg.presentHw) "hw" else "sw"}")
                        cfg.wantZrle
                    } else {
                        false
                    }
                    val encodings = EncodingPolicy.encodingsFor(wantZrle, zrleDisabled)
                    val usesZrle = encodings === VncClient.ZRLE_ENCODINGS
                    if (BuildConfig.DEBUG) debugStats.encodingName = if (usesZrle) "zrle" else "raw"

                    VncClient.handshake(inp, out)
                    VncClient.negotiatePixelFormat(out, encodings)
                    sessionUsedZrle = usesZrle
                    if (desiredW > 0) VncClient.requestDesktopSize(out, screenId, desiredW, desiredH)
                    VncClient.requestFramebufferUpdate(out, w = fbW, h = fbH, incremental = false)
                    _connection.value = X11ConnectionState.Connected
                    startFpsTicker()
                    // Audio only exists for the Alpine guest: AudioStreamer dials
                    // the forwarded PulseAudio port, and a Windows guest has no
                    // PulseAudio at all - VNC carries video only. QEMU's own
                    // -audiodev backend sends Windows sound straight to the
                    // phone's speaker instead, so starting the streamer here
                    // would just retry a dead port for the whole session.
                    if (vmModeForSession == VmMode.LINUX) {
                        audio.start(viewModelScope)
                    }
                    var rxT0 = 0L
                    while (isActive) {
                        val upd = VncClient.readFramebufferUpdate(
                            inp, scratch, fbW, zrle,
                            onMessageStart = if (BuildConfig.DEBUG) { { rxT0 = System.nanoTime() } } else null,
                        )
                        if (BuildConfig.DEBUG) {
                            val rxElapsed = System.nanoTime() - rxT0
                            debugStats.recordRx(rxElapsed)
                        }
                        val ns = upd.newSize
                        if (ns != null && (ns.w != fbW || ns.h != fbH)) {
                            val nw = ns.w; val nh = ns.h
                            val fresh = IntArray(nw * nh)
                            // Swap the framebuffer, width, and height, and mark the whole new
                            // frame dirty in the same critical section, so a recomposition
                            // between resize and the next full frame can't read a mismatched
                            // fbW/fbH against the old array, or blit stale damage rects (or a
                            // stale bounding box) against the new size.
                            synchronized(fbLock) { framebuffer = fresh; fbW = nw; fbH = nh; damageTracker.invalidateAll(nw, nh) }
                            scratch = IntArray(nw * nh)
                            _fbSize.value = ns
                            cursor.value = android.graphics.Point(fbW / 2, fbH / 2)
                            // Route through the serialized writer so this full-update
                            // request can't byte-interleave with a concurrent input
                            // write. Capture the just-resized dimensions explicitly.
                            val rw = fbW; val rh = fbH
                            submitRfb { VncClient.requestFramebufferUpdate(it, w = rw, h = rh, incremental = false) }
                            // Skip the rest of this iteration: the old code used
                            // return@let here, which only exited the let lambda and
                            // then fell through to overwrite lastDamage with rects
                            // measured against the OLD geometry (the exact race the
                            // synchronized block above prevents) and fire a spurious
                            // incremental request.
                            continue
                        }
                        val debugT0 = if (BuildConfig.DEBUG) System.nanoTime() else 0L
                        synchronized(fbLock) {
                            // scratch stays the authoritative full image (CopyRect reads
                            // from it), so only the damaged row-ranges need copying into
                            // the framebuffer the renderer reads.
                            for (r in upd.damage) {
                                for (row in 0 until r.h) {
                                    val base = (r.y + row) * fbW + r.x
                                    System.arraycopy(scratch, base, framebuffer, base, r.w)
                                }
                            }
                            damageTracker.add(upd.damage)
                        }
                        if (BuildConfig.DEBUG) {
                            val elapsed = System.nanoTime() - debugT0
                            debugStats.recordUpdate(elapsed)
                        }
                        onFrame?.invoke()
                        // Same serialized path as input writes: queued FIFO behind any
                        // in-flight pointer/key message rather than colliding with it on
                        // the socket. Cadence is unchanged (one request per frame); the
                        // next read() blocks until this flushes and the server responds.
                        submitRfb { VncClient.requestFramebufferUpdate(it, w = fbW, h = fbH, incremental = true) }
                    }
                } catch (e: Exception) {
                    // A user-initiated disconnect() cancels this job and closes the
                    // socket, which surfaces here as a SocketException; that is not a
                    // failure, so only report Failed when the job is still active (a
                    // genuine read/connect error). Cancellation flips isActive false
                    // before the close lands, so the finally falls through to
                    // Disconnected instead.
                    if (isActive && EncodingPolicy.shouldFallBack(e, sessionUsedZrle)) {
                        zrleDisabled = true
                        retryWithRaw = true
                        Log.w("X11ViewModel", "ZRLE session failed with a protocol error, reconnecting with Raw: ${e.message}")
                    } else if (isActive) {
                        // Empty when the exception carries no message (SocketException
                        // and friends often do). The UI hides the detail line rather
                        // than printing a placeholder like "unknown".
                        _connection.value = X11ConnectionState.Failed(failureReason(e))
                    }
                } finally {
                    // Always close THIS session's own socket (session-local). On the
                    // serialized writer, queued AFTER any pending RFB writes (e.g. the
                    // button-up from disconnect()), so a teardown can't tear the socket
                    // down before a final message has flushed.
                    submitClose(sock)
                    // Shared state (rfb socket/out, audio, fps ticker, connection UI)
                    // belongs to the NEWEST session. A session torn down by a reconnect
                    // (connectToAddress = disconnect + connect) wakes here after the
                    // replacement has already started; without the epoch guard it would
                    // null the new rfbSocket, kill its audio/ticker and flip the UI back
                    // to Disconnected — the "press Connect, nothing changes, must reopen
                    // the viewer" bug.
                    if (epoch == sessionEpoch) {
                        rfbOut = null
                        rfbSocket = null
                        audio.stop()
                        stopFpsTicker()
                        if (retryWithRaw) {
                            _connection.value = X11ConnectionState.Connecting
                        } else if (_connection.value !is X11ConnectionState.Failed) {
                            _connection.value = X11ConnectionState.Disconnected
                        }
                    }
                }
            } while (retryWithRaw && isActive)
            // A disconnect() that lands between the fallback decision and the retry
            // cancels the job before the new session starts; settle on Disconnected.
            if (retryWithRaw && epoch == sessionEpoch) {
                _connection.value = X11ConnectionState.Disconnected
            }
        }
    }

    /**
     * Route-A memfd session: listen on [X11Constants.MEMFD_PORT] for QEMU's
     * memfd backend and decode its raw-frame stream into the same framebuffer +
     * damage the renderer already consumes. No RFB handshake, no ZRLE decode —
     * QEMU pushes full frames and we blit. Runs until [disconnect] stops it.
     */
    private fun connectMemfd() {
        _vncAddress.value = "memfd 127.0.0.1:${X11Constants.MEMFD_PORT}"
        stopMemfd()
        val sessionToken = synchronized(memfdInputLock) { ++memfdSessionToken }
        // memfd only carries the guest->app pixel stream (display). Pointer and
        // keyboard input travel the opposite way over a separate RFB socket, so a
        // memfd session still dials QEMU's -vnc for input even though it never
        // requests framebuffer updates (memfd supplies the picture). Without this
        // rfbOut stays null and every sendPointer/sendKey silently drops.
        val inputGeneration = synchronized(memfdInputLock) { ++memfdInputGeneration }
        startMemfdInput(inputGeneration)
        val client = MemfdClient(X11Constants.MEMFD_PORT, onFrame = memfdFrame@{ frame ->
            if (sessionToken != memfdSessionToken) return@memfdFrame
            // MemfdClient's decode thread; marshal framebuffer swap under fbLock.
            synchronized(fbLock) {
                if (frame.frameWidth != fbW || frame.frameHeight != fbH) {
                    fbW = frame.frameWidth
                    fbH = frame.frameHeight
                    _fbSize.value = VncSize(fbW, fbH)
                    cursor.value = android.graphics.Point(fbW / 2, fbH / 2)
                    framebuffer = IntArray(fbW * fbH)
                    // Fresh framebuffer: no prior content to protect, so the
                    // black-flash smoother restarts (a resolution change
                    // legitimately re-blits from black).
                    hasShownContent = false
                    blackSkipCount = 0
                }
                // Swallow a transient frame-wide all-black rect (the single-card
                // ramfb surface invalidating on a menu redraw) so the desktop
                // doesn't visibly blink; the last good frame stays on screen.
                if (shouldDropBlackFlash(frame)) return@memfdFrame
                // Blit just the dirty rectangle into the framebuffer and mark
                // only that region damaged, so a desktop redraw costs a small
                // copy instead of a full-surface one.
                val fb = framebuffer
                var src = 0
                for (r in 0 until frame.h) {
                    System.arraycopy(frame.pixels, src, fb, (frame.y + r) * fbW + frame.x, frame.w)
                    src += frame.w
                }
                damageTracker.add(listOf(VncRect(frame.x, frame.y, frame.w, frame.h)))
            }
            // First real frame: the desktop is up, so retire the boot hint.
            if (!memfdGotFrame) {
                memfdGotFrame = true
                _memfdBootHint.value = false
            }
            onFrame?.invoke()
        }, onError = onError@{ e ->
            if (sessionToken != memfdSessionToken) return@onError
            Log.w("X11ViewModel", "memfd listener error", e)
            stopFpsTicker()
            _memfdBootHint.value = false
            _connection.value = X11ConnectionState.Failed(X11Failure.Dropped)
        })
        memfdClient = client
        client.start()
        // The listener is up as soon as start() binds the port; QEMU dials in
        // when the display backend connects. Optimistically report Connected —
        // frames flowing will drive onFrame, and a listener error reports Failed.
        _connection.value = X11ConnectionState.Connected
        startFpsTicker()
        // Firmware/BIOS/boot-menu phase carries no frames on the Direct path;
        // if none arrive within the grace window, surface the short hint.
        memfdHintJob?.cancel()
        memfdHintJob = viewModelScope.launch {
            kotlinx.coroutines.delay(MEMFD_BOOT_HINT_DELAY_MS)
            if (!memfdGotFrame && _connection.value is X11ConnectionState.Connected) {
                _memfdBootHint.value = true
            }
        }
    }

    /**
     * Dial QEMU's -vnc for a memfd session's pointer/key input. [generation]
     * invalidates stale attempts (a newer memfd session or [stopMemfd] bumps it).
     *
     * Two fixes over the old single-shot dial:
     *  - RETRY: QEMU binds -vnc shortly after process start, so opening the
     *    viewer while the VM is still Starting got ECONNREFUSED once and the
     *    input died for the whole session (silently). Retry with backoff for
     *    ~[MEMFD_INPUT_MAX_ATTEMPTS] x [MEMFD_INPUT_RETRY_DELAY_MS] before
     *    giving up.
     *  - VISIBLE OUTCOME: when the VNC switch is off, buildCommand() never binds
     *    -vnc, so nothing will ever listen — skip the dial and report [Blocked]
     *    instead of dropping input silently. Exhausted retries report [Failed].
     *    Both surface as a hint on the X11 screen.
     */
    private fun startMemfdInput(generation: Long) {
        inputJob = viewModelScope.launch(Dispatchers.IO) {
            // Timeout fallback assumes the switch is ON (its default): if DataStore
            // somehow never emits, the retry loop below still ends in a visible
            // Failed outcome rather than a silent drop.
            val vncOn = withTimeoutOrNull(3000) { settings.vncEnabled.first() } ?: true
            if (!vncOn) {
                setMemfdInputState(generation, MemfdInputState.Blocked)
                return@launch
            }
            var attempt = 0
            while (true) {
                val sock = Socket()
                val stale = synchronized(memfdInputLock) {
                    if (generation != memfdInputGeneration || !isActive) {
                        true
                    } else {
                        memfdPendingSocket = sock
                        false
                    }
                }
                if (stale) {
                    runCatching { sock.close() }
                    return@launch
                }
                setMemfdInputState(generation, MemfdInputState.Connecting)
                try {
                    sock.connect(InetSocketAddress("127.0.0.1", X11Constants.QEMU_VNC_PORT), 3000)
                    val inp = BufferedInputStream(sock.getInputStream(), 4096)
                    val out = sock.getOutputStream()
                    VncClient.handshake(inp, out)
                    VncClient.negotiatePixelFormat(out, VncClient.DEFAULT_ENCODINGS)
                    val published = synchronized(memfdInputLock) {
                        if (generation != memfdInputGeneration || !isActive) {
                            false
                        } else {
                            rfbSocket = sock
                            rfbOut = out
                            if (memfdPendingSocket === sock) memfdPendingSocket = null
                            true
                        }
                    }
                    if (!published) {
                        runCatching { sock.close() }
                        return@launch
                    }
                    setMemfdInputState(generation, MemfdInputState.Ready)
                    return@launch
                } catch (e: Exception) {
                    Log.w("X11ViewModel", "memfd input socket attempt ${attempt + 1} failed", e)
                    runCatching { sock.close() }
                    synchronized(memfdInputLock) {
                        if (memfdPendingSocket === sock) memfdPendingSocket = null
                    }
                    if (generation != memfdInputGeneration || !isActive) return@launch
                    attempt++
                    if (attempt >= MEMFD_INPUT_MAX_ATTEMPTS) {
                        setMemfdInputState(generation, MemfdInputState.Failed)
                        return@launch
                    }
                    delay(MEMFD_INPUT_RETRY_DELAY_MS)
                }
            }
        }
    }

    /**
     * Publish [state] only while [generation] is still the current input session.
     * The generation check alone is sufficient: every cancellation path
     * (stopMemfd / a newer session / retryMemfdInput) bumps the generation first,
     * so a cancelled job can never publish into a stale state.
     */
    private fun setMemfdInputState(generation: Long, state: MemfdInputState) {
        synchronized(memfdInputLock) {
            if (generation == memfdInputGeneration) _memfdInputState.value = state
        }
    }

    /**
     * Re-dial the memfd input channel after a [MemfdInputState.Failed] outcome,
     * WITHOUT tearing down the working memfd display session: a full reconnect
     * would bounce the 5902 listener, and QEMU dials it once per boot, so the
     * picture could die until the VM restarts. Bumping the input generation
     * retires any still-retrying predecessor (it unwinds at its next checkpoint
     * and closes its own socket). No-op outside Failed: the pill (and its
     * button) only exists in that state, and re-dialing a Ready channel could
     * only lose a working input socket.
     */
    fun retryMemfdInput() {
        if (_memfdInputState.value !is MemfdInputState.Failed) return
        val generation = synchronized(memfdInputLock) {
            if (memfdClient == null) return
            ++memfdInputGeneration
        }
        startMemfdInput(generation)
    }

    private fun stopMemfd() {
        val pending: Socket?
        val active: Socket?
        synchronized(memfdInputLock) {
            memfdInputGeneration++
            memfdSessionToken++
            pending = memfdPendingSocket
            memfdPendingSocket = null
            active = rfbSocket
            rfbSocket = null
            rfbOut = null
        }
        inputJob?.cancel()
        inputJob = null
        // Release the input socket (and one still in connect/handshake) so a
        // parked handshake doesn't leak or publish into a newer session. The
        // ACTIVE socket's close is queued on the serialized writer instead of
        // closing on this thread: disconnect() queues a held-button release just
        // before calling stopMemfd(), and a direct close here could land before
        // that queued write flushes, losing the release (the guest X server
        // would keep the button held). Same ordering the VNC path uses.
        active?.let { sock -> submitClose(sock) }
        pending?.let { runCatching { it.close() } }
        memfdClient?.stop()
        memfdClient = null
        memfdHintJob?.cancel()
        memfdHintJob = null
        memfdGotFrame = false
        _memfdBootHint.value = false
        _memfdInputState.value = MemfdInputState.Idle
    }

    @Volatile private var lifecyclePaused = false

    /** Stop socket reads/decodes while the viewer Activity is backgrounded. */
    fun pauseSession() {
        if (lifecyclePaused) return
        lifecyclePaused = true
        disconnectInternal()
    }

    /** Re-establish the session when the viewer returns to the foreground. */
    fun resumeSession() {
        if (!lifecyclePaused) return
        lifecyclePaused = false
        connect()
    }

    fun disconnect() {
        lifecyclePaused = false
        disconnectInternal()
    }

    private fun disconnectInternal() {
        // If a button is still held (e.g. leaving mid-drag-lock), tell the server
        // to release it BEFORE the session/socket is torn down, otherwise the
        // guest X server keeps the button held forever. This button-up is queued
        // on the serialized writer; the socket close (in connect()'s finally) is
        // queued after it, so the up flushes before the socket goes away.
        if (heldButtons != 0) {
            val c = cursor.value
            submitRfb { VncClient.sendPointer(it, c.x, c.y, 0) }
        }
        heldButtons = 0
        sessionJob?.cancel()
        sessionJob = null
        stopMemfd()
        stopFpsTicker()
        // Coroutine cancellation can't interrupt the blocking native socket read
        // in connect()'s read loop, so on an idle desktop (no framebuffer updates
        // arriving to unblock readFully) the read parks forever and the finally
        // that closes the socket, stops audio, and resets state never runs —
        // leaking the socket, its IO thread, and the audio stream on every screen
        // exit. Force-close the socket so the read throws and the finally runs.
        // Queued on the serialized writer AFTER the button-up above so that release
        // still flushes first; this is the same path connect()'s finally uses.
        // onDispose() calls disconnect() while the ViewModel scope is still alive
        // (onCleared runs later), so this executes.
        rfbSocket?.let { sock -> submitClose(sock) }
    }

    @Volatile private var lastViewportW = 0
    @Volatile private var lastViewportH = 0

    fun requestResolution(viewportW: Int, viewportH: Int) {
        lastViewportW = viewportW
        lastViewportH = viewportH
        val s = x11Settings.value
        val t = ResolutionPolicy.target(s, viewportW, viewportH)
        desiredW = t.w; desiredH = t.h
        submitRfb { VncClient.requestDesktopSize(it, screenId, t.w, t.h) }
    }

    fun setResolutionMode(m: ResolutionMode) {
        viewModelScope.launch { settings.setX11ResolutionMode(m.name) }
        val explicit = x11Settings.value.copy(resolutionMode = m)
        reapplyResolution(explicit)
    }

    fun setPreset(p: ResolutionPreset) {
        viewModelScope.launch { settings.setX11Preset(p.name) }
        val explicit = x11Settings.value.copy(resolutionMode = ResolutionMode.PRESET, preset = p)
        reapplyResolution(explicit)
    }

    fun setPresetOrientation(orientation: PresetOrientation) {
        // Direction only has meaning in PRESET mode. The UI may call this right
        // after setResolutionMode(PRESET) but that write is async — x11Settings
        // still reports the old mode here, so reapplyResolution would compute a
        // MATCH target and silently ignore the orientation. Persist + apply
        // PRESET together so the choice always takes effect immediately.
        viewModelScope.launch {
            settings.setX11ResolutionMode(ResolutionMode.PRESET.name)
            settings.setX11PresetOrientation(orientation.name)
        }
        val explicit = x11Settings.value.copy(
            resolutionMode = ResolutionMode.PRESET,
            presetOrientation = orientation,
        )
        reapplyResolution(explicit)
    }

    fun setCustom(w: Int, h: Int) {
        // Clamp to a sane desktop max that also stays within the 16-bit field
        // requestDesktopSize truncates to, so a value entered in the sheet can
        // never wrap (e.g. 70000 -> 4464). Lower bound 1 avoids a 0-sized desktop.
        val cw = w.coerceIn(1, MAX_RESOLUTION)
        val ch = h.coerceIn(1, MAX_RESOLUTION)
        viewModelScope.launch { settings.setX11Custom(cw, ch) }
        val explicit = x11Settings.value.copy(resolutionMode = ResolutionMode.CUSTOM, customW = cw, customH = ch)
        reapplyResolution(explicit)
    }

    fun setRotation(r: RotationLock) {
        viewModelScope.launch { settings.setX11Rotation(r.name) }
    }

    fun setTouchMode(m: TouchMode) {
        viewModelScope.launch { settings.setX11TouchMode(m.name) }
    }

    fun setTrackpadSensitivity(v: Float) {
        viewModelScope.launch { settings.setX11TrackpadSensitivity(v) }
    }

    fun setTrackpadAccel(v: Boolean) {
        viewModelScope.launch { settings.setX11TrackpadAccel(v) }
    }

    fun setShowExtraKeys(v: Boolean) {
        viewModelScope.launch { settings.setX11ShowExtraKeys(v) }
    }

    fun setShowInputBar(v: Boolean) {
        viewModelScope.launch { settings.setX11ShowInputBar(v) }
    }

    fun setShowMouseButtons(v: Boolean) {
        viewModelScope.launch { settings.setX11ShowMouseButtons(v) }
    }

    fun setFullscreenDefault(v: Boolean) {
        viewModelScope.launch { settings.setX11Fullscreen(v) }
    }

    /** Auto-rotate to landscape while fullscreen; restore the rotation-lock
     *  orientation on exit. Pure UI preference (no VM effect). */
    fun setFullscreenAutoRotate(v: Boolean) {
        viewModelScope.launch { settings.setX11FullscreenAutoRotate(v) }
    }

    fun setDpi(v: Int) {
        viewModelScope.launch { settings.setX11Dpi(v) }
    }

    fun setRenderScale(v: Int) {
        viewModelScope.launch { settings.setX11RenderScale(v) }
        val explicit = x11Settings.value.copy(renderScale = v)
        reapplyResolution(explicit)
    }

    fun setFpsLimit(v: Int) {
        viewModelScope.launch { settings.setX11FpsLimit(v) }
    }

    fun setDisplayAspect(v: com.pxkf.qodroid.x11.DisplayAspect) {
        // Aspect mostly changes how the framebuffer is presented (RenderGeometry),
        // but a fixed landscape ratio also switches the guest to a landscape frame
        // (ResolutionPolicy), so re-apply the resolution; AUTO/FILL recompute to
        // the same MATCH target as before (no-op).
        viewModelScope.launch { settings.setX11DisplayAspect(v.name) }
        reapplyResolution(x11Settings.value.copy(displayAspect = v))
    }

    /** Switches the frame source (VNC RFB/ZRLE vs Route-A memfd raw stream).
     *  Superseded by [switchBackend], which persists AND reconnects so the change
     *  is visible immediately rather than only on the next viewer connect. */

    /**
     * Switch the display backend AND reconnect immediately, without leaving the
     * X11 screen. Persists the choice, tears down the live session, and re-runs
     * the connect path so it picks up the newly-persisted backend (connect()
     * resolves the backend from DataStore each time it runs).
     *
     * The boot hint's "switch to VNC" button uses this: the user is staring at a
     * black firmware screen on the Direct (memfd) path and can jump to VNC in
     * one tap instead of exiting X11, flipping the setting, and re-entering.
     */
    fun switchBackend(v: DisplayBackend) {
        viewModelScope.launch {
            settings.setX11DisplayBackend(v.name)
            // Only force a reconnect when a session is live (or mid-connect / in
            // a failed state the user is looking at). On the Disconnected screen
            // just persist the choice — the next manual connect picks it up, and
            // we must not yank a connection the user didn't ask for. When live,
            // disconnect() cancels the session and closes the socket so connect()'s
            // "already active" guard no longer trips, then reconnect on the new
            // backend.
            if (_connection.value !is X11ConnectionState.Disconnected) {
                disconnect()
                connect()
            }
        }
    }

    fun setExtraKeyRows(v: com.pxkf.qodroid.x11.ExtraKeyRows) {
        viewModelScope.launch { settings.setX11ExtraKeyRows(v.name) }
    }

    fun setExtraKeyTranslucent(v: Boolean) {
        viewModelScope.launch { settings.setX11ExtraKeyTranslucent(v) }
    }

    fun setVirtualKeyHaptic(v: Boolean) {
        viewModelScope.launch { settings.setX11VirtualKeyHaptic(v) }
    }

    // ── QEMU VM-state snapshots (savevm/loadvm/delvm via QMP) ──
    private val _snapshotBusy = MutableStateFlow(false)
    val snapshotBusy: StateFlow<Boolean> = _snapshotBusy.asStateFlow()

    private val _vmSnapshots = MutableStateFlow<List<String>>(emptyList())
    val vmSnapshots: StateFlow<List<String>> = _vmSnapshots.asStateFlow()

    /** Reloads the snapshot tag list from the running QEMU. Call when the manager opens. */
    fun refreshVmSnapshots() {
        viewModelScope.launch {
            engine.listVmSnapshots().onSuccess { _vmSnapshots.value = it }
        }
    }

    // ── Frame rate readout (both VNC and memfd paths) ──
    // Counts frames the renderer actually PRESENTED (X11SurfaceRenderer calls
    // [noteFramePresented] after each successful lock/draw/post). The incoming
    // update rate is a different number — the guest repaints less often than
    // the viewer can present, and updates coalesce — so counting updates here
    // made the readout sit well below the chosen cap even when the screen was
    // being updated at the cap. Alive only while connected.
    private val _fps = MutableStateFlow(0)
    val fps: StateFlow<Int> = _fps.asStateFlow()
    // Atomic: incremented from the render thread (noteFramePresented), read-and-
    // reset from the ticker on Main. A plain Long could lose increments under a
    // high frame rate (cosmetic — only the fps readout).
    private val presentedFrames = java.util.concurrent.atomic.AtomicLong()
    private val fpsLock = Any()
    @Volatile private var fpsJob: Job? = null

    /** Called from the render thread after a frame reached the Surface. */
    fun noteFramePresented() {
        presentedFrames.incrementAndGet()
        // Self-healing: the Direct (memfd) path used to leave the readout at 0
        // until the user switched to VNC and back, because the ticker was only
        // started from the session setup. Start it lazily on the first present
        // too, so whichever path delivers the picture also starts the counter.
        //
        // This runs on the render thread, but fpsJob is only otherwise touched
        // from viewModelScope (main); hop over and re-check under fpsLock so a
        // present burst or concurrent session start can't launch two tickers.
        if (fpsJob?.isActive != true) {
            viewModelScope.launch { ensureFpsTicker() }
        }
    }

    private fun ensureFpsTicker() {
        synchronized(fpsLock) {
            if (fpsJob?.isActive != true) startFpsTickerLocked(reset = false)
        }
    }

    private fun startFpsTicker(reset: Boolean = true) {
        synchronized(fpsLock) { startFpsTickerLocked(reset) }
    }

    private fun startFpsTickerLocked(reset: Boolean) {
        fpsJob?.cancel()
        if (reset) {
            presentedFrames.set(0)
            _fps.value = 0
        }
        fpsJob = viewModelScope.launch {
            while (isActive) {
                kotlinx.coroutines.delay(1000)
                _fps.value = presentedFrames.getAndSet(0).toInt()
            }
        }
    }

    private fun stopFpsTicker() {
        synchronized(fpsLock) {
            fpsJob?.cancel()
            fpsJob = null
        }
        _fps.value = 0
    }

    fun saveVmSnapshot(name: String, onResult: (Boolean, String) -> Unit) {
        runVmSnapshot(
            onRun = { engine.saveVmSnapshot(name) },
            okRes = com.pxkf.qodroid.R.string.snapshot_saved,
            failRes = com.pxkf.qodroid.R.string.snapshot_save_failed,
            onResult = onResult,
        )
    }

    fun restoreVmSnapshot(name: String, onResult: (Boolean, String) -> Unit) {
        runVmSnapshot(
            onRun = { engine.loadVmSnapshot(name) },
            okRes = com.pxkf.qodroid.R.string.snapshot_restored,
            failRes = com.pxkf.qodroid.R.string.snapshot_restore_failed,
            onResult = onResult,
        )
    }

    fun deleteVmSnapshot(name: String, onResult: (Boolean, String) -> Unit) {
        runVmSnapshot(
            onRun = { engine.deleteVmSnapshot(name) },
            okRes = com.pxkf.qodroid.R.string.snapshot_deleted,
            failRes = com.pxkf.qodroid.R.string.snapshot_delete_failed,
            onResult = onResult,
        )
    }

    private fun runVmSnapshot(
        onRun: suspend () -> Result<Unit>,
        okRes: Int,
        failRes: Int,
        onResult: (Boolean, String) -> Unit,
    ) {
        if (_snapshotBusy.value) return
        viewModelScope.launch {
            _snapshotBusy.value = true
            val r = onRun()
            refreshVmSnapshots()
            val (ok, msg) = r.fold(
                onSuccess = { true to context.getString(okRes) },
                onFailure = {
                    val raw = it.message ?: "unknown"
                    // QEMU refuses savevm on UEFI VMs because the firmware's pflash
                    // (NVRAM) device isn't snapshot-capable. Translate that opaque
                    // error into an actionable hint pointing at MBR/SeaBIOS.
                    val friendly = if (raw.contains("pflash", ignoreCase = true) ||
                        raw.contains("does not support snapshots", ignoreCase = true)
                    ) {
                        context.getString(com.pxkf.qodroid.R.string.snapshot_uefi_unsupported)
                    } else {
                        context.getString(failRes, raw)
                    }
                    false to friendly
                },
            )
            _snapshotBusy.value = false
            onResult(ok, msg)
        }
    }

    private fun reapplyResolution(explicit: X11Settings) {
        if (lastViewportW <= 0) return
        val t = ResolutionPolicy.target(explicit, lastViewportW, lastViewportH)
        desiredW = t.w; desiredH = t.h
        submitRfb { VncClient.requestDesktopSize(it, screenId, t.w, t.h) }
    }

    fun sendPointer(x: Int, y: Int, buttonMask: Int) {
        submitRfb { VncClient.sendPointer(it, x, y, buttonMask) }
    }

    fun sendKey(keysym: Int, down: Boolean) {
        val out = rfbOut ?: return
        ensureRfbWriter()
        rfbWrites.trySend(RfbWrite.Key(out, keysym, down))
    }

    /**
     * Writes a batch of key strokes as ONE serialized RFB write, paced.
     *
     * Three separate defects made typed text unreliable before:
     *  - limitedParallelism(1) limits concurrency, NOT order, so a shifted
     *    character's Shift-up could overtake its key-down and the guest got the
     *    unshifted glyph — but the real case-killer is QEMU's CapsLock
     *    "correction", fixed by advertising LED state in [VncClient].
     *  - a long text queued thousands of 8-byte key events back to back. The
     *    guest's keyboard queue is ~32 characters deep and this Windows guest
     *    drains it slowly, so everything past the first few dozen characters was
     *    dropped. Events are now paced per stroke, with a longer catch-up pause
     *    every [KEY_BURST] strokes.
     *  - one coroutine per stroke also made the flood unthrottleable; the whole
     *    batch is now a single writer task.
     */
    fun sendKeys(strokes: List<KeyStroke>) {
        if (strokes.isEmpty()) return
        val out = rfbOut ?: return
        // The serialized writer paces the batch by suspending between strokes
        // (never blocking the dispatcher) and drains pointer moves during those
        // pauses, so the picture and cursor keep flowing while typing. Order
        // inside the batch is untouched, so Shift-down/key/Shift-up stays atomic.
        ensureRfbWriter()
        rfbWrites.trySend(RfbWrite.Strokes(out, strokes))
    }

    /**
     * Delivers [text] to the guest by putting it on the guest clipboard
     * (ClientCutText) then synthesising Ctrl+V so it pastes into whatever has
     * focus. This is the reliable path for non-ASCII text (Chinese, emoji, any
     * IME composition): the per-key Unicode-keysym route is dropped by QEMU's
     * VNC keymap, so typed CJK never lands — a clipboard transfer carries the
     * whole string verbatim. All four writes go through the serial RFB queue so
     * the clipboard content is set BEFORE the Ctrl+V arrives.
     */
    fun pasteText(text: String) {
        if (text.isEmpty()) return
        val out = rfbOut ?: return
        ensureRfbWriter()
        rfbWrites.trySend(RfbWrite.Paste(out, text))
    }

    @Volatile private var heldButtons = 0

    fun moveTo(x: Int, y: Int) {
        cursor.value = android.graphics.Point(x.coerceIn(0, fbW - 1), y.coerceIn(0, fbH - 1))
        sendPointer(cursor.value.x, cursor.value.y, heldButtons)
    }

    fun press(button: Int) {
        heldButtons = heldButtons or button
        sendPointer(cursor.value.x, cursor.value.y, heldButtons)
    }

    fun release(button: Int) {
        heldButtons = heldButtons and button.inv()
        sendPointer(cursor.value.x, cursor.value.y, heldButtons)
    }

    fun click(button: Int) { press(button); release(button) }
    /** Physical-mouse update: absolute position + the full button mask in one event.
     *  Mouse is authoritative for the button mask (mask=0 on release must clear bits).
     *  A simultaneous touch drag-lock + physical mouse is a rare mixed-input edge left
     *  as-is; OR-ing the mask here would make mouse buttons un-releasable. */
    fun mouseUpdate(x: Int, y: Int, mask: Int) {
        val nx = x.coerceIn(0, fbW - 1); val ny = y.coerceIn(0, fbH - 1)
        cursor.value = android.graphics.Point(nx, ny)
        heldButtons = mask
        sendPointer(nx, ny, heldButtons)
    }

    fun scroll(up: Boolean, ticks: Int = 1) {
        val b = if (up) VncClient.BTN_WHEEL_UP else VncClient.BTN_WHEEL_DOWN
        repeat(ticks) {
            sendPointer(cursor.value.x, cursor.value.y, heldButtons or b)
            sendPointer(cursor.value.x, cursor.value.y, heldButtons)
        }
    }

    override fun onCleared() {
        disconnect()
        // Close the queue so the serial writer drains the queued button release
        // and socket close, then exits. Its scope is independent of
        // viewModelScope, which super.onCleared() cancels below.
        rfbWrites.close()
        super.onCleared()
    }

    private companion object {
        // Sane desktop ceiling; also <= 0xFFFF so a custom value never wraps the
        // 16-bit width/height fields of the SetDesktopSize wire message.
        const val MAX_RESOLUTION = 7680
        /** Key strokes (down/up pairs) per burst before a longer drain pause. */
        const val KEY_BURST = 16
        /** Delay between key strokes: this guest drops events if they arrive
         *  faster than it polls the emulated keyboard. */
        const val KEY_STROKE_PAUSE_MS = 20L
        /** Catch-up pause every [KEY_BURST] strokes. */
        const val KEY_BURST_PAUSE_MS = 150L
        // Grace window before the Direct (memfd) backend admits it is not getting
        // frames (firmware/BIOS/boot phase) and shows the "use VNC" hint. Long
        // enough to cover the full-frame push on connect, short enough to help
        // during a slow boot.
        const val MEMFD_BOOT_HINT_DELAY_MS = 6_000L
        // Fullscreen black-frame smoother (see blackSkipCount). How many
        // consecutive frame-wide all-black rects to drop before believing the
        // screen is genuinely black. A menu-redraw flash is a short burst
        // (well under this), so it is swallowed entirely; a real shutdown /
        // screensaver keeps pushing black and gets through after this many.
        const val MEMFD_BLACK_SKIP_MAX = 12
        // Sample stride when testing a frame-wide rect for all-black (check
        // every Nth pixel). Full scan of a 4K rect is wasteful on the decode
        // thread; a stride sample is plenty to tell black from real content.
        const val MEMFD_BLACK_SAMPLE_STRIDE = 97
        // MEMFD input channel retry: QEMU binds its -vnc display shortly after
        // process start, so a viewer opened while the VM is still Starting gets
        // ECONNREFUSED on the first dial. Retry for ~30s before reporting a
        // visible failure instead of silently dropping input forever.
        const val MEMFD_INPUT_MAX_ATTEMPTS = 20
        const val MEMFD_INPUT_RETRY_DELAY_MS = 1500L
    }
}

/**
 * Debug-only (BuildConfig.DEBUG) stats for the once-per-second X11Stats log
 * assembled in X11SurfaceRenderer: bytes read off the RFB socket, framebuffer
 * updates applied, time spent copying damaged rows + updating the damage
 * tracker, and time from a FramebufferUpdate message's first byte to its
 * full decode (rx = transfer + decode). Written from the single-threaded
 * read loop in [X11ViewModel.connect], read and reset from the render thread
 * via [snapshotAndReset]; [lock] only guards this snapshot, never fbLock.
 */
private class X11DebugStats {
    private val lock = Any()
    private var bytes = 0L
    private var updates = 0L
    private var copyNanos = 0L
    private var rxNanos = 0L
    // Effective encoding for the current session (set at each session start from
    // x11-debug.conf and the Raw fallback, debug builds only); read cross-thread
    // by the renderer.
    @Volatile var encodingName = "raw"

    fun addBytes(n: Int) {
        synchronized(lock) { bytes += n }
    }

    fun recordRx(elapsedNanos: Long) {
        synchronized(lock) { rxNanos += elapsedNanos }
    }

    fun recordUpdate(copyElapsedNanos: Long) {
        synchronized(lock) {
            updates++
            copyNanos += copyElapsedNanos
        }
    }

    fun snapshotAndReset(): RfbDebugSnapshot = synchronized(lock) {
        val s = RfbDebugSnapshot(bytes, updates, copyNanos, rxNanos, encodingName)
        bytes = 0L; updates = 0L; copyNanos = 0L; rxNanos = 0L
        s
    }
}

/**
 * Debug-only (BuildConfig.DEBUG) reader for `filesDir/x11-debug.conf`: lets a
 * developer flip the advertised SetEncodings list and the present mode
 * without a rebuild. Read once per connect(), only when BuildConfig.DEBUG;
 * release builds never call [read]. Format is `key=value` lines; a
 * missing/unreadable file or an unrecognized value falls back to the default
 * for that key.
 */
private object X11DebugConfig {
    class Config(val wantZrle: Boolean, val encodingName: String, val presentHw: Boolean)

    fun read(context: Context): Config {
        var encodingName = "raw"
        var presentName = "sw"
        runCatching {
            val f = File(context.filesDir, "x11-debug.conf")
            if (f.isFile) {
                f.forEachLine { line ->
                    val parts = line.split("=", limit = 2)
                    if (parts.size == 2) {
                        when (parts[0].trim()) {
                            "encoding" -> encodingName = parts[1].trim()
                            "present" -> presentName = parts[1].trim()
                        }
                    }
                }
            }
        }
        val zrle = encodingName == "zrle"
        return Config(
            wantZrle = zrle,
            encodingName = if (zrle) "zrle" else "raw",
            presentHw = presentName == "hw",
        )
    }
}

/**
 * Debug-only (BuildConfig.DEBUG) counting wrapper around the RFB socket's
 * InputStream, feeding [X11ViewModel.debugSnapshotAndReset] for the
 * once-per-second X11Stats log. Never constructed in a release build.
 */
private class CountingInputStream(inp: InputStream, private val onBytes: (Int) -> Unit) : FilterInputStream(inp) {
    override fun read(): Int {
        val b = super.read()
        if (b >= 0) onBytes(1)
        return b
    }
    override fun read(b: ByteArray, off: Int, len: Int): Int {
        val n = super.read(b, off, len)
        if (n > 0) onBytes(n)
        return n
    }
}
