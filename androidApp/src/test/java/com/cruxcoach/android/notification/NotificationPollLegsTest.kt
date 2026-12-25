package com.cruxcoach.android.notification

import android.app.Application
import androidx.work.ListenableWorker
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The poll worker's legs (device round 3b, G3b-2): the community leg ran only after the Nostr
 * legs, so on the phone its notification waited 22 s behind a relay pool that reconnected one
 * relay after another. Now it runs next to them: it starts at once, the worker's result is still
 * the Nostr legs' alone, a failure in either leg leaves the other's work and result alone, and a
 * stopped worker cancels both.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class NotificationPollLegsTest {
    private val success = ListenableWorker.Result.success()
    private val retry = ListenableWorker.Result.retry()

    @Before
    fun setUp() {
        ShadowLog.clear()
        ShadowLog.stream = null
    }

    @Test
    fun theCommunityLeg_startsAtOnce_andEndsWhileTheNostrRelaysStillConnect() = runTest {
        var communityStart = -1L
        var communityEnd = -1L
        val result = withCommunityLeg(legs = { delay(NOSTR_MS); retry }) {
            communityStart = currentTime
            delay(COMMUNITY_MS)
            communityEnd = currentTime
        }
        assertEquals(0L, communityStart, "the community leg does not wait for the Nostr legs")
        assertEquals(COMMUNITY_MS, communityEnd)
        assertEquals(NOSTR_MS, currentTime, "the run takes as long as its longer leg, not both")
        assertEquals(retry, result, "the result is the Nostr legs'")
    }

    @Test
    fun theRun_endsOnlyOnceTheCommunityLegHas_alsoAfterTheNostrLegsGaveUp() = runTest {
        var communityDone = false
        val result = withCommunityLeg(legs = { retry }) {
            delay(COMMUNITY_MS)
            communityDone = true
        }
        assertTrue(communityDone, "a quick Nostr failure does not cut the community leg short")
        assertEquals(COMMUNITY_MS, currentTime)
        assertEquals(retry, result)
    }

    @Test
    fun aFailingCommunityLeg_leavesTheNostrLegsAndTheirResultAlone() = runTest {
        var nostrDone = false
        val result = withCommunityLeg(legs = { delay(NOSTR_MS); nostrDone = true; success }) {
            error("made-up failure")
        }
        assertTrue(nostrDone)
        assertEquals(success, result)
        val logged = ShadowLog.getLogsForTag("NotificationPollWorker").map { it.msg }
        assertEquals(listOf("event=community_leg_error type=IllegalStateException"), logged, "the class only, never a message")
    }

    @Test
    fun failingNostrLegs_leaveTheCommunityLegAlone() = runTest {
        var communityDone = false
        // As doWork does: what the Nostr legs throw becomes a retry.
        val result = withCommunityLeg(
            legs = {
                try {
                    delay(10)
                    error("made-up failure")
                } catch (e: Exception) {
                    retry
                }
            },
        ) {
            delay(COMMUNITY_MS)
            communityDone = true
        }
        assertTrue(communityDone)
        assertEquals(retry, result)
    }

    @Test
    fun aStoppedWorker_cancelsBothLegs() = runTest {
        val legsEnded = CompletableDeferred<Unit>()
        val legEnded = CompletableDeferred<Unit>()
        var returned = false
        val run = launch {
            withCommunityLeg(
                // As doWork does: its catch takes the cancellation too and answers retry.
                legs = {
                    try {
                        awaitCancellation()
                    } catch (e: Exception) {
                        legsEnded.complete(Unit)
                        retry
                    }
                },
            ) {
                try {
                    awaitCancellation()
                } finally {
                    legEnded.complete(Unit)
                }
            }
            returned = true
        }
        runCurrent()
        run.cancel()
        runCurrent()
        assertTrue(legsEnded.isCompleted)
        assertTrue(legEnded.isCompleted)
        assertTrue(run.isCancelled)
        assertFalse(returned, "a stopped worker returns no result")
    }

    private companion object {
        /** On the phone: 22 s of Nostr legs, 893 ms of community leg. */
        const val NOSTR_MS = 22_000L
        const val COMMUNITY_MS = 893L
    }
}
