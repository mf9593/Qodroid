package com.pxkf.qodroid.ui.screens.x11

import android.content.Context
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pxkf.qodroid.R
import com.pxkf.qodroid.x11.VncClient
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sign

/**
 * Floating mouse dock for the X11 viewer, modelled on PocketNT's Win-desktop MouseDock.
 *
 * The dock has a translucent dark rounded background; when the guest pointer moves near
 * it, the whole dock fades to see-through (same idea as Win desktop's nearPointer alpha)
 * so the picture underneath stays readable.  A grip moves it anywhere over the viewer
 * (position and folded state are remembered like Win desktop), a tap on the grip folds it
 * to a small mouse button, and a tap on that button expands it again.
 *
 * The controls match Win desktop: LEFT / wheel / RIGHT / keyboard. Pressing LEFT or RIGHT
 * and sliding moves the guest pointer while keeping that button held; sliding the wheel
 * scrolls (with the same hold-to-repeat acceleration as Win desktop), and tapping it is
 * the middle button.  The keyboard button opens Android's soft keyboard.
 */
private val DOCK_EXPANDED_WIDTH = 246.dp
private val DOCK_EXPANDED_HEIGHT = 60.dp
private val DOCK_FOLDED_SIZE = 44.dp

private val DockBack = Color(0xFF15161B).copy(alpha = 0.58f)
private val DockFill = Color(0xFF101014).copy(alpha = 0.24f)
private val DockWheelFill = Color(0xFF101014).copy(alpha = 0.36f)
private val DockActiveFill = Color(0xFF3B82F6).copy(alpha = 0.55f)
private val DockBorder = Color.White.copy(alpha = 0.28f)
private val DockActiveBorder = Color(0xFF60A5FA).copy(alpha = 0.85f)
private val DockInk = Color.White
private val DockRidge = Color.White.copy(alpha = 0.36f)
private const val DOCK_SEE_THROUGH_ALPHA = 0.25f

private class WheelRuntime {
    var active = false
    var scrolling = false
    var startY = 0f
    var curY = 0f
    var lastY = 0f
    var lastEventAt = 0L
    var lastMoveAt = 0L
    var velEma = 0f
    var accum = 0f
}

@Composable
internal fun X11MouseDock(
    viewModel: X11ViewModel,
    sensitivity: Float,
    acceleration: Boolean,
    haptic: Boolean,
    onKeyboard: () -> Unit,
    pointerPosition: State<Offset>,
) {
    val context = LocalContext.current
    val prefs = remember {
        context.getSharedPreferences("x11_mouse_dock", Context.MODE_PRIVATE)
    }
    var folded by remember { mutableStateOf(prefs.getBoolean("folded", false)) }
    var placeX by remember { mutableFloatStateOf(prefs.getFloat("x", 0.5f)) }
    var placeY by remember { mutableFloatStateOf(prefs.getFloat("y", 0.86f)) }
    fun save() {
        prefs.edit()
            .putBoolean("folded", folded)
            .putFloat("x", placeX)
            .putFloat("y", placeY)
            .apply()
    }

    val localDensity = LocalDensity.current
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val maxW = constraints.maxWidth.toFloat()
        val maxH = constraints.maxHeight.toFloat()
        val dockW = with(localDensity) {
            (if (folded) DOCK_FOLDED_SIZE else DOCK_EXPANDED_WIDTH).toPx()
        }
        val dockH = with(localDensity) {
            (if (folded) DOCK_FOLDED_SIZE else DOCK_EXPANDED_HEIGHT).toPx()
        }
        val roomX = (maxW - dockW).coerceAtLeast(0f)
        val roomY = (maxH - dockH).coerceAtLeast(0f)
        fun dragBy(dx: Float, dy: Float) {
            placeX = if (roomX <= 0f) 0f else (placeX + dx / roomX).coerceIn(0f, 1f)
            placeY = if (roomY <= 0f) 0f else (placeY + dy / roomY).coerceIn(0f, 1f)
        }
        val dockLeft = placeX * roomX
        val dockTop = placeY * roomY
        val marginPx = with(localDensity) { 24.dp.toPx() }
        val nearPointer by remember(
            pointerPosition, dockLeft, dockTop, dockW, dockH, marginPx,
        ) {
            derivedStateOf {
                val p = pointerPosition.value
                p.x >= dockLeft - marginPx && p.x <= dockLeft + dockW + marginPx &&
                    p.y >= dockTop - marginPx && p.y <= dockTop + dockH + marginPx
            }
        }
        val dockShape = RoundedCornerShape(22.dp)

        Box(
            modifier = Modifier
                .offset {
                    IntOffset(
                        (placeX * roomX).roundToInt(),
                        (placeY * roomY).roundToInt(),
                    )
                }
                .alpha(if (nearPointer) DOCK_SEE_THROUGH_ALPHA else 1f)
        ) {
            if (folded) {
                val desc = stringResource(R.string.x11_mouse_dock_expand)
                FoldedMouseButton(
                    description = desc,
                    roomX = roomX,
                    roomY = roomY,
                    onDrag = ::dragBy,
                    onDragEnd = ::save,
                    onToggle = {
                        folded = false
                        save()
                    },
                )
            } else {
                Row(
                    modifier = Modifier
                        .width(DOCK_EXPANDED_WIDTH)
                        .height(DOCK_EXPANDED_HEIGHT)
                        .clip(dockShape)
                        .background(DockBack)
                        .border(1.dp, DockBorder, dockShape),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DockGrip(
                        modifier = Modifier
                            .width(40.dp)
                            .height(DOCK_EXPANDED_HEIGHT),
                        roomX = roomX,
                        roomY = roomY,
                        onDrag = ::dragBy,
                        onDragEnd = ::save,
                        onToggle = {
                            folded = true
                            save()
                        },
                    )
                    DockMouseButton(
                        bit = VncClient.BTN_LEFT,
                        label = stringResource(R.string.x11_mouse_left_short),
                        description = stringResource(R.string.x11_mouse_left),
                        viewModel = viewModel,
                        sensitivity = sensitivity,
                        acceleration = acceleration,
                        haptic = haptic,
                        modifier = Modifier
                            .width(59.dp)
                            .height(44.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    DockWheel(
                        viewModel = viewModel,
                        haptic = haptic,
                        modifier = Modifier
                            .width(26.dp)
                            .height(44.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    DockMouseButton(
                        bit = VncClient.BTN_RIGHT,
                        label = stringResource(R.string.x11_mouse_right_short),
                        description = stringResource(R.string.x11_mouse_right),
                        viewModel = viewModel,
                        sensitivity = sensitivity,
                        acceleration = acceleration,
                        haptic = haptic,
                        modifier = Modifier
                            .width(59.dp)
                            .height(44.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    DockKeyButton(
                        description = stringResource(R.string.keyboard),
                        haptic = haptic,
                        onKeyboard = onKeyboard,
                        modifier = Modifier
                            .width(36.dp)
                            .height(44.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                }
            }
        }
    }
}

@Composable
private fun DockMouseButton(
    bit: Int,
    label: String,
    description: String,
    viewModel: X11ViewModel,
    sensitivity: Float,
    acceleration: Boolean,
    haptic: Boolean,
    modifier: Modifier = Modifier,
) {
    val view = LocalView.current
    var pressed by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(18.dp)
    val gesture = Modifier.pointerInput(viewModel, sensitivity, acceleration, haptic) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            pressed = true
            if (haptic) view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            viewModel.press(bit)
            var last = down.position
            try {
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) break
                    val delta = change.position - last
                    last = change.position
                    if (delta.x != 0f || delta.y != 0f) {
                        val c = viewModel.cursor.value
                        val accel = if (acceleration) {
                            1f + (abs(delta.x) + abs(delta.y)) * 0.01f
                        } else {
                            1f
                        }
                        viewModel.moveTo(
                            (c.x + delta.x * sensitivity * accel).roundToInt(),
                            (c.y + delta.y * sensitivity * accel).roundToInt(),
                        )
                    }
                    change.consume()
                }
            } finally {
                viewModel.release(bit)
                pressed = false
            }
        }
    }
    Box(
        modifier = modifier
            .clip(shape)
            .background(if (pressed) DockActiveFill else DockFill)
            .border(1.dp, if (pressed) DockActiveBorder else DockBorder, shape)
            .then(gesture)
            .semantics {
                role = Role.Button
                contentDescription = description
                onClick(label = description) {
                    viewModel.click(bit)
                    true
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = DockInk,
            fontSize = 13.sp,
            maxLines = 1,
        )
    }
}

@Composable
private fun DockWheel(
    viewModel: X11ViewModel,
    haptic: Boolean,
    modifier: Modifier = Modifier,
) {
    val view = LocalView.current
    val localDensity = LocalDensity.current
    val wheelDescription = stringResource(R.string.x11_mouse_wheel)
    val tickPx = with(localDensity) { 20.dp.toPx() }
    val dragThresholdPx = with(localDensity) { 4.dp.toPx() }
    val wheel = remember { WheelRuntime() }
    var active by remember { mutableStateOf(false) }
    var scrolling by remember { mutableStateOf(false) }
    var ridgeOffset by remember { mutableFloatStateOf(0f) }

    fun emitWheel(dyPx: Float) {
        wheel.accum += dyPx
        while (abs(wheel.accum) >= tickPx) {
            val dir = if (wheel.accum > 0f) 1f else -1f
            viewModel.scroll(up = wheel.accum < 0f, ticks = 1)
            wheel.accum -= dir * tickPx
        }
        ridgeOffset += dyPx
    }

    LaunchedEffect(scrolling) {
        if (!scrolling) return@LaunchedEffect
        var lastTick = SystemClock.uptimeMillis()
        while (isActive) {
            delay(16)
            val now = SystemClock.uptimeMillis()
            val dt = (now - lastTick).coerceIn(0L, 50L) / 1000f
            lastTick = now
            if (!wheel.active || !wheel.scrolling) continue
            val offsetDp = (wheel.curY - wheel.startY) / localDensity.density
            val absOffset = abs(offsetDp) * (if (offsetDp > 0f) 1.35f else 1f)
            if (absOffset >= 20f && now - wheel.lastMoveAt >= 280L && dt > 0f) {
                val excess = minOf(48f, absOffset - 20f)
                val speed = 110f + excess * 9f
                val stepDp = sign(offsetDp) * speed * dt
                emitWheel(stepDp * localDensity.density)
            }
        }
    }

    Box(
        modifier = modifier
            .semantics {
                role = Role.Button
                contentDescription = wheelDescription
                onClick(label = wheelDescription) {
                    viewModel.click(VncClient.BTN_MIDDLE)
                    true
                }
            }
            .pointerInput(viewModel, tickPx, dragThresholdPx) {
                val density = this.density
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val now0 = SystemClock.uptimeMillis()
                    wheel.active = true
                    wheel.scrolling = false
                    wheel.accum = 0f
                    wheel.velEma = 0f
                    wheel.startY = down.position.y
                    wheel.curY = down.position.y
                    wheel.lastY = down.position.y
                    wheel.lastEventAt = now0
                    wheel.lastMoveAt = now0
                    active = true
                    if (haptic) view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    var tap = true
                    var completed = false
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                completed = true
                                break
                            }
                            val y = change.position.y
                            wheel.curY = y
                            val dy = y - wheel.lastY
                            val now = SystemClock.uptimeMillis()
                            if (!wheel.scrolling && abs(y - wheel.startY) >= dragThresholdPx) {
                                wheel.scrolling = true
                                tap = false
                                scrolling = true
                            }
                            if (wheel.scrolling) {
                                val gap = now - wheel.lastEventAt
                                wheel.lastEventAt = now
                                if (gap > 90L) wheel.velEma = 0f
                                if (abs(dy) >= 0.5f) {
                                    wheel.lastMoveAt = now
                                    val dt = gap.coerceIn(4L, 80L).toFloat()
                                    val inst = abs(dy) / density / dt
                                    wheel.velEma = if (wheel.velEma > 0f) {
                                        wheel.velEma * 0.6f + inst * 0.4f
                                    } else {
                                        inst
                                    }
                                }
                                wheel.lastY = y
                                val gain = if (dy > 0f) 1.45f else 1f
                                emitWheel(dy * 2.2f * gain * wheelAccel(wheel.velEma))
                            }
                            change.consume()
                        }
                    } finally {
                        wheel.active = false
                        wheel.scrolling = false
                        active = false
                        scrolling = false
                    }
                    if (completed && tap) viewModel.click(VncClient.BTN_MIDDLE)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val r = w / 2f
            drawRoundRect(
                color = if (active) DockActiveFill else DockWheelFill,
                cornerRadius = CornerRadius(r, r),
            )
            drawRoundRect(
                color = if (active) DockActiveBorder else DockBorder,
                cornerRadius = CornerRadius(r, r),
                style = Stroke(width = 1.dp.toPx()),
            )
            val clip = Path().apply {
                addRoundRect(RoundRect(Rect(0f, 0f, w, h), CornerRadius(r, r)))
            }
            clipPath(clip) {
                val step = 6.dp.toPx()
                val span = 24.dp.toPx()
                val start = ((ridgeOffset % span) + span) % span - span
                val stroke = 1.2.dp.toPx()
                val inset = 4.dp.toPx()
                var y = start
                while (y < h) {
                    drawLine(
                        color = DockRidge,
                        start = Offset(inset, y),
                        end = Offset(w - inset, y),
                        strokeWidth = stroke,
                    )
                    y += step
                }
            }
        }
    }
}

@Composable
private fun DockKeyButton(
    description: String,
    haptic: Boolean,
    onKeyboard: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val view = LocalView.current
    val currentOnKeyboard by rememberUpdatedState(onKeyboard)
    var pressed by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(18.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(if (pressed) DockActiveFill else DockFill)
            .border(1.dp, if (pressed) DockActiveBorder else DockBorder, shape)
            .pointerInput(haptic) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    pressed = true
                    if (haptic) view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    val up = waitForUpOrCancellation()
                    pressed = false
                    if (up != null) currentOnKeyboard()
                }
            }
            .semantics {
                role = Role.Button
                contentDescription = description
                onClick(label = description) {
                    onKeyboard()
                    true
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cx = size.width / 2f
            val cy = size.height / 2f
            val w = 10.dp.toPx()
            val h = 7.dp.toPx()
            val stroke = 1.6.dp.toPx()
            drawRoundRect(
                color = DockInk,
                topLeft = Offset(cx - w, cy - h),
                size = Size(w * 2f, h * 2f),
                cornerRadius = CornerRadius(2.5.dp.toPx(), 2.5.dp.toPx()),
                style = Stroke(width = stroke),
            )
            drawLine(
                color = DockInk,
                start = Offset(cx - 4.dp.toPx(), cy + 3.dp.toPx()),
                end = Offset(cx + 4.dp.toPx(), cy + 3.dp.toPx()),
                strokeWidth = stroke,
            )
            val dot = 0.9.dp.toPx()
            for (row in 0..1) {
                for (i in -1..1) {
                    drawCircle(
                        color = DockInk,
                        radius = dot,
                        center = Offset(
                            cx + 5.dp.toPx() * i,
                            cy - 3.5.dp.toPx() + 3.2.dp.toPx() * row,
                        ),
                    )
                }
            }
        }
    }
}

@Composable
private fun DockGrip(
    modifier: Modifier = Modifier,
    roomX: Float,
    roomY: Float,
    onDrag: (Float, Float) -> Unit,
    onDragEnd: () -> Unit,
    onToggle: () -> Unit,
) {
    var dragging by remember { mutableStateOf(false) }
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val density = LocalDensity.current
    val slop = with(density) { 6.dp.toPx() }
    val description = stringResource(R.string.x11_mouse_dock_drag)
    Box(
        modifier = modifier
            .onGloballyPositioned { coordinates = it }
            .pointerInput(roomX, roomY, slop) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    // Use root coordinates: the dock moves under the finger while
                    // dragging, so local (change.position) deltas would feed the
                    // node's own movement back into the drag and cause jitter/ghosting.
                    val start = coordinates?.localToRoot(down.position) ?: down.position
                    var last = start
                    var moved = false
                    var completed = false
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                completed = true
                                break
                            }
                            val now = coordinates?.localToRoot(change.position) ?: change.position
                            val delta = now - last
                            last = now
                            if (!moved && hypot(
                                    now.x - start.x,
                                    now.y - start.y,
                                ) >= slop
                            ) {
                                moved = true
                                dragging = true
                            }
                            if (moved) {
                                onDrag(delta.x, delta.y)
                                change.consume()
                            }
                        }
                    } finally {
                        dragging = false
                    }
                    if (completed) {
                        if (moved) onDragEnd() else onToggle()
                    }
                }
            }
            .semantics {
                role = Role.Button
                contentDescription = description
                onClick(label = description) {
                    onToggle()
                    true
                }
            },
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cx = size.width / 2f
            val cy = 23.dp.toPx()
            val radius = 13.dp.toPx()
            drawCircle(
                color = if (dragging) Color(0xFF60A5FA) else DockWheelFill,
                radius = radius,
                center = Offset(cx, cy),
            )
            drawCircle(
                color = if (dragging) DockActiveBorder else DockBorder,
                radius = radius,
                center = Offset(cx, cy),
                style = Stroke(width = 1.dp.toPx()),
            )
            val arm = 4.5.dp.toPx()
            val stroke = 2.4.dp.toPx()
            drawLine(
                color = DockInk,
                start = Offset(cx - arm, cy - arm / 2f),
                end = Offset(cx, cy + arm / 2f),
                strokeWidth = stroke,
                cap = StrokeCap.Round,
            )
            drawLine(
                color = DockInk,
                start = Offset(cx, cy + arm / 2f),
                end = Offset(cx + arm, cy - arm / 2f),
                strokeWidth = stroke,
                cap = StrokeCap.Round,
            )
            val dotY = 47.dp.toPx()
            val dotStep = 7.dp.toPx()
            val dotR = 2.dp.toPx()
            for (i in -1..1) {
                drawCircle(
                    color = DockInk.copy(alpha = 0.9f),
                    radius = dotR,
                    center = Offset(cx + dotStep * i, dotY),
                )
            }
        }
    }
}

@Composable
private fun FoldedMouseButton(
    description: String,
    roomX: Float,
    roomY: Float,
    onDrag: (Float, Float) -> Unit,
    onDragEnd: () -> Unit,
    onToggle: () -> Unit,
) {
    var dragging by remember { mutableStateOf(false) }
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val density = LocalDensity.current
    val slop = with(density) { 6.dp.toPx() }
    Box(
        modifier = Modifier
            .size(DOCK_FOLDED_SIZE)
            .onGloballyPositioned { coordinates = it }
            .pointerInput(roomX, roomY, slop) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val start = coordinates?.localToRoot(down.position) ?: down.position
                    var last = start
                    var moved = false
                    var completed = false
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                completed = true
                                break
                            }
                            val now = coordinates?.localToRoot(change.position) ?: change.position
                            val delta = now - last
                            last = now
                            if (!moved && hypot(
                                    now.x - start.x,
                                    now.y - start.y,
                                ) >= slop
                            ) {
                                moved = true
                                dragging = true
                            }
                            if (moved) {
                                onDrag(delta.x, delta.y)
                                change.consume()
                            }
                        }
                    } finally {
                        dragging = false
                    }
                    if (completed) {
                        if (moved) onDragEnd() else onToggle()
                    }
                }
            }
            .semantics {
                role = Role.Button
                contentDescription = description
                onClick(label = description) {
                    onToggle()
                    true
                }
            },
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val round = 22.dp.toPx()
            drawRoundRect(
                color = DockBack,
                cornerRadius = CornerRadius(round, round),
            )
            drawRoundRect(
                color = if (dragging) DockActiveBorder else DockBorder,
                cornerRadius = CornerRadius(round, round),
                style = Stroke(width = 1.dp.toPx()),
            )
            val cx = w / 2f
            val cy = h / 2f
            val mw = 7.dp.toPx()
            val mh = 11.dp.toPx()
            val stroke = 2.dp.toPx()
            drawRoundRect(
                color = DockInk,
                topLeft = Offset(cx - mw, cy - mh),
                size = Size(mw * 2f, mh * 2f),
                cornerRadius = CornerRadius(mw, mw),
                style = Stroke(width = stroke),
            )
            drawLine(
                color = DockInk,
                start = Offset(cx, cy - 6.dp.toPx()),
                end = Offset(cx, cy - 2.dp.toPx()),
                strokeWidth = stroke,
            )
        }
    }
}

private fun wheelAccel(speedDpPerMs: Float): Float {
    val t = ((speedDpPerMs - 0.18f) / 1.32f).coerceIn(0f, 1f)
    val smooth = t * t * (3f - 2f * t)
    return 1f + 1.4f * smooth
}
