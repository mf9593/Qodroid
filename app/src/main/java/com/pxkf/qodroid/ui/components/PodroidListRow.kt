package com.pxkf.qodroid.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.pxkf.qodroid.ui.theme.PodroidTokens

/**
 * Canonical horizontal row used across Home, Settings, Setup, drawer, picker.
 * label = left, value = right, 1 px bottom divider drawn unless `divider = false`.
 *
 * `mono = true` renders the value in JetBrains Mono — for IPs, ports, paths.
 * `onClick` makes the row tappable with a soft accent wash + slight press-scale
 * on touch-down (and the platform ripple).
 */
@Composable
fun PodroidListRow(
    label: String,
    modifier: Modifier = Modifier,
    value: String? = null,
    trailing: String? = null,
    mono: Boolean = false,
    onClick: (() -> Unit)? = null,
    divider: Boolean = true,
    valueMaxLines: Int = Int.MAX_VALUE,
    verticalPadding: Dp = 14.dp,
    minHeight: Dp = 52.dp,
    verticalAlignment: Alignment.Vertical = Alignment.CenterVertically,
    clipShape: Shape = RoundedCornerShape(PodroidTokens.Radius.Mini),
    rightSlot: @Composable (() -> Unit)? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val wash by animateColorAsState(
        targetValue = if (pressed) MaterialTheme.colorScheme.primary.copy(alpha = 0.09f) else Color.Transparent,
        label = "rowWash",
    )
    val pressModifier = Modifier.podroidPressScale(interaction, 0.985f)
    val rowMod = Modifier
        .fillMaxWidth()
        .heightIn(min = minHeight)
        .then(if (onClick != null) {
            Modifier
                .clip(clipShape)
                .background(wash)
                .clickable(
                    interactionSource = interaction,
                    indication = LocalIndication.current,
                    role = Role.Button,
                    onClick = onClick,
                )
        } else Modifier)
        .padding(vertical = verticalPadding)

    // Row + divider are wrapped in a Column so the divider belongs to the row.
    // Emitted as two siblings they would each pick up the host Column's
    // spacedBy() gap where the caller uses one (Settings does), leaving the
    // 1 px line floating one gap away from its row on both sides.
    Column(modifier = modifier.fillMaxWidth().then(if (onClick != null) pressModifier else Modifier)) {
        Row(
            modifier = rowMod,
            verticalAlignment = verticalAlignment,
            horizontalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.SM),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = if (rightSlot != null) Modifier.weight(1f) else Modifier,
            )
            if (rightSlot != null) {
                rightSlot()
            } else if (value != null) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.SM, Alignment.End),
                ) {
                    Text(
                        text = value,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontFamily = if (mono) PodroidTokens.mono() else FontFamily.Default,
                        textAlign = TextAlign.End,
                        maxLines = valueMaxLines,
                        overflow = if (valueMaxLines < Int.MAX_VALUE) TextOverflow.Ellipsis else TextOverflow.Clip,
                    )
                    if (trailing != null) {
                        Text(
                            text = trailing,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        if (divider) {
            HorizontalDivider(
                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.55f),
                thickness = 1.dp,
            )
        }
    }
}
