/*
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */

package com.nuvio.app.features.player

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.NuvioModalBottomSheet
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.player_custom_button_add
import nuvio.composeapp.generated.resources.player_custom_button_assign_key
import nuvio.composeapp.generated.resources.player_custom_button_configure
import nuvio.composeapp.generated.resources.player_custom_button_enabled
import nuvio.composeapp.generated.resources.player_custom_button_key_code
import nuvio.composeapp.generated.resources.player_custom_button_landscape_position
import nuvio.composeapp.generated.resources.player_custom_button_long_press_script
import nuvio.composeapp.generated.resources.player_custom_button_number
import nuvio.composeapp.generated.resources.player_custom_button_portrait_position
import nuvio.composeapp.generated.resources.player_custom_button_press_key
import nuvio.composeapp.generated.resources.player_custom_button_read_error
import nuvio.composeapp.generated.resources.player_custom_button_remove
import nuvio.composeapp.generated.resources.player_custom_button_save
import nuvio.composeapp.generated.resources.player_custom_button_startup_script
import nuvio.composeapp.generated.resources.player_custom_button_tap_script
import nuvio.composeapp.generated.resources.player_custom_button_title
import nuvio.composeapp.generated.resources.player_custom_buttons_description
import nuvio.composeapp.generated.resources.player_custom_buttons_script_warning
import nuvio.composeapp.generated.resources.player_custom_buttons_title
import org.jetbrains.compose.resources.stringResource

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PlayerCustomButtonsOverlay(
    visible: Boolean,
    buttons: List<MpvCustomButton>,
    onConfigure: () -> Unit,
    onButtonClick: (MpvCustomButton) -> Unit,
    onButtonLongClick: (MpvCustomButton) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!visible) return
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val availableWidth = maxWidth
        val landscape = availableWidth > maxHeight
        Box(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .align(androidx.compose.ui.Alignment.CenterStart)
                    .widthIn(max = availableWidth * 0.46f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                buttons.filter {
                    it.enabled &&
                        it.title.isNotBlank() &&
                        (it.script.isNotBlank() || it.longPressScript.isNotBlank()) &&
                        it.sideFor(landscape) == MpvCustomButtonSide.Left
                }.forEach { button -> CustomPlayerButton(button, onButtonClick, onButtonLongClick) }
            }
            Row(
                modifier = Modifier
                    .align(androidx.compose.ui.Alignment.CenterEnd)
                    .widthIn(max = availableWidth * 0.52f),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    buttons.filter {
                        it.enabled &&
                            it.title.isNotBlank() &&
                            (it.script.isNotBlank() || it.longPressScript.isNotBlank()) &&
                            it.sideFor(landscape) == MpvCustomButtonSide.Right
                    }.forEach { button -> CustomPlayerButton(button, onButtonClick, onButtonLongClick) }
                }
                IconButton(onClick = onConfigure) {
                    Icon(
                        Icons.Rounded.Settings,
                        contentDescription = stringResource(Res.string.player_custom_button_configure),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CustomPlayerButton(
    button: MpvCustomButton,
    onButtonClick: (MpvCustomButton) -> Unit,
    onButtonLongClick: (MpvCustomButton) -> Unit,
) {
    Surface(
        modifier = Modifier
            .widthIn(max = 140.dp)
            .combinedClickable(
                onClick = { onButtonClick(button) },
                onLongClick = { onButtonLongClick(button) },
            ),
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f),
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Text(
            button.title,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            maxLines = 1,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlayerCustomButtonsSheet(
    visible: Boolean,
    serializedButtons: String,
    onButtonsChanged: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    if (!visible) return
    val decoded = remember(serializedButtons) {
        runCatching { MpvCustomButtonCodec.decode(serializedButtons) }
    }
    var buttons by remember(serializedButtons) {
        mutableStateOf(decoded.getOrElse { emptyList() }.take(8))
    }
    var captureShortcutFor by remember { mutableStateOf<String?>(null) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val newButtonTitle = stringResource(Res.string.player_custom_button_number, buttons.size + 1)

    fun update(next: List<MpvCustomButton>) {
        buttons = next.take(8)
    }

    NuvioModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = minOf(maxHeight * 0.9f, 760.dp))
                    .verticalScroll(rememberScrollState())
                    .onPreviewKeyEvent { event ->
                        val targetId = captureShortcutFor ?: return@onPreviewKeyEvent false
                        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        update(
                            buttons.map { button ->
                                if (button.id == targetId) {
                                    button.copy(shortcutKeyCode = event.key.keyCode.toLong())
                                } else {
                                    button
                                }
                            },
                        )
                        captureShortcutFor = null
                        true
                    }
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(stringResource(Res.string.player_custom_buttons_title), style = MaterialTheme.typography.titleLarge)
                Text(
                    stringResource(Res.string.player_custom_buttons_description),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    stringResource(Res.string.player_custom_buttons_script_warning),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
                decoded.exceptionOrNull()?.let { error ->
                    Text(
                        stringResource(
                            Res.string.player_custom_button_read_error,
                            error.message.orEmpty(),
                        ),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                buttons.forEachIndexed { index, button ->
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            stringResource(Res.string.player_custom_button_number, index + 1),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        OutlinedTextField(
                            value = button.title,
                            onValueChange = { value ->
                                update(buttons.mapIndexed { i, current ->
                                    if (i == index) current.copy(title = value) else current
                                })
                            },
                            label = { Text(stringResource(Res.string.player_custom_button_title)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            MpvCustomButtonLanguage.entries.forEach { language ->
                                FilterChip(
                                    selected = button.language == language,
                                    onClick = {
                                        update(buttons.mapIndexed { i, current ->
                                            if (i == index) current.copy(language = language) else current
                                        })
                                    },
                                    label = { Text(language.name) },
                                )
                            }
                        }
                        Text(
                            stringResource(Res.string.player_custom_button_portrait_position),
                            style = MaterialTheme.typography.labelLarge,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            MpvCustomButtonSide.entries.forEach { side ->
                                FilterChip(
                                    selected = button.portraitSide == side,
                                    onClick = {
                                        update(buttons.mapIndexed { i, current ->
                                            if (i == index) current.copy(portraitSide = side) else current
                                        })
                                    },
                                    label = { Text(side.name) },
                                )
                            }
                        }
                        Text(
                            stringResource(Res.string.player_custom_button_landscape_position),
                            style = MaterialTheme.typography.labelLarge,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            MpvCustomButtonSide.entries.forEach { side ->
                                FilterChip(
                                    selected = button.landscapeSide == side,
                                    onClick = {
                                        update(buttons.mapIndexed { i, current ->
                                            if (i == index) current.copy(landscapeSide = side) else current
                                        })
                                    },
                                    label = { Text(side.name) },
                                )
                            }
                        }
                        Row {
                            Text(
                                stringResource(Res.string.player_custom_button_enabled),
                                modifier = Modifier.weight(1f),
                            )
                            Switch(
                                checked = button.enabled,
                                onCheckedChange = { enabled ->
                                    update(buttons.mapIndexed { i, current ->
                                        if (i == index) current.copy(enabled = enabled) else current
                                    })
                                },
                            )
                        }
                        ScriptField(Res.string.player_custom_button_tap_script, button.script) { value ->
                            update(buttons.mapIndexed { i, current ->
                                if (i == index) current.copy(script = value) else current
                            })
                        }
                        ScriptField(Res.string.player_custom_button_long_press_script, button.longPressScript) { value ->
                            update(buttons.mapIndexed { i, current ->
                                if (i == index) current.copy(longPressScript = value) else current
                            })
                        }
                        ScriptField(Res.string.player_custom_button_startup_script, button.startupScript) { value ->
                            update(buttons.mapIndexed { i, current ->
                                if (i == index) current.copy(startupScript = value) else current
                            })
                        }
                        Row {
                            TextButton(onClick = { captureShortcutFor = button.id }) {
                                Text(
                                    if (captureShortcutFor == button.id) {
                                        stringResource(Res.string.player_custom_button_press_key)
                                    } else {
                                        button.shortcutKeyCode?.let {
                                            stringResource(Res.string.player_custom_button_key_code, it)
                                        } ?: stringResource(Res.string.player_custom_button_assign_key)
                                    },
                                )
                            }
                            TextButton(onClick = { update(buttons.filterNot { it.id == button.id }) }) {
                                Text(stringResource(Res.string.player_custom_button_remove))
                            }
                        }
                    }
                }
                TextButton(
                    onClick = {
                        update(
                            buttons + MpvCustomButton(
                                id = newMpvCustomButtonId(),
                                title = newButtonTitle,
                                portraitSide = if (buttons.any { it.portraitSide == MpvCustomButtonSide.Right }) {
                                    MpvCustomButtonSide.Left
                                } else {
                                    MpvCustomButtonSide.Right
                                },
                                landscapeSide = if (buttons.any { it.landscapeSide == MpvCustomButtonSide.Right }) {
                                    MpvCustomButtonSide.Left
                                } else {
                                    MpvCustomButtonSide.Right
                                },
                            ),
                        )
                    },
                    enabled = buttons.size < 8,
                ) {
                    Text(stringResource(Res.string.player_custom_button_add))
                }
                TextButton(
                    onClick = {
                        onButtonsChanged(MpvCustomButtonCodec.encode(buttons))
                        onDismiss()
                    },
                ) {
                    Text(stringResource(Res.string.player_custom_button_save))
                }
            }
        }
    }
}

@Composable
private fun ScriptField(
    label: org.jetbrains.compose.resources.StringResource,
    value: String,
    onValueChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(stringResource(label)) },
        minLines = 2,
        maxLines = 6,
        modifier = Modifier.fillMaxWidth(),
    )
}
