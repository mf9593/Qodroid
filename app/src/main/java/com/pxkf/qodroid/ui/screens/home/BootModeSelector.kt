package com.pxkf.qodroid.ui.screens.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pxkf.qodroid.R
import com.pxkf.qodroid.engine.LinuxBootMode
import com.pxkf.qodroid.engine.VmArch
import com.pxkf.qodroid.engine.VmMode
import com.pxkf.qodroid.ui.components.PodroidChipColors
import com.pxkf.qodroid.ui.components.PodroidFilterChip
import com.pxkf.qodroid.ui.theme.PodroidTokens
import com.pxkf.qodroid.ui.theme.podroidGlassBorder
import com.pxkf.qodroid.ui.theme.podroidGlassFill

/**
 * Unified top control card on Home: architecture (Win桌面 / ARM64 / x86_64),
 * boot mode (Linux / Windows) and Linux boot method (built-in Alpine / imported
 * UEFI disk) all live in one glass card above every other card.
 *
 * In compact landscape the three groups sit side by side (no hints) so the card
 * stays shallow and leaves room for the hero/actions columns below.
 */
@Composable
fun HomeModeCard(
    selected: VmMode,
    selectedArch: VmArch,
    customImagePath: String,
    onSelect: (VmMode) -> Unit,
    onSelectArch: (VmArch) -> Unit,
    pocketntSelected: Boolean = false,
    onSelectPocketNT: () -> Unit = {},
    linuxBootMode: LinuxBootMode = LinuxBootMode.ALPINE,
    isX86: Boolean = false,
    onSelectLinuxBootMode: (LinuxBootMode) -> Unit = {},
    showBootOrder: Boolean = false,
    bootFromIso: Boolean = false,
    bootOrderEnabled: Boolean = true,
    onBootFromIsoChange: (Boolean) -> Unit = {},
    compact: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Surface(
        // Landscape keeps this card in the left column at full column width so
        // it lines up with the status/options cards below it.
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(PodroidTokens.Radius.Card),
        color = podroidGlassFill(0.46f),
        border = BorderStroke(1.dp, podroidGlassBorder()),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        if (compact) {
            // Landscape puts this card in the left-hand column at the same
            // width as the other cards there. Architecture uses the full row;
            // boot mode and Linux method split the second row evenly.
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                ArchitectureGroup(
                    selectedArch = selectedArch,
                    pocketntSelected = pocketntSelected,
                    onSelectArch = onSelectArch,
                    onSelectPocketNT = onSelectPocketNT,
                    modifier = Modifier.fillMaxWidth(),
                    spacing = 6.dp,
                    compactChips = true,
                    fill = true,
                )
                if (!pocketntSelected) {
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.MD),
                        verticalAlignment = androidx.compose.ui.Alignment.Top,
                    ) {
                        // Keep the chips at intrinsic width so labels like
                        // "Windows" / "Alpine" never ellipsize in the narrow
                        // half-width landscape column.
                        BootModeGroup(
                            selected = selected,
                            onSelect = onSelect,
                            spacing = 6.dp,
                            compactChips = true,
                            fill = false,
                        )
                        if (selected == VmMode.LINUX) {
                            LinuxBootModeGroup(
                                linuxBootMode = linuxBootMode,
                                isX86 = isX86,
                                onSelectLinuxBootMode = onSelectLinuxBootMode,
                                spacing = 6.dp,
                                compactChips = true,
                                fill = false,
                            )
                        }
                    }
                }
                if (!pocketntSelected && selected == VmMode.WINDOWS && customImagePath.isBlank()) {
                    Spacer(Modifier.height(PodroidTokens.Spacing.XS))
                    Text(
                        text = stringResource(R.string.boot_mode_windows_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (showBootOrder) {
                    Spacer(Modifier.height(6.dp))
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f),
                        thickness = 1.dp,
                    )
                    Spacer(Modifier.height(6.dp))
                    BootOrderChips(
                        bootFromIso = bootFromIso,
                        enabled = bootOrderEnabled,
                        onChange = onBootFromIsoChange,
                    )
                }
            }
        } else {
            Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                ArchitectureGroup(
                    selectedArch = selectedArch,
                    pocketntSelected = pocketntSelected,
                    onSelectArch = onSelectArch,
                    onSelectPocketNT = onSelectPocketNT,
                )
                if (pocketntSelected) {
                    Spacer(Modifier.height(PodroidTokens.Spacing.XS))
                    Text(
                        text = stringResource(R.string.pocketnt_home_mode_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Spacer(Modifier.height(PodroidTokens.Spacing.MD))
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f),
                        thickness = 1.dp,
                    )
                    Spacer(Modifier.height(PodroidTokens.Spacing.MD))
                    BootModeGroup(selected = selected, onSelect = onSelect)
                    Spacer(Modifier.height(PodroidTokens.Spacing.XS))
                    Text(
                        text = stringResource(R.string.boot_mode_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (selected == VmMode.WINDOWS && customImagePath.isBlank()) {
                        Spacer(Modifier.height(PodroidTokens.Spacing.XS))
                        Text(
                            text = stringResource(R.string.boot_mode_windows_empty),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (selected == VmMode.LINUX) {
                        Spacer(Modifier.height(PodroidTokens.Spacing.MD))
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f),
                            thickness = 1.dp,
                        )
                        Spacer(Modifier.height(PodroidTokens.Spacing.MD))
                        LinuxBootModeGroup(
                            linuxBootMode = linuxBootMode,
                            isX86 = isX86,
                            onSelectLinuxBootMode = onSelectLinuxBootMode,
                        )
                        Spacer(Modifier.height(PodroidTokens.Spacing.XS))
                        Text(
                            text = stringResource(
                                if (isX86) R.string.linux_boot_mode_hint_x86 else R.string.linux_boot_mode_hint
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (showBootOrder) {
                        Spacer(Modifier.height(PodroidTokens.Spacing.MD))
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f),
                            thickness = 1.dp,
                        )
                        Spacer(Modifier.height(PodroidTokens.Spacing.MD))
                        BootOrderChips(
                            bootFromIso = bootFromIso,
                            enabled = bootOrderEnabled,
                            onChange = onBootFromIsoChange,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun GroupLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(bottom = PodroidTokens.Spacing.XS),
    )
}

@Composable
private fun ArchitectureGroup(
    selectedArch: VmArch,
    pocketntSelected: Boolean,
    onSelectArch: (VmArch) -> Unit,
    onSelectPocketNT: () -> Unit,
    modifier: Modifier = Modifier,
    spacing: androidx.compose.ui.unit.Dp = PodroidTokens.Spacing.SM,
    compactChips: Boolean = false,
    fill: Boolean = true,
) {
    Column(modifier = modifier) {
        GroupLabel(stringResource(R.string.arch_select))
        Row(
            modifier = if (fill) Modifier.fillMaxWidth() else Modifier.wrapContentWidth(),
            horizontalArrangement = Arrangement.spacedBy(spacing),
        ) {
            PodroidFilterChip(
                selected = pocketntSelected,
                onClick = onSelectPocketNT,
                label = {
                    Text(
                        text = stringResource(R.string.pocketnt_home_title),
                        fontFamily = FontFamily.Monospace,
                        fontSize = if (compactChips) 12.sp else 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                shape = CircleShape,
                colors = PodroidChipColors(),
                centerLabel = fill,
                modifier = if (fill) Modifier.weight(1f) else Modifier,
            )
            PodroidFilterChip(
                selected = !pocketntSelected && selectedArch == VmArch.ARM64,
                onClick = { onSelectArch(VmArch.ARM64) },
                label = {
                    Text(
                        "ARM64",
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                shape = CircleShape,
                colors = PodroidChipColors(),
                centerLabel = fill,
                modifier = if (fill) Modifier.weight(1f) else Modifier,
            )
            PodroidFilterChip(
                selected = !pocketntSelected && selectedArch == VmArch.X86_64,
                onClick = { onSelectArch(VmArch.X86_64) },
                label = {
                    Text(
                        "x86_64",
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                shape = CircleShape,
                colors = PodroidChipColors(),
                centerLabel = fill,
                modifier = if (fill) Modifier.weight(1f) else Modifier,
            )
        }
    }
}

@Composable
private fun BootModeGroup(
    selected: VmMode,
    onSelect: (VmMode) -> Unit,
    modifier: Modifier = Modifier,
    spacing: androidx.compose.ui.unit.Dp = PodroidTokens.Spacing.SM,
    compactChips: Boolean = false,
    fill: Boolean = true,
) {
    Column(modifier = modifier) {
        GroupLabel(stringResource(R.string.boot_mode))
        Row(
            modifier = if (fill) Modifier.fillMaxWidth() else Modifier.wrapContentWidth(),
            horizontalArrangement = Arrangement.spacedBy(spacing),
        ) {
            PodroidFilterChip(
                selected = selected == VmMode.LINUX,
                onClick = { onSelect(VmMode.LINUX) },
                label = {
                    Text(
                        text = stringResource(R.string.dual_terminal_linux),
                        fontFamily = FontFamily.Monospace,
                        fontSize = if (compactChips) 12.sp else 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                shape = CircleShape,
                colors = PodroidChipColors(),
                centerLabel = fill,
                modifier = if (fill) Modifier.weight(1f) else Modifier,
            )
            PodroidFilterChip(
                selected = selected == VmMode.WINDOWS,
                onClick = { onSelect(VmMode.WINDOWS) },
                label = {
                    Text(
                        text = stringResource(R.string.dual_terminal_windows),
                        fontFamily = FontFamily.Monospace,
                        fontSize = if (compactChips) 12.sp else 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                shape = CircleShape,
                colors = PodroidChipColors(),
                centerLabel = fill,
                modifier = if (fill) Modifier.weight(1f) else Modifier,
            )
        }
    }
}

@Composable
private fun LinuxBootModeGroup(
    linuxBootMode: LinuxBootMode,
    isX86: Boolean,
    onSelectLinuxBootMode: (LinuxBootMode) -> Unit,
    modifier: Modifier = Modifier,
    spacing: androidx.compose.ui.unit.Dp = PodroidTokens.Spacing.SM,
    compactChips: Boolean = false,
    fill: Boolean = true,
) {
    Column(modifier = modifier) {
        GroupLabel(stringResource(R.string.linux_boot_mode_title))
        Row(
            modifier = if (fill) Modifier.fillMaxWidth() else Modifier.wrapContentWidth(),
            horizontalArrangement = Arrangement.spacedBy(spacing),
        ) {
            if (!isX86) {
                PodroidFilterChip(
                    selected = linuxBootMode == LinuxBootMode.ALPINE,
                    onClick = { onSelectLinuxBootMode(LinuxBootMode.ALPINE) },
                    label = {
                        Text(
                            text = if (compactChips) "Alpine" else stringResource(R.string.linux_boot_alpine),
                            fontFamily = FontFamily.Monospace,
                            fontSize = if (compactChips) 12.sp else 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    shape = CircleShape,
                    colors = PodroidChipColors(),
                    centerLabel = fill,
                modifier = if (fill) Modifier.weight(1f) else Modifier,
                )
            }
            PodroidFilterChip(
                selected = linuxBootMode == LinuxBootMode.UEFI_DISK,
                onClick = { onSelectLinuxBootMode(LinuxBootMode.UEFI_DISK) },
                label = {
                    Text(
                        text = if (compactChips) "UEFI" else stringResource(R.string.linux_boot_uefi),
                        fontFamily = FontFamily.Monospace,
                        fontSize = if (compactChips) 12.sp else 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                shape = CircleShape,
                colors = PodroidChipColors(),
                centerLabel = fill,
                modifier = if (fill) Modifier.weight(1f) else Modifier,
            )
        }
    }
}
