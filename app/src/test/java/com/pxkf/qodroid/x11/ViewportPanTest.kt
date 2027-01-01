/*
 * Qodroid - Rootless Podman for Android
 * Copyright (C) 2024-2026 Podroid contributors
 *
 * Pure panning arithmetic for DisplayAspect.FILL: bounds, edge direction and
 * cursor-follow panning.
 */
package com.pxkf.qodroid.x11

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewportPanTest {

    @Test
    fun `fill base is unchanged and exposes horizontal overflow on a portrait view`() {
        val base = RenderGeometry.compute(1080, 1920, 1280, 720, aspect = DisplayAspect.FILL)
        assertEquals(0, base.bufDstY)
        assertEquals(1920, base.bufDstH)
        assertTrue(base.bufDstW > base.bufW)
        assertTrue(base.bufDstX < 0)

        val limits = ViewportPan.limits(base, 1080, 1920)
        assertTrue(limits.pannableX)
        assertFalse(limits.pannableY)
        assertTrue(limits.minX < 0)
        assertTrue(limits.maxX > 0)
    }

    @Test
    fun `panning to each horizontal limit aligns the picture edge with the view edge`() {
        val vw = 1080; val vh = 1920
        val base = RenderGeometry.compute(vw, vh, 1280, 720, aspect = DisplayAspect.FILL)
        val limits = ViewportPan.limits(base, vw, vh)

        val left = RenderGeometry.compute(vw, vh, 1280, 720, aspect = DisplayAspect.FILL, panX = limits.maxX)
        assertTrue("left edge visible, dstX=${left.dstX}", left.dstX in 0..1)

        val right = RenderGeometry.compute(vw, vh, 1280, 720, aspect = DisplayAspect.FILL, panX = limits.minX)
        val rightEdge = right.dstX + right.dstW
        assertTrue("right edge visible, right=$rightEdge", rightEdge in (vw - 1)..(vw + 1))

        // Past the limit clamps to the same geometry (no empty space pan).
        val over = RenderGeometry.compute(vw, vh, 1280, 720, aspect = DisplayAspect.FILL, panX = limits.minX - 500)
        assertEquals(right, over)
    }

    @Test
    fun `panning vertically reaches the bottom edge and clamps the top`() {
        val vw = 2400; val vh = 1080
        val base = RenderGeometry.compute(vw, vh, 1280, 720, aspect = DisplayAspect.FILL)
        assertEquals(0, base.bufDstY)
        assertTrue(base.bufDstH > base.bufH)
        val limits = ViewportPan.limits(base, vw, vh)
        assertFalse(limits.pannableX)
        assertTrue(limits.pannableY)
        assertEquals(0, limits.maxY)

        val bottom = RenderGeometry.compute(vw, vh, 1280, 720, aspect = DisplayAspect.FILL, panY = limits.minY)
        val bottomEdge = bottom.dstY + bottom.dstH
        assertTrue("bottom edge visible, bottom=$bottomEdge", bottomEdge in (vh - 1)..(vh + 1))

        val clampedTop = RenderGeometry.compute(vw, vh, 1280, 720, aspect = DisplayAspect.FILL, panY = 500)
        assertEquals(base.bufDstY, clampedTop.bufDstY)
    }

    @Test
    fun `edge direction only points toward sides that still have hidden content`() {
        val vw = 1080; val vh = 1920
        val base = RenderGeometry.compute(vw, vh, 1280, 720, aspect = DisplayAspect.FILL)
        val limits = ViewportPan.limits(base, vw, vh)
        val midY = vh / 2f

        assertEquals(PanOffset(1, 0), ViewportPan.edgeDirection(PanOffset.ZERO, limits, 1f, midY, vw, vh, 20f))
        assertEquals(PanOffset(-1, 0), ViewportPan.edgeDirection(PanOffset.ZERO, limits, vw - 1f, midY, vw, vh, 20f))
        assertEquals(PanOffset.ZERO, ViewportPan.edgeDirection(PanOffset.ZERO, limits, vw / 2f, midY, vw, vh, 20f))

        // At the rightmost pan the right side has no hidden content left.
        val atRight = PanOffset(limits.minX, 0)
        assertEquals(0, ViewportPan.edgeDirection(atRight, limits, vw - 1f, midY, vw, vh, 20f).x)
        assertEquals(1, ViewportPan.edgeDirection(atRight, limits, 1f, midY, vw, vh, 20f).x)
    }

    @Test
    fun `followCursor pans just enough to bring the cursor back to the visible edge`() {
        val vw = 1080; val vh = 1920
        val base = RenderGeometry.compute(vw, vh, 1280, 720, aspect = DisplayAspect.FILL)
        val limits = ViewportPan.limits(base, vw, vh)

        // Cursor at the centre is already visible: no pan.
        assertEquals(
            PanOffset.ZERO,
            ViewportPan.followCursor(PanOffset.ZERO, limits, base, 1280, 720, 640, 360, vw, vh),
        )

        // Cursor pushed to the cropped right side: pan content left so it sits
        // on the right edge, then verify mapped position stays in the view.
        val next = ViewportPan.followCursor(PanOffset.ZERO, limits, base, 1280, 720, 900, 360, vw, vh)
        assertTrue("expected a leftward pan, got $next", next.x < 0)
        assertTrue(next.x >= limits.minX)
        val g2 = RenderGeometry.compute(vw, vh, 1280, 720, aspect = DisplayAspect.FILL, panX = next.x)
        val mappedX = g2.dstX + (900f / 1280f) * g2.dstW
        assertTrue("cursor should land on edge, mapped=$mappedX", mappedX in (vw - 2f)..(vw + 1f))
    }

    @Test
    fun `non-fill aspects have no pan range`() {
        val auto = RenderGeometry.compute(1080, 1920, 1280, 720, aspect = DisplayAspect.AUTO)
        assertEquals(PanLimits(0, 0, 0, 0), ViewportPan.limits(auto, 1080, 1920))
        val stretch = RenderGeometry.compute(1080, 1920, 1280, 720, aspect = DisplayAspect.STRETCH)
        assertEquals(PanLimits(0, 0, 0, 0), ViewportPan.limits(stretch, 1080, 1920))
        assertEquals(
            PanOffset.ZERO,
            ViewportPan.edgeDirection(PanOffset.ZERO, PanLimits(0, 0, 0, 0), 1f, 1f, 1080, 1920, 20f),
        )
    }

    @Test
    fun `panBy clamps to the picture bounds`() {
        val limits = PanLimits(minX = -100, maxX = 100, minY = -50, maxY = 0)
        assertEquals(PanOffset(100, 0), ViewportPan.panBy(PanOffset.ZERO, limits, 500, 500))
        assertEquals(PanOffset(-100, -50), ViewportPan.panBy(PanOffset.ZERO, limits, -500, -500))
        assertEquals(PanOffset(-90, -50), ViewportPan.panBy(PanOffset(-90, -50), limits, 0, 0))
    }
}
