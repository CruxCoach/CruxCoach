package com.cruxcoach.android.communityclient

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteCantOpenDatabaseException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseLockedException
import android.database.sqlite.SQLiteDiskIOException
import android.database.sqlite.SQLiteFullException
import android.os.Looper
import com.cruxcoach.communityclient.CacheView
import com.cruxcoach.communityclient.CommunityEvent
import com.cruxcoach.communityclient.CommunityKinds
import com.cruxcoach.communityclient.MentionCandidate
import com.cruxcoach.data.CommunityDriverFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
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
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The community cache on disk (#73): one file per community key that another key never reads,
 * reopened by the same key; a corrupt file or one of another schema made again instead of a
 * crash; every key's file deleted on removal; the disk work off the main thread; logs that say
 * what happened but not what the file holds. The composer drafts in the same file: kept with
 * their mentions, within their limits, gone with a room, another key or community, and the file.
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
        assertTrue(ours.all { it.startsWith("event=cache_recreated attempt=") || OPEN_LINE.matches(it) }, ours.toString())
        assertTrue(ShadowLog.getLogs().none { log -> listOf("Treffpunkt", ROOM, keyA, keyB).any { it in (log.msg ?: "") } })
    }

    /**
     * Device round 2, D2-2: offline, the list stayed empty for 2.6 s on a cold start until the
     * file was open. Each open says in one line where that time went (the key, the file with its
     * first statement apart, the prepare), in numbers only.
     */
    @Test
    fun eachOpen_logsOneLine_whereItsTimeWent_numbersOnly() = runBlocking {
        val s = SqlCommunityCache(context, keyA, "community.example", { now }) { name ->
            keyMs = 7
            val factory = CommunityDriverFactory.unencryptedForTests(context)
            factory.createDriver(name).also { firstStatementMs = factory.firstStatementMs }
        }
        s.load(CacheView.ROOMS)
        s.replace(CacheView.stream(ROOM), listOf(event(1, now, text = "Treffpunkt Halle Nord")))
        s.load(CacheView.stream(ROOM))
        s.closeAndWait()
        val lines = ShadowLog.getLogsForTag("CommunityCache")
        assertEquals(1, lines.size, "one line per open, not per use: ${lines.map { it.msg }}")
        assertEquals(android.util.Log.INFO, lines.single().type)
        assertTrue(
            Regex("""event=cache_open attempt=1 key_ms=7 open_ms=\d+ first_statement_ms=\d+ prepare_ms=\d+ total_ms=\d+""").matches(lines.single().msg),
            lines.single().msg,
        )
        assertLogsSayNothingOfTheContent()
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

    /** Full storage, or a key store that is not up yet: the file is fine, and what the user wrote in it stays. */
    @Test
    fun aFileThatDoesNotOpenJustNow_staysWithItsDrafts() = runBlocking {
        store(keyA).run { putDraft(DraftKey(ROOM), draft("Treffpunkt Halle Nord")); closeAndWait() }
        val passing = listOf(
            SQLiteFullException("database or disk is full"), SQLiteDiskIOException("disk I/O error"),
            SQLiteCantOpenDatabaseException("unable to open database file"), SQLiteDatabaseLockedException("database is locked"),
            CacheKeyException(IllegalStateException("key store")),
        )
        for (problem in passing) {
            val s = SqlCommunityCache(context, keyA, "community.example", { now }) { throw problem }
            assertTrue(s.drafts().isEmpty(), "nothing to read now")
            s.putDraft(DraftKey(ROOM), draft("later"))
            assertTrue(s.load(CacheView.ROOMS).isEmpty())
            s.closeAndWait()
            assertTrue(file(keyA).exists(), problem.javaClass.simpleName)
        }
        val again = store(keyA)
        assertEquals("Treffpunkt Halle Nord", again.drafts().getValue(DraftKey(ROOM)).text)
        again.closeAndWait()
        assertTrue(ShadowLog.getLogs().none { "Treffpunkt" in (it.msg ?: "") })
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

    private fun draft(text: String, at: Long = now, vararg mentions: MentionCandidate) = ComposerDraft(text, mentions.toList(), at)

    @Test
    fun drafts_comeBackFromTheFile_withTheirMentions_andAnyText() = runBlocking {
        val anna = MentionCandidate("a7".repeat(32), "Anna Müller")
        val bot = MentionCandidate("b8".repeat(32), "Ölgötz [bot] \"x\" \\ 🧗")
        val inRoom = draft("@Anna Müller Grüße aus der Halle 🧗\u200d♀️\nzweite Zeile\t\"zitiert\" \\ مرحبا", now - 5, anna, bot)
        val inThread = draft("Antwort im Thread", now - 3)
        val inDm = draft("x", now - 1, MentionCandidate("c9".repeat(32), ""))
        store(keyA).run {
            putDraft(DraftKey(ROOM), inRoom)
            putDraft(DraftKey(ROOM, "f".repeat(64)), inThread)
            putDraft(DraftKey(OTHER), inDm)
            closeAndWait()
        }
        store(keyA).run {
            assertEquals(mapOf(DraftKey(ROOM) to inRoom, DraftKey(ROOM, "f".repeat(64)) to inThread, DraftKey(OTHER) to inDm), drafts())
            // Written again: the newer text replaces the older, one row per composer.
            putDraft(DraftKey(ROOM), draft("neu", now))
            assertEquals(draft("neu", now), drafts()[DraftKey(ROOM)])
            assertEquals(3, drafts().size)
            closeAndWait()
        }
    }

    @Test
    fun drafts_anotherKeyOrCommunity_findsNone() = runBlocking {
        store(keyA).run { putDraft(DraftKey(ROOM), draft("geheim")); closeAndWait() }
        store(keyA, host = "other.example").run {
            assertTrue(drafts().isEmpty())
            putDraft(DraftKey(ROOM), draft("dort"))
            closeAndWait()
        }
        store(keyA).run {
            assertTrue(drafts().isEmpty(), "the first community's draft went with the switch, not kept aside")
            closeAndWait()
        }
        store(keyA.take(16) + "d3".repeat(24)).run {
            assertTrue(drafts().isEmpty())
            closeAndWait()
        }
    }

    @Test
    fun drafts_onOpen_theNewest100_ofTheLast30Days_within1000000Characters() = runBlocking {
        store(keyA).run {
            // 101 drafts one second apart, and one 31 days old.
            for (n in 0..100) putDraft(DraftKey("room$n"), draft("t$n", now - 1_000 + n))
            putDraft(DraftKey(OTHER, "old"), draft("alt", now - 31 * 86_400L))
            closeAndWait()
        }
        store(keyA).run {
            val kept = drafts()
            assertEquals(100, kept.size)
            assertTrue(DraftKey("room0") !in kept, "the oldest of the 101 went")
            assertTrue(DraftKey(OTHER, "old") !in kept, "older than 30 days")
            closeAndWait()
        }
        CommunityCacheFiles.deleteAll(context)
        val long = "x".repeat(DraftLimits.MAX_CHARS)
        store(keyA).run {
            // Eleven of the longest a draft may be: the ten newest fill 1 000 000 characters.
            for (n in 0..10) putDraft(DraftKey("room$n"), draft(long, now - 100 + n))
            closeAndWait()
        }
        store(keyA).run {
            val kept = drafts()
            assertEquals((1..10).map { DraftKey("room$it") }.toSet(), kept.keys)
            assertEquals(DraftLimits.MAX_TOTAL_CHARS, kept.values.sumOf { it.text.length.toLong() })
            closeAndWait()
        }
    }

    @Test
    fun aDraftLongerThan100000Characters_isNotKept_andTakesTheOlderTextAlong() = runBlocking {
        val s = store(keyA)
        s.putDraft(DraftKey(ROOM), draft("kurz"))
        s.putDraft(DraftKey(ROOM), draft("y".repeat(DraftLimits.MAX_CHARS + 1)))
        assertTrue(s.drafts().isEmpty())
        s.putDraft(DraftKey(ROOM), draft("y".repeat(DraftLimits.MAX_CHARS)))
        assertEquals(DraftLimits.MAX_CHARS, s.drafts().getValue(DraftKey(ROOM)).text.length)
        s.closeAndWait()
    }

    @Test
    fun drafts_goWithTheirRoom_withTheRoomsTheUserIsNoLongerIn_andWithTheFile() = runBlocking {
        val s = store(keyA)
        s.putDraft(DraftKey(ROOM), draft("a"))
        s.putDraft(DraftKey(ROOM, "f".repeat(64)), draft("b"))
        s.putDraft(DraftKey(OTHER), draft("c"))
        s.putDraft(DraftKey(OTHER, "e".repeat(64)), draft("d"))
        s.deleteDraft(DraftKey(OTHER, "e".repeat(64)))
        assertEquals(setOf(DraftKey(ROOM), DraftKey(ROOM, "f".repeat(64)), DraftKey(OTHER)), s.drafts().keys)
        // Leaving a room: its drafts and those of its threads.
        s.clearRoomDrafts(ROOM)
        assertEquals(setOf(DraftKey(OTHER)), s.drafts().keys)
        // The room list alone takes no draft: an open room it still shows keeps them.
        s.putDraft(DraftKey(ROOM), draft("e"))
        s.keepRooms(setOf(ROOM))
        assertEquals(setOf(DraftKey(ROOM), DraftKey(OTHER)), s.drafts().keys)
        // The relay's list no longer has the user in OTHER (left on another device, or removed),
        // though it may still show it as an open room: its drafts go, also with nothing cached.
        s.putDraft(DraftKey(OTHER, "e".repeat(64)), draft("f"))
        s.keepMemberRooms(setOf(ROOM))
        assertEquals(setOf(DraftKey(ROOM)), s.drafts().keys)

        // "Remove from device", "Leave" and forgetting the community delete the file, drafts and all.
        val scope = CoroutineScope(Job())
        s.close(scope)
        CommunityLocalData.wipeCaches(context, scope)
        withContext(CommunityCacheFiles.io) { }
        assertFalse(file(keyA).exists())
        assertTrue(store(keyA).let { again -> again.drafts().also { again.closeAndWait() } }.isEmpty())
        scope.cancel()
    }

    /** A draft written on the way out (going to the background, a switch of key) is asked for just before the file closes. */
    @Test
    fun aDraftWriteAskedBeforeClose_landsOnDisk_andWorkAskedAfter_fails() = runBlocking {
        val s = store(keyA)
        s.drafts()
        val scope = CoroutineScope(Job())
        scope.launch(CommunityCacheFiles.io) { s.putDraft(DraftKey(ROOM), draft("noch schnell")) }
        s.close(scope)
        val late = runCatching { s.putDraft(DraftKey(OTHER), draft("zu spät")) }
        assertTrue(late.exceptionOrNull() is IllegalStateException, late.toString())
        scope.cancel()

        store(keyA).run {
            assertEquals(mapOf(DraftKey(ROOM) to draft("noch schnell")), drafts())
            closeAndWait()
        }
    }

    /**
     * The client's drafts on the real file, in the holder's order: read once, rooms the user is no
     * longer in leave memory too, and on close what waits lands before the file closes.
     */
    @Test
    fun theClientsDrafts_onTheFile_followTheRoomsTheUserIsIn_andLandBeforeTheFileCloses() = runBlocking {
        val s = store(keyA)
        s.putDraft(DraftKey(OTHER), draft("vorher"))
        val scope = CoroutineScope(Job())
        val memory = CommunityDrafts(s, scope, { now }).also { kept ->
            s.onMemberRooms = kept::keepMemberRooms
            kept.load()
        }
        withContext(CommunityCacheFiles.io) { }
        assertEquals("vorher", memory.get(DraftKey(OTHER))?.text)
        val bea = MentionCandidate(keyB, "Bea")
        memory.put(DraftKey(ROOM), "auf dem Weg raus @Bea", listOf(bea))
        // The relay still lists OTHER, but no longer with the user in it.
        s.keepRooms(setOf(ROOM, OTHER))
        assertEquals("vorher", memory.get(DraftKey(OTHER))?.text)
        s.keepMemberRooms(setOf(ROOM))
        assertNull(memory.get(DraftKey(OTHER)))
        // closeClient: the drafts first, then the file, well within the 500 ms the write waits.
        memory.close()
        s.close(scope)
        withContext(CommunityCacheFiles.io) { }
        scope.cancel()
        store(keyA).run {
            assertEquals(mapOf(DraftKey(ROOM) to ComposerDraft("auf dem Weg raus @Bea", listOf(bea), now)), drafts())
            closeAndWait()
        }
    }

    @Test
    fun aVersion1File_opensEmpty_withTheDraftTable() = runBlocking {
        // A file of the schema before drafts, with a cached message.
        file(keyA).parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(file(keyA), null).use { db ->
            db.execSQL("CREATE TABLE cached_event (view_key TEXT NOT NULL, slot TEXT NOT NULL, room TEXT NOT NULL, created_at INTEGER NOT NULL, saved_at INTEGER NOT NULL, json TEXT NOT NULL, PRIMARY KEY (view_key, slot))")
            db.execSQL("CREATE TABLE cache_meta (meta_key TEXT NOT NULL PRIMARY KEY, meta_value TEXT NOT NULL)")
            db.execSQL("INSERT INTO cached_event VALUES ('stream:$ROOM', '1', '$ROOM', $now, $now, '${event(1, now).toJson()}')")
            db.execSQL("INSERT INTO cache_meta VALUES ('pubkey', '$keyA'), ('host', 'community.example')")
            db.version = 1
        }
        val s = store(keyA)
        assertTrue(s.load(CacheView.stream(ROOM)).isEmpty(), "emptied once by the new schema")
        assertTrue(s.drafts().isEmpty())
        s.putDraft(DraftKey(ROOM), draft("geht"))
        assertEquals(setOf(DraftKey(ROOM)), s.drafts().keys)
        s.closeAndWait()
        assertTrue(ShadowLog.getLogsForTag("CommunityCache").none { it.msg?.startsWith("event=cache_recreated") == true }, "upgraded, not deleted")
    }

    @Test
    fun drafts_andACorruptFile_theLogsSayNothingOfTheirText() = runBlocking {
        file(keyA).parentFile?.mkdirs()
        file(keyA).writeBytes(ByteArray(8192) { (it * 7).toByte() })
        val s = store(keyA)
        s.putDraft(DraftKey(ROOM), draft("Treffpunkt Halle Nord", now, MentionCandidate(keyB, "Treffpunkt")))
        assertEquals(1, s.drafts().size)
        s.closeAndWait()
        assertLogsSayNothingOfTheContent()
    }

    private companion object {
        const val ROOM = "6d0f3a52-1c7e-4b9a-9f20-3e5a7c1b2d40"

        /** An open's line: numbers only, -1 for a step the opener did not measure. */
        val OPEN_LINE = Regex("""event=cache_open attempt=[12] key_ms=-?\d+ open_ms=\d+ first_statement_ms=-?\d+ prepare_ms=\d+ total_ms=\d+""")
        const val OTHER = "3e7b1d95-2a4c-4e8f-a3b6-5d9c1e7f2a64"
    }
}
