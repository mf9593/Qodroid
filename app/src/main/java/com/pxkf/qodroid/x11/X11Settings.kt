/*
 * Qodroid - Rootless Podman for Android
 * Copyright (C) 2024-2026 Podroid contributors
 *
 * X11 viewer settings model + the pure resolution-selection policy. Pure
 * Kotlin (no Android deps) so the policy unit-tests without a device.
 */
package com.pxkf.qodroid.x11

/** Pure size/rect types so VncClient + ResolutionPolicy unit-test on the JVM. */
data class VncSize(val w: Int, val h: Int)
data class VncRect(val x: Int, val y: Int, val w: Int, val h: Int)

enum class ResolutionMode { MATCH, PRESET, CUSTOM }
enum class ResolutionPreset(val w: Int, val h: Int) {
    R720P(1280, 720), R900P(1600, 900), R1080P(1920, 1080), R1440P(2560, 1440)
}
enum class TouchMode { DIRECT, TRACKPAD }
enum class RotationLock { AUTO, LANDSCAPE, PORTRAIT }

/** How the guest framebuffer is scaled into the view. AUTO keeps the
 *  framebuffer's own aspect ratio (letterbox/pillarbox, the historical
 *  fit-contain behaviour). A fixed ratio (4:3 / 16:9 / 16:10) scales the
 *  content so it COVERS the view at that ratio — cropping the overflow, no
 *  black bars (like a video player's "zoom to fill"). FILL stretches the
 *  content non-uniformly to exactly fill the view (distorts if the ratios
 *  differ). This only affects how the buffer is presented; the guest desktop
 *  resolution is governed separately by [ResolutionMode]. */
enum class DisplayAspect { AUTO, FILL }

/** How the X11 bottom extra-keys row renders.
 *  SINGLE merges the control vocabulary into one scrollable row; MULTI splits
 *  control keys + F-keys onto their own rows. (A full QWERTY physical keyboard
 *  was tried and reverted — the layout read as messy and the system IME already
 *  handles letters.) */
enum class ExtraKeyRows { SINGLE, MULTI }

data class X11Settings(
    val resolutionMode: ResolutionMode = ResolutionMode.MATCH,
    val preset: ResolutionPreset = ResolutionPreset.R1080P,
    val customW: Int = 1280,
    val customH: Int = 720,
    val touchMode: TouchMode = TouchMode.TRACKPAD,
    val trackpadSensitivity: Float = 1.5f,
    val trackpadAccel: Boolean = true,
    val fullscreenDefault: Boolean = false,
    val rotationLock: RotationLock = RotationLock.AUTO,
    val displayAspect: DisplayAspect = DisplayAspect.AUTO,
    val showExtraKeys: Boolean = true,
    val dpi: Int = 96,
    val renderScale: Int = 100,
    val extraKeyRows: ExtraKeyRows = ExtraKeyRows.MULTI,
    val extraKeyTranslucent: Boolean = true,
)

object ResolutionPolicy {
    private const val MIN = 320

    /** Even-rounds a dimension (RandR/virtio prefer even) and clamps to a minimum. */
    private fun norm(v: Int, min: Int) = (v - (v % 2)).coerceAtLeast(min)

    /** Target X-desktop size for the given settings + current viewport (device px). */
    fun target(s: X11Settings, viewportW: Int, viewportH: Int): VncSize = when (s.resolutionMode) {
        ResolutionMode.MATCH -> {
            val scale = s.renderScale / 100f
            VncSize(norm((viewportW * scale).toInt(), MIN), norm((viewportH * scale).toInt(), 240))
        }
        ResolutionMode.CUSTOM -> VncSize(norm(s.customW, MIN), norm(s.customH, 240))
        ResolutionMode.PRESET -> {
            val landscape = viewportW >= viewportH
            val long = maxOf(s.preset.w, s.preset.h)
            val short = minOf(s.preset.w, s.preset.h)
            if (landscape) VncSize(long, short) else VncSize(short, long)
        }
    }
}
