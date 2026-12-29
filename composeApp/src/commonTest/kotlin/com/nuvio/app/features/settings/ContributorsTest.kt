package com.nuvio.app.features.settings

import com.nuvio.app.features.settings.SupportersContributorsRepository.decodeContributors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ContributorsTest {
    @Test
    fun `keeps website ranking and contributions across repositories`() {
        val contributors = decodeContributors(
            """
            {
              "contributors": [
                {
                  "id": "42",
                  "login": "Zoe",
                  "avatarUrl": "https://avatars.githubusercontent.com/u/42",
                  "profileUrl": "https://github.com/Zoe",
                  "contributions": 12,
                  "repoContributions": {"mobile": 4, "tv": 2, "desktop": 5, "web": 1}
                },
                {"id": "7", "login": "Alice", "contributions": 12}
              ],
              "totalContributions": 24
            }
            """.trimIndent(),
        )

        assertEquals(listOf("Zoe", "Alice"), contributors.map { it.login })
        val first = contributors.first()
        assertEquals("42", first.id)
        assertEquals("https://avatars.githubusercontent.com/u/42", first.avatarUrl)
        assertEquals("https://github.com/Zoe", first.profileUrl)
        assertEquals(12, first.totalContributions)
        assertEquals(mapOf("mobile" to 4, "tv" to 2, "desktop" to 5, "web" to 1), first.repoContributions)
    }

    @Test
    fun `skips invalid and duplicate contributors and falls back to login for missing ids`() {
        val contributors = decodeContributors(
            """
            {"contributors": [
              {"login": " ", "contributions": 2},
              {"login": "zero", "contributions": 0},
              {"login": "negative", "contributions": -1},
              {"id": " 17 ", "login": "alice", "contributions": 4},
              {"id": "17", "login": "duplicate", "contributions": 3},
              {"login": " bob ", "avatarUrl": " ", "contributions": 1}
            ]}
            """.trimIndent(),
        )

        assertEquals(listOf("17", "bob"), contributors.map { it.id })
        assertEquals(listOf("alice", "bob"), contributors.map { it.login })
        assertNull(contributors.last().avatarUrl)
        assertNull(contributors.last().profileUrl)
    }

    @Test
    fun `accepts an empty contributor list`() {
        assertTrue(decodeContributors("""{"contributors":[]}""").isEmpty())
    }
}
