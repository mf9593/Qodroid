/*
 * Qodroid - Rootless Podman for Android
 * Copyright (C) 2024-2026 Podroid contributors
 *
 * Route-A frame source: receives raw XRGB8888 frames that QEMU's memfd display
 * backend streams over a loopback TCP socket, replacing the RFB/ZRLE path
 * (VncClient + ZrleDecoder). QEMU connects to the loopback port we listen on
 * and pushes a fixed-size header followed by the dirty rect's raw pixels each
 * update — no encode on the guest, no ZRLE decode here. Two copies total
 * (QEMU surface -> socket -> our ARGB buffer), zero encoding.
 *
 * Wire format (all fields big-endian) matches ui/memfd.c in the QEMU tree:
 *   magic u32 = 0x4D464455 ("MFDU"), width u32, height u32,
 *   x u32, y u32, w u32, h u32, frame u64, then w*h*4 XRGB8888 bytes.
 * x8r8g8b8 read as little-endian ints yields Android ARGB (0xXXRRGGBB) directly.
 */
package com.pxkf.qodroid.x11

import android.util.Log
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** One decoded frame: ARGB pixels (top-down, tightly packed) + dimensions. */
/**
 * One decoded update: a [w]×[h] rectangle of [pixels] (little-endian x8r8g8b8
 * -> ARGB ints) to blit at ([x],[y]) inside a [frameWidth]×[frameHeight]
 * framebuffer. QEMU sends only the changed rectangle, so a desktop redraw
 * costs a small blit instead of a full-surface copy.
 */
class MemfdFrame(
    val pixels: IntArray,
    val x: Int,
    val y: Int,
    val w: Int,
    val h: Int,
    val frameWidth: Int,
    val frameHeight: Int,
)

/**
 * Listens on a loopback TCP port for the QEMU memfd backend and decodes its
 * raw-frame stream into [MemfdFrame]s. Runs its own accept+read thread; frames
 * are delivered on [onFrame], which the caller must marshal to its render
 * thread (this thread only decodes).
 */
class MemfdClient(
    private val port: Int,
    private val onFrame: (MemfdFrame) -> Unit,
    private val onError: (IOException) -> Unit = {},
) {
    private val lock = Any()
    private var generation = 0L
    private var server: ServerSocket? = null
    /** The currently-accepted frame connection. stop() must close THIS too, not
     *  just the listening socket: otherwise the old read thread stays parked in
     *  readFully(), QEMU keeps streaming into the dead connection, and a freshly
     *  reopened viewer (new listener) shows nothing because QEMU never reconnects. */
    private var activeSock: Socket? = null
    private var thread: Thread? = null

    fun start() {
        val gen: Long
        val t: Thread
        synchronized(lock) {
            if (thread?.isAlive == true) return
            gen = ++generation
            t = Thread({ runLoop(gen) }, "MemfdClient")
            t.isDaemon = true
            thread = t
        }
        t.start()
    }

    fun stop() {
        val srv: ServerSocket?
        val sock: Socket?
        synchronized(lock) {
            // Bump the generation so a stopped thread can never publish or clear
            // state belonging to an immediately-started replacement session.
            generation++
            srv = server
            server = null
            sock = activeSock
            activeSock = null
            thread = null
        }
        try { srv?.close() } catch (_: IOException) {}
        // Close the live frame connection so its blocked readFully() unblocks and,
        // crucially, QEMU's send fails -> its reconnect loop dials the new listener.
        try { sock?.close() } catch (_: IOException) {}
    }

    private fun isCurrent(gen: Long): Boolean = synchronized(lock) { gen == generation }

    private fun runLoop(gen: Long) {
        // One ServerSocket for the session; QEMU reconnects if the frame socket
        // drops, so we accept in a loop rather than serving a single connection.
        while (isCurrent(gen)) {
            val ss = try {
                // Bind the IPv4 loopback explicitly. getLoopbackAddress() resolves to
                // ::1 on Android, but QEMU's memfd backend dials 127.0.0.1 (AF_INET),
                // so an IPv6-bound listener never receives its connection.
                ServerSocket(port, 1, java.net.InetAddress.getByName("127.0.0.1"))
            } catch (e: IOException) {
                if (isCurrent(gen)) onError(e)
                return
            }
            val stale = synchronized(lock) {
                if (gen != generation) {
                    true
                } else {
                    server = ss
                    false
                }
            }
            if (stale) {
                runCatching { ss.close() }
                return
            }
            try {
                ss.soTimeout = 0
                while (isCurrent(gen)) {
                    val sock = try {
                        ss.accept()
                    } catch (e: IOException) {
                        break // socket closed by stop() or peer reset
                    }
                    val accepted = synchronized(lock) {
                        if (gen != generation) {
                            false
                        } else {
                            activeSock = sock
                            true
                        }
                    }
                    if (!accepted) {
                        runCatching { sock.close() }
                        break
                    }
                    try {
                        serveConnection(sock, gen)
                    } catch (e: EOFException) {
                        // QEMU closed the frame socket; accept the next one.
                    } catch (e: IOException) {
                        if (isCurrent(gen)) Log.w(TAG, "memfd frame stream error", e)
                    } finally {
                        synchronized(lock) { if (activeSock === sock) activeSock = null }
                        try { sock.close() } catch (_: IOException) {}
                    }
                }
            } catch (e: Throwable) {
                if (isCurrent(gen)) Log.w(TAG, "memfd accept loop error", e)
            } finally {
                try { ss.close() } catch (_: IOException) {}
                synchronized(lock) { if (server === ss) server = null }
            }
        }
    }

    /** Reads frames off one QEMU connection until it closes or we stop. */
    private fun serveConnection(sock: Socket, gen: Long) {
        sock.tcpNoDelay = true
        val din = DataInputStream(sock.getInputStream().buffered())
        val header = ByteArray(HEADER_BYTES)
        var pixels = IntArray(0)
        var byteBuf = ByteArray(0)
        while (isCurrent(gen)) {
            din.readFully(header)
            val bb = ByteBuffer.wrap(header).order(ByteOrder.BIG_ENDIAN)
            val magic = bb.int
            if (magic != MAGIC) throw IOException("bad memfd frame magic 0x${magic.toUInt().toString(16)}")
            val fw = bb.int       // full framebuffer width
            val fh = bb.int       // full framebuffer height
            val rx = bb.int       // dirty-rect offset in framebuffer
            val ry = bb.int
            val rw = bb.int       // dirty-rect size
            val rh = bb.int
            @Suppress("UNUSED_VARIABLE") val frameSeq = bb.long
            val count = rw * rh
            if (fw <= 0 || fh <= 0 || rw <= 0 || rh <= 0 ||
                rx < 0 || ry < 0 || rx + rw > fw || ry + rh > fh ||
                count <= 0 || count > MAX_PIXELS) {
                throw IOException("bad memfd frame ${fw}x$fh rect ${rw}x$rh@${rx},${ry}")
            }
            val byteCount = count * 4
            if (byteBuf.size < byteCount) byteBuf = ByteArray(byteCount)
            din.readFully(byteBuf, 0, byteCount)
            if (pixels.size != count) pixels = IntArray(count)
            // x8r8g8b8 bytes -> ARGB ints via a little-endian view (no per-pixel math).
            ByteBuffer.wrap(byteBuf, 0, byteCount)
                .order(ByteOrder.LITTLE_ENDIAN)
                .asIntBuffer()
                .get(pixels, 0, count)
            onFrame(MemfdFrame(pixels, rx, ry, rw, rh, fw, fh))
        }
    }

    companion object {
        private const val TAG = "MemfdClient"
        private const val MAGIC = 0x4D464455.toInt()
        private const val HEADER_BYTES = 36 // 7 u32 + 1 u64
        // Guard against a bogus header making us allocate wildly. A 4K frame is
        // ~8.3M pixels; allow up to 16M as headroom.
        private const val MAX_PIXELS = 16_000_000
    }
}