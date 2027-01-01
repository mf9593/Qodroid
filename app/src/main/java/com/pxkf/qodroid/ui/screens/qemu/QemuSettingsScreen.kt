package com.pxkf.qodroid.ui.screens.qemu

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.HelpOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import com.pxkf.qodroid.ui.components.PodroidFilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pxkf.qodroid.R
import com.pxkf.qodroid.engine.ARM64_SELECTABLE_CPUS
import com.pxkf.qodroid.engine.LinuxBootMode
import com.pxkf.qodroid.engine.NeptuneGpuLab
import com.pxkf.qodroid.engine.VmArch
import com.pxkf.qodroid.engine.VmMode
import com.pxkf.qodroid.engine.cpuMatches
import com.pxkf.qodroid.engine.machineMatches
import com.pxkf.qodroid.ui.components.PodroidChipColors
import com.pxkf.qodroid.ui.components.PodroidListRow
import com.pxkf.qodroid.ui.components.PodroidSectionLabel
import com.pxkf.qodroid.ui.components.PodroidSwitch
import com.pxkf.qodroid.ui.components.PodroidTopBar
import com.pxkf.qodroid.ui.theme.PodroidTokens

/**
 * QEMU hardware parameter configuration page.
 *
 * Exposes every tunable QEMU hardware option: CPU model, machine type,
 * disk interface/cache/AIO/discard, NIC model, VGA model, USB controller,
 * TCG threading, and translation-block cache size. Changes take effect on
 * the next VM start.
 */
@Composable
fun QemuSettingsScreen(
    onNavigateBack: () -> Unit,
    viewModel: QemuSettingsViewModel = hiltViewModel(),
) {
    val cpuModel by viewModel.cpuModel.collectAsStateWithLifecycle()
    val machineType by viewModel.machineType.collectAsStateWithLifecycle()
    val diskInterface by viewModel.diskInterface.collectAsStateWithLifecycle()
    val secondDiskInterface by viewModel.secondDiskInterface.collectAsStateWithLifecycle()
    val isoInterface by viewModel.isoInterface.collectAsStateWithLifecycle()
    val soundCard by viewModel.soundCard.collectAsStateWithLifecycle()
    val diskCache by viewModel.diskCache.collectAsStateWithLifecycle()
    val diskAio by viewModel.diskAio.collectAsStateWithLifecycle()
    val nativeAioSupported by viewModel.nativeAioSupported.collectAsStateWithLifecycle()
    val diskDiscard by viewModel.diskDiscard.collectAsStateWithLifecycle()
    val diskDetectZeroes by viewModel.diskDetectZeroes.collectAsStateWithLifecycle()
    val nicModel by viewModel.nicModel.collectAsStateWithLifecycle()
    val vgaModel by viewModel.vgaModel.collectAsStateWithLifecycle()
    val gpuMode by viewModel.gpuMode.collectAsStateWithLifecycle()
    val neptuneLabEnabled by viewModel.neptuneLabEnabled.collectAsStateWithLifecycle()
    val usbController by viewModel.usbController.collectAsStateWithLifecycle()
    val usbTablet by viewModel.usbTablet.collectAsStateWithLifecycle()
    val tcgThread by viewModel.tcgThread.collectAsStateWithLifecycle()
    val tbSizeMb by viewModel.tbSizeMb.collectAsStateWithLifecycle()
    val qemuAccel by viewModel.qemuAccel.collectAsStateWithLifecycle()
    val highmem by viewModel.highmem.collectAsStateWithLifecycle()
    val ioPoll by viewModel.ioPoll.collectAsStateWithLifecycle()
    val qemuDns by viewModel.qemuDns.collectAsStateWithLifecycle()
    val qemuTimeSync by viewModel.qemuTimeSync.collectAsStateWithLifecycle()
    val ramMb by viewModel.ramMb.collectAsStateWithLifecycle()
    val bindCores by viewModel.bindCores.collectAsStateWithLifecycle()
    val vmArch by viewModel.vmArch.collectAsStateWithLifecycle()
    val vmMode by viewModel.vmMode.collectAsStateWithLifecycle()
    val linuxBootMode by viewModel.linuxBootMode.collectAsStateWithLifecycle()
    // Henge only executes an aarch64 guest; the engine falls back to TCG on
    // x86_64, so mirror that here instead of showing a stale "henge".
    val effectiveAccel = if (vmArch == VmArch.X86_64) "tcg" else qemuAccel
    // The engine substitutes the arch default when the stored model is the
    // generic "max" or a leftover from the other arch (see QemuEngine), so the
    // UI must mirror that: x86_64 defaults to qemu64 (`max` advertises feature
    // flags a stock Windows guest can mishandle), arm64 to max.
    // What is selectable depends on the accelerator: henge runs guest code 1:1 on
    // the host core, so a model it mishandles takes the whole guest down. TCG
    // emulates in software and runs any model `virt` accepts. A stored value that
    // is unusable for the current accelerator is shown as the fallback (a57)
    // rather than pretending it takes effect.
    val hengeAccel = effectiveAccel == "henge"
    // a76 boots Alpine and Windows, but a *desktop* Linux guest (Xorg/glamor)
    // dies with SIGILL under it — see the matrix in QemuEngine.buildCommand and
    // docs/devlog 2026-12-04. That is why "auto" is mode-dependent: an imported
    // Linux image must land on the ARMv8.0 core (a53) or it shows a black screen.
    val effectiveCpuModel = when {
        vmArch == VmArch.ARM64 -> {
            // Mirrors QemuEngine: under henge, "auto"/"max"/empty resolve to a53
            // for EVERY boot mode. The ARMv8.2+ models (a55/a76/neoverse-n1) are
            // filtered out of the picker (ARM64_SELECTABLE_CPUS) — they hang the
            // Windows bootmgr and SIGILL Xorg, and measured no faster than a53
            // even on headless Alpine — so a53 (fastest surviving ARMv8.0) is the
            // default everywhere. Keep the two sides in sync or the row lies.
            val resolved = if (hengeAccel && (cpuModel.isBlank() || cpuModel == "auto" || cpuModel == "max")) {
                "cortex-a53"
            } else {
                cpuModel
            }
            if (hengeAccel) {
                resolved.takeIf { it in ARM64_SELECTABLE_CPUS } ?: "cortex-a53"
            } else {
                // TCG software-emulates the ISA, so `max` stays valid there; the
                // explicit model list is the same set henge offers.
                resolved.takeIf { it in ARM64_SELECTABLE_CPUS || it == "max" } ?: "cortex-a53"
            }
        }
        cpuModel != "max" && vmArch.cpuMatches(cpuModel) -> cpuModel
        vmArch == VmArch.X86_64 -> "qemu64"
        else -> "max"
    }
    // The display device is arch-bound too: an arm64-only value (ramfb/virtio-gpu/
    // ramfb+virtio-gpu) is meaningless on x86 and vice versa (std/cirrus/vmware/qxl/
    // virtio-vga). Mirror QemuEngine's fallback so switching arch shows the new
    // arch's default instead of a stale leftover, without mutating the stored value.
    val gpuX86Only = setOf("std", "cirrus", "vmware", "qxl", "virtio-vga")
    val gpuArmOnly = setOf("ramfb", "virtio-gpu", "ramfb+virtio-gpu")
    val gpuValidForArch = when {
        gpuMode == NeptuneGpuLab.MODE ->
            NeptuneGpuLab.enabled(vmArch, vmMode, gpuMode, neptuneLabEnabled)
        vmArch == VmArch.ARM64 -> gpuMode !in gpuX86Only
        else -> gpuMode !in gpuArmOnly
    }
    val effectiveGpu = when {
        gpuMode == NeptuneGpuLab.MODE && gpuValidForArch -> stringResource(R.string.qemu_gpu_neptune_lab)
        gpuMode != "auto" && gpuValidForArch -> gpuMode
        vmArch == VmArch.X86_64 -> "auto ($vgaModel)"
        vmMode == VmMode.WINDOWS -> stringResource(R.string.qemu_gpu_auto_ramfb)
        else -> stringResource(R.string.qemu_gpu_auto_virtio)
    }
    // Henge only executes an aarch64 guest; the engine falls back to TCG on
    // x86_64, so mirror that here instead of showing a stale "henge".
    val autoMachineLabel = stringResource(
        if (vmArch == VmArch.X86_64) R.string.qemu_machine_auto_x86 else R.string.qemu_machine_auto_arm
    )

    // aio=native needs a libaio-enabled QEMU; the shipped binaries are not, so
    // the engine falls back to threads. Mirror the effective value here (and drop
    // the option below) instead of showing a setting that never takes effect.
    val effectiveDiskAio = if (diskAio == "native" && !nativeAioSupported) "threads" else diskAio
    var editingField by remember { mutableStateOf<EditingField?>(null) }
    var showBindCores by remember { mutableStateOf(false) }
    var pendingCores by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var showHelp by remember { mutableStateOf(false) }

    Scaffold(
        contentWindowInsets = ScaffoldDefaults.contentWindowInsets,
        topBar = {
            PodroidTopBar(
                title = stringResource(R.string.qemu_settings_title),
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.back),
                        )
                    }
                },
                actions = {
                    // Help: opens a per-option explainer. Kept in the top bar so
                    // it is reachable from anywhere on the long settings list
                    // without hunting for a footer link.
                    IconButton(onClick = { showHelp = true }) {
                        Icon(
                            Icons.Default.HelpOutline,
                            contentDescription = stringResource(R.string.qemu_help_title),
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.padding(innerPadding),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                horizontal = PodroidTokens.Spacing.MD,
                vertical = PodroidTokens.Spacing.SM,
            ),
            verticalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.XS),
        ) {
            // ── CPU & Machine ──
            item { PodroidSectionLabel(stringResource(R.string.qemu_section_cpu)) }
            item {
                PodroidListRow(
                    label = stringResource(R.string.qemu_cpu_model),
                    // Show the arch default when the stored value belongs to the
                    // other arch (e.g. cortex-a76 after switching to x86_64).
                    value = effectiveCpuModel,
                    onClick = { editingField = EditingField.CpuModel },
                )
            }
            if (effectiveCpuModel == "qcom-oryon") {
                // qcom-oryon only changes the ID registers the guest reads; the
                // JIT still executes on the a57 base, so say so instead of
                // letting the Snapdragon name imply a speed-up.
                item {
                    Text(
                        text = stringResource(R.string.qemu_cpu_oryon_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = PodroidTokens.Spacing.XS),
                    )
                }
            }
            item {
                PodroidListRow(
                    label = stringResource(R.string.qemu_machine_type),
                    value = if (machineType.isNotBlank() && !vmArch.machineMatches(machineType)) {
                        autoMachineLabel
                    } else {
                        machineType.ifBlank { autoMachineLabel }
                    },
                    onClick = { editingField = EditingField.MachineType },
                )
            }
            item {
                ToggleRow(
                    label = stringResource(R.string.qemu_highmem),
                    checked = highmem,
                    onChange = viewModel::setHighmem,
                )
            }
            // ── Storage ──
            item { PodroidSectionLabel(stringResource(R.string.qemu_section_storage)) }
            item {
                PodroidListRow(
                    label = stringResource(R.string.qemu_disk_interface),
                    // Show the SAME friendly label as the option list, not the raw
                    // stored value — "scsi" alone hides the virtio- prefix and
                    // misleads the user into thinking it's plain SCSI.
                    value = diskInterfaceLabel(diskInterface),
                    onClick = { editingField = EditingField.DiskInterface },
                )
            }
            item {
                // Bus for the OPTIONAL second data disk (path chosen in Home).
                // Always shown so the user can preset the bus before attaching a
                // drive; it has no effect until a second disk path is set.
                PodroidListRow(
                    label = stringResource(R.string.qemu_second_disk_interface),
                    value = diskInterfaceLabel(secondDiskInterface),
                    onClick = { editingField = EditingField.SecondDiskInterface },
                )
            }
            item {
                PodroidListRow(
                    label = stringResource(R.string.qemu_iso_interface),
                    value = isoInterfaceLabel(isoInterface),
                    onClick = { editingField = EditingField.IsoInterface },
                )
            }
            item {
                PodroidListRow(
                    label = stringResource(R.string.qemu_disk_cache),
                    value = diskCache,
                    onClick = { editingField = EditingField.DiskCache },
                )
            }
            item {
                PodroidListRow(
                    label = stringResource(R.string.qemu_disk_aio),
                    value = effectiveDiskAio,
                    onClick = { editingField = EditingField.DiskAio },
                )
            }
            item {
                PodroidListRow(
                    label = stringResource(R.string.qemu_disk_discard),
                    value = diskDiscard,
                    onClick = { editingField = EditingField.DiskDiscard },
                )
            }
            item {
                PodroidListRow(
                    label = stringResource(R.string.qemu_disk_detect_zeroes),
                    value = diskDetectZeroes,
                    onClick = { editingField = EditingField.DiskDetectZeroes },
                )
            }
            item {
                ToggleRow(
                    label = stringResource(R.string.qemu_io_poll),
                    checked = ioPoll,
                    onChange = viewModel::setIoPoll,
                )
            }

            // ── Network ──
            item { PodroidSectionLabel(stringResource(R.string.qemu_section_network)) }
            item {
                PodroidListRow(
                    label = stringResource(R.string.qemu_nic_model),
                    value = nicModel,
                    onClick = { editingField = EditingField.NicModel },
                )
            }
            item {
                PodroidListRow(
                    label = stringResource(R.string.qemu_dns),
                    value = qemuDns.ifBlank { stringResource(R.string.qemu_dns_auto) },
                    onClick = { editingField = EditingField.Dns },
                )
            }
            item {
                ToggleRow(
                    label = stringResource(R.string.qemu_time_sync),
                    checked = qemuTimeSync,
                    onChange = viewModel::setQemuTimeSync,
                )
            }

            // ── Display ──
            // The display device is auto-bound to architecture × mode (the arm64
            // `virt` machine has no VGA slot, so the old std/cirrus/vmware/qxl
            // dropdown was meaningless there and was removed). Show the effective
            // device as read-only info. "auto" is always a SINGLE device (x86:
            // -vga model; arm64 Windows: ramfb; arm64 Linux: virtio-gpu); a dual
            // display (ramfb + virtio-gpu) is an explicit "ramfb+virtio-gpu"
            // selection, never automatic — a dual-display guest splits pointer
            // focus and the VNC (mirroring one display) can't receive input for
            // the other.
            item { PodroidSectionLabel(stringResource(R.string.qemu_section_display)) }
            item {
                PodroidListRow(
                    label = stringResource(R.string.qemu_display_device),
                    value = effectiveGpu,
                    // Editable on every arch, like the NIC model: the picker
                    // offers arch-appropriate devices (auto keeps the default).
                    onClick = { editingField = EditingField.GpuMode },
                )
            }
            // Experimental engine is packaged in the APK, but only activated
            // by this explicit app switch (default off). Shown only where the
            // lab backend can actually run: Windows ARM64.
            if (NeptuneGpuLab.available(vmArch, vmMode)) {
                item {
                    ToggleRow(
                        label = stringResource(R.string.qemu_neptune_lab),
                        checked = neptuneLabEnabled,
                        onChange = viewModel::setNeptuneLabEnabled,
                    )
                }
                item {
                    Text(
                        text = stringResource(R.string.qemu_neptune_lab_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = PodroidTokens.Spacing.XS),
                    )
                }
            }

            item {
                PodroidListRow(
                    label = stringResource(R.string.qemu_sound_card),
                    value = soundCardLabel(soundCard),
                    onClick = { editingField = EditingField.SoundCard },
                )
            }

            // ── USB ──
            item { PodroidSectionLabel(stringResource(R.string.qemu_section_usb)) }
            item {
                PodroidListRow(
                    label = stringResource(R.string.qemu_usb_controller),
                    value = usbController,
                    onClick = { editingField = EditingField.UsbController },
                )
            }
            item {
                ToggleRow(
                    label = stringResource(R.string.qemu_usb_tablet),
                    checked = usbTablet,
                    onChange = viewModel::setUsbTablet,
                )
            }

            // ── Performance ──
            item { PodroidSectionLabel(stringResource(R.string.qemu_section_performance)) }
            item {
                PodroidListRow(
                    label = stringResource(R.string.qemu_accel),
                    value = effectiveAccel,
                    onClick = { editingField = EditingField.Accelerator },
                )
            }
            // TCG-only knobs: the henge accelerator runs its own JIT and never
            // receives -accel tcg, so thread/tb-size have no effect there. Showing
            // them under henge made users tune a value that does nothing.
            if (effectiveAccel != "henge") {
                item {
                    PodroidListRow(
                        label = stringResource(R.string.qemu_tcg_thread),
                        value = tcgThread,
                        onClick = { editingField = EditingField.TcgThread },
                    )
                }
                item {
                    PodroidListRow(
                        label = stringResource(R.string.qemu_tb_size),
                        value = if (tbSizeMb == 0) stringResource(R.string.qemu_tb_auto) else "${tbSizeMb}MB",
                        onClick = { editingField = EditingField.TbSize },
                    )
                }
            }
            item {
                PodroidListRow(
                    label = stringResource(R.string.qemu_bind_cores),
                    value = bindCores.ifBlank { stringResource(R.string.qemu_bind_cores_none) },
                    onClick = { pendingCores = bindCores.split(',', ' ').mapNotNull { it.trim().toIntOrNull() }.toSet(); showBindCores = true },
                )
            }

            item { Spacer(Modifier.height(PodroidTokens.Spacing.LG)) }
        }
    }

    editingField?.let { field ->
        OptionDialog(
            field = field,
            vmArch = vmArch,
            vmMode = vmMode,
            linuxBootMode = linuxBootMode,
            accel = effectiveAccel,
            ramMb = ramMb,
            nativeAioSupported = nativeAioSupported,
            neptuneLabEnabled = neptuneLabEnabled,
            currentValue = when (field) {
                EditingField.CpuModel -> effectiveCpuModel
                EditingField.MachineType -> machineType
                EditingField.DiskInterface -> diskInterface
                EditingField.SecondDiskInterface -> secondDiskInterface
                EditingField.IsoInterface -> isoInterface
                EditingField.DiskCache -> diskCache
                EditingField.DiskAio -> effectiveDiskAio
                EditingField.DiskDiscard -> diskDiscard
                EditingField.DiskDetectZeroes -> diskDetectZeroes
                EditingField.NicModel -> nicModel
                EditingField.VgaModel -> vgaModel
                EditingField.GpuMode -> if (gpuValidForArch) gpuMode else "auto"
                EditingField.UsbController -> usbController
                EditingField.Accelerator -> effectiveAccel
                EditingField.TcgThread -> tcgThread
                EditingField.TbSize -> tbSizeMb.toString()
                EditingField.Dns -> if (qemuDns == "auto" || qemuDns.isBlank()) stringResource(R.string.qemu_dns_auto_label) else qemuDns
                EditingField.SoundCard -> soundCard
                else -> ""
            },
            onDismiss = { editingField = null },
            onSelect = { value ->
                when (field) {
                    EditingField.CpuModel -> viewModel.setCpuModel(value)
                    EditingField.MachineType -> viewModel.setMachineType(value)
                    EditingField.DiskInterface -> viewModel.setDiskInterface(value)
                    EditingField.SecondDiskInterface -> viewModel.setSecondDiskInterface(value)
                    EditingField.IsoInterface -> viewModel.setIsoInterface(value)
                    EditingField.DiskCache -> viewModel.setDiskCache(value)
                    EditingField.DiskAio -> viewModel.setDiskAio(value)
                    EditingField.DiskDiscard -> viewModel.setDiskDiscard(value)
                    EditingField.DiskDetectZeroes -> viewModel.setDiskDetectZeroes(value)
                    EditingField.NicModel -> viewModel.setNicModel(value)
                    EditingField.VgaModel -> viewModel.setVgaModel(value)
                    EditingField.GpuMode -> viewModel.setGpuMode(value)
                    EditingField.UsbController -> viewModel.setUsbController(value)
                    EditingField.Accelerator -> viewModel.setQemuAccel(value)
                    EditingField.TcgThread -> viewModel.setTcgThread(value)
                    EditingField.TbSize -> viewModel.setTbSizeMb(value.toIntOrNull() ?: 0)
                    EditingField.Dns -> viewModel.setQemuDns(value)
                    EditingField.SoundCard -> viewModel.setSoundCard(value)
                    else -> {}
                }
                editingField = null
            },
        )
    }

    if (showBindCores) {
        BindCoresDialog(
            selected = pendingCores,
            onToggle = { idx ->
                pendingCores = if (idx in pendingCores) pendingCores - idx else pendingCores + idx
            },
            onSelectBig = { pendingCores = bigCoreIndexes() },
            onClear = { pendingCores = emptySet() },
            onDismiss = { showBindCores = false },
            onConfirm = {
                viewModel.setBindCores(pendingCores.sorted().joinToString(","))
                showBindCores = false
            },
        )
    }

    if (showHelp) {
        QemuHelpDialog(onDismiss = { showHelp = false })
    }
}

/** One entry of the device CPU topology (index, relative capacity, max clock in kHz). */
private data class CpuCore(val index: Int, val capacity: Int, val maxKhz: Int)

private fun readCpuTopology(): List<CpuCore> {
    val dir = java.io.File("/sys/devices/system/cpu")
    return (dir.listFiles() ?: emptyArray())
        .filter { it.name.matches(Regex("cpu\\d+")) }
        .mapNotNull { f ->
            val idx = f.name.removePrefix("cpu").toIntOrNull() ?: return@mapNotNull null
            val cap = runCatching { java.io.File(f, "cpu_capacity").readText().trim().toInt() }
                .getOrNull() ?: 0
            // Not every kernel exposes cpufreq for every core; 0 means "unknown"
            // and the dialog then shows capacity only.
            val khz = runCatching {
                java.io.File(f, "cpufreq/cpuinfo_max_freq").readText().trim().toInt()
            }.getOrNull() ?: 0
            CpuCore(idx, cap, khz)
        }
        .sortedBy { it.index }
}

/** Highest-capacity cluster; empty on a homogeneous topology (pinning would be a no-op). */
private fun bigCoreIndexes(): Set<Int> {
    val cpus = readCpuTopology()
    if (cpus.isEmpty()) return emptySet()
    val max = cpus.maxOf { it.capacity }
    val big = cpus.filter { it.capacity == max }.map { it.index }.toSet()
    return if (big.size == cpus.size) emptySet() else big
}

@Composable
private fun BindCoresDialog(
    selected: Set<Int>,
    onToggle: (Int) -> Unit,
    onSelectBig: () -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val cpus = remember { readCpuTopology() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.qemu_bind_cores)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    stringResource(R.string.qemu_bind_cores_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                cpus.forEach { cpu ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onToggle(cpu.index) }
                            .padding(vertical = 2.dp),
                    ) {
                        Checkbox(
                            checked = cpu.index in selected,
                            onCheckedChange = { onToggle(cpu.index) },
                        )
                        Text(
                            if (cpu.maxKhz > 0) {
                                val ghz = String.format(java.util.Locale.US, "%.1f", cpu.maxKhz / 1_000_000f)
                                stringResource(R.string.qemu_bind_cores_row, cpu.index, ghz, cpu.capacity)
                            } else {
                                stringResource(R.string.qemu_bind_cores_row_nofreq, cpu.index, cpu.capacity)
                            },
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(stringResource(R.string.ok)) }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onSelectBig) { Text(stringResource(R.string.qemu_bind_cores_big)) }
                TextButton(onClick = onClear) { Text(stringResource(R.string.qemu_bind_cores_none)) }
            }
        },
    )
}

private enum class EditingField {
    CpuModel, MachineType, DiskInterface, SecondDiskInterface, IsoInterface, DiskCache, DiskAio,
    DiskDiscard, DiskDetectZeroes, NicModel, VgaModel, GpuMode,
    UsbController, Accelerator, TcgThread, TbSize, Dns, SoundCard,
}

/** One help entry: an existing section/option label (title) + a body resource
 *  whose sentences are `\n`-separated so each renders on its own line. */
private data class QemuHelpEntry(
    @androidx.annotation.StringRes val titleRes: Int,
    @androidx.annotation.StringRes val bodyRes: Int,
)

/** The full ordered list of explained options, mirroring the page layout. */
private val qemuHelpEntries = listOf(
    QemuHelpEntry(R.string.qemu_cpu_model, R.string.qemu_help_cpu),
    QemuHelpEntry(R.string.qemu_machine_type, R.string.qemu_help_machine),
    QemuHelpEntry(R.string.qemu_highmem, R.string.qemu_help_highmem),
    QemuHelpEntry(R.string.qemu_disk_interface, R.string.qemu_help_disk_interface),
    QemuHelpEntry(R.string.qemu_second_disk_interface, R.string.qemu_help_second_disk_interface),
    QemuHelpEntry(R.string.qemu_iso_interface, R.string.qemu_help_iso_interface),
    QemuHelpEntry(R.string.qemu_disk_cache, R.string.qemu_help_disk_cache),
    QemuHelpEntry(R.string.qemu_disk_aio, R.string.qemu_help_disk_aio),
    QemuHelpEntry(R.string.qemu_disk_discard, R.string.qemu_help_disk_discard),
    QemuHelpEntry(R.string.qemu_disk_detect_zeroes, R.string.qemu_help_disk_detect_zeroes),
    QemuHelpEntry(R.string.qemu_io_poll, R.string.qemu_help_io_poll),
    QemuHelpEntry(R.string.qemu_nic_model, R.string.qemu_help_nic),
    QemuHelpEntry(R.string.qemu_dns, R.string.qemu_help_dns),
    QemuHelpEntry(R.string.qemu_time_sync, R.string.qemu_help_time_sync),
    QemuHelpEntry(R.string.qemu_display_device, R.string.qemu_help_display),
    QemuHelpEntry(R.string.qemu_neptune_lab, R.string.qemu_help_neptune_lab),
    QemuHelpEntry(R.string.qemu_sound_card, R.string.qemu_help_sound),
    QemuHelpEntry(R.string.qemu_usb_controller, R.string.qemu_help_usb_controller),
    QemuHelpEntry(R.string.qemu_usb_tablet, R.string.qemu_help_usb_tablet),
    QemuHelpEntry(R.string.qemu_accel, R.string.qemu_help_accel),
    QemuHelpEntry(R.string.qemu_tcg_thread, R.string.qemu_help_tcg_thread),
    QemuHelpEntry(R.string.qemu_tb_size, R.string.qemu_help_tb_size),
    QemuHelpEntry(R.string.qemu_bind_cores, R.string.qemu_help_bind_cores),
)

/**
 * Per-option explainer dialog. Every entry is its own block: a bold title plus a
 * body whose sentences each get their own line (the string resources embed `\n`
 * after each period), with generous spacing between entries so nothing reads as
 * one crammed wall of text. Scrolls — there are ~22 options.
 */
@Composable
private fun QemuHelpDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.qemu_help_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.MD),
            ) {
                Text(
                    text = stringResource(R.string.qemu_help_intro),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                qemuHelpEntries.forEach { entry ->
                    // A hairline divider between entries reinforces that each
                    // option is a separate topic, not one continuous paragraph.
                    androidx.compose.material3.HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant,
                    )
                    Text(
                        text = stringResource(entry.titleRes),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = stringResource(entry.bodyRes),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) }
        },
    )
}

@Composable
private fun ToggleRow(
    label: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    PodroidListRow(
        label = label,
        rightSlot = {
            PodroidSwitch(checked = checked, onCheckedChange = onChange)
        },
    )
}

/**
 * Friendly labels for the storage interface rows. The raw stored values are
 * "virtio-blk"/"scsi"/"usb"/…; showing "scsi" verbatim hides the virtio- prefix
 * and makes the user think it's plain SCSI. These mirror the exact text of the
 * option lists in [OptionDialog] so the summary row and the picker agree.
 */
private fun diskInterfaceLabel(v: String): String = when (v) {
    "sata" -> "SATA (AHCI)"
    "scsi" -> "virtio-scsi"
    "nvme" -> "NVMe"
    "usb" -> "USB (driver-free)"
    "virtio-blk" -> "virtio-blk"
    else -> v
}

@Composable
private fun isoInterfaceLabel(v: String): String = when (v) {
    "auto" -> stringResource(R.string.qemu_iso_auto)
    "usb" -> "USB"
    "sata" -> "SATA (AHCI)"
    "scsi" -> "virtio-scsi"
    else -> v
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OptionDialog(
    field: EditingField,
    vmArch: VmArch,
    vmMode: VmMode,
    linuxBootMode: LinuxBootMode,
    accel: String,
    ramMb: Int,
    /** Whether the bundled QEMU implements aio=native — see QemuCapabilities. */
    nativeAioSupported: Boolean,
    /** App-side gate for the experimental Neptune GPU picker entry. */
    neptuneLabEnabled: Boolean,
    currentValue: String,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit,
) {
    val title = stringResource(
        when (field) {
            EditingField.CpuModel -> R.string.qemu_cpu_model
            EditingField.MachineType -> R.string.qemu_machine_type
            EditingField.DiskInterface -> R.string.qemu_disk_interface
            EditingField.IsoInterface -> R.string.qemu_iso_interface
            EditingField.DiskCache -> R.string.qemu_disk_cache
            EditingField.DiskAio -> R.string.qemu_disk_aio
            EditingField.DiskDiscard -> R.string.qemu_disk_discard
            EditingField.DiskDetectZeroes -> R.string.qemu_disk_detect_zeroes
            EditingField.NicModel -> R.string.qemu_nic_model
            EditingField.VgaModel -> R.string.qemu_vga_model
            EditingField.GpuMode -> R.string.qemu_display_device
            EditingField.UsbController -> R.string.qemu_usb_controller
            EditingField.Accelerator -> R.string.qemu_accel
            EditingField.TcgThread -> R.string.qemu_tcg_thread
            EditingField.TbSize -> R.string.qemu_tb_size
            EditingField.Dns -> R.string.qemu_dns
            EditingField.SoundCard -> R.string.qemu_sound_card
            else -> R.string.qemu_settings_title
        }
    )

    val options: List<Pair<String, String>> = when (field) {
        EditingField.Dns -> listOf(
            // Hands the host's own resolvers to the guest — the right choice on
            // networks whose DNS only resolves via the local gateway.
            "auto" to stringResource(R.string.qemu_dns_follow_host),
            "223.5.5.5" to stringResource(R.string.qemu_dns_alidns),
            "119.29.29.29" to stringResource(R.string.qemu_dns_dnspod),
            "114.114.114.114" to stringResource(R.string.qemu_dns_114),
            "8.8.8.8" to stringResource(R.string.qemu_dns_google),
            "1.1.1.1" to stringResource(R.string.qemu_dns_cloudflare),
        )
        EditingField.SoundCard -> listOf(
            // intel-hda first: Windows has an in-box HDA driver, so it makes
            // sound without virtio-win. virtio-sound needs the guest driver.
            "none" to stringResource(R.string.qemu_sound_card_none),
            "intel-hda" to "Intel HDA",
            "virtio-sound" to "virtio-sound",
            "usb-audio" to "USB Audio",
            "ac97" to "AC'97",
        )
        EditingField.CpuModel -> {
            // Every model keeps its own ID registers, and the models that lose a
            // henge boot path or are dominated are filtered out of the picker
            // entirely by ARM64_SELECTABLE_CPUS:
            //   - SVE-capable (a710/a64fx/neoverse-v1/n2): henge has no SVE path,
            //     so a guest that sees those bits enables SVE and hangs silently.
            //   - ARMv8.2+ (a55/a76/neoverse-n1): hang the Windows bootmgr and
            //     SIGILL a desktop Linux, and measured no faster than a53 even on
            //     headless Alpine — they never win a boot path.
            //   - Dominated (a35/a72): boot every guest like a53 but either are
            //     the slowest ARMv8.0 core (a35) or run measurably hotter for
            //     less throughput (a72, ~81 C vs a53's ~74 C) — a53 wins their slot.
            // What remains is the fast ARMv8.0 ladder (a53/a57). They stay
            // compiled into the binary (a saved config that still names a
            // filtered-out one is tolerated) but are not offered as a choice.
            val hengePool = accel == "henge"
            val cpuPool = ARM64_SELECTABLE_CPUS
            val autoLabel = stringResource(R.string.qemu_cpu_auto)
            val oryonLabel = stringResource(R.string.qemu_cpu_oryon_label)
            val armCpus = buildList {
                // henge only: "auto" resolves to a53 (fastest ARMv8.0) for every
                // boot mode. Offering it first makes the safe choice the default.
                if (hengePool) add("auto" to autoLabel)
                cpuPool.sorted().forEach { add(it to if (it == "qcom-oryon") oryonLabel else it) }
                if (!hengePool) add("max" to "max")
            }
            // Base x86_64 models from the x86_64 `-cpu help` (the -vN/-IBRS/-noTSX
            // security variants are dropped as clutter; 32-bit-only 486/pentium/
            // coreduo/qemu32/kvm32/n270/athlon are kept at the bottom for users
            // who know what they are). `host` is KVM-only and excluded.
            val x86Cpus = listOf(
                "max" to "max",
                "qemu64" to "qemu64",
                "kvm64" to "kvm64",
                "base" to "base",
                "core2duo" to "core2duo",
                "Conroe" to "Conroe",
                "Penryn" to "Penryn",
                "Nehalem" to "Nehalem",
                "Westmere" to "Westmere",
                "SandyBridge" to "SandyBridge",
                "IvyBridge" to "IvyBridge",
                "Haswell" to "Haswell",
                "Broadwell" to "Broadwell",
                "Skylake-Client" to "Skylake-Client",
                "Skylake-Server" to "Skylake-Server",
                "Icelake-Server" to "Icelake-Server",
                "Cascadelake-Server" to "Cascadelake-Server",
                "Cooperlake" to "Cooperlake",
                "SapphireRapids" to "SapphireRapids",
                "GraniteRapids" to "GraniteRapids",
                "DiamondRapids" to "DiamondRapids",
                "Denverton" to "Denverton",
                "Snowridge" to "Snowridge",
                "KnightsMill" to "KnightsMill",
                "SierraForest" to "SierraForest",
                "ClearwaterForest" to "ClearwaterForest",
                "YongFeng" to "YongFeng",
                "phenom" to "phenom",
                "Opteron_G1" to "Opteron_G1",
                "Opteron_G2" to "Opteron_G2",
                "Opteron_G3" to "Opteron_G3",
                "Opteron_G4" to "Opteron_G4",
                "Opteron_G5" to "Opteron_G5",
                "EPYC" to "EPYC",
                "EPYC-Rome" to "EPYC-Rome",
                "EPYC-Milan" to "EPYC-Milan",
                "EPYC-Genoa" to "EPYC-Genoa",
                "EPYC-Turin" to "EPYC-Turin",
                "Dhyana" to "Dhyana",
                "athlon" to "athlon (32-bit)",
                "n270" to "n270 (32-bit)",
                "coreduo" to "coreduo (32-bit)",
                "qemu32" to "qemu32 (32-bit)",
                "kvm32" to "kvm32 (32-bit)",
                "pentium3" to "pentium3 (32-bit)",
                "pentium2" to "pentium2 (32-bit)",
                "pentium" to "pentium (32-bit)",
                "486" to "486 (32-bit)",
            )
            if (vmArch == VmArch.X86_64) x86Cpus else armCpus
        }
        EditingField.MachineType -> {
            val armOpts = listOf("" to "virt (auto)", "virt" to "virt")
            val x86Opts = listOf("" to "q35 (auto)", "q35" to "q35", "pc" to "pc (i440fx)")
            if (vmArch == VmArch.X86_64) x86Opts else armOpts
        }
        EditingField.DiskInterface -> listOf(
            "virtio-blk" to "virtio-blk",
            "sata" to "SATA (AHCI)",
            "scsi" to "virtio-scsi",
            "nvme" to "NVMe",
            // Driver-free fallback: Windows setup has a built-in USB mass-storage
            // driver, so a system disk here needs no virtio/NVMe driver loaded.
            "usb" to "USB (driver-free)",
        )
        // Same bus choices as the first disk; applies to the optional second
        // data disk (path chosen in Home). No "boot from this" concern, so a
        // driver-free USB stick is less compelling here, but it stays available.
        EditingField.SecondDiskInterface -> listOf(
            "virtio-blk" to "virtio-blk",
            "sata" to "SATA (AHCI)",
            "scsi" to "virtio-scsi",
            "nvme" to "NVMe",
            "usb" to "USB (driver-free)",
        )
        // ISO bus. auto = USB on arm64 / SATA AHCI on x86_64. arm64 UEFI
        // firmware (AAVMF) has no AHCI driver, so an AHCI CD-ROM is invisible
        // to it; USB mass storage is the bus it can actually boot from.
        EditingField.IsoInterface -> listOf(
            "auto" to stringResource(R.string.qemu_iso_auto),
            "usb" to "USB",
            "sata" to "SATA (AHCI)",
            "scsi" to "virtio-scsi",
        )
        EditingField.DiskCache -> listOf(
            "writeback" to "writeback",
            "none" to "none",
            "writethrough" to "writethrough",
            "unsafe" to "unsafe",
        )
        // native needs libaio compiled into QEMU; hide it when the bundled binary
        // lacks it (the engine degrades to threads in that case).
        EditingField.DiskAio -> if (nativeAioSupported) listOf(
            "threads" to "threads",
            "native" to "native",
        ) else listOf(
            "threads" to "threads",
        )
        EditingField.DiskDiscard -> listOf(
            "unmap" to "unmap",
            "ignore" to "ignore",
        )
        EditingField.DiskDetectZeroes -> listOf(
            "unmap" to "unmap",
            "on" to "on",
            "off" to "off",
        )
        EditingField.NicModel -> listOf(
            "virtio-net-pci" to "virtio-net (recommended)",
            "e1000" to "e1000",
            "e1000e" to "e1000e",
            "e1000-82544gc" to "e1000-82544gc",
            "e1000-82545em" to "e1000-82545em",
            "rtl8139" to "rtl8139",
            "pcnet" to "pcnet",
            "ne2k_pci" to "ne2k_pci",
            "vmxnet3" to "vmxnet3",
        )
        EditingField.VgaModel -> listOf(
            "std" to "std",
            "cirrus" to "cirrus",
            "vmware" to "vmware",
            "qxl" to "qxl",
        )
        EditingField.GpuMode -> if (vmArch == VmArch.X86_64) listOf(
            "auto" to "auto",
            "std" to "std",
            "cirrus" to "cirrus",
            "vmware" to "vmware",
            "qxl" to "qxl",
            "virtio-vga" to "virtio-vga",
            "none" to "none (no display)",
        ) else listOf(
            "auto" to stringResource(
                if (vmMode == VmMode.WINDOWS) R.string.qemu_gpu_auto_ramfb
                else R.string.qemu_gpu_auto_virtio
            ),
            "ramfb" to "ramfb",
            "virtio-gpu" to "virtio-gpu",
            "ramfb+virtio-gpu" to "ramfb + virtio-gpu",
            "none" to "none (no display)",
        ) + if (neptuneLabEnabled && NeptuneGpuLab.available(vmArch, vmMode)) {
            listOf(NeptuneGpuLab.MODE to stringResource(R.string.qemu_gpu_neptune_lab))
        } else emptyList()
        EditingField.UsbController -> listOf(
            "qemu-xhci" to "qemu-xhci",
            "nec-usb-xhci" to "nec-usb-xhci",
            "usb-ehci" to "usb-ehci",
            "piix3-usb-uhci" to "piix3-usb-uhci",
            "ich9-usb-ehci1" to "ich9-usb-ehci1",
            "ich9-usb-ehci2" to "ich9-usb-ehci2",
            "ich9-usb-uhci1" to "ich9-usb-uhci1",
            "ich9-usb-uhci2" to "ich9-usb-uhci2",
            "ich9-usb-uhci3" to "ich9-usb-uhci3",
            "ich9-usb-uhci4" to "ich9-usb-uhci4",
            "ich9-usb-uhci5" to "ich9-usb-uhci5",
            "ich9-usb-uhci6" to "ich9-usb-uhci6",
        )
        // Henge is an ARM64→ARM64 direct-translation engine and cannot execute
        // an x86_64 guest, so the option only exists for the arm64 arch.
        EditingField.Accelerator -> if (vmArch == VmArch.ARM64) listOf(
            "tcg" to stringResource(R.string.qemu_accel_tcg),
            "henge" to stringResource(R.string.qemu_accel_henge),
        ) else listOf(
            "tcg" to stringResource(R.string.qemu_accel_tcg),
        )
        EditingField.TcgThread -> listOf(
            "multi" to "multi",
            "single" to "single",
        )
        EditingField.TbSize -> listOf(
            "0" to "auto",
            "128" to "128MB",
            "256" to "256MB",
            "512" to "512MB",
            "1024" to "1GB",
        )
        else -> emptyList()
    }

    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        androidx.compose.material3.Surface(
            shape = RoundedCornerShape(PodroidTokens.Radius.Dialog),
            color = MaterialTheme.colorScheme.surface,
            border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(PodroidTokens.Spacing.LG),
                verticalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.SM),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                )
                // Wrap layout: each chip takes its natural content width, so a
                // row fits two short chips ("writethrough") or one long one
                // ("virtio-net-pci") and the label is never truncated — the
                // row never stretches to fill the dialog. Scrolls when the
                // options outgrow the dialog (e.g. the 12 CPU entries).
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.SM),
                    verticalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.SM),
                ) {
                    options.forEach { (value, label) ->
                        PodroidFilterChip(
                            selected = currentValue == value || (value.isBlank() && currentValue.isBlank()),
                            onClick = { onSelect(value) },
                            label = { Text(text = label) },
                            shape = RoundedCornerShape(PodroidTokens.Radius.Chip),
                            colors = PodroidChipColors(),
                        )
                    }
                }
                Spacer(Modifier.height(PodroidTokens.Spacing.SM))
                Text(
                    text = stringResource(R.string.qemu_settings_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Raw model id is fine for the non-default entries; only "none" needs words. */
@Composable
private fun soundCardLabel(value: String): String = when (value) {
    "none" -> stringResource(R.string.qemu_sound_card_none)
    "intel-hda" -> "Intel HDA"
    "virtio-sound" -> "virtio-sound"
    "usb-audio" -> "USB Audio"
    "ac97" -> "AC'97"
    else -> value
}
