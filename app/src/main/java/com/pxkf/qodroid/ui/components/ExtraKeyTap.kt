package com.pxkf.qodroid.ui.components

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.delay

/**
 * Tap/repeat behavior shared by the terminal's extra-keys row (`KeyButton`)
 * and the X11 viewer's extra-keys row (`X11KeyButton`). Owns the pressed
 * state and the repeat loop (400ms initial delay, 70ms interval decreasing by
 * 3ms down to 30ms) for repeatable keys (arrows), and exposes button
 * semantics so TalkBack can announce/activate both repeatable and
 * non-repeatable keys. Callers apply their own visual styling on top of the
 * returned modifier.
 *
 * Both paths give the key a Material ripple (`LocalIndication`) and, when
 * [hapticEnabled], a `VIRTUAL_KEY` haptic tick on press. Because the callers
 * apply their `clip()` before this modifier, the ripple is clipped to the
 * key's own bounds rather than bleeding out of the button.
 *
 * `onKey` is intentionally not read via `rememberUpdatedState`: the repeat
 * loop is keyed on `pressed`/`sendKey`/`repeatable` only, so it keeps using
 * whichever `onKey` was current when the loop started, matching the
 * behavior of the two call sites before this was shared.
 */
@Composable
fun rememberExtraKeyTapModifier(
    sendKey: String,
    repeatable: Boolean,
    onKey: (String) -> Unit,
    hapticEnabled: Boolean = false,
    onLongClick: (() -> Unit)? = null,
): Modifier {
    var pressed by remember { mutableStateOf(false) }
    val view = LocalView.current
    LaunchedEffect(pressed, sendKey, repeatable) {
        if (!repeatable || !pressed) return@LaunchedEffect
        delay(400L)
        var interval = 70L
        while (pressed) {
            onKey(sendKey)
            delay(interval)
            if (interval > 30L) interval -= 3L
        }
    }
    fun hapticTick() {
        if (hapticEnabled) {
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        }
    }
    return if (repeatable) {
        // The raw pointerInput path is invisible to accessibility services; add
        // button semantics + an onClick action so TalkBack can announce and
        // activate repeatable keys (arrows) like the clickable ones. The
        // indication is driven manually: clickable's own ripple would need to
        // own the gesture (and fire on release, not on the down a repeatable
        // key wants), so the press/release pair is emitted onto an
        // interactionSource that LocalIndication draws.
        val interactionSource = remember { MutableInteractionSource() }
        Modifier
            .semantics {
                role = Role.Button
                onClick(label = sendKey) { onKey(sendKey); true }
            }
            .indication(interactionSource, LocalIndication.current)
            .pointerInput(sendKey) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    hapticTick()
                    val press = PressInteraction.Press(down.position)
                    interactionSource.tryEmit(press)
                    onKey(sendKey)
                    pressed = true
                    val up = try { waitForUpOrCancellation() } finally { pressed = false }
                    interactionSource.tryEmit(
                        if (up == null) PressInteraction.Cancel(press)
                        else PressInteraction.Release(press)
                    )
                }
            }
    } else if (onLongClick != null) {
        // Long-press-capable key (e.g. X11's WIN): combinedClickable so a quick
        // tap fires onKey (Start menu) while a long press fires onLongClick
        // (sticky-lock). The ripple is owned by combinedClickable, matching the
        // clickable branch's feel.
        Modifier.combinedClickable(
            role = Role.Button,
            onClick = {
                hapticTick()
                onKey(sendKey)
            },
            onLongClick = {
                hapticTick()
                onLongClick?.invoke()
            },
        )
    } else {
        Modifier.clickable(role = Role.Button) {
            hapticTick()
            onKey(sendKey)
        }
    }
}
