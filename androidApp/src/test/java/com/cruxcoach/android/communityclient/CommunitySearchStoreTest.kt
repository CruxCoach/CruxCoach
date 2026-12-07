package com.cruxcoach.android.communityclient

import android.app.Application
import android.content.Context
import com.cruxcoach.communityclient.CacheView
import com.cruxcoach.communityclient.CommunityEvent
import com.cruxcoach.communityclient.CommunityKinds
import com.cruxcoach.data.CommunityDriverFactory
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Offline search in the cache file (S15): the room views whose stored events hold the pattern,
 * ASCII case aside, in one room when asked, the views with the newest events first; never the
 * room list or the profiles; nothing of what was searched in the log.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CommunitySearchStoreTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val now = 1_800_000_000L
    private val key = "c4".repeat(32)
    private val room = "6d0f3a52-1c7e-4b9a-9f20-3e5a7c1b2d40"
    private val other = "7e1f4b63-2d8f-4cab-8f31-4f6b8d2c3e51"

    @Before
    fun clean() {
        CommunityCacheFiles.deleteAll(context)
        ShadowLog.clear()
    }

    @After
    fun cleanUp() = CommunityCacheFiles.deleteAll(context)

    private fun store() = SqlCommunityCache(context, key, "community.example", { now }) { name ->
        CommunityDriverFactory.unencryptedForTests(context).createDriver(name)
    }

    private fun event(n: Int, at: Long, text: String, inRoom: String = room, kind: Int = CommunityKinds.STREAM_MESSAGE) =
        CommunityEvent(n.toString(16).padStart(64, '0'), "c2".repeat(32), at, kind, listOf(listOf("h", inRoom)), text, "5a".repeat(64))

    @Test
    fun theRoomViewsHoldingThePattern_newestFirst_inOneRoomWhenAsked() = runBlocking {
        val s = store()
        val root = event(3, now - 50, "Wer kommt zum KILTERBOARD?")
        s.replace(CacheView.stream(room), listOf(event(1, now - 100, "Kilterboard heute"), event(2, now - 90, "Tape")))
        s.replace(CacheView.thread(room, root.id), listOf(root, event(4, now - 40, "ich")))
        s.replace(CacheView.forum(other), listOf(event(5, now - 10, "kilterboard-Treff", inRoom = other, kind = CommunityKinds.FORUM_POST)))
        s.replace(CacheView.stream(other), listOf(event(6, now - 5, "nichts davon", inRoom = other)))
        s.replace(CacheView.ROOMS, listOf(event(7, now, "kilterboard", kind = CommunityKinds.GROUP_METADATA)))
        s.replace(CacheView.PROFILES, listOf(event(8, now, """{"name":"kilterboard"}""", kind = CommunityKinds.PROFILE)))

        assertEquals(
            listOf(CacheView.forum(other), CacheView.thread(room, root.id), CacheView.stream(room)),
            s.viewsMatching("%kilterboard%", null, 40),
        )
        assertEquals(listOf(CacheView.thread(room, root.id), CacheView.stream(room)), s.viewsMatching("%Kilterboard%", room, 40))
        assertEquals(listOf(CacheView.forum(other)), s.viewsMatching("%kilterboard%", null, 1))
        assertTrue(s.viewsMatching("%bouldern%", null, 40).isEmpty())
        s.closeAndWait()
        assertTrue(ShadowLog.getLogs().none { "kilterboard" in (it.msg ?: "").lowercase() })
    }
}
