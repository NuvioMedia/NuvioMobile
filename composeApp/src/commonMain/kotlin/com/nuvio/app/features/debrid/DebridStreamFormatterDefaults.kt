package com.nuvio.app.features.debrid

object DebridStreamFormatterDefaults {
    /**
     * The default name. "Instant" comes from a debrid service's cache, so built-in Usenet and media
     * server results (`stream.type` usenet or server) show their service alone; any other result
     * shows exactly what [PREVIOUS_NAME_TEMPLATE] did.
     */
    const val NAME_TEMPLATE = "{stream.resolution::exists[\"{stream.resolution} \"||\"\"]}{service.shortName::exists[\"{service.shortName}\"||\"Cloud\"]}{stream.type::=usenet::or::stream.type::=server[\"\"||\" Instant\"]}"

    /** The default name before it told built-in Usenet and media server results apart; read as [NAME_TEMPLATE]. */
    const val PREVIOUS_NAME_TEMPLATE = "{stream.resolution::exists[\"{stream.resolution} \"||\"\"]}{service.shortName::exists[\"{service.shortName}\"||\"Cloud\"]} Instant"

    const val DESCRIPTION_TEMPLATE = ""

    const val LEGACY_NAME_TEMPLATE = "{stream.resolution::=2160p[\"4K \"||\"\"]}{stream.resolution::=1440p[\"QHD \"||\"\"]}{stream.resolution::=1080p[\"FHD \"||\"\"]}{stream.resolution::=720p[\"HD \"||\"\"]}{service.shortName::exists[\"{service.shortName} \"||\"Debrid \"]}{service.cached::istrue[\"Ready\"||\"Not Ready\"]}"

    const val LEGACY_DESCRIPTION_TEMPLATE = "{stream.title::exists[\"{stream.title::title} \"||\"\"]}{stream.year::exists[\"({stream.year})\"||\"\"]}\n{stream.quality::exists[\"{stream.quality} \"||\"\"]}{stream.visualTags::exists[\"{stream.visualTags::join(' | ')} \"||\"\"]}{stream.encode::exists[\"{stream.encode} \"||\"\"]}\n{stream.audioTags::exists[\"{stream.audioTags::join(' | ')}\"||\"\"]}{stream.audioTags::exists::and::stream.audioChannels::exists[\" | \"||\"\"]}{stream.audioChannels::exists[\"{stream.audioChannels::join(' | ')}\"||\"\"]}\n{stream.size::>0[\"{stream.size::bytes} \"||\"\"]}{stream.releaseGroup::exists[\"{stream.releaseGroup} \"||\"\"]}{stream.indexer::exists[\"{stream.indexer}\"||\"\"]}\n{service.cached::istrue[\"Ready\"||\"Not Ready\"]}{service.shortName::exists[\" ({service.shortName})\"||\"\"]}{stream.filename::exists[\"\n{stream.filename}\"||\"\"]}"

    /** A preset: the video on the name, then one line for each kind of detail. */
    val DETAILED_NAME_TEMPLATE =
        // The arrow leads only a name with something after it: one with nothing known renders blank and keeps its
        // usual text.
        "{stream.resolution::=2160p::or::stream.resolution::=1440p::or::stream.resolution::=1080p::or::stream.resolution::=720p" +
        "::or::stream.quality::exists::or::stream.visualTags::exists::or::stream.tier::exists[\"▶ \"||\"\"]}" +
        "{stream.resolution::=2160p[\"4K\"||\"\"]}{stream.resolution::=1440p[\"QHD\"||\"\"]}" +
        "{stream.resolution::=1080p[\"FHD\"||\"\"]}{stream.resolution::=720p[\"HD\"||\"\"]}" +
        "{stream.quality::exists[\" {stream.quality}\"||\"\"]}{stream.visualTags::exists[\" {stream.visualTags::join(' ')}\"||\"\"]}" +
        "{stream.tier::exists[\" {stream.tier}\"||\"\"]}"

    val DETAILED_DESCRIPTION_TEMPLATE = listOf(
        "{stream.title::exists[\"🎬 {stream.title}\"||\"\"]}{stream.year::exists[\" ({stream.year})\"||\"\"]}" +
            "{stream.seasonEpisode::exists[\" {stream.seasonEpisode::join(' ')}\"||\"\"]}{stream.edition::exists[\" · {stream.edition}\"||\"\"]}",
        "{stream.quality::exists[\"📀 {stream.quality}\"||\"\"]}{stream.encode::exists[\" · {stream.encode}\"||\"\"]}" +
            "{stream.network::exists[\" · 📺 {stream.network}\"||\"\"]}",
        "{stream.audioTags::exists[\"🔊 {stream.audioTags::join(' ')}\"||\"\"]}" +
            "{stream.audioChannels::exists[\" {stream.audioChannels::join(' ')}\"||\"\"]}" +
            "{stream.languageEmojis::exists[\" 🌐 {stream.languageEmojis::join(' ')}\"||\"\"]}",
        "{stream.size::>0[\"📦 {stream.size::bytes}\"||\"\"]}{stream.bitrate::exists[\" · {stream.bitrate}\"||\"\"]}" +
            "{stream.age::exists[\" · ⏳ {stream.age}\"||\"\"]}",
        "{service.shortName::exists[\"⚡ {service.shortName}\"||\"\"]}{stream.indexer::exists[\" · 🔎 {stream.indexer}\"||\"\"]}" +
            "{stream.releaseGroup::exists[\" · 🏷️ {stream.releaseGroup}\"||\"\"]}"
    ).joinToString("\n")
}
