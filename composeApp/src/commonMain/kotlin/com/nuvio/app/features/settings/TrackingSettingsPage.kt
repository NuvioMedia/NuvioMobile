package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.NuvioLoadingIndicator
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.library.LibrarySourceMode
import com.nuvio.app.features.mdblist.MdbListTracker
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.simkl.SimklAnimeIdPreference
import com.nuvio.app.features.simkl.SimklAuthRepository
import com.nuvio.app.features.simkl.SimklAuthUiState
import com.nuvio.app.features.simkl.SimklConnectionMode
import com.nuvio.app.features.simkl.SimklRewatchMode
import com.nuvio.app.features.simkl.SimklWatchedThresholdRange
import com.nuvio.app.features.simkl.isSimklRewatchModeSelectable
import com.nuvio.app.features.tracking.TrackingProviderId
import com.nuvio.app.features.tracking.TrackingRatings
import com.nuvio.app.features.tracking.TrackingSettingsRepository
import com.nuvio.app.features.tracking.TrackingSettingsUiState
import com.nuvio.app.features.tracking.WatchProgressSource
import com.nuvio.app.features.tracking.effectiveLibrarySourceMode
import com.nuvio.app.features.tracking.effectiveWatchProgressSource
import com.nuvio.app.features.trakt.MoreLikeThisSourcePreference
import com.nuvio.app.features.trakt.TRAKT_CONTINUE_WATCHING_DAYS_CAP_ALL
import com.nuvio.app.features.trakt.TraktAuthUiState
import com.nuvio.app.features.trakt.TraktConnectionMode
import com.nuvio.app.features.trakt.TraktContinueWatchingDaysOptions
import com.nuvio.app.features.trakt.normalizeTraktContinueWatchingDaysCap
import com.nuvio.app.features.watchprogress.WatchProgressSourceCoordinator
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.tracking_source_mdblist
import nuvio.composeapp.generated.resources.settings_mdblist_library_description
import nuvio.composeapp.generated.resources.settings_mdblist_progress_description
import nuvio.composeapp.generated.resources.action_retry
import nuvio.composeapp.generated.resources.settings_tracking_connect_first
import nuvio.composeapp.generated.resources.settings_tracking_data_sources
import nuvio.composeapp.generated.resources.settings_tracking_nuvio_library_description
import nuvio.composeapp.generated.resources.settings_tracking_nuvio_progress_description
import nuvio.composeapp.generated.resources.settings_tracking_progress_refresh_failed
import nuvio.composeapp.generated.resources.settings_tracking_rewatch_automatic
import nuvio.composeapp.generated.resources.settings_tracking_rewatch_automatic_description
import nuvio.composeapp.generated.resources.settings_tracking_rewatch_dialog_subtitle
import nuvio.composeapp.generated.resources.settings_tracking_rewatch_dialog_title
import nuvio.composeapp.generated.resources.settings_tracking_rewatch_semi_automatic
import nuvio.composeapp.generated.resources.settings_tracking_rewatch_semi_automatic_description
import nuvio.composeapp.generated.resources.settings_tracking_rewatch_off
import nuvio.composeapp.generated.resources.settings_tracking_rewatch_off_description
import nuvio.composeapp.generated.resources.settings_tracking_rewatch_subtitle
import nuvio.composeapp.generated.resources.settings_tracking_rewatch_title
import nuvio.composeapp.generated.resources.settings_tracking_completion_subtitle
import nuvio.composeapp.generated.resources.settings_tracking_completion_title
import nuvio.composeapp.generated.resources.settings_tracking_completion_value
import nuvio.composeapp.generated.resources.settings_tracking_services
import nuvio.composeapp.generated.resources.settings_tracking_simkl_library_description
import nuvio.composeapp.generated.resources.settings_tracking_simkl_progress_description
import nuvio.composeapp.generated.resources.settings_tracking_simkl_recommendations_description
import nuvio.composeapp.generated.resources.settings_tracking_source_fallback
import nuvio.composeapp.generated.resources.settings_tracking_tmdb_recommendations_description
import nuvio.composeapp.generated.resources.settings_tracking_trakt_library_description
import nuvio.composeapp.generated.resources.settings_tracking_trakt_progress_description
import nuvio.composeapp.generated.resources.settings_tracking_trakt_progress_required
import nuvio.composeapp.generated.resources.settings_tracking_trakt_recommendations_description
import nuvio.composeapp.generated.resources.settings_tracking_viewing_discovery
import nuvio.composeapp.generated.resources.settings_tracking_anime_id_dialog_subtitle
import nuvio.composeapp.generated.resources.settings_tracking_anime_id_dialog_title
import nuvio.composeapp.generated.resources.settings_tracking_anime_id_imdb
import nuvio.composeapp.generated.resources.settings_tracking_anime_id_imdb_description
import nuvio.composeapp.generated.resources.settings_tracking_anime_id_kitsu
import nuvio.composeapp.generated.resources.settings_tracking_anime_id_kitsu_description
import nuvio.composeapp.generated.resources.settings_tracking_anime_id_tvdb
import nuvio.composeapp.generated.resources.settings_tracking_anime_id_tvdb_description
import nuvio.composeapp.generated.resources.settings_tracking_anime_id_mal
import nuvio.composeapp.generated.resources.settings_tracking_anime_id_mal_description
import nuvio.composeapp.generated.resources.settings_tracking_anime_id_subtitle
import nuvio.composeapp.generated.resources.settings_tracking_anime_id_title
import nuvio.composeapp.generated.resources.settings_tracking_anime_section
import nuvio.composeapp.generated.resources.settings_tracking_mdblist_section
import nuvio.composeapp.generated.resources.compose_action_off
import nuvio.composeapp.generated.resources.settings_tracking_ratings
import nuvio.composeapp.generated.resources.settings_tracking_ratings_description
import nuvio.composeapp.generated.resources.settings_tracking_ratings_mdblist_description
import nuvio.composeapp.generated.resources.settings_tracking_ratings_off_description
import nuvio.composeapp.generated.resources.settings_tracking_ratings_picker_subtitle
import nuvio.composeapp.generated.resources.settings_tracking_ratings_simkl_description
import nuvio.composeapp.generated.resources.settings_tracking_ratings_trakt_description
import nuvio.composeapp.generated.resources.settings_mdblist_library_lists
import nuvio.composeapp.generated.resources.settings_mdblist_library_lists_description
import nuvio.composeapp.generated.resources.settings_mdblist_library_lists_summary
import nuvio.composeapp.generated.resources.settings_trakt_comments
import nuvio.composeapp.generated.resources.settings_trakt_comments_description
import nuvio.composeapp.generated.resources.tracking_source_simkl
import nuvio.composeapp.generated.resources.tracking_watch_progress_dialog_subtitle
import nuvio.composeapp.generated.resources.trakt_all_history
import nuvio.composeapp.generated.resources.trakt_continue_watching_subtitle
import nuvio.composeapp.generated.resources.trakt_continue_watching_window
import nuvio.composeapp.generated.resources.trakt_cw_window_subtitle
import nuvio.composeapp.generated.resources.trakt_cw_window_title
import nuvio.composeapp.generated.resources.trakt_days_format
import nuvio.composeapp.generated.resources.trakt_library_source_dialog_subtitle
import nuvio.composeapp.generated.resources.trakt_library_source_dialog_title
import nuvio.composeapp.generated.resources.trakt_library_source_nuvio
import nuvio.composeapp.generated.resources.trakt_library_source_subtitle
import nuvio.composeapp.generated.resources.trakt_library_source_title
import nuvio.composeapp.generated.resources.trakt_library_source_trakt
import nuvio.composeapp.generated.resources.trakt_more_like_this_source_dialog_subtitle
import nuvio.composeapp.generated.resources.trakt_more_like_this_source_dialog_title
import nuvio.composeapp.generated.resources.trakt_more_like_this_source_subtitle
import nuvio.composeapp.generated.resources.trakt_more_like_this_source_title
import nuvio.composeapp.generated.resources.trakt_more_like_this_source_tmdb
import nuvio.composeapp.generated.resources.trakt_more_like_this_source_trakt
import nuvio.composeapp.generated.resources.trakt_more_like_this_source_simkl
import nuvio.composeapp.generated.resources.trakt_watch_progress_dialog_title
import nuvio.composeapp.generated.resources.trakt_watch_progress_source_nuvio
import nuvio.composeapp.generated.resources.trakt_watch_progress_source_trakt
import nuvio.composeapp.generated.resources.trakt_watch_progress_subtitle
import nuvio.composeapp.generated.resources.trakt_watch_progress_title
import kotlin.math.roundToInt
import org.jetbrains.compose.resources.stringResource

internal fun LazyListScope.trackingSettingsContent(
    isTablet: Boolean,
    traktUiState: TraktAuthUiState,
    simklUiState: SimklAuthUiState,
    settingsUiState: TrackingSettingsUiState,
    commentsEnabled: Boolean,
    onCommentsEnabledChange: (Boolean) -> Unit,
    mdbListConnected: Boolean,
) {
    item {
        SettingsSection(
            title = stringResource(Res.string.settings_tracking_services),
            isTablet = isTablet,
        ) {
            TrackingProviderCards(
                isTablet = isTablet,
                traktUiState = traktUiState,
                simklUiState = simklUiState,
            )
        }
    }

    item {
        SettingsSection(
            title = stringResource(Res.string.settings_tracking_data_sources),
            isTablet = isTablet,
        ) {
            TrackingDataSources(
                isTablet = isTablet,
                settingsUiState = settingsUiState,
                traktConnected = traktUiState.mode == TraktConnectionMode.CONNECTED,
                simklConnected = simklUiState.mode == SimklConnectionMode.CONNECTED,
            )
        }
    }

    if (traktUiState.mode == TraktConnectionMode.CONNECTED) {
        item {
            SettingsSection(
                title = stringResource(Res.string.settings_tracking_viewing_discovery),
                isTablet = isTablet,
            ) {
                TrackingViewingAndDiscovery(
                    isTablet = isTablet,
                    settingsUiState = settingsUiState,
                    traktConnected = true,
                    commentsEnabled = commentsEnabled,
                    onCommentsEnabledChange = onCommentsEnabledChange,
                )
            }
        }
    }

    if (simklUiState.mode == SimklConnectionMode.CONNECTED) {
        item {
            SettingsSection(
                title = stringResource(Res.string.settings_tracking_anime_section),
                isTablet = isTablet,
            ) {
                SimklFeaturesSection(
                    isTablet = isTablet,
                    settingsUiState = settingsUiState,
                    accountType = simklUiState.accountType,
                )
            }
        }
    }

    if (mdbListConnected) {
        item {
            SettingsSection(
                title = stringResource(Res.string.settings_tracking_mdblist_section),
                isTablet = isTablet,
            ) {
                MdbListLibraryListsSection(
                    isTablet = isTablet,
                    watchedThresholdPercent = settingsUiState.mdbListWatchedThresholdPercent,
                )
            }
        }
    }
}

private enum class TrackingDataPicker {
    LIBRARY,
    WATCH_PROGRESS,
    MORE_LIKE_THIS,
    RATINGS,
}

@Composable
private fun TrackingDataSources(
    isTablet: Boolean,
    settingsUiState: TrackingSettingsUiState,
    traktConnected: Boolean,
    simklConnected: Boolean,
) {
    var activePickerName by rememberSaveable { mutableStateOf<String?>(null) }
    val activePicker = activePickerName?.let(TrackingDataPicker::valueOf)
    val scope = rememberCoroutineScope()
    val transitionState by remember {
        WatchProgressSourceCoordinator.ensureStarted()
        WatchProgressSourceCoordinator.uiState
    }.collectAsStateWithLifecycle()
    val mdblistConnected by remember { MdbListTracker.ensureLoaded(); MdbListTracker.isAuthenticated }.collectAsStateWithLifecycle()
    val connectedProviders = buildSet {
        if (traktConnected) add(TrackingProviderId.TRAKT)
        if (simklConnected) add(TrackingProviderId.SIMKL)
        if (mdblistConnected) add(TrackingProviderId.MDBLIST)
    }
    val effectiveLibrarySource = effectiveLibrarySourceMode(settingsUiState.librarySourceMode) { provider ->
        provider in connectedProviders
    }
    val effectiveProgressSource = effectiveWatchProgressSource(settingsUiState.watchProgressSource) { provider ->
        provider in connectedProviders
    }
    val libraryFallback = if (effectiveLibrarySource != settingsUiState.librarySourceMode) {
        stringResource(
            Res.string.settings_tracking_source_fallback,
            librarySourceModeLabel(settingsUiState.librarySourceMode),
            librarySourceModeLabel(effectiveLibrarySource),
        )
    } else {
        null
    }
    val progressFallback = if (effectiveProgressSource != settingsUiState.watchProgressSource) {
        stringResource(
            Res.string.settings_tracking_source_fallback,
            watchProgressSourceLabel(settingsUiState.watchProgressSource),
            watchProgressSourceLabel(effectiveProgressSource),
        )
    } else {
        null
    }

    SettingsGroup(isTablet = isTablet) {
        TrackingPreferenceActionRow(
            title = stringResource(Res.string.trakt_library_source_title),
            description = stringResource(Res.string.trakt_library_source_subtitle),
            value = librarySourceModeLabel(effectiveLibrarySource),
            supportingMessage = libraryFallback,
            isTablet = isTablet,
            onClick = { activePickerName = TrackingDataPicker.LIBRARY.name },
        )
        SettingsGroupDivider(isTablet = isTablet)
        TrackingPreferenceActionRow(
            title = stringResource(Res.string.trakt_watch_progress_title),
            description = stringResource(Res.string.trakt_watch_progress_subtitle),
            value = watchProgressSourceLabel(effectiveProgressSource),
            supportingMessage = progressFallback,
            isLoading = transitionState.isRefreshing,
            isTablet = isTablet,
            onClick = { activePickerName = TrackingDataPicker.WATCH_PROGRESS.name },
        )
        if (transitionState.lastRefreshSucceeded == false && !transitionState.isRefreshing) {
            SettingsGroupDivider(isTablet = isTablet)
            TrackingInlineErrorRow(
                isTablet = isTablet,
                message = stringResource(Res.string.settings_tracking_progress_refresh_failed),
                onRetry = {
                    scope.launch {
                        WatchProgressSourceCoordinator.refreshActiveSource(ProfileRepository.activeProfileId)
                    }
                },
            )
        }
        if (traktConnected || simklConnected) {
            val effectiveRecommendationsSource = effectiveTrackingRecommendationsSource(
                source = settingsUiState.moreLikeThisSource,
                traktConnected = traktConnected,
            )
            val recommendationsFallback = if (effectiveRecommendationsSource != settingsUiState.moreLikeThisSource) {
                stringResource(
                    Res.string.settings_tracking_source_fallback,
                    moreLikeThisSourceLabel(settingsUiState.moreLikeThisSource),
                    moreLikeThisSourceLabel(effectiveRecommendationsSource),
                )
            } else {
                null
            }
            SettingsGroupDivider(isTablet = isTablet)
            TrackingPreferenceActionRow(
                title = stringResource(Res.string.trakt_more_like_this_source_title),
                description = stringResource(Res.string.trakt_more_like_this_source_subtitle),
                value = moreLikeThisSourceLabel(effectiveRecommendationsSource),
                supportingMessage = recommendationsFallback,
                isTablet = isTablet,
                onClick = { activePickerName = TrackingDataPicker.MORE_LIKE_THIS.name },
            )
        }
        if (simklConnected || mdblistConnected) {
            val effectiveRatingSource = settingsUiState.ratingSource?.takeIf { it in connectedProviders }
            val ratingsFallback = settingsUiState.ratingSource?.takeIf { effectiveRatingSource == null }?.let { source ->
                stringResource(
                    Res.string.settings_tracking_source_fallback,
                    ratingSourceLabel(source),
                    ratingSourceLabel(null),
                )
            }
            SettingsGroupDivider(isTablet = isTablet)
            TrackingPreferenceActionRow(
                title = stringResource(Res.string.settings_tracking_ratings),
                description = stringResource(Res.string.settings_tracking_ratings_description),
                value = ratingSourceLabel(effectiveRatingSource),
                supportingMessage = ratingsFallback,
                isTablet = isTablet,
                onClick = { activePickerName = TrackingDataPicker.RATINGS.name },
            )
        }
    }

    when (activePicker) {
        TrackingDataPicker.LIBRARY -> TrackingAdaptivePicker(
            isTablet = isTablet,
            title = stringResource(Res.string.trakt_library_source_dialog_title),
            subtitle = stringResource(Res.string.trakt_library_source_dialog_subtitle),
            selectedValue = effectiveLibrarySource,
            options = librarySourceOptions(traktConnected, simklConnected, mdblistConnected),
            onSelected = TrackingSettingsRepository::setLibrarySourceMode,
            onDismiss = { activePickerName = null },
        )
        TrackingDataPicker.WATCH_PROGRESS -> TrackingAdaptivePicker(
            isTablet = isTablet,
            title = stringResource(Res.string.trakt_watch_progress_dialog_title),
            subtitle = stringResource(Res.string.tracking_watch_progress_dialog_subtitle),
            selectedValue = effectiveProgressSource,
            options = watchProgressSourceOptions(traktConnected, simklConnected, mdblistConnected),
            onSelected = { source ->
                scope.launch {
                    WatchProgressSourceCoordinator.selectSource(
                        profileId = ProfileRepository.activeProfileId,
                        source = source,
                    )
                }
            },
            onDismiss = { activePickerName = null },
        )
        TrackingDataPicker.MORE_LIKE_THIS -> TrackingAdaptivePicker(
            isTablet = isTablet,
            title = stringResource(Res.string.trakt_more_like_this_source_dialog_title),
            subtitle = stringResource(Res.string.trakt_more_like_this_source_dialog_subtitle),
            selectedValue = effectiveTrackingRecommendationsSource(
                source = settingsUiState.moreLikeThisSource,
                traktConnected = traktConnected,
            ),
            options = recommendationsSourceOptions(traktConnected),
            onSelected = TrackingSettingsRepository::setMoreLikeThisSource,
            onDismiss = { activePickerName = null },
        )
        TrackingDataPicker.RATINGS -> TrackingAdaptivePicker(
            isTablet = isTablet,
            title = stringResource(Res.string.settings_tracking_ratings),
            subtitle = stringResource(Res.string.settings_tracking_ratings_picker_subtitle),
            selectedValue = settingsUiState.ratingSource?.takeIf { it in connectedProviders },
            options = ratingSourceOptions(traktConnected, simklConnected, mdblistConnected),
            onSelected = TrackingRatings::setSource,
            onDismiss = { activePickerName = null },
        )
        null -> Unit
    }
}

private enum class TrackingViewingPicker {
    CONTINUE_WATCHING,
}

@Composable
private fun TrackingViewingAndDiscovery(
    isTablet: Boolean,
    settingsUiState: TrackingSettingsUiState,
    traktConnected: Boolean,
    commentsEnabled: Boolean,
    onCommentsEnabledChange: (Boolean) -> Unit,
) {
    var activePickerName by rememberSaveable { mutableStateOf<String?>(null) }
    val activePicker = activePickerName?.let(TrackingViewingPicker::valueOf)
    val traktProgressActive = traktConnected && settingsUiState.watchProgressSource == WatchProgressSource.TRAKT
    val connectTraktFirst = stringResource(
        Res.string.settings_tracking_connect_first,
        TrackingBrand.TRAKT.displayName,
    )

    SettingsGroup(isTablet = isTablet) {
        TrackingPreferenceActionRow(
            title = stringResource(Res.string.trakt_continue_watching_window),
            description = stringResource(
                if (traktProgressActive) Res.string.trakt_continue_watching_subtitle
                else Res.string.settings_tracking_trakt_progress_required,
            ),
            value = continueWatchingDaysCapLabel(settingsUiState.continueWatchingDaysCap),
            enabled = traktProgressActive,
            isTablet = isTablet,
            onClick = { activePickerName = TrackingViewingPicker.CONTINUE_WATCHING.name },
        )
        SettingsGroupDivider(isTablet = isTablet)
        SettingsSwitchRow(
            title = stringResource(Res.string.settings_trakt_comments),
            description = listOfNotNull(
                stringResource(Res.string.settings_trakt_comments_description),
                connectTraktFirst.takeUnless { traktConnected },
            ).joinToString("\n"),
            checked = commentsEnabled,
            enabled = traktConnected,
            isTablet = isTablet,
            onCheckedChange = onCommentsEnabledChange,
        )
    }

    when (activePicker) {
        TrackingViewingPicker.CONTINUE_WATCHING -> TrackingAdaptivePicker(
            isTablet = isTablet,
            title = stringResource(Res.string.trakt_cw_window_title),
            subtitle = stringResource(Res.string.trakt_cw_window_subtitle),
            selectedValue = normalizeTraktContinueWatchingDaysCap(settingsUiState.continueWatchingDaysCap),
            options = continueWatchingOptions(),
            onSelected = TrackingSettingsRepository::setContinueWatchingDaysCap,
            onDismiss = { activePickerName = null },
        )
        null -> Unit
    }
}

@Composable
private fun TrackingPreferenceActionRow(
    title: String,
    description: String,
    value: String,
    isTablet: Boolean,
    onClick: () -> Unit,
    supportingMessage: String? = null,
    isLoading: Boolean = false,
    enabled: Boolean = true,
) {
    val tokens = MaterialTheme.nuvio
    SettingsNavigationRow(
        title = title,
        description = listOfNotNull(
            description,
            supportingMessage?.takeIf(String::isNotBlank),
        ).joinToString("\n"),
        enabled = enabled,
        isTablet = isTablet,
        trailingContent = {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (isLoading) {
                    NuvioLoadingIndicator(
                        modifier = Modifier.size(16.dp),
                    )
                }
                Text(
                    text = value,
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.colors.accent,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        onClick = onClick,
    )
}

@Composable
private fun TrackingInlineErrorRow(
    isTablet: Boolean,
    message: String,
    onRetry: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                horizontal = if (isTablet) 20.dp else 16.dp,
                vertical = if (isTablet) 14.dp else 12.dp,
            ),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = message,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
            color = tokens.colors.danger,
        )
        TextButton(onClick = onRetry) {
            Text(stringResource(Res.string.action_retry))
        }
    }
}

@Composable
private fun librarySourceOptions(
    traktConnected: Boolean,
    simklConnected: Boolean,
    mdblistConnected: Boolean,
): List<TrackingPickerOption<LibrarySourceMode>> {
    val traktAvailable = isTrackingBrandAvailable(TrackingBrand.TRAKT, traktConnected, simklConnected)
    val simklAvailable = isTrackingBrandAvailable(TrackingBrand.SIMKL, traktConnected, simklConnected)
    return listOf(
        TrackingPickerOption(
            value = LibrarySourceMode.LOCAL,
            title = stringResource(Res.string.trakt_library_source_nuvio),
            description = stringResource(Res.string.settings_tracking_nuvio_library_description),
        ),
        TrackingPickerOption(
            value = LibrarySourceMode.TRAKT,
            title = stringResource(Res.string.trakt_library_source_trakt),
            description = stringResource(Res.string.settings_tracking_trakt_library_description),
            enabled = traktAvailable,
            unavailableReason = trackingUnavailableReason(TrackingBrand.TRAKT, traktAvailable),
        ),
        TrackingPickerOption(
            value = LibrarySourceMode.SIMKL,
            title = stringResource(Res.string.tracking_source_simkl),
            description = stringResource(Res.string.settings_tracking_simkl_library_description),
            enabled = simklAvailable,
            unavailableReason = trackingUnavailableReason(TrackingBrand.SIMKL, simklAvailable),
        ),
        TrackingPickerOption(
            value = LibrarySourceMode.MDBLIST,
            title = stringResource(Res.string.tracking_source_mdblist),
            description = stringResource(Res.string.settings_mdblist_library_description),
            enabled = mdblistConnected,
            unavailableReason = trackingUnavailableReason(TrackingBrand.MDBLIST, mdblistConnected),
        ),
    )
}

@Composable
private fun watchProgressSourceOptions(
    traktConnected: Boolean,
    simklConnected: Boolean,
    mdblistConnected: Boolean,
): List<TrackingPickerOption<WatchProgressSource>> {
    val traktAvailable = isTrackingBrandAvailable(TrackingBrand.TRAKT, traktConnected, simklConnected)
    val simklAvailable = isTrackingBrandAvailable(TrackingBrand.SIMKL, traktConnected, simklConnected)
    return listOf(
        TrackingPickerOption(
            value = WatchProgressSource.NUVIO_SYNC,
            title = stringResource(Res.string.trakt_watch_progress_source_nuvio),
            description = stringResource(Res.string.settings_tracking_nuvio_progress_description),
        ),
        TrackingPickerOption(
            value = WatchProgressSource.TRAKT,
            title = stringResource(Res.string.trakt_watch_progress_source_trakt),
            description = stringResource(Res.string.settings_tracking_trakt_progress_description),
            enabled = traktAvailable,
            unavailableReason = trackingUnavailableReason(TrackingBrand.TRAKT, traktAvailable),
        ),
        TrackingPickerOption(
            value = WatchProgressSource.SIMKL,
            title = stringResource(Res.string.tracking_source_simkl),
            description = stringResource(Res.string.settings_tracking_simkl_progress_description),
            enabled = simklAvailable,
            unavailableReason = trackingUnavailableReason(TrackingBrand.SIMKL, simklAvailable),
        ),
        TrackingPickerOption(
            value = WatchProgressSource.MDBLIST,
            title = stringResource(Res.string.tracking_source_mdblist),
            description = stringResource(Res.string.settings_mdblist_progress_description),
            enabled = mdblistConnected,
            unavailableReason = trackingUnavailableReason(TrackingBrand.MDBLIST, mdblistConnected),
        ),
    )
}

@Composable
private fun continueWatchingOptions(): List<TrackingPickerOption<Int>> =
    TraktContinueWatchingDaysOptions.map { days ->
        val normalizedDays = normalizeTraktContinueWatchingDaysCap(days)
        TrackingPickerOption(
            value = normalizedDays,
            title = continueWatchingDaysCapLabel(normalizedDays),
        )
    }

@Composable
private fun recommendationsSourceOptions(
    traktConnected: Boolean,
): List<TrackingPickerOption<MoreLikeThisSourcePreference>> {
    val traktAvailable = isTrackingBrandAvailable(TrackingBrand.TRAKT, traktConnected, simklConnected = false)
    val simklConnected = com.nuvio.app.features.simkl.SimklAuthRepository.let {
        it.ensureLoaded()
        it.isAuthenticated.value
    }
    return listOf(
        TrackingPickerOption(
            value = MoreLikeThisSourcePreference.TMDB,
            title = stringResource(Res.string.trakt_more_like_this_source_tmdb),
            description = stringResource(Res.string.settings_tracking_tmdb_recommendations_description),
        ),
        TrackingPickerOption(
            value = MoreLikeThisSourcePreference.TRAKT,
            title = stringResource(Res.string.trakt_more_like_this_source_trakt),
            description = stringResource(Res.string.settings_tracking_trakt_recommendations_description),
            enabled = traktAvailable,
            unavailableReason = trackingUnavailableReason(TrackingBrand.TRAKT, traktAvailable),
        ),
        TrackingPickerOption(
            value = MoreLikeThisSourcePreference.SIMKL,
            title = stringResource(Res.string.trakt_more_like_this_source_simkl),
            description = stringResource(Res.string.settings_tracking_simkl_recommendations_description),
            enabled = simklConnected,
            unavailableReason = if (!simklConnected) stringResource(Res.string.settings_tracking_connect_first, "Simkl") else null,
        ),
    )
}

@Composable
private fun ratingSourceOptions(
    traktConnected: Boolean,
    simklConnected: Boolean,
    mdblistConnected: Boolean,
): List<TrackingPickerOption<TrackingProviderId?>> = listOf(
    TrackingPickerOption(
        value = null,
        title = ratingSourceLabel(null),
        description = stringResource(Res.string.settings_tracking_ratings_off_description),
    ),
    TrackingPickerOption(
        value = TrackingProviderId.TRAKT,
        title = ratingSourceLabel(TrackingProviderId.TRAKT),
        description = stringResource(Res.string.settings_tracking_ratings_trakt_description),
        enabled = traktConnected,
        unavailableReason = trackingUnavailableReason(TrackingBrand.TRAKT, traktConnected),
    ),
    TrackingPickerOption(
        value = TrackingProviderId.SIMKL,
        title = ratingSourceLabel(TrackingProviderId.SIMKL),
        description = stringResource(Res.string.settings_tracking_ratings_simkl_description),
        enabled = simklConnected,
        unavailableReason = trackingUnavailableReason(TrackingBrand.SIMKL, simklConnected),
    ),
    TrackingPickerOption(
        value = TrackingProviderId.MDBLIST,
        title = ratingSourceLabel(TrackingProviderId.MDBLIST),
        description = stringResource(Res.string.settings_tracking_ratings_mdblist_description),
        enabled = mdblistConnected,
        unavailableReason = trackingUnavailableReason(TrackingBrand.MDBLIST, mdblistConnected),
    ),
)

@Composable
private fun ratingSourceLabel(source: TrackingProviderId?): String =
    source?.displayName ?: stringResource(Res.string.compose_action_off)

@Composable
private fun trackingUnavailableReason(
    brand: TrackingBrand,
    connected: Boolean,
): String? = if (connected) {
    null
} else {
    stringResource(Res.string.settings_tracking_connect_first, brand.displayName)
}

@Composable
private fun librarySourceModeLabel(source: LibrarySourceMode): String = when (source) {
    LibrarySourceMode.TRAKT -> stringResource(Res.string.trakt_library_source_trakt)
    LibrarySourceMode.LOCAL -> stringResource(Res.string.trakt_library_source_nuvio)
    LibrarySourceMode.SIMKL -> stringResource(Res.string.tracking_source_simkl)
    LibrarySourceMode.MDBLIST -> stringResource(Res.string.tracking_source_mdblist)
}

@Composable
private fun watchProgressSourceLabel(source: WatchProgressSource): String = when (source) {
    WatchProgressSource.TRAKT -> stringResource(Res.string.trakt_watch_progress_source_trakt)
    WatchProgressSource.NUVIO_SYNC -> stringResource(Res.string.trakt_watch_progress_source_nuvio)
    WatchProgressSource.SIMKL -> stringResource(Res.string.tracking_source_simkl)
    WatchProgressSource.MDBLIST -> stringResource(Res.string.tracking_source_mdblist)
}

@Composable
private fun moreLikeThisSourceLabel(source: MoreLikeThisSourcePreference): String = when (source) {
    MoreLikeThisSourcePreference.TRAKT -> stringResource(Res.string.trakt_more_like_this_source_trakt)
    MoreLikeThisSourcePreference.TMDB -> stringResource(Res.string.trakt_more_like_this_source_tmdb)
    MoreLikeThisSourcePreference.SIMKL -> stringResource(Res.string.trakt_more_like_this_source_simkl)
}

@Composable
private fun continueWatchingDaysCapLabel(daysCap: Int): String {
    val normalized = normalizeTraktContinueWatchingDaysCap(daysCap)
    return if (normalized == TRAKT_CONTINUE_WATCHING_DAYS_CAP_ALL) {
        stringResource(Res.string.trakt_all_history)
    } else {
        stringResource(Res.string.trakt_days_format, normalized)
    }
}

internal fun effectiveTrackingRecommendationsSource(
    source: MoreLikeThisSourcePreference,
    traktConnected: Boolean,
): MoreLikeThisSourcePreference {
    if (source == MoreLikeThisSourcePreference.TRAKT && !traktConnected) {
        return MoreLikeThisSourcePreference.TMDB
    }
    if (source == MoreLikeThisSourcePreference.SIMKL) {
        com.nuvio.app.features.simkl.SimklAuthRepository.ensureLoaded()
        if (!com.nuvio.app.features.simkl.SimklAuthRepository.isAuthenticated.value) {
            return MoreLikeThisSourcePreference.TMDB
        }
    }
    return source
}

@Composable
private fun MdbListLibraryListsSection(isTablet: Boolean, watchedThresholdPercent: Int) {
    var showPicker by rememberSaveable { mutableStateOf(false) }
    val options by remember { MdbListTracker.library.listOptions }.collectAsStateWithLifecycle(emptyList())
    val isRefreshing by remember { MdbListTracker.library.isRefreshing }.collectAsStateWithLifecycle(false)

    SettingsGroup(isTablet = isTablet) {
        TrackingPreferenceActionRow(
            title = stringResource(Res.string.settings_mdblist_library_lists),
            description = stringResource(Res.string.settings_mdblist_library_lists_description),
            value = if (options.isEmpty()) "" else stringResource(
                Res.string.settings_mdblist_library_lists_summary,
                options.count { it.visible },
                options.size,
            ),
            isLoading = isRefreshing && options.isEmpty(),
            isTablet = isTablet,
            onClick = {
                MdbListTracker.library.prepare()
                showPicker = true
            },
        )
        SettingsGroupDivider(isTablet = isTablet)
        CompletionThresholdRow(
            percent = watchedThresholdPercent,
            isTablet = isTablet,
            onCommit = TrackingSettingsRepository::setMdbListWatchedThresholdPercent,
        )
    }

    if (showPicker) {
        MdbListLibraryListsPicker(
            isTablet = isTablet,
            options = options,
            isLoading = isRefreshing,
            onToggle = { option, onResult ->
                MdbListTracker.library.setListVisibleAsync(option.key, !option.visible, onResult)
            },
            onDismiss = { showPicker = false },
        )
    }
}

@Composable
private fun SimklFeaturesSection(
    isTablet: Boolean,
    settingsUiState: TrackingSettingsUiState,
    accountType: String?,
) {
    var showAnimeIdPicker by rememberSaveable { mutableStateOf(false) }
    var showRewatchPicker by rememberSaveable { mutableStateOf(false) }
    var showRewatchUpgradeDialog by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    SettingsGroup(isTablet = isTablet) {
        TrackingPreferenceActionRow(
            title = stringResource(Res.string.settings_tracking_anime_id_title),
            description = stringResource(Res.string.settings_tracking_anime_id_subtitle),
            value = animeIdPreferenceLabel(settingsUiState.simklAnimeIdPreference),
            isTablet = isTablet,
            onClick = { showAnimeIdPicker = true },
        )
        SettingsGroupDivider(isTablet = isTablet)
        CompletionThresholdRow(
            percent = settingsUiState.simklWatchedThresholdPercent,
            isTablet = isTablet,
            onCommit = TrackingSettingsRepository::setSimklWatchedThresholdPercent,
        )
        SettingsGroupDivider(isTablet = isTablet)
        TrackingPreferenceActionRow(
            title = stringResource(Res.string.settings_tracking_rewatch_title),
            description = stringResource(Res.string.settings_tracking_rewatch_subtitle),
            value = simklRewatchModeLabel(settingsUiState.simklRewatchMode),
            isTablet = isTablet,
            onClick = { showRewatchPicker = true },
        )
    }

    if (showAnimeIdPicker) {
        TrackingAdaptivePicker(
            isTablet = isTablet,
            title = stringResource(Res.string.settings_tracking_anime_id_dialog_title),
            subtitle = stringResource(Res.string.settings_tracking_anime_id_dialog_subtitle),
            selectedValue = settingsUiState.simklAnimeIdPreference,
            options = animeIdPreferenceOptions(),
            onSelected = TrackingSettingsRepository::setSimklAnimeIdPreference,
            onDismiss = { showAnimeIdPicker = false },
        )
    }

    if (showRewatchPicker) {
        TrackingAdaptivePicker(
            isTablet = isTablet,
            title = stringResource(Res.string.settings_tracking_rewatch_dialog_title),
            subtitle = stringResource(Res.string.settings_tracking_rewatch_dialog_subtitle),
            selectedValue = settingsUiState.simklRewatchMode,
            options = simklRewatchModeOptions(),
            onSelected = { mode ->
                if (mode == SimklRewatchMode.OFF) {
                    scope.launch { TrackingSettingsRepository.setSimklRewatchMode(mode) }
                } else {
                    // Simkl only stores rewatch sessions for Pro and VIP, so the plan is validated
                    // at the moment the user enables the feature instead of on the first write.
                    scope.launch {
                        val plan = SimklAuthRepository.ensurePlanLoaded()
                        if (isSimklRewatchModeSelectable(mode, plan)) {
                            TrackingSettingsRepository.setSimklRewatchMode(mode)
                        } else {
                            showRewatchUpgradeDialog = true
                        }
                    }
                }
            },
            onDismiss = { showRewatchPicker = false },
        )
    }

    if (showRewatchUpgradeDialog) {
        SimklRewatchUpgradeDialog(onDismiss = { showRewatchUpgradeDialog = false })
    }
}

/**
 * Where a Simkl playback counts as finished.
 *
 * The slider cannot start below 80%: Simkl marks a playback watched at that point itself. Everything
 * above is the user's call, and a playback stopped below the chosen value is reported to Simkl as a
 * pause, so stopping early cannot mark a title watched behind the user's back.
 */
@Composable
private fun CompletionThresholdRow(
    percent: Int,
    isTablet: Boolean,
    onCommit: (Int) -> Unit,
) {
    val horizontalPadding = if (isTablet) 20.dp else 16.dp
    var sliderValue by remember(percent) { mutableFloatStateOf(percent.toFloat()) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(Res.string.settings_tracking_completion_title),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = stringResource(
                    Res.string.settings_tracking_completion_value,
                    sliderValue.roundToInt().toString(),
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = stringResource(Res.string.settings_tracking_completion_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val thresholdSliderState = remember(percent) {
            SliderState(
                value = percent.toFloat(),
                steps = SimklWatchedThresholdRange.last - SimklWatchedThresholdRange.first - 1,
                trackRange = SimklWatchedThresholdRange.first.toFloat()..
                    SimklWatchedThresholdRange.last.toFloat(),
            )
        }
        @OptIn(ExperimentalMaterial3Api::class)
        Slider(
            state = thresholdSliderState,
            onValueChange = { candidate ->
                sliderValue = candidate
                thresholdSliderState.value = candidate
            },
            onValueChangeFinished = {
                onCommit(sliderValue.roundToInt())
            },
            colors = SliderDefaults.colors(
                thumbColor = MaterialTheme.colorScheme.primary,
                activeTrackColor = MaterialTheme.colorScheme.primary,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun simklRewatchModeOptions(): List<TrackingPickerOption<SimklRewatchMode>> = listOf(
    TrackingPickerOption(
        value = SimklRewatchMode.OFF,
        title = stringResource(Res.string.settings_tracking_rewatch_off),
        description = stringResource(Res.string.settings_tracking_rewatch_off_description),
    ),
    TrackingPickerOption(
        value = SimklRewatchMode.SEMI_AUTOMATIC,
        title = stringResource(Res.string.settings_tracking_rewatch_semi_automatic),
        description = stringResource(Res.string.settings_tracking_rewatch_semi_automatic_description),
    ),
    TrackingPickerOption(
        value = SimklRewatchMode.AUTOMATIC,
        title = stringResource(Res.string.settings_tracking_rewatch_automatic),
        description = stringResource(Res.string.settings_tracking_rewatch_automatic_description),
    ),
)

@Composable
private fun simklRewatchModeLabel(mode: SimklRewatchMode): String = when (mode) {
    SimklRewatchMode.OFF -> stringResource(Res.string.settings_tracking_rewatch_off)
    SimklRewatchMode.SEMI_AUTOMATIC -> stringResource(Res.string.settings_tracking_rewatch_semi_automatic)
    SimklRewatchMode.AUTOMATIC -> stringResource(Res.string.settings_tracking_rewatch_automatic)
}

@Composable
private fun animeIdPreferenceOptions(): List<TrackingPickerOption<SimklAnimeIdPreference>> = listOf(
    TrackingPickerOption(
        value = SimklAnimeIdPreference.IMDB,
        title = stringResource(Res.string.settings_tracking_anime_id_imdb),
        description = stringResource(Res.string.settings_tracking_anime_id_imdb_description),
    ),
    TrackingPickerOption(
        value = SimklAnimeIdPreference.MAL,
        title = stringResource(Res.string.settings_tracking_anime_id_mal),
        description = stringResource(Res.string.settings_tracking_anime_id_mal_description),
    ),
    TrackingPickerOption(
        value = SimklAnimeIdPreference.KITSU,
        title = stringResource(Res.string.settings_tracking_anime_id_kitsu),
        description = stringResource(Res.string.settings_tracking_anime_id_kitsu_description),
    ),
    TrackingPickerOption(
        value = SimklAnimeIdPreference.TVDB,
        title = stringResource(Res.string.settings_tracking_anime_id_tvdb),
        description = stringResource(Res.string.settings_tracking_anime_id_tvdb_description),
    ),
)

@Composable
private fun animeIdPreferenceLabel(preference: SimklAnimeIdPreference): String = when (preference) {
    SimklAnimeIdPreference.IMDB -> stringResource(Res.string.settings_tracking_anime_id_imdb)
    SimklAnimeIdPreference.MAL -> stringResource(Res.string.settings_tracking_anime_id_mal)
    SimklAnimeIdPreference.KITSU -> stringResource(Res.string.settings_tracking_anime_id_kitsu)
    SimklAnimeIdPreference.TVDB -> stringResource(Res.string.settings_tracking_anime_id_tvdb)
}
