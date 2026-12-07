package com.cruxcoach.communityclient

import com.cruxcoach.communityclient.CommunityTestEvents.ALICE
import com.cruxcoach.communityclient.CommunityTestEvents.BOB
import com.cruxcoach.communityclient.CommunityTestEvents.RELAY
import com.cruxcoach.communityclient.CommunityTestEvents.event
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Direct messages against the Buzz relay at d676c7b: the command events as `command_executor.rs`
 * takes them (`handle_dm_open`, `handle_dm_add_member`, `handle_dm_hide`) and buzz-sdk's
 * `build_dm_open` / `build_dm_add_member` write them, the OK answers they get, the kind:39000 of a
 * DM (`store/channel.rs` `group_metadata_tags`), and the hidden-DM snapshot (kind:30622,
 * `side_effects.rs` `publish_dm_visibility_snapshot`). Invented keys and names.
 */
class CommunityDmTest {
    private val me = BOB
    private val carol = "c3".repeat(32)
    private val dave = "d4".repeat(32)
    private val erin = "e5".repeat(32)
    private val dm = "5b0c1a2e-0000-4000-8000-0000000000d1"

    /** A DM's kind:39000 as the relay writes it: hidden, private, one `p` per member, type `dm`, the opener in `P`. */
    private fun dmMetadata(members: List<String>, name: String = if (members.size == 2) "DM" else "Group DM (${members.size})", opener: String = ALICE) = event(
        CommunityKinds.GROUP_METADATA,
        listOf(listOf("d", dm), listOf("name", name), listOf("private"), listOf("restricted"), listOf("hidden")) +
            members.map { listOf("p", it) } +
            listOf(listOf("closed"), listOf("t", "dm"), listOf("P", opener), listOf("created_at", "1760000000"), listOf("join_role", "member")),
        pubkey = RELAY,
    )

    @Test
    fun open_isOnePTagPerOther_andNothingElse() {
        val open = DirectMessages.openRequest(listOf(ALICE, carol, ALICE), 1_800_000_000)
        assertEquals(41010, open.kind)
        assertEquals(listOf(listOf("p", ALICE), listOf("p", carol)), open.tags)
        assertEquals("", open.content)
        assertEquals(1_800_000_000, open.createdAt)
        assertFailsWith<IllegalArgumentException>("at least one other") { DirectMessages.openRequest(emptyList(), 0) }
        val nine = (1..9).map { CommunityTestEvents.id(it) }
        assertFailsWith<IllegalArgumentException>("at most eight others (nine in all)") { DirectMessages.openRequest(nine, 0) }
        assertEquals(8, DirectMessages.openRequest(nine.take(8), 0).tags.size)
        assertFailsWith<IllegalArgumentException>("keys only") { DirectMessages.openRequest(listOf("npub1x"), 0) }
    }

    @Test
    fun add_hide_andLeave_carryTheDmsH() {
        val add = DirectMessages.addRequest(dm, listOf(dave), 5)
        assertEquals(41011, add.kind)
        assertEquals(listOf(listOf("h", dm), listOf("p", dave)), add.tags, "h first, then the new people")
        assertEquals("", add.content)
        val hide = DirectMessages.hideRequest(dm, 6)
        assertEquals(41012, hide.kind)
        assertEquals(listOf(listOf("h", dm)), hide.tags)
        assertEquals("", hide.content)
        // Leaving a group DM is the rooms' leave (kind:9022): the relay removes the member from a DM too.
        val leave = CommunityEventTemplates.leaveRequest(dm, 7)
        assertEquals(9022, leave.kind)
        assertEquals(listOf(listOf("h", dm)), leave.tags)
    }

    @Test
    fun theOkAnswer_namesTheDm_createdOrReused() {
        assertEquals(DmResponse(dm, true), DirectMessages.responseOf("""response:{"channel_id":"$dm","created":true}"""))
        assertEquals(DmResponse(dm, false), DirectMessages.responseOf("""response:{"channel_id":"$dm","created":false}"""))
        // 41011 answers without `created`.
        assertEquals(DmResponse(dm, null), DirectMessages.responseOf("""response:{"channel_id":"$dm"}"""))
        // The same event twice: accepted, but no id.
        assertNull(DirectMessages.responseOf("duplicate: already processed"))
        assertNull(DirectMessages.responseOf("{}"), "41012's answer")
        assertNull(DirectMessages.responseOf("response:{\"channel_id\":42}"))
        assertNull(DirectMessages.responseOf("response:{\"channel_id\":\"../x\"}"))
        assertNull(DirectMessages.responseOf("response:not json"))
    }

    @Test
    fun aDmsMetadata_namesItsPeople_andItsSize() {
        val pair = assertNotNullChannel(dmMetadata(listOf(ALICE, me)))
        assertEquals(ChannelType.DM, pair.type)
        assertTrue(pair.isHidden && pair.isPrivate)
        assertEquals(listOf(ALICE, me), pair.participants)
        assertEquals(listOf(ALICE), DirectMessages.others(pair, me))
        assertEquals(2, DirectMessages.peopleAtStart(pair))
        assertFalse(DirectMessages.isGroup(pair))
        assertTrue(DirectMessages.canReopen(pair, me))

        val group = assertNotNullChannel(dmMetadata(listOf(ALICE, me, carol, dave)))
        assertEquals(4, DirectMessages.peopleAtStart(group))
        assertTrue(DirectMessages.isGroup(group))
        assertTrue(DirectMessages.canReopen(group, me))
        // Someone left: a reopen with the rest would make a new DM, so it is not sent.
        val smaller = assertNotNullChannel(dmMetadata(listOf(ALICE, me, carol), name = "Group DM (4)"))
        assertTrue(DirectMessages.isGroup(smaller), "still a group")
        assertFalse(DirectMessages.canReopen(smaller, me))

        // A room's `p` tags are not people of a DM.
        assertEquals(emptyList(), assertNotNullChannel(CommunityTestEvents.groupMetadata).participants)
    }

    @Test
    fun theListKeepsTheDmsTheUserIsIn_only() {
        val metas = listOfNotNull(CommunityChannel.fromEvent(dmMetadata(listOf(ALICE, me))), CommunityChannel.fromEvent(CommunityTestEvents.groupMetadata))
        val mine = buildRoomList(metas, setOf(dm), emptyMap())
        assertEquals(listOf(CommunityTestEvents.CHANNEL, dm), mine.map { it.channel.id }, "rooms first, then DMs")
        assertEquals(listOf(CommunityTestEvents.CHANNEL), buildRoomList(metas, emptySet(), emptyMap()).map { it.channel.id })
    }

    @Test
    fun names_theOtherPerson_orUpToThreeAndTheRest() {
        val names = mapOf(ALICE to "Anna", me to "Ich", carol to "carla", dave to "Ben", erin to "Dora")
        val nameOf = { key: String -> names.getValue(key) }
        assertEquals("Anna", DirectMessages.title(listOf(ALICE, me), me, nameOf = nameOf))
        assertEquals("Anna, Ben, carla", DirectMessages.title(listOf(me, carol, dave, ALICE), me, nameOf = nameOf))
        assertEquals("Anna, Ben, carla, +1 more", DirectMessages.title(listOf(me, carol, dave, ALICE, erin), me, nameOf = nameOf))
        assertEquals("Anna, Ben, carla, +1 weitere", DirectMessages.title(listOf(me, carol, dave, ALICE, erin), me, { "+$it weitere" }, nameOf))
        assertEquals("", DirectMessages.title(listOf(me), me, nameOf = nameOf), "everyone else left")
    }

    @Test
    fun aStranger_openedItAndTheUserNeverWrote() {
        val dmChannel = assertNotNullChannel(dmMetadata(listOf(ALICE, me)))
        assertTrue(DirectMessages.isStranger(dmChannel, me, RELAY, wrote = false))
        assertFalse(DirectMessages.isStranger(dmChannel, me, RELAY, wrote = true))
        assertFalse(DirectMessages.isStranger(dmChannel, me, RELAY, wrote = null), "not known yet: no mark")
        assertFalse(DirectMessages.isStranger(assertNotNullChannel(dmMetadata(listOf(ALICE, me), opener = me)), me, RELAY, wrote = false), "the user opened it")
        assertFalse(DirectMessages.isStranger(assertNotNullChannel(dmMetadata(listOf(RELAY, me), opener = RELAY)), me, RELAY, wrote = false), "the relay's own notices")
    }

    private fun snapshot(at: Long, vararg hidden: String, d: String = me, p: String = me, by: String = RELAY) = event(
        CommunityKinds.DM_VISIBILITY,
        listOf(listOf("d", d), listOf("p", p)) + hidden.map { listOf("h", it) },
        pubkey = by, createdAt = at, id = CommunityTestEvents.id(at.toInt() % 100_000),
    )

    @Test
    fun theSnapshot_isTheRelaysNewestForTheUser() {
        val older = snapshot(100, dm)
        val newer = snapshot(200)
        assertEquals(DmVisibility(emptySet(), 200), DirectMessages.visibilityOf(listOf(older, newer), RELAY, me))
        assertEquals(DmVisibility(setOf(dm), 100), DirectMessages.visibilityOf(listOf(older, snapshot(300, by = ALICE)), RELAY, me), "only the relay's")
        assertNull(DirectMessages.visibilityOf(listOf(snapshot(300, d = ALICE, p = ALICE)), RELAY, me), "someone else's")
        assertEquals(DmVisibility(setOf(dm), 100), DirectMessages.visibilityOf(listOf(older), null, me), "from the cache")
        assertTrue(CommunityKinds.DM_VISIBILITY in CommunityKinds.RELAY_SIGNED)
    }

    private fun item(n: Int, at: Long) = UnreadRules.Item(CommunityTestEvents.id(n), at, null, channelCatchUp = true, inThread = false, author = ALICE)

    @Test
    fun aHiddenDm_staysOut_untilSomeoneWritesAfterItWasHidden() {
        var hides = DmHides().withSnapshot(DmVisibility(setOf(dm), 1_000))
        assertEquals(1_000, hides.hiddenSince(dm))
        // Unread from before the hide brings nothing back.
        assertEquals(emptyMap(), hides.written(mapOf(dm to listOf(item(1, 900), item(2, 1_000)))))
        val written = hides.written(mapOf(dm to listOf(item(1, 900), item(3, 1_050), item(4, 1_020))))
        assertEquals(mapOf(dm to 1_050L), written)
        hides = hides.show(dm, 1_050)
        assertNull(hides.hiddenSince(dm), "shown again")
        // An older snapshot (the cache) changes nothing.
        assertNull(hides.withSnapshot(DmVisibility(setOf(dm), 900)).hiddenSince(dm))
        // Hidden on this device, before the relay's new snapshot came: from then on.
        val here = DmHides().hide(dm, 2_000)
        assertEquals(2_000, here.hiddenSince(dm))
        assertEquals(emptyMap(), here.written(mapOf(dm to listOf(item(5, 1_990)))))
        assertEquals(mapOf(dm to 2_001L), here.written(mapOf(dm to listOf(item(6, 2_001)))))
        // Not hidden: nothing to bring back.
        assertEquals(emptyMap(), DmHides().written(mapOf(dm to listOf(item(7, 5_000)))))
    }

    @Test
    fun eachHiddenDm_keepsItsOwnTime_thoughTheRelaySignsItsWholeListAnew() {
        val other = "5b0c1a2e-0000-4000-8000-0000000000d2"
        // Listed at 1 000, written in at 1 050 and shown here (the relay could not open it again).
        var hides = DmHides().withSnapshot(DmVisibility(setOf(dm), 1_000)).show(dm, 1_050)
        // Another DM hidden: the relay's new list names both, dated 1 100. The first stays shown.
        hides = hides.withSnapshot(DmVisibility(setOf(dm, other), 1_100))
        assertNull(hides.hiddenSince(dm), "still shown: it was listed before")
        assertEquals(1_100, hides.hiddenSince(other))
        // Listed before on the same connection, so a message after 1 000 counts, not only one after the newest list.
        val kept = DmHides().withSnapshot(DmVisibility(setOf(dm), 1_000), signIn = 1).withSnapshot(DmVisibility(setOf(dm, other), 1_100), signIn = 1)
        assertEquals(mapOf(dm to 1_050L), kept.written(mapOf(dm to listOf(item(1, 1_050)))))
        // Opened again elsewhere (gone from the list), then hidden there again: hidden from then on.
        hides = hides.withSnapshot(DmVisibility(setOf(other), 1_200)).withSnapshot(DmVisibility(setOf(dm, other), 1_300))
        assertEquals(1_300, hides.hiddenSince(dm))
    }

    @Test
    fun aDmListedAgainAfterAGap_countsFromTheNewList_forItMayHaveBeenShownAndHiddenMeanwhile() {
        val other = "5b0c1a2e-0000-4000-8000-0000000000d2"
        val written = mapOf(dm to listOf(item(1, 1_050)))
        val again = DmVisibility(setOf(dm, other), 1_100)
        // From the cache, then the relay's newer list: the message from before it brings nothing back.
        val cached = DmHides().withSnapshot(DmVisibility(setOf(dm), 1_000)).withSnapshot(again, signIn = 1)
        assertEquals(1_100, cached.hiddenSince(dm))
        assertEquals(emptyMap(), cached.written(written))
        // Signed in again (resumed, reconnected): the same.
        val resumed = DmHides().withSnapshot(DmVisibility(setOf(dm), 1_000), signIn = 1).withSnapshot(again, signIn = 2)
        assertEquals(emptyMap(), resumed.written(written))
        // The cached list again, unchanged, on the new connection: the next one follows on from it.
        val followsOn = DmHides().withSnapshot(DmVisibility(setOf(dm), 1_000))
            .withSnapshot(DmVisibility(setOf(dm), 1_000), signIn = 1)
            .withSnapshot(again, signIn = 1)
        assertEquals(mapOf(dm to 1_050L), followsOn.written(written))
        // One shown here stays shown across the gap.
        val shown = DmHides().withSnapshot(DmVisibility(setOf(dm), 1_000), signIn = 1).show(dm, 1_050).withSnapshot(again, signIn = 2)
        assertNull(shown.hiddenSince(dm))
    }

    @Test
    fun aDmHiddenHere_countsFromItsOwnTime_notTheRelaysLaterOne() {
        // The relay dates a list one second on when it signed one in the same second.
        val hides = DmHides().hide(dm, 2_000).withSnapshot(DmVisibility(setOf(dm), 2_001))
        assertEquals(2_000, hides.hiddenSince(dm))
        assertEquals(mapOf(dm to 2_001L), hides.written(mapOf(dm to listOf(item(1, 2_001)))))
        // A clearly later list without it: opened again elsewhere, so it shows here too.
        assertNull(DmHides().hide(dm, 2_000).withSnapshot(DmVisibility(emptySet(), 2_010)).hiddenSince(dm))
        // A list from just before the hide changes nothing.
        assertEquals(2_000, DmHides().hide(dm, 2_000).withSnapshot(DmVisibility(emptySet(), 2_000)).hiddenSince(dm))
    }

    private fun assertNotNullChannel(event: CommunityEvent): CommunityChannel = CommunityChannel.fromEvent(event) ?: error("no channel")
}
