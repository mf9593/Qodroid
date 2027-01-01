/*
 * Qodroid - Rootless Podman for Android
 * Copyright (C) 2024-2026 Podroid contributors
 *
 * ContentProvider answering `adb shell content call` for on-device test
 * automation: read VM state, switch backend, add/remove a port forward, list
 * backup archives, jump to a screen. Start/stop already exist as broadcast
 * intents (service/PodroidService.kt, VmControlReceiver) and are out of scope.
 *
 * adb shell content call --uri content://<applicationId>.control --method state
 *
 * The framework performs NO permission check on ContentProvider.call() itself,
 * so isCallerAllowed() below is the real gate; the manifest's
 * android:permission="android.permission.DUMP" is defense in depth only.
 */
package com.pxkf.qodroid.engine.control

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.BatteryManager
import android.os.Binder
import android.os.Bundle
import android.os.Process
import android.util.Log
import com.pxkf.qodroid.BuildConfig
import com.pxkf.qodroid.data.repository.AddRuleResult
import com.pxkf.qodroid.data.repository.PortForwardRepository
import com.pxkf.qodroid.data.repository.PortForwardRule
import com.pxkf.qodroid.data.repository.SettingsRepository
import com.pxkf.qodroid.engine.EngineHolder
import com.pxkf.qodroid.engine.EngineSelection
import com.pxkf.qodroid.engine.LinuxBootMode
import com.pxkf.qodroid.engine.NeptuneGpuLab
import com.pxkf.qodroid.engine.QemuCapabilities
import com.pxkf.qodroid.engine.VmArch
import com.pxkf.qodroid.engine.VmMode
import com.pxkf.qodroid.engine.VmState
import com.pxkf.qodroid.ui.navigation.Routes
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Routes `navigate` may jump to. Never `setup` (mid-wizard, jumping there is
 * meaningless) and never `terminal/x11` (a nested destination the terminal
 * screen pushes itself, not a standalone landing point).
 */
internal val ALLOWED_NAVIGATE_ROUTES = setOf(
    Routes.HOME,
    Routes.TERMINAL,
    Routes.SETTINGS,
    Routes.STATUS,
    Routes.PACKAGE_MANAGER,
    Routes.QEMU_SETTINGS,
)

/**
 * One parsed `call()` request. Kept free of Android types so [parseCommand]
 * is unit testable on the plain JVM.
 */
internal sealed class ControlCommand {
    object State : ControlCommand()
    data class SetBackend(val selection: EngineSelection) : ControlCommand()
    data class SetGpu(val gpu: String) : ControlCommand()
    data class SetAccel(val accel: String) : ControlCommand()
    data class SetQemu(val pairs: Map<String, String>) : ControlCommand()
    object QemuGet : ControlCommand()
    object Temp : ControlCommand()
    data class ForwardAdd(val rule: PortForwardRule) : ControlCommand()
    data class ForwardRemove(val rule: PortForwardRule) : ControlCommand()
    data class Navigate(val route: String) : ControlCommand()
    object UnknownMethod : ControlCommand()
    object UnknownRoute : ControlCommand()
    object BadArg : ControlCommand()
}

/** GPU modes accepted by `set-gpu`; mirrors the engine/UI option sets. */
private val VALID_GPU_MODES = setOf(
    "auto", "none", "ramfb", "virtio-gpu", "ramfb+virtio-gpu",
    "virtio-vga", "std", "cirrus", "vmware", "qxl", NeptuneGpuLab.MODE,
)

/** Accelerators accepted by `set-accel`; mirrors the engine/UI option sets. */
private val VALID_ACCELS = setOf("tcg", "henge")

/**
 * Keys `qemu-set` understands. A whitelist rather than free-form DataStore
 * writes: a typo has to fail loudly instead of looking applied, and the VM
 * knobs are the only ones a benchmark/perf run needs to sweep.
 *  accel | cpu | cpus | ram | tb | tcgthread | cache | aio | discard |
 *  detectzeroes | diskif | diskif2 | bind | gpu | neptune | highmem | sound | x11fps | x11scale | image
 */
internal val QEMU_SET_KEYS = setOf(
    "accel", "cpu", "cpus", "ram", "tb", "tcgthread", "cache", "aio",
    "discard", "detectzeroes", "diskif", "diskif2", "isoif", "bind", "gpu", "neptune", "highmem", "sound",
    "x11fps", "x11scale", "vmmode", "bootmode", "iopoll", "lowpower", "image",
)

/**
 * Parses `qemu-set`'s arg: `accel=henge cpu=cortex-a76 ram=4096`, space or
 * `;` separated. Null on any unknown key or valueless pair.
 */
internal fun parseQemuPairs(arg: String?): Map<String, String>? {
    val text = arg?.trim().orEmpty()
    if (text.isEmpty()) return null
    val pairs = LinkedHashMap<String, String>()
    for (part in text.split(WHITESPACE_OR_SEMICOLON)) {
        if (part.isEmpty()) continue
        val key = part.substringBefore('=').lowercase(Locale.ROOT)
        val value = part.substringAfter('=', "")
        if (key.isEmpty() || key !in QEMU_SET_KEYS || value.isEmpty()) return null
        pairs[key] = value
    }
    return pairs.ifEmpty { null }
}

private val WHITESPACE_OR_SEMICOLON = Regex("[\\s;]+")

/** Literals accepted as boolean-true in `qemu-set` (highmem and friends). */
private val TRUE_LITERALS = setOf("1", "true", "on", "yes")

/** Pure method+arg parser. */
internal fun parseCommand(method: String?, arg: String?): ControlCommand = when (method) {
    "state" -> ControlCommand.State
    "set-backend" -> {
        val selection = arg?.uppercase()?.let { name ->
            runCatching { EngineSelection.valueOf(name) }.getOrNull()
        }
        if (selection == null) ControlCommand.BadArg else ControlCommand.SetBackend(selection)
    }
    "set-gpu" -> {
        val gpu = arg?.takeIf { it in VALID_GPU_MODES }
        if (gpu == null) ControlCommand.BadArg else ControlCommand.SetGpu(gpu)
    }
    "set-accel" -> {
        val accel = arg?.takeIf { it in VALID_ACCELS }
        if (accel == null) ControlCommand.BadArg else ControlCommand.SetAccel(accel)
    }
    "qemu-get" -> ControlCommand.QemuGet
    "temp" -> ControlCommand.Temp
    "qemu-set" -> parseQemuPairs(arg)?.let { ControlCommand.SetQemu(it) } ?: ControlCommand.BadArg
    "forward-add" -> {
        val rule = arg?.let(PortForwardRule::deserialize)
        if (rule == null) ControlCommand.BadArg else ControlCommand.ForwardAdd(rule)
    }
    "forward-remove" -> {
        val rule = arg?.let(PortForwardRule::deserialize)
        if (rule == null) ControlCommand.BadArg else ControlCommand.ForwardRemove(rule)
    }
    "navigate" -> when {
        arg.isNullOrBlank() -> ControlCommand.BadArg
        arg !in ALLOWED_NAVIGATE_ROUTES -> ControlCommand.UnknownRoute
        else -> ControlCommand.Navigate(arg)
    }
    else -> ControlCommand.UnknownMethod
}

/**
 * Caller check: root, shell, or an app holding android.permission.DUMP. An
 * ordinary installed app is none of these, so it cannot flip the backend or
 * add a port forward (user forwards bind 0.0.0.0) through this provider.
 */
internal fun isCallerAllowed(uid: Int, hasDumpPermission: Boolean): Boolean =
    uid == Process.ROOT_UID || uid == Process.SHELL_UID || hasDumpPermission

/**
 * VmState -> explicit literal. Never javaClass.simpleName/::class.simpleName:
 * R8 obfuscates those in release builds and the obfuscated name would leak
 * into the adb reply.
 */
internal fun vmStateLiteral(state: VmState): String = when (state) {
    is VmState.Idle -> "idle"
    is VmState.Starting -> "starting"
    is VmState.Running -> "running"
    is VmState.Stopped -> "stopped"
    is VmState.Error -> "error"
}

/**
 * Accelerator QEMU will actually use. Henge is ARM64→ARM64 only, so an
 * x86_64 guest silently falls back to TCG even when the stored setting says
 * "henge" (mirrors QemuSettingsScreen's effectiveAccel and buildCommand()).
 */
internal fun effectiveQemuAccel(arch: VmArch, stored: String): String =
    if (arch == VmArch.X86_64) "tcg" else stored

/** Builds the `state` reply from plain inputs, so it's testable without
 *  Android or a live EngineHolder. */
internal fun formatStateReply(
    vmState: VmState,
    backendId: String,
    selection: EngineSelection,
    bootStage: String,
    forwards: List<PortForwardRule>,
    versionCode: Int,
): String {
    val stage = bootStage.replace(' ', '_')
    val forwardsField = if (forwards.isEmpty()) "none" else forwards.joinToString(",") { it.wire() }
    return "ok vm=${vmStateLiteral(vmState)} backend=$backendId selection=${selection.name} " +
        "stage=$stage forwards=$forwardsField vc=$versionCode"
}

/** `forward-add` outcome -> reply literal. */
internal fun formatAddRuleReply(result: AddRuleResult): String = when (result) {
    AddRuleResult.ADDED -> "ok added"
    AddRuleResult.RESERVED -> "error reserved"
    AddRuleResult.TABLE_FULL -> "error table-full"
}

/**
 * Buffered, replay-1 route bus: the provider emits, NavGraph collects. A Hilt
 * singleton so both sides reach the same instance without threading a
 * parameter through the whole nav graph.
 */
@Singleton
class ControlNavigator @Inject constructor() {
    private val _routes = MutableSharedFlow<String>(replay = 1, extraBufferCapacity = 1)
    val routes: SharedFlow<String> = _routes.asSharedFlow()
    fun requestNavigate(route: String) {
        _routes.tryEmit(route)
    }
}

/**
 * Dependencies ControlProvider.call() needs, resolved lazily per call: a
 * ContentProvider's onCreate() runs before Application.onCreate(), so Hilt's
 * SingletonComponent isn't installed yet and nothing may be injected there.
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface ControlProviderEntryPoint {
    fun settingsRepository(): SettingsRepository
    fun portForwardRepository(): PortForwardRepository
    fun engineHolder(): EngineHolder
    fun controlNavigator(): ControlNavigator
}

/**
 * `adb shell content call --uri content://<applicationId>.control --method <m> [--arg <a>]`
 *
 * Methods: state, set-backend, set-gpu, set-accel, qemu-get, qemu-set,
 * forward-add, forward-remove, backups, navigate.
 * Reply is a Bundle with one String key "result": "ok ..." on success,
 * "error ..." on failure.
 */
class ControlProvider : ContentProvider() {

    // Runs before Application.onCreate() - nothing may be injected or touched
    // here. Dependencies are resolved lazily inside call() instead.
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val ctx = context
        if (ctx == null || !isCallerAllowed(Binder.getCallingUid(), hasDumpPermission(ctx))) {
            return replyBundle("error denied")
        }
        return try {
            runBlocking { replyBundle(execute(ctx, method, arg)) }
        } catch (e: Exception) {
            Log.w(TAG, "call failed: method=$method", e)
            replyBundle("error ${e.message ?: "internal error"}")
        }
    }

    private fun hasDumpPermission(ctx: Context): Boolean =
        ctx.checkCallingPermission(android.Manifest.permission.DUMP) == PackageManager.PERMISSION_GRANTED

    private suspend fun execute(ctx: Context, method: String, arg: String?): String {
        val ep = EntryPointAccessors.fromApplication(ctx, ControlProviderEntryPoint::class.java)
        return when (val command = parseCommand(method, arg)) {
            ControlCommand.State -> handleState(ep)
            is ControlCommand.SetBackend -> handleSetBackend(ep, command.selection)
            is ControlCommand.SetGpu -> handleSetGpu(ep, command.gpu)
            is ControlCommand.SetAccel -> handleSetAccel(ep, command.accel)
            is ControlCommand.SetQemu -> handleSetQemu(ep, command.pairs)
            ControlCommand.QemuGet -> handleQemuGet(ep)
            ControlCommand.Temp -> handleTemp(ctx)
            is ControlCommand.ForwardAdd -> handleForwardAdd(ep, command.rule)
            is ControlCommand.ForwardRemove -> handleForwardRemove(ep, command.rule)
            is ControlCommand.Navigate -> handleNavigate(ep, command.route)
            ControlCommand.UnknownMethod -> "error unknown-method"
            ControlCommand.UnknownRoute -> "error unknown-route"
            ControlCommand.BadArg -> "error bad-arg"
        }
    }

    private suspend fun handleState(ep: ControlProviderEntryPoint): String {
        val holder = ep.engineHolder()
        return formatStateReply(
            vmState = holder.state.value,
            backendId = holder.backendId,
            selection = ep.settingsRepository().getEngineSelectionSnapshot(),
            bootStage = holder.bootStage.value,
            forwards = ep.portForwardRepository().getRulesSnapshot(),
            versionCode = BuildConfig.VERSION_CODE,
        )
    }

    private suspend fun handleSetBackend(ep: ControlProviderEntryPoint, selection: EngineSelection): String {
        ep.settingsRepository().setEngineSelection(selection)
        return "ok selection=${selection.name}"
    }

    private suspend fun handleSetGpu(ep: ControlProviderEntryPoint, gpu: String): String {
        ep.settingsRepository().setQemuGpuMode(gpu)
        ep.settingsRepository().setQemuNeptuneLab(gpu == NeptuneGpuLab.MODE)
        return "ok gpu=$gpu"
    }

    private suspend fun handleSetAccel(ep: ControlProviderEntryPoint, accel: String): String {
        ep.settingsRepository().setQemuAccel(accel)
        return "ok accel=$accel"
    }

    /**
     * Bulk VM-knob write (`qemu-set --arg "accel=henge cpus=8"`). Goes through the
     * same repository setters the settings screen uses, so the next VM start picks
     * the values up exactly as if they had been tapped in.
     */
    private suspend fun handleSetQemu(ep: ControlProviderEntryPoint, pairs: Map<String, String>): String {
        val repo = ep.settingsRepository()
        val applied = mutableListOf<String>()
        for ((key, value) in pairs) {
            when (key) {
                "accel" -> repo.setQemuAccel(value)
                "cpu" -> repo.setQemuCpuModel(value)
                "cpus" -> repo.setVmCpus(value.toIntOrNull() ?: return "error bad-value cpus")
                "ram" -> repo.setVmRamMb(value.toIntOrNull() ?: return "error bad-value ram")
                "tb" -> repo.setQemuTbSizeMb(value.toIntOrNull() ?: return "error bad-value tb")
                "tcgthread" -> repo.setQemuTcgThread(value)
                "cache" -> repo.setQemuDiskCache(value)
                "aio" -> repo.setQemuDiskAio(value)
                "discard" -> repo.setQemuDiskDiscard(value)
                "detectzeroes" -> repo.setQemuDiskDetectZeroes(value)
                "diskif" -> repo.setQemuDiskInterface(value)
                "diskif2" -> repo.setQemuSecondDiskInterface(value)
                "isoif" -> repo.setQemuIsoInterface(value)
                "bind" -> repo.setQemuBindCores(value.takeUnless { it == "-" }.orEmpty())
                "gpu" -> {
                    repo.setQemuGpuMode(value)
                    repo.setQemuNeptuneLab(value == NeptuneGpuLab.MODE)
                }
                "neptune" -> {
                    val on = value in TRUE_LITERALS
                    repo.setQemuNeptuneLab(on)
                    if (on) {
                        repo.setQemuGpuMode(NeptuneGpuLab.MODE)
                    } else if (repo.getQemuGpuModeSnapshot() == NeptuneGpuLab.MODE) {
                        repo.setQemuGpuMode("auto")
                    }
                }
                "image" -> repo.setCustomImagePath(value)
                "highmem" -> repo.setQemuHighmem(value in TRUE_LITERALS)
                "lowpower" -> repo.setLowPowerMode(value in TRUE_LITERALS)
                "iopoll" -> repo.setQemuIoPoll(value in TRUE_LITERALS)
                "sound" -> repo.setQemuSoundCard(value)
                "x11fps" -> repo.setX11FpsLimit(value.toIntOrNull() ?: return "error bad-value x11fps")
                "x11scale" -> repo.setX11RenderScale(value.toIntOrNull() ?: return "error bad-value x11scale")
                "vmmode" -> repo.setVmMode(
                    runCatching { VmMode.valueOf(value.uppercase(Locale.ROOT)) }.getOrNull()
                        ?: return "error bad-value vmmode"
                )
                "bootmode" -> repo.setLinuxBootMode(
                    runCatching { LinuxBootMode.valueOf(value.uppercase(Locale.ROOT)) }.getOrNull()
                        ?: return "error bad-value bootmode"
                )
            }
            applied += "$key=$value"
        }
        return "ok ${applied.joinToString(" ")}"
    }

    private suspend fun handleQemuGet(ep: ControlProviderEntryPoint): String {
        val repo = ep.settingsRepository()
        val arch = repo.getVmArchSnapshot()
        val storedAccel = repo.getQemuAccelSnapshot()
        val effectiveAccel = effectiveQemuAccel(arch, storedAccel)
        return buildString {
            append("ok")
            // Effective accelerator (henge degrades to TCG for x86_64); the
            // stored setting is reported separately only when it differs.
            append(" accel=").append(effectiveAccel)
            if (effectiveAccel != storedAccel) append(" accel_setting=").append(storedAccel)
            append(" cpu=").append(repo.getQemuCpuModelSnapshot())
            append(" cpus=").append(repo.getVmCpusSnapshot())
            append(" ram=").append(repo.getVmRamMbSnapshot())
            append(" tb=").append(repo.getQemuTbSizeMbSnapshot())
            append(" tcgthread=").append(repo.getQemuTcgThreadSnapshot())
            append(" cache=").append(repo.getQemuDiskCacheSnapshot())
            append(" aio=").append(repo.getQemuDiskAioSnapshot())
            // Whether the bundled QEMU honours aio=native (it needs libaio). The
            // engine falls back to threads when false, so a stale "native" in the
            // dump above is not what actually ran.
            append(" aio_native=").append(
                context?.let { QemuCapabilities.supportsNativeAio(it, repo.getVmArchSnapshot()) } ?: false
            )
            append(" discard=").append(repo.getQemuDiskDiscardSnapshot())
            append(" detectzeroes=").append(repo.getQemuDiskDetectZeroesSnapshot())
            append(" diskif=").append(repo.getQemuDiskInterfaceSnapshot())
            append(" isoif=").append(repo.getQemuIsoInterfaceSnapshot())
            append(" gpu=").append(repo.getQemuGpuModeSnapshot())
            append(" neptune=").append(repo.getQemuNeptuneLabSnapshot())
            append(" highmem=").append(repo.getQemuHighmemSnapshot())
            append(" iopoll=").append(repo.getQemuIoPollSnapshot())
            append(" sound=").append(repo.getQemuSoundCardSnapshot())
            append(" bind=").append(repo.getQemuBindCoresSnapshot().ifEmpty { "-" })
        }
    }

    // EngineHolder already applies PortForwardRepository changes to the
    // running VM (its live rule-diff loop); calling the engine directly here
    // would double-apply, so go through the repository like the UI does.
    private suspend fun handleForwardAdd(ep: ControlProviderEntryPoint, rule: PortForwardRule): String =
        formatAddRuleReply(ep.portForwardRepository().addRule(rule))

    private suspend fun handleForwardRemove(ep: ControlProviderEntryPoint, rule: PortForwardRule): String {
        ep.portForwardRepository().removeRule(rule)
        return "ok removed"
    }

    private fun handleNavigate(ep: ControlProviderEntryPoint, route: String): String {
        ep.controlNavigator().requestNavigate(route)
        return "ok route=$route"
    }

    /**
     * Live thermal readout for perf/thermal runs: battery degrees Celsius plus the
     * hottest thermal zone, both from sources an unprivileged caller can't read
     * (shell gets EACCES on the battery node, so the app has to report it).
     */
    private fun handleTemp(ctx: Context): String {
        val intent = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val tenths = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        val battery = if (tenths == null || tenths == Int.MIN_VALUE) {
            "?"
        } else {
            String.format(Locale.ROOT, "%.1f", tenths / 10f)
        }
        var hottest = 0
        File("/sys/class/thermal").listFiles()?.forEach { zone ->
            val raw = runCatching { File(zone, "temp").readText().trim().toInt() }.getOrNull()
            if (raw != null && raw in 1..200_000 && raw > hottest) hottest = raw
        }
        val zone = if (hottest == 0) "?" else String.format(Locale.ROOT, "%.1f", hottest / 1000f)
        return "ok battery=$battery zone=$zone"
    }

    private fun replyBundle(result: String): Bundle = Bundle().apply { putString(RESULT_FIELD, result) }

    override fun query(
        uri: Uri,
        projection: Array<String>?,
        selection: String?,
        selectionArgs: Array<String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?): Int = 0

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?): Int = 0

    override fun getType(uri: Uri): String? = null

    companion object {
        private const val TAG = "ControlProvider"
        private const val RESULT_FIELD = "result"
    }
}
