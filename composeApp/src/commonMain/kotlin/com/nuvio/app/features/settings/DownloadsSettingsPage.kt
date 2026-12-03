package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtonStyle
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogOption
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.nuvioTypeScale
import com.nuvio.app.features.downloads.AbdmPingResult
import com.nuvio.app.features.downloads.DownloadEnginePickerDialog
import com.nuvio.app.features.downloads.DownloadsSettingsRepository
import com.nuvio.app.features.downloads.ExternalDownloadManagers
import com.nuvio.app.features.downloads.displayName
import com.nuvio.app.features.downloads.rememberDownloadsFolderPicker
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_cancel
import nuvio.composeapp.generated.resources.action_save
import nuvio.composeapp.generated.resources.settings_downloads_abdm_desktop_only
import nuvio.composeapp.generated.resources.settings_downloads_abdm_key_description
import nuvio.composeapp.generated.resources.settings_downloads_abdm_key_row
import nuvio.composeapp.generated.resources.settings_downloads_abdm_section
import nuvio.composeapp.generated.resources.settings_downloads_abdm_url_description
import nuvio.composeapp.generated.resources.settings_downloads_abdm_url_row
import nuvio.composeapp.generated.resources.settings_downloads_engine_row
import nuvio.composeapp.generated.resources.settings_downloads_engine_section
import nuvio.composeapp.generated.resources.settings_downloads_external_note
import nuvio.composeapp.generated.resources.settings_downloads_folder_clear
import nuvio.composeapp.generated.resources.settings_downloads_folder_description
import nuvio.composeapp.generated.resources.settings_downloads_folder_none
import nuvio.composeapp.generated.resources.settings_downloads_folder_row
import nuvio.composeapp.generated.resources.settings_downloads_folder_section
import nuvio.composeapp.generated.resources.settings_downloads_scan_description
import nuvio.composeapp.generated.resources.settings_downloads_scan_row
import nuvio.composeapp.generated.resources.settings_downloads_test_connection
import nuvio.composeapp.generated.resources.settings_downloads_test_failed
import nuvio.composeapp.generated.resources.settings_downloads_test_running
import nuvio.composeapp.generated.resources.settings_downloads_test_success
import org.jetbrains.compose.resources.stringResource

internal fun LazyListScope.downloadsSettingsContent(isTablet: Boolean) {
    item {
        val settings by remember {
            DownloadsSettingsRepository.ensureLoaded()
            DownloadsSettingsRepository.uiState
        }.collectAsStateWithLifecycle()
        var showEngineDialog by rememberSaveable { mutableStateOf(false) }
        var showUrlDialog by rememberSaveable { mutableStateOf(false) }
        var showKeyDialog by rememberSaveable { mutableStateOf(false) }
        var testing by remember { mutableStateOf(false) }
        var testResult by remember { mutableStateOf<AbdmPingResult?>(null) }
        val coroutineScope = rememberCoroutineScope()
        val folderPicker = rememberDownloadsFolderPicker { picked ->
            if (picked != null) {
                DownloadsSettingsRepository.setFolder(picked.uri, picked.label)
            }
        }

        SettingsSection(
            title = stringResource(Res.string.settings_downloads_engine_section),
            isTablet = isTablet,
        ) {
            SettingsGroup(isTablet = isTablet) {
                SettingsNavigationRow(
                    title = stringResource(Res.string.settings_downloads_engine_row),
                    description = settings.engine.displayName(),
                    isTablet = isTablet,
                    onClick = { showEngineDialog = true },
                )
                SettingsNote(text = stringResource(Res.string.settings_downloads_external_note))
            }
        }

        Spacer(modifier = Modifier.height(sectionGap(isTablet)))

        SettingsSection(
            title = stringResource(Res.string.settings_downloads_folder_section),
            isTablet = isTablet,
        ) {
            SettingsGroup(isTablet = isTablet) {
                SettingsNavigationRow(
                    title = stringResource(Res.string.settings_downloads_folder_row),
                    description = settings.folderLabel
                        ?: stringResource(Res.string.settings_downloads_folder_none),
                    isTablet = isTablet,
                    onClick = { folderPicker() },
                )
                if (settings.hasFolder) {
                    SettingsGroupDivider(isTablet = isTablet)
                    SettingsNavigationRow(
                        title = stringResource(Res.string.settings_downloads_folder_clear),
                        description = stringResource(Res.string.settings_downloads_folder_description),
                        isTablet = isTablet,
                        onClick = { DownloadsSettingsRepository.setFolder(null, null) },
                    )
                }
                SettingsGroupDivider(isTablet = isTablet)
                SettingsSwitchRow(
                    title = stringResource(Res.string.settings_downloads_scan_row),
                    description = stringResource(Res.string.settings_downloads_scan_description),
                    checked = settings.scanExternalFiles,
                    isTablet = isTablet,
                    onCheckedChange = DownloadsSettingsRepository::setScanExternalFiles,
                )
            }
        }

        Spacer(modifier = Modifier.height(sectionGap(isTablet)))

        SettingsSection(
            title = stringResource(Res.string.settings_downloads_abdm_section),
            isTablet = isTablet,
        ) {
            SettingsGroup(isTablet = isTablet) {
                SettingsNavigationRow(
                    title = stringResource(Res.string.settings_downloads_abdm_url_row),
                    description = settings.normalizedAbdmUrl,
                    isTablet = isTablet,
                    onClick = { showUrlDialog = true },
                )
                SettingsGroupDivider(isTablet = isTablet)
                SettingsNavigationRow(
                    title = stringResource(Res.string.settings_downloads_abdm_key_row),
                    description = if (settings.abdmApiKey.isBlank()) {
                        stringResource(Res.string.settings_downloads_abdm_key_description)
                    } else {
                        "•".repeat(settings.abdmApiKey.length.coerceIn(4, 12))
                    },
                    isTablet = isTablet,
                    onClick = { showKeyDialog = true },
                )
                SettingsGroupDivider(isTablet = isTablet)
                SettingsNavigationRow(
                    title = if (testing) {
                        stringResource(Res.string.settings_downloads_test_running)
                    } else {
                        stringResource(Res.string.settings_downloads_test_connection)
                    },
                    description = when (val result = testResult) {
                        is AbdmPingResult.Success -> stringResource(
                            Res.string.settings_downloads_test_success,
                            result.detail,
                        )
                        is AbdmPingResult.Failure -> stringResource(
                            Res.string.settings_downloads_test_failed,
                            result.detail ?: "",
                        )
                        null -> stringResource(Res.string.settings_downloads_abdm_desktop_only)
                    },
                    enabled = !testing,
                    isTablet = isTablet,
                    onClick = {
                        testing = true
                        testResult = null
                        coroutineScope.launch {
                            testResult = ExternalDownloadManagers.pingAbdm(
                                baseUrl = settings.normalizedAbdmUrl,
                                apiKey = settings.abdmApiKey,
                            )
                            testing = false
                        }
                    },
                )
            }
        }

        if (showEngineDialog) {
            DownloadEnginePickerDialog(
                selected = settings.engine,
                onSelect = { engine ->
                    DownloadsSettingsRepository.setEngine(engine)
                    showEngineDialog = false
                },
                onDismiss = { showEngineDialog = false },
            )
        }

        if (showUrlDialog) {
            DownloadSettingTextDialog(
                title = stringResource(Res.string.settings_downloads_abdm_url_row),
                description = stringResource(Res.string.settings_downloads_abdm_url_description),
                initialValue = settings.abdmIntegrationUrl,
                onSave = DownloadsSettingsRepository::setAbdmIntegrationUrl,
                onDismiss = { showUrlDialog = false },
            )
        }

        if (showKeyDialog) {
            DownloadSettingTextDialog(
                title = stringResource(Res.string.settings_downloads_abdm_key_row),
                description = stringResource(Res.string.settings_downloads_abdm_key_description),
                initialValue = settings.abdmApiKey,
                isSecret = true,
                onSave = DownloadsSettingsRepository::setAbdmApiKey,
                onDismiss = { showKeyDialog = false },
            )
        }
    }
}

private fun sectionGap(isTablet: Boolean) =
    if (isTablet) NuvioTokens.Space.s18 else 16.dp

@Composable
private fun SettingsNote(text: String) {
    Text(
        text = text,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        style = MaterialTheme.nuvioTypeScale.bodySm,
        color = MaterialTheme.nuvio.colors.textMuted,
    )
}

@Composable
private fun DownloadSettingTextDialog(
    title: String,
    description: String,
    initialValue: String,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
    isSecret: Boolean = false,
) {
    var draft by rememberSaveable(initialValue) { mutableStateOf(initialValue) }
    DialogSurface(
        onDismissRequest = onDismiss,
        title = title,
    ) {
        Text(
            text = description,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.nuvio.colors.textMuted,
        )
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            visualTransformation = if (isSecret) {
                PasswordVisualTransformation()
            } else {
                androidx.compose.ui.text.input.VisualTransformation.None
            },
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.75f),
                unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.42f),
                focusedContainerColor = MaterialTheme.colorScheme.surface,
                unfocusedContainerColor = MaterialTheme.colorScheme.surface,
            ),
        )
        DialogButtons {
            DialogButton(
                text = stringResource(Res.string.action_cancel),
                onClick = onDismiss,
            )
            DialogButton(
                text = stringResource(Res.string.action_save),
                onClick = {
                    onSave(draft.trim())
                    onDismiss()
                },
                style = DialogButtonStyle.Primary,
            )
        }
    }
}
