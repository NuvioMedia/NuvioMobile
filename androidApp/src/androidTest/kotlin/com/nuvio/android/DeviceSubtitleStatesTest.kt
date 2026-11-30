package com.nuvio.android

import android.app.UiAutomation
import android.hardware.display.DisplayManager
import android.util.DisplayMetrics
import android.view.Display
import android.view.Surface
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.player.AndroidPlaybackEngine
import com.nuvio.app.features.player.PlatformPlayerSurface
import com.nuvio.app.features.player.PlayerEngineController
import com.nuvio.app.features.player.PlayerPlaybackSnapshot
import com.nuvio.app.features.player.SubtitleAppearance
import com.nuvio.app.features.player.SubtitleStyleState
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runner.Description
import org.junit.rules.TestWatcher
import java.io.File

/**
 * A subtitle loaded from the device (the owner's request): the player gets a copy in the app cache
 * as a file: URI, as the device picker gives it. Checked on both engines:
 *  1. shown at its times; turned off it goes; turned on again it comes back at the same times;
 *  2. a delay applies to it again after it was turned off and on (the player screen re-sends the
 *     delay it keeps; here the test does);
 *  3. the cached copy disappears (cache cleared, file removed) and the user picks it again: the
 *     video keeps playing without an error and without the subtitle.
 * These engine tests use a temporary file. Persistence across process death needs the full player and picker.
 */
@RunWith(AndroidJUnit4::class)
class DeviceSubtitleStatesTest {
    @get:Rule(order = 0) val rotation: TestWatcher = object : TestWatcher() {
        override fun starting(description: Description) {
            val landscape = when (description.methodName) {
                "landscapeCaptionPositionMatchesAcrossEngines", "libmpvRendersIndependentUpperArabicTrack" -> true
                "portraitCaptionPositionMatchesAcrossEngines" -> false
                else -> return
            }
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val manager = checkNotNull(instrumentation.targetContext.getSystemService(DisplayManager::class.java))
            val display = checkNotNull(manager.getDisplay(Display.DEFAULT_DISPLAY))
            fun rotateAndMeasure(rotation: Int): Boolean {
                check(instrumentation.uiAutomation.setRotation(rotation))
                val deadline = android.os.SystemClock.elapsedRealtime() + 5_000
                while (display.rotation != rotation && android.os.SystemClock.elapsedRealtime() < deadline) {
                    android.os.SystemClock.sleep(50)
                }
                check(display.rotation == rotation) { "Display did not rotate to $rotation" }
                val metrics = DisplayMetrics().also(display::getRealMetrics)
                return metrics.widthPixels > metrics.heightPixels
            }
            if (rotateAndMeasure(Surface.ROTATION_0) != landscape) {
                check(rotateAndMeasure(Surface.ROTATION_90) == landscape)
            }
        }

        override fun finished(description: Description) {
            InstrumentationRegistry.getInstrumentation().uiAutomation.setRotation(UiAutomation.ROTATION_UNFREEZE)
        }
    }
    @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun exoPlayerHandlesADeviceSubtitle() = exercise(AndroidPlaybackEngine.ExoPlayer)
    @Test fun libmpvHandlesADeviceSubtitle() = exercise(AndroidPlaybackEngine.Libmpv)

    @Test fun landscapeCaptionPositionMatchesAcrossEngines() = compareCaptionPositions("landscape")
    @Test fun portraitCaptionPositionMatchesAcrossEngines() = compareCaptionPositions("portrait")

    private fun compareCaptionPositions(orientation: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val directory = File(instrumentation.targetContext.cacheDir, "placement").apply { mkdirs() }
        val video = File(directory, "video.mp4")
        val captions = File(directory, "captions.srt")
        for (file in listOf(video, captions)) {
            instrumentation.context.assets.open("subtitles/${file.name}").use { input ->
                file.outputStream().use(input::copyTo)
            }
        }
        val engine = mutableStateOf(AndroidPlaybackEngine.ExoPlayer)
        var controller: PlayerEngineController? = null
        var snapshot = PlayerPlaybackSnapshot()
        var playbackError: String? = null
        compose.setContent {
            key(engine.value) {
                NuvioTheme {
                    PlatformPlayerSurface(
                        sourceUrl = Uri.fromFile(video).toString(),
                        modifier = Modifier.fillMaxSize().background(Color.Black),
                        playbackEngine = engine.value, playWhenReady = false,
                        onControllerReady = { controller = it },
                        onSnapshot = { snapshot = it },
                        onError = { playbackError = it },
                    )
                }
            }
        }
        val positions = mutableListOf<Float>()
        for (target in listOf(AndroidPlaybackEngine.ExoPlayer, AndroidPlaybackEngine.Libmpv)) {
            if (target != engine.value) compose.runOnIdle {
                snapshot = PlayerPlaybackSnapshot()
                controller = null
                engine.value = target
            }
            compose.waitUntil(30_000) { compose.runOnIdle { check(playbackError == null) { "$target: $playbackError" }; controller?.playbackEngine == target && snapshot.durationMs > 0 } }
            compose.runOnIdle {
                controller!!.applySubtitleStyle(SubtitleStyleState.DEFAULT.copy(
                    bottomOffset = 270, appearance = SubtitleAppearance(fontId = "serif"),
                ))
                controller!!.setSubtitleUri(Uri.fromFile(captions).toString())
                controller!!.seekTo(2_500)
                controller!!.play()
            }
            awaitText("First caption") { check(playbackError == null) { "$target: $playbackError" } }
            compose.runOnIdle { controller!!.pause() }
            val caption = compose.onNodeWithText("First caption", substring = true).fetchSemanticsNode().boundsInRoot
            val viewport = compose.onRoot().fetchSemanticsNode().boundsInRoot
            check((viewport.width > viewport.height) == (orientation == "landscape")) { "Unexpected $orientation viewport: $viewport" }
            positions += (caption.center.y - viewport.top) / viewport.height
            val reports = File(instrumentation.targetContext.getExternalFilesDir(null), "subtitle-tests").apply { mkdirs() }
            val bitmap = instrumentation.uiAutomation.takeScreenshot()
            try {
                File(reports, "placement-$orientation-${target.name}.png").outputStream().use {
                    bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                }
            } finally {
                bitmap.recycle()
            }
        }
        val difference = kotlin.math.abs(positions[0] - positions[1])
        android.util.Log.i("NuvioMeasure", "MEASURE orientation=$orientation caption_position=$positions difference=$difference")
        check(difference < 0.02f) { "Rendered cue centres differ by $difference of viewport height: $positions" }
    }

    @Test fun libmpvRendersIndependentUpperArabicTrack() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val directory = File(instrumentation.targetContext.cacheDir, "dual").apply { mkdirs() }
        val video = File(directory, "video.mp4")
        instrumentation.context.assets.open("subtitles/video.mp4").use { input ->
            video.outputStream().use(input::copyTo)
        }
        val tracks = listOf("en" to "Primary subtitle", "ar" to "الترجمة العربية").map { (language, text) ->
            val file = File(directory, "$language.srt")
            file.writeText("1\n00:00:00,100 --> 00:00:18,000\n$text\n")
            com.nuvio.app.features.streams.StreamSubtitle(Uri.fromFile(file).toString(), language, language)
        }
        var controller: PlayerEngineController? = null
        var error: String? = null
        compose.setContent {
            NuvioTheme {
                PlatformPlayerSurface(
                    sourceUrl = Uri.fromFile(video).toString(), externalSubtitles = tracks,
                    modifier = Modifier.fillMaxSize().background(Color.Black), playWhenReady = false,
                    playbackEngine = AndroidPlaybackEngine.Libmpv,
                    onControllerReady = { controller = it }, onSnapshot = {}, onError = { error = it },
                )
            }
        }
        compose.waitUntil(30_000) {
            compose.runOnIdle {
                check(error == null) { error.orEmpty() }
                controller?.getSubtitleTracks()?.map { it.language }?.containsAll(listOf("en", "ar")) == true
            }
        }
        val upperId = compose.runOnIdle {
            val player = checkNotNull(controller)
            val available = player.getSubtitleTracks()
            player.selectSubtitleTrack(available.first { it.language == "en" }.index)
            player.seekTo(2_500)
            available.first { it.language == "ar" }.id
        }
        awaitText("Primary subtitle")
        // With a paused video the top half changes only when the native upper cue is drawn.
        val bounds = compose.onRoot().fetchSemanticsNode().boundsInRoot
        fun upperPixels(): IntArray {
            val screenshot = instrumentation.uiAutomation.takeScreenshot()
            val image = try {
                screenshot.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
            } finally {
                screenshot.recycle()
            }
            try {
                val left = image.width / 5
                val width = image.width * 3 / 5
                val top = 0
                val height = minOf(image.height / 2, bounds.height.toInt() / 2)
                return IntArray(width * height).also { image.getPixels(it, 0, width, left, top, width, height) }
            } finally {
                image.recycle()
            }
        }
        val primaryOnly = upperPixels()
        compose.runOnIdle { controller!!.selectSecondarySubtitle(upperId) }
        awaitText("الترجمة العربية")
        val upper = compose.onNodeWithText("الترجمة العربية", substring = true).fetchSemanticsNode().boundsInRoot
        val lower = compose.onNodeWithText("Primary subtitle", substring = true).fetchSemanticsNode().boundsInRoot
        check(upper.bottom < lower.top && upper.center.y < bounds.center.y && lower.center.y > bounds.center.y)
        fun changedPixels() = upperPixels().let { pixels -> pixels.indices.count { pixels[it] != primaryOnly[it] } }
        compose.waitUntil(10_000) {
            compose.runOnIdle { controller!!.secondarySubtitleId() == upperId } && changedPixels() > 50
        }
        awaitText("Primary subtitle")
        compose.runOnIdle { controller!!.selectSecondarySubtitle(null) }
        awaitGone("الترجمة العربية")
        compose.waitUntil(10_000) {
            compose.runOnIdle { controller!!.secondarySubtitleId() == null } && changedPixels() < 20
        }
        awaitText("Primary subtitle")
    }

    private fun exercise(engine: AndroidPlaybackEngine) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val cache = File(instrumentation.targetContext.cacheDir, "device-subtitles").apply { mkdirs() }
        val video = File(instrumentation.targetContext.cacheDir, "device-subtitle-video.mp4")
        instrumentation.context.assets.open("subtitles/video.mp4").use { input -> video.outputStream().use(input::copyTo) }
        val subtitle = File(cache, "picked-${engine.name}.srt")
        instrumentation.context.assets.open("subtitles/captions.srt").use { input -> subtitle.outputStream().use(input::copyTo) }
        val subtitleUri = Uri.fromFile(subtitle).toString()
        // The text assertions below inspect Compose semantics. Native subtitles are rendered by
        // a non-Compose view, so use a known, explicitly enabled styled overlay for this test.
        // Test native/default styling separately with a visual or pixel-level assertion.
        val semanticsStyle = SubtitleStyleState.DEFAULT.copy(appearance = SubtitleAppearance(fontId = "serif"))
        var controller: PlayerEngineController? = null
        var snapshot = PlayerPlaybackSnapshot()
        var error: String? = null
        val visible = mutableStateOf(true)
        compose.setContent {
            if (visible.value) NuvioTheme {
                PlatformPlayerSurface(
                    sourceUrl = Uri.fromFile(video).toString(),
                    modifier = Modifier.fillMaxSize().background(Color.Black),
                    playbackEngine = engine,
                    playWhenReady = false,
                    // Applying DEFAULT alone does not force the styled Compose overlay.
                    onControllerReady = { controller = it; it.applySubtitleStyle(semanticsStyle) },
                    onSnapshot = { snapshot = it },
                    onError = { error = it },
                )
            }
        }
        try {
            compose.waitUntil(30_000) { compose.runOnIdle { controller != null && snapshot.durationMs > 15_000 } }

            // 1. Shown, off, on again.
            compose.runOnIdle { controller!!.setSubtitleUri(subtitleUri); controller!!.seekTo(2_500); controller!!.play() }
            awaitText("First caption")
            compose.runOnIdle { controller!!.pause(); controller!!.clearExternalSubtitle() }
            awaitGone("First caption")
            compose.runOnIdle { controller!!.setSubtitleUri(subtitleUri); controller!!.seekTo(2_500); controller!!.play() }
            awaitText("First caption")

            // 2. Delay after off/on: +5 s moves "First caption" (2-5 s) to 7-10 s.
            // Back to the start first and wait for it: the player is paused somewhere in 2.5-5 s here,
            // so a snapshot left from before the seek below could already lie in the checked 3.3-6 s
            // window and the check would run before the delayed subtitle was loaded (PR #136, Android 14).
            compose.runOnIdle { controller!!.pause(); controller!!.seekTo(0) }
            compose.waitUntil(10_000) { compose.runOnIdle { snapshot.positionMs < 1_000 } }
            compose.runOnIdle { controller!!.setSubtitleDelayMs(5_000) }
            compose.runOnIdle { controller!!.clearExternalSubtitle() }
            compose.runOnIdle { controller!!.setSubtitleUri(subtitleUri); controller!!.setSubtitleDelayMs(5_000); controller!!.seekTo(3_000); controller!!.play() }
            compose.waitUntil(10_000) { compose.runOnIdle { snapshot.positionMs in 3_300..6_000 } }
            check(compose.onAllNodesWithText("First caption").fetchSemanticsNodes().isEmpty()) {
                "${engine.name}: the delayed subtitle showed at its original time"
            }
            compose.runOnIdle { controller!!.seekTo(7_500) }
            awaitText("First caption")
            compose.runOnIdle { controller!!.pause(); controller!!.setSubtitleDelayMs(0); controller!!.clearExternalSubtitle() }

            // 3. The cached copy is gone; picking it again must not stop the video.
            check(subtitle.delete()) { "could not remove the cached subtitle" }
            compose.runOnIdle { controller!!.setSubtitleUri(subtitleUri); controller!!.seekTo(1_000); controller!!.play() }
            // The last snapshot still says 7.5 s until the seek lands; wait for it first, or the
            // progress check below passes on stale data and then reads the fresh, still-loading one.
            compose.waitUntil(10_000) { compose.runOnIdle { error != null || snapshot.positionMs < 4_000 } }
            compose.waitUntil(20_000) { compose.runOnIdle { error != null || snapshot.positionMs >= 4_000 } }
            compose.runOnIdle {
                assertNull("${engine.name}: a missing device subtitle stopped playback", error)
                check(snapshot.isPlaying || snapshot.positionMs >= 4_000) { "${engine.name}: the video stopped (${snapshot})" }
            }
            check(compose.onAllNodesWithText("First caption").fetchSemanticsNodes().isEmpty())
        } finally {
            compose.runOnIdle { visible.value = false }
            subtitle.delete()
            video.delete()
        }
    }

    private fun awaitText(text: String, checkPlayback: () -> Unit = {}) =
        compose.waitUntil(15_000) {
            compose.runOnIdle { checkPlayback() }
            compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
        }

    private fun awaitGone(text: String) =
        compose.waitUntil(15_000) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isEmpty() }
}
