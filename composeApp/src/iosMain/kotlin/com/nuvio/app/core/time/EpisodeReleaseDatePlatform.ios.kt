package com.nuvio.app.core.time

import platform.Foundation.NSCalendar
import platform.Foundation.NSCalendarIdentifierGregorian
import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSLocale
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.timeIntervalSince1970

// Without a fixed locale the device's calendar and digits are used, such as the Buddhist year 2569.
internal fun isoDateFormatter(pattern: String): NSDateFormatter = NSDateFormatter().apply {
    locale = NSLocale(localeIdentifier = "en_US_POSIX")
    calendar = NSCalendar(calendarIdentifier = NSCalendarIdentifierGregorian)
    dateFormat = pattern
}

internal actual object EpisodeReleaseDatePlatform {
    actual fun nowEpochMs(): Long = (NSDate().timeIntervalSince1970 * 1_000.0).toLong()

    actual fun localIsoDateAtEpochMs(epochMs: Long): String? {
        return isoDateFormatter("yyyy-MM-dd").stringFromDate(
            NSDate.dateWithTimeIntervalSince1970(epochMs.toDouble() / 1_000.0),
        )
    }

    actual fun localDateTimeToEpochMs(normalizedIsoDateTime: String): Long? {
        return isoDateFormatter("yyyy-MM-dd'T'HH:mm:ss.SSS").dateFromString(normalizedIsoDateTime)
            ?.timeIntervalSince1970
            ?.times(1_000.0)
            ?.toLong()
    }
}
