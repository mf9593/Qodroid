package com.pxkf.qodroid.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableChipColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import com.pxkf.qodroid.ui.theme.LocalPodroidDarkTheme
import com.pxkf.qodroid.ui.theme.podroidGlassBorder
import com.pxkf.qodroid.ui.theme.podroidGlassFill

/**
 * Shared FilterChip color scheme. Used wherever Material3 FilterChip appears so
 * every selection chip in the app behaves identically:
 *
 * - Unselected: translucent glass fill with neutral text
 * - Selected:   accent-tinted translucent glass with an accent rim — the accent
 *               reads as light through frosted glass rather than as a solid
 *               neon block, which kept the architecture card from clashing
 * - Disabled:   same shapes, dimmer — selection stays recognizable
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PodroidChipColors(): SelectableChipColors = FilterChipDefaults.filterChipColors(
    containerColor                  = podroidGlassFill(0.42f),
    labelColor                      = MaterialTheme.colorScheme.onSurfaceVariant,
    selectedContainerColor          = MaterialTheme.colorScheme.primary.copy(alpha = 0.22f),
    selectedLabelColor              = if (LocalPodroidDarkTheme.current) MaterialTheme.colorScheme.primary
                                      else MaterialTheme.colorScheme.onSurface,
    disabledContainerColor          = podroidGlassFill(0.22f),
    disabledLabelColor              = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
    disabledSelectedContainerColor  = MaterialTheme.colorScheme.primary.copy(alpha = 0.10f),
)

/**
 * Glass capsule chip used app-wide. Wraps Material3 [FilterChip] with the
 * shared translucent palette, a lit rim and a springy press-scale so every chip
 * (architecture, boot mode, resources, X11 settings) feels like the same
 * physical control.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PodroidFilterChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = CircleShape,
    colors: SelectableChipColors = PodroidChipColors(),
    border: BorderStroke? = null,
    centerLabel: Boolean = false,
) {
    val interaction = remember { MutableInteractionSource() }
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = if (centerLabel) {
            {
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) { label() }
            }
        } else label,
        modifier = modifier.podroidPressScale(interaction, 0.94f),
        enabled = enabled,
        shape = shape,
        colors = colors,
        border = border ?: FilterChipDefaults.filterChipBorder(
            enabled = enabled,
            selected = selected,
            borderColor = podroidGlassBorder(0.10f),
            selectedBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.58f),
            disabledBorderColor = podroidGlassBorder(0.06f),
            disabledSelectedBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.22f),
            borderWidth = 1.dp,
            selectedBorderWidth = 1.dp,
        ),
        interactionSource = interaction,
    )
}
