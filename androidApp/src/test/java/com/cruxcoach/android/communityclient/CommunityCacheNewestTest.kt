package com.cruxcoach.android.communityclient

import android.app.Application
import android.content.Context
import android.os.Looper
import com.cruxcoach.communityclient.CacheView
import com.cruxcoach.communityclient.CommunityEvent
import com.cruxcoach.communityclient.CommunityKinds
import com.cruxcoach.data.CommunityDriverFactory
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlin.test.assertEquals

/**
 * The room list's DM lines from the cache file: per view only the newest events, newest first,
 * all views in one task on the cache's own thread, asked from the main thread; a DM's own entry
 * goes with the DM like its views.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CommunityCacheNewestTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val now = 1_800_000_000L
    private val key = "a1".repeat(32)

    /** The cache's thread, counting the tasks it is given and whether one ran on the main thread. */
    private class CountingDispatcher : CoroutineDispatcher() {
        private val thread = Executors.newSingleThreadExecutor()
        val tasks = AtomicInteger()
        val onMain = AtomicInteger()
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            tasks.incrementAndGet()
            thread.execute {
                if (Looper.myLooper() == Looper.getMainLooper()) onMain.incrementAndGet()
                block.run()
            }
        }
        fun close() = thread.shutdown()
    }

    private val io = CountingDispatcher()

    @Before
    fun clean() = CommunityCacheFiles.deleteAll(context)

    @After
    fun cleanUp() {
        io.close()
        CommunityCacheFiles.deleteAll(context)
    }

    private fun store() = SqlCommunityCache(context, key, "community.example", { now }, io) { name ->
        CommunityDriverFactory.unencryptedForTests(context).createDriver(name)
    }

    private fun event(n: Int, at: Long, room: String) =
        CommunityEvent(n.toString(16).padStart(64, '0'), "c2".repeat(32), at, CommunityKinds.STREAM_MESSAGE, listOf(listOf("h", room)), "m$n", "5a".repeat(64))

    @Test
    fun newest_readsOnlyTheNewestOfEachView_andADmsEntryGoesWithTheDm() = runBlocking {
        val cache = store()
        cache.replace(CacheView.stream(DM_A), (1..5).map { event(it, now - 600 + it, DM_A) })
        cache.replace(CacheView.dmLast(DM_B), listOf(event(9, now - 10, DM_B)))
        // Asked from the main thread, as the tests' thread is.
        assertEquals(Looper.getMainLooper(), Looper.myLooper())
        val before = io.tasks.get()
        val found = cache.newest(listOf(CacheView.stream(DM_A), CacheView.dmLast(DM_B), CacheView.dmLast(DM_A)), limit = 2)
        assertEquals(1, io.tasks.get() - before, "three views, one task")
        assertEquals(0, io.onMain.get(), "never on the main thread")
        assertEquals(listOf(5, 4).map { event(it, now - 600 + it, DM_A) }, found[CacheView.stream(DM_A).key])
        assertEquals(listOf(event(9, now - 10, DM_B)), found[CacheView.dmLast(DM_B).key])
        assertEquals(emptyList(), found[CacheView.dmLast(DM_A).key])

        // The relay no longer lists DM B: its entry goes with it.
        cache.keepRooms(setOf(DM_A))
        assertEquals(emptyList(), cache.load(CacheView.dmLast(DM_B)))
        cache.closeAndWait()
    }

    private companion object {
        const val DM_A = "33333333-0000-4000-8000-0000000000a1"
        const val DM_B = "33333333-0000-4000-8000-0000000000b2"
    }
}
