package com.pxkf.qodroid.engine

import android.util.Log
import com.pxkf.qodroid.x11.X11Constants
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Live state of the VNC display path.
 *
 * [Listening] is deliberately not "the VM is running": the two come apart
 * constantly. QEMU opens the VNC socket the instant it is constructed, long
 * before a Windows guest has produced a frame, and with the switch off there is
 * no socket at all even though the VM is fine. Reporting one bit for both is
 * what made this unanswerable from the UI before.
 */
sealed interface VncStatus {
    /** The switch is off, or the mode in use has no VNC server to report on. */
    data object Off : VncStatus

    /** Wanted, VM starting — QEMU has not opened the socket yet. */
    data object Waiting : VncStatus

    /** Socket accepts connections. A guest may still be minutes from any pixels. */
    data class Listening(val port: Int) : VncStatus

    /** Wanted and the VM should be up, but the socket never appeared. */
    data class Failed(val reason: String) : VncStatus
}

/**
 * Watches whether a VNC server is actually reachable, so "the display is on"
 * is a fact rather than a hope.
 *
 * This is deliberately a TCP connect probe and not a full RFB handshake: the
 * VncClient already reports protocol failures, and a connect is enough to tell
 * the two states that actually confuse — server absent versus server up but
 * idle. It also keeps working for the guest-Xvnc port on the Linux path, where
 * 5900 only answers once x11vnc inside the VM has started, which is the same
 * question this class exists to answer.
 *
 * Loopback only, short timeout, one probe at a time: this is a status light,
 * not a heartbeat, and it must not keep the device awake.
 */
@Singleton
class VncStatusMonitor @Inject constructor() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _status = MutableStateFlow<VncStatus>(VncStatus.Off)
    val status: StateFlow<VncStatus> = _status.asStateFlow()

    private var job: Job? = null
    private var generation = 0L

    /**
     * Point the monitor at a port, or switch it off. Call on every VM state
     * change and on every settings change; passing null for [port] is how
     * "switched off" is expressed.
     */
    @Synchronized
    fun watch(port: Int?) {
        val gen = ++generation
        job?.cancel()
        job = null
        if (port == null) {
            if (_status.value != VncStatus.Off) {
                Log.i(TAG, "VNC monitor: disabled")
                _status.value = VncStatus.Off
            }
            return
        }
        _status.value = VncStatus.Waiting
        job = scope.launch {
            // Per-session clock: reusing the previous session's timestamp made a
            // same-port restart fail immediately instead of waiting the grace
            // period again.
            val startedAt = System.currentTimeMillis()
            while (isActive) {
                val open = withContext(Dispatchers.IO) { probe(port) }
                if (gen != generation) return@launch
                val elapsedPolls = ((System.currentTimeMillis() - startedAt) / POLL_MS).toInt()
                val next = when {
                    open -> VncStatus.Listening(port)
                    // Only escalate to Failed after a grace period: the VM has
                    // to finish starting before QEMU binds the socket, and the
                    // Linux guest additionally has to boot x11vnc inside it.
                    elapsedPolls >= FAILED_AFTER_POLLS -> VncStatus.Failed(
                        "no VNC server on 127.0.0.1:$port after ${FAILED_AFTER_POLLS * POLL_MS / 1000}s " +
                            "— the emulator may not have been built with VNC support"
                    )
                    else -> VncStatus.Waiting
                }
                if (gen != generation) return@launch
                if (next != _status.value) {
                    if (next is VncStatus.Listening) {
                        Log.i(TAG, "VNC monitor: 127.0.0.1:${next.port} is accepting connections")
                    } else if (next is VncStatus.Failed) {
                        Log.w(TAG, "VNC monitor: ${next.reason}")
                    }
                    _status.value = next
                }
                // Probing is only needed to catch the transition Waiting→Listening
                // (and the rare Listening→gone drop). Once the server is up the
                // state is stable, so a 2s heartbeat would just re-connect to
                // QEMU's VNC for no reason forever — back off to a slow one.
                delay(if (next is VncStatus.Listening) LISTENING_POLL_MS else POLL_MS)
            }
        }
    }

    private fun probe(port: Int): Boolean = try {
        Socket().use {
            it.connect(InetSocketAddress("127.0.0.1", port), PROBE_TIMEOUT_MS)
            true
        }
    } catch (e: Exception) {
        false
    }

    companion object {
        private const val TAG = "VncStatusMonitor"
        private const val POLL_MS = 2000L
        /** Slow heartbeat once the server is already Listening. */
        private const val LISTENING_POLL_MS = 20_000L
        private const val PROBE_TIMEOUT_MS = 400
        private const val FAILED_AFTER_POLLS = 15 // ~30s of a VM that is up

        /**
         * The port worth watching for a given state, or null when nothing should
         * be reported. The USER mode uses QEMU's own VNC server for the display.
         */
        /**
         * Port the status light should probe for a given VM mode / boot mode /
         * switch / state, or null when there is no VNC server to expect ("off").
         *
         * Covers BOTH VNC paths this class documents:
         *  - the guest's own Xvnc on the Linux+Alpine (direct-kernel) path (5900),
         *    which only answers once x11vnc comes up inside the guest, and
         *  - QEMU's own framebuffer VNC server (5901) for Windows and any
         *    UEFI-disk boot, which binds as soon as QEMU starts.
         *
         * Returning null for a non-Running VM (or VNC switched off) is how "no
         * server should exist yet" is expressed. [vncPortFor] owns the actual
         * port choice so it can't drift from the viewer's own dialling logic.
         */
        fun portFor(
            mode: VmMode,
            linuxBootMode: LinuxBootMode,
            vncEnabled: Boolean,
            vmState: VmState,
        ): Int? {
            if (!vncEnabled) return null
            if (vmState !is VmState.Running) return null
            return X11Constants.vncPortFor(mode, linuxBootMode)
        }
    }
}