package com.nuvio.app.features.library

import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.tracking.TrackingLibraryTab
import com.nuvio.app.features.tracking.TrackingMembershipApplyResult
import com.nuvio.app.features.tracking.TrackingProviderId
import com.nuvio.app.features.tracking.TrackingProviderRegistry
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.library_added_to_status
import nuvio.composeapp.generated.resources.library_added_toast
import nuvio.composeapp.generated.resources.library_removed_toast
import nuvio.composeapp.generated.resources.tracking_list_status_rewritten
import org.jetbrains.compose.resources.getString

internal suspend fun toggleLibraryWithFeedback(
    item: LibraryItem,
    failureMessage: String,
    onRemovalConfirmation: (PendingTrackingMembershipRemoval) -> Unit,
) {
    val wasSaved = LibraryRepository.isSaved(item.id, item.type)
    val toggle: suspend (Set<TrackingProviderId>) -> TrackingMembershipApplyResult = { confirmedProviders ->
        LibraryRepository.toggleSaved(item = item, confirmedRemovalProviders = confirmedProviders)
    }
    val showFailure: suspend (Throwable) -> Unit = { error ->
        NuvioToastController.show(error.message ?: failureMessage)
    }
    executeTrackingMembershipOperation(
        operation = { toggle(emptySet()) },
        onSuccess = { result ->
            if (result.requiresRemovalConfirmation) {
                onRemovalConfirmation(
                    PendingTrackingMembershipRemoval(
                        itemTitle = item.name,
                        confirmations = result.requiredRemovalConfirmations,
                        retry = toggle,
                        onApplied = { applied -> showLibraryToggleFeedback(applied, wasSaved) },
                        onFailure = showFailure,
                    ),
                )
            } else {
                showLibraryToggleFeedback(result, wasSaved)
            }
        },
        onFailure = showFailure,
    )
}

private suspend fun showLibraryToggleFeedback(result: TrackingMembershipApplyResult, wasSaved: Boolean) {
    if (result.rewrites.isNotEmpty()) {
        showTrackingMembershipRewriteFeedback(result)
        return
    }
    val addedStatus = result.addedStatus
    NuvioToastController.show(
        when {
            addedStatus != null -> getString(Res.string.library_added_to_status, getString(addedStatus.titleResource))
            wasSaved -> getString(Res.string.library_removed_toast)
            else -> getString(Res.string.library_added_toast)
        },
    )
}

internal suspend fun showTrackingMembershipRewriteFeedback(result: TrackingMembershipApplyResult) {
    val rewrite = result.rewrites.firstOrNull() ?: return
    val providerName = TrackingProviderRegistry.authProvider(rewrite.providerId)
        ?.descriptor
        ?.displayName
        ?: rewrite.providerId.storageId.replaceFirstChar { char -> char.titlecase() }
    val tabs = TrackingProviderRegistry.libraryProvider(rewrite.providerId)?.snapshot()?.tabs.orEmpty()
    val requestedTitle = tabs.statusTitle(rewrite.requestedListKey, providerName)
    val resolvedTitle = tabs.statusTitle(rewrite.resolvedListKey, providerName)
    NuvioToastController.show(
        getString(
            Res.string.tracking_list_status_rewritten,
            providerName,
            resolvedTitle,
            requestedTitle,
        ),
    )
}

private fun List<TrackingLibraryTab>.statusTitle(
    key: String,
    providerName: String,
): String = firstOrNull { tab -> tab.key == key }
    ?.title
    ?.removePrefix("$providerName ")
    ?: key.substringAfterLast(':')
