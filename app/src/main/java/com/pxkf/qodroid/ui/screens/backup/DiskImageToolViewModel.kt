/*
 * Qodroid - Rootless Podman for Android
 * Copyright (C) 2024-2026 Podroid contributors
 */
package com.pxkf.qodroid.ui.screens.backup

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pxkf.qodroid.R
import com.pxkf.qodroid.engine.EngineHolder
import com.pxkf.qodroid.engine.QemuImgRunner
import com.pxkf.qodroid.engine.VmState
import com.pxkf.qodroid.service.DiskImageConvertService
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

enum class DiskImageOperation { COMPRESS, DYNAMIC, EXPAND }

/**
 * Where the Disk Image tool writes its output. [SAME_AS_SOURCE] keeps the old
 * behaviour (a sibling of the input, handy for images that live in Downloads);
 * [APP_INTERNAL] writes into the app's private `files/disks` folder, which is
 * the fast f2fs volume a guest actually boots from; [DOWNLOADS] puts it in the
 * public Download folder so it can be pulled off the device.
 */
enum class OutputLocation { SAME_AS_SOURCE, APP_INTERNAL, DOWNLOADS }

/**
 * Target formats the Disk Image tool can write. qemu-img (packaged as
 * libqemu-img.so) supports all of these natively, so the tool is a general
 * "convert to any hypervisor format" utility — not just qcow2-in/qcow2-out.
 *
 * [qemuFormat] is the `-O` value passed to `qemu-img convert`; [extension] is
 * the output filename extension. Compression (`-c`) only applies to qcow2 —
 * qemu-img ignores it for the others — so the UI offers it only for [QCOW2].
 */
enum class DiskTargetFormat(val qemuFormat: String, val extension: String) {
    QCOW2("qcow2", "qcow2"),
    RAW("raw", "raw"),
    VMDK("vmdk", "vmdk"),
    VDI("vdi", "vdi"),
    VHD("vpc", "vhd"),
    VHDX("vhdx", "vhdx"),
    ;

    companion object {
        /** Same list, minus ISO, for the Disk Library's export/copy actions. */
        val DEFAULT = QCOW2
        fun fromQemuFormat(value: String): DiskTargetFormat =
            entries.firstOrNull { it.qemuFormat == value } ?: DEFAULT
    }
}

data class DiskImageToolUiState(
    val sourcePath: String = "",
    val sourceSize: Long = 0L,
    val operation: DiskImageOperation = DiskImageOperation.COMPRESS,
    val targetFormat: DiskTargetFormat = DiskTargetFormat.QCOW2,
    /** Where a converted image is written; same-folder by default. */
    val outputLocation: OutputLocation = OutputLocation.SAME_AS_SOURCE,
    /**
     * Output file name WITHOUT the extension (the format chip supplies it).
     * Editable, and never auto-overwritten: a name that already exists is
     * reported inline and blocks the start button, so the user renames instead
     * of silently replacing an image (qemu-img convert would truncate it).
     */
    val outputName: String = "",
    /** True once the user typed a name; auto-generated names then stop
     *  following operation/format changes. */
    val outputNameEdited: Boolean = false,
    /** A file already occupies [outputName] in the chosen folder. */
    val outputExists: Boolean = false,
    val running: Boolean = false,
    val progressBytes: Long = 0L,
    val resultOk: Boolean = false,
    val resultOutputName: String? = null,
    val resultBeforeSize: Long = 0L,
    val resultAfterSize: Long = 0L,
    val resultError: String? = null,
    val checkSummary: String? = null,
    /** EXPAND: the image's current virtual size, and the target typed by the user. */
    val virtualSize: Long = 0L,
    val expandSizeGiB: String = "",
    val needsExpandConfirm: Boolean = false,
)

@HiltViewModel
class DiskImageToolViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val engineHolder: EngineHolder,
) : ViewModel() {

    private val _uiState = MutableStateFlow(DiskImageToolUiState())
    val uiState: StateFlow<DiskImageToolUiState> = _uiState.asStateFlow()

    init {
        // The conversion lives in DiskImageConvertService (it must survive
        // this screen and keep a foreground priority); mirror its state here.
        viewModelScope.launch {
            DiskImageConvertService.state.collect { s ->
                _uiState.value = _uiState.value.copy(
                    running = s.running,
                    progressBytes = s.progressBytes,
                    resultOk = s.resultOk,
                    resultOutputName = s.resultOutputName,
                    resultBeforeSize = s.resultBeforeSize,
                    resultAfterSize = s.resultAfterSize,
                    resultError = s.resultError,
                    checkSummary = s.checkSummary,
                )
                // A finished conversion created its output, so the name now
                // collides; re-evaluate so the Start button flips to disabled
                // instead of failing silently on the next tap.
                if (!s.running) refreshOutputExists()
            }
        }
    }

    fun pickSource(path: String) {
        val file = File(path)
        val prev = _uiState.value
        val operation = prev.operation
        _uiState.value = DiskImageToolUiState(
            sourcePath = path,
            sourceSize = file.length(),
            operation = operation,
            targetFormat = prev.targetFormat,
            // Picking a different source must not silently undo "write to
            // Downloads / app-internal": the output folder is a sticky choice,
            // and resetting it here made the tool fall back to a sibling file.
            outputLocation = prev.outputLocation,
            expandSizeGiB = prev.expandSizeGiB,
            // A new source gets a fresh auto name; an edited one is stale.
            outputName = defaultBaseName(file, operation),
        )
        // EXPAND needs the guest-visible capacity, which is not the file length
        // for a qcow2; ask qemu-img for it.
        viewModelScope.launch {
            val v = QemuImgRunner(context).virtualSize(path)
            if (_uiState.value.sourcePath == path) {
                _uiState.value = _uiState.value.copy(virtualSize = v ?: 0L)
            }
            refreshOutputExists()
        }
    }

    fun setExpandSize(text: String) {
        _uiState.value = _uiState.value.copy(expandSizeGiB = text.filter { it.isDigit() }.take(4))
    }

    /** Validate and ask for confirmation; [confirmResize] then runs it. */
    fun requestResize() {
        val s = _uiState.value
        if (s.sourcePath.isBlank() || s.running) return
        val gib = s.expandSizeGiB.toLongOrNull()
        if (gib == null || gib <= 0) {
            _uiState.value = s.copy(resultError = context.getString(R.string.disk_image_tool_expand_need_size))
            return
        }
        val target = gib * 1024L * 1024L * 1024L
        // Refuse when the current capacity could not be read: qemu-img resize
        // would happily SHRINK the image, which loses data, and there would be
        // nothing to compare the target against.
        if (s.virtualSize <= 0) {
            _uiState.value = s.copy(resultError = context.getString(R.string.disk_image_tool_expand_unknown_size))
            return
        }
        if (target <= s.virtualSize) {
            _uiState.value = s.copy(resultError = context.getString(R.string.disk_image_tool_expand_too_small))
            return
        }
        if (vmRunning()) {
            _uiState.value = s.copy(resultError = context.getString(R.string.disk_image_tool_expand_vm_running))
            return
        }
        _uiState.value = s.copy(needsExpandConfirm = true)
    }

    fun confirmResize() {
        _uiState.value = _uiState.value.copy(needsExpandConfirm = false)
        val s = _uiState.value
        // The VM may have been started while the dialog was open; re-check.
        if (vmRunning()) {
            _uiState.value = s.copy(resultError = context.getString(R.string.disk_image_tool_expand_vm_running))
            return
        }
        val gib = s.expandSizeGiB.toLongOrNull() ?: return
        val target = gib * 1024L * 1024L * 1024L
        _uiState.value = s.copy(running = true, resultOk = false, resultError = null, progressBytes = 0)
        viewModelScope.launch {
            val runner = QemuImgRunner(context)
            val err = runner.resize(s.sourcePath, target)
            val after = if (err == null) runner.virtualSize(s.sourcePath) ?: target else s.virtualSize
            _uiState.value = _uiState.value.copy(
                running = false,
                resultOk = err == null,
                resultOutputName = File(s.sourcePath).name,
                resultBeforeSize = s.virtualSize,
                resultAfterSize = after,
                virtualSize = after,
                resultError = if (err == null) null
                    else context.getString(R.string.disk_image_tool_expand_failed) + ": " + err,
            )
        }
    }

    fun dismissResize() {
        _uiState.value = _uiState.value.copy(needsExpandConfirm = false)
    }

    /** True while either backend has an active VM (AVF does not write qemu.pid). */
    private fun vmRunning(): Boolean {
        val state = engineHolder.state.value
        if (state is VmState.Starting || state is VmState.Running) return true
        // qemu.pid survives app restarts; validate the pid is still our QEMU
        // (not a recycled pid) before treating it as a live VM.
        val pid = runCatching {
            File(context.filesDir, "qemu.pid").readText().trim().toInt()
        }.getOrNull() ?: return false
        if (!File("/proc/$pid").exists()) return false
        return runCatching {
            File("/proc/$pid/cmdline").readBytes().toString(Charsets.UTF_8)
                .contains("libqemu-system-")
        }.getOrDefault(false)
    }

    fun setOperation(operation: DiskImageOperation) {
        // The result line is operation-specific ("Converted" vs "Expanded");
        // carrying it across a chip change would label a convert as an expand.
        val next = _uiState.value.copy(
            operation = operation,
            resultOk = false,
            resultOutputName = null,
            resultError = null,
            checkSummary = null,
            needsExpandConfirm = false,
        )
        _uiState.value = autoName(next)
        refreshOutputExists()
    }

    /**
     * Switching the target format also drops back to DYNAMIC when compression
     * was selected: `-c` only affects qcow2, so leaving COMPRESS armed for a
     * raw/vmdk/... output would silently do nothing. qcow2 keeps whichever
     * operation the user picked.
     */
    fun setTargetFormat(format: DiskTargetFormat) {
        val next = _uiState.value.copy(
            targetFormat = format,
            operation = if (format == DiskTargetFormat.QCOW2) _uiState.value.operation
            else DiskImageOperation.DYNAMIC,
        )
        _uiState.value = autoName(next)
        refreshOutputExists()
    }

    /** Follows the operation/format suffix until the user edits the name. */
    private fun autoName(s: DiskImageToolUiState): DiskImageToolUiState {
        if (s.outputNameEdited || s.sourcePath.isBlank()) return s
        return s.copy(outputName = defaultBaseName(File(s.sourcePath), s.operation))
    }

    private fun defaultBaseName(src: File, operation: DiskImageOperation): String {
        val suffix = when (operation) {
            DiskImageOperation.COMPRESS -> "-compressed"
            DiskImageOperation.DYNAMIC -> "-dynamic"
            DiskImageOperation.EXPAND -> return src.nameWithoutExtension
        }
        return src.nameWithoutExtension + suffix
    }

    /**
     * The name the output will actually get: the typed one, minus the format
     * extension if the user included it (so "foo.qcow2" does not become
     * "foo.qcow2.qcow2").
     *
     * A blank field stays blank: it used to fall back to the auto-generated
     * name, so after the user cleared the field the preview showed a file name
     * they never typed and the collision warning could fire for it. The field is
     * seeded with the auto name whenever a source is picked, so there is nothing
     * to fall back to — an empty name is a real error the UI already reports.
     */
    private fun outputBaseName(s: DiskImageToolUiState = _uiState.value): String {
        val ext = s.targetFormat.extension
        val typed = s.outputName.trim().trimEnd('.')
        if (typed.isEmpty() || typed == "." || typed == "..") return ""
        return if (typed.length > ext.length + 1 &&
            typed.endsWith(".$ext", ignoreCase = true)
        ) {
            typed.dropLast(ext.length + 1).trimEnd('.')
        } else typed
    }

    /** Sets the output file name (extension stays tied to the format chip). */
    fun setOutputName(raw: String) {
        val cleaned = raw
            .replace('/', '_')
            .replace('\\', '_')
            .replace(':', '_')
            .filterNot { it.isISOControl() }
            .take(96)
        _uiState.value = _uiState.value.copy(
            outputName = cleaned,
            outputNameEdited = true,
            resultOk = false,
            resultOutputName = null,
            resultError = null,
        )
        refreshOutputExists()
    }

    /**
     * Re-checks whether the chosen output name is already taken. Called after
     * every input that changes the path (and on entering the screen), so the
     * inline warning and the disabled Start button stay honest.
     */
    fun refreshOutputExists() {
        val s = _uiState.value
        if (s.operation == DiskImageOperation.EXPAND || s.sourcePath.isBlank()) {
            if (s.outputExists) _uiState.value = s.copy(outputExists = false)
            return
        }
        viewModelScope.launch {
            val path = outputPath()
            // viewModelScope runs on Main: stat (and the mkdirs outputPath() may
            // do) must not happen there — a /sdcard stat on FUSE blocks long
            // enough to drop frames while the user types a name.
            val exists = withContext(Dispatchers.IO) {
                path.isNotBlank() && File(path).exists()
            }
            val cur = _uiState.value
            // The name may have changed while this check was in flight; only
            // apply the result if it still describes the current output.
            if (outputPath() != path) return@launch
            if (cur.operation != DiskImageOperation.EXPAND && cur.outputExists != exists) {
                _uiState.value = cur.copy(outputExists = exists)
            }
        }
    }

    /**
     * Output path: folder choice, the (editable) name and the format's
     * extension. Pure string work by default — the composable calls this on
     * every recomposition, so creating the folder here would be main-thread IO;
     * only the actual write path passes [create].
     */
    fun outputPath(create: Boolean = false): String {
        val s = _uiState.value
        if (s.sourcePath.isBlank()) return ""
        if (s.operation == DiskImageOperation.EXPAND) return "" // in place
        val base = outputBaseName(s)
        if (base.isBlank()) return ""
        val src = File(s.sourcePath)
        val dir = when (s.outputLocation) {
            OutputLocation.SAME_AS_SOURCE -> src.parentFile ?: context.filesDir
            OutputLocation.APP_INTERNAL -> File(context.filesDir, "disks")
            OutputLocation.DOWNLOADS -> (
                android.os.Environment.getExternalStoragePublicDirectory(
                    android.os.Environment.DIRECTORY_DOWNLOADS,
                ) ?: File("/sdcard/Download")
                )
        }
        if (create) runCatching { dir.mkdirs() }
        return File(dir, "$base.${s.targetFormat.extension}").absolutePath
    }

    fun setOutputLocation(location: OutputLocation) {
        _uiState.value = _uiState.value.copy(outputLocation = location, resultError = null)
        refreshOutputExists()
    }

    /** The app-internal disk folder, for the picker's quick root. */
    fun internalDisksDir(): File = File(context.filesDir, "disks").apply { mkdirs() }

    fun convert() {
        val s = _uiState.value
        if (s.sourcePath.isBlank() || s.running) return
        if (s.operation == DiskImageOperation.EXPAND) return // requestResize() handles it
        val output = outputPath(create = true)
        if (output.isBlank()) {
            _uiState.value = s.copy(
                resultError = context.getString(R.string.disk_image_tool_output_name_empty),
            )
            return
        }

        val outFile = File(output)
        // Writing onto the source would make the converter delete its own input
        // (DiskImageConvertService removes an existing output first). The exists
        // check below already catches this when the path really is on disk, but
        // a storage permission quirk can make exists() lie about /sdcard — so
        // compare the paths explicitly and refuse.
        val sameFile = runCatching {
            outFile.canonicalPath == File(s.sourcePath).canonicalPath
        }.getOrDefault(output == s.sourcePath)
        if (sameFile) {
            _uiState.value = s.copy(outputExists = true)
            return
        }
        // Never overwrite: qemu-img convert would truncate the existing image,
        // and the user may have picked a name that collides with the source or
        // a previous run. Report it, let the user rename.
        if (outFile.exists()) {
            _uiState.value = s.copy(outputExists = true)
            return
        }

        val intent = Intent(context, DiskImageConvertService::class.java).apply {
            action = DiskImageConvertService.ACTION_START
            putExtra(DiskImageConvertService.EXTRA_SOURCE, s.sourcePath)
            putExtra(DiskImageConvertService.EXTRA_OUTPUT, output)
            // -c only means something for qcow2 output; for every other target
            // format it is dropped so qemu-img isn't handed a flag it ignores.
            val compress = s.operation == DiskImageOperation.COMPRESS &&
                s.targetFormat == DiskTargetFormat.QCOW2
            putExtra(DiskImageConvertService.EXTRA_COMPRESS, compress)
            putExtra(DiskImageConvertService.EXTRA_FORMAT, s.targetFormat.qemuFormat)
        }
        ContextCompat.startForegroundService(context, intent)
    }
}
