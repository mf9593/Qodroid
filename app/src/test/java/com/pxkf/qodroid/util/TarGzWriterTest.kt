/*
 * Qodroid - Rootless Podman for Android
 * Copyright (C) 2024-2026 Podroid contributors
 */
package com.pxkf.qodroid.util

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

class TarGzWriterTest {

    @Test fun `writes root-level entries readable as a normal tar gz`() {
        val dir = createTempDir(prefix = "targz")
        try {
            val a = File(dir, "vmlinuz-virt").apply {
                writeBytes(ByteArray(1000) { (it % 251).toByte() })
            }
            val b = File(dir, "initrd.img").apply {
                writeBytes(ByteArray(10) { 7 })
            }
            val out = File(dir, "out.tar.gz")
            GZIPOutputStream(out.outputStream()).use { gz ->
                TarGzWriter.write(gz, listOf(a, b))
            }

            val entries = readEntries(out)
            assertEquals(listOf("vmlinuz-virt", "initrd.img"), entries.map { it.first })
            assertArrayEquals(a.readBytes(), entries[0].second)
            assertArrayEquals(b.readBytes(), entries[1].second)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun `header checksum matches the ustar rule`() {
        val dir = createTempDir(prefix = "targz")
        try {
            val file = File(dir, "alpine-rootfs.squashfs").apply {
                writeBytes(ByteArray(3) { 1 })
            }
            val bytes = ByteArrayOutputStream().also { baos ->
                GZIPOutputStream(baos).use { gz -> TarGzWriter.write(gz, listOf(file)) }
            }.toByteArray()

            val header = GZIPInputStream(bytes.inputStream()).use { it.readNBytes(512) }
            val stored = String(header, 148, 8, Charsets.US_ASCII)
                .trimEnd('\u0000', ' ')
                .toInt(8)
            // Recompute with the checksum field treated as spaces.
            var sum = 0
            for (i in header.indices) {
                val v = if (i in 148..155) ' '.code else header[i].toInt() and 0xff
                sum += v
            }
            assertEquals(sum, stored)
            assertTrue(String(header, 0, 100, Charsets.US_ASCII).startsWith("alpine-rootfs.squashfs"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun `putOctal rejects values that do not fit the field`() {
        val h = ByteArray(512)
        // 12-byte field -> 11 octal digits -> max 2^33-1 (8 GB - 1).
        val max = (1L shl 33) - 1
        TarGzWriter.putOctal(h, 124, 12, max)
        assertEquals("77777777777", String(h, 124, 11, Charsets.US_ASCII))
        assertEquals(0.toByte(), h[135])
        // One past the ceiling, and negatives: must throw instead of silently
        // truncating into a corrupt archive.
        assertThrows(IllegalArgumentException::class.java) {
            TarGzWriter.putOctal(h, 124, 12, 1L shl 33)
        }
        assertThrows(IllegalArgumentException::class.java) {
            TarGzWriter.putOctal(h, 124, 12, -1L)
        }
    }

    /** Minimal tar reader for the test only; enough to validate name + payload. */
    private fun readEntries(file: File): List<Pair<String, ByteArray>> {
        val out = mutableListOf<Pair<String, ByteArray>>()
        GZIPInputStream(file.inputStream().buffered()).use { input ->
            while (true) {
                val header = input.readNBytes(512)
                if (header.size < 512 || header.all { it == 0.toByte() }) break
                val name = String(header, 0, 100, Charsets.US_ASCII)
                    .trimEnd('\u0000')
                val size = String(header, 124, 12, Charsets.US_ASCII)
                    .trim('\u0000', ' ')
                    .toLong(8)
                val data = input.readNBytes(size.toInt())
                val pad = ((512 - (size % 512)) % 512).toInt()
                if (pad > 0) input.skipFully(pad)
                out += name to data
            }
        }
        return out
    }

    private fun InputStream.skipFully(n: Int) {
        var left = n
        while (left > 0) {
            val skipped = skip(left.toLong())
            if (skipped <= 0) {
                if (read() < 0) return
                left -= 1
            } else {
                left -= skipped.toInt()
            }
        }
    }

    private fun createTempDir(prefix: String): File =
        kotlin.io.path.createTempDirectory(prefix).toFile()
}
