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
/** Orientation of a preset resolution. AUTO follows the phone's own aspect;
 *  LANDSCAPE/PORTRAIT pin it regardless of the phone. */
enum class PresetOrientation { AUTO, LANDSCAPE, PORTRAIT }
enum class TouchMode { DIRECT, TRACKPAD }
enum class RotationLock { AUTO, LANDSCAPE, PORTRAIT }

/** How the guest framebuffer is scaled into the view. AUTO keeps the
 *  framebuffer's own aspect ratio and fits the WHOLE desktop (title bar and
 *  taskbar both visible), so bars appear only on the axis that has room to
 *  spare. FILL covers the whole view while keeping the ratio and crops the
 *  overflow (no bars, but the edges go off-screen). STRETCH fills the view
 *  exactly and ignores the ratio — for a guest whose ratio is only slightly
 *  narrower/wider than the view, where the side bars are small enough that the
 *  stretch is barely visible. This only affects how the buffer is presented;
 *  the guest desktop resolution is governed separately by [ResolutionMode] —
 *  matching it to the viewport is what removes every bar without distorting. */
enum class DisplayAspect { AUTO, FILL, STRETCH }

/** How the X11 bottom extra-keys row renders.
 *  SINGLE merges the control vocabulary into one scrollable row; MULTI splits
 *  control keys + F-keys onto their own rows. (A full QWERTY physical keyboard
 *  was tried and reverted — the layout read as messy and the system IME already
 *  handles letters.) */
enum class ExtraKeyRows { SINGLE, MULTI }

/** How the viewer gets frames. VNC is the RFB/ZRLE path (Xvnc in the guest, or
 *  QEMU's own -vnc for Windows/UEFI). MEMFD is the Route-A raw-frame path: the
 *  QEMU memfd backend streams raw XRGB8888 over loopback TCP and the app blits
 *  it with no encode/decode — fewer copies, no ZRLE. MEMFD only applies when
 *  QEMU itself owns the display (Windows / UEFI_DISK); an Alpine guest is seen
 *  through its own in-guest Xvnc, which the memfd backend never touches, so the
 *  engine ignores it there. */
enum class DisplayBackend { VNC, MEMFD }

data class X11Settings(
    val displayBackend: DisplayBackend = DisplayBackend.VNC,
    val resolutionMode: ResolutionMode = ResolutionMode.MATCH,
    val preset: ResolutionPreset = ResolutionPreset.R1080P,
    val presetOrientation: PresetOrientation = PresetOrientation.LANDSCAPE,
    val customW: Int = 1280,
    val customH: Int = 720,
    val touchMode: TouchMode = TouchMode.TRACKPAD,
    val trackpadSensitivity: Float = 1.5f,
    val trackpadAccel: Boolean = true,
    val fullscreenDefault: Boolean = false,
    /** When true, entering fullscreen forces landscape and leaving fullscreen
     *  restores the orientation the rotation lock asks for. A rotation lock of
     *  PORTRAIT still wins (an explicit lock is respected over the convenience
     *  auto-rotate); AUTO and LANDSCAPE locks hand the decision to this toggle
     *  while fullscreen. */
    val fullscreenAutoRotate: Boolean = false,
    val rotationLock: RotationLock = RotationLock.AUTO,
    val displayAspect: DisplayAspect = DisplayAspect.AUTO,
    val showExtraKeys: Boolean = true,
    /** Show the bottom text-send bar in windowed mode. Off gives the canvas
     *  the whole area (typing then goes through the soft keyboard's IME hook
     *  and the hardware keyboard). */
    val showInputBar: Boolean = true,
    /** Show the on-screen mouse buttons (Left/Right) independently of
     *  the extra-keys rows, so a user can keep mouse clicks on screen without
     *  the keyboard rows (or vice versa). Applies in windowed AND fullscreen. */
    val showMouseButtons: Boolean = true,
    val dpi: Int = 96,
    val renderScale: Int = 100,
    val fpsLimit: Int = 30,
    val extraKeyRows: ExtraKeyRows = ExtraKeyRows.MULTI,
    val extraKeyTranslucent: Boolean = true,
    /** Vibrate briefly when a virtual (on-screen) key is tapped. */
    val virtualKeyHaptic: Boolean = false,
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
            // Presets are always a landscape base (720p/900p/1080p/1440p). The
            // user picks the orientation explicitly (or AUTO to follow the
            // phone's current aspect), so the phone's own orientation no longer
            // silently flips the preset to portrait.
            val long = maxOf(s.preset.w, s.preset.h)
            val short = minOf(s.preset.w, s.preset.h)
            when (s.presetOrientation) {
                PresetOrientation.LANDSCAPE -> VncSize(long, short)
                PresetOrientation.PORTRAIT  -> VncSize(short, long)
                PresetOrientation.AUTO ->
                    if (viewportW >= viewportH) VncSize(long, short) else VncSize(short, long)
            }
        }
    }
}
