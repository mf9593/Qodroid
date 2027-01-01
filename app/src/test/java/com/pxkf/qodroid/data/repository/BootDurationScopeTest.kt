/*
 * Qodroid - Rootless Podman for Android
 * Copyright (C) 2024-2026 Podroid contributors
 *
 * Pins the boot-duration label semantics: only Alpine has a guest "Ready!"
 * marker; Windows / UEFI disk boots stop at firmware startup.
 */
package com.pxkf.qodroid.data.repository

import com.pxkf.qodroid.engine.LinuxBootMode
import com.pxkf.qodroid.engine.VmMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BootDurationScopeTest {

    @Test
    fun `explicit firmware scope is firmware-only regardless of mode`() {
        assertTrue(
            isFirmwareOnlyBootDuration(
                scope = SettingsRepository.BOOT_DURATION_SCOPE_FIRMWARE,
                vmMode = VmMode.LINUX,
                linuxBootMode = LinuxBootMode.ALPINE,
            )
        )
        assertTrue(
            isFirmwareOnlyBootDuration(
                scope = SettingsRepository.BOOT_DURATION_SCOPE_FIRMWARE,
                vmMode = VmMode.WINDOWS,
                linuxBootMode = LinuxBootMode.ALPINE,
            )
        )
    }

    @Test
    fun `explicit guest scope is a real guest boot`() {
        assertFalse(
            isFirmwareOnlyBootDuration(
                scope = SettingsRepository.BOOT_DURATION_SCOPE_GUEST,
                vmMode = VmMode.WINDOWS,
                linuxBootMode = LinuxBootMode.ALPINE,
            )
        )
    }

    @Test
    fun `legacy empty scope infers from current boot mode`() {
        assertFalse(
            isFirmwareOnlyBootDuration(
                scope = "",
                vmMode = VmMode.LINUX,
                linuxBootMode = LinuxBootMode.ALPINE,
            )
        )
        assertTrue(
            isFirmwareOnlyBootDuration(
                scope = "",
                vmMode = VmMode.WINDOWS,
                linuxBootMode = LinuxBootMode.ALPINE,
            )
        )
        assertTrue(
            isFirmwareOnlyBootDuration(
                scope = "",
                vmMode = VmMode.LINUX,
                linuxBootMode = LinuxBootMode.UEFI_DISK,
            )
        )
    }
}
