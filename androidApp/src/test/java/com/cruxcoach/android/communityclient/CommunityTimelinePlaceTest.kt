package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.CommunityMessage
import com.cruxcoach.communityclient.DeliveredAs
import com.cruxcoach.communityclient.OutgoingMessage
import com.cruxcoach.communityclient.SystemNotice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Where a timeline was left, and where it opens again. Invented rows, no Android. */
class CommunityTimelinePlaceTest {
    private val room = "room-1"
    private val me = "b0".repeat(32)
    private val mira = "a1".repeat(32)
    private val jonas = "c2".repeat(32)
    private val t0 = 1_780_000_000L

    private fun hex(n: Int) = n.toString(16).padStart(64, '0')

    private fun msg(id: Int, author: String, at: Long) =
        CommunityMessage(hex(id), room, author, at, 9, "m$id", thread = null, isBroadcast = false, mentions = emptyList())

    private fun joined(id: Int, at: Long, who: String) = CommunityMessage(
        hex(id), room, "aa".repeat(32), at, 40099, "{}", thread = null, isBroadcast = false, mentions = emptyList(),
        notice = SystemNotice(SystemNotice.Type.MEMBER_JOINED, who, who, null),
    )

    /** Twenty messages a minute apart, Mira and Jonas taking turns. */
    private val twenty = (1..20).map { n -> msg(n, if (n % 2 == 0) mira else jonas, t0 + n * 60L) }

    private fun build(messages: List<CommunityMessage>, readMark: Long?, hidden: Set<String> = emptySet(), outgoing: List<OutgoingMessage> = emptyList()) =
        buildTimeline(messages, emptyMap(), outgoing, me, readMark, emptySet(), emptySet(), hidden) { it / 86_400 }

    /** The place the user left at: message [id] on top, [offset] px into it, the timeline then ending at message 20. */
    private fun leftAt(id: Int, offset: Int = 37) = TimelinePlace(hex(id), offset, newestAt = twenty.last().createdAt)

    @Test
    fun placesKeepTheLast64_theOneUsedLongestAgoGoesFirst() {
        val places = TimelinePlaces()
        (1..TimelinePlaces.MAX_PLACES).forEach { places[PlaceKey("room-$it")] = TimelinePlace("k$it", it, 0) }
        // Room 1 was opened again just now: room 2 is the one used longest ago.
        assertEquals("k1", places[PlaceKey("room-1")]?.key)
        places[PlaceKey("room-65")] = TimelinePlace("k65", 0, 0)
        assertEquals("k1", places[PlaceKey("room-1")]?.key)
        assertNull(places[PlaceKey("room-2")])
        assertEquals("k65", places[PlaceKey("room-65")]?.key)
        places[PlaceKey("room-65")] = null
        assertNull(places[PlaceKey("room-65")])
    }

    @Test
    fun leavingARoom_forgetsItsPlaceAndItsThreads_notOthers() {
        val places = TimelinePlaces()
        places[PlaceKey(room)] = TimelinePlace("a", 0, 0)
        places[PlaceKey(room, rootId = "root-1")] = TimelinePlace("b", 0, 0)
        places[PlaceKey("room-2")] = TimelinePlace("c", 0, 0)
        places.forgetRoom(room)
        assertNull(places[PlaceKey(room)])
        assertNull(places[PlaceKey(room, rootId = "root-1")])
        assertEquals("c", places[PlaceKey("room-2")]?.key)
    }

    @Test
    fun aPlaceIsKept_onlyAwayFromTheNewestRow() {
        val pending = OutgoingMessage("local-1", room, "unterwegs", emptyList(), t0 + 5_000)
        val items = build(twenty + joined(30, t0 + 1_300, mira), readMark = null, outgoing = listOf(pending))
        assertNull("at the newest row the timeline opens there anyway", timelinePlace(items, 5, 40, atNewest = true))
        // The newest row with a time is the join; the own message on its way has none yet.
        assertEquals(TimelinePlace(hex(6), 40, t0 + 1_300), timelinePlace(items, 5, 40, atNewest = false))
        assertNull("no such row", timelinePlace(items, 99, 0, atNewest = false))
    }

    @Test
    fun withoutAPlace_theTimelineOpensAsBefore() {
        val unread = build(twenty, readMark = twenty[9].createdAt)
        assertEquals("the first unread message, held", Placement(10, 0, hex(11)), initialPlacement(unread, null, null, me))
        val read = build(twenty, readMark = twenty.last().createdAt)
        assertEquals("the newest row, held at the bottom", Placement(19, 0, BOTTOM), initialPlacement(read, null, null, me))
        assertEquals(Placement(0, 0, BOTTOM), initialPlacement(emptyList(), null, leftAt(3), me))
    }

    @Test
    fun theSavedPlace_beatsTheNewestRow_andAnOldNewLine() {
        val read = build(twenty, readMark = twenty.last().createdAt)
        assertEquals(Placement(4, 37, hex(5)), initialPlacement(read, null, leftAt(5), me))
        // Unread messages the timeline had when the user left (they scrolled up past them): still the place.
        val unreadThen = build(twenty, readMark = twenty[14].createdAt)
        assertEquals(Placement(4, 37, hex(5)), initialPlacement(unreadThen, null, leftAt(5), me))
        // A place inside the newest row holds that row, not the bottom.
        assertEquals(Placement(19, 120, hex(20)), initialPlacement(read, null, leftAt(20, offset = 120), me))
    }

    @Test
    fun aLinksMessage_beatsThePlace() {
        val read = build(twenty, readMark = twenty.last().createdAt)
        assertEquals(Placement(11, 0, hex(12)), initialPlacement(read, focus = hex(12), place = leftAt(5), me))
    }

    @Test
    fun someoneWroteAfterTheUserLeft_theNewLineWins() {
        val later = twenty + msg(21, mira, t0 + 21 * 60L) + msg(22, jonas, t0 + 22 * 60L)
        val items = build(later, readMark = twenty.last().createdAt)
        assertEquals("the line above the first message written since", Placement(20, 0, hex(21)), initialPlacement(items, null, leftAt(5), me))
        // From a notification: no link, the same rule.
        val one = build(twenty + msg(21, mira, t0 + 21 * 60L), readMark = twenty.last().createdAt)
        assertEquals("the line on the newest row: held at the bottom", Placement(20, 0, BOTTOM), initialPlacement(one, null, leftAt(5), me))
    }

    /** Unread messages the user scrolled up past, and Mira wrote since: her message is below the line, so the line wins. */
    @Test
    fun someoneWroteSince_belowOlderUnreadMessages_theNewLineWins() {
        val since = build(twenty + msg(21, mira, t0 + 21 * 60L), readMark = twenty[4].createdAt)
        assertEquals("the line above the first unread message", Placement(5, 0, hex(6)), initialPlacement(since, null, leftAt(3), me))
        // Only the user wrote since, from another device: the place stays.
        val mine = build(twenty + msg(21, me, t0 + 21 * 60L), readMark = twenty[4].createdAt)
        assertEquals(Placement(2, 37, hex(3)), initialPlacement(mine, null, leftAt(3), me))
    }

    @Test
    fun aJoin_aHiddenPersonOrTheUser_wroteAfterwards_thePlaceStays() {
        val read = twenty.last().createdAt
        val join = build(twenty + joined(21, t0 + 21 * 60L, "e4".repeat(32)), readMark = read)
        assertEquals("a notice never carries the line", Placement(4, 37, hex(5)), initialPlacement(join, null, leftAt(5), me))
        val hidden = build(twenty + msg(21, "e4".repeat(32), t0 + 21 * 60L), readMark = read, hidden = setOf("e4".repeat(32)))
        assertEquals("a hidden person's message never carries the line", Placement(4, 37, hex(5)), initialPlacement(hidden, null, leftAt(5), me))
        val mine = build(twenty + msg(21, me, t0 + 21 * 60L), readMark = read)
        assertEquals("the user's own message from another device", Placement(4, 37, hex(5)), initialPlacement(mine, null, leftAt(5), me))
    }

    @Test
    fun thePlacesRowIsNotLoaded_theUsualRule() {
        val page = build(twenty.drop(10), readMark = twenty[14].createdAt)
        assertEquals("the first unread message", Placement(5, 0, hex(16)), initialPlacement(page, null, leftAt(3), me))
        val read = build(twenty.drop(10), readMark = twenty.last().createdAt)
        assertEquals("the newest row", Placement(9, 0, BOTTOM), initialPlacement(read, null, leftAt(3), me))
    }

    @Test
    fun theCachesRows_openAtThePlace_onlyIfTheRelaysFirstPageWillHaveIt() {
        val read = build(twenty, readMark = null)
        assertEquals(Placement(4, 37, hex(5)), cachedPlacement(read, leftAt(5), firstPage = 50))
        // Sixteen rows from the place to the newest: a first page of 20 leaves too few to spare.
        assertNull(cachedPlacement(read, leftAt(5), firstPage = 20))
        assertEquals(Placement(14, 37, hex(15)), cachedPlacement(read, leftAt(15), firstPage = 20))
        // A run of joins counts as the relay's rows it stands for; an own message on its way as none.
        val joins = (21..30).map { joined(it, t0 + it * 60L, "e4".repeat(32)) }
        val pending = OutgoingMessage("local-1", room, "unterwegs", emptyList(), t0 + 5_000)
        assertNull(cachedPlacement(build(twenty + joins, readMark = null), leftAt(15), firstPage = 20))
        assertEquals(Placement(14, 37, hex(15)), cachedPlacement(build(twenty, readMark = null, outgoing = listOf(pending)), leftAt(15), firstPage = 20))
        assertNull("not among them", cachedPlacement(read, leftAt(99), firstPage = 50))
        assertNull(cachedPlacement(read, null, firstPage = 50))
    }

    @Test
    fun theKeeper_opensAtThePlace_anOwnMessageForgetsIt_untilTheNewestRowWasReported() {
        val places = TimelinePlaces()
        val keeper = PlaceKeeper(places, PlaceKey(room))
        keeper.left(leftAt(5))
        assertEquals(leftAt(5), keeper.opening(focus = null))
        assertNull("a link's message opens without the place", keeper.opening(focus = hex(12)))
        keeper.sent()
        assertNull(keeper.opening(null))
        // The screen went before it followed the message down: its last place does not come back.
        keeper.left(leftAt(5))
        assertNull(keeper.opening(null))
        // At the newest row again; a place the user scrolls to after that is kept.
        keeper.left(null)
        keeper.left(leftAt(8))
        assertEquals(leftAt(8), keeper.opening(null))
        assertNull("a thread keeps its own", PlaceKeeper(places, PlaceKey(room, rootId = hex(8))).opening(null))
        // Without a client there is nothing to keep, and nothing breaks.
        PlaceKeeper(null, PlaceKey(room)).run {
            left(leftAt(5))
            sent()
            assertNull(opening(null))
        }
    }

    /**
     * A link to the user's own message sent from this phone, whose row is keyed by its local id
     * ([ownRows]): it opens at that message first, as at any link's message, though a place is kept.
     */
    @Test
    fun aLinkToAnOwnMessageSentFromHere_opensAtIt_thoughAPlaceIsKept() {
        val messages = twenty.map { if (it.id == hex(15)) it.copy(author = me) else it }
        val items = build(messages, readMark = null).ownRows(emptyList(), mapOf(hex(15) to DeliveredAs("local-1", hex(15))), me)
        val at = indexOfMessage(items, hex(15))
        assertEquals("local-1", items[at].key)
        assertEquals(Placement(at, 0, "local-1"), initialPlacement(items, hex(15), leftAt(5), me))
    }
}
