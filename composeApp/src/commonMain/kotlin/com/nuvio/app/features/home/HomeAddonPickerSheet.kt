package com.nuvio.app.features.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.NuvioModalBottomSheet
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.enabledAddons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.home_addon_picker_catalogs
import nuvio.composeapp.generated.resources.home_addon_picker_empty
import nuvio.composeapp.generated.resources.home_addon_picker_last_active
import nuvio.composeapp.generated.resources.home_addon_picker_last_active_detail
import nuvio.composeapp.generated.resources.home_addon_picker_main
import nuvio.composeapp.generated.resources.home_addon_picker_reset
import nuvio.composeapp.generated.resources.home_addon_picker_subtitle
import nuvio.composeapp.generated.resources.home_addon_picker_title
import org.jetbrains.compose.resources.stringResource

/** Long-press on the Home tab: toggle which addons' catalogs appear on Home. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun HomeAddonPickerSheet(onDismiss: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val selectedGroups by HomeAddonFilter.selectedGroups.collectAsStateWithLifecycle()
    val definitions by produceState(initialValue = emptyList<HomeCatalogDefinition>()) {
        value = withContext(Dispatchers.Default) {
            buildHomeCatalogDefinitions(AddonRepository.uiState.value.addons.enabledAddons())
        }
    }
    val pickerState = remember(selectedGroups, definitions) {
        HomeAddonFilter.buildPickerUiState(definitions, selectedGroups)
    }
    val tokens = MaterialTheme.nuvio
    val lastActiveHint = stringResource(Res.string.home_addon_picker_last_active)
    val lastActiveDetail = stringResource(Res.string.home_addon_picker_last_active_detail)

    NuvioModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(modifier = Modifier.padding(horizontal = NuvioTokens.Space.s20, vertical = NuvioTokens.Space.s8)) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = stringResource(Res.string.home_addon_picker_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.align(Alignment.CenterVertically),
                )
                if (pickerState.canReset) {
                    TextButton(onClick = { HomeAddonFilter.resetToMain() }) {
                        Text(
                            text = stringResource(Res.string.home_addon_picker_reset),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            Text(
                text = stringResource(Res.string.home_addon_picker_subtitle, pickerState.activeCount),
                style = MaterialTheme.typography.bodySmall,
                color = tokens.colors.textSecondary,
            )
        }
        Column(
            modifier = Modifier
                .heightIn(max = 460.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            if (pickerState.rows.isEmpty()) {
                Text(
                    text = stringResource(Res.string.home_addon_picker_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.colors.textSecondary,
                    modifier = Modifier.padding(horizontal = NuvioTokens.Space.s20, vertical = NuvioTokens.Space.s16),
                )
            }
            pickerState.rows.forEach { row ->
                key(row.option.group, row.isOn) {
                    HomeAddonPickerRow(
                        row = row,
                        lastActiveHint = lastActiveHint,
                        lastActiveDetail = lastActiveDetail,
                        onToggle = {
                            if (!row.isLockedLast) {
                                HomeAddonFilter.toggle(row.option.group, definitions)
                            }
                        },
                    )
                }
            }
        }
        Spacer(Modifier.height(NuvioTokens.Space.s16))
    }
}

@Composable
private fun HomeAddonPickerRow(
    row: HomeAddonFilter.PickerRowState,
    lastActiveHint: String,
    lastActiveDetail: String,
    onToggle: () -> Unit,
) {
    val option = row.option
    val isOn = row.isOn
    val isLockedLast = row.isLockedLast
    val tokens = MaterialTheme.nuvio
    val title = if (option.isMain) {
        stringResource(Res.string.home_addon_picker_main, option.name)
    } else {
        option.name
    }
    val rowTitle = title + " · " + stringResource(Res.string.home_addon_picker_catalogs, option.catalogCount)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = NuvioTokens.Space.s8)
            .heightIn(min = NuvioTokens.Space.s56)
            .clip(tokens.shapes.compactCard)
            .background(if (isOn) tokens.colors.accent.copy(alpha = tokens.opacity.hover) else Color.Transparent)
            .semantics {
                if (isLockedLast) stateDescription = lastActiveHint
            }
            .toggleable(
                value = isOn,
                enabled = !isLockedLast,
                role = Role.Switch,
                onValueChange = { onToggle() },
            )
            .padding(horizontal = NuvioTokens.Space.s12, vertical = NuvioTokens.Space.s10),
        horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s14),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .alpha(if (isLockedLast) 0.72f else 1f),
        ) {
            Text(
                text = rowTitle,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (isOn) FontWeight.SemiBold else null,
                color = tokens.colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (isLockedLast) {
                Text(
                    text = lastActiveDetail,
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.colors.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Switch(
            checked = isOn,
            onCheckedChange = null,
            modifier = Modifier.alpha(if (isLockedLast) 0.6f else 1f),
        )
    }
}
