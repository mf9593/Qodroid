/*
 * Qodroid - Rootless Podman for Android
 * Copyright (C) 2024-2026 Podroid contributors
 */
package com.pxkf.qodroid.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.PowerManager
import android.os.StatFs
import android.os.SystemClock
import android.system.Os
import android.text.format.Formatter
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.pxkf.qodroid.MainActivity
import com.pxkf.qodroid.PodroidApplication
import com.pxkf.qodroid.R
import com.pxkf.qodroid.engine.QemuImgRunner
import com.pxkf.qodroid.util.TarGzWriter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.GZIPOutputStream

/** Live state of the copy owned by [DiskCopyService]. */
data class DiskCopyState(
    val running: Boolean = false,
    val sourcePath: String = "",
    val destPath: String = "",
    val progressBytes: Long = 0L,
    val totalBytes: Long = 0L,
    /** True when this job copies an image *out* of app storage instead of in. */
    val isExport: Boolean = false,
    val donePath: String? = null,
    val error: String? = null,
)

/**
 * Foreground service that copies a disk image in or out of app-internal storage.
 *
 * [ACTION_START] copies *in* and converts to raw (see [runCopy]); [ACTION_EXPORT]
 * copies *out* to shared storage byte-for-byte, so the guest can be kept after
 * the app is uninstalled — app-internal storage dies with the app, and there is
 * no way to get a 40 GB image back afterwards.
 *
 * A multi-GB copy must not run in a viewModelScope: once the screen is gone the
 * process is cpuset-limited to the efficiency cores and the coroutine dies with
 * the backstack entry. Foreground service + WakeLock keeps it at full priority
 * and puts progress (with cancel) in the shade — same reasoning as
 * [DiskImageConvertService].
 */
class DiskCopyService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var wakeLock: PowerManager.WakeLock? = null
    private var notificationBuilder: NotificationCompat.Builder? = null
    private var notificationTitle: String = ""
    private var lastNotifyMs = 0L

    @Volatile private var cancelled = false

    /** True from the moment a copy/export is accepted until its task ends.
     *  StateFlow is updated asynchronously inside the worker, so it cannot
     *  serialize two onStartCommand deliveries by itself. */
    private val busy = AtomicBoolean(false)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START, ACTION_EXPORT -> {
                val export = intent.action == ACTION_EXPORT
                val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                } else {
                    0
                }
                notificationTitle = getString(
                    if (export) R.string.disk_library_export_notif_title
                    else R.string.disk_library_copy_notif_title
                )
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    buildNotification(notificationTitle),
                    fgType,
                )
                // A second START while a copy is in flight must not spawn a
                // parallel writer against the same destination. Claim the
                // service-level flag synchronously here, before the worker's
                // coroutine has a chance to publish running=true.
                if (!busy.compareAndSet(false, true)) return START_NOT_STICKY
                val source = intent.getStringExtra(EXTRA_SOURCE)
                val dest = intent.getStringExtra(EXTRA_DEST)
                if (source.isNullOrBlank() || dest.isNullOrBlank()) {
                    busy.set(false)
                    stopForegroundCompat()
                    stopSelf()
                    return START_NOT_STICKY
                }
                acquireWakeLock()
                runCopy(source, dest, export)
            }
            ACTION_EXPORT_ALPINE -> {
                val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                } else {
                    0
                }
                notificationTitle = getString(R.string.alpine_backup_notif_title)
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    buildNotification(notificationTitle),
                    fgType,
                )
                if (!busy.compareAndSet(false, true)) return START_NOT_STICKY
                acquireWakeLock()
                runAlpineExport()
            }
            ACTION_CANCEL -> cancelled = true
            else -> {
                stopSelf()
                return START_NOT_STICKY
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        // Stop an in-flight tar export on its next chunk and kill qemu-img.
        cancelled = true
        busy.set(false)
        releaseWakeLock()
        serviceScope.cancel()
    }

    private fun runCopy(sourcePath: String, destPath: String, export: Boolean) {
        cancelled = false
        val runner = QemuImgRunner(this)
        serviceScope.launch {
            // Wrap the WHOLE body so an exception on the pre-flight path (the
            // StatFs reads in allocatedBytes()/exportPreflight(), or mkdirs)
            // still reaches the teardown in `finally`. Without this net such an
            // exception killed the coroutine above the releaseWakeLock/
            // stopForegroundCompat/stopSelf calls and leaked the partial
            // wakelock + stuck the foreground notification.
            try {
                val sourceFile = File(sourcePath)
                // An exported raw file is sparse: `26h2-dynamic.raw` has an apparent
                // size of 40 GiB but only ~11 GiB allocated. The honest total for an
                // export is the allocated data (what the qcow2 will take), not the
                // apparent size, or the progress bar would sit at 25% forever.
                val total = if (export) allocatedBytes(sourceFile) else sourceFile.length()
                // Neither qemu-img nor the export destination exists until now.
                File(destPath).parentFile?.mkdirs()
                // Defence in depth: never overwrite (or later delete on failure)
                // a destination that was already there before this run.
                if (File(destPath).exists()) {
                    _state.value = DiskCopyState(
                        running = false,
                        sourcePath = sourcePath,
                        destPath = destPath,
                        isExport = export,
                        error = getString(R.string.disk_library_dest_exists),
                    )
                    return@launch
                }
                _state.value = DiskCopyState(
                    running = true,
                    sourcePath = sourcePath,
                    destPath = destPath,
                    totalBytes = total,
                    isExport = export,
                )
                val preflight = if (export) exportPreflight(destPath, total) else null
                if (preflight != null) {
                    _state.value = _state.value.copy(running = false, error = preflight)
                } else {
                    var ok = false
                    var message: String? = null
                    try {
                        // Copy = qemu-img convert, in both directions.
                        //   in:  → raw, so the guest bypasses qcow2's L2/COW metadata:
                        //        measured 243 MB/s (qcow2) vs 949 MB/s (raw) sequential
                        //        write on the same internal storage.
                        //   out: → qcow2, for the opposite reason. A raw byte copy of
                        //        the sparse file would write the full apparent size
                        //        (40 GiB) where the data is only ~11 GiB, and shared
                        //        storage rarely has room for that.
                        val result = runner.convert(
                            source = sourcePath,
                            output = destPath,
                            compress = false,
                            format = if (export) "qcow2" else "raw",
                        ) { pct ->
                            if (cancelled) runner.cancel()
                            // qemu-img -p reports 0-100; scale to bytes so progressBytes
                            // and the shade's size label stay byte-based.
                            val bytes = (pct.toLong() * total) / 100
                            _state.value = _state.value.copy(progressBytes = bytes)
                            updateNotificationThrottled(bytes, total)
                        }
                        ok = result.success
                        message = result.message
                    } catch (e: CancellationException) {
                        // Service torn down while converting: QemuImgRunner has
                        // already destroyed qemu-img; remove the partial output
                        // and let cancellation unwind through finally.
                        runCatching { File(destPath).delete() }
                        throw e
                    } catch (e: Exception) {
                        message = e.message ?: e.javaClass.simpleName
                    }
                    if (ok && !cancelled) {
                        _state.value = _state.value.copy(
                            running = false,
                            progressBytes = File(destPath).length(),
                            donePath = destPath,
                        )
                    } else {
                        // A partial convert is not bootable and would also be picked up
                        // by the registry as the new path, so it must not survive. Same
                        // for an export: a truncated image is worse than no image.
                        File(destPath).delete()
                        _state.value = _state.value.copy(
                            running = false,
                            error = when {
                                cancelled && export -> getString(R.string.disk_library_export_cancelled)
                                cancelled -> getString(R.string.disk_library_copy_cancelled)
                                export -> getString(R.string.disk_library_export_failed, message ?: "")
                                else -> getString(R.string.disk_library_copy_failed, message ?: "")
                            },
                        )
                    }
                }
            } catch (e: CancellationException) {
                runCatching { File(destPath).delete() }
                throw e
            } catch (e: Exception) {
                // Pre-flight (StatFs / IO) blew up before the nested convert try.
                File(destPath).delete()
                _state.value = _state.value.copy(
                    running = false,
                    error = if (export) {
                        getString(R.string.disk_library_export_failed, e.message ?: e.javaClass.simpleName)
                    } else {
                        getString(R.string.disk_library_copy_failed, e.message ?: e.javaClass.simpleName)
                    },
                )
            } finally {
                busy.set(false)
                releaseWakeLock()
                stopForegroundCompat()
                stopSelf()
            }
        }
    }

    /**
     * Backs up the built-in Alpine payload (vmlinuz-virt + initrd.img +
     * alpine-rootfs.squashfs) as one `.tar.gz` at the archive root — the exact
     * shape PodroidApplication.importLinuxArchive accepts, so it can be restored
     * with the normal "Restore Linux system" picker.
     */
    private fun runAlpineExport() {
        cancelled = false
        serviceScope.launch {
            // Same net as runCopy: an exception on the pre-flight path (the StatFs
            // read in exportPreflight(), or the asset-length checks) must still
            // reach the teardown in `finally`, or the partial wakelock leaks and
            // the foreground notification sticks.
            try {
                val files = PodroidApplication.LINUX_ASSET_FILES.map { File(filesDir, it) }
                if (files.any { !it.isFile || it.length() == 0L }) {
                    _state.value = DiskCopyState(
                        running = false,
                        isExport = true,
                        error = getString(R.string.alpine_backup_missing),
                    )
                    return@launch
                }
                val total = files.sumOf { it.length() }
                val dir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    "Qodroid",
                ).apply { mkdirs() }
                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val dest = File(dir, "alpine-system-$stamp.tar.gz")
                _state.value = DiskCopyState(
                    running = true,
                    sourcePath = "Alpine",
                    destPath = dest.absolutePath,
                    totalBytes = total,
                    isExport = true,
                )
                val preflight = exportPreflight(dest.absolutePath, total)
                if (preflight != null) {
                    _state.value = _state.value.copy(running = false, error = preflight)
                    return@launch
                }
                val tmp = File(dest.parentFile, dest.name + ".part")
                var ok = false
                var message: String? = null
                try {
                    FileOutputStream(tmp).use { fos ->
                        GZIPOutputStream(BufferedOutputStream(fos, 1 shl 20), 1 shl 16).use { gz ->
                            TarGzWriter.write(gz, files) { written ->
                                if (cancelled) throw java.io.IOException("cancelled")
                                _state.value = _state.value.copy(progressBytes = written)
                                updateNotificationThrottled(written, total)
                            }
                        }
                    }
                    if (!tmp.renameTo(dest)) {
                        throw java.io.IOException("rename ${tmp.name} -> ${dest.name} failed")
                    }
                    ok = true
                } catch (e: Exception) {
                    message = e.message ?: e.javaClass.simpleName
                }
                if (ok && !cancelled) {
                    _state.value = _state.value.copy(
                        running = false,
                        progressBytes = dest.length(),
                        donePath = dest.absolutePath,
                    )
                } else {
                    tmp.delete()
                    _state.value = _state.value.copy(
                        running = false,
                        error = if (cancelled) {
                            getString(R.string.disk_library_export_cancelled)
                        } else {
                            getString(R.string.alpine_backup_failed, message ?: "")
                        },
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Pre-flight (StatFs / IO) blew up before the nested try.
                _state.value = _state.value.copy(
                    running = false,
                    error = getString(R.string.alpine_backup_failed, e.message ?: e.javaClass.simpleName),
                )
            } finally {
                busy.set(false)
                releaseWakeLock()
                stopForegroundCompat()
                stopSelf()
            }
        }
    }

    /**
     * Refuses an export that cannot fit before spending tens of minutes writing.
     * The qcow2 output is the allocated data plus a few percent of metadata.
     */
    private fun exportPreflight(destPath: String, neededBytes: Long): String? {
        val dir = File(destPath).parentFile ?: return null
        val free = dir.let { StatFs(it.absolutePath).availableBytes }
        val needed = neededBytes + neededBytes / 10
        return if (needed > 0 && free < needed) {
            getString(
                R.string.disk_library_export_no_space,
                Formatter.formatShortFileSize(this, needed),
                Formatter.formatShortFileSize(this, free),
            )
        } else {
            null
        }
    }

    /** Bytes actually allocated on disk — [File.length] reports the sparse size. */
    private fun allocatedBytes(file: File): Long = runCatching {
        Os.stat(file.absolutePath).st_blocks * 512L
    }.getOrDefault(0L)

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.disk_library_copy_notif_channel),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.disk_library_copy_notif_channel)
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun getOrCreateNotificationBuilder(): NotificationCompat.Builder {
        notificationBuilder?.let { return it }
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val cancelIntent = PendingIntent.getService(
            this, 1,
            Intent(this, DiskCopyService::class.java).apply { action = ACTION_CANCEL },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(notificationTitle)
            .setSmallIcon(R.drawable.ic_vm_notification)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(R.drawable.ic_stop, getString(R.string.cancel), cancelIntent)
        notificationBuilder = builder
        return builder
    }

    private fun buildNotification(text: String): Notification =
        getOrCreateNotificationBuilder().setContentText(text).build()

    private fun updateNotificationThrottled(copied: Long, total: Long) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastNotifyMs < 1000) return
        lastNotifyMs = now
        val text = if (total > 0) {
            getString(
                R.string.disk_library_copy_notif_progress,
                Formatter.formatShortFileSize(this, copied),
                Formatter.formatShortFileSize(this, total),
            )
        } else {
            Formatter.formatShortFileSize(this, copied)
        }
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(text))
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= 33) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION") stopForeground(true)
        }
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Qodroid::DiskCopy").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    companion object {
        private const val CHANNEL_ID = "disk_copy"
        private const val NOTIFICATION_ID = 1003

        const val ACTION_START = "com.pxkf.qodroid.action.DISK_COPY_START"
        const val ACTION_EXPORT = "com.pxkf.qodroid.action.DISK_EXPORT_START"
        const val ACTION_EXPORT_ALPINE = "com.pxkf.qodroid.action.ALPINE_EXPORT_START"
        const val ACTION_CANCEL = "com.pxkf.qodroid.action.DISK_COPY_CANCEL"
        const val EXTRA_SOURCE = "source"
        const val EXTRA_DEST = "dest"

        private val _state = MutableStateFlow(DiskCopyState())
        val state: StateFlow<DiskCopyState> = _state.asStateFlow()

        fun reset() {
            _state.value = DiskCopyState()
        }
    }
}
