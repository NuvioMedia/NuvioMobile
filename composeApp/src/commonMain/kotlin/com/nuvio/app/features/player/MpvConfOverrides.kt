package com.nuvio.app.features.player

data class MpvConfOption(val name: String, val value: String)

fun parseMpvConfOverrides(conf: String): List<MpvConfOption> = buildList {
    conf.lineSequence().forEach { rawLine ->
        val line = rawLine.trim()
        if (line.isEmpty() || line.startsWith('#')) return@forEach
        val entry = line.removePrefix("--")
        val separator = entry.indexOfFirst { it == '=' || it.isWhitespace() }
        val rawName = if (separator < 0) entry else entry.substring(0, separator)
        if (rawName.isBlank()) return@forEach

        var name = rawName
        var value = if (separator < 0) {
            "yes"
        } else {
            entry.substring(separator + 1).trim().removeSurrounding("\"").removeSurrounding("'")
        }
        if (name.startsWith("no-")) {
            name = name.removePrefix("no-")
            value = "no"
        }
        if (name.isNotBlank() && value.isNotBlank()) add(MpvConfOption(name, value))
    }
}
