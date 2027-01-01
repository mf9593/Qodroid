/*
 * Qodroid - Rootless Podman for Android
 * Copyright (C) 2024-2026 Podroid contributors
 *
 * Compose-side holder for the FILL viewport pan offset and edge-pan direction.
 * Lives across pointer events during a gesture (and recompositions while the
 * pan changes) but is recreated whenever the base geometry changes, so a
 * resolution / rotation / aspect change snaps back to the default placement.
 */
package com.pxkf.qodroid.ui.screens.x11

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.pxkf.qodroid.x11.DisplayAspect
import com.pxkf.qodroid.x11.PanLimits
import com.pxkf.qodroid.x11.PanOffset
import com.pxkf.qodroid.x11.RenderGeom
import com.pxkf.qodroid.x11.RenderGeometry
import com.pxkf.qodroid.x11.ViewportPan

internal class X11ViewportPanController(
    val viewW: Int,
    val viewH: Int,
    val fbW: Int,
    val fbH: Int,
    val aspect: DisplayAspect,
    baseGeom: RenderGeom,
) {
    val limits: PanLimits = ViewportPan.limits(baseGeom, viewW, viewH)
    val isPannable: Boolean get() = limits.pannableX || limits.pannableY

    var pan: PanOffset by mutableStateOf(PanOffset.ZERO)
        private set

    /** Edge-pan direction (+1/-1 per axis, 0 = idle). */
    var edgeDir: PanOffset by mutableStateOf(PanOffset.ZERO)
        private set

    fun setEdge(x: Float, y: Float, edgePx: Float) {
        if (!isPannable) return
        val d = ViewportPan.edgeDirection(pan, limits, x, y, viewW, viewH, edgePx)
        if (d != edgeDir) edgeDir = d
    }

    fun clearEdge() {
        if (edgeDir != PanOffset.ZERO) edgeDir = PanOffset.ZERO
    }

    /** Returns true if the pan actually changed (i.e. not already at the bound). */
    fun panBy(dx: Int, dy: Int): Boolean {
        val next = ViewportPan.panBy(pan, limits, dx, dy)
        if (next == pan) return false
        pan = next
        return true
    }

    fun followCursor(cursorX: Int, cursorY: Int) {
        if (!isPannable) return
        val geom = RenderGeometry.compute(
            viewW = viewW,
            viewH = viewH,
            fbW = fbW,
            fbH = fbH,
            aspect = aspect,
            panX = pan.x,
            panY = pan.y,
        )
        val next = ViewportPan.followCursor(
            pan = pan,
            limits = limits,
            geom = geom,
            fbW = fbW,
            fbH = fbH,
            cursorX = cursorX,
            cursorY = cursorY,
            viewW = viewW,
            viewH = viewH,
        )
        if (next != pan) pan = next
    }
}
