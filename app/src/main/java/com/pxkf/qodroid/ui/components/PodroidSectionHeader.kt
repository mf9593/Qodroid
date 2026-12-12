package com.pxkf.qodroid.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.pxkf.qodroid.ui.theme.PodroidTokens

/**
 * Prominent section heading for the Status screen (and anywhere a section needs
 * to read at a glance).
 *
 * A small accent-coloured marker sits before the title so the eye can scan the
 * section boundaries without reading: pass [RoundedCornerShape] (the default)
 * for a top-level section and [CircleShape] for a nested sub-heading.
 *
 * The title is rendered 2 sp larger than body text
 * ([PodroidTokens.TypeSize.Title] = 14 sp vs body 12 sp) in a semibold weight
 * and the strong on-surface colour, so it clearly outranks the rows beneath it.
 */
@Composable
fun PodroidSectionHeader(
    text: String,
    modifier: Modifier = Modifier,
    markerShape: Shape = RoundedCornerShape(3.dp),
    markerSize: Dp = 10.dp,
    topPadding: Dp = PodroidTokens.Spacing.LG,
    bottomPadding: Dp = PodroidTokens.Spacing.SM,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.SM),
        modifier = modifier.padding(top = topPadding, bottom = bottomPadding),
    ) {
        Box(
            modifier = Modifier
                .size(markerSize)
                .clip(markerShape)
                .background(MaterialTheme.colorScheme.primary),
        )
        Text(
            text = text,
            fontSize = PodroidTokens.TypeSize.Title,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            fontFamily = PodroidTokens.ui(),
        )
    }
}
