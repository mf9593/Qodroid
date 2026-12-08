/*
 * Qodroid - Rootless Podman for Android
 * Copyright (C) 2024-2026 Podroid contributors
 */
package com.pxkf.qodroid.engine

import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.io.BufferedOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction

/**
 * Reads the guest serial console (serial.sock = ttyAMA0) for one VM run and
 * turns the byte stream into: console.log on disk, the [consoleText] flow, and
 * [BootStageDetector] feeds. One instance per VM run; owns its console buffer.
 *
 * Transport: NO read timeout. read() blocks; the loop ends only on real EOF or
 * when [release] closes the socket (from QemuEngine.cleanup() on stop/exit).
 * Indefinite silence is normal under `quiet` and is harmless. The old soTimeout
 * + `catch (SocketTimeoutException)` was a bug: LocalSocket never throws that
 * class on a read timeout - it surfaces a generic IOException - so a multi-second
 * console-silence gap broke the loop after ~3s and starved boot detection.
 */
class QemuBootMonitor(
    private val serialSockPath: String,
    private val consoleLog: File,
    private val detector: BootStageDetector,
    private val consoleText: MutableStateFlow<String>,
    private val socketReadyTimeoutMs: Long,
    /** true (default) truncates console.log on every start; false appends so
     *  the previous boots' console output is kept. */
    private val clearLog: Boolean = true,
) {
    private val maxConsoleSize = 64 * 1024
    private val consoleBuilder = StringBuilder()
    @Volatile private var socket: LocalSocket? = null

    /** Wait for the sock file, connect, run the read loop on [scope]. */
    fun connectAndRun(scope: CoroutineScope, isAlive: () -> Boolean) {
        scope.launch {
            val sockFile = File(serialSockPath)
            var waited = 0L
            while (waited < socketReadyTimeoutMs && !sockFile.exists() && isAlive()) {
                delay(100); waited += 100
            }
            if (!sockFile.exists()) {
                Log.w(TAG, "serial.sock not found after ${waited}ms - boot detection disabled")
                return@launch
            }
            val sock = LocalSocket()
            try {
                sock.connect(LocalSocketAddress(serialSockPath, LocalSocketAddress.Namespace.FILESYSTEM))
                socket = sock
                Log.d(TAG, "Boot monitor connected to serial.sock")
            } catch (e: Exception) {
                Log.w(TAG, "Boot monitor could not connect to serial.sock: ${e.message}")
                runCatching { sock.close() }
                return@launch
            }
            try {
                runLoop(sock.inputStream)
            } finally {
                runCatching { sock.close() }
                socket = null
                Log.d(TAG, "Boot monitor disconnected")
            }
        }
    }

    /**
     * Drive the read loop from any InputStream. Test seam: no LocalSocket, no
     * coroutines, fully synchronous and JVM-unit-testable. Ends on EOF (read
     * returns < 0) or any read exception (socket closed by [release]).
     */
    internal fun runLoop(input: InputStream) {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE)
        val byteBuf = ByteBuffer.allocate(8192)
        val charBuf = CharBuffer.allocate(8192)
        if (clearLog) consoleLog.delete()
        // Buffered: writing + flush()ing a 4KB chunk to disk on every serial read
        // during boot meant a syscall (and a disk touch) per chunk. Let the 8KB
        // buffer coalesce them; it flushes on close / when full.
        BufferedOutputStream(FileOutputStream(consoleLog, !clearLog)).use { logOut ->
            val readBuf = ByteArray(4096)
            var lastEmitMs = 0L
            while (true) {
                val n = try { input.read(readBuf) } catch (_: Exception) { break }
                if (n < 0) break

                logOut.write(readBuf, 0, n)

                // Streaming UTF-8 decode; carry leftover undecoded bytes via compact().
                byteBuf.put(readBuf, 0, n)
                byteBuf.flip()
                decoder.decode(byteBuf, charBuf, false)
                byteBuf.compact()
                charBuf.flip()
                if (charBuf.hasRemaining()) {
                    consoleBuilder.append(charBuf)
                    if (consoleBuilder.length > maxConsoleSize) {
                        consoleBuilder.delete(0, consoleBuilder.length - maxConsoleSize)
                    }
                    // Boot output arrives in dozens of small chunks per second.
                    // Emitting a fresh 64KB String + recomposing the log view on
                    // EVERY chunk burned CPU/GC exactly when the guest is busiest.
                    // Throttle the UI-facing flow to ~4/s; boot detection still
                    // gets every byte via detector.feed below.
                    val now = System.currentTimeMillis()
                    if (now - lastEmitMs >= CONSOLE_EMIT_MS) {
                        lastEmitMs = now
                        consoleText.value = consoleBuilder.toString()
                    }
                }
                charBuf.clear()

                detector.feed(readBuf, n)
            }
        }
        // Final snapshot so the log viewer shows everything, including the tail
        // that arrived inside the last throttle window.
        consoleText.value = consoleBuilder.toString()
    }

    /** Close the socket so a blocked read() returns; idempotent. */
    fun release() {
        val sock = socket ?: return
        socket = null
        runCatching {
            sock.shutdownInput()
            sock.shutdownOutput()
            sock.close()
        }
    }

    private companion object {
        const val TAG = "QemuBootMonitor"
        /** Throttle for the UI-facing consoleText flow (boot detection stays per-read). */
        const val CONSOLE_EMIT_MS = 250L
    }
}
