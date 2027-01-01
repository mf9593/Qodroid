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
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.text.format.Formatter
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.pxkf.qodroid.MainActivity
import com.pxkf.qodroid.R
import com.pxkf.qodroid.engine.QemuImgRunner
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Live state of the disk-image conversion owned by [DiskImageConvertService]. */
data class DiskImageConvertState(
    val running: Boolean = false,
    val progressBytes: Long = 0L,
    val resultOk: Boolean = false,
    val resultOutputName: String? = null,
    val resultBeforeSize: Long = 0L,
    val resultAfterSize: Long = 0L,
    val resultError: String? = null,
    val checkSummary: String? = null,
)

/**
 * Foreground service running `qemu-img convert` for the Disk Image tool.
 *
 * Converting a multi-GB image is CPU-bound (qemu-img's zlib compression is
 * single-threaded) and easily outlives the screen that started it, so it must
 * not live in a viewModelScope: once backgrounded the process is cpuset-limited
 * to efficiency cores (measured ~3 MB/s vs ~28 MB/s in the foreground), and the
 * coroutine would die with the backstack entry anyway. A foreground service +
 * WakeLock keeps the conversion alive at full CPU priority and surfaces
 * progress (plus a cancel action) in the shade.
 */
class DiskImageConvertService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var wakeLock: PowerManager.WakeLock? = null
    private var notificationBuilder: NotificationCompat.Builder? = null
    private var runner: QemuImgRunner? = null
    private var lastNotifyMs = 0L

    @Volatile private var cancelled = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                // Android 14+ requires the type argument when the manifest
                // declares foregroundServiceType="specialUse".
                val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                } else {
                    0
                }
                // Always (re-)assert foreground within the start window, even
                // on a redundant START, so the system doesn't fault us for not
                // calling startForeground.
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    buildNotification(getString(R.string.disk_image_tool_notif_title)),
                    fgType,
                )
                // Dedupe: a second START while a conversion is in flight must
                // not spawn a parallel qemu-img against the same files.
                if (runner != null) return START_NOT_STICKY
                val source = intent.getStringExtra(EXTRA_SOURCE)
                val output = intent.getStringExtra(EXTRA_OUTPUT)
                val compress = intent.getBooleanExtra(EXTRA_COMPRESS, false)
                val format = intent.getStringExtra(EXTRA_FORMAT) ?: "qcow2"
                if (source.isNullOrBlank() || output.isNullOrBlank()) {
                    stopForegroundCompat()
                    stopSelf()
                    return START_NOT_STICKY
                }
                acquireWakeLock()
                runConvert(source, output, compress, format)
            }
            ACTION_CANCEL -> {
                cancelled = true
                runner?.cancel()
            }
            else -> {
                // Null/unrecognized action (system redelivery): we never called
                // startForeground for this start, so just stop.
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        cancelled = true
        runner?.cancel()
        releaseWakeLock()
        serviceScope.cancel()
    }

    private fun runConvert(source: String, output: String, compress: Boolean, format: String) {
        val r = QemuImgRunner(this)
        runner = r
        cancelled = false
        serviceScope.launch {
            val before = File(source).length()
            val outFile = File(output)
            // Defence in depth: the ViewModel refuses a name that already
            // exists (and a path equal to the source), but a stale intent or a
            // storage quirk that makes exists() lie must never delete the
            // SOURCE image — qemu-img would then have no input at all.
            val sameAsSource = runCatching {
                outFile.canonicalPath == File(source).canonicalPath
            }.getOrDefault(output == source)
            if (sameAsSource) {
                _state.value = DiskImageConvertState(
                    running = false,
                    resultOk = false,
                    resultError = getString(R.string.disk_image_tool_output_name_exists),
                )
                runner = null
                releaseWakeLock()
                stopForegroundCompat()
                stopSelf()
                return@launch
            }
            // The ViewModel refuses an existing output, so this only clears a
            // partial file left behind by a killed run of the same name.
            if (outFile.exists()) outFile.delete()
            _state.value = DiskImageConvertState(running = true, resultBeforeSize = before)
            // convert()/check() run native qemu-img and touch the filesystem, so
            // they CAN throw. Without this net an exception kills the coroutine and
            // skips releaseWakeLock/stopForegroundCompat/stopSelf below — leaving a
            // partial wakelock held forever (battery drain) and a stuck foreground
            // notification until the process dies. DiskCopyService guards the same
            // API with try/catch; mirror that and put the teardown in `finally`.
            try {
                val result = r.convert(source, output, compress, format) { pct ->
                    // qemu-img -p reports 0-100; scale it to bytes so the UI's
                    // progress bar and the shade's size label stay byte-based.
                    val bytes = (pct.toLong() * before) / 100
                    _state.value = _state.value.copy(progressBytes = bytes)
                    updateNotificationThrottled(bytes)
                }
                if (result.success && !cancelled) {
                    // The convert succeeded — the output file is GOOD. Run the
                    // integrity check in its OWN try/catch: if check() throws we
                    // must still report success and keep the image, not fall into
                    // the outer catch that deletes a perfectly usable output.
                    val checkSummary = try {
                        val check = r.check(output)
                        if (check.ok) {
                            getString(R.string.disk_image_tool_check_ok)
                        } else {
                            getString(R.string.disk_image_tool_check_failed) + "\n" + check.detail
                        }
                    } catch (e: Exception) {
                        getString(R.string.disk_image_tool_check_failed) + "\n" +
                            (e.message ?: e.javaClass.simpleName)
                    }
                    _state.value = _state.value.copy(
                        running = false,
                        resultOk = true,
                        resultOutputName = outFile.name,
                        resultAfterSize = result.outputSize,
                        checkSummary = checkSummary,
                    )
                } else {
                    // A failed or cancelled convert can leave a partial output
                    // behind; remove it so the next run starts clean.
                    if (outFile.exists()) outFile.delete()
                    _state.value = _state.value.copy(
                        running = false,
                        resultOk = false,
                        resultError = if (cancelled) {
                            getString(R.string.disk_image_tool_cancelled)
                        } else {
                            getString(R.string.disk_image_tool_convert_failed) + "\n" + result.message
                        },
                    )
                }
            } catch (e: CancellationException) {
                // Service destroyed mid-convert: QemuImgRunner destroyed the
                // child; drop the partial output and unwind.
                if (outFile.exists()) outFile.delete()
                throw e
            } catch (e: Exception) {
                // convert()/check() threw OUTSIDE the success path (i.e. the
                // convert itself failed). Delete the partial output and report.
                if (outFile.exists()) outFile.delete()
                _state.value = _state.value.copy(
                    running = false,
                    resultOk = false,
                    resultError = getString(R.string.disk_image_tool_convert_failed) + "\n" + (e.message ?: e.javaClass.simpleName),
                )
            } finally {
                runner = null
                releaseWakeLock()
                stopForegroundCompat()
                stopSelf()
            }
        }
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.disk_image_tool_notif_channel),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.disk_image_tool_notif_channel)
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    /**
     * Lazily build (and cache) the NotificationCompat.Builder + its
     * PendingIntents once per service lifetime; after the first call only
     * contentText mutates.
     */
    private fun getOrCreateNotificationBuilder(): NotificationCompat.Builder {
        notificationBuilder?.let { return it }

        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val cancelIntent = PendingIntent.getService(
            this, 1,
            Intent(this, DiskImageConvertService::class.java).apply { action = ACTION_CANCEL },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.disk_image_tool_notif_title))
            .setSmallIcon(R.drawable.ic_vm_notification)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(R.drawable.ic_stop, getString(R.string.cancel), cancelIntent)
        notificationBuilder = builder
        return builder
    }

    private fun buildNotification(text: String): Notification {
        return getOrCreateNotificationBuilder()
            .setContentText(text)
            .build()
    }

    /** Progress fires every 500 ms; the shade only needs ~1 update per second. */
    private fun updateNotificationThrottled(bytes: Long) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastNotifyMs < 1000) return
        lastNotifyMs = now
        val text = getString(
            R.string.disk_image_tool_notif_progress,
            Formatter.formatShortFileSize(this, bytes),
        )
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
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Qodroid::DiskImageConvert").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    companion object {
        private const val CHANNEL_ID = "disk_image_convert"
        private const val NOTIFICATION_ID = 1002

        const val ACTION_START = "com.pxkf.qodroid.action.DISK_IMAGE_CONVERT_START"
        const val ACTION_CANCEL = "com.pxkf.qodroid.action.DISK_IMAGE_CONVERT_CANCEL"
        const val EXTRA_SOURCE = "source"
        const val EXTRA_OUTPUT = "output"
        const val EXTRA_COMPRESS = "compress"
        const val EXTRA_FORMAT = "format"

        private val _state = MutableStateFlow(DiskImageConvertState())
        val state: StateFlow<DiskImageConvertState> = _state.asStateFlow()
    }
}
