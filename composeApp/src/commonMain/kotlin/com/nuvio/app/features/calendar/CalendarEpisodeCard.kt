package com.nuvio.app.features.calendar

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.i18n.localizedSeasonEpisodeCode
import com.nuvio.app.core.ui.NuvioCardDepthSurface
import com.nuvio.app.core.ui.PosterLandscapeAspectRatio
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.nuvioCardDepth
import com.nuvio.app.core.ui.posterCardClickable
import com.nuvio.app.core.ui.rememberPosterCardStyleUiState
import com.nuvio.app.features.home.components.continueWatchingLandscapeCardWidth

@Composable
internal fun CalendarEpisodeCard(
    entry: CalendarEntry,
    todayIso: String,
    blurUnwatched: Boolean,
    useEpisodeThumbnails: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.nuvio.colors
    val cardStyle = rememberPosterCardStyleUiState()
    val radius = cardStyle.cornerRadiusDp.dp
    val shape = RoundedCornerShape(radius)
    val artwork = entry.artworkUrl(useEpisodeThumbnails)
    Box(
        modifier = modifier
            .width(continueWatchingLandscapeCardWidth(cardStyle.widthDp))
            .aspectRatio(PosterLandscapeAspectRatio)
            .clip(shape)
            .background(colors.surfaceCard)
            .nuvioCardDepth(shape = shape, surface = NuvioCardDepthSurface.EpisodeCards)
            .posterCardClickable(
                onClick = onClick,
                onLongClick = null,
                zoomImageUrl = artwork,
                zoomCornerRadius = radius,
            ),
    ) {
        EntryArtwork(
            url = artwork,
            blur = entry.blursArtwork(artwork, blurUnwatched),
            modifier = Modifier.fillMaxSize(),
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0.45f to Color.Transparent,
                        0.78f to colors.background.copy(alpha = 0.7f),
                        1f to colors.background.copy(alpha = 0.95f),
                    ),
                ),
        )
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            localizedSeasonEpisodeCode(entry.episode.season, entry.episode.episode)?.let { code ->
                Text(
                    text = code,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                    maxLines = 1,
                )
            }
            Text(
                text = entry.name,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            entry.episode.title?.takeIf { it.isNotBlank() }?.let { title ->
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        EpisodeStatus(
            entry = entry,
            todayIso = todayIso,
            showAired = false,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(7.dp),
        )
    }
}
