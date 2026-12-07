package com.nuvio.app.features.calendar

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class CalendarEpisode(
    @SerialName("video_id") val videoId: String,
    val season: Int,
    val episode: Int,
    val title: String? = null,
    val released: String,
    val thumbnail: String? = null,
)

@Serializable
data class CalendarSeries(
    @SerialName("content_id") val contentId: String,
    @SerialName("content_type") val contentType: String,
    val name: String = "",
    val poster: String? = null,
    val background: String? = null,
    val logo: String? = null,
    val episodes: List<CalendarEpisode> = emptyList(),
    @SerialName("fetched_at") val fetchedAt: Long,
    @SerialName("next_refresh_at") val nextRefreshAt: Long,
)

data class CalendarTarget(
    val contentId: String,
    val contentType: String,
    val name: String,
    val poster: String?,
    val background: String?,
    val logo: String?,
)

data class EpisodeSchedule(
    val name: String?,
    val poster: String?,
    val background: String?,
    val logo: String?,
    val episodes: List<CalendarEpisode>,
)

sealed interface EpisodeScheduleResult {
    data class Found(val schedule: EpisodeSchedule) : EpisodeScheduleResult
    data object Failed : EpisodeScheduleResult
}
