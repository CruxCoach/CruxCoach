package com.cruxcoach.android.communityclient

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.cruxcoach.android.data.DarkModeSetting
import com.cruxcoach.android.ui.theme.CruxCoachTheme
import com.cruxcoach.communityclient.ChannelMember
import com.cruxcoach.communityclient.ChannelType
import com.cruxcoach.communityclient.CommunityChannel
import com.cruxcoach.communityclient.CommunityException
import com.cruxcoach.communityclient.CommunityMessage
import com.cruxcoach.communityclient.CommunityProfile
import com.cruxcoach.communityclient.MentionCandidate
import com.cruxcoach.communityclient.Npub
import com.cruxcoach.communityclient.RoomListItem
import com.cruxcoach.communityclient.StreamTimeline
import com.cruxcoach.communityclient.SystemNotice
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * People in a room: names in messages are marked and open the person, the `@` suggestions leave
 * the field its place above the keyboard, and the member chip lists who is there. Invented people.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // Real text layout: a tap has to find the name in the line.
@Config(application = Application::class, qualifiers = "en-w411dp-h891dp-xhdpi")
class CommunityMentionsTest {
    @get:Rule val compose = createComposeRule()

    private val room = "6d0f3a52-1c7e-4b9a-9f20-3e5a7c1b2d40"
    private val me = "b0".repeat(32)
    private val mira = "a1".repeat(32)
    private val jonas = "c2".repeat(32)
    private val helper = "d3".repeat(32)
    private val nameless = "e4".repeat(32)
    private val profiles = listOf(me to "Kai Weber", mira to "Mira Stein", jonas to "Jonas Berg", helper to "Helper")
        .associate { (key, name) -> key to CommunityProfile(key, name, null, null, 1) }
    private val members = listOf(
        ChannelMember(nameless, "member"), ChannelMember(helper, "bot"), ChannelMember(me, "member"), ChannelMember(mira, "member"), ChannelMember(jonas, "owner"),
    )
    private val people = roomPeople(profiles, members, emptyList(), me)

    private fun message(text: String, vararg mentions: String) =
        CommunityMessage("1".repeat(64), room, jonas, 1_000, 9, text, thread = null, isBroadcast = false, mentions = mentions.toList())

    private fun screen(content: @Composable () -> Unit) = compose.setContent { CruxCoachTheme(DarkModeSetting.LIGHT) { content() } }

    // ── Names in messages ────────────────────────────────────────────────────

    /** Taps [name] where it stands in the text that holds it. */
    private fun tapName(name: String) {
        val node = compose.onNode(hasText(name, substring = true), useUnmergedTree = true)
        val layouts = mutableListOf<TextLayoutResult>()
        node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
        val layout = layouts.single()
        val box = layout.getBoundingBox(layout.layoutInput.text.text.indexOf(name) + 2)
        node.performTouchInput { click(box.center) }
        compose.waitForIdle()
    }

    private fun opened(text: String, vararg mentions: String, tap: String): List<String> {
        val opened = mutableListOf<String>()
        var threads = 0
        screen {
            CompositionLocalProvider(LocalOpenPerson provides { opened += it }) {
                MessageRow(message(text, *mentions), people, me, thread = null, onOpenThread = { threads++ })
            }
        }
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(tap, substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        tapName(tap)
        assertEquals(if (opened.isEmpty()) 1 else 0, threads, "a name opens its person, not the thread")
        return opened
    }

    @Test
    fun aTapOnAName_opensThePerson() = assertEquals(listOf(mira), opened("Hallo @Mira Stein, kommst du?", mira, tap = "@Mira Stein"))

    @Test
    fun aTapOnAName_inMarkdown_opensThePerson() =
        assertEquals(listOf(mira), opened("**Heute** mit @Mira Stein\n- siehe https://example.org", mira, tap = "@Mira Stein"))

    /** The message tags nobody of that name, so it reached nobody: ordinary words, a tap opens the thread. */
    @Test
    fun aNameNobodyWasTaggedBy_isText() = assertEquals(emptyList(), opened("Hallo @Mira Stein", tap = "@Mira Stein"))

    /** Someone writes the app's own kind of link by hand: it opens nobody the message does not tag. */
    @Test
    fun aHandWrittenPersonLink_opensNobody() {
        val opened = mutableListOf<String>()
        screen { CompositionLocalProvider(LocalOpenPerson provides { opened += it }) { MessageRow(message("[@Admin](cruxcoach-person:$mira) x", jonas), people, me, null, null) } }
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("@Admin", substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        tapName("@Admin")
        assertEquals(emptyList(), opened)
    }

    @Test
    fun theTextsOwnLinks_keepTheirUnderline() {
        assertTrue(onlyMentionsAreLinks("**Hi** @Mira Stein & @Jonas!"))
        for (text in listOf("@Mira https://example.org", "@Mira [x](y)", "@Mira www.example.org", "@Mira a@b.de", "<b>@Mira</b>")) assertFalse(onlyMentionsAreLinks(text), text)
    }

    // ── Suggestions ──────────────────────────────────────────────────────────

    private val crowd = (1..12).map { MentionCandidate(it.toString(16).padStart(64, '0'), "Person $it") } + MentionCandidate(mira, "Mira Stein")

    /**
     * Device round 1.1.: with the keyboard open there were about 240 dp for suggestions and field,
     * six suggestions took them all, and the field was a line nobody could read.
     */
    @Test
    fun suggestions_leaveTheFieldItsHeight_andScroll() {
        screen { Column(Modifier.width(411.dp).height(200.dp)) { Composer("Message", sending = false, error = null, onSend = { _, _ -> true }, mentionable = crowd) } }
        compose.onNodeWithTag("community_composer").performTextInput("@")
        compose.onNodeWithTag("community_mention_suggestions").assertIsDisplayed()
        compose.onNodeWithTag("community_composer").assertHeightIsAtLeast(48.dp).assertIsDisplayed()
        compose.onNodeWithTag("community_send").assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun aNameWithASpace_isSuggestedToItsEnd_andPicked() {
        val sent = mutableListOf<Pair<String, List<MentionCandidate>>>()
        screen { Composer("Message", sending = false, error = null, onSend = { text, chosen -> sent += text to chosen; true }, mentionable = crowd) }
        compose.onNodeWithTag("community_composer").performTextInput("Hi @mira s")
        compose.onNodeWithText("Mira Stein").performClick()
        compose.onNodeWithTag("community_composer").assert(hasText("Hi @Mira Stein "))
        compose.onNodeWithTag("community_mention_suggestions").assertDoesNotExist()
        compose.onNodeWithTag("community_send").performClick()
        assertEquals("Hi @Mira Stein" to listOf(mira), sent.single().let { (text, chosen) -> text to chosen.map { it.pubkey } })
    }

    /** The member list comes after the `@` (a slow connection): the suggestions come with it. */
    @Test
    fun membersThatComeLate_areSuggestedThen() {
        var mentionable by mutableStateOf(emptyList<MentionCandidate>())
        screen { Composer("Message", sending = false, error = null, onSend = { _, _ -> true }, mentionable = mentionable) }
        compose.onNodeWithTag("community_composer").performTextInput("@Mi")
        compose.onNodeWithTag("community_mention_suggestions").assertDoesNotExist()
        mentionable = crowd
        compose.waitForIdle()
        compose.onNodeWithText("Mira Stein").assertIsDisplayed()
    }

    // ── Members ──────────────────────────────────────────────────────────────

    private fun state() = RoomScreenState(
        channelId = room,
        room = RoomListItem(
            CommunityChannel(
                id = room, name = "boulder-treff", type = ChannelType.STREAM, about = "About", topic = null, isPrivate = false, isHidden = false,
                isArchived = false, joinRole = "member", labels = emptyList(), creator = null, createdAt = null, revisionAt = 1, ttlDeadline = null,
            ),
            isMember = true, lastActivityAt = null, myRole = "member",
        ),
        header = RoomHeader("boulder-treff", members = members.size), loading = false, people = people, me = me, members = members.map { it.pubkey },
    )

    @Test
    fun theMemberChip_opensTheMembers_theInfoButtonTheInfo() {
        val calls = mutableListOf<String>()
        screen { CommunityRoomContent(state(), RoomActions(onOpenInfo = { calls += "info" }, onOpenMembers = { calls += "members" })) }
        compose.onNodeWithTag("community_chip_members").performClick()
        compose.onNodeWithTag("community_room_info_button").performClick()
        assertEquals(listOf("members", "info"), calls)
    }

    @Test
    fun members_areListedWithNameOrNpub_rolesFirst_botsLast() {
        assertEquals(listOf(jonas, me, mira, nameless, helper), memberOrder(members.map { it.pubkey }, people))
        assertEquals(listOf(mira), findMembers(members.map { it.pubkey }, people, " mira"))
        assertEquals(listOf(nameless), findMembers(members.map { it.pubkey }, people, Npub.of(nameless).take(20)))

        val sheets = PeopleSheets(members = true, person = null)
        val asked = mutableListOf<String>()
        screen { Box { PeopleSheetsHost(sheets, state(), onMessage = { asked += it }, onSetHidden = { _, _ -> }) } }
        compose.onNodeWithText("Jonas Berg").assertIsDisplayed()
        compose.onNodeWithTag("community_members_list").performScrollToNode(hasText(shortNpubOf(nameless)))
        compose.onNodeWithText(shortNpubOf(nameless)).assertIsDisplayed()
        compose.onNodeWithTag("community_members_list").performScrollToNode(hasText("Mira Stein"))
        // Sheets live in a window of their own: their clicks go through the semantics action.
        compose.onNodeWithTag("community_member_${mira.take(8)}").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        assertEquals(mira, sheets.person)
        compose.onNodeWithTag("community_person_message").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        assertEquals(listOf(mira), asked)
        assertFalse(sheets.membersOpen)
        assertNull(sheets.person)
    }

    /** On the user's own sheet there is nobody to write to or hide. */
    @Test
    fun theOwnSheet_offersOnlyTheNpub() {
        screen { Box { PersonSheet(me, people, me, hidden = false, onMessage = {}, onSetHidden = {}, onDismiss = {}) } }
        compose.onNodeWithTag("community_person_copy").assertIsDisplayed()
        compose.onNodeWithTag("community_person_message").assertDoesNotExist()
        compose.onNodeWithTag("community_person_hide").assertDoesNotExist()
    }

    /** A failed read left the room without members until it was opened again: no list, no suggestions. */
    @Test
    fun aMemberListThatFails_isReadAgain() = runTest {
        var tries = 0
        val read = retryingMembers { if (++tries < 4) throw CommunityException("timeout") else members }
        assertEquals(members, read)
        assertEquals(3_000L + 6_000L + 12_000L, currentTime)
    }

    @Test
    fun whoCameOrWent_isTheNewestNotice() {
        fun notice(n: Int, type: SystemNotice.Type) =
            message("").copy(id = n.toString().padStart(64, '0'), notice = SystemNotice(type, mira, mira, null))
        val joined = notice(1, SystemNotice.Type.MEMBER_JOINED)
        val topic = notice(2, SystemNotice.Type.TOPIC_CHANGED)
        assertNull(newestMemberChange(StreamTimeline(messages = listOf(message("x"), topic))))
        assertEquals(joined.id, newestMemberChange(StreamTimeline(messages = listOf(joined, topic, message("x")))))
    }
}
