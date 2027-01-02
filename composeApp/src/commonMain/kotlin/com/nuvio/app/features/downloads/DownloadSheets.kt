package com.nuvio.app.features.downloads

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.NuvioBottomSheetActionRow
import com.nuvio.app.core.ui.NuvioBottomSheetDivider
import com.nuvio.app.core.ui.NuvioModalBottomSheet
import com.nuvio.app.core.ui.NuvioStatusModal
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.core.ui.dismissNuvioBottomSheet
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.nuvioSafeBottomPadding
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_cancel
import nuvio.composeapp.generated.resources.action_delete
import nuvio.composeapp.generated.resources.action_delete_confirm_message
import nuvio.composeapp.generated.resources.cw_action_go_to_details
import nuvio.composeapp.generated.resources.downloads_delete_message
import nuvio.composeapp.generated.resources.downloads_delete_title
import nuvio.composeapp.generated.resources.downloads_location_failed
import nuvio.composeapp.generated.resources.downloads_settings_title
import nuvio.composeapp.generated.resources.downloads_show_delete_all
import nuvio.composeapp.generated.resources.downloads_show_episodes
import nuvio.composeapp.generated.resources.tv_cast_season_action
import org.jetbrains.compose.resources.stringResource

/** Download location, Wi-Fi only and subtitle languages, in a sheet instead of a separate page. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DownloadSettingsSheet(
    onDismiss: () -> Unit,
    showSubtitleLibraryAction: Boolean = true,
) {
    val preferences by remember {
        DownloadPreferences.ensureLoaded()
        DownloadPreferences.state
    }.collectAsStateWithLifecycle()
    val folderFailedText = stringResource(Res.string.downloads_location_failed)
    val pickDownloadFolder = rememberDownloadFolderPicker { result ->
        result
            .onSuccess { folder -> DownloadPreferences.setFolder(folder.uri, folder.label) }
            .onFailure { NuvioToastController.show(folderFailedText) }
    }
    val tokens = MaterialTheme.nuvio
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val coroutineScope = rememberCoroutineScope()
    NuvioModalBottomSheet(
        onDismissRequest = {
            coroutineScope.launch { dismissNuvioBottomSheet(sheetState = sheetState, onDismiss = onDismiss) }
        },
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = nuvioSafeBottomPadding(tokens.spacing.screenHorizontal)),
        ) {
            Text(
                text = stringResource(Res.string.downloads_settings_title),
                style = MaterialTheme.typography.titleLarge,
                color = tokens.colors.textPrimary,
                modifier = Modifier.padding(horizontal = tokens.spacing.screenHorizontal, vertical = 8.dp),
            )
            DownloadSettingsCard(
                preferences = preferences,
                onChooseFolder = pickDownloadFolder,
                showSubtitleLibraryAction = showSubtitleLibraryAction,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
    }
}

/** Long-press on a downloaded show: its episodes, its details, or delete every episode at once. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DownloadedShowSheet(
    title: String,
    onDismiss: () -> Unit,
    onOpenEpisodes: () -> Unit,
    onCastToTv: (() -> Unit)? = null,
    onOpenDetails: () -> Unit,
    onDeleteAll: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val coroutineScope = rememberCoroutineScope()

    fun dismissAfter(action: () -> Unit) {
        action()
        coroutineScope.launch { dismissNuvioBottomSheet(sheetState = sheetState, onDismiss = onDismiss) }
    }

    NuvioModalBottomSheet(
        onDismissRequest = {
            coroutineScope.launch { dismissNuvioBottomSheet(sheetState = sheetState, onDismiss = onDismiss) }
        },
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = nuvioSafeBottomPadding(tokens.spacing.screenHorizontal)),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = tokens.colors.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = tokens.spacing.screenHorizontal, vertical = 14.dp),
            )
            NuvioBottomSheetDivider()
            NuvioBottomSheetActionRow(
                icon = Icons.Rounded.VideoLibrary,
                title = stringResource(Res.string.downloads_show_episodes),
                onClick = { dismissAfter(onOpenEpisodes) },
            )
            if (onCastToTv != null) {
                NuvioBottomSheetActionRow(
                    icon = Icons.Rounded.Tv,
                    title = stringResource(Res.string.tv_cast_season_action),
                    onClick = { dismissAfter(onCastToTv) },
                )
            }
            NuvioBottomSheetActionRow(
                icon = Icons.Rounded.Info,
                title = stringResource(Res.string.cw_action_go_to_details),
                onClick = { dismissAfter(onOpenDetails) },
            )
            NuvioBottomSheetActionRow(
                icon = Icons.Rounded.DeleteOutline,
                title = stringResource(Res.string.downloads_show_delete_all),
                onClick = { dismissAfter(onDeleteAll) },
            )
        }
    }
}

/** Confirms deleting several downloads (every episode of a show) and says how much space it frees. */
@Composable
internal fun DeleteDownloadsDialog(
    name: String,
    items: List<DownloadItem>,
    onDismiss: () -> Unit,
) {
    val sizeBytes = items.sumOf { it.sizeOnDiskBytes }
    NuvioStatusModal(
        title = stringResource(Res.string.downloads_delete_title, name),
        message = if (sizeBytes > 0L) {
            stringResource(Res.string.downloads_delete_message, formatBytes(sizeBytes))
        } else {
            stringResource(Res.string.action_delete_confirm_message)
        },
        isVisible = true,
        destructive = true,
        confirmText = stringResource(Res.string.action_delete),
        dismissText = stringResource(Res.string.action_cancel),
        onConfirm = {
            DownloadsRepository.deleteSelected(items)
            onDismiss()
        },
        onDismiss = onDismiss,
    )
}
