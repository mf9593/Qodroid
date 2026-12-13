package com.pxkf.qodroid.data.repository

/**
 * How the app picks its light/dark scheme.
 *
 * Persisted verbatim in DataStore under `theme_mode` — never rename an entry,
 * an unknown value falls back to [SYSTEM]. Older installs only have the boolean
 * `dark_theme` key; [SettingsRepository.themeMode] maps it on read.
 */
enum class ThemeMode { LIGHT, DARK, SYSTEM }
