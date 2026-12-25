package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.MentionCandidate
import com.cruxcoach.communityclient.UnixClock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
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

/**
 * The room and thread view models' part of the drafts ([ComposerDraftSlot]): one draft per room or
 * DM and per thread or topic, the composer's changes kept, a taken send clearing only its own, the
 * same room open twice keeping the last change, and nothing kept without a running client.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CommunityComposerDraftTest {
    private val now = 1_800_000_000L
    private val anna = MentionCandidate("a7".repeat(32), "Anna")

    private fun TestScope.drafts(store: FakeDraftStore): CommunityDrafts {
        val io = StandardTestDispatcher(testScheduler)
        return CommunityDrafts(store, CoroutineScope(io), UnixClock { now }, io, log = {}).also { it.load() }
    }

    @Test
    fun withoutAClient_nothingIsKept_andTheComposerStartsEmptyAtOnce() {
        val slot = ComposerDraftSlot(null, DraftKey("6d0f3a52"))
        assertTrue(slot.ready.value)
        slot.changed("Hallo", emptyList())
        slot.sent()
        assertNull(slot.current())
    }

    @Test
    fun ready_waitsForTheRead_thenTheDraftIsThere() = runTest {
        val store = FakeDraftStore(mapOf(DraftKey("6d0f3a52") to ComposerDraft("aus der Datei", listOf(anna), now - 60)))
            .apply { gate = CompletableDeferred() }
        val slot = ComposerDraftSlot(drafts(store), DraftKey("6d0f3a52"))
        runCurrent()
        assertFalse(slot.ready.value)
        assertNull(slot.current())
        store.gate?.complete(Unit)
        runCurrent()
        assertTrue(slot.ready.value)
        assertEquals(ComposerDraft("aus der Datei", listOf(anna), now - 60), slot.current())
    }

    @Test
    fun aRoomAndItsThread_keepTheirOwnDrafts_andATakenSendClearsOnlyItsOwn() = runTest {
        val store = FakeDraftStore()
        val drafts = drafts(store)
        val room = ComposerDraftSlot(drafts, DraftKey("6d0f3a52"))
        val thread = ComposerDraftSlot(drafts, DraftKey("6d0f3a52", "f".repeat(64)))
        val dm = ComposerDraftSlot(drafts, DraftKey("dm-3e7b1d95"))
        runCurrent()
        room.changed("im Raum @Anna", listOf(anna))
        thread.changed("im Thread", emptyList())
        dm.changed("in der DM", emptyList())
        advanceTimeBy(200)
        // The room's send is taken during the delay: its draft goes, the waiting write does not bring it back.
        room.sent()
        advanceUntilIdle()
        assertNull(room.current())
        assertEquals("im Thread", thread.current()?.text)
        assertEquals(setOf(DraftKey("6d0f3a52", "f".repeat(64)), DraftKey("dm-3e7b1d95")), store.held.keys)
        assertEquals(listOf("delete 6d0f3a52/", "put 6d0f3a52/${"f".repeat(64)} 9", "put dm-3e7b1d95/ 9"), store.ops)
    }

    @Test
    fun theSameRoomOpenTwice_theLastChangeIsKept() = runTest {
        val store = FakeDraftStore()
        val drafts = drafts(store)
        val fromList = ComposerDraftSlot(drafts, DraftKey("6d0f3a52"))
        val fromSearch = ComposerDraftSlot(drafts, DraftKey("6d0f3a52"))
        runCurrent()
        fromList.changed("unten", emptyList())
        fromSearch.changed("oben", emptyList())
        advanceUntilIdle()
        assertEquals("oben", fromList.current()?.text)
        assertEquals("oben", store.held[DraftKey("6d0f3a52")]?.text)
        fromList.changed("unten wieder", emptyList())
        advanceUntilIdle()
        assertEquals("unten wieder", fromSearch.current()?.text)
    }
}
