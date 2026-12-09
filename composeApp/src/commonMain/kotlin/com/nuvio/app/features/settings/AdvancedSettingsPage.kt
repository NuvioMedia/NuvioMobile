package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.isIos
import com.nuvio.app.core.diagnostics.DebugLogCapture
import com.nuvio.app.core.sync.rememberSettingsBackupActions
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogButtonStyle
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.calendar.CalendarRepository
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.watchprogress.ContinueWatchingEnrichmentCache
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_cancel
import nuvio.composeapp.generated.resources.action_done
import nuvio.composeapp.generated.resources.settings_advanced_biometric_unlock
import nuvio.composeapp.generated.resources.settings_advanced_biometric_unlock_description
import nuvio.composeapp.generated.resources.settings_advanced_clear_cw_cache
import nuvio.composeapp.generated.resources.settings_advanced_clear_cw_cache_done
import nuvio.composeapp.generated.resources.settings_advanced_clear_cw_cache_subtitle
import nuvio.composeapp.generated.resources.settings_advanced_clear_metadata_cache
import nuvio.composeapp.generated.resources.settings_advanced_clear_metadata_cache_done
import nuvio.composeapp.generated.resources.settings_advanced_clear_metadata_cache_subtitle
import nuvio.composeapp.generated.resources.settings_advanced_debug_logs_clear
import nuvio.composeapp.generated.resources.settings_advanced_debug_logs_copy
import nuvio.composeapp.generated.resources.settings_advanced_debug_logs_empty
import nuvio.composeapp.generated.resources.settings_advanced_debug_logs
import nuvio.composeapp.generated.resources.settings_advanced_debug_logs_subtitle
import nuvio.composeapp.generated.resources.settings_advanced_debug_logs_title
import nuvio.composeapp.generated.resources.settings_advanced_dns_over_https
import nuvio.composeapp.generated.resources.settings_advanced_dns_over_https_description
import nuvio.composeapp.generated.resources.settings_advanced_export_settings
import nuvio.composeapp.generated.resources.settings_advanced_export_settings_description
import nuvio.composeapp.generated.resources.settings_advanced_export_settings_title
import nuvio.composeapp.generated.resources.settings_advanced_import_settings
import nuvio.composeapp.generated.resources.settings_advanced_import_settings_description
import nuvio.composeapp.generated.resources.settings_advanced_import_settings_title
import nuvio.composeapp.generated.resources.settings_advanced_remember_last_profile
import nuvio.composeapp.generated.resources.settings_advanced_remember_last_profile_description
import nuvio.composeapp.generated.resources.settings_advanced_section_backup
import nuvio.composeapp.generated.resources.settings_advanced_section_cache
import nuvio.composeapp.generated.resources.settings_advanced_section_diagnostics
import nuvio.composeapp.generated.resources.settings_advanced_section_network
import nuvio.composeapp.generated.resources.settings_advanced_section_startup
import nuvio.composeapp.generated.resources.settings_advanced_sensitive_backup
import nuvio.composeapp.generated.resources.settings_advanced_sensitive_backup_description
import nuvio.composeapp.generated.resources.settings_advanced_backup_password
import nuvio.composeapp.generated.resources.settings_advanced_backup_import_password_hint
import nuvio.composeapp.generated.resources.settings_advanced_backup_export_done
import nuvio.composeapp.generated.resources.settings_advanced_backup_import_done
import nuvio.composeapp.generated.resources.settings_advanced_backup_error_title
import nuvio.composeapp.generated.resources.settings_advanced_backup_error_message
import nuvio.composeapp.generated.resources.settings_advanced_backup_result_title
import nuvio.composeapp.generated.resources.settings_advanced_backup_unknown_error
import nuvio.composeapp.generated.resources.settings_advanced_sentry_reports
import nuvio.composeapp.generated.resources.settings_advanced_sentry_reports_subtitle
import nuvio.composeapp.generated.resources.sentry_disable_dialog_subtitle
import nuvio.composeapp.generated.resources.sentry_disable_dialog_title
import nuvio.composeapp.generated.resources.sentry_enable_dialog_subtitle
import nuvio.composeapp.generated.resources.sentry_enable_dialog_title
import nuvio.composeapp.generated.resources.sentry_help_body
import nuvio.composeapp.generated.resources.sentry_help_title
import nuvio.composeapp.generated.resources.sentry_keep_enabled
import nuvio.composeapp.generated.resources.sentry_not_sent_body
import nuvio.composeapp.generated.resources.sentry_not_sent_title
import nuvio.composeapp.generated.resources.sentry_sent_body
import nuvio.composeapp.generated.resources.sentry_sent_title
import nuvio.composeapp.generated.resources.sentry_turn_off
import nuvio.composeapp.generated.resources.sentry_turn_on
import org.jetbrains.compose.resources.stringResource

internal fun LazyListScope.advancedSettingsContent(
    isTablet: Boolean,
    rememberLastProfileEnabled: Boolean,
) {
    item {
        val biometricEnabledFlow = remember {
            BiometricUnlockSettingsRepository.ensureLoaded()
            BiometricUnlockSettingsRepository.enabled
        }
        val biometricEnabled by biometricEnabledFlow.collectAsStateWithLifecycle()

        SettingsSection(
            title = stringResource(Res.string.settings_advanced_section_startup),
            isTablet = isTablet,
        ) {
            SettingsGroup(isTablet = isTablet) {
                SettingsSwitchRow(
                    title = stringResource(Res.string.settings_advanced_remember_last_profile),
                    description = stringResource(Res.string.settings_advanced_remember_last_profile_description),
                    checked = rememberLastProfileEnabled,
                    isTablet = isTablet,
                    onCheckedChange = ProfileRepository::setRememberLastProfileEnabled,
                )
                if (BiometricUnlockSettingsRepository.isSupported) {
                    SettingsGroupDivider(isTablet = isTablet)
                    SettingsSwitchRow(
                        title = stringResource(Res.string.settings_advanced_biometric_unlock),
                        description = stringResource(Res.string.settings_advanced_biometric_unlock_description),
                        checked = biometricEnabled,
                        isTablet = isTablet,
                        onCheckedChange = BiometricUnlockSettingsRepository::setEnabled,
                    )
                }
            }
        }
    }
    if (!isIos) item {
        val dohEnabledFlow = remember {
            DnsOverHttpsSettingsRepository.ensureLoaded()
            DnsOverHttpsSettingsRepository.enabled
        }
        val dohEnabled by dohEnabledFlow.collectAsStateWithLifecycle()

        SettingsSection(
            title = stringResource(Res.string.settings_advanced_section_network),
            isTablet = isTablet,
        ) {
            SettingsGroup(isTablet = isTablet) {
                SettingsSwitchRow(
                    title = stringResource(Res.string.settings_advanced_dns_over_https),
                    description = stringResource(Res.string.settings_advanced_dns_over_https_description),
                    checked = dohEnabled,
                    isTablet = isTablet,
                    onCheckedChange = DnsOverHttpsSettingsRepository::setEnabled,
                )
            }
        }
    }
    if (!isIos) item {
        var includeSensitive by rememberSaveable { mutableStateOf(false) }
        var exportPassword by remember { mutableStateOf("") }
        var importPassword by remember { mutableStateOf("") }
        var showExportDialog by rememberSaveable { mutableStateOf(false) }
        var showImportDialog by rememberSaveable { mutableStateOf(false) }
        var backupResult by remember { mutableStateOf<BackupResultState?>(null) }
        val backupActions = rememberSettingsBackupActions { result ->
            backupResult = result.fold(
                onSuccess = { BackupResultState(operation = it.operation) },
                onFailure = { BackupResultState(error = it.message, isError = true) },
            )
        }

        SettingsSection(
            title = stringResource(Res.string.settings_advanced_section_backup),
            isTablet = isTablet,
        ) {
            SettingsGroup(isTablet = isTablet) {
                SettingsNavigationRow(
                    title = stringResource(Res.string.settings_advanced_export_settings),
                    description = stringResource(Res.string.settings_advanced_export_settings_description),
                    isTablet = isTablet,
                    onClick = { showExportDialog = true },
                )
                SettingsGroupDivider(isTablet = isTablet)
                SettingsNavigationRow(
                    title = stringResource(Res.string.settings_advanced_import_settings),
                    description = stringResource(Res.string.settings_advanced_import_settings_description),
                    isTablet = isTablet,
                    onClick = { showImportDialog = true },
                )
            }
        }

        if (showExportDialog) {
            SettingsExportDialog(
                includeSensitive = includeSensitive,
                password = exportPassword,
                onIncludeSensitiveChange = { includeSensitive = it },
                onPasswordChange = { exportPassword = it },
                onDismiss = {
                    showExportDialog = false
                    exportPassword = ""
                    includeSensitive = false
                },
                onExport = {
                    showExportDialog = false
                    val include = includeSensitive
                    val password = exportPassword.takeIf { includeSensitive }
                    exportPassword = ""
                    includeSensitive = false
                    backupActions.exportBackup(include, password)
                },
            )
        }
        if (showImportDialog) {
            SettingsImportDialog(
                password = importPassword,
                onPasswordChange = { importPassword = it },
                onDismiss = {
                    showImportDialog = false
                    importPassword = ""
                },
                onImport = {
                    showImportDialog = false
                    backupActions.importBackup(importPassword.takeIf { it.isNotBlank() })
                    importPassword = ""
                },
            )
        }
        backupResult?.let { result ->
            val message = when {
                result.isError -> stringResource(
                    Res.string.settings_advanced_backup_error_message,
                    result.error ?: stringResource(Res.string.settings_advanced_backup_unknown_error),
                )
                result.operation == "export" -> stringResource(Res.string.settings_advanced_backup_export_done)
                else -> stringResource(Res.string.settings_advanced_backup_import_done)
            }
            DialogSurface(
                onDismissRequest = { backupResult = null },
                title = stringResource(
                    if (result.isError) {
                        Res.string.settings_advanced_backup_error_title
                    } else {
                        Res.string.settings_advanced_backup_result_title
                    },
                ),
                message = message,
            ) {
                DialogButtons {
                    DialogButton(
                        text = stringResource(Res.string.action_done),
                        onClick = { backupResult = null },
                        style = DialogButtonStyle.Primary,
                    )
                }
            }
        }
    }
    if (SentrySettingsRepository.isSupported) {
        item {
            val sentryEnabledFlow = remember {
                SentrySettingsRepository.ensureLoaded()
                SentrySettingsRepository.enabled
            }
            val sentryEnabled by sentryEnabledFlow.collectAsStateWithLifecycle()
            var showSentryDialog by rememberSaveable { mutableStateOf(false) }

            SettingsSection(
                title = stringResource(Res.string.settings_advanced_section_diagnostics),
                isTablet = isTablet,
            ) {
                SettingsGroup(isTablet = isTablet) {
                    SettingsSwitchRow(
                        title = stringResource(Res.string.settings_advanced_sentry_reports),
                        description = stringResource(Res.string.settings_advanced_sentry_reports_subtitle),
                        checked = sentryEnabled,
                        isTablet = isTablet,
                        onCheckedChange = { showSentryDialog = true },
                    )
                }
            }

            if (showSentryDialog) {
                SentrySettingsDialog(
                    enabled = sentryEnabled,
                    onConfirm = {
                        SentrySettingsRepository.setEnabled(!sentryEnabled)
                    },
                    onDismiss = {
                        showSentryDialog = false
                    },
                )
            }
        }
    }
    if (DebugLogCapture.isSupported) {
        item {
            val entries by DebugLogCapture.entries.collectAsStateWithLifecycle()
            var showDebugLogs by rememberSaveable { mutableStateOf(false) }

            SettingsSection(
                title = stringResource(Res.string.settings_advanced_section_diagnostics),
                isTablet = isTablet,
            ) {
                SettingsGroup(isTablet = isTablet) {
                    SettingsNavigationRow(
                        title = stringResource(Res.string.settings_advanced_debug_logs),
                        description = stringResource(
                            Res.string.settings_advanced_debug_logs_subtitle,
                            entries.size,
                        ),
                        isTablet = isTablet,
                        onClick = { showDebugLogs = true },
                    )
                }
            }

            if (showDebugLogs) {
                DebugLogsDialog(
                    entries = entries,
                    onClear = DebugLogCapture::clear,
                    onDismiss = { showDebugLogs = false },
                )
            }
        }
    }
    item {
        SettingsSection(
            title = stringResource(Res.string.settings_advanced_section_cache),
            isTablet = isTablet,
        ) {
            SettingsGroup(isTablet = isTablet) {
                val scope = rememberCoroutineScope()
                var cleared by rememberSaveable { mutableStateOf(false) }
                SettingsNavigationRow(
                    title = stringResource(Res.string.settings_advanced_clear_cw_cache),
                    description = if (cleared) {
                        stringResource(Res.string.settings_advanced_clear_cw_cache_done)
                    } else {
                        stringResource(Res.string.settings_advanced_clear_cw_cache_subtitle)
                    },
                    isTablet = isTablet,
                    onClick = {
                        if (!cleared) {
                            ContinueWatchingEnrichmentCache.clearAll(ProfileRepository.activeProfileId)
                            cleared = true
                            scope.launch {
                                CalendarRepository.expireAll()
                            }
                            scope.launch {
                                WatchProgressRepository.clearLocalAndForceSnapshotRefreshFromServer(
                                    ProfileRepository.activeProfileId,
                                )
                            }
                        }
                    },
                )
                SettingsGroupDivider(isTablet = isTablet)
                var metadataCleared by rememberSaveable { mutableStateOf(false) }
                SettingsNavigationRow(
                    title = stringResource(Res.string.settings_advanced_clear_metadata_cache),
                    description = stringResource(
                        if (metadataCleared) {
                            Res.string.settings_advanced_clear_metadata_cache_done
                        } else {
                            Res.string.settings_advanced_clear_metadata_cache_subtitle
                        },
                    ),
                    isTablet = isTablet,
                    onClick = {
                        if (!metadataCleared) {
                            MetadataCacheActions.clearAll()
                            metadataCleared = true
                        }
                    },
                )
            }
        }
    }
}

private data class BackupResultState(
    val operation: String? = null,
    val error: String? = null,
    val isError: Boolean = false,
)

@Composable
private fun SettingsExportDialog(
    includeSensitive: Boolean,
    password: String,
    onIncludeSensitiveChange: (Boolean) -> Unit,
    onPasswordChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onExport: () -> Unit,
) {
    DialogSurface(
        onDismissRequest = onDismiss,
        title = stringResource(Res.string.settings_advanced_export_settings_title),
        message = stringResource(Res.string.settings_advanced_export_settings_description),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(
                checked = includeSensitive,
                onCheckedChange = onIncludeSensitiveChange,
            )
            Text(
                text = stringResource(Res.string.settings_advanced_sensitive_backup),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        Text(
            text = stringResource(Res.string.settings_advanced_sensitive_backup_description),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (includeSensitive) {
            OutlinedTextField(
                value = password,
                onValueChange = onPasswordChange,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text(stringResource(Res.string.settings_advanced_backup_password)) },
                visualTransformation = PasswordVisualTransformation(),
            )
        }
        DialogButtons {
            DialogButton(
                text = stringResource(Res.string.action_cancel),
                onClick = onDismiss,
            )
            DialogButton(
                text = stringResource(Res.string.settings_advanced_export_settings),
                onClick = onExport,
                style = DialogButtonStyle.Primary,
                enabled = !includeSensitive || password.isNotBlank(),
            )
        }
    }
}

@Composable
private fun SettingsImportDialog(
    password: String,
    onPasswordChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onImport: () -> Unit,
) {
    DialogSurface(
        onDismissRequest = onDismiss,
        title = stringResource(Res.string.settings_advanced_import_settings_title),
        message = stringResource(Res.string.settings_advanced_import_settings_description),
    ) {
        OutlinedTextField(
            value = password,
            onValueChange = onPasswordChange,
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text(stringResource(Res.string.settings_advanced_backup_password)) },
            placeholder = { Text(stringResource(Res.string.settings_advanced_backup_import_password_hint)) },
            visualTransformation = PasswordVisualTransformation(),
        )
        DialogButtons {
            DialogButton(
                text = stringResource(Res.string.action_cancel),
                onClick = onDismiss,
            )
            DialogButton(
                text = stringResource(Res.string.settings_advanced_import_settings),
                onClick = onImport,
                style = DialogButtonStyle.Primary,
            )
        }
    }
}

@Composable
private fun DebugLogsDialog(
    entries: List<String>,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    DialogSurface(
        onDismissRequest = onDismiss,
        title = stringResource(Res.string.settings_advanced_debug_logs_title),
    ) {
        Text(
            text = stringResource(Res.string.settings_advanced_debug_logs_subtitle, entries.size),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SelectionContainer {
            Text(
                text = entries.takeIf { it.isNotEmpty() }?.joinToString("\n")
                    ?: stringResource(Res.string.settings_advanced_debug_logs_empty),
                modifier = Modifier
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState()),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        DialogButtons {
            DialogButton(
                text = stringResource(Res.string.settings_advanced_debug_logs_copy),
                onClick = { clipboard.setText(AnnotatedString(entries.joinToString("\n"))) },
                enabled = entries.isNotEmpty(),
            )
            DialogButton(
                text = stringResource(Res.string.settings_advanced_debug_logs_clear),
                onClick = onClear,
                style = DialogButtonStyle.Primary,
                enabled = entries.isNotEmpty(),
            )
        }
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun SentrySettingsDialog(
    enabled: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    DialogSurface(
        onDismissRequest = onDismiss,
        title = stringResource(
                        if (enabled) {
                            Res.string.sentry_disable_dialog_title
                        } else {
                            Res.string.sentry_enable_dialog_title
                        },
                    ),
    ) {
        Text(
            text = stringResource(
                if (enabled) {
                    Res.string.sentry_disable_dialog_subtitle
                } else {
                    Res.string.sentry_enable_dialog_subtitle
                },
            ),
            style = MaterialTheme.typography.bodyLarge,
            color = tokens.colors.textMuted,
        )
        Column(
            verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s12),
        ) {
            SentryInfoSection(
                title = stringResource(Res.string.sentry_help_title),
                body = stringResource(Res.string.sentry_help_body),
            )
            SentryInfoSection(
                title = stringResource(Res.string.sentry_sent_title),
                body = stringResource(Res.string.sentry_sent_body),
            )
            SentryInfoSection(
                title = stringResource(Res.string.sentry_not_sent_title),
                body = stringResource(Res.string.sentry_not_sent_body),
            )
        }
        DialogButtons {
            DialogButton(
                text = stringResource(
                        if (enabled) {
                            Res.string.sentry_keep_enabled
                        } else {
                            Res.string.action_cancel
                        },
                    ),
                onClick = onDismiss,
            )
            DialogButton(
                text = stringResource(
                        if (enabled) {
                            Res.string.sentry_turn_off
                        } else {
                            Res.string.sentry_turn_on
                        },
                    ),
                onClick = {
                    onConfirm()
                    onDismiss()
                },
                style = DialogButtonStyle.Primary,
            )
        }
    }
}

@Composable
private fun SentryInfoSection(
    title: String,
    body: String,
) {
    val tokens = MaterialTheme.nuvio
    Column(
        verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s4),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = tokens.colors.textPrimary,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = body,
            style = MaterialTheme.typography.bodyMedium,
            color = tokens.colors.textMuted,
        )
    }
}
