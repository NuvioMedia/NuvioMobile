package com.nuvio.app.features.plugins

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PluginSettingsLayoutTest {
    @Test
    fun optionsAcceptObjectsAndPlainValuesAndSkipTheRest() {
        val options = Json.parseToJsonElement(
            """[{"label":"Full HD","value":"1080p"},"720p",480,null,["x"],{"value":"4K"},{"label":"Auto"},{"label":null,"value":{}}]""",
        )

        assertEquals(
            listOf(
                PluginSettingOption("Full HD", "1080p"),
                PluginSettingOption("720p", "720p"),
                PluginSettingOption("480", "480"),
                PluginSettingOption("4K", "4K"),
                PluginSettingOption("Auto", ""),
            ),
            pluginSettingOptions(options),
        )
        assertEquals(emptyList(), pluginSettingOptions(Json.parseToJsonElement("""{"a":1}""")))
        assertEquals(emptyList(), pluginSettingOptions(null))
    }

    @Test
    fun valuesOfAnotherTypeAreIgnored() {
        assertNull(Json.parseToJsonElement("null").booleanOrNull())
        assertNull(Json.parseToJsonElement("\"1080p\"").booleanOrNull())
        assertNull(Json.parseToJsonElement("{}").booleanOrNull())
        assertNull(Json.parseToJsonElement("{}").textOrNull())
        assertNull(Json.parseToJsonElement("null").textOrNull())
        assertEquals(true, Json.parseToJsonElement("\"true\"").booleanOrNull())
        assertEquals(true, Json.parseToJsonElement("true").booleanOrNull())
    }
}
