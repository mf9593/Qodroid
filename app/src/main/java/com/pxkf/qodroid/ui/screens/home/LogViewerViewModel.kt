package com.pxkf.qodroid.ui.screens.home

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Environment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pxkf.qodroid.engine.EngineHolder
import com.pxkf.qodroid.engine.VmCrashLog
import com.pxkf.qodroid.util.DiagnosticLog
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * Loads the diagnostic logs shown by [LogViewerScreen] (About page →
 * "View logs"): this process's own logcat filtered to Podroid tags, plus the
 * QEMU guest console.log when it exists. Read-only — nothing here mutates
 * app state, so it is safe to open from any screen.
 */
@HiltViewModel
class LogViewerViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val engineHolder: EngineHolder,
) : ViewModel() {

    private val _logText = MutableStateFlow("")
    val logText: StateFlow<String> = _logText.asStateFlow()

    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    private val _exporting = MutableStateFlow(false)
    val exporting: StateFlow<Boolean> = _exporting.asStateFlow()

    /** Absolute path of the last exported .log file, or null. */
    private val _exportedPath = MutableStateFlow<String?>(null)
    val exportedPath: StateFlow<String?> = _exportedPath.asStateFlow()

    /** One-shot export failure message; cleared via [clearExportResult]. */
    private val _exportError = MutableStateFlow<String?>(null)
    val exportError: StateFlow<String?> = _exportError.asStateFlow()

    init {
        refresh()
    }

    fun clearExportResult() {
        _exportedPath.value = null
        _exportError.value = null
    }

    /**
     * Write the current dump to Downloads/Qodroid/logs/<timestamp>.log so the
     * user can keep a .log file for a bug report. Matches the image-export
     * location (same storage model); reports the absolute path on success.
     */
    fun exportLog() {
        viewModelScope.launch {
            val text = _logText.value
            if (text.isBlank()) return@launch
            _exporting.value = true
            val result = withContext(Dispatchers.IO) { writeLogToDownloads(text) }
            _exporting.value = false
            if (result != null) {
                _exportError.value = null
                _exportedPath.value = result
            } else {
                _exportedPath.value = null
                _exportError.value = "write failed"
            }
        }
    }

    private fun writeLogToDownloads(text: String): String? = try {
        val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val dir = File(downloads, "Qodroid/logs").apply { mkdirs() }
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val file = File(dir, "qodroid_log_$ts.log")
        file.writeText(text)
        file.absolutePath
    } catch (e: Exception) {
        null
    }

    fun refresh() {
        viewModelScope.launch {
            _loading.value = true
            _logText.value = withContext(Dispatchers.IO) { buildLog() }
            _loading.value = false
        }
    }

    /**
     * Put the whole dump on the clipboard so it can be pasted into a bug report.
     * There is no length cap: the text can be hundreds of KB and this is a
     * diagnostic tool, not a paste-into-chat affordance.
     */
    fun copyLog() {
        val text = _logText.value
        if (text.isBlank()) return
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("podroid-log", text))
    }

    /**
     * Wipe the persistent logs and refresh. Only the disk-backed files are
     * cleared: vm-crash.log (the exit records) and console.log (the guest
     * serial dump). qemu stderr lives in an in-memory ring that dies with the
     * process, and the app/native logcat segments are read from the system
     * ring buffer the OS owns — neither is ours to clear, and console.log is
     * rewritten from scratch on the next boot anyway, so vm-crash.log is the
     * only entry that meaningfully accumulates across boots.
     */
    fun clearLog() {
        viewModelScope.launch {
            _loading.value = true
            withContext(Dispatchers.IO) {
                VmCrashLog.clear(context.filesDir)
                runCatching { File(context.filesDir, "console.log").delete() }
                // crash.log is the uncaught-exception handler's file (the
                // "Captured Crash" section). Without deleting it a cleared
                // viewer still shows every historical Java crash.
                runCatching { File(context.filesDir, "crash.log").delete() }
            }
            // Stamp the wipe at the top. The console section sits at the very
            // bottom of the dump, and the stderr / logcat / native-fault
            // sections come from ring buffers we do not own and cannot clear —
            // without this marker a successful clear looks like a no-op.
            val stamp = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
            _logText.value = withContext(Dispatchers.IO) {
                "=== Logs cleared at $stamp ===\n" + buildLog()
            }
            _loading.value = false
        }
    }

    /**
     * One shared dump — see [DiagnosticLog]. "Export logs" writes this exact
     * text, so the two buttons cannot drift into meaning different things.
     */
    private fun buildLog(): String = DiagnosticLog.build(
        context,
        title = "Qodroid Log Viewer",
        engineReport = runCatching { engineHolder.currentFlow.value.diagnosticsReport() }.getOrNull(),
    )
}
