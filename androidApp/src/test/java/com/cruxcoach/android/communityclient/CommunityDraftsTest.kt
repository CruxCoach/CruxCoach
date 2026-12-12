package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.MentionCandidate
import com.cruxcoach.communityclient.UnixClock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The file, as the drafts see it: what it holds and every write in order. */
internal class FakeDraftStore(initial: Map<DraftKey, ComposerDraft> = emptyMap()) : DraftStore {
    val held = LinkedHashMap(initial)
    val ops = mutableListOf<String>()
    var loads = 0
    var failing: Exception? = null

    /** The read waits for this, like a file that opens slowly. */
    var gate: CompletableDeferred<Unit>? = null

    override suspend fun drafts(): Map<DraftKey, ComposerDraft> {
        loads++
        failing?.let { throw it }
        val read = HashMap(held)
        // Read, but not in memory yet.
        gate?.await()
        return read
    }

    override suspend fun putDraft(key: DraftKey, draft: ComposerDraft) {
        failing?.let { throw it }
        ops += "put ${key.room}/${key.root} ${draft.text.length}"
        held[key] = draft
    }

    override suspend fun deleteDraft(key: DraftKey) {
        failing?.let { throw it }
        ops += "delete ${key.room}/${key.root}"
        held.remove(key)
    }

    override suspend fun clearRoomDrafts(room: String) {
        failing?.let { throw it }
        ops += "clearRoom $room"
        held.keys.removeAll { it.room == room }
    }
}

/**
 * The drafts of one community client: read once, nothing before that replacing or deleting the
 * file's drafts, writes 0.5 s later and together, a cleared draft deleted at once and never
 * brought back by a write still waiting, written at once when the app goes to the background and
 * before the file closes, rooms left or gone take their drafts along, the limits held in memory
 * too, and a broken file loses a draft but never the app or a log line with its text.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CommunityDraftsTest {
    private var now = 1_800_000_000L
    private val logs = mutableListOf<String>()
    private val room = DraftKey("6d0f3a52")
    private val thread = DraftKey("6d0f3a52", "f".repeat(64))
    private val dm = DraftKey("dm-3e7b1d95")
    private val anna = MentionCandidate("a7".repeat(32), "Anna", pickerLabel = "Anna · a7a7")

    private fun TestScope.drafts(store: FakeDraftStore, load: Boolean = true): CommunityDrafts {
        val io = StandardTestDispatcher(testScheduler)
        return CommunityDrafts(store, CoroutineScope(io), UnixClock { now }, io, log = { logs += it }).also { if (load) it.load() }
    }

    @Test
    fun theFilesDrafts_areReadOnce_andShowOnceLoaded() = runTest {
        val store = FakeDraftStore(mapOf(room to ComposerDraft("alt", listOf(MentionCandidate(anna.pubkey, anna.label)), now - 60)))
        val drafts = drafts(store)
        assertFalse(drafts.loaded.value)
        assertNull(drafts.get(room))
        runCurrent()
        assertTrue(drafts.loaded.value)
        assertEquals(ComposerDraft("alt", listOf(MentionCandidate(anna.pubkey, anna.label)), now - 60), drafts.get(room))
        advanceUntilIdle()
        assertEquals(1, store.loads)
        assertTrue(store.ops.isEmpty(), "reading writes nothing")
    }

    /**
     * Device round 3c, G3c-4: a cold start showed the composer before the drafts were read, and a
     * key pressed then replaced the stored draft for good. Before the load a change goes in after
     * the file's draft (or keeps it, going on from it), a clear or a send leaves it, nothing reaches
     * the file until it was read, and a room left still takes its drafts along.
     */
    @Test
    fun beforeTheLoad_nothingReplacesOrDeletesTheFilesDraft() = runTest {
        val topic = DraftKey("6d0f3a52", "e".repeat(64))
        val bea = MentionCandidate("b8".repeat(32), "Bea")
        val store = FakeDraftStore(
            mapOf(
                room to ComposerDraft("alt im Raum @Anna", listOf(MentionCandidate(anna.pubkey, anna.label)), now - 60),
                thread to ComposerDraft("alt im Thread", updatedAt = now - 60),
                dm to ComposerDraft("alt in der DM", updatedAt = now - 60),
                topic to ComposerDraft("alt im Thema", updatedAt = now - 60),
                DraftKey("left") to ComposerDraft("weg", updatedAt = now - 60),
            ),
        ).apply { gate = CompletableDeferred() }
        val drafts = drafts(store)
        runCurrent()
        drafts.put(room, "neu @Bea", listOf(bea))
        // Sent, or an empty field sent with pictures only.
        drafts.clear(thread)
        // Typed and emptied again.
        drafts.put(dm, "x", emptyList())
        drafts.put(dm, " ", emptyList())
        drafts.put(topic, "alt im Thema, weiter", emptyList())
        drafts.forgetRoom("left")
        // The app goes to the background, and the file takes long to open.
        drafts.flush()
        advanceTimeBy(4 * CommunityDrafts.WRITE_DELAY_MS)
        runCurrent()
        assertEquals(listOf("clearRoom left"), store.ops, "nothing else reaches the file before it was read")

        store.gate?.complete(Unit)
        advanceUntilIdle()
        val both = ComposerDraft("alt im Raum @Anna\n\nneu @Bea", listOf(MentionCandidate(anna.pubkey, anna.label), MentionCandidate(bea.pubkey, bea.label)), now)
        assertEquals(both, drafts.get(room))
        assertEquals("alt im Thread", drafts.get(thread)?.text)
        assertEquals("alt in der DM", drafts.get(dm)?.text)
        assertEquals("alt im Thema, weiter", drafts.get(topic)?.text)
        assertNull(drafts.get(DraftKey("left")))
        assertEquals(setOf(dm.room, room.room), drafts.rooms.value)
        assertEquals(setOf(room, thread, dm, topic), store.held.keys)
        assertEquals(both, store.held[room])
        assertEquals("alt im Thema, weiter", store.held[topic]?.text)
        assertEquals(3, store.ops.size, "the two changed ones, written once after the read")
    }

    @Test
    fun changes_areWritten500msLater_severalInOneWrite_withTheirMentions() = runTest {
        val store = FakeDraftStore()
        val drafts = drafts(store)
        runCurrent()
        drafts.put(room, "H", emptyList())
        advanceTimeBy(200)
        drafts.put(room, "Ha", emptyList())
        drafts.put(dm, "Hallo @Anna", listOf(anna))
        advanceTimeBy(250)
        drafts.put(room, "Hal", emptyList())
        runCurrent()
        assertTrue(store.ops.isEmpty(), "nothing before 500 ms")
        advanceTimeBy(60)
        runCurrent()
        assertEquals(listOf("put 6d0f3a52/ 3", "put dm-3e7b1d95/ 11"), store.ops)
        // Kept as the composer keeps them: key and name.
        assertEquals(listOf(MentionCandidate(anna.pubkey, "Anna")), store.held[dm]?.mentions)
        assertEquals(listOf(MentionCandidate(anna.pubkey, "Anna")), drafts.get(dm)?.mentions)

        // The next change waits its own 500 ms.
        drafts.put(room, "Hall", emptyList())
        advanceTimeBy(499)
        runCurrent()
        assertEquals(2, store.ops.size)
        advanceTimeBy(2)
        runCurrent()
        assertEquals("put 6d0f3a52/ 4", store.ops.last())
        advanceUntilIdle()
        assertEquals(3, store.ops.size)
    }

    @Test
    fun aSendDuringTheDelay_deletesAtOnce_andTheWaitingWriteDoesNotBringTheDraftBack() = runTest {
        val store = FakeDraftStore()
        val drafts = drafts(store)
        runCurrent()
        drafts.put(thread, "Antwort", emptyList())
        advanceTimeBy(300)
        drafts.clear(thread)
        runCurrent()
        assertEquals(listOf("delete 6d0f3a52/${thread.root}"), store.ops)
        advanceUntilIdle()
        assertEquals(listOf("delete 6d0f3a52/${thread.root}"), store.ops)
        assertTrue(store.held.isEmpty())
        assertNull(drafts.get(thread))

        // The field emptied by hand clears the same way; blank counts as empty.
        drafts.put(room, "x", emptyList())
        drafts.put(room, "  \n", emptyList())
        advanceUntilIdle()
        assertTrue(store.held.isEmpty())
        assertEquals("delete 6d0f3a52/", store.ops.last())
        assertTrue(store.ops.none { it.startsWith("put") })
    }

    @Test
    fun aRoomLeftDuringTheDelay_takesItsDraftsAlong_otherRoomsStay() = runTest {
        val store = FakeDraftStore(mapOf(DraftKey("6d0f3a52", "e".repeat(64)) to ComposerDraft("alt", updatedAt = now - 60)))
        val drafts = drafts(store)
        runCurrent()
        drafts.put(room, "im Raum", emptyList())
        drafts.put(thread, "im Thread", emptyList())
        drafts.put(dm, "in der DM", emptyList())
        advanceTimeBy(100)
        drafts.forgetRoom(room.room)
        advanceUntilIdle()
        assertEquals(listOf("clearRoom 6d0f3a52", "put dm-3e7b1d95/ 9"), store.ops)
        assertEquals(setOf(dm), store.held.keys)
        assertNull(drafts.get(room))
        assertNull(drafts.get(thread))
    }

    @Test
    fun roomsTheUserIsNoLongerIn_leaveMemory_andTheirWaitingWritesAreDropped() = runTest {
        val store = FakeDraftStore(mapOf(DraftKey("gone", "r") to ComposerDraft("alt", updatedAt = now - 60)))
        val drafts = drafts(store)
        runCurrent()
        drafts.put(DraftKey("gone"), "x", emptyList())
        drafts.put(dm, "y", emptyList())
        // As SqlCommunityCache.keepMemberRooms does after deleting the file's rows of the other rooms.
        store.held.keys.removeAll { it.room != dm.room }
        drafts.keepMemberRooms(setOf(dm.room, room.room))
        advanceUntilIdle()
        assertNull(drafts.get(DraftKey("gone")))
        assertNull(drafts.get(DraftKey("gone", "r")))
        assertEquals(listOf("put dm-3e7b1d95/ 1"), store.ops)

        drafts.put(DraftKey("gone"), "z", emptyList())
        drafts.keepMemberRooms(setOf(dm.room))
        advanceUntilIdle()
        assertEquals(listOf("put dm-3e7b1d95/ 1"), store.ops, "the only waiting write was dropped")
    }

    @Test
    fun flush_writesAtOnce_andClose_writesFirst_thenNothingMore() = runTest {
        val store = FakeDraftStore()
        val drafts = drafts(store)
        runCurrent()
        drafts.put(room, "Hintergrund", emptyList())
        advanceTimeBy(100)
        drafts.flush()
        runCurrent()
        assertEquals(listOf("put 6d0f3a52/ 11"), store.ops)
        advanceUntilIdle()
        assertEquals(1, store.ops.size, "the delayed write went with the flush")

        drafts.put(dm, "noch schnell", emptyList())
        drafts.close()
        runCurrent()
        assertEquals(listOf("put 6d0f3a52/ 11", "put dm-3e7b1d95/ 12"), store.ops)
        drafts.put(room, "danach", emptyList())
        drafts.clear(dm)
        drafts.forgetRoom(room.room)
        advanceUntilIdle()
        assertEquals(listOf("put 6d0f3a52/ 11", "put dm-3e7b1d95/ 12"), store.ops, "nothing after close")
    }

    @Test
    fun aFlushTakenBeforeItsRoomWasDropped_doesNotWriteTheDraftBack() = runTest {
        val store = FakeDraftStore(mapOf(DraftKey("gone") to ComposerDraft("alt", updatedAt = now - 60)))
        val drafts = drafts(store)
        runCurrent()
        drafts.put(DraftKey("gone"), "x", emptyList())
        drafts.put(dm, "y", emptyList())
        // SqlCommunityCache.keepMemberRooms, already on the file's queue: the rows go, then memory.
        CoroutineScope(StandardTestDispatcher(testScheduler)).launch {
            store.clearRoomDrafts("gone")
            drafts.keepMemberRooms(setOf(dm.room))
        }
        // The app goes to the background before that ran.
        drafts.flush()
        advanceUntilIdle()
        assertNull(drafts.get(DraftKey("gone")))
        assertEquals(setOf(dm), store.held.keys, "the dropped room's draft stays out of the file")
    }

    @Test
    fun aClosedOrBrokenFile_losesTheDraft_notTheApp_andTheLogHasNoText() = runTest {
        val store = FakeDraftStore().apply { failing = IllegalStateException("community cache closed") }
        val drafts = drafts(store)
        runCurrent()
        assertTrue(drafts.loaded.value, "a file that cannot be read loads as empty")
        drafts.put(room, "Treffpunkt Halle Nord", listOf(anna))
        drafts.flush()
        drafts.clear(dm)
        drafts.forgetRoom("other")
        advanceUntilIdle()
        assertEquals("Treffpunkt Halle Nord", drafts.get(room)?.text, "memory keeps it while the app runs")
        assertEquals(
            listOf("event=drafts_load_failed error=IllegalStateException") + List(3) { "event=draft_write_failed error=IllegalStateException" },
            logs,
        )
        assertTrue(logs.none { "Treffpunkt" in it || "Anna" in it || room.room in it })
    }

    @Test
    fun theRoomsWithADraft_forTheList_onlyTheRoomsOwnComposer() = runTest {
        val drafts = drafts(FakeDraftStore(mapOf(dm to ComposerDraft("alt", updatedAt = now - 60))))
        assertEquals(emptySet(), drafts.rooms.value)
        runCurrent()
        assertEquals(setOf(dm.room), drafts.rooms.value)
        drafts.put(thread, "nur im Thread", emptyList())
        assertEquals(setOf(dm.room), drafts.rooms.value)
        drafts.put(room, "im Raum", emptyList())
        drafts.put(room, "im Raum, länger", emptyList())
        assertEquals(setOf(dm.room, room.room), drafts.rooms.value)
        drafts.clear(dm)
        assertEquals(setOf(room.room), drafts.rooms.value)
        drafts.keepMemberRooms(setOf(dm.room))
        assertEquals(emptySet(), drafts.rooms.value)
        drafts.put(room, "wieder", emptyList())
        drafts.forgetRoom(room.room)
        assertEquals(emptySet(), drafts.rooms.value)
    }

    @Test
    fun inMemory_theNewest100_ofTheLast30Days_andALongDraftStaysOffTheFile() = runTest {
        val store = FakeDraftStore(mapOf(DraftKey("old") to ComposerDraft("alt", updatedAt = now - 31 * 86_400L)))
        val drafts = drafts(store)
        runCurrent()
        for (n in 0..100) {
            now++
            drafts.put(DraftKey("room$n"), "t$n", emptyList())
        }
        advanceUntilIdle()
        assertNull(drafts.get(DraftKey("room0")), "the oldest of 101")
        assertNull(drafts.get(DraftKey("old")), "older than 30 days")
        assertEquals("t100", drafts.get(DraftKey("room100"))?.text)
        assertEquals(100, store.held.size)
        assertTrue(DraftKey("room0") !in store.held && DraftKey("old") !in store.held)

        val long = "y".repeat(DraftLimits.MAX_CHARS + 1)
        now++
        drafts.put(room, long, emptyList())
        advanceUntilIdle()
        assertEquals(long, drafts.get(room)?.text, "kept in memory while the app runs")
        assertTrue(room !in store.held)
        assertTrue(store.ops.none { it.startsWith("put ${room.room}/") }, "never sent to the file")
        assertEquals("t1", drafts.get(DraftKey("room1"))?.text, "and it does not count")
    }
}
