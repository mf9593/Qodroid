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
    fun stop()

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
 * Engine-agnostic launch parameters. Strict superset of PodroidQemu.LaunchConfig
 * so existing call sites don't change.
 */
data class VmConfig(
    val ramMb: Int = 512,
    val cpus: Int = 1,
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
    /** Boot the attached ISO before the disk (installer first) on both UEFI paths. */
    val bootFromIso: Boolean = false,
    val androidIp: String = "unknown",
    val dnsServers: List<String> = emptyList(),
    val storageSizeGb: Int = 2,
    val storageAccessEnabled: Boolean = false,
    val qemuExtraArgs: String = "",
    /** Windows-specific extras; empty falls back to [qemuExtraArgs]. */
    val windowsQemuExtraArgs: String = "",
    // ── QEMU hardware configuration ──
    val cpuModel: String = "max",
    /** Empty = auto (virt for arm64, q35 for x86_64). */
    val machineType: String = "",
    val diskInterface: String = "virtio-blk",
    val diskCache: String = "writeback",
    val diskAio: String = "threads",
    val diskDiscard: String = "unmap",
    val diskDetectZeroes: String = "unmap",
    val nicModel: String = "virtio-net-pci",
    val vgaModel: String = "std",
    /** Display device override: "auto" = arch×mode default; otherwise
     *  ramfb / virtio-gpu / ramfb+virtio-gpu / none, or an x86 VGA model
     *  (std / cirrus / vmware / qxl / virtio-vga). */
    val gpuMode: String = "auto",
    val usbController: String = "qemu-xhci",
    val usbTablet: Boolean = true,
    val tcgThread: String = "multi",
    /** 0 = auto (512MB for ≥2GB RAM, 256MB otherwise). */
    val tbSizeMb: Int = 0,
    val highmem: Boolean = true,
    /** arm64 + Windows: add virtio-gpu-pci beside ramfb so the guest loads
     *  viogpu.sys and gets 2D acceleration for the desktop. Default on. */
    val viogpu2dEnabled: Boolean = true,
    val kernelExtraCmdline: String = "",
    val verboseLogging: Boolean = false,
    val x11Dpi: Int = 96,
    val usbPassthroughEnabled: Boolean = false,
    val bandwidthMbps: Int = 0,
    /** Comma list of CPU indexes to pin QEMU (and its vCPU threads) to
     *  ("6,7"); empty = no pinning. Passed to the launcher as
     *  PODROID_BIG_CORES, which calls sched_setaffinity() before exec. */
    val bindCores: String = "",
)
