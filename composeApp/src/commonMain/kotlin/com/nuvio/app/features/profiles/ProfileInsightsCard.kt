package com.nuvio.app.features.profiles

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.weight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.NuvioSurfaceCard
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.profile_insights_genres_empty
import nuvio.composeapp.generated.resources.profile_insights_saved
import nuvio.composeapp.generated.resources.profile_insights_title
import nuvio.composeapp.generated.resources.profile_insights_taste_dna
import nuvio.composeapp.generated.resources.profile_insights_upcoming
import nuvio.composeapp.generated.resources.profile_insights_watched
import nuvio.composeapp.generated.resources.profile_insights_watching
import nuvio.composeapp.generated.resources.profile_insights_watch_time
import nuvio.composeapp.generated.resources.profile_insights_watch_time_format
import nuvio.composeapp.generated.resources.profile_insights_watch_time_note
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun ProfileInsightsCard(
    insights: ProfileInsights,
    modifier: Modifier = Modifier,
) {
    NuvioSurfaceCard(modifier = modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(
                text = stringResource(Res.string.profile_insights_title),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                InsightMetric(
                    label = stringResource(Res.string.profile_insights_watching),
                    value = insights.watchingCount?.toString() ?: "—",
                    modifier = Modifier.weight(1f),
                )
                InsightMetric(
                    label = stringResource(Res.string.profile_insights_saved),
                    value = insights.savedCount?.toString() ?: "—",
                    modifier = Modifier.weight(1f),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                InsightMetric(
                    label = stringResource(Res.string.profile_insights_upcoming),
                    value = insights.upcomingCount?.toString() ?: "—",
                    modifier = Modifier.weight(1f),
                )
                InsightMetric(
                    label = stringResource(Res.string.profile_insights_watched),
                    value = insights.watchedCount?.toString() ?: "—",
                    modifier = Modifier.weight(1f),
                )
            }
            val watchTime = insights.watchTimeMs?.let { milliseconds ->
                val hours = milliseconds / 3_600_000L
                val minutes = (milliseconds % 3_600_000L) / 60_000L
                stringResource(Res.string.profile_insights_watch_time_format, hours, minutes)
            } ?: "—"
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                InsightMetric(
                    label = stringResource(Res.string.profile_insights_watch_time),
                    value = watchTime,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = stringResource(Res.string.profile_insights_watch_time_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = stringResource(Res.string.profile_insights_taste_dna),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (insights.genres.isEmpty()) {
                    Text(
                        text = stringResource(Res.string.profile_insights_genres_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    insights.genres.forEach { genre ->
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = genre.genre,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = genre.titleCount.toString(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(50))
                                    .background(MaterialTheme.colorScheme.surfaceVariant),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(genre.share.coerceIn(0f, 1f))
                                        .height(6.dp)
                                        .clip(RoundedCornerShape(50))
                                        .background(MaterialTheme.colorScheme.primary),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InsightMetric(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
