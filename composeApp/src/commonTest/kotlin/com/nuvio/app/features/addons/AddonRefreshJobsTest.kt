package com.nuvio.app.features.addons

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AddonRefreshJobsTest {
    @Test
    fun cancellingOneRefreshDoesNotInterruptCancellationOfTheRest() = runBlocking {
        val refreshes = AddonRefreshJobs()
        val first = launch(Dispatchers.Unconfined, start = CoroutineStart.LAZY) { awaitCancellation() }
        val second = launch(Dispatchers.Unconfined, start = CoroutineStart.LAZY) { awaitCancellation() }
        try {
            refreshes.start("first", first)
            refreshes.start("second", second)

            refreshes.cancelAll()

            assertTrue(first.isCancelled)
            assertTrue(second.isCancelled)
            assertFalse(refreshes.isCurrent("first", first))
            assertFalse(refreshes.isCurrent("second", second))
        } finally {
            first.cancel()
            second.cancel()
        }
    }

    @Test
    fun completedOldRefreshDoesNotUnregisterAReplacement() = runBlocking {
        val refreshes = AddonRefreshJobs()
        val cleanupStarted = CompletableDeferred<Unit>()
        val releaseCleanup = CompletableDeferred<Unit>()
        val first = launch(Dispatchers.Unconfined, start = CoroutineStart.LAZY) {
            try {
                awaitCancellation()
            } finally {
                cleanupStarted.complete(Unit)
                withContext(NonCancellable) { releaseCleanup.await() }
            }
        }
        val replacement = launch(Dispatchers.Unconfined, start = CoroutineStart.LAZY) { awaitCancellation() }
        try {
            refreshes.start("same-manifest", first)
            refreshes.cancelAll()
            cleanupStarted.await()
            refreshes.start("same-manifest", replacement)

            releaseCleanup.complete(Unit)
            first.join()

            assertTrue(refreshes.isCurrent("same-manifest", replacement))
        } finally {
            releaseCleanup.complete(Unit)
            first.cancel()
            replacement.cancel()
        }
    }

    @Test
    fun normallyCompletedRefreshReleasesItsManifestSlot() = runBlocking {
        val refreshes = AddonRefreshJobs()
        val completed = launch(Dispatchers.Unconfined, start = CoroutineStart.LAZY) { }
        val next = launch(Dispatchers.Unconfined, start = CoroutineStart.LAZY) { awaitCancellation() }
        try {
            refreshes.start("same-manifest", completed)
            completed.join()
            refreshes.start("same-manifest", next)

            assertTrue(refreshes.isCurrent("same-manifest", next))
            assertTrue(next.isActive)
        } finally {
            completed.cancel()
            next.cancel()
        }
    }

    @Test
    fun aSecondRequestForTheSameManifestSharesTheActiveSlot() = runBlocking {
        val refreshes = AddonRefreshJobs()
        val first = launch(Dispatchers.Unconfined, start = CoroutineStart.LAZY) { awaitCancellation() }
        var duplicateStarted = false
        val duplicate = launch(Dispatchers.Unconfined, start = CoroutineStart.LAZY) {
            duplicateStarted = true
        }
        try {
            refreshes.start("same-manifest", first)
            refreshes.start("same-manifest", duplicate)

            assertTrue(refreshes.isCurrent("same-manifest", first))
            assertTrue(duplicate.isCancelled)
            assertFalse(duplicateStarted)
        } finally {
            first.cancel()
            duplicate.cancel()
        }
    }
}
