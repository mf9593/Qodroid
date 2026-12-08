package com.pxkf.qodroid.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pxkf.qodroid.ui.theme.PodroidTokens

/**
 * Canonical horizontal row used across Home, Settings, Setup, drawer, picker.
 * label = left, value = right, 1 px bottom divider drawn unless `divider = false`.
 *
 * `mono = true` renders the value in JetBrains Mono — for IPs, ports, paths.
 * `onClick` makes the row tappable (Settings rows that open a sub-screen pass
 * `value = "Dracula"` + `trailing = "›"`).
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
    rightSlot: @Composable (() -> Unit)? = null,
) {
    val rowMod = modifier
        .fillMaxWidth()
        .heightIn(min = 48.dp)
        .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
        .padding(vertical = PodroidTokens.Spacing.MD)

    Row(
        modifier = rowMod,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        if (rightSlot != null) {
            rightSlot()
        } else if (value != null) {
            // label above is the ONLY weighted child (weight(1f), filling), so it
            // consumes all leftover width and pushes this group flush to the right
            // edge. This group is deliberately UNWEIGHTED: it sizes to its content,
            // so a short value sits right next to the trailing chevron (no gap) at
            // the far right. Giving it a weight too would split the free space with
            // the label and leave the chevron stranded mid-row. A long value still
            // wraps/ellipsises via maxLines/overflow below.
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.SM),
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
            color = MaterialTheme.colorScheme.outline,
            thickness = 1.dp,
        )
    }
}
