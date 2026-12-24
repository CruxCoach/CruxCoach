package com.cruxcoach.communityclient

import com.cruxcoach.communityclient.CommunityTestEvents.ALICE
import com.cruxcoach.communityclient.CommunityTestEvents.BOB
import com.cruxcoach.communityclient.CommunityTestEvents.CHANNEL
import com.cruxcoach.communityclient.CommunityTestEvents.event
import com.cruxcoach.communityclient.CommunityTestEvents.id
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CommunityParsingTest {

    @Test
    fun eventJson_roundTrips_andRejectsBadShapes() {
        val json = CommunityTestEvents.message.toJson()
        assertEquals(CommunityTestEvents.message, CommunityEvent.fromJson(json))
        assertTrue("\"created_at\":1760025600" in json)
        assertNull(CommunityEvent.fromJson(json.replace(CommunityTestEvents.message.id, "XYZ")))
        assertNull(CommunityEvent.fromJson("""{"id":"x"}"""))
        assertNull(CommunityEvent.fromJson("not json"))
    }

    @Test
    fun channelMetadata_readsTypeLabelsCreatorAndFlags() {
        val channel = assertNotNull(CommunityChannel.fromEvent(CommunityTestEvents.groupMetadata))
        assertEquals(CHANNEL, channel.id)
        assertEquals("agent-config", channel.name)
        assertEquals(ChannelType.STREAM, channel.type)
        assertEquals(listOf("agent-config"), channel.labels)
        assertEquals(ALICE, channel.creator)
        assertEquals(1_759_939_200L, channel.createdAt)
        assertFalse(channel.isPrivate)
        assertFalse(channel.isReadOnlyOnJoin)
    }

    @Test
    fun channelMetadata_forumAnnounceAndPrivate() {
        val forum = assertNotNull(CommunityChannel.fromEvent(CommunityTestEvents.forumMetadata))
        assertEquals(ChannelType.FORUM, forum.type)
        assertTrue(forum.isReadOnlyOnJoin)
        assertEquals("Ideas and bug reports", forum.about)
        val private = assertNotNull(CommunityChannel.fromEvent(CommunityTestEvents.privateMetadata))
        assertTrue(private.isPrivate)
    }

    @Test
    fun channelMetadata_unknownTypeAndMissingTags() {
        val sys = event(39000, listOf(listOf("d", "x-1"), listOf("t", "system"), listOf("hidden")))
        val channel = assertNotNull(CommunityChannel.fromEvent(sys))
        assertEquals(ChannelType.OTHER, channel.type)
        assertTrue(channel.isHidden)
        assertNull(channel.creator)
        assertNull(CommunityChannel.fromEvent(event(39000, listOf(listOf("name", "no id")))))
        assertNull(CommunityChannel.fromEvent(CommunityTestEvents.message))
    }

    @Test
    fun memberList_readsRolesAtIndexThree() {
        val members = assertNotNull(ChannelMembers.fromEvent(CommunityTestEvents.groupMembers))
        assertEquals(CHANNEL, members.channelId)
        assertEquals("owner", members.roleOf(ALICE))
        assertEquals("member", members.roleOf(BOB))
        assertTrue(members.contains(BOB))
    }

    @Test
    fun roomList_showsOpenRoomsAndMine_streamsBeforeForums() {
        val stream = CommunityChannel.fromEvent(CommunityTestEvents.groupMetadata)!!
        val forum = CommunityChannel.fromEvent(CommunityTestEvents.forumMetadata)!!
        val private = CommunityChannel.fromEvent(CommunityTestEvents.privateMetadata)!!
        val older = stream.copy(name = "old name", revisionAt = stream.revisionAt - 10)

        val notMember = buildRoomList(listOf(forum, stream, private, older), emptySet(), emptyMap())
        assertEquals(listOf(stream.id, forum.id), notMember.map { it.channel.id })
        assertEquals("agent-config", notMember.first().channel.name)

        val member = buildRoomList(listOf(forum, stream, private), setOf(private.id), emptyMap())
        assertEquals(listOf(private.id, stream.id, forum.id), member.map { it.channel.id })
        assertTrue(member.first().isMember)
    }

    @Test
    fun threadRefs_followNip10Markers() {
        assertNull(ThreadRef.of(CommunityTestEvents.message))
        assertEquals(ThreadRef(id(10), id(10)), ThreadRef.of(CommunityTestEvents.reply))
        assertEquals(ThreadRef(id(10), id(11)), ThreadRef.of(CommunityTestEvents.nestedReply))
        // Unmarked or root-only `e` tags do not make a reply (NIP-CW).
        val rootOnly = event(9, listOf(listOf("h", CHANNEL), listOf("e", id(10), "", "root")))
        assertNull(ThreadRef.of(rootOnly))
        val unmarked = event(9, listOf(listOf("h", CHANNEL), listOf("e", id(10))))
        assertNull(ThreadRef.of(unmarked))
    }

    @Test
    fun messages_topLevelAndBroadcast() {
        val top = CommunityMessage.fromEvent(CommunityTestEvents.message)!!
        assertTrue(top.isTopLevel)
        val reply = CommunityMessage.fromEvent(CommunityTestEvents.reply)!!
        assertFalse(reply.isTopLevel)
        val broadcast = CommunityMessage.fromEvent(
            CommunityTestEvents.reply.copy(tags = CommunityTestEvents.reply.tags + listOf(listOf("broadcast", "1"))),
        )!!
        assertTrue(broadcast.isTopLevel)
        assertNull(CommunityMessage.fromEvent(event(9, emptyList(), "no channel")))
    }

    @Test
    fun threadSummary_parsesExactShapeOnly() {
        val summary = assertNotNull(ThreadSummary.fromEvent(CommunityTestEvents.threadSummary))
        assertEquals(4, summary.replyCount)
        assertEquals(7, summary.descendantCount)
        assertEquals(1_751_500_123L, summary.lastReplyAt)
        assertEquals(listOf(BOB), summary.participants)
        val extraTag = CommunityTestEvents.threadSummary.copy(tags = CommunityTestEvents.threadSummary.tags + listOf(listOf("e", id(99))))
        assertNull(ThreadSummary.fromEvent(extraTag))
    }

    @Test
    fun windowBounds_mustAnswerTheRequestCursor() {
        val head = assertNotNull(WindowBounds.fromEvent(CommunityTestEvents.windowBounds(), CHANNEL, null))
        assertTrue(head.hasMore)
        assertEquals(WindowCursor(1_751_499_000, id(10)), head.nextCursor)

        val cursor = WindowCursor(1_751_499_000, id(10))
        assertNull(WindowBounds.fromEvent(CommunityTestEvents.windowBounds(), CHANNEL, cursor))
        val page2 = CommunityTestEvents.windowBounds(dSuffix = cursor.dSuffix, hasMore = false, next = null)
        assertFalse(assertNotNull(WindowBounds.fromEvent(page2, CHANNEL, cursor)).hasMore)

        // has_more must agree with next_cursor.
        assertNull(WindowBounds.fromEvent(CommunityTestEvents.windowBounds(hasMore = true, next = null), CHANNEL, null))
        assertNull(WindowBounds.fromEvent(CommunityTestEvents.windowBounds(), "other-channel", null))
    }

    @Test
    fun windowPage_needsExactlyOneBoundsFromTheRelay() {
        val events = listOf(CommunityTestEvents.message, CommunityTestEvents.threadSummary, CommunityTestEvents.windowBounds())
        val page = assertNotNull(splitWindowPage(events, CHANNEL, null, CommunityTestEvents.RELAY))
        assertEquals(listOf(CommunityTestEvents.message), page.rows)
        assertEquals(1, page.summaries.size)
        assertNull(splitWindowPage(events, CHANNEL, null, relayPubkey = BOB))
        assertNull(splitWindowPage(events + CommunityTestEvents.windowBounds(), CHANNEL, null, null))
        assertNull(splitWindowPage(listOf(CommunityTestEvents.message), CHANNEL, null, null))
    }

    @Test
    fun aux_appliesAuthorEditsDeletionsAndReactions() {
        val msg = CommunityMessage.fromEvent(CommunityTestEvents.message)!!
        val other = CommunityMessage.fromEvent(CommunityTestEvents.reply)!!
        val edit = event(40003, listOf(listOf("h", CHANNEL), listOf("e", msg.id)), "edited", id = id(30), createdAt = msg.createdAt + 5)
        val foreignEdit = event(40003, listOf(listOf("h", CHANNEL), listOf("e", msg.id)), "hijack", pubkey = BOB, id = id(31), createdAt = msg.createdAt + 9)
        val reaction = event(7, listOf(listOf("e", msg.id)), "🔥", pubkey = BOB, id = id(32))
        val delete = event(5, listOf(listOf("e", other.id)), pubkey = BOB, id = id(34))

        val result = applyAux(listOf(msg, other), listOf(edit, foreignEdit, reaction))
        assertEquals("edited", result[0].displayContent)
        assertEquals(mapOf("🔥" to setOf(BOB)), result[0].reactions)
        assertEquals(reaction.id, result[0].reactionId("🔥", BOB))
        // A whole text sent as a "reaction" is none.
        val text = event(7, listOf(listOf("e", msg.id)), "x".repeat(200_000), pubkey = BOB, id = id(36))
        assertEquals(setOf("🔥"), applyAux(listOf(msg), listOf(reaction, text))[0].reactions.keys)
        assertFalse(result[1].isDeleted)
        assertTrue(applyAux(listOf(msg, other), listOf(delete))[1].isDeleted)
        // The relay decides who may delete (an agent's owner may too), so a kind:5 it delivers counts.
        val ownerDelete = event(5, listOf(listOf("e", other.id)), id = id(33))
        assertTrue(applyAux(listOf(msg, other), listOf(ownerDelete))[1].isDeleted)

        // A deleted reaction no longer counts.
        val unreact = event(5, listOf(listOf("e", reaction.id)), pubkey = BOB, id = id(35))
        assertTrue(applyAux(listOf(msg), listOf(reaction, unreact))[0].reactions.isEmpty())
        assertNull(applyAux(listOf(msg), listOf(reaction, unreact))[0].reactionId("🔥", BOB))
        // A second reaction of the same author with the same emoji counts once; the newest id is kept.
        val again = event(7, listOf(listOf("e", msg.id)), "🔥", pubkey = BOB, id = id(37), createdAt = reaction.createdAt + 1)
        val twice = applyAux(listOf(msg), listOf(reaction, again))[0]
        assertEquals(mapOf("🔥" to setOf(BOB)), twice.reactions)
        assertEquals(again.id, twice.reactionId("🔥", BOB))
        assertNull(twice.reactionId("🔥", CommunityTestEvents.ALICE))
    }

    @Test
    fun messageActionTemplates_matchTheBuzzApps() {
        val target = id(10)
        val reaction = CommunityEventTemplates.reaction(target, " 👍 ", 1_000)
        assertEquals(CommunityKinds.REACTION, reaction.kind)
        // Exactly the target, as the Buzz phone app, desktop and buzz-sdk write it at d676c7b (and
        // upstream main): no NIP-25 `p` tag of the author, no `h` (the relay derives the room).
        assertEquals(listOf(listOf("e", target)), reaction.tags)
        assertEquals("👍", reaction.content)
        assertFailsWith<IllegalArgumentException> { CommunityEventTemplates.reaction(target, "  ", 1_000) }
        assertFailsWith<IllegalArgumentException> { CommunityEventTemplates.reaction("stream", "👍", 1_000) }

        assertEquals(listOf(listOf("e", id(11))), CommunityEventTemplates.removeReaction(id(11), 1_000).tags)
        assertEquals(CommunityKinds.DELETION, CommunityEventTemplates.removeReaction(id(11), 1_000).kind)

        val edit = CommunityEventTemplates.edit(CHANNEL, target, "new text", 1_000)
        assertEquals(CommunityKinds.STREAM_MESSAGE_EDIT, edit.kind)
        assertEquals(listOf(listOf("h", CHANNEL), listOf("e", target), listOf("buzz:mention-snapshot")), edit.tags)
        assertFailsWith<IllegalArgumentException> { CommunityEventTemplates.edit(CHANNEL, target, " ", 1_000) }

        val delete = CommunityEventTemplates.deleteOwn(CHANNEL, target, 1_000)
        assertEquals(CommunityKinds.DELETION, delete.kind)
        assertEquals(listOf(listOf("h", CHANNEL), listOf("e", target)), delete.tags)
        val remove = CommunityEventTemplates.removeMessage(CHANNEL, target, 1_000)
        assertEquals(CommunityKinds.GROUP_DELETE_EVENT, remove.kind)
        assertEquals(listOf(listOf("h", CHANNEL), listOf("e", target)), remove.tags)

        val reportMessage = CommunityEventTemplates.report(ReportTarget.Message(target, BOB), ReportType.SPAM, "  ads  ", 1_000)
        assertEquals(CommunityKinds.REPORT, reportMessage.kind)
        assertEquals(listOf(listOf("e", target, "spam"), listOf("p", BOB)), reportMessage.tags)
        assertEquals("ads", reportMessage.content)
        val reportPerson = CommunityEventTemplates.report(ReportTarget.Person(BOB), ReportType.IMPERSONATION, "x".repeat(900), 1_000)
        assertEquals(listOf(listOf("p", BOB, "impersonation")), reportPerson.tags)
        assertEquals(MAX_REPORT_REASON_LENGTH, reportPerson.content.length)
    }

    @Test
    fun timelineBuffer_countsLiveRepliesOnTopOfTheSummary() {
        val buffer = TimelineBuffer(CHANNEL, topLevelOnly = true)
        buffer.add(listOf(CommunityTestEvents.message))
        buffer.addSummaries(listOfNotNull(ThreadSummary.fromEvent(CommunityTestEvents.threadSummary)))
        // Newer than the summary's last reply: counted on top.
        assertTrue(buffer.add(listOf(CommunityTestEvents.reply, CommunityTestEvents.nestedReply)))
        assertEquals(listOf(id(10)), buffer.messages().map { it.id })
        val summary = buffer.threadSummaries().getValue(id(10))
        assertEquals(5, summary.replyCount)
        assertEquals(9, summary.descendantCount)
        assertEquals(BOB, summary.participants[1])
        // The same reply again changes nothing.
        assertFalse(buffer.add(listOf(CommunityTestEvents.reply)))
    }

    /** A reply deleted after it came live no longer counts: the only one deleted, the head shows no replies. */
    @Test
    fun timelineBuffer_aDeletedLiveReply_leavesTheCount() {
        fun deletion(kind: Int, target: String, n: Int) =
            event(kind, listOf(listOf("h", CHANNEL), listOf("e", target)), pubkey = BOB, createdAt = 1_760_025_900, id = id(n))
        val buffer = TimelineBuffer(CHANNEL, topLevelOnly = true)
        buffer.add(listOf(CommunityTestEvents.message, CommunityTestEvents.reply))
        assertEquals(1, buffer.threadSummaries().getValue(id(10)).replyCount)
        // Its author deletes the only reply: nothing is left to count, so the head has no chip.
        assertTrue(buffer.add(listOf(deletion(CommunityKinds.DELETION, id(11), 40))))
        assertNull(buffer.threadSummaries()[id(10)])

        // On top of the relay's summary: a room admin removes one of two live replies.
        val withSummary = TimelineBuffer(CHANNEL, topLevelOnly = true)
        withSummary.add(listOf(CommunityTestEvents.message))
        withSummary.addSummaries(listOfNotNull(ThreadSummary.fromEvent(CommunityTestEvents.threadSummary)))
        withSummary.add(listOf(CommunityTestEvents.reply, CommunityTestEvents.nestedReply))
        withSummary.add(listOf(deletion(CommunityKinds.GROUP_DELETE_EVENT, id(12), 41)))
        val summary = withSummary.threadSummaries().getValue(id(10))
        assertEquals(5, summary.replyCount)
        assertEquals(8, summary.descendantCount)
        assertEquals(1_760_025_700L, summary.lastReplyAt)
    }

    /**
     * A reply the relay's summary counted, deleted after the summary came (device test: an older
     * reply deleted in its thread): it leaves the count when this room saw it live or a thread
     * view loaded it. A deletion that came before the summary is already left out of it.
     */
    @Test
    fun timelineBuffer_aDeletedReplyTheSummaryCounted_leavesTheCount() {
        fun deletion(target: String, n: Int) =
            event(CommunityKinds.DELETION, listOf(listOf("h", CHANNEL), listOf("e", target)), pubkey = BOB, createdAt = 1_760_025_900, id = id(n))
        val summary = ThreadSummary(rootId = id(10), replyCount = 1, descendantCount = 1, lastReplyAt = 1_760_025_700, participants = listOf(BOB))
        // The reply in the summary (id 11, at its last reply time), as the thread view loaded it.
        val loaded = mapOf(id(11) to KnownReply(rootId = id(10), parentId = id(10), createdAt = 1_760_025_700))
        val buffer = TimelineBuffer(CHANNEL, topLevelOnly = true)
        buffer.add(listOf(CommunityTestEvents.message))
        buffer.addSummaries(listOf(summary))
        assertEquals(1, buffer.threadSummaries(loaded).getValue(id(10)).replyCount)
        assertTrue(buffer.add(listOf(deletion(id(11), 41))))
        assertNull(buffer.threadSummaries(loaded)[id(10)], "no reply left: no chip")
        // A reply no view here loaded: the count stays as the relay gave it.
        assertEquals(1, buffer.threadSummaries().getValue(id(10)).replyCount)

        // The deletion came before the summary (with the page): the summary counts what is left.
        val fromPage = TimelineBuffer(CHANNEL, topLevelOnly = true)
        fromPage.add(listOf(CommunityTestEvents.message, deletion(id(11), 42)))
        fromPage.addSummaries(listOf(summary))
        assertEquals(1, fromPage.threadSummaries(loaded).getValue(id(10)).replyCount)

        // Seen live, no newer than the summary (so counted in it), then deleted: off the count too.
        val live = TimelineBuffer(CHANNEL, topLevelOnly = true)
        live.add(listOf(CommunityTestEvents.message))
        live.addSummaries(listOf(summary.copy(replyCount = 2, descendantCount = 3)))
        live.add(listOf(CommunityTestEvents.reply, deletion(id(11), 43)))
        val left = live.threadSummaries().getValue(id(10))
        assertEquals(1, left.replyCount)
        assertEquals(2, left.descendantCount)
    }

    @Test
    fun systemNotices_parseKnownTypes_andHideUnknownOnes() {
        val joined = assertNotNull(CommunityMessage.fromEvent(CommunityTestEvents.memberJoined))
        assertEquals(SystemNotice(SystemNotice.Type.MEMBER_JOINED, ALICE, BOB, null), joined.notice)
        assertTrue(joined.isTopLevel)
        assertEquals(listOf(ALICE, BOB), joined.notice?.pubkeys)
        assertEquals(SystemNotice.Type.CHANNEL_CREATED, CommunityMessage.fromEvent(CommunityTestEvents.channelCreated)?.notice?.type)

        // A cleared topic arrives as an empty string; a bad pubkey is dropped, not shown.
        assertEquals(
            SystemNotice(SystemNotice.Type.TOPIC_CHANGED, null, null, null),
            SystemNotice.parse("""{"type":"topic_changed","actor":"not-a-key","topic":"  "}"""),
        )
        assertEquals("Boards", SystemNotice.parse("""{"type":"topic_changed","actor":"$ALICE","topic":"Boards"}""")?.text)

        // Unknown types and junk are not shown at all, rather than as raw JSON.
        assertNull(CommunityMessage.fromEvent(CommunityTestEvents.memberJoined.copy(content = """{"type":"huddle_party"}""")))
        assertNull(CommunityMessage.fromEvent(CommunityTestEvents.memberJoined.copy(content = "not json")))
        assertNull(CommunityMessage.fromEvent(CommunityTestEvents.memberJoined.copy(content = """{"type":7}""")))
        // A normal message carries no notice.
        assertNull(CommunityMessage.fromEvent(CommunityTestEvents.message)?.notice)
    }
}
