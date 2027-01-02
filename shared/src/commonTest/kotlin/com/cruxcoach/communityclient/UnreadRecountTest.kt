package com.cruxcoach.communityclient

import com.cruxcoach.communityclient.CommunityTestEvents.event
import com.cruxcoach.communityclient.CommunityTestEvents.id
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class UnreadRecountTest {

    private fun filter(room: String, limit: Int) = RelayFilter(kinds = listOf(9), tags = mapOf('h' to listOf(room)), limit = limit)

    private fun msg(room: String, n: Int) = event(kind = 9, tags = listOf(listOf("h", room)), id = id(n))

    private fun item(n: Int, at: Long = 100, inThread: Boolean = false) = UnreadRules.Item(id(n), at, rootId = null, channelCatchUp = false, inThread = inThread)

    /** A relay that answers per room, and fails what [fails] says; it records each request. */
    private class FakeRelay(val events: Map<String, List<CommunityEvent>>, val fails: (List<RelayFilter>) -> Boolean) {
        val requests = mutableListOf<List<RelayFilter>>()
        suspend fun query(filters: List<RelayFilter>): List<CommunityEvent>? {
            requests += filters
            if (fails(filters)) return null
            return filters.flatMap { f -> events[f.tags.getValue('h').single()].orEmpty().take(f.limit ?: Int.MAX_VALUE) }
        }
    }

    @Test
    fun liveFilter_bringsNoStoredEvents() {
        val json = UnreadRecount.liveFilter(listOf("r1", "r2"), now = 1_700_000_000).toJsonObject().toString()
        assertEquals(
            """{"kinds":[9,40002,45001,45003,5,9005],"#h":["r1","r2"],"since":1700000000,"limit":0}""",
            json,
        )
    }

    @Test
    fun aJointAnswerThatFails_isAskedPerRoom() = runTest {
        val relay = FakeRelay(mapOf("r1" to listOf(msg("r1", 1)), "r2" to listOf(msg("r2", 2), msg("r2", 3)))) { it.size > 1 }
        val found = UnreadRecount.eventsByRoom(listOf("r1", "r2"), 1_000, 200, ::filter, relay::query)
        assertEquals(listOf("r1" to 1, "r2" to 2), found.map { (room, events) -> room to events.size })
        assertEquals(listOf(2, 1, 1), relay.requests.map { it.size })
    }

    @Test
    fun aRoomThatStillFails_isLeftOut_soItKeepsItsCount() = runTest {
        // r2 fails even alone with the full limit, then comes with the small one; r3 never comes.
        val relay = FakeRelay(mapOf("r1" to listOf(msg("r1", 1)), "r2" to listOf(msg("r2", 2)))) { filters ->
            filters.size > 1 || filters.single().tags.getValue('h').single() == "r3" ||
                (filters.single().tags.getValue('h').single() == "r2" && filters.single().limit == 1_000)
        }
        val found = UnreadRecount.eventsByRoom(listOf("r1", "r2", "r3"), 1_000, 200, ::filter, relay::query)
        assertEquals(listOf("r1", "r2"), found.map { it.first })
        assertEquals(listOf(1_000, 200), relay.requests.filter { it.size == 1 && it.single().tags.getValue('h').single() == "r2" }.map { it.single().limit })

        // Merged, r3 keeps what it had, r2 gets what the relay has now.
        val before = mapOf("r2" to mapOf(id(9) to item(9)), "r3" to mapOf(id(8) to item(8)))
        val merged = UnreadRecount.merge(before, listOf("r2" to listOf(item(2))), emptySet(), startedAt = 1_000, limit = 1_000)
        assertEquals(setOf(id(2)), merged.getValue("r2").keys, "older counts of an answered room go")
        assertEquals(setOf(id(8)), merged.getValue("r3").keys)
    }

    @Test
    fun aSingleRoom_goesStraightToTheSmallLimit() = runTest {
        val relay = FakeRelay(mapOf("r1" to listOf(msg("r1", 1)))) { it.single().limit == 1_000 }
        val found = UnreadRecount.eventsByRoom(listOf("r1"), 1_000, 200, ::filter, relay::query)
        assertEquals(listOf("r1" to 1), found.map { (room, events) -> room to events.size })
        assertEquals(listOf(1_000, 200), relay.requests.map { it.single().limit })
    }

    @Test
    fun merge_dropsLiveDeletions_keepsLiveCounts_andCountsTimelineAndThreads() {
        val before = mapOf("r1" to mapOf(id(5) to item(5, at = 999), id(6) to item(6, at = 900)))
        val found = listOf(
            "r1" to listOf(item(1), item(2)),
            "r2" to listOf(item(3), item(4, inThread = true)),
        )
        val merged = UnreadRecount.merge(before, found, deleted = setOf(id(2)), startedAt = 1_000, limit = 1_000)
        // id(2) was deleted while the recount ran; id(5) came live within the overlap, id(6) before it.
        assertEquals(setOf(id(1), id(5)), merged.getValue("r1").keys)
        // A room on screen counts like any other: the mark it moved clears what the user read.
        assertEquals(setOf(id(3), id(4)), merged.getValue("r2").keys)
    }

    @Test
    fun merge_keepsTheNewest_upToTheLimit() {
        val found = listOf("r1" to (1..5).map { item(it, at = it.toLong()) })
        val merged = UnreadRecount.merge(emptyMap(), found, emptySet(), startedAt = 1_000, limit = 3)
        assertEquals(setOf(id(3), id(4), id(5)), merged.getValue("r1").keys)
        assertFalse(id(1) in merged.getValue("r1"))
    }
}
