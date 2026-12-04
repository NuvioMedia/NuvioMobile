package com.nuvio.app.features.calendar

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.nuvio.app.core.i18n.localizedSeasonEpisodeCode
import com.nuvio.app.core.time.EpisodeReleaseDatePlatform
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.home.components.ContinueWatchingNewSeasonBadgeColor
import com.nuvio.app.features.home.components.ContinueWatchingPremiereBadgeColor
import com.nuvio.app.features.watchprogress.computeAirDateBadgeText
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.calendar_aired
import nuvio.composeapp.generated.resources.calendar_premiere
import nuvio.composeapp.generated.resources.calendar_upcoming
import nuvio.composeapp.generated.resources.cw_new_season
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun CalendarEpisodeRow(
    entry: CalendarEntry,
    todayIso: String,
    blurUnwatched: Boolean,
    useEpisodeThumbnails: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    thumbnailWidth: Dp = 128.dp,
) {
    val colors = MaterialTheme.nuvio.colors
    val thumbnail = entry.episode.thumbnail
    val image = if (useEpisodeThumbnails) {
        thumbnail ?: entry.background ?: entry.poster
    } else {
        entry.background ?: entry.poster ?: thumbnail
    }
    val blurThumbnail = blurUnwatched &&
        thumbnail != null &&
        image == thumbnail &&
        thumbnail != entry.background &&
        thumbnail != entry.poster
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .width(thumbnailWidth)
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(10.dp))
                .background(colors.surfaceCard),
        ) {
            if (image != null) {
                AsyncImage(
                    model = image,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .then(if (blurThumbnail) Modifier.blur(18.dp) else Modifier),
                )
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = entry.name,
                style = MaterialTheme.typography.titleMedium,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = episodeLine(entry),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            EpisodeStatus(entry, todayIso)
        }
    }
}

@Composable
private fun EpisodeStatus(entry: CalendarEntry, todayIso: String) {
    val colors = MaterialTheme.nuvio.colors
    val hasAired = entry.releasedAt <= EpisodeReleaseDatePlatform.nowEpochMs()
    val (text, background, content) = when {
        entry.episode.episode == 1 && entry.episode.season == 1 -> Triple(
            stringResource(Res.string.calendar_premiere),
            ContinueWatchingPremiereBadgeColor,
            Color.White,
        )
        entry.episode.episode == 1 -> Triple(
            if (hasAired) {
                stringResource(Res.string.cw_new_season)
            } else {
                computeAirDateBadgeText(entry.episode.released, todayIso) ?: stringResource(Res.string.calendar_upcoming)
            },
            ContinueWatchingNewSeasonBadgeColor,
            Color.White,
        )
        !hasAired -> Triple(
            computeAirDateBadgeText(entry.episode.released, todayIso) ?: stringResource(Res.string.calendar_upcoming),
            colors.surfaceCard,
            colors.textPrimary,
        )
        else -> Triple(stringResource(Res.string.calendar_aired), Color.Transparent, colors.textMuted)
    }
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = content,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(background)
            .padding(horizontal = if (background == Color.Transparent) 0.dp else 6.dp, vertical = 2.dp),
    )
}

private fun episodeLine(entry: CalendarEntry): String {
    val code = localizedSeasonEpisodeCode(entry.episode.season, entry.episode.episode).orEmpty()
    val title = entry.episode.title
    return if (title.isNullOrBlank()) code else "$code · $title"
}
