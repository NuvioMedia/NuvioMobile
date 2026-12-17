package com.nuvio.app.features.home.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nuvio.app.core.format.formatReleaseDateForDisplay
import com.nuvio.app.core.i18n.localizedMediaStatusLabel
import com.nuvio.app.features.details.components.ImdbRatingSourceLabel
import com.nuvio.app.features.details.components.ImdbYellow
import com.nuvio.app.features.details.components.RatingsRow
import com.nuvio.app.features.details.components.formatOneDecimal
import com.nuvio.app.features.details.formatRuntimeForDisplay
import com.nuvio.app.features.home.MetaPreview
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.hero_type_movie
import nuvio.composeapp.generated.resources.hero_type_series
import org.jetbrains.compose.resources.stringResource

private const val HERO_RATINGS_LIMIT = 3

@Composable
internal fun HeroMediaTypePill(
    item: MetaPreview,
    modifier: Modifier = Modifier,
) {
    val type = item.type.trim().lowercase()
    val typeLabel = when (type) {
        "movie" -> stringResource(Res.string.hero_type_movie)
        "series", "tv" -> stringResource(Res.string.hero_type_series)
        else -> item.type.replaceFirstChar(Char::uppercase)
    }
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.14f),
        border = BorderStroke(
            width = 0.8.dp,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.28f),
        ),
    ) {
        Text(
            text = typeLabel,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.94f),
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.2.sp,
            maxLines = 1,
        )
    }
}

@Composable
internal fun HomeHeroMetaRows(
    item: MetaPreview,
    isTablet: Boolean,
    showImdbRating: Boolean,
    showMdbListRatings: Boolean,
    showMediaType: Boolean = true,
) {
    val type = item.type.trim().lowercase()
    val isSeries = type == "series" || type == "tv"
    val typeLabel = when (type) {
        "movie" -> stringResource(Res.string.hero_type_movie)
        "series", "tv" -> stringResource(Res.string.hero_type_series)
        else -> item.type.replaceFirstChar(Char::uppercase)
    }
    val genre = item.genres.firstOrNull()?.takeIf { it.isNotBlank() }
    val runtime = formatRuntimeForDisplay(item.runtime)?.takeIf { it.isNotBlank() }
    val release = item.releaseInfo?.takeIf { it.isNotBlank() }?.let(::formatReleaseDateForDisplay)
    val ageRating = item.ageRating?.trim()?.takeIf { it.isNotBlank() }
    val status = item.status?.trim()?.takeIf { it.isNotBlank() }
        ?.let { localizedMediaStatusLabel(it, isSeries).uppercase() }
    val badges = listOfNotNull(ageRating, status)
    val language = item.language?.trim()?.takeIf { it.isNotBlank() }?.uppercase()
    val ratings = if (showMdbListRatings) item.externalRatings else emptyList()
    val imdbRating = item.imdbRating?.trim()
        ?.takeIf { showImdbRating && ratings.isEmpty() }
        ?.toDoubleOrNull()
        ?.takeIf { it > 0.0 }
        ?.let(::formatOneDecimal)
    val primaryImdbRating = imdbRating?.takeIf { !isSeries && badges.isEmpty() }
    val secondaryImdbRating = imdbRating?.takeIf { primaryImdbRating == null }
    val horizontalAlignment = if (isTablet) Alignment.Start else Alignment.CenterHorizontally
    val rowArrangement = Arrangement.spacedBy(8.dp, horizontalAlignment)

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = horizontalAlignment,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = rowArrangement,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            var needsPrimaryDot = false
            if (showMediaType) {
                HeroMetaText(text = typeLabel)
                needsPrimaryDot = true
            }
            genre?.let {
                if (needsPrimaryDot) HeroMetaDot()
                HeroMetaText(text = it, modifier = Modifier.weight(1f, fill = false))
                needsPrimaryDot = true
            }
            runtime?.let {
                if (needsPrimaryDot) HeroMetaDot()
                HeroMetaText(text = it)
                needsPrimaryDot = true
            }
            release?.let {
                if (needsPrimaryDot) HeroMetaDot()
                HeroMetaText(text = it)
                needsPrimaryDot = true
            }
            primaryImdbRating?.let {
                if (needsPrimaryDot) HeroMetaDot()
                HeroImdbRating(rating = it)
            }
        }

        if (badges.isNotEmpty() || secondaryImdbRating != null || language != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = rowArrangement,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                var needsDot = false
                ageRating?.let {
                    HeroCompactAgeBadge(ageRating = it)
                    needsDot = true
                }
                status?.let {
                    if (needsDot) HeroMetaDot()
                    HeroMetaText(text = it)
                    needsDot = true
                }
                secondaryImdbRating?.let {
                    if (needsDot) HeroMetaDot()
                    HeroImdbRating(rating = it)
                    needsDot = true
                }
                language?.let {
                    if (needsDot) HeroMetaDot()
                    HeroMetaText(text = it)
                }
            }
        }

        if (ratings.isNotEmpty()) {
            RatingsRow(
                ratings = ratings,
                maxItems = HERO_RATINGS_LIMIT,
            )
        }
    }
}

@Composable
internal fun HeroCompactAgeBadge(ageRating: String) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.12f),
        border = BorderStroke(
            width = 0.8.dp,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.3f),
        ),
    ) {
        Text(
            text = ageRating,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.92f),
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
    }
}

@Composable
private fun HeroImdbRating(rating: String) {
    val textStyle = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
    Row(verticalAlignment = Alignment.CenterVertically) {
        ImdbRatingSourceLabel(storeTextStyle = textStyle)
        Spacer(modifier = Modifier.width(5.dp))
        Text(
            text = rating,
            style = textStyle,
            color = ImdbYellow,
            maxLines = 1,
        )
    }
}

@Composable
private fun HeroMetaText(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        modifier = modifier,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.86f),
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun HeroMetaDot() {
    Box(
        modifier = Modifier
            .size(3.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.onBackground.copy(alpha = 0.45f)),
    )
}
