/*
 * Qodroid - Rootless Podman for Android
 * Copyright (C) 2024-2026 Podroid contributors
 */
package com.pxkf.qodroid.ui.screens.portforward

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pxkf.qodroid.data.repository.AddRuleResult
import com.pxkf.qodroid.data.repository.PortForwardRepository
import com.pxkf.qodroid.data.repository.PortForwardRule
import com.pxkf.qodroid.data.repository.SettingsRepository
import com.pxkf.qodroid.engine.EngineHolder
import com.pxkf.qodroid.engine.VmState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.BindException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import javax.inject.Inject

/**
 * Outcome of a host-side availability probe. Unlike guest reachability (can we
 * connect through the forward chain?), a host port is best answered by trying
 * to *bind* it: bind succeeds only when nothing holds the port, and fails with
 * EADDRINUSE when something does. A plain TCP connect cannot tell "free" from
 * "occupied by something that refuses connections".
 */
enum class Availability { FREE, OCCUPIED, UNREACHABLE }

/** One port check result; [ok] null while running. */
data class PortCheckUi(
    val running: Boolean = false,
    val port: Int = 0,
    val guest: Boolean = false,
    val ok: Boolean? = null,
    /** No guest→host mapping exists, so a guest check cannot be attempted. */
    val noMapping: Boolean = false,
    /** Guest mode with more than one host port mapped to that guest port. */
    val multipleMappings: Boolean = false,
    /**
     * Set only for a host-side check: FREE / OCCUPIED from a bind probe, or
     * UNREACHABLE when bind was refused for a non-occupancy reason (permissions,
     * loopback restrictions). Kept separate from [ok] so guest reachability and
     * host availability don't collide in the UI.
     */
    val availability: Availability? = null,
)

/**
 * Editable port-forwarding page: user rules plus the implicit system ports.
 * Edits go through PortForwardRepository, whose flow EngineHolder diffs into
 * the running engine (QEMU hostfwd / AVF vsock forwarders), so the same rules
 * apply to Windows, Alpine and UEFI guests.
 */
@HiltViewModel
class PortForwardViewModel @Inject constructor(
    private val portForwardRepository: PortForwardRepository,
    private val settingsRepository: SettingsRepository,
    engine: EngineHolder,
) : ViewModel() {

    val rules: StateFlow<List<PortForwardRule>> = portForwardRepository.rules
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val vmState: StateFlow<VmState> = engine.state

    val sshEnabled: StateFlow<Boolean> = settingsRepository.sshEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    private val _check = MutableStateFlow(PortCheckUi())
    val check: StateFlow<PortCheckUi> = _check.asStateFlow()

    /** Reachability keyed by "system:<port>" or "<proto>:<hostPort>". */
    private val _statuses = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val statuses: StateFlow<Map<String, Boolean>> = _statuses.asStateFlow()

    /** True while a status sweep is in flight, so the rows can say so. */
    private val _probing = MutableStateFlow(false)
    val probing: StateFlow<Boolean> = _probing.asStateFlow()

    /**
     * The in-flight sweep. A rule edit or a VM state change starts a new one;
     * the old one is cancelled, or a slow 250 ms-per-port batch that began
     * before the edit could land last and leave the list showing statuses for
     * rules that no longer exist.
     */
    private var statusJob: Job? = null

    /**
     * Re-probes every system listener and user rule on the host side. Called
     * whenever the page opens, the VM state changes, or the rule list changes.
     * Probe in small parallel batches so a large rule table doesn't serialize
     * 250 ms timeouts.
     */
    fun refreshStatuses() {
        statusJob?.cancel()
        statusJob = viewModelScope.launch {
            _probing.value = true
            // Read the list INSIDE the coroutine: by the time it starts the
            // flow may already hold the newer rules (see statusJob above).
            val currentRules = rules.value
            val targets = buildList {
                listOf(
                    com.pxkf.qodroid.service.PodroidService.SSH_HOST_PORT,
                    com.pxkf.qodroid.x11.X11Constants.VNC_PORT,
                    com.pxkf.qodroid.x11.X11Constants.QEMU_VNC_PORT,
                    com.pxkf.qodroid.x11.X11Constants.AUDIO_PORT,
                ).forEach { add("system:$it" to it) }
                currentRules.forEach { add("${it.protocol}:${it.hostPort}" to it.hostPort) }
            }
            val result = mutableMapOf<String, Boolean>()
            targets.chunked(32).forEach { chunk ->
                val batch = coroutineScope {
                    chunk.map { (key, port) ->
                        async(Dispatchers.IO) { key to canConnect(port) }
                    }.awaitAll()
                }
                result.putAll(batch)
            }
            _statuses.value = result
            _probing.value = false
        }
    }

    private fun canConnect(port: Int): Boolean = runCatching {
        Socket().use { socket ->
            socket.connect(InetSocketAddress("127.0.0.1", port), 250)
        }
        true
    }.getOrDefault(false)

    suspend fun addRule(hostPort: Int, guestPort: Int, protocol: String, note: String): AddRuleResult =
        portForwardRepository.addRule(
            PortForwardRule(hostPort, guestPort, protocol, note = note.trim())
        )

    suspend fun updateRule(
        old: PortForwardRule,
        hostPort: Int,
        guestPort: Int,
        protocol: String,
        note: String,
    ): AddRuleResult =
        portForwardRepository.updateRule(
            old,
            PortForwardRule(hostPort, guestPort, protocol, note = note.trim()),
        )

    suspend fun removeRule(rule: PortForwardRule) = portForwardRepository.removeRule(rule)

    suspend fun clearRules() { portForwardRepository.clearRules() }

    /**
     * Checks a port. Both modes lead with a **bind probe** on the host-side port
     * (the port itself in host mode, the mapped host port in guest mode) to
     * answer the user's actual question — "is this port free or already taken?".
     * Binding succeeds only when nothing holds it (FREE) and fails with
     * EADDRINUSE when something does (OCCUPIED); a TCP connect can't make that
     * distinction, since a port held by a process that refuses connections reads
     * the same as a free one.
     *
     * On top of availability, a guest check additionally dials the mapped host
     * port to verify the whole forward chain is reachable (guest service up, rule
     * mapped, QEMU hostfwd listening). That's reported via [PortCheckUi.ok]. A
     * guest port with no mapping is still availability-checked (so the user
     * learns free vs taken) and the missing forward is surfaced as a hint rather
     * than replacing the answer.
     *
     * When the VM is running, our *own* forwards hold their host ports, so a
     * rule's host port correctly reports OCCUPIED — that's the forward working,
     * not a conflict.
     */
    /** Drops a stale result when the input or the host/guest chip changes. */
    fun clearCheck() {
        if (!_check.value.running) _check.value = PortCheckUi()
    }

    fun checkPort(port: Int, guest: Boolean) {
        if (port !in 1..65535 || _check.value.running) return
        _check.value = PortCheckUi(running = true, port = port, guest = guest)
        viewModelScope.launch {
            // A guest port can have several host ports mapped to it. Probing
            // only the first one reported "unreachable" whenever that particular
            // mapping was down while another worked, so dial every mapping and
            // accept any success.
            val mappedHosts = if (guest) guestToHostPorts(port) else emptyList()
            val availability = probeHostAvailability(mappedHosts.firstOrNull() ?: port)
            val chainOk = if (guest && mappedHosts.isNotEmpty()) {
                withContext(Dispatchers.IO) {
                    mappedHosts.any { hostPort ->
                        runCatching {
                            Socket().use { s ->
                                s.connect(InetSocketAddress("127.0.0.1", hostPort), 800)
                            }
                            true
                        }.getOrDefault(false)
                    }
                }
            } else null
            _check.value = PortCheckUi(
                port = port,
                guest = guest,
                availability = availability,
                ok = chainOk,
                noMapping = guest && mappedHosts.isEmpty(),
                multipleMappings = guest && mappedHosts.size > 1,
            )
        }
    }

    /**
     * Tries to bind [port] on the loopback the forwards use and immediately
     * releases it. Bind success = the port is free; BindException = something
     * already holds it. Any other failure (security manager, odd bind error)
     * reports UNREACHABLE rather than guessing free/occupied.
     */
    private fun probeHostAvailability(port: Int): Availability = runCatching {
        ServerSocket().use { s ->
            // SO_REUSEADDR would let us bind a port in TIME_WAIT and misreport a
            // just-closed listener as free, so leave it off for a strict probe.
            s.bind(InetSocketAddress("127.0.0.1", port))
            Availability.FREE
        }
    }.getOrElse { e ->
        if (e is BindException) Availability.OCCUPIED else Availability.UNREACHABLE
    }

    /**
     * Every host port that reaches [guestPort]: explicit user rules first
     * (hostPort is what the phone dials), then the implicit system forwards.
     * Multiple rules may map to the same guest port; the caller probes all.
     */
    private fun guestToHostPorts(guestPort: Int): List<Int> {
        val out = rules.value.filter { it.guestPort == guestPort }.map { it.hostPort }.toMutableList()
        val system = when (guestPort) {
            22 -> 9922
            5900 -> 5900
            4713 -> 4713
            5901 -> 5901
            else -> null
        }
        if (system != null && system !in out) out.add(system)
        return out
    }
}
