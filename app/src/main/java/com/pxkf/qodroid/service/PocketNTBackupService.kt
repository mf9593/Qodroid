package com.pxkf.qodroid.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.pocketnt.app.PocketNTBridge
import com.pxkf.qodroid.MainActivity
import com.pxkf.qodroid.R
import com.pxkf.qodroid.pocketnt.PocketNTBackup
import com.pxkf.qodroid.pocketnt.PocketNTHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

enum class PocketNTBackupKind { BACKUP, RESTORE, IE_BACKUP }

data class PocketNTBackupState(
    val running: Boolean = false,
    val kind: PocketNTBackupKind? = null,
    val donePath: String? = null,
    val doneSize: Long = 0L,
    val error: String? = null,
)

/**
 * Foreground service for the Win desktop selective backup/restore. Restoring
 * writes registry hives and Program Files trees, so the guest must be stopped
 * first; a foreground service + partial WakeLock keeps a multi-minute tar job
 * alive when the screen goes off.
 */
class PocketNTBackupService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var wakeLock: PowerManager.WakeLock? = null
    private val busy = AtomicBoolean(false)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val kind = when (intent?.action) {
            ACTION_BACKUP -> PocketNTBackupKind.BACKUP
            ACTION_BACKUP_IE -> PocketNTBackupKind.IE_BACKUP
            ACTION_RESTORE -> PocketNTBackupKind.RESTORE
            else -> {
                stopSelf()
                return START_NOT_STICKY
            }
        }
        val title = getString(
            when (kind) {
                PocketNTBackupKind.BACKUP -> R.string.pocketnt_backup_running_backup
                PocketNTBackupKind.IE_BACKUP -> R.string.pocketnt_ie_backup_running
                PocketNTBackupKind.RESTORE -> R.string.pocketnt_backup_running_restore
            }
        )
        val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(title), fgType)
        if (!busy.compareAndSet(false, true)) return START_NOT_STICKY
        acquireWakeLock()
        val archivePath = intent.getStringExtra(EXTRA_ARCHIVE)
        serviceScope.launch {
            try {
                _state.value = PocketNTBackupState(running = true, kind = kind)
                val error = when (kind) {
                    PocketNTBackupKind.BACKUP -> runBackup()
                    PocketNTBackupKind.IE_BACKUP -> runIeBackup()
                    PocketNTBackupKind.RESTORE -> runRestore(archivePath)
                }
                if (error != null) {
                    _state.value = PocketNTBackupState(kind = kind, error = error)
                }
            } catch (e: Exception) {
                _state.value = PocketNTBackupState(
                    kind = kind,
                    error = e.message ?: e.javaClass.simpleName,
                )
            } finally {
                busy.set(false)
                releaseWakeLock()
                stopForegroundCompat()
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        busy.set(false)
        releaseWakeLock()
        serviceScope.cancel()
    }

    private fun runBackup(): String? {
        if (PocketNTBridge.isSessionRunning(this)) {
            return getString(R.string.pocketnt_backup_need_stop)
        }
        val root = PocketNTBackup.rootfs(this)
        if (!File(root, "Windows/System32/ntdll.dll").isFile) {
            return getString(R.string.pocketnt_custom_need_rootfs)
        }
        val dir = PocketNTBackup.backupDir()
        if (!dir.isDirectory && !dir.mkdirs()) {
            return "Cannot create ${dir.absolutePath}"
        }
        val dest = PocketNTBackup.newBackupFile()
        val tmp = File(dir, dest.name + ".part")
        val includes = PocketNTBackup.existingIncludes(root)
        if (includes.isEmpty()) return getString(R.string.pocketnt_custom_need_rootfs)
        val args = mutableListOf(
            "-czf", tmp.absolutePath,
            "-C", root.absolutePath,
        )
        for (exclude in PocketNTBackup.EXCLUDES) args += "--exclude=$exclude"
        args += includes
        val (code, output) = runTar(args)
        if (code != 0) {
            tmp.delete()
            return "tar exited $code: ${output.takeLast(300)}"
        }
        if (tmp.length() <= 0L) {
            tmp.delete()
            return "backup archive is empty"
        }
        if (!tmp.renameTo(dest)) {
            tmp.delete()
            return "rename backup failed"
        }
        _state.value = PocketNTBackupState(
            kind = PocketNTBackupKind.BACKUP,
            donePath = dest.absolutePath,
            doneSize = dest.length(),
        )
        return null
    }

    private fun runIeBackup(): String? {
        if (PocketNTBridge.isSessionRunning(this)) {
            return getString(R.string.pocketnt_backup_need_stop)
        }
        val root = PocketNTBackup.rootfs(this)
        if (!File(root, "Windows/System32/ntdll.dll").isFile) {
            return getString(R.string.pocketnt_custom_need_rootfs)
        }
        val includes = PocketNTBackup.existingIeIncludes(root)
        if (includes.isEmpty()) return getString(R.string.pocketnt_ie_backup_none)
        val dir = PocketNTBackup.backupDir()
        if (!dir.isDirectory && !dir.mkdirs()) {
            return "Cannot create ${dir.absolutePath}"
        }
        val dest = PocketNTBackup.newIeBackupFile()
        val tmp = File(dir, dest.name + ".part")
        val args = mutableListOf(
            "-czf", tmp.absolutePath,
            "-C", root.absolutePath,
        )
        args += includes
        val (code, output) = runTar(args)
        if (code != 0) {
            tmp.delete()
            return "tar exited $code: ${output.takeLast(300)}"
        }
        if (tmp.length() <= 0L) {
            tmp.delete()
            return "backup archive is empty"
        }
        if (!tmp.renameTo(dest)) {
            tmp.delete()
            return "rename backup failed"
        }
        _state.value = PocketNTBackupState(
            kind = PocketNTBackupKind.IE_BACKUP,
            donePath = dest.absolutePath,
            doneSize = dest.length(),
        )
        return null
    }

    private fun runRestore(archivePath: String?): String? {
        if (PocketNTBridge.isSessionRunning(this)) {
            return getString(R.string.pocketnt_backup_need_stop)
        }
        if (archivePath.isNullOrBlank()) return "missing backup archive"
        val archive = File(archivePath)
        if (!archive.isFile) return "backup archive not found: $archivePath"
        val root = PocketNTBackup.rootfs(this)
        if (!File(root, "Windows/System32/ntdll.dll").isFile) {
            return getString(R.string.pocketnt_custom_need_rootfs)
        }
        // Validate entries before extracting: only the paths this feature
        // creates, and no absolute / parent-traversal entries.
        val list = runTar(listOf("-tzf", archive.absolutePath))
        if (list.first != 0) return "cannot read archive: ${list.second.takeLast(300)}"
        val entries = list.second.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (entries.isEmpty()) return "backup archive is empty"
        for (entry in entries) {
            val normalized = entry.removeSuffix("/")
            if (normalized.startsWith("/") || normalized.split('/').any { it == ".." }) {
                return "unsafe archive entry: $entry"
            }
            val allowed = PocketNTBackup.RESTORE_ALLOWED_PREFIXES.any { prefix ->
                normalized == prefix.removeSuffix("/") || normalized.startsWith(prefix)
            }
            if (!allowed) return "archive contains unsupported path: $entry"
        }
        val (code, output) = runTar(listOf("-xzf", archive.absolutePath, "-C", root.absolutePath))
        if (code != 0) return "tar exited $code: ${output.takeLast(300)}"
        if (PocketNTBackup.isIeBackup(archive)) {
            runCatching { PocketNTHost.applyInternetExplorerCustomizations(this) }
        }
        _state.value = PocketNTBackupState(
            kind = PocketNTBackupKind.RESTORE,
            donePath = archive.absolutePath,
            doneSize = archive.length(),
        )
        return null
    }

    private fun tarBinary(): String =
        File("/system/bin/tar").takeIf { it.canExecute() }?.absolutePath ?: "tar"

    private fun runTar(args: List<String>): Pair<Int, String> {
        val log = File(cacheDir, "pocketnt-backup-tar.log")
        runCatching { log.writeText("") }
        val pb = ProcessBuilder(listOf(tarBinary()) + args)
            .redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.appendTo(log))
        val process = pb.start()
        val code = process.waitFor()
        val text = if (log.isFile) log.readText().takeLast(2000) else ""
        return code to text
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.pocketnt_backup_notif_channel),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.pocketnt_backup_notif_channel)
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(title: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(getString(R.string.pocketnt_backup_notif_text))
            .setSmallIcon(R.drawable.ic_vm_notification)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(0, 0, true)
            .build()
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= 33) stopForeground(STOP_FOREGROUND_REMOVE) else @Suppress("DEPRECATION") stopForeground(true)
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Qodroid::WinBackup").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    companion object {
        private const val CHANNEL_ID = "win_data_backup"
        private const val NOTIFICATION_ID = 1004

        const val ACTION_BACKUP = "com.pxkf.qodroid.action.WIN_BACKUP"
        const val ACTION_BACKUP_IE = "com.pxkf.qodroid.action.IE_BACKUP"
        const val ACTION_RESTORE = "com.pxkf.qodroid.action.WIN_RESTORE"
        const val EXTRA_ARCHIVE = "archive"

        private val _state = MutableStateFlow(PocketNTBackupState())
        val state: StateFlow<PocketNTBackupState> = _state.asStateFlow()

        fun clearResult() {
            if (!_state.value.running) _state.value = PocketNTBackupState()
        }

        fun startBackup(context: Context) {
            val intent = Intent(context, PocketNTBackupService::class.java).setAction(ACTION_BACKUP)
            ContextCompat.startForegroundService(context, intent)
        }

        fun startIeBackup(context: Context) {
            val intent = Intent(context, PocketNTBackupService::class.java).setAction(ACTION_BACKUP_IE)
            ContextCompat.startForegroundService(context, intent)
        }

        fun startRestore(context: Context, archivePath: String) {
            val intent = Intent(context, PocketNTBackupService::class.java)
                .setAction(ACTION_RESTORE)
                .putExtra(EXTRA_ARCHIVE, archivePath)
            ContextCompat.startForegroundService(context, intent)
        }
    }
}
