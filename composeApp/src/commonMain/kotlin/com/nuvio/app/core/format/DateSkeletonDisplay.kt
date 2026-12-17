package com.nuvio.app.core.format

internal expect fun formatDateSkeleton(isoDate: String, localeTag: String, skeleton: String): String

internal expect fun firstDayOfWeek(): Int
