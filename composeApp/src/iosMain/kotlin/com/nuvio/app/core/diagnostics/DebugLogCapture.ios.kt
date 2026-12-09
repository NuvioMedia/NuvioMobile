package com.nuvio.app.core.diagnostics

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

actual object DebugLogCapture {
    actual val isSupported: Boolean = false
    private val mutableEntries = MutableStateFlow(emptyList<String>())
    actual val entries: StateFlow<List<String>> = mutableEntries.asStateFlow()

    actual fun initialize() = Unit
    actual fun clear() = Unit
}
