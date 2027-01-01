package com.nuvio.app.features.usenet

import com.nuvio.app.core.build.appUserAgent
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.serialization.Serializable

/**
 * How Nuvio names itself to indexers and NZB servers. Built from the installed version, so it
 * follows every update.
 */
internal val NUVIO_USER_AGENT: String
    get() = appUserAgent

internal const val USER_AGENT = "User-Agent"

/** An HTTP header value: printable ASCII on one line. */
internal fun isValidUserAgent(value: String) = value.length <= 256 && value.all { it in ' '..'~' }

@OptIn(ExperimentalUuidApi::class)
internal fun newUsenetSourceId(): String = Uuid.random().toString()

@Serializable
data class UsenetProvider(
    val id: String = newUsenetSourceId(),
    val name: String = "",
    val host: String = "",
    val port: Int = 563,
    val tls: Boolean = true,
    val username: String = "",
    val password: String = "",
    val connections: Int = 20,
    val enabled: Boolean = true,
    /** Equal priorities share article traffic; lower priorities only fill missing articles. */
    val priority: Int = 1,
) {
    /** The provider as the engine is given it: credentials, connection allowance and priority in one URL. */
    fun serverUrl(): String {
        val authority = if (host.contains(':')) "[${host.removeSurrounding("[", "]")}]" else host
        val credentials = if (username.isNotEmpty() || password.isNotEmpty()) {
            "${encodeUrlComponent(username)}:${encodeUrlComponent(password)}@"
        } else {
            ""
        }
        return "${if (tls) "nntps" else "nntp"}://$credentials$authority:$port/$connections?priority=$priority"
    }

    override fun toString() = "UsenetProvider(id=$id, enabled=$enabled)"
}

@Serializable
data class UsenetIndexer(
    val id: String = newUsenetSourceId(),
    val name: String = "",
    /** The indexer's URL; [apiPath] is appended to it. */
    val apiUrl: String = "",
    val apiKey: String = "",
    val enabled: Boolean = true,
    /** Equal priorities are searched together; lower priorities only when higher ones find nothing. */
    val priority: Int = 1,
    /**
     * Path of the Newznab API under [apiUrl], usually /api, which new indexers start with. A URL that
     * already ends with it is used as is; an empty path uses the URL as the complete endpoint.
     */
    val apiPath: String = "",
    /** Null uses the global fetch setting; zero reads all pages. Independent of the display limit. */
    val fetchResultsLimit: Int? = null,
    /** By ID with the title as fallback, by title only, or both, with each release shown once. */
    val searchMode: UsenetSearchMode = UsenetSearchMode.AUTO,
    /** On: a title search keeps a release named with words beyond a known title only when a reported ID confirms it. */
    val strictTitleMatching: Boolean = false,
    /** On: a title search drops a release whose reported IMDb, TMDB or TVDB ID differs from the title's. */
    val rejectConflictingIds: Boolean = true,
    /** Sent with searches, capability checks and tests of this indexer; blank uses the global Search/API User-Agent. */
    val searchUserAgent: String = "",
    /**
     * Sent when the engine downloads this indexer's NZBs; blank uses the global NZB download
     * User-Agent. An addon's own User-Agent still comes first for the addon's results.
     */
    val downloadUserAgent: String = "",
    /** Newznab categories searched for movies, comma-separated; blank searches [DEFAULT_MOVIE_CATEGORIES]. */
    val movieCategories: String = "",
    /** Newznab categories searched for series, comma-separated; blank searches [DEFAULT_TV_CATEGORIES]. */
    val tvCategories: String = "",
    /** Seconds a request to this indexer may take; null keeps [DEFAULT_TIMEOUT_SECONDS]. */
    val timeoutSeconds: Int? = null,
) {
    /**
     * The categories searched for series or movies. Indexers that file regional releases under their
     * own top-level categories, outside 2000 and 5000, are only searched there when listed here.
     */
    fun categories(series: Boolean): String =
        normalizedCategories(if (series) tvCategories else movieCategories)
            .ifEmpty { if (series) DEFAULT_TV_CATEGORIES else DEFAULT_MOVIE_CATEGORIES }

    /** The User-Agent of a search request, from [searchUserAgent] or else [global]. */
    fun searchAgent(global: String): String = searchUserAgent.trim().ifEmpty { global }

    override fun toString() = "UsenetIndexer(id=$id, enabled=$enabled)"

    companion object {
        const val DEFAULT_MOVIE_CATEGORIES = "2000"
        const val DEFAULT_TV_CATEGORIES = "5000"
        /** The whole time a request may take when the indexer sets none. */
        const val DEFAULT_TIMEOUT_SECONDS = 25
        val TIMEOUT_CHOICES = listOf(5, 10, 15, 20, 30, 45, 60, 90)
        val TIMEOUT_RANGE = 1..120
        private const val MAX_CATEGORIES = 32
        private val CATEGORY = Regex("\\d{1,7}")

        /** "2000, 2100," as "2000,2100"; blank when nothing is listed. */
        fun normalizedCategories(value: String): String =
            value.split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(",")

        /** Blank, or up to [MAX_CATEGORIES] category numbers separated by commas. */
        fun isValidCategories(value: String): Boolean {
            val categories = value.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            return categories.size <= MAX_CATEGORIES && categories.all { CATEGORY.matches(it) }
        }
    }
}

@Serializable
enum class UsenetSearchMode { AUTO, FORCED_QUERY, BOTH }

@Serializable
enum class UsenetSort { QUALITY, LARGEST, SMALLEST, NEWEST, INDEXER }

@Serializable
data class UsenetSourceConfiguration(
    val enabled: Boolean = false,
    /** Set once the notice shown before the first switch-on in this profile was accepted. */
    val firstUseAccepted: Boolean = false,
    val providers: List<UsenetProvider> = emptyList(),
    val indexers: List<UsenetIndexer> = emptyList(),
    val sort: UsenetSort = UsenetSort.QUALITY,
    /** Missing in existing settings: retain their exact ordering until a profile is chosen. */
    val ranking: StreamRankingSettings = StreamRankingSettings(),
    val minResolution: Int = 0,
    val maxSizeGb: Int = 0,
    val maxAgeDays: Int = 0,
    /** [UNLIMITED_RESULTS] lists every result. */
    val maxResults: Int = 50,
    /**
     * Default fetch allowance for indexers without an override. [AUTO_INDEXER_RESULTS] follows
     * [maxResults]; a number caps the pages read, each an API hit on most indexers.
     */
    val indexerResultsLimit: Int = DEFAULT_INDEXER_RESULTS,
    val excludeLowQuality: Boolean = true,
    /** On: whole Blu-ray and DVD releases are hidden. Off by default: a Blu-ray plays from its feature clip. */
    val excludeFullDisc: Boolean = false,
    /** On: lower indexer priorities are only searched when higher ones find nothing. */
    val indexerFallback: Boolean = false,
    /** On: a release found by several indexers is shown once, from the highest priority. */
    val hideDuplicates: Boolean = false,
    /** On: each result shows its release name above its size, age and indexer. */
    val showReleaseNames: Boolean = true,
    /** On: the stream formatter's templates, which debrid results use, name and describe each result instead. */
    val useStreamFormatter: Boolean = false,
    /** On: releases that played recently are listed first, whatever the sort; fallback reaches them first too. */
    val availableFirst: Boolean = false,
    /** On: results show as each indexer answers. Off: the list shows once all answered, or after a short wait. */
    val progressiveResults: Boolean = false,
    /**
     * The addons listed above built-in Usenet, by URL; null keeps it after every addon. Kept here,
     * on this device, and never in the synced addon order. See [BuiltInUsenetOrder].
     */
    val addonsAbove: List<String>? = null,
    /** Audio and subtitle language rules; null until first set. */
    val audioLanguageFilters: UsenetFilterRules? = null,
    val subtitleLanguageFilters: UsenetFilterRules? = null,
    /** The other categorical criteria's rules. */
    val categoryFilters: Map<UsenetCriterion, UsenetFilterRules> = emptyMap(),
    /** The order criteria are compared in; null: languages first, then the categories with preferred values. */
    val sortPriority: List<UsenetCriterion>? = null,
    /** Size and age, when in [sortPriority], sort the smallest and the oldest first. */
    val smallestFirst: Boolean = false,
    val oldestFirst: Boolean = false,
    /** Each result's label, with the indexer's details filled in; see [formatUsenetAddonName]. */
    val addonNameFormat: String = DEFAULT_USENET_ADDON_NAME_FORMAT,
    /** When set, Usenet is one source with this name instead of one per label. */
    val customAddonName: String = "",
) {
    val audioRules: UsenetFilterRules get() = audioLanguageFilters ?: UsenetFilterRules()
    val subtitleRules: UsenetFilterRules get() = subtitleLanguageFilters ?: UsenetFilterRules()

    /** [key]'s rules; an indexer's rules keep only the indexers that still exist. */
    fun rules(key: UsenetCriterion): UsenetFilterRules = when (key) {
        UsenetCriterion.AUDIO_LANGUAGE -> audioRules
        UsenetCriterion.SUBTITLE_LANGUAGE -> subtitleRules
        UsenetCriterion.INDEXER -> categoryFilters[key]?.let { saved ->
            val ids = indexers.map { it.id }.toSet()
            saved.copy(required = saved.required.filter(ids::contains), excluded = saved.excluded.filter(ids::contains),
                included = saved.included.filter(ids::contains), preferred = saved.preferred.filter(ids::contains))
        } ?: UsenetFilterRules()
        else -> categoryFilters[key] ?: UsenetFilterRules()
    }

    /**
     * The criteria results are sorted by, first to last: the chosen order, or else the languages
     * and then the categories, each with preferred values to sort by.
     */
    val effectivePriority: List<UsenetCriterion> get() = sortPriority?.distinct() ?: (
        listOf(UsenetCriterion.AUDIO_LANGUAGE, UsenetCriterion.SUBTITLE_LANGUAGE) +
            UsenetCriterion.entries.filter { it.categorical && !it.language }
        ).filter { rules(it).let { rule -> rule.sortEnabled && rule.preferred.isNotEmpty() } }

    fun withRules(key: UsenetCriterion, value: UsenetFilterRules): UsenetSourceConfiguration {
        val updated = when (key) {
            UsenetCriterion.AUDIO_LANGUAGE -> copy(audioLanguageFilters = value)
            UsenetCriterion.SUBTITLE_LANGUAGE -> copy(subtitleLanguageFilters = value)
            else -> copy(categoryFilters = categoryFilters + (key to value))
        }
        // A newly chosen preference joins the end of an explicitly ordered list.
        return if (sortPriority != null && key !in sortPriority && rules(key).preferred.isEmpty() && value.preferred.isNotEmpty())
            updated.copy(sortPriority = sortPriority + key) else updated
    }

    val ready: Boolean get() = enabled && providers.any { it.enabled } && indexers.any { it.enabled }

    /** Has a provider and an indexer, so it can be switched on. */
    val configured: Boolean get() = providers.isNotEmpty() && indexers.isNotEmpty()

    /** How many results are listed. */
    val resultLimit: Int get() = if (maxResults == UNLIMITED_RESULTS) Int.MAX_VALUE else maxResults

    /**
     * Resolves the global fallback. Auto requests at least 200, increasing with the display limit;
     * with an unlimited display it requests [MAX_INDEXER_RESULTS].
     */
    val indexerResults: Int get() = when {
        indexerResultsLimit in 1..MAX_INDEXER_RESULTS -> indexerResultsLimit
        maxResults == UNLIMITED_RESULTS -> MAX_INDEXER_RESULTS
        else -> maxOf(DEFAULT_INDEXER_RESULTS, maxResults)
    }

    /** Zero means unlimited fetching, independently of how many results are listed. */
    fun indexerResults(indexer: UsenetIndexer): Int = indexer.fetchResultsLimit ?: indexerResults

    /** The enabled providers, as the engine is given them. */
    fun servers(): List<String> = providers.filter { it.enabled }.map { it.serverUrl() }

    /** List order is the hierarchy: by priority, then by the user's order within a priority. */
    fun normalized() = copy(providers = providers.sortedBy { it.priority }, indexers = indexers.sortedBy { it.priority })

    companion object {
        const val UNLIMITED_RESULTS = 0
        const val MAX_LISTED_RESULTS = 500
        const val DEFAULT_INDEXER_RESULTS = 200
        const val MAX_INDEXER_RESULTS = 1000
        const val AUTO_INDEXER_RESULTS = 0

        /** The choices offered for [indexerResultsLimit]; indexers send at most 100 per page. */
        val INDEXER_RESULT_CHOICES = listOf(100, 200, 500, MAX_INDEXER_RESULTS)
    }
}

/** The usual Newznab API path, filled in for new indexers. */
const val DEFAULT_API_PATH = "/api"

/** 1 is the highest priority. */
val USENET_PRIORITIES = 1..5

internal const val DEFAULT_USENET_ADDON_NAME_FORMAT = "{indexer.name}"
internal const val LEGACY_USENET_INDEXER_NAME_TOKEN = "{indexer}"

/** What an indexer, or the aggregator that answered for it, says about itself; each null when unknown. */
@Serializable
data class UsenetIndexerMetadata(
    val name: String? = null,
    val aggregator: String? = null,
    val host: String? = null,
    val url: String? = null,
    val tagline: String? = null,
)

/** The variables a result label can hold. */
internal enum class UsenetIndexerVariable(val token: String) {
    CUSTOM_NAME("{indexer.customName}"),
    NAME(DEFAULT_USENET_ADDON_NAME_FORMAT),
    AGGREGATOR("{indexer.aggregator}"),
    HOST("{indexer.host}"),
    URL("{indexer.url}"),
    TAGLINE("{indexer.tagline}"),
}

/** Made-up details for the label preview. */
internal fun usenetIndexerPreviewMetadata(tagline: String) = UsenetIndexerMetadata(
    name = "Example Indexer",
    aggregator = "Example Aggregator",
    host = "indexer.example.com",
    url = "https://indexer.example.com",
    tagline = tagline,
)

private val indexerVariablePattern = Regex("\\{indexer(?:\\.[a-zA-Z]+)?\\}")

internal fun normalizeUsenetAddonNameFormat(format: String): String =
    format.trim().ifEmpty { DEFAULT_USENET_ADDON_NAME_FORMAT }

/**
 * [format] with the indexer's details filled in: [customName] is the name given in Nuvio, [indexer]
 * what the indexer reports. Falls back to the reported name, or else the given one, when it comes out empty.
 */
internal fun formatUsenetAddonName(format: String, customName: String, indexer: UsenetIndexerMetadata): String {
    val name = indexer.name ?: customName
    val template = normalizeUsenetAddonNameFormat(format)
    return indexerVariablePattern.replace(template) { match ->
        when (match.value) {
            LEGACY_USENET_INDEXER_NAME_TOKEN, UsenetIndexerVariable.CUSTOM_NAME.token -> customName
            UsenetIndexerVariable.NAME.token -> name
            UsenetIndexerVariable.AGGREGATOR.token -> indexer.aggregator.orEmpty()
            UsenetIndexerVariable.HOST.token -> indexer.host.orEmpty()
            UsenetIndexerVariable.URL.token -> indexer.url.orEmpty()
            UsenetIndexerVariable.TAGLINE.token -> indexer.tagline.orEmpty()
            else -> match.value
        }
    }.trim().ifEmpty { name }
}

/** Replaces the element with the same id as [value], or adds it at the end. */
internal fun <T> List<T>.replaceOrAdd(value: T, id: (T) -> String): List<T> =
    if (any { id(it) == id(value) }) map { if (id(it) == id(value)) value else it } else this + value

/** Percent-encodes [value] for a URL's user info, as form encoding does but with %20 for spaces. */
internal fun encodeUrlComponent(value: String): String = buildString {
    for (byte in value.encodeToByteArray()) {
        val code = byte.toInt() and 0xFF
        val char = code.toChar()
        if (code < 0x80 && (char.isLetterOrDigit() || char in ".-*_")) {
            append(char)
        } else {
            append('%')
            append(HEX_UPPER[code shr 4])
            append(HEX_UPPER[code and 0x0F])
        }
    }
}

private const val HEX_UPPER = "0123456789ABCDEF"
