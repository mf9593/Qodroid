/*
 * Qodroid - Rootless Podman for Android
 * Copyright (C) 2024-2026 Podroid contributors
 */
package com.pxkf.qodroid.engine.ftp

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Minimal read/write FTP server that exposes a single directory to the VM.
 *
 * Why FTP and not SMB: the QEMU guest reaches the host through SLIRP at
 * `10.0.2.2`, where the **port is passed through unchanged**. FTP takes a
 * custom port, so `ftp://10.0.2.2:2121/` just works. Windows' SMB client, by
 * contrast, is hard-wired to 445 — and an Android app cannot bind below 1024.
 *
 * The listener binds loopback only: nothing on the LAN can reach it, but the
 * SLIRP user-net backend (which connects to 127.0.0.1 on the guest's behalf)
 * can. Passive-mode replies advertise [advertiseHost] = 10.0.2.2, because the
 * guest cannot dial the host's real address.
 */
class FtpServer(
    private val rootDir: File,
    private val port: Int = DEFAULT_PORT,
    private val advertiseHost: String = ADVERTISE_HOST,
    private val credentials: Credentials = Credentials.anonymous(),
) {
    data class Credentials(val user: String, val password: String) {
        val isAnonymous: Boolean get() = user.isEmpty() && password.isEmpty()

        fun accepts(user: String, password: String): Boolean =
            if (isAnonymous) true else this.user == user && this.password == password

        companion object {
            fun anonymous() = Credentials("", "")
        }
    }

    private var serverSocket: ServerSocket? = null
    private var scope: CoroutineScope? = null
    private var acceptJob: Job? = null
    private val sessions: MutableSet<Session> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    @Volatile
    private var running = false

    val isRunning: Boolean get() = running

    /** The URL a guest should open; `10.0.2.2` is the SLIRP host alias. */
    fun guestUrl(): String = "ftp://$advertiseHost:$port/"

    fun start() {
        if (running) return
        val ss = ServerSocket(port, 8, InetAddress.getByName("127.0.0.1"))
        serverSocket = ss
        val s = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = s
        running = true
        acceptJob = s.launch {
            while (isActive && running) {
                val client = try {
                    ss.accept()
                } catch (e: IOException) {
                    if (running) Log.w(TAG, "accept failed: ${e.message}")
                    break
                }
                launch {
                    val session = try {
                        Session(client)
                    } catch (e: Exception) {
                        Log.d(TAG, "session setup failed: ${e.message}")
                        runCatching { client.close() }
                        return@launch
                    }
                    if (!running) {
                        runCatching { session.cleanup() }
                        return@launch
                    }
                    sessions.add(session)
                    try {
                        session.serve()
                    } catch (e: Exception) {
                        Log.d(TAG, "session ended: ${e.message}")
                    } finally {
                        sessions.remove(session)
                    }
                }
            }
        }
        Log.i(TAG, "listening on 127.0.0.1:$port, root=${rootDir.absolutePath}")
    }

    fun stop() {
        running = false
        runCatching { serverSocket?.close() }
        serverSocket = null
        // Close every active control/data socket so sessions blocked in
        // readLine()/accept() wake up and release their threads/fds.
        val active = sessions.toList()
        sessions.clear()
        active.forEach { runCatching { it.cleanup() } }
        scope?.cancel()
        scope = null
        acceptJob = null
    }

    private inner class Session(private val socket: Socket) {
        private val out: OutputStream = socket.getOutputStream()
        private var cwd = "/"
        private var user = ""
        private var loggedIn = false
        private var type = 'A'
        private var passive: ServerSocket? = null
        private var renameFrom: File? = null

        private fun reply(code: Int, text: String) {
            out.write("$code $text\r\n".toByteArray(Charsets.UTF_8))
            out.flush()
        }

        private fun multiReply(code: Int, lines: List<String>) {
            if (lines.isEmpty()) {
                reply(code, "OK")
                return
            }
            val sb = StringBuilder()
            lines.forEachIndexed { i, line ->
                val sep = if (i == lines.lastIndex) " " else "-"
                sb.append(code).append(sep).append(line).append("\r\n")
            }
            out.write(sb.toString().toByteArray(Charsets.UTF_8))
            out.flush()
        }

        suspend fun serve() {
            try {
                reply(220, "Qodroid FTP ready")
                val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
                while (running) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) continue
                    val sp = line.indexOf(' ')
                    val cmd = (if (sp < 0) line else line.substring(0, sp)).uppercase(Locale.US)
                    val arg = if (sp < 0) "" else line.substring(sp + 1)
                    if (!handle(cmd, arg)) break
                }
            } finally {
                cleanup()
            }
        }

        @Synchronized
        fun cleanup() {
            runCatching { passive?.close() }
            passive = null
            runCatching { socket.close() }
        }

        private fun handle(cmd: String, arg: String): Boolean {
            when (cmd) {
                "USER" -> {
                    user = arg
                    if (credentials.isAnonymous) {
                        loggedIn = true
                        reply(230, "Anonymous login ok")
                    } else {
                        reply(331, "Password required")
                    }
                    return true
                }
                "PASS" -> {
                    if (credentials.accepts(user, arg)) {
                        loggedIn = true
                        reply(230, "Login ok")
                    } else {
                        reply(530, "Login incorrect")
                    }
                    return true
                }
                "QUIT" -> { reply(221, "Bye"); return false }
            }

            if (!loggedIn) {
                reply(530, "Please log in")
                return true
            }

            when (cmd) {
                "SYST" -> reply(215, "UNIX Type: L8")
                "FEAT" -> multiReply(211, listOf("Features:", " UTF8", " SIZE", " MDTM", " PASV", "End"))
                "OPTS" -> reply(200, "OK")
                "NOOP" -> reply(200, "OK")
                "TYPE" -> {
                    type = if (arg.uppercase(Locale.US).startsWith("A")) 'A' else 'I'
                    reply(200, "Type set to $type")
                }
                "PWD", "XPWD" -> reply(257, "\"$cwd\"")
                "CWD", "XCWD" -> changeDir(arg)
                "CDUP", "XCUP" -> changeDir("..")
                "PASV", "EPSV" -> enterPassive()
                "LIST", "NLST" -> sendListing(arg, namesOnly = cmd == "NLST")
                "RETR" -> sendFile(arg)
                "STOR" -> receiveFile(arg)
                "SIZE" -> {
                    val f = resolve(arg)
                    if (f != null && f.isFile) reply(213, f.length().toString())
                    else reply(550, "Not a file")
                }
                "MDTM" -> {
                    val f = resolve(arg)
                    if (f != null && f.exists()) {
                        val fmt = SimpleDateFormat("yyyyMMddHHmmss", Locale.US)
                        reply(213, fmt.format(Date(f.lastModified())))
                    } else {
                        reply(550, "No such file")
                    }
                }
                "DELE" -> fileOp(arg) { it.isFile && it.delete() }
                "MKD", "XMKD" -> {
                    val f = resolve(arg)
                    if (f == null) reply(550, "Invalid path")
                    else if (f.exists()) reply(550, "Already exists")
                    else if (f.mkdir()) reply(257, "\"${pathOf(f)}\"")
                    else reply(550, "Cannot create")
                }
                "RMD", "XRMD" -> fileOp(arg) { it.isDirectory && it.delete() }
                "RNFR" -> {
                    val f = resolve(arg)
                    if (f != null && f.exists()) {
                        renameFrom = f
                        reply(350, "Ready for RNTO")
                    } else {
                        reply(550, "No such file")
                    }
                }
                "RNTO" -> {
                    val from = renameFrom
                    renameFrom = null
                    val to = resolve(arg)
                    when {
                        from == null -> reply(503, "RNFR first")
                        to == null -> reply(550, "Invalid path")
                        from.renameTo(to) -> reply(250, "Renamed")
                        else -> reply(550, "Rename failed")
                    }
                }
                else -> reply(502, "Not implemented: $cmd")
            }
            return true
        }

        private fun fileOp(arg: String, op: (File) -> Boolean) {
            val f = resolve(arg)
            if (f == null) { reply(550, "Invalid path"); return }
            if (!f.exists()) { reply(550, "No such file"); return }
            if (op(f)) reply(250, "OK") else reply(550, "Failed")
        }

        private fun changeDir(arg: String) {
            val target = resolve(arg)
            if (target != null && target.isDirectory) {
                cwd = pathOf(target)
                reply(250, "Directory changed to $cwd")
            } else {
                reply(550, "No such directory")
            }
        }

        private fun pathOf(f: File): String {
            val root = rootDir.canonicalPath
            val p = f.canonicalPath
            val rel = if (p.length > root.length) p.substring(root.length) else ""
            return if (rel.isEmpty()) "/" else rel.replace(File.separatorChar, '/')
        }

        /** Resolve a client path inside [rootDir], or null if it escapes the root. */
        private fun resolve(arg: String): File? {
            val cleaned = arg.trim().trim('"').replace('\\', '/')
            val base = if (cleaned.startsWith("/")) {
                File(rootDir, cleaned)
            } else {
                File(rootDir, cwd.trimEnd('/') + "/" + cleaned)
            }
            return try {
                val canonical = base.canonicalFile
                val root = rootDir.canonicalFile
                if (canonical.path == root.path || canonical.path.startsWith(root.path + File.separator)) {
                    canonical
                } else {
                    null
                }
            } catch (e: IOException) {
                null
            }
        }

        private fun enterPassive(): Boolean {
            runCatching { passive?.close() }
            return try {
                val ps = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
                passive = ps
                val p = ps.localPort
                // The guest can only reach the SLIRP host alias, never 127.0.0.1.
                reply(227, "Entering Passive Mode (${advertiseHost.replace('.', ',')},${p / 256},${p % 256})")
                true
            } catch (e: IOException) {
                reply(425, "Cannot open data connection")
                false
            }
        }

        private fun withData(block: (Socket) -> Unit) {
            val ps = passive
            if (ps == null) { reply(425, "Use PASV first"); return }
            passive = null
            try {
                ps.soTimeout = DATA_TIMEOUT_MS
                ps.use { server ->
                    reply(150, "Opening data connection")
                    server.accept().use { d ->
                        d.soTimeout = DATA_TIMEOUT_MS
                        block(d)
                    }
                }
                reply(226, "Transfer complete")
            } catch (e: IOException) {
                Log.d(TAG, "data connection failed: ${e.message}")
                runCatching { reply(426, "Transfer aborted") }
            }
        }

        private fun sendListing(arg: String, namesOnly: Boolean) {
            val dir = if (arg.isBlank() || arg.startsWith("-")) File(rootDir, cwd) else resolve(arg)
            if (dir == null || !dir.isDirectory) { reply(550, "No such directory"); return }
            val entries = dir.listFiles()
            if (entries == null) { reply(550, "Cannot read directory"); return }
            val lines = entries.sortedBy { it.name.lowercase(Locale.US) }.map { f ->
                if (namesOnly) {
                    f.name
                } else {
                    val kind = if (f.isDirectory) "d" else "-"
                    val size = if (f.isDirectory) 0 else f.length()
                    val stamp = SimpleDateFormat("MMM dd HH:mm", Locale.US).format(Date(f.lastModified()))
                    "$kind" + "rw-r--r--   1 ftp ftp " + String.format(Locale.US, "%12d", size) +
                        " $stamp ${f.name}"
                }
            }
            // Windows Explorer expects CRLF line endings.
            withData { d ->
                d.getOutputStream().apply {
                    write((lines.joinToString("\r\n") + "\r\n").toByteArray(Charsets.UTF_8))
                    flush()
                }
            }
        }

        private fun sendFile(arg: String) {
            val f = resolve(arg)
            if (f == null || !f.isFile) { reply(550, "No such file"); return }
            withData { d ->
                val os = d.getOutputStream()
                FileInputStream(f).use { it.copyTo(os, DEFAULT_BUFFER_SIZE) }
                os.flush()
            }
        }

        private fun receiveFile(arg: String) {
            val f = resolve(arg)
            if (f == null) { reply(550, "Invalid path"); return }
            f.parentFile?.mkdirs()
            withData { d ->
                FileOutputStream(f).use { out -> d.getInputStream().copyTo(out, DEFAULT_BUFFER_SIZE) }
            }
        }
    }

    companion object {
        private const val TAG = "QodroidFtp"
        const val DEFAULT_PORT = 2121
        const val ADVERTISE_HOST = "10.0.2.2"
        private const val DATA_TIMEOUT_MS = 20_000
    }
}
