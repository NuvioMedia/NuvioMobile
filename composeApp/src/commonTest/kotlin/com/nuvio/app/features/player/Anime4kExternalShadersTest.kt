package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals

class Anime4kExternalShadersTest {
    @Test
    fun externalShaderSettingsRoundTrip() {
        val shader = AndroidAnime4kExternalShader(
            id = "external-01234567-89ab-cdef-0123-456789abcdef",
            name = "custom upscale",
        )

        assertEquals(
            listOf(shader),
            Anime4kExternalShaders.decode(Anime4kExternalShaders.encode(listOf(shader))),
        )
    }
}
