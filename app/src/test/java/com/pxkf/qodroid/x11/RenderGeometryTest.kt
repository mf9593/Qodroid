/*
 * Qodroid - Rootless Podman for Android
 * Copyright (C) 2024-2026 Podroid contributors
 */
package com.pxkf.qodroid.x11

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RenderGeometryTest {

    @Test fun `exact fit uses the whole view and buffer`() {
        val g = RenderGeometry.compute(viewW = 1280, viewH = 720, fbW = 1280, fbH = 720)

        assertEquals(0, g.dstX); assertEquals(0, g.dstY)
        assertEquals(1280, g.dstW); assertEquals(720, g.dstH)
        assertEquals(1280, g.bufW); assertEquals(720, g.bufH)
        assertEquals(0, g.bufDstX); assertEquals(0, g.bufDstY)
        assertEquals(1280, g.bufDstW); assertEquals(720, g.bufDstH)
    }

    @Test fun `landscape framebuffer in a portrait view is a full-width top band`() {
        val g = RenderGeometry.compute(viewW = 1080, viewH = 1920, fbW = 1280, fbH = 720)

        // Buffer is the view's size, so the compositor's stretch does not distort.
        assertEquals(1080, g.bufW); assertEquals(1920, g.bufH)
        // Band is full width and pinned to the top, empty space below.
        assertEquals(0, g.bufDstX); assertEquals(0, g.bufDstY)
        assertEquals(1080, g.bufDstW)
        assertEquals(Math.round(1080.0 * 720 / 1280).toInt(), g.bufDstH)
        // dst mirrors the same rect in view space.
        assertEquals(0, g.dstX); assertEquals(0, g.dstY)
        assertEquals(1080, g.dstW); assertEquals(g.bufDstH, g.dstH)
    }

    @Test fun `portrait framebuffer in a landscape view is full height and centred`() {
        val g = RenderGeometry.compute(viewW = 1920, viewH = 1080, fbW = 720, fbH = 1280)

        assertEquals(1920, g.bufW); assertEquals(1080, g.bufH)
        assertEquals(0, g.bufDstY)
        assertTrue("expected bufDstX > 0", g.bufDstX > 0)
        assertEquals(1080, g.bufDstH)
        assertEquals(Math.round(1080.0 * 720 / 1280).toInt(), g.bufDstW)
        // Left/right bars mirror each other.
        assertEquals(g.bufDstX, g.bufW - g.bufDstX - g.bufDstW)
    }

    @Test fun `clamping at maxBuffer keeps the buffer inside the cap`() {
        val g = RenderGeometry.compute(viewW = 3000, viewH = 4000, fbW = 1280, fbH = 720, maxBuffer = 2048)

        assertTrue(g.bufW <= 2048)
        assertTrue(g.bufH <= 2048)
        assertTrue(g.bufDstX + g.bufDstW <= g.bufW)
        assertTrue(g.bufDstY + g.bufDstH <= g.bufH)
    }

    @Test fun `degenerate zero and negative inputs never crash and stay at least 1x1`() {
        val cases = listOf(
            RenderGeometry.compute(0, 0, 0, 0),
            RenderGeometry.compute(-5, -5, -5, -5),
            RenderGeometry.compute(100, 100, 0, 0),
            RenderGeometry.compute(0, 0, 100, 100),
        )
        for (g in cases) {
            assertTrue(g.dstW >= 1); assertTrue(g.dstH >= 1)
            assertTrue(g.bufW >= 1); assertTrue(g.bufH >= 1)
            assertTrue(g.bufDstW >= 1); assertTrue(g.bufDstH >= 1)
        }
    }

    @Test fun `non-fill aspects are always top-pinned`() {
        val cases = listOf(
            RenderGeometry.compute(1080, 1920, 1280, 720),
            RenderGeometry.compute(1920, 1080, 1280, 720),
            RenderGeometry.compute(1080, 1920, 1080, 1920),
        )
        for (g in cases) assertEquals("bufDstY must be 0", 0, g.bufDstY)
    }

    @Test fun `fill covers the whole buffer keeping the framebuffer ratio`() {
        val g = RenderGeometry.compute(1080, 1920, 1280, 720, aspect = DisplayAspect.FILL)

        // Cover: at least the full buffer in both directions, same ratio as fb.
        assertTrue(g.bufDstW >= g.bufW)
        assertTrue(g.bufDstH >= g.bufH)
        assertTrue(Math.abs(g.bufDstW.toDouble() / g.bufDstH - 1280.0 / 720) < 0.02)
        assertTrue(g.bufDstX <= 0)
        assertTrue(g.bufDstY <= 0)
        // View rect mirrors it (cover crop extends past the view too).
        assertTrue(g.dstW >= 1080)
        assertTrue(g.dstH >= 1920)
    }

    @Test fun `fill with a portrait framebuffer in a landscape view also covers`() {
        val g = RenderGeometry.compute(1920, 1080, 720, 1280, aspect = DisplayAspect.FILL)

        assertTrue(g.bufDstW >= g.bufW)
        assertTrue(g.bufDstH >= g.bufH)
        assertTrue(g.bufDstY <= 0)
        assertTrue(Math.abs(g.bufDstW.toDouble() / g.bufDstH - 720.0 / 1280) < 0.02)
    }

    @Test fun `stretch fills the whole buffer and view ignoring the guest ratio`() {
        val g = RenderGeometry.compute(1156, 2510, 720, 1280, aspect = DisplayAspect.STRETCH)

        // Exactly the view's size, no bars, no crop, no ratio preservation.
        assertEquals(0, g.bufDstX); assertEquals(0, g.bufDstY)
        assertEquals(g.bufW, g.bufDstW); assertEquals(g.bufH, g.bufDstH)
        assertEquals(0, g.dstX); assertEquals(0, g.dstY)
        assertEquals(1156, g.dstW); assertEquals(2510, g.dstH)
    }

    @Test fun `brute-force sweep keeps the rects inside their containers`() {
        val fbSizes = listOf(
            1920 to 1080,
            1280 to 720,
            306 to 312,
            1080 to 1920,
        )
        val maxBuffer = RenderGeometry.DEFAULT_MAX_BUFFER

        for ((fbW, fbH) in fbSizes) {
            var viewW = 200
            while (viewW <= 400) {
                var viewH = 200
                while (viewH <= 400) {
                    val g = RenderGeometry.compute(viewW, viewH, fbW, fbH, maxBuffer)

                    assertTrue(
                        "overflow x for view=${viewW}x$viewH fb=${fbW}x$fbH: $g",
                        g.bufDstX + g.bufDstW <= g.bufW,
                    )
                    assertTrue(
                        "overflow y for view=${viewW}x$viewH fb=${fbW}x$fbH: $g",
                        g.bufDstY + g.bufDstH <= g.bufH,
                    )
                    assertTrue(g.bufW <= maxBuffer)
                    assertTrue(g.bufH <= maxBuffer)
                    assertEquals("top-pinned for view=${viewW}x$viewH: $g", 0, g.bufDstY)

                    viewH += 7
                }
                viewW += 7
            }
        }
    }

    @Test fun `view rect stays within 1px of the buffer rect mapped back to view space`() {
        val fbSizes = listOf(
            1920 to 1080,
            1080 to 1920,
            1280 to 720,
            2560 to 1440,
            306 to 312,
            1800 to 810,
            810 to 1800,
        )

        for ((fbW, fbH) in fbSizes) {
            var viewW = 100
            while (viewW <= 3200) {
                var viewH = 100
                while (viewH <= 3200) {
                    val g = RenderGeometry.compute(viewW, viewH, fbW, fbH)
                    val label = "view=${viewW}x$viewH fb=${fbW}x$fbH: $g"

                    assertTrue("buffer overflow x for $label", g.bufDstX + g.bufDstW <= g.bufW)
                    assertTrue("buffer overflow y for $label", g.bufDstY + g.bufDstH <= g.bufH)

                    assertTrue("view dstX for $label", g.dstX >= 0)
                    assertTrue("view dstY for $label", g.dstY >= 0)
                    assertTrue("view overflow x for $label", g.dstX + g.dstW <= viewW)
                    assertTrue("view overflow y for $label", g.dstY + g.dstH <= viewH)

                    // The buffer rect, mapped back to view space, must land within
                    // 1px of the view rect on every edge — touch mapping relies on
                    // the two agreeing with the drawn edge.
                    val mappedLeft = g.bufDstX.toDouble() * viewW / g.bufW
                    val mappedRight = (g.bufDstX + g.bufDstW).toDouble() * viewW / g.bufW
                    val mappedTop = g.bufDstY.toDouble() * viewH / g.bufH
                    val mappedBottom = (g.bufDstY + g.bufDstH).toDouble() * viewH / g.bufH

                    assertTrue("left edge for $label", Math.abs(mappedLeft - g.dstX) <= 1.0)
                    assertTrue(
                        "right edge for $label",
                        Math.abs(mappedRight - (g.dstX + g.dstW)) <= 1.0,
                    )
                    assertTrue("top edge for $label", Math.abs(mappedTop - g.dstY) <= 1.0)
                    assertTrue(
                        "bottom edge for $label",
                        Math.abs(mappedBottom - (g.dstY + g.dstH)) <= 1.0,
                    )

                    viewH += 13
                }
                viewW += 13
            }
        }
    }

    @Test fun `height-constrained cases centre horizontally within 1px`() {
        // The framebuffer is narrower (fbW / fbH) than the view, so the height
        // axis is the constraint and horizontal bars appear on both sides.
        data class Case(val viewW: Int, val viewH: Int, val fbW: Int, val fbH: Int)
        val cases = listOf(
            Case(1920, 1080, 810, 1800),
            Case(1921, 1081, 809, 1799),
            Case(2000, 1000, 1900, 1800),
            Case(1600, 900, 1000, 1500),
            Case(3200, 800, 1080, 1920),
        )

        var exercised = 0
        for (c in cases) {
            val g = RenderGeometry.compute(c.viewW, c.viewH, c.fbW, c.fbH)
            val label = "view=${c.viewW}x${c.viewH} fb=${c.fbW}x${c.fbH}: $g"
            assertTrue("expected dstX > 0 for $label", g.dstX > 0)
            assertTrue("expected bufDstX > 0 for $label", g.bufDstX > 0)
            exercised++

            val viewRightBar = c.viewW - g.dstX - g.dstW
            assertTrue(
                "view left/right bars differ for $label",
                Math.abs(g.dstX - viewRightBar) <= 1,
            )
            val bufRightBar = g.bufW - g.bufDstX - g.bufDstW
            assertTrue(
                "buffer left/right bars differ for $label",
                Math.abs(g.bufDstX - bufRightBar) <= 1,
            )
        }
        assertTrue("no case exercised dX > 0 && bufDstX > 0", exercised > 0)
    }
}
