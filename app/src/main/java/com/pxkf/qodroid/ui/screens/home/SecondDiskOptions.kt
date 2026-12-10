package com.pxkf.qodroid.ui.screens.home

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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import com.pxkf.qodroid.R
import com.pxkf.qodroid.ui.components.PodroidListRow
import com.pxkf.qodroid.ui.theme.PodroidTokens
import java.io.File

/**
 * The optional second DATA disk, rendered as a single [PodroidListRow] — the
 * SAME row pattern as the first-disk and ISO rows (label left; single-line
 * mono file name + a trailing "Remove" button right).
 *
 * It has NO section header of its own: the Home caller passes this composable
 * as a slot into [WindowsBootOptions] / [LinuxBootOptions], which invoke it
 * BETWEEN the first-disk row and the ISO row. Sitting inline there, a section
 * title would break the disk → ISO flow and read as a separate block, so the
 * row (plus the small hint below it) is the whole component.
 *
 * LAYOUT NOTE: the row's value is only ever a single ellipsised file name.
 * Never put a whole sentence in the value slot — PodroidListRow's label fills
 * `weight(1f)` and its value hugs the right edge, so prose there wraps
 * mid-word and misaligns the row. Any explanatory text goes in the full-width
 * `bodySmall` hint below the row.
 *
 * Unlike the first disk (whose bus is fixed by the boot profile) this drive is
 * pure extra storage: it is never given a `bootindex`, so the first disk stays
 * the boot device. Path is chosen here; bus (virtio-blk / SATA / virtio-scsi /
 * NVMe / USB) is chosen in QEMU settings under "Second disk interface",
 * mirroring how the first disk splits path-in-Home from bus-in-Settings.
 *
 * QEMU-only: the Home caller only passes this slot through on the QEMU backend
 * (it is null / empty on AVF, which has no second-disk support).
 */
@Composable
fun SecondDiskOptions(
    secondDiskPath: String,
    onPick: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val disk = secondDiskPath.takeIf { it.isNotBlank() }?.let { File(it) }

    Column(modifier = modifier.fillMaxWidth()) {
        // A tap anywhere on the row opens the picker; the trailing button is a
        // separate target so an attached drive can be detached without going
        // through the file dialog first. Value is a single ellipsised line.
        PodroidListRow(
            label = stringResource(R.string.second_disk_data_row),
            valueMaxLines = 1,
            onClick = onPick,
            divider = false,
            rightSlot = {
                Row(
                    modifier = Modifier.fillMaxWidth(0.6f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = androidx.compose.foundation.layout.Arrangement.End,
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
            modifier = Modifier.padding(top = PodroidTokens.Spacing.XS),
        )
    }
}
