package com.nuvio.app.features.library

import com.nuvio.app.features.watchprogress.ContinueWatchingItem
import com.nuvio.app.features.watched.WatchedItem
import com.nuvio.app.features.watched.WatchedUiState
import com.nuvio.app.features.watched.watchedItemKey
import com.nuvio.app.features.watchprogress.matchesMovieProgress
import kotlin.test.Test
import kotlin.test.assertEquals

class NativeLibraryTabsTest {
    @Test
    fun `saved titles use watched progress and explicit statuses while Watching includes unsaved titles`() {
        val savedTitles = listOf(
            title("planned"),
            title("watching"),
            title("watched"),
            title("watched-planned", NativeLibraryStatus.PLAN_TO_WATCH),
            title("held", NativeLibraryStatus.ON_HOLD),
            title("dropped", NativeLibraryStatus.DROPPED),
            title("watched-held", NativeLibraryStatus.ON_HOLD),
            title("watched-dropped", NativeLibraryStatus.DROPPED),
        )
        val continuing = listOf("unsaved", "watching", "held", "dropped", "watched", "watched-planned", "watched-unsaved", "watched-held", "watched-dropped")
            .map(::progress)
            .associateBy(ContinueWatchingItem::libraryKey)

        fun ids(tab: NativeLibraryTab): List<String> =
            buildNativeLibrarySections(
                sections = listOf(LibrarySection("movie", "Movies", savedTitles)),
                tab = tab,
                continueWatching = continuing,
                isWatched = { it.id.startsWith("watched") },
            ).flatMap { section -> section.items.map(LibraryItem::id) }

        assertEquals(listOf("planned"), ids(NativeLibraryTab.PLANNED))
        assertEquals(listOf("unsaved", "watching"), ids(NativeLibraryTab.WATCHING))
        assertEquals(listOf("watched", "watched-planned", "watched-held", "watched-dropped"), ids(NativeLibraryTab.COMPLETED))
        assertEquals(listOf("held"), ids(NativeLibraryTab.ON_HOLD))
        assertEquals(listOf("dropped"), ids(NativeLibraryTab.DROPPED))
    }

    @Test
    fun `completed overrides manual placement and unwatch restores the manual tab`() {
        for (status in listOf(NativeLibraryStatus.ON_HOLD, NativeLibraryStatus.DROPPED)) {
            for (type in listOf("movie", "series")) {
                val saved = title("saved", status).copy(type = type)
                val continuing = progress(saved.id).copy(parentMetaType = type)
                fun visibleTabs(watched: Boolean) = NativeLibraryTab.entries.filter { tab ->
                    buildNativeLibrarySections(
                        sections = listOf(LibrarySection(type, type, listOf(saved))),
                        tab = tab,
                        continueWatching = mapOf(continuing.libraryKey() to continuing),
                        isWatched = { watched },
                    ).any { section -> section.items.any { it.id == saved.id } }
                }

                assertEquals(listOf(status.tab()), visibleTabs(false))
                assertEquals(listOf(NativeLibraryTab.COMPLETED), visibleTabs(true))
                assertEquals(listOf(status.tab()), visibleTabs(false))
                assertEquals(status, saved.nativeStatus)
            }
        }
    }

    @Test
    fun `each manual status offers only the other two destinations`() {
        for (status in NativeLibraryStatus.entries) {
            assertEquals(NativeLibraryStatus.entries - status, nativeMoveDestinations(status.tab(), status))
        }
        assertEquals(
            listOf(NativeLibraryStatus.ON_HOLD, NativeLibraryStatus.DROPPED),
            nativeMoveDestinations(NativeLibraryTab.PLANNED, null),
        )
        assertEquals(emptyList(), nativeMoveDestinations(NativeLibraryTab.COMPLETED, null))
    }

    @Test
    fun `watching offers all manual destinations for saved and unsaved titles`() {
        assertEquals(NativeLibraryStatus.entries, nativeMoveDestinations(NativeLibraryTab.WATCHING, null))
        assertEquals(NativeLibraryStatus.entries, nativeMoveDestinations(NativeLibraryTab.WATCHING, NativeLibraryStatus.PLAN_TO_WATCH))
    }

    @Test
    fun `moving back to planned supersedes older playback until playback resumes`() {
        val saved = title("rewatch", NativeLibraryStatus.PLAN_TO_WATCH).copy(savedAtEpochMs = 10L)
        val progress = progress(saved.id)
        fun visible(tab: NativeLibraryTab, lastPlayed: Long): Boolean = buildNativeLibrarySections(
            sections = listOf(LibrarySection("movie", "Movies", listOf(saved))),
            tab = tab,
            continueWatching = mapOf(progress.libraryKey() to progress),
            latestActivity = mapOf(progress.libraryKey() to lastPlayed),
            isWatched = { false },
        ).isNotEmpty()

        assertEquals(true, visible(NativeLibraryTab.PLANNED, 9L))
        assertEquals(false, visible(NativeLibraryTab.WATCHING, 9L))
        assertEquals(false, visible(NativeLibraryTab.PLANNED, 11L))
        assertEquals(true, visible(NativeLibraryTab.WATCHING, 11L))
    }

    @Test
    fun `rows combine movies and series by status and omit empty statuses`() {
        val sections = listOf(
            LibrarySection("movie", "Movie", listOf(title("film"), title("done"))),
            LibrarySection("series", "Series", listOf(title("show").copy(type = "series"))),
        )
        val progress = progress("unsaved")
        val rows = buildNativeLibraryRows(sections, mapOf(progress.libraryKey() to progress), emptyMap()) { it.id == "done" }
        assertEquals(listOf(NativeLibraryTab.WATCHING, NativeLibraryTab.PLANNED, NativeLibraryTab.COMPLETED),
            rows.map { NativeLibraryTab.fromRowKey(it.type) })
        assertEquals(listOf(listOf("unsaved"), listOf("film", "show"), listOf("done")),
            rows.map { row -> row.items.map(LibraryItem::id) })
    }

    @Test
    fun `parent metadata reaches Watching filters without changing playback order or eligibility`() {
        val episode = progress("show").copy(parentMetaType = "series", videoId = "show:1:2", released = "2025-03-07")
        val movie = progress("film")
        val progress = listOf(episode, movie).associateBy(ContinueWatchingItem::libraryKey)
        val sections = buildNativeLibrarySections(emptyList(), NativeLibraryTab.WATCHING, progress) { false }
        val metadata = mapOf(("series" to "show") to title("show").copy(releaseInfo = "2016–2021", genres = listOf("Drama")))
        val hydrated = sections.withLibraryMetadata(metadata)
        fun project(genre: String? = null, year: String? = null) = buildLibraryVerticalProjection(
            hydrated, LibrarySourceMode.LOCAL, null, null, LibrarySortOption.ADDED_DESC,
            selectedGenre = genre, selectedYear = year,
        )
        assertEquals(listOf("show", "film"), project().entries.map { it.item.id })
        assertEquals(listOf(LibraryFilterOption("2016", 1)), project().availableYears)
        assertEquals(listOf(LibraryFilterOption("Drama", 1)), project().availableGenres)
        assertEquals(listOf("2016–2021"), project("Drama", "2016").entries.map { it.item.releaseInfo })
        assertEquals(null, project().entries.last().item.releaseInfo)
        assertEquals(sections, sections.withLibraryMetadata(emptyMap()))
        assertEquals(emptyList(), emptyList<LibrarySection>().withLibraryMetadata(metadata))
    }

    @Test
    fun `parent lookup fills gaps and preserves saved artwork category status and identity`() {
        val saved = title("saved", NativeLibraryStatus.PLAN_TO_WATCH).copy(
            poster = "saved-poster", rawPosterUrl = "original", releaseInfo = "2019", mediaCategory = "anime",
        )
        val parent = title("alias").copy(
            poster = "provider-poster", releaseInfo = "2020", genres = listOf("Animation"), description = "Summary",
        )
        assertEquals(saved.copy(genres = parent.genres, description = parent.description), saved.withMissingMetadata(parent))
    }

    @Test
    fun `Completed deduplicates saved aliases and includes unsaved title markers only`() {
        val saved = title("tmdb:42").copy(type = "series", imdbId = "tt1234567")
        val marker = WatchedItem("tt1234567", "tv", "Series", markedAtEpochMs = 80L)
        val movie = marker.copy(type = "movie", name = "Film")
        val episode = marker.copy(id = "other", season = 1, episode = 2)
        val watched = WatchedUiState(items = listOf(marker, movie, episode))
        val history = watched.titleHistory()
        val sections = listOf(LibrarySection("series", "Series", listOf(saved))).withCompletedHistory(history)
        assertEquals(listOf(saved.id, movie.id), sections.flatMap { it.items }.map { it.id })
        assertEquals(marker, saved.watchedRecord(history))
        assertEquals(true, watchedItemKey("series", saved.id) in watched.nativeWatchedKeys(listOf(saved), history))
        assertEquals(movie.markedAtEpochMs, sections.last().items.single().savedAtEpochMs)
    }

    @Test
    fun `Watching order preserves the real saved date and reverses for oldest first`() {
        val saved = title("saved").copy(savedAtEpochMs = 9000L)
        val watching = listOf(progress("unsaved"), progress("saved")).associateBy(ContinueWatchingItem::libraryKey)
        val sections = buildNativeLibrarySections(listOf(LibrarySection("movie", "Movies", listOf(saved))),
            NativeLibraryTab.WATCHING, watching) { false }
        val items = sections.single().items
        assertEquals(listOf(0L, 9000L), items.map { it.savedAtEpochMs })
        assertEquals(listOf("saved", "unsaved"),
            sortLibraryItems(items, LibrarySortOption.ADDED_ASC, LibrarySourceMode.LOCAL).map { it.id })
    }

    @Test
    fun `selected facets stay visible while metadata is missing`() {
        val view = buildLibraryVerticalProjection(
            listOf(LibrarySection("movie", "Movies", listOf(title("film")))),
            LibrarySourceMode.LOCAL, null, null, LibrarySortOption.ADDED_DESC,
            selectedGenre = "Drama", selectedYear = "2020", keepUnavailableFilters = true,
        )
        assertEquals(emptyList(), view.entries)
        assertEquals(listOf(LibraryFilterOption("Drama", 0)), view.availableGenres)
        assertEquals(listOf(LibraryFilterOption("2020", 0)), view.availableYears)
    }

    @Test
    fun `saved aliases keep one status through restore watch and unwatch`() {
        val held = title("tmdb:42", NativeLibraryStatus.ON_HOLD).copy(imdbId = "tt123")
        val other = title("tt123")
        val differentType = other.copy(type = "series")
        val saved = listOf(held, other, differentType)
        for (order in listOf(saved, saved.reversed())) {
            val view = LibraryUiState(items = order).nativeTitleProjection()
            val movie = view.items.single { it.type == "movie" }
            assertEquals(held.id, movie.id)
            assertEquals(2, view.items.size)
            val continuing = mapOf(nativeLibraryKey(movie.type, movie.id) to progress(other.id))
            fun rows(watched: Boolean) = buildNativeLibraryRows(view.sections, continuing, emptyMap()) {
                watched && it.type == "movie"
            }.associate { it.type to it.items.map(LibraryItem::id) }
            assertEquals(listOf(held.id), rows(false)[NativeLibraryTab.ON_HOLD.rowKey])
            assertEquals(null, rows(false)[NativeLibraryTab.WATCHING.rowKey])
            assertEquals(listOf(held.id), rows(true)[NativeLibraryTab.COMPLETED.rowKey])
            assertEquals(null, rows(true)[NativeLibraryTab.ON_HOLD.rowKey])
            val ids = movie.identityKeys().map { it.substringAfter(':') }.toSet()
            assertEquals(true, matchesMovieProgress("tt123", "film", ids, setOf("movie", "film")))
            assertEquals(false, matchesMovieProgress("tt123", "series", ids, setOf("movie", "film")))
            assertEquals(false, matchesMovieProgress("tt999", "movie", ids, setOf("movie", "film")))
        }
    }

    private fun title(id: String, status: NativeLibraryStatus? = null) =
        LibraryItem(id = id, type = "movie", name = id, savedAtEpochMs = 1L, nativeStatus = status)

    private fun progress(id: String) = ContinueWatchingItem(
        parentMetaId = id,
        parentMetaType = "movie",
        videoId = id,
        title = id,
        subtitle = "",
        imageUrl = null,
        resumePositionMs = 20L,
        durationMs = 100L,
        progressFraction = 0.2f,
    )
}
