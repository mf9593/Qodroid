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
import com.pxkf.qodroid.ui.components.PodroidFilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pxkf.qodroid.R
import com.pxkf.qodroid.engine.LinuxBootMode
import com.pxkf.qodroid.ui.components.PodroidChipColors
import com.pxkf.qodroid.ui.components.PodroidGhostButton
import com.pxkf.qodroid.ui.components.PodroidGlassCard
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
    vmNotRunning: Boolean,
    onSelectBootMode: (LinuxBootMode) -> Unit,
    onPickDisk: () -> Unit,
    onCreateDisk: () -> Unit,
    onPickIso: () -> Unit,
    onRemoveDisk: () -> Unit,
    onRemoveIso: () -> Unit,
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

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.MD),
    ) {
        if (linuxBootMode == LinuxBootMode.UEFI_DISK) {
            PodroidGlassCard {
            PodroidListRow(
                label = stringResource(R.string.linux_disk_title),
                value = disk?.name ?: stringResource(R.string.linux_disk_none),
                onClick = { if (vmNotRunning) onPickDisk() },
                divider = false,
                verticalPadding = 0.dp,
                minHeight = 0.dp,
                verticalAlignment = Alignment.Top,
                clipShape = RectangleShape,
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
            Spacer(Modifier.height(PodroidTokens.Spacing.SM))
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
            }

            // Second DATA disk (SecondDiskOptions renders its own glass card).
            secondDiskSlot()

            PodroidGlassCard {
            PodroidListRow(
                label = stringResource(R.string.linux_iso_title),
                value = iso?.name ?: stringResource(R.string.linux_iso_none),
                onClick = { if (vmNotRunning) onPickIso() },
                divider = false,
                verticalPadding = 0.dp,
                minHeight = 0.dp,
                verticalAlignment = Alignment.Top,
                clipShape = RectangleShape,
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
            Spacer(Modifier.height(PodroidTokens.Spacing.SM))
            PodroidPrimaryButton(
                text = stringResource(R.string.linux_iso_picker_action),
                onClick = { if (vmNotRunning) onPickIso() },
            )
            }

        }
    }
}
