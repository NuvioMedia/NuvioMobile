package com.nuvio.app.features.player

import platform.Foundation.NSLocale
import platform.Foundation.NSNumberFormatter

internal actual fun decimalSeparatorFor(languageTag: String): Char {
    val formatter = NSNumberFormatter()
    formatter.locale = NSLocale(localeIdentifier = languageTag.replace('-', '_'))
    return formatter.decimalSeparator.firstOrNull() ?: '.'
}
