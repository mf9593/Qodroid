package com.pxkf.qodroid.ui.screens.packagemanager

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pxkf.qodroid.R
import com.pxkf.qodroid.engine.VmEngine
import com.pxkf.qodroid.engine.guest.GuestCommandResult
import com.pxkf.qodroid.engine.guest.GuestShell
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** One-tap script offered on the Package Manager page. */
data class PackageScript(
    val id: String,
    val titleRes: Int,
    val descRes: Int,
    val icon: ImageVector,
    val command: String,
)

/** Progress of a script the app ran itself in the guest. */
sealed interface ScriptRunState {
    data object Idle : ScriptRunState
    data class Working(val scriptId: String) : ScriptRunState
    data class Done(val scriptId: String, val output: String) : ScriptRunState
    data class Failed(val scriptId: String, val reason: String) : ScriptRunState
}

@HiltViewModel
class PackageManagerViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val engine: VmEngine,
) : ViewModel() {

    private val guestShell = GuestShell(engine)

    val scripts: List<PackageScript> = listOf(
        PackageScript(
            id = "desktop_install",
            titleRes = R.string.pm_script_desktop_title,
            descRes = R.string.pm_script_desktop_desc,
            icon = Icons.Default.DesktopWindows,
            command = "apk update && apk add --no-cache xfce4 xfce4-terminal xorg-server dbus-x11 xterm font-noto-cjk",
        ),
        PackageScript(
            id = "desktop_start",
            titleRes = R.string.pm_script_desktop_start_title,
            descRes = R.string.pm_script_desktop_start_desc,
            icon = Icons.Default.PlayArrow,
            command = "export DISPLAY=:1 && nohup xfce4-session >/tmp/xfce4.log 2>&1 & echo \"desktop started, log: /tmp/xfce4.log\"",
        ),
    )

    private val _runStates = MutableStateFlow<Map<String, ScriptRunState>>(emptyMap())
    val runStates: StateFlow<Map<String, ScriptRunState>> = _runStates.asStateFlow()

    fun runState(scriptId: String): ScriptRunState =
        _runStates.value[scriptId] ?: ScriptRunState.Idle

    fun copyScript(script: PackageScript) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Qodroid Script", script.command))
    }

    fun runScript(script: PackageScript) {
        if (_runStates.value[script.id] is ScriptRunState.Working) return
        _runStates.value = _runStates.value + (script.id to ScriptRunState.Working(script.id))
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                guestShell.run(withExitStatus(script.command), timeoutMs = RUN_TIMEOUT_MS)
            }
            _runStates.value = _runStates.value + (script.id to when (result) {
                is GuestCommandResult.Ok -> parseExitStatus(script.id, result.output)
                is GuestCommandResult.NoSession ->
                    ScriptRunState.Failed(script.id, context.getString(R.string.pm_vm_not_running))
                is GuestCommandResult.LoginFailed ->
                    ScriptRunState.Failed(script.id, context.getString(R.string.pm_login_failed))
                is GuestCommandResult.Timeout ->
                    ScriptRunState.Failed(script.id, context.getString(R.string.pm_timeout))
            })
        }
    }

    /**
     * GuestShell frames a command but cannot see its exit code. Appending a
     * `PODROID_EXIT=` marker lets the output carry the status back, so a
     * non-zero exit is reported as a failure with the real reason instead of
     * a blanket "timed out".
     */
    private fun withExitStatus(command: String): String =
        "$command; echo \"PODROID_EXIT=$?\""

    private fun parseExitStatus(scriptId: String, output: String): ScriptRunState {
        val exitMatch = Regex("PODROID_EXIT=(-?\\d+)").find(output)
        val exitCode = exitMatch?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val cleanOutput = output.substringBefore("PODROID_EXIT=").trim()
        return if (exitCode == 0) {
            ScriptRunState.Done(scriptId, cleanOutput)
        } else {
            ScriptRunState.Failed(scriptId, cleanOutput)
        }
    }

    companion object {
        private const val RUN_TIMEOUT_MS = 600_000L
    }
}
