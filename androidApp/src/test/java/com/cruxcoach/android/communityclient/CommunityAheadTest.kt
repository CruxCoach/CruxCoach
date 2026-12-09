package com.cruxcoach.android.communityclient

import android.app.Application
import android.os.Looper
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The app on and off the screen ([CommunityAhead]): the community's cache file opens ahead of its
 * client, never on the main thread, not even the check whether a community is joined, and not at
 * all on a phone that never joined; leaving the screen closes it, in the order the activity asked;
 * a failure stays inside and never reaches the app's crash handler. Robolectric, so the test thread
 * is the main looper; the steps run on one thread of their own, as on the phone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CommunityAheadTest {
    private val worker = Executors.newSingleThreadExecutor()

    /** What reached the scope's exception handler: on the phone, the app's crash handler. */
    private val uncaught = Collections.synchronizedList(mutableListOf<Throwable>())
    private val scope = CoroutineScope(SupervisorJob() + worker.asCoroutineDispatcher() + CoroutineExceptionHandler { _, e -> uncaught += e })

    private val steps = Collections.synchronizedList(mutableListOf<String>())

    @After
    fun tearDown() {
        scope.cancel()
        worker.shutdownNow()
    }

    private fun onMain() = Looper.myLooper() == Looper.getMainLooper()

    /** Every step asked so far has run. */
    private fun settle() = runBlocking { scope.coroutineContext.job.children.toList().joinAll() }

    private fun ahead(joined: () -> Boolean = { true }, prebuild: () -> Unit = { steps += "open" }) = CommunityAhead(
        joined = joined,
        prebuild = prebuild,
        leave = { steps += "close" },
        scope = scope,
    )

    @Test
    fun aJoinedCommunity_opensItsFileAhead_offTheMainThread() {
        assertTrue(onMain(), "the activity starts on the main thread")
        val checkedOnMain = mutableListOf<Boolean>()
        val openedOnMain = mutableListOf<Boolean>()

        ahead(joined = { checkedOnMain += onMain(); true }, prebuild = { openedOnMain += onMain() }).onScreen()
        settle()

        assertEquals(listOf(false), checkedOnMain, "the check runs off the main thread")
        assertEquals(listOf(false), openedOnMain, "the key and the file open off the main thread")
    }

    @Test
    fun neverJoined_nothingIsOpened_noHolderBuilt_andLeavingClosesNothing() {
        val ahead = ahead(joined = { false })

        ahead.onScreen()
        ahead.offScreen()
        settle()

        assertEquals(emptyList(), steps, "no holder, no key store, no file")
    }

    @Test
    fun leavingTheScreen_closesWhatTheStartOpened_andTheNextStartOpensAgain() {
        val ahead = ahead()

        ahead.onScreen()
        settle()
        ahead.offScreen()
        settle()
        ahead.onScreen()
        settle()

        assertEquals(listOf("open", "close", "open"), steps)
    }

    @Test
    fun aStartAndAQuickLeave_inTheirOrder_leaveNothingOpen() {
        val ahead = ahead()
        val busy = CountDownLatch(1)
        // The worker is busy (a slow step before): both steps wait, then run in the order asked.
        worker.execute { busy.await(5, TimeUnit.SECONDS) }

        ahead.onScreen()
        ahead.offScreen()
        busy.countDown()
        settle()

        assertEquals(emptyList(), steps, "gone again before the start ran: nothing opened, nothing to close")

        ahead.onScreen()
        settle()
        ahead.offScreen()
        ahead.onScreen()
        ahead.offScreen()
        settle()
        assertEquals("close", steps.last(), "whatever ran, the last step closes")
    }

    @Test
    fun aFileThatDoesNotOpen_neverReachesTheCrashHandler_andTheNextStartTriesAgain() {
        var tries = 0
        val ahead = ahead(prebuild = { tries++; error("key store not ready") })

        ahead.onScreen()
        settle()
        ahead.onScreen()
        settle()

        assertEquals(emptyList(), uncaught.map { it.message }, "caught where it happened: the app does not crash on start")
        assertEquals(2, tries, "the next start tries again")
    }
}
