package com.nuvio.app.core.time

import kotlin.test.Test
import kotlin.test.assertEquals

class IsoDateFormatTest {

    @Test
    fun epochDaysRoundTripThroughIsoDates() {
        listOf("1970-01-01", "1969-12-31", "2000-02-29", "2024-12-31", "2026-03-01", "2100-02-28").forEach { date ->
            assertEquals(date, isoDateFromEpochDay(isoEpochDay(date)))
        }
    }

    @Test
    fun utcTimestampsIncludeMilliseconds() {
        assertEquals("1970-01-01T00:00:00.000Z", isoUtcTimestamp(0))
        assertEquals("2026-11-30T12:34:56.789Z", isoUtcTimestamp(parseZonedIsoDateTimeToEpochMs("2026-11-30T12:34:56.789Z")!!))
        assertEquals("1969-12-31T23:59:59.999Z", isoUtcTimestamp(-1))
    }
}
