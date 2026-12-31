package com.nuvio.app.features.library

import androidx.compose.runtime.compositionLocalOf

fun interface LibraryMembershipLookup {
    fun contains(itemId: String, itemType: String): Boolean

    companion object {
        val NONE = LibraryMembershipLookup { _, _ -> false }
    }
}

val LocalLibraryMembershipLookup = compositionLocalOf { LibraryMembershipLookup.NONE }
