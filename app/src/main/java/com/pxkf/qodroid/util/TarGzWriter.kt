package com.pxkf.qodroid.util

import java.io.File
import java.io.OutputStream

/**
 * Minimal POSIX ustar writer for the built-in Alpine backup.
 *
 * The import side is a hand-rolled tar reader (PodroidApplication.importLinuxArchive),
 * so the export must produce a real `.tar.gz` with the payload files at the archive
 * root — exactly the format the "Restore Linux system" picker accepts. No external
 * tar library is bundled, hence the 512-byte header writer below.
 */
object TarGzWriter {

    /**
     * Writes [files] as regular-file entries at the archive root. [out] must be
     * the tar stream (the caller wraps it in GZIPOutputStream). [onProgress] is
     * called with cumulative bytes of file content written.
     */
    fun write(
        out: OutputStream,
        files: List<File>,
        onProgress: (Long) -> Unit = {},
    ) {
        var written = 0L
        val buf = ByteArray(1 shl 20)
        for (file in files) {
            writeHeader(out, file.name, file.length(), file.lastModified() / 1000)
            file.inputStream().use { input ->
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    written += n
                    onProgress(written)
                }
            }
            // Tar entries are padded to a 512-byte boundary.
            val pad = ((512 - (file.length() % 512)) % 512).toInt()
            if (pad > 0) out.write(ByteArray(pad))
        }
        // Two zero blocks terminate the archive.
        out.write(ByteArray(1024))
    }

    private fun writeHeader(out: OutputStream, name: String, size: Long, mtimeSec: Long) {
        val h = ByteArray(512)
        putString(h, 0, 100, name)
        putOctal(h, 100, 8, 420L)               // 0644 = 420 decimal
        putOctal(h, 108, 8, 0)                  // uid
        putOctal(h, 116, 8, 0)                  // gid
        putOctal(h, 124, 12, size)
        putOctal(h, 136, 12, mtimeSec)
        // Checksum field is spaces while summing.
        for (i in 148 until 156) h[i] = ' '.code.toByte()
        h[156] = '0'.code.toByte()              // regular file
        putString(h, 257, 6, "ustar\u0000")
        putString(h, 263, 2, "00")
        putString(h, 265, 32, "root")
        putString(h, 297, 32, "root")

        var sum = 0L
        for (b in h) sum += (b.toInt() and 0xff)
        val checksum = String.format("%06o", sum)  // 6 octal digits
        putString(h, 148, 6, checksum)
        h[154] = 0
        h[155] = ' '.code.toByte()

        out.write(h)
    }

    private fun putString(h: ByteArray, offset: Int, len: Int, value: String) {
        val bytes = value.toByteArray(Charsets.US_ASCII)
        val n = minOf(len, bytes.size)
        System.arraycopy(bytes, 0, h, offset, n)
    }

    /**
     * Zero-padded octal, len-1 digits + NUL, as the ustar spec expects.
     *
     * Guards the field capacity: an oversized value (e.g. a file >= 8 GB in the
     * 12-byte size field, whose 11 octal digits top out at 2^33-1) would be
     * silently truncated by takeLast() into a corrupt archive the reader then
     * mis-parses. Throw instead so the caller surfaces the failure. `internal`
     * so the unit test can exercise the boundary directly.
     */
    internal fun putOctal(h: ByteArray, offset: Int, len: Int, value: Long) {
        require(value >= 0 && value < (1L shl ((len - 1) * 3))) {
            "tar field value $value does not fit a $len-byte octal field"
        }
        val s = String.format("%0${len - 1}o", value)
        putString(h, offset, len - 1, s.takeLast(len - 1))
        h[offset + len - 1] = 0
    }
}
