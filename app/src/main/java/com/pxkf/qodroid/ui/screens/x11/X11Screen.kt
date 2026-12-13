/*
 * Qodroid - Rootless Podman for Android
 * Copyright (C) 2024-2026 Podroid contributors
 */
package com.pxkf.qodroid.ui.screens.x11

import android.content.pm.ActivityInfo
import android.view.HapticFeedbackConstants
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.focusable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.automirrored.filled.KeyboardReturn
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Mouse
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pxkf.qodroid.R
import com.pxkf.qodroid.ui.components.PodroidTopBar
import com.pxkf.qodroid.ui.components.rememberExtraKeyTapModifier
import com.pxkf.qodroid.ui.theme.PodroidTokens
import com.pxkf.qodroid.x11.DisplayAspect
import com.pxkf.qodroid.x11.DisplayBackend
import com.pxkf.qodroid.x11.RenderGeometry
import com.pxkf.qodroid.x11.TouchMode
import com.pxkf.qodroid.x11.VncClient
import com.pxkf.qodroid.x11.X11Keysym
import com.pxkf.qodroid.x11.X11SurfaceRenderer
import com.pxkf.qodroid.x11.imeDiffStrokes
import com.pxkf.qodroid.x11.keysymForCodePoint
import com.pxkf.qodroid.x11.keysymForHardwareChar
import com.pxkf.qodroid.x11.labelToKeysym
import com.pxkf.qodroid.x11.shiftBaseFor
import com.pxkf.qodroid.x11.specialKeysymForKeyCode
import com.pxkf.qodroid.x11.wrapWithModifiers

@OptIn(
    ExperimentalMaterial3Api::class,
    ExperimentalComposeUiApi::class,
)
@Composable
fun X11Screen(
    onNavigateBack: () -> Unit,
    onNavigateToTerminal: () -> Unit,
    viewModel: X11ViewModel = hiltViewModel(),
) {
    val connection by viewModel.connection.collectAsStateWithLifecycle()
    val lowPowerMode by viewModel.lowPowerMode.collectAsStateWithLifecycle()
    val memfdBootHint by viewModel.memfdBootHint.collectAsStateWithLifecycle()
    val fps by viewModel.fps.collectAsStateWithLifecycle()
    val fb by viewModel.fbSize.collectAsStateWithLifecycle()
    val s by viewModel.x11Settings.collectAsStateWithLifecycle()
    // NOTE: kept as a State object (not `by`) on purpose. It is read ONLY inside
    // the deferred `Modifier.offset { }` lambda below, where a snapshot read of a
    // Compose State re-runs just that lambda. Reading viewModel.cursor (a
    // StateFlow) directly there does NOT register a snapshot read, so the overlay
    // froze when the pointer moved — the bug fixed here. Reading `cursorState.value`
    // in composition instead would recompose the whole Connected branch on every
    // move (the original perf problem). A State object read in the lambda is the
    // correct middle ground, exactly like TerminalSurface's zoomState.value.
    val cursorState = viewModel.cursor.collectAsStateWithLifecycle()
    val vmSnapshots by viewModel.vmSnapshots.collectAsStateWithLifecycle()
    val snapshotBusy by viewModel.snapshotBusy.collectAsStateWithLifecycle()
    // Captured in Composable context (reading .current there is the composable
    // call); pasteFromClipboard below is a plain function and uses this instance.
    val clipboardManager = LocalClipboardManager.current
    LaunchedEffect(Unit) { viewModel.connect() }

    // Owned by the AndroidView factory below; the ViewModel's onFrame hook
    // (fired from the RFB read thread) just wakes it up to present on the
    // next vsync instead of driving Compose recomposition per frame.
    var renderer by remember { mutableStateOf<X11SurfaceRenderer?>(null) }
    DisposableEffect(Unit) {
        viewModel.onFrame = { renderer?.requestFrame() }
        onDispose { viewModel.onFrame = null }
    }

    val activity = LocalActivity.current
    val context = LocalContext.current
    // Restore orientation when leaving; without this the lock persists onto
    // terminal/home until process restart.
    DisposableEffect(Unit) {
        onDispose { activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
    }
    val view = LocalView.current
    // The soft keyboard must NOT resize the window here: adjustResize squeezes
    // the VNC canvas AND re-triggers requestResolution to a smaller guest
    // resolution the moment the IME opens. Overlay the keyboard instead
    // (ADJUST_NOTHING) so the canvas keeps its size; restore adjustResize for
    // other screens (terminal wants it) when this screen goes away.
    DisposableEffect(Unit) {
        val window = activity?.window
        val original = window?.attributes?.softInputMode
            ?: WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
        onDispose { window?.setSoftInputMode(original) }
    }
    // Key on s.fullscreenDefault so the setting is picked up once DataStore
    // delivers its first non-default emission; manual toggles still work because
    // a toggle changes `fullscreen` without changing the key.
    var fullscreen by remember(s.fullscreenDefault) { mutableStateOf(s.fullscreenDefault) }
    // Extra-keys row pinned visible inside fullscreen from the edge quick
    // menu; remember(fullscreen) resets the pin on every fullscreen toggle.
    // Fullscreen extra-keys mode: null = hidden, SINGLE = one row, MULTI = multi
    // row. (The non-fullscreen key row still follows the Settings toggle.)
    var fsExtraKeysMode by remember(fullscreen) {
        mutableStateOf<com.pxkf.qodroid.x11.ExtraKeyRows?>(null)
    }
    // Fullscreen mouse-button pin: independent of the extra-keys mode so the
    // floating overlay can show ONLY the Left/Middle/Right buttons. Seeded from
    // the windowed setting so entering fullscreen matches what the user had.
    // Fullscreen mouse-button bar: independent of the extra-keys mode so the
    // floating overlay can show only mouse clicks. remember(fullscreen) resets
    // it to the saved setting on every fullscreen toggle.
    var fsShowMouseButtons by remember(fullscreen) {
        mutableStateOf(s.showMouseButtons)
    }
    LaunchedEffect(fullscreen) {
        val window = activity?.window ?: return@LaunchedEffect
        val ctrl = WindowInsetsControllerCompat(window, view)
        if (fullscreen) {
            ctrl.hide(WindowInsetsCompat.Type.systemBars())
            ctrl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else {
            ctrl.show(WindowInsetsCompat.Type.systemBars())
        }
    }
    // Orientation follows the rotation lock, except that fullscreen +
    // fullscreenAutoRotate forces landscape (and leaving fullscreen hands the
    // decision back to the lock). The user explicitly asked for "landscape
    // while fullscreen", so that toggle wins even when the rotation lock is
    // PORTRAIT — otherwise the switch silently does nothing for anyone who
    // ever pinned portrait, which is exactly what made it look broken.
    LaunchedEffect(s.rotationLock, fullscreen, s.fullscreenAutoRotate) {
        activity?.requestedOrientation = when {
            fullscreen && s.fullscreenAutoRotate ->
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else -> when (s.rotationLock) {
                com.pxkf.qodroid.x11.RotationLock.LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                com.pxkf.qodroid.x11.RotationLock.PORTRAIT  -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                com.pxkf.qodroid.x11.RotationLock.AUTO      -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
    }
    // Belt-and-braces: force the system bars back on when this screen goes
    // away, so a future navigation path that bypasses Back (and therefore the
    // fullscreen-exit LaunchedEffect above) can't strand the next screen with
    // hidden bars.
    DisposableEffect(Unit) {
        onDispose {
            val window = activity?.window ?: return@onDispose
            WindowInsetsControllerCompat(window, view).show(WindowInsetsCompat.Type.systemBars())
        }
    }

    // Keep the display awake while the X11 viewer is open, matching the
    // terminal (TerminalScreen adds the same flag). The VM-lifetime WakeLock in
    // PodroidService is partial/CPU-only; this is the screen-on counterpart.
    DisposableEffect(Unit) {
        activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    // Ensure disconnect + heldButtons reset on screen exit even if the ViewModel
    // lives longer than this nav entry (onCleared would also call it, but that
    // fires later; the immediate dispose prevents stuck buttons across navigation).
    DisposableEffect(Unit) {
        onDispose { viewModel.disconnect() }
    }

    // Back exits fullscreen first (no on-screen exit button); a second Back
    // leaves the viewer through normal navigation.
    BackHandler(enabled = fullscreen) { fullscreen = false }

    // Non-fullscreen Back has to route through onNavigateBack rather than the
    // system default: the system would pop the nav stack on its own, which lands
    // wherever the previous entry happened to be instead of the terminal page.
    BackHandler(enabled = !fullscreen) { onNavigateBack() }

    var showSettings by remember { mutableStateOf(false) }
    var showSaveSnapshot by remember { mutableStateOf(false) }
    // One snapshot entry in the title bar opens a menu; the manager dialog is
    // then specialised for the picked action instead of dumping every button
    // into one list.
    var showSnapshotMenu by remember { mutableStateOf(false) }
    var snapshotMode by remember { mutableStateOf<SnapshotMode?>(null) }
    var pendingSnapshotDelete by remember { mutableStateOf<String?>(null) }
    var snapshotMessage by remember { mutableStateOf<String?>(null) }

    var svWidth  by remember { mutableIntStateOf(1) }
    var svHeight by remember { mutableIntStateOf(1) }
    // Largest surface height seen for the current width: the "genuine" surface
    // size with no IME inset. An IME dismiss grows the surface back UP TO this
    // value, which must NOT trigger a desktop-size renegotiation; only a height
    // beyond this baseline (or a width change) is a real surface resize.
    var svGenuineHeight by remember { mutableIntStateOf(0) }

    // Letterbox / pillarbox geometry, pinned to top so the soft keyboard (and
    // the extra-keys row) live in the empty bottom strip. dstX/dstY/dstW/dstH
    // (view px) drive input mapping below; the buffer-px fields drive
    // X11SurfaceRenderer's setFixedSize + drawBitmap.
    // Pinch-zoom removed: it routed every zoom step through RenderGeometry +
    // updateGeometry + a full present, which stuttered. A graphicsLayer-based
    // visual zoom is planned (see codetool docs devlog) but not implemented yet.
    val geometry = remember(svWidth, svHeight, fb, s.displayAspect) {
        RenderGeometry.compute(svWidth, svHeight, fb.w, fb.h, aspect = s.displayAspect)
    }
    val dstX = geometry.dstX
    val dstY = geometry.dstY
    val dstW = geometry.dstW
    val dstH = geometry.dstH

    val focusRequester = remember { FocusRequester() }
    val viewerFocus = remember { FocusRequester() }
    // Hold focus on the (non-editable) viewer while connected so a hardware
    // keyboard's keys reach onPreviewKeyEvent WITHOUT popping the soft keyboard
    // (a focused editable field would). The on-screen keyboard is summoned
    // explicitly via the keyboard button.
    LaunchedEffect(connection) {
        if (connection == X11ConnectionState.Connected) runCatching { viewerFocus.requestFocus() }
    }
    val keyboardController = LocalSoftwareKeyboardController.current
    var imeBuf by remember { mutableStateOf(TextFieldValue("")) }

    // Sticky modifier state — tap CTRL once, the next key is sent with
    // Control_L held; the modifier auto-clears after that one keypress
    // (one-shot semantics, matches Termux convention).
    // Drag-lock: a long-press engages a held left button that persists across
    // gestures until the next tap drops it (move heavy GUI windows one-handed).
    // Held in a small state holder (not a Compose mutableStateOf) because it
    // must survive x11PointerLoop's pointerInput coroutine restarts, same as
    // the remembered state it replaces.
    val pointerLockState = remember { X11PointerLockState() }
    var ctrlActive by remember { mutableStateOf(false) }
    var altActive  by remember { mutableStateOf(false) }
    var shiftActive by remember { mutableStateOf(false) }
    var capsActive by remember { mutableStateOf(false) }
    var winActive by remember { mutableStateOf(false) }

    fun sendWithModifiers(keysym: Int) {
        // Snapshot then clear the one-shot modifiers BEFORE emitting, so the
        // wrap decision and the flag reset are atomic from the caller's view: a
        // re-entrant call (e.g. an IME diff arriving while a hardware key is mid-
        // emit) can't observe the flag still set and double-wrap, and the up
        // events are computed from the same snapshot that produced the downs.
        val ctrl = ctrlActive
        val alt  = altActive
        val shift = shiftActive
        val win = winActive
        ctrlActive = false
        altActive  = false
        shiftActive = false
        winActive = false
        wrapWithModifiers(keysym, shift = shift, ctrl = ctrl, alt = alt, win = win).forEach {
            viewModel.sendKey(it.keysym, it.down)
        }
    }

    // Reads the clipboard on this screen (not in the ViewModel, which has no
    // Composable context) and sends the text through imeDiffStrokes, exactly
    // like text the user typed. Long text is capped to keep the key queue
    // reasonable; a very large paste would otherwise flood the VNC socket.
    fun pasteFromClipboard() {
        val text = clipboardManager.getText()?.text?.take(MAX_PASTE_CHARS) ?: return
        if (text.isEmpty()) return
        imeDiffStrokes("", text).forEach { viewModel.sendKey(it.keysym, it.down) }
    }

    /** Emit a single character, wrapping any held CTRL/ALT/WIN. CAPS is folded
     *  into the glyph by the caller (the button picks the shifted label);
     *  SHIFT is synthesized here rather than folded into the keysym, because
     *  QEMU's plain RFB key path drops the keymap's shift flag — a shifted
     *  keysym like ':' (0x3a) reaches the guest as ';'. Shifted glyphs are
     *  sent as their base key wrapped in a Shift press instead. */
    fun sendCharDirect(cp: Int) {
        val ctrl = ctrlActive
        val alt  = altActive
        val win  = winActive
        ctrlActive = false
        altActive  = false
        shiftActive = false
        winActive = false
        val base = shiftBaseFor(cp)
        if (base != null) {
            wrapWithModifiers(
                keysymForCodePoint(base), shift = true, ctrl = ctrl, alt = alt, win = win,
            ).forEach { viewModel.sendKey(it.keysym, it.down) }
        } else if (ctrl || alt || win) {
            wrapWithModifiers(
                keysymForCodePoint(cp), shift = false, ctrl = ctrl, alt = alt, win = win,
            ).forEach { viewModel.sendKey(it.keysym, it.down) }
        } else {
            val keysym = keysymForCodePoint(cp)
            viewModel.sendKey(keysym, down = true)
            viewModel.sendKey(keysym, down = false)
        }
    }

    fun onExtraKey(label: String) {
        when (label) {
            "CTRL" -> ctrlActive = !ctrlActive
            "ALT"  -> altActive  = !altActive
            "SHIFT" -> shiftActive = !shiftActive
            "CAPS" -> capsActive = !capsActive
            // WIN alone opens the Start menu: Windows reacts to a Win press
            // followed by a release. A quick tap sends the down+up pair.
            // A long press (onWinLongPress) sticky-locks winActive for Win+R /
            // Win+L combos a pure-virtual user can't otherwise make; while
            // locked, a tap CANCELS it instead of opening the Start menu.
            // Combinations can also use a physical keyboard's Win/Meta key,
            // which the hardware path below already forwards as Super.
            "WIN" -> {
                if (winActive) {
                    winActive = false
                } else {
                    viewModel.sendKey(X11Keysym.Super_L, down = true)
                    viewModel.sendKey(X11Keysym.Super_L, down = false)
                }
            }
            // Paste reads the Android clipboard and types it into the guest via
            // the same IME-diff path as the hidden text field, so it works
            // without a hardware keyboard and respects the guest's input focus.
            "PASTE" -> pasteFromClipboard()
            else -> {
                if (label.length == 1) {
                    // Physical-keyboard char: the button already chose the
                    // shifted glyph when SHIFT/CAPS is active, so send that
                    // codepoint directly (SHIFT/CAPS is folded in — and shift
                    // re-synthesized — inside sendCharDirect). CTRL/ALT/WIN
                    // combos still wrap.
                    sendCharDirect(label[0].code)
                } else {
                    labelToKeysym(label)?.let(::sendWithModifiers)
                }
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(viewerFocus)
            .focusable()
            .onPreviewKeyEvent { ev ->
                // Hardware/external keyboard. Lives on the (non-editable) Box so
                // it never pops the soft keyboard; the preview pass means it
                // fires for all key events while focus is anywhere in this
                // subtree (including when the on-screen keyboard field is up).
                val native = ev.nativeKeyEvent
                // Mouse right-click makes Android synthesize a BACK key. The
                // pointer handler already sent it to X as button 3, so swallow
                // the mouse-sourced Back (both down + up) to stop it exiting
                // fullscreen. A real Back (gesture/keyboard) passes through to
                // the BackHandler. Only intercept when fullscreen; in windowed
                // mode Back should navigate out normally.
                if (ev.key == Key.Back && fullscreen) {
                    return@onPreviewKeyEvent (native.source and android.view.InputDevice.SOURCE_MOUSE) ==
                        android.view.InputDevice.SOURCE_MOUSE
                }
                if (android.view.KeyEvent.isModifierKey(native.keyCode)) {
                    return@onPreviewKeyEvent true
                }
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val special = specialKeysymForKeyCode(native.keyCode)
                val ctrl = native.isCtrlPressed || ctrlActive
                val alt  = native.isAltPressed  || altActive
                val winHeld = native.isMetaPressed || winActive
                val shiftHeld = native.isShiftPressed || shiftActive
                val keysym: Int
                val shiftWrap: Boolean
                if (special != null) {
                    keysym = special
                    shiftWrap = shiftHeld
                } else {
                    val cased = native.getUnicodeChar(
                        native.metaState and
                            (android.view.KeyEvent.META_SHIFT_ON or android.view.KeyEvent.META_CAPS_LOCK_ON)
                    )
                    if (cased == 0) return@onPreviewKeyEvent false
                    keysym = keysymForHardwareChar(cased)
                    shiftWrap = false
                }
                wrapWithModifiers(keysym, shiftWrap, ctrl, alt, win = winHeld).forEach {
                    viewModel.sendKey(it.keysym, it.down)
                }
                ctrlActive = false
                altActive  = false
                shiftActive = false
                winActive = false
                true
            },
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize(),
                // NOTE: deliberately NOT padding for WindowInsets.ime. Padding here
                // shrank the AndroidView (weight=1) every time the soft keyboard
                // opened, which both squeezed the VNC canvas and re-triggered
                // requestResolution to a smaller guest resolution. The canvas now
                // keeps its full size and the keyboard simply overlays the bottom
                // (window softInputMode is ADJUST_NOTHING while this screen is up).
        ) {
            if (!fullscreen) {
                PodroidTopBar(
                    title = stringResource(R.string.x11_title),
                    navigationIcon = {
                        IconButton(onClick = onNavigateBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                        }
                    },
                    actions = {
                        if (connection is X11ConnectionState.Connected) {
                            Text(
                                stringResource(R.string.x11_fps_readout, fps),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(end = 12.dp),
                            )
                        }
                        IconButton(onClick = { fullscreen = true }) {
                            Icon(Icons.Default.Fullscreen, contentDescription = stringResource(R.string.fullscreen))
                        }
                        IconButton(onClick = { showSettings = true }) {
                            Icon(Icons.Default.Tune, contentDescription = stringResource(R.string.settings))
                        }
                        IconButton(onClick = { showSnapshotMenu = true }) {
                            Icon(
                                painter = painterResource(R.drawable.ic_snapshot_history),
                                contentDescription = stringResource(R.string.snapshot_title),
                            )
                        }
                        IconButton(onClick = {
                            focusRequester.requestFocus()
                            keyboardController?.show()
                        }) {
                            Icon(Icons.Default.Keyboard, contentDescription = stringResource(R.string.keyboard))
                        }
                        IconButton(onClick = onNavigateToTerminal) {
                            Icon(
                                Icons.Default.DesktopWindows,
                                contentDescription = stringResource(R.string.terminal),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    },
                )
            }

            if (showSettings) {
                X11SettingsDialog(
                    viewModel = viewModel,
                    fullscreen = fullscreen,
                    onDismiss = { showSettings = false },
                )
            }

        when (val state = connection) {
            X11ConnectionState.Connecting,
            X11ConnectionState.Disconnected -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                    Text(
                        stringResource(R.string.x11_connecting),
                        modifier = Modifier.padding(top = 80.dp),
                        color = Color.White,
                    )
                }
            }
            is X11ConnectionState.Failed -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(24.dp),
                    ) {
                        // This screen's root Box paints Color.Black, so the failure
                        // overlay has to carry its own light-on-dark colors: the
                        // theme's onSurface/onSurfaceVariant are near-black in the
                        // light theme and were unreadable here.
                        Text(
                            stringResource(R.string.x11_not_ready),
                            color = Color.White,
                            style = MaterialTheme.typography.titleMedium,
                            textAlign = TextAlign.Center,
                        )
                        // Resolved here, not in the ViewModel: stringResource reads
                        // the Activity's locale-wrapped context, so this line follows
                        // the in-app language setting.
                        state.reason?.let { reason ->
                            Spacer(Modifier.height(8.dp))
                            Text(
                                stringResource(failureTextRes(reason)),
                                color = Color.White.copy(alpha = 0.7f),
                                style = MaterialTheme.typography.bodySmall,
                                textAlign = TextAlign.Center,
                            )
                        }
                        Spacer(Modifier.height(16.dp))
                        // Xvnc often isn't up yet right after boot; connect() is
                        // idempotent so a manual retry is safe instead of forcing
                        // the user to leave and re-enter the screen.
                        Button(onClick = { viewModel.connect() }) {
                            Text(stringResource(R.string.try_again))
                        }
                    }
                }
            }
            X11ConnectionState.Connected -> {
                // rememberUpdatedState lets the pointerInput lambda always read the
                // latest layout values without being in the key list, so a resize
                // during an in-flight gesture updates coordinate mapping rather than
                // cancelling the gesture coroutine mid-drag.
                val currentDstX by rememberUpdatedState(dstX)
                val currentDstY by rememberUpdatedState(dstY)
                val currentDstW by rememberUpdatedState(dstW)
                val currentDstH by rememberUpdatedState(dstH)
                val currentFbW  by rememberUpdatedState(fb.w)
                val currentFbH  by rememberUpdatedState(fb.h)

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                // A SurfaceView is its own window layer placed BEHIND the app
                // window. When the view's height and the surface's own buffer
                // disagree by a pixel (odd sizes while a floating window is
                // being resized), that seam exposes the activity window
                // background as a bright hairline between the picture and the
                // controls below it. One opaque Compose pixel on top of the
                // seam hides it in every geometry; it costs nothing and never
                // covers guest content (that row is letterbox anyway).
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(Color.Black)
                )
                AndroidView(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(
                            s.touchMode,
                            s.trackpadSensitivity, s.trackpadAccel,
                        ) {
                            x11PointerLoop(
                                s = s,
                                lockState = pointerLockState,
                                viewModel = viewModel,
                                requestFocus = { viewerFocus.requestFocus() },
                                fbX = { px -> ((px - currentDstX) / currentDstW.coerceAtLeast(1) * currentFbW).toInt().coerceIn(0, currentFbW - 1) },
                                fbY = { py -> ((py - currentDstY) / currentDstH.coerceAtLeast(1) * currentFbH).toInt().coerceIn(0, currentFbH - 1) },
                                // True only inside the letterbox/pillarbox content rect. Used to
                                // reject DIRECT-touch taps that land in the black bars instead of
                                // clamping them to an edge pixel (which produced a phantom edge click).
                                inContent = { px, py ->
                                    px >= currentDstX && px < currentDstX + currentDstW &&
                                        py >= currentDstY && py < currentDstY + currentDstH
                                },
                            )
                        },
                    factory = { ctx ->
                        SurfaceView(ctx).apply {
                            val r = X11SurfaceRenderer(                                holder = holder,
                                frameBufferSize = { viewModel.framebuffer.size },
                                withFrame = { block -> viewModel.withFrame(block) },
                                debugRfbStats = { viewModel.debugSnapshotAndReset() },
                                presentHw = { viewModel.debugPresentHw },
                            )
                            renderer = r
                            holder.addCallback(object : SurfaceHolder.Callback {
                                override fun surfaceCreated(h: SurfaceHolder) { r.onSurfaceCreated() }
                                override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, hh: Int) { r.onSurfaceChanged() }
                                override fun surfaceDestroyed(h: SurfaceHolder) {}
                            })
                            // holder.setFixedSize (below, via the renderer) makes
                            // SurfaceHolder.Callback.surfaceChanged report the BUFFER
                            // size, not the view size, so the viewport used for
                            // requestResolution must come from layout size instead:
                            // otherwise feeding the buffer size back in would create a
                            // resize feedback loop. Same IME baseline rule as before:
                            // ignore height changes from the soft keyboard opening/
                            // closing (a width change resets the baseline; otherwise
                            // only a height BEYOND the largest non-IME height seen
                            // counts as a real resize; an IME dismiss grows height back
                            // up to the baseline and is correctly skipped).
                            addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
                                val w = right - left
                                val hh = bottom - top
                                if (w == oldRight - oldLeft && hh == oldBottom - oldTop) return@addOnLayoutChangeListener
                                val widthChanged = w != svWidth
                                if (widthChanged) svGenuineHeight = 0
                                val heightGrew = hh > svGenuineHeight
                                svWidth = w
                                svHeight = hh
                                if (heightGrew) svGenuineHeight = hh
                                if (widthChanged || heightGrew) {
                                    viewModel.requestResolution(w, hh)
                                }
                            }
                        }
                    },
                    update = {
                        renderer?.fpsLimit = if (lowPowerMode) minOf(s.fpsLimit, 30) else s.fpsLimit
                        renderer?.updateGeometry(fb.w, fb.h, geometry)
                    },
                    onRelease = {
                        renderer?.release()
                        renderer = null
                    },
                )

                // Local cursor overlay. The guest draws its own pointer on the
                // framebuffer once an OS is up, but at the UEFI/firmware stage
                // nothing paints a cursor, so a moving TRACKPAD looks dead. Draw
                // the tracked cursor position on top so the pointer is always
                // visible; the mapped coords match where PointerEvents land.
                // Local cursor overlay. The guest draws its own pointer on the
                // framebuffer once an OS is up, but at the UEFI/firmware stage
                // nothing paints a cursor, so a moving TRACKPAD looks dead. A
                // small pointer Box moved via offset (NOT a full-canvas redraw)
                // so the old position leaves no trail — Compose relocates the
                // whole node instead of repainting a dirty rect over a stale one.
                Box(
                    modifier = Modifier
                        // Read cursorState.value HERE, inside the offset lambda
                        // (layout/draw phase). It is a Compose State, so this read
                        // IS snapshot-observed: when the pointer moves, only this
                        // lambda re-runs to relocate the Box — the enclosing
                        // Connected branch does NOT recompose and the Canvas arrow
                        // is not redrawn on every move. (The previous revision read
                        // viewModel.cursor.value, a StateFlow, which is NOT
                        // snapshot-observed and left the overlay frozen — that was a
                        // regression. Same pattern as TerminalSurface zoomState.)
                        .offset {
                            val fw = currentFbW.coerceAtLeast(1).toFloat()
                            val fh = currentFbH.coerceAtLeast(1).toFloat()
                            val c = cursorState.value
                            IntOffset(
                                (currentDstX + (c.x / fw) * currentDstW).toInt(),
                                (currentDstY + (c.y / fh) * currentDstH).toInt(),
                            )
                        }
                        .size(width = 12.dp, height = 16.dp)
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        // One unit system: EVERY coordinate is dp. The earlier mix
                        // of raw px and dp.toPx() stretched the left edge into a
                        // 54px vertical spike — the "trail" beside the cursor.
                        fun d(v: Float) = v.dp.toPx()
                        val arrow = Path().apply {
                            moveTo(d(0f), d(0f))
                            lineTo(d(0f), d(13.5f))
                            lineTo(d(3.4f), d(9.4f))
                            lineTo(d(5.6f), d(14.3f))
                            lineTo(d(7.9f), d(13.1f))
                            lineTo(d(5.6f), d(8.6f))
                            lineTo(d(10.1f), d(8.6f))
                            close()
                        }
                        // Dark outline first so the arrow reads on light backgrounds.
                        drawPath(arrow, Color.Black, style = Stroke(width = d(1f)))
                        drawPath(arrow, Color.White)
                    }
                }

                // Fullscreen (landscape): float the virtual keys OVER the canvas
                // instead of stacking them below it. As an overlay child of this
                // Box they take NO layout space (the canvas keeps its full
                // weight(1f)), they wrap to their actual size rather than
                // stretching edge-to-edge, and the translucent style keeps them
                // readable over the VM picture.
                val floatKeysMode = fsExtraKeysMode
                // Fullscreen (landscape): mouse buttons + extra keys stack at the
                // bottom-centre. Mouse buttons sit CENTRED directly ABOVE the key
                // row, so they read as part of one panel instead of a pill parked
                // on the right edge.
                if (fullscreen && (fsShowMouseButtons || floatKeysMode != null)) {
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .wrapContentWidth()
                            .padding(bottom = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        if (fsShowMouseButtons) {
                            X11MouseButtonsBar(
                                viewModel = viewModel,
                                translucent = true,
                                haptic = s.virtualKeyHaptic,
                                modifier = Modifier.padding(bottom = 8.dp),
                            )
                        }
                        if (floatKeysMode != null) {
                            X11ExtraKeysRow(
                                onKey = ::onExtraKey,
                                ctrlActive = ctrlActive,
                                altActive  = altActive,
                                shiftActive = shiftActive,
                                capsActive = capsActive,
                                winActive = winActive,
                                rows = floatKeysMode,
                                translucent = true,
                                haptic = s.virtualKeyHaptic,
                                floating = true,
                                onWinLongPress = { winActive = !winActive },
                            )
                        }
                    }
                }
                } // end Box
                    // Windowed: keys sit below the canvas as normal flow children
                    // (fill width is fine here — there's no picture behind them).
                    // Mouse buttons stay ABOVE the keyboard row here too, matching
                    // the floating (fullscreen) layout.
                    //
                    // IME handling: the window uses SOFT_INPUT_ADJUST_NOTHING (so
                    // the canvas is never resized / never re-negotiates the guest
                    // resolution), which means the soft keyboard OVERLAYS the
                    // bottom and would cover the input bar. Lift only the INPUT
                    // BAR up by the IME height with `offset` so it sits just above
                    // the keyboard; the key rows below it are HIDDEN while the
                    // keyboard is up (alpha 0). Crucially they stay in the layout
                    // (just transparent) so the Column's measured height is
                    // unchanged -> the weight(1f) canvas keeps its size and no
                    // guest-resolution resize fires. `offset`/`alpha` only affect
                    // draw, not layout size. The IME inset is read in composition
                    // (it is a Compose State that steps with the IME animation).
                    if (!fullscreen) {
                        val imeBottomPx = with(LocalDensity.current) {
                            WindowInsets.ime.getBottom(this)
                        }
                        val keyboardUp = imeBottomPx > 0
                        // Height of everything BELOW the input bar (extra keys),
                        // measured so the bar lifts by exactly (ime - belowHeight)
                        // and lands its bottom on the keyboard's top edge. Mouse
                        // buttons now sit ABOVE the input bar, so they no longer
                        // contribute to this — and they fade out with the keys
                        // while the keyboard is up.
                        var belowHeightPx by remember { mutableIntStateOf(0) }
                        val barLiftPx = (imeBottomPx - belowHeightPx).coerceAtLeast(0)
                        // Mouse buttons: CENTRED directly ABOVE the input bar.
                        if (s.showMouseButtons) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .alpha(if (keyboardUp) 0f else 1f),
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                X11MouseButtonsBar(
                                    viewModel = viewModel,
                                    translucent = s.extraKeyTranslucent,
                                    haptic = s.virtualKeyHaptic,
                                )
                            }
                        }
                        X11TextInputBar(
                            viewModel = viewModel,
                            clipboard = clipboardManager,
                            haptic = s.virtualKeyHaptic,
                            translucent = s.extraKeyTranslucent,
                            modifier = Modifier.offset { IntOffset(0, -barLiftPx) },
                        )
                        // Only the extra keys live below the input bar now; the
                        // wrapper is always composed (empty when the toggle is
                        // off) so belowHeightPx tracks the real height and never
                        // goes stale, and staying in layout (transparent when the
                        // keyboard is up) keeps the weight(1f) canvas from
                        // resizing -> no guest-resolution renegotiation.
                        Column(
                            modifier = Modifier
                                .onSizeChanged { belowHeightPx = it.height }
                                .alpha(if (keyboardUp) 0f else 1f),
                        ) {
                            if (s.showExtraKeys) {
                                X11ExtraKeysRow(
                                    onKey = ::onExtraKey,
                                    ctrlActive = ctrlActive,
                                    altActive  = altActive,
                                    shiftActive = shiftActive,
                                    capsActive = capsActive,
                                    winActive = winActive,
                                    rows = s.extraKeyRows,
                                    translucent = s.extraKeyTranslucent,
                                    haptic = s.virtualKeyHaptic,
                                    floating = false,
                                    onWinLongPress = { winActive = !winActive },
                                )
                            }
                        }
                    }

                // Hidden IME hook (must stay in the layout while connected so
                // the requestFocus/show sequence has a target).
                BasicTextField(
                    value = imeBuf,
                    onValueChange = { new ->
                        val old = imeBuf
                        // Compute the added text based on the actual old buffer so
                        // deletions (Backspace) are observable as shrinks. Do NOT
                        // reset to empty before the diff — that's what killed Backspace.
                        val addedText = if (new.text.length > old.text.length)
                            new.text.substring(old.text.length) else ""
                        if ((ctrlActive || altActive || winActive) && addedText.length == 1) {
                            // Combine the sticky CTRL/ALT with the typed character
                            // (e.g. tap CTRL then type L → Ctrl+L to clear the
                            // terminal). sendWithModifiers clears the one-shot after.
                            val cp = addedText[0].code
                            sendWithModifiers(keysymForCodePoint(cp))
                            // Reset buffer after ctrl/alt combo to keep it short.
                            imeBuf = TextFieldValue("")
                        } else {
                            imeDiffStrokes(old.text, new.text).forEach { viewModel.sendKey(it.keysym, it.down) }
                            // Keep the rolling buffer so future deletions are
                            // observable, but cap it to avoid accumulating without bound.
                            imeBuf = if (new.text.length > 128) TextFieldValue(new.text.takeLast(64)) else new
                        }
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(
                        onSend = {
                            viewModel.sendKey(X11Keysym.Return, down = true)
                            viewModel.sendKey(X11Keysym.Return, down = false)
                        },
                    ),
                    modifier = Modifier
                        .size(1.dp)
                        .alpha(0f)
                        .focusRequester(focusRequester),
                )
            }
        } // end when
        } // end Column

        // Short, self-clearing hint: the Direct (memfd) backend only carries the
        // live desktop frame stream, so during firmware/BIOS/boot it stays black.
        // Shows after a grace window with no frames, hides on the first real one.
        // Centre-screen pill with an inline "Switch to VNC" action: the user is
        // staring at a black screen, so centring the prompt puts it where the eye
        // already is (a bottom pill is easy to miss on an all-black frame), and
        // they can jump to VNC in one tap without leaving X11 (switchBackend
        // reconnects on the new backend in place).
        if (memfdBootHint && connection is X11ConnectionState.Connected) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = Color.Black.copy(alpha = 0.78f),
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 16.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.x11_direct_boot_hint),
                        color = Color.White,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    TextButton(
                        onClick = {
                            viewModel.switchBackend(DisplayBackend.VNC)
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.heightIn(min = 32.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.x11_direct_boot_switch),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }
        }

        // Edge quick menu while fullscreen (the title bar is hidden there): a
        // half-ball handle attached to the right edge, vertically centered —
        // the ball is a full circle shifted half off-screen, and the window
        // clips it into the half-pill look. Tapping expands a small action
        // panel to its left: settings, soft keyboard, extra-keys pin, touch
        // mode, exit fullscreen.
        if (fullscreen && connection is X11ConnectionState.Connected) {
            var quickMenuOpen by remember { mutableStateOf(false) }
            BackHandler(enabled = quickMenuOpen) { quickMenuOpen = false }
            if (quickMenuOpen) {
                // Fullscreen scrim: a transparent, ripple-less tap-catcher
                // behind the panel so tapping anywhere OUTSIDE the menu closes
                // it (previously only the handle/Back dismissed it). It fills
                // the Box and sits before the Surface, so the panel drawn after
                // it still receives its own taps; only the empty area hits this.
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { quickMenuOpen = false },
                )
                // Translucent: the VM picture should read through the panel a
                // little. 0.7 bled through too much and the white labels lost
                // contrast on bright frames; 0.92 read as an opaque slab. 0.8
                // keeps the labels legible while still letting the desktop show.
                // Fixed 224dp width (the action rows are fillMaxWidth, so without
                // a cap they stretch to the screen width in landscape) and centred
                // on screen with the VM visible around it.
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color.Black.copy(alpha = 0.80f),
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(vertical = 16.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .width(336.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                            X11QuickActionRow(
                                icon = Icons.Default.Tune,
                                label = stringResource(R.string.settings),
                                onClick = { showSettings = true; quickMenuOpen = false },
                            )
                            X11QuickActionRow(
                                icon = Icons.Default.Keyboard,
                                label = stringResource(R.string.x11_soft_keyboard),
                                onClick = {
                                    focusRequester.requestFocus()
                                    keyboardController?.show()
                                    quickMenuOpen = false
                                },
                            )
                            X11QuickActionRow(
                                icon = Icons.Default.Apps,
                                label = stringResource(R.string.extra_keys),
                                value = stringResource(
                                    when (fsExtraKeysMode) {
                                        null -> R.string.x11_extra_keys_off
                                        com.pxkf.qodroid.x11.ExtraKeyRows.SINGLE -> R.string.extra_key_rows_single
                                        com.pxkf.qodroid.x11.ExtraKeyRows.MULTI -> R.string.extra_key_rows_multi
                                    },
                                ),
                                active = fsExtraKeysMode != null,
                                onClick = {
                                    fsExtraKeysMode = when (fsExtraKeysMode) {
                                        null -> com.pxkf.qodroid.x11.ExtraKeyRows.SINGLE
                                        com.pxkf.qodroid.x11.ExtraKeyRows.SINGLE -> com.pxkf.qodroid.x11.ExtraKeyRows.MULTI
                                        com.pxkf.qodroid.x11.ExtraKeyRows.MULTI -> null
                                    }
                                },
                            )
                            // Independent mouse-button pin: lets the fullscreen
                            // overlay show ONLY L/M/R with no key rows.
                            X11QuickActionRow(
                                icon = Icons.Default.Mouse,
                                label = stringResource(R.string.x11_mouse_buttons),
                                value = stringResource(
                                    if (fsShowMouseButtons) R.string.on else R.string.off,
                                ),
                                active = fsShowMouseButtons,
                                onClick = { fsShowMouseButtons = !fsShowMouseButtons },
                            )
                            X11QuickActionRow(
                                icon = Icons.Default.Mouse,
                                label = stringResource(R.string.x11_mouse_mode),
                                value = stringResource(
                                    if (s.touchMode == TouchMode.TRACKPAD) R.string.trackpad else R.string.direct_touch,
                                ),
                                onClick = {
                                    viewModel.setTouchMode(
                                        if (s.touchMode == TouchMode.TRACKPAD) TouchMode.DIRECT else TouchMode.TRACKPAD,
                                    )
                                },
                            )
                            X11QuickActionRow(
                                icon = Icons.Default.ScreenRotation,
                                label = stringResource(R.string.x11_orientation),
                                value = stringResource(
                                    when (s.rotationLock) {
                                        com.pxkf.qodroid.x11.RotationLock.AUTO      -> R.string.auto_rotation
                                        com.pxkf.qodroid.x11.RotationLock.LANDSCAPE -> R.string.landscape
                                        com.pxkf.qodroid.x11.RotationLock.PORTRAIT  -> R.string.portrait
                                    },
                                ),
                                onClick = {
                                    viewModel.setRotation(
                                        when (s.rotationLock) {
                                            com.pxkf.qodroid.x11.RotationLock.AUTO      -> com.pxkf.qodroid.x11.RotationLock.LANDSCAPE
                                            com.pxkf.qodroid.x11.RotationLock.LANDSCAPE -> com.pxkf.qodroid.x11.RotationLock.PORTRAIT
                                            com.pxkf.qodroid.x11.RotationLock.PORTRAIT  -> com.pxkf.qodroid.x11.RotationLock.AUTO
                                        }
                                    )
                                },
                            )
                            X11QuickActionRow(
                                icon = Icons.Default.SaveAlt,
                                label = stringResource(R.string.snapshot_title),
                                onClick = { quickMenuOpen = false; showSnapshotMenu = true },
                            )
                            X11QuickActionRow(
                                icon = Icons.Default.FullscreenExit,
                                label = stringResource(R.string.x11_exit_fullscreen),
                                onClick = { fullscreen = false; quickMenuOpen = false },
                            )
                            X11QuickActionRow(
                                icon = Icons.Default.Close,
                                label = stringResource(R.string.close),
                                onClick = { quickMenuOpen = false },
                            )
                        }
                    }
                }
            // Half-circle handle stuck to the right edge; the menu opens centred.
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .offset(x = 22.dp) // half of the 44dp circle hangs off-screen
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.80f))
                    .border(1.dp, Color.White.copy(alpha = 0.38f), CircleShape)
                    .clickable { quickMenuOpen = !quickMenuOpen },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "<",
                    color = Color.White,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    textAlign = TextAlign.Center,
                )
            }
        }

    } // end Box

    // ── Snapshot dialogs (QEMU VM-state savevm/loadvm/delvm) ──
    if (showSaveSnapshot) {
        var name by remember { mutableStateOf("desktop") }
        AlertDialog(
            onDismissRequest = { showSaveSnapshot = false },
            title = { Text(stringResource(R.string.snapshot_save)) },
            text = {
                Column {
                    Text(
                        stringResource(R.string.snapshot_name_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = name.isNotBlank() && !snapshotBusy,
                    onClick = {
                        val n = name.trim()
                        showSaveSnapshot = false
                        viewModel.saveVmSnapshot(n) { _, msg -> snapshotMessage = msg }
                    },
                ) { Text(stringResource(R.string.save)) }
            },
            dismissButton = {
                TextButton(onClick = { showSaveSnapshot = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    snapshotMessage?.let { msg ->
        AlertDialog(
            onDismissRequest = { snapshotMessage = null },
            title = { Text(stringResource(R.string.snapshot_result)) },
            text = { Text(msg) },
            confirmButton = {
                TextButton(onClick = { snapshotMessage = null }) { Text(stringResource(R.string.ok)) }
            },
        )
    }

    // Single entry point: pick what to do with snapshots, then the manager
    // dialog only shows the actions that belong to that choice.
    if (showSnapshotMenu) {
        AlertDialog(
            onDismissRequest = { showSnapshotMenu = false },
            title = { Text(stringResource(R.string.snapshot_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    SnapshotMenuItem(
                        icon = { Icon(Icons.Default.Add, contentDescription = null) },
                        label = stringResource(R.string.snapshot_new),
                        onClick = { showSnapshotMenu = false; showSaveSnapshot = true },
                    )
                    SnapshotMenuItem(
                        icon = { Icon(Icons.Default.Edit, contentDescription = null) },
                        label = stringResource(R.string.edit_snapshot),
                        onClick = {
                            showSnapshotMenu = false
                            viewModel.refreshVmSnapshots()
                            snapshotMode = SnapshotMode.EDIT
                        },
                    )
                    SnapshotMenuItem(
                        icon = { Icon(Icons.Default.Delete, contentDescription = null) },
                        label = stringResource(R.string.snapshot_delete),
                        onClick = {
                            showSnapshotMenu = false
                            viewModel.refreshVmSnapshots()
                            snapshotMode = SnapshotMode.DELETE
                        },
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showSnapshotMenu = false }) { Text(stringResource(R.string.close)) }
            },
        )
    }

    snapshotMode?.let { mode ->
        AlertDialog(
            onDismissRequest = { snapshotMode = null },
            title = {
                Text(
                    stringResource(
                        if (mode == SnapshotMode.EDIT) R.string.edit_snapshot
                        else R.string.snapshot_delete
                    )
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (vmSnapshots.isEmpty()) {
                        Text(
                            stringResource(R.string.no_snapshots),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        vmSnapshots.forEach { name ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    name,
                                    modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                if (mode == SnapshotMode.EDIT) {
                                    TextButton(
                                        enabled = !snapshotBusy,
                                        onClick = {
                                            viewModel.restoreVmSnapshot(name) { _, msg ->
                                                snapshotMessage = msg
                                                snapshotMode = null
                                            }
                                        },
                                    ) { Text(stringResource(R.string.snapshot_restore)) }
                                }
                                TextButton(
                                    enabled = !snapshotBusy,
                                    onClick = { pendingSnapshotDelete = name },
                                ) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { snapshotMode = null }) { Text(stringResource(R.string.close)) }
            },
        )
    }

    // Deleting a snapshot throws away a boot-ready state — ask once.
    pendingSnapshotDelete?.let { name ->
        AlertDialog(
            onDismissRequest = { pendingSnapshotDelete = null },
            title = { Text(stringResource(R.string.snapshot_delete)) },
            text = { Text(stringResource(R.string.snapshot_delete_confirm, name)) },
            confirmButton = {
                TextButton(
                    enabled = !snapshotBusy,
                    onClick = {
                        pendingSnapshotDelete = null
                        viewModel.deleteVmSnapshot(name) { _, msg -> snapshotMessage = msg }
                    },
                ) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingSnapshotDelete = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

/**
 * Same vocabulary as the terminal's ExtraKeysRow so muscle memory carries
 * over. MULTI renders a fixed 4x8 grid of equal-width keys:
 *   1: ESC F1 F2 F3 F4 F5 F6 BCK
 *   2: TAB F7 F8 F9 F10 F11 F12 DEL
 *   3: CTRL SHIFT ALT WIN ENTER PASTE . /
 *   4: ← ↑ ↓ → HOME END PGUP PGDN
 * CTRL, SHIFT and ALT are sticky one-shot modifiers (highlighted while active);
 * WIN opens the Start menu. BCK sends BackSpace, DEL the forward-delete keysym.
 */
/** One row of the fullscreen edge quick menu: icon + label, optional trailing
 *  value text (e.g. current touch mode) and an active highlight for toggles.
 *  Content is white-on-black: the panel sits over the VM picture, so a dark
 *  translucent backdrop keeps it legible in both light and dark themes. */
@Composable
private fun X11QuickActionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    value: String? = null,
    active: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (active) Color.White.copy(alpha = 0.14f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(20.dp),
        )
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = Color.White,
            modifier = Modifier.weight(1f),
        )
        if (value != null) {
            Text(
                value,
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.7f),
            )
        }
    }
}

/** Uniform width for every key/button in the floating (fullscreen overlay) bar,
 *  so the mouse buttons and the keyboard keys read as one consistent grid
 *  regardless of each label's text length. */
private val X11_FLOATING_KEY_WIDTH = 64.dp

/** Diameter of each circular on-screen mouse button (LEFT / RIGHT). */
private val X11_MOUSE_BUTTON_SIZE = 48.dp

@Composable
private fun X11ExtraKeysRow(
    onKey: (String) -> Unit,
    ctrlActive: Boolean,
    altActive: Boolean,
    shiftActive: Boolean,
    capsActive: Boolean,
    winActive: Boolean,
    rows: com.pxkf.qodroid.x11.ExtraKeyRows,
    translucent: Boolean,
    haptic: Boolean,
    floating: Boolean,
    onWinLongPress: () -> Unit,
) {
    val keyGroups = buildExtraKeyGroups(rows, ctrlActive, altActive, shiftActive, winActive)
    Column(
        modifier = Modifier
            // Floating (fullscreen overlay): wrap to actual size so the keys don't
            // stretch edge-to-edge over the VM picture. Windowed: fill the width.
            .then(if (floating) Modifier.wrapContentWidth() else Modifier.fillMaxWidth())
            // Translucent mode is a dark glass scrim over the VM picture, not a
            // faded theme surface: a light `surfaceVariant` at 0.78 alpha plus
            // the key's own alpha stacked to ~94% opacity and still read as a
            // white slab, so the video behind never showed through.
            .background(
                if (translucent) Color.Black.copy(alpha = 0.30f)
                else MaterialTheme.colorScheme.surfaceVariant
            )
            .padding(horizontal = 4.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        keyGroups.forEach { group ->
            // Weighted groups fill the row edge to edge (the 4x8 grid); weight
            // needs a bounded parent, so those rows are NOT horizontally
            // scrollable — only the single fixed-width row scrolls.
            // Floating overlay: never fill / never weight — keys size to their
            // content so the panel hugs its actual size over the VM picture.
            val weighted = group.any { it.weight > 0f } && !floating
            Row(
                modifier = Modifier
                    .then(if (floating) Modifier.wrapContentWidth() else Modifier.fillMaxWidth())
                    .then(
                        if (weighted) Modifier
                        else Modifier.horizontalScroll(rememberScrollState())
                    ),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                group.forEach { key ->
                    X11KeyButton(
                        label = key.label,
                        onKey = onKey,
                        sendKey = key.sendKey,
                        isActive = key.isActive,
                        repeatable = key.repeatable,
                        translucent = translucent,
                        shiftedLabel = key.shiftedLabel,
                        shiftActive = shiftActive,
                        // Floating overlay: keys size to content (weight needs a
                        // bounded row; forcing 0 avoids both a crash in an
                        // unbounded row and the keys stretching edge-to-edge).
                        weight = if (floating) 0f else key.weight,
                        haptic = haptic,
                        floating = floating,
                        // Only WIN is long-press-capable: a quick tap still opens
                        // the Start menu, a long press sticky-locks the Super
                        // modifier (onWinLongPress). All other keys pass null and
                        // keep the plain tap behavior.
                        onLongPress = if (key.label == "WIN") onWinLongPress else null,
                    )
                }
            }
        }
    }
}

/**
 * A visible multi-line text input that types its contents into the guest one
 * keystroke at a time, reusing the SAME code path as the hidden IME hook and
 * the PASTE button (imeDiffStrokes -> sendKey). Each character (and each
 * newline, sent as a real Return) is diffed against the previous buffer and
 * emitted as down+up key events, so it works on ANY guest (Windows, Linux, a
 * BIOS setup screen) with no guest agent — the pure-app alternative to a real
 * clipboard bridge, which QEMU's VNC does not provide.
 *
 * The field is MULTI-LINE: Enter inserts a newline (not send), so a block of
 * text / a multi-line command can be composed and reviewed. Buttons: Paste
 * reads the Android clipboard into the field WITHOUT typing (review, then tap
 * the Return button to type it all); Clear empties the field. The Return
 * button (Icons.KeyboardReturn) types the whole field (newlines → Return keys)
 * then sends one final Return to submit the line. The field keeps its text
 * after send (re-typeable), and only Clear empties it.
 */
@Composable
private fun X11TextInputBar(
    viewModel: X11ViewModel,
    clipboard: ClipboardManager,
    haptic: Boolean,
    translucent: Boolean,
    modifier: Modifier = Modifier,
) {
    val view = LocalView.current
    val focusManager = LocalFocusManager.current
    var buf by remember { mutableStateOf(TextFieldValue("")) }
    var lastTyped by remember { mutableStateOf("") }

    fun typeAll(text: String) {
        if (text.isEmpty()) return
        if (haptic) view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        // Non-ASCII (Chinese, emoji, any IME composition) can NOT go through the
        // per-key path: QEMU's VNC keymap drops the 0x01000000-Unicode keysyms,
        // so typed CJK never lands. Route any text containing a non-ASCII
        // codepoint through the clipboard (ClientCutText + Ctrl+V) instead, which
        // carries the whole string verbatim. Pure-ASCII keeps the key-by-key path
        // (it preserves the lastTyped diff and per-char backspace semantics).
        val hasNonAscii = text.any { it.code > 0x7E }
        if (hasNonAscii) {
            viewModel.pasteText(text)
        } else {
            // Diff against the last typed snapshot so the whole field is emitted
            // (down+up per char) through the same path the hidden IME uses.
            imeDiffStrokes(lastTyped, text).forEach { viewModel.sendKey(it.keysym, it.down) }
        }
        lastTyped = text
    }

    // Match the bottom key rows EXACTLY: a dark `Black 0.30f` scrim holding
    // lighter `White 0.12f` rounded blocks with a `White 0.22f` 1dp border.
    // The input well and every button are drawn as one of those blocks, so the
    // input bar reads as part of the same panel instead of a bare dark strip
    // (the earlier version had no border and a flat background that blended
    // into the row). Windowed mode uses the theme surface + outline border.
    val barColor      = if (translucent) Color.Black.copy(alpha = 0.30f)
                        else MaterialTheme.colorScheme.surfaceVariant
    val blockColor    = if (translucent) Color.White.copy(alpha = 0.12f)
                        else MaterialTheme.colorScheme.surface
    val blockBorder   = if (translucent) Color.White.copy(alpha = 0.22f)
                        else MaterialTheme.colorScheme.outline
    val contentColor  = if (translucent) Color.White
                        else MaterialTheme.colorScheme.onSurface
    val iconTint      = if (translucent) Color.White.copy(alpha = 0.85f)
                        else MaterialTheme.colorScheme.onSurfaceVariant

    Surface(
        color = barColor,
        contentColor = contentColor,
        modifier = modifier.fillMaxWidth(),
    ) {
        // One bordered "well" holds BOTH the text field and the action buttons,
        // so the buttons sit INSIDE the input box border (not floating below
        // it). The whole well is one rounded block matching the key rows.
        // Horizontal padding 4dp matches the mouse-button bar / extra-key rows
        // below so the bottom panels line up on a shared left/right edge.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 6.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(blockColor)
                .border(1.dp, blockBorder, RoundedCornerShape(8.dp)),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            ) {
                // ── Text field: no border of its own — the enclosing well draws
                // the border, so the field and the buttons share one outline.
                BasicTextField(
                    value = buf,
                    onValueChange = { buf = it },
                    // Multi-line editing: Enter on the soft keyboard inserts a
                    // NEWLINE (singleLine = false + KeyboardType.Text), it does
                    // NOT send to the guest. maxLines keeps a long paste from
                    // growing the bar off-screen (extra lines scroll inside).
                    singleLine = false,
                    maxLines = 5,
                    textStyle = TextStyle(
                        color = contentColor,
                        fontSize = 14.sp,
                    ),
                    cursorBrush = SolidColor(if (translucent) Color.White else MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Text,
                        imeAction = ImeAction.Default,
                    ),
                    decorationBox = { inner ->
                        Box(modifier = Modifier.fillMaxWidth()) {
                            if (buf.text.isEmpty()) {
                                Text(
                                    stringResource(R.string.x11_input_hint),
                                    color = iconTint,
                                    fontSize = 14.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            inner()
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 24.dp, max = 120.dp),
                )
                // ── Action buttons, INSIDE the well, right-aligned under the
                // text field. Separated by a thin divider line from the field.
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp),
                ) {
                    // ── Paste: put the Android clipboard into the field (no
                    // typing yet) so the user can review/edit before Return.
                    X11InputBlockButton(
                        onClick = {
                            if (haptic) view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                            val t = clipboard.getText()?.text.orEmpty()
                            if (t.isNotEmpty()) {
                                buf = TextFieldValue(t, selection = TextRange(t.length))
                                lastTyped = ""   // next Return types the whole buffer
                            }
                        },
                        blockColor = if (translucent) Color.White.copy(alpha = 0.08f)
                                     else MaterialTheme.colorScheme.surfaceVariant,
                        blockBorder = blockBorder,
                        contentDescription = stringResource(R.string.x11_input_paste),
                    ) {
                        Icon(
                            Icons.Filled.ContentPaste,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = iconTint,
                        )
                    }
                    // ── Clear: empty the field (does not send anything to the guest).
                    X11InputBlockButton(
                        onClick = {
                            if (haptic) view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                            buf = TextFieldValue("")
                            lastTyped = ""
                        },
                        blockColor = if (translucent) Color.White.copy(alpha = 0.08f)
                                     else MaterialTheme.colorScheme.surfaceVariant,
                        blockBorder = blockBorder,
                        contentDescription = stringResource(R.string.x11_input_clear),
                    ) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = iconTint,
                        )
                    }
                    // ── Return: type the whole field into the guest (newlines →
                    // Return keys, down+up per char) then send one final Return.
                    // Clear the field afterwards so a sent line doesn't linger.
                    X11InputBlockButton(
                        onClick = {
                            if (haptic) view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                            typeAll(buf.text)
                            viewModel.sendKey(X11Keysym.Return, down = true)
                            viewModel.sendKey(X11Keysym.Return, down = false)
                            buf = TextFieldValue("")
                            lastTyped = ""
                        },
                        blockColor = if (translucent) Color.White.copy(alpha = 0.20f)
                                     else MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                        blockBorder = blockBorder,
                        contentDescription = stringResource(R.string.x11_input_enter),
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.KeyboardReturn,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = if (translucent) Color.White else MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }
    }
}

/**
 * A square button styled as one of the bottom-bar key blocks (rounded,
 * bordered fill) so the input bar's Paste / Clear / Return actions look like
 * their neighbours in the mouse-button and extra-key rows.
 */
@Composable
private fun X11InputBlockButton(
    onClick: () -> Unit,
    blockColor: Color,
    blockBorder: Color,
    contentDescription: String,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(blockColor)
            .border(1.dp, blockBorder, RoundedCornerShape(8.dp))
            .clickable(onClickLabel = contentDescription, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

/**
 * On-screen mouse buttons: two CIRCULAR icon buttons — LEFT and RIGHT, no text.
 * A pure-touch user can click precisely (like a laptop) without relying on
 * gestures — a two-finger tap right-click is easy to mis-trigger, and a desktop
 * right-click there can cascade into an accidental context-menu action.
 *
 * Both buttons look IDENTICAL in fullscreen and windowed mode (same circle, same
 * icon); only their placement differs — centred directly ABOVE the extra-key row
 * in fullscreen, and centred directly ABOVE the text input bar when windowed.
 *
 * LEFT is press-and-hold: down sends BTN_LEFT press, up sends release, so the
 * user can drag (select text, move windows) by holding the button and moving a
 * finger on the surface — the touchpad equivalent of a physical left button.
 * RIGHT is a simple click (press+release on tap).
 */
@Composable
private fun X11MouseButtonsBar(
    viewModel: X11ViewModel,
    translucent: Boolean,
    haptic: Boolean,
    modifier: Modifier = Modifier,
) {
    val view = LocalView.current
    fun tick() {
        if (haptic) view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    }
    val bg = if (translucent) Color.Black.copy(alpha = 0.30f)
             else MaterialTheme.colorScheme.surfaceVariant
    val fg = if (translucent) Color.White else MaterialTheme.colorScheme.onSurface
    val borderColor = if (translucent) Color.White.copy(alpha = 0.22f)
                      else MaterialTheme.colorScheme.outline

    Row(
        modifier = modifier.wrapContentWidth(),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        // LEFT: press-and-hold for drag. awaitEachGesture keeps the button held
        // for the whole gesture, so moving a finger on the surface (the pointer
        // loop's drag-lock / move path) drags with the button down.
        Box(
            modifier = Modifier
                .size(X11_MOUSE_BUTTON_SIZE)
                .clip(CircleShape)
                .background(bg)
                .border(1.dp, borderColor, CircleShape)
                .semantics {
                    role = Role.Button
                    onClick(label = "left") { viewModel.click(VncClient.BTN_LEFT); true }
                }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        tick()
                        viewModel.press(VncClient.BTN_LEFT)
                        waitForUpOrCancellation()
                        viewModel.release(VncClient.BTN_LEFT)
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_mouse_left),
                contentDescription = stringResource(R.string.x11_mouse_left),
                tint = fg,
                modifier = Modifier.size(26.dp),
            )
        }
        // RIGHT: simple click (the reliable right-click that avoids the
        // two-finger-tap mis-trigger).
        Box(
            modifier = Modifier
                .size(X11_MOUSE_BUTTON_SIZE)
                .clip(CircleShape)
                .background(bg)
                .border(1.dp, borderColor, CircleShape)
                .clickable(role = Role.Button) {
                    tick()
                    viewModel.click(VncClient.BTN_RIGHT)
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_mouse_right),
                contentDescription = stringResource(R.string.x11_mouse_right),
                tint = fg,
                modifier = Modifier.size(26.dp),
            )
        }
    }
}

private data class X11KeySpec(    val label: String,
    val sendKey: String = label,
    val isActive: Boolean = false,
    val repeatable: Boolean = false,
    /** Share of the row width (RowScope weight) when > 0; fixed otherwise. */
    val weight: Float = 0f,
    /** Character to show/send while SHIFT or CAPS is active (char keys only). */
    val shiftedLabel: String? = null,
)

/**
 * Splits the extra-keys vocabulary into rows per the user's [rows] choice.
 * SINGLE merges everything into one scrollable row; MULTI lays the keys out as
 * a fixed 4x8 grid — every row has exactly eight keys and every key carries the
 * same weight, so all buttons are the same width across all rows.
 */
private fun buildExtraKeyGroups(
    rows: com.pxkf.qodroid.x11.ExtraKeyRows,
    ctrlActive: Boolean,
    altActive: Boolean,
    shiftActive: Boolean,
    winActive: Boolean,
): List<List<X11KeySpec>> {
    val row1 = listOf(
        X11KeySpec("ESC"),
        X11KeySpec("F1"), X11KeySpec("F2"), X11KeySpec("F3"),
        X11KeySpec("F4"), X11KeySpec("F5"), X11KeySpec("F6"),
        // BCK is BackSpace; DEL below is the forward-delete keysym.
        X11KeySpec("BCK", sendKey = "BSP"),
    )
    val row2 = listOf(
        X11KeySpec("TAB"),
        X11KeySpec("F7"), X11KeySpec("F8"), X11KeySpec("F9"),
        X11KeySpec("F10"), X11KeySpec("F11"), X11KeySpec("F12"),
        X11KeySpec("DEL"),
    )
    val row3 = listOf(
        X11KeySpec("CTRL", isActive = ctrlActive),
        X11KeySpec("SHIFT", isActive = shiftActive),
        X11KeySpec("ALT", isActive = altActive),
        // Windows key: single tap opens the Start menu. Combinations (Win+R,
        // Win+L) come from a physical keyboard's Win/Meta key, forwarded by the
        // hardware-key path above.
        X11KeySpec("WIN", isActive = winActive),
        X11KeySpec("ENTER"),
        // Reads the Android clipboard and types it into the guest.
        X11KeySpec("PASTE"),
        X11KeySpec(".", shiftedLabel = "|"),
        // ':' (and '?' on SHIFT) — the soft keyboard's ':' used to land as ';'
        // (see sendCharDirect) and ':' is the more common terminal char.
        X11KeySpec(":", shiftedLabel = "?"),
    )
    val row4 = listOf(
        X11KeySpec("←", sendKey = "LEFT",  repeatable = true),
        X11KeySpec("↑", sendKey = "UP",    repeatable = true),
        X11KeySpec("↓", sendKey = "DOWN",  repeatable = true),
        X11KeySpec("→", sendKey = "RIGHT", repeatable = true),
        X11KeySpec("HOME"), X11KeySpec("END"),
        X11KeySpec("PGUP"), X11KeySpec("PGDN"),
    )
    val grid = listOf(row1, row2, row3, row4)
    return when (rows) {
        // One scrollable row: fixed-width keys (a weight needs a bounded parent
        // and a horizontally scrollable Row gives infinite width).
        com.pxkf.qodroid.x11.ExtraKeyRows.SINGLE ->
            listOf(grid.flatten().map { it.copy(weight = 0f) })
        com.pxkf.qodroid.x11.ExtraKeyRows.MULTI ->
            grid.map { row -> row.map { it.copy(weight = 1f) } }
    }
}

@Composable
private fun RowScope.X11KeyButton(
    label: String,
    onKey: (String) -> Unit,
    sendKey: String = label,
    isActive: Boolean = false,
    repeatable: Boolean = false,
    translucent: Boolean = false,
    shiftedLabel: String? = null,
    shiftActive: Boolean = false,
    weight: Float = 0f,
    haptic: Boolean = false,
    floating: Boolean = false,
    onLongPress: (() -> Unit)? = null,
) {
    val effLabel = if (shiftActive && shiftedLabel != null) shiftedLabel else label
    val effSend = if (shiftActive && shiftedLabel != null) shiftedLabel else sendKey
    val tapModifier = rememberExtraKeyTapModifier(
        effSend, repeatable, onKey, hapticEnabled = haptic, onLongClick = onLongPress,
    )
    // Translucent keys are frosted glass over the VM picture (bright wash, not
    // an opaque theme surface); text flips to white with a hairline border so
    // it stays legible on both bright and dark frames.
    val bg = when {
        isActive -> MaterialTheme.colorScheme.primary.copy(alpha = if (translucent) 0.55f else 1f)
        translucent -> Color.White.copy(alpha = 0.12f)
        else -> MaterialTheme.colorScheme.surface
    }
    val fg = when {
        isActive -> MaterialTheme.colorScheme.onPrimary
        translucent -> Color.White
        else -> MaterialTheme.colorScheme.onSurface
    }
    val weighted = weight > 0f
    Text(
        text = effLabel,
        color = fg,
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        fontFamily = FontFamily.Monospace,
        textAlign = TextAlign.Center,
        // Grid keys are ~45dp wide; a 5-char label must stay on one line so
        // every button keeps the same height (a wrapped label made rows ragged).
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .then(
                when {
                    // Lint cannot see that `weighted` means weight > 0; keep a
                    // positive floor so Modifier.weight() never gets 0.
                    weighted -> Modifier.weight(weight.coerceAtLeast(0.01f))
                    // Floating overlay: every non-weighted key gets the SAME fixed
                    // width so the bar reads as a uniform keyboard, regardless of
                    // label length ("CTRL" vs "WIN" used to size to their text).
                    floating -> Modifier.width(X11_FLOATING_KEY_WIDTH)
                    else -> Modifier
                }
            )
            .clip(RoundedCornerShape(4.dp))
            .background(bg)
            .then(
                if (translucent) Modifier.border(
                    1.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(4.dp)
                )
                else Modifier
            )
            .then(tapModifier)
            .padding(
                horizontal = if (weighted || floating) 2.dp else 10.dp,
                vertical = if (weighted || floating) 6.dp else 8.dp,
            ),
    )
}

/** Which action the snapshot manager dialog is specialised for. */
private enum class SnapshotMode { EDIT, DELETE }

/** Full-width tappable row used by the snapshot menu dialog. */
@Composable
private fun SnapshotMenuItem(
    icon: @Composable () -> Unit,
    label: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(PodroidTokens.Radius.Chip))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        icon()
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}

/** Cap on how much clipboard text a single PASTE sends, to keep the VNC key queue sane. */
private const val MAX_PASTE_CHARS = 4096

/** Localized cause line shown under the "X11 server not ready" headline. */
private fun failureTextRes(reason: X11Failure): Int = when (reason) {
    X11Failure.Refused -> R.string.x11_err_refused
    X11Failure.Timeout -> R.string.x11_err_timeout
    X11Failure.Closed -> R.string.x11_err_closed
    X11Failure.Dropped -> R.string.x11_err_dropped
    X11Failure.Protocol -> R.string.x11_err_protocol
}
