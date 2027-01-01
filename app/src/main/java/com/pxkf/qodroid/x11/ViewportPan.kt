/*
 * Qodroid - Rootless Podman for Android
 * Copyright (C) 2024-2026 Podroid contributors
 *
 * Pure panning arithmetic for DisplayAspect.FILL: the cover-scaled picture is
 * larger than the view, so the user can slide it to inspect the cropped edges.
 * Offsets are in VIEW px relative to the default FILL placement (centred
 * horizontally, top-aligned vertically). Pure Kotlin, unit-testable on the JVM.
 */
package com.pxkf.qodroid.x11

import kotlin.math.ceil

/** Allowed pan range in view px relative to the default FILL placement. */
data class PanLimits(val minX: Int, val maxX: Int, val minY: Int, val maxY: Int) {
    val pannableX: Boolean get() = minX < maxX
    val pannableY: Boolean get() = minY < maxY
}

/** Pan offset in view px; also used for edge-pan direction (-1 / 0 / +1). */
data class PanOffset(val x: Int, val y: Int) {
    companion object { val ZERO = PanOffset(0, 0) }
}

object ViewportPan {

    /**
     * Pan range derived from the default (pan = 0) geometry. Only FILL has a
     * cover rect bigger than the view; AUTO/STRETCH get an immovable 0..0 range.
     * The range lets either edge of the picture align with the matching view
     * edge, and never further.
     */
    fun limits(base: RenderGeom, viewW: Int, viewH: Int): PanLimits {
        val vw = viewW.coerceAtLeast(1)
        val vh = viewH.coerceAtLeast(1)
        val minX: Int
        val maxX: Int
        if (base.dstW > vw) {
            // content left in [vw - dstW, 0], expressed relative to base.dstX
            minX = (vw - base.dstW) - base.dstX
            maxX = -base.dstX
        } else {
            minX = 0; maxX = 0
        }
        val minY: Int
        val maxY: Int
        if (base.dstH > vh) {
            minY = (vh - base.dstH) - base.dstY
            maxY = -base.dstY
        } else {
            minY = 0; maxY = 0
        }
        return PanLimits(
            minX = minOf(minX, maxX),
            maxX = maxOf(minX, maxX),
            minY = minOf(minY, maxY),
            maxY = maxOf(minY, maxY),
        )
    }

    fun clamp(pan: PanOffset, limits: PanLimits): PanOffset = PanOffset(
        pan.x.coerceIn(limits.minX, limits.maxX),
        pan.y.coerceIn(limits.minY, limits.maxY),
    )

    fun panBy(pan: PanOffset, limits: PanLimits, dx: Int, dy: Int): PanOffset =
        clamp(PanOffset(pan.x + dx, pan.y + dy), limits)

    /**
     * Direction to shift the picture when the pointer is held against a view
     * edge in absolute mode (mouse / direct touch): +1 moves the picture
     * right/down (reveals the left/top crop), -1 moves it left/up (reveals the
     * right/bottom crop). Zero on an axis with nothing left to reveal.
     */
    fun edgeDirection(
        pan: PanOffset,
        limits: PanLimits,
        x: Float,
        y: Float,
        viewW: Int,
        viewH: Int,
        edgePx: Float,
    ): PanOffset {
        val vw = viewW.coerceAtLeast(1)
        val vh = viewH.coerceAtLeast(1)
        val dx = when {
            x <= edgePx && pan.x < limits.maxX -> 1
            x >= vw - edgePx && pan.x > limits.minX -> -1
            else -> 0
        }
        val dy = when {
            y <= edgePx && pan.y < limits.maxY -> 1
            y >= vh - edgePx && pan.y > limits.minY -> -1
            else -> 0
        }
        return PanOffset(dx, dy)
    }

    /**
     * Trackpad/mouse-cursor edge push: if the guest cursor maps outside the
     * visible view (into the cropped part), pan the viewport just enough to put
     * it on the edge, clamped to the picture bounds. This lets pushing the
     * cursor against the edge slide the page without a separate pan gesture.
     */
    fun followCursor(
        pan: PanOffset,
        limits: PanLimits,
        geom: RenderGeom,
        fbW: Int,
        fbH: Int,
        cursorX: Int,
        cursorY: Int,
        viewW: Int,
        viewH: Int,
    ): PanOffset {
        if (!limits.pannableX && !limits.pannableY) return pan
        val fw = fbW.coerceAtLeast(1).toFloat()
        val fh = fbH.coerceAtLeast(1).toFloat()
        val mappedX = geom.dstX + (cursorX / fw) * geom.dstW
        val mappedY = geom.dstY + (cursorY / fh) * geom.dstH
        var nx = pan.x
        var ny = pan.y
        if (mappedX > viewW) nx -= ceil(mappedX - viewW).toInt()
        else if (mappedX < 0f) nx += ceil(-mappedX).toInt()
        if (mappedY > viewH) ny -= ceil(mappedY - viewH).toInt()
        else if (mappedY < 0f) ny += ceil(-mappedY).toInt()
        return clamp(PanOffset(nx, ny), limits)
    }
}
