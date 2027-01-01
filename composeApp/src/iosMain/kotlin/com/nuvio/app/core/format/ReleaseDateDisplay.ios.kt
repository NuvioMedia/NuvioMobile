package com.nuvio.app.core.format

import com.nuvio.app.core.time.parseEpisodeReleaseEpochMs
import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSLocale
import platform.Foundation.NSTimeZone
import platform.Foundation.currentLocale
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.localeIdentifier
import platform.Foundation.timeZoneForSecondsFromGMT

internal actual fun currentLocaleTag(): String =
    NSLocale.currentLocale.localeIdentifier.replace('_', '-')

internal actual fun formatCalendarDate(
    isoDate: String,
    localeTag: String,
    includeYear: Boolean,
    abbreviatedMonth: Boolean,
): String {
    val epochMs = parseEpisodeReleaseEpochMs(isoDate) ?: return isoDate
    val date = NSDate.dateWithTimeIntervalSince1970(epochMs / 1_000.0)
    return NSDateFormatter().apply {
        locale = NSLocale(localeIdentifier = localeTag)
        timeZone = NSTimeZone.timeZoneForSecondsFromGMT(0)
        setLocalizedDateFormatFromTemplate(calendarDateSkeleton(includeYear, abbreviatedMonth))
    }.stringFromDate(date)
}
