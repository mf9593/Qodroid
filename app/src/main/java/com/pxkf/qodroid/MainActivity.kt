package com.pxkf.qodroid

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pxkf.qodroid.data.repository.LanguageManager
import com.pxkf.qodroid.data.repository.SettingsRepository
import com.pxkf.qodroid.service.PodroidService
import com.pxkf.qodroid.service.VmControlReceiver
import com.pxkf.qodroid.ui.navigation.NavGraphViewModel
import com.pxkf.qodroid.ui.navigation.PodroidNavGraph
import com.pxkf.qodroid.ui.theme.PodroidTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    lateinit var settingsRepository: SettingsRepository

    override fun attachBaseContext(newBase: Context?) {
        val base = newBase ?: return super.attachBaseContext(null)
        val savedLang = LanguageManager.getSavedLanguage(base)
        super.attachBaseContext(LanguageManager.wrapContextForLocale(base, savedLang))
    }

    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        // Pick the window theme before super.onCreate(): the window is built
        // there, and the recreate() that a light<->dark switch triggers builds a
        // NEW window. Patching the background afterwards (setBackgroundDrawable
        // below) leaves that fresh window showing the dark base theme for its
        // first frame — the "dark page flashes by" when switching to light.
        // Only the synchronous cache is readable this early (Hilt injection does
        // not exist yet), which is exactly what it is for.
        val cachedMode = SettingsRepository.readThemeCache(this)
        val cachedDark = when (cachedMode) {
            com.pxkf.qodroid.data.repository.ThemeMode.DARK -> true
            com.pxkf.qodroid.data.repository.ThemeMode.LIGHT -> false
            // SYSTEM (or no cache yet): the launch window is dark, and the real
            // value is resolved from configuration before the first frame below.
            else -> (resources.configuration.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
        }
        setTheme(
            if (cachedDark) R.style.Theme_Podroid else R.style.Theme_Podroid_Light,
        )

        // Manual edge-to-edge instead of enableEdgeToEdge(): the latter installs
        // a SystemBarStyle.auto() listener that re-applies the *system* dark
        // mode to the bar icons on first layout, overriding the app's own
        // darkTheme-based appearance set below.
        WindowCompat.setDecorFitsSystemWindows(window, false)
        super.onCreate(savedInstanceState)
        // Resolve the theme before the first Compose frame. Previously this was
        // collectAsStateWithLifecycle(initialValue = null), which made the first
        // frame fall through to isSystemInDarkTheme(): on a light-mode device
        // that painted a light frame until DataStore emitted the persisted dark
        // value — the visible black → white → black flash on cold start.
        // The cache file makes this read synchronous and free; only its first
        // miss (fresh install, or an upgrade from a build without the cache)
        // touches DataStore, and the timeout keeps the main thread bounded.
        val initialThemeMode = cachedMode ?: runBlocking {
            withTimeoutOrNull(500L) { settingsRepository.themeMode.first() }
                ?.also { SettingsRepository.writeThemeCache(this@MainActivity, it) }
        } ?: com.pxkf.qodroid.data.repository.ThemeMode.SYSTEM
        val initialDarkTheme: Boolean = when (initialThemeMode) {
            com.pxkf.qodroid.data.repository.ThemeMode.DARK -> true
            com.pxkf.qodroid.data.repository.ThemeMode.LIGHT -> false
            com.pxkf.qodroid.data.repository.ThemeMode.SYSTEM -> (resources.configuration.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
        }
        // The theme's windowBackground is the dark launch colour. Repaint the
        // window with whichever theme is about to be drawn, or a light-theme
        // user sees a dark window until the first Compose frame lands.
        window.setBackgroundDrawable(
            android.graphics.drawable.ColorDrawable(
                androidx.core.content.ContextCompat.getColor(
                    this,
                    if (initialDarkTheme) R.color.window_background
                    else R.color.window_background_light,
                ),
            ),
        )
        if (savedInstanceState == null) {
            handleStartVmIntent(intent)
        }
        setContent {
            val windowSizeClass = calculateWindowSizeClass(this)
            val navVm: NavGraphViewModel = hiltViewModel()
            val headlessVm: com.pxkf.qodroid.ui.HeadlessViewModel = hiltViewModel()
            val themeMode by navVm.themeMode.collectAsStateWithLifecycle(initialValue = initialThemeMode)
            val systemDark = androidx.compose.foundation.isSystemInDarkTheme()
            val darkTheme = when (themeMode) {
                com.pxkf.qodroid.data.repository.ThemeMode.DARK -> true
                com.pxkf.qodroid.data.repository.ThemeMode.LIGHT -> false
                com.pxkf.qodroid.data.repository.ThemeMode.SYSTEM -> systemDark
            }
            val dynamicColor by navVm.dynamicColorEnabled.collectAsStateWithLifecycle(initialValue = false)
            val accentId by navVm.colorScheme.collectAsStateWithLifecycle(initialValue = "green")
            val headlessActive by headlessVm.active.collectAsStateWithLifecycle()

            // Server mode: near-zero window brightness + keep the screen on so the
            // app stays foreground (the VM is never backgrounded -> never killed).
            androidx.compose.runtime.LaunchedEffect(headlessActive) {
                val lp = window.attributes
                val bars = androidx.core.view.WindowInsetsControllerCompat(window, window.decorView)
                val systemBars = androidx.core.view.WindowInsetsCompat.Type.systemBars()
                if (headlessActive) {
                    lp.screenBrightness = 0.004f
                    window.attributes = lp
                    window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    // The soft keyboard is a separate window above the overlay, so
                    // it stays visible (and interactive) over a black server-mode
                    // screen when entered from the terminal. Clear the focused
                    // editor and dismiss the IME so the screen is truly black.
                    window.currentFocus?.clearFocus()
                    (getSystemService(android.content.Context.INPUT_METHOD_SERVICE)
                        as? android.view.inputmethod.InputMethodManager)
                        ?.hideSoftInputFromWindow(window.decorView.windowToken, 0)
                    // Go fully immersive: hide the status + navigation bars so no
                    // pixels stay lit (OLED burn-in risk on an always-on server
                    // screen). A swipe reveals them transiently. Matches X11.
                    bars.hide(systemBars)
                    bars.systemBarsBehavior =
                        androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                } else {
                    lp.screenBrightness = android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                    window.attributes = lp
                    window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    bars.show(systemBars)
                }
            }

            // Match status/navigation bar icon appearance to the app's own
            // dark-mode toggle, not the system setting. enableEdgeToEdge()
            // follows the system dark mode by default, so when the system is
            // in light mode but the app's darkTheme is on, the status bar
            // icons stay dark (black) and vanish against the dark background.
            // isAppearanceLightStatusBars=true means white icons (for dark
            // backgrounds), so it must equal darkTheme, not its negation.
            //
            // On some ROMs (MIUI etc.) the platform WindowInsetsController
            // doesn't reliably switch to dark icons when isAppearanceLightStatusBars
            // is false, so the legacy SYSTEM_UI_FLAG_LIGHT_STATUS_BAR is also set
            // explicitly. SYSTEM_UI_FLAG_LIGHT_STATUS_BAR SET = white icons (dark
            // background), CLEARED = black icons (light background) — same
            // semantics as isAppearanceLightStatusBars.
            androidx.compose.runtime.LaunchedEffect(darkTheme) {
                // No recreate() on a light<->dark switch. Rebuilding the activity
                // makes the system draw a starting window built from the
                // MANIFEST theme — setTheme() cannot reach it — and that theme's
                // windowBackground is the dark base. That was the one dark frame
                // a light-theme user still saw before the home screen.
                // applyStatusBarAppearance() already does what the rebuild was
                // there for: window background, the legacy LIGHT_* flags MIUI
                // needs, the modern appearance API, and a post-layout re-assert.
                applyStatusBarAppearance(darkTheme)
            }

            PodroidTheme(darkTheme = darkTheme, dynamicColor = dynamicColor, accentId = accentId) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
                        PodroidNavGraph(windowSizeClass = windowSizeClass)
                        if (headlessActive) {
                            com.pxkf.qodroid.ui.components.HeadlessOverlay(onExit = { headlessVm.disable() })
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleStartVmIntent(intent)
    }

    /**
     * MIUI (and some other ROMs) reset the window's SYSTEM_UI_FLAG bits when
     * the window regains focus — e.g. after the notification shade is dismissed
     * or the app returns from recents. The LaunchedEffect above only runs when
     * darkTheme flips, so the light-mode (black icon) flags can be silently
     * cleared and the bar reverts to white-on-light. Re-apply on every focus
     * gain using the last-known dark value.
     */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            // Only re-assert a state we actually applied; before the persisted
            // theme arrives the dark base theme is already correct.
            lastDarkTheme?.let { applyStatusBarAppearance(it) }
        }
    }

    /** Last darkTheme value seen by the Compose layer, for focus re-apply. */
    private var lastDarkTheme: Boolean? = null

    /**
     * Single source of truth for bar-icon appearance, matched to the app's own
     * dark-mode toggle (not the system setting).
     *
     * Semantics (both mechanisms agree, and both were inverted in an earlier
     * attempt — see below):
     *   LIGHT mode (dark=false) → BLACK icons → LIGHT_STATUS_BAR flag SET,
     *                                isAppearanceLightStatusBars = true.
     *   DARK  mode (dark=true)  → WHITE icons → flag CLEARED,
     *                                isAppearanceLightStatusBars = false.
     *
     * MIUI note: clearing the flag (mAppearance=0) renders WHITE icons, same as
     * never setting it — MIUI only honours the *positive* LIGHT flag to draw
     * black icons. So light mode must explicitly SET the flag; clearing it (the
     * old behaviour) left white-on-light, which is the bug users saw.
     */
    private fun applyStatusBarAppearance(dark: Boolean) {
        lastDarkTheme = dark

        // Window background must follow the APP's dark mode, not the system's.
        // When the system is in light mode but the app is in dark mode, a light
        // window background causes the system to auto-set LIGHT_STATUS_BARS
        // (black icons), overriding our programmatic appearance on MIUI.
        val bg = if (dark) 0xFF0A0A0A.toInt() else 0xFFFAFAFA.toInt()
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(bg))

        // Legacy flags FIRST, modern appearance LAST. On MIUI the deprecated
        // setSystemUiVisibility still drives the icon colour and also mirrors
        // onto the WindowInsetsController state, so writing it after the modern
        // call silently undid the dark path (icons stayed black in dark mode).
        val lightFlags = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or
            View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        val flags = window.decorView.systemUiVisibility
        window.decorView.systemUiVisibility = if (dark) {
            flags and lightFlags.inv()
        } else {
            flags or lightFlags
        }
        val ctrl = WindowInsetsControllerCompat(window, window.decorView)
        ctrl.isAppearanceLightStatusBars = !dark
        ctrl.isAppearanceLightNavigationBars = !dark
        // Re-assert once after the next layout pass: MIUI resets the appearance
        // on focus/layout transitions, which is when the bar visibly failed to
        // invert after a theme switch.
        window.decorView.post {
            val c = WindowInsetsControllerCompat(window, window.decorView)
            c.isAppearanceLightStatusBars = !dark
            c.isAppearanceLightNavigationBars = !dark
        }
    }

    /**
     * Foreground-launch path for automation: a cold background receiver may
     * be denied a foreground-service start, but an Activity launch is always
     * foreground, so this route is reliable on both cold start (onCreate,
     * only when there is no saved state to restore) and warm delivery
     * (onNewIntent).
     */
    private fun handleStartVmIntent(intent: Intent?) {
        if (intent?.action == VmControlReceiver.ACTION_START_VM) {
            PodroidService.start(this)
        }
    }
}
