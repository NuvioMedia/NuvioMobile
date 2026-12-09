package com.nuvio.app.features.details

import co.touchlab.kermit.Logger
import com.nuvio.app.features.addons.httpRequestRaw
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

internal object ImdbTapframeApi {
    suspend fun getSeasonRatings(imdbId: String): List<SeriesGraphSeasonRatingsDto> =
        requestSeasonRatings(
            baseUrl = ImdbEpisodeRatingsConfig.IMDB_TAPFRAME_API_BASE_URL,
            showId = imdbId,
        )
}

@Serializable
internal data class SeriesGraphEpisodeRatingDto(
    @SerialName("season_number") val seasonNumber: Int? = null,
    @SerialName("episode_number") val episodeNumber: Int? = null,
    @SerialName("vote_average") val voteAverage: Double? = null,
    val name: String? = null,
    val tconst: String? = null,
    @SerialName("air_date") val airDate: String? = null,
)

@Serializable
internal data class SeriesGraphSeasonRatingsDto(
    val episodes: List<SeriesGraphEpisodeRatingDto>? = null,
)

private val imdbTapframeLog = Logger.withTag("ImdbTapframeApi")
private val imdbRatingsJson = Json { ignoreUnknownKeys = true }

private suspend fun requestSeasonRatings(
    baseUrl: String,
    showId: String,
): List<SeriesGraphSeasonRatingsDto> {
    val resolvedBaseUrl = baseUrl.trim().trimEnd('/')
    if (resolvedBaseUrl.isBlank()) {
        imdbTapframeLog.w { "IMDb episode ratings endpoint is not configured" }
        return emptyList()
    }

    return try {
        val response = httpRequestRaw(
            method = "GET",
            url = "$resolvedBaseUrl/api/shows/$showId/season-ratings",
            headers = mapOf("Accept" to "application/json"),
            body = "",
        )
        if (response.status !in 200..299 || response.body.isBlank()) {
            imdbTapframeLog.w { "Season ratings request failed for $showId (${response.status})" }
            emptyList()
        } else {
            imdbRatingsJson.decodeFromString<List<SeriesGraphSeasonRatingsDto>>(response.body)
        }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        imdbTapframeLog.w(error) { "Season ratings request failed for $showId" }
        emptyList()
    }
}
