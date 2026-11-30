/*
 * Qodroid - Rootless Podman for Android
 * Copyright (C) 2024-2026 Podroid contributors
 */
package com.pxkf.qodroid.ui.screens.backup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pxkf.qodroid.data.repository.ContainerBackupFile
import com.pxkf.qodroid.data.repository.ImageExportRepository
import com.pxkf.qodroid.data.repository.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class ImageExportUiState(
    val imagePath: String = "",
    val exports: List<ContainerBackupFile> = emptyList(),
    val exporting: Boolean = false,
    val lastResult: String? = null,
)

@HiltViewModel
class ImageExportViewModel @Inject constructor(
    private val exportRepository: ImageExportRepository,
    private val settingsRepository: SettingsRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(ImageExportUiState())
    val uiState: StateFlow<ImageExportUiState> = _uiState.asStateFlow()

    val customImagePath: StateFlow<String> = settingsRepository.customImagePath
        .stateIn(viewModelScope, SharingStarted.Eagerly, "")

    init {
        refresh()
        viewModelScope.launch {
            customImagePath.collect { path ->
                _uiState.value = _uiState.value.copy(imagePath = path)
            }
        }
    }

    fun refresh() {
        _uiState.value = _uiState.value.copy(exports = exportRepository.listExports())
    }

    fun exportImage() {
        val path = _uiState.value.imagePath
        if (path.isBlank()) {
            _uiState.value = _uiState.value.copy(lastResult = "No image selected")
            return
        }
        _uiState.value = _uiState.value.copy(exporting = true, lastResult = null)
        viewModelScope.launch {
            val result = exportRepository.exportImage(path)
            _uiState.value = _uiState.value.copy(
                exporting = false,
                lastResult = result.message,
                exports = exportRepository.listExports(),
            )
        }
    }
}
