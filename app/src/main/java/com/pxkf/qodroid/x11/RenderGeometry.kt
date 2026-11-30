/*
 * Qodroid - Rootless Podman for Android
 * Copyright (C) 2024-2026 Podroid contributors
 */
package com.pxkf.qodroid.x11

/**
 * [dstX]/[dstY]/[dstW]/[dstH] is the content rect in VIEW px; used for input
 * mapping (a view px inside it maps linearly onto the framebuffer). It is
 * DERIVED from the buffer-space rect below, so it agrees with where the
 * compositor actually draws the buffer within 1px on every edge.
 *
 * [bufW]/[bufH] is the SurfaceHolder buffer size ([android.view.SurfaceHolder.setFixedSize]).
 * It always takes the VIEW's aspect ratio: the compositor stretches the whole
 * buffer to fill the SurfaceView, so matching the view's ratio is what keeps
 * that stretch from distorting the picture.
 *
 * [bufDstX]/[bufDstY]/[bufDstW]/[bufDstH] is the content rect in BUFFER px: the
 * region the framebuffer is drawn into, top-aligned (centred horizontally when
 * the target ratio is taller than the buffer), with black bars filling the rest
 * of the buffer.
 */
data class RenderGeom(
    val dstX: Int,
    val dstY: Int,
    val dstW: Int,
    val dstH: Int,
    val bufW: Int,
    val bufH: Int,
    val bufDstX: Int,
    val bufDstY: Int,
    val bufDstW: Int,
    val bufDstH: Int,
)

object RenderGeometry {
    /** Sane ceiling for a SurfaceHolder buffer / Bitmap dimension. */
    const val DEFAULT_MAX_BUFFER = 4096

    /**
     * Pure geometry function: no Android types, safe to unit test directly.
     * Zero/negative [viewW]/[viewH]/[fbW]/[fbH] are coerced to 1 first, so the
     * result is always a valid, non-degenerate (>= 1x1 everywhere) geometry.
     *
     * The buffer is always the view's size (capped), so the compositor's stretch
     * of buffer->view never distorts. The display aspect decides where the
     * framebuffer sits inside that buffer:
     *  - [DisplayAspect.AUTO]: full-width band with the framebuffer's own ratio,
     *    TOP-ALIGNED (a landscape framebuffer on a portrait screen fills the
     *    width and sits in the upper part, empty space below).
     *  - [DisplayAspect.FILL]: cover — scale the framebuffer up until it covers
     *    the whole buffer (keeping its ratio) and crop the overflow, so the
     *    screen is full with no distortion and no bars.
     */
    fun compute(
        viewW: Int, viewH: Int, fbW: Int, fbH: Int,
        maxBuffer: Int = DEFAULT_MAX_BUFFER,
        aspect: DisplayAspect = DisplayAspect.AUTO,
    ): RenderGeom {
        val vw = viewW.coerceAtLeast(1)
        val vh = viewH.coerceAtLeast(1)
        val fw = fbW.coerceAtLeast(1)
        val fh = fbH.coerceAtLeast(1)
        val vwD = vw.toDouble()
        val vhD = vh.toDouble()
        val fwD = fw.toDouble()
        val fhD = fh.toDouble()

        // Buffer = the view's size (capped so neither side exceeds maxBuffer).
        // The buffer keeps the view's aspect, so the compositor's stretch of
        // buffer->view is uniform and nothing distorts.
        val bufClamp = if (maxOf(vwD, vhD) > maxBuffer) maxBuffer / maxOf(vwD, vhD) else 1.0
        val bufW = Math.round(vwD * bufClamp).toInt().coerceIn(1, maxBuffer)
        val bufH = Math.round(vhD * bufClamp).toInt().coerceIn(1, maxBuffer)
        val bufWD = bufW.toDouble()
        val bufHD = bufH.toDouble()

        // Content rect (bufDst) inside the buffer.
        val cx: Int
        val cy: Int
        val cw: Int
        val ch: Int
        if (aspect == DisplayAspect.FILL) {
            // Cover: scale the framebuffer up until it covers the whole buffer,
            // keeping its own ratio, then crop the overflow (no bars). cx/cy may
            // go negative and cw/ch may exceed the buffer; the compositor clips.
            val s = maxOf(bufWD / fwD, bufHD / fhD)
            cw = Math.round(fwD * s).toInt().coerceAtLeast(1)
            ch = Math.round(fhD * s).toInt().coerceAtLeast(1)
            cx = ((bufW - cw) / 2)
            // Clamp the top to the surface: a cover whose target ratio is TALLER
            // than the surface would otherwise push the picture's top edge above
            // the SurfaceView (negative cy), sliding the guest's top content
            // underneath the (windowed) title bar and letting the pointer travel
            // there. Keeping the top at 0 means the top is always visible and any
            // overflow is cropped at the bottom instead.
            cy = ((bufH - ch) / 2).coerceAtLeast(0)
        } else {
            // AUTO: full-width band with the framebuffer's own ratio, top-aligned
            // (a landscape framebuffer on a portrait screen fills the width and
            // sits in the upper part, empty space below).
            val boxAspect = fwD / fhD
            var boxW = bufWD
            var boxH = boxW / boxAspect
            if (boxH > bufHD) {
                boxH = bufHD
                boxW = boxH * boxAspect
            }
            cw = Math.round(boxW).toInt().coerceIn(1, bufW)
            ch = Math.round(boxH).toInt().coerceIn(1, bufH)
            cx = ((bufW - cw) / 2).coerceAtLeast(0)
            cy = 0
        }

        // dst is the same rect in VIEW px; buffer and view share the aspect, so
        // one uniform scale is exact. FILL's rect may extend beyond the view
        // (cover crop); input mapping still works because it maps linearly
        // through the rect (px - dstX) / dstW.
        val sx = vwD / bufWD
        val sy = vhD / bufHD
        val dX = Math.round(cx * sx).toInt()
        val dY = Math.round(cy * sy).toInt()
        val dW = Math.round(cw * sx).toInt().coerceAtLeast(1)
        val dH = Math.round(ch * sy).toInt().coerceAtLeast(1)

        return RenderGeom(dX, dY, dW, dH, bufW, bufH, cx, cy, cw, ch)
    }
}
