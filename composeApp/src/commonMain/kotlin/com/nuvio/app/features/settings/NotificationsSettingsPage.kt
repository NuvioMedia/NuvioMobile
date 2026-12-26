package com.nuvio.app.features.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.notifications.EpisodeReleaseNotificationsRepository
import com.nuvio.app.features.notifications.EpisodeReleaseNotificationsUiState
import com.nuvio.app.features.notifications.NotificationProfileScope
import com.nuvio.app.features.profiles.NuvioProfile
import com.nuvio.app.features.profiles.PinEntryDialog
import com.nuvio.app.features.profiles.ProfileRepository
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_cancel
import nuvio.composeapp.generated.resources.profile_label_number
import nuvio.composeapp.generated.resources.settings_notifications_episode_release_alerts
import nuvio.composeapp.generated.resources.settings_notifications_episode_release_alerts_description
import nuvio.composeapp.generated.resources.settings_notifications_permission_disabled
import nuvio.composeapp.generated.resources.settings_notifications_profile_scope
import nuvio.composeapp.generated.resources.settings_notifications_profile_scope_all
import nuvio.composeapp.generated.resources.settings_notifications_profile_scope_all_summary
import nuvio.composeapp.generated.resources.settings_notifications_profile_scope_current_suffix
import nuvio.composeapp.generated.resources.settings_notifications_profile_scope_dialog_description
import nuvio.composeapp.generated.resources.settings_notifications_profile_scope_inactive_hint
import nuvio.composeapp.generated.resources.settings_notifications_section_alerts
import org.jetbrains.compose.resources.stringResource

internal fun LazyListScope.notificationsSettingsContent(
    isTablet: Boolean,
    uiState: EpisodeReleaseNotificationsUiState,
    profiles: List<NuvioProfile>,
    activeProfileId: Int,
) {
    item {
        val sortedProfiles = remember(profiles) { profiles.sortedBy { it.profileIndex } }
        var showScopeDialog by remember { mutableStateOf(false) }
        var pendingPinProfile by remember { mutableStateOf<NuvioProfile?>(null) }

        SettingsSection(
            title = stringResource(Res.string.settings_notifications_section_alerts),
            isTablet = isTablet,
        ) {
            SettingsGroup(isTablet = isTablet) {
                SettingsSwitchRow(
                    title = stringResource(Res.string.settings_notifications_episode_release_alerts),
                    description = stringResource(Res.string.settings_notifications_episode_release_alerts_description),
                    checked = uiState.isEnabled,
                    enabled = !uiState.isLoading,
                    isTablet = isTablet,
                    onCheckedChange = EpisodeReleaseNotificationsRepository::setEnabled,
                )
                if (sortedProfiles.size > 1) {
                    SettingsNavigationRow(
                        title = stringResource(Res.string.settings_notifications_profile_scope),
                        description = notificationProfileScopeSummary(
                            scope = uiState.profileScope,
                            profiles = sortedProfiles,
                        ),
                        enabled = !uiState.isLoading,
                        isTablet = isTablet,
                        onClick = { showScopeDialog = true },
                    )
                }
            }
            if (sortedProfiles.size > 1 && uiState.isEnabled && !uiState.isActiveProfileIncluded) {
                Text(
                    text = stringResource(Res.string.settings_notifications_profile_scope_inactive_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = NuvioTokens.Radius.card, top = 12.dp, end = NuvioTokens.Radius.card),
                )
            }
            NotificationWarnings(uiState = uiState)
        }

        if (showScopeDialog) {
            NotificationProfileScopeDialog(
                selectedScope = uiState.profileScope,
                profiles = sortedProfiles,
                activeProfileId = activeProfileId,
                onAllSelected = {
                    showScopeDialog = false
                    EpisodeReleaseNotificationsRepository.setProfileScope(NotificationProfileScope.AllProfiles)
                },
                onProfileSelected = { profile ->
                    showScopeDialog = false
                    if (profile.profileIndex != activeProfileId && profile.pinEnabled) {
                        pendingPinProfile = profile
                    } else {
                        EpisodeReleaseNotificationsRepository.setProfileScope(
                            NotificationProfileScope.SelectedProfiles(setOf(profile.profileIndex)),
                        )
                    }
                },
                onDismiss = { showScopeDialog = false },
            )
        }

        pendingPinProfile?.let { profile ->
            val profileLabel = profileDisplayName(profile)
            PinEntryDialog(
                profileName = profileLabel,
                onVerify = { pin -> ProfileRepository.verifyPin(profile.profileIndex, pin) },
                onVerified = {
                    pendingPinProfile = null
                    EpisodeReleaseNotificationsRepository.setProfileScope(
                        NotificationProfileScope.SelectedProfiles(setOf(profile.profileIndex)),
                    )
                },
                onDismiss = { pendingPinProfile = null },
            )
        }
    }
}

@Composable
private fun NotificationProfileScopeDialog(
    selectedScope: NotificationProfileScope,
    profiles: List<NuvioProfile>,
    activeProfileId: Int,
    onAllSelected: () -> Unit,
    onProfileSelected: (NuvioProfile) -> Unit,
    onDismiss: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    DialogSurface(
        onDismissRequest = onDismiss,
        title = stringResource(Res.string.settings_notifications_profile_scope),
    ) {
        Text(
            text = stringResource(Res.string.settings_notifications_profile_scope_dialog_description),
            style = MaterialTheme.typography.bodyMedium,
            color = tokens.colors.textSecondary,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(role = Role.RadioButton, onClick = onAllSelected)
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(tokens.spacing.controlGap),
        ) {
            RadioButton(
                selected = selectedScope is NotificationProfileScope.AllProfiles,
                onClick = onAllSelected,
            )
            Text(
                text = stringResource(Res.string.settings_notifications_profile_scope_all),
                style = MaterialTheme.typography.bodyLarge,
                color = tokens.colors.textPrimary,
            )
        }
        profiles.forEach { profile ->
            val isSelected = selectedScope is NotificationProfileScope.SelectedProfiles &&
                selectedScope.profileIds == setOf(profile.profileIndex)
            val baseName = profileDisplayName(profile)
            val label = if (profile.profileIndex == activeProfileId) {
                stringResource(Res.string.settings_notifications_profile_scope_current_suffix, baseName)
            } else {
                baseName
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.RadioButton) { onProfileSelected(profile) }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(tokens.spacing.controlGap),
            ) {
                RadioButton(
                    selected = isSelected,
                    onClick = { onProfileSelected(profile) },
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyLarge,
                    color = tokens.colors.textPrimary,
                    modifier = Modifier.weight(1f),
                )
                if (profile.pinEnabled) {
                    Icon(
                        imageVector = Icons.Rounded.Lock,
                        contentDescription = null,
                        tint = tokens.colors.textSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
        DialogButtons {
            DialogButton(
                text = stringResource(Res.string.action_cancel),
                onClick = onDismiss,
            )
        }
    }
}

@Composable
private fun notificationProfileScopeSummary(
    scope: NotificationProfileScope,
    profiles: List<NuvioProfile>,
): String = when (scope) {
    NotificationProfileScope.AllProfiles ->
        stringResource(Res.string.settings_notifications_profile_scope_all_summary)
    is NotificationProfileScope.SelectedProfiles -> {
        val selectedNames = profiles
            .filter { it.profileIndex in scope.profileIds }
            .map { profileDisplayName(it) }
        if (selectedNames.isNotEmpty()) {
            selectedNames.joinToString(", ")
        } else {
            stringResource(Res.string.settings_notifications_profile_scope_all_summary)
        }
    }
}

@Composable
private fun profileDisplayName(profile: NuvioProfile): String =
    profile.name.ifBlank {
        stringResource(Res.string.profile_label_number, profile.profileIndex)
    }

@Composable
private fun NotificationWarnings(uiState: EpisodeReleaseNotificationsUiState) {
    val permissionWarning = stringResource(Res.string.settings_notifications_permission_disabled)
    val warnings = listOfNotNull(
        uiState.errorMessage,
        permissionWarning.takeUnless { uiState.permissionGranted },
    ).distinct()
    if (warnings.isEmpty()) return

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = NuvioTokens.Radius.card, top = 12.dp, end = NuvioTokens.Radius.card),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        warnings.forEach { warning ->
            Text(
                text = warning,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}
