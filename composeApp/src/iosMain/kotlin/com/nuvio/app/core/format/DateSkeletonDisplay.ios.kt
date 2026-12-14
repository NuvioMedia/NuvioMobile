package com.nuvio.app.core.format

import com.nuvio.app.core.time.parseEpisodeReleaseEpochMs
import platform.Foundation.NSCalendar
import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSLocale
import platform.Foundation.NSTimeZone
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.timeZoneForSecondsFromGMT

internal actual fun formatDateSkeleton(isoDate: String, localeTag: String, skeleton: String): String {
    val epochMs = parseEpisodeReleaseEpochMs(isoDate) ?: return isoDate
    val date = NSDate.dateWithTimeIntervalSince1970(epochMs / 1_000.0)
    return NSDateFormatter().apply {
        locale = NSLocale(localeIdentifier = localeTag)
        timeZone = NSTimeZone.timeZoneForSecondsFromGMT(0)
        setLocalizedDateFormatFromTemplate(skeleton)
    }.stringFromDate(date)
}

internal actual fun firstDayOfWeek(): Int {
    val weekday = NSCalendar.currentCalendar.firstWeekday.toInt()
    return if (weekday == 1) 7 else weekday - 1
}
