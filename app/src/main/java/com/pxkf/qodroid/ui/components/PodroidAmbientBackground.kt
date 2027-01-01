package com.pxkf.qodroid.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import com.pxkf.qodroid.ui.theme.LocalPodroidDarkTheme

/**
 * Ambient canvas behind the app chrome: three very soft radial washes in the
 * current accent + complementary hue. Frosted surfaces sample this colour while
 * translucent, so glass cards pick up the theme without any per-card gradients.
 */
@Composable
fun PodroidAmbientBackground(modifier: Modifier = Modifier) {
    val background = MaterialTheme.colorScheme.background
    val primary = MaterialTheme.colorScheme.primary
    val tertiary = MaterialTheme.colorScheme.tertiary
    val dark = LocalPodroidDarkTheme.current
    Canvas(modifier = modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        drawRect(background)
        if (dark) {
            // Upper-right accent bloom — sits behind the hero card / top bar.
            val r1 = w * 1.05f
            val c1 = Offset(w * 0.92f, h * 0.06f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(primary.copy(alpha = 0.15f), Color.Transparent),
                    center = c1,
                    radius = r1,
                ),
                radius = r1,
                center = c1,
            )
            // Mid-left complementary wash.
            val r2 = w * 0.95f
            val c2 = Offset(-w * 0.10f, h * 0.48f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(tertiary.copy(alpha = 0.09f), Color.Transparent),
                    center = c2,
                    radius = r2,
                ),
                radius = r2,
                center = c2,
            )
            // Lower-right quiet accent so the floating dock has something to sit on.
            val r3 = w * 1.0f
            val c3 = Offset(w * 0.85f, h * 0.94f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(primary.copy(alpha = 0.08f), Color.Transparent),
                    center = c3,
                    radius = r3,
                ),
                radius = r3,
                center = c3,
            )
        } else {
            // Pure white canvas with just a touch of the theme colour glowing
            // from the corners. The white glass panels stay readable via their
            // quiet hairline rim instead of a coloured page wash.
            drawRect(Color.White)
            val r1 = w * 0.95f
            val c1 = Offset(w * 0.94f, h * 0.06f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(primary.copy(alpha = 0.10f), Color.Transparent),
                    center = c1,
                    radius = r1,
                ),
                radius = r1,
                center = c1,
            )
            val r2 = w * 0.80f
            val c2 = Offset(-w * 0.05f, h * 0.30f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(tertiary.copy(alpha = 0.035f), Color.Transparent),
                    center = c2,
                    radius = r2,
                ),
                radius = r2,
                center = c2,
            )
            val r3 = w * 0.85f
            val c3 = Offset(w * 0.88f, h * 0.95f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(primary.copy(alpha = 0.055f), Color.Transparent),
                    center = c3,
                    radius = r3,
                ),
                radius = r3,
                center = c3,
            )
        }
    }
}
