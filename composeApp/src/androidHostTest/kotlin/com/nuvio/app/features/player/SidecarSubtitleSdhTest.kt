package com.nuvio.app.features.player

import android.app.Application
import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.ui.SubtitleView
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SidecarSubtitleSdhTest {
    private val scope = CoroutineScope(Dispatchers.Main)
    private val subtitleView = SubtitleView(RuntimeEnvironment.getApplication())

    @After
    fun stopSidecar() = scope.cancel()

    @Test
    fun addonSubtitlesAreStrippedLikeBuiltInTracks() {
        val lines = listOf(
            "[KNOCKING]" to "",
            "ARWEN:\nWhat's this?" to "What's this?",
            "- [SIGHS] Come in.\n- [DOOR OPENS]" to "- Come in.",
            "A plain line." to "A plain line.",
        )

        assertEquals(lines.map { it.second }, shownLines(lines.map { it.first }, stripSdh = true))
        assertEquals(lines.map { it.first }, shownLines(lines.map { it.first }, stripSdh = false))
    }

    @Test
    fun rightToLeftLinesKeepTheirDirectionAndLeaveNothingBehind() {
        val lines = listOf(
            "[\u05DE\u05D5\u05D6\u05D9\u05E7\u05D4]" to "",
            "[\u05E8\u05D7\u05DC]: \u05E9\u05DC\u05D5\u05DD." to "\u202B\u200F\u05E9\u05DC\u05D5\u05DD.\u202C",
        )

        assertEquals(lines.map { it.second }, shownLines(lines.map { it.first }, stripSdh = true))
    }

    /** Plays [lines] as an add-on SRT, one second each, and returns what reaches the screen for each. */
    private fun shownLines(lines: List<String>, stripSdh: Boolean): List<String> {
        val srt = lines.withIndex().joinToString("\n") { (index, line) ->
            "${index + 1}\n00:00:0$index,000 --> 00:00:0$index,900\n$line\n"
        }
        var positionMs = 0L
        var shown = emptyList<String>()
        val player = mockk<Player> { every { currentPosition } answers { positionMs } }
        val sidecar = SidecarSubtitleController(
            scope = scope,
            getPlayer = { player },
            shouldStripSdh = { stripSdh },
            presentCues = { cues -> cues.also { shown = cues.map { cue -> cue.text.toString() } } },
        )
        sidecar.bindSubtitleView(subtitleView)
        assertTrue(sidecar.startSidecarAddonSubtitle("https://example.test/movie.srt", rawBodyLoader = { srt }))
        val deadline = System.nanoTime() + 10_000_000_000L
        while (sidecar.sidecarTimedCues.isEmpty() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        return lines.indices.map { index ->
            positionMs = index * 1_000L + 500L
            sidecar.renderSidecarCuesAtCurrentPosition()
            shown.joinToString("\n")
        }.also { sidecar.stopSidecarAddonSubtitle() }
    }
}
