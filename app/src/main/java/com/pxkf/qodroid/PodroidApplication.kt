/*
 * Qodroid - Rootless Podman for Android
 * Copyright (C) 2024-2026 Podroid contributors
 *
 * Application class — extracts QEMU, kernel, and initrd assets on first run
 * (and on app upgrade when the install-time stamp drifts).
 */
package com.pxkf.qodroid

import android.app.Application
import android.os.Build
import android.util.Log
import com.pxkf.qodroid.engine.QemuCapabilities
import com.pxkf.qodroid.engine.VmArch
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@HiltAndroidApp
class PodroidApplication : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Completion signal for asset extraction. The VM launch path
    // (PodroidService.launchPodroid) reads the extracted files synchronously,
    // so it MUST await this before starting the engine — see awaitAssetsReady.
    // Completed (never failed) in extractAssets' finally so a waiter can never
    // hang even if extraction throws; intactness is enforced by the size-check
    // in QemuEngine/AvfEngine's own asset reads, not by this signal.
    private val assetsReady = CompletableDeferred<Unit>()

    override fun onCreate() {
        super.onCreate()
        installCrashHandler()
        exemptHiddenApi()
        // Extract off the main thread: the squashfs alone is ~225 MB and
        // blocking onCreate on first install/upgrade would ANR the cold start.
        // Then warm the QEMU capability cache (still off the main thread):
        // ControlProvider.call() runs on a Binder thread, and its first qemu-get
        // probes the bundled QEMU binary for aio=native support — a cold probe
        // streams the whole ~40 MB .so, which can park a Binder thread for
        // seconds on slow storage. Pre-warming both architectures here means the
        // first `adb shell content call qemu-get` hits the in-memory cache.
        appScope.launch {
            extractAssets()
            warmQemuCapabilityCache()
        }
    }

    private fun warmQemuCapabilityCache() {
        for (arch in VmArch.entries) {
            runCatching { QemuCapabilities.supportsNativeAio(this, arch) }
                .onFailure { Log.w(TAG, "QEMU capability warmup failed for $arch", it) }
        }
    }

    /**
     * Suspends until the bundled assets (qemu/, kernel, initrd, squashfs) have
     * finished extracting to [filesDir]. The foreground service awaits this
     * before launching the VM so QEMU/AVF never read a partial or missing file.
     */
    suspend fun awaitAssetsReady() = assetsReady.await()

    /**
     * Install a global uncaught-exception handler that appends the crash
     * stack trace to filesDir/crash.log before handing the crash back to the
     * default handler (which still kills the process / shows the system
     * dialog). The About → View logs screen reads this file, so a crash like
     * "switching to Windows" becomes visible instead of being lost when the
     * process dies.
     */
    private fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                val file = File(filesDir, "crash.log")
                val sw = StringWriter()
                PrintWriter(sw).use { throwable.printStackTrace(it) }
                val entry = buildString {
                    appendLine("=== Crash @ ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", java.util.Locale.US).format(java.util.Date())} ===")
                    appendLine("Thread: ${thread.name}")
                    appendLine(sw.toString())
                    appendLine()
                }
                file.appendText(entry)
                Log.e(TAG, "Captured crash: ${throwable.javaClass.simpleName}: ${throwable.message}")
            }
            // Always chain to the previous handler so the process still dies
            // normally and the system crash dialog appears.
            previous?.uncaughtException(thread, throwable)
            // Fallback: if there was no previous handler, rethrow on the main
            // thread so the process terminates instead of hanging.
            if (previous == null) {
                android.os.Process.killProcess(android.os.Process.myPid())
            }
        }
    }
    // Android 14+ hides @SystemApi reflection lookups (returning NoSuchMethod
    // even via getDeclared*). Prefixes needing exemption:
    //   - Landroid/system/virtualmachine/ — AVF framework (AvfDiagnostics + AvfEngine)
    //   - Landroid/system/virtualizationservice/ — AVF AIDL parcelables
    //     (CpuOptions, VirtualMachineRawConfig, IVirtualizationService) used by
    //     AvfReflect's explicit-vCPU-count hook (issue #29).
    //   - Ljava/net/UnixDomainSocketAddress — ConsoleFanout needs UDS.of(String)
    //     which Android marks BLOCKED for untrusted_app even though the class
    //     itself is on the bootclasspath.
    // No-op on sub-P; the exemption itself never throws.
    private fun exemptHiddenApi() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        runCatching {
            HiddenApiBypass.addHiddenApiExemptions(
                "Landroid/system/virtualmachine/",
                "Landroid/system/virtualizationservice/",
                "Landroid/system/UnixSocketAddress",
                "Ljava/net/UnixDomainSocketAddress",
            )
        }.onFailure { Log.w(TAG, "HiddenApiBypass exemption failed", it) }
    }

    private fun extractAssets() {
        try {
            // Asset extraction has a self-healing version stamp: on every install
            // or upgrade `packageInfo.lastUpdateTime` changes, so we record it in
            // `.assets_stamp` and force a re-copy on mismatch. Pure size checks
            // are deceiving because `mksquashfs -all-root -noappend` is
            // deterministic — changing service scripts inside the rootfs can
            // produce a byte-identical-size file with different content, which
            // older extraction logic silently kept stale.
            val stampFile = File(filesDir, ".assets_stamp")
            val currentStamp = runCatching {
                packageManager.getPackageInfo(packageName, 0).lastUpdateTime
            }.getOrDefault(0L).toString()
            val previousStamp = runCatching { stampFile.readText() }.getOrDefault("")
            val forceCopy = previousStamp != currentStamp
            if (forceCopy) {
                Log.i(TAG, "asset stamp drift ($previousStamp → $currentStamp) — forcing re-extract")
            }

            // Drop any .tmp files left by a process killed mid-copy so they
            // can't accumulate or shadow a fresh atomic write.
            deleteStaleTmpFiles(filesDir)

            // Fan out the four top-level extractions across a small thread pool.
            // Disk-write throughput is the bottleneck for the squashfs (~225 MB),
            // but decompression, asset-FD lookup, and the skip-when-already-
            // complete check all overlap usefully across threads. Runs on a
            // background coroutine (not the main thread); the VM launch path
            // awaits awaitAssetsReady.
            val tasks: List<() -> Unit> = listOf(
                { copyAssetDir("qemu", filesDir, forceCopy) },
                { copyAssetIfNeeded("vmlinuz-virt", File(filesDir, "vmlinuz-virt"), forceCopy) },
                { copyAssetIfNeeded("initrd.img", File(filesDir, "initrd.img"), forceCopy) },
                { copyAssetIfNeeded("alpine-rootfs.squashfs", File(filesDir, "alpine-rootfs.squashfs"), forceCopy) },
            )
            val pool = Executors.newFixedThreadPool(tasks.size.coerceAtMost(4))
            var allSucceeded = true
            try {
                // invokeAll blocks until every Callable finishes (or times out).
                // Each Callable wraps the task so a thrown exception is captured
                // in the returned Future rather than killing the worker silently.
                val futures = pool.invokeAll(tasks.map { task ->
                    java.util.concurrent.Callable<Unit> { task() }
                })
                for (f in futures) {
                    try { f.get() } catch (e: Exception) {
                        // copyAssetIfNeeded already logs its own failures and
                        // rethrows; this catches the propagated exception so
                        // one failed asset doesn't stop the others.
                        Log.w(TAG, "Asset extraction task failed", e)
                        allSucceeded = false
                    }
                }
            } finally {
                pool.shutdown()
                if (!pool.awaitTermination(30, TimeUnit.SECONDS)) {
                    pool.shutdownNow()
                    allSucceeded = false
                }
            }

            // Commit the new stamp ONLY if every extraction task succeeded.
            // Writing it after a failed copy (e.g. squashfs copy failed on an
            // upgrade: disk full, killed mid-copy) would mark the OLD file as
            // current — and because mksquashfs is deterministic the size check
            // can't catch it either, so a stale rootfs would boot forever. On
            // failure we leave the stamp stale so the next launch re-extracts.
            if (allSucceeded) {
                runCatching { stampFile.writeText(currentStamp) }
                    .onFailure { Log.w(TAG, "Failed to write assets stamp", it) }
            } else {
                Log.w(TAG, "asset extraction incomplete — leaving stamp stale to force re-extract next launch")
            }
        } finally {
            // Always release waiters — a failed/partial extract is detected by
            // the per-file size-check on the next read, not by hanging here.
            assetsReady.complete(Unit)
        }
    }

    /** Recursively removes leftover `<name>.tmp` files under [dir]. */
    private fun deleteStaleTmpFiles(dir: File) {
        val children = dir.listFiles() ?: return
        for (child in children) {
            if (child.isDirectory) {
                deleteStaleTmpFiles(child)
            } else if (child.name.endsWith(TMP_SUFFIX)) {
                runCatching { child.delete() }
            }
        }
    }

    /**
     * Copies an asset to destFile unless it's already complete: destFile
     * exists, forceCopy (install-stamp drift) is false, and either the size
     * is unknown (assets.openFd() throws for the compressed assets shipped
     * here: squashfs/initrd/kernel/qemu, so this is the common case) or it
     * matches. Copies are atomic (tmp + fsync + rename), so an existing
     * destination file is always complete, never partial. A stamp mismatch
     * on upgrade is what forces a re-copy of same-size-but-different-content
     * files (`mksquashfs` is deterministic, so size-only checks would
     * silently keep a stale copy and the VM would boot the old rootfs).
     * Exceptions from the copy propagate to the caller so the stamp is not
     * committed after a failed extraction.
     *
     * If the asset is not bundled in the APK (Linux payload may be imported
     * externally), skips silently — the file is expected to arrive via
     * [importLinuxAssets] instead.
     */
    private fun copyAssetIfNeeded(assetPath: String, destFile: File, forceCopy: Boolean) {
        val assetSize = try { assets.openFd(assetPath).use { it.length } } catch (_: Exception) { -1L }
        // openFd() throws for COMPRESSED assets (everything under qemu/ ships
        // compressed), so its failure cannot distinguish "not bundled in the
        // APK" from "bundled but compressed". Probe by actually opening the
        // entry: FileNotFoundException means genuinely absent. Without this a
        // fresh files/ (clear-data, first install) never received the QEMU
        // firmware and every VM start failed its VGA/OVMF preflight.
        val bundled = try {
            assets.open(assetPath).use { true }
        } catch (_: java.io.FileNotFoundException) {
            false
        }
        if (!bundled) {
            // Linux payload may be imported externally — skip silently; the VM
            // launch path surfaces a clear error if a mode needs this file.
            Log.i(TAG, "$assetPath not bundled in APK — expecting external import")
            return
        }
        if (assetPath in GUEST_STATE_ASSETS && destFile.exists()) {
            // UEFI variable stores are writable guest state: the firmware and the
            // guest OS write boot entries, Secure Boot keys and boot order into
            // them at runtime. The APK copy is only a first-run template, so an
            // existing store must survive every re-extract (each install/upgrade
            // forces a copy) — otherwise an APK update silently resets the
            // guest's NVRAM and Windows loses its boot entries. Clear app data
            // to get the pristine template back.
            Log.i(TAG, "$assetPath kept — existing UEFI varstore is guest state")
            return
        }
        if (!forceCopy && destFile.exists() && (assetSize < 0 || destFile.length() == assetSize)) return

        destFile.parentFile?.mkdirs()
        try {
            copyAssetAtomically(assetPath, destFile)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to extract $assetPath", e)
            throw e
        }
    }

    /**
     * Walks an asset directory tree and mirrors it under destDir, delegating
     * each file to [copyAssetIfNeeded]. Exceptions from a file copy propagate
     * up through this walk to the caller.
     */
    private fun copyAssetDir(assetPath: String, destDir: File, forceCopy: Boolean) {
        val entries = assets.list(assetPath) ?: return
        for (entry in entries) {
            val src = "$assetPath/$entry"
            val dest = File(destDir, entry)
            val subEntries = assets.list(src)
            if (subEntries != null && subEntries.isNotEmpty()) {
                dest.mkdirs()
                copyAssetDir(src, dest, forceCopy)
            } else {
                copyAssetIfNeeded(src, dest, forceCopy)
            }
        }
    }

    /**
     * Streams [assetPath] to `<destFile>.tmp`, fsyncs the data to disk, then
     * atomically renames it onto [destFile]. The final canonical path therefore
     * only ever holds a fully-written file — an async reader (the VM launch)
     * never sees a half-written squashfs/kernel. Throws on any failure so the
     * caller logs it and the stale/missing file is caught by the next size-check.
     */
    private fun copyAssetAtomically(assetPath: String, destFile: File) {
        val tmpFile = File(destFile.parentFile, destFile.name + TMP_SUFFIX)
        try {
            assets.open(assetPath).use { input ->
                java.io.FileOutputStream(tmpFile).use { output ->
                    input.copyTo(output)
                    output.flush()
                    output.fd.sync()
                }
            }
            if (!tmpFile.renameTo(destFile)) {
                throw java.io.IOException("atomic rename ${tmpFile.name} -> ${destFile.name} failed")
            }
        } catch (e: Exception) {
            runCatching { tmpFile.delete() }
            throw e
        }
    }

    companion object {
        private const val TAG = "PodroidApp"
        private const val TMP_SUFFIX = ".tmp"

        /**
         * Extracted assets that are writable guest state rather than read-only
         * payload. [copyAssetIfNeeded] never overwrites these once present.
         */
        private val GUEST_STATE_ASSETS = setOf("qemu/AAVMF_VARS.fd", "qemu/OVMF_VARS.fd")

        /** Linux payload files that may be imported externally (not bundled in APK). */
        val LINUX_ASSET_FILES = listOf("vmlinuz-virt", "initrd.img", "alpine-rootfs.squashfs")

        /**
         * Result of importing a single Linux archive: which of the expected
         * payload files the archive actually contained.
         */
        data class LinuxArchiveResult(
            val imported: List<String>,
            val missing: List<String>,
        ) {
            val complete: Boolean get() = missing.isEmpty()
        }

        /**
         * Import the whole Linux payload from a single `.tar.gz` archive instead
         * of three separate file pickers. The archive is expected to contain the
         * [LINUX_ASSET_FILES] at its root (subdirectories are tolerated — the
         * basename is matched). Each extracted member is written atomically via
         * [importLinuxAsset]; unknown files are skipped so a distribution's
         * extra metadata doesn't break the import.
         *
         * The caller must close [input]. Missing members are reported in the
         * result rather than failing the whole import, so a partial archive is
         * surfaced to the user instead of silently writing half a payload.
         */
        fun importLinuxArchive(context: android.content.Context, input: java.io.InputStream): LinuxArchiveResult {
            val found = mutableListOf<String>()
            java.util.zip.GZIPInputStream(input.buffered()).use { gz ->
                var header = ByteArray(TAR_BLOCK)
                // Tar is a sequence of 512-byte blocks: a header followed by the
                // file content padded to a block multiple, terminated by two
                // zero blocks (or EOF).
                while (true) {
                    if (!readFull(gz, header)) break
                    if (header.all { it == 0.toByte() }) break // end-of-archive block

                    val name = parseTarName(header).substringAfterLast('/')
                    val size = parseTarSize(header)
                    val typeFlag = header[156].toInt()

                    if (name in LINUX_ASSET_FILES && (typeFlag == 0 || typeFlag == '0'.code)) {
                        // Regular file we want — stream exactly `size` bytes into
                        // the atomic importer, then skip the padding to the next
                        // 512-byte boundary.
                        val imported = importLinuxAsset(context, name, LimitedInputStream(gz, size))
                        if (imported) found.add(name)
                        skipFully(gz, ((size + TAR_BLOCK - 1) / TAR_BLOCK) * TAR_BLOCK - size)
                    } else {
                        // Not a payload file (directory, metadata, other distro
                        // file) — skip its content block-aligned.
                        skipFully(gz, ((size + TAR_BLOCK - 1) / TAR_BLOCK) * TAR_BLOCK)
                    }
                }
            }
            val missing = LINUX_ASSET_FILES.filter { it !in found }
            return LinuxArchiveResult(found, missing)
        }

        private const val TAR_BLOCK = 512

        /** Read exactly [buf].size bytes; false only on clean EOF before any byte. */
        private fun readFull(input: java.io.InputStream, buf: ByteArray): Boolean {
            var off = 0
            while (off < buf.size) {
                val n = input.read(buf, off, buf.size - off)
                if (n < 0) return off == 0
                off += n
            }
            return true
        }

        /** Tar name field: up to 100 bytes, NUL-terminated. */
        private fun parseTarName(header: ByteArray): String {
            var end = 0
            while (end < 100 && header[end] != 0.toByte()) end++
            return String(header, 0, end, Charsets.UTF_8).trim()
        }

        /** Tar size field: 12 octal bytes at offset 124, NUL/space terminated. */
        private fun parseTarSize(header: ByteArray): Long {
            var size = 0L
            for (i in 124 until 136) {
                val b = header[i].toInt() and 0xFF
                if (b == 0 || b == ' '.code) break
                size = (size shl 3) or (b - '0'.code).toLong()
            }
            return size
        }

        /** Skip [n] bytes, tolerating streams that skip short. */
        private fun skipFully(input: java.io.InputStream, n: Long) {
            var remaining = n
            val scratch = ByteArray(8192)
            while (remaining > 0) {
                val skipped = input.skip(remaining)
                if (skipped > 0) {
                    remaining -= skipped
                } else {
                    val read = input.read(scratch, 0, minOf(scratch.size.toLong(), remaining).toInt())
                    if (read < 0) break
                    remaining -= read
                }
            }
        }

        /** Bounds an underlying stream to [count] bytes for one tar member. */
        private class LimitedInputStream(
            private val inner: java.io.InputStream,
            private val count: Long,
        ) : java.io.InputStream() {
            private var remaining = count
            override fun read(): Int =
                if (remaining <= 0) -1 else {
                    val b = inner.read()
                    if (b >= 0) remaining--
                    b
                }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (remaining <= 0) return -1
                val n = inner.read(b, off, minOf(len.toLong(), remaining).toInt())
                if (n > 0) remaining -= n
                return n
            }

            override fun available(): Int = minOf(inner.available().toLong(), remaining).toInt()
        }

        /**
         * Check whether the Linux payload has been imported (all three files present).
         * AVF and QEMU LINUX mode require these; QEMU WINDOWS mode does not.
         */
        fun hasLinuxAssets(context: android.content.Context): Boolean {
            return LINUX_ASSET_FILES.all { name ->
                File(context.filesDir, name).let { it.exists() && it.length() > 0 }
            }
        }

        /**
         * Import a single Linux payload file from an external source.
         * Writes atomically (tmp + fsync + rename) to [context.filesDir]/[fileName].
         * Caller must close [input]. Returns true on success.
         */
        fun importLinuxAsset(context: android.content.Context, fileName: String, input: java.io.InputStream): Boolean {
            if (fileName !in LINUX_ASSET_FILES) return false
            val destFile = File(context.filesDir, fileName)
            val tmpFile = File(context.filesDir, fileName + TMP_SUFFIX)
            return try {
                tmpFile.parentFile?.mkdirs()
                java.io.FileOutputStream(tmpFile).use { output ->
                    input.copyTo(output)
                    output.flush()
                    output.fd.sync()
                }
                if (!tmpFile.renameTo(destFile)) {
                    throw java.io.IOException("atomic rename ${tmpFile.name} -> ${destFile.name} failed")
                }
                true
            } catch (e: Exception) {
                runCatching { tmpFile.delete() }
                Log.w(TAG, "Failed to import $fileName", e)
                false
            }
        }

        /** Read by the About → View logs screen to surface captured crashes. */
        fun readCrashLog(context: android.content.Context): String? {
            val file = File(context.filesDir, "crash.log")
            if (!file.exists() || file.length() == 0L) return null
            return runCatching { file.readText() }.getOrNull()
        }
    }
}
