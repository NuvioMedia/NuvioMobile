package com.nuvio.app.features.debrid

import kotlin.test.Test
import kotlin.test.assertEquals

class DebridStreamFormatterDefaultsTest {
    private val formatter = DebridStreamFormatter()
    private val defaults = DebridSettings()
    private val previous = defaults.copy(streamNameTemplate = DebridStreamFormatterDefaults.PREVIOUS_NAME_TEMPLATE)

    private fun values(type: String?, service: String?, resolution: String? = "1080p") = mapOf(
        "stream.resolution" to resolution,
        "stream.type" to type,
        "service.shortName" to service,
    )

    @Test
    fun `the default name shows any other result exactly as before`() {
        listOf(
            values("debrid", service = "TB"),
            values("debrid", service = null),
            values("p2p", service = null, resolution = null),
            values("", service = "PM"),
            values(null, service = "AD"),
        ).forEach { values ->
            assertEquals(formatter.render(previous, values), formatter.render(defaults, values), values.toString())
        }
        assertEquals("1080p TB Instant", formatter.render(defaults, values("debrid", service = "TB")).first)
    }

    @Test
    fun `the default name shows built-in Usenet and media server results without the debrid cache`() {
        assertEquals("1080p Usenet", formatter.render(defaults, values("usenet", service = "Usenet")).first)
        assertEquals("1080p Plex", formatter.render(defaults, values("server", service = "Plex")).first)
        assertEquals("Usenet", formatter.render(defaults, values("usenet", service = "Usenet", resolution = null)).first)
    }
}
