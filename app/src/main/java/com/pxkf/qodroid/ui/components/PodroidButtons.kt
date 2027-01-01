package com.pxkf.qodroid.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pxkf.qodroid.ui.theme.podroidGlassBorder
import com.pxkf.qodroid.ui.theme.podroidGlassFill

@Composable
fun PodroidPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val interaction = remember { MutableInteractionSource() }
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .fillMaxWidth()
            .height(42.dp)
            .podroidPressScale(interaction, 0.96f),
        shape = CircleShape,
        interactionSource = interaction,
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 0.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.12f)),
        colors = ButtonDefaults.buttonColors(
            // colorScheme.primary/onPrimary, not the fixed Accent literal, so the
            // primary button re-tints when the user enables dynamic color (the
            // fixed theme maps primary = Accent, so the default look is identical).
            containerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.92f),
            contentColor   = MaterialTheme.colorScheme.onPrimary,
        ),
        elevation = ButtonDefaults.buttonElevation(
            defaultElevation = 0.dp,
            pressedElevation = 0.dp,
            disabledElevation = 0.dp,
        ),
    ) {
        Text(
            text,
            style = MaterialTheme.typography.titleMedium,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            // Buttons must never wrap their label (narrow split buttons would
            // otherwise fold "QEMU 参数" onto two lines).
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun PodroidGhostButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val interaction = remember { MutableInteractionSource() }
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .fillMaxWidth()
            .height(42.dp)
            .podroidPressScale(interaction, 0.96f),
        shape = CircleShape,
        interactionSource = interaction,
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 0.dp),
        border = BorderStroke(1.dp, podroidGlassBorder()),
        colors = ButtonDefaults.buttonColors(
            containerColor = podroidGlassFill(0.55f),
            contentColor = MaterialTheme.colorScheme.onSurface,
            disabledContainerColor = podroidGlassFill(0.28f),
            disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        ),
        elevation = ButtonDefaults.buttonElevation(
            defaultElevation = 0.dp,
            pressedElevation = 0.dp,
            disabledElevation = 0.dp,
        ),
    ) {
        Text(
            text,
            style = MaterialTheme.typography.titleMedium,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            // Buttons must never wrap their label (narrow split buttons would
            // otherwise fold "QEMU 参数" onto two lines).
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun PodroidDestructiveButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val interaction = remember { MutableInteractionSource() }
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .fillMaxWidth()
            .height(42.dp)
            .podroidPressScale(interaction, 0.96f),
        shape = CircleShape,
        interactionSource = interaction,
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 0.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.42f)),
        colors = ButtonDefaults.buttonColors(
            // Destructive styling is carried by the tinted glass fill + border;
            // keep the label neutral so it is not read as an error message.
            containerColor = MaterialTheme.colorScheme.error.copy(alpha = 0.12f),
            contentColor = MaterialTheme.colorScheme.onSurface,
            disabledContainerColor = podroidGlassFill(0.28f),
            disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        ),
        elevation = ButtonDefaults.buttonElevation(
            defaultElevation = 0.dp,
            pressedElevation = 0.dp,
            disabledElevation = 0.dp,
        ),
    ) {
        Text(
            text,
            style = MaterialTheme.typography.titleMedium,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            // Buttons must never wrap their label (narrow split buttons would
            // otherwise fold "QEMU 参数" onto two lines).
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
