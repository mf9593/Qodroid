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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
    viewModel: DiskLibraryViewModel = hiltViewModel(),
) {
    val disks by viewModel.disks.collectAsStateWithLifecycle()
    val copy by viewModel.copyState.collectAsStateWithLifecycle()

    var showPicker by remember { mutableStateOf(false) }
    var pendingRemove by remember { mutableStateOf<RegisteredDisk?>(null) }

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
        AlertDialog(
            onDismissRequest = { pendingRemove = null },
            title = { Text(stringResource(R.string.disk_library_remove_title)) },
            text = { Text(stringResource(R.string.disk_library_remove_body)) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.remove(disk.path)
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
