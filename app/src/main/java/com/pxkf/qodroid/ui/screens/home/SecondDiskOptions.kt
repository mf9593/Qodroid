package com.pxkf.qodroid.ui.screens.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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
import com.pxkf.qodroid.ui.components.PodroidGlassCard
import com.pxkf.qodroid.ui.components.PodroidListRow
import com.pxkf.qodroid.ui.theme.PodroidTokens
import java.io.File

/**
 * The optional second DATA disk. [inCard] = true renders the standard glass
 * card (Linux options); false renders only the row/hint so the Windows image
 * card can host it in the same card.
 */
@Composable
fun SecondDiskOptions(
    secondDiskPath: String,
    onPick: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
    inCard: Boolean = true,
) {
    if (inCard) {
        PodroidGlassCard(modifier = modifier) {
            SecondDiskBody(secondDiskPath, onPick, onRemove)
        }
    } else {
        Column(modifier = modifier.fillMaxWidth()) {
            SecondDiskBody(secondDiskPath, onPick, onRemove)
        }
    }
}

@Composable
private fun SecondDiskBody(
    secondDiskPath: String,
    onPick: () -> Unit,
    onRemove: () -> Unit,
) {
    val disk = secondDiskPath.takeIf { it.isNotBlank() }?.let { File(it) }
    PodroidListRow(
        label = stringResource(R.string.second_disk_data_row),
        valueMaxLines = 1,
        onClick = onPick,
        divider = false,
        verticalPadding = 0.dp,
        minHeight = 0.dp,
        verticalAlignment = Alignment.Top,
                clipShape = RectangleShape,
        rightSlot = {
            Row(
                modifier = Modifier.fillMaxWidth(0.6f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.End,
            ) {
                if (disk != null) {
                    Text(
                        text = disk.name,
                        style = MaterialTheme.typography.bodyMedium,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(Modifier.width(PodroidTokens.Spacing.SM))
                    TextButton(onClick = onRemove) {
                        Text(
                            stringResource(R.string.second_disk_remove),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        },
    )
    Text(
        text = stringResource(R.string.second_disk_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = PodroidTokens.Spacing.SM),
    )
}
