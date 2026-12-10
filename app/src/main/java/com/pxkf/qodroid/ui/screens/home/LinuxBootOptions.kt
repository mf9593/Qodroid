package com.pxkf.qodroid.ui.screens.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pxkf.qodroid.R
import com.pxkf.qodroid.engine.LinuxBootMode
import com.pxkf.qodroid.ui.components.PodroidChipColors
import com.pxkf.qodroid.ui.components.PodroidGhostButton
import com.pxkf.qodroid.ui.components.PodroidListRow
import com.pxkf.qodroid.ui.components.PodroidPrimaryButton
import com.pxkf.qodroid.ui.components.PodroidSectionLabel
import com.pxkf.qodroid.ui.theme.PodroidTokens
import java.io.File

/**
 * Linux-profile boot configuration shown on Home under the mode chips: which
 * payload to boot (built-in Alpine vs. a user-imported disk via UEFI) and, for
 * the imported-image path, the disk and optional installer ISO.
 *
 * Mirrors [WindowsBootOptions] so both profiles configure their boot from Home
 * rather than navigating into Settings. The disk/ISO fields are independent of
 * the Windows image so switching modes never clobbers a selection.
 */
@Composable
fun LinuxBootOptions(
    isLinuxMode: Boolean,
    linuxBootMode: LinuxBootMode,
    linuxDiskPath: String,
    linuxIsoPath: String,
    isX86: Boolean,
    bootFromIso: Boolean,
    vmNotRunning: Boolean,
    onSelectBootMode: (LinuxBootMode) -> Unit,
    onPickDisk: () -> Unit,
    onCreateDisk: () -> Unit,
    onPickIso: () -> Unit,
    onRemoveDisk: () -> Unit,
    onRemoveIso: () -> Unit,
    onBootFromIsoChange: (Boolean) -> Unit,
    /**
     * Optional second DATA disk row, rendered between the first-disk picker and
     * the ISO row (so it reads "under the boot disk, above the ISO"). The Home
     * caller passes a [SecondDiskOptions] slot on QEMU; empty on AVF, which has
     * no second-disk support. Empty by default so the slot is invisible when
     * unused.
     */
    secondDiskSlot: @Composable () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    if (!isLinuxMode) return

    val disk = linuxDiskPath.takeIf { it.isNotBlank() }?.let { File(it) }
    val iso = linuxIsoPath.takeIf { it.isNotBlank() }?.let { File(it) }

    Column(modifier = modifier.fillMaxWidth()) {
        PodroidSectionLabel(stringResource(R.string.linux_boot_mode_title))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.SM),
        ) {
            // The bundled Alpine payload is aarch64-only; under x86_64 the
            // option is hidden (and HomeViewModel auto-flips the stored mode).
            if (!isX86) {
                FilterChip(
                    selected = linuxBootMode == LinuxBootMode.ALPINE,
                    onClick = { onSelectBootMode(LinuxBootMode.ALPINE) },
                    label = { Text(stringResource(R.string.linux_boot_alpine), fontFamily = FontFamily.Monospace) },
                    shape = RoundedCornerShape(PodroidTokens.Radius.Chip),
                    colors = PodroidChipColors(),
                    modifier = Modifier.weight(1f),
                )
            }
            FilterChip(
                selected = linuxBootMode == LinuxBootMode.UEFI_DISK,
                onClick = { onSelectBootMode(LinuxBootMode.UEFI_DISK) },
                label = { Text(stringResource(R.string.linux_boot_uefi), fontFamily = FontFamily.Monospace) },
                shape = RoundedCornerShape(PodroidTokens.Radius.Chip),
                colors = PodroidChipColors(),
                modifier = Modifier.weight(1f),
            )
        }
        Text(
            text = stringResource(
                if (isX86) R.string.linux_boot_mode_hint_x86 else R.string.linux_boot_mode_hint
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = PodroidTokens.Spacing.XS),
        )

        if (linuxBootMode == LinuxBootMode.UEFI_DISK) {
            Spacer(Modifier.height(PodroidTokens.Spacing.SM))
            PodroidListRow(
                label = stringResource(R.string.linux_disk_title),
                value = disk?.name ?: stringResource(R.string.linux_disk_none),
                onClick = { if (vmNotRunning) onPickDisk() },
                divider = false,
                rightSlot = disk?.let { sel ->
                    {
                        Row(
                            modifier = Modifier.fillMaxWidth(0.62f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.End,
                        ) {
                            Text(
                                text = sel.name,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            Spacer(Modifier.width(PodroidTokens.Spacing.SM))
                            TextButton(onClick = onRemoveDisk, enabled = vmNotRunning) {
                                Text(
                                    stringResource(R.string.remove_image),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                },
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.MD),
            ) {
                PodroidPrimaryButton(
                    text = stringResource(R.string.linux_disk_picker_action),
                    onClick = { if (vmNotRunning) onPickDisk() },
                    modifier = Modifier.weight(1f),
                )
                PodroidGhostButton(
                    text = stringResource(R.string.create_image_action),
                    onClick = { if (vmNotRunning) onCreateDisk() },
                    modifier = Modifier.weight(1f),
                )
            }

            // ── Block divider: first disk | second disk ──
            Spacer(Modifier.height(PodroidTokens.Spacing.MD))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 1.dp)

            // Second DATA disk, inline between the boot disk and the ISO so it
            // reads "under the first disk, above the ISO". Empty on AVF.
            secondDiskSlot()

            // ── Block divider: second disk | install ISO ──
            Spacer(Modifier.height(PodroidTokens.Spacing.MD))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 1.dp)
            Spacer(Modifier.height(PodroidTokens.Spacing.SM))
            PodroidListRow(
                label = stringResource(R.string.linux_iso_title),
                value = iso?.name ?: stringResource(R.string.linux_iso_none),
                onClick = { if (vmNotRunning) onPickIso() },
                divider = false,
                rightSlot = iso?.let { sel ->
                    {
                        Row(
                            modifier = Modifier.fillMaxWidth(0.62f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.End,
                        ) {
                            Text(
                                text = sel.name,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            Spacer(Modifier.width(PodroidTokens.Spacing.SM))
                            TextButton(onClick = onRemoveIso, enabled = vmNotRunning) {
                                Text(
                                    stringResource(R.string.remove_image),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                },
            )
            PodroidPrimaryButton(
                text = stringResource(R.string.linux_iso_picker_action),
                onClick = { if (vmNotRunning) onPickIso() },
            )

            Spacer(Modifier.height(PodroidTokens.Spacing.SM))
            BootOrderChips(
                bootFromIso = bootFromIso,
                enabled = vmNotRunning,
                onChange = onBootFromIsoChange,
            )
        }
    }
}
