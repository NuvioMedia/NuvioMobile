package com.nuvio.app.features.search

/**
 * Normalizes titles for search matching, deduplication, and ranking:
 * lower-cases Latin text, strips Arabic diacritics and tatweel, unifies alef/hamza/yaa/taa-marbuta
 * variants, and collapses punctuation into single spaces.
 */
internal fun normalizeTitle(text: String): String = buildString {
    text.lowercase().forEach { c ->
        when (c) {
            in '\u064B'..'\u065F', '\u0670', '\u0640', in '\u0610'..'\u061A', in '\u06D6'..'\u06ED' -> Unit
            'أ', 'إ', 'آ', 'ٱ' -> append('ا')
            'ى', 'ئ' -> append('ي')
            'ة' -> append('ه')
            'ؤ' -> append('و')
            else -> append(if (c.isLetterOrDigit()) c else ' ')
        }
    }
}.split(' ').filter { it.isNotBlank() }.joinToString(" ")
