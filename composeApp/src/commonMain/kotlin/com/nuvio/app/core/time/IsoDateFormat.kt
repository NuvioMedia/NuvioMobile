package com.nuvio.app.core.time

private const val MillisPerDay = 86_400_000L

internal fun isoDateFromEpochDay(epochDay: Long): String {
    val shifted = epochDay + 719_468L
    val era = (if (shifted >= 0L) shifted else shifted - 146_096L) / 146_097L
    val dayOfEra = shifted - era * 146_097L
    val yearOfEra = (dayOfEra - dayOfEra / 1_460L + dayOfEra / 36_524L - dayOfEra / 146_096L) / 365L
    val dayOfYear = dayOfEra - (365L * yearOfEra + yearOfEra / 4L - yearOfEra / 100L)
    val monthIndex = (5L * dayOfYear + 2L) / 153L
    val day = dayOfYear - (153L * monthIndex + 2L) / 5L + 1L
    val month = if (monthIndex < 10L) monthIndex + 3L else monthIndex - 9L
    val year = yearOfEra + era * 400L + if (month <= 2L) 1L else 0L
    return "${year.padded(4)}-${month.padded(2)}-${day.padded(2)}"
}

internal fun isoUtcTimestamp(epochMs: Long): String {
    val day = epochMs.floorDiv(MillisPerDay)
    val millisOfDay = epochMs - day * MillisPerDay
    val hours = millisOfDay / 3_600_000L
    val minutes = millisOfDay / 60_000L % 60L
    val seconds = millisOfDay / 1_000L % 60L
    val millis = millisOfDay % 1_000L
    return "${isoDateFromEpochDay(day)}T${hours.padded(2)}:${minutes.padded(2)}:${seconds.padded(2)}.${millis.padded(3)}Z"
}

private fun Long.padded(length: Int): String = toString().padStart(length, '0')
