package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SubtitleFontFaceTest {

    @Test
    fun readsFamilyWeightAndItalicStyleFromFontTables() {
        val face = readSubtitleFontFace(
            fontBytes(
                names = mapOf(1 to "Gandhi Sans", 2 to "Italic"),
                weight = 400,
                fsSelection = 0x01
            )
        )!!
        assertEquals("Gandhi Sans", face.family)
        assertEquals(400, face.weight)
        assertTrue(face.italic)
    }

    @Test
    fun prefersTypographicFamilyAndSubfamilyNames() {
        val face = readSubtitleFontFace(
            fontBytes(
                names = mapOf(
                    1 to "Gandhi Sans SemiBold",
                    2 to "Regular",
                    16 to "Gandhi Sans",
                    17 to "SemiBold"
                ),
                weight = 600,
                fsSelection = 0x40
            )
        )!!
        assertEquals("Gandhi Sans", face.family)
        assertEquals(600, face.weight)
        assertFalse(face.italic)
    }

    @Test
    fun fallsBackToHeadMacStyleWhenOs2IsMissing() {
        val face = readSubtitleFontFace(fontBytes(names = mapOf(1 to "Gandhi Sans"), macStyle = 0x03))!!
        assertEquals("Gandhi Sans", face.family)
        assertEquals(700, face.weight)
        assertTrue(face.italic)
    }

    @Test
    fun fallsBackToSubfamilyNameWhenStyleTablesAreMissing() {
        val face = readSubtitleFontFace(fontBytes(names = mapOf(1 to "Gandhi Sans", 2 to "Bold Italic")))!!
        assertEquals("Gandhi Sans", face.family)
        assertEquals(700, face.weight)
        assertTrue(face.italic)
    }

    @Test
    fun returnsNullForInvalidFontData() {
        assertNull(readSubtitleFontFace(ByteArray(4)))
        assertNull(readSubtitleFontFace(fontBytes(names = mapOf(1 to "Gandhi Sans")).copyOf(20)))
    }

    @Test
    fun groupsUploadedFacesOfTheSameFamilyAndKeepsOneFacePerStyle() {
        val regular = SubtitleFont("custom-11111111-1111-8111-8111-111111111111", "GandhiSans-Regular")
        val italic = SubtitleFont("custom-22222222-2222-8222-8222-222222222222", "GandhiSans-Italic")
        val bold = SubtitleFont("custom-33333333-3333-8333-8333-333333333333", "GandhiSans-Bold")
        val duplicateRegular = SubtitleFont("custom-44444444-4444-8444-8444-444444444444", "GandhiSans-Regular.otf")
        val other = SubtitleFont("custom-55555555-5555-8555-8555-555555555555", "Inter-Regular")
        val fonts = listOf(regular, italic, bold, duplicateRegular, other)
        val faces = mapOf(
            regular.id to SubtitleFontFace("Gandhi Sans", 400, false),
            italic.id to SubtitleFontFace("gandhi sans", 400, true),
            bold.id to SubtitleFontFace("Gandhi Sans", 700, false),
            duplicateRegular.id to SubtitleFontFace("Gandhi Sans", 400, false),
            other.id to SubtitleFontFace("Inter", 400, false)
        )

        val members = subtitleFontFamilyFaces(regular.id, fonts) { faces[it] }

        assertEquals(listOf(regular.id, italic.id, bold.id), members.map { it.id })
        assertEquals(
            listOf(
                SubtitleFontFace("Gandhi Sans", 400, false),
                SubtitleFontFace("gandhi sans", 400, true),
                SubtitleFontFace("Gandhi Sans", 700, false)
            ),
            members.map { it.face }
        )
    }

    @Test
    fun selectingNonRegularFaceKeepsItAsTheBaseInsteadOfMixingInRegularSibling() {
        val regular = SubtitleFont("custom-11111111-1111-8111-8111-111111111111", "GandhiSans-Regular")
        val italic = SubtitleFont("custom-22222222-2222-8222-8222-222222222222", "GandhiSans-Italic")
        val bold = SubtitleFont("custom-33333333-3333-8333-8333-333333333333", "GandhiSans-Bold")
        val fonts = listOf(regular, italic, bold)
        val faces = mapOf(
            regular.id to SubtitleFontFace("Gandhi Sans", 400, false),
            italic.id to SubtitleFontFace("Gandhi Sans", 400, true),
            bold.id to SubtitleFontFace("Gandhi Sans", 700, false)
        )

        val boldMembers = subtitleFontFamilyFaces(bold.id, fonts) { faces[it] }
        val italicMembers = subtitleFontFamilyFaces(italic.id, fonts) { faces[it] }

        assertEquals(listOf(bold.id), boldMembers.map { it.id })
        assertEquals(listOf(italic.id), italicMembers.map { it.id })
    }

    @Test
    fun keepsIsolatedFaceWhenFamilyNameIsUnavailable() {
        val selected = SubtitleFont("custom-11111111-1111-8111-8111-111111111111", "Unknown")
        val other = SubtitleFont("custom-22222222-2222-8222-8222-222222222222", "Other")
        val faces = mapOf(
            selected.id to SubtitleFontFace(null, 400, false),
            other.id to SubtitleFontFace(null, 700, false)
        )

        val members = subtitleFontFamilyFaces(selected.id, listOf(selected, other)) { faces[it] }

        assertEquals(listOf(selected.id), members.map { it.id })
    }

    private fun fontBytes(
        names: Map<Int, String> = emptyMap(),
        weight: Int? = null,
        fsSelection: Int? = null,
        macStyle: Int? = null
    ): ByteArray {
        val tables = mutableListOf<Pair<String, ByteArray>>()
        if (names.isNotEmpty()) tables += "name" to nameTable(names)
        if (weight != null || fsSelection != null) {
            val data = ByteArray(64)
            if (weight != null) putShort(data, 4, weight)
            if (fsSelection != null) putShort(data, 62, fsSelection)
            tables += "OS/2" to data
        }
        if (macStyle != null) {
            val data = ByteArray(46)
            putShort(data, 44, macStyle)
            tables += "head" to data
        }
        val directorySize = 12 + tables.size * 16
        val totalSize = directorySize + tables.sumOf { it.second.size }
        val buffer = ByteArray(totalSize)
        "OTTO".encodeToByteArray().copyInto(buffer, 0)
        putShort(buffer, 4, tables.size)
        var offset = directorySize
        tables.forEachIndexed { index, (tag, data) ->
            val record = 12 + index * 16
            tag.encodeToByteArray().copyInto(buffer, record)
            putInt(buffer, record + 8, offset)
            putInt(buffer, record + 12, data.size)
            data.copyInto(buffer, offset)
            offset += data.size
        }
        return buffer
    }

    private fun nameTable(names: Map<Int, String>): ByteArray {
        val entries = names.entries.toList()
        val stringOffset = 6 + entries.size * 12
        var stringsSize = 0
        val encoded = entries.map { (nameId, value) ->
            val bytes = encodeUtf16Be(value)
            stringsSize += bytes.size
            Triple(nameId, value, bytes)
        }
        val table = ByteArray(stringOffset + stringsSize)
        putShort(table, 0, 0)
        putShort(table, 2, encoded.size)
        putShort(table, 4, stringOffset)
        var stringCursor = 0
        encoded.forEachIndexed { index, (nameId, _, bytes) ->
            val record = 6 + index * 12
            putShort(table, record, 3)
            putShort(table, record + 2, 1)
            putShort(table, record + 4, 0x0409)
            putShort(table, record + 6, nameId)
            putShort(table, record + 8, bytes.size)
            putShort(table, record + 10, stringCursor)
            bytes.copyInto(table, stringOffset + stringCursor)
            stringCursor += bytes.size
        }
        return table
    }

    private fun encodeUtf16Be(value: String): ByteArray = ByteArray(value.length * 2).also { bytes ->
        value.forEachIndexed { index, char ->
            bytes[index * 2] = (char.code shr 8).toByte()
            bytes[index * 2 + 1] = (char.code and 0xFF).toByte()
        }
    }

    private fun putShort(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value shr 8).toByte()
        bytes[offset + 1] = value.toByte()
    }

    private fun putInt(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value shr 24).toByte()
        bytes[offset + 1] = (value shr 16).toByte()
        bytes[offset + 2] = (value shr 8).toByte()
        bytes[offset + 3] = value.toByte()
    }
}
