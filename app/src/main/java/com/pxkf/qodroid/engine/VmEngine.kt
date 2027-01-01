/*
 * Podroid
 * Copyright (C) 2024-2026 Podroid contributors
 *
 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or
 * (at your option) any later version.
 */
package com.pxkf.qodroid.engine

import com.pxkf.qodroid.data.repository.PortForwardRule
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import kotlinx.coroutines.flow.StateFlow

/**
 * The seam between Podroid's UI/service layer and a concrete VM runtime
 * (QEMU/TCG today, AVF/pKVM on Pixel 8+ with `adb pm grant`). Implementations
 * are picked by `EngineFactory` at service-construction time and live for the
 * lifetime of the foreground service; swapping requires the VM to be stopped.
 */
interface VmEngine {
    val state: StateFlow<VmState>
    val bootStage: StateFlow<String>
    val consoleText: StateFlow<String>

    /**
     * True from the moment a user-initiated stop begins tearing the VM down
     * until it reaches a terminal state. The underlying [state] stays
     * Running/Starting during teardown, so this is a separate signal the UI can
     * use to show a "shutting down" indicator. Additive: it changes no [state]
     * transitions.
     */
    val stopping: StateFlow<Boolean>

    val terminalSession: TerminalSession?

    /** Identifier for logs + the diagnostic dialog. Stable, lowercase. */
    val backendId: String

    /**
     * Wall-clock millis at which the VM reached Running, or null when not
     * running. Defaulted so engine implementations compile unchanged; they
     * override it to drive the uptime readout.
     */
    val runningSinceMs: Long? get() = null

    /** Resident set size of the emulator process (QEMU), in MB; null if unknown. */
    fun emulatorRssMb(): Long? = null

    /** Emulator process PID on the Android host; null when not tracked (e.g. AVF). */
    fun emulatorPid(): Int? = null

    /** QEMU-specific. Null on backends that don't use QMP (e.g. AVF). */
    val qmpClient: QmpClient?

    /**
     * Snapshot the whole VM state (CPU + RAM + devices + block devices) as a
     * qcow2 internal snapshot named [name]. QEMU-only (AVF has no QMP, so it
     * returns a failure). Requires the boot disk to be qcow2 — a raw image or
     * an ISO can't hold an internal snapshot. Default impl rides [qmpClient].
     */
    suspend fun saveVmSnapshot(name: String): Result<Unit> {
        val qmp = qmpClient ?: return Result.failure(RuntimeException("Snapshots need the QEMU backend"))
        // savevm refuses to overwrite a same-named snapshot, so drop any prior
        // one first — re-saving the same "desktop" state stays idempotent.
        qmp.delvm(name)
        return qmp.savevm(name).map { }
    }

    /** Restore a snapshot created by [saveVmSnapshot]. See that method. */
    suspend fun loadVmSnapshot(name: String): Result<Unit> {
        val qmp = qmpClient ?: return Result.failure(RuntimeException("Snapshots need the QEMU backend"))
        return qmp.loadvm(name).map { }
    }

    /** Drop a qcow2 internal snapshot named [name]. QEMU-only (AVF has no QMP). */
    suspend fun deleteVmSnapshot(name: String): Result<Unit> {
        val qmp = qmpClient ?: return Result.failure(RuntimeException("Snapshots need the QEMU backend"))
        return qmp.delvm(name).map { }
    }

    /** Tags of all qcow2 internal snapshots, newest-unordered. QEMU-only. */
    suspend fun listVmSnapshots(): Result<List<String>> {
        val qmp = qmpClient ?: return Result.failure(RuntimeException("Snapshots need the QEMU backend"))
        return qmp.infoSnapshots()
    }

    /** Send the ACPI power button to the guest (graceful shutdown). QEMU-only. */
    suspend fun powerDown(): Result<Unit> {
        val qmp = qmpClient ?: return Result.failure(RuntimeException("Power control needs the QEMU backend"))
        return qmp.execute("system_powerdown").map { }
    }

    /** Reset the VM (QEMU system_reset, the equivalent of a hard reboot). QEMU-only. */
    suspend fun resetVm(): Result<Unit> {
        val qmp = qmpClient ?: return Result.failure(RuntimeException("Reset needs the QEMU backend"))
        return qmp.execute("system_reset").map { }
    }

    /**
     * Open a guest -> Android host-bridge connection for the current session, or
     * null if this backend/build can't (default). Called repeatedly by
     * HostRequestServer with retry, so a null here just means "not ready yet".
     */
    fun openHostTransport(): com.pxkf.qodroid.engine.hostbridge.HostTransport? = null

    /**
     * Proxy delegate forwarded to the terminal session client. Set by the
     * terminal UI layer so the engine can relay events before the UI attaches.
     */
    var sessionClientDelegate: TerminalSessionClient?

    suspend fun start(portForwards: List<PortForwardRule>, config: VmConfig)

    /**
     * Best-effort graceful teardown: SIGTERM the emulator, then SIGKILL if it
     * does not go away. The guest is not told, but its filesystem journal gets
     * replayed on the next boot instead of ending up in a repair loop.
     */
    fun stop()

    /**
     * Hard teardown: kill the emulator immediately (SIGKILL), with no SIGTERM
     * grace period and no attempt to flush the guest. This is the "pull the
     * cord" button — used when [stop] appears to do nothing (a QEMU that never
     * adopted into this process, an uninterruptible-I/O wedge, etc.).
     * Defaults to [stop] for backends that have no separate hard path.
     */
    fun forceStop() = stop()

    /** Create (or return the pre-started) terminal session wired to the bridge. */
    fun createTerminalSession(client: TerminalSessionClient): TerminalSession

    /**
     * Apply a port-forward rule live to a running VM. No-op when state is not
     * Running — caller is expected to include the rule in [start]'s argument
     * list for the cold-start path. EngineHolder routes DataStore-flow diffs
     * through these methods.
     */
    suspend fun addPortForward(rule: PortForwardRule)
    suspend fun removePortForward(rule: PortForwardRule)

    /**
     * Of the rules handed to [start], the ones this backend has actually applied
     * by the time the VM reaches Running. Everything else must be pushed in
     * afterwards through [addPortForward].
     *
     * EngineHolder seeds its reconciliation state from this, so an engine that
     * over-reports here loses the difference silently: those rules are recorded
     * as live and never applied. Defaults to all of them, which is true for AVF
     * (its forwarder takes the whole set at start). QEMU narrows it, because a
     * forward on its command line can stop the VM booting at all.
     */
    fun rulesAppliedAtLaunch(all: Collection<PortForwardRule>): Set<PortForwardRule> = all.toSet()

    /**
     * Backend-specific diagnostics for the export log: AVF stop/crash reason +
     * launch config, or QEMU exit code + stderr tail. Empty when there's nothing
     * backend-specific to add. Observational; never mutates VM state.
     */
    fun diagnosticsReport(): String = ""
}

/**
 * Guest architecture: ARM64 (native, fast) or x86_64 (TCG emulation, slower).
 */
enum class VmArch { ARM64, X86_64 }

/** Whether a user-selected `-M` machine is valid for [VmArch.this]. Guards the
 *  engine and the settings screen against a value left over from the other
 *  arch (arm64 only supports `virt`; x86_64 uses q35/pc/i440fx). */
fun VmArch.machineMatches(machine: String): Boolean {
    val m = machine.substringBefore(",").trim()
    return when (this) {
        VmArch.ARM64 -> m == "virt"
        VmArch.X86_64 -> m == "q35" || m == "pc" || m == "i440fx"
    }
}

/** Whether a user-selected `-cpu` model is valid for [VmArch.this]. */
fun VmArch.cpuMatches(cpu: String): Boolean = when (this) {
    VmArch.ARM64 -> cpu.startsWith("cortex-") || cpu.startsWith("neoverse-") || cpu == "a64fx"
    VmArch.X86_64 -> !(cpu.startsWith("cortex-") || cpu.startsWith("neoverse-") || cpu == "a64fx")
}

/**
 * Every AArch64 model the Qodroid `virt` build knows about.
 *
 * The bundled QEMU was patched (hw/arm/virt.c) to expose this whole set under
 * henge as well as TCG. The accelerator's cpu_target_realize()
 * (accel/henge/henge-accel-ops.c) leaves every model's ID registers exactly as
 * QEMU defines them, so a guest sees the real MIDR and the real
 * ID_AA64MMFR1/HAFDBS of the model it picked (verified on device: a53 0xd03,
 * a55 0xd05, a57 0xd07, a72 0xd08, a76 0xd0b, neoverse-n1 0xd0c all boot).
 * The SVE-capable models (a710/a64fx/neoverse-v1/n2) still hang because henge
 * has no SVE translation path — that is independent of ID registers, so they
 * are filtered out of the picker (see [ARM64_SVE_CPUS]). The ARMv8.2+ models
 * (a55/a76/neoverse-n1) are likewise filtered out (see
 * [ARM64_ARMV82_HENGE_CPUS]): they hang a Windows guest at bootmgr, SIGILL a
 * desktop Linux in glamor, and measured no faster than a53 even on headless
 * Alpine — so they never win a boot path and are not offered.
 */
val ARM64_VIRT_CPUS: Set<String> = setOf(
    "cortex-a35", "cortex-a53", "cortex-a55", "cortex-a57", "cortex-a72",
    "cortex-a76", "cortex-a710", "a64fx",
    "neoverse-n1", "neoverse-v1", "neoverse-n2",
    // Qodroid custom model: reports the host Snapdragon Oryon MIDR. Built from a
    // v8.0 (cortex-a57) base so the desktop guest does not pick v8.2 SIMD paths
    // henge can't translate. Not in any filtered set -> offered in the picker.
    "qcom-oryon",
)

/**
 * CPU models the engine passes straight through to `-cpu`. The patched henge
 * build accepts the full [ARM64_VIRT_CPUS] set, so both accels take the whole
 * list.
 */
val ARM64_QEMU_COMPILED_CPUS: Set<String> = ARM64_VIRT_CPUS

/**
 * Models whose QEMU definition advertises SVE/SVE2. henge has no SVE path at
 * all (engine/core/classify.c classifies every SVE encoding as UNDEFINED), so a
 * guest that sees these bits enables SVE and hangs with no console output. The
 * host cannot help either: the platform pins every process to a 128-bit SVE
 * vector length, so even a pass-through implementation could not match what
 * these models declare. They stay compiled into the QEMU binary (harmless) but
 * are never offered in the picker.
 */
val ARM64_SVE_CPUS: Set<String> = setOf(
    "cortex-a710", "a64fx", "neoverse-v1", "neoverse-n2",
)

/**
 * ARMv8.2+ models that never win a henge boot path. Measured 2026-12-11 on the
 * same Windows arm64 image and the same headless Alpine, all at 4 vCPU:
 *   - Windows: a55/a76/neoverse-n1 all hang at bootmgr ("Start boot option",
 *     disk I/O stalls at zero) — bootmgfw.efi loads then traps on an ARMv8.2
 *     instruction this henge build does not translate. Every ARMv8.0 model
 *     (a35/a53/a57/a72) boots the same image to the desktop.
 *   - Desktop Linux (imported image, Xorg/glamor): these same models SIGILL —
 *     the same architecture-level divider (see QemuEngine.buildCommand).
 *   - Headless Alpine: NOT faster than a53. sysbench cpu (20000, 4 vCPU)
 *     a53 single 1510 / 4-core 5382 vs a76 single 1526 / 4-core 5440 — a ~1%
 *     gap that is noise, and a76 ran ~13 C hotter for it. The earlier note
 *     claiming "a76 = 7758, 2.1x a53" compared a76's Alpine sysbench against
 *     a53's DESKTOP 7-Zip (apples to oranges) and was wrong.
 * With no path where they boot AND win, they are filtered out of the picker
 * exactly like the SVE set. They stay compiled into the binary (harmless) and
 * a saved config naming one is tolerated (the engine falls back to a53).
 */
val ARM64_ARMV82_HENGE_CPUS: Set<String> = setOf(
    "cortex-a55", "cortex-a76", "neoverse-n1",
)

/**
 * ARMv8.0 models that boot every guest but are dominated by a faster sibling,
 * so no path exists where choosing them is the right call.
 *
 * cortex-a35 is the low-power efficiency variant of a53: it boots Windows /
 * desktop Linux / headless Alpine exactly like a53, but is architecturally the
 * slowest of the selectable set, and its efficiency advantage never reaches the
 * host phone (TCG/henge translate the same ARMv8.0 ISA either way). a53
 * dominates it — boots the same images, faster — so a35 is filtered out.
 *
 * cortex-a72 is dominated by a53 on throughput AND runs measurably hotter.
 * Documented 7-Zip has a53 ahead (3675 vs 3022), and a 2026-12-11 thermal probe
 * on the reference device measured a72 pinned at ~81 C / 545% QEMU CPU versus
 * a53 at ~74 C / 428% over the same UEFI window — a72 burns more host CPU for
 * less guest progress, which on a passively-cooled phone means earlier thermal
 * throttling and a worse sustained score. With no scenario where it boots AND
 * wins (or stays cool), a53 dominates it too. The picker keeps the clean
 * little/mid ladder (a53/a57) with a53 as the default.
 *
 * Honest caveat: neither a35 nor a72 is BROKEN the way the SVE / ARMv8.2+ sets
 * are. Measured throughput in this rootless emulator barely moves with the model
 * at all (a53≈a76 within ~1% noise), so perceived slowness is mostly the
 * emulation baseline rather than model-specific — but "dominated by a53 on speed
 * (a35/a72) and heat (a72), no unique benefit" is enough reason not to offer
 * them. They stay compiled into the binary (harmless) and a saved config naming
 * either is tolerated (the engine falls back to a53).
 */
val ARM64_DOMINATED_CPUS: Set<String> = setOf(
    "cortex-a35", "cortex-a72",
)

/**
 * What the CPU picker offers: every compiled model that neither declares SVE,
 * nor is an ARMv8.2+ model that loses every henge boot path, nor is a
 * dominated model that no path favours. What remains is the fast ARMv8.0 ladder
 * (a53/a57) — each boots Windows, desktop Linux and headless Alpine, and a53 is
 * the fastest and coolest of them, so it is the `auto` default everywhere (see
 * QemuEngine.buildCommand). a72 was measured running hotter than a53 for less
 * throughput and is therefore dominated (see [ARM64_DOMINATED_CPUS]).
 */
val ARM64_SELECTABLE_CPUS: Set<String> =
    ARM64_VIRT_CPUS - ARM64_SVE_CPUS - ARM64_ARMV82_HENGE_CPUS - ARM64_DOMINATED_CPUS

/**
 * Selectable under henge = the ARMv8.0 set. The `auto` default is a53 for every
 * boot mode (Windows / imported desktop Linux / headless Alpine) — see
 * QemuEngine.buildCommand. A saved config naming a filtered-out model falls
 * back to a53.
 */
val ARM64_ALPINE_HENGE_CPUS: Set<String> = ARM64_SELECTABLE_CPUS

/**
 * Engine-agnostic launch parameters. Strict superset of PodroidQemu.LaunchConfig
 * so existing call sites don't change.
 */
data class VmConfig(
    val ramMb: Int = 512,
    val cpus: Int = 1,
    /** Power-saving mode: cap [cpus] for the VM and X11 fps for the viewer. */
    val lowPowerMode: Boolean = false,
    val sshEnabled: Boolean = false,
    /** Run QEMU's built-in VNC server so a Windows guest has any display at all. */
    val vncEnabled: Boolean = true,
    /** Bind the built-in VNC server to 0.0.0.0 (LAN) instead of 127.0.0.1. */
    val vncExpose: Boolean = false,
    /** Boot the x86_64 guest through OVMF (true) or SeaBIOS (false). */
    val uefiEnabled: Boolean = true,
    val vmMode: VmMode = VmMode.LINUX,
    val arch: VmArch = VmArch.ARM64,
    /** LINUX mode only: built-in Alpine vs. user-imported disk image (UEFI). */
    val linuxBootMode: LinuxBootMode = LinuxBootMode.ALPINE,
    val customImagePath: String = "",
    /** LINUX+UEFI_DISK: user-imported disk image (qcow2/raw/img). Independent of [customImagePath]. */
    val linuxDiskPath: String = "",
    /** LINUX+UEFI_DISK: optional installer ISO attached as a CD-ROM. */
    val linuxIsoPath: String = "",
    /** WINDOWS: optional installer ISO (CD-ROM), independent of [customImagePath]. */
    val windowsIsoPath: String = "",
    /** WINDOWS: optional second CD-ROM (any ISO) mounted alongside the installer. */
    val windowsDriverIsoPath: String = "",
    /** Boot the attached ISO before the disk (installer first) on both UEFI paths. */
    val bootFromIso: Boolean = false,
    /** Host resolvers; used when [qemuDns] is empty/"auto" (QEMU direct-kernel boot). */
    val dnsServers: List<String> = emptyList(),
    val storageSizeGb: Int = 2,
    val storageAccessEnabled: Boolean = false,
    /** Share Downloads through the FTP server (ftp://10.0.2.2:2121/). */
    val ftpShareEnabled: Boolean = false,
    val qemuExtraArgs: String = "",
    /** Guest resolver list for `podroid.dns=` (Alpine direct-kernel boot only). */
    val qemuDns: String = "223.5.5.5",
    /** Keep the guest RTC tracking the host clock (`-rtc ...,clock=host`). */
    val qemuTimeSync: Boolean = true,
    /** Windows-specific extras; empty falls back to [qemuExtraArgs]. */
    // ── QEMU hardware configuration ──
    val cpuModel: String = "max",
    /** Empty = auto (virt for arm64, q35 for x86_64). */
    val machineType: String = "",
    val diskInterface: String = "virtio-blk",
    /** ISO bus: auto|usb|sata|scsi. auto = USB on arm64, SATA AHCI on x86_64. */
    val isoInterface: String = "auto",
    val diskCache: String = "writeback",
    val diskAio: String = "threads",
    val diskDiscard: String = "unmap",
    val diskDetectZeroes: String = "unmap",
    /** Optional second data disk. Empty = not attached. Never given a
     *  bootindex, so the first disk remains the boot device. */
    val secondDiskPath: String = "",
    /** Bus for [secondDiskPath]: virtio-blk|sata|scsi|nvme|usb. */
    val secondDiskInterface: String = "virtio-blk",
    /** Host sound card model ("none" disables audio entirely). */
    val soundCard: String = "none",
    val nicModel: String = "virtio-net-pci",
    val vgaModel: String = "std",
    /** Display device override: "auto" = arch×mode default; otherwise
     *  ramfb / virtio-gpu / ramfb+virtio-gpu / none, or an x86 VGA model
     *  (std / cirrus / vmware / qxl / virtio-vga). */
    val gpuMode: String = "auto",
    /** App-side switch for the experimental Neptune GPU 3D engine. */
    val neptuneLabEnabled: Boolean = false,
    val usbController: String = "qemu-xhci",
    val usbTablet: Boolean = true,
    val tcgThread: String = "multi",
    /** 0 = auto (512MB for ≥2GB RAM, 256MB otherwise). */
    val tbSizeMb: Int = 0,
    /** QEMU accelerator: "tcg" or "henge" (ARM64→ARM64 direct-translation
     *  engine, ~3.4× faster than TCG). Henge requires an aarch64 guest; on
     *  x86_64 the engine silently falls back to TCG. */
    val qemuAccel: String = "tcg",
    val highmem: Boolean = true,
    /** Share Downloads through virtiofs (vhost-user-fs) instead of virtio-9p. */
    val virtioFsEnabled: Boolean = false,
    val kernelExtraCmdline: String = "",
    val verboseLogging: Boolean = false,
    val x11Dpi: Int = 96,
    /** Guest framebuffer the display device advertises at BOOT (virtio-gpu
     *  `xres`/`yres`). 0 = leave QEMU's default (1280x800). Windows' ARM64
     *  virtio-gpu display-only driver reads the mode list only when it
     *  initialises, so a runtime RFB SetDesktopSize is ignored there and this
     *  is the only way to boot the guest at the phone's own aspect ratio
     *  (the fix for the permanent black bars on either side). */
    val guestDisplayW: Int = 0,
    val guestDisplayH: Int = 0,
    /** X11 viewer frame source. MEMFD activates the QEMU memfd display backend
     *  (raw-frame streaming over loopback TCP) instead of the RFB/ZRLE VNC path.
     *  Only meaningful when QEMU owns the display (Windows / LINUX+UEFI_DISK);
     *  the engine ignores it for an Alpine guest, which is seen through its own
     *  in-guest Xvnc. */
    val x11DisplayBackend: com.pxkf.qodroid.x11.DisplayBackend = com.pxkf.qodroid.x11.DisplayBackend.VNC,
    val usbPassthroughEnabled: Boolean = false,
    val bandwidthMbps: Int = 0,
    /** Busy-poll the disk iothread briefly after each I/O (QEMU poll-max-ns)
     *  to cut low-queue-depth random-I/O latency. Costs CPU/heat; default off. */
    val ioPollEnabled: Boolean = false,
    /** Comma list of CPU indexes to pin QEMU (and its vCPU threads) to
     *  ("6,7"); empty = no pinning. Passed to the launcher as
     *  PODROID_BIG_CORES, which calls sched_setaffinity() before exec. */
    val bindCores: String = "",
)
