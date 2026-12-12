package com.nuvio.app.features.settings

import com.nuvio.app.core.sync.AppForegroundMonitor
import com.nuvio.app.core.sync.AppVisibility
import com.nuvio.app.features.membership.MemberAccess
import com.nuvio.app.features.membership.MemberAccessRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

internal data class AppIconSettingsState(
    val selected: AppIconOption = AppIconOption.ORIGINAL,
    val pending: AppIconOption? = null,
    val changeFailed: Boolean = false,
)

internal object AppIconRepository {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val _state = MutableStateFlow(AppIconSettingsState())
    val state: StateFlow<AppIconSettingsState> = _state.asStateFlow()

    private var hasLoaded = false

    fun ensureLoaded() {
        if (hasLoaded) return
        hasLoaded = true
        val savedKey = AppIconPlatform.loadSelectedIconKey()
        val savedIcon = AppIconOption.entries.firstOrNull { it.key == savedKey }
        val selected = savedIcon ?: AppIconOption.fromPlatformName(AppIconPlatform.currentIconName())
        if (savedIcon == null && selected != AppIconOption.ORIGINAL) {
            AppIconPlatform.saveSelectedIconKey(selected.key)
        }
        _state.value = AppIconSettingsState(selected = selected)
        scope.launch { revertWhenEntitlementLost() }
    }

    suspend fun select(icon: AppIconOption) {
        ensureLoaded()
        val current = _state.value
        if (current.pending != null || current.selected == icon) return

        _state.value = current.copy(
            pending = icon,
            changeFailed = false,
        )

        val changed = runCatching {
            AppIconPlatform.activateIcon(icon.platformName)
        }.getOrDefault(false)
        _state.value = if (changed) {
            AppIconPlatform.saveSelectedIconKey(icon.key)
            AppIconSettingsState(selected = icon)
        } else {
            current.copy(changeFailed = true)
        }
    }

    fun clearFailure() {
        val current = _state.value
        if (!current.changeFailed) return
        _state.value = current.copy(changeFailed = false)
    }

    private suspend fun revertWhenEntitlementLost() {
        MemberAccessRepository.verifiedAccess.filterNotNull().collect { access ->
            if (isEntitled(access)) return@collect
            if (AppIconPlatform.requiresCloseConfirmation) {
                AppForegroundMonitor.events().first { it == AppVisibility.Background }
            }
            if (!isEntitled(MemberAccessRepository.verifiedAccess.value ?: access)) {
                select(AppIconOption.ORIGINAL)
            }
        }
    }

    private fun isEntitled(access: MemberAccess): Boolean =
        _state.value.selected.entitlement?.let(access.entitlements::includes) ?: true
}
