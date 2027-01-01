package com.nuvio.app.features.player

import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.NuvioTheme
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w640dp-h360dp-land")
class PlaybackIssueReportUiTest {
    @get:Rule
    val compose = createComposeRule()

    private var submissions = 0
    private val idle = PlaybackIssueReportAction(
        status = PlaybackIssueReportStatus.Idle,
        reportId = null,
        loadingSeconds = null,
        onSubmit = { submissions++ },
    )
    private val sent = idle.copy(status = PlaybackIssueReportStatus.Sent, reportId = "AB-123")

    @Composable
    private fun TestPlayerControls(
        report: PlaybackIssueReportAction?,
        legacy: Boolean = false,
        folded: Boolean = false,
    ) {
        PlayerControlsShell(
            title = "Movie",
            streamTitle = "Movie",
            providerName = "Source",
            seasonNumber = null,
            episodeNumber = null,
            episodeTitle = null,
            playbackSnapshot = PlayerPlaybackSnapshot(isLoading = false, durationMs = 60_000L),
            displayedPositionMs = 0L,
            metrics = PlayerLayoutMetrics.fromWidth(640.dp),
            resizeMode = PlayerResizeMode.Fit,
            isLocked = false,
            onLockToggle = {},
            onBack = {},
            onTogglePlayback = {},
            onSeekBack = {},
            onSeekForward = {},
            onResizeModeClick = {},
            onSpeedClick = {},
            onSubtitleClick = {},
            onAudioClick = {},
            onSourcesClick = {},
            onScrubChange = {},
            onScrubFinished = {},
            horizontalSafePadding = 0.dp,
            useLegacyLayout = legacy,
            foldLayout = folded,
            report = report,
        )
    }

    @Test
    fun loadingReportFinishesAfterPlaybackStartsWithMoreClosed() {
        val playing = mutableStateOf(false)
        val report = mutableStateOf(idle.copy(loadingSeconds = 45))
        compose.setContent {
            NuvioTheme {
                if (playing.value) {
                    TestPlayerControls(report.value)
                } else {
                    LoadingIssueReportButton(report.value)
                }
            }
        }
        compose.onNodeWithText("Report Loading Issue").performClick()
        compose.runOnIdle {
            report.value = idle.copy(status = PlaybackIssueReportStatus.Sending)
            playing.value = true
        }
        compose.onNodeWithContentDescription("More controls").assertIsDisplayed()
        compose.onNodeWithContentDescription("Report Issue").assertDoesNotExist()
        compose.runOnIdle { report.value = sent }
        compose.onNodeWithContentDescription("Report Issue").assertIsDisplayed().assertIsNotEnabled()
        assertCodeOnly()
        compose.runOnIdle { report.value = sent.copy(reportId = null) }
        compose.onNodeWithText("AB-123").assertDoesNotExist()
        compose.onNodeWithContentDescription("Report Issue").assertDoesNotExist()
        compose.onNodeWithContentDescription("More controls").assertIsDisplayed()
        compose.runOnIdle { assertEquals(1, submissions) }
    }

    @Test
    fun closingMoreDuringUploadKeepsReceiptVisibleWithoutChangingMenuState() {
        val report = mutableStateOf(idle)
        compose.setContent { NuvioTheme { TestPlayerControls(report.value) } }
        compose.onNodeWithContentDescription("More controls").performClick()
        compose.onNodeWithContentDescription("Report Issue").performClick()
        compose.runOnIdle { report.value = idle.copy(status = PlaybackIssueReportStatus.Sending) }
        compose.onNodeWithContentDescription("Fewer controls").performClick()
        compose.onNodeWithContentDescription("Report Issue").assertDoesNotExist()
        compose.runOnIdle { report.value = sent }
        compose.onNodeWithContentDescription("Report Issue").assertIsDisplayed().assertIsNotEnabled()
        assertCodeOnly()
        compose.onNodeWithContentDescription("More controls").performClick()
        assertCodeOnly()
        compose.runOnIdle { report.value = sent.copy(reportId = null) }
        compose.onNodeWithContentDescription("Fewer controls").assertIsDisplayed()
        compose.onNodeWithText("AB-123").assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, submissions) }
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp-port")
    fun foldShowsTheReportTileForAnIncomingCodeWithoutManualScrolling() {
        compose.setContent { NuvioTheme { TestPlayerControls(sent, folded = true) } }
        compose.onNodeWithText("Report Issue").assertIsDisplayed()
        assertCodeOnly()
    }

    @Test
    fun reportActionRequiresOptInAndAppearsInAllPlayerLayouts() {
        val report = mutableStateOf<PlaybackIssueReportAction?>(null)
        val legacy = mutableStateOf(false)
        val folded = mutableStateOf(false)
        compose.setContent {
            NuvioTheme {
                TestPlayerControls(report.value, legacy.value, folded.value)
            }
        }
        compose.onNodeWithContentDescription("More controls").performClick()
        compose.onNodeWithContentDescription("Report Issue").assertDoesNotExist()
        compose.runOnIdle { report.value = idle }
        compose.onNodeWithContentDescription("Report Issue").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(1, submissions)
            report.value = sent
        }
        compose.onNodeWithContentDescription("Report Issue").assertIsNotEnabled()
        assertCodeOnly()
        compose.runOnIdle { report.value = sent.copy(reportId = null) }
        compose.onNodeWithText("AB-123").assertDoesNotExist()
        compose.runOnIdle {
            legacy.value = true
            report.value = idle
        }
        compose.onNodeWithContentDescription("Report Issue").assertIsDisplayed().performClick()
        compose.runOnIdle { report.value = sent }
        assertCodeOnly()
        compose.runOnIdle {
            report.value = idle
            folded.value = true
        }
        compose.onNodeWithText("Report Issue").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(3, submissions)
            report.value = sent
        }
        assertCodeOnly()
    }

    @Test
    fun loadingPromptWaitsForTheThresholdAndDisablesWhileSending() {
        var backClicks = 0
        val report = mutableStateOf(idle)
        compose.setContent {
            NuvioTheme {
                OpeningOverlay(
                    artwork = null, logo = null, title = "Movie",
                    onBack = { backClicks++ }, horizontalSafePadding = 0.dp, report = report.value,
                )
            }
        }
        val back = compose.onNodeWithContentDescription("Close player")
        back.assertIsDisplayed()
        compose.onNodeWithText("Report Loading Issue").assertDoesNotExist()
        compose.runOnIdle { report.value = idle.copy(loadingSeconds = 45) }
        back.assertIsDisplayed()
        compose.onNodeWithText("Still loading after 45 seconds").assertIsDisplayed()
        compose.onNodeWithText("Report Loading Issue").performClick()
        compose.runOnIdle {
            assertEquals(1, submissions)
            report.value = report.value.copy(status = PlaybackIssueReportStatus.Sending)
        }
        back.assertIsDisplayed().performClick()
        compose.onNodeWithText("Sending...").assertIsNotEnabled()
        compose.onNodeWithText("Sending playback report...").assertIsDisplayed()
        compose.runOnIdle { report.value = sent.copy(loadingSeconds = 45) }
        assertOverlaySuccess()
        back.assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(2, backClicks)
            assertEquals(1, submissions)
        }
    }

    @Test
    fun errorModalKeepsBackAvailableAndAllowsRetryAfterFailure() {
        val report = mutableStateOf<PlaybackIssueReportAction?>(null)
        compose.setContent {
            NuvioTheme { ErrorModal(message = "Playback failed", onDismiss = {}, report = report.value) }
        }
        compose.onNodeWithText("Report Issue").assertDoesNotExist()
        compose.runOnIdle { report.value = idle }
        compose.onNodeWithText("Playback Error").assertIsDisplayed()
        assertErrorButtonsSideBySide()
        compose.onNodeWithText("Report Issue").performClick()
        compose.runOnIdle { report.value = idle.copy(status = PlaybackIssueReportStatus.Sending) }
        compose.onNodeWithText("Sending...").assertIsNotEnabled()
        compose.onNodeWithText("Sending playback report...").assertIsDisplayed()
        compose.onNodeWithText("Go Back").assertIsDisplayed()
        compose.runOnIdle { report.value = idle.copy(status = PlaybackIssueReportStatus.Failed) }
        compose.onNodeWithText("Unable to send report").assertIsDisplayed()
        compose.runOnIdle {
            report.value = idle.copy(status = PlaybackIssueReportStatus.Failed, reportError = "HTTP 503")
        }
        compose.onNodeWithText("HTTP 503").assertIsDisplayed()
        compose.onNodeWithText("Report Issue").performClick()
        compose.runOnIdle {
            assertEquals(2, submissions)
            report.value = sent
        }
        assertErrorButtonsSideBySide("Report Sent")
        assertOverlaySuccess()
    }

    private fun assertOverlaySuccess() {
        val label = compose.onNodeWithText("Report sent: AB-123").assertIsDisplayed().fetchSemanticsNode()
        val button = compose.onNodeWithText("Report Sent").assertIsDisplayed().assertIsNotEnabled().fetchSemanticsNode()
        assertTrue(label.boundsInRoot.bottom < button.boundsInRoot.top)
        compose.onNodeWithText("AB-123").assertDoesNotExist()
    }

    private fun assertErrorButtonsSideBySide(text: String = "Report Issue") {
        val report = compose.onNodeWithText(text).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val back = compose.onNodeWithText("Go Back").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(report.right < back.left)
        assertEquals(report.center.y, back.center.y, 1f)
    }

    private fun assertCodeOnly() {
        compose.onNodeWithText("AB-123").assertIsDisplayed()
        compose.onNodeWithText("Report Sent").assertDoesNotExist()
        compose.onNodeWithText("Report sent: AB-123").assertDoesNotExist()
    }

    @Test
    fun reportPopupIsCenteredAboveBottomControlsAndBelowTheHeader() {
        val window = IntSize(640, 360)
        val code = IntSize(100, 24)
        fun position(bounds: IntRect, below: Boolean) =
            ReportCodePosition(6, below).calculatePosition(bounds, window, LayoutDirection.Ltr, code)
        assertEquals(IntOffset(174, 270), position(IntRect(200, 300, 248, 348), false))
        assertEquals(IntOffset(174, 64), position(IntRect(200, 10, 248, 58), true))
        assertEquals(IntOffset(0, 64), position(IntRect(0, 10, 48, 58), false))
        assertEquals(IntOffset(540, 270), position(IntRect(592, 300, 640, 348), true))
    }
}
