package com.cruxcoach.android.communityclient

import android.app.Application
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The app came to the screen ([CommunityAhead.onScreen]): the community's cache file opens ahead
 * of its client, but never on the main thread, not even the check whether a community is joined,
 * and not at all on a phone that never joined. Robolectric, so the test thread is the main looper.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CommunityAheadTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun tearDown() = scope.cancel()

    private fun onMain() = Looper.myLooper() == Looper.getMainLooper()

    @Test
    fun aJoinedCommunity_opensItsFileAhead_offTheMainThread() {
        assertTrue(onMain(), "the activity starts on the main thread")
        val done = CountDownLatch(1)
        val checkedOnMain = mutableListOf<Boolean>()
        val builtOnMain = mutableListOf<Boolean>()
        val ahead = CommunityAhead(
            joined = { checkedOnMain += onMain(); true },
            prebuild = { builtOnMain += onMain(); done.countDown() },
            scope = scope,
        )

        ahead.onScreen()

        assertTrue(done.await(5, TimeUnit.SECONDS), "the file opens ahead")
        assertEquals(listOf(false), checkedOnMain, "the check runs off the main thread")
        assertEquals(listOf(false), builtOnMain, "the key and the file open off the main thread")
    }

    @Test
    fun neverJoined_nothingIsOpened_andNoHolderBuilt() {
        val checked = CountDownLatch(1)
        var built = false
        val ahead = CommunityAhead(
            joined = { checked.countDown(); false },
            prebuild = { built = true },
            scope = scope,
        )

        ahead.onScreen()

        assertTrue(checked.await(5, TimeUnit.SECONDS))
        runBlocking { scope.coroutineContext.job.children.toList().joinAll() }
        assertFalse(built, "no holder, no key store, no file")
    }

    @Test
    fun aFileThatDoesNotOpen_staysHere_andTheNextStartTriesAgain() {
        val tries = CountDownLatch(2)
        val ahead = CommunityAhead(
            joined = { true },
            prebuild = { tries.countDown(); error("key store not ready") },
            scope = scope,
        )

        ahead.onScreen()
        ahead.onScreen()

        assertTrue(tries.await(5, TimeUnit.SECONDS), "a failure ends nothing: the scope still runs")
    }
}
