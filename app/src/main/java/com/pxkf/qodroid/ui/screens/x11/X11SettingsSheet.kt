/*
 * Qodroid - Rootless Podman for Android
 * Copyright (C) 2024-2026 Podroid contributors
 *
 * Centered settings dialog for the X11 viewer.
 *
 * Two pages: the main page keeps the settings people touch often (touch, extra
 * keys), and "resolution & render scale & server DPI" moved to a second page
 * reached from a single row. Three chips + four presets + two text fields +
 * three scale chips + five DPI chips made the main page long for something
 * almost nobody changes twice.
 *
 * Palette: inside fullscreen the board is translucent black with white ink — a
 * themed light surface over the VM picture either glared or turned into an
 * unreadable white slab. Outside fullscreen it follows the app theme.
 */
package com.pxkf.qodroid.ui.screens.x11

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import com.pxkf.qodroid.ui.components.PodroidFilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pxkf.qodroid.R
import com.pxkf.qodroid.ui.components.PodroidChipColors
import com.pxkf.qodroid.ui.components.PodroidSectionLabel
import com.pxkf.qodroid.ui.components.PodroidSwitch
import com.pxkf.qodroid.ui.theme.PodroidTokens
import com.pxkf.qodroid.x11.PresetOrientation
import com.pxkf.qodroid.x11.ResolutionMode
import com.pxkf.qodroid.x11.ResolutionPreset
import com.pxkf.qodroid.x11.RotationLock
import com.pxkf.qodroid.x11.TouchMode
import com.pxkf.qodroid.x11.X11Settings

private enum class SettingsPage { MAIN, DISPLAY }

@Composable
fun X11SettingsDialog(
    viewModel: X11ViewModel,
    fullscreen: Boolean,
    onDismiss: () -> Unit,
) {
    val s by viewModel.x11Settings.collectAsStateWithLifecycle()
    var page by remember { mutableStateOf(SettingsPage.MAIN) }
    val base = MaterialTheme.colorScheme
    // Over the VM picture: black board, white ink. Patching Text colors one by
    // one misses switches/fields/divider, so swap the whole scheme instead —
    // every child that reads MaterialTheme.colorScheme follows automatically.
    val scheme = if (fullscreen) {
        base.copy(
            surface = Color.Black,
            onSurface = Color.White,
            onSurfaceVariant = Color.White.copy(alpha = 0.72f),
            surfaceVariant = Color.White.copy(alpha = 0.14f),
            outline = Color.White.copy(alpha = 0.38f),
        )
    } else {
        base
    }
    val contentMaxHeight = (LocalConfiguration.current.screenHeightDp * 0.72f).dp

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        MaterialTheme(colorScheme = scheme) {
            // Fullscreen: equal margins on all four sides so the sheet floats as a
            // centered card over the VM picture instead of hugging the screen edge
            // (0.94 width left only a sliver on the sides, no breathing room).
            // Non-fullscreen: fill the width minus a horizontal margin so the dialog
            // stays centered with clear side spacing. wrapContentWidth(capped 560dp)
            // filled nearly to the cap on a narrow screen, leaving too little side
            // spacing; an explicit horizontal margin keeps the breathing room.
            Box(
                modifier = if (fullscreen) Modifier.fillMaxSize().padding(20.dp)
                           else Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                contentAlignment = Alignment.Center,
            ) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = if (fullscreen) Color.Black.copy(alpha = 0.90f)
                        else MaterialTheme.colorScheme.surface,
                tonalElevation = if (fullscreen) 0.dp else 3.dp,
                modifier = if (fullscreen) Modifier.widthIn(max = 560.dp).fillMaxWidth(0.94f)
                           else Modifier.fillMaxWidth(),
            ) {
                Column {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = if (page == SettingsPage.MAIN) 20.dp else 4.dp,
                                     end = 6.dp, top = 6.dp, bottom = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (page == SettingsPage.DISPLAY) {
                            IconButton(onClick = { page = SettingsPage.MAIN }) {
                                Icon(
                                    Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = stringResource(R.string.back),
                                    tint = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        }
                        Text(
                            stringResource(
                                if (page == SettingsPage.MAIN) R.string.settings
                                else R.string.x11_display_page
                            ),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier
                                .weight(1f)
                                .padding(start = if (page == SettingsPage.MAIN) 0.dp else 4.dp),
                        )
                        IconButton(onClick = onDismiss) {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = stringResource(R.string.close),
                                tint = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = contentMaxHeight)
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 20.dp, vertical = 14.dp),
                    ) {
                        when (page) {
                            SettingsPage.MAIN -> MainPage(
                                s = s,
                                viewModel = viewModel,
                                onOpenDisplay = { page = SettingsPage.DISPLAY },
                            )
                            SettingsPage.DISPLAY -> DisplayPage(s = s, viewModel = viewModel)
                        }
                    }
                }
            }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MainPage(
    s: X11Settings,
    viewModel: X11ViewModel,
    onOpenDisplay: () -> Unit,
) {
    // ── CONNECTION TARGET ─────────────────────────────────────
    // The viewer normally follows the boot mode (Alpine → 5900, Windows/UEFI
    // → 5901). Manual entry covers a VNC server started elsewhere (a desktop
    // in the guest, an SSH tunnel, etc.) and shows what is actually dialed.
    PodroidSectionLabel(stringResource(R.string.x11_vnc_address))
    val currentAddress by viewModel.vncAddress.collectAsStateWithLifecycle()
    var addressInput by remember {
        mutableStateOf(currentAddress.ifBlank { "127.0.0.1:5900" })
    }
    Text(
        text = stringResource(
            R.string.x11_vnc_current,
            currentAddress.ifBlank { stringResource(R.string.x11_vnc_not_connected) },
        ),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            value = addressInput,
            onValueChange = { addressInput = it },
            singleLine = true,
            label = { Text(stringResource(R.string.x11_vnc_host_port)) },
            modifier = Modifier.weight(1f),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        )
        TextButton(onClick = {
            val text = addressInput.trim().removePrefix("vnc://")
            val host = text.substringBeforeLast(':', "127.0.0.1")
            val port = text.substringAfterLast(':', "").toIntOrNull()
            if (port != null) viewModel.connectToAddress(host, port)
        }) {
            Text(stringResource(R.string.x11_vnc_connect))
        }
    }
    Text(
        text = stringResource(R.string.x11_vnc_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    // ── DISPLAY BACKEND (frame source) ────────────────────────
    // Lives on the main page right under the connection target: it decides
    // where the frames come from, and switching it is one of the first things
    // to try when the picture is wrong — so it no longer hides on the second
    // page.
    Spacer(Modifier.height(PodroidTokens.Spacing.MD))
    PodroidSectionLabel(stringResource(R.string.x11_display_backend))
    ChipRow {
        com.pxkf.qodroid.x11.DisplayBackend.entries.forEach { backend ->
            PodroidFilterChip(
                selected = s.displayBackend == backend,
                // switchBackend persists AND reconnects so the frame source
                // actually changes now (VNC 5901 / memfd 5902 are both live),
                // instead of only writing the setting and leaving the old
                // renderer running until the next manual connect.
                onClick = { viewModel.switchBackend(backend) },
                label = {
                    Text(
                        when (backend) {
                            com.pxkf.qodroid.x11.DisplayBackend.VNC -> stringResource(R.string.backend_vnc)
                            com.pxkf.qodroid.x11.DisplayBackend.MEMFD -> stringResource(R.string.backend_memfd)
                        }
                    )
                },
                shape = RoundedCornerShape(PodroidTokens.Radius.Chip),
                colors = PodroidChipColors(),
            )
        }
    }
    Text(
        stringResource(R.string.x11_display_backend_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    // Resolution is a rarely-changed setting: one row with a live summary
    // ("跟随视口 · 100%") opens the second page instead of filling this one.
    Spacer(Modifier.height(PodroidTokens.Spacing.MD))
    PodroidSectionLabel(stringResource(R.string.resolution))
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onOpenDisplay() }
            .padding(horizontal = 8.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                stringResource(R.string.x11_display_page),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                resolutionSummary(s),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    // ── TOUCH ─────────────────────────────────────────────────
    Spacer(Modifier.height(PodroidTokens.Spacing.MD))
    PodroidSectionLabel(stringResource(R.string.touch))
    ChipRow {
        TouchMode.entries.forEach { mode ->
            PodroidFilterChip(
                selected = s.touchMode == mode,
                onClick = { viewModel.setTouchMode(mode) },
                label = {
                    Text(
                        if (mode == TouchMode.DIRECT) stringResource(R.string.direct_touch)
                        else stringResource(R.string.trackpad)
                    )
                },
                shape = RoundedCornerShape(PodroidTokens.Radius.Chip),
                colors = PodroidChipColors(),
            )
        }
    }

    Spacer(Modifier.height(PodroidTokens.Spacing.XS))
    Text(
        "${stringResource(R.string.pointer_speed)}: ${"%.1f".format(s.trackpadSensitivity)}x",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurface,
    )
    Slider(
        value = s.trackpadSensitivity,
        onValueChange = { viewModel.setTrackpadSensitivity(it) },
        valueRange = 0.5f..3.0f,
        enabled = s.touchMode == TouchMode.TRACKPAD,
    )

    SwitchRow(
        label = stringResource(R.string.pointer_acceleration),
        checked = s.trackpadAccel,
        onChange = { viewModel.setTrackpadAccel(it) },
        enabled = s.touchMode == TouchMode.TRACKPAD,
    )

    // ── DISPLAY ───────────────────────────────────────────────
    Spacer(Modifier.height(PodroidTokens.Spacing.MD))
    PodroidSectionLabel(stringResource(R.string.display))
    SwitchRow(
        label = stringResource(R.string.show_extra_keys),
        checked = s.showExtraKeys,
        onChange = { viewModel.setShowExtraKeys(it) },
    )
    SwitchRow(
        label = stringResource(R.string.show_input_bar),
        checked = s.showInputBar,
        onChange = { viewModel.setShowInputBar(it) },
    )
    SwitchRow(
        label = stringResource(R.string.show_mouse_buttons),
        checked = s.showMouseButtons,
        onChange = { viewModel.setShowMouseButtons(it) },
    )
    SwitchRow(
        label = stringResource(R.string.extra_keys_translucent),
        checked = s.extraKeyTranslucent,
        onChange = { viewModel.setExtraKeyTranslucent(it) },
    )
    SwitchRow(
        label = stringResource(R.string.x11_virtual_key_haptic),
        checked = s.virtualKeyHaptic,
        onChange = { viewModel.setVirtualKeyHaptic(it) },
    )
    SwitchRow(
        label = stringResource(R.string.start_fullscreen),
        checked = s.fullscreenDefault,
        onChange = { viewModel.setFullscreenDefault(it) },
    )
    SwitchRow(
        label = stringResource(R.string.fullscreen_auto_rotate),
        checked = s.fullscreenAutoRotate,
        onChange = { viewModel.setFullscreenAutoRotate(it) },
    )

    Spacer(Modifier.height(PodroidTokens.Spacing.SM))
    Text(
        stringResource(R.string.extra_key_rows),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurface,
    )
    Spacer(Modifier.height(PodroidTokens.Spacing.XS))
    ChipRow {
        listOf(
            com.pxkf.qodroid.x11.ExtraKeyRows.SINGLE to stringResource(R.string.extra_key_rows_single),
            com.pxkf.qodroid.x11.ExtraKeyRows.MULTI to stringResource(R.string.extra_key_rows_multi),
        ).forEach { (rows, label) ->
            PodroidFilterChip(
                selected = s.extraKeyRows == rows,
                onClick = { viewModel.setExtraKeyRows(rows) },
                label = { Text(label) },
                shape = RoundedCornerShape(PodroidTokens.Radius.Chip),
                colors = PodroidChipColors(),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DisplayPage(
    s: X11Settings,
    viewModel: X11ViewModel,
) {
    // ── RESOLUTION ────────────────────────────────────────────
    PodroidSectionLabel(stringResource(R.string.resolution))
    ChipRow {
        ResolutionMode.entries.forEach { mode ->
            PodroidFilterChip(
                selected = s.resolutionMode == mode,
                onClick = { viewModel.setResolutionMode(mode) },
                label = {
                    Text(
                        when (mode) {
                            ResolutionMode.MATCH  -> stringResource(R.string.match_viewport)
                            ResolutionMode.PRESET -> stringResource(R.string.preset)
                            ResolutionMode.CUSTOM -> stringResource(R.string.custom_resolution)
                        }
                    )
                },
                shape = RoundedCornerShape(PodroidTokens.Radius.Chip),
                colors = PodroidChipColors(),
            )
        }
    }

    if (s.resolutionMode == ResolutionMode.PRESET) {
        Spacer(Modifier.height(PodroidTokens.Spacing.SM))
        ChipRow {
            ResolutionPreset.entries.forEach { preset ->
                PodroidFilterChip(
                    selected = s.preset == preset,
                    onClick = { viewModel.setPreset(preset) },
                    label = {
                        Text(
                            when (preset) {
                                ResolutionPreset.R720P  -> stringResource(R.string.res_720p)
                                ResolutionPreset.R900P  -> stringResource(R.string.res_900p)
                                ResolutionPreset.R1080P -> stringResource(R.string.res_1080p)
                                ResolutionPreset.R1440P -> stringResource(R.string.res_1440p)
                            }
                        )
                    },
                    shape = RoundedCornerShape(PodroidTokens.Radius.Chip),
                    colors = PodroidChipColors(),
                )
            }
        }
    }

    // Shown for every mode, not only PRESET: MATCH/CUSTOM land on the
    // virtio-gpu EDID timing at the next VM start too.
    //  - Alpine's in-guest Xvnc honours a live RFB SetDesktopSize.
    //  - Windows/UEFI use QEMU's own virtio-gpu, whose xres/yres is read by the
    //    guest's display driver once at initialisation, so it needs a restart.
    Spacer(Modifier.height(PodroidTokens.Spacing.XS))
    Text(
        text = stringResource(R.string.res_preset_scope_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    // ── RESOLUTION ORIENTATION (always visible) ──────────────
    // Changing the direction forces PRESET mode so the choice takes effect
    // immediately (MATCH/CUSTOM have no orientation to apply).
    Spacer(Modifier.height(PodroidTokens.Spacing.SM))
    PodroidSectionLabel(stringResource(R.string.x11_resolution_orientation))
    ChipRow {
        PresetOrientation.entries.forEach { orient ->
            PodroidFilterChip(
                selected = s.presetOrientation == orient,
                onClick = {
                    if (s.resolutionMode != ResolutionMode.PRESET) {
                        viewModel.setResolutionMode(ResolutionMode.PRESET)
                    }
                    viewModel.setPresetOrientation(orient)
                },
                label = {
                    Text(
                        when (orient) {
                            PresetOrientation.AUTO      -> stringResource(R.string.auto_rotation)
                            PresetOrientation.LANDSCAPE -> stringResource(R.string.landscape)
                            PresetOrientation.PORTRAIT  -> stringResource(R.string.portrait)
                        }
                    )
                },
                shape = RoundedCornerShape(PodroidTokens.Radius.Chip),
                colors = PodroidChipColors(),
            )
        }
    }
    // Show what the current preset + direction resolve to, so the user sees the
    // actual W×H rather than only the abstract orientation label. AUTO follows
    // the device's own aspect, so it reports the preset's native landscape size.
    val presetLong = maxOf(s.preset.w, s.preset.h)
    val presetShort = minOf(s.preset.w, s.preset.h)
    val (effW, effH) = when (s.presetOrientation) {
        PresetOrientation.PORTRAIT -> presetShort to presetLong
        PresetOrientation.LANDSCAPE, PresetOrientation.AUTO -> presetLong to presetShort
    }
    Text(
        text = stringResource(R.string.x11_preset_resolution, effW, effH),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = PodroidTokens.Spacing.XS),
    )

    if (s.resolutionMode == ResolutionMode.CUSTOM) {
        Spacer(Modifier.height(PodroidTokens.Spacing.SM))
        CustomResolutionFields(
            initialW = s.customW,
            initialH = s.customH,
            onCommit = { w, h -> viewModel.setCustom(w, h) },
        )
    }

    // ── ORIENTATION ───────────────────────────────────────────
    Spacer(Modifier.height(PodroidTokens.Spacing.MD))
    PodroidSectionLabel(stringResource(R.string.x11_orientation))
    ChipRow {
        RotationLock.entries.forEach { lock ->
            PodroidFilterChip(
                selected = s.rotationLock == lock,
                onClick = { viewModel.setRotation(lock) },
                label = {
                    Text(
                        when (lock) {
                            RotationLock.AUTO      -> stringResource(R.string.auto_rotation)
                            RotationLock.LANDSCAPE -> stringResource(R.string.landscape)
                            RotationLock.PORTRAIT  -> stringResource(R.string.portrait)
                        }
                    )
                },
                shape = RoundedCornerShape(PodroidTokens.Radius.Chip),
                colors = PodroidChipColors(),
            )
        }
    }

    // ── RENDER SCALE ──────────────────────────────────────────
    Spacer(Modifier.height(PodroidTokens.Spacing.MD))
    PodroidSectionLabel(stringResource(R.string.x11_render_scale))
    ChipRow {
        listOf(100, 75, 50).forEach { scale ->
            PodroidFilterChip(
                selected = s.renderScale == scale,
                onClick = { viewModel.setRenderScale(scale) },
                label = { Text("$scale%") },
                shape = RoundedCornerShape(PodroidTokens.Radius.Chip),
                colors = PodroidChipColors(),
            )
        }
    }
    Text(
        stringResource(R.string.x11_render_scale_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (s.resolutionMode != ResolutionMode.MATCH) {
        Text(
            stringResource(R.string.x11_render_scale_match_only),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    // ── REFRESH RATE ─────────────────────────────────────────
    Spacer(Modifier.height(PodroidTokens.Spacing.MD))
    PodroidSectionLabel(stringResource(R.string.x11_fps_limit))
    ChipRow {
        listOf(30, 45, 60).forEach { fps ->
            PodroidFilterChip(
                selected = s.fpsLimit == fps,
                onClick = { viewModel.setFpsLimit(fps) },
                label = { Text("$fps fps") },
                shape = RoundedCornerShape(PodroidTokens.Radius.Chip),
                colors = PodroidChipColors(),
            )
        }
    }
    Text(
        stringResource(R.string.x11_fps_limit_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    // ── DISPLAY ASPECT ────────────────────────────────────────
    Spacer(Modifier.height(PodroidTokens.Spacing.MD))
    PodroidSectionLabel(stringResource(R.string.x11_display_aspect))
    ChipRow {
        com.pxkf.qodroid.x11.DisplayAspect.entries.forEach { aspect ->
            PodroidFilterChip(
                selected = s.displayAspect == aspect,
                onClick = { viewModel.setDisplayAspect(aspect) },
                label = {
                    Text(
                        when (aspect) {
                            com.pxkf.qodroid.x11.DisplayAspect.AUTO -> stringResource(R.string.aspect_auto)
                            com.pxkf.qodroid.x11.DisplayAspect.FILL -> stringResource(R.string.aspect_fill)
                            com.pxkf.qodroid.x11.DisplayAspect.STRETCH -> stringResource(R.string.aspect_stretch)
                        }
                    )
                },
                shape = RoundedCornerShape(PodroidTokens.Radius.Chip),
                colors = PodroidChipColors(),
            )
        }
    }
    Text(
        stringResource(R.string.x11_display_aspect_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    // ── SERVER DPI ────────────────────────────────────────────
    Spacer(Modifier.height(PodroidTokens.Spacing.MD))
    PodroidSectionLabel(stringResource(R.string.server_dpi))
    ChipRow {
        listOf(96, 120, 144, 168, 192).forEach { dpi ->
            PodroidFilterChip(
                selected = s.dpi == dpi,
                onClick = { viewModel.setDpi(dpi) },
                label = { Text("$dpi") },
                shape = RoundedCornerShape(PodroidTokens.Radius.Chip),
                colors = PodroidChipColors(),
            )
        }
    }
    Text(
        stringResource(R.string.applies_on_next_vm_start),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** "跟随视口 · 100%" / "1080p · 100%" / "1280×720" for the summary row. */
@Composable
private fun resolutionSummary(s: X11Settings): String {
    val modeText = when (s.resolutionMode) {
        ResolutionMode.MATCH -> stringResource(R.string.match_viewport)
        ResolutionMode.PRESET -> when (s.preset) {
            ResolutionPreset.R720P  -> stringResource(R.string.res_720p)
            ResolutionPreset.R900P  -> stringResource(R.string.res_900p)
            ResolutionPreset.R1080P -> stringResource(R.string.res_1080p)
            ResolutionPreset.R1440P -> stringResource(R.string.res_1440p)
        }
        ResolutionMode.CUSTOM -> "${s.customW}×${s.customH}"
    }
    return if (s.resolutionMode == ResolutionMode.MATCH) {
        "$modeText · ${s.renderScale}%"
    } else {
        modeText
    }
}

/** Chip row that wraps instead of overflowing on narrow screens. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChipRow(content: @Composable () -> Unit) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.SM),
        verticalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.XS),
    ) {
        content()
    }
}

@Composable
private fun SwitchRow(
    label: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        PodroidSwitch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
private fun CustomResolutionFields(
    initialW: Int,
    initialH: Int,
    onCommit: (Int, Int) -> Unit,
) {
    var wText by remember(initialW) { mutableStateOf(initialW.toString()) }
    var hText by remember(initialH) { mutableStateOf(initialH.toString()) }

    // Commit only on IME Done or focus loss, not on every keystroke. Typing
    // "1920" used to fire four SetDesktopSize renegotiations (1, 19, 192, 1920);
    // a partial value also produced a tiny intermediate desktop. The downstream
    // setter clamps width/height (sane max and <= 0xFFFF) so a wrap is impossible.
    fun commit() {
        val w = wText.toIntOrNull() ?: return
        val h = hText.toIntOrNull() ?: return
        onCommit(w, h)
    }

    Row(
        horizontalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.MD),
        modifier = Modifier.fillMaxWidth(),
    ) {
        OutlinedTextField(
            value = wText,
            onValueChange = { wText = it },
            label = { Text(stringResource(R.string.width)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { commit() }),
            modifier = Modifier
                .weight(1f)
                .onFocusChanged { if (!it.isFocused) commit() },
        )
        OutlinedTextField(
            value = hText,
            onValueChange = { hText = it },
            label = { Text(stringResource(R.string.height)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { commit() }),
            modifier = Modifier
                .weight(1f)
                .onFocusChanged { if (!it.isFocused) commit() },
        )
    }
}
