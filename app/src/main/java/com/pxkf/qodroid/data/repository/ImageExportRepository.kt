/*
 * Qodroid - Rootless Podman for Android
 * Copyright (C) 2024-2026 Podroid contributors
 *
 * Exports the user's qcow2/raw disk image to Downloads for backup and
 * imports it back. Replaces the old ContainerBackup feature — with user-supplied
 * images the whole disk is the backup unit, not individual containers.
 */
package com.pxkf.qodroid.data.repository

import android.content.Context
import android.os.Environment
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

data class ContainerBackupFile(
    val name: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val absolutePath: String,
)

data class ExportResult(
    val success: Boolean,
    val message: String,
)

@Singleton
class ImageExportRepository @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    companion object {
        const val EXPORT_SUBDIR = "Qodroid/exports"
        val IMAGE_EXTENSIONS = setOf("qcow2", "raw", "img", "iso")
    }

    private fun exportDir(): File {
        val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        return File(downloads, EXPORT_SUBDIR).apply { mkdirs() }
    }

    /**
     * Export the image at [sourcePath] to Downloads/Qodroid/exports/ with a
     * timestamped name. Returns the destination path on success.
     */
    fun exportImage(sourcePath: String): ExportResult {
        val source = File(sourcePath)
        if (!source.exists()) {
            return ExportResult(false, "Source image not found: $sourcePath")
        }
        val exportDir = exportDir()
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val ext = source.extension.ifBlank { "qcow2" }
        val baseName = source.nameWithoutExtension.ifBlank { "image" }
        val destFile = File(exportDir, "${baseName}_${timestamp}.${ext}")
        return try {
            source.copyTo(destFile, overwrite = true)
            ExportResult(true, destFile.absolutePath)
        } catch (e: Exception) {
            ExportResult(false, "Export failed: ${e.message}")
        }
    }

    /**
     * List previously exported images in Downloads/Qodroid/exports/.
     */
    fun listExports(): List<ContainerBackupFile> {
        val dir = exportDir()
        if (!dir.exists()) return emptyList()
        return dir.listFiles()
            ?.filter { it.isFile && it.extension.lowercase() in IMAGE_EXTENSIONS }
            ?.map { ContainerBackupFile(it.name, it.length(), it.lastModified(), it.absolutePath) }
            ?.sortedByDescending { it.lastModifiedMs }
            ?: emptyList()
    }
}
