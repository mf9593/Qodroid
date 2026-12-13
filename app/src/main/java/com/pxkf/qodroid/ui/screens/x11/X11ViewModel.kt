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
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import com.pxkf.qodroid.engine.LinuxBootMode
import com.pxkf.qodroid.engine.VmMode
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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
    // Set once a ZRLE session fails with a protocol/decode error; every later
    // session in this ViewModel's lifetime advertises Raw only.
    @Volatile private var zrleDisabled = false

    // All post-handshake RFB output (pointer, key, SetDesktopSize, and the
    // recurring FramebufferUpdateRequest from the read loop) flows through this
    // single-parallelism dispatcher. limitedParallelism(1) runs each launched
    // body one-at-a-time in dispatch (submission) order; because each body is a
    // non-suspending blocking write+flush, every RFB message is written
    // atomically and messages keep submission order (key-down before key-up,
    // press before release). Without this, writes on the multi-thread IO pool
    // and the read coroutine interleaved at byte granularity, desyncing the
    // VNC server. (The initial handshake/negotiate/first-update writes run
    // directly before Connected, where no concurrent write is possible yet.)
    private val rfbDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1)

    /** Submit a blocking RFB write onto the serialized writer (never blocks the caller). */
    private fun submitRfb(block: (OutputStream) -> Unit) {
        val out = rfbOut ?: return
        viewModelScope.launch(rfbDispatcher) { runCatching { block(out) } }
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
            val backend = if (vmMode == VmMode.LINUX && bootMode == LinuxBootMode.ALPINE) {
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
                    val inp: InputStream = if (BuildConfig.DEBUG) {
                        CountingInputStream(rawInp) { n -> debugStats.addBytes(n) }
                    } else rawInp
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
                        frameCount++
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
                    viewModelScope.launch(rfbDispatcher) { runCatching { sock.close() } }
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
        // memfd only carries the guest->app pixel stream (display). Pointer and
        // keyboard input travel the opposite way over a separate RFB socket, so a
        // memfd session still dials QEMU's -vnc for input even though it never
        // requests framebuffer updates (memfd supplies the picture). Without this
        // rfbOut stays null and every sendPointer/sendKey silently drops.
        inputJob = viewModelScope.launch(Dispatchers.IO) {
            val sock = Socket()
            try {
                sock.connect(InetSocketAddress("127.0.0.1", X11Constants.QEMU_VNC_PORT), 3000)
                val inp = sock.getInputStream()
                val out = sock.getOutputStream()
                VncClient.handshake(inp, out)
                VncClient.negotiatePixelFormat(out, VncClient.DEFAULT_ENCODINGS)
                rfbSocket = sock
                rfbOut = out
            } catch (e: Exception) {
                Log.w("X11ViewModel", "memfd input socket failed", e)
                runCatching { sock.close() }
            }
        }
        val client = MemfdClient(X11Constants.MEMFD_PORT, onFrame = memfdFrame@{ frame ->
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
            frameCount++
            // First real frame: the desktop is up, so retire the boot hint.
            if (!memfdGotFrame) {
                memfdGotFrame = true
                _memfdBootHint.value = false
            }
            onFrame?.invoke()
        }, onError = { e ->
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

    private fun stopMemfd() {
        inputJob?.cancel()
        inputJob = null
        // Release the input socket so a parked handshake/connect doesn't leak it.
        rfbSocket?.let { sock -> runCatching { sock.close() } }
        rfbSocket = null
        rfbOut = null
        memfdClient?.stop()
        memfdClient = null
        memfdHintJob?.cancel()
        memfdHintJob = null
        memfdGotFrame = false
        _memfdBootHint.value = false
    }

    fun disconnect() {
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
        rfbSocket?.let { sock -> viewModelScope.launch(rfbDispatcher) { runCatching { sock.close() } } }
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
    // onFrame (below) increments a counter on whatever thread delivered the
    // frame; a once-per-second ticker samples it into [_fps]. Alive only while
    // connected so an idle desktop costs nothing.
    private val _fps = MutableStateFlow(0)
    val fps: StateFlow<Int> = _fps.asStateFlow()
    @Volatile private var frameCount = 0L
    private var fpsJob: Job? = null

    private fun startFpsTicker() {
        stopFpsTicker()
        frameCount = 0
        _fps.value = 0
        fpsJob = viewModelScope.launch {
            while (isActive) {
                kotlinx.coroutines.delay(1000)
                _fps.value = frameCount.toInt()
                frameCount = 0
            }
        }
    }

    private fun stopFpsTicker() {
        fpsJob?.cancel()
        fpsJob = null
        _fps.value = 0
    }

    fun saveVmSnapshot(name: String, onResult: (Boolean, String) -> Unit) {
        runVmSnapshot(
            onRun = { engine.saveVmSnapshot(name) },
            onResult = onResult,
        )
    }

    fun restoreVmSnapshot(name: String, onResult: (Boolean, String) -> Unit) {
        runVmSnapshot(
            onRun = { engine.loadVmSnapshot(name) },
            onResult = onResult,
        )
    }

    fun deleteVmSnapshot(name: String, onResult: (Boolean, String) -> Unit) {
        runVmSnapshot(
            onRun = { engine.deleteVmSnapshot(name) },
            onResult = onResult,
        )
    }

    private fun runVmSnapshot(
        onRun: suspend () -> Result<Unit>,
        onResult: (Boolean, String) -> Unit,
    ) {
        if (_snapshotBusy.value) return
        viewModelScope.launch {
            _snapshotBusy.value = true
            val r = onRun()
            refreshVmSnapshots()
            val (ok, msg) = r.fold(
                onSuccess = { true to context.getString(com.pxkf.qodroid.R.string.snapshot_saved) },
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
                        context.getString(com.pxkf.qodroid.R.string.snapshot_save_failed, raw)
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
        submitRfb { VncClient.sendKey(it, keysym, down) }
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
        submitRfb { out ->
            VncClient.sendCutText(out, text)
            VncClient.sendKey(out, X11Keysym.Control_L, down = true)
            VncClient.sendKey(out, keysymForCodePoint('v'.code), down = true)
            VncClient.sendKey(out, keysymForCodePoint('v'.code), down = false)
            VncClient.sendKey(out, X11Keysym.Control_L, down = false)
        }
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
        super.onCleared()
    }

    private companion object {
        // Sane desktop ceiling; also <= 0xFFFF so a custom value never wraps the
        // 16-bit width/height fields of the SetDesktopSize wire message.
        const val MAX_RESOLUTION = 7680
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
