package com.nuvio.app.features.autosync

import com.nuvio.app.features.autosync.AutoSyncProgressiveTestFixtures.continuousCues
import com.nuvio.app.features.autosync.AutoSyncProgressiveTestFixtures.proposal
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.Test

class AutoSyncProgressiveSessionTest {
    private val originalKey = AutoSyncSubtitleKey.of("a")

    /** Records what actually reached the screen, like a player renderer would. */
    private class FakeRenderer(var active: AutoSyncSubtitleKey) {
        val commits = mutableListOf<String>()
        val applied = mutableListOf<Pair<String, Boolean>>()
        var failCommit = emptySet<String>()
        var failPrepare = emptySet<String>()
        var prepareDelayMs = 0L
        var commitsWithWrongExpectation = 0
        val commitTimesMs = mutableListOf<Long>()
    }

    private fun TestScope.session(
        renderer: FakeRenderer,
        toleranceMs: Int = 0,
        owner: () -> Boolean = { true },
        positionMs: () -> Long = { 1_000L },
        paused: () -> Boolean = { false },
        onAppliedHook: (AutoSyncProgressiveProposal) -> Unit = {},
    ) = AutoSyncProgressiveSession<String>(
        runId = 1L,
        originalKey = originalKey,
        syncToleranceMs = toleranceMs,
        clockMs = { testScheduler.currentTime },
        delayFn = { delay(it) },
        isOwnerValid = owner,
        currentPlaybackPositionMs = positionMs,
        isPlaybackPaused = paused,
        prepare = { proposal ->
            delay(renderer.prepareDelayMs)
            proposal.subtitleUrl.takeUnless { it in renderer.failPrepare }
        },
        commit = { proposal, prepared, expectedKey ->
            when {
                // Like the players: verify ownership right before touching the renderer.
                !owner() -> false
                expectedKey != renderer.active -> {
                    renderer.commitsWithWrongExpectation++
                    false
                }
                prepared in renderer.failCommit -> false
                else -> {
                    renderer.active = proposal.candidateKey
                    renderer.commits += prepared
                    renderer.commitTimesMs += testScheduler.currentTime
                    true
                }
            }
        },
        onApplied = { proposal, kept ->
            renderer.applied += proposal.subtitleUrl to kept
            onAppliedHook(proposal)
        },
    ).also { it.start(this) }

    @Test
    fun `quick fit applies first and a clearly better late arrival applies once`() = runTest {
        val renderer = FakeRenderer(originalKey)
        val session = session(renderer)

        session.offer(proposal("b", 1, quality = 0.78))
        advanceUntilIdle()
        assertEquals(listOf("b"), renderer.commits)

        advanceTimeBy(10_000)
        session.offer(proposal("c", 2, quality = 0.90, interceptMs = 2_000.0))
        advanceUntilIdle()

        val summary = session.finishAndDrain(null, null)
        assertEquals(listOf("b", "c"), renderer.commits)
        assertEquals(0, renderer.commitsWithWrongExpectation)
        assertEquals("c", summary.applied?.subtitleUrl)
        assertEquals(1, summary.metrics.switchCount)
        assertEquals(AutoSyncFinalStatus.SYNCED, summary.finalStatus)
    }

    @Test
    fun `cosmetic upgrade inside the cooldown waits instead of churning`() = runTest {
        val renderer = FakeRenderer(originalKey)
        val session = session(renderer)

        session.offer(proposal("b", 1, quality = 0.78))
        advanceUntilIdle()
        session.offer(proposal("c", 2, quality = 0.90, interceptMs = 2_000.0))
        advanceTimeBy(AutoSyncProgressivePolicy.COSMETIC_SWITCH_COOLDOWN_MS - 100)
        assertEquals(listOf("b"), renderer.commits)
        advanceUntilIdle()
        assertEquals(listOf("b", "c"), renderer.commits)
        session.finishAndDrain(null, null)
    }

    @Test
    fun `failed upgrade keeps the working subtitle and is not retried`() = runTest {
        val renderer = FakeRenderer(originalKey).apply { failCommit = setOf("c") }
        val session = session(renderer)

        session.offer(proposal("b", 1, quality = 0.78))
        advanceUntilIdle()
        advanceTimeBy(10_000)
        val better = proposal("c", 2, quality = 0.90, interceptMs = 2_000.0)
        session.offer(better)
        advanceUntilIdle()
        session.offer(better.copy(revision = 3))
        advanceUntilIdle()

        val summary = session.finishAndDrain(null, null)
        assertEquals(listOf("b"), renderer.commits)
        assertEquals("b", summary.applied?.subtitleUrl)
        assertEquals(1, summary.metrics.failedUpgrades)
        assertEquals(AutoSyncFinalStatus.SYNCED, summary.finalStatus)
    }

    @Test
    fun `if the newest proposal cannot be prepared an earlier usable one still applies`() = runTest {
        val renderer = FakeRenderer(originalKey).apply { failPrepare = setOf("c") }
        val session = session(renderer)

        session.offer(proposal("b", 1, quality = 0.78))
        session.offer(proposal("c", 2, quality = 0.90, interceptMs = 2_000.0))
        advanceUntilIdle()

        val summary = session.finishAndDrain(null, null)
        assertEquals(listOf("b"), renderer.commits)
        assertEquals("b", summary.applied?.subtitleUrl)
    }

    @Test
    fun `tiny gains and out-of-order weaker results never switch`() = runTest {
        val renderer = FakeRenderer(originalKey)
        val session = session(renderer)

        session.offer(proposal("b", 2, quality = 0.85))
        advanceUntilIdle()
        advanceTimeBy(10_000)
        session.offer(proposal("c", 3, quality = 0.86, interceptMs = 2_000.0))
        session.offer(proposal("d", 1, quality = 0.70, interceptMs = 2_500.0))
        advanceUntilIdle()

        val summary = session.finishAndDrain(null, null)
        assertEquals(listOf("b"), renderer.commits)
        assertEquals(0, summary.metrics.switchCount)
    }

    @Test
    fun `final proposal already applied is not applied twice`() = runTest {
        val renderer = FakeRenderer(originalKey)
        val session = session(renderer)
        val b = proposal("b", 1)

        session.offer(b)
        advanceUntilIdle()
        val summary = session.finishAndDrain(b, null)

        assertEquals(listOf("b"), renderer.commits)
        assertEquals(1, summary.metrics.successfulApplies)
    }

    @Test
    fun `final proposal offered at the end is drained before the run finishes`() = runTest {
        val renderer = FakeRenderer(originalKey)
        val session = session(renderer)

        val summary = session.finishAndDrain(proposal("b", 1), null)

        assertEquals(listOf("b"), renderer.commits)
        assertEquals("b", summary.applied?.subtitleUrl)
    }

    @Test
    fun `losing ownership while preparing stops the commit`() = runTest {
        val renderer = FakeRenderer(originalKey).apply { prepareDelayMs = 1_000 }
        var owner = true
        val session = session(renderer, owner = { owner })

        session.offer(proposal("b", 1))
        advanceTimeBy(500)
        // e.g. the user picked a subtitle, reselected the same URL or changed the delay.
        owner = false
        advanceUntilIdle()

        val summary = session.finishAndDrain(proposal("c", 2), null)
        assertTrue(renderer.commits.isEmpty())
        assertTrue(renderer.applied.isEmpty())
        assertFalse(summary.ownerStillValid)
        assertNull(summary.applied)
    }

    @Test
    fun `cancellation stops pending work and later proposals`() = runTest {
        val renderer = FakeRenderer(originalKey).apply { prepareDelayMs = 1_000 }
        val session = session(renderer)

        session.offer(proposal("b", 1))
        advanceTimeBy(500)
        session.cancel()
        session.offer(proposal("c", 2))
        advanceUntilIdle()

        assertTrue(renderer.commits.isEmpty())
    }

    @Test
    fun `continuous dialogue skips a cosmetic switch rather than cutting a line`() = runTest {
        val renderer = FakeRenderer(originalKey)
        val session = session(renderer, positionMs = { 1_000L + testScheduler.currentTime % 4_000L })

        session.offer(proposal("b", 1, quality = 0.78, cues = continuousCues()))
        advanceUntilIdle()
        advanceTimeBy(10_000)
        session.offer(proposal("c", 2, quality = 0.95, interceptMs = 2_000.0, cues = continuousCues()))
        advanceUntilIdle()

        val summary = session.finishAndDrain(null, null)
        assertEquals(listOf("b"), renderer.commits)
        assertTrue(summary.metrics.skippedUpgrades >= 1)
    }

    @Test
    fun `paused playback switches without waiting for a gap`() = runTest {
        val renderer = FakeRenderer(originalKey)
        val session = session(renderer, positionMs = { 1_000L }, paused = { true })

        session.offer(proposal("b", 1, quality = 0.78, cues = continuousCues()))
        advanceUntilIdle()
        advanceTimeBy(10_000)
        session.offer(proposal("c", 2, quality = 0.95, interceptMs = 2_000.0, cues = continuousCues()))
        advanceUntilIdle()

        session.finishAndDrain(null, null)
        assertEquals(listOf("b", "c"), renderer.commits)
    }

    @Test
    fun `partial first then full replaces it and the status is honest`() = runTest {
        val renderer = FakeRenderer(originalKey)
        val session = session(renderer, positionMs = { 62_000L })

        session.offer(proposal("cd1", 1, partial = true, quality = 0.92))
        advanceUntilIdle()
        // Decisive: no cooldown wait needed.
        session.offer(proposal("full", 2, quality = 0.75, interceptMs = 2_000.0))
        advanceUntilIdle()

        val summary = session.finishAndDrain(null, null)
        assertEquals(listOf("cd1", "full"), renderer.commits)
        assertEquals(AutoSyncFinalStatus.SYNCED, summary.finalStatus)
    }

    @Test
    fun `only a partial file is reported as partial`() = runTest {
        val renderer = FakeRenderer(originalKey)
        val session = session(renderer, positionMs = { 62_000L })

        session.offer(proposal("cd1", 1, partial = true))
        advanceUntilIdle()

        assertEquals(AutoSyncFinalStatus.PARTIAL, session.finishAndDrain(null, null).finalStatus)
    }

    @Test
    fun `original within tolerance is kept without touching the renderer`() = runTest {
        val renderer = FakeRenderer(originalKey)
        val session = session(renderer, toleranceMs = 300)

        session.offer(proposal("a", 1, interceptMs = 150.0))
        advanceUntilIdle()

        val summary = session.finishAndDrain(null, null)
        assertTrue(renderer.commits.isEmpty())
        assertEquals(listOf("a" to true), renderer.applied)
        assertTrue(summary.keptOriginalWithinTolerance)
        assertEquals(AutoSyncFinalStatus.NOT_NEEDED, summary.finalStatus)
    }

    @Test
    fun `no usable result reports the terminal outcome`() = runTest {
        val renderer = FakeRenderer(originalKey)
        val session = session(renderer)

        val summary = session.finishAndDrain(null, AutoSyncAnalysisOutcome.NO_FIT)
        assertNull(summary.applied)
        assertEquals(AutoSyncFinalStatus.NO_FIT, summary.finalStatus)
    }

    @Test
    fun `proposals from another run are ignored`() = runTest {
        val renderer = FakeRenderer(originalKey)
        val session = session(renderer)

        session.offer(proposal("b", 1, runId = 2L))
        advanceUntilIdle()

        assertNull(session.finishAndDrain(null, null).applied)
        assertTrue(renderer.commits.isEmpty())
    }

    @Test
    fun `switching to another subtitle keeps ownership when the player checks its own selection`() = runTest {
        // Mirrors the players: the run owns playback only while the visible selection matches
        // what the session expects, and onApplied updates the visible selection.
        val renderer = FakeRenderer(originalKey)
        var visibleSelection = originalKey
        lateinit var session: AutoSyncProgressiveSession<String>
        session = session(
            renderer,
            owner = { visibleSelection == session.expectedActiveKey },
            onAppliedHook = { visibleSelection = it.candidateKey },
        )

        session.offer(proposal("b", 1, quality = 0.78))
        advanceUntilIdle()
        advanceTimeBy(10_000)
        session.offer(proposal("c", 2, quality = 0.90, interceptMs = 2_000.0))
        advanceUntilIdle()

        val summary = session.finishAndDrain(null, null)
        assertEquals(listOf("b", "c"), renderer.commits)
        assertEquals(listOf("b" to false, "c" to false), renderer.applied)
        assertEquals(AutoSyncSubtitleKey.of("c"), visibleSelection)
        assertTrue(summary.ownerStillValid)
        assertEquals("c", summary.applied?.subtitleUrl)
    }

    @Test
    fun `first switch waits for a gap in the original subtitle's dialogue`() = runTest {
        val renderer = FakeRenderer(originalKey)
        // Original lines are spoken in [0, 2) s of every 4 s; the synced copy in [0.5, 2.5) s.
        // Playback runs from 1 s, so the first moment both are silent is 2.5 s, 1.5 s later.
        val session = session(renderer, positionMs = { 1_000L + testScheduler.currentTime })

        session.offer(proposal("a", 1, interceptMs = 500.0))
        advanceUntilIdle()

        session.finishAndDrain(null, null)
        assertEquals(listOf("a"), renderer.commits)
        assertEquals(listOf(1_500L), renderer.commitTimesMs)
    }

    @Test
    fun `player supplied cues take part in the first switch gap check`() = runTest {
        val renderer = FakeRenderer(originalKey)
        val session = AutoSyncProgressiveSession<String>(
            runId = 1L,
            originalKey = originalKey,
            syncToleranceMs = 0,
            clockMs = { testScheduler.currentTime },
            delayFn = { delay(it) },
            isOwnerValid = { true },
            currentPlaybackPositionMs = { 1_000L },
            isPlaybackPaused = { false },
            // Continuous on-screen dialogue: no gap ever appears, so the switch waits the
            // bounded time and then applies (a first sync is not cosmetic).
            originalCuesProvider = { continuousCues() },
            prepare = { it.subtitleUrl },
            commit = { proposal, prepared, _ ->
                renderer.commits += prepared
                renderer.commitTimesMs += testScheduler.currentTime
                renderer.active = proposal.candidateKey
                true
            },
        ).also { it.start(this) }

        session.offer(proposal("b", 1))
        advanceUntilIdle()

        session.finishAndDrain(null, null)
        assertEquals(listOf("b"), renderer.commits)
        assertEquals(listOf(AutoSyncProgressivePolicy.SAFE_BOUNDARY_WAIT_MS), renderer.commitTimesMs)
    }

    @Test
    fun `seeking away from a partial file during preparation skips it`() = runTest {
        val renderer = FakeRenderer(originalKey).apply { prepareDelayMs = 1_000 }
        var position = 62_000L
        val session = session(renderer, positionMs = { position }, paused = { true })
        val partial = proposal("cd1", 1, partial = true)

        session.offer(partial)
        advanceTimeBy(500)
        position = partial.timeline.cues.last().endTimeMs + 600_000L
        advanceUntilIdle()

        val summary = session.finishAndDrain(null, null)
        assertTrue(renderer.commits.isEmpty())
        assertNull(summary.applied)
        assertEquals(0, summary.metrics.failedUpgrades)
    }
}
