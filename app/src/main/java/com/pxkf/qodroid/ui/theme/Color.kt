package com.pxkf.qodroid.ui.theme

import androidx.compose.ui.graphics.Color

// ── Podroid "soft console" palette ────────────────────────────────────────────
// Neutral surfaces carry a faint green-ink temperature so the fixed accent
// feels native to the canvas instead of pasted on top of pure grey.
// Dark
val PodroidDarkBg        = Color(0xFF080B0A)
val PodroidDarkSurface   = Color(0xFF101614)
val PodroidDarkSurface2  = Color(0xFF18211E)
val PodroidDarkSurface3  = Color(0xFF202C27)
val PodroidDarkBorder    = Color(0xFF2A3833)
val PodroidDarkText      = Color(0xFFF2F7F4)
val PodroidDarkTextMute  = Color(0xFF9FB2AA)
val PodroidDarkTextFaint = Color(0xFF6E8179)

// Light
val PodroidLightBg        = Color(0xFFFFFFFF)
val PodroidLightSurface   = Color(0xFFFFFFFF)
val PodroidLightSurface2  = Color(0xFFF3F8F5)
val PodroidLightSurface3  = Color(0xFFEAF3EF)
val PodroidLightBorder    = Color(0xFFDDE8E3)
val PodroidLightText      = Color(0xFF0A1410)
val PodroidLightTextMute  = Color(0xFF4E645C)

// Accent (mode-invariant)
val PodroidAccent     = Color(0xFF4ADE80)
val PodroidAccentInk  = Color(0xFF052E16)
val PodroidAmber      = Color(0xFFF59E0B)
val PodroidRed        = Color(0xFFEF4444)

/**
 * One selectable accent palette. Swapping palettes recolors ONLY the accent
 * roles (primary / secondary / tertiary); the surfaces, text, borders and
 * backgrounds stay the fixed "server console" identity, so every palette reads
 * as the same app in a different accent rather than a different app.
 *
 * @param accent   the primary/secondary hue — buttons, switches, selection.
 * @param accentInk the readable ink drawn ON [accent] (a dark tone of the same
 *                 family, so text on a filled button keeps contrast).
 * @param tertiary a complementary hue the theme dabs on for variety (it is the
 *                 scheme's `tertiary`, used for secondary highlights).
 */
data class PodroidAccentPalette(
    val id: String,
    val accent: Color,
    val accentInk: Color,
    val tertiary: Color,
)

/**
 * The selectable palettes. [GREEN] MUST stay first — it is the app's original
 * identity and the default for anyone who never touches the setting. `id`
 * values are persisted in DataStore, so they are part of the settings contract:
 * never rename one (a rename silently reverts the user to green).
 */
val PodroidAccentPalettes: List<PodroidAccentPalette> = listOf(
    PodroidAccentPalette("green",  PodroidAccent,     PodroidAccentInk,      PodroidAmber),
    PodroidAccentPalette("blue",   Color(0xFF60A5FA), Color(0xFF0A1E3C),     Color(0xFF38BDF8)),
    PodroidAccentPalette("purple", Color(0xFFA78BFA), Color(0xFF1E1040),     Color(0xFF38BDF8)),
    PodroidAccentPalette("amber",  Color(0xFFFBBF24), Color(0xFF3A2606),     Color(0xFFFB923C)),
    PodroidAccentPalette("rose",   Color(0xFFFB7185), Color(0xFF3F0A16),     Color(0xFFC084FC)),
    PodroidAccentPalette("cyan",   Color(0xFF22D3EE), Color(0xFF042E36),     Color(0xFFA78BFA)),
)

/** The default palette id — the original green. */
const val DEFAULT_ACCENT_PALETTE_ID = "green"

/** Resolves a persisted id to its palette, falling back to green for unknown ids. */
fun accentPaletteFor(id: String): PodroidAccentPalette =
    PodroidAccentPalettes.firstOrNull { it.id == id } ?: PodroidAccentPalettes.first()
