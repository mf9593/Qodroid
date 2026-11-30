/*
 * Podroid - Rootless Podman for Android
 * Copyright (C) 2024-2026 Podroid contributors
 *
 * App-wide settings backed by DataStore.
 */
package com.pxkf.qodroid.data.repository

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.pxkf.qodroid.engine.EngineSelection
import com.pxkf.qodroid.engine.LinuxBootMode
import com.pxkf.qodroid.engine.VmArch
import com.pxkf.qodroid.engine.VmMode
import com.pxkf.qodroid.engine.avf.AvfCpuPolicy
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

// corruptionHandler: a CorruptionException (subclass of IOException) on read
// otherwise makes every edit{} throw forever with no self-heal. Resetting to
// empty preferences (defaults re-apply on next read) beats a permanently broken
// settings store. This only fires on genuine on-disk corruption, not on normal
// missing keys.
internal val Context.dataStore: DataStore<Preferences> by preferencesDataStore(
    name = "settings",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

@Singleton
class SettingsRepository @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    companion object {
        val KEY_DARK_THEME             = booleanPreferencesKey("dark_theme")
        val KEY_VM_RAM                 = intPreferencesKey("vm_ram_mb")
        val KEY_VM_CPUS                = intPreferencesKey("vm_cpus")
        val KEY_FONT_SIZE              = intPreferencesKey("terminal_font_size")
        val KEY_STORAGE_GB             = intPreferencesKey("storage_gb")
        val KEY_STORAGE_ACCESS_ENABLED = booleanPreferencesKey("storage_access_enabled")
        val KEY_SETUP_DONE             = booleanPreferencesKey("setup_done")
        val KEY_SSH_ENABLED            = booleanPreferencesKey("ssh_enabled")
        val KEY_AUTO_LOGIN             = booleanPreferencesKey("auto_login")
        val KEY_VM_ARCH                = stringPreferencesKey("vm_arch")
        /**
         * Check for app updates automatically at launch. On by default so a
         * newer release surfaces without the user hunting for the About button;
         * off silences it entirely (the manual check still works).
         */
        val KEY_AUTO_CHECK_UPDATES     = booleanPreferencesKey("auto_check_updates")
        /**
         * QEMU's built-in VNC server (`-vnc 127.0.0.1:1`). Distinct from the
         * guest Xvnc forward on 5900, which needs an x11vnc inside the guest and
         * so cannot serve a Windows guest.
         */
        val KEY_VNC_ENABLED            = booleanPreferencesKey("vnc_enabled")
        /**
         * Bind QEMU's VNC server to 0.0.0.0 instead of 127.0.0.1 so a second
         * device on the same network can connect. Off by default: the server has
         * no password, so exposing it hands any peer on the LAN a no-auth
         * desktop.
         */
        val KEY_VNC_EXPOSE             = booleanPreferencesKey("vnc_expose")
        /**
         * Boot the x86_64 guest through OVMF (true) or SeaBIOS (false).
         *
         * UEFI is the default because x86_64 Windows installs are EFI by
         * default, but a disk made without an EFI System Partition only boots
         * under SeaBIOS — and without this the only symptom is OVMF dropping to
         * the UEFI Shell with no way to say why.
         */
        val KEY_UEFI_ENABLED           = booleanPreferencesKey("uefi_enabled")
        val KEY_TERMINAL_COLOR_THEME   = stringPreferencesKey("terminal_color_theme")
        val KEY_TERMINAL_FONT          = stringPreferencesKey("terminal_font")
        val KEY_QEMU_EXTRA_ARGS        = stringPreferencesKey("qemu_extra_args")
        /** Windows-specific extras; empty falls back to the shared [KEY_QEMU_EXTRA_ARGS]. */
        val KEY_WINDOWS_QEMU_EXTRA_ARGS = stringPreferencesKey("windows_qemu_extra_args")
        // ── QEMU hardware configuration ──
        val KEY_QEMU_CPU_MODEL         = stringPreferencesKey("qemu_cpu_model")
        val KEY_QEMU_MACHINE_TYPE      = stringPreferencesKey("qemu_machine_type")
        val KEY_QEMU_DISK_INTERFACE    = stringPreferencesKey("qemu_disk_interface")
        val KEY_QEMU_DISK_CACHE        = stringPreferencesKey("qemu_disk_cache")
        val KEY_QEMU_DISK_AIO          = stringPreferencesKey("qemu_disk_aio")
        val KEY_QEMU_DISK_DISCARD      = stringPreferencesKey("qemu_disk_discard")
        val KEY_QEMU_DISK_DETECT_ZEROES = stringPreferencesKey("qemu_disk_detect_zeroes")
        val KEY_QEMU_NIC_MODEL         = stringPreferencesKey("qemu_nic_model")
        val KEY_QEMU_VGA_MODEL         = stringPreferencesKey("qemu_vga_model")
        val KEY_QEMU_GPU_MODE          = stringPreferencesKey("qemu_gpu_mode")
        val KEY_QEMU_USB_CONTROLLER    = stringPreferencesKey("qemu_usb_controller")
        val KEY_QEMU_USB_TABLET        = booleanPreferencesKey("qemu_usb_tablet")
        val KEY_QEMU_TCG_THREAD        = stringPreferencesKey("qemu_tcg_thread")
        val KEY_QEMU_TB_SIZE_MB        = intPreferencesKey("qemu_tb_size_mb")
        val KEY_QEMU_HIGHMEM           = booleanPreferencesKey("qemu_highmem")
        val KEY_QEMU_VIOGPU_2D         = booleanPreferencesKey("qemu_viogpu_2d")
        /** Comma list of CPU indexes QEMU is pinned to ("6,7"); "" = no pinning. */
        val KEY_QEMU_BIND_CORES        = stringPreferencesKey("qemu_bind_cores")
        val KEY_KERNEL_EXTRA_CMDLINE   = stringPreferencesKey("kernel_extra_cmdline")
        val KEY_SHOW_EXTRA_KEYS        = booleanPreferencesKey("show_extra_keys")
        val KEY_HAPTICS_ENABLED        = booleanPreferencesKey("haptics_enabled")
        val KEY_DYNAMIC_COLOR_ENABLED  = booleanPreferencesKey("dynamic_color_enabled")
        val KEY_LAST_BOOT_DURATION_MS  = longPreferencesKey("last_boot_duration_ms")
        val KEY_LAST_CONTAINER_COUNT   = intPreferencesKey("last_container_count")
        val KEY_ENGINE_SELECTION       = stringPreferencesKey("engine_selection")
        val KEY_VM_MODE                = stringPreferencesKey("vm_mode")
        val KEY_CUSTOM_IMAGE_PATH      = stringPreferencesKey("custom_image_path")
        // Per-arch Windows disk path, so ARM64 and x86_64 each remember their
        // own selection. KEY_CUSTOM_IMAGE_PATH is the pre-split legacy key,
        // migrated once into the arch that was active at upgrade time.
        val KEY_CUSTOM_IMAGE_PATH_ARM64 = stringPreferencesKey("custom_image_path_arm64")
        val KEY_CUSTOM_IMAGE_PATH_X86   = stringPreferencesKey("custom_image_path_x86")
        val KEY_LINUX_DISK_PATH        = stringPreferencesKey("linux_disk_path")
        val KEY_LINUX_ISO_PATH         = stringPreferencesKey("linux_iso_path")
        val KEY_LINUX_BOOT_MODE        = stringPreferencesKey("linux_boot_mode")
        val KEY_WINDOWS_ISO_PATH       = stringPreferencesKey("windows_iso_path")
        val KEY_BOOT_FROM_ISO          = booleanPreferencesKey("boot_from_iso")
        val KEY_AVF_HINT_DISMISSED      = booleanPreferencesKey("avf_hint_dismissed")
        val KEY_AVF_VERBOSE_LOGGING     = booleanPreferencesKey("avf_verbose_logging")
        // Per-device AVF vCPU cap discovered at runtime: on Tensor G3/G4 the
        // MATCH_HOST topology resets the guest in early boot above a certain core
        // count (issue #29). AvfEngine steps this down on an early-boot reset and
        // persists it so later launches go straight to the count that boots.
        // 0 (AvfCpuPolicy.NO_CAP) = none discovered yet; cleared when the user
        // changes the CPU-count setting so the new value is re-probed.
        val KEY_AVF_CPU_CAP             = intPreferencesKey("avf_cpu_cap")
        val KEY_USB_PASSTHROUGH_ENABLED = booleanPreferencesKey("usb_passthrough_enabled")
        val KEY_LOAD_BALANCE_ENABLED    = booleanPreferencesKey("load_balance_enabled")
        /** Guest egress cap via `podroid.bandwidth=` cmdline + tc. 0 = unlimited. */
        val KEY_BANDWIDTH_MBPS          = intPreferencesKey("bandwidth_mbps")
        /** Start the VM automatically on BOOT_COMPLETED. Read by VmControlReceiver. */
        val KEY_AUTOSTART_ON_BOOT       = booleanPreferencesKey("autostart_on_boot")
        val KEY_CLEAR_QEMU_LOG_ON_BOOT  = booleanPreferencesKey("clear_qemu_log_on_boot")
        /**
         * Registry mirror host for pulling Docker Hub images; "" = direct.
         * Only referenced by the container-backup page for now.
         */
        val KEY_IMAGE_MIRROR            = stringPreferencesKey("image_mirror_registry")

        val KEY_X11_RES_MODE        = stringPreferencesKey("x11_resolution_mode")
        val KEY_X11_RES_PRESET      = stringPreferencesKey("x11_resolution_preset")
        val KEY_X11_PRESET_LANDSCAPE = booleanPreferencesKey("x11_preset_landscape")
        val KEY_X11_CUSTOM_W        = intPreferencesKey("x11_custom_w")
        val KEY_X11_CUSTOM_H        = intPreferencesKey("x11_custom_h")
        val KEY_X11_TOUCH_MODE      = stringPreferencesKey("x11_touch_mode")
        val KEY_X11_TP_SENSITIVITY  = stringPreferencesKey("x11_tp_sensitivity") // float as string, DataStore has no float key helper used here
        val KEY_X11_TP_ACCEL        = booleanPreferencesKey("x11_tp_accel")
        val KEY_X11_FULLSCREEN      = booleanPreferencesKey("x11_fullscreen_default")
        val KEY_X11_ROTATION        = stringPreferencesKey("x11_rotation_lock")
        val KEY_X11_SHOW_EXTRA_KEYS = booleanPreferencesKey("x11_show_extra_keys")
        val KEY_X11_DPI             = intPreferencesKey("x11_dpi")
        val KEY_X11_RENDER_SCALE    = intPreferencesKey("x11_render_scale")
        val KEY_X11_FPS_LIMIT       = intPreferencesKey("x11_fps_limit")
        val KEY_X11_EXTRA_KEY_ROWS  = stringPreferencesKey("x11_extra_key_rows")
        val KEY_X11_EXTRA_KEY_TRANSLUCENT = booleanPreferencesKey("x11_extra_key_translucent")
        val KEY_X11_DISPLAY_ASPECT  = stringPreferencesKey("x11_display_aspect")
        val KEY_LANGUAGE              = stringPreferencesKey("language")

        /**
         * Default tunable QEMU args — CPU model, accel tuning, RNG source, overcommit.
         *
         * `-cpu max,sve=off`: keeps LSE atomics, AES/SHA crypto, BTI, PAC, CRC32 —
         * everything Node/Podman/etc. actually use — but drops SVE's variable-length
         * vector instructions (and SVE2 with it), which are expensive to TCG-translate
         * (every SVE op has many length-encoded variants) and rarely used outside HPC.
         *
         * `tb-size=512`: 512 MiB translation block cache (was 256 MiB). JIT-heavy
         * guests like V8 recompile their own bytecode often, and TCG re-translates
         * that machine code each time it falls out of cache. Larger cache = fewer
         * re-translations. 512 MiB picked as a balance — enough for Node + npm hot
         * paths without ballooning the QEMU process on phones with tight RAM.
         */
        const val DEFAULT_QEMU_EXTRA_ARGS =
            "-cpu max,sve=off,pauth-impdef=on " +
            "-accel tcg,thread=multi,tb-size=512 " +
            "-object rng-random,id=rng0,filename=/dev/urandom " +
            "-device virtio-rng-pci,rng=rng0 " +
            "-overcommit mem-lock=off"

        /**
         * Windows-mode extras. No -cpu/-accel here: the engine emits its own
         * qemu64 CPU and TCG accel for x86, and the ARM-tuned values in the
         * shared default would be stripped anyway. What remains is portable.
         */
        const val DEFAULT_WINDOWS_QEMU_EXTRA_ARGS =
            "-object rng-random,id=rng0,filename=/dev/urandom " +
            "-device virtio-rng-pci,rng=rng0 " +
            "-overcommit mem-lock=off"

        /**
         * Default extra kernel cmdline — quiet boot + TCG-safe mitigations.
         * `elevator=` is deprecated since Linux 5.0; podroid-bootstrap sets the I/O
         * scheduler per-device via sysfs instead.
         */
        const val DEFAULT_KERNEL_EXTRA_CMDLINE = "loglevel=1 quiet mitigations=off"
    }

    private fun <T> pref(key: Preferences.Key<T>, default: T): Flow<T> =
        context.dataStore.data
            .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
            .map { it[key] ?: default }

    private suspend fun <T> set(key: Preferences.Key<T>, value: T) =
        context.dataStore.edit { it[key] = value }

    val darkTheme            = pref(KEY_DARK_THEME, true)
    val vmRamMb              = pref(KEY_VM_RAM, 512)
    // 2 vCPUs lets multi-threaded TCG (`thread=multi`) actually schedule
    // across two host threads. With 1 vCPU the accel falls back to
    // single-thread translation regardless of the flag, so most CPU-bound
    // guest workloads (Node, npm install, Podman/Docker layer extraction)
    // see a meaningful uplift just from this default change.
    val vmCpus               = pref(KEY_VM_CPUS, 2)
    val terminalFontSize     = pref(KEY_FONT_SIZE, 20)
    val storageSizeGb        = pref(KEY_STORAGE_GB, 2)
    val storageAccessEnabled = pref(KEY_STORAGE_ACCESS_ENABLED, false)
    val isSetupDone          = pref(KEY_SETUP_DONE, false)
    val sshEnabled           = pref(KEY_SSH_ENABLED, false)
    val autoLogin            = pref(KEY_AUTO_LOGIN, false)
    val autoCheckUpdates     = pref(KEY_AUTO_CHECK_UPDATES, true)
    // Default on: with it off and the guest Xvnc forward suppressed, a Windows
    // guest has no display path at all. QEMU's VNC is loopback-only with no
    // auth, so it is not exposed off-device either way.
    val vncEnabled           = pref(KEY_VNC_ENABLED, true)
    val vncExpose            = pref(KEY_VNC_EXPOSE, false)
    val uefiEnabled          = pref(KEY_UEFI_ENABLED, true)
    val terminalColorTheme   = pref(KEY_TERMINAL_COLOR_THEME, "default")
    val terminalFont         = pref(KEY_TERMINAL_FONT, "default")
    val qemuExtraArgs        = pref(KEY_QEMU_EXTRA_ARGS, DEFAULT_QEMU_EXTRA_ARGS)
    val windowsQemuExtraArgs = pref(KEY_WINDOWS_QEMU_EXTRA_ARGS, DEFAULT_WINDOWS_QEMU_EXTRA_ARGS)
    // ── QEMU hardware flows ──
    val qemuCpuModel         = pref(KEY_QEMU_CPU_MODEL, "max")
    val qemuMachineType      = pref(KEY_QEMU_MACHINE_TYPE, "")
    val qemuDiskInterface    = pref(KEY_QEMU_DISK_INTERFACE, "virtio-blk")
    val qemuDiskCache        = pref(KEY_QEMU_DISK_CACHE, "writeback")
    val qemuDiskAio          = pref(KEY_QEMU_DISK_AIO, "threads")
    val qemuDiskDiscard      = pref(KEY_QEMU_DISK_DISCARD, "unmap")
    val qemuDiskDetectZeroes = pref(KEY_QEMU_DISK_DETECT_ZEROES, "unmap")
    val qemuNicModel         = pref(KEY_QEMU_NIC_MODEL, "virtio-net-pci")
    val qemuVgaModel         = pref(KEY_QEMU_VGA_MODEL, "std")
    /** Display override: "auto" (arch×mode default), ramfb, virtio-gpu,
     *  ramfb+virtio-gpu, none, or an x86 VGA model (std/cirrus/vmware/qxl/virtio-vga). */
    val qemuGpuMode          = pref(KEY_QEMU_GPU_MODE, "auto")
    val qemuUsbController    = pref(KEY_QEMU_USB_CONTROLLER, "qemu-xhci")
    val qemuUsbTablet        = pref(KEY_QEMU_USB_TABLET, true)
    val qemuTcgThread        = pref(KEY_QEMU_TCG_THREAD, "multi")
    val qemuTbSizeMb         = pref(KEY_QEMU_TB_SIZE_MB, 0)
    val qemuHighmem          = pref(KEY_QEMU_HIGHMEM, true)
    val qemuViogpu2d         = pref(KEY_QEMU_VIOGPU_2D, true)
    val qemuBindCores        = pref(KEY_QEMU_BIND_CORES, "")
    val kernelExtraCmdline   = pref(KEY_KERNEL_EXTRA_CMDLINE, DEFAULT_KERNEL_EXTRA_CMDLINE)
    val showExtraKeys        = pref(KEY_SHOW_EXTRA_KEYS, true)
    val hapticsEnabled       = pref(KEY_HAPTICS_ENABLED, true)
    val dynamicColorEnabled  = pref(KEY_DYNAMIC_COLOR_ENABLED, false)
    val lastBootDurationMs   = pref(KEY_LAST_BOOT_DURATION_MS, 0L)
    // Routed through pref() so a corrupted store emits the "auto" default instead
    // of throwing into LanguageManager's locale collector.
    val language: Flow<String> = pref(KEY_LANGUAGE, "auto")
    val avfHintDismissed     = pref(KEY_AVF_HINT_DISMISSED, false)
    val avfCpuCap            = pref(KEY_AVF_CPU_CAP, 0)
    val usbPassthroughEnabled = pref(KEY_USB_PASSTHROUGH_ENABLED, false)
    val loadBalanceEnabled    = pref(KEY_LOAD_BALANCE_ENABLED, false)
    val bandwidthMbps         = pref(KEY_BANDWIDTH_MBPS, 0)
    val autostartOnBoot       = pref(KEY_AUTOSTART_ON_BOOT, false)
    val clearQemuLogOnBoot    = pref(KEY_CLEAR_QEMU_LOG_ON_BOOT, true)
    /** Registry mirror host for Docker Hub pulls ("" = direct Docker Hub). */
    val imageMirrorRegistry   = pref(KEY_IMAGE_MIRROR, "")
    val avfVerboseLogging: Flow<Boolean> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(androidx.datastore.preferences.core.emptyPreferences()) else throw e }
        .map { prefs -> prefs[KEY_AVF_VERBOSE_LOGGING] ?: false }
    val engineSelection: Flow<EngineSelection> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(androidx.datastore.preferences.core.emptyPreferences()) else throw e }
        .map { prefs ->
            runCatching { EngineSelection.valueOf(prefs[KEY_ENGINE_SELECTION] ?: "AUTO") }
                .getOrDefault(EngineSelection.AUTO)
        }

    /** Boot profile: the built-in Alpine Linux VM, or a user-supplied image
     *  (qcow2/raw/ISO) such as Windows on ARM. Persisted so the last chosen
     *  profile survives restarts. */
    val vmMode: Flow<VmMode> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(androidx.datastore.preferences.core.emptyPreferences()) else throw e }
        .map { prefs ->
            runCatching { VmMode.valueOf(prefs[KEY_VM_MODE] ?: "LINUX") }
                .getOrDefault(VmMode.LINUX)
        }

    /** Guest architecture: ARM64 (native) or x86_64 (TCG emulation). */
    val vmArch: Flow<VmArch> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(androidx.datastore.preferences.core.emptyPreferences()) else throw e }
        .map { prefs ->
            runCatching { VmArch.valueOf(prefs[KEY_VM_ARCH] ?: "ARM64") }
                .getOrDefault(VmArch.ARM64)
        }

    /** Absolute path of the user-selected Windows image (qcow2/raw/ISO) for the
     *  currently selected guest architecture. Per-arch storage: switching
     *  ARM64 ↔ x86_64 shows each arch's own remembered selection. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val customImagePath: Flow<String> = vmArch.flatMapLatest { arch ->
        pref(if (arch == VmArch.X86_64) KEY_CUSTOM_IMAGE_PATH_X86 else KEY_CUSTOM_IMAGE_PATH_ARM64, "")
    }

    /** LINUX+UEFI_DISK: user-imported disk image (qcow2/raw/img), independent
     *  of [customImagePath] so Linux and Windows selections never clobber. */
    val linuxDiskPath: Flow<String> = pref(KEY_LINUX_DISK_PATH, "")

    /** LINUX+UEFI_DISK: optional installer ISO attached as a CD-ROM. */
    val linuxIsoPath: Flow<String> = pref(KEY_LINUX_ISO_PATH, "")

    /** WINDOWS: optional installer ISO attached as a CD-ROM, independent of
     *  [customImagePath] and of the Linux ISO selection. */
    val windowsIsoPath: Flow<String> = pref(KEY_WINDOWS_ISO_PATH, "")

    /** Boot order for the UEFI disk paths (Windows + Linux UEFI_DISK): true
     *  boots the attached ISO first (installer), false boots the disk first. */
    val bootFromIso: Flow<Boolean> = pref(KEY_BOOT_FROM_ISO, false)

    /** LINUX mode payload: built-in Alpine (direct-kernel) vs. UEFI + imported disk. */
    val linuxBootMode: Flow<LinuxBootMode> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(androidx.datastore.preferences.core.emptyPreferences()) else throw e }
        .map { prefs ->
            runCatching { LinuxBootMode.valueOf(prefs[KEY_LINUX_BOOT_MODE] ?: "ALPINE") }
                .getOrDefault(LinuxBootMode.ALPINE)
        }

    suspend fun setDarkTheme(value: Boolean)             = set(KEY_DARK_THEME, value)
    suspend fun setVmRamMb(value: Int)                   = set(KEY_VM_RAM, value)
    suspend fun setVmCpus(value: Int) {
        // One transaction so a collector never observes the new CPU count paired
        // with the stale cap, and a process death between the two writes can't
        // persist that inconsistent pair (which would defeat the re-probe). A
        // manual CPU-count change re-probes from scratch: drop any AVF cap
        // discovered for the previous value (see KEY_AVF_CPU_CAP).
        context.dataStore.edit {
            it[KEY_VM_CPUS] = value
            it[KEY_AVF_CPU_CAP] = AvfCpuPolicy.NO_CAP
        }
    }
    suspend fun setTerminalFontSize(value: Int)          = set(KEY_FONT_SIZE, value)
    suspend fun setAutoLogin(value: Boolean)             = set(KEY_AUTO_LOGIN, value)
    suspend fun setStorageSizeGb(value: Int)             = set(KEY_STORAGE_GB, value)
    suspend fun setStorageAccessEnabled(value: Boolean)  = set(KEY_STORAGE_ACCESS_ENABLED, value)
    suspend fun setSshEnabled(value: Boolean)            = set(KEY_SSH_ENABLED, value)
    suspend fun setAutoCheckUpdates(value: Boolean)       = set(KEY_AUTO_CHECK_UPDATES, value)
    suspend fun setVncEnabled(value: Boolean)            = set(KEY_VNC_ENABLED, value)
    suspend fun setVncExpose(value: Boolean)             = set(KEY_VNC_EXPOSE, value)
    suspend fun setUefiEnabled(value: Boolean)           = set(KEY_UEFI_ENABLED, value)
    suspend fun setTerminalColorTheme(value: String)     = set(KEY_TERMINAL_COLOR_THEME, value)
    suspend fun setTerminalFont(value: String)           = set(KEY_TERMINAL_FONT, value)
    suspend fun setQemuExtraArgs(value: String)          = set(KEY_QEMU_EXTRA_ARGS, value)
    suspend fun setWindowsQemuExtraArgs(value: String)   = set(KEY_WINDOWS_QEMU_EXTRA_ARGS, value)
    // ── QEMU hardware setters ──
    suspend fun setQemuCpuModel(value: String)           = set(KEY_QEMU_CPU_MODEL, value)
    suspend fun setQemuMachineType(value: String)        = set(KEY_QEMU_MACHINE_TYPE, value)
    suspend fun setQemuDiskInterface(value: String)      = set(KEY_QEMU_DISK_INTERFACE, value)
    suspend fun setQemuDiskCache(value: String)          = set(KEY_QEMU_DISK_CACHE, value)
    suspend fun setQemuDiskAio(value: String)            = set(KEY_QEMU_DISK_AIO, value)
    suspend fun setQemuDiskDiscard(value: String)        = set(KEY_QEMU_DISK_DISCARD, value)
    suspend fun setQemuDiskDetectZeroes(value: String)   = set(KEY_QEMU_DISK_DETECT_ZEROES, value)
    suspend fun setQemuNicModel(value: String)           = set(KEY_QEMU_NIC_MODEL, value)
    suspend fun setQemuVgaModel(value: String)           = set(KEY_QEMU_VGA_MODEL, value)
    suspend fun setQemuGpuMode(value: String)             = set(KEY_QEMU_GPU_MODE, value)
    suspend fun setQemuUsbController(value: String)      = set(KEY_QEMU_USB_CONTROLLER, value)
    suspend fun setQemuUsbTablet(value: Boolean)         = set(KEY_QEMU_USB_TABLET, value)
    suspend fun setQemuTcgThread(value: String)          = set(KEY_QEMU_TCG_THREAD, value)
    suspend fun setQemuTbSizeMb(value: Int)              = set(KEY_QEMU_TB_SIZE_MB, value)
    suspend fun setQemuHighmem(value: Boolean)           = set(KEY_QEMU_HIGHMEM, value)
    suspend fun setQemuViogpu2d(value: Boolean)          = set(KEY_QEMU_VIOGPU_2D, value)
    suspend fun setQemuBindCores(value: String)          = set(KEY_QEMU_BIND_CORES, value)
    suspend fun setKernelExtraCmdline(value: String)     = set(KEY_KERNEL_EXTRA_CMDLINE, value)
    suspend fun setShowExtraKeys(value: Boolean)         = set(KEY_SHOW_EXTRA_KEYS, value)
    suspend fun setHapticsEnabled(value: Boolean)        = set(KEY_HAPTICS_ENABLED, value)
    suspend fun setDynamicColorEnabled(value: Boolean)   = set(KEY_DYNAMIC_COLOR_ENABLED, value)
    suspend fun setLastBootDurationMs(value: Long)       = set(KEY_LAST_BOOT_DURATION_MS, value)
    suspend fun setLastContainerCount(value: Int)        = set(KEY_LAST_CONTAINER_COUNT, value)
    // Guest push over the host bridge (STATS verb) keeps this live; -1/missing means null.
    val lastContainerCount: Flow<Int?> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { (it[KEY_LAST_CONTAINER_COUNT] ?: -1).let { v -> if (v < 0) null else v } }
    suspend fun setLanguage(value: String)               = set(KEY_LANGUAGE, value)
    suspend fun setEngineSelection(value: EngineSelection) = set(KEY_ENGINE_SELECTION, value.name)
    suspend fun setVmMode(value: VmMode)                 = set(KEY_VM_MODE, value.name)
    suspend fun setVmArch(value: VmArch)                 = set(KEY_VM_ARCH, value.name)
    suspend fun setCustomImagePath(value: String) =
        set(if (vmArch.first() == VmArch.X86_64) KEY_CUSTOM_IMAGE_PATH_X86 else KEY_CUSTOM_IMAGE_PATH_ARM64, value)

    /** One-time migration: the pre-split [KEY_CUSTOM_IMAGE_PATH] value belonged
     *  to whichever arch was active when the user last picked it. Assign it to
     *  that arch's key and drop the legacy key so the other arch starts fresh. */
    suspend fun migrateLegacyCustomImagePath() {
        val legacy = context.dataStore.data.first()[KEY_CUSTOM_IMAGE_PATH] ?: return
        if (legacy.isEmpty()) return
        val archKey = if (vmArch.first() == VmArch.X86_64) KEY_CUSTOM_IMAGE_PATH_X86 else KEY_CUSTOM_IMAGE_PATH_ARM64
        context.dataStore.edit {
            if (it[archKey].isNullOrEmpty()) it[archKey] = legacy
            it.remove(KEY_CUSTOM_IMAGE_PATH)
        }
    }
    suspend fun setLinuxDiskPath(value: String)          = set(KEY_LINUX_DISK_PATH, value)
    suspend fun setLinuxIsoPath(value: String)           = set(KEY_LINUX_ISO_PATH, value)
    suspend fun setLinuxBootMode(value: LinuxBootMode)   = set(KEY_LINUX_BOOT_MODE, value.name)
    suspend fun setWindowsIsoPath(value: String)          = set(KEY_WINDOWS_ISO_PATH, value)
    suspend fun setBootFromIso(value: Boolean)            = set(KEY_BOOT_FROM_ISO, value)
    suspend fun setAvfHintDismissed(value: Boolean)      = set(KEY_AVF_HINT_DISMISSED, value)
    suspend fun setAvfVerboseLogging(value: Boolean)     = set(KEY_AVF_VERBOSE_LOGGING, value)
    suspend fun setAvfCpuCap(value: Int)                 = set(KEY_AVF_CPU_CAP, value)
    suspend fun setUsbPassthroughEnabled(value: Boolean) = set(KEY_USB_PASSTHROUGH_ENABLED, value)
    suspend fun setLoadBalanceEnabled(value: Boolean)    = set(KEY_LOAD_BALANCE_ENABLED, value)
    suspend fun setBandwidthMbps(value: Int)             = set(KEY_BANDWIDTH_MBPS, value.coerceAtLeast(0))
    suspend fun setAutostartOnBoot(value: Boolean)       = set(KEY_AUTOSTART_ON_BOOT, value)
    suspend fun setClearQemuLogOnBoot(value: Boolean)    = set(KEY_CLEAR_QEMU_LOG_ON_BOOT, value)
    suspend fun setImageMirrorRegistry(value: String)    = set(KEY_IMAGE_MIRROR, value.trim())

    /**
     * Persists all first-run setup choices in a single transaction so a process
     * kill mid-write can't leave a half-completed setup. Centralizes the write of
     * KEY_STORAGE_GB (the only key whose value can trigger storage resize) so it
     * has one choke point for validation; storage is clamped to >= 1 GB.
     */
    suspend fun completeSetup(
        storageSizeGb: Int,
        vmRamMb: Int,
        vmCpus: Int,
        sshEnabled: Boolean,
        storageAccessEnabled: Boolean,
        usbPassthroughEnabled: Boolean,
        loadBalanceEnabled: Boolean,
        bandwidthMbps: Int,
    ) {
        context.dataStore.edit {
            it[KEY_STORAGE_GB] = storageSizeGb.coerceAtLeast(1)
            it[KEY_VM_RAM] = vmRamMb.coerceAtLeast(512)
            it[KEY_VM_CPUS] = vmCpus.coerceAtLeast(1)
            it[KEY_SSH_ENABLED] = sshEnabled
            it[KEY_STORAGE_ACCESS_ENABLED] = storageAccessEnabled
            it[KEY_USB_PASSTHROUGH_ENABLED] = usbPassthroughEnabled
            it[KEY_LOAD_BALANCE_ENABLED] = loadBalanceEnabled
            it[KEY_BANDWIDTH_MBPS] = bandwidthMbps.coerceAtLeast(0)
            it[KEY_SETUP_DONE] = true
        }
    }

    val x11Settings: kotlinx.coroutines.flow.Flow<com.pxkf.qodroid.x11.X11Settings> = context.dataStore.data
        .catch { e -> if (e is IOException) emit(androidx.datastore.preferences.core.emptyPreferences()) else throw e }
        .map { p ->
        com.pxkf.qodroid.x11.X11Settings(
            resolutionMode = runCatching { com.pxkf.qodroid.x11.ResolutionMode.valueOf(p[KEY_X11_RES_MODE] ?: "MATCH") }.getOrDefault(com.pxkf.qodroid.x11.ResolutionMode.MATCH),
            preset = runCatching { com.pxkf.qodroid.x11.ResolutionPreset.valueOf(p[KEY_X11_RES_PRESET] ?: "R1080P") }.getOrDefault(com.pxkf.qodroid.x11.ResolutionPreset.R1080P),
            presetLandscape = p[KEY_X11_PRESET_LANDSCAPE] ?: true,
            customW = p[KEY_X11_CUSTOM_W] ?: 1280,
            customH = p[KEY_X11_CUSTOM_H] ?: 720,
            touchMode = runCatching { com.pxkf.qodroid.x11.TouchMode.valueOf(p[KEY_X11_TOUCH_MODE] ?: "TRACKPAD") }.getOrDefault(com.pxkf.qodroid.x11.TouchMode.TRACKPAD),
            trackpadSensitivity = (p[KEY_X11_TP_SENSITIVITY]?.toFloatOrNull() ?: 1.5f),
            trackpadAccel = p[KEY_X11_TP_ACCEL] ?: true,
            fullscreenDefault = p[KEY_X11_FULLSCREEN] ?: false,
            rotationLock = runCatching { com.pxkf.qodroid.x11.RotationLock.valueOf(p[KEY_X11_ROTATION] ?: "AUTO") }.getOrDefault(com.pxkf.qodroid.x11.RotationLock.AUTO),
            displayAspect = runCatching { com.pxkf.qodroid.x11.DisplayAspect.valueOf(p[KEY_X11_DISPLAY_ASPECT] ?: "AUTO") }.getOrDefault(com.pxkf.qodroid.x11.DisplayAspect.AUTO),
            showExtraKeys = p[KEY_X11_SHOW_EXTRA_KEYS] ?: true,
            dpi = p[KEY_X11_DPI] ?: 96,
            renderScale = (p[KEY_X11_RENDER_SCALE] ?: 100).let { if (it == 100 || it == 75 || it == 50) it else 100 },
            fpsLimit = (p[KEY_X11_FPS_LIMIT] ?: 30).let { if (it == 30 || it == 40 || it == 60) it else 30 },
            extraKeyRows = parseExtraKeyRows(p[KEY_X11_EXTRA_KEY_ROWS]),
            extraKeyTranslucent = p[KEY_X11_EXTRA_KEY_TRANSLUCENT] ?: true,
        )
    }

    /** Fold pre- and post-physical-keyboard enum values into the two-mode set
     *  (SINGLE/MULTI) so persisted settings don't crash the parse. */
    private fun parseExtraKeyRows(v: String?): com.pxkf.qodroid.x11.ExtraKeyRows = when (v) {
        "SINGLE" -> com.pxkf.qodroid.x11.ExtraKeyRows.SINGLE
        "MULTI", "DOUBLE", "DEFAULT", "KEYBOARD", null -> com.pxkf.qodroid.x11.ExtraKeyRows.MULTI
        else -> com.pxkf.qodroid.x11.ExtraKeyRows.MULTI
    }

    suspend fun setX11ResolutionMode(v: String) = set(KEY_X11_RES_MODE, v)
    suspend fun setX11Preset(v: String) = set(KEY_X11_RES_PRESET, v)
    suspend fun setX11PresetLandscape(v: Boolean) = set(KEY_X11_PRESET_LANDSCAPE, v)
    suspend fun setX11Custom(w: Int, h: Int) {
        context.dataStore.edit { it[KEY_X11_CUSTOM_W] = w; it[KEY_X11_CUSTOM_H] = h }
    }
    suspend fun setX11TouchMode(v: String) = set(KEY_X11_TOUCH_MODE, v)
    suspend fun setX11TrackpadSensitivity(v: Float) = set(KEY_X11_TP_SENSITIVITY, v.toString())
    suspend fun setX11TrackpadAccel(v: Boolean) = set(KEY_X11_TP_ACCEL, v)
    suspend fun setX11Fullscreen(v: Boolean) = set(KEY_X11_FULLSCREEN, v)
    suspend fun setX11Rotation(v: String) = set(KEY_X11_ROTATION, v)
    suspend fun setX11ShowExtraKeys(v: Boolean) = set(KEY_X11_SHOW_EXTRA_KEYS, v)
    suspend fun setX11Dpi(v: Int) = set(KEY_X11_DPI, v)
    suspend fun setX11RenderScale(v: Int) = set(KEY_X11_RENDER_SCALE, v)
    suspend fun setX11FpsLimit(v: Int) = set(KEY_X11_FPS_LIMIT, v)
    suspend fun setX11ExtraKeyRows(v: String) = set(KEY_X11_EXTRA_KEY_ROWS, v)
    suspend fun setX11ExtraKeyTranslucent(v: Boolean) = set(KEY_X11_EXTRA_KEY_TRANSLUCENT, v)
    suspend fun setX11DisplayAspect(v: String) = set(KEY_X11_DISPLAY_ASPECT, v)
    suspend fun getX11DpiSnapshot() = (x11Settings.first()).dpi
    suspend fun getLanguageSnapshot()                    = language.first()

    // Snapshots used by non-Compose call sites (PodroidService, exporters).
    suspend fun getSshEnabledSnapshot()           = sshEnabled.first()
    suspend fun getVncEnabledSnapshot()           = vncEnabled.first()
    suspend fun getVncExposeSnapshot()            = vncExpose.first()
    suspend fun getUefiEnabledSnapshot()          = uefiEnabled.first()
    suspend fun getVmRamMbSnapshot()              = vmRamMb.first()
    suspend fun getVmCpusSnapshot()               = vmCpus.first()
    suspend fun getStorageSizeGbSnapshot()        = storageSizeGb.first()
    suspend fun getStorageAccessEnabledSnapshot() = storageAccessEnabled.first()
    suspend fun getTerminalColorThemeSnapshot()   = terminalColorTheme.first()
    suspend fun getTerminalFontSnapshot()         = terminalFont.first()
    suspend fun getQemuExtraArgsSnapshot()        = qemuExtraArgs.first()
    suspend fun getWindowsQemuExtraArgsSnapshot() = windowsQemuExtraArgs.first()
    // ── QEMU hardware snapshots ──
    suspend fun getQemuCpuModelSnapshot()         = qemuCpuModel.first()
    suspend fun getQemuMachineTypeSnapshot()      = qemuMachineType.first()
    suspend fun getQemuDiskInterfaceSnapshot()    = qemuDiskInterface.first()
    suspend fun getQemuDiskCacheSnapshot()        = qemuDiskCache.first()
    suspend fun getQemuDiskAioSnapshot()          = qemuDiskAio.first()
    suspend fun getQemuDiskDiscardSnapshot()      = qemuDiskDiscard.first()
    suspend fun getQemuDiskDetectZeroesSnapshot() = qemuDiskDetectZeroes.first()
    suspend fun getQemuNicModelSnapshot()         = qemuNicModel.first()
    suspend fun getQemuVgaModelSnapshot()         = qemuVgaModel.first()
    suspend fun getQemuGpuModeSnapshot()          = qemuGpuMode.first()
    suspend fun getQemuUsbControllerSnapshot()    = qemuUsbController.first()
    suspend fun getQemuUsbTabletSnapshot()        = qemuUsbTablet.first()
    suspend fun getQemuTcgThreadSnapshot()        = qemuTcgThread.first()
    suspend fun getQemuTbSizeMbSnapshot()         = qemuTbSizeMb.first()
    suspend fun getQemuHighmemSnapshot()          = qemuHighmem.first()
    suspend fun getQemuViogpu2dSnapshot()         = qemuViogpu2d.first()
    suspend fun getQemuBindCoresSnapshot()        = qemuBindCores.first()
    suspend fun getKernelExtraCmdlineSnapshot()   = kernelExtraCmdline.first()
    suspend fun getEngineSelectionSnapshot()      = engineSelection.first()
    suspend fun getVmModeSnapshot()               = vmMode.first()
    suspend fun getVmArchSnapshot()               = vmArch.first()
    suspend fun getCustomImagePathSnapshot()      = customImagePath.first()
    suspend fun getWindowsIsoPathSnapshot()       = windowsIsoPath.first()
    suspend fun getBootFromIsoSnapshot()          = bootFromIso.first()
    suspend fun getLinuxBootModeSnapshot()        = linuxBootMode.first()
    suspend fun getLinuxDiskPathSnapshot()        = linuxDiskPath.first()
    suspend fun getLinuxIsoPathSnapshot()         = linuxIsoPath.first()
    suspend fun getAvfVerboseLoggingSnapshot()    = avfVerboseLogging.first()
    suspend fun getAvfCpuCapSnapshot()            = avfCpuCap.first()
    suspend fun getUsbPassthroughEnabledSnapshot() = usbPassthroughEnabled.first()
    suspend fun getBandwidthMbpsSnapshot()         = bandwidthMbps.first()
    suspend fun getAutostartOnBootSnapshot()       = autostartOnBoot.first()
    suspend fun getClearQemuLogOnBootSnapshot()    = clearQemuLogOnBoot.first()
}
