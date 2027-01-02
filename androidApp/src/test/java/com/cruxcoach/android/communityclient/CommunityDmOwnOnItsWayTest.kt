package com.cruxcoach.android.communityclient

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import com.cruxcoach.android.communityclient.DmFixtures.ME
import com.cruxcoach.android.communityclient.DmFixtures.MIRA
import com.cruxcoach.android.communityclient.DmFixtures.MIRA_DM
import com.cruxcoach.android.communityclient.DmFixtures.PAUL
import com.cruxcoach.android.communityclient.DmFixtures.PAUL_DM
import com.cruxcoach.android.communityclient.DmFixtures.PROFILES
import com.cruxcoach.android.communityclient.DmFixtures.ROOMS
import com.cruxcoach.android.communityclient.DmFixtures.TEAM_DM
import com.cruxcoach.communityclient.CommunityEvent
import com.cruxcoach.communityclient.CommunityKinds
import com.cruxcoach.communityclient.DmPreview
import com.cruxcoach.communityclient.OutgoingMessage
import com.cruxcoach.communityclient.OutgoingState
import com.cruxcoach.communityclient.SessionState
import com.cruxcoach.communityclient.ThreadRef
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An own message to a DM still in the outbox (offline, on its way, not sent) is the DM's line at
 * once, with the clock or the warning sign and the time it was written, and moves the DM up; once
 * the relay's copy of it (or a newer message) is the DM's newest, that is the line. Before, the
 * line kept the older message until the relay's copy came. Invented content, no network.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CommunityDmOwnOnItsWayTest {
    @get:Rule val compose = createComposeRule()

    private val now = 1_800_100_000L
    private var counter = 0

    private fun id() = "%064x".format(++counter)

    private fun preview(author: String, at: Long, text: String = "hello", id: String = id()) = DmPreview(id, author, at, text, null, false)

    private fun outgoing(
        dm: String,
        at: Long,
        text: String,
        state: OutgoingState = OutgoingState.SENDING,
        signedAs: String? = null,
        priorIds: List<String> = emptyList(),
        kind: Int = CommunityKinds.STREAM_MESSAGE,
        replyTo: ThreadRef? = null,
    ) = OutgoingMessage(
        "local-${++counter}", dm, text, emptyList(), at,
        event = signedAs?.let { CommunityEvent(it, ME, at, kind, emptyList(), text, "f".repeat(128)) },
        state = state, priorIds = priorIds, kind = kind, replyTo = replyTo,
    )

    private fun list(previews: Map<String, DmPreview>, outbox: List<OutgoingMessage>, session: SessionState = SessionState.Ready) =
        buildListState(ROOMS, emptyMap(), RoomPrefs(), session, now = now, dmLooks = dmLooks(ROOMS.rooms, PROFILES, ME, previews = previews, outgoing = ownOnItsWay(outbox, session)))

    private fun lineOf(state: CommunityListState, dm: String) = state.dms.single { it.id == dm }.dm!!.last!!

    @Test
    fun anOwnMessageOffline_isTheLineAtOnce_withTheClockAndItsTime_andMovesTheDmUp() {
        val previews = mapOf(MIRA_DM to preview(ME, now - 600, "von vorhin"), PAUL_DM to preview(PAUL, now - 60))
        assertEquals(listOf(PAUL_DM, MIRA_DM, TEAM_DM), list(previews, emptyList()).dms.map { it.id })

        val waiting = list(previews, listOf(outgoing(MIRA_DM, now - 5, "**dm** offline")))
        assertEquals(listOf(MIRA_DM, PAUL_DM, TEAM_DM), waiting.dms.map { it.id }, "the newest activity")
        val line = lineOf(waiting, MIRA_DM)
        assertEquals("dm offline", line.text, "plain words")
        assertTrue(line.mine)
        assertEquals(now - 5, line.at, "the time it was written")
        assertEquals(OutgoingState.SENDING, line.sending)
    }

    @Test
    fun notSent_showsTheWarning_andGoneOut_noSymbol_untilTheRelaysCopy() {
        val previews = mapOf(MIRA_DM to preview(MIRA, now - 600))
        assertEquals(OutgoingState.FAILED, lineOf(list(previews, listOf(outgoing(MIRA_DM, now - 5, "nope", OutgoingState.FAILED))), MIRA_DM).sending)
        // The relay took it, its copy is not here yet: the line stays, not the older message for a moment.
        val out = lineOf(list(previews, listOf(outgoing(MIRA_DM, now - 5, "raus", OutgoingState.SENT, signedAs = id()))), MIRA_DM)
        assertEquals("raus", out.text)
        assertNull(out.sending)
    }

    /**
     * Device round 3c, G3c-6: a DM sent offline stood in the list as "not sent" with the red sign,
     * though it goes by itself once the connection is back. Waiting for it, it shows the clock;
     * the sign only for one that will not go by itself.
     */
    @Test
    fun failedForWantOfAConnection_showsTheClock_untilItWillNotGoByItself() {
        val previews = mapOf(MIRA_DM to preview(MIRA, now - 600))
        val offline = outgoing(MIRA_DM, now - 5, "dm offline", OutgoingState.FAILED).copy(error = "offline: not sent", waitsForConnection = true)
        for (session in listOf(SessionState.Offline("offline", 5), SessionState.Connecting, SessionState.Authenticating)) {
            assertEquals(OutgoingState.SENDING, lineOf(list(previews, listOf(offline), session), MIRA_DM).sending, "$session")
            assertEquals(OutgoingState.FAILED, lineOf(list(previews, listOf(offline.copy(waitsForConnection = false)), session), MIRA_DM).sending, "$session")
        }
    }

    /**
     * Review of G3c-6: the relay gave no answer in time while the connection stood (or the media
     * server failed): the message waits for a sign-in that does not come while the session stays
     * up. Its row on the DM's screen says "not sent" with "Retry"; the list said "Sending" with the
     * clock for as long as the session stayed up. Connected, the line shows the warning sign too.
     */
    @Test
    fun failedForWantOfAConnection_whileConnected_showsTheWarning_asItsRowSaysNotSent() {
        val previews = mapOf(MIRA_DM to preview(MIRA, now - 600))
        val noAnswer = outgoing(MIRA_DM, now - 5, "keine Antwort", OutgoingState.FAILED).copy(error = "timeout: no answer from the relay", waitsForConnection = true)
        assertEquals(OutgoingState.FAILED, lineOf(list(previews, listOf(noAnswer), SessionState.Ready), MIRA_DM).sending)
        // The connection drops: now it goes by itself once the session is back.
        assertEquals(OutgoingState.SENDING, lineOf(list(previews, listOf(noAnswer), SessionState.Offline("closed", 2)), MIRA_DM).sending)
    }

    @Test
    fun theRelaysCopy_signedAnewLater_isTheLine_withItsTime() {
        val first = id()
        // Offline it was signed at once; back online it went out signed anew (a later time).
        val again = outgoing(MIRA_DM, now + 30, "dm offline", OutgoingState.SENT, signedAs = id(), priorIds = listOf(first))
        val copy = preview(ME, now + 30, "dm offline", id = again.sentAs.first())
        val line = lineOf(list(mapOf(MIRA_DM to copy), listOf(again)), MIRA_DM)
        assertNull(line.sending)
        assertEquals(now + 30, line.at)
        // The copy of the first signing, should the relay have stored that one: the same.
        val old = preview(ME, now - 5, "dm offline", id = first)
        assertNull(lineOf(list(mapOf(MIRA_DM to old), listOf(again.copy(state = OutgoingState.SENDING))), MIRA_DM).sending)
    }

    @Test
    fun aNewerMessageOfSomeoneElse_isTheLine() {
        val waiting = outgoing(MIRA_DM, now - 5, "warte")
        val answer = lineOf(list(mapOf(MIRA_DM to preview(MIRA, now - 1, "schon da")), listOf(waiting)), MIRA_DM)
        assertEquals("schon da", answer.text)
        assertNull(answer.sending)
    }

    @Test
    fun theNewestOfSeveral_aThreadReplyCounts_otherRoomsAndTopicsNot() {
        val outbox = listOf(
            outgoing(MIRA_DM, now - 20, "erste"),
            outgoing(MIRA_DM, now - 10, "zweite", OutgoingState.FAILED),
            outgoing(PAUL_DM, now - 8, "im Faden", replyTo = ThreadRef("a".repeat(64), "a".repeat(64))),
            outgoing(DmFixtures.ROOM, now - 2, "im Raum"),
            outgoing(TEAM_DM, now - 3, "Thema", kind = CommunityKinds.FORUM_POST),
        )
        val state = list(emptyMap(), outbox)
        assertEquals("zweite", lineOf(state, MIRA_DM).text)
        assertEquals(OutgoingState.FAILED, lineOf(state, MIRA_DM).sending)
        assertEquals("im Faden", lineOf(state, PAUL_DM).text)
        assertNull(state.dms.single { it.id == TEAM_DM }.dm!!.last)
        assertTrue(state.rooms.all { it.dm == null })
    }

    /** On screen the clock or the warning sign beside the time; TalkBack hears which (the line is one phrase for it, its symbols have no node). */
    @Test
    fun theRow_showsTheClockOrTheWarning_andSaysIt() {
        val outbox = listOf(outgoing(MIRA_DM, now - 5, "unterwegs"), outgoing(PAUL_DM, now - 4, "hängt", OutgoingState.FAILED))
        compose.setContent { MaterialTheme { CommunityListScreen(list(emptyMap(), outbox), CommunityListActions(), onNavigateBack = {}) } }
        fun spoken(dm: String): String {
            compose.onNodeWithTag("community_room_list").performScrollToNode(hasTestTag("community_room_$dm"))
            return compose.onNodeWithTag("community_room_$dm").fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription)!!.last()
        }
        assertTrue(spoken(MIRA_DM).contains("unterwegs, Sending, "), spoken(MIRA_DM))
        assertTrue(spoken(PAUL_DM).contains("hängt, not sent, "), spoken(PAUL_DM))
    }
}
