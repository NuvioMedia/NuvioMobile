package com.nuvio.app.features.player

import java.text.DecimalFormatSymbols
import java.util.Locale

internal actual fun decimalSeparatorFor(languageTag: String): Char =
    DecimalFormatSymbols.getInstance(Locale.forLanguageTag(languageTag)).decimalSeparator
