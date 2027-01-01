package com.pxkf.qodroid.ui.screens.home

import android.content.Context
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pxkf.qodroid.BuildConfig
import com.pxkf.qodroid.R
import com.pxkf.qodroid.data.repository.PortForwardRepository
import com.pxkf.qodroid.data.repository.RegisteredDisk
import com.pxkf.qodroid.data.repository.SettingsRepository
import com.pxkf.qodroid.data.repository.UpdateCheckResult
import com.pxkf.qodroid.data.repository.UpdateInfo
import com.pxkf.qodroid.data.repository.UpdateRepository
import com.pxkf.qodroid.data.repository.isFirmwareOnlyBootDuration
import com.pxkf.qodroid.engine.EngineHolder
import com.pxkf.qodroid.engine.ARM64_SELECTABLE_CPUS
import com.pxkf.qodroid.engine.Qcow2Creator
import com.pxkf.qodroid.engine.EngineSelection
import com.pxkf.qodroid.engine.LinuxBootMode
import com.pxkf.qodroid.engine.VmArch
import com.pxkf.qodroid.engine.VmMode
import com.pxkf.qodroid.engine.VmState
import com.pxkf.qodroid.engine.VncStatus
import com.pxkf.qodroid.engine.VncStatusMonitor
import com.pxkf.qodroid.engine.avf.AvfDiagnostics
import com.pxkf.qodroid.engine.avf.AvfFailureGuidance
import com.pxkf.qodroid.engine.avf.AvfReflect
import com.pxkf.qodroid.engine.avf.AvfReport
import com.pxkf.qodroid.engine.guest.GuestShell
import com.pxkf.qodroid.service.PodroidService
import com.pxkf.qodroid.util.NetworkUtils
import com.pxkf.qodroid.util.UptimeFormatter
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.RandomAccessFile
import javax.inject.Inject

/**
 * Aggregated Home metadata used by the data sections (resources, network,
 * last-session). `Resources` is shown in the meta row in every state; the
 * Network/LastSession sections render conditionally based on vmState.
 */
data class HomeMeta(
    val ramMb: Int,
    val cpus: Int,
    val storageGb: Int,
    val portForwardCount: Int,
    val lastBootDurationMs: Long,
    /** True when [lastBootDurationMs] is only firmware-ready time (Windows /
     *  UEFI disk boot), so the UI must not label it "Booted in". */
    val lastBootDurationFirmwareOnly: Boolean = false,
    /** Effective guest CPU model (auto resolved to a real model, so the label
     *  shows what actually launched, not "auto"). */
    val cpuModel: String = "",
    /** Guest egress cap in Mbps; 0 = unlimited. */
    val bandwidthMbps: Int = 0,
) {
    val resourcesLabel: String = "${formatRam(ramMb)} · $cpus CPU · ${storageGb} GB"

    private fun formatRam(mb: Int): String =
        if (mb >= 1024) "${mb / 1024} GB" else "$mb MB"
}

/**
 * Progress of the one-tap guest login started from Home.
 */
sealed interface LinuxLoginState {
    data object Idle : LinuxLoginState
    data object Working : LinuxLoginState
    data object Done : LinuxLoginState
    data class Failed(val reason: String) : LinuxLoginState
}

/** How long an ACPI power-down gets before Home reports it as unanswered. */
private const val ACPI_GRACE_MS = 20_000L

@HiltViewModel
class HomeViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val engine: EngineHolder,
    private val qemuEngine: com.pxkf.qodroid.engine.QemuEngine,
    private val settingsRepository: SettingsRepository,
    private val portForwardRepository: PortForwardRepository,
    private val vncStatusMonitor: VncStatusMonitor,
    private val updateRepository: UpdateRepository,
) : ViewModel() {

    init {
        // One-time: fold the pre-split Windows disk path (single key shared by
        // both arches) into the arch that was active when it was last picked,
        // so ARM64 and x86_64 each start with their own remembered selection.
        viewModelScope.launch { settingsRepository.migrateLegacyCustomImagePath() }
        // Same one-time fold for the three ISO paths (installer Linux/Windows +
        // the optional second CD-ROM): each moves from its legacy global key into
        // whichever arch was active, so switching arch shows the right ISO.
        viewModelScope.launch { settingsRepository.migrateLegacyIsoPaths() }
    }

    private companion object {
        const val TAG = "HomeViewModel"
        const val AUTO_LOGIN_WAIT_MS = 60_000L
        const val AUTO_LOGIN_POLL_MS = 500L
    }

    val vmState: StateFlow<VmState> = engine.state
        .stateIn(viewModelScope, SharingStarted.Eagerly, VmState.Idle)

    /**
     * QEMU-only: the guest looks stuck (black screen, one vCPU spinning, no
     * ACPI poweroff). Surfaced as a dismissible prompt — see
     * [com.pxkf.qodroid.engine.QemuEngine.guestHungSuspected].
     */
    val guestHungSuspected: StateFlow<Boolean> = qemuEngine.guestHungSuspected
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    fun dismissGuestHungNotice() = qemuEngine.dismissGuestHungNotice()

    /** True while a stop is tearing the VM down (Running/Starting -> Stopped). */
    val stopping: StateFlow<Boolean> = engine.stopping
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val bootStage: StateFlow<String> = engine.bootStage
        .stateIn(viewModelScope, SharingStarted.Eagerly, "")

    // Pushed live by the guest over the host bridge (STATS verb), persisted via
    // SettingsRepository.setLastContainerCount and read back here as a Flow -
    // works identically on both backends, no polling needed.
    val containerCount: StateFlow<Int?> = settingsRepository.lastContainerCount
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Persisted boot profile (built-in Linux vs user-selected Windows image).
     *  Drives the Home "boot mode" selector and the terminal page's content;
     *  the engine reads the same value at VM start. */
    val vmMode: StateFlow<VmMode> = settingsRepository.vmMode
        .stateIn(viewModelScope, SharingStarted.Eagerly, VmMode.LINUX)

    val vmArch: StateFlow<VmArch> = settingsRepository.vmArch
        .stateIn(viewModelScope, SharingStarted.Eagerly, VmArch.ARM64)

    /** Home runtime switch: embedded PocketNT instead of the QEMU/AVF VM. */
    val pocketntSelected: StateFlow<Boolean> = settingsRepository.pocketntSelected
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    fun setPocketntSelected(selected: Boolean) {
        viewModelScope.launch { settingsRepository.setPocketntSelected(selected) }
    }

    fun setVmArch(arch: VmArch) {
        viewModelScope.launch {
            // Picking a VM architecture leaves PocketNT mode in the same write
            // so the selector can never show two runtime choices as active.
            settingsRepository.setPocketntSelected(false)
            settingsRepository.setVmArch(arch)
            // The bundled Alpine payload is aarch64-only, so x86_64 must boot an
            // imported UEFI disk. Auto-flip when Alpine is the current choice,
            // otherwise the option disappears with its selection still active.
            if (arch == VmArch.X86_64 && linuxBootMode.value == LinuxBootMode.ALPINE) {
                settingsRepository.setLinuxBootMode(LinuxBootMode.UEFI_DISK)
            }
            // The CPU model is one setting shared across arches. When it is a
            // generic default ("max" or "qemu64") that belongs to the other
            // arch, move it to this arch's default so switching ARM<->x86_64
            // keeps the stored model aligned with what the engine emits.
            val cpu = settingsRepository.qemuCpuModel.first()
            if (cpu == "max" || cpu == "qemu64") {
                settingsRepository.setQemuCpuModel(if (arch == VmArch.X86_64) "qemu64" else "max")
            }
        }
    }

    /** Selected Windows/custom image path — shown as a hint under the boot-mode
     *  selector so a Windows selection with no image is visible, not a boot failure. */
    val customImagePath: StateFlow<String> = settingsRepository.customImagePath
        .stateIn(viewModelScope, SharingStarted.Eagerly, "")

    fun setVmMode(mode: VmMode) {
        viewModelScope.launch {
            // Same exclusivity contract as setVmArch: choosing Linux/Windows
            // leaves PocketNT mode.
            settingsRepository.setPocketntSelected(false)
            settingsRepository.setVmMode(mode)
        }
    }

    fun setCustomImage(path: String) {
        viewModelScope.launch { settingsRepository.setCustomImagePath(path) }
    }

    /** Optional second data disk path (per-arch); empty = not attached. */
    val secondDiskPath: StateFlow<String> = settingsRepository.secondDiskPath
        .stateIn(viewModelScope, SharingStarted.Eagerly, "")

    fun setSecondDisk(path: String) {
        viewModelScope.launch { settingsRepository.setSecondDiskPath(path) }
    }

    /**
     * Which boot profile a newly created image is for. Decides both the on-disk
     * format and which settings field the created path is written to, so a Linux
     * image never clobbers the Windows selection and vice versa.
     */
    enum class ImageTarget {
        /** Windows / custom image — writes [customImagePath]. */
        WINDOWS,
        /** Linux UEFI_DISK — writes [linuxDiskPath]. */
        LINUX,
    }

    /** Disk image file format for a newly created image. */
    enum class ImageFormat {
        /** Byte-extended sparse file; no metadata, smallest possible on-disk cost. */
        RAW,
        /** qcow2 v3; copy-on-write + snapshots, needs the hand-rolled creator. */
        QCOW2,
    }

    /**
     * Creates an empty sparse disk image and selects it for [target].
     *
     * `qemu-img` is not shipped in the APK, so:
     *  - **raw** ([ImageFormat.RAW]) is just a byte-extended file — [RandomAccessFile.setLength]
     *    on a filesystem that supports sparse files allocates no blocks up front.
     *  - **qcow2** ([ImageFormat.QCOW2]) is written by [Qcow2Creator] as a minimal
     *    spec-valid v3 image (4 clusters); data clusters are allocated lazily by QEMU.
     *
     * Either way QEMU sees a blank drive of the requested size, so the guest
     * installer formats it from inside.
     */
    fun createDiskImage(path: String, sizeGb: Int, format: ImageFormat, target: ImageTarget) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val created = when (format) {
                        ImageFormat.RAW -> {
                            val file = File(path)
                            file.parentFile?.mkdirs()
                            RandomAccessFile(file, "rw").use {
                                it.setLength(sizeGb.toLong() * 1024 * 1024 * 1024)
                            }
                            file.absolutePath
                        }
                        ImageFormat.QCOW2 -> Qcow2Creator.create(path, sizeGb)
                    }
                    created
                }
            }
            result
                .onSuccess { created ->
                    when (target) {
                        ImageTarget.WINDOWS -> settingsRepository.setCustomImagePath(created)
                        ImageTarget.LINUX -> settingsRepository.setLinuxDiskPath(created)
                    }
                    // An image created in app-internal storage has no file-manager
                    // entry point, so put it in the disk library in the same step;
                    // otherwise the first removal/cleanup would orphan a multi-GB
                    // file the user cannot see.
                    if (created.startsWith(context.filesDir.absolutePath + File.separator)) {
                        val file = File(created)
                        settingsRepository.addRegisteredDisk(
                            RegisteredDisk(
                                path = created,
                                name = file.name,
                                sizeBytes = file.length(),
                                kind = RegisteredDisk.Kind.of(created),
                            )
                        )
                    }
                    _imageCreateMessage.value = ImageCreateResult.Created(created, sizeGb)
                }
                .onFailure { _imageCreateMessage.value = ImageCreateResult.Failed(it.message ?: it.javaClass.simpleName) }
        }
    }

    /** One-shot result of the last [createDiskImage] call, for a snackbar. */
    sealed interface ImageCreateResult {
        data class Created(val path: String, val sizeGb: Int) : ImageCreateResult
        data class Failed(val reason: String) : ImageCreateResult
    }

    private val _imageCreateMessage = MutableStateFlow<ImageCreateResult?>(null)
    val imageCreateMessage: StateFlow<ImageCreateResult?> = _imageCreateMessage.asStateFlow()

    fun clearImageCreateMessage() { _imageCreateMessage.value = null }

    /** LINUX mode payload: built-in Alpine vs. UEFI + imported disk. */
    val linuxBootMode: StateFlow<LinuxBootMode> = settingsRepository.linuxBootMode
        .stateIn(viewModelScope, SharingStarted.Eagerly, LinuxBootMode.ALPINE)

    fun setLinuxBootMode(mode: LinuxBootMode) {
        viewModelScope.launch { settingsRepository.setLinuxBootMode(mode) }
    }

    /** LINUX+UEFI_DISK disk image path — independent of [customImagePath]. */
    val linuxDiskPath: StateFlow<String> = settingsRepository.linuxDiskPath
        .stateIn(viewModelScope, SharingStarted.Eagerly, "")

    /** Disk library, shown first in every disk picker (browse stays available). */
    val registeredDisks: StateFlow<List<RegisteredDisk>> = settingsRepository.registeredDisks
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())


    fun setLinuxDisk(path: String) {
        viewModelScope.launch { settingsRepository.setLinuxDiskPath(path) }
    }

    /** LINUX+UEFI_DISK optional installer ISO. */
    val linuxIsoPath: StateFlow<String> = settingsRepository.linuxIsoPath
        .stateIn(viewModelScope, SharingStarted.Eagerly, "")

    fun setLinuxIso(path: String) {
        viewModelScope.launch { settingsRepository.setLinuxIsoPath(path) }
    }

    /** WINDOWS optional installer ISO — independent of the Linux ISO slot. */
    val windowsIsoPath: StateFlow<String> = settingsRepository.windowsIsoPath
        .stateIn(viewModelScope, SharingStarted.Eagerly, "")

    fun setWindowsIso(path: String) {
        viewModelScope.launch { settingsRepository.setWindowsIsoPath(path) }
    }

    /** Optional second CD-ROM with guest drivers (virtio-win.iso). */
    val windowsDriverIsoPath: StateFlow<String> = settingsRepository.windowsDriverIsoPath
        .stateIn(viewModelScope, SharingStarted.Eagerly, "")

    fun setWindowsDriverIso(path: String) {
        viewModelScope.launch { settingsRepository.setWindowsDriverIsoPath(path) }
    }

    /** Boot the attached ISO before the disk (installer first). Shared by both
     *  UEFI paths, mirrored in both boot-option panels. */
    val bootFromIso: StateFlow<Boolean> = settingsRepository.bootFromIso
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    fun setBootFromIso(value: Boolean) {
        viewModelScope.launch { settingsRepository.setBootFromIso(value) }
    }

    val vncStatus: StateFlow<VncStatus> = vncStatusMonitor.status

    val vncEnabled: StateFlow<Boolean> = settingsRepository.vncEnabled
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)

    fun setVncEnabled(value: Boolean) {
        viewModelScope.launch { settingsRepository.setVncEnabled(value) }
    }

    val vncExpose: StateFlow<Boolean> = settingsRepository.vncExpose
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    fun setVncExpose(value: Boolean) {
        viewModelScope.launch { settingsRepository.setVncExpose(value) }
    }

    val uefiEnabled: StateFlow<Boolean> = settingsRepository.uefiEnabled
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)

    fun setUefiEnabled(value: Boolean) {
        viewModelScope.launch { settingsRepository.setUefiEnabled(value) }
    }

    /**
     * Live VM-config metadata for the Home hero and data rows. Six settings
     * feeds of differing types, grouped into two same-typed combines (the typed
     * combine overloads top out at five). WhileSubscribed so the ticking
     * resources row stops recomputing when Home is off-screen.
     */
    /**
     * The disk size shown on Home. For custom-image modes (Windows, Linux
     * UEFI_DISK) this is the *actual* image file's virtual size (qcow2 header /
     * raw length), not the Alpine storage setting - the user picked a specific
     * image, and the `storageSizeGb` knob only describes the built-in
     * `storage.img`.
     */
    val effectiveStorageGb: StateFlow<Int> = combine(
        settingsRepository.storageSizeGb,
        settingsRepository.vmMode,
        settingsRepository.linuxBootMode,
        settingsRepository.customImagePath,
        settingsRepository.linuxDiskPath,
    ) { storage, mode, lmode, wimg, limg ->
        val path = when {
            mode == VmMode.WINDOWS -> wimg
            lmode == LinuxBootMode.UEFI_DISK -> limg
            else -> ""
        }
        withContext(Dispatchers.IO) { Qcow2Creator.readSizeGb(path) } ?: storage
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 8)

    val meta: StateFlow<HomeMeta> = combine(
        combine(
            settingsRepository.vmRamMb,
            settingsRepository.vmCpus,
            effectiveStorageGb,
        ) { ram, cpus, storage -> arrayOf<Any>(ram, cpus, storage) },
        combine(
            portForwardRepository.rules.map { it.size }.distinctUntilChanged(),
            settingsRepository.lastBootDurationMs,
            settingsRepository.lastBootDurationScope,
        ) { fwd, last, scope -> arrayOf<Any>(fwd, last, scope) },
        combine(
            settingsRepository.qemuCpuModel,
            settingsRepository.bandwidthMbps,
        ) { cpu, bw -> arrayOf<Any>(cpu, bw) },
        combine(
            vmArch,
            vmMode,
            linuxBootMode,
            settingsRepository.qemuAccel,
        ) { arch, mode, lmode, accel -> arrayOf<Any>(arch, mode, lmode, accel) },
    ) { a, b, c, d ->
        val storedCpu = c[0] as String
        val arch = d[0] as VmArch
        val mode = d[1] as VmMode
        val lmode = d[2] as LinuxBootMode
        val hengeAccel = d[3] as String == "henge"
        // Resolve the same way the engine does, so Home shows the model that will
        // actually launch (not a bare "auto"/"max"). The a53/a76 "auto" split is
        // HENGE-ONLY — under TCG the engine keeps "max" (see QemuEngine's TCG
        // branch), so gate on the accelerator or the row lies on a TCG boot.
        val effectiveCpu = when {
            arch == VmArch.X86_64 -> if (storedCpu == "max") "qemu64" else storedCpu
            else -> {
                val resolved = if (hengeAccel &&
                    (storedCpu.isBlank() || storedCpu == "auto" || storedCpu == "max")
                ) {
                    // Mirrors QemuEngine: under henge, auto resolves to a53 for
                    // EVERY boot mode. The ARMv8.2+ models (a55/a76/neoverse-n1)
                    // are filtered out — they hang the Windows bootmgr, SIGILL
                    // Xorg, and measured no faster than a53 even on Alpine.
                    "cortex-a53"
                } else {
                    storedCpu
                }
                if (hengeAccel) {
                    resolved.takeIf { it in ARM64_SELECTABLE_CPUS } ?: "cortex-a53"
                } else {
                    // TCG software-emulates the ISA, so "max" stays valid there.
                    resolved.takeIf { it in ARM64_SELECTABLE_CPUS || it == "max" } ?: "cortex-a53"
                }
            }
        }
        HomeMeta(
            a[0] as Int,
            a[1] as Int,
            a[2] as Int,
            b[0] as Int,
            b[1] as Long,
            lastBootDurationFirmwareOnly = isFirmwareOnlyBootDuration(
                scope = b[2] as String,
                vmMode = d[1] as VmMode,
                linuxBootMode = d[2] as LinuxBootMode,
            ),
            cpuModel = effectiveCpu,
            bandwidthMbps = c[1] as Int,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), HomeMeta(512, 2, 8, 0, 0))

    /**
     * 1 Hz epoch timestamp while the VM is running (0 while idle). Home uses it
     * to re-render the uptime label every second without polling; derived from
     * the state flow so a VM that exits between ticks stops the clock too.
     */
    @OptIn(FlowPreview::class)
    val uptimeTicker: StateFlow<Long> = engine.state
        .map { it is VmState.Running }
        .distinctUntilChanged()
        .flatMapLatest { running ->
            if (running) {
                flow {
                    while (true) {
                        emit(System.currentTimeMillis())
                        delay(1000)
                    }
                }
            } else {
                flowOf(0L)
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0L)

    /** "Up 1h 2m"-style label for the status row; null when not running. */
    fun uptimeLabel(tick: Long): String? {
        val runningSince = engine.runningSinceMs ?: return null
        val seconds = ((System.currentTimeMillis() - runningSince) / 1000).coerceAtLeast(0)
        return "${context.getString(R.string.up)} ${UptimeFormatter.format(context, seconds)}"
    }

    fun phoneIp(): String = NetworkUtils.localIpv4(context)

    /** Update-check state consumed by the About page's update row. */
    private val _updateInfo = MutableStateFlow<UpdateInfo?>(null)
    val updateInfo: StateFlow<UpdateInfo?> = _updateInfo.asStateFlow()

    /** One-shot toast for the manual update check outcome (latest / failed). */
    private val _updateNotice = MutableStateFlow<Int?>(null)
    val updateNotice: StateFlow<Int?> = _updateNotice.asStateFlow()
    fun consumeUpdateNotice() { _updateNotice.value = null }

    /** Automatic update check on launch. */
    val autoCheckUpdates: StateFlow<Boolean> = settingsRepository.autoCheckUpdates
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)

    fun setAutoCheckUpdates(value: Boolean) {
        viewModelScope.launch { settingsRepository.setAutoCheckUpdates(value) }
    }

    /** Cached once per ViewModel lifetime; the hint and backend logic read it. */
    private val _avfProbe: AvfReport = AvfDiagnostics.probe(context)

    /** Show the AVF hint banner while the feature exists but its permission is
     *  still ungranted, and the user hasn't dismissed it. */
    val showAvfHint: StateFlow<Boolean> = settingsRepository.avfHintDismissed
        .map { dismissed ->
            _avfProbe.featureSupported && !_avfProbe.managePermissionGranted && !dismissed
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    /** True when the user asked for AVF but the engine fell back to QEMU. */
    val backendFallbackBanner: StateFlow<Boolean> = combine(
        engine.backendFallback,
        settingsRepository.engineSelection,
    ) { fallback, selection ->
        fallback != null && selection == EngineSelection.AVF
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    /**
     * The backend the VM will actually run on ("qemu" / "avf"). Gates the
     * second-data-disk slot: that feature is implemented only in QEMU's
     * buildCommand, so offering it on AVF would silently do nothing.
     */
    val backendId: StateFlow<String> = engine.backendIdFlow

    /** True when the last boot failed on the AVF backend (Error state). */
    val avfBootFailure: StateFlow<Boolean> = vmState
        .map { state -> state is VmState.Error && engine.backendId == "avf" }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** One-core vs switch-to-QEMU guidance, based on the current core count. */
    val avfFailureAdvice: StateFlow<AvfFailureGuidance.Advice> = settingsRepository.vmCpus
        .map { cpus -> AvfFailureGuidance.advise(cpus) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, AvfFailureGuidance.Advice.SWITCH_TO_QEMU)

    /** GPU-config compatibility step failed while the VM runs on AVF. */
    val avfNetWorkaroundFailed: StateFlow<Boolean> = combine(
        vmState,
        AvfReflect.lastGpuConfigOutcome,
    ) { state, outcome ->
        engine.backendId == "avf" &&
            (state is VmState.Running || state is VmState.Starting) &&
            outcome == AvfReflect.GpuConfigOutcome.FAILED
    }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    fun useOneCoreAndRetry() {
        viewModelScope.launch {
            settingsRepository.setVmCpus(1)
            restartVm()
        }
    }

    fun switchToQemuAndRetry() {
        viewModelScope.launch {
            settingsRepository.setEngineSelection(EngineSelection.QEMU)
            restartVm()
        }
    }

    private fun checkForUpdate() {
        viewModelScope.launch {
            try {
                // Automatic check bypasses the 24h cache so every launch really
                // asks GitHub (the cache gate would otherwise swallow launches
                // within a day of a manual check and never surface a release).
                // A newer release still respects the user's "don't ask again".
                when (val result = updateRepository.checkForUpdate(BuildConfig.VERSION_NAME, force = true)) {
                    is UpdateCheckResult.Available -> _updateInfo.value = result.info
                    // Automatic check: silence "already latest" and failures.
                    else -> Unit
                }
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                Log.w(TAG, "update check failed", e)
            }
        }
    }

    /** Manual check for the About page: always reports a definite outcome. */
    fun refreshUpdateCheck() {
        viewModelScope.launch {
            try {
                when (val result = updateRepository.checkForUpdate(BuildConfig.VERSION_NAME, force = true)) {
                    // A manual tap means "show me the update again" — ignore any
                    // previous "later" dismissal so the dialog actually returns.
                    is UpdateCheckResult.Available -> _updateInfo.value = result.info
                    UpdateCheckResult.UpToDate -> _updateNotice.value = R.string.update_up_to_date
                    UpdateCheckResult.Failed -> _updateNotice.value = R.string.update_check_failed
                }
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                Log.w(TAG, "update check failed", e)
                _updateNotice.value = R.string.update_check_failed
            }
        }
    }

    fun dismissUpdate() {
        // "Later" closes this dialog only. A persistent per-version dismissal
        // would silence every future launch check — the exact opposite of the
        // "check on every start" setting — so nothing is written to storage.
        _updateInfo.value = null
    }

    fun dismissAvfHint() {
        viewModelScope.launch { settingsRepository.setAvfHintDismissed(true) }
    }

    /** Boot the VM, and log the guest shell in afterwards when auto-login is on. */
    fun startPodroid() {
        PodroidService.start(context)
        if (!autoLoginOnStart.value) return
        loginJob?.cancel()
        loginJob = viewModelScope.launch { awaitShellThenLogin() }
    }

    private suspend fun awaitShellThenLogin() {
        _linuxLogin.value = LinuxLoginState.Working
        val deadline = System.currentTimeMillis() + AUTO_LOGIN_WAIT_MS
        var sawSession = false
        while (System.currentTimeMillis() < deadline) {
            val session = engine.terminalSession
            if (session != null && session.isRunning) {
                sawSession = true
                if (withContext(Dispatchers.IO) { guestShell.ensureLoggedIn() }) {
                    _linuxLogin.value = LinuxLoginState.Done
                    return
                }
            }
            delay(AUTO_LOGIN_POLL_MS)
        }
        _linuxLogin.value = LinuxLoginState.Failed(
            context.getString(
                if (sawSession) R.string.home_login_failed else R.string.home_login_no_session
            )
        )
    }

    val autoLoginOnStart: StateFlow<Boolean> = settingsRepository.autoLogin
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    fun setAutoLoginOnStart(value: Boolean) {
        viewModelScope.launch { settingsRepository.setAutoLogin(value) }
    }

    fun resetLinuxLogin() {
        if (_linuxLogin.value !is LinuxLoginState.Working) {
            _linuxLogin.value = LinuxLoginState.Idle
        }
    }

    private val guestShell = GuestShell(engine)
    private var loginJob: kotlinx.coroutines.Job? = null
    private val _linuxLogin = MutableStateFlow<LinuxLoginState>(LinuxLoginState.Idle)
    val linuxLogin: StateFlow<LinuxLoginState> = _linuxLogin.asStateFlow()

    fun stopVm() {
        PodroidService.stop(context)
    }

    /** Hard teardown (SIGKILL, no guest flush) for a VM that will not stop. */
    fun forceStopVm() {
        PodroidService.forceStop(context)
    }

    /**
     * ACPI power button to the guest: a graceful shutdown that works for both
     * guests, unlike [stopVm] which SIGTERMs QEMU and gives the guest no chance
     * to shut down at all. QEMU-only — the AVF backend has no QMP, so
     * [VmEngine.powerDown] fails there and the message is surfaced as-is.
     */
    fun powerOffGuest(onResult: (Boolean, String) -> Unit) {
        viewModelScope.launch {
            engine.powerDown().fold(
                onSuccess = {
                    onResult(true, context.getString(R.string.home_power_off_sent))
                    // ACPI is a request, not a command: a guest with no handler
                    // (Windows with the power button mapped to sleep, an OpenRC
                    // system with acpid not in a runlevel) just ignores it and
                    // the button looks dead. Report that instead of leaving the
                    // user watching a VM that never goes away.
                    val deadline = System.currentTimeMillis() + ACPI_GRACE_MS
                    while (System.currentTimeMillis() < deadline) {
                        delay(1_000)
                        if (engine.state.value !is VmState.Running) return@launch
                    }
                    onResult(false, context.getString(R.string.home_power_off_no_response))
                },
                onFailure = { onResult(false, it.message ?: "unknown") },
            )
        }
    }

    fun restartVm() {
        PodroidService.stop(context)
        viewModelScope.launch {
            // QEMU teardown (iothread flush + closing a cache=none qcow2) can
            // exceed the old 10s window. Dropping the restart on timeout left the
            // VM stopped with no message, i.e. the button looked dead. Wait
            // longer and then start regardless: PodroidService.start() recreates
            // the sockets, and a QEMU that already exited cannot race it.
            withTimeoutOrNull(30_000) {
                engine.state.first { state ->
                    state is VmState.Stopped || state is VmState.Idle || state is VmState.Error
                }
            }
            startPodroid()
        }
    }

    // ── VM snapshot (QEMU savevm/loadvm over QMP) ──
    /** Fixed snapshot name for the "desktop" state the user saves/restores. */
    private val SNAPSHOT_NAME = "desktop"

    private val _snapshotBusy = MutableStateFlow(false)
    val snapshotBusy: StateFlow<Boolean> = _snapshotBusy.asStateFlow()

    /** User-facing result of the last save/restore (resource-resolved String). */
    private val _snapshotMessage = MutableStateFlow<String?>(null)
    val snapshotMessage: StateFlow<String?> = _snapshotMessage.asStateFlow()

    fun saveSnapshot() = runSnapshot(
        onRun = { engine.saveVmSnapshot(SNAPSHOT_NAME) },
        ok = R.string.snapshot_saved,
        fail = R.string.snapshot_save_failed,
    )

    fun restoreSnapshot() = runSnapshot(
        onRun = { engine.loadVmSnapshot(SNAPSHOT_NAME) },
        ok = R.string.snapshot_restored,
        fail = R.string.snapshot_restore_failed,
    )

    private fun runSnapshot(
        onRun: suspend () -> Result<Unit>,
        ok: Int,
        fail: Int,
    ) {
        if (_snapshotBusy.value) return
        viewModelScope.launch {
            _snapshotBusy.value = true
            _snapshotMessage.value = null
            val r = onRun()
            _snapshotMessage.value = r.fold(
                onSuccess = { context.getString(ok) },
                onFailure = { context.getString(fail, it.message ?: "unknown") },
            )
            _snapshotBusy.value = false
        }
    }

    fun clearSnapshotMessage() { _snapshotMessage.value = null }

    // ── Snapshot manager (list / save / restore / delete via QMP) ──
    private val _vmSnapshots = MutableStateFlow<List<String>>(emptyList())
    val vmSnapshots: StateFlow<List<String>> = _vmSnapshots.asStateFlow()

    /** Reloads the snapshot tag list from the running QEMU. Call when the manager opens. */
    fun refreshVmSnapshots() {
        viewModelScope.launch {
            engine.listVmSnapshots().onSuccess { _vmSnapshots.value = it }
        }
    }

    fun saveVmSnapshot(name: String, onResult: (Boolean, String) -> Unit) {
        runVmSnapshot(
            onRun = { engine.saveVmSnapshot(name) },
            okRes = R.string.snapshot_saved,
            failRes = R.string.snapshot_save_failed,
            onResult = onResult,
        )
    }

    fun restoreVmSnapshot(name: String, onResult: (Boolean, String) -> Unit) {
        runVmSnapshot(
            onRun = { engine.loadVmSnapshot(name) },
            okRes = R.string.snapshot_restored,
            failRes = R.string.snapshot_restore_failed,
            onResult = onResult,
        )
    }

    fun deleteVmSnapshot(name: String, onResult: (Boolean, String) -> Unit) {
        runVmSnapshot(
            onRun = { engine.deleteVmSnapshot(name) },
            okRes = R.string.snapshot_deleted,
            failRes = R.string.snapshot_delete_failed,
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
                onFailure = { false to context.getString(failRes, it.message ?: "unknown") },
            )
            _snapshotBusy.value = false
            onResult(ok, msg)
        }
    }

    init {
        // Check for updates at launch when the user hasn't disabled it. Runs
        // after a short delay so it never races the first frame. The automatic
        // path is quiet: only an actual newer release pops the dialog.
        viewModelScope.launch {
            if (settingsRepository.autoCheckUpdates.first()) {
                kotlinx.coroutines.delay(3_000L)
                checkForUpdate()
            }
        }
    }
}
