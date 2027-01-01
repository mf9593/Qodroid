package com.pxkf.qodroid.ui.screens.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import com.pxkf.qodroid.ui.components.PodroidFilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import com.pxkf.qodroid.R
import com.pxkf.qodroid.ui.components.PodroidChipColors
import com.pxkf.qodroid.ui.theme.PodroidTokens

/**
 * Boot order for the UEFI disk paths (Windows + Linux imported disk): boot the
 * attached installer ISO first, or the disk first. Rendered in both boot-option
 * panels because both map onto the same bootindex decision in the QEMU args.
 */
@Composable
internal fun BootOrderChips(
    bootFromIso: Boolean,
    enabled: Boolean,
    onChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        GroupLabel(stringResource(R.string.boot_order_title))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.SM),
        ) {
            PodroidFilterChip(
                selected = !bootFromIso,
                onClick = { if (enabled) onChange(false) },
                enabled = enabled,
                label = {
                    Text(stringResource(R.string.boot_order_disk), fontFamily = FontFamily.Monospace)
                },
                shape = RoundedCornerShape(PodroidTokens.Radius.Chip),
                colors = PodroidChipColors(),
                centerLabel = true,
                modifier = Modifier.weight(1f),
            )
            PodroidFilterChip(
                selected = bootFromIso,
                onClick = { if (enabled) onChange(true) },
                enabled = enabled,
                label = {
                    Text(stringResource(R.string.boot_order_iso), fontFamily = FontFamily.Monospace)
                },
                shape = RoundedCornerShape(PodroidTokens.Radius.Chip),
                colors = PodroidChipColors(),
                centerLabel = true,
                modifier = Modifier.weight(1f),
            )
        }
    }
}
