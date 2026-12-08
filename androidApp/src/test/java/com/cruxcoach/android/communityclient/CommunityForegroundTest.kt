package com.cruxcoach.android.communityclient

import android.app.Application
import androidx.lifecycle.LifecycleOwner
import com.cruxcoach.communityclient.CommunityEndpoint
import com.cruxcoach.communityclient.CommunityNotifyCheck
import com.cruxcoach.communityclient.MemoryNotifyStateStore
import com.cruxcoach.communityclient.NotifyRoom
import com.cruxcoach.communityclient.NotifyState
import com.cruxcoach.communityclient.NotifyStateStore
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The community on the app's way to and from the screen: back on screen the session signs in at
 * once (3.1c) and the follow-ups that wait go; off screen three follow-up checks are planned
 * (3.1d). Only when notifications may come (never with Amber), and nothing on a phone that never
 * joined. Made-up keys.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class CommunityForegroundTest {
    private val owner = mockk<LifecycleOwner>(relaxed = true)

    /** The gates as the holder tells them; nothing else of it is used. */
    private class Gates : CommunityNotifyPort {
        var target: NotifyTarget? = NotifyTarget(CommunityEndpoint("community.example"), "b0".repeat(32))
        override var usesAmber = false
        var switch = true
        var allowed = NotifyPermission.ALLOWED

        /** The room list as the app last loaded it; none after the relay refused the key. */
        var rooms: List<NotifyRoom>? = listOf(NotifyRoom("0b6f3c2e-6a51-4c1e-9d43-5f1a2b3c4d5e", "Boulderhalle Nord"))
        override fun target() = target
        override fun switchOn() = switch
        override fun permission() = allowed
        override suspend fun onScreen() = error("not used")
        override fun store(target: NotifyTarget): NotifyStateStore = MemoryNotifyStateStore(NotifyState(rooms = rooms))
        override fun roomPrefs(target: NotifyTarget): RoomPrefs = error("not used")
        override fun localMarks(target: NotifyTarget): Map<String, Long> = error("not used")
        override fun check(target: NotifyTarget): CommunityNotifyCheck = error("not used")
    }

    /** What was planned and cancelled, in order. */
    private val planned = mutableListOf<String>()
    private val followUps = object : FollowUpScheduler {
        override fun schedule() {
            planned += "schedule"
        }
        override fun cancel() {
            planned += "cancel"
        }
    }

    private var signIns = 0
    private var built = 0

    private fun foreground(scope: CoroutineScope, gates: Gates = Gates(), joined: Boolean = true) =
        CommunityForeground({ joined }, { built++; CommunityForeground.Parts(gates) { signIns++ } }, followUps, scope, EmptyCoroutineContext)

    private val closedGates = listOf<(Gates) -> Unit>(
        { it.usesAmber = true },
        { it.switch = false },
        { it.allowed = NotifyPermission.NOT_ALLOWED },
        { it.allowed = NotifyPermission.CHANNEL_BLOCKED },
        { it.target = null },
        { it.rooms = null },
    )

    @Test
    fun backOnScreen_theSessionSignsInAtOnce_inTheBackground() = runTest {
        val foreground = foreground(backgroundScope)
        foreground.onStart(owner)
        assertEquals(0, signIns, "not on the main thread's call")
        runCurrent()
        assertEquals(1, signIns)

        foreground.onStop(owner)
        runCurrent()
        foreground.onStart(owner)
        runCurrent()
        assertEquals(2, signIns, "each time it comes back")
    }

    @Test
    fun offScreen_threeFollowUpsArePlanned_andBackOnScreen_theyGo() = runTest {
        val foreground = foreground(backgroundScope)
        foreground.onStart(owner)
        runCurrent()
        foreground.onStop(owner)
        runCurrent()
        foreground.onStart(owner)
        runCurrent()
        assertEquals(listOf("cancel", "schedule", "cancel"), planned)
    }

    @Test
    fun amber_theSwitchOff_notAllowed_noCommunity_orARefusedKey_signNothingIn_andPlanNoFollowUp() = runTest {
        for (set in closedGates) {
            val foreground = foreground(backgroundScope, Gates().also(set))
            foreground.onStart(owner)
            runCurrent()
            foreground.onStop(owner)
            runCurrent()
        }
        assertEquals(0, signIns)
        assertTrue("schedule" !in planned, "$planned")
    }

    @Test
    fun aPhoneThatNeverJoined_buildsNoHolder_andPlansNothing() = runTest {
        val foreground = foreground(backgroundScope, joined = false)
        foreground.onStart(owner)
        runCurrent()
        foreground.onStop(owner)
        runCurrent()
        assertEquals(0, built, "no holder: it would open the community key store")
        assertEquals(0, signIns)
        assertTrue(planned.isEmpty())
    }

    @Test
    fun leavingAndComingBackBeforeItRan_plansNothing_andSignsInOnce() = runTest {
        val foreground = foreground(backgroundScope)
        foreground.onStart(owner)
        runCurrent()
        foreground.onStop(owner)
        foreground.onStart(owner)
        runCurrent()
        assertEquals(1, signIns)
        assertEquals(listOf("cancel"), planned)
    }

    @Test
    fun aFailingSignIn_leavesTheNextTimeWorking() = runTest {
        var fail = true
        val foreground = CommunityForeground({ true }, { CommunityForeground.Parts(Gates()) { if (fail) error("made-up failure") else signIns++ } }, followUps, backgroundScope, EmptyCoroutineContext)
        foreground.onStart(owner)
        runCurrent()
        fail = false
        foreground.onStop(owner)
        runCurrent()
        foreground.onStart(owner)
        runCurrent()
        assertEquals(1, signIns)
        assertEquals(listOf("cancel", "schedule", "cancel"), planned)
    }

    @Test
    fun leavingWhileTheHolderIsBuilt_signsNothingIn() = runTest {
        lateinit var foreground: CommunityForeground
        // The holder takes its time (the key store); the app left the screen meanwhile.
        val makeParts = { foreground.onStop(owner); built++; CommunityForeground.Parts(Gates()) { signIns++ } }
        foreground = CommunityForeground({ true }, makeParts, followUps, backgroundScope, EmptyCoroutineContext)
        foreground.onStart(owner)
        runCurrent()
        assertEquals(1, built)
        assertEquals(0, signIns, "off screen: a session would stay connected in the background")
    }
}
