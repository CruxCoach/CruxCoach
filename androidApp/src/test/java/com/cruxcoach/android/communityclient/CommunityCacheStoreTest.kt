package com.cruxcoach.android.communityclient

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.Looper
import com.cruxcoach.communityclient.CacheView
import com.cruxcoach.communityclient.CommunityEvent
import com.cruxcoach.communityclient.CommunityKinds
import com.cruxcoach.data.CommunityDriverFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The community cache on disk (#73): one file per community key that another key never reads,
 * reopened by the same key; a corrupt file or one of another schema made again instead of a
 * crash; every key's file deleted on removal; the disk work off the main thread; logs that say
 * what happened but not what the file holds.
 *
 * Robolectric has no SQLCipher library, so the files here are plain SQLite
 * ([CommunityDriverFactory.unencryptedForTests]); the key derivation is checked in
 * DbKeyDerivationTest, and the encrypted open only on a device.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CommunityCacheStoreTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val now = 1_800_000_000L
    private val keyA = "a1".repeat(32)
    private val keyB = "b0".repeat(32)
    private val opens = mutableListOf<Boolean>()

    @Before
    fun clean() {
        CommunityCacheFiles.deleteAll(context)
        ShadowLog.clear()
    }

    @After
    fun cleanUp() = CommunityCacheFiles.deleteAll(context)

    private fun store(key: String, host: String = "community.example", at: Long = now) =
        SqlCommunityCache(context, key, host, { at }) { name ->
            opens += Looper.myLooper() == Looper.getMainLooper()
            CommunityDriverFactory.unencryptedForTests(context).createDriver(name)
        }

    private fun event(n: Int, at: Long, kind: Int = CommunityKinds.STREAM_MESSAGE, room: String = ROOM, text: String = "m$n", pubkey: String = "c2".repeat(32)) =
        CommunityEvent(n.toString(16).padStart(64, '0'), pubkey, at, kind, listOf(listOf("h", room)), text, "5a".repeat(64))

    private fun file(key: String) = context.getDatabasePath(CommunityCacheFiles.fileName(key))

    @Test
    fun theSameKey_reopensItsFile_withWhatItSaved_newestFirst() = runBlocking {
        val first = store(keyA)
        first.replace(CacheView.stream(ROOM), listOf(event(1, now - 60), event(2, now - 30)))
        first.closeAndWait()

        val again = store(keyA)
        assertEquals(listOf(event(2, now - 30), event(1, now - 60)), again.load(CacheView.stream(ROOM)))
        assertEquals("cruxcoach_community_${keyA.take(16)}.db", CommunityCacheFiles.fileName(keyA))
        assertTrue(file(keyA).exists())
        again.closeAndWait()
    }

    @Test
    fun twoKeys_twoFiles_andNeitherSeesTheOthersRooms() = runBlocking {
        val a = store(keyA)
        a.replace(CacheView.ROOMS, listOf(event(1, now - 60, kind = CommunityKinds.GROUP_METADATA)))
        a.closeAndWait()
        val b = store(keyB)
        assertTrue(b.load(CacheView.ROOMS).isEmpty())
        b.replace(CacheView.ROOMS, listOf(event(2, now - 60, kind = CommunityKinds.GROUP_METADATA)))
        b.closeAndWait()

        assertNotEquals(file(keyA), file(keyB))
        assertTrue(file(keyA).exists() && file(keyB).exists())
        assertEquals(listOf(1), store(keyA).let { s -> s.load(CacheView.ROOMS).map { it.id.toInt(16) }.also { s.closeAndWait() } })
    }

    @Test
    fun aKeyWithTheSameFirst16Hex_orAnotherCommunity_findsTheFileEmpty() = runBlocking {
        val twin = keyA.take(16) + "d3".repeat(24)
        assertEquals(CommunityCacheFiles.fileName(keyA), CommunityCacheFiles.fileName(twin))
        store(keyA).run { replace(CacheView.ROOMS, listOf(event(1, now))); closeAndWait() }
        store(twin).run {
            assertTrue(load(CacheView.ROOMS).isEmpty(), "another key never reads it")
            closeAndWait()
        }
        store(keyA).run {
            assertTrue(load(CacheView.ROOMS).isEmpty(), "and the first key's rows are gone, not kept aside")
            replace(CacheView.ROOMS, listOf(event(2, now)))
            closeAndWait()
        }
        store(keyA, host = "other.example").run {
            assertTrue(load(CacheView.ROOMS).isEmpty())
            closeAndWait()
        }
    }

    @Test
    fun aCorruptFile_isMadeAgain_notFatal_andTheLogSaysNothingOfItsContent() = runBlocking {
        file(keyA).parentFile?.mkdirs()
        file(keyA).writeBytes(ByteArray(8192) { (it * 7).toByte() })
        val s = store(keyA)
        assertTrue(s.load(CacheView.stream(ROOM)).isEmpty())
        s.replace(CacheView.stream(ROOM), listOf(event(1, now, text = "Treffpunkt Halle Nord")))
        assertEquals(1, s.load(CacheView.stream(ROOM)).size)
        s.closeAndWait()
        assertLogsSayNothingOfTheContent()
    }

    private fun assertLogsSayNothingOfTheContent() {
        val ours = ShadowLog.getLogsForTag("CommunityCache").map { it.msg ?: "" }
        assertTrue(ours.all { it.startsWith("event=cache_recreated attempt=") }, ours.toString())
        assertTrue(ShadowLog.getLogs().none { log -> listOf("Treffpunkt", ROOM, keyA, keyB).any { it in (log.msg ?: "") } })
    }

    @Test
    fun aFileOfAnotherSchema_isMadeAgain() = runBlocking {
        // A newer app's file: its own table and a higher schema version.
        file(keyA).parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(file(keyA), null).use { db ->
            db.execSQL("CREATE TABLE cached_event (whatever TEXT)")
            db.execSQL("CREATE TABLE future_table (x INTEGER)")
            db.version = 99
        }
        val s = store(keyA)
        assertTrue(s.load(CacheView.ROOMS).isEmpty())
        s.replace(CacheView.ROOMS, listOf(event(1, now)))
        assertEquals(1, s.load(CacheView.ROOMS).size)
        s.closeAndWait()

        // A file at version 0 with a table in the way: it does not open, so it is deleted and made again.
        SQLiteDatabase.openOrCreateDatabase(file(keyB), null).use { db -> db.execSQL("CREATE TABLE cached_event (whatever TEXT)") }
        val b = store(keyB)
        b.replace(CacheView.ROOMS, listOf(event(2, now, text = "Treffpunkt")))
        assertEquals(1, b.load(CacheView.ROOMS).size)
        b.closeAndWait()
        assertTrue(ShadowLog.getLogsForTag("CommunityCache").any { it.msg?.startsWith("event=cache_recreated attempt=1") == true })
        assertLogsSayNothingOfTheContent()
    }

    @Test
    fun removal_deletesTheFilesOfEveryKey_andNoOtherDatabase() = runBlocking {
        store(keyA).run { replace(CacheView.ROOMS, listOf(event(1, now))); closeAndWait() }
        val open = store(keyB).apply { replace(CacheView.ROOMS, listOf(event(2, now))) }
        val other = context.getDatabasePath("cruxcoach.db").apply { parentFile?.mkdirs(); writeText("not ours") }
        File(file(keyA).path + "-wal").writeText("journal")

        // As "Remove from device", "Leave" and forgetting the community do: the open file closes first.
        val scope = CoroutineScope(Job())
        open.close(scope)
        CommunityLocalData.wipeCaches(context, scope)
        withContext(CommunityCacheFiles.io) { }

        assertTrue(context.databaseList().none { it.startsWith("cruxcoach_community_") }, context.databaseList().toList().toString())
        assertTrue(other.exists())
        // The closed cache never opens its file again: a late write fails, and the client reads that as empty.
        assertFailsWith<IllegalStateException> { open.load(CacheView.ROOMS) }
        assertFalse(file(keyB).exists())
        scope.cancel()
    }

    @Test
    fun profiles_oneRowPerPerson_theNewestWins_andTheSavedLastAreKept() = runBlocking {
        val s = store(keyA)
        val p1 = event(1, now - 100, kind = CommunityKinds.PROFILE, pubkey = keyA)
        val p1old = event(2, now - 500, kind = CommunityKinds.PROFILE, pubkey = keyA)
        val p2 = event(3, now - 50, kind = CommunityKinds.PROFILE, pubkey = keyB)
        s.add(CacheView.PROFILES, listOf(p1), keep = 10)
        s.add(CacheView.PROFILES, listOf(p1old, p2), keep = 10)
        assertEquals(setOf(p1, p2), s.load(CacheView.PROFILES).toSet())
        s.add(CacheView.PROFILES, listOf(event(4, now - 10, kind = CommunityKinds.PROFILE, pubkey = "e4".repeat(32))), keep = 2)
        assertEquals(2, s.load(CacheView.PROFILES).size)
        s.closeAndWait()
    }

    @Test
    fun keepRooms_dropsTheViewsOfRoomsTheRelayNoLongerShows() = runBlocking {
        val s = store(keyA)
        s.replace(CacheView.ROOMS, listOf(event(1, now)))
        s.replace(CacheView.stream(ROOM), listOf(event(2, now)))
        s.replace(CacheView.thread(ROOM, "f".repeat(64)), listOf(event(3, now)))
        s.replace(CacheView.forum(OTHER), listOf(event(4, now, room = OTHER)))
        s.keepRooms(setOf(OTHER))
        assertTrue(s.load(CacheView.stream(ROOM)).isEmpty())
        assertTrue(s.load(CacheView.thread(ROOM, "f".repeat(64))).isEmpty())
        assertEquals(1, s.load(CacheView.forum(OTHER)).size)
        assertEquals(1, s.load(CacheView.ROOMS).size)
        s.closeAndWait()
    }

    @Test
    fun onOpen_roomsWithNothingOfTheLast30Days_go() = runBlocking {
        store(keyA, at = now).run {
            replace(CacheView.ROOMS, listOf(event(1, now - 86_400, kind = CommunityKinds.GROUP_METADATA)))
            replace(CacheView.stream(ROOM), listOf(event(2, now - 86_400)))
            replace(CacheView.stream(OTHER), listOf(event(3, now - 86_400, room = OTHER), event(4, now + 20 * 86_400L, room = OTHER)))
            closeAndWait()
        }
        // 40 days later: ROOM's newest message is 41 days old, OTHER's 20.
        store(keyA, at = now + 40 * 86_400L).run {
            assertTrue(load(CacheView.stream(ROOM)).isEmpty(), "nothing of the last 30 days")
            assertEquals(2, load(CacheView.stream(OTHER)).size)
            assertEquals(1, load(CacheView.ROOMS).size, "the room list stays until the relay's replaces it")
            closeAndWait()
        }
    }

    @Test
    fun theDiskWork_runsOffTheMainThread() = runBlocking {
        val s = store(keyA)
        // runBlocking here runs on the test's main looper thread.
        assertTrue(Looper.myLooper() == Looper.getMainLooper())
        s.replace(CacheView.ROOMS, listOf(event(1, now)))
        s.load(CacheView.ROOMS)
        s.closeAndWait()
        assertEquals(listOf(false), opens, "the file opened once, off the main thread")
    }

    private companion object {
        const val ROOM = "6d0f3a52-1c7e-4b9a-9f20-3e5a7c1b2d40"
        const val OTHER = "3e7b1d95-2a4c-4e8f-a3b6-5d9c1e7f2a64"
    }
}
