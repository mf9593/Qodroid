package com.pxkf.qodroid.ui.screens.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pxkf.qodroid.R
import com.pxkf.qodroid.engine.VncStatus
import com.pxkf.qodroid.ui.components.PodroidGhostButton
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
 * It is here rather than on the terminal page because those three inputs were
 * previously split across two screens — the mode chip here, the image and
 * options there — so a boot could be configured only by navigating away from
 * the page that starts it.
 *
 * The VNC address is shown rather than just a switch, because it is the one
 * value the user may need elsewhere (a desktop viewer, another machine) and it
 * is the actual thing the switch controls.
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
    bootFromIso: Boolean,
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
    onBootFromIsoChange: (Boolean) -> Unit,
    /**
     * Optional second DATA disk row, rendered between the Windows image picker
     * and the ISO row (so it reads "under the boot disk, above the ISO"). The
     * Home caller passes a [SecondDiskOptions] slot on QEMU; empty on AVF,
     * which has no second-disk support. Empty by default so the slot is
     * invisible when unused.
     */
    secondDiskSlot: @Composable () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    if (!isWindowsMode) return

    val selected = customImagePath.takeIf { it.isNotBlank() }?.let { File(it) }
    val iso = windowsIsoPath.takeIf { it.isNotBlank() }?.let { File(it) }
    val driverIso = driverIsoPath.takeIf { it.isNotBlank() }?.let { File(it) }

    Column(modifier = modifier.fillMaxWidth()) {
        PodroidListRow(
            label = stringResource(R.string.windows_image_title),
            value = selected?.name ?: stringResource(R.string.windows_image_none),
            onClick = onPickImage,
            divider = false,
            rightSlot = selected?.let { sel ->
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
                        TextButton(onClick = onRemoveImage, enabled = vmNotRunning) {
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

        // ── Block divider: first disk | second disk ──
        Spacer(Modifier.height(PodroidTokens.Spacing.MD))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 1.dp)
        Spacer(Modifier.height(PodroidTokens.Spacing.SM))

        // Second DATA disk, inline between the boot disk and the ISO so it
        // reads "under the first disk, above the ISO". Empty on AVF.
        secondDiskSlot()

        // ── Block divider: second disk | install ISO ──
        Spacer(Modifier.height(PodroidTokens.Spacing.MD))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 1.dp)
        Spacer(Modifier.height(PodroidTokens.Spacing.SM))
        PodroidListRow(
            label = stringResource(R.string.windows_iso_title),
            value = iso?.name ?: stringResource(R.string.windows_iso_none),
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
            text = stringResource(R.string.windows_iso_picker_action),
            onClick = { if (vmNotRunning) onPickIso() },
        )

        // ── Block divider: install ISO | second ISO (driver) ──
        Spacer(Modifier.height(PodroidTokens.Spacing.MD))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 1.dp)
        Spacer(Modifier.height(PodroidTokens.Spacing.SM))
        PodroidListRow(
            label = stringResource(R.string.windows_driver_iso_title),
            value = driverIso?.name ?: stringResource(R.string.windows_driver_iso_none),
            onClick = { if (vmNotRunning) onPickDriverIso() },
            divider = false,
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
        PodroidPrimaryButton(
            text = stringResource(R.string.windows_driver_iso_picker_action),
            onClick = { if (vmNotRunning) onPickDriverIso() },
        )
        Text(
            text = stringResource(R.string.windows_driver_iso_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            // Follows a button (no built-in bottom padding), unlike the other
            // hints which sit under a padded list row — so it needs a larger top
            // margin to read with the same breathing room.
            modifier = Modifier.padding(top = PodroidTokens.Spacing.LG),
        )
        Spacer(Modifier.height(PodroidTokens.Spacing.MD))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 1.dp)
        Spacer(Modifier.height(PodroidTokens.Spacing.SM))
        BootOrderChips(
            bootFromIso = bootFromIso,
            enabled = vmNotRunning,
            onChange = onBootFromIsoChange,
        )

        Spacer(Modifier.height(PodroidTokens.Spacing.MD))

        PodroidListRow(
            label = stringResource(R.string.vnc_title),
            // Show the status, not just the intent: the switch says what will be
            // asked for, the status line says whether a server is there now.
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
            rightSlot = {
                PodroidSwitch(
                    checked = vncEnabled,
                    onCheckedChange = onVncChange,
                    enabled = vmNotRunning,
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
        Spacer(Modifier.height(PodroidTokens.Spacing.SM))

        PodroidListRow(
            label = stringResource(R.string.vnc_expose_title),
            // The address shown depends on the switch: off means the in-app
            // viewer on this phone (127.0.0.1), on means any peer on the LAN
            // can reach the same port via this phone's address.
            value = stringResource(
                if (vncExpose) R.string.vnc_expose_lan else R.string.vnc_expose_loopback
            ),
            onClick = { if (vmNotRunning) onVncExposeChange(!vncExpose) },
            divider = false,
            rightSlot = {
                PodroidSwitch(
                    checked = vncExpose,
                    onCheckedChange = onVncExposeChange,
                    enabled = vmNotRunning,
                )
            },
        )
        Text(
            text = stringResource(R.string.vnc_expose_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = PodroidTokens.Spacing.SM),
        )
        Spacer(Modifier.height(PodroidTokens.Spacing.MD))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 1.dp)
        Spacer(Modifier.height(PodroidTokens.Spacing.SM))

        if (isX86) {
            PodroidListRow(
                label = stringResource(R.string.windows_uefi_title),
                value = stringResource(
                    if (uefiEnabled) R.string.windows_uefi_ovmf else R.string.windows_uefi_bios
                ),
                onClick = { if (vmNotRunning) onUefiChange(!uefiEnabled) },
                divider = false,
                rightSlot = {
                    PodroidSwitch(
                        checked = uefiEnabled,
                        onCheckedChange = onUefiChange,
                        enabled = vmNotRunning,
                    )
                },
            )
            Text(
                text = stringResource(R.string.windows_uefi_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = PodroidTokens.Spacing.SM),
            )
            Spacer(Modifier.height(PodroidTokens.Spacing.MD))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 1.dp)
            Spacer(Modifier.height(PodroidTokens.Spacing.SM))
        }
    }
}

