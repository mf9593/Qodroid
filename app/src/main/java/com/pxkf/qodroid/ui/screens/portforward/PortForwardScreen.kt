package com.pxkf.qodroid.ui.screens.portforward

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.windowsizeclass.WindowSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pxkf.qodroid.R
import com.pxkf.qodroid.data.repository.AddRuleResult
import com.pxkf.qodroid.data.repository.PortForwardRepository
import com.pxkf.qodroid.data.repository.PortForwardRule
import com.pxkf.qodroid.engine.VmState
import com.pxkf.qodroid.service.PodroidService
import com.pxkf.qodroid.ui.components.AdaptiveContainer
import com.pxkf.qodroid.ui.components.PodroidChipColors
import com.pxkf.qodroid.ui.components.PodroidGhostButton
import com.pxkf.qodroid.ui.components.PodroidPrimaryButton
import com.pxkf.qodroid.ui.components.PodroidSectionLabel
import com.pxkf.qodroid.ui.components.PodroidTopBar
import com.pxkf.qodroid.ui.theme.PodroidTokens
import com.pxkf.qodroid.x11.X11Constants
import kotlinx.coroutines.launch

/** Live status of a forwarded port / the VM's implicit listeners. */
private enum class PortStatus { ACTIVE, INACTIVE, WAITING, DISABLED }

/**
 * Editable port-forwarding page, reached from Home. The implicit system ports
 * are shown with their live status; user rules can be added/edited with a
 * free-text note, and either the host listener or the guest side of a rule can
 * be reachability-checked.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PortForwardScreen(
    windowSizeClass: WindowSizeClass,
    onNavigateBack: () -> Unit,
    viewModel: PortForwardViewModel = hiltViewModel(),
) {
    val rules by viewModel.rules.collectAsStateWithLifecycle()
    val vmState by viewModel.vmState.collectAsStateWithLifecycle()
    val sshEnabled by viewModel.sshEnabled.collectAsStateWithLifecycle()
    val check by viewModel.check.collectAsStateWithLifecycle()
    val statuses by viewModel.statuses.collectAsStateWithLifecycle()
    val running = vmState is VmState.Running
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val savedCheckMessage = stringResource(R.string.port_forward_saved_checking)
    val noMappingMessage = stringResource(R.string.port_forward_check_no_mapping)

    // Re-probe whenever the page opens, the VM state flips, or a rule is
    // added/edited/removed — so a dead forward is visible immediately.
    LaunchedEffect(vmState, rules) {
        viewModel.refreshStatuses()
    }
    LaunchedEffect(check.noMapping, check.port) {
        if (check.noMapping) snackbarHostState.showSnackbar(noMappingMessage)
    }

    fun statusOf(key: String, enabled: Boolean = true): PortStatus = when {
        !enabled -> PortStatus.DISABLED
        !running -> PortStatus.WAITING
        statuses[key] == true -> PortStatus.ACTIVE
        else -> PortStatus.INACTIVE
    }

    var showHelp by remember { mutableStateOf(false) }
    var editorOpen by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<PortForwardRule?>(null) }
    var editorErrorRes by remember { mutableStateOf<Int?>(null) }
    var pendingDelete by remember { mutableStateOf<PortForwardRule?>(null) }
    var checkPort by remember { mutableStateOf("") }
    var checkGuest by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            PodroidTopBar(
                title = stringResource(R.string.port_forward_page_title),
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.back),
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { showHelp = true }) {
                        Icon(
                            Icons.Default.Info,
                            contentDescription = stringResource(R.string.port_forward_help),
                        )
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        AdaptiveContainer(windowSizeClass) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(padding)
                    .padding(horizontal = PodroidTokens.Spacing.MD)
                    .verticalScroll(rememberScrollState()),
            ) {
                PodroidSectionLabel(stringResource(R.string.port_forward_check_title))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = checkPort,
                        onValueChange = { checkPort = it.filter { c -> c in '0'..'9' }.take(5) },
                        singleLine = true,
                        label = { Text(stringResource(R.string.port_forward_check_port)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(PodroidTokens.Spacing.SM))
                    // TextButton, not PodroidGhostButton: the shared button
                    // helper always applies fillMaxWidth(), which in this row
                    // collapsed the text field and pushed the label off-centre.
                    TextButton(
                        onClick = {
                            checkPort.toIntOrNull()?.let { viewModel.checkPort(it, checkGuest) }
                        },
                        modifier = Modifier.height(56.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.port_forward_check_run),
                            maxLines = 1,
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.SM)) {
                    FilterChip(
                        selected = !checkGuest,
                        onClick = { checkGuest = false },
                        label = { Text(stringResource(R.string.port_forward_check_host)) },
                        colors = PodroidChipColors(),
                    )
                    FilterChip(
                        selected = checkGuest,
                        onClick = { checkGuest = true },
                        label = { Text(stringResource(R.string.port_forward_check_guest)) },
                        colors = PodroidChipColors(),
                    )
                }
                // Plain text, not a card: the page is a list of rows and the
                // status line should not compete with them.
                Text(
                    text = stringResource(
                        if (running) R.string.port_forward_status_running
                        else R.string.port_forward_status_stopped
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = PodroidTokens.Spacing.SM),
                )
                Text(
                    text = stringResource(R.string.port_forward_summary, rules.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                PodroidSectionLabel(stringResource(R.string.port_forward_system_ports))
                SystemPortCard(
                    port = "${PodroidService.SSH_HOST_PORT} → 22",
                    description = stringResource(
                        if (sshEnabled) R.string.port_forward_purpose_ssh
                        else R.string.port_forward_purpose_ssh_off
                    ),
                    status = statusOf("system:${PodroidService.SSH_HOST_PORT}", enabled = sshEnabled),
                    hostPort = PodroidService.SSH_HOST_PORT,
                    guestPort = 22,
                    check = check,
                )
                SystemPortCard(
                    port = "${X11Constants.VNC_PORT} → ${X11Constants.VNC_PORT}",
                    description = stringResource(R.string.port_forward_purpose_vnc_alpine),
                    status = statusOf("system:${X11Constants.VNC_PORT}"),
                    hostPort = X11Constants.VNC_PORT,
                    guestPort = X11Constants.VNC_PORT,
                    check = check,
                )
                SystemPortCard(
                    port = "${X11Constants.QEMU_VNC_PORT}",
                    description = stringResource(R.string.port_forward_purpose_vnc_qemu),
                    status = statusOf("system:${X11Constants.QEMU_VNC_PORT}"),
                    hostPort = X11Constants.QEMU_VNC_PORT,
                    guestPort = null,
                    check = check,
                )
                SystemPortCard(
                    port = "${X11Constants.AUDIO_PORT} → ${X11Constants.AUDIO_PORT}",
                    description = stringResource(R.string.port_forward_purpose_audio),
                    status = statusOf("system:${X11Constants.AUDIO_PORT}"),
                    hostPort = X11Constants.AUDIO_PORT,
                    guestPort = X11Constants.AUDIO_PORT,
                    check = check,
                )
                Text(
                    text = stringResource(R.string.port_forward_loopback_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                PodroidSectionLabel(stringResource(R.string.port_forward_custom_ports))
                if (rules.isEmpty()) {
                    Text(
                        text = stringResource(R.string.port_forward_custom_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    rules.forEach { rule ->
                        RuleCard(
                            rule = rule,
                            status = statusOf("${rule.protocol}:${rule.hostPort}"),
                            check = check,
                            onEdit = {
                                editing = rule
                                editorErrorRes = null
                                editorOpen = true
                            },
                            onDelete = { pendingDelete = rule },
                        )
                    }
                }
                PodroidPrimaryButton(
                    text = stringResource(R.string.port_forward_add),
                    onClick = {
                        editing = null
                        editorErrorRes = null
                        editorOpen = true
                    },
                )


                Spacer(Modifier.height(PodroidTokens.Spacing.XL))
            }
        }
    }

    if (showHelp) {
        AlertDialog(
            onDismissRequest = { showHelp = false },
            title = { Text(stringResource(R.string.port_forward_help_title)) },
            text = {
                Text(
                    text = stringResource(R.string.port_forward_help_body),
                    style = MaterialTheme.typography.bodySmall,
                )
            },
            confirmButton = {
                TextButton(onClick = { showHelp = false }) {
                    Text(stringResource(R.string.close))
                }
            },
        )
    }

    if (editorOpen) {
        PortEditorDialog(
            initial = editing,
            externalErrorRes = editorErrorRes,
            onDismiss = { editorOpen = false },
            onSave = { host, guest, proto, note, checkAfter ->
                editorErrorRes = null
                scope.launch {
                    val result = if (editing == null) {
                        viewModel.addRule(host, guest, proto, note)
                    } else {
                        viewModel.updateRule(editing!!, host, guest, proto, note)
                    }
                    if (result == AddRuleResult.ADDED) {
                        editorOpen = false
                        if (checkAfter) {
                            viewModel.checkPort(host, false)
                            snackbarHostState.showSnackbar(savedCheckMessage)
                        }
                    } else {
                        editorErrorRes = when (result) {
                            AddRuleResult.RESERVED -> R.string.port_forward_err_reserved
                            AddRuleResult.TABLE_FULL -> R.string.port_forward_err_full
                            else -> R.string.port_forward_err_failed
                        }
                    }
                }
            },
        )
    }

    pendingDelete?.let { rule ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.port_forward_delete_title)) },
            text = { Text(stringResource(R.string.port_forward_delete_body, rule.hostPort)) },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch { viewModel.removeRule(rule) }
                    pendingDelete = null
                }) {
                    Text(stringResource(R.string.delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

@Composable
private fun SystemPortCard(
    port: String,
    description: String,
    status: PortStatus,
    hostPort: Int,
    guestPort: Int?,
    check: PortCheckUi,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = PodroidTokens.Spacing.XS),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = port,
                style = MaterialTheme.typography.bodyMedium,
                fontFamily = PodroidTokens.mono(),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            StatusLabel(status)
        }
        Text(
            text = description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ManualCheckLine(check, hostPort, guestPort)
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

private fun PortCheckUi.matches(hostPort: Int, guestPort: Int?): Boolean =
    ok != null && if (guest) guestPort == port else hostPort == port

/** Manual check result, shown inside the matching list row instead of a
 *  separate result paragraph. */
@Composable
private fun ManualCheckLine(check: PortCheckUi, hostPort: Int, guestPort: Int?) {
    if (!check.matches(hostPort, guestPort)) return
    val ok = check.ok == true
    Text(
        text = stringResource(
            if (ok) R.string.port_forward_check_inline_ok
            else R.string.port_forward_check_inline_fail
        ),
        style = MaterialTheme.typography.labelSmall,
        color = if (ok) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.error,
    )
}

@Composable
private fun StatusLabel(status: PortStatus) {
    val (textRes, color) = when (status) {
        PortStatus.ACTIVE -> R.string.port_forward_status_active to MaterialTheme.colorScheme.primary
        PortStatus.INACTIVE -> R.string.port_forward_status_inactive to MaterialTheme.colorScheme.error
        PortStatus.WAITING -> R.string.port_forward_status_waiting to MaterialTheme.colorScheme.onSurfaceVariant
        PortStatus.DISABLED -> R.string.port_forward_status_disabled to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Text(
        text = stringResource(textRes),
        style = MaterialTheme.typography.labelSmall,
        color = color,
    )
}

@Composable
private fun RuleCard(
    rule: PortForwardRule,
    status: PortStatus,
    check: PortCheckUi,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = PodroidTokens.Spacing.XS),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "${rule.hostPort} → ${rule.guestPort} (${rule.protocol})",
                style = MaterialTheme.typography.bodyMedium,
                fontFamily = PodroidTokens.mono(),
                modifier = Modifier.weight(1f),
            )
            StatusLabel(status)
            // 32dp hit targets instead of the default 48dp: the default
            // buttons made a one-line rule row ~20dp taller than a system-port
            // row, so the custom list looked noticeably airier.
            IconButton(onClick = onEdit, modifier = Modifier.size(32.dp)) {
                Icon(
                    Icons.Default.Edit,
                    contentDescription = stringResource(R.string.edit),
                    modifier = Modifier.size(18.dp),
                )
            }
            IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                Icon(
                    Icons.Default.Delete,
                    contentDescription = stringResource(R.string.delete),
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        if (rule.note.isNotBlank()) {
            Text(
                text = rule.note,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        ManualCheckLine(check, rule.hostPort, rule.guestPort)
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
private fun PortEditorDialog(
    initial: PortForwardRule?,
    externalErrorRes: Int?,
    onDismiss: () -> Unit,
    onSave: (host: Int, guest: Int, protocol: String, note: String, checkAfter: Boolean) -> Unit,
) {
    var host by remember { mutableStateOf(initial?.hostPort?.toString() ?: "") }
    var guest by remember { mutableStateOf(initial?.guestPort?.toString() ?: "") }
    var protocol by remember { mutableStateOf(initial?.protocol ?: "tcp") }
    var note by remember { mutableStateOf(initial?.note ?: "") }
    var error by remember { mutableStateOf<String?>(null) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(PodroidTokens.Radius.Dialog),
            color = MaterialTheme.colorScheme.surface,
            border = androidx.compose.foundation.BorderStroke(
                1.dp, MaterialTheme.colorScheme.outline,
            ),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(PodroidTokens.Spacing.LG),
                verticalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.SM),
            ) {
                Text(
                    text = stringResource(
                        if (initial == null) R.string.port_forward_add_title
                        else R.string.port_forward_edit_title
                    ),
                    style = MaterialTheme.typography.titleMedium,
                )
                OutlinedTextField(
                    value = host,
                    onValueChange = {
                        host = it.filter { c -> c in '0'..'9' }.take(5)
                        error = null
                    },
                    singleLine = true,
                    label = { Text(stringResource(R.string.port_forward_host_port)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = guest,
                    onValueChange = {
                        guest = it.filter { c -> c in '0'..'9' }.take(5)
                        error = null
                    },
                    singleLine = true,
                    label = { Text(stringResource(R.string.port_forward_guest_port)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.SM)) {
                    listOf("tcp", "udp").forEach { p ->
                        FilterChip(
                            selected = protocol == p,
                            onClick = { protocol = p },
                            label = { Text(p) },
                            colors = PodroidChipColors(),
                        )
                    }
                }
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it.take(120) },
                    singleLine = false,
                    maxLines = 2,
                    label = { Text(stringResource(R.string.port_forward_note)) },
                    modifier = Modifier.fillMaxWidth(),
                )
                externalErrorRes?.let {
                    Text(
                        text = stringResource(it),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                error?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.MD),
                ) {
                    PodroidGhostButton(
                        text = stringResource(R.string.cancel),
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f),
                    )
                    PodroidPrimaryButton(
                        text = stringResource(R.string.port_forward_save_check),
                        onClick = {
                            val h = host.toIntOrNull()
                            val g = guest.toIntOrNull()
                            when {
                                h == null || h !in 1..65535 -> error =
                                    "host port must be 1..65535"
                                g == null || g !in 1..65535 -> error =
                                    "guest port must be 1..65535"
                                h in PortForwardRepository.RESERVED_HOST_PORTS ->
                                    error = "this host port is reserved"
                                else -> {
                                    error = null
                                    onSave(h, g, protocol, note, true)
                                }
                            }
                        },
                        modifier = Modifier.weight(1f),
                    )
                }

            }
        }
    }
}
