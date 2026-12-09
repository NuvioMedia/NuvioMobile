package com.nuvio.app.core.diagnostics

import co.touchlab.kermit.LogWriter
import co.touchlab.kermit.Logger
import co.touchlab.kermit.Severity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

private const val MaxLogEntries = 300
private const val MaxMessageLength = 1_500

actual object DebugLogCapture {
    actual val isSupported: Boolean = true

    private val lock = Any()
    private val mutableEntries = MutableStateFlow<List<String>>(emptyList())
    actual val entries: StateFlow<List<String>> = mutableEntries.asStateFlow()
    private var initialized = false

    actual fun initialize() {
        synchronized(lock) {
            if (initialized) return
            initialized = true
            Logger.addLogWriter(DebugLogWriter)
        }
    }

    actual fun clear() {
        synchronized(lock) {
            mutableEntries.value = emptyList()
        }
    }

    private object DebugLogWriter : LogWriter() {
        override fun log(severity: Severity, message: String, tag: String, throwable: Throwable?) {
            if (severity < Severity.Debug) return

            val safeMessage = redactDiagnosticLogText(message)
                .replace('\n', ' ')
                .take(MaxMessageLength)
            val safeTag = redactDiagnosticLogText(tag).take(100)
            val exceptionName = throwable?.let { " (${it::class.simpleName})" }.orEmpty()
            val entry = "${System.currentTimeMillis()} ${severity.name} [$safeTag] $safeMessage$exceptionName"

            synchronized(lock) {
                mutableEntries.value = (mutableEntries.value + entry).takeLast(MaxLogEntries)
            }
        }
    }
}
