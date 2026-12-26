package com.nuvio.app.features.watchprogress

import com.nuvio.app.core.time.isoDateFormatter
import platform.Foundation.NSDate
import platform.Foundation.timeIntervalSince1970

actual object CurrentDateProvider {
    actual fun todayIsoDate(): String = isoDateFormatter("yyyy-MM-dd").stringFromDate(NSDate())

    actual fun localStartOfDayEpochMs(isoDate: String): Long? {
        return isoDateFormatter("yyyy-MM-dd").dateFromString(isoDate)?.timeIntervalSince1970?.times(1_000.0)?.toLong()
    }
}
