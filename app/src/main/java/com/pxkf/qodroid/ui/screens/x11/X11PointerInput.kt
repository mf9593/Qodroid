/*
 * Qodroid - Rootless Podman for Android
 * Copyright (C) 2024-2026 Podroid contributors
 *
 * The touch/mouse/scroll gesture state machine for the X11 viewer surface.
 * Moved out of X11Screen.kt's AndroidView(pointerInput) as-is; see that file
 * for wiring (geometry callbacks, drag-lock state ownership).
 */
package com.pxkf.qodroid.ui.screens.x11

import android.os.SystemClock
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isTertiaryPressed
import androidx.compose.ui.unit.dp
import com.pxkf.qodroid.x11.TouchMode
import com.pxkf.qodroid.x11.VncClient
import com.pxkf.qodroid.x11.X11Settings
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Holds the drag-lock flag across pointerInput coroutine restarts (a
 * touch-mode / trackpad-setting change restarts the gesture coroutine; the
 * lock must survive that, same as the remembered Compose state it
 * replaces). Owned by the caller via `remember`.
 */
internal class X11PointerLockState {
    var dragLocked: Boolean = false
}

private enum class GestureOutcome { MOVE, TAP, MULTI }

/** A second tap within this window is normalized into a real double-click.
 *  Slightly larger than Windows' default 500 ms so a deliberate two-tap that
 *  lands at ~600-800 ms still opens things instead of only selecting. */
private const val SLOW_DOUBLE_TAP_MS = 800L
/** Below this the guest's own double-click timer already pairs the two taps;
 *  adding a third click there would look like a triple-click. */
private const val NATURAL_DOUBLE_TAP_MS = 500L
/** Max framebuffer-pixel drift between the two taps; a double-click at a
 *  different spot is two separate actions, not a double-click. */
private const val DOUBLE_TAP_SLOP_PX = 32

/**
 * Reads events until every pointer has lifted, consuming each one. Used
 * both when a new touch arrives while drag-locked and when a DIRECT-mode
 * touch starts outside the content rect.
 */
private suspend fun AwaitPointerEventScope.drainUntilAllPointersUp() {
    while (true) {
        val e = awaitPointerEvent()
        e.changes.forEach { it.consume() }
        if (e.changes.none { it.pressed }) break
    }
}

/**
 * Runs the gesture state machine on the surface's pointerInput scope.
 * Behavior is unchanged from the original inline version: same thresholds
 * (16f move slop, 500ms long press, 60f scroll step, 28f two-finger tap
 * slop), same consume() calls, same focus-on-touch-down, same letterbox
 * rejection in DIRECT mode, same `finally` release, same order of VM calls.
 *
 * [fbX]/[fbY]/[inContent] read the caller's rememberUpdatedState-backed
 * geometry and framebuffer size fresh on every call, so a resize mid-
 * gesture updates coordinate mapping instead of being stuck with stale
 * values from when the gesture started.
 */
internal suspend fun PointerInputScope.x11PointerLoop(
    s: X11Settings,
    lockState: X11PointerLockState,
    viewModel: X11ViewModel,
    requestFocus: () -> Unit,
    fbX: (Float) -> Int,
    fbY: (Float) -> Int,
    inContent: (Float, Float) -> Boolean,
    pan: X11ViewportPanController,
    onHaptic: () -> Unit = {},
) {
    // Edge zone for auto-panning a cropped FILL picture in absolute modes.
    val edgePx = 20.dp.toPx()
    awaitPointerEventScope {
        // App-side slow double-click normalization. The guest decides what a
        // double-click is from the press timing; a deliberate, slightly slow
        // two-tap often falls outside Windows' ~500 ms window and only selects.
        // Remember the previous tap and, when the next one lands soon enough
        // and near the same spot, fire a second click immediately so the guest
        // sees two clicks back-to-back (click1 from the first tap, then
        // click2+click3 here) and registers a double-click.
        var lastTapUptime = 0L
        var lastTapFbX = -1
        var lastTapFbY = -1
        while (true) {
            val event = awaitPointerEvent()
            val change = event.changes.firstOrNull() ?: continue

            // Physical-mouse scroll wheel -> X wheel (buttons 4/5).
            if (event.type == PointerEventType.Scroll) {
                val dy = change.scrollDelta.y
                if (dy != 0f) {
                    viewModel.moveTo(fbX(change.position.x), fbY(change.position.y))
                    viewModel.scroll(up = dy < 0f, ticks = abs(dy).toInt().coerceAtLeast(1))
                }
                event.changes.forEach { it.consume() }
                continue
            }

            // Pointer left the surface (e.g. over an overlay): stop edge-panning.
            if (event.type == PointerEventType.Exit) {
                pan.clearEdge()
                continue
            }

            // Physical mouse -> absolute move + native buttons. Consuming
            // keeps right-click from falling through to Android Back (which
            // exited fullscreen) and sends it to X as button 3 instead.
            if (change.type == PointerType.Mouse) {
                var mask = 0
                if (event.buttons.isPrimaryPressed) mask = mask or VncClient.BTN_LEFT
                if (event.buttons.isSecondaryPressed) mask = mask or VncClient.BTN_RIGHT
                if (event.buttons.isTertiaryPressed) mask = mask or VncClient.BTN_MIDDLE
                viewModel.mouseUpdate(fbX(change.position.x), fbY(change.position.y), mask)
                // FILL crop: holding the mouse against an edge slides the
                // picture to reveal the cropped side (starting after a short
                // dwell in the Compose ticker, so a quick edge click still
                // clicks instead of panning).
                pan.setEdge(change.position.x, change.position.y, edgePx)
                event.changes.forEach { it.consume() }
                continue
            }

            // Touch -> finger-gesture state machine (one gesture).
            if (change.type != PointerType.Touch || !change.changedToDown()) continue
            requestFocus()
            change.consume()
            pan.clearEdge()
            // Pin the primary pointer by ID so finger-order changes don't
            // jump the cursor to a different finger.
            val primaryId: PointerId = change.id
            val sx = change.position.x
            val sy = change.position.y
            var lastX = sx
            var lastY = sy
            var moved = 0f
            var maxPointers = 1
            var multiStarted = false
            var scrollAcc = 0f
            var leftHeld = false

            // A new touch while drag-locked drops the lock and is then handled
            // as a normal gesture. The release lands at the CURRENT pointer
            // position — that is where the drag ends — and the touch below
            // still gets to be a tap/click or a fresh swipe. It used to be
            // drained as a no-op, so the drop tap did nothing and every
            // long-press drag was followed by "the screen needs a second tap
            // before it reacts".
            if (lockState.dragLocked) {
                viewModel.release(VncClient.BTN_LEFT)
                lockState.dragLocked = false
            }

            // DIRECT touch maps absolute screen coords to the framebuffer,
            // so a tap in the letterbox bars has no valid target: drain it
            // as a no-op rather than clamping to an edge click. (TRACKPAD is
            // relative: any start point is valid, so it's exempt.)
            if (s.touchMode == TouchMode.DIRECT && !inContent(sx, sy)) {
                drainUntilAllPointersUp()
                continue
            }

            if (s.touchMode == TouchMode.DIRECT) viewModel.moveTo(fbX(sx), fbY(sy))

            // Long-press (single finger, no move, ~500ms) => drag-lock.
            var outcome = GestureOutcome.MOVE
            val completed = withTimeoutOrNull(500L) {
                loop@ while (true) {
                    val e = awaitPointerEvent()
                    val pressed = e.changes.filter { it.pressed }
                    if (pressed.isEmpty()) { outcome = GestureOutcome.TAP; break@loop }
                    if (pressed.size >= 2) { maxPointers = 2; outcome = GestureOutcome.MULTI; break@loop }
                    val p = (pressed.firstOrNull { it.id == primaryId } ?: pressed.first()).position
                    // Generous slop while waiting for a possible second finger:
                    // 48f (~16dp) gives the second finger time to land even if the
                    // first wiggles, so a two-finger tap isn't misread as a drag
                    // (the old 16f ≈ 5dp made two-finger right-click flaky).
                    if (abs(p.x - sx) + abs(p.y - sy) > 48f) {
                        lastX = p.x
                        lastY = p.y
                        outcome = GestureOutcome.MOVE
                        e.changes.forEach { it.consume() }
                        break@loop
                    }
                    e.changes.forEach { it.consume() }
                }
            }
            if (completed == null) {
                lockState.dragLocked = true
                viewModel.press(VncClient.BTN_LEFT)
                leftHeld = true
                onHaptic()
            } else if (outcome == GestureOutcome.TAP) {
                val tapX = fbX(sx)
                val tapY = fbY(sy)
                val now = SystemClock.uptimeMillis()
                val gap = if (lastTapUptime == 0L) Long.MAX_VALUE else now - lastTapUptime
                val sameSpot = lastTapUptime != 0L &&
                    abs(tapX - lastTapFbX) <= DOUBLE_TAP_SLOP_PX &&
                    abs(tapY - lastTapFbY) <= DOUBLE_TAP_SLOP_PX
                val slowDouble = sameSpot && gap in NATURAL_DOUBLE_TAP_MS..SLOW_DOUBLE_TAP_MS
                viewModel.click(VncClient.BTN_LEFT)
                onHaptic()
                if (slowDouble) {
                    // The gap was too long for the guest to pair click1+click2,
                    // so fire click2+click3 back-to-back instead.
                    viewModel.click(VncClient.BTN_LEFT)
                }
                // A completed pair (natural or forced) resets the sequence, so
                // a third tap starts over instead of chaining into a triple.
                lastTapUptime = if (sameSpot && gap <= SLOW_DOUBLE_TAP_MS) 0L else now
                lastTapFbX = tapX
                lastTapFbY = tapY
                continue
            }

            try {
                while (true) {
                    val e = awaitPointerEvent()
                    val pressed = e.changes.filter { it.pressed }
                    maxPointers = maxOf(maxPointers, pressed.size)
                    if (pressed.isEmpty()) break
                    // Track the pinned primary pointer. If it lifted mid-gesture
                    // (e.g. one finger of a two-finger tap releases first), fall
                    // back to another finger but skip this frame and reset the
                    // baseline: the A→B switch delta would otherwise inflate
                    // `moved` (suppressing the two-finger right-click) and yank
                    // the cursor to the other finger (the reported "drift").
                    val pinned = pressed.firstOrNull { it.id == primaryId }
                    if (pinned == null) {
                        val f = pressed.first().position
                        lastX = f.x
                        lastY = f.y
                        e.changes.forEach { it.consume() }
                        continue
                    }
                    val p = pinned.position
                    val dx = p.x - lastX
                    val dy = p.y - lastY
                    moved += abs(dx) + abs(dy)
                    if (pressed.size >= 2) {
                        multiStarted = true
                        // Transitioning 1->2 fingers: release left if held
                        // so we don't send a left+scroll chord.
                        pan.clearEdge()
                        if (leftHeld) { viewModel.release(VncClient.BTN_LEFT); leftHeld = false }
                        // Two-finger gesture scrolls only (pinch-zoom removed: it
                        // re-rendered every step and stuttered). A two-finger tap
                        // still right-clicks via the `!pinching` check below.
                        scrollAcc += dy
                        while (abs(scrollAcc) >= 60f) {
                            viewModel.scroll(scrollAcc < 0, 1)
                            scrollAcc += if (scrollAcc < 0) 60f else -60f
                        }
                    } else if (!multiStarted) when (s.touchMode) {
                        // A two-finger gesture must not degrade into a single-
                        // finger cursor move once a finger lifts: that downgrade
                        // is the drift + spurious left-drag source. Consume the
                        // leftover finger as a no-op until all fingers are up.
                        TouchMode.DIRECT -> {
                            viewModel.moveTo(fbX(p.x), fbY(p.y))
                            pan.setEdge(p.x, p.y, edgePx)
                            if (!leftHeld) { viewModel.press(VncClient.BTN_LEFT); leftHeld = true }
                        }
                        TouchMode.TRACKPAD -> {
                            val accel = if (s.trackpadAccel) (1f + (abs(dx) + abs(dy)) * 0.01f) else 1f
                            val c = viewModel.cursor.value
                            viewModel.moveTo(
                                (c.x + dx * s.trackpadSensitivity * accel).toInt(),
                                (c.y + dy * s.trackpadSensitivity * accel).toInt(),
                            )
                            // FILL crop: pushing the guest cursor into a cropped
                            // edge pans the viewport so the cursor stays at the
                            // edge and the hidden part slides into view.
                            val nextCursor = viewModel.cursor.value
                            pan.followCursor(nextCursor.x, nextCursor.y)
                        }
                    }
                    lastX = p.x
                    lastY = p.y
                    e.changes.forEach { it.consume() }
                }
            } finally {
                // Release left button on cancellation (e.g. settings-change
                // restarts the pointerInput coroutine mid-drag).
                pan.clearEdge()
                if (leftHeld && !lockState.dragLocked) { viewModel.release(VncClient.BTN_LEFT); leftHeld = false }
            }

            if (maxPointers >= 2) {
                // Two-finger tap => right click. 60f (~20dp) total movement keeps
                // a tap forgiving while still letting a deliberate two-finger
                // scroll (more movement) fall through.
                if (moved < 60f) {
                    viewModel.click(VncClient.BTN_RIGHT)
                    onHaptic()
                }
            } else if (s.touchMode == TouchMode.TRACKPAD && !lockState.dragLocked && moved < 16f) {
                viewModel.click(VncClient.BTN_LEFT)
            }
            if (!lockState.dragLocked && leftHeld) { viewModel.release(VncClient.BTN_LEFT); leftHeld = false }
        }
    }
}
