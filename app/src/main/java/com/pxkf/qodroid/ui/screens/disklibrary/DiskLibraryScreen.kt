/*
 * Qodroid - Rootless Podman for Android
 * Copyright (C) 2024-2026 Podroid contributors
 */
package com.pxkf.qodroid.ui.screens.disklibrary

import android.os.Environment
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.windowsizeclass.WindowSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.platform.LocalContext
import com.pxkf.qodroid.PodroidApplication
import com.pxkf.qodroid.R
import com.pxkf.qodroid.data.repository.RegisteredDisk
import com.pxkf.qodroid.service.DiskCopyState
import com.pxkf.qodroid.ui.components.PodroidDestructiveButton
import com.pxkf.qodroid.ui.components.PodroidGhostButton
import com.pxkf.qodroid.ui.components.PodroidPrimaryButton
import com.pxkf.qodroid.ui.components.PodroidSectionLabel
import com.pxkf.qodroid.ui.screens.home.ImagePickerDialog
import com.pxkf.qodroid.ui.theme.PodroidTokens
import java.io.File

/**
 * Disk library: the images the user registered, plus the "copy into app
 * storage" action that makes an image boot at f2fs speed instead of through
 * the FUSE-backed shared volume.
 */
@Composable
fun DiskLibraryScreen(
    windowSizeClass: WindowSizeClass,
    embedded: Boolean = true,
    hasStorageAccess: Boolean = true,
    onRequestStorageAccess: () -> Unit = {},
    /** Incremented by the title-bar cleanup action; opens the cleanup sheet. */
    cleanupRequest: Int = 0,
    /** Opens the Disk Image tool (convert / compress / expand). */
    onOpenDiskImageTool: () -> Unit = {},
    viewModel: DiskLibraryViewModel = hiltViewModel(),
) {
    val disks by viewModel.disks.collectAsStateWithLifecycle()
    val copy by viewModel.copyState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val hasAlpine = remember { PodroidApplication.hasLinuxAssets(context) }

    var showPicker by remember { mutableStateOf(false) }
    var pendingRemove by remember { mutableStateOf<RegisteredDisk?>(null) }
    var showCleanup by remember { mutableStateOf(false) }
    var unregistered by remember { mutableStateOf<List<File>>(emptyList()) }
    // Per-file delete from the cleanup sheet: confirm before destroying an
    // image, same as the bulk action.
    var pendingDelete by remember { mutableStateOf<File?>(null) }

    LaunchedEffect(cleanupRequest) {
        if (cleanupRequest > 0) {
            showCleanup = true
            unregistered = viewModel.scanUnregisteredDisks()
        }
    }

    Scaffold(contentWindowInsets = WindowInsets(0)) { inner ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(inner)
                .verticalScroll(rememberScrollState())
                .padding(
                    horizontal = PodroidTokens.Spacing.LG,
                    vertical = PodroidTokens.Spacing.MD,
                ),
            verticalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.MD),
        ) {
            Text(
                text = stringResource(R.string.disk_library_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // Not decoration: app-internal storage is deleted with the app, and a
            // 40 GB guest cannot be recovered once it is gone. Only shown when
            // something actually lives there.
            if (disks.any { it.inInternalStorage }) {
                Text(
                    text = stringResource(R.string.disk_library_uninstall_warning),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            if (copy.running) {
                CopyProgressCard(state = copy, onCancel = viewModel::cancelCopy)
            }
            copy.error?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (!copy.running && copy.isExport) {
                copy.donePath?.let { done ->
                    Text(
                        text = stringResource(R.string.disk_library_export_done, done),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            PodroidSectionLabel(stringResource(R.string.alpine_backup_title))
            if (hasAlpine) {
                Text(
                    text = stringResource(R.string.alpine_backup_detected),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.alpine_backup_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                PodroidPrimaryButton(
                    text = stringResource(R.string.alpine_backup_export),
                    onClick = viewModel::exportAlpineSystem,
                    enabled = !copy.running,
                )
            } else {
                Text(
                    text = stringResource(R.string.alpine_backup_missing),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            PodroidSectionLabel(stringResource(R.string.disk_library_convert_title))
            Text(
                text = stringResource(R.string.disk_library_convert_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            PodroidPrimaryButton(
                text = stringResource(R.string.disk_library_convert_title),
                onClick = onOpenDiskImageTool,
                enabled = !copy.running,
            )

            PodroidSectionLabel(stringResource(R.string.disk_library))

            if (disks.isEmpty()) {
                Text(
                    text = stringResource(R.string.disk_library_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                disks.forEach { disk ->
                    DiskRow(
                        disk = disk,
                        copyBusy = copy.running,
                        onCopy = { viewModel.copyToInternal(disk) },
                        onExport = { viewModel.exportToDownloads(disk) },
                        onRemove = { pendingRemove = disk },
                    )
                }
            }

            PodroidPrimaryButton(
                text = stringResource(R.string.disk_library_register),
                onClick = { showPicker = true },
                enabled = !copy.running,
            )
        }
    }

    if (showPicker) {
        ImagePickerDialog(
            startDir = remember {
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                    ?: File("/sdcard")
            },
            selectedPath = "",
            hasStorageAccess = hasStorageAccess,
            onRequestStorageAccess = onRequestStorageAccess,
            onDismiss = { showPicker = false },
            onSelect = { path ->
                viewModel.register(path)
                showPicker = false
            },
        )
    }

    pendingRemove?.let { disk ->
        // Reset per-dialog: keys the checkbox state to THIS disk so dismissing
        // one entry and opening another never carries the tick over.
        var deleteFile by remember(disk.path) { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { pendingRemove = null },
            title = { Text(stringResource(R.string.disk_library_remove_title)) },
            text = {
                Column {
                    Text(stringResource(R.string.disk_library_remove_body))
                    if (disk.inInternalStorage) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(top = PodroidTokens.Spacing.MD),
                        ) {
                            Checkbox(
                                checked = deleteFile,
                                onCheckedChange = { deleteFile = it },
                            )
                            Text(
                                text = stringResource(
                                    R.string.disk_library_remove_delete_file,
                                    formatSize(disk.sizeBytes),
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(start = PodroidTokens.Spacing.SM),
                            )
                        }
                        Text(
                            text = stringResource(R.string.disk_library_remove_delete_file_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.remove(disk.path, deleteFile && disk.inInternalStorage)
                    pendingRemove = null
                }) {
                    Text(stringResource(R.string.disk_library_remove))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingRemove = null }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    if (showCleanup) {
        var confirmDeleteAll by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { showCleanup = false },
            title = { Text(stringResource(R.string.disk_library_cleanup_title)) },
            text = {
                Column(
                    modifier = Modifier
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        text = stringResource(R.string.disk_library_cleanup_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (unregistered.isEmpty()) {
                        Text(
                            text = stringResource(R.string.disk_library_cleanup_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(top = PodroidTokens.Spacing.MD),
                        )
                    } else {
                        Text(
                            text = stringResource(
                                R.string.disk_library_cleanup_count,
                                unregistered.size,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(top = PodroidTokens.Spacing.MD),
                        )
                        unregistered.forEach { file ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = PodroidTokens.Spacing.XS),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = file.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = formatSize(file.length()),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                TextButton(onClick = {
                                    viewModel.registerUnregistered(file)
                                    unregistered = unregistered - file
                                }) {
                                    Text(stringResource(R.string.disk_library_cleanup_register))
                                }
                                TextButton(onClick = { pendingDelete = file }) {
                                    Text(stringResource(R.string.disk_library_cleanup_delete))
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                if (unregistered.isNotEmpty()) {
                    TextButton(onClick = { confirmDeleteAll = true }) {
                        Text(stringResource(R.string.disk_library_cleanup_delete_all))
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showCleanup = false }) {
                    Text(stringResource(R.string.close))
                }
            },
        )
        if (confirmDeleteAll) {
            AlertDialog(
                onDismissRequest = { confirmDeleteAll = false },
                title = { Text(stringResource(R.string.disk_library_cleanup_delete_all)) },
                text = { Text(stringResource(R.string.disk_library_cleanup_delete_all_confirm)) },
                confirmButton = {
                    TextButton(onClick = {
                        unregistered.forEach { viewModel.deleteUnregistered(it) }
                        unregistered = emptyList()
                        confirmDeleteAll = false
                    }) {
                        Text(stringResource(R.string.disk_library_cleanup_delete))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { confirmDeleteAll = false }) {
                        Text(stringResource(R.string.cancel))
                    }
                },
            )
        }
    }

    pendingDelete?.let { file ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.disk_library_cleanup_delete_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.disk_library_cleanup_delete_confirm,
                        file.name,
                        formatSize(file.length()),
                    )
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.deleteUnregistered(file)
                    unregistered = unregistered - file
                    pendingDelete = null
                }) {
                    Text(stringResource(R.string.disk_library_cleanup_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

@Composable
private fun DiskRow(
    disk: RegisteredDisk,
    copyBusy: Boolean,
    onCopy: () -> Unit,
    onExport: () -> Unit,
    onRemove: () -> Unit,
) {
    OutlinedCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(PodroidTokens.Radius.Card),
    ) {
        Column(
            modifier = Modifier.padding(PodroidTokens.Spacing.MD),
            verticalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.SM),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.SM),
            ) {
                Text(
                    text = disk.name,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                TypeBadge(disk.kind)
            }

            KeyValueRow(
                label = stringResource(R.string.disk_library_size_label),
                value = formatSize(disk.sizeBytes),
            )
            KeyValueRow(
                label = stringResource(R.string.disk_library_path_label),
                value = disk.path,
                mono = true,
            )
            if (disk.inInternalStorage) {
                Text(
                    text = stringResource(R.string.disk_library_internal),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            // Two buttons on one row: 12 dp apart, labels that never wrap. An
            // image in app storage gets Export (get it out before uninstalling)
            // instead of Copy (it is already in), so there are never three.
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.MD),
            ) {
                if (disk.kind.copyable && !disk.inInternalStorage) {
                    PodroidGhostButton(
                        text = stringResource(R.string.disk_library_copy),
                        onClick = onCopy,
                        enabled = !copyBusy,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (disk.inInternalStorage) {
                    PodroidGhostButton(
                        text = stringResource(R.string.disk_library_export),
                        onClick = onExport,
                        enabled = !copyBusy,
                        modifier = Modifier.weight(1f),
                    )
                }
                PodroidDestructiveButton(
                    text = stringResource(R.string.disk_library_remove),
                    onClick = onRemove,
                    enabled = !copyBusy,
                    modifier = Modifier.weight(1f),
                )
            }
            if (!disk.kind.copyable) {
                Text(
                    text = stringResource(R.string.disk_library_iso_no_copy),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun CopyProgressCard(state: DiskCopyState, onCancel: () -> Unit) {
    val fraction = if (state.totalBytes > 0) {
        (state.progressBytes.toFloat() / state.totalBytes).coerceIn(0f, 1f)
    } else {
        0f
    }
    OutlinedCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(PodroidTokens.Radius.Card),
    ) {
        Column(
            modifier = Modifier.padding(PodroidTokens.Spacing.MD),
            verticalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.SM),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.SM),
            ) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                Text(
                    text = stringResource(
                        if (state.isExport) R.string.disk_library_exporting
                        else R.string.disk_library_copying,
                        formatSize(state.progressBytes),
                        formatSize(state.totalBytes),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier.fillMaxWidth(),
            )
            PodroidGhostButton(
                text = stringResource(R.string.cancel),
                onClick = onCancel,
            )
        }
    }
}

@Composable
private fun TypeBadge(kind: RegisteredDisk.Kind) {
    Surface(
        shape = RoundedCornerShape(PodroidTokens.Radius.Chip),
        color = MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Text(
            text = kind.wire,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun KeyValueRow(label: String, value: String, mono: Boolean = false) {
    Row(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(end = PodroidTokens.Spacing.SM),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

private fun formatSize(bytes: Long): String = when {
    bytes >= 1L shl 30 -> String.format("%.1f GB", bytes.toDouble() / (1L shl 30))
    bytes >= 1L shl 20 -> String.format("%.0f MB", bytes.toDouble() / (1L shl 20))
    bytes >= 1L shl 10 -> String.format("%.0f KB", bytes.toDouble() / (1L shl 10))
    else -> "$bytes B"
}
