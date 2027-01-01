/*
 * Qodroid - Rootless Podman for Android
 * Copyright (C) 2024-2026 Podroid contributors
 */
package com.pxkf.qodroid.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile

class Qcow2CreatorTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun `creates a spec-shaped blank image`() {
        val abs = Qcow2Creator.create(File(tmp.root, "disk.qcow2").absolutePath, 16)
        RandomAccessFile(abs, "r").use { raf ->
            assertEquals(0x514649fb, raf.readInt())               // magic "QFI\xfb"
            assertEquals(3, raf.readInt())                        // version
            raf.seek(24)
            assertEquals(16L * 1024 * 1024 * 1024, raf.readLong()) // virtual size
            raf.seek(36)
            assertEquals(32, raf.readInt())                       // l1_size = 16 GB / 512 MB
            raf.seek(40)
            assertEquals(65536L, raf.readLong())                  // L1 table at cluster 1
        }
        // Four 64 KB clusters: header, L1, refcount table, refcount block.
        assertEquals(4 * 65536L, File(abs).length())
    }

    @Test fun `rejects sizes beyond the single-cluster L1 ceiling`() {
        // 4096 GB is exactly 8192 L1 entries x 8 bytes = one cluster: accepted.
        val edge = Qcow2Creator.create(File(tmp.root, "edge.qcow2").absolutePath, 4096)
        RandomAccessFile(edge, "r").use { raf ->
            raf.seek(36)
            assertEquals(8192, raf.readInt())
        }
        // One GB past the ceiling would overflow the L1 cluster into the
        // refcount table: must throw instead of writing a corrupt image.
        assertThrows(IllegalArgumentException::class.java) {
            Qcow2Creator.create(File(tmp.root, "big.qcow2").absolutePath, 4097)
        }
        assertThrows(IllegalArgumentException::class.java) {
            Qcow2Creator.create(File(tmp.root, "zero.qcow2").absolutePath, 0)
        }
    }
}