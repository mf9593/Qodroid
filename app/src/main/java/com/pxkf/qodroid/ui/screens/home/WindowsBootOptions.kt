package com.pxkf.qodroid.ui.screens.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pxkf.qodroid.R
import com.pxkf.qodroid.engine.VncStatus
import com.pxkf.qodroid.ui.components.PodroidGhostButton
import com.pxkf.qodroid.ui.components.PodroidGlassCard
import com.pxkf.qodroid.ui.components.PodroidListRow
import com.pxkf.qodroid.ui.components.PodroidPrimaryButton
import com.pxkf.qodroid.ui.components.PodroidStatus
import com.pxkf.qodroid.ui.components.PodroidStatusColors
import com.pxkf.qodroid.ui.components.PodroidSwitch
import com.pxkf.qodroid.ui.theme.PodroidTokens
import com.pxkf.qodroid.x11.X11Constants
import java.io.File

/**
 * Everything that decides what the Windows profile will boot, shown on the Home
 * page under the mode chips: the disk image, whether a display is exposed, and
 * which firmware runs.
 *
 * The boot-order chips live in the top [HomeModeCard]; here every remaining
 * option group is wrapped in [PodroidGlassCard]. The Windows image and the
 * optional second data disk share one card; the install ISO and driver ISO
 * share one card; VNC screen + LAN exposure share one card.
 */
@Composable
fun WindowsBootOptions(
    customImagePath: String,
    windowsIsoPath: String,
    driverIsoPath: String,
    vncEnabled: Boolean,
    vncExpose: Boolean,
    uefiEnabled: Boolean,
    vmNotRunning: Boolean,
    isWindowsMode: Boolean,
    isX86: Boolean,
    vncStatus: VncStatus,
    onPickImage: () -> Unit,
    onCreateImage: () -> Unit,
    onPickIso: () -> Unit,
    onRemoveImage: () -> Unit,
    onRemoveIso: () -> Unit,
    onPickDriverIso: () -> Unit,
    onRemoveDriverIso: () -> Unit,
    onVncChange: (Boolean) -> Unit,
    onVncExposeChange: (Boolean) -> Unit,
    onUefiChange: (Boolean) -> Unit,
    hasSecondDiskSlot: Boolean = false,
    secondDiskSlot: @Composable () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    if (!isWindowsMode) return

    val selected = customImagePath.takeIf { it.isNotBlank() }?.let { File(it) }
    val iso = windowsIsoPath.takeIf { it.isNotBlank() }?.let { File(it) }
    val driverIso = driverIsoPath.takeIf { it.isNotBlank() }?.let { File(it) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.MD),
    ) {
        // Windows image + second data disk in one card. The image file name
        // occupies its own full-width line so long names are not squeezed into
        // the right half next to the Remove button.
        PodroidGlassCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.windows_image_title),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = selected?.name ?: stringResource(R.string.windows_image_none),
                        style = MaterialTheme.typography.bodyMedium,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth().padding(top = PodroidTokens.Spacing.XS),
                    )
                }
                if (selected != null) {
                    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
                        TextButton(
                            onClick = onRemoveImage,
                            enabled = vmNotRunning,
                            modifier = Modifier.height(32.dp),
                            contentPadding = PaddingValues(
                                horizontal = PodroidTokens.Spacing.SM,
                                vertical = 0.dp,
                            ),
                        ) {
                            Text(
                                stringResource(R.string.remove_image),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(PodroidTokens.Spacing.SM))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.MD),
            ) {
                PodroidPrimaryButton(
                    text = stringResource(R.string.windows_image_picker_action),
                    onClick = onPickImage,
                    modifier = Modifier.weight(1f),
                )
                PodroidGhostButton(
                    text = stringResource(R.string.create_image_action),
                    onClick = onCreateImage,
                    modifier = Modifier.weight(1f),
                )
            }
            if (hasSecondDiskSlot) {
                Spacer(Modifier.height(PodroidTokens.Spacing.MD))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 1.dp)
                Spacer(Modifier.height(PodroidTokens.Spacing.MD))
                secondDiskSlot()
            }
        }

        // Install ISO + second ISO (driver) in one card.
        PodroidGlassCard {
            PodroidListRow(
                label = stringResource(R.string.windows_iso_title),
                value = iso?.name ?: stringResource(R.string.windows_iso_none),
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
                text = stringResource(R.string.windows_iso_picker_action),
                onClick = { if (vmNotRunning) onPickIso() },
            )
            Spacer(Modifier.height(PodroidTokens.Spacing.MD))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 1.dp)
            Spacer(Modifier.height(PodroidTokens.Spacing.MD))
            PodroidListRow(
                label = stringResource(R.string.windows_driver_iso_title),
                value = driverIso?.name ?: stringResource(R.string.windows_driver_iso_none),
                onClick = { if (vmNotRunning) onPickDriverIso() },
                divider = false,
                verticalPadding = 0.dp,
                minHeight = 0.dp,
                verticalAlignment = Alignment.Top,
                clipShape = RectangleShape,
                rightSlot = driverIso?.let { sel ->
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
                            TextButton(onClick = onRemoveDriverIso, enabled = vmNotRunning) {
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
                text = stringResource(R.string.windows_driver_iso_picker_action),
                onClick = { if (vmNotRunning) onPickDriverIso() },
            )
            Text(
                text = stringResource(R.string.windows_driver_iso_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = PodroidTokens.Spacing.SM),
            )
        }

        // VNC screen + LAN exposure in one card.
        PodroidGlassCard {
            PodroidListRow(
                label = stringResource(R.string.vnc_title),
                value = when (vncStatus) {
                    is VncStatus.Listening -> stringResource(
                        R.string.vnc_status_listening, vncStatus.port
                    )
                    VncStatus.Waiting -> stringResource(R.string.vnc_status_waiting)
                    is VncStatus.Failed -> stringResource(R.string.vnc_status_failed)
                    VncStatus.Off -> stringResource(R.string.vnc_status_off)
                },
                onClick = { if (vmNotRunning) onVncChange(!vncEnabled) },
                divider = false,
                verticalPadding = 0.dp,
                minHeight = 0.dp,
                verticalAlignment = Alignment.Top,
                clipShape = RectangleShape,
                rightSlot = {
                    PodroidSwitch(
                        checked = vncEnabled,
                        onCheckedChange = onVncChange,
                        enabled = vmNotRunning,
                        compact = true,
                    )
                },
            )
            Text(
                text = stringResource(R.string.vnc_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = PodroidTokens.Spacing.SM),
            )
            Spacer(Modifier.height(PodroidTokens.Spacing.SM))
            PodroidStatus(
                label = stringResource(R.string.vnc_endpoint, X11Constants.QEMU_VNC_PORT),
                dotColor = when (vncStatus) {
                    is VncStatus.Listening -> PodroidStatusColors.Running
                    VncStatus.Waiting -> PodroidStatusColors.Starting
                    is VncStatus.Failed -> MaterialTheme.colorScheme.error
                    VncStatus.Off -> PodroidStatusColors.Stopped
                },
            )
            Spacer(Modifier.height(PodroidTokens.Spacing.MD))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 1.dp)
            Spacer(Modifier.height(PodroidTokens.Spacing.MD))
            PodroidListRow(
                label = stringResource(R.string.vnc_expose_title),
                value = stringResource(
                    if (vncExpose) R.string.vnc_expose_lan else R.string.vnc_expose_loopback
                ),
                onClick = { if (vmNotRunning) onVncExposeChange(!vncExpose) },
                divider = false,
                verticalPadding = 0.dp,
                minHeight = 0.dp,
                verticalAlignment = Alignment.Top,
                clipShape = RectangleShape,
                rightSlot = {
                    PodroidSwitch(
                        checked = vncExpose,
                        onCheckedChange = onVncExposeChange,
                        enabled = vmNotRunning,
                        compact = true,
                    )
                },
            )
            Text(
                text = stringResource(R.string.vnc_expose_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = PodroidTokens.Spacing.SM),
            )
        }

        if (isX86) {
            PodroidGlassCard {
                PodroidListRow(
                    label = stringResource(R.string.windows_uefi_title),
                    value = stringResource(
                        if (uefiEnabled) R.string.windows_uefi_ovmf else R.string.windows_uefi_bios
                    ),
                    onClick = { if (vmNotRunning) onUefiChange(!uefiEnabled) },
                    divider = false,
                    verticalPadding = 0.dp,
                    minHeight = 0.dp,
                    verticalAlignment = Alignment.Top,
                clipShape = RectangleShape,
                    rightSlot = {
                        PodroidSwitch(
                            checked = uefiEnabled,
                            onCheckedChange = onUefiChange,
                            enabled = vmNotRunning,
                            compact = true,
                        )
                    },
                )
                Text(
                    text = stringResource(R.string.windows_uefi_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = PodroidTokens.Spacing.SM),
                )
            }
        }
    }
}
