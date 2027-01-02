package com.nuvio.app.features.settings

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import com.nuvio.app.core.ui.Chip
import com.nuvio.app.features.tmdb.ContentLanguage
import com.nuvio.app.features.tmdb.ContentLanguagePreferences
import com.nuvio.app.features.tmdb.TmdbSettings
import com.nuvio.app.features.tmdb.TmdbSettingsRepository
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.plus_content_languages_arabic
import nuvio.composeapp.generated.resources.plus_content_languages_auto
import nuvio.composeapp.generated.resources.plus_content_languages_backdrops
import nuvio.composeapp.generated.resources.plus_content_languages_choose
import nuvio.composeapp.generated.resources.plus_content_languages_custom
import nuvio.composeapp.generated.resources.plus_content_languages_descriptions
import nuvio.composeapp.generated.resources.plus_content_languages_english
import nuvio.composeapp.generated.resources.plus_content_languages_episode_titles
import nuvio.composeapp.generated.resources.plus_content_languages_fallback
import nuvio.composeapp.generated.resources.plus_content_languages_fallback_description
import nuvio.composeapp.generated.resources.plus_content_languages_footer
import nuvio.composeapp.generated.resources.plus_content_languages_genres
import nuvio.composeapp.generated.resources.plus_content_languages_original
import nuvio.composeapp.generated.resources.plus_content_languages_posters
import nuvio.composeapp.generated.resources.plus_content_languages_preset
import nuvio.composeapp.generated.resources.plus_content_languages_preset_description
import nuvio.composeapp.generated.resources.plus_content_languages_preset_english_arabic
import nuvio.composeapp.generated.resources.plus_content_languages_title
import nuvio.composeapp.generated.resources.plus_content_languages_tmdb_off
import nuvio.composeapp.generated.resources.plus_content_languages_tmdb_off_description
import nuvio.composeapp.generated.resources.settings_tmdb_enable_enrichment
import nuvio.composeapp.generated.resources.plus_content_languages_titles
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/**
 * Nuvio Plus: the "Title and poster language" page under Layout. Says so, with a switch, when
 * TMDB enrichment is off, because the choices only work with it.
 */
internal fun LazyListScope.contentLanguagesPageContent(
    isTablet: Boolean,
    settings: TmdbSettings,
) {
    if (!settings.enabled) {
        item {
            SettingsSection(title = stringResource(Res.string.plus_content_languages_tmdb_off), isTablet = isTablet) {
                SettingsGroup(isTablet = isTablet) {
                    SettingsSwitchRow(
                        title = stringResource(Res.string.settings_tmdb_enable_enrichment),
                        description = stringResource(Res.string.plus_content_languages_tmdb_off_description),
                        checked = false,
                        isTablet = isTablet,
                        onCheckedChange = TmdbSettingsRepository::setEnabled,
                    )
                }
            }
        }
    }
    contentLanguageSettingsContent(isTablet = isTablet, settings = settings)
}

/**
 * Nuvio Plus: the content-language choices. One row per part of a title's
 * information, each with the same choices, and a one-tap setting for English titles with Arabic
 * information. Every choice is saved for the active profile at once.
 */
internal fun LazyListScope.contentLanguageSettingsContent(
    isTablet: Boolean,
    settings: TmdbSettings,
) {
    val prefs = settings.contentLanguages
    val controlsEnabled = settings.enabled
    item {
        SettingsSection(
            title = stringResource(Res.string.plus_content_languages_title),
            isTablet = isTablet,
        ) {
            SettingsGroup(isTablet = isTablet) {
                SettingsChipRow(
                    title = stringResource(Res.string.plus_content_languages_preset),
                    description = stringResource(Res.string.plus_content_languages_preset_description),
                    isTablet = isTablet,
                    footer = stringResource(Res.string.plus_content_languages_footer),
                ) {
                    Chip(
                        label = stringResource(Res.string.plus_content_languages_auto),
                        selected = prefs.isDefault,
                        enabled = controlsEnabled,
                        onClick = { TmdbSettingsRepository.setContentLanguages(ContentLanguagePreferences()) },
                    )
                    Chip(
                        label = stringResource(Res.string.plus_content_languages_preset_english_arabic),
                        selected = prefs == ContentLanguagePreferences.EnglishTitlesArabicInfo,
                        enabled = controlsEnabled,
                        onClick = {
                            TmdbSettingsRepository.setContentLanguages(ContentLanguagePreferences.EnglishTitlesArabicInfo)
                        },
                    )
                    if (!prefs.isDefault && prefs != ContentLanguagePreferences.EnglishTitlesArabicInfo) {
                        Chip(
                            label = stringResource(Res.string.plus_content_languages_custom),
                            selected = true,
                            enabled = false,
                            onClick = {},
                        )
                    }
                }
                ContentLanguageRow(isTablet, Res.string.plus_content_languages_titles, prefs.titles, enabled = controlsEnabled) {
                    prefs.copy(titles = it)
                }
                ContentLanguageRow(isTablet, Res.string.plus_content_languages_descriptions, prefs.descriptions, enabled = controlsEnabled) {
                    prefs.copy(descriptions = it)
                }
                ContentLanguageRow(isTablet, Res.string.plus_content_languages_episode_titles, prefs.episodeTitles, enabled = controlsEnabled) {
                    prefs.copy(episodeTitles = it)
                }
                ContentLanguageRow(isTablet, Res.string.plus_content_languages_genres, prefs.genres, enabled = controlsEnabled) {
                    prefs.copy(genres = it)
                }
                ContentLanguageRow(isTablet, Res.string.plus_content_languages_posters, prefs.posters, enabled = controlsEnabled) {
                    prefs.copy(posters = it)
                }
                ContentLanguageRow(isTablet, Res.string.plus_content_languages_backdrops, prefs.backdropsAndLogos, enabled = controlsEnabled) {
                    prefs.copy(backdropsAndLogos = it)
                }
                ContentLanguageRow(
                    isTablet = isTablet,
                    title = Res.string.plus_content_languages_fallback,
                    selected = prefs.fallback,
                    description = Res.string.plus_content_languages_fallback_description,
                    enabled = controlsEnabled,
                ) { prefs.copy(fallback = it) }
            }
        }
    }
}

@Composable
private fun ContentLanguageRow(
    isTablet: Boolean,
    title: StringResource,
    selected: ContentLanguage,
    description: StringResource = Res.string.plus_content_languages_choose,
    enabled: Boolean = true,
    choices: List<ContentLanguage> = ContentLanguage.entries,
    update: (ContentLanguage) -> ContentLanguagePreferences,
) {
    SettingsGroupDivider(isTablet = isTablet)
    SettingsChipRow(
        title = stringResource(title),
        description = stringResource(description),
        isTablet = isTablet,
    ) {
        choices.forEach { choice ->
            Chip(
                label = stringResource(choice.labelRes()),
                selected = selected == choice,
                enabled = enabled,
                onClick = { TmdbSettingsRepository.setContentLanguages(update(choice)) },
            )
        }
    }
}

private fun ContentLanguage.labelRes(): StringResource = when (this) {
    ContentLanguage.Auto -> Res.string.plus_content_languages_auto
    ContentLanguage.English -> Res.string.plus_content_languages_english
    ContentLanguage.Arabic -> Res.string.plus_content_languages_arabic
    ContentLanguage.Original -> Res.string.plus_content_languages_original
}
