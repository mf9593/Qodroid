/*
 * Qodroid - Rootless Podman for Android
 * Copyright (C) 2024-2026 Podroid contributors
 */
package com.pxkf.qodroid.ui.screens.disklibrary

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pxkf.qodroid.PodroidApplication
import com.pxkf.qodroid.data.repository.RegisteredDisk
import com.pxkf.qodroid.data.repository.SettingsRepository
import com.pxkf.qodroid.service.DiskCopyService
import com.pxkf.qodroid.service.DiskCopyState
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

@HiltViewModel
class DiskLibraryViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    @ApplicationContext private val context: Context,
) : ViewModel() {

    val disks: StateFlow<List<RegisteredDisk>> = settingsRepository.registeredDisks
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val copyState: StateFlow<DiskCopyState> = DiskCopyService.state

    init {
        // The copy service only knows paths; turning a finished copy into a
        // library update belongs here. Repointing the boot selection at the
        // same time is what makes the copy actually take effect (see
        // SettingsRepository.relocateRegisteredDisk).
        viewModelScope.launch {
            DiskCopyService.state.collect { state ->
                val done = state.donePath ?: return@collect
                // An export leaves the registry alone: the image did not move,
                // it was duplicated out to shared storage.
                if (state.isExport) return@collect
                if (state.sourcePath.isBlank()) return@collect
                settingsRepository.relocateRegisteredDisk(
                    oldPath = state.sourcePath,
                    newPath = done,
                    newSizeBytes = File(done).length(),
                )
                DiskCopyService.reset()
            }
        }
    }

    fun register(path: String) {
        if (path.isBlank()) return
        viewModelScope.launch {
            val file = File(path)
            if (!file.isFile) return@launch
            settingsRepository.addRegisteredDisk(
                RegisteredDisk(
                    path = path,
                    name = file.name,
                    sizeBytes = file.length(),
                    kind = RegisteredDisk.Kind.of(path),
                )
            )
        }
    }

    /**
     * Removes the library record. When [deleteFile] is set and the image lives
     * in the app's own `filesDir/disks/` directory, the file is deleted too —
     * without this, an internal-storage image whose record is gone is
     * unreachable (no file manager can enter app-internal storage) and only a
     * full VM reset would ever reclaim the space.
     */
    fun remove(path: String, deleteFile: Boolean = false) {
        viewModelScope.launch {
            if (deleteFile) {
                val file = File(path)
                val diskDir = File(context.filesDir, DISK_DIR)
                val internal = file.absoluteFile.parentFile?.absolutePath == diskDir.absolutePath
                if (internal) {
                    withContext(Dispatchers.IO) { runCatching { file.delete() } }
                }
                settingsRepository.clearBootSelectionForPath(path)
            }
            settingsRepository.removeRegisteredDisk(path)
        }
    }

    /**
     * Files in `filesDir/disks/` that no registered disk points at. These are
     * the images a removal-without-delete (or a failed copy) leaves behind;
     * the library's cleanup sheet can re-register or delete them.
     */
    suspend fun scanUnregisteredDisks(): List<File> = withContext(Dispatchers.IO) {
        val dir = File(context.filesDir, DISK_DIR)
        val registered = settingsRepository.registeredDisks.first()
            .map { File(it.path).absolutePath }
            .toSet()
        dir.listFiles()
            ?.filter { it.isFile && !it.name.startsWith(".") && it.absolutePath !in registered }
            ?.sortedBy { it.name.lowercase() }
            ?: emptyList()
    }

    /** Adds an orphaned internal image back to the library. */
    fun registerUnregistered(file: File) {
        viewModelScope.launch {
            if (!file.isFile) return@launch
            settingsRepository.addRegisteredDisk(
                RegisteredDisk(
                    path = file.absolutePath,
                    name = file.name,
                    sizeBytes = file.length(),
                    kind = RegisteredDisk.Kind.of(file.absolutePath),
                )
            )
        }
    }

    /** Deletes an orphaned internal image. */
    fun deleteUnregistered(file: File) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { file.delete() } }
        }
    }

    /** Copies [disk] into `filesDir/disks/` and repoints the library entry.
     *  The copy is a qemu-img convert to **raw**, so the guest also stops paying
     *  qcow2's L2/COW overhead. The extension has to change with the format:
     *  QemuEngine.diskFormatFor() picks the driver from it. */
    fun copyToInternal(disk: RegisteredDisk) {
        if (!disk.kind.copyable || disk.inInternalStorage) return
        if (copyState.value.running) return
        val baseName = disk.name.substringBeforeLast('.', disk.name)
        // Never overwrite an existing internal image: the destination is
        // user-visible only through the library, and a failed/cancelled copy
        // deletes its partial output.
        val dest = uniqueTarget(File(context.filesDir, DISK_DIR), "$baseName.raw").absolutePath
        val intent = Intent(context, DiskCopyService::class.java).apply {
            action = DiskCopyService.ACTION_START
            putExtra(DiskCopyService.EXTRA_SOURCE, disk.path)
            putExtra(DiskCopyService.EXTRA_DEST, dest)
        }
        ContextCompat.startForegroundService(context, intent)
    }

    /** Exports the built-in Alpine payload as the import-compatible .tar.gz. */
    fun exportAlpineSystem() {
        if (copyState.value.running) return
        val intent = Intent(context, DiskCopyService::class.java).apply {
            action = DiskCopyService.ACTION_EXPORT_ALPINE
        }
        ContextCompat.startForegroundService(context, intent)
    }

    /**
     * Progress of the "Restore Linux system" import. Lives on the disk page
     * next to the export it mirrors; the multi-hundred-MB .tar.gz unpack runs
     * on IO so neither the disk UI nor the settings page can freeze.
     */
    private val _linuxImport = MutableStateFlow<LinuxImportState>(LinuxImportState.Idle)
    val linuxImport: StateFlow<LinuxImportState> = _linuxImport.asStateFlow()

    fun importLinuxSystem(uri: Uri) {
        if (_linuxImport.value is LinuxImportState.Importing) return
        _linuxImport.value = LinuxImportState.Importing
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { stream ->
                        PodroidApplication.importLinuxArchive(context, stream)
                    }
                }.getOrNull()
            }
            _linuxImport.value = when {
                result == null -> LinuxImportState.Failed
                result.complete -> LinuxImportState.Done
                else -> LinuxImportState.Missing(result.missing)
            }
        }
    }

    sealed interface LinuxImportState {
        data object Idle : LinuxImportState
        data object Importing : LinuxImportState
        data object Done : LinuxImportState
        data object Failed : LinuxImportState
        data class Missing(val files: List<String>) : LinuxImportState
    }

    fun cancelCopy() {
        context.startService(
            Intent(context, DiskCopyService::class.java).apply {
                action = DiskCopyService.ACTION_CANCEL
            }
        )
    }

    /**
     * Copies an image *out* of app storage to `Download/Qodroid/` as qcow2.
     *
     * This exists because app-internal storage dies with the app: uninstalling
     * takes a multi-GB guest with it, and by then there is nothing left to copy.
     * The destination is shared storage so the file survives that and stays
     * reachable from a PC.
     */
    fun exportToDownloads(disk: RegisteredDisk) {
        if (!disk.inInternalStorage || copyState.value.running) return
        @Suppress("DEPRECATION")
        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            EXPORT_DIR,
        )
        val baseName = disk.name.substringBeforeLast('.', disk.name)
        val intent = Intent(context, DiskCopyService::class.java).apply {
            action = DiskCopyService.ACTION_EXPORT
            putExtra(DiskCopyService.EXTRA_SOURCE, disk.path)
            // Exports land as qcow2, not raw: the internal file is sparse (40 GiB
            // apparent, ~11 GiB real), so a raw copy would need 4x the space and
            // shared storage rarely has it. qcow2 also re-imports as-is.
            putExtra(DiskCopyService.EXTRA_DEST, uniqueTarget(dir, "$baseName.qcow2").absolutePath)
        }
        ContextCompat.startForegroundService(context, intent)
    }

    /** `foo.raw` → `foo (2).raw` when a previous export is still there. */
    private fun uniqueTarget(dir: File, name: String): File {
        val base = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "")
        var candidate = File(dir, name)
        var n = 2
        while (candidate.exists()) {
            val suffixed = if (ext.isBlank()) "$base ($n)" else "$base ($n).$ext"
            candidate = File(dir, suffixed)
            n++
        }
        return candidate
    }

    companion object {
        /** Kept out of filesDir's root so a disk name can never collide with the
         *  firmware/rootfs assets the engine unpacks there. */
        const val DISK_DIR = "disks"

        /** Matches the folder the backup page exports to. */
        const val EXPORT_DIR = "Qodroid"
    }
}
