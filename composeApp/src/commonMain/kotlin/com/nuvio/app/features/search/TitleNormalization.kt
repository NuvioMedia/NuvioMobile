package com.nuvio.app.features.search

/** Lower-case, no Arabic diacritics, unified alef/yaa/taa-marbuta, punctuation as spaces. */
internal fun normalizeTitle(text: String): String = buildString {
    text.lowercase().forEach { c ->
        when (c) {
            in 'ً'..'ٟ', 'ٰ', 'ـ' -> Unit
            'أ', 'إ', 'آ', 'ٱ' -> append('ا')
            'ى' -> append('ي')
            'ة' -> append('ه')
            'ؤ' -> append('و')
            'ئ' -> append('ي')
            else -> append(if (c.isLetterOrDigit()) c else ' ')
        }
    }
}.split(' ').filter { it.isNotBlank() }.joinToString(" ")
