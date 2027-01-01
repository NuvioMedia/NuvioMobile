package com.nuvio.app.features.usenet

import com.nuvio.app.features.streams.epochMs
import io.ktor.http.URLBuilder
import io.ktor.http.Url

internal data class UsenetSearchRequest(
    val imdbId: String? = null,
    val tmdbId: String? = null,
    val tvdbId: String? = null,
    val title: String? = null,
    /** Set when it differs from [title]: releases of foreign titles are often posted under it. */
    val originalTitle: String? = null,
    /** A movie's other names, its alternative titles and translations; null when unknown. */
    val otherTitles: List<String>? = null,
    val year: Int? = null,
    /** A series' searched season's first air year, and the year it last aired: release names give these too. */
    val seasonYear: Int? = null,
    val lastYear: Int? = null,
    /** A series' origin countries (US, GB), which some release names give, as in The.Office.US. */
    val countries: Set<String> = emptySet(),
    /** Other series of its name; null when unknown. */
    val namesakes: List<UsenetNamesake>? = null,
    /** A series' vote count, which a namesake's is weighed against. */
    val votes: Int? = null,
    /** The searched episode's air day and name; looked up only when a namesake has that episode too. */
    val episodeFacts: UsenetEpisodeFacts? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val series: Boolean = false,
    /** The language the title was made in (en, ja), which the "Original" language choice stands for. */
    val originalLanguage: String? = null,
)

/**
 * Another series of a series' name: its first air year, origin countries and vote count, and its
 * episode of the searched number when it has one.
 */
internal data class UsenetNamesake(val year: Int?, val countries: Set<String> = emptySet(), val votes: Int = 0,
    val episode: UsenetEpisodeFacts? = null)

/** An episode's air day, as the millisecond it starts at (UTC), and its name; each null when unknown. */
internal data class UsenetEpisodeFacts(val aired: Long? = null, val name: String? = null)

@kotlinx.serialization.Serializable
internal data class NewznabCapabilities(
    val movieParams: Set<String> = setOf("imdbid"),
    val tvParams: Set<String> = setOf("imdbid", "season", "ep"),
    val searchAvailable: Boolean = true,
    val limit: Int = 100,
    /** What the indexer says about itself; null in capabilities saved before it was read. */
    val server: UsenetIndexerMetadata? = null,
)

internal data class UsenetRelease(
    val title: String,
    val nzbUrl: String,
    val size: Long = 0,
    val publishedAt: Long = 0,
    val indexerId: String = "",
    val indexerName: String = "",
    val passworded: Boolean = false,
    /** The catalog IDs the indexer reported for the release; null when it reported none, or several. */
    val imdbId: Long? = null,
    val tmdbId: Long? = null,
    val tvdbId: Long? = null,
    /** The audio and subtitle languages the indexer reported, as language codes. */
    val audioLanguages: Set<String> = emptySet(),
    val subtitleLanguages: Set<String> = emptySet(),
    /** The title's original language, when a language rule needs it. */
    val originalLanguage: String? = null,
    /** What the indexer, or the aggregator that answered for it, says about itself, for the result's label. */
    val indexerMetadata: UsenetIndexerMetadata = UsenetIndexerMetadata(),
) {
    /** Its audio and subtitle languages as the language rules read them; "unknown" when none is known. */
    internal val audioTags: Set<String> by lazy(LazyThreadSafetyMode.PUBLICATION) { NewznabLanguages.releaseTags(this, subtitles = false) }
    internal val subtitleTags: Set<String> by lazy(LazyThreadSafetyMode.PUBLICATION) { NewznabLanguages.releaseTags(this, subtitles = true) }
    /** The values the category filters read from its name. */
    internal val filterTags: Map<UsenetCriterion, Set<String>> by lazy(LazyThreadSafetyMode.PUBLICATION) { UsenetReleaseLabels.filterTags(this) }
    // Read from the title once: filtering and sorting read these thousands of times per search.
    val resolution: Int = RESOLUTION.find(title)?.groupValues?.get(1)?.toInt()
        ?: if (FOUR_K.containsMatchIn(title)) 2160 else 0
    val rankingFacts: StreamRankingFacts by lazy(LazyThreadSafetyMode.PUBLICATION) { StreamRankingFacts.parse(title) }
    /** Its result's text, read once: the list is rebuilt as each indexer answers. */
    val labels: UsenetReleaseLabels by lazy(LazyThreadSafetyMode.PUBLICATION) { UsenetReleaseLabels.parse(title) }
    val lowQuality: Boolean = LOW_QUALITY.containsMatchIn(title)
    /** The seasons of a whole-season release (S01, Season 2, S01-S03); empty for an episode or a movie. */
    val packSeasons: List<Int> = NewznabProtocol.packSeasons(title)

    /**
     * The size of one episode of a season pack, given each season's episode count; the release size
     * otherwise, and when a season of the pack has no count. Only filters and sorting use it: the
     * real size is known after the NZB is read.
     */
    fun episodeSize(seasonEpisodes: Map<Int, Int>?): Long {
        if (packSeasons.isEmpty() || seasonEpisodes == null || size <= 0) return size
        val episodes = packSeasons.sumOf { seasonEpisodes[it]?.takeIf { count -> count > 0 } ?: return size }
        return size / episodes
    }
    /** A whole Blu-ray or DVD (disc folder or ISO): the feature is one clip among many, not one video. */
    val fullDisc: Boolean = FULL_DISC.containsMatchIn(title) && !NOT_DISC.containsMatchIn(title)
    /** A whole Blu-ray's label on its result; null for anything else, DVDs among them. */
    val blurayLabel: String? = if (!fullDisc || DVD.containsMatchIn(title)) null else {
        val uhd = resolution >= 2160 || UHD.containsMatchIn(title)
        (if (uhd) "UHD BLU-RAY" else "BLU-RAY") + if (ISO.containsMatchIn(title)) " ISO" else ""
    }

    private companion object {
        val RESOLUTION = Regex("(?i)(?<!\\d)(2160|1440|1080|720|576|480|360|240|144)p?(?!\\d)")
        val FOUR_K = Regex("(?i)\\b4k\\b")
        val LOW_QUALITY = Regex("(?i)(?:^|[ ._-])(?:cam|hdcam|telesync|telecine|hdts|ts|tc|scr|dvdscr)(?:$|[ ._-])")
        val FULL_DISC = Regex("(?i)(?:^|[ ._(\\[-])(?:complete[ ._-]+(?:uhd[ ._-]+)?(?:blu-?ray|bd|dvd|mpeg)|bd(?:25|50|66|100)|bdmv|dvd[59]|iso)(?:$|[ ._)\\]-])")
        // Remuxes, encodes and rips of a disc are single videos, even when named after it.
        val DVD = Regex("(?i)(?:^|[ ._(\\[-])(?:dvd[59r]?|complete[ ._-]+dvd)(?:$|[ ._)\\]-])")
        val ISO = Regex("(?i)(?:^|[ ._(\\[-])iso(?:$|[ ._)\\]-])")
        val UHD = Regex("(?i)(?:^|[ ._(\\[-])uhd(?:$|[ ._)\\]-])")
        val NOT_DISC = Regex("(?i)(?:^|[ ._-])(?:remux|[xh][ .]?26[45]|av1|re-?encode|[a-z]*rip|web-?dl)(?:$|[ ._-])")
    }
}

/** [items] counts the page's items, usable or not; [total] is null when the indexer reports none. */
internal data class NewznabPage(val releases: List<UsenetRelease>, val total: Int? = null, val items: Int = releases.size)

/** Protocol functions are independent of the platform and never include credentials in errors. */
internal object NewznabProtocol {
    fun apiUrl(indexer: UsenetIndexer, action: String): URLBuilder = URLBuilder(endpointOf(indexer))
        .setQueryParameter("apikey", indexer.apiKey)
        .setQueryParameter("t", action).setQueryParameter("o", "xml")

    private fun endpointOf(indexer: UsenetIndexer): Url =
        requireNotNull(httpUrlOrNull(indexer.endpoint)) { "Invalid indexer endpoint" }

    /** [wholeSeason] drops the episode from an ID search so one request covers a season. */
    fun searchUrl(indexer: UsenetIndexer, request: UsenetSearchRequest,
        caps: NewznabCapabilities, offset: Int = 0, wholeSeason: Boolean = false): Url? {
        val params = if (request.series) caps.tvParams else caps.movieParams
        val builder = apiUrl(indexer, if (request.series) "tvsearch" else "movie")
        // An endpoint's own query must not add search terms to this one.
        SEARCH_PARAMS.forEach { builder.parameters.remove(it) }
        val idParam = when {
            request.series && !("season" in params && "ep" in params) -> null
            request.imdbId != null && "imdbid" in params -> "imdbid" to request.imdbId.removePrefix("tt")
            // TVDB is the TV identifier Newznab indexers support most widely.
            request.series && request.tvdbId != null && "tvdbid" in params -> "tvdbid" to request.tvdbId
            request.tmdbId != null && "tmdbid" in params -> "tmdbid" to request.tmdbId
            else -> null
        }
        // Season-wide text searches are too broad to share between episodes.
        if (wholeSeason && (!request.series || idParam == null)) return null
        // Never turn an episode lookup into an unbounded whole-series lookup.
        if (request.series && (request.season == null || request.episode == null)) return null
        // Without an ID, a generic search is used when the indexer offers one: it matches release names.
        val genericSearch = idParam == null && caps.searchAvailable
        val episodeFields = request.series && !genericSearch && "season" in params && "ep" in params
        if (idParam != null) {
            builder.setQueryParameter(idParam.first, idParam.second)
        } else {
            // Query the way release names are spelled: "Amélie" and "Marvel's" are posted as Amelie and Marvels.
            val title = request.title?.let { releaseSpelling(it).replace(NON_WORD, " ").trim() }
                ?.takeIf { it.isNotBlank() } ?: return null
            if (genericSearch) builder.setQueryParameter("t", "search")
            else if ("q" !in params) return null
            // A generic search matches release names. A structured TV search adds its own episode fields.
            val query = if (request.series && !episodeFields) {
                "$title S${request.season.toString().padStart(2, '0')}E${request.episode.toString().padStart(2, '0')}"
            } else title
            builder.setQueryParameter("q", query)
            if (!genericSearch && !request.series && request.year != null && "year" in params) {
                builder.setQueryParameter("year", request.year.toString())
            }
        }
        if (episodeFields) {
            builder.setQueryParameter("season", request.season.toString())
            if (!wholeSeason) builder.setQueryParameter("ep", request.episode.toString())
        }
        // Extended answers carry the release's catalog IDs and track languages.
        return builder.setQueryParameter("extended", "1")
            .setQueryParameter("cat", if (request.series) "5000" else "2000")
            .setQueryParameter("limit", caps.limit.coerceIn(1, 100).toString())
            .setQueryParameter("offset", offset.toString()).build()
    }

    /** Whether [url] names the content by id rather than by title. */
    fun isIdSearch(url: Url) = ID_PARAMS.any { url.queryParameter(it) != null }

    /** The most a 24-bit column holds: some indexers store every larger IMDb ID as this one. */
    private const val CAPPED_IMDB_ID = 0xFFFFFFL
    private val ID_PARAMS = listOf("imdbid", "tvdbid", "tmdbid")
    private val SEARCH_PARAMS = ID_PARAMS + listOf("q", "year", "season", "ep")

    fun capabilities(xml: String): NewznabCapabilities {
        val root = document(xml)
        require(root.localName == "caps") { "Invalid indexer capabilities response" }
        fun params(tag: String): Set<String> {
            val element = root.elementsNamed(tag).firstOrNull() ?: return emptySet()
            if (element.attribute("available") != "yes") return emptySet()
            return element.attribute("supportedParams").split(',').map { it.trim().lowercase() }.toSet()
        }
        val limits = root.elementsNamed("limits").firstOrNull()
        val search = root.elementsNamed("search").firstOrNull()
        val server = root.elementsNamed("server").firstOrNull()
        return NewznabCapabilities(params("movie-search"), params("tv-search"),
            search?.attribute("available") == "yes",
            limits?.attribute("max")?.toIntOrNull()?.coerceIn(1, 100) ?: 100,
            server = UsenetIndexerMetadata(
                name = metadataText(server?.attribute("title")),
                url = websiteUrl(server?.attribute("url")),
                tagline = metadataText(server?.attribute("strapline")),
            ))
    }

    /** [caps], the indexer's, give what it says about itself for each release's label. */
    fun releases(xml: String, indexer: UsenetIndexer, caps: NewznabCapabilities = NewznabCapabilities()): NewznabPage {
        val root = document(xml)
        require(root.localName == "rss") { "Invalid indexer search response" }
        val items = root.elementsNamed("item")
        val endpoint = endpointOf(indexer)
        val channel = root.elementsNamed("channel").firstOrNull()
        val channelTitle = metadataText(channel?.childText("title"))
        val server = caps.server ?: UsenetIndexerMetadata()
        val website = server.url ?: websiteUrl(channel?.childText("link"))
        val directMetadata = server.copy(
            name = server.name ?: channelTitle,
            host = website?.let(::httpUrlOrNull)?.host ?: endpoint.host,
            url = website,
        )
        // An aggregator names each result's own indexer; its own name and host stay the aggregator's.
        val aggregatorFeed = listOf(server.name, channelTitle, channel?.childText("generator")).any {
            it?.filter(Char::isLetterOrDigit).equals(AGGREGATOR_NAME, ignoreCase = true)
        }
        val results = items.mapNotNull { item ->
            fun text(tag: String) = item.elementsNamed(tag).firstOrNull()?.textContent?.trim().orEmpty()
            // An attribute may repeat, as language does for each audio track.
            val attributes = item.elementsLocallyNamed("attr").groupBy(
                { it.attribute("name").lowercase() }, { it.attribute("value") })
            fun catalogId(key: String): Long? =
                (attributes[key].orEmpty() + attributes["${key}id"].orEmpty()).mapNotNull {
                    val value = it.trim()
                    (if (key == "imdb") value.removePrefix("tt") else value).toLongOrNull()?.takeIf { id -> id > 0 }
                }.distinct().singleOrNull()
            val enclosures = item.elementsNamed("enclosure")
            val enclosure = enclosures.firstOrNull { it.attribute("type").contains("nzb", ignoreCase = true) }
            val download = enclosure?.attribute("url")?.takeIf { it.isNotBlank() }
                ?: text("link").takeIf { it.isNotBlank() && enclosures.isEmpty() } ?: return@mapNotNull null
            val url = endpoint.resolveLink(download) ?: return@mapNotNull null
            val title = text("title").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val published = listOfNotNull(attributes["usenetdate"]?.lastOrNull(), text("pubDate"))
                .firstNotNullOfOrNull(NewznabDates::parse) ?: 0
            val metadata = if (aggregatorFeed || "hydraindexername" in attributes || "hydraindexerhost" in attributes) {
                directMetadata.copy(
                    name = metadataText(attributes["hydraindexername"]?.lastOrNull()),
                    aggregator = AGGREGATOR_NAME,
                    host = endpoint.host,
                )
            } else directMetadata
            UsenetRelease(title, url,
                (attributes["size"]?.lastOrNull()?.toLongOrNull() ?: enclosure?.attribute("length")?.toLongOrNull() ?: 0).coerceAtLeast(0),
                published, indexer.id, indexer.name,
                passworded = attributes["password"]?.lastOrNull()?.lowercase() in setOf("1", "2", "true", "yes"),
                imdbId = catalogId("imdb"), tmdbId = catalogId("tmdb"), tvdbId = catalogId("tvdb"),
                audioLanguages = NewznabLanguages.parse(attributes["language"].orEmpty()),
                subtitleLanguages = NewznabLanguages.parse(attributes["subs"].orEmpty()),
                indexerMetadata = metadata)
        }
        val response = root.elementsLocallyNamed("response").firstOrNull()
        return NewznabPage(results, response?.attribute("total")?.toIntOrNull(), items.size)
    }

    /** The aggregator whose results name the indexer each came from. */
    private const val AGGREGATOR_NAME = "NZBHydra2"

    private fun UsenetXmlElement.childText(tag: String): String? =
        nodes.firstOrNull { it is UsenetXmlElement && it.qualifiedName == tag }?.let { (it as UsenetXmlElement).textContent }

    private fun metadataText(value: String?): String? = value?.trim()?.take(256)?.takeIf { it.isNotEmpty() }

    /** An advertised website, without credentials, query or fragment, which may carry the feed's key. */
    private fun websiteUrl(value: String?): String? {
        val url = value?.trim()?.takeIf { it.length <= 2048 }?.let(::httpUrlOrNull) ?: return null
        val host = if (url.host.contains(':')) "[${url.host}]" else url.host
        val port = if (url.specifiedPort != 0 && url.specifiedPort != url.protocol.defaultPort) ":${url.specifiedPort}" else ""
        return "${url.protocol.name}://$host$port${url.encodedPath.ifEmpty { "/" }}"
    }

    /**
     * Whether [release] names only years more than one from [year]. Festival and release years
     * often differ by one, and so do the years releases carry. Year-like [titleWords]
     * (Blade Runner 2049, 1917) are not release years.
     */
    private fun contradictsYear(release: String, year: Int, titleWords: Collection<String>): Boolean {
        val years = RELEASE_YEAR.findAll(release).map { it.groupValues[1] }.toList()
        return years.none { it.toInt() in year - 1..year + 1 } && years.any { it !in titleWords }
    }

    /**
     * Aggregators may fall back to text search. Reject contradictory filename metadata.
     * [requireNumbering] rejects unnumbered series releases, which only an episode search vouches for.
     */
    fun matches(release: UsenetRelease, request: UsenetSearchRequest, idSearch: Boolean,
        requireNumbering: Boolean = false): Boolean {
        // Umlauts are posted both ways: König as Koenig or Konig.
        val titles = titleVariants(listOfNotNull(request.title, request.originalTitle))
        if (!idSearch) {
            val name = words(release.title).split(' ')
            val title = titles.firstOrNull { isNamedAs(name, it, request.series) } ?: return false
            if (!request.series && request.year != null && contradictsYear(release.title, request.year, title)) return false
        } else if (!request.series && request.year != null &&
            // Indexers mis-tag IDs too: a 2011 sequel filed under the 2001 film. The name's year decides.
            contradictsYear(release.title, request.year, titles.flatten())) return false
        if (request.series) {
            val episodes = EPISODES.flatMap { it.findAll(release.title).toList() }
            if (episodes.isNotEmpty()) return episodes.any {
                it.groupValues[1].toInt() == request.season && request.episode != null &&
                    names(request.episode, it, release.title)
            }
            // A pack's seasons, ranges spanned (S01-S10 holds S05), as its size per episode counts them.
            val seasons = release.packSeasons
            if (seasons.isNotEmpty()) return request.season in seasons
            // Obfuscated ID-matched releases rely on the engine's file selection.
            return idSearch && !requireNumbering
        }
        return true
    }

    /**
     * The [releases] of a movie's ID search that are of [movie], by the year and the title their
     * names give. Indexers mis-tag IDs, sometimes with a film of the same year: The Ring (2002)
     * came back for The Two Towers (2002). Releases are named in many languages and shortened
     * (LOTR The Two Towers), so a release passes when most of its title's words are in the
     * movie's title or original title, or when its title holds most of the words of any of the
     * movie's names, translations among them (Der Herr der Ringe Die zwei Tuerme). Only the
     * movie's own titles count the first way: a short title would otherwise pass on one word of
     * a long translation (The Ring, In de ban van de ring). A name with no year (obfuscated) or
     * no title before it (1917) passes, and every name passes when the movie's names are unknown.
     */
    fun idResultsOf(movie: UsenetSearchRequest, releases: List<UsenetRelease>): List<UsenetRelease> {
        val ofYear = releases.filter { matches(it, movie, idSearch = true) }
        val others = movie.otherTitles ?: return ofYear
        val own = nameWords(listOfNotNull(movie.title, movie.originalTitle)).ifEmpty { return ofYear }
        val names = (own + nameWords(others)).distinct()
        return ofYear.filter { release ->
            val title = titleWords(release.title)
            title.isEmpty() || names.any { name -> title.count { it in name } * 2 > name.size } ||
                own.any { name -> title.count { it in name } * 2 > title.size }
        }
    }

    /**
     * The [releases] of a series' episode that its name does not give to another series of its
     * name: by years none of which is within one of its first air year or its season's (any year
     * of its run when the season's is unknown), or, when another series of its name is known, by
     * another country's tag (The.Office.US), or, when one of them has the same episode, by that
     * episode's name or the day a bare name was posted. Indexers file both under either show, and
     * searching by title finds both. Every name passes when its year is unknown, and a pack of
     * several seasons keeps its years, which may be any of theirs.
     */
    fun seriesResultsOf(show: UsenetSearchRequest, releases: List<UsenetRelease>): List<UsenetRelease> {
        if (show.year == null) return releases
        val titles = seriesTitles(show)
        return releases.filter { seriesName(it, show, titles) != SeriesName.ANOTHER }
    }

    /**
     * Release groups name a newer series after an older one of its name with its year or country
     * next to its title, and leave the older one's names bare: Suits.2018.S01E02, The.Office.US.
     * So when [show] is the newer one, the [releases] named after it without its year or country
     * are the older one's. That holds only when the older series is by far the better known one:
     * groups post the names of a known reboot bare too (Battlestar.Galactica.S01E01.33,
     * Magnum.P.I.S01E01.I.Saw.the.Sun.Rise), so the older one needs [NAMESAKE_VOTE_RATIO] times
     * the votes of [show], and [MIN_NAMESAKE_VOTES] at least. The bare names are dropped only when
     * another of [releases] is named with its year or country, so this never empties the list,
     * and names not after its title (obfuscated ones) pass.
     */
    fun withoutNamesakeReleases(show: UsenetSearchRequest, releases: List<UsenetRelease>): List<UsenetRelease> {
        val year = show.year ?: return releases
        val votes = show.votes ?: return releases
        val newer = show.namesakes.orEmpty().any {
            it.year != null && it.year < year && it.votes >= MIN_NAMESAKE_VOTES && it.votes >= votes.toLong() * NAMESAKE_VOTE_RATIO
        }
        if (!newer) return releases
        val titles = seriesTitles(show)
        val names = releases.associate { it.nzbUrl to seriesName(it, show, titles) }
        if (names.values.none { it == SeriesName.OWN }) return releases
        return releases.filter { names[it.nzbUrl] != SeriesName.BARE }
    }

    /** Whether [name] is [title] as release names spell both: Marvel's Daredevil is Marvels Daredevil. */
    fun sameName(name: String?, title: String): Boolean =
        name != null && words(name).let { it.isNotEmpty() && it == words(title) }

    /**
     * Further checks on a title search's [releases], which already passed the title, year and episode
     * checks. With [rejectConflictingIds], a release whose reported IMDb, TMDB or TVDB ID differs from
     * the title's is dropped. With [strictTitleMatching], a release named with words beyond a known
     * title, its other titles included, is dropped unless a reported ID confirms it.
     */
    fun filterQueryResults(request: UsenetSearchRequest, releases: List<UsenetRelease>,
        rejectConflictingIds: Boolean, strictTitleMatching: Boolean): List<UsenetRelease> {
        if (releases.isEmpty() || (!rejectConflictingIds && !strictTitleMatching)) return releases
        val titles = if (strictTitleMatching)
            titleVariants(listOfNotNull(request.title, request.originalTitle) + request.otherTitles.orEmpty())
        else emptyList()
        val imdb = request.imdbId?.removePrefix("tt")?.toLongOrNull()
        val tmdb = request.tmdbId?.toLongOrNull()
        val tvdb = request.tvdbId?.toLongOrNull()
        fun agrees(expected: Long?, reported: Long?): Boolean? =
            if (expected != null && reported != null) expected == reported else null
        return releases.filter { release ->
            // A capped ID stands for any ID from the cap up, so it only contradicts a smaller one.
            val reportedImdb = release.imdbId.takeUnless { it == CAPPED_IMDB_ID && imdb != null && imdb >= CAPPED_IMDB_ID }
            val agreements = listOfNotNull(
                agrees(imdb, reportedImdb), agrees(tmdb, release.tmdbId), agrees(tvdb, release.tvdbId)
            )
            val conflict = false in agreements
            if (rejectConflictingIds && conflict) return@filter false
            if (!strictTitleMatching || (!conflict && true in agreements)) return@filter true
            val name = words(release.title).split(' ')
            titles.any { isNamedAs(name, it, request.series, strict = true) }
        }
    }

    /** What a release name says of the series it is of. */
    private enum class SeriesName {
        /** Named after the series with its year or country next to its title, or with its episode's name. */
        OWN,
        /** Named after the series, with only a year after its episode number that fits it: kept, but no proof. */
        DATED,
        /** Named after the series, with no year or country. */
        BARE,
        /** Named with another series' year, country or episode name, or bare and posted when only another's episode was out. */
        ANOTHER,
        /** Not named after the series (obfuscated, or another name), with no year or country against it. */
        UNKNOWN
    }

    /** A series' title and original title, as release names spell them. */
    private fun seriesTitles(show: UsenetSearchRequest): List<List<String>> =
        titleVariants(listOfNotNull(show.title, show.originalTitle))

    /** [names] as release names spell them, with and without umlauts written out, as word lists. */
    private fun titleVariants(names: List<String>): List<List<String>> =
        names.flatMap { listOf(words(it), words(it, umlauts = false)) }
            .filter { it.isNotEmpty() }.distinct().map { it.split(' ') }

    /**
     * Reads the years and country tags a release name gives for its show: before its episode
     * number (Suits.2018.S01E02, Suits (2011) - S01E02, The.Office.US.S01E01), or right after it
     * (Suits.S01E02.2011.1080p); without one, before its first tag. A year right after the number
     * is often the year the episode aired, so it can tell another series but never names this
     * one. Words of the show's title (1923, This Is Us) are not years or countries, nor are a
     * date's year (Show.2024.05.12), which the episode aired, or a span of years
     * (S01-S09.2011-2019), which is no one year.
     */
    private fun seriesName(release: UsenetRelease, show: UsenetSearchRequest, titles: List<List<String>>): SeriesName {
        val name = words(release.title).split(' ').filter { it.isNotEmpty() }
        val own = titles.flatten().toSet()
        val marker = name.indexOfFirst { EPISODE_NUMBER.matches(it) || it == "season" }
        val head = if (marker >= 0) name.subList(0, marker)
            else name.takeWhile { it !in RELEASE_TAGS && !RESOLUTION_WORD.matches(it) }
        fun yearAt(i: Int): Int? {
            val word = name.getOrNull(i)?.takeIf { YEAR.matches(it) && it !in own } ?: return null
            val next = name.getOrNull(i + 1)
            if (next != null && YEAR.matches(next)) return null
            if (i > 0 && YEAR.matches(name[i - 1]) && name[i - 1] !in own) return null
            val date = next?.let { DAY_OR_MONTH.matches(it) } == true && name.getOrNull(i + 2)?.let { DAY_OR_MONTH.matches(it) } == true
            return if (date) null else word.toInt()
        }
        val titleYears = head.indices.mapNotNull(::yearAt)
        val years = titleYears.toMutableList()
        if (marker >= 0) {
            var next = marker
            while (next < name.size && EPISODE_NUMBER.matches(name[next])) next++
            yearAt(next)?.let { years += it }
        }
        val countries = head.filter { it !in own }.mapNotNull { COUNTRY_TAGS[it] }
        val first = show.year
        val fits = { year: Int ->
            when {
                first == null -> true
                show.seasonYear != null -> listOf(first, show.seasonYear).any { kotlin.math.abs(year - it) <= 1 }
                else -> year >= first - 1 && show.lastYear.let { last -> last == null || year <= maxOf(last, first) + 1 }
            }
        }
        val countryOwn = countries.any { it in show.countries }
        val anotherYear = years.isNotEmpty() && years.none(fits) && release.packSeasons.size <= 1
        val anotherCountry = countries.isNotEmpty() && !countryOwn && show.countries.isNotEmpty() && !show.namesakes.isNullOrEmpty()
        return when {
            anotherYear || anotherCountry -> SeriesName.ANOTHER
            titles.none { isNamedAs(name, it, series = true) } -> SeriesName.UNKNOWN
            titleYears.any(fits) || countryOwn -> SeriesName.OWN
            years.isNotEmpty() -> SeriesName.DATED
            else -> bareName(release, show, name, marker)
        }
    }

    /**
     * Whose a bare name is when a series of its name has the searched episode too: groups leave
     * the names of both bare when neither is far better known (Dark.Matter.S02E01 is posted for
     * the 2015 series and for the 2024 one). The episode's name after its number tells, when it
     * gives only one of theirs. Without it, the day it was posted does, once the two episodes aired
     * days apart: a release posted before an episode aired is not of it, and one posted in the
     * [NEW_RELEASES_MS] after the later episode aired, while its new releases come out, is taken for
     * that one, so a re-post of the earlier episode then is lost. That holds only when the later one
     * is about as well known as [show], with at least 1/[LATER_NAMESAKE_VOTE_RATIO] of its votes:
     * groups name a less known series with its year (Gossip.Girl.2021.S01E01), and the bare names
     * posted since are re-posts of the better known one. Bare names posted later still are re-posts
     * of either (a Blu-ray remux of the earlier episode, a year on), and are the later one's only
     * when it has [BETTER_KNOWN_LATER_RATIO] times the votes of [show]. Packs of several seasons stay bare.
     */
    private fun bareName(release: UsenetRelease, show: UsenetSearchRequest, name: List<String>, marker: Int): SeriesName {
        val own = show.episodeFacts ?: return SeriesName.BARE
        val namesakes = show.namesakes.orEmpty().filter { it.episode != null }
        val others = namesakes.mapNotNull { it.episode }
        if (others.isEmpty()) return SeriesName.BARE
        // Release names give the episode's name right after its number.
        val after = if (marker < 0 || release.packSeasons.isNotEmpty()) emptyList()
            else name.drop(marker).dropWhile { EPISODE_NUMBER.matches(it) }
        fun named(episode: UsenetEpisodeFacts): Boolean {
            val title = episode.name?.let { words(it) }?.takeIf { it.isNotEmpty() && !PLACEHOLDER_EPISODE.matches(it) }
                ?.split(' ') ?: return false
            return after.size >= title.size && after.subList(0, title.size) == title
        }
        val ownName = named(own)
        if (ownName != others.any(::named)) return if (ownName) SeriesName.OWN else SeriesName.ANOTHER
        val aired = own.aired ?: return SeriesName.BARE
        val posted = release.publishedAt.takeIf { it > 0 } ?: return SeriesName.BARE
        if (release.packSeasons.size > 1) return SeriesName.BARE
        val votes = show.votes
        val another = namesakes.any { other ->
            val otherAired = other.episode?.aired ?: return@any false
            when {
                otherAired - aired > AIR_DAY_MARGIN_MS -> posted >= otherAired - AIR_DAY_MARGIN_MS && votes != null &&
                    (other.votes.toLong() >= votes.toLong() * BETTER_KNOWN_LATER_RATIO || posted < otherAired + NEW_RELEASES_MS &&
                        other.votes.toLong() * LATER_NAMESAKE_VOTE_RATIO >= votes)
                aired - otherAired > AIR_DAY_MARGIN_MS -> posted < aired - AIR_DAY_MARGIN_MS
                else -> false
            }
        }
        return if (another) SeriesName.ANOTHER else SeriesName.BARE
    }

    /**
     * The words of each of [names] as releases spell them, articles left out: umlauts both ways,
     * and without the letters some posts lose (Amélie posted as Amlie).
     */
    private fun nameWords(names: List<String>): List<Set<String>> = names.flatMap { name ->
        listOf(words(name), words(name, umlauts = false), words(name.filter { it.code < 128 || !it.isLetter() }))
    }.map { name -> name.split(' ').filter { it.isNotEmpty() && it !in ARTICLES }.toSet() }
        .filter { name -> name.any { word -> word.any(Char::isLetter) } }.distinct()

    /**
     * The words of the title a release name gives before its year or first tag, articles left out.
     * None when the name gives no year, as obfuscated names do: their ID is trusted.
     */
    private fun titleWords(release: String): Set<String> =
        if (!RELEASE_YEAR.containsMatchIn(release)) emptySet() else words(release).split(' ')
            .takeWhile { it.isNotEmpty() && it !in RELEASE_TAGS && !RELEASE_MARKER.matches(it) }
            .filter { it !in ARTICLES }.toSet()

    /**
     * Whether release [name] is named after [title] rather than after another title that contains it:
     * The Science of Interstellar is not Interstellar, and The Rookie Feds is not The Rookie. Before
     * the title only articles may come; after it, the year, the episode or release tags.
     *
     * Series names often keep a prefix the metadata title drops (Marvels Daredevil); the episode
     * number vouches for those, and the title must come before that number: after it comes the
     * episode's own name (Supernoobs.S01E02.Super.Noob.Suits is not Suits). A one-word title takes
     * one such word at most, and never an article: a longer name is another show's that ends with
     * it (The Batman is not Batman, Chief of War is not War). Numbers before it, such as an
     * upload's part count ([1/2] "War.S01E02.mkv"), are not words of a name.
     * A movie may carry a subtitle before its year (Star Wars Episode IV A New Hope 1977), which the
     * year check then judges, so a sequel only passes if it came out within a year. [strict] allows
     * nothing but articles before the title and a release tag right after it.
     */
    private fun isNamedAs(name: List<String>, title: List<String>, series: Boolean, strict: Boolean = false): Boolean =
        (0..name.size - title.size).any { i ->
            if (name.subList(i, i + title.size) != title) return@any false
            if (series && title.size == 1 && name.subList(0, i).filterNot { word -> word.all(Char::isDigit) }
                    .let { prefix -> prefix.size > 1 || prefix.size == 1 && prefix[0] in ARTICLES }) return@any false
            val before = name.subList(0, i)
            val leading = if (series && !strict) before.none { EPISODE_NUMBER.matches(it) } &&
                (title.size > 1 || before.isEmpty() || before.any { it !in ARTICLES })
                else before.all { it in ARTICLES }
            val after = name.subList(i + title.size, name.size)
            val marker = after.indexOfFirst { it in RELEASE_TAGS || RELEASE_MARKER.matches(it) }
            val trailing = marker == 0 || after.isEmpty() || (!strict && !series && marker > 0 && YEAR.matches(after[marker]))
            leading && trailing
        }

    // Compiled once: matching reads every title of every result page.
    private val NON_WORD = Regex("[^\\p{L}\\p{N}]+")
    private val APOSTROPHES = Regex("['’‘`´ʼ]")
    private val RELEASE_YEAR = Regex("(?<![\\p{L}\\p{N}])((?:19|20)\\d{2})(?![\\p{L}\\p{N}])")
    /** A written episode label: Episode, Episodes, Ep, Eps or E. */
    private const val EPISODE_LABEL = "(?:Episodes?|Eps?|E)[ ._-]*"
    /** What leads a further episode: a label, or a hyphen, "to", a comma, "&", "and" or "+", each with an optional label. */
    private const val EPISODE_SEPARATOR = "[ ._]*(?:(?:-|to|,|&|and|[+])[ ._]*(?:$EPISODE_LABEL)?|$EPISODE_LABEL)"
    /** The episodes after the first: E02E03 lists them, -E03, -03 or "to 03" spans a range. */
    private const val MORE_EPISODES = "((?:$EPISODE_SEPARATOR\\d{1,3})+(?=$|[ ._-]))?"
    private val EPISODES = listOf(
        Regex("(?i)(?:S|(?<![\\p{L}\\p{N}])Season[ ._-]*)(\\d{1,3})[ ._-]*$EPISODE_LABEL(\\d{1,3})(?!\\d)$MORE_EPISODES"),
        Regex("(?i)(?<!\\d)(\\d{1,2})x(\\d{1,3})(?!\\d)$MORE_EPISODES")
    )
    private val RELEASE_TAG = Regex("(?i)(?:^|[ ._-])(?:(?:2160|1080|720|576|480)[pi]|4k|uhd|web-?dl|web-?rip|blu-?ray|bdrip|hdtv|remux|" +
        "[xh][ .]?26[45]|hevc|proper|repack)(?=$|[ ._-])")
    private val NEXT_EPISODE = Regex("(?i)($EPISODE_SEPARATOR)(\\d{1,3})")
    /** An episode named by the time it shows, as in S01E04-10-00.A.M. */
    private val CLOCK_NAME = Regex("(?i)^[ ._-]*\\d{1,2}[ ._:-]\\d{2}[ ._-]*[AP]\\.?M(?![A-Z])")
    // The separator after the number is not consumed, so S01-S03 names both seasons.
    private val SEASON = Regex("(?i)(?:^|[ ._-])(?:S|Season[ ._-]*)(\\d{1,3})(?=$|[ ._-])")
    /** A hyphen between two seasons spans the ones between, as in S01-S03, S01-03 or Season 1-3. */
    private val SEASON_RANGE = Regex("(?i)(?:^|[ ._-])(?:S|Season[ ._-]*)(\\d{1,3})[ ._]*-[ ._]*(?:S|Season[ ._-]*)?(\\d{1,3})(?=$|[ ._-])")
    private const val MAX_SEASON_SPAN = 50

    /**
     * A one-episode title with its episode left out, and that episode: an upload's other episodes
     * share the first. Titles naming several episodes, or none, have none.
     */
    fun episodeTemplate(title: String): Pair<String, Int>? {
        val matches = EPISODES.flatMap { it.findAll(title).toList() }
        val match = matches.singleOrNull()?.takeIf { moreEpisodes(it, title).isEmpty() } ?: return null
        // The episode's own name, between its number and the first technical tag, differs per episode.
        val rest = title.substring(match.range.last + 1)
        val tags = RELEASE_TAG.find(rest)?.let { rest.substring(it.range.first) } ?: rest
        return title.substring(0, match.range.first) + "S${match.groupValues[1].toInt()}E?" + tags to match.groupValues[2].toInt()
    }

    /** The seasons a release title names without naming an episode: a season pack. */
    fun packSeasons(title: String): List<Int> {
        if (EPISODES.any { it.containsMatchIn(title) }) return emptyList()
        val spanned = SEASON_RANGE.findAll(title).flatMap {
            val first = it.groupValues[1].toInt()
            val last = it.groupValues[2].toInt()
            if (last > first && last - first < MAX_SEASON_SPAN) (first..last).asSequence() else sequenceOf(first, last)
        }
        return (spanned + SEASON.findAll(title).map { it.groupValues[1].toInt() }).distinct().toList()
    }

    /**
     * Whether a release numbered by [match] in [title] holds [episode]. E01E02E03 lists three
     * episodes; only a hyphen spans the ones between, as in E01-E03, so E01E03 is not E02.
     */
    private fun names(episode: Int, match: MatchResult, title: String): Boolean {
        var previous = match.groupValues[2].toInt()
        if (episode == previous) return true
        for ((number, ranged) in moreEpisodes(match, title)) {
            if (episode == number || ranged && episode in previous..number) return true
            previous = number
        }
        return false
    }

    /**
     * The episodes [match] numbers after its first, and whether a hyphen spans to each. Each must
     * follow the one before, and one without an E has at least the first's digits. Names that tell
     * the time, as in S01E02-8-00.A.M, S01E08-2-00.P.M or S01E04-10-00.A.M, number no other episode.
     */
    private fun moreEpisodes(match: MatchResult, title: String): List<Pair<Int, Boolean>> {
        val first = match.groupValues[2]
        val more = match.groupValues[3]
        // The first episode's number ends where the further ones begin, at the end of the match.
        val firstEnd = match.range.last + 1 - more.length
        if (CLOCK_NAME.containsMatchIn(title.substring(firstEnd))) return emptyList()
        var previous = first.toInt()
        val episodes = mutableListOf<Pair<Int, Boolean>>()
        for (next in NEXT_EPISODE.findAll(more)) {
            val separator = next.groupValues[1]
            val number = next.groupValues[2].toInt()
            val marked = separator.contains('E', ignoreCase = true)
            if (number <= previous || !marked && next.groupValues[2].length < first.length) break
            val delimiter = separator.trimStart(' ', '.', '_')
            episodes += number to (delimiter.startsWith('-') || delimiter.startsWith("to", ignoreCase = true))
            previous = number
        }
        return episodes
    }

    private val ARTICLES = setOf("the", "a", "an")
    private val YEAR = Regex("(?:19|20)\\d{2}")
    /** A word of a release name that numbers its episode or season: S01E02, S01, E02, Ep02 or 1x02. */
    private val EPISODE_NUMBER = Regex("s\\d{1,3}(?:e\\d{1,4})*|e\\d{1,4}|ep\\d{1,4}|\\d{1,2}x\\d{1,3}")
    private val RESOLUTION_WORD = Regex("\\d{3,4}[pi]|[48]k")
    private val DAY_OR_MONTH = Regex("\\d{1,2}")
    /** The country tags release names give a series, by its TMDB origin country. */
    private val COUNTRY_TAGS = mapOf("us" to "US", "uk" to "GB", "au" to "AU", "ca" to "CA", "nz" to "NZ")
    /** How many votes an older series of a name needs for its releases to be thought posted. */
    const val MIN_NAMESAKE_VOTES = 10
    /** How many times the votes of a newer series of its name an older one needs for bare names to be its. */
    const val NAMESAKE_VOTE_RATIO = 10
    /** How many times a later namesake's votes a series may have for bare names posted since its episode to be the namesake's. */
    private const val LATER_NAMESAKE_VOTE_RATIO = 2
    /** How long after an episode aired its new releases come out; bare names posted later are re-posts. */
    private const val NEW_RELEASES_MS = 90 * 24 * 60 * 60 * 1000L
    /** How many times a series' votes a later namesake needs for re-posts since its episode to be its. */
    private const val BETTER_KNOWN_LATER_RATIO = 2
    /** How far a release may be posted from the day its episode aired: time zones, and evening releases. */
    private const val AIR_DAY_MARGIN_MS = 2 * 24 * 60 * 60 * 1000L
    /** The name TMDB gives an episode it has no name for. */
    private val PLACEHOLDER_EPISODE = Regex("episode \\d+")
    private val RELEASE_MARKER = Regex("(?:19|20)\\d{2}|s\\d{1,3}(?:e\\d{1,4})*|e\\d{1,4}|\\d{1,2}x\\d{1,3}|" +
        "\\d{3,4}[pi]|[48]k|\\d{1,2}bit|season|complete")
    /** Words that start the tags of a release name: language, edition, source, codec, country. */
    private val RELEASE_TAGS = setOf("german", "french", "truefrench", "vostfr", "ita", "italian", "spanish",
        "castellano", "latino", "multi", "dl", "dual", "dubbed", "subbed", "nordic", "dutch", "polish", "russian",
        "hindi", "korean", "japanese", "bluray", "bdrip", "brrip", "webrip", "web", "webdl", "hdtv", "hdrip",
        "dvdrip", "dvd", "remux", "uhd", "hdr", "hdr10", "dv", "dovi", "sdr", "x264", "x265", "h264", "h265",
        "hevc", "avc", "xvid", "av1", "imax", "extended", "unrated", "remastered", "proper", "repack", "internal",
        "limited", "directors", "uncut", "theatrical", "cam", "ts", "telesync", "hdcam", "dvdscr", "screener",
        "3d", "amzn", "nf", "dsnp", "hmax", "atvp", "us", "uk", "au", "ca", "nz")

    /**
     * Spells [value] the way release names do: Latin letters without accents and no apostrophes.
     * [umlauts] writes ä, ö, ü and ø as ae, oe, ue and oe; otherwise as a, o, u and o, the other common spelling.
     */
    fun releaseSpelling(value: String, umlauts: Boolean = true): String {
        val letters = buildString {
            for (c in value) {
                val lower = c.lowercaseChar()
                val spelled = (if (umlauts) UMLAUTS[lower] else null) ?: LETTERS[lower]
                if (spelled == null) append(c)
                else append(if (c.isUpperCase()) spelled.replaceFirstChar { it.uppercaseChar() } else spelled)
            }
        }
        // Only marks on Latin letters: in other scripts (kana voicing) they are part of the letter.
        val unaccented = withoutLatinMarks(UsenetText.decomposed(letters))
        return UsenetText.composed(unaccented).replace(APOSTROPHES, "")
    }

    /**
     * Drops the combining marks that follow a Latin letter. Done without a regex: Android's
     * regex engine does not support script names such as the IsLatin property.
     */
    private fun withoutLatinMarks(decomposed: String): String = buildString {
        var afterLatin = false
        for (c in decomposed) {
            if (c.isCombiningMark()) {
                if (!afterLatin) append(c)
            } else {
                afterLatin = c.isLatinLetter()
                append(c)
            }
        }
    }

    /** Lowercase words of a title or release name, for comparing one with the other. */
    private fun words(value: String, umlauts: Boolean = true) = releaseSpelling(value, umlauts).lowercase()
        .replace("&", " and ").replace(NON_WORD, " ").trim()

    /** Whether [value] has a Latin letter, the script indexers search and name releases in. */
    fun hasLatinLetter(value: String) = value.any { it.isLatinLetter() }

    private fun Char.isLatinLetter() = UsenetText.isLatinLetter(this)

    private fun Char.isCombiningMark() = category.let { it == CharCategory.NON_SPACING_MARK || it == CharCategory.COMBINING_SPACING_MARK || it == CharCategory.ENCLOSING_MARK }

    private val UMLAUTS = mapOf('ä' to "ae", 'ö' to "oe", 'ü' to "ue", 'ø' to "oe")
    private val LETTERS = mapOf('ß' to "ss", 'æ' to "ae", 'œ' to "oe", 'ø' to "o", 'đ' to "d", 'ð' to "d",
        'ł' to "l", 'þ' to "th", 'ı' to "i")

    /**
     * Keeps one copy of a release found by several indexers: of those that pass the filters, the one
     * the sort priority prefers (its languages, for one), then the one from the indexer listed first.
     * Names are compared ignoring case and punctuation, since indexers write separators differently.
     */
    fun withoutDuplicates(releases: List<UsenetRelease>, config: UsenetSourceConfiguration,
        now: Long = epochMs(), seasonEpisodes: Map<Int, Int>? = null,
        series: Boolean = false): List<UsenetRelease> {
        val order = config.indexers.mapIndexed { i, indexer -> indexer.id to i }.toMap()
        val byIndexer = compareBy<UsenetRelease> { order[it.indexerId] ?: Int.MAX_VALUE }
        val copyOrder = UsenetResultOrder(config, seasonEpisodes).comparator?.then(byIndexer) ?: byIndexer
        fun name(release: UsenetRelease) =
            release.title.lowercase().replace(NON_WORD, " ").trim()
        return releases.groupBy(::name).values.map { copies ->
            if (copies.size == 1) return@map copies.first()
            // A preferred copy hidden by a filter (no size, passworded) must not hide the others.
            copies.filter { arrange(listOf(it), config, now, seasonEpisodes, series).isNotEmpty() }.ifEmpty { copies }
                .minWith(copyOrder)
        }
    }

    /**
     * [seasonEpisodes] lets a season pack be filtered and sorted by its size per episode.
     * [rank] orders before the sort and before the result limit, so releases known to play are never
     * the ones cut and unplayable ones are cut first.
     */
    fun arrange(releases: List<UsenetRelease>, config: UsenetSourceConfiguration,
        now: Long = epochMs(), seasonEpisodes: Map<Int, Int>? = null, series: Boolean = false,
        rank: (UsenetRelease) -> Int = { 0 }): List<UsenetRelease> {
        // Indexers of equal priority tie, so their results mix; list order only picks the copy kept by [withoutDuplicates].
        val priority = config.indexers.associate { it.id to it.priority }
        val preferences = UsenetResultOrder(config, seasonEpisodes)
        val filtered = releases.filter {
            if (it.passworded) return@filter false
            // An included value keeps a release whatever the other filters say; a required or excluded one decides first.
            if (preferences.includes(it)) return@filter true
            if (!preferences.allows(it)) return@filter false
            (!config.excludeLowQuality || !it.lowQuality) && (!config.excludeFullDisc || !it.fullDisc) &&
                (config.minResolution == 0 || it.resolution >= config.minResolution) &&
                (config.maxSizeGb == 0 || it.episodeSize(seasonEpisodes) in 1..config.maxSizeGb.toLong() * 1024 * 1024 * 1024) &&
                (config.maxAgeDays == 0 || it.publishedAt > 0 && now - it.publishedAt <= config.maxAgeDays.toLong() * 86400000)
        }
        config.ranking.profile()?.let { profile ->
            val useLanguages = profile.preferredLanguages.isNotEmpty() || profile.rules.any { rule ->
                rule.enabled && rule.conditions.any { it.field == StreamRankingField.LANGUAGE }
            }
            val candidates = filtered.distinctBy { it.nzbUrl }.map { release ->
                val perEpisodeKnown = release.packSeasons.isEmpty() ||
                    release.packSeasons.all { (seasonEpisodes?.get(it) ?: 0) > 0 }
                StreamRankingCandidate(release, release.rankingFacts.copy(
                    knownLanguages = if (useLanguages) release.audioLanguages.ifEmpty { release.rankingFacts.languages } else null,
                    sizeBytes = release.episodeSize(seasonEpisodes).takeIf { it > 0 && perEpisodeKnown },
                    publishedAt = release.publishedAt.takeIf { it > 0 }, indexer = release.indexerName,
                    mediaType = if (series) "series" else "movie"), release.nzbUrl,
                    reliability = rank(release), indexerOrder = priority[release.indexerId] ?: Int.MAX_VALUE)
            }
            return StreamRankingEngines.get(profile).rank(candidates, now, preferences.comparator).take(config.resultLimit)
                .map { it.candidate.value }
        }
        fun shownSize(release: UsenetRelease) = StreamRankingEngine.sizeAsShown(release.episodeSize(seasonEpisodes))
        val primary = when (config.sort) {
            // Within a resolution the larger release first, as with Largest first; indexer priority only breaks ties.
            UsenetSort.QUALITY -> compareByDescending<UsenetRelease> { it.resolution }.thenByDescending(::shownSize)
            UsenetSort.LARGEST -> compareByDescending(::shownSize)
            UsenetSort.SMALLEST -> compareBy<UsenetRelease> {
                if (it.episodeSize(seasonEpisodes) > 0) shownSize(it) else Long.MAX_VALUE
            }
            UsenetSort.NEWEST -> compareByDescending<UsenetRelease> { it.publishedAt }
            UsenetSort.INDEXER -> compareBy<UsenetRelease> { priority[it.indexerId] ?: Int.MAX_VALUE }
        }
        // The sort priority comes before the sort; the sort breaks its ties.
        return filtered.sortedWith(compareBy(rank).then(preferences.comparator?.then(primary) ?: primary)
            .thenBy { priority[it.indexerId] ?: Int.MAX_VALUE }
            .thenByDescending { it.resolution }.thenByDescending { it.episodeSize(seasonEpisodes) }.thenBy { it.title }.thenBy { it.nzbUrl })
            .distinctBy { it.nzbUrl }.take(config.resultLimit)
    }

    private fun document(xml: String): UsenetXmlElement {
        require(!xml.contains("<!DOCTYPE", true) && !xml.contains("<!ENTITY", true)) { "Invalid indexer XML" }
        val root = UsenetXml.parse(xml)
        if (root.localName == "error") {
            val code = root.attribute("code")
            if (code in setOf("429", "500", "501")) throw NewznabQuotaException()
            if (code in setOf("100", "101", "102")) throw NewznabAuthException()
            if (code in setOf("200", "201", "202", "203")) throw NewznabUnsupportedSearchException()
            error("Indexer returned an API error")
        }
        return root
    }

    /**
     * Checks the answer to a key check's search. Results accept the key, and so does a search refused
     * only for its parameters (Newznab 200-203). Anything else, such as a login page, fails.
     */
    fun requireSearchAnswer(xml: String) {
        val root = try { document(xml) } catch (_: NewznabUnsupportedSearchException) { return }
        require(root.localName == "rss") { "Invalid indexer search response" }
    }

    /** Some indexers pair an HTTP error status with a Newznab quota or authentication error document. */
    fun throwIfKnownError(xml: String) {
        try { document(xml) }
        catch (e: NewznabQuotaException) { throw e }
        catch (e: NewznabAuthException) { throw e }
        catch (_: Exception) { }
    }
}

/** The indexer reported its request or download quota as spent (Newznab 429/500/501). */
internal class NewznabQuotaException : IllegalStateException("Indexer rate limit reached")

/** The indexer accepted the request but not its search parameters (Newznab 200-203). */
internal class NewznabUnsupportedSearchException : IllegalStateException("Indexer does not support this search")

/** The indexer rejected the API key or account (Newznab 100-102). */
internal class NewznabAuthException : IllegalStateException("Indexer authentication failed")
