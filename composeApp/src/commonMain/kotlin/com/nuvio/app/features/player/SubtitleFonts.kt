package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.ui.text.font.FontFamily
import com.nuvio.app.features.simkl.SimklPkceCrypto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

internal const val MaxSubtitleFontBytes = 10 * 1024 * 1024

@Serializable
internal data class SubtitleFont(val id: String, val name: String, val legacyIds: List<String> = emptyList())

internal data class SubtitleFontFace(
    val family: String?,
    val weight: Int = 400,
    val italic: Boolean = false
)

internal data class SubtitleFontMember(val id: String, val weight: Int, val italic: Boolean)

internal object SubtitleFonts {
    private val json = Json { ignoreUnknownKeys = true }

    fun installed(): List<SubtitleFont> = runCatching {
        val bytes = SubtitleFontStorage.read("fonts.json") ?: return emptyList()
        migrateLegacyIds(json.decodeFromString<List<SubtitleFont>>(bytes.decodeToString()).filter {
            it.id.matches(Regex("custom-[a-f0-9-]{36}"))
        })
    }.getOrDefault(emptyList())

    fun familyMembers(id: String): List<SubtitleFontMember> {
        val fonts = installed()
        val selected = fonts.firstOrNull { it.id == id || id in it.legacyIds } ?: return emptyList()
        val faces = mutableMapOf<String, SubtitleFontFace?>()
        fun faceOf(font: SubtitleFont): SubtitleFontFace? = faces.getOrPut(font.id) {
            runCatching { SubtitleFontStorage.read(font.id)?.let(::readSubtitleFontFace) }.getOrNull()
        }
        val selectedFace = faceOf(selected) ?: SubtitleFontFace(null)
        val familyKey = selectedFace.family?.let(::normalizeFontFamilyKey)
        val candidates = if (familyKey == null) {
            listOf(selected)
        } else {
            listOf(selected) + fonts.filter { font ->
                font.id != selected.id && faceOf(font)?.family?.let(::normalizeFontFamilyKey) == familyKey
            }
        }
        val seenFaces = mutableSetOf<Pair<Int, Boolean>>()
        return candidates.mapNotNull { font ->
            val face = if (font.id == selected.id) selectedFace else faceOf(font) ?: SubtitleFontFace(null)
            if (!seenFaces.add(face.weight to face.italic)) return@mapNotNull null
            SubtitleFontMember(font.id, face.weight, face.italic)
        }
    }

    /** Maps an id saved before ids were derived from the file to the id the same font has now. */
    fun currentId(id: String): String =
        if (!id.startsWith("custom-")) id
        else runCatching { installed().firstOrNull { id in it.legacyIds }?.id }.getOrNull() ?: id

    fun import(name: String, bytes: ByteArray): SubtitleFont {
        require(isSupportedSubtitleFont(name, bytes))
        val fonts = installed()
        val id = subtitleFontId(bytes)
        fonts.firstOrNull { it.id == id }?.let { return it }
        val font = SubtitleFont(id, name.substringBeforeLast('.').take(80))
        SubtitleFontStorage.write(font.id, bytes)
        try {
            requireNotNull(SubtitleFontStorage.fontFamily(font.id))
            SubtitleFontStorage.write("fonts.json", Json.encodeToString(fonts + font).encodeToByteArray())
        } catch (error: Exception) {
            SubtitleFontStorage.remove(font.id)
            throw error
        }
        return font
    }

    fun remove(id: String) {
        SubtitleFontStorage.write("fonts.json", Json.encodeToString(installed().filterNot { it.id == id }).encodeToByteArray())
        SubtitleFontStorage.remove(id)
    }

    // Random ids made the synced font choice point to a file missing on every other device.
    private fun migrateLegacyIds(fonts: List<SubtitleFont>): List<SubtitleFont> {
        if (fonts.all { isContentId(it.id) }) return fonts
        val migrated = fonts.map { font ->
            if (isContentId(font.id)) return@map font
            val bytes = SubtitleFontStorage.read(font.id) ?: return@map font
            val id = subtitleFontId(bytes)
            SubtitleFontStorage.write(id, bytes)
            SubtitleFontStorage.remove(font.id)
            SubtitleFont(id, font.name, font.legacyIds + font.id)
        }.distinctBy { it.id }
        SubtitleFontStorage.write("fonts.json", Json.encodeToString(migrated).encodeToByteArray())
        return migrated
    }

    private fun isContentId(id: String): Boolean = id.getOrNull("custom-".length + 14) == '8'
}

/** Same file, same id on every device: a UUIDv8 built from the file's SHA-256. */
@OptIn(ExperimentalUuidApi::class)
internal fun subtitleFontId(bytes: ByteArray): String {
    val hash = SimklPkceCrypto.sha256(bytes).copyOf(16)
    hash[6] = ((hash[6].toInt() and 0x0f) or 0x80).toByte()
    hash[8] = ((hash[8].toInt() and 0x3f) or 0x80).toByte()
    return "custom-${Uuid.fromByteArray(hash)}"
}

internal fun isSupportedSubtitleFont(name: String, bytes: ByteArray): Boolean {
    if (name.substringAfterLast('.', "").lowercase() !in setOf("ttf", "otf")) return false
    if (bytes.size !in 12..MaxSubtitleFontBytes) return false
    val signature = bytes.take(4).map { it.toInt() and 255 }
    if (signature != listOf(0, 1, 0, 0) && bytes.decodeToString(0, 4) != "OTTO") return false
    fun uint16(offset: Int) = ((bytes[offset].toInt() and 255) shl 8) or (bytes[offset + 1].toInt() and 255)
    fun uint32(offset: Int): Long = (0..3).fold(0L) { value, i -> (value shl 8) or (bytes[offset + i].toLong() and 255) }
    val tables = uint16(4)
    if (tables == 0 || 12L + tables * 16L > bytes.size) return false
    return (0 until tables).all { index ->
        val offset = 12 + index * 16
        val start = uint32(offset + 8)
        val length = uint32(offset + 12)
        start <= bytes.size && length <= bytes.size - start
    }
}

@Composable
internal fun rememberSubtitleLineHeightEm(id: String): Float? =
    produceState<Float?>(null, id) {
        value = withContext(Dispatchers.Default) { runCatching { SubtitleFontStorage.lineHeightEm(id) }.getOrNull() }
    }.value

@Composable
internal fun rememberSubtitleFontFamily(id: String): FontFamily {
    val family = produceState<FontFamily>(FontFamily.SansSerif, id) {
        value = withContext(Dispatchers.Default) {
            when (id) {
                "serif" -> FontFamily.Serif
                "mono" -> FontFamily.Monospace
                "default" -> SubtitleFontStorage.defaultFamily()
                "sans" -> FontFamily.SansSerif
                else -> runCatching {
                    SubtitleFontStorage.fontFamily(id, SubtitleFonts.familyMembers(id))
                }.getOrNull() ?: SubtitleFontStorage.defaultFamily()
            }
        }
    }
    return family.value
}

internal expect object SubtitleFontStorage {
    fun defaultFamily(): FontFamily
    fun read(name: String): ByteArray?
    fun write(name: String, bytes: ByteArray)
    fun remove(name: String)
    fun fontFamily(id: String, members: List<SubtitleFontMember> = emptyList()): FontFamily?
    fun lineHeightEm(id: String): Float?
}

@Composable
internal expect fun rememberSubtitleFontImporter(onResult: (Result<SubtitleFont>) -> Unit): () -> Unit

internal data class SubtitleFontFaceRef(val id: String, val face: SubtitleFontFace)

private val fontFamilyWhitespace = Regex("\\s+")

private fun normalizeFontFamilyKey(family: String): String =
    family.trim().lowercase().replace(fontFamilyWhitespace, " ")

/** Selected face plus uploaded siblings of the same family, so Compose resolves real italic/bold faces. */
internal fun subtitleFontFamilyFaces(
    selectedId: String,
    fonts: List<SubtitleFont>,
    faceOf: (String) -> SubtitleFontFace?
): List<SubtitleFontFaceRef> {
    val selected = fonts.firstOrNull { it.id == selectedId } ?: return emptyList()
    val selectedFace = faceOf(selected.id) ?: SubtitleFontFace(null)
    val familyKey = selectedFace.family?.let(::normalizeFontFamilyKey)
    val candidates = if (familyKey == null) {
        listOf(selected)
    } else {
        listOf(selected) + fonts.filter { font ->
            font.id != selected.id && faceOf(font.id)?.family?.let(::normalizeFontFamilyKey) == familyKey
        }
    }
    val seenFaces = mutableSetOf<Pair<Int, Boolean>>()
    return candidates.mapNotNull { font ->
        val face = if (font.id == selected.id) selectedFace else faceOf(font.id) ?: SubtitleFontFace(null)
        if (!seenFaces.add(face.weight to face.italic)) return@mapNotNull null
        SubtitleFontFaceRef(font.id, face)
    }
}

private data class SfntTable(val offset: Int, val length: Int)

private fun sfntTables(bytes: ByteArray): Map<String, SfntTable>? {
    if (bytes.size < 12) return null
    fun uint16(offset: Int) = ((bytes[offset].toInt() and 255) shl 8) or (bytes[offset + 1].toInt() and 255)
    fun uint32(offset: Int): Long = (0..3).fold(0L) { value, i -> (value shl 8) or (bytes[offset + i].toLong() and 255) }
    val count = uint16(4)
    if (count == 0 || 12L + count * 16L > bytes.size) return null
    val tables = mutableMapOf<String, SfntTable>()
    for (index in 0 until count) {
        val record = 12 + index * 16
        val start = uint32(record + 8)
        val length = uint32(record + 12)
        if (start > bytes.size || length > bytes.size - start) continue
        tables[bytes.decodeToString(record, record + 4)] = SfntTable(start.toInt(), length.toInt())
    }
    return tables
}

private fun decodeUtf16Be(bytes: ByteArray, offset: Int, length: Int): String {
    val chars = CharArray(length / 2)
    for (i in chars.indices) {
        val index = offset + i * 2
        chars[i] = (((bytes[index].toInt() and 255) shl 8) or (bytes[index + 1].toInt() and 255)).toChar()
    }
    return chars.concatToString()
}

private fun decodeLatin1(bytes: ByteArray, offset: Int, length: Int): String = buildString(length) {
    for (i in 0 until length) append((bytes[offset + i].toInt() and 255).toChar())
}

private fun decodeFontName(bytes: ByteArray, offset: Int, length: Int, platformId: Int): String? {
    val decoded = when (platformId) {
        0, 3 -> if (length % 2 == 0) decodeUtf16Be(bytes, offset, length) else return null
        1 -> decodeLatin1(bytes, offset, length)
        else -> return null
    }
    return decoded.replace("\u0000", "").trim().takeIf { it.isNotEmpty() }
}

private fun readFontNames(bytes: ByteArray, table: SfntTable): Map<Int, String> {
    if (table.length < 6) return emptyMap()
    fun uint16(offset: Int) = ((bytes[offset].toInt() and 255) shl 8) or (bytes[offset + 1].toInt() and 255)
    val count = uint16(table.offset + 2)
    val stringOffset = uint16(table.offset + 4)
    if (count == 0 || 6 + count * 12 > table.length) return emptyMap()
    val tableEnd = table.offset.toLong() + table.length
    val best = mutableMapOf<Int, Pair<Int, String>>()
    for (index in 0 until count) {
        val record = table.offset + 6 + index * 12
        val platform = uint16(record)
        val language = uint16(record + 4)
        val nameId = uint16(record + 6)
        if (nameId != 1 && nameId != 2 && nameId != 16 && nameId != 17) continue
        val length = uint16(record + 8)
        val offset = uint16(record + 10)
        val start = table.offset.toLong() + stringOffset + offset
        if (length <= 0 || start + length > tableEnd || start + length > bytes.size) continue
        val text = decodeFontName(bytes, start.toInt(), length, platform) ?: continue
        val score = when {
            platform == 3 && language == 0x0409 -> 3
            platform == 3 && (language and 0x3ff) == 0x09 -> 2
            platform == 0 -> 2
            platform == 3 -> 1
            platform == 1 && language == 0 -> 0
            else -> -1
        }
        if (score < 0) continue
        val existing = best[nameId]
        if (existing == null || score > existing.first) best[nameId] = score to text
    }
    return best.mapValues { it.value.second }
}

internal fun readSubtitleFontFace(bytes: ByteArray): SubtitleFontFace? {
    val tables = sfntTables(bytes) ?: return null
    fun uint16(offset: Int) = ((bytes[offset].toInt() and 255) shl 8) or (bytes[offset + 1].toInt() and 255)
    val names = tables["name"]?.let { readFontNames(bytes, it) }.orEmpty()
    val family = names[16] ?: names[1]
    val subfamily = names[17] ?: names[2]
    val os2 = tables["OS/2"]?.takeIf { it.length >= 6 }
    val fsSelection = os2?.takeIf { it.length >= 64 }?.let { uint16(it.offset + 62) }
    val macStyle = tables["head"]?.takeIf { it.length >= 46 }?.let { uint16(it.offset + 44) }
    val weightClass = os2?.let { uint16(it.offset + 4) }?.takeIf { it in 1..1000 }
    val bold = when {
        fsSelection != null -> fsSelection and 0x20 != 0
        macStyle != null -> macStyle and 0x01 != 0
        else -> subfamily?.contains("bold", ignoreCase = true) == true
    }
    val italic = when {
        fsSelection != null -> fsSelection and 0x01 != 0 || fsSelection and 0x200 != 0
        macStyle != null -> macStyle and 0x02 != 0
        else -> subfamily?.let { it.contains("italic", ignoreCase = true) || it.contains("oblique", ignoreCase = true) } == true
    }
    return SubtitleFontFace(
        family = family?.takeIf { it.isNotBlank() },
        weight = (weightClass ?: if (bold) 700 else 400).coerceIn(1, 1000),
        italic = italic
    )
}

internal fun subtitleFontLineHeightEm(bytes: ByteArray): Float? {
    if (bytes.size < 12) return null
    fun uint16(offset: Int) = ((bytes[offset].toInt() and 255) shl 8) or (bytes[offset + 1].toInt() and 255)
    fun int16(offset: Int) = uint16(offset).toShort().toInt()
    fun uint32(offset: Int): Long = (0..3).fold(0L) { value, i -> (value shl 8) or (bytes[offset + i].toLong() and 255) }
    fun table(tag: String, minLength: Int): Int? {
        val count = uint16(4)
        if (12L + count * 16L > bytes.size) return null
        return (0 until count).firstNotNullOfOrNull { index ->
            val record = 12 + index * 16
            val start = uint32(record + 8)
            if (bytes.decodeToString(record, record + 4) == tag && start + minLength <= bytes.size) start.toInt() else null
        }
    }
    val head = table("head", 20) ?: return null
    val unitsPerEm = uint16(head + 18).takeIf { it > 0 } ?: return null
    val os2 = table("OS/2", 78)
    val winHeight = os2?.let { int16(it + 74) + int16(it + 76) } ?: 0
    val height = if (winHeight != 0) {
        winHeight
    } else {
        val hhea = table("hhea", 8) ?: return null
        int16(hhea + 4) - int16(hhea + 6)
    }
    return (height.toFloat() / unitsPerEm).takeIf { it > 0f }
}
