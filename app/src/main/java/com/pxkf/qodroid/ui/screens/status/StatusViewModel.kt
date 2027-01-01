package com.pxkf.qodroid.ui.screens.status

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pxkf.qodroid.data.repository.PortForwardRepository
import com.pxkf.qodroid.data.repository.SettingsRepository
import com.pxkf.qodroid.engine.EngineHolder
import com.pxkf.qodroid.engine.EngineSelection
import com.pxkf.qodroid.engine.VmState
import com.pxkf.qodroid.util.Bottleneck
import com.pxkf.qodroid.util.CpuTemperatureReader
import com.pxkf.qodroid.util.DiagnosticsSample
import com.pxkf.qodroid.util.HostMetrics
import com.pxkf.qodroid.util.HostMetricsSnapshot
import com.pxkf.qodroid.util.NetworkUtils
import com.pxkf.qodroid.util.PerformanceDiagnostics
import com.pxkf.qodroid.util.UptimeFormatter
import com.pxkf.qodroid.util.VmLoadSampler
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

data class StatusUiState(
    val vmState: VmState = VmState.Idle,
    val backendId: String = "qemu",
    val engineSelection: EngineSelection = EngineSelection.AUTO,
    val uptimeLabel: String? = null,
    val phoneIp: String = "—",
    /** Every reachable IPv4 address, so a peer on a tether or second network is not left guessing. */
    val phoneAddresses: List<NetworkUtils.LocalAddress> = emptyList(),
    val vmRamMb: Int = 512,
    val vmCpus: Int = 2,
    val storageSizeGb: Int = 8,
    val bandwidthMbps: Int = 0,
    val loadBalanceEnabled: Boolean = false,
    val portForwardCount: Int = 0,
    val vmLoadPercent: Float? = null,
    val vmLoadHistory: List<Float> = emptyList(),
    val vmLoadGraphUnavailable: String? = null,
    val hostCpuPercent: Float? = null,
    val swapInKbPerSec: Long? = null,
    val swapOutKbPerSec: Long? = null,
    /** Net swap movement derived from /proc/meminfo; works where vmstat is blocked. */
    val swapNetKbPerSec: Long = 0L,
    val swapUsedMb: Long = 0L,
    val swapTotalMb: Long = 0L,
    val cpuTempC: Float? = null,
    val bottleneck: Bottleneck = Bottleneck.NONE,
    /** True once the first diagnostics delta landed (2s after the screen opens). */
    val diagnosticsReady: Boolean = false,
    val metrics: HostMetricsSnapshot = HostMetricsSnapshot(
        phoneTotalRamMb = 0,
        phoneAvailRamMb = 0,
        phoneCpuCores = 1,
        loadAvg1 = null,
        loadAvg5 = null,
        loadAvg15 = null,
        phoneStorageTotalGb = 0.0,
        phoneStorageAvailGb = 0.0,
        vmDiskImageBytes = 0L,
        emulatorRssMb = null,
    ),
)

@HiltViewModel
class StatusViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val engine: EngineHolder,
    private val settingsRepository: SettingsRepository,
    private val portForwardRepository: PortForwardRepository,
) : ViewModel() {

    private val _metrics = MutableStateFlow(defaultMetrics())
    private val _uptimeTick = MutableStateFlow(0L)
    private val _vmLoadPercent = MutableStateFlow<Float?>(null)
    private val _vmLoadHistory = MutableStateFlow<List<Float>>(emptyList())
    private val _vmLoadUnavailable = MutableStateFlow<String?>(null)
    private val _diagnostics = MutableStateFlow<DiagnosticsSample?>(null)
    private val _cpuTempC = MutableStateFlow<Float?>(null)
    private val loadSampler = VmLoadSampler()
    private val perfSampler = PerformanceDiagnostics()
    /** Latest VM CPU share of its own vCPU budget, fed into the diagnostics sampler. */
    private var lastVmBudgetPercent = 0f
    private val _network = MutableStateFlow(PhoneNetwork())
    private var pollJob: Job? = null
    private var networkJob: Job? = null

    private data class PhoneNetwork(
        val ip: String = "—",
        val addresses: List<NetworkUtils.LocalAddress> = emptyList(),
    )

    val uiState: StateFlow<StatusUiState> = combine(
        combine(
            engine.state,
            settingsRepository.vmRamMb,
            settingsRepository.vmCpus,
            settingsRepository.storageSizeGb,
            settingsRepository.bandwidthMbps,
        ) { vmState, ram, cpus, storage, bandwidth ->
            arrayOf(vmState, ram, cpus, storage, bandwidth)
        },
        combine(
            settingsRepository.loadBalanceEnabled,
            settingsRepository.engineSelection,
            portForwardRepository.rules,
            _metrics,
            _uptimeTick,
        ) { loadBal, engineSel, rules, metrics, tick ->
            arrayOf(loadBal, engineSel, rules, metrics, tick)
        },
        combine(
            _vmLoadPercent,
            _vmLoadHistory,
            _vmLoadUnavailable,
            _network,
        ) { pct, history, unavailable, network ->
            arrayOf(pct, history, unavailable, network)
        },
        combine(
            _diagnostics,
            _cpuTempC,
        ) { diag, temp ->
            arrayOf(diag, temp)
        },
        engine.backendIdFlow,
    ) { a, b, c, d, backendId ->
        val vmState = a[0] as VmState
        val tick = b[4] as Long
        val network = c[3] as PhoneNetwork
        val diag = d[0] as DiagnosticsSample?
        StatusUiState(
            vmState = vmState,
            backendId = backendId,
            engineSelection = b[1] as EngineSelection,
            uptimeLabel = uptimeLabel(vmState, tick),
            phoneIp = network.ip,
            phoneAddresses = network.addresses,
            vmRamMb = a[1] as Int,
            vmCpus = a[2] as Int,
            storageSizeGb = a[3] as Int,
            bandwidthMbps = a[4] as Int,
            loadBalanceEnabled = b[0] as Boolean,
            portForwardCount = (b[2] as List<*>).size,
            vmLoadPercent = c[0] as Float?,
            vmLoadHistory = c[1] as List<Float>,
            vmLoadGraphUnavailable = c[2] as String?,
            hostCpuPercent = diag?.hostCpuPercent,
            swapInKbPerSec = diag?.swapInKbPerSec,
            swapOutKbPerSec = diag?.swapOutKbPerSec,
            swapNetKbPerSec = diag?.swapNetKbPerSec ?: 0L,
            swapUsedMb = diag?.swapUsedMb ?: 0L,
            swapTotalMb = diag?.swapTotalMb ?: 0L,
            cpuTempC = d[1] as Float?,
            bottleneck = PerformanceDiagnostics.classify(diag),
            diagnosticsReady = diag != null,
            metrics = b[3] as HostMetricsSnapshot,
        )
    }
        .onStart { startPolling() }
        .onCompletion { stopPolling() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), StatusUiState())

    /** Start metrics polling only while the Status screen has a collector. */
    private fun startPolling() {
        if (pollJob?.isActive == true) return
        pollJob = viewModelScope.launch {
            while (isActive) {
                withContext(Dispatchers.IO) {
                    refreshMetrics()
                    readCpuTemperature()
                    sampleVmLoad()
                    sampleDiagnostics()
                }
                if (engine.state.value is VmState.Running) {
                    _uptimeTick.value = System.currentTimeMillis()
                }
                delay(2_000)
            }
        }
        if (networkJob?.isActive != true) {
            networkJob = viewModelScope.launch(Dispatchers.IO) {
                while (isActive) {
                    // NetworkInterface enumeration is blocking and network changes
                    // are slow; refresh independently instead of on every metrics tick.
                    val primary = NetworkUtils.localIpv4(context)
                    val all = NetworkUtils.allLocalIpv4(context)
                    _network.value = PhoneNetwork(primary, all)
                    delay(10_000)
                }
            }
        }
    }

    private fun stopPolling() {
        pollJob?.cancel()
        pollJob = null
        networkJob?.cancel()
        networkJob = null
    }

    fun refreshMetrics() {
        val storageImg = File(context.filesDir, "storage.img")
        val rss = if (engine.state.value is VmState.Running) engine.emulatorRssMb() else null
        _metrics.value = HostMetrics.snapshot(context, storageImg, rss)
    }

    private suspend fun sampleVmLoad() {
        if (engine.state.value !is VmState.Running) {
            loadSampler.reset()
            lastVmBudgetPercent = 0f
            _vmLoadPercent.value = null
            _vmLoadHistory.value = emptyList()
            _vmLoadUnavailable.value = null
            return
        }

        val pid = engine.emulatorPid()
        if (pid == null) {
            loadSampler.reset()
            lastVmBudgetPercent = 0f
            _vmLoadPercent.value = null
            _vmLoadHistory.value = emptyList()
            _vmLoadUnavailable.value = "avf"
            return
        }

        _vmLoadUnavailable.value = null
        // Read the persisted setting directly: uiState.value may still hold its
        // default (2 CPUs) before the combine/collector has produced a state.
        val vmCpus = settingsRepository.getVmCpusSnapshot()
        val pct = loadSampler.sampleCpuPercent(pid, vmCpus) ?: return
        lastVmBudgetPercent = pct
        _vmLoadPercent.value = pct
        _vmLoadHistory.value = (_vmLoadHistory.value + pct).takeLast(VmLoadSampler.MAX_SAMPLES)
    }

    /**
     * Feeds the VM's CPU share of its own budget (from [sampleVmLoad]) into the
     * host sampler, so the diagnosis can tell "the phone is saturated" apart
     * from "the guest wants more vCPUs".
     *
     * A null sample (warm-up, or /proc unreadable on a locked-down OEM) simply
     * leaves the last value in place; the UI shows whichever per-field signals
     * survived rather than consulting a single "unavailable" flag.
     */
    private fun sampleDiagnostics() {
        val sample = perfSampler.sample(lastVmBudgetPercent, _cpuTempC.value) ?: return
        _diagnostics.value = sample
    }

    private fun readCpuTemperature() {
        val raw = CpuTemperatureReader.readCpuTemperatureC()
        _cpuTempC.value = if (raw == Float.MIN_VALUE) null else raw
    }

    private fun defaultMetrics(): HostMetricsSnapshot {
        val storageImg = File(context.filesDir, "storage.img")
        return HostMetrics.snapshot(context, storageImg, null)
    }

    private fun uptimeLabel(vmState: VmState, tick: Long): String? {
        if (vmState !is VmState.Running) return null
        val since = engine.runningSinceMs ?: return null
        val secs = ((tick.takeIf { it > 0 } ?: System.currentTimeMillis()) - since) / 1000
        if (secs < 0) return null
        return UptimeFormatter.format(context, secs)
    }
}
