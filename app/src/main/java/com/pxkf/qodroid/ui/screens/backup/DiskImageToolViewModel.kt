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
import com.pxkf.qodroid.service.DiskImageConvertService
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class DiskImageOperation { COMPRESS, DYNAMIC }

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
    val running: Boolean = false,
    val progressBytes: Long = 0L,
    val needsOverwriteConfirm: Boolean = false,
    val resultOk: Boolean = false,
    val resultOutputName: String? = null,
    val resultBeforeSize: Long = 0L,
    val resultAfterSize: Long = 0L,
    val resultError: String? = null,
    val checkSummary: String? = null,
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
        _uiState.value = DiskImageToolUiState(
            sourcePath = path,
            sourceSize = file.length(),
            operation = _uiState.value.operation,
        )
    }

    fun setOperation(operation: DiskImageOperation) {
        _uiState.value = _uiState.value.copy(operation = operation)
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

    /** Output path sits next to the source, named for the operation + target format. */
    fun outputPath(): String {
        val s = _uiState.value
        if (s.sourcePath.isBlank()) return ""
        val src = File(s.sourcePath)
        val suffix = when (s.operation) {
            DiskImageOperation.COMPRESS -> "-compressed"
            DiskImageOperation.DYNAMIC -> "-dynamic"
        }
        val ext = s.targetFormat.extension
        return File(src.parentFile, "${src.nameWithoutExtension}$suffix.$ext").absolutePath
    }

    fun convert() {
        val s = _uiState.value
        if (s.sourcePath.isBlank() || s.running) return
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
