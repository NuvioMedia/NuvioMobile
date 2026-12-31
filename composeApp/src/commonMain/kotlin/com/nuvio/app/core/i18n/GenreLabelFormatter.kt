package com.nuvio.app.core.i18n

import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.genre_action
import nuvio.composeapp.generated.resources.genre_action_adventure
import nuvio.composeapp.generated.resources.genre_adventure
import nuvio.composeapp.generated.resources.genre_animation
import nuvio.composeapp.generated.resources.genre_anime
import nuvio.composeapp.generated.resources.genre_biography
import nuvio.composeapp.generated.resources.genre_children
import nuvio.composeapp.generated.resources.genre_comedy
import nuvio.composeapp.generated.resources.genre_crime
import nuvio.composeapp.generated.resources.genre_documentary
import nuvio.composeapp.generated.resources.genre_donghua
import nuvio.composeapp.generated.resources.genre_drama
import nuvio.composeapp.generated.resources.genre_family
import nuvio.composeapp.generated.resources.genre_fantasy
import nuvio.composeapp.generated.resources.genre_game_show
import nuvio.composeapp.generated.resources.genre_history
import nuvio.composeapp.generated.resources.genre_holiday
import nuvio.composeapp.generated.resources.genre_home_and_garden
import nuvio.composeapp.generated.resources.genre_horror
import nuvio.composeapp.generated.resources.genre_kids
import nuvio.composeapp.generated.resources.genre_mini_series
import nuvio.composeapp.generated.resources.genre_music
import nuvio.composeapp.generated.resources.genre_musical
import nuvio.composeapp.generated.resources.genre_mystery
import nuvio.composeapp.generated.resources.genre_news
import nuvio.composeapp.generated.resources.genre_none
import nuvio.composeapp.generated.resources.genre_reality
import nuvio.composeapp.generated.resources.genre_romance
import nuvio.composeapp.generated.resources.genre_sci_fi_fantasy
import nuvio.composeapp.generated.resources.genre_science_fiction
import nuvio.composeapp.generated.resources.genre_short
import nuvio.composeapp.generated.resources.genre_soap
import nuvio.composeapp.generated.resources.genre_special_interest
import nuvio.composeapp.generated.resources.genre_sporting_event
import nuvio.composeapp.generated.resources.genre_superhero
import nuvio.composeapp.generated.resources.genre_suspense
import nuvio.composeapp.generated.resources.genre_talk
import nuvio.composeapp.generated.resources.genre_thriller
import nuvio.composeapp.generated.resources.genre_tv_movie
import nuvio.composeapp.generated.resources.genre_war
import nuvio.composeapp.generated.resources.genre_war_politics
import nuvio.composeapp.generated.resources.genre_western
import org.jetbrains.compose.resources.getString

/**
 * Same idea as NuvioTV `localizedGenreLabel`: metadata providers report genre names in
 * English (TMDB, Trakt, catalog add-ons), so the labels are mapped to the localized
 * resources while the original string stays the key that is sent to add-ons.
 */
fun localizedGenreLabel(genre: String): String {
    // Normalize Trakt-style slugs (science-fiction -> science fiction) without inventing
    // non-existent genres. Hyphen collapse must keep '&' genres matchable: TMDB
    // "sci-fi & fantasy" becomes "sci fi & fantasy".
    val key = genre.trim().lowercase().replace("-", " ")
    return when (key) {
        "action" -> resourceString("Action") { getString(Res.string.genre_action) }
        "adventure" -> resourceString("Adventure") { getString(Res.string.genre_adventure) }
        "animation" -> resourceString("Animation") { getString(Res.string.genre_animation) }
        "comedy" -> resourceString("Comedy") { getString(Res.string.genre_comedy) }
        "crime" -> resourceString("Crime") { getString(Res.string.genre_crime) }
        "documentary" -> resourceString("Documentary") { getString(Res.string.genre_documentary) }
        "drama" -> resourceString("Drama") { getString(Res.string.genre_drama) }
        "family" -> resourceString("Family") { getString(Res.string.genre_family) }
        "fantasy" -> resourceString("Fantasy") { getString(Res.string.genre_fantasy) }
        "history" -> resourceString("History") { getString(Res.string.genre_history) }
        "horror" -> resourceString("Horror") { getString(Res.string.genre_horror) }
        "music" -> resourceString("Music") { getString(Res.string.genre_music) }
        "mystery" -> resourceString("Mystery") { getString(Res.string.genre_mystery) }
        "romance" -> resourceString("Romance") { getString(Res.string.genre_romance) }
        "science fiction" -> resourceString("Science Fiction") { getString(Res.string.genre_science_fiction) }
        "tv movie" -> resourceString("TV Movie") { getString(Res.string.genre_tv_movie) }
        "thriller" -> resourceString("Thriller") { getString(Res.string.genre_thriller) }
        "war" -> resourceString("War") { getString(Res.string.genre_war) }
        "western" -> resourceString("Western") { getString(Res.string.genre_western) }
        // Trakt-only genres (from the Trakt get-genres movie + show lists)
        "anime" -> resourceString("Anime") { getString(Res.string.genre_anime) }
        "biography" -> resourceString("Biography") { getString(Res.string.genre_biography) }
        "children" -> resourceString("Children") { getString(Res.string.genre_children) }
        "donghua" -> resourceString("Donghua") { getString(Res.string.genre_donghua) }
        "game show" -> resourceString("Game Show") { getString(Res.string.genre_game_show) }
        "holiday" -> resourceString("Holiday") { getString(Res.string.genre_holiday) }
        "home and garden" -> resourceString("Home and Garden") { getString(Res.string.genre_home_and_garden) }
        "mini series" -> resourceString("Mini Series") { getString(Res.string.genre_mini_series) }
        "musical" -> resourceString("Musical") { getString(Res.string.genre_musical) }
        "none" -> resourceString("None") { getString(Res.string.genre_none) }
        "short" -> resourceString("Short") { getString(Res.string.genre_short) }
        "special interest" -> resourceString("Special Interest") { getString(Res.string.genre_special_interest) }
        "sporting event" -> resourceString("Sporting Event") { getString(Res.string.genre_sporting_event) }
        "superhero" -> resourceString("Superhero") { getString(Res.string.genre_superhero) }
        "suspense" -> resourceString("Suspense") { getString(Res.string.genre_suspense) }
        "talk show" -> resourceString("Talk Show") { getString(Res.string.genre_talk) }
        // TMDB combined genres (already used by the app; keep after hyphen normalize)
        "action & adventure" -> resourceString("Action & Adventure") { getString(Res.string.genre_action_adventure) }
        "kids" -> resourceString("Kids") { getString(Res.string.genre_kids) }
        "news" -> resourceString("News") { getString(Res.string.genre_news) }
        "reality" -> resourceString("Reality") { getString(Res.string.genre_reality) }
        "sci fi & fantasy" -> resourceString("Sci-Fi & Fantasy") { getString(Res.string.genre_sci_fi_fantasy) }
        "soap" -> resourceString("Soap") { getString(Res.string.genre_soap) }
        "talk" -> resourceString("Talk") { getString(Res.string.genre_talk) }
        "war & politics" -> resourceString("War & Politics") { getString(Res.string.genre_war_politics) }
        else -> genre
    }
}
