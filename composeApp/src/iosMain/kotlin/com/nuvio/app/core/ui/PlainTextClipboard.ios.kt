@file:OptIn(ExperimentalComposeUiApi::class)

package com.nuvio.app.core.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.ClipEntry

internal actual fun plainTextClipEntry(text: String): ClipEntry =
    ClipEntry.withPlainText(text)

internal actual suspend fun ClipEntry.readPlainText(): String? = getPlainText()
