package com.nuvio.app.features.streams

internal actual fun compileBadgeRegex(pattern: String): BadgeRegex? = kotlinBadgeRegex(pattern)
