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
import java.net.InetSocketAddress
import java.net.Socket
import javax.inject.Inject

/** One port check result; [ok] null while running. */
data class PortCheckUi(
    val running: Boolean = false,
    val port: Int = 0,
    val guest: Boolean = false,
    val ok: Boolean? = null,
    /** No guest→host mapping exists, so a guest check cannot be attempted. */
    val noMapping: Boolean = false,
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

    /**
     * Re-probes every system listener and user rule on the host side. Called
     * whenever the page opens, the VM state changes, or the rule list changes.
     * Probe in small parallel batches so a large rule table doesn't serialize
     * 250 ms timeouts.
     */
    fun refreshStatuses() {
        val currentRules = rules.value
        viewModelScope.launch {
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
     * Checks a port. Host mode dials 127.0.0.1:[port] directly (listener
     * present). Guest mode maps the guest port through the active rule set
     * (plus the implicit SSH/X11/audio forwards) and dials the host side, so it
     * verifies the whole forward chain rather than just the guest process.
     */
    fun checkPort(port: Int, guest: Boolean) {
        if (port !in 1..65535 || _check.value.running) return
        _check.value = PortCheckUi(running = true, port = port, guest = guest)
        viewModelScope.launch {
            val hostPort = if (guest) guestToHostPort(port) else port
            if (hostPort == null) {
                _check.value = PortCheckUi(port = port, guest = guest, noMapping = true)
                return@launch
            }
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    Socket().use { s -> s.connect(InetSocketAddress("127.0.0.1", hostPort), 800) }
                    true
                }.getOrDefault(false)
            }
            _check.value = PortCheckUi(port = port, guest = guest, ok = ok)
        }
    }

    private fun guestToHostPort(guestPort: Int): Int? {
        // Explicit user rule wins (hostPort is what the phone dials).
        rules.value.firstOrNull { it.guestPort == guestPort }?.let { return it.hostPort }
        return when (guestPort) {
            22 -> 9922
            5900 -> 5900
            4713 -> 4713
            5901 -> 5901
            else -> null
        }
    }
}
