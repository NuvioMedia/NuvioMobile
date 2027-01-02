package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.network.ServerConfigurationRepository
import com.nuvio.app.core.sync.UsenetSync
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogButtonStyle
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.nuvio
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

private enum class SyncPrompt(val title: StringResource, val message: StringResource) {
    Enable(Res.string.usenet_sync_title, Res.string.usenet_sync_consent),
    Conflict(Res.string.usenet_sync_choose, Res.string.usenet_sync_replace),
    Delete(Res.string.usenet_sync_delete, Res.string.usenet_sync_delete_confirm),
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun UsenetSyncRows(profileId: Int, loaded: Boolean, isTablet: Boolean) {
    val state by UsenetSync.state.collectAsStateWithLifecycle()
    LaunchedEffect(profileId) { UsenetSync.refresh() }
    if (!state.available) return

    var prompt by remember(profileId, state) { mutableStateOf<SyncPrompt?>(null) }
    SettingsGroupDivider(isTablet = isTablet)
    SettingsSwitchRow(
        title = stringResource(Res.string.usenet_sync_title),
        description = stringResource(
            when {
                state.busy -> Res.string.usenet_sync_busy
                state.removeFailed -> Res.string.usenet_sync_delete_failed
                state.failed -> Res.string.usenet_sync_failed
                state.conflict -> Res.string.usenet_sync_conflict
                state.removed -> Res.string.usenet_sync_removed
                state.enabled -> Res.string.usenet_sync_on
                else -> Res.string.usenet_sync_off
            },
        ),
        checked = state.enabled,
        enabled = !state.busy && (loaded || state.enabled),
        isTablet = isTablet,
        onCheckedChange = { if (it) prompt = SyncPrompt.Enable else UsenetSync.disable() },
    )
    if (!state.removed) {
        FlowRow(modifier = Modifier.padding(horizontal = if (isTablet) 12.dp else 8.dp)) {
            if (state.failed && !state.removeFailed) {
                TextButton(onClick = UsenetSync::retry, enabled = !state.busy) {
                    Text(stringResource(Res.string.action_retry))
                }
            } else if (state.conflict) {
                TextButton(onClick = { prompt = SyncPrompt.Conflict }, enabled = loaded && !state.busy) {
                    Text(stringResource(Res.string.usenet_sync_choose))
                }
            }
            TextButton(onClick = { prompt = SyncPrompt.Delete }, enabled = !state.busy) {
                Text(stringResource(Res.string.usenet_sync_delete))
            }
        }
    }
    prompt?.let { SyncConfirmation(it) { prompt = null } }
}

@Composable
private fun SyncConfirmation(prompt: SyncPrompt, dismiss: () -> Unit) {
    DialogSurface(onDismissRequest = dismiss, title = stringResource(prompt.title)) {
        Column(
            modifier = Modifier.verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(MaterialTheme.nuvio.spacing.listGap),
        ) {
            val server by ServerConfigurationRepository.active.collectAsStateWithLifecycle()
            val message = if (prompt == SyncPrompt.Enable && server.isCustom) Res.string.usenet_sync_custom else prompt.message
            Text(stringResource(message), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.nuvio.colors.textSecondary)
            if (server.isCustom && !server.isSecure) {
                Text(
                    stringResource(if (server.isPublicHost) Res.string.server_warning_public_http else Res.string.server_warning_http),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.nuvio.colors.warning,
                )
            }
            DialogButtons {
                DialogButton(stringResource(Res.string.action_cancel), onClick = dismiss)
                when (prompt) {
                    SyncPrompt.Enable -> DialogButton(
                        stringResource(Res.string.usenet_notice_turn_on),
                        onClick = { dismiss(); UsenetSync.enable() },
                        style = DialogButtonStyle.Primary,
                    )
                    SyncPrompt.Conflict -> {
                        DialogButton(stringResource(Res.string.usenet_sync_device), onClick = { dismiss(); UsenetSync.useLocal() })
                        DialogButton(stringResource(Res.string.usenet_sync_cloud), onClick = { dismiss(); UsenetSync.useCloud() })
                    }
                    SyncPrompt.Delete -> DialogButton(
                        stringResource(Res.string.action_delete),
                        onClick = { dismiss(); UsenetSync.removeCloud() },
                        style = DialogButtonStyle.Destructive,
                    )
                }
            }
        }
    }
}
