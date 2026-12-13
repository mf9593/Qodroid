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
import com.pxkf.qodroid.engine.QemuImgRunner
import com.pxkf.qodroid.service.DiskImageConvertService
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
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
    val running: Boolean = false,
    val progressBytes: Long = 0L,
    val needsOverwriteConfirm: Boolean = false,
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
) : ViewModel() {

    private val _uiState = MutableStateFlow(DiskImageToolUiState())
    val uiState: StateFlow<DiskImageToolUiState> = _uiState.asStateFlow()

    // Set when the user confirmed overwriting an existing output; cleared after
    // the next convert() decision so it only applies to that one invocation.
    private var overwriteRequested = false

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
            }
        }
    }

    fun pickSource(path: String) {
        val file = File(path)
        val prev = _uiState.value
        _uiState.value = DiskImageToolUiState(
            sourcePath = path,
            sourceSize = file.length(),
            operation = prev.operation,
            targetFormat = prev.targetFormat,
            // Picking a different source must not silently undo "write to
            // Downloads / app-internal": the output folder is a sticky choice,
            // and resetting it here made the tool fall back to a sibling file.
            outputLocation = prev.outputLocation,
            expandSizeGiB = prev.expandSizeGiB,
        )
        // EXPAND needs the guest-visible capacity, which is not the file length
        // for a qcow2; ask qemu-img for it.
        viewModelScope.launch {
            val v = QemuImgRunner(context).virtualSize(path)
            if (_uiState.value.sourcePath == path) {
                _uiState.value = _uiState.value.copy(virtualSize = v ?: 0L)
            }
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

    /** QEMU's pid file survives app restarts; a live /proc entry means a VM. */
    private fun vmRunning(): Boolean {
        val pid = runCatching {
            File(context.filesDir, "qemu.pid").readText().trim().toInt()
        }.getOrNull() ?: return false
        return File("/proc/$pid").exists()
    }

    fun setOperation(operation: DiskImageOperation) {
        // The result line is operation-specific ("Converted" vs "Expanded");
        // carrying it across a chip change would label a convert as an expand.
        _uiState.value = _uiState.value.copy(
            operation = operation,
            resultOk = false,
            resultOutputName = null,
            resultError = null,
            checkSummary = null,
            needsExpandConfirm = false,
        )
    }

    /**
     * Switching the target format also drops back to DYNAMIC when compression
     * was selected: `-c` only affects qcow2, so leaving COMPRESS armed for a
     * raw/vmdk/... output would silently do nothing. qcow2 keeps whichever
     * operation the user picked.
     */
    fun setTargetFormat(format: DiskTargetFormat) {
        _uiState.value = _uiState.value.copy(
            targetFormat = format,
            operation = if (format == DiskTargetFormat.QCOW2) _uiState.value.operation
            else DiskImageOperation.DYNAMIC,
        )
    }

    /** Output path: folder choice plus the operation/format suffix. */
    fun outputPath(): String {
        val s = _uiState.value
        if (s.sourcePath.isBlank()) return ""
        val src = File(s.sourcePath)
        val suffix = when (s.operation) {
            DiskImageOperation.COMPRESS -> "-compressed"
            DiskImageOperation.DYNAMIC -> "-dynamic"
            DiskImageOperation.EXPAND -> return "" // in place: no output file
        }
        val ext = s.targetFormat.extension
        val dir = when (s.outputLocation) {
            OutputLocation.SAME_AS_SOURCE -> src.parentFile ?: context.filesDir
            OutputLocation.APP_INTERNAL -> File(context.filesDir, "disks").apply { mkdirs() }
            OutputLocation.DOWNLOADS -> (
                android.os.Environment.getExternalStoragePublicDirectory(
                    android.os.Environment.DIRECTORY_DOWNLOADS,
                ) ?: File("/sdcard/Download")
                ).apply { mkdirs() }
        }
        return File(dir, "${src.nameWithoutExtension}$suffix.$ext").absolutePath
    }

    fun setOutputLocation(location: OutputLocation) {
        _uiState.value = _uiState.value.copy(outputLocation = location, resultError = null)
    }

    /** The app-internal disk folder, for the picker's quick root. */
    fun internalDisksDir(): File = File(context.filesDir, "disks").apply { mkdirs() }

    fun convert() {
        val s = _uiState.value
        if (s.sourcePath.isBlank() || s.running) return
        if (s.operation == DiskImageOperation.EXPAND) return // requestResize() handles it
        val output = outputPath()
        if (output.isBlank()) return

        val outFile = File(output)
        // Protect an existing result: ask before overwriting rather than
        // silently destroying it. qemu-img convert would happily truncate the
        // old output, so the guard has to live here.
        if (outFile.exists() && !overwriteRequested) {
            _uiState.value = s.copy(needsOverwriteConfirm = true)
            return
        }
        overwriteRequested = false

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

    fun confirmOverwrite() {
        _uiState.value = _uiState.value.copy(needsOverwriteConfirm = false)
        overwriteRequested = true
        convert()
    }

    fun dismissOverwrite() {
        _uiState.value = _uiState.value.copy(needsOverwriteConfirm = false)
        overwriteRequested = false
    }
}
