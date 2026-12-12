package com.pxkf.qodroid.ui.screens.status

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.windowsizeclass.WindowSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pxkf.qodroid.R
import com.pxkf.qodroid.engine.EngineSelection
import com.pxkf.qodroid.engine.VmState
import com.pxkf.qodroid.util.Bottleneck
import com.pxkf.qodroid.ui.components.AdaptiveContainer
import com.pxkf.qodroid.ui.components.PodroidListRow
import com.pxkf.qodroid.ui.components.PodroidSectionHeader
import com.pxkf.qodroid.ui.components.PodroidTopBar
import com.pxkf.qodroid.ui.components.VmLoadGraph
import com.pxkf.qodroid.ui.theme.PodroidTokens
import com.pxkf.qodroid.util.HostMetrics
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatusScreen(
    windowSizeClass: WindowSizeClass,
    onNavigateBack: () -> Unit,
    viewModel: StatusViewModel = hiltViewModel(),
) {
    val ui by viewModel.uiState.collectAsStateWithLifecycle()
    val metrics = ui.metrics
    val phoneRamUsedMb = (metrics.phoneTotalRamMb - metrics.phoneAvailRamMb).coerceAtLeast(0)
    val phoneStorageUsedGb = (metrics.phoneStorageTotalGb - metrics.phoneStorageAvailGb)
        .coerceAtLeast(0.0)

    Scaffold(
        topBar = {
            PodroidTopBar(
                title = stringResource(R.string.status_page_title),
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                },
            )
        },
    ) { innerPadding ->
        AdaptiveContainer(
            windowSizeClass = windowSizeClass,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = PodroidTokens.Spacing.XL, vertical = PodroidTokens.Spacing.LG),
                verticalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.MD),
            ) {
                PodroidSectionHeader(
                    stringResource(R.string.status_phone_section),
                    topPadding = PodroidTokens.Spacing.XS,
                )
                StatusMetricBar(
                    label = stringResource(R.string.ram_label),
                    detail = "${HostMetrics.formatMb(phoneRamUsedMb)} / ${HostMetrics.formatMb(metrics.phoneTotalRamMb)}",
                    progress = HostMetrics.percent(phoneRamUsedMb, metrics.phoneTotalRamMb),
                )
                StatusMetricBar(
                    label = stringResource(R.string.storage),
                    detail = "${HostMetrics.formatGb(phoneStorageUsedGb)} / ${HostMetrics.formatGb(metrics.phoneStorageTotalGb)}",
                    progress = HostMetrics.percent(phoneStorageUsedGb, metrics.phoneStorageTotalGb),
                )
                PodroidListRow(
                    label = stringResource(R.string.cpu_cores),
                    value = "${metrics.phoneCpuCores}",
                )
                // /proc/loadavg is SELinux-blocked for third-party apps on modern
                // Android, so this is usually absent; hide the row rather than
                // show a permanent placeholder.
                if (metrics.loadAvg1 != null) {
                    PodroidListRow(
                        label = stringResource(R.string.status_load_average),
                        value = String.format(
                            "%.2f · %.2f · %.2f",
                            metrics.loadAvg1,
                            metrics.loadAvg5,
                            metrics.loadAvg15,
                        ),
                        mono = true,
                    )
                }

                PodroidSectionHeader(stringResource(R.string.status_vm_section))
                PodroidListRow(
                    label = stringResource(R.string.vm_status),
                    rightSlot = {
                        AnimatedContent(
                            targetState = vmStatusLabel(ui.vmState, ui.uptimeLabel),
                            label = "status_vm_status",
                        ) { text ->
                            Text(
                                text = text,
                                style = MaterialTheme.typography.bodyMedium,
                                color = vmStatusColor(ui.vmState),
                                textAlign = TextAlign.End,
                            )
                        }
                    },
                )
                PodroidListRow(
                    label = stringResource(R.string.backend),
                    value = backendLabel(ui.engineSelection, ui.backendId),
                    mono = true,
                )
                PodroidListRow(
                    label = stringResource(R.string.phone_ip),
                    value = ui.phoneIp,
                    mono = true,
                )
                // A phone can hold several addresses at once (mobile data plus a WiFi or
                // USB tether). Forwards listen on all of them, so listing the rest saves
                // the user guessing which one a given PC can actually reach.
                ui.phoneAddresses
                    .filter { it.address != ui.phoneIp }
                    .forEach { extra ->
                        PodroidListRow(
                            label = stringResource(R.string.phone_ip_also, extra.iface),
                            value = extra.address,
                            mono = true,
                        )
                    }

                StatusMetricBar(
                    label = stringResource(R.string.status_vm_ram_allocated),
                    detail = HostMetrics.formatMb(ui.vmRamMb.toLong()),
                    progress = if (metrics.emulatorRssMb != null && ui.vmRamMb > 0) {
                        HostMetrics.percent(metrics.emulatorRssMb, ui.vmRamMb.toLong())
                    } else null,
                    sublabel = metrics.emulatorRssMb?.let {
                        stringResource(R.string.status_emulator_rss, HostMetrics.formatMb(it))
                    },
                )
                PodroidListRow(
                    label = stringResource(R.string.cpu_cores),
                    value = "${ui.vmCpus}",
                )
                StatusMetricBar(
                    label = stringResource(R.string.status_vm_disk),
                    detail = "${HostMetrics.formatGb(metrics.vmDiskImageBytes)} / ${ui.storageSizeGb} GB",
                    progress = HostMetrics.percent(
                        metrics.vmDiskImageBytes,
                        ui.storageSizeGb.toLong() * 1024L * 1024L * 1024L,
                    ),
                )
                PodroidListRow(
                    label = stringResource(R.string.bandwidth_limit),
                    value = if (ui.bandwidthMbps <= 0) {
                        stringResource(R.string.bandwidth_unlimited)
                    } else {
                        "${ui.bandwidthMbps} Mbps"
                    },
                )
                PodroidListRow(
                    label = stringResource(R.string.load_balance),
                    value = if (ui.loadBalanceEnabled) {
                        stringResource(R.string.on)
                    } else {
                        stringResource(R.string.off)
                    },
                )
                PodroidListRow(
                    label = stringResource(R.string.port_forwards),
                    value = "${ui.portForwardCount}",
                )

                PodroidSectionHeader(
                    stringResource(R.string.status_vm_load_graph_title),
                    markerShape = CircleShape,
                    topPadding = PodroidTokens.Spacing.SM,
                    bottomPadding = PodroidTokens.Spacing.XS,
                )
                VmLoadGraph(
                    samples = ui.vmLoadHistory,
                    currentPercent = ui.vmLoadPercent,
                    unavailableReason = when {
                        ui.vmState !is VmState.Running -> stringResource(R.string.status_vm_load_stopped)
                        ui.vmLoadGraphUnavailable == "avf" -> stringResource(R.string.status_vm_load_avf_only)
                        else -> null
                    },
                    modifier = Modifier.padding(bottom = PodroidTokens.Spacing.SM),
                )

                // Performance diagnostics sit directly under the VM CPU load
                // graph so the two can be read together: the graph shows the
                // guest's own load, this section shows the HOST side (shared
                // CPU, swap pressure, temperature) that explains it.
                PodroidSectionHeader(stringResource(R.string.status_perf_section))
                // Hidden until the first delta lands. On a locked-down device
                // /proc/stat and /proc/vmstat are EACCES, but /proc/meminfo and
                // the thermal zones still work, so the section shows whatever
                // subset survived rather than nothing at all.
                val hostCpu = ui.hostCpuPercent
                // Any surviving signal is enough to show the section; on a
                // locked-down device that is memory + temperature only.
                if (ui.diagnosticsReady) {
                    val verdict = perfVerdict(ui.bottleneck)
                    Text(
                        text = stringResource(verdict.first),
                        style = MaterialTheme.typography.bodySmall,
                        color = verdict.second,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (hostCpu != null) {
                        StatusMetricBar(
                            label = stringResource(R.string.status_perf_host_cpu),
                            detail = "${hostCpu.roundToInt()}%",
                            progress = hostCpu / 100f,
                        )
                    }
                    // Without /proc/vmstat we only have the NET movement of the
                    // swap level, so say it is an estimate instead of implying a
                    // precise in/out split we cannot measure.
                    val swapIn = ui.swapInKbPerSec
                    val pagingValue = if (swapIn != null) {
                        stringResource(
                            R.string.status_perf_swap_rate_value,
                            formatSwapRate(swapIn),
                            formatSwapRate(ui.swapOutKbPerSec ?: 0L),
                        )
                    } else {
                        stringResource(
                            R.string.status_perf_swap_rate_net,
                            formatSwapRate(ui.swapNetKbPerSec),
                        )
                    }
                    PodroidListRow(
                        label = stringResource(R.string.status_perf_swap_rate),
                        value = pagingValue,
                        mono = true,
                    )
                    if (ui.swapTotalMb > 0) {
                        PodroidListRow(
                            label = stringResource(R.string.status_perf_swap_usage),
                            value = "${HostMetrics.formatMb(ui.swapUsedMb)} / ${HostMetrics.formatMb(ui.swapTotalMb)}",
                            mono = true,
                        )
                    }
                    ui.cpuTempC?.let { temp ->
                        PodroidListRow(
                            label = stringResource(R.string.status_perf_temperature),
                            value = "${temp.roundToInt()} °C",
                            mono = true,
                        )
                    }
                }

                Text(
                    text = stringResource(R.string.status_refresh_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = PodroidTokens.Spacing.SM),
                )
            }
        }
    }
}

@Composable
private fun StatusMetricBar(
    label: String,
    detail: String,
    progress: Float?,
    sublabel: String? = null,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = PodroidTokens.Spacing.SM),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text(
                detail,
                style = MaterialTheme.typography.bodyMedium,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (progress != null) {
            Spacer(Modifier.height(PodroidTokens.Spacing.XS))
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (sublabel != null) {
            Spacer(Modifier.height(PodroidTokens.Spacing.XS))
            Text(
                sublabel,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun vmStatusLabel(vmState: VmState, uptime: String?): String = when (vmState) {
    is VmState.Running -> uptime?.let { "${stringResource(R.string.status_running)} · $it" }
        ?: stringResource(R.string.status_running)
    is VmState.Starting -> stringResource(R.string.status_starting)
    is VmState.Error -> stringResource(R.string.status_error)
    else -> stringResource(R.string.status_stopped)
}

/** Maps the VM lifecycle to the status colour shown next to its label. */
@Composable
private fun vmStatusColor(vmState: VmState): Color = when (vmState) {
    is VmState.Running -> PodroidTokens.Accent
    is VmState.Starting -> PodroidTokens.Amber
    is VmState.Error -> PodroidTokens.Red
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}

/** Maps a diagnosis to a user-facing sentence + the color that conveys its severity. */
@Composable
private fun perfVerdict(bottleneck: Bottleneck): Pair<Int, Color> = when (bottleneck) {
    Bottleneck.MEMORY -> R.string.status_perf_memory to MaterialTheme.colorScheme.error
    Bottleneck.HOST_CPU -> R.string.status_perf_host_cpu_verdict to MaterialTheme.colorScheme.error
    Bottleneck.VM_CPU -> R.string.status_perf_vm_cpu to MaterialTheme.colorScheme.tertiary
    Bottleneck.THERMAL -> R.string.status_perf_thermal to MaterialTheme.colorScheme.tertiary
    Bottleneck.NONE -> R.string.status_perf_none to MaterialTheme.colorScheme.primary
}

/** Paging throughput: KB/s below 1 MB/s, MB/s above. */
private fun formatSwapRate(kbPerSec: Long): String =
    if (kbPerSec >= 1024) String.format("%.0f MB/s", kbPerSec / 1024.0) else "$kbPerSec KB/s"

@Composable
private fun backendLabel(selection: EngineSelection, activeId: String): String {
    val activeLabel = if (activeId == "avf") stringResource(R.string.avf_kvm) else stringResource(R.string.qemu_tcg)
    return when (selection) {
        EngineSelection.AUTO -> "${stringResource(R.string.auto)} ($activeId)"
        // Forced AVF but the actual pick fell back to QEMU (device can't run
        // AVF) - say so instead of claiming AVF is active.
        EngineSelection.AVF -> if (activeId == "avf") activeLabel else activeLabel + stringResource(R.string.backend_fallback_suffix)
        EngineSelection.QEMU -> activeLabel
    }
}
