package com.nuvio.app.core.diagnostics

import kotlinx.coroutines.flow.StateFlow

expect object DebugLogCapture {
    val isSupported: Boolean
    val entries: StateFlow<List<String>>

    fun initialize()
    fun clear()
}

internal fun redactDiagnosticLogText(value: String): String {
    val withoutBearerTokens = value.replace(
        Regex("(?i)\\bBearer\\s+[^\\s,;]+"),
        "Bearer [REDACTED]",
    )
    return withoutBearerTokens.replace(
        Regex(
            """(?i)("?(?:authorization|api[_-]?key|access[_-]?token|refresh[_-]?token|auth[_-]?token|password|secret|client[_-]?secret)"?\s*[:=]\s*)("[^"]*"|[^\s,;]+)""",
        ),
        "$1[REDACTED]",
    )
}
