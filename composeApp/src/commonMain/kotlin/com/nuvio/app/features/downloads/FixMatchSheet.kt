package com.nuvio.app.features.downloads

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.nuvio.app.core.ui.NuvioModalBottomSheet
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.dismissNuvioBottomSheet
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.nuvioSafeBottomPadding
import com.nuvio.app.core.ui.nuvioTypeScale
import com.nuvio.app.features.home.MetaPreview
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.downloads_fix_match_empty
import nuvio.composeapp.generated.resources.downloads_fix_match_placeholder
import nuvio.composeapp.generated.resources.downloads_fix_match_search
import nuvio.composeapp.generated.resources.downloads_fix_match_title
import nuvio.composeapp.generated.resources.downloads_fix_match_updated
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FixMatchSheet(
    item: DownloadItem?,
    onDismiss: () -> Unit,
) {
    if (item == null) return
    val tokens = MaterialTheme.nuvio
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()

    val initialQuery = remember(item.id) {
        LocalMediaMetadataParser.parse(item.fileName)?.title?.ifBlank { item.title } ?: item.title
    }
    var query by remember(item.id) { mutableStateOf(initialQuery) }
    var isSearching by remember(item.id) { mutableStateOf(false) }
    var isApplying by remember(item.id) { mutableStateOf(false) }
    var hasSearched by remember(item.id) { mutableStateOf(false) }
    var results by remember(item.id) { mutableStateOf<List<MetaPreview>>(emptyList()) }

    fun runSearch() {
        val trimmed = query.trim()
        if (trimmed.isBlank() || isSearching) return
        isSearching = true
        hasSearched = true
        scope.launch {
            try {
                results = LocalMediaMetadataFetcher.searchCandidates(
                    query = trimmed,
                    type = if (item.isEpisode) "series" else "movie",
                )
            } finally {
                isSearching = false
            }
        }
    }

    LaunchedEffect(item.id) {
        runSearch()
    }

    NuvioModalBottomSheet(
        onDismissRequest = {
            scope.launch { dismissNuvioBottomSheet(sheetState, onDismiss) }
        },
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = tokens.spacing.screenHorizontal,
                    end = tokens.spacing.screenHorizontal,
                    bottom = nuvioSafeBottomPadding(tokens.spacing.screenHorizontal),
                ),
            verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s12),
        ) {
            Text(
                text = stringResource(Res.string.downloads_fix_match_title),
                style = MaterialTheme.typography.titleLarge,
                color = tokens.colors.textPrimary,
            )
            Text(
                text = item.fileName,
                style = MaterialTheme.nuvioTypeScale.bodySm,
                color = tokens.colors.textMuted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text(stringResource(Res.string.downloads_fix_match_placeholder)) },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Button(
                    enabled = query.isNotBlank() && !isSearching && !isApplying,
                    onClick = { runSearch() },
                ) {
                    Text(stringResource(Res.string.downloads_fix_match_search))
                }
            }

            if (isSearching || isApplying) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = NuvioTokens.Space.s16),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(28.dp))
                }
            } else if (hasSearched && results.isEmpty()) {
                Text(
                    text = stringResource(Res.string.downloads_fix_match_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.colors.textMuted,
                    modifier = Modifier.padding(vertical = NuvioTokens.Space.s16),
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8),
                ) {
                    items(items = results, key = { "${it.type}:${it.id}" }) { candidate ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    isApplying = true
                                    scope.launch {
                                        val updated = LocalMediaMetadataFetcher.applyManualMatch(item, candidate)
                                        DownloadsRepository.updateLocalItemMetadata(updated)
                                        NuvioToastController.show(
                                            getString(Res.string.downloads_fix_match_updated, updated.title),
                                        )
                                        isApplying = false
                                        dismissNuvioBottomSheet(sheetState, onDismiss)
                                    }
                                }
                                .padding(vertical = NuvioTokens.Space.s6),
                            horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s12),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            AsyncImage(
                                model = candidate.poster,
                                contentDescription = candidate.name,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(width = 44.dp, height = 64.dp)
                                    .clip(RoundedCornerShape(6.dp)),
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s2),
                            ) {
                                Text(
                                    text = candidate.name,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = tokens.colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = listOfNotNull(
                                        candidate.type.replaceFirstChar { it.uppercase() },
                                        candidate.releaseInfo?.takeIf { it.isNotBlank() },
                                        candidate.id.takeIf { it.startsWith("tt") },
                                    ).joinToString(DownloadTextSeparator),
                                    style = MaterialTheme.nuvioTypeScale.bodySm,
                                    color = tokens.colors.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
