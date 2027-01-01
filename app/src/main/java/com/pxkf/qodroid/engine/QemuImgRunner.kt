/*
 * Qodroid - Rootless Podman for Android
 * Copyright (C) 2024-2026 Podroid contributors
 */
package com.pxkf.qodroid.engine

import android.content.Context
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Result of a qemu-img convert invocation. */
data class QemuImgConvertResult(
    val success: Boolean,
    val message: String,
    val outputSize: Long = 0L,
)

/** Result of a `qemu-img check` invocation; [detail] is raw qemu-img text. */
data class QemuImgCheckResult(
    val ok: Boolean,
    val detail: String,
)

/**
 * Thin wrapper over the packaged `libqemu-img.so` (an Android aarch64 build of
 * qemu-img, renamed to .so for APK packaging and executed via ProcessBuilder).
 *
 * qemu-img is the only supported engine for qcow2 compression and
 * convert-to-dynamic: the hand-rolled [Qcow2Creator] can only create a fresh
 * image, it cannot re-encode an existing one. This runner does not bundle
 * glib/pixman — the build statically links them, so it needs only Android's
 * libz/libm/libc.
 */
class QemuImgRunner(private val context: Context) {

    /** Current in-flight convert process, if any; destroyed by [cancel]. */
    @Volatile private var currentProcess: Process? = null

    /** Destroy the in-flight convert (user cancellation). */
    fun cancel() {
        currentProcess?.destroy()
    }

    /**
     * Runs `qemu-img convert [-c] -O qcow2 <source> <output>`.
     *
     * @param compress when true, re-encode with compression (`-c`); when false,
     *   rewrite dropping zero clusters so the output is dynamic/sparse.
     * @param onProgress invoked periodically with the current output file size
     *   (bytes) so the UI can show a rough progress bar while converting.
     */
    suspend fun convert(
        source: String,
        output: String,
        compress: Boolean,
        format: String = "qcow2",
        onProgress: (Int) -> Unit = {},
    ): QemuImgConvertResult = withContext(Dispatchers.IO) {
        val exe = File(context.applicationInfo.nativeLibraryDir, "libqemu-img.so")
        if (!exe.exists()) {
            return@withContext QemuImgConvertResult(
                success = false,
                message = "qemu-img not found in APK (libqemu-img.so)",
            )
        }

        val args = mutableListOf(exe.absolutePath, "convert")
        // -p makes qemu-img emit terminal-style "xx%" progress on stderr,
        // which we parse for an accurate percentage (see below).
        args += "-p"
        if (compress) args += "-c"
        args += "-O"
        args += format
        if (format == "raw") {
            // -S keeps all-zero regions sparse. Without it a 32 GiB virtual disk
            // converts to a 32 GiB file on disk even though only ~8 GiB of it
            // holds data; measured 243 -> 949 MB/s sequential write once the
            // guest stops going through qcow2's L2/copy-on-write metadata.
            args += "-S"
            args += "4k"
        }
        args += source
        args += output

        val pb = ProcessBuilder(args)
        pb.environment()["LD_LIBRARY_PATH"] = context.applicationInfo.nativeLibraryDir
        pb.redirectErrorStream(false)

        val proc = pb.start()
        currentProcess = proc
        val errBuf = ByteArrayOutputStream()
        // Read stderr incrementally: qemu-img -p overwrites one line with \r
        // ("    (0.00/100%)\r" ... "(100.00/100%)"). Read raw bytes, split on
        // \r / \n, parse each complete chunk for the live percentage, AND append
        // non-progress chunks to errBuf. A qemu-img failure prints a full
        // "qemu-img: <reason>" line ending in \n; that reason must reach errBuf.
        //   - Progress chunks are skipped from errBuf entirely: during a long
        //     convert they would otherwise flood the buffer and push the final
        //     error line out of the retained window (the exact bug this replaces).
        //   - errBuf keeps a rolling TAIL (last ~8KB): if it ever exceeds the cap
        //     the oldest bytes are dropped, so the most recent — and thus the
        //     failure — text always survives.
        val errThread = Thread {
            val stream = proc.errorStream
            val buf = ByteArray(4096)
            val carry = StringBuilder()
            val errCap = 8192
            fun retain(s: String) {
                if (s.isBlank()) return
                // Skip pure progress output; only real messages belong in errBuf.
                if (Regex("\\d+(?:\\.\\d+)?/100%").containsMatchIn(s)) return
                val bytes = s.toByteArray(Charsets.UTF_8)
                if (errBuf.size() + bytes.size > errCap) {
                    val existing = errBuf.toByteArray()
                    val keep = (errCap - bytes.size).coerceAtLeast(0)
                    val tail = if (existing.size > keep) existing.copyOfRange(existing.size - keep, existing.size) else existing
                    errBuf.reset()
                    errBuf.write(tail)
                }
                errBuf.write(bytes)
                errBuf.write('\n'.code)
            }
            while (true) {
                val n = stream.read(buf)
                if (n < 0) break
                carry.append(String(buf, 0, n, Charsets.UTF_8))
                // Split off every complete \r- or \n-delimited chunk; the trailing
                // partial chunk stays in `carry` for the next read.
                var idx = carry.indexOfAny(charArrayOf('\r', '\n'))
                while (idx >= 0) {
                    val chunk = carry.substring(0, idx)
                    retain(chunk)
                    emitProgress(chunk, onProgress)
                    carry.delete(0, idx + 1)
                    idx = carry.indexOfAny(charArrayOf('\r', '\n'))
                }
            }
            if (carry.isNotEmpty()) {
                retain(carry.toString())
                emitProgress(carry.toString(), onProgress)
            }
        }.also { it.start() }

        try {
            // Block until the process exits; the stderr reader thread above is
            // what drives onProgress with the real percentage. Cancellation
            // (service teardown / explicit cancel) lands in finally below,
            // where the child is destroyed instead of becoming an orphan.
            while (proc.isAlive) {
                delay(200)
            }
            errThread.join()
            val exit = proc.exitValue()
            val size = File(output).length()

            if (exit == 0) {
                // Only force 100% on success. On failure the last real progress was
                // whatever qemu-img reported before dying; jumping to 100% first and
                // then showing the error looks like it actually finished.
                onProgress(100)
                QemuImgConvertResult(success = true, message = "", outputSize = size)
            } else {
                // ByteArrayOutputStream.toString(Charset) is API 33; String(bytes)
                // keeps the disk tool working on the API 26 floor.
                val err = String(errBuf.toByteArray(), Charsets.UTF_8).trim().takeLast(600)
                QemuImgConvertResult(
                    success = false,
                    message = "qemu-img exited $exit${if (err.isNotBlank()) ": $err" else ""}",
                    outputSize = size,
                )
            }
        } finally {
            if (currentProcess === proc) currentProcess = null
            if (proc.isAlive) {
                runCatching { proc.destroy() }
                runCatching { proc.waitFor(2, TimeUnit.SECONDS) }
                if (proc.isAlive) runCatching { proc.destroyForcibly() }
            }
            if (errThread.isAlive) runCatching { errThread.join(1000) }
        }
    }

    /**
     * Parse one \r-/\n-delimited stderr chunk from `qemu-img convert -p` for its
     * "(NN.NN/100%)" progress and forward it as a 0-100 int. Chunks without a
     * percentage (warnings, errors) are ignored — the caller accumulates those
     * into errBuf separately.
     */
    private fun emitProgress(chunk: String, onProgress: (Int) -> Unit) {
        val tail = chunk.substringAfterLast('\r').substringAfterLast('\n')
        val m = Regex("(\\d+(?:\\.\\d+)?)/100%").find(tail) ?: return
        onProgress(m.groupValues[1].toFloat().toInt().coerceIn(0, 100))
    }

    /** Runs `qemu-img check <image>`; the caller localizes the outcome. */
    suspend fun check(image: String): QemuImgCheckResult = withContext(Dispatchers.IO) {
        val exe = File(context.applicationInfo.nativeLibraryDir, "libqemu-img.so")
        if (!exe.exists()) return@withContext QemuImgCheckResult(ok = false, detail = "qemu-img not found")
        val pb = ProcessBuilder(exe.absolutePath, "check", image)
        pb.environment()["LD_LIBRARY_PATH"] = context.applicationInfo.nativeLibraryDir
        val proc = pb.start()
        val errBuf = ByteArrayOutputStream()
        val errThread = Thread { proc.errorStream.copyTo(errBuf) }.also { it.start() }
        val out = ByteArrayOutputStream()
        val outThread = Thread { proc.inputStream.copyTo(out) }.also { it.start() }
        try {
            proc.waitFor()
            errThread.join()
            outThread.join()
            val text = (String(out.toByteArray(), Charsets.UTF_8) + String(errBuf.toByteArray(), Charsets.UTF_8)).trim()
            if (proc.exitValue() != 0) {
                QemuImgCheckResult(ok = false, detail = "check failed (${proc.exitValue()}): ${text.takeLast(300)}")
            } else {
                QemuImgCheckResult(ok = true, detail = text.lines().firstOrNull { it.contains("No errors") } ?: "no errors reported")
            }
        } finally {
            if (proc.isAlive) {
                runCatching { proc.destroy() }
                runCatching { proc.waitFor(2, TimeUnit.SECONDS) }
                if (proc.isAlive) runCatching { proc.destroyForcibly() }
            }
        }
    }

    /**
     * The image's virtual size (the capacity the guest sees), or null when
     * qemu-img is missing or the image cannot be read. `info --output=json` is
     * used so a qcow2 reports its virtual size, not the physical file length.
     */
    suspend fun virtualSize(image: String): Long? = withContext(Dispatchers.IO) {
        val exe = File(context.applicationInfo.nativeLibraryDir, "libqemu-img.so")
        if (!exe.exists()) return@withContext null
        val pb = ProcessBuilder(exe.absolutePath, "info", "--output=json", image)
        pb.environment()["LD_LIBRARY_PATH"] = context.applicationInfo.nativeLibraryDir
        pb.redirectErrorStream(true)
        val proc = pb.start()
        try {
            val text = proc.inputStream.bufferedReader().readText()
            proc.waitFor()
            if (proc.exitValue() != 0) return@withContext null
            runCatching { JSONObject(text).getLong("virtual-size") }.getOrNull()
        } finally {
            if (proc.isAlive) {
                runCatching { proc.destroy() }
                runCatching { proc.waitFor(2, TimeUnit.SECONDS) }
                if (proc.isAlive) runCatching { proc.destroyForcibly() }
            }
        }
    }

    /**
     * Grows an image in place with `qemu-img resize`. The UI only offers
     * growth: qemu-img can shrink too, and that loses data. Returns null on
     * success, or the tool's output for the UI to show on failure.
     */
    suspend fun resize(image: String, newSize: Long): String? = withContext(Dispatchers.IO) {
        val exe = File(context.applicationInfo.nativeLibraryDir, "libqemu-img.so")
        if (!exe.exists()) return@withContext "qemu-img not found in APK (libqemu-img.so)"
        val pb = ProcessBuilder(exe.absolutePath, "resize", image, newSize.toString())
        pb.environment()["LD_LIBRARY_PATH"] = context.applicationInfo.nativeLibraryDir
        pb.redirectErrorStream(true)
        val proc = pb.start()
        try {
            val text = proc.inputStream.bufferedReader().readText()
            val code = proc.waitFor()
            if (code == 0) null else "resize failed ($code): " + text.trim().takeLast(400)
        } finally {
            if (proc.isAlive) {
                runCatching { proc.destroy() }
                runCatching { proc.waitFor(2, TimeUnit.SECONDS) }
                if (proc.isAlive) runCatching { proc.destroyForcibly() }
            }
        }
    }
}
