package com.pxkf.qodroid.ui.screens.packagemanager

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.windowsizeclass.WindowSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pxkf.qodroid.R
import com.pxkf.qodroid.ui.components.AdaptiveContainer
import com.pxkf.qodroid.ui.components.PodroidGhostButton
import com.pxkf.qodroid.ui.components.PodroidPrimaryButton
import com.pxkf.qodroid.ui.components.PodroidSectionLabel
import com.pxkf.qodroid.ui.components.PodroidTopBar
import com.pxkf.qodroid.ui.theme.PodroidTokens
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PackageManagerScreen(
    windowSizeClass: WindowSizeClass,
    onNavigateBack: () -> Unit,
    viewModel: PackageManagerViewModel = hiltViewModel(),
) {
    val runStates by viewModel.runStates.collectAsStateWithLifecycle()
    var copiedId by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    Scaffold(
        topBar = {
            PodroidTopBar(
                title = stringResource(R.string.pm_title),
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.back),
                        )
                    }
                },
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        AdaptiveContainer(
            windowSizeClass = windowSizeClass,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            maxWidth = 600,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = PodroidTokens.Spacing.XL),
                verticalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.MD),
            ) {
                Text(
                    text = stringResource(R.string.pm_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(
                        top = PodroidTokens.Spacing.XL,
                        bottom = PodroidTokens.Spacing.XS,
                    ),
                )
                PodroidSectionLabel(stringResource(R.string.pm_section_scripts))
                viewModel.scripts.forEach { script ->
                    PackageScriptCard(
                        script = script,
                        runState = runStates[script.id] ?: ScriptRunState.Idle,
                        copied = copiedId == script.id,
                        onCopy = {
                            viewModel.copyScript(script)
                            copiedId = script.id
                            scope.launch {
                                delay(2_000)
                                if (copiedId == script.id) copiedId = null
                            }
                        },
                        onRun = { viewModel.runScript(script) },
                    )
                }
                Spacer(Modifier.height(PodroidTokens.Spacing.XL2))
            }
        }
    }
}

@Composable
private fun PackageScriptCard(
    script: PackageScript,
    runState: ScriptRunState,
    copied: Boolean,
    onCopy: () -> Unit,
    onRun: () -> Unit,
) {
    val isWorking = runState is ScriptRunState.Working
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(PodroidTokens.Radius.Card),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface,
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Column(
            modifier = Modifier.padding(PodroidTokens.Spacing.LG),
            verticalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.MD),
        ) {
            // Icon + title + description row
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = script.icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(24.dp),
                )
                Spacer(Modifier.size(PodroidTokens.Spacing.SM))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(script.titleRes),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = stringResource(script.descRes),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // Command preview in a mono surface-variant block
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        start = PodroidTokens.Spacing.SM,
                        top = PodroidTokens.Spacing.SM,
                        bottom = PodroidTokens.Spacing.SM,
                    ),
            ) {
                Text(
                    text = stringResource(R.string.pm_command_label),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(PodroidTokens.Spacing.XS))
                Text(
                    text = script.command,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            start = PodroidTokens.Spacing.XS,
                            end = PodroidTokens.Spacing.XS,
                        ),
                )
            }

            // Copy + Run buttons — 12dp spacing between them
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.MD),
            ) {
                PodroidGhostButton(
                    text = stringResource(if (copied) R.string.pm_copied else R.string.pm_copy),
                    onClick = onCopy,
                    modifier = Modifier.weight(1f),
                    enabled = !isWorking,
                )
                PodroidPrimaryButton(
                    text = stringResource(R.string.pm_run),
                    onClick = onRun,
                    modifier = Modifier.weight(1f),
                    enabled = !isWorking,
                )
            }

            // Run result
            when (val state = runState) {
                is ScriptRunState.Idle -> {}
                is ScriptRunState.Working -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.size(PodroidTokens.Spacing.SM))
                        Text(
                            text = stringResource(R.string.pm_running),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                is ScriptRunState.Done -> {
                    Text(
                        text = stringResource(R.string.pm_done_prefix) + "\n" + state.output.ifBlank { "—" },
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                is ScriptRunState.Failed -> {
                    Text(
                        text = stringResource(R.string.pm_failed_prefix) + "\n" + state.reason.ifBlank { "—" },
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}
