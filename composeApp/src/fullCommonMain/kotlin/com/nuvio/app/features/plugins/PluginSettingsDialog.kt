package com.nuvio.app.features.plugins

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtonStyle
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.Menu
import com.nuvio.app.core.ui.MenuItem
import com.nuvio.app.core.ui.NuvioInputField
import kotlinx.serialization.json.*

internal data class PluginSettingOption(val label: String, val value: String)

/** Plugins return the layout as free-form JSON, so entries of an unexpected type are left out. */
internal fun pluginSettingOptions(options: JsonElement?): List<PluginSettingOption> =
    (options as? JsonArray).orEmpty().mapNotNull { option ->
        if (option is JsonObject) {
            val label = option["label"].textOrNull()
            val value = option["value"].textOrNull()
            (label ?: value)?.let { PluginSettingOption(label = it, value = value ?: "") }
        } else {
            option.textOrNull()?.let { PluginSettingOption(label = it, value = it) }
        }
    }

internal fun JsonElement?.textOrNull(): String? = (this as? JsonPrimitive)?.contentOrNull

internal fun JsonElement?.booleanOrNull(): Boolean? = (this as? JsonPrimitive)?.booleanOrNull

@Composable
fun PluginSettingsDialog(
    scraperId: String,
    scraperName: String,
    layoutJson: String,
    onDismiss: () -> Unit
) {
    val json = remember { Json { ignoreUnknownKeys = true } }
    val layout = remember(layoutJson) {
        runCatching { json.parseToJsonElement(layoutJson).jsonArray }.getOrElse { JsonArray(emptyList()) }
    }

    val savedSettingsJson = remember(scraperId) { PluginStorage.loadScraperSettings(scraperId) ?: "{}" }
    val initialSettings = remember(savedSettingsJson) {
        runCatching { json.parseToJsonElement(savedSettingsJson).jsonObject }.getOrElse { JsonObject(emptyMap()) }
    }

    val currentSettings = remember { mutableStateMapOf<String, JsonElement>().apply { putAll(initialSettings) } }

    DialogSurface(
        onDismissRequest = onDismiss,
        title = "$scraperName Settings",
    ) {
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            layout.forEach { element ->
                val field = element as? JsonObject ?: return@forEach
                val type = field["type"].textOrNull() ?: "info"
                val key = field["key"].textOrNull() ?: ""
                val label = field["label"].textOrNull() ?: ""
                val description = field["description"].textOrNull()

                when (type) {
                    "header" -> {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.padding(top = 8.dp)
                        )
                    }
                    "info" -> {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    "text" -> {
                        val value = currentSettings[key].textOrNull() ?: ""
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(text = label, style = MaterialTheme.typography.labelLarge)
                            NuvioInputField(
                                value = value,
                                onValueChange = { currentSettings[key] = JsonPrimitive(it) },
                                placeholder = field["placeholder"].textOrNull() ?: ""
                            )
                            description?.let {
                                Text(
                                    text = it,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                    "select" -> {
                        val options = pluginSettingOptions(field["options"])
                        val defaultValue = field["defaultValue"].textOrNull() ?: ""
                        val currentValue = currentSettings[key].textOrNull() ?: defaultValue
                        
                        var expanded by remember { mutableStateOf(false) }

                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(text = label, style = MaterialTheme.typography.labelLarge)
                            Box {
                                OutlinedButton(
                                    onClick = { expanded = true },
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(14.dp),
                                    contentPadding = PaddingValues(16.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        val selectedLabel = options.find { it.value == currentValue }?.label ?: currentValue
                                        
                                        Text(text = selectedLabel.ifBlank { "Select option" })
                                        Icon(Icons.Rounded.ArrowDropDown, contentDescription = null)
                                    }
                                }
                                Menu(
                                    expanded = expanded,
                                    onDismissRequest = { expanded = false },
                                    modifier = Modifier.fillMaxWidth(0.8f)
                                ) {
                                    options.forEach { (optionLabel, optionValue) ->
                                        MenuItem(
                                            text = optionLabel,
                                            selected = optionValue == currentValue,
                                            onClick = {
                                                currentSettings[key] = JsonPrimitive(optionValue)
                                                expanded = false
                                            }
                                        )
                                    }
                                }
                            }
                            description?.let {
                                Text(
                                    text = it,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                    "toggle" -> {
                        val value = currentSettings[key].booleanOrNull() ?: field["defaultValue"].booleanOrNull() ?: false
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(text = label, style = MaterialTheme.typography.bodyLarge)
                                description?.let {
                                    Text(
                                        text = it,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Switch(
                                checked = value,
                                onCheckedChange = { currentSettings[key] = JsonPrimitive(it) }
                            )
                        }
                    }
                }
            }

        }

        DialogButtons {
            DialogButton(
                text = "Cancel",
                onClick = onDismiss,
            )
            DialogButton(
                text = "Save",
                onClick = {
                    val result = JsonObject(currentSettings.toMap())
                    PluginStorage.saveScraperSettings(scraperId, result.toString())
                    onDismiss()
                },
                style = DialogButtonStyle.Primary,
            )
        }
    }
}
