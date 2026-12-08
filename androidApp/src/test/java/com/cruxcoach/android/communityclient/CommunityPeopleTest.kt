package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.AgentWording
import com.cruxcoach.communityclient.ChannelMember
import com.cruxcoach.communityclient.CommunityEvent
import com.cruxcoach.communityclient.CommunityKinds
import com.cruxcoach.communityclient.CommunityMessage
import com.cruxcoach.communityclient.CommunityProfile
import com.cruxcoach.communityclient.applyAux
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** Who is who in a room: names with short keys, chips, who reacted, the action set, hidden runs. */
class CommunityPeopleTest {
    private val me = "b0".repeat(32)
    private val tomA = "a".repeat(64)
    private val tomB = "b".repeat(64)
    private val wes = "2".repeat(64)
    private val honey = "c".repeat(64)
    private val lena = "d3".repeat(32)
    private val room = "e".repeat(64)

    private fun profile(key: String, name: String, owner: String? = null) =
        CommunityProfile(key, name, null, null, 1, isAgent = owner != null, owner = owner)

    private fun msg(id: Int, author: String, reactions: Map<String, Set<String>> = emptyMap(), deleted: Boolean = false) =
        CommunityMessage(hex(id), room, author, 1_000L + id, 9, "m$id", thread = null, isBroadcast = false, mentions = emptyList(), isDeleted = deleted, reactions = reactions)

    private fun hex(n: Int) = n.toString(16).padStart(64, '0')

    private val profiles = mapOf(
        me to profile(me, "Kai"),
        tomA to profile(tomA, "Tom"),
        tomB to profile(tomB, "Tom"),
        wes to profile(wes, "Wes"),
        honey to profile(honey, "Honey", owner = wes),
        lena to profile(lena, "Lena"),
    )

    @Test
    fun twoMembersWithOneName_getTheirNpubEnds_asBuzzDoes() {
        val people = roomPeople(profiles, listOf(ChannelMember(tomA, "member"), ChannelMember(tomB, "member")), emptyList(), me)
        // The Buzz fixtures' suffixes for these keys (equal_priority_humans).
        assertEquals("Tom · rcaj", people.name(tomA))
        assertEquals("Tom · 04hu", people.name(tomB))
        assertEquals("Tom", people.plain(tomA))
        assertEquals("Kai", people.name(me))
    }

    @Test
    fun theMentionPicker_showsTheShortKey_theTextGetsThePlainName() {
        val members = listOf(me, tomA, tomB, lena)
        val people = roomPeople(profiles, members.map { ChannelMember(it, "member") }, emptyList(), me)
        val candidates = mentionCandidates(members, people, me)
        assertEquals(listOf(tomA, tomB, lena), candidates.map { it.pubkey })
        assertEquals(listOf("Tom", "Tom", "Lena"), candidates.map { it.label })
        assertEquals(listOf("Tom \u00b7 rcaj", "Tom \u00b7 04hu", "Lena"), candidates.map { it.pickerLabel })
    }

    @Test
    fun peopleTheTimelineShows_competeToo_andAnUnknownNameStaysNull() {
        val stranger = "f".repeat(64)
        val people = roomPeople(profiles, emptyList(), shownPeople(listOf(msg(1, tomA, reactions = mapOf("👍" to setOf(tomB))), msg(2, stranger))), me)
        assertEquals("Tom · rcaj", people.name(tomA))
        assertEquals("Tom · 04hu", people.name(tomB))
        assertNull(people.name(stranger))
    }

    @Test
    fun anAgentMeetingAPerson_takesItsOwnersName_inTheAppsWording() {
        val person = "1".repeat(64)
        val all = profiles + (person to profile(person, "Honey"))
        val german = PeopleWording(ofOwner = "%2\$s von %1\$s", marked = "%1\$s (Agent)", you = "Du")
        // Wes is no member here: his profile only lends the name.
        val people = roomPeople(all, listOf(ChannelMember(person, "member"), ChannelMember(honey, "member")), emptyList(), me, german)
        assertEquals("Honey", people.name(person))
        assertEquals("Honey von Wes", people.name(honey))
        assertEquals("Wes", people.ownerName(honey))
    }

    @Test
    fun wordingsWithTheSameWords_areEqual_andReadAsBefore() {
        val german = PeopleWording("%2\$s von %1\$s", "%1\$s (Agent)", "Du", "+%1\$d weitere")
        val again = PeopleWording("%2\$s von %1\$s", "%1\$s (Agent)", "Du", "+%1\$d weitere")
        assertNotSame(german, again)
        assertEquals(german, again)
        assertEquals(german.hashCode(), again.hashCode())
        assertEquals("Honey von Wes", german.agents.ofOwner("Wes", "Honey"))
        assertEquals("Honey (Agent)", german.agents.marked("Honey"))
        assertEquals("+2 weitere", german.more(2))
        // Without the app's words: the Buzz apps' English, as before.
        assertEquals(AgentWording.BUZZ.ofOwner("Wes", "Honey"), PeopleWording().agents.ofOwner("Wes", "Honey"))
        assertEquals(AgentWording.BUZZ.marked("Honey"), PeopleWording().agents.marked("Honey"))
        assertEquals("+2 more", PeopleWording().more(2))

        // A screen coming back hands over the same words: the view model's flow keeps what it has.
        val words = MutableStateFlow(german)
        words.value = again
        assertSame(german, words.value)
    }

    @Test
    fun anOwnerOutsideTheRoom_isNamedAgainstTheRoom_forTheAgentLine() {
        // Another Wes is a member: the agent line names the owner with his short key (Buzz labelFor).
        val otherWes = "5".repeat(64)
        val people = roomPeople(profiles + (otherWes to profile(otherWes, "Wes")), listOf(ChannelMember(otherWes, "member"), ChannelMember(honey, "member")), emptyList(), me)
        assertEquals("Wes \u00b7 w2gm", people.ownerName(honey))
        assertEquals("the member keeps his name in the room", "Wes", people.name(otherWes))
    }

    @Test
    fun aNamelessMember_takesPartWithTheirShortKey_soNobodyCanCopyIt() {
        val nameless = "7".repeat(64)
        val copycat = "8".repeat(64)
        val short = shortNpubOf(nameless)
        assertEquals("npub1wamhwam\u2026hyj388", short)
        val alone = roomPeople(profiles, listOf(ChannelMember(nameless, "member"), ChannelMember(tomA, "member")), emptyList(), me)
        assertNull("nobody copies it: the row shows the short key as it is", alone.name(nameless))
        val copied = roomPeople(
            profiles + (copycat to profile(copycat, short)),
            listOf(ChannelMember(nameless, "member"), ChannelMember(copycat, "member")), emptyList(), me,
        )
        assertEquals("$short \u00b7 j388", copied.name(nameless))
        assertEquals("j388", copied.suffix(nameless))
        assertEquals("$short \u00b7 3qws", copied.name(copycat))
        assertNull("initials stay a person icon", copied.plain(nameless))
        // The user without a name goes by "Du"; a member who calls themselves that gets the short key.
        val noName = "9".repeat(64)
        val you = roomPeople(profiles + (me to profile(me, "Du")), listOf(ChannelMember(me, "member"), ChannelMember(noName, "member")), emptyList(), noName, PeopleWording(you = "Du"))
        assertNull(you.name(noName))
        assertEquals("Du \u00b7 jruf", you.name(me))
    }

    @Test
    fun chips_roleFirst_thenAgentOrBot() {
        val bot = "9".repeat(64)
        val people = roomPeople(
            profiles + (bot to profile(bot, "Relay helper")),
            listOf(ChannelMember(wes, "owner"), ChannelMember(lena, "admin"), ChannelMember(honey, "admin"), ChannelMember(bot, "bot"), ChannelMember(tomA, "member")),
            emptyList(), me,
        )
        assertEquals(listOf(PersonChip.OWNER), people.chips(wes))
        assertEquals(listOf(PersonChip.ADMIN), people.chips(lena))
        assertEquals(listOf(PersonChip.ADMIN, PersonChip.AGENT), people.chips(honey))
        assertEquals(listOf(PersonChip.BOT), people.chips(bot))
        assertEquals(emptyList<PersonChip>(), people.chips(tomA))
        assertNull(people.ownerName(tomA))
    }

    @Test
    fun whoReacted_comesFromTheReactions_withOrWithoutAPTag() {
        val target = msg(1, lena)
        fun reaction(id: Int, author: String, tags: List<List<String>>, emoji: String = "🔥") =
            CommunityEvent(hex(100 + id), author, 2_000L + id, CommunityKinds.REACTION, tags, emoji, "00".repeat(64))
        val rows = applyAux(
            listOf(target),
            listOf(
                // Ours and the Buzz apps': only the target.
                reaction(1, tomB, listOf(listOf("e", target.id))),
                // Another client's NIP-25 reaction: the author's `p` after the target.
                reaction(2, me, listOf(listOf("e", target.id), listOf("p", lena))),
                // Another client without any `p` and with a second `e`: the last `e` is the target.
                reaction(3, tomA, listOf(listOf("e", hex(77)), listOf("e", target.id))),
                reaction(4, wes, listOf(listOf("e", target.id)), emoji = "👍"),
            ),
        )
        val message = rows.single()
        val people = roomPeople(profiles, emptyList(), shownPeople(rows), me)
        // The user first, then by the names shown: "Tom · 04hu" before "Tom · rcaj".
        assertEquals(listOf(me, tomB, tomA), whoReacted(message, "🔥", people, me))
        assertEquals(listOf(wes), whoReacted(message, "👍", people, me))
        assertEquals(emptyList<String>(), whoReacted(message, "🎉", people, me))
    }

    @Test
    fun actions_own_others_admin_deleted() {
        val own = msg(1, me)
        val others = msg(2, lena)
        assertEquals(
            listOf(MessageAction.REPLY, MessageAction.COPY, MessageAction.EDIT, MessageAction.DELETE),
            messageActions(own, me, myRole = "member", canReply = true),
        )
        assertEquals(
            listOf(MessageAction.COPY, MessageAction.EDIT, MessageAction.DELETE),
            messageActions(own, me, myRole = "admin", canReply = false),
        )
        assertEquals(
            listOf(MessageAction.REPLY, MessageAction.COPY, MessageAction.REPORT, MessageAction.HIDE),
            messageActions(others, me, myRole = "member", canReply = true),
        )
        assertEquals(
            listOf(MessageAction.REPLY, MessageAction.COPY, MessageAction.REPORT, MessageAction.HIDE, MessageAction.REMOVE),
            messageActions(others, me, myRole = "admin", canReply = true),
        )
        assertEquals(MessageAction.REMOVE, messageActions(others, me, myRole = "owner", canReply = false).last())
        assertEquals(emptyList<MessageAction>(), messageActions(msg(3, lena, deleted = true), me, myRole = "admin", canReply = true))
    }

    /** "Save" for a message with exactly one attachment, after copy; never on a deleted one. */
    @Test
    fun actions_saveForOneAttachment() {
        assertEquals(
            listOf(MessageAction.REPLY, MessageAction.COPY, MessageAction.SAVE, MessageAction.REPORT, MessageAction.HIDE),
            messageActions(msg(2, lena), me, myRole = "member", canReply = true, canSave = true),
        )
        assertEquals(
            listOf(MessageAction.COPY, MessageAction.SAVE, MessageAction.EDIT, MessageAction.DELETE),
            messageActions(msg(1, me), me, myRole = "member", canReply = false, canSave = true),
        )
        assertEquals(emptyList<MessageAction>(), messageActions(msg(3, lena, deleted = true), me, myRole = "member", canReply = true, canSave = true))
    }

    @Test
    fun aHiddenPersonsThreadReplies_foldPerRun_neverTheUsersOwn() {
        val rows = foldHidden(listOf(msg(1, tomA), msg(2, tomA), msg(3, lena), msg(4, tomA), msg(5, me)), setOf(tomA, me), me)
        assertEquals(
            listOf(ThreadRow.Hidden(tomA, hex(2), 2), ThreadRow.Shown(msg(3, lena)), ThreadRow.Hidden(tomA, hex(4), 1), ThreadRow.Shown(msg(5, me))),
            rows,
        )
        assertEquals("keyed by the run's newest reply", "hidden-${hex(2)}", rows.first().key)
    }
}
