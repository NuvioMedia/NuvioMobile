package com.nuvio.app.features.downloads

data class ParsedLocalMedia(
    val fileName: String,
    val extension: String,
    val title: String,
    val year: Int? = null,
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
    val episodeTitle: String? = null,
    val resolution: String? = null,
    val source: String? = null,
    val streamingService: String? = null,
    val videoCodec: String? = null,
    val hdr: String? = null,
    val audioCodec: String? = null,
    val releaseGroup: String? = null,
) {
    val isEpisode: Boolean
        get() = seasonNumber != null && episodeNumber != null

    val contentType: String
        get() = if (isEpisode) "series" else "movie"

    val qualityTags: List<String>
        get() = listOfNotNull(
            resolution,
            hdr,
            streamingService,
            source,
            videoCodec,
            audioCodec,
        )

    val streamTitle: String
        get() = qualityTags.joinToString(" • ").ifBlank { extension.uppercase() }

    val displayTitle: String
        get() = title.ifBlank { fileName.substringBeforeLast('.') }
}

object LocalMediaMetadataParser {
    val SUPPORTED_VIDEO_EXTENSIONS = setOf(
        "mkv",
        "mp4",
        "avi",
        "mov",
        "m4v",
        "wmv",
        "webm",
        "ts",
        "m2ts",
        "flv",
        "ogv",
        "3gp",
    )

    val SUPPORTED_SUBTITLE_EXTENSIONS = setOf(
        "srt",
        "ass",
        "ssa",
        "vtt",
    )

    private val EPISODE_SXXEXX_REGEX = Regex(
        pattern = """(?:^|[\s._\-\[(])S(\d{1,2})[\s._\-]*E(\d{1,3})(?:[\s._\-]*E\d{1,3})?(?=$|[\s._\-\])])""",
        option = RegexOption.IGNORE_CASE,
    )
    private val EPISODE_ONLY_REGEX = Regex(
        pattern = """^(?:episode|ep|e)?[\s._\-]*(\d{1,3})(?=$|[\s._\-\])])""",
        option = RegexOption.IGNORE_CASE,
    )
    private val SEASON_FOLDER_REGEX = Regex(
        pattern = """^(?:season|s|series)[\s._\-]*(\d{1,2})(?:\b|$)""",
        option = RegexOption.IGNORE_CASE,
    )
    private val EPISODE_X_REGEX = Regex(
        pattern = """(?:^|[\s._\-\[(])(\d{1,2})x(\d{1,3})(?=$|[\s._\-\])])""",
        option = RegexOption.IGNORE_CASE,
    )
    private val GENERIC_PARENT_FOLDERS = setOf(
        "movies", "movie", "films", "film", "tv", "tv shows", "tvshows", "shows",
        "series", "downloads", "download", "videos", "video", "media", "storage",
        "emulated", "0", "sdcard", "internal", "external", "nuvio", "specials",
    )
    private val YEAR_PAREN_REGEX = Regex("""\((\d{4})\)""")
    private val YEAR_TOKEN_REGEX = Regex("""(?:^|[\s._\-])((?:19|20)\d{2})(?=$|[\s._\-\])])""")
    private val BRACKET_GROUP_REGEX = Regex("""[\(\[]([^\)\]]+)[\)\]]""")
    private val RESOLUTION_REGEX = Regex("""\b(2160p|4k|uhd|1440p|1080p|1080i|720p|576p|480p|360p)\b""", RegexOption.IGNORE_CASE)
    private val SOURCE_REGEX = Regex("""\b(REMUX|Blu-?Ray|BDRip|BRRip|WEB-?DL|WEBRip|HDRip|HDTV|DVDRip|DVD|CAM|TS|TC)\b""", RegexOption.IGNORE_CASE)
    private val SERVICE_REGEX = Regex("""\b(ATVP|NF|NETFLIX|DSNP|AMZN|HMAX|MAX|HULU|PCOK|PMTP|CRAV|STAN|SHO|APTV|iT)\b""", RegexOption.IGNORE_CASE)
    private val VIDEO_CODEC_REGEX = Regex("""\b(x\.?265|h\.?265|HEVC|x\.?264|h\.?264|AVC|AV1|VP9|XviD|DivX|MPEG-?2|10bit|8bit)\b""", RegexOption.IGNORE_CASE)
    private val HDR_REGEX = Regex("""\b(HDR10\+|HDR10|Dolby[\s._]?Vision|DoVi|DV|HDR|HLG|SDR)\b""", RegexOption.IGNORE_CASE)
    private val AUDIO_REGEX = Regex("""\b(TrueHD|DTS-HD[\s._]?MA|DTS-HD|DTS-X|DTS|DDP?[\s._]?5\.1|DD\+?[\s._]?7\.1|DDP|EAC3|AC3|Atmos|AAC[\s._]?2\.0|AAC|FLAC|Opus|PCM)\b""", RegexOption.IGNORE_CASE)
    private val RELEASE_GROUP_HYPHEN_REGEX = Regex("""-([A-Za-z0-9]{2,20})$""")
    private val SEPARATOR_CLEAN_REGEX = Regex("""[\s._]+""")
    private val EDGE_PUNCTUATION_REGEX = Regex("""^[\s._\-–—:|]+|[\s._\-–—:|]+$""")

    fun isSupportedVideoFile(fileName: String): Boolean {
        val ext = fileName.substringAfterLast('.', missingDelimiterValue = "").lowercase().trim()
        return ext in SUPPORTED_VIDEO_EXTENSIONS
    }

    fun isSupportedSubtitleFile(fileName: String): Boolean {
        val ext = fileName.substringAfterLast('.', missingDelimiterValue = "").lowercase().trim()
        return ext in SUPPORTED_SUBTITLE_EXTENSIONS
    }

    fun isSidecarSubtitleMatch(videoFileName: String, subtitleFileName: String): Boolean {
        if (!isSupportedSubtitleFile(subtitleFileName)) return false
        val videoStem = videoFileName.substringAfterLast('/').substringAfterLast('\\')
            .substringBeforeLast('.').trim().lowercase()
        val subStem = subtitleFileName.substringAfterLast('/').substringAfterLast('\\')
            .substringBeforeLast('.').trim().lowercase()
        if (videoStem.isBlank() || subStem.isBlank()) return false
        if (subStem == videoStem) return true
        return subStem.startsWith("$videoStem.") ||
            subStem.startsWith("$videoStem-") ||
            subStem.startsWith("${videoStem}_") ||
            subStem.startsWith("$videoStem ")
    }

    fun inferSubtitleLanguage(videoFileName: String, subtitleFileName: String): String {
        val videoStem = videoFileName.substringAfterLast('/').substringAfterLast('\\')
            .substringBeforeLast('.').trim()
        val subStem = subtitleFileName.substringAfterLast('/').substringAfterLast('\\')
            .substringBeforeLast('.').trim()
        val suffix = if (subStem.length > videoStem.length && subStem.lowercase().startsWith(videoStem.lowercase())) {
            subStem.substring(videoStem.length).trimStart('.', '-', '_', ' ')
        } else {
            ""
        }
        val tag = suffix.split('.', '-', '_', ' ').firstOrNull { it.length in 2..5 && it.all(Char::isLetter) }
        return tag?.lowercase()?.ifBlank { "und" } ?: "und"
    }

    fun parse(rawFileName: String, parentFolderPath: String? = null): ParsedLocalMedia? {
        val fileName = rawFileName.substringAfterLast('/').substringAfterLast('\\').trim()
        if (fileName.isBlank()) return null

        val extension = fileName.substringAfterLast('.', missingDelimiterValue = "").lowercase().trim()
        if (extension !in SUPPORTED_VIDEO_EXTENSIONS) return null

        val stem = fileName.substringBeforeLast('.')
        val techInfo = extractTechnicalInfo(stem)

        val episodeMatch = EPISODE_SXXEXX_REGEX.find(stem) ?: EPISODE_X_REGEX.find(stem)
        val parsed = if (episodeMatch != null) {
            parseSeries(fileName, extension, stem, episodeMatch, techInfo)
        } else {
            parseMovie(fileName, extension, stem, techInfo)
        }
        val effectivePath = parentFolderPath?.takeIf { it.isNotBlank() }
            ?: rawFileName.substringBeforeLast('/', missingDelimiterValue = "")
                .takeIf { it != rawFileName && it.isNotBlank() }
        return if (effectivePath != null) {
            enrichFromParentFolders(parsed, stem, effectivePath)
        } else {
            parsed
        }
    }

    private fun enrichFromParentFolders(
        parsed: ParsedLocalMedia,
        stem: String,
        parentFolderPath: String,
    ): ParsedLocalMedia {
        val segments = parentFolderPath
            .replace('\\', '/')
            .split('/')
            .map { it.trim() }
            .filter { it.isNotBlank() && !it.endsWith(':') }
        if (segments.isEmpty()) return parsed

        val seasonFromFolder = segments
            .asReversed()
            .firstNotNullOfOrNull { seg ->
                val lower = seg.lowercase()
                if (lower == "specials") 0
                else SEASON_FOLDER_REGEX.find(seg)?.groupValues?.get(1)?.toIntOrNull()
            }

        val showFolder = segments
            .asReversed()
            .firstOrNull { seg ->
                val lower = seg.lowercase()
                lower !in GENERIC_PARENT_FOLDERS &&
                    !SEASON_FOLDER_REGEX.matches(seg) &&
                    !lower.startsWith("season ")
            }

        var title = parsed.title
        var year = parsed.year
        var season = parsed.seasonNumber
        var episode = parsed.episodeNumber
        var episodeTitle = parsed.episodeTitle

        if (season == null && episode == null && seasonFromFolder != null) {
            val epOnly = EPISODE_ONLY_REGEX.find(stem.trim())?.groupValues?.get(1)?.toIntOrNull()
            if (epOnly != null) {
                season = seasonFromFolder
                episode = epOnly
                val cleanedTitle = parsed.title.trim().lowercase()
                if (cleanedTitle.isBlank() || cleanedTitle.startsWith("episode") || cleanedTitle.startsWith("ep ") || cleanedTitle.all(Char::isDigit)) {
                    title = ""
                }
            }
        }

        if (showFolder != null && (title.isBlank() || year == null)) {
            val (folderTitleRaw, folderYear) = extractTitleAndYear(showFolder)
            val folderTitle = cleanSegment(folderTitleRaw)
            if (title.isBlank() && folderTitle.isNotBlank()) {
                title = folderTitle
            }
            if (year == null && folderYear != null && (title.equals(folderTitle, ignoreCase = true) || parsed.title.isBlank())) {
                year = folderYear
            }
        }

        return parsed.copy(
            title = title,
            year = year,
            seasonNumber = season,
            episodeNumber = episode,
            episodeTitle = episodeTitle,
        )
    }

    private fun parseSeries(
        fileName: String,
        extension: String,
        stem: String,
        episodeMatch: MatchResult,
        techInfo: TechnicalInfo,
    ): ParsedLocalMedia {
        val season = episodeMatch.groupValues[1].toIntOrNull()
        val episode = episodeMatch.groupValues[2].toIntOrNull()

        val beforeEpisode = stem.substring(0, episodeMatch.range.first)
        val afterEpisode = stem.substring(episodeMatch.range.last + 1)

        val (titleRaw, year) = extractTitleAndYear(beforeEpisode)
        val title = cleanSegment(titleRaw)
        val episodeTitle = extractEpisodeTitle(afterEpisode)

        return ParsedLocalMedia(
            fileName = fileName,
            extension = extension,
            title = title,
            year = year,
            seasonNumber = season,
            episodeNumber = episode,
            episodeTitle = episodeTitle,
            resolution = techInfo.resolution,
            source = techInfo.source,
            streamingService = techInfo.streamingService,
            videoCodec = techInfo.videoCodec,
            hdr = techInfo.hdr,
            audioCodec = techInfo.audioCodec,
            releaseGroup = techInfo.releaseGroup,
        )
    }

    private fun parseMovie(
        fileName: String,
        extension: String,
        stem: String,
        techInfo: TechnicalInfo,
    ): ParsedLocalMedia {
        val withoutTechBlocks = stripTechnicalBlocks(stem)
        val earliestTechIndex = findEarliestTechnicalTokenIndex(withoutTechBlocks)
        val titleCandidate = if (earliestTechIndex != null && earliestTechIndex > 0) {
            withoutTechBlocks.substring(0, earliestTechIndex)
        } else {
            withoutTechBlocks
        }
        val (titleRaw, year) = extractTitleAndYear(titleCandidate)
        val title = cleanSegment(titleRaw)

        return ParsedLocalMedia(
            fileName = fileName,
            extension = extension,
            title = title,
            year = year,
            resolution = techInfo.resolution,
            source = techInfo.source,
            streamingService = techInfo.streamingService,
            videoCodec = techInfo.videoCodec,
            hdr = techInfo.hdr,
            audioCodec = techInfo.audioCodec,
            releaseGroup = techInfo.releaseGroup,
        )
    }

    private fun extractTitleAndYear(input: String): Pair<String, Int?> {
        val parenYear = YEAR_PAREN_REGEX.findAll(input)
            .mapNotNull { match ->
                match.groupValues[1].toIntOrNull()?.takeIf { it in 1900..2099 }?.let { match to it }
            }
            .lastOrNull()
        if (parenYear != null) {
            val (match, year) = parenYear
            return input.substring(0, match.range.first) to year
        }

        val tokenYear = YEAR_TOKEN_REGEX.findAll(input)
            .mapNotNull { match ->
                match.groupValues[1].toIntOrNull()?.takeIf { it in 1900..2099 }?.let { match to it }
            }
            .lastOrNull()
        if (tokenYear != null && tokenYear.first.range.first > 0) {
            val (match, year) = tokenYear
            return input.substring(0, match.range.first) to year
        }

        return input to null
    }

    private fun extractEpisodeTitle(afterEpisode: String): String? {
        val withoutTechBlocks = stripTechnicalBlocks(afterEpisode)
        val earliestTechIndex = findEarliestTechnicalTokenIndex(withoutTechBlocks)
        val raw = if (earliestTechIndex != null) {
            withoutTechBlocks.substring(0, earliestTechIndex)
        } else {
            withoutTechBlocks
        }
        val cleaned = cleanSegment(raw)
        return cleaned.takeIf { it.isNotBlank() }
    }

    private fun stripTechnicalBlocks(text: String): String =
        BRACKET_GROUP_REGEX.replace(text) { match ->
            val content = match.groupValues[1]
            if (isTechnicalText(content)) " " else match.value
        }

    private fun isTechnicalText(content: String): Boolean =
        RESOLUTION_REGEX.containsMatchIn(content) ||
            SOURCE_REGEX.containsMatchIn(content) ||
            VIDEO_CODEC_REGEX.containsMatchIn(content) ||
            HDR_REGEX.containsMatchIn(content) ||
            AUDIO_REGEX.containsMatchIn(content) ||
            SERVICE_REGEX.containsMatchIn(content)

    private fun findEarliestTechnicalTokenIndex(text: String): Int? =
        listOfNotNull(
            RESOLUTION_REGEX.find(text)?.range?.first,
            SOURCE_REGEX.find(text)?.range?.first,
            VIDEO_CODEC_REGEX.find(text)?.range?.first,
            HDR_REGEX.find(text)?.range?.first,
            AUDIO_REGEX.find(text)?.range?.first,
        ).minOrNull()

    private fun extractTechnicalInfo(stem: String): TechnicalInfo {
        val resolution = RESOLUTION_REGEX.find(stem)?.groupValues?.get(1)?.normalizeResolution()
        val source = SOURCE_REGEX.find(stem)?.groupValues?.get(1)?.normalizeSource()
        val service = SERVICE_REGEX.find(stem)?.groupValues?.get(1)?.uppercase()
        val videoCodec = VIDEO_CODEC_REGEX.find(stem)?.groupValues?.get(1)?.normalizeCodec()
        val hdr = HDR_REGEX.find(stem)?.groupValues?.get(1)?.normalizeHdr()
        val audioCodec = AUDIO_REGEX.find(stem)?.groupValues?.get(1)?.normalizeAudio()

        val releaseGroup = extractReleaseGroup(stem)

        return TechnicalInfo(
            resolution = resolution,
            source = source,
            streamingService = service,
            videoCodec = videoCodec,
            hdr = hdr,
            audioCodec = audioCodec,
            releaseGroup = releaseGroup,
        )
    }

    private fun extractReleaseGroup(stem: String): String? {
        // Check trailing token inside a technical parenthesized block like "(1080p ATVP WEB-DL x265 t3nzin)"
        val bracketBlocks = BRACKET_GROUP_REGEX.findAll(stem).toList()
        val lastTechBlock = bracketBlocks.lastOrNull { isTechnicalText(it.groupValues[1]) }
        if (lastTechBlock != null) {
            val tokens = lastTechBlock.groupValues[1]
                .split(Regex("""[\s._]+"""))
                .map { it.trim() }
                .filter { it.isNotBlank() }
            val lastToken = tokens.lastOrNull()
            if (
                lastToken != null &&
                !isKnownTechToken(lastToken) &&
                lastToken.length in 2..20 &&
                lastToken.all { it.isLetterOrDigit() || it == '-' }
            ) {
                return lastToken
            }
        }

        // Check scene-style hyphenated release group like "...HEVC-GROUP"
        val afterLastBracket = stem.substringAfterLast(')').substringAfterLast(']')
        val hyphenMatch = RELEASE_GROUP_HYPHEN_REGEX.find(afterLastBracket.trim())
        val candidate = hyphenMatch?.groupValues?.get(1)
        return candidate?.takeIf { !isKnownTechToken(it) }
    }

    private fun isKnownTechToken(token: String): Boolean {
        val t = token.trim()
        return RESOLUTION_REGEX.matches(t) ||
            SOURCE_REGEX.matches(t) ||
            SERVICE_REGEX.matches(t) ||
            VIDEO_CODEC_REGEX.matches(t) ||
            HDR_REGEX.matches(t) ||
            AUDIO_REGEX.matches(t)
    }

    private fun cleanSegment(raw: String): String =
        raw
            .replace(SEPARATOR_CLEAN_REGEX, " ")
            .replace(EDGE_PUNCTUATION_REGEX, "")
            .replace(Regex("""\s{2,}"""), " ")
            .trim()

    private fun String.normalizeResolution(): String = when (lowercase()) {
        "4k", "uhd", "2160p" -> "2160p"
        "1440p" -> "1440p"
        "1080p" -> "1080p"
        "1080i" -> "1080i"
        "720p" -> "720p"
        "576p" -> "576p"
        "480p" -> "480p"
        "360p" -> "360p"
        else -> this
    }

    private fun String.normalizeSource(): String = when (lowercase().replace("-", "")) {
        "remux" -> "REMUX"
        "bluray" -> "BluRay"
        "bdrip" -> "BDRip"
        "brrip" -> "BRRip"
        "webdl" -> "WEB-DL"
        "webrip" -> "WEBRip"
        "hdrip" -> "HDRip"
        "hdtv" -> "HDTV"
        "dvdrip" -> "DVDRip"
        else -> uppercase()
    }

    private fun String.normalizeCodec(): String = when (lowercase().replace(".", "")) {
        "x265" -> "x265"
        "h265" -> "H.265"
        "hevc" -> "HEVC"
        "x264" -> "x264"
        "h264" -> "H.264"
        "avc" -> "AVC"
        "av1" -> "AV1"
        "vp9" -> "VP9"
        else -> this
    }

    private fun String.normalizeHdr(): String = when (lowercase().replace(".", " ").replace("_", " ")) {
        "hdr10+" -> "HDR10+"
        "hdr10" -> "HDR10"
        "dolby vision", "dovi", "dv" -> "DV"
        "hdr" -> "HDR"
        "hlg" -> "HLG"
        "sdr" -> "SDR"
        else -> uppercase()
    }

    private fun String.normalizeAudio(): String = replace('_', ' ').replace('.', ' ').trim()

    private data class TechnicalInfo(
        val resolution: String?,
        val source: String?,
        val streamingService: String?,
        val videoCodec: String?,
        val hdr: String?,
        val audioCodec: String?,
        val releaseGroup: String?,
    )
}
