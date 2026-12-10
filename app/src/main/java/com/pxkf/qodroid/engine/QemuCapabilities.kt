package com.pxkf.qodroid.engine

import android.content.Context
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Capability probes for the bundled QEMU executables.
 *
 * QEMU has no "what do you support?" query, and guessing wrong is fatal: an
 * unavailable block-layer option aborts at option-parse time, before the VM
 * produces a single line of serial output. The user sees only
 *
 * ```
 * libqemu-system-aarch64.so: -drive file=...,aio=native: aio=native was
 * specified, but is not supported in this build.
 * ```
 *
 * and the VM never boots. So the only reliable check is to inspect the binary
 * itself, once per file, and cache the answer.
 */
object QemuCapabilities {

    /** Same names `QemuEngine` launches; kept here so the probe is self-contained. */
    private const val QEMU_AARCH64_NAME = "libqemu-system-aarch64.so"
    private const val QEMU_X86_64_NAME = "libqemu-system-x86_64.so"

    /**
     * block.c only compiles this diagnostic into builds configured WITHOUT
     * `--enable-linux-aio` (it sits in the `#else` of `CONFIG_LINUX_AIO`), so
     * finding the literal in the executable proves `aio=native` would abort the
     * launch. Absence means the build has native AIO and honours the option.
     */
    private const val NATIVE_AIO_UNSUPPORTED_MARKER =
        "aio=native was specified, but is not supported in this build"

    private val nativeAioCache = ConcurrentHashMap<String, Boolean>()

    /** The QEMU executable backing [arch]. */
    fun executableFor(context: Context, arch: VmArch): File = File(
        context.applicationInfo.nativeLibraryDir,
        if (arch == VmArch.X86_64) QEMU_X86_64_NAME else QEMU_AARCH64_NAME,
    )

    /**
     * Whether [binary] honours `aio=native`. Unknown/error means `false`: falling
     * back to `threads` always launches, while a wrong `true` costs a VM that
     * cannot start at all.
     */
    fun supportsNativeAio(binary: File): Boolean =
        nativeAioCache.getOrPut("${binary.absolutePath}@${binary.length()}") {
            binary.isFile && runCatching { !containsAscii(binary, NATIVE_AIO_UNSUPPORTED_MARKER) }
                .getOrDefault(false)
        }

    fun supportsNativeAio(context: Context, arch: VmArch): Boolean =
        supportsNativeAio(executableFor(context, arch))

    /** Streaming substring search over a binary, so a 78 MB .so never lands in RAM. */
    private fun containsAscii(file: File, marker: String): Boolean {
        if (!file.isFile) return false
        val needle = marker.toByteArray(Charsets.US_ASCII)
        if (needle.isEmpty()) return false
        val chunk = ByteArray(1 shl 16)
        // Last (needle.size - 1) bytes of each chunk are re-scanned with the next
        // one so a match straddling a chunk boundary is still found.
        val carrySize = needle.size - 1
        file.inputStream().buffered(chunk.size).use { input ->
            var carry = 0
            while (true) {
                val read = input.read(chunk, carry, chunk.size - carry)
                if (read <= 0) return false
                val filled = carry + read
                if (indexOf(chunk, filled, needle) >= 0) return true
                carry = if (filled > carrySize) {
                    chunk.copyInto(chunk, 0, filled - carrySize, filled)
                    carrySize
                } else {
                    filled
                }
            }
        }
    }

    private fun indexOf(haystack: ByteArray, filled: Int, needle: ByteArray): Int {
        val last = filled - needle.size
        if (last < 0) return -1
        outer@ for (start in 0..last) {
            for (i in needle.indices) {
                if (haystack[start + i] != needle[i]) continue@outer
            }
            return start
        }
        return -1
    }
}
