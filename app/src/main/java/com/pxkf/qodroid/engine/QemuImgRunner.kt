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
        onProgress: (Long) -> Unit = {},
    ): QemuImgConvertResult = withContext(Dispatchers.IO) {
        val exe = File(context.applicationInfo.nativeLibraryDir, "libqemu-img.so")
        if (!exe.exists()) {
            return@withContext QemuImgConvertResult(
                success = false,
                message = "qemu-img not found in APK (libqemu-img.so)",
            )
        }

        val args = mutableListOf(exe.absolutePath, "convert")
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
        val errThread = Thread { proc.errorStream.copyTo(errBuf) }.also { it.start() }

        // Poll the output file size so the UI can show live progress. qemu-img
        // convert has no machine-readable progress channel (only terminal-style
        // \r progress on stderr with -p), so the growing output size is the
        // cheapest honest proxy.
        while (proc.isAlive) {
            onProgress(File(output).length())
            delay(500)
        }
        errThread.join()
        currentProcess = null
        val exit = proc.exitValue()
        val size = File(output).length()
        onProgress(size)

        if (exit == 0) {
            QemuImgConvertResult(success = true, message = "", outputSize = size)
        } else {
            val err = errBuf.toString(Charsets.UTF_8).trim().takeLast(600)
            QemuImgConvertResult(
                success = false,
                message = "qemu-img exited $exit${if (err.isNotBlank()) ": $err" else ""}",
                outputSize = size,
            )
        }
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
        proc.waitFor()
        errThread.join()
        outThread.join()
        val text = (out.toString(Charsets.UTF_8) + errBuf.toString(Charsets.UTF_8)).trim()
        if (proc.exitValue() != 0) {
            QemuImgCheckResult(ok = false, detail = "check failed (${proc.exitValue()}): ${text.takeLast(300)}")
        } else {
            QemuImgCheckResult(ok = true, detail = text.lines().firstOrNull { it.contains("No errors") } ?: "no errors reported")
        }
    }
}
