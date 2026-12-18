package com.nuvio.app.features.autosync

import androidx.media3.common.util.Consumer
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.SubtitleParser
import com.nuvio.tv.libass.media.AssHandler
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.Test
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

class RetimedAssSubtitleParserTest {
    private class RecordingParser : SubtitleParser {
        var parsed: ByteArray? = null
        var resets = 0

        override fun parse(
            data: ByteArray,
            offset: Int,
            length: Int,
            outputOptions: SubtitleParser.OutputOptions,
            output: Consumer<CuesWithTiming>,
        ) {
            parsed = data.copyOfRange(offset, offset + length)
        }

        override fun reset() {
            resets++
        }

        override fun getCueReplacementBehavior(): Int = 2
    }

    private val original = "[Events]\nDialogue: 0,0:00:01.00,0:00:02.00,Default,,0,0,0,,Hi".toByteArray()
    private val retimed = "[Events]\nDialogue: 0,0:00:02.50,0:00:03.50,Default,,0,0,0,,Hi".toByteArray()

    @Test
    fun withoutSyncedCopyTheOriginalBytesPassThrough() {
        val delegate = RecordingParser()
        val wrapped = RetimedAssSubtitleParser(delegate) { null }

        val framed = byteArrayOf(9, 9) + original + byteArrayOf(9)
        wrapped.parse(framed, 2, original.size, SubtitleParser.OutputOptions.allCues()) {}

        assertContentEquals(original, delegate.parsed)
    }

    @Test
    fun syncedCopyReplacesTheLoadedBytes() {
        val delegate = RecordingParser()
        val wrapped = RetimedAssSubtitleParser(delegate) { retimed }

        wrapped.parse(original, 0, original.size, SubtitleParser.OutputOptions.allCues()) {}

        assertContentEquals(retimed, delegate.parsed)
    }

    @Test
    fun behaviourAndResetFollowTheLibassParser() {
        val delegate = RecordingParser()
        val wrapped = RetimedAssSubtitleParser(delegate) { null }

        wrapped.reset()

        assertEquals(1, delegate.resets)
        assertEquals(2, wrapped.cueReplacementBehavior)
    }

    @Test
    fun libassTrackIdMatchesTheConfigurationIdWithOrWithoutAPrefix() {
        val id = "nuvio_addon_subtitle:1a2b3c"

        assertEquals(id, AutoSyncLibassSubtitles.libassTrackId(id, setOf("other", id)))
        assertEquals("1:$id", AutoSyncLibassSubtitles.libassTrackId(id, setOf("other", "1:$id")))
        assertEquals(id, AutoSyncLibassSubtitles.libassTrackId(id, emptySet()))
    }

    @Test
    fun writeModeUsesExternalTrackWhenPreferredEvenBeforeInitialLoadCompletes() {
        assertEquals(LibassTrackWriteMode.EXTERNAL_TRACK, selectLibassTrackWriteMode(true, false))
        assertEquals(LibassTrackWriteMode.EXTERNAL_TRACK, selectLibassTrackWriteMode(false, true))
        assertEquals(LibassTrackWriteMode.REPLACE_TRACK, selectLibassTrackWriteMode(false, false))
    }

    @Test
    fun applyWritesExternalTrackWhenPreferredBeforeHandlerHasExternalTrack() = runBlocking {
        val assHandler = mockk<AssHandler>(relaxed = true)
        every { assHandler.hasExternalTrack() } returns false
        var committedCallbackCount = 0

        val committed = AutoSyncLibassSubtitles.apply(
            assHandler = assHandler,
            trackId = "nuvio_addon_sub_1",
            retimedText = String(retimed),
            preferExternalTrack = true,
            onCommitted = { committedCallbackCount++ },
        )

        assertTrue(committed)
        assertEquals(1, committedCallbackCount)
        assertContentEquals(retimed, AutoSyncLibassSubtitles.retimedBody(assHandler, "nuvio_addon_sub_1"))
        verify(exactly = 1) { assHandler.setExternalTrack(match { it.contentEquals(retimed) }) }
        verify(exactly = 0) { assHandler.replaceTrack(any(), any()) }
    }

    @Test
    fun applyWithoutExternalTrackReplacesTheMediaAttachedTrack() = runBlocking {
        val assHandler = mockk<AssHandler>(relaxed = true)
        every { assHandler.hasExternalTrack() } returns false

        val committed = AutoSyncLibassSubtitles.apply(
            assHandler = assHandler,
            trackId = "nuvio_addon_sub_media",
            retimedText = String(retimed),
        )

        assertTrue(committed)
        verify(exactly = 1) { assHandler.replaceTrack(any(), match { it.contentEquals(retimed) }) }
        verify(exactly = 0) { assHandler.setExternalTrack(any()) }
    }

    @Test
    fun applySkipsWriteCacheAndCallbackWhenShouldCommitReturnsFalse() = runBlocking {
        val assHandler = mockk<AssHandler>(relaxed = true)
        every { assHandler.hasExternalTrack() } returns true
        var committedCallbackCount = 0

        val committed = AutoSyncLibassSubtitles.apply(
            assHandler = assHandler,
            trackId = "nuvio_addon_sub_2",
            retimedText = String(retimed),
            preferExternalTrack = true,
            shouldCommit = { false },
            onCommitted = { committedCallbackCount++ },
        )

        assertFalse(committed)
        assertEquals(0, committedCallbackCount)
        assertNull(AutoSyncLibassSubtitles.retimedBody(assHandler, "nuvio_addon_sub_2"))
        verify(exactly = 0) { assHandler.setExternalTrack(any()) }
        verify(exactly = 0) { assHandler.replaceTrack(any(), any()) }
    }

    @Test
    fun applySkipsWriteWhenCancelledWhileWaitingForTheHandlerMonitor() = runBlocking {
        val assHandler = mockk<AssHandler>(relaxed = true)
        every { assHandler.hasExternalTrack() } returns true
        var shouldCommitCalls = 0
        var committedCallbackCount = 0
        val monitorHeld = CountDownLatch(1)
        val releaseMonitor = CountDownLatch(1)
        val holder = thread(name = "ass-monitor-holder") {
            synchronized(assHandler) {
                monitorHeld.countDown()
                releaseMonitor.await()
            }
        }
        assertTrue(monitorHeld.await(5, TimeUnit.SECONDS))

        val job = launch(Dispatchers.Default) {
            AutoSyncLibassSubtitles.apply(
                assHandler = assHandler,
                trackId = "nuvio_addon_sub_cancel",
                retimedText = String(retimed),
                preferExternalTrack = true,
                preRegister = true,
                shouldCommit = {
                    shouldCommitCalls++
                    true
                },
                onCommitted = { committedCallbackCount++ },
            )
        }
        val blockedOnMonitor = awaitLibassWriteBlocked()
        job.cancel()
        releaseMonitor.countDown()
        job.join()
        holder.join(5_000)

        assertTrue(blockedOnMonitor)
        assertEquals(0, shouldCommitCalls)
        assertEquals(0, committedCallbackCount)
        assertNull(AutoSyncLibassSubtitles.retimedBody(assHandler, "nuvio_addon_sub_cancel"))
        verify(exactly = 0) { assHandler.setExternalTrack(any()) }
        verify(exactly = 0) { assHandler.replaceTrack(any(), any()) }
    }

    @Test
    fun applyReportsACommittedWriteWhenCancelledRightAfterIt() = runBlocking {
        val assHandler = mockk<AssHandler>(relaxed = true)
        every { assHandler.hasExternalTrack() } returns false
        var committed: Boolean? = null

        val job = launch(Dispatchers.Default) {
            val self = coroutineContext[Job]!!
            committed = AutoSyncLibassSubtitles.apply(
                assHandler = assHandler,
                trackId = "nuvio_addon_sub_late_cancel",
                retimedText = String(retimed),
                preRegister = true,
                onCommitted = { self.cancel() },
            )
        }
        job.join()

        assertEquals(true, committed)
        assertContentEquals(retimed, AutoSyncLibassSubtitles.retimedBody(assHandler, "nuvio_addon_sub_late_cancel"))
        verify(exactly = 1) { assHandler.replaceTrack(any(), any()) }
    }

    @Test
    fun preRegisteredCopyIsServedDuringTheWriteAndRolledBackWhenRejected() = runBlocking {
        val assHandler = mockk<AssHandler>(relaxed = true)
        every { assHandler.hasExternalTrack() } returns false
        val earlier = "earlier".toByteArray()
        AutoSyncLibassSubtitles.remember(assHandler, "nuvio_addon_sub_pre", String(earlier))
        var servedDuringWrite: ByteArray? = null

        val committed = AutoSyncLibassSubtitles.apply(
            assHandler = assHandler,
            trackId = "nuvio_addon_sub_pre",
            retimedText = String(retimed),
            preRegister = true,
            shouldCommit = {
                servedDuringWrite = AutoSyncLibassSubtitles.retimedBody(assHandler, "nuvio_addon_sub_pre")
                false
            },
        )

        assertFalse(committed)
        assertContentEquals(retimed, servedDuringWrite)
        assertContentEquals(earlier, AutoSyncLibassSubtitles.retimedBody(assHandler, "nuvio_addon_sub_pre"))
        verify(exactly = 0) { assHandler.replaceTrack(any(), any()) }
    }

    /** Waits until a thread running [AutoSyncLibassSubtitles] is blocked entering a monitor. */
    private fun awaitLibassWriteBlocked(timeoutMs: Long = 5_000): Boolean {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < deadline) {
            val blocked = Thread.getAllStackTraces().any { (thread, frames) ->
                thread.state == Thread.State.BLOCKED &&
                    frames.any { it.className.startsWith(AutoSyncLibassSubtitles::class.java.name) }
            }
            if (blocked) return true
            Thread.sleep(10)
        }
        return false
    }
}
