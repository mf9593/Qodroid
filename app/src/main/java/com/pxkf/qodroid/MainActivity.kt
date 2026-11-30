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
import com.pxkf.qodroid.service.PodroidService
import com.pxkf.qodroid.service.VmControlReceiver
import com.pxkf.qodroid.ui.navigation.NavGraphViewModel
import com.pxkf.qodroid.ui.navigation.PodroidNavGraph
import com.pxkf.qodroid.ui.theme.PodroidTheme
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: Context?) {
        val base = newBase ?: return super.attachBaseContext(null)
        val savedLang = LanguageManager.getSavedLanguage(base)
        super.attachBaseContext(LanguageManager.wrapContextForLocale(base, savedLang))
    }

    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        // Manual edge-to-edge instead of enableEdgeToEdge(): the latter installs
        // a SystemBarStyle.auto() listener that re-applies the *system* dark
        // mode to the bar icons on first layout, overriding the app's own
        // darkTheme-based appearance set below.
        WindowCompat.setDecorFitsSystemWindows(window, false)
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            handleStartVmIntent(intent)
        }
        setContent {
            val windowSizeClass = calculateWindowSizeClass(this)
            val navVm: NavGraphViewModel = hiltViewModel()
            val headlessVm: com.pxkf.qodroid.ui.HeadlessViewModel = hiltViewModel()
            val darkTheme by navVm.darkTheme.collectAsStateWithLifecycle(initialValue = null)
            val dynamicColor by navVm.dynamicColorEnabled.collectAsStateWithLifecycle(initialValue = false)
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
                // Wait for the persisted value instead of guessing from the
                // system mode: a wrong guess SETS the light-bar flag, and MIUI
                // does not reliably clear it again, which is exactly how dark
                // mode ended up with black icons. The dark base theme already
                // gives the correct baseline while the value is loading.
                val dark = darkTheme ?: return@LaunchedEffect
                val previous = lastDarkTheme
                applyStatusBarAppearance(dark)
                if (previous != null && previous != dark) {
                    // Rebuild the window on a real light<->dark switch: the
                    // fresh window starts from the (dark) base theme, so the
                    // dark path never depends on clearing a stale light flag.
                    // The VM lives in the foreground service, nothing is lost.
                    recreate()
                }
            }

            PodroidTheme(darkTheme = darkTheme, dynamicColor = dynamicColor) {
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
