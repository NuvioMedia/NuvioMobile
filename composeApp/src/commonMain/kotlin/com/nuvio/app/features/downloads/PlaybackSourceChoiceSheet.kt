package com.nuvio.app.features.downloads

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudQueue
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import com.nuvio.app.core.ui.NuvioBottomSheetDivider
import com.nuvio.app.core.ui.NuvioModalBottomSheet
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.dismissNuvioBottomSheet
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.nuvioSafeBottomPadding
import com.nuvio.app.core.ui.nuvioTypeScale
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.playback_choice_play_downloaded
import nuvio.composeapp.generated.resources.playback_choice_play_downloaded_fallback
import nuvio.composeapp.generated.resources.playback_choice_stream_online
import nuvio.composeapp.generated.resources.playback_choice_stream_online_subtitle
import nuvio.composeapp.generated.resources.playback_choice_title
import org.jetbrains.compose.resources.stringResource

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlaybackSourceChoiceSheet(
    downloadedItem: DownloadItem?,
    title: String,
    episodeLabel: String?,
    onDismiss: () -> Unit,
    onPlayDownloaded: () -> Unit,
    onStreamOnline: () -> Unit,
) {
    if (downloadedItem == null) return
    val tokens = MaterialTheme.nuvio
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val coroutineScope = rememberCoroutineScope()

    fun dismissAfter(action: () -> Unit) {
        action()
        coroutineScope.launch {
            dismissNuvioBottomSheet(sheetState = sheetState, onDismiss = onDismiss)
        }
    }

    val downloadedSubtitle = listOfNotNull(
        downloadedItem.streamTitle.takeIf { it.isNotBlank() },
        formatBytes(downloadedItem.sizeOnDiskBytes).takeIf { downloadedItem.sizeOnDiskBytes > 0L },
        downloadedItem.providerName.takeIf { it.isNotBlank() },
    ).joinToString(DownloadTextSeparator)
        .ifBlank { stringResource(Res.string.playback_choice_play_downloaded_fallback) }

    NuvioModalBottomSheet(
        onDismissRequest = {
            coroutineScope.launch {
                dismissNuvioBottomSheet(sheetState = sheetState, onDismiss = onDismiss)
            }
        },
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = nuvioSafeBottomPadding(tokens.spacing.screenHorizontal)),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = tokens.spacing.screenHorizontal, vertical = NuvioTokens.Space.s14),
                horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s14),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DownloadPoster(item = downloadedItem)
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s4),
                ) {
                    Text(
                        text = stringResource(Res.string.playback_choice_title),
                        style = MaterialTheme.nuvioTypeScale.bodySm,
                        color = tokens.colors.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleLarge,
                        color = tokens.colors.textPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!episodeLabel.isNullOrBlank()) {
                        Text(
                            text = episodeLabel,
                            style = MaterialTheme.typography.bodyMedium,
                            color = tokens.colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            NuvioBottomSheetDivider()
            PlaybackChoiceRow(
                icon = Icons.Rounded.DownloadDone,
                title = stringResource(Res.string.playback_choice_play_downloaded),
                subtitle = downloadedSubtitle,
                onClick = { dismissAfter(onPlayDownloaded) },
            )
            PlaybackChoiceRow(
                icon = Icons.Rounded.CloudQueue,
                title = stringResource(Res.string.playback_choice_stream_online),
                subtitle = stringResource(Res.string.playback_choice_stream_online_subtitle),
                onClick = { dismissAfter(onStreamOnline) },
            )
        }
    }
}

@Composable
private fun PlaybackChoiceRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = tokens.spacing.screenHorizontal, vertical = NuvioTokens.Space.s12),
        horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s14),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tokens.colors.textPrimary,
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s2),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = tokens.colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.nuvioTypeScale.bodySm,
                color = tokens.colors.textSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
