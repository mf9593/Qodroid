/*
 * Podroid Compose theme.
 *
 * Default identity: fixed dark/light palette derived from PodroidTokens. The
 * accent hue is selectable via [PodroidAccentPalettes] (green is the original
 * default) and flows in through the accentId parameter. Material You
 * wallpaper-derived dynamic color is OFF by default — users opt in via
 * Settings → Appearance → Dynamic color, which flows in via the dynamicColor
 * parameter and overrides the chosen palette when enabled.
 */
package com.pxkf.qodroid.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext

/** Effective app dark theme, exposed so full-screen dialogs/screens can match
 * the system bar icon appearance without re-reading the Settings flow. */
val LocalPodroidDarkTheme = staticCompositionLocalOf { false }

/**
 * Builds the dark scheme for an accent palette. Only the accent roles change
 * between palettes — surfaces, text, borders and error stay the fixed identity
 * so every palette reads as the same app in a different accent.
 */
private fun podroidDark(p: PodroidAccentPalette) = darkColorScheme(
    primary             = p.accent,
    onPrimary           = p.accentInk,
    primaryContainer    = PodroidDarkSurface2,
    onPrimaryContainer  = PodroidDarkText,

    secondary           = p.accent,
    onSecondary         = p.accentInk,
    secondaryContainer  = PodroidDarkSurface2,
    onSecondaryContainer= PodroidDarkText,

    tertiary            = p.tertiary,
    onTertiary          = p.accentInk,

    background          = PodroidDarkBg,
    onBackground        = PodroidDarkText,
    surface             = PodroidDarkSurface,
    onSurface           = PodroidDarkText,
    surfaceVariant      = PodroidDarkSurface2,
    onSurfaceVariant    = PodroidDarkTextMute,
    surfaceContainerLowest  = PodroidDarkBg,
    surfaceContainerLow     = PodroidDarkSurface,
    surfaceContainer        = PodroidDarkSurface2,
    surfaceContainerHigh    = PodroidDarkSurface3,
    surfaceContainerHighest = PodroidDarkSurface3,
    surfaceTint         = p.accent,

    outline             = PodroidDarkBorder,
    outlineVariant      = PodroidDarkBorder.copy(alpha = 0.72f),

    error               = PodroidRed,
    onError             = PodroidDarkText,
    errorContainer      = PodroidDarkSurface2,
    onErrorContainer    = PodroidRed,
)

/** Light counterpart of [podroidDark] — same accent roles, light surfaces. */
private fun podroidLight(p: PodroidAccentPalette) = lightColorScheme(
    primary             = p.accent,
    onPrimary           = p.accentInk,
    primaryContainer    = PodroidLightSurface2,
    onPrimaryContainer  = PodroidLightText,

    secondary           = p.accent,
    onSecondary         = p.accentInk,
    secondaryContainer  = PodroidLightSurface2,
    onSecondaryContainer= PodroidLightText,

    tertiary            = p.tertiary,
    onTertiary          = PodroidLightText,

    background          = PodroidLightBg,
    onBackground        = PodroidLightText,
    surface             = PodroidLightSurface,
    onSurface           = PodroidLightText,
    surfaceVariant      = PodroidLightSurface2,
    onSurfaceVariant    = PodroidLightTextMute,
    surfaceContainerLowest  = PodroidLightSurface,
    surfaceContainerLow     = PodroidLightSurface,
    surfaceContainer        = PodroidLightSurface2,
    surfaceContainerHigh    = PodroidLightSurface3,
    surfaceContainerHighest = PodroidLightSurface3,
    surfaceTint         = p.accent,

    outline             = PodroidLightBorder,
    outlineVariant      = PodroidLightBorder.copy(alpha = 0.72f),

    error               = PodroidRed,
    onError             = PodroidLightText,
    errorContainer      = PodroidLightSurface2,
    onErrorContainer    = PodroidRed,
)

@Composable
fun PodroidTheme(
    darkTheme: Boolean? = null,
    dynamicColor: Boolean = false,
    accentId: String = DEFAULT_ACCENT_PALETTE_ID,
    content: @Composable () -> Unit,
) {
    val effectiveDark = darkTheme ?: isSystemInDarkTheme()
    val palette = accentPaletteFor(accentId)
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val ctx = LocalContext.current
            if (effectiveDark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        }
        effectiveDark -> podroidDark(palette)
        else          -> podroidLight(palette)
    }

    CompositionLocalProvider(LocalPodroidDarkTheme provides effectiveDark) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography  = buildPodroidTypography(),
            content     = content,
        )
    }
}
