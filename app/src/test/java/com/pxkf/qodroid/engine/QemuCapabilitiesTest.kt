/*
 * Qodroid - Rootless Podman for Android
 * Copyright (C) 2024-2026 Podroid contributors
 */
package com.pxkf.qodroid.engine

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * `aio=native` is a *fatal* option error in a QEMU built without libaio: the
 * process exits 1 during option parsing, before the VM writes a single line of
 * console output, so the app only ever shows "no console.log" and the Start
 * button looks dead. The probe must therefore be exact in both directions —
 * a false negative silently loses native AIO, and a false positive kills boot.
 */
class QemuCapabilitiesTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun binaryWith(content: String): File =
        tmp.newFile().apply { writeText(content) }

    @Test
    fun `native AIO is unsupported when the binary carries the abort message`() {
        val qemu = binaryWith(
            "ELF...block.c: aio=native was specified, but is not supported in this build.\n"
        )
        assertFalse(QemuCapabilities.supportsNativeAio(qemu))
    }

    @Test
    fun `native AIO is supported when the message is absent`() {
        val qemu = binaryWith("ELF...CONFIG_LINUX_AIO enabled, aio=threads|native|io_uring\n")
        assertTrue(QemuCapabilities.supportsNativeAio(qemu))
    }

    @Test
    fun `a match straddling the read-chunk boundary is still found`() {
        // The scanner streams the file in 64 KiB chunks; a marker split across
        // two reads must not be missed, or the probe reports a build that will
        // abort at launch as usable.
        val marker = "aio=native was specified, but is not supported in this build."
        val padding = 64 * 1024 - 10
        val qemu = binaryWith("x".repeat(padding) + marker + "tail")
        assertFalse(QemuCapabilities.supportsNativeAio(qemu))
    }

    @Test
    fun `a missing binary reads as unsupported`() {
        val gone = File(tmp.root, "not-there.so")
        assertFalse(QemuCapabilities.supportsNativeAio(gone))
    }

    @Test
    fun `an empty binary reads as supported`() {
        // No marker means the option is compiled in; an unexpectedly empty file
        // is not evidence either way, and "supported" keeps the option visible.
        assertTrue(QemuCapabilities.supportsNativeAio(binaryWith("")))
    }
}
