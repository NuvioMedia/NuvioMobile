package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MpvStartupWatchdogPolicyTest {

    @Test
    fun surfaceWaitTimesOutAfterSurfaceWaitLimit() {
        var counters = MpvStartupWatchdogPolicy.Counters()
        repeat(MpvStartupWatchdogPolicy.surfaceWaitTicks - 1) {
            val step = MpvStartupWatchdogPolicy.step(
                MpvStartupWatchdogPolicy.Input(
                    enabled = true,
                    waitingForSurface = true,
                    idleActive = false,
                    cacheProgressing = false,
                    counters = counters,
                ),
            )
            assertEquals(MpvStartupWatchdogPolicy.Action.Continue, step.action)
            counters = step.counters
        }
        val finalStep = MpvStartupWatchdogPolicy.step(
            MpvStartupWatchdogPolicy.Input(
                enabled = true,
                waitingForSurface = true,
                idleActive = false,
                cacheProgressing = false,
                counters = counters,
            ),
        )
        assertEquals(MpvStartupWatchdogPolicy.Action.SurfaceTimeout, finalStep.action)
    }

    @Test
    fun idleAfterLoadFailsFast() {
        var counters = MpvStartupWatchdogPolicy.Counters()
        repeat(MpvStartupWatchdogPolicy.idleTicksLimit - 1) {
            val step = MpvStartupWatchdogPolicy.step(
                MpvStartupWatchdogPolicy.Input(
                    enabled = true,
                    waitingForSurface = false,
                    idleActive = true,
                    cacheProgressing = false,
                    counters = counters,
                ),
            )
            assertEquals(MpvStartupWatchdogPolicy.Action.Continue, step.action)
            counters = step.counters
        }
        val fired = MpvStartupWatchdogPolicy.step(
            MpvStartupWatchdogPolicy.Input(
                enabled = true,
                waitingForSurface = false,
                idleActive = true,
                cacheProgressing = false,
                counters = counters,
            ),
        )
        assertEquals(MpvStartupWatchdogPolicy.Action.IdleError, fired.action)
    }

    @Test
    fun stallWithoutCacheGrowthTimesOutAt20Seconds() {
        var counters = MpvStartupWatchdogPolicy.Counters()
        repeat(MpvStartupWatchdogPolicy.stallTicksLimit - 1) {
            val step = MpvStartupWatchdogPolicy.step(
                MpvStartupWatchdogPolicy.Input(
                    enabled = true,
                    waitingForSurface = false,
                    idleActive = false,
                    cacheProgressing = false,
                    counters = counters,
                ),
            )
            assertEquals(MpvStartupWatchdogPolicy.Action.Continue, step.action)
            counters = step.counters
        }
        val fired = MpvStartupWatchdogPolicy.step(
            MpvStartupWatchdogPolicy.Input(
                enabled = true,
                waitingForSurface = false,
                idleActive = false,
                cacheProgressing = false,
                counters = counters,
            ),
        )
        assertEquals(MpvStartupWatchdogPolicy.Action.StallTimeout, fired.action)
    }

    @Test
    fun cacheProgressResetsStallButRespectsAbsoluteTimeout() {
        var counters = MpvStartupWatchdogPolicy.Counters()
        repeat(MpvStartupWatchdogPolicy.absoluteTicksLimit - 1) { tick ->
            val step = MpvStartupWatchdogPolicy.step(
                MpvStartupWatchdogPolicy.Input(
                    enabled = true,
                    waitingForSurface = false,
                    idleActive = false,
                    cacheProgressing = tick % 5 == 0,
                    counters = counters,
                ),
            )
            assertEquals(MpvStartupWatchdogPolicy.Action.Continue, step.action)
            counters = step.counters
        }
        val fired = MpvStartupWatchdogPolicy.step(
            MpvStartupWatchdogPolicy.Input(
                enabled = true,
                waitingForSurface = false,
                idleActive = false,
                cacheProgressing = true,
                counters = counters,
            ),
        )
        assertEquals(MpvStartupWatchdogPolicy.Action.AbsoluteTimeout, fired.action)
    }

    @Test
    fun slowProbeLimitsApplyOnlyToLoopbackTransportStreams() {
        assertEquals(
            MpvStartupWatchdogPolicy.slowProbeLimits,
            MpvStartupWatchdogPolicy.limitsFor("http://127.0.0.1:8080/00001.m2ts?token=abc", usenetSession = true),
        )
        assertEquals(
            MpvStartupWatchdogPolicy.defaultLimits,
            MpvStartupWatchdogPolicy.limitsFor("https://cdn.example.com/00001.m2ts", usenetSession = false),
        )
        assertEquals(
            MpvStartupWatchdogPolicy.defaultLimits,
            MpvStartupWatchdogPolicy.limitsFor("http://127.0.0.1:8080/movie.mkv", usenetSession = true),
        )
        assertTrue(MpvStartupWatchdogPolicy.cacheIsProgressing(1.0, 1.5))
        assertFalse(MpvStartupWatchdogPolicy.cacheIsProgressing(1.0, 1.1))
    }
}
