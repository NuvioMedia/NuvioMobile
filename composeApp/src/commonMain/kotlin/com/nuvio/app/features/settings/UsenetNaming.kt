package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtonStyle
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogOption
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.usenet.UsenetIndexerVariable
import com.nuvio.app.features.usenet.UsenetRepository
import com.nuvio.app.features.usenet.UsenetSourceConfiguration
import com.nuvio.app.features.usenet.formatUsenetAddonName
import com.nuvio.app.features.usenet.normalizeUsenetAddonNameFormat
import com.nuvio.app.features.usenet.usenetIndexerPreviewMetadata
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_cancel
import nuvio.composeapp.generated.resources.action_save
import nuvio.composeapp.generated.resources.usenet_addon_name_format
import nuvio.composeapp.generated.resources.usenet_addon_name_format_hint
import nuvio.composeapp.generated.resources.usenet_addon_name_insert_variable
import nuvio.composeapp.generated.resources.usenet_addon_name_preview
import nuvio.composeapp.generated.resources.usenet_addon_name_template
import nuvio.composeapp.generated.resources.usenet_custom_addon_name
import nuvio.composeapp.generated.resources.usenet_custom_addon_name_hint
import nuvio.composeapp.generated.resources.usenet_indexer_example_custom_name
import nuvio.composeapp.generated.resources.usenet_indexer_example_tagline
import nuvio.composeapp.generated.resources.usenet_indexer_variable_aggregator
import nuvio.composeapp.generated.resources.usenet_indexer_variable_custom_name
import nuvio.composeapp.generated.resources.usenet_indexer_variable_host
import nuvio.composeapp.generated.resources.usenet_indexer_variable_name
import nuvio.composeapp.generated.resources.usenet_indexer_variable_tagline
import nuvio.composeapp.generated.resources.usenet_indexer_variable_url
import nuvio.composeapp.generated.resources.usenet_source_name
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

private val UsenetIndexerVariable.descriptionRes: StringResource get() = when (this) {
    UsenetIndexerVariable.CUSTOM_NAME -> Res.string.usenet_indexer_variable_custom_name
    UsenetIndexerVariable.NAME -> Res.string.usenet_indexer_variable_name
    UsenetIndexerVariable.AGGREGATOR -> Res.string.usenet_indexer_variable_aggregator
    UsenetIndexerVariable.HOST -> Res.string.usenet_indexer_variable_host
    UsenetIndexerVariable.URL -> Res.string.usenet_indexer_variable_url
    UsenetIndexerVariable.TAGLINE -> Res.string.usenet_indexer_variable_tagline
}

private enum class NamingDialog { NAME, FORMAT }

/** Usenet's own name and the label format of its results, as NuvioTV places them before the filters. */
@Composable
internal fun UsenetNamingRows(sources: UsenetSourceConfiguration, isTablet: Boolean) {
    var dialog by remember { mutableStateOf<NamingDialog?>(null) }
    SettingsNavigationRow(
        title = stringResource(Res.string.usenet_custom_addon_name),
        description = sources.customAddonName.ifBlank { stringResource(Res.string.usenet_custom_addon_name_hint) },
        isTablet = isTablet,
        onClick = { dialog = NamingDialog.NAME },
    )
    SettingsGroupDivider(isTablet = isTablet)
    SettingsNavigationRow(
        title = stringResource(Res.string.usenet_addon_name_format),
        description = sources.addonNameFormat,
        isTablet = isTablet,
        onClick = { dialog = NamingDialog.FORMAT },
    )
    SettingsGroupDivider(isTablet = isTablet)
    when (dialog) {
        NamingDialog.NAME -> CustomNameDialog(sources.customAddonName, onDismiss = { dialog = null }) { name ->
            UsenetRepository.updateSources { it.copy(customAddonName = name.trim()) }
            dialog = null
        }
        NamingDialog.FORMAT -> NameFormatDialog(
            format = sources.addonNameFormat,
            exampleCustomName = sources.indexers.firstOrNull { it.enabled }?.name
                ?: stringResource(Res.string.usenet_indexer_example_custom_name),
            onDismiss = { dialog = null },
        ) { format ->
            UsenetRepository.updateSources { it.copy(addonNameFormat = format) }
            dialog = null
        }
        null -> Unit
    }
}

@Composable
private fun CustomNameDialog(name: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var draft by remember { mutableStateOf(name) }
    DialogSurface(onDismissRequest = onDismiss, title = stringResource(Res.string.usenet_custom_addon_name),
        message = stringResource(Res.string.usenet_custom_addon_name_hint)) {
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text(stringResource(Res.string.usenet_source_name)) },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
            colors = sheetFieldColors(),
        )
        DialogButtons {
            DialogButton(text = stringResource(Res.string.action_cancel), onClick = onDismiss)
            DialogButton(text = stringResource(Res.string.action_save), onClick = { onSave(draft) }, style = DialogButtonStyle.Primary)
        }
    }
}

/** The label format, with variables to insert and a preview made from example details. */
@Composable
private fun NameFormatDialog(format: String, exampleCustomName: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var draft by remember { mutableStateOf(format) }
    var choosingVariable by remember { mutableStateOf(false) }
    if (choosingVariable) {
        DialogSurface(onDismissRequest = { choosingVariable = false }, title = stringResource(Res.string.usenet_addon_name_insert_variable)) {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(UsenetIndexerVariable.entries) { variable ->
                    DialogOption(
                        text = variable.token,
                        description = stringResource(variable.descriptionRes),
                        selected = false,
                        onClick = {
                            draft = "${draft.trimEnd()} ${variable.token}".trimStart()
                            choosingVariable = false
                        },
                    )
                }
            }
            DialogButtons {
                DialogButton(text = stringResource(Res.string.action_cancel), onClick = { choosingVariable = false })
            }
        }
        return
    }
    val example = usenetIndexerPreviewMetadata(stringResource(Res.string.usenet_indexer_example_tagline))
    DialogSurface(onDismissRequest = onDismiss, title = stringResource(Res.string.usenet_addon_name_format),
        message = stringResource(Res.string.usenet_addon_name_format_hint)) {
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text(stringResource(Res.string.usenet_addon_name_template)) },
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
            colors = sheetFieldColors(),
        )
        Text(
            text = stringResource(Res.string.usenet_addon_name_preview, formatUsenetAddonName(draft, exampleCustomName, example)),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.nuvio.colors.textSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        DialogButtons {
            DialogButton(text = stringResource(Res.string.usenet_addon_name_insert_variable), onClick = { choosingVariable = true })
            DialogButton(text = stringResource(Res.string.action_cancel), onClick = onDismiss)
            DialogButton(text = stringResource(Res.string.action_save), onClick = { onSave(normalizeUsenetAddonNameFormat(draft)) },
                style = DialogButtonStyle.Primary)
        }
    }
}
