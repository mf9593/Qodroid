package com.pxkf.qodroid.ui.screens.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.pxkf.qodroid.R
import com.pxkf.qodroid.ui.components.PodroidChipColors
import com.pxkf.qodroid.ui.components.PodroidGhostButton
import com.pxkf.qodroid.ui.components.PodroidPrimaryButton
import com.pxkf.qodroid.ui.theme.PodroidTokens
import java.io.File

/** Sizes offered by [CreateImageDialog]; 2 GB matches storage.img's default. */
private val CREATE_IMAGE_SIZES_GB = listOf(2, 4, 8, 16, 32, 64, 128)

/** Where the new image is written. Internal storage is the app's own
 *  filesDir/disks (fast, but dies with the app and has no file-manager view). */
private enum class CreateLocation { SHARED, INTERNAL }

/**
 * Asks for a size and creates a blank raw disk image next to the existing
 * selection, then hands the new path back through [onCreate].
 *
 * A dialog rather than a page: creating an image is one decision (how big) and
 * belongs beside the "Select disk image" button it complements.
 */
@Composable
fun CreateImageDialog(
    onCreate: (path: String, sizeGb: Int, format: HomeViewModel.ImageFormat) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var sizeGb by rememberSaveable { mutableIntStateOf(8) }
    var format by rememberSaveable { mutableStateOf(HomeViewModel.ImageFormat.RAW) }
    var location by rememberSaveable { mutableStateOf(CreateLocation.SHARED) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = androidx.compose.foundation.shape.RoundedCornerShape(PodroidTokens.Radius.Dialog),
            color = MaterialTheme.colorScheme.surface,
            border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(PodroidTokens.Spacing.LG),
                verticalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.SM),
            ) {
                Text(
                    text = stringResource(R.string.create_image_title),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = stringResource(R.string.create_image_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Spacer(Modifier.height(PodroidTokens.Spacing.XS))
                Text(
                    text = stringResource(R.string.create_image_size_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                // Same equal-width, single-line chip grid as the QEMU option
                // dialog, so a long label never wraps and shoves its neighbours.
                CREATE_IMAGE_SIZES_GB.chunked(3).forEach { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.SM),
                    ) {
                        row.forEach { gb ->
                            androidx.compose.material3.FilterChip(
                                selected = sizeGb == gb,
                                onClick = { sizeGb = gb },
                                label = {
                                    Text(
                                        text = "$gb GB",
                                        maxLines = 1,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                },
                                shape = androidx.compose.foundation.shape.RoundedCornerShape(PodroidTokens.Radius.Chip),
                                colors = PodroidChipColors(),
                                modifier = Modifier.weight(1f),
                            )
                        }
                        repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }

                // Dynamic growth note: the guest sees the full disk but only
                // allocated clusters consume real space, so track the selected
                // size here rather than in the static hint above.
                Text(
                    text = stringResource(R.string.create_image_growth_hint, sizeGb),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Spacer(Modifier.height(PodroidTokens.Spacing.SM))
                Text(
                    text = stringResource(R.string.create_image_format_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                // Format picks the on-disk layout; both are written by the
                // hand-rolled creators (no qemu-img in the APK).
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.SM),
                ) {
                    HomeViewModel.ImageFormat.entries.forEach { f ->
                        androidx.compose.material3.FilterChip(
                            selected = format == f,
                            onClick = { format = f },
                            label = {
                                Text(
                                    text = formatLabel(f),
                                    maxLines = 1,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            },
                            shape = androidx.compose.foundation.shape.RoundedCornerShape(PodroidTokens.Radius.Chip),
                            colors = PodroidChipColors(),
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                Spacer(Modifier.height(PodroidTokens.Spacing.SM))
                Text(
                    text = stringResource(R.string.create_image_location_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.SM),
                ) {
                    CreateLocation.entries.forEach { loc ->
                        androidx.compose.material3.FilterChip(
                            selected = location == loc,
                            onClick = { location = loc },
                            label = {
                                Text(
                                    text = stringResource(
                                        when (loc) {
                                            CreateLocation.SHARED -> R.string.create_image_location_shared
                                            CreateLocation.INTERNAL -> R.string.create_image_location_internal
                                        }
                                    ),
                                    maxLines = 1,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            },
                            shape = androidx.compose.foundation.shape.RoundedCornerShape(PodroidTokens.Radius.Chip),
                            colors = PodroidChipColors(),
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                if (location == CreateLocation.INTERNAL) {
                    Text(
                        text = stringResource(R.string.create_image_internal_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Spacer(Modifier.height(PodroidTokens.Spacing.SM))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.MD),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PodroidGhostButton(
                        text = stringResource(R.string.create_image_cancel),
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f),
                    )
                    PodroidPrimaryButton(
                        text = stringResource(R.string.create_image_confirm),
                        onClick = {
                            onCreate(
                                defaultImagePath(context, sizeGb, format, location),
                                sizeGb,
                                format,
                            )
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

/**
 * `Downloads/qodroid-<N>g.raw` (raw) or `…-<N>g.qcow2`, picking the first name
 * not already taken so a second create never overwrites the image the VM
 * currently boots from.
 */
private fun defaultImagePath(
    context: android.content.Context,
    sizeGb: Int,
    format: HomeViewModel.ImageFormat,
    location: CreateLocation,
): String {
    val ext = when (format) {
        HomeViewModel.ImageFormat.RAW -> "raw"
        HomeViewModel.ImageFormat.QCOW2 -> "qcow2"
    }
    val dir = when (location) {
        CreateLocation.SHARED ->
            android.os.Environment.getExternalStoragePublicDirectory(
                android.os.Environment.DIRECTORY_DOWNLOADS
            ) ?: File("/sdcard/Download")
        CreateLocation.INTERNAL ->
            File(context.filesDir, "disks").apply { mkdirs() }
    }
    var candidate = File(dir, "qodroid-${sizeGb}g.$ext")
    var n = 2
    while (candidate.exists()) {
        candidate = File(dir, "qodroid-${sizeGb}g-$n.$ext")
        n++
    }
    return candidate.absolutePath
}

/** Chip label for an [ImageFormat]; keeps the two-button row balanced. */
private fun formatLabel(format: HomeViewModel.ImageFormat): String = when (format) {
    HomeViewModel.ImageFormat.RAW -> "raw"
    HomeViewModel.ImageFormat.QCOW2 -> "qcow2"
}
