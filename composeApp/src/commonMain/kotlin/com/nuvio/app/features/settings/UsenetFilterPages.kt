package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtonStyle
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogOption
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.player.AvailableLanguageOptions
import com.nuvio.app.features.usenet.UsenetCriterion
import com.nuvio.app.features.usenet.UsenetFilterRules
import com.nuvio.app.features.usenet.UsenetRepository
import com.nuvio.app.features.usenet.UsenetSourceConfiguration
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_clear
import nuvio.composeapp.generated.resources.action_done
import nuvio.composeapp.generated.resources.action_save
import nuvio.composeapp.generated.resources.usenet_audio_languages
import nuvio.composeapp.generated.resources.usenet_filter_age
import nuvio.composeapp.generated.resources.usenet_filter_audio
import nuvio.composeapp.generated.resources.usenet_filter_channel
import nuvio.composeapp.generated.resources.usenet_filter_configured
import nuvio.composeapp.generated.resources.usenet_filter_encode
import nuvio.composeapp.generated.resources.usenet_filter_excluded
import nuvio.composeapp.generated.resources.usenet_filter_excluded_hint
import nuvio.composeapp.generated.resources.usenet_filter_included
import nuvio.composeapp.generated.resources.usenet_filter_included_hint
import nuvio.composeapp.generated.resources.usenet_filter_indexer
import nuvio.composeapp.generated.resources.usenet_filter_languages
import nuvio.composeapp.generated.resources.usenet_filter_limits
import nuvio.composeapp.generated.resources.usenet_filter_none
import nuvio.composeapp.generated.resources.usenet_filter_preferred
import nuvio.composeapp.generated.resources.usenet_filter_preferred_hint
import nuvio.composeapp.generated.resources.usenet_filter_quality
import nuvio.composeapp.generated.resources.usenet_filter_required
import nuvio.composeapp.generated.resources.usenet_filter_required_hint
import nuvio.composeapp.generated.resources.usenet_filter_resolution
import nuvio.composeapp.generated.resources.usenet_filter_size
import nuvio.composeapp.generated.resources.usenet_filter_source
import nuvio.composeapp.generated.resources.usenet_filter_unknown
import nuvio.composeapp.generated.resources.usenet_filter_visual
import nuvio.composeapp.generated.resources.usenet_language_dual
import nuvio.composeapp.generated.resources.usenet_language_dubbed
import nuvio.composeapp.generated.resources.usenet_language_multi
import nuvio.composeapp.generated.resources.usenet_language_order
import nuvio.composeapp.generated.resources.usenet_language_original
import nuvio.composeapp.generated.resources.usenet_languages_excluded_hint
import nuvio.composeapp.generated.resources.usenet_move_down
import nuvio.composeapp.generated.resources.usenet_move_up
import nuvio.composeapp.generated.resources.usenet_sort_criteria
import nuvio.composeapp.generated.resources.usenet_sort_criteria_hint
import nuvio.composeapp.generated.resources.usenet_sort_indexer
import nuvio.composeapp.generated.resources.usenet_sort_oldest
import nuvio.composeapp.generated.resources.usenet_sort_priority
import nuvio.composeapp.generated.resources.usenet_sort_smallest
import nuvio.composeapp.generated.resources.usenet_sort_ties
import nuvio.composeapp.generated.resources.usenet_subtitle_languages
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

internal val UsenetCriterion.titleRes: StringResource get() = when (this) {
    UsenetCriterion.RESOLUTION -> Res.string.usenet_filter_resolution
    UsenetCriterion.QUALITY -> Res.string.usenet_filter_quality
    UsenetCriterion.ENCODE -> Res.string.usenet_filter_encode
    UsenetCriterion.VISUAL -> Res.string.usenet_filter_visual
    UsenetCriterion.AUDIO -> Res.string.usenet_filter_audio
    UsenetCriterion.CHANNEL -> Res.string.usenet_filter_channel
    UsenetCriterion.AUDIO_LANGUAGE -> Res.string.usenet_audio_languages
    UsenetCriterion.SUBTITLE_LANGUAGE -> Res.string.usenet_subtitle_languages
    UsenetCriterion.INDEXER -> Res.string.usenet_filter_indexer
    UsenetCriterion.SIZE -> Res.string.usenet_filter_size
    UsenetCriterion.AGE -> Res.string.usenet_filter_age
    UsenetCriterion.INDEXER_PRIORITY -> Res.string.usenet_sort_indexer
}

/** A value a criterion can be filtered by, and how it is shown. */
private data class FilterOption(val value: String, val title: String)

/** [key]'s values: the indexers, the languages the settings offer, or its fixed choices. */
@Composable
private fun filterOptions(key: UsenetCriterion, config: UsenetSourceConfiguration): List<FilterOption> {
    if (key == UsenetCriterion.INDEXER) return config.indexers.map { FilterOption(it.id, it.name) }
    val unknown = stringResource(Res.string.usenet_filter_unknown)
    if (!key.language) return key.choices.map { FilterOption(it, if (it == "Unknown") unknown else it) }
    val languages = AvailableLanguageOptions.map { FilterOption(it.code, stringResource(it.labelRes)) }.sortedBy { it.title }
    return listOf(
        FilterOption("dual", stringResource(Res.string.usenet_language_dual)),
        FilterOption("dubbed", stringResource(Res.string.usenet_language_dubbed)),
        FilterOption("multi", stringResource(Res.string.usenet_language_multi)),
        FilterOption("original", stringResource(Res.string.usenet_language_original)),
        FilterOption("unknown", unknown),
    ) + languages
}

private enum class FilterField(val title: StringResource, val hint: StringResource) {
    REQUIRED(Res.string.usenet_filter_required, Res.string.usenet_filter_required_hint),
    EXCLUDED(Res.string.usenet_filter_excluded, Res.string.usenet_filter_excluded_hint),
    INCLUDED(Res.string.usenet_filter_included, Res.string.usenet_filter_included_hint),
    PREFERRED(Res.string.usenet_filter_preferred, Res.string.usenet_filter_preferred_hint);

    fun values(rules: UsenetFilterRules) = when (this) {
        REQUIRED -> rules.required
        EXCLUDED -> rules.excluded
        INCLUDED -> rules.included
        PREFERRED -> rules.preferred
    }

    fun update(rules: UsenetFilterRules, values: List<String>) = when (this) {
        REQUIRED -> rules.copy(required = values)
        EXCLUDED -> rules.copy(excluded = values)
        INCLUDED -> rules.copy(included = values)
        PREFERRED -> rules.copy(preferred = values)
    }

    /** A language filter hides a release only when all its languages are excluded. */
    fun hint(key: UsenetCriterion) = if (key.language && this == EXCLUDED) Res.string.usenet_languages_excluded_hint else hint
}

/** Filters: which releases each criterion keeps, hides, keeps anyway or prefers, then the release limits. */
internal fun LazyListScope.usenetFiltersContent(isTablet: Boolean) {
    item {
        val uiState by remember {
            UsenetRepository.ensureLoaded()
            UsenetRepository.uiState
        }.collectAsStateWithLifecycle()
        val config = uiState.sources
        var category by remember { mutableStateOf<UsenetCriterion?>(null) }

        @Composable
        fun CategoryRows(keys: List<UsenetCriterion>) {
            keys.forEachIndexed { index, key ->
                val rules = config.rules(key)
                val count = FilterField.entries.count { it.values(rules).isNotEmpty() }
                SettingsNavigationRow(
                    title = stringResource(key.titleRes),
                    description = if (count == 0) null else stringResource(Res.string.usenet_filter_configured, count),
                    enabled = uiState.loaded && (key != UsenetCriterion.INDEXER || config.indexers.isNotEmpty()),
                    isTablet = isTablet,
                    onClick = { category = key },
                )
                if (index < keys.lastIndex) SettingsGroupDivider(isTablet = isTablet)
            }
        }

        SettingsSection(title = stringResource(Res.string.usenet_filter_quality), isTablet = isTablet) {
            SettingsGroup(isTablet = isTablet) {
                CategoryRows(listOf(UsenetCriterion.RESOLUTION, UsenetCriterion.QUALITY, UsenetCriterion.ENCODE,
                    UsenetCriterion.VISUAL, UsenetCriterion.AUDIO, UsenetCriterion.CHANNEL))
            }
        }
        Spacer(modifier = Modifier.height(NuvioTokens.Space.s16))
        SettingsSection(title = stringResource(Res.string.usenet_filter_languages), isTablet = isTablet) {
            SettingsGroup(isTablet = isTablet) {
                CategoryRows(listOf(UsenetCriterion.AUDIO_LANGUAGE, UsenetCriterion.SUBTITLE_LANGUAGE))
            }
        }
        Spacer(modifier = Modifier.height(NuvioTokens.Space.s16))
        SettingsSection(title = stringResource(Res.string.usenet_filter_source), isTablet = isTablet) {
            SettingsGroup(isTablet = isTablet) {
                CategoryRows(listOf(UsenetCriterion.INDEXER))
            }
        }
        Spacer(modifier = Modifier.height(NuvioTokens.Space.s16))
        SettingsSection(title = stringResource(Res.string.usenet_filter_limits), isTablet = isTablet) {
            SettingsGroup(isTablet = isTablet) {
                UsenetReleaseLimitRows(config, isTablet)
            }
        }

        category?.let { key ->
            FilterCategoryDialog(key, filterOptions(key, config), config.rules(key),
                onUpdate = { rules -> UsenetRepository.updateSources { it.withRules(key, rules) } },
                onDismiss = { category = null })
        }
    }
}

@Composable
private fun FilterCategoryDialog(key: UsenetCriterion, options: List<FilterOption>, rules: UsenetFilterRules,
    onUpdate: (UsenetFilterRules) -> Unit, onDismiss: () -> Unit) {
    val names = options.associate { it.value to it.title }
    var editing by remember { mutableStateOf<FilterField?>(null) }
    var ordering by remember { mutableStateOf(false) }
    val field = editing
    when {
        field != null -> FilterValuesDialog(
            title = stringResource(field.title),
            hint = stringResource(field.hint(key)),
            options = options,
            selected = field.values(rules),
            keepSelectionOrder = field == FilterField.PREFERRED,
            onSave = { onUpdate(field.update(rules, it)); editing = null },
            onDismiss = { editing = null },
        )
        ordering -> OrderDialog(
            title = stringResource(Res.string.usenet_language_order),
            items = rules.preferred,
            label = { names[it] ?: it },
            onReorder = { onUpdate(rules.copy(preferred = it)) },
            onDismiss = { ordering = false },
        )
        else -> DialogSurface(onDismissRequest = onDismiss, title = stringResource(key.titleRes)) {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(FilterField.entries) { entry ->
                    val values = entry.values(rules)
                    DialogOption(
                        text = stringResource(entry.title),
                        description = values.joinToString(", ") { names[it] ?: it }
                            .ifEmpty { stringResource(Res.string.usenet_filter_none) },
                        selected = false,
                        role = Role.Button,
                        onClick = { editing = entry },
                    )
                }
                item {
                    DialogOption(
                        text = stringResource(Res.string.usenet_language_order),
                        description = rules.preferred.joinToString(" › ") { names[it] ?: it }.ifEmpty { null },
                        selected = false,
                        enabled = rules.preferred.size > 1,
                        role = Role.Button,
                        onClick = { ordering = true },
                    )
                }
            }
            DialogButtons {
                DialogButton(text = stringResource(Res.string.action_done), onClick = onDismiss)
            }
        }
    }
}

/** Several of [options]; with [keepSelectionOrder], in the order they were chosen. */
@Composable
private fun FilterValuesDialog(title: String, hint: String, options: List<FilterOption>, selected: List<String>,
    keepSelectionOrder: Boolean, onSave: (List<String>) -> Unit, onDismiss: () -> Unit) {
    var draft by remember(selected) { mutableStateOf(selected) }
    DialogSurface(onDismissRequest = onDismiss, title = title, message = hint) {
        LazyColumn(
            state = rememberLazyListState(),
            modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(options) { option ->
                val isSelected = option.value in draft
                val position = draft.indexOf(option.value)
                DialogOption(
                    text = if (keepSelectionOrder && position >= 0) "${position + 1}. ${option.title}" else option.title,
                    selected = isSelected,
                    role = Role.Checkbox,
                    onClick = { draft = if (isSelected) draft - option.value else draft + option.value },
                )
            }
        }
        DialogButtons {
            DialogButton(text = stringResource(Res.string.action_clear), onClick = { draft = emptyList() })
            DialogButton(
                text = stringResource(Res.string.action_save),
                onClick = { onSave(if (keepSelectionOrder) draft else options.map { it.value }.filter { it in draft }) },
                style = DialogButtonStyle.Primary,
            )
        }
    }
}

/** [items] in order, each moved up or down. */
@Composable
private fun <T> OrderDialog(title: String, items: List<T>, label: @Composable (T) -> String,
    onReorder: (List<T>) -> Unit, onDismiss: () -> Unit) {
    DialogSurface(onDismissRequest = onDismiss, title = title) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            itemsIndexed(items) { index, item ->
                OrderLine("${index + 1}. ${label(item)}", index, items.size) { direction ->
                    onReorder(items.toMutableList().apply { add(index + direction, removeAt(index)) })
                }
            }
        }
        DialogButtons {
            DialogButton(text = stringResource(Res.string.action_done), onClick = onDismiss)
        }
    }
}

/** One line of an ordered list, with buttons that move it up (-1) or down (+1). */
@Composable
private fun OrderLine(text: String, index: Int, count: Int, onMove: (Int) -> Unit) {
    val tokens = MaterialTheme.nuvio
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.bodyLarge, color = tokens.colors.textPrimary, modifier = Modifier.weight(1f))
        IconButton(onClick = { onMove(-1) }, enabled = index > 0) {
            Icon(Icons.Rounded.KeyboardArrowUp, contentDescription = stringResource(Res.string.usenet_move_up))
        }
        IconButton(onClick = { onMove(1) }, enabled = index < count - 1) {
            Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = stringResource(Res.string.usenet_move_down))
        }
    }
}

/** Sort priority: the criteria compared first, then what breaks their ties. */
internal fun LazyListScope.usenetSortPriorityContent(isTablet: Boolean) {
    item {
        val uiState by remember {
            UsenetRepository.ensureLoaded()
            UsenetRepository.uiState
        }.collectAsStateWithLifecycle()
        val config = uiState.sources
        val order = config.effectivePriority
        var choosing by remember { mutableStateOf(false) }

        SettingsSection(title = stringResource(Res.string.usenet_sort_priority), isTablet = isTablet) {
            SettingsGroup(isTablet = isTablet) {
                SettingsNavigationRow(
                    title = stringResource(Res.string.usenet_sort_criteria),
                    description = stringResource(Res.string.usenet_sort_criteria_hint),
                    enabled = uiState.loaded,
                    isTablet = isTablet,
                    onClick = { choosing = true },
                )
                order.forEachIndexed { index, key ->
                    SettingsGroupDivider(isTablet = isTablet)
                    SettingsNavigationRow(
                        title = "${index + 1}. ${stringResource(key.titleRes)}",
                        description = null,
                        isTablet = isTablet,
                        trailingContent = {
                            IconButton(onClick = { move(order, index, -1) }, enabled = index > 0) {
                                Icon(Icons.Rounded.KeyboardArrowUp, contentDescription = stringResource(Res.string.usenet_move_up))
                            }
                            IconButton(onClick = { move(order, index, 1) }, enabled = index < order.lastIndex) {
                                Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = stringResource(Res.string.usenet_move_down))
                            }
                        },
                        onClick = {},
                    )
                }
                if (UsenetCriterion.SIZE in order) {
                    SettingsGroupDivider(isTablet = isTablet)
                    SettingsSwitchRow(
                        title = stringResource(Res.string.usenet_sort_smallest),
                        checked = config.smallestFirst,
                        isTablet = isTablet,
                        onCheckedChange = { value -> UsenetRepository.updateSources { it.copy(smallestFirst = value) } },
                    )
                }
                if (UsenetCriterion.AGE in order) {
                    SettingsGroupDivider(isTablet = isTablet)
                    SettingsSwitchRow(
                        title = stringResource(Res.string.usenet_sort_oldest),
                        checked = config.oldestFirst,
                        isTablet = isTablet,
                        onCheckedChange = { value -> UsenetRepository.updateSources { it.copy(oldestFirst = value) } },
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(NuvioTokens.Space.s16))
        SettingsSection(title = stringResource(Res.string.usenet_sort_ties), isTablet = isTablet) {
            SettingsGroup(isTablet = isTablet) {
                UsenetSortTieRows(config, isTablet)
            }
        }

        if (choosing) {
            val options = UsenetCriterion.entries.filter { !it.categorical || config.rules(it).preferred.isNotEmpty() || it in order }
            CriteriaDialog(options, order, onSave = { chosen ->
                UsenetRepository.updateSources { it.copy(sortPriority = chosen) }
                choosing = false
            }, onDismiss = { choosing = false })
        }
    }
}

private fun move(order: List<UsenetCriterion>, index: Int, direction: Int) {
    val moved = order.toMutableList().apply { add(index + direction, removeAt(index)) }
    UsenetRepository.updateSources { it.copy(sortPriority = moved) }
}

@Composable
private fun CriteriaDialog(options: List<UsenetCriterion>, selected: List<UsenetCriterion>,
    onSave: (List<UsenetCriterion>) -> Unit, onDismiss: () -> Unit) {
    var draft by remember(selected) { mutableStateOf(selected) }
    DialogSurface(onDismissRequest = onDismiss, title = stringResource(Res.string.usenet_sort_criteria),
        message = stringResource(Res.string.usenet_sort_criteria_hint)) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(options) { option ->
                val position = draft.indexOf(option)
                DialogOption(
                    text = (if (position >= 0) "${position + 1}. " else "") + stringResource(option.titleRes),
                    selected = position >= 0,
                    role = Role.Checkbox,
                    onClick = { draft = if (position >= 0) draft - option else draft + option },
                )
            }
        }
        DialogButtons {
            DialogButton(text = stringResource(Res.string.action_clear), onClick = { draft = emptyList() })
            DialogButton(text = stringResource(Res.string.action_save), onClick = { onSave(draft) }, style = DialogButtonStyle.Primary)
        }
    }
}
