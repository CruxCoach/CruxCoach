package com.cruxcoach.communityclient

import com.cruxcoach.communityclient.CommunityTestEvents.CHANNEL
import com.cruxcoach.communityclient.CommunityTestEvents.event
import com.cruxcoach.communityclient.CommunityTestEvents.id
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Canvas, ephemeral-room timer and agent profiles, shaped as the Buzz relay and apps write them at d676c7b. */
class RoomExtrasTest {
    private fun canvas(content: String, createdAt: Long, n: Int, channel: String = CHANNEL) =
        event(kind = 40100, tags = listOf(listOf("h", channel)), content = content, createdAt = createdAt, id = id(n))

    @Test
    fun canvas_newestWins_emptyMeansNone() {
        assertEquals("# Rules", latestCanvas(listOf(canvas("old", 10, 1), canvas("# Rules", 20, 2)), CHANNEL))
        assertNull(latestCanvas(listOf(canvas("old", 10, 1), canvas("", 20, 2)), CHANNEL))
        assertNull(latestCanvas(listOf(canvas("elsewhere", 10, 1, channel = "other")), CHANNEL))
        assertEquals("low id", latestCanvas(listOf(canvas("high id", 10, 9), canvas("low id", 10, 3)), CHANNEL))
    }

    @Test
    fun canvasFilter_isThePhoneAppsFilter() {
        val filter = CommunityFilters.canvas(CHANNEL)
        assertEquals(listOf(40100), filter.kinds)
        assertEquals(mapOf('h' to listOf(CHANNEL)), filter.tags)
        assertEquals(1, filter.limit)
    }

    @Test
    fun ephemeralRoom_readsTtlAndDeadline() {
        val meta = CommunityTestEvents.groupMetadata.let {
            it.copy(tags = it.tags + listOf(listOf("ttl", "86400"), listOf("ttl_deadline", "2026-12-06T12:00:00.123456+00:00")))
        }
        val channel = CommunityChannel.fromEvent(meta)!!
        assertEquals(86_400L, channel.ttlSeconds)
        assertEquals(1_796_558_400L, channel.ttlDeadline)
        val plain = CommunityChannel.fromEvent(CommunityTestEvents.groupMetadata)!!
        assertNull(plain.ttlSeconds)
        assertNull(plain.ttlDeadline)
    }

    @Test
    fun agentProfile_hasAnAuthTag() {
        val agent = event(kind = 0, tags = listOf(listOf("auth", "a1".repeat(32), "kind=9", "5a".repeat(64))), content = """{"name":"Helper"}""")
        assertTrue(CommunityProfile.fromEvent(agent)!!.isAgent)
        assertEquals("a1".repeat(32), CommunityProfile.fromEvent(agent)!!.owner, "the owner, for \"Wes’s Honey\" and the agent line")
        val person = event(kind = 0, tags = emptyList(), content = """{"name":"Mira"}""")
        assertFalse(CommunityProfile.fromEvent(person)!!.isAgent)
        assertNull(CommunityProfile.fromEvent(person)!!.owner)
        val broken = event(kind = 0, tags = listOf(listOf("auth", "nope")), content = """{"name":"X"}""")
        assertFalse(CommunityProfile.fromEvent(broken)!!.isAgent)
        assertNull(CommunityProfile.fromEvent(broken)!!.owner)
    }
}
