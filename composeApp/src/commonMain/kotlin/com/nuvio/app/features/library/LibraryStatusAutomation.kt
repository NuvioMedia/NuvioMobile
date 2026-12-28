package com.nuvio.app.features.library

import co.touchlab.kermit.Logger
import com.nuvio.app.features.watched.WatchedItem
import com.nuvio.app.features.watched.WatchedRepository
import com.nuvio.app.features.watchprogress.WatchProgressEntry
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@OptIn(FlowPreview::class)
internal object LibraryStatusAutomation {
    private const val DEBOUNCE_MS = 1_500L

    private val log = Logger.withTag("LibraryStatusAutomation")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var started = false

    fun ensureStarted() {
        if (started) return
        started = true
        scope.launch {
            combine(
                LibraryRepository.localSnapshots.filter { snapshot -> snapshot.hasLoaded },
                WatchProgressRepository.uiState.map { state -> state.entries }.distinctUntilChanged(),
                WatchedRepository.uiState.map { state -> state.items }.distinctUntilChanged(),
                WatchedRepository.fullyWatchedSeriesKeys,
                ::StatusInputs,
            )
                .debounce(DEBOUNCE_MS)
                .map { inputs ->
                    inputs.library.token to LibraryStatusRules.changes(
                        items = inputs.library.items,
                        progress = inputs.progress,
                        watched = inputs.watched,
                        fullyWatchedSeriesKeys = inputs.fullyWatchedSeriesKeys,
                    )
                }
                .filter { (_, changes) -> changes.isNotEmpty() }
                .distinctUntilChanged()
                .collect { (token, changes) ->
                    try {
                        LibraryRepository.applyAutomaticStatusChanges(token, changes)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        log.w(error) { "Failed to update library statuses for profile ${token.profileId}" }
                    }
                }
        }
    }

    private data class StatusInputs(
        val library: LibraryLocalSnapshot,
        val progress: List<WatchProgressEntry>,
        val watched: List<WatchedItem>,
        val fullyWatchedSeriesKeys: Set<String>,
    )
}
