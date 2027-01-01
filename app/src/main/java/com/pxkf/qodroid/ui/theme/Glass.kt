package com.pxkf.qodroid.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color

/** Translucent fill for frosted panels and capsule chrome. */
@Composable
@ReadOnlyComposable
fun podroidGlassFill(alpha: Float = 0.62f): Color =
    if (LocalPodroidDarkTheme.current) {
        MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = alpha)
    } else {
        // Light mode reads best as white frosted glass over the pastel ambient
        // canvas rather than a grey-green tinted pane.
        Color.White.copy(alpha = (alpha * 0.30f + 0.12f).coerceIn(0.20f, 0.44f))
    }

/** Hairline rim that separates glass from the ambient canvas. */
@Composable
@ReadOnlyComposable
fun podroidGlassBorder(alpha: Float = if (LocalPodroidDarkTheme.current) 0.14f else 0.10f): Color =
    if (LocalPodroidDarkTheme.current) {
        MaterialTheme.colorScheme.onSurface.copy(alpha = alpha)
    } else {
        // Pure-white canvas needs a quiet hairline rather than a white-on-white rim.
        MaterialTheme.colorScheme.outline.copy(alpha = (alpha + 0.28f).coerceAtMost(0.72f))
    }

/** Soft top-edge highlight, only used where a glass surface needs a lip. */
@Composable
@ReadOnlyComposable
fun podroidGlassHighlight(): Color =
    if (LocalPodroidDarkTheme.current) Color.White.copy(alpha = 0.07f)
    else Color.White.copy(alpha = 0.55f)
