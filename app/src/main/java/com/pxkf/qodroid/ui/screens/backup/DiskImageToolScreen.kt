/*
 * Qodroid - Rootless Podman for Android
 * Copyright (C) 2024-2026 Podroid contributors
 */
package com.pxkf.qodroid.ui.screens.backup

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import com.pxkf.qodroid.ui.components.PodroidFilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pxkf.qodroid.R
import com.pxkf.qodroid.ui.components.AdaptiveContainer
import com.pxkf.qodroid.ui.components.PodroidChipColors
import com.pxkf.qodroid.ui.components.PodroidGhostButton
import com.pxkf.qodroid.ui.components.PodroidListRow
import com.pxkf.qodroid.ui.components.PodroidPrimaryButton
import com.pxkf.qodroid.ui.components.PodroidSectionLabel
import com.pxkf.qodroid.ui.components.PodroidTopBar
import com.pxkf.qodroid.ui.screens.home.ImagePickerDialog
import com.pxkf.qodroid.ui.theme.PodroidTokens
import java.io.File
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiskImageToolScreen(
    windowSizeClass: WindowSizeClass,
    onNavigateBack: () -> Unit,
    viewModel: DiskImageToolViewModel = hiltViewModel(),
) {
    val ui by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var showImagePicker by remember { mutableStateOf(false) }

    val canManageAllFiles = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
    val hasStorageAccess = if (canManageAllFiles) {
        Environment.isExternalStorageManager()
    } else {
        androidx.core.content.ContextCompat.checkSelfPermission(
            context, android.Manifest.permission.WRITE_EXTERNAL_STORAGE
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    // The target name can also appear from outside (file manager, another app),
    // so re-check the collision whenever the effective path inputs change.
    LaunchedEffect(ui.sourcePath, ui.operation, ui.targetFormat, ui.outputLocation, ui.outputName) {
        viewModel.refreshOutputExists()
    }

    Scaffold(
        topBar = {
            PodroidTopBar(
                title = stringResource(R.string.disk_image_tool_title),
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                },
            )
        },
    ) { padding ->
        AdaptiveContainer(windowSizeClass) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(padding)
                    // Shrink the scroll viewport to the visible area above the
                    // soft keyboard, so the form's bottom (Start button) stays
                    // scrollable into view instead of sitting under the IME.
                    .imePadding()
                    .padding(PodroidTokens.Spacing.MD)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.SM),
            ) {
                Text(
                    text = stringResource(R.string.disk_image_tool_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                // ── OUTPUT FILE NAME ────────────────────────────────────
                // Deliberately the first field on the page: it is the only text
                // input here, and further down the soft keyboard covered it
                // (plus its error line) while typing. EXPAND has no output
                // file, so the field is hidden for it.
                if (ui.operation != DiskImageOperation.EXPAND) {
                    PodroidSectionLabel(stringResource(R.string.disk_image_tool_output_name_section))
                    OutlinedTextField(
                        value = ui.outputName,
                        onValueChange = viewModel::setOutputName,
                        label = { Text(stringResource(R.string.disk_image_tool_output_name_label)) },
                        suffix = { Text(".${ui.targetFormat.extension}") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                        isError = ui.outputExists ||
                            (ui.outputName.isBlank() && ui.sourcePath.isNotBlank()),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (ui.outputExists) {
                        // No overwrite path on purpose: qemu-img convert would
                        // truncate the existing image, so the only way forward
                        // is a different name.
                        Text(
                            text = stringResource(R.string.disk_image_tool_output_name_exists),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (ui.outputName.isBlank() && ui.sourcePath.isNotBlank()) {
                        Text(
                            text = stringResource(R.string.disk_image_tool_output_name_empty),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }

                // ── SOURCE ──────────────────────────────────────────────
                PodroidSectionLabel(stringResource(R.string.disk_image_tool_source_label))
                if (ui.sourcePath.isBlank()) {
                    Text(
                        text = stringResource(R.string.disk_image_tool_no_source),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    PodroidListRow(
                        label = File(ui.sourcePath).name,
                        value = formatSize(ui.sourceSize),
                        mono = true,
                        divider = false,
                    )
                }
                PodroidGhostButton(
                    text = stringResource(R.string.disk_image_tool_pick_source),
                    onClick = { showImagePicker = true },
                )

                // ── OPERATION ───────────────────────────────────────────
                PodroidSectionLabel(stringResource(R.string.disk_image_tool_operation_label))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.SM),
                    verticalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.XS),
                ) {
                    DiskImageOperation.entries.forEach { op ->
                        PodroidFilterChip(
                            selected = ui.operation == op,
                            onClick = { viewModel.setOperation(op) },
                            label = {
                                Text(
                                    when (op) {
                                        DiskImageOperation.COMPRESS -> stringResource(R.string.disk_image_tool_op_compress)
                                        DiskImageOperation.DYNAMIC -> stringResource(R.string.disk_image_tool_op_dynamic)
                                        DiskImageOperation.EXPAND -> stringResource(R.string.disk_image_tool_op_expand)
                                    }
                                )
                            },
                            shape = RoundedCornerShape(PodroidTokens.Radius.Chip),
                            colors = PodroidChipColors(),
                        )
                    }
                }
                Text(
                    text = when (ui.operation) {
                        DiskImageOperation.COMPRESS -> stringResource(R.string.disk_image_tool_op_compress_hint)
                        DiskImageOperation.DYNAMIC -> stringResource(R.string.disk_image_tool_op_dynamic_hint)
                        DiskImageOperation.EXPAND -> stringResource(R.string.disk_image_tool_op_expand_hint)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                if (ui.operation == DiskImageOperation.EXPAND) {
                    // In-place growth: no output file, and the guest still has
                    // to extend its own partition/filesystem afterwards.
                    PodroidListRow(
                        label = stringResource(R.string.disk_image_tool_expand_current),
                        value = formatSize(ui.virtualSize),
                        mono = true,
                        divider = false,
                    )
                    OutlinedTextField(
                        value = ui.expandSizeGiB,
                        onValueChange = viewModel::setExpandSize,
                        label = { Text(stringResource(R.string.disk_image_tool_expand_size_label)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        text = stringResource(R.string.disk_image_tool_expand_size_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    // ── TARGET FORMAT ────────────────────────────────────
                    // qemu-img writes any of these, so the tool is a general
                    // hypervisor-format converter, not qcow2-in/qcow2-out. The
                    // source format is auto-detected by qemu-img (a .vmdk or
                    // .vdi source needs no explicit -f). Compression is
                    // qcow2-only, so picking another format above forced
                    // DYNAMIC and the COMPRESS chip reads as unavailable here.
                    PodroidSectionLabel(stringResource(R.string.disk_image_tool_format_label))
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.SM),
                        verticalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.XS),
                    ) {
                        DiskTargetFormat.entries.forEach { fmt ->
                            PodroidFilterChip(
                                selected = ui.targetFormat == fmt,
                                onClick = { viewModel.setTargetFormat(fmt) },
                                label = { Text(fmt.extension) },
                                shape = RoundedCornerShape(PodroidTokens.Radius.Chip),
                                colors = PodroidChipColors(),
                            )
                        }
                    }
                    Text(
                        text = stringResource(R.string.disk_image_tool_format_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    // ── OUTPUT ──────────────────────────────────────────
                    PodroidSectionLabel(stringResource(R.string.disk_image_tool_output_label))
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.SM),
                        verticalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.XS),
                    ) {
                        OutputLocation.entries.forEach { loc ->
                            PodroidFilterChip(
                                selected = ui.outputLocation == loc,
                                onClick = { viewModel.setOutputLocation(loc) },
                                label = {
                                    Text(
                                        when (loc) {
                                            OutputLocation.SAME_AS_SOURCE -> stringResource(R.string.disk_image_tool_output_same)
                                            OutputLocation.APP_INTERNAL -> stringResource(R.string.disk_image_tool_output_internal)
                                            OutputLocation.DOWNLOADS -> stringResource(R.string.disk_image_tool_output_downloads)
                                        },
                                    )
                                },
                                shape = RoundedCornerShape(PodroidTokens.Radius.Chip),
                                colors = PodroidChipColors(),
                            )
                        }
                    }
                    PodroidListRow(
                        label = stringResource(R.string.disk_image_tool_output_path),
                        value = viewModel.outputPath().ifBlank { "—" },
                        mono = true,
                        divider = false,
                    )
                }

                Spacer(Modifier.height(PodroidTokens.Spacing.SM))

                if (ui.running && ui.operation == DiskImageOperation.EXPAND) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.SM),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                        Text(
                            text = stringResource(R.string.disk_image_tool_expanding),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else if (ui.running) {
                    // Determinate progress: qemu-img writes the output sequentially,
                    // so outputBytes / sourceSize is a good progress proxy (exact for
                    // the dynamic re-encode, monotonic for the compressed one). Falls
                    // back to indeterminate if we couldn't read the source size.
                    val frac = if (ui.sourceSize > 0) {
                        (ui.progressBytes.toFloat() / ui.sourceSize.toFloat()).coerceIn(0f, 1f)
                    } else null
                    val pct = frac?.let { (it * 100).toInt() }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.SM),
                    ) {
                        if (frac != null) {
                            LinearProgressIndicator(
                                progress = { frac },
                                modifier = Modifier.weight(1f),
                            )
                        } else {
                            CircularProgressIndicator(
                                modifier = Modifier.size(24.dp),
                                strokeWidth = 2.dp,
                            )
                        }
                        Text(
                            text = if (pct != null) "$pct%"
                                  else stringResource(R.string.disk_image_tool_running, formatSize(ui.progressBytes)),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = stringResource(R.string.disk_image_tool_speed_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else if (ui.operation == DiskImageOperation.EXPAND) {
                    PodroidPrimaryButton(
                        text = stringResource(R.string.disk_image_tool_expand),
                        onClick = { viewModel.requestResize() },
                        enabled = ui.sourcePath.isNotBlank() && ui.expandSizeGiB.isNotBlank(),
                    )
                } else {
                    PodroidPrimaryButton(
                        text = stringResource(R.string.disk_image_tool_convert),
                        onClick = { viewModel.convert() },
                        enabled = ui.sourcePath.isNotBlank() &&
                            ui.outputName.isNotBlank() &&
                            !ui.outputExists,
                    )
                }

                if (ui.resultOk) {
                    ui.resultOutputName?.let { name ->
                        Text(
                            text = if (ui.operation == DiskImageOperation.EXPAND)
                                stringResource(
                                    R.string.disk_image_tool_expand_ok,
                                    name,
                                    formatSize(ui.resultBeforeSize),
                                    formatSize(ui.resultAfterSize),
                                )
                            else
                                stringResource(
                                    R.string.disk_image_tool_result_ok,
                                    name,
                                    formatSize(ui.resultBeforeSize),
                                    formatSize(ui.resultAfterSize),
                                ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary,
                            fontFamily = FontFamily.Monospace,
                        )
                        ui.checkSummary?.let { check ->
                            Text(
                                text = check,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                    }
                } else {
                    ui.resultError?.let { msg ->
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
            }
        }
    }

    if (ui.needsExpandConfirm) {
        AlertDialog(
            onDismissRequest = { viewModel.dismissResize() },
            title = { Text(stringResource(R.string.disk_image_tool_expand_confirm_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.disk_image_tool_expand_confirm_msg,
                        File(ui.sourcePath).name,
                        ui.expandSizeGiB,
                    )
                )
            },
            confirmButton = {
                TextButton(onClick = { viewModel.confirmResize() }) {
                    Text(stringResource(R.string.disk_image_tool_expand))
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissResize() }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    if (showImagePicker) {
        val downloadsRootLabel = stringResource(R.string.disk_image_tool_root_downloads)
        val internalRootLabel = stringResource(R.string.disk_image_tool_root_internal)
        ImagePickerDialog(
            startDir = remember {
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                    ?: File("/sdcard")
            },
            roots = remember(downloadsRootLabel, internalRootLabel) {
                listOf(
                    downloadsRootLabel to
                        (Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                            ?: File("/sdcard")),
                    internalRootLabel to viewModel.internalDisksDir(),
                )
            },
            selectedPath = ui.sourcePath,
            hasStorageAccess = hasStorageAccess,
            onRequestStorageAccess = {
                if (canManageAllFiles) {
                    context.startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                            Uri.parse("package:${context.packageName}"),
                        )
                    )
                }
            },
            onDismiss = { showImagePicker = false },
            onSelect = { path ->
                viewModel.pickSource(path)
                showImagePicker = false
            },
        )
    }
}

private fun formatSize(bytes: Long): String = when {
    bytes >= 1_073_741_824 -> String.format(Locale.US, "%.1f GB", bytes / 1_073_741_824.0)
    bytes >= 1_048_576 -> String.format(Locale.US, "%.1f MB", bytes / 1_048_576.0)
    bytes >= 1_024 -> String.format(Locale.US, "%.1f KB", bytes / 1_024.0)
    else -> "$bytes B"
}
