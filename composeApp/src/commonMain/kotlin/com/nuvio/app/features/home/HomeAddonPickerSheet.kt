package com.nuvio.app.features.home

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.NuvioBottomSheetActionRow
import com.nuvio.app.core.ui.NuvioModalBottomSheet
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.dismissNuvioBottomSheet
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.enabledAddons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.home_addon_picker_catalogs
import nuvio.composeapp.generated.resources.home_addon_picker_empty
import nuvio.composeapp.generated.resources.home_addon_picker_main
import nuvio.composeapp.generated.resources.home_addon_picker_subtitle
import nuvio.composeapp.generated.resources.home_addon_picker_title
import org.jetbrains.compose.resources.stringResource

/** Long-press on the Home tab: choose which addon's catalogs Home shows. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HomeAddonPickerSheet(onDismiss: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val selected by HomeAddonFilter.selectedGroup.collectAsStateWithLifecycle()
    val options by produceState(initialValue = emptyList<HomeAddonFilter.Option>()) {
        value = withContext(Dispatchers.Default) {
            val definitions = buildHomeCatalogDefinitions(AddonRepository.uiState.value.addons.enabledAddons())
            HomeAddonFilter.options(definitions)
        }
    }
    val tokens = MaterialTheme.nuvio
    fun choose(group: String?) {
        HomeAddonFilter.select(group)
        scope.launch { dismissNuvioBottomSheet(sheetState, onDismiss) }
    }

    NuvioModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(modifier = Modifier.padding(horizontal = NuvioTokens.Space.s20, vertical = NuvioTokens.Space.s8)) {
            Text(
                text = stringResource(Res.string.home_addon_picker_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = tokens.colors.textPrimary,
            )
            Text(
                text = stringResource(Res.string.home_addon_picker_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = tokens.colors.textSecondary,
            )
        }
        Column(
            modifier = Modifier
                .heightIn(max = 460.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            if (options.isEmpty()) {
                Text(
                    text = stringResource(Res.string.home_addon_picker_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.colors.textSecondary,
                    modifier = Modifier.padding(horizontal = NuvioTokens.Space.s20, vertical = NuvioTokens.Space.s16),
                )
            }
            options.forEach { option ->
                val isOn = if (option.isMain) {
                    selected == null || selected == option.group
                } else {
                    selected == option.group
                }
                val title = if (option.isMain) {
                    stringResource(Res.string.home_addon_picker_main, option.name)
                } else {
                    option.name
                }
                NuvioBottomSheetActionRow(
                    title = title + " · " + stringResource(Res.string.home_addon_picker_catalogs, option.catalogCount),
                    selected = isOn,
                    onClick = {
                        // the main row always returns to main; another addon toggles on/off
                        choose(if (option.isMain || isOn) null else option.group)
                    },
                    trailingContent = {
                        Switch(
                            checked = isOn,
                            onCheckedChange = { checked ->
                                choose(if (option.isMain || !checked) null else option.group)
                            },
                        )
                    },
                )
            }
        }
        Spacer(Modifier.height(NuvioTokens.Space.s16))
    }
}
