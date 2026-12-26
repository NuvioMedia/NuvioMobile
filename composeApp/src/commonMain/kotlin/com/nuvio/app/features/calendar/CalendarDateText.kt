package com.nuvio.app.features.calendar

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalLocale
import com.nuvio.app.core.format.formatDateSkeleton
import com.nuvio.app.core.time.isoDateFromEpochDay
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.calendar_today
import nuvio.composeapp.generated.resources.calendar_tomorrow
import nuvio.composeapp.generated.resources.calendar_yesterday
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun rememberDateText(epochDay: Long, skeleton: String): String {
    val localeTag = LocalLocale.current.toLanguageTag()
    return remember(epochDay, skeleton, localeTag) {
        formatDateSkeleton(isoDateFromEpochDay(epochDay), localeTag, skeleton)
    }
}

@Composable
internal fun relativeDayLabel(epochDay: Long, today: Long): String? = when (epochDay - today) {
    0L -> stringResource(Res.string.calendar_today)
    1L -> stringResource(Res.string.calendar_tomorrow)
    -1L -> stringResource(Res.string.calendar_yesterday)
    else -> null
}
