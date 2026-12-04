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

data class DiskImageToolUiState(
    val sourcePath: String = "",
    val sourceSize: Long = 0L,
    val operation: DiskImageOperation = DiskImageOperation.COMPRESS,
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

    /** Output path sits next to the source with a suffix naming the operation. */
    fun outputPath(): String {
        val s = _uiState.value
        if (s.sourcePath.isBlank()) return ""
        val src = File(s.sourcePath)
        val suffix = when (s.operation) {
            DiskImageOperation.COMPRESS -> "-compressed"
            DiskImageOperation.DYNAMIC -> "-dynamic"
        }
        return File(src.parentFile, "${src.nameWithoutExtension}$suffix.qcow2").absolutePath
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
            putExtra(DiskImageConvertService.EXTRA_COMPRESS, s.operation == DiskImageOperation.COMPRESS)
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
