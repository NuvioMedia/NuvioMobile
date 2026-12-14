package com.nuvio.app.features.streams

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.autoreleasepool
import platform.Foundation.NSMakeRange
import platform.Foundation.NSRegularExpression
import platform.Foundation.firstMatchInString

/**
 * Kotlin/Native's [Regex] is a pure Kotlin engine: one stream list checked against a large badge
 * pack took it over a minute. NSRegularExpression (ICU) gives the same matches many times faster,
 * and a pattern it rejects still compiles with [Regex].
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal actual fun compileBadgeRegex(pattern: String): BadgeRegex? {
    val regex = NSRegularExpression.regularExpressionWithPattern(pattern, options = 0u, error = null)
        ?: return kotlinBadgeRegex(pattern)
    return BadgeRegex { input ->
        // Badges are matched on background threads, which drain no autorelease pool of their own.
        autoreleasepool {
            regex.firstMatchInString(input, options = 0u, range = NSMakeRange(0u, input.length.toULong())) != null
        }
    }
}
