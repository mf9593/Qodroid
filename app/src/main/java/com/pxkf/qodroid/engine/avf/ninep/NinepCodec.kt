package com.pxkf.qodroid.engine.avf.ninep

import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets

/**
 * 9p2000.L message type numbers, taken from the 9P2000.L spec / Linux
 * include/net/9p/9p.h. Wire is little-endian, framed size[4] type[1] tag[2] body.
 */
object Ninep {
    const val Rlerror = 7
    const val Tlopen = 12
    const val Rlopen = 13
    const val Tlcreate = 14
    const val Rlcreate = 15
    const val Tgetattr = 24
    const val Rgetattr = 25
    const val Tsetattr = 26
    const val Rsetattr = 27
    const val Treaddir = 40
    const val Rreaddir = 41
    const val Tfsync = 50
    const val Rfsync = 51
    const val Tmkdir = 72
    const val Rmkdir = 73
    const val Trenameat = 74
    const val Rrenameat = 75
    const val Tunlinkat = 76
    const val Runlinkat = 77
    const val Tversion = 100
    const val Rversion = 101
    const val Tattach = 104
    const val Rattach = 105
    const val Twalk = 110
    const val Rwalk = 111
    const val Tread = 116
    const val Rread = 117
    const val Twrite = 118
    const val Rwrite = 119
    const val Tclunk = 120
    const val Rclunk = 121
    const val Tremove = 122
    const val Rremove = 123
}

/** A decoded 9p message frame: type[1] tag[2] body (size prefix already consumed). */
data class NinepFrame(val type: Int, val tag: Int, val body: ByteArray)

/**
 * Little-endian 9p2000.L wire primitives, plus whole-message framing.
 * Pure Kotlin/java.io, no Android dependency, so it unit-tests under a plain JVM.
 */
object NinepCodec {

    /** Frame header size: size[4] + type[1] + tag[2]. */
    const val HEADER_SIZE = 7

    // Reused per thread so framing a message does not allocate a header array
    // on every 9p round trip. Each connection is served on one thread.
    private val headerBuffer = ThreadLocal.withInitial { ByteArray(HEADER_SIZE) }

    /**
     * Hard ceiling for a single frame's declared size, matching the server's msize
     * ceiling. [readFrame] enforces this before allocating the body array, so a
     * corrupt or hostile size prefix can never trigger an oversized allocation.
     */
    const val MAX_FRAME_SIZE = 262144

    /** Reads little-endian primitives out of an in-memory byte array with a cursor. */
    class Reader(private val data: ByteArray, private var pos: Int = 0) {
        fun readU8(): Int {
            val v = data[pos].toInt() and 0xFF
            pos += 1
            return v
        }

        fun readU16(): Int {
            val b0 = data[pos].toInt() and 0xFF
            val b1 = data[pos + 1].toInt() and 0xFF
            pos += 2
            return b0 or (b1 shl 8)
        }

        fun readU32(): Long {
            val b0 = data[pos].toLong() and 0xFF
            val b1 = data[pos + 1].toLong() and 0xFF
            val b2 = data[pos + 2].toLong() and 0xFF
            val b3 = data[pos + 3].toLong() and 0xFF
            pos += 4
            return b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
        }

        fun readU64(): Long {
            val p = pos
            val v = (data[p].toLong() and 0xFF) or
                ((data[p + 1].toLong() and 0xFF) shl 8) or
                ((data[p + 2].toLong() and 0xFF) shl 16) or
                ((data[p + 3].toLong() and 0xFF) shl 24) or
                ((data[p + 4].toLong() and 0xFF) shl 32) or
                ((data[p + 5].toLong() and 0xFF) shl 40) or
                ((data[p + 6].toLong() and 0xFF) shl 48) or
                ((data[p + 7].toLong() and 0xFF) shl 56)
            pos = p + 8
            return v
        }

        fun readString(): String {
            val len = readU16()
            val s = String(data, pos, len, StandardCharsets.UTF_8)
            pos += len
            return s
        }

        fun readBytes(len: Int): ByteArray {
            val out = data.copyOfRange(pos, pos + len)
            pos += len
            return out
        }

        /** Zero-copy view of the next [len] bytes for callers that only write them out. */
        fun readByteBuffer(len: Int): ByteBuffer {
            val buf = ByteBuffer.wrap(data, pos, len)
            pos += len
            return buf
        }

        fun remaining(): Int = data.size - pos
    }

    /** Writes little-endian primitives to an OutputStream. */
    class Writer(private val out: OutputStream) {
        fun writeU8(v: Int) {
            out.write(v and 0xFF)
        }

        fun writeU16(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
        }

        fun writeU32(v: Long) {
            out.write((v and 0xFF).toInt())
            out.write(((v ushr 8) and 0xFF).toInt())
            out.write(((v ushr 16) and 0xFF).toInt())
            out.write(((v ushr 24) and 0xFF).toInt())
        }

        fun writeU64(v: Long) {
            for (i in 0 until 8) {
                out.write(((v ushr (8 * i)) and 0xFF).toInt())
            }
        }

        fun writeString(s: String) {
            val bytes = s.toByteArray(StandardCharsets.UTF_8)
            writeU16(bytes.size)
            out.write(bytes)
        }

        fun writeBytes(b: ByteArray) {
            out.write(b)
        }
    }

    /**
     * Reads one framed message: size[4] type[1] tag[2] body[size-7].
     * Returns null on clean EOF (no bytes read before end of stream).
     *
     * [maxSize] bounds the declared size and is checked before the body array is
     * allocated, so an oversized or overflow-prone size prefix fails fast instead
     * of attempting a huge (or, once truncated to Int, negative) allocation.
     */
    fun readFrame(input: InputStream, maxSize: Int = MAX_FRAME_SIZE): NinepFrame? {
        val header = headerBuffer.get()!!
        // Read the size prefix first, then type+tag, then the body directly into
        // its final array. The previous implementation read size-4 bytes into
        // one array and then copied the body out, doubling per-frame garbage.
        if (readFullyInto(input, header, 0, 4) < 0) return null
        val size = (header[0].toLong() and 0xFF) or
            ((header[1].toLong() and 0xFF) shl 8) or
            ((header[2].toLong() and 0xFF) shl 16) or
            ((header[3].toLong() and 0xFF) shl 24)
        require(size >= HEADER_SIZE) { "9p frame size $size smaller than header $HEADER_SIZE" }
        require(size <= maxSize) { "9p frame size $size exceeds max $maxSize" }
        if (readFullyInto(input, header, 4, 3) < 0) {
            throw EOFException("9p stream ended mid-frame")
        }
        val type = header[4].toInt() and 0xFF
        val tag = (header[5].toInt() and 0xFF) or ((header[6].toInt() and 0xFF) shl 8)
        val bodySize = (size - HEADER_SIZE).toInt()
        val body = ByteArray(bodySize)
        if (bodySize > 0 && readFullyInto(input, body, 0, bodySize) < 0) {
            throw EOFException("9p stream ended mid-frame")
        }
        return NinepFrame(type, tag, body)
    }

    /** Writes little-endian frame header fields into [buf] starting at [offset]. */
    internal fun putFrameHeader(buf: ByteArray, offset: Int, type: Int, tag: Int, bodySize: Int) {
        val size = HEADER_SIZE + bodySize
        buf[offset] = size.toByte()
        buf[offset + 1] = (size ushr 8).toByte()
        buf[offset + 2] = (size ushr 16).toByte()
        buf[offset + 3] = (size ushr 24).toByte()
        buf[offset + 4] = type.toByte()
        buf[offset + 5] = tag.toByte()
        buf[offset + 6] = (tag ushr 8).toByte()
    }

    /** Writes one framed message: size[4] type[1] tag[2] body. */
    fun writeFrame(out: OutputStream, type: Int, tag: Int, body: ByteArray) {
        val header = headerBuffer.get()!!
        putFrameHeader(header, 0, type, tag, body.size)
        out.write(header, 0, HEADER_SIZE)
        out.write(body)
    }

    /**
     * Reads exactly [len] bytes into [buf]. Returns -1 on clean EOF before any
     * byte, and throws [EOFException] if the stream ends mid-read.
     */
    private fun readFullyInto(input: InputStream, buf: ByteArray, off: Int, len: Int): Int {
        var read = 0
        while (read < len) {
            val n = input.read(buf, off + read, len - read)
            if (n < 0) {
                if (read == 0) return -1
                throw EOFException("9p stream ended mid-read")
            }
            read += n
        }
        return read
    }
}
