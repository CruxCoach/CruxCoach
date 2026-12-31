package com.cruxcoach.communityclient

import com.cruxcoach.communityclient.CommunityTestEvents.CHANNEL
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class RoomOutboxTest {
    private class Relay {
        val sent = mutableListOf<CommunityEvent>()
        val answers = ArrayDeque<CompletableDeferred<Pair<Boolean, String>>>()
        fun next(): CompletableDeferred<Pair<Boolean, String>> = CompletableDeferred<Pair<Boolean, String>>().also { answers.addLast(it) }
        suspend fun publish(event: CommunityEvent): PublishResult {
            sent += event
            val (ok, message) = answers.removeFirst().await()
            return PublishResult(event, ok, message)
        }
    }

    private var now = 1_000L

    /** The session's sign-in count while it is connected; null while it is not. */
    private var connected: Int? = null

    private fun TestScope.outbox(signer: FakeSigner, relay: Relay, failSigning: () -> Boolean = { false }) =
        RoomOutbox(this, { if (failSigning()) error("refused") else signer.sign(it) }, relay::publish, { now }, connection = { connected })

    private fun RoomOutbox.state(localId: String) = items.value.single { it.localId == localId }.state

    /**
     * Written offline: on the next connection the messages go by themselves, signed anew in the
     * order they were sent, once. The one the relay refused waits for "Nochmal".
     */
    @Test
    fun offlineFailures_goAgainOnTheNextConnection_onceAndInOrder_refusalsWait() = runTest {
        val relay = Relay()
        relay.next().complete(false to "$PUBLISH_NOT_SENT, not connected to the community")
        relay.next().complete(false to "invalid: refused")
        relay.next().complete(false to "$PUBLISH_NOT_SENT, not connected to the community")
        val signer = FakeSigner()
        val box = outbox(signer, relay)
        val first = box.send(CHANNEL, "first", emptyList())
        val refused = box.send(CHANNEL, "refused", emptyList())
        val third = box.send(CHANNEL, "third", emptyList())
        runCurrent()
        assertEquals(List(3) { OutgoingState.FAILED }, box.items.value.map { it.state })
        // Offline they wait for the connection, on their way; the refused one does not.
        assertEquals(listOf(true, false, true), box.items.value.map { it.waitsForConnection })
        // Still offline: nothing goes.
        box.reconnected()
        runCurrent()
        assertEquals(3, relay.sent.size)

        connected = 1
        now += 30
        relay.next().complete(true to "")
        relay.next().complete(true to "")
        box.reconnected()
        runCurrent()
        assertEquals(listOf("first", "third"), relay.sent.drop(3).map { it.content })
        assertEquals(listOf(now, now + 1), relay.sent.drop(3).map { it.createdAt })
        assertEquals(OutgoingState.SENT, box.state(first))
        assertEquals(OutgoingState.SENT, box.state(third))
        assertEquals(OutgoingState.FAILED, box.state(refused))
        assertEquals("invalid: refused", box.items.value.single { it.localId == refused }.error)
        assertTrue(box.items.value.none { it.waitsForConnection })
        // Once: neither this connection again nor the next one sends anything more.
        box.reconnected()
        connected = 2
        box.reconnected()
        runCurrent()
        assertEquals(5, relay.sent.size)
    }

    /** A try that failed on this connection waits for the next one; then the event the relay may have goes as it is. */
    @Test
    fun aDropOnThisConnection_waitsForTheNext_thenTheSameEventGoes() = runTest {
        val relay = Relay()
        relay.next().complete(false to "offline: connection closed")
        val signer = FakeSigner()
        connected = 1
        val box = outbox(signer, relay)
        box.send(CHANNEL, "maybe there", emptyList())
        runCurrent()
        box.reconnected()
        runCurrent()
        assertEquals(1, relay.sent.size, "the line it went out on is no new connection")

        connected = 2
        now += 60
        relay.next().complete(false to "duplicate: already have this event")
        box.reconnected()
        runCurrent()
        assertEquals(relay.sent[0], relay.sent[1], "the relay may have it: the same id goes again")
        assertEquals(1, signer.count)
        assertEquals(OutgoingState.SENT, box.items.value.single().state)
    }

    /** No answer, and too old to go as it is: signed anew it could show twice, so it waits for "Nochmal". */
    @Test
    fun anOldEventTheRelayMayHave_waitsForTheUser() = runTest {
        val relay = Relay()
        relay.next().complete(false to "timeout: no answer from the relay")
        val signer = FakeSigner()
        connected = 1
        val box = outbox(signer, relay)
        box.send(CHANNEL, "maybe there", emptyList())
        runCurrent()
        assertTrue(box.items.value.single().waitsForConnection)
        connected = 2
        now += RoomOutbox.SAME_EVENT_SECONDS + 1
        box.reconnected()
        runCurrent()
        assertEquals(1, relay.sent.size)
        assertEquals(OutgoingState.FAILED, box.items.value.single().state)
        assertFalse(box.items.value.single().waitsForConnection, "it will not go by itself: \"not sent\"")
    }

    /** The connection came back before the failure did: the message goes at once. */
    @Test
    fun aFailureAfterTheConnectionCameBack_goesAtOnce() = runTest {
        val relay = Relay()
        val answer = relay.next()
        val box = outbox(FakeSigner(), relay)
        box.send(CHANNEL, "late", emptyList())
        runCurrent()
        connected = 1
        box.reconnected()
        runCurrent()
        assertEquals(1, relay.sent.size, "nothing waited yet")
        relay.next().complete(true to "")
        answer.complete(false to "$PUBLISH_NOT_SENT, not connected to the community")
        runCurrent()
        assertEquals(2, relay.sent.size)
        assertEquals(OutgoingState.SENT, box.items.value.single().state)
        assertTrue(RoomOutbox.connectionLost("timeout: no answer from the relay"))
        assertTrue(!RoomOutbox.connectionLost("rate-limited: slow down"))
        assertTrue(!RoomOutbox.connectionLost(null))
    }

    @Test
    fun showsAtOnce_thenSentWhenTheRelayTakesIt() = runTest {
        val relay = Relay()
        val answer = relay.next()
        val box = outbox(FakeSigner(), relay)
        val id = box.send(CHANNEL, "hello", listOf(CommunityTestEvents.ALICE))
        val first = box.items.value.single()
        assertEquals(id, first.localId)
        assertEquals(OutgoingState.SENDING, first.state)
        assertEquals("hello", first.text)
        runCurrent()
        val event = relay.sent.single()
        assertEquals(listOf(listOf("h", CHANNEL), listOf("p", CommunityTestEvents.ALICE)), event.tags)
        answer.complete(true to "")
        runCurrent()
        assertEquals(OutgoingState.SENT, box.items.value.single().state)
        box.delivered(CHANNEL, setOf(event.id))
        assertTrue(box.items.value.isEmpty())
    }

    @Test
    fun refusal_keepsTheText_andResendSignsAnew_withTheCurrentTime() = runTest {
        val relay = Relay()
        relay.next().complete(false to "rate-limited: slow down")
        val signer = FakeSigner()
        val box = outbox(signer, relay)
        val id = box.send(CHANNEL, "keep me", emptyList())
        runCurrent()
        val failed = box.items.value.single()
        assertEquals(OutgoingState.FAILED, failed.state)
        assertEquals("rate-limited: slow down", failed.error)
        assertEquals("keep me", failed.text)

        now += 30
        relay.next().complete(true to "")
        box.resend(id)
        runCurrent()
        assertEquals(2, relay.sent.size)
        assertEquals(2, signer.count, "a refused event is signed anew")
        assertEquals(now, relay.sent[1].createdAt)
        assertTrue(relay.sent[0].id != relay.sent[1].id)
        assertEquals(OutgoingState.SENT, box.items.value.single().state)
    }

    @Test
    fun unknownOutcome_resendsTheSameEvent_whileItIsYoung() = runTest {
        val relay = Relay()
        relay.next().complete(false to "timeout: no answer from the relay")
        val signer = FakeSigner()
        val box = outbox(signer, relay)
        val id = box.send(CHANNEL, "maybe there", emptyList())
        runCurrent()

        now += RoomOutbox.SAME_EVENT_SECONDS
        relay.next().complete(false to "duplicate: already have this event")
        box.resend(id)
        runCurrent()
        assertEquals(relay.sent[0], relay.sent[1], "the relay may have it: the same id goes again")
        assertEquals(1, signer.count)
        assertEquals(OutgoingState.SENT, box.items.value.single().state, "a duplicate means the relay has it")
    }

    @Test
    fun unknownOutcome_ofAnOldEvent_andNeverSent_signAnew() = runTest {
        val relay = Relay()
        relay.next().complete(false to "offline: connection closed")
        relay.next().complete(false to "$PUBLISH_NOT_SENT, not connected to the community")
        val signer = FakeSigner()
        val box = outbox(signer, relay)
        val dropped = box.send(CHANNEL, "went out, then the line dropped", emptyList())
        runCurrent()
        val offline = box.send(CHANNEL, "never left the phone", emptyList())
        runCurrent()
        assertEquals(2, signer.count)

        // Twenty minutes later: the relay would refuse the old time (900 s), so both are signed anew.
        now += 20 * 60
        relay.next().complete(true to "")
        relay.next().complete(true to "")
        box.resend(dropped)
        box.resend(offline)
        runCurrent()
        assertEquals(4, signer.count)
        // In the order they were sent again, the second a second later: the timeline keeps that order.
        assertEquals(listOf(now, now + 1), relay.sent.drop(2).map { it.createdAt })
        assertEquals(listOf(OutgoingState.SENT, OutgoingState.SENT), box.items.value.map { it.state })

        assertTrue(RoomOutbox.outcomeUnknown("timeout: no answer from the relay"))
        assertTrue(RoomOutbox.outcomeUnknown("offline: connection closed"))
        assertTrue(!RoomOutbox.outcomeUnknown("$PUBLISH_NOT_SENT, not connected to the community"))
        assertTrue(!RoomOutbox.outcomeUnknown("invalid: event timestamp too far from server time"))
    }

    @Test
    fun unknownOutcome_thenNotSent_keepsTheEventTheRelayMayHave() = runTest {
        val relay = Relay()
        relay.next().complete(false to "timeout: no answer from the relay")
        val signer = FakeSigner()
        val box = outbox(signer, relay)
        val id = box.send(CHANNEL, "maybe there", emptyList())
        runCurrent()
        // Still offline: the first "Nochmal" does not leave the phone.
        relay.next().complete(false to "$PUBLISH_NOT_SENT, not connected to the community")
        now += 30
        box.resend(id)
        runCurrent()
        assertEquals(PUBLISH_NOT_SENT + ", not connected to the community", box.items.value.single().error)
        // The second one still sends E1: the relay may store it since the first try.
        relay.next().complete(false to "duplicate: already have this event")
        now += 30
        box.resend(id)
        runCurrent()
        assertEquals(1, signer.count)
        assertEquals(setOf(relay.sent[0].id), relay.sent.map { it.id }.toSet())
        assertEquals(OutgoingState.SENT, box.items.value.single().state)
    }

    @Test
    fun anEarlierTryShowingUp_afterTheTextWasSignedAgain_endsTheRow() = runTest {
        val relay = Relay()
        relay.next().complete(false to "offline: connection closed")
        val signer = FakeSigner()
        val box = outbox(signer, relay)
        val id = box.send(CHANNEL, "went out, then the line dropped", emptyList())
        runCurrent()
        val first = relay.sent.single().id
        // Past the window: signed again as E2, which fails too.
        now += 20 * 60
        relay.next().complete(false to "rate-limited: slow down")
        box.resend(id)
        runCurrent()
        val item = box.items.value.single()
        assertTrue(item.event!!.id != first)
        assertEquals(listOf(first), item.priorIds)
        // The room's timeline shows E1 after all: the row goes, the message is not shown twice.
        assertTrue(item.shownIn(setOf(first)))
        box.delivered(CHANNEL, setOf(first))
        assertTrue(box.items.value.isEmpty())
    }

    @Test
    fun restore_addsSavedMessagesOnce_asFailed_toBeSignedAnew() = runTest {
        val relay = Relay()
        val box = outbox(FakeSigner(), relay)
        val saved = OutgoingMessage("local-saved", CHANNEL, "saved text", listOf(CommunityTestEvents.ALICE), 900)
        box.restore(listOf(saved))
        box.restore(listOf(saved.copy(text = "again")))
        val back = box.items.value.single()
        assertEquals("saved text", back.text)
        assertEquals(OutgoingState.FAILED, back.state)
        assertNull(back.event)
        assertTrue(!back.signFailed, "not a refused signature: the app was closed")

        relay.next().complete(true to "")
        box.resend("local-saved")
        runCurrent()
        assertEquals(listOf(listOf("h", CHANNEL), listOf("p", CommunityTestEvents.ALICE)), relay.sent.single().tags)
        assertEquals(OutgoingState.SENT, box.items.value.single().state)
    }

    @Test
    fun signingRefused_isAFailureWithoutEvent_andResendSignsAgain() = runTest {
        val relay = Relay()
        var refuse = true
        val box = outbox(FakeSigner(), relay) { refuse }
        val id = box.send(CHANNEL, "x", emptyList())
        runCurrent()
        val failed = box.items.value.single()
        assertTrue(failed.signFailed)
        assertNull(failed.error)
        assertTrue(relay.sent.isEmpty())

        refuse = false
        relay.next().complete(true to "")
        box.resend(id)
        runCurrent()
        assertEquals(1, relay.sent.size)
        assertEquals(OutgoingState.SENT, box.items.value.single().state)
    }

    @Test
    fun discard_dropsOnlyFailedMessages() = runTest {
        val relay = Relay()
        relay.next().complete(false to "blocked: no")
        val pending = relay.next()
        val box = outbox(FakeSigner(), relay)
        val failed = box.send(CHANNEL, "a", emptyList())
        runCurrent()
        val sending = box.send(CHANNEL, "b", emptyList())
        runCurrent()
        box.discard(sending)
        box.discard(failed)
        assertEquals(listOf("b"), box.items.value.map { it.text })
        pending.complete(true to "")
        runCurrent()
    }

    /** × takes a failed message out in one step: then it does not go again; one going again cannot be taken. */
    @Test
    fun takeBack_takesOnlyAFailedMessage_whichThenDoesNotGo() = runTest {
        val relay = Relay()
        relay.next().complete(false to "blocked: no")
        val box = outbox(FakeSigner(), relay)
        val failed = box.send(CHANNEL, "a", emptyList())
        runCurrent()
        assertEquals("a", box.takeBack(failed)?.text)
        assertTrue(box.items.value.isEmpty())
        box.resend(failed)
        runCurrent()
        assertEquals(1, relay.sent.size, "taken back, it does not go")

        relay.next().complete(false to "blocked: no")
        val again = box.send(CHANNEL, "b", emptyList())
        runCurrent()
        val pending = relay.next()
        box.resend(again)
        assertNull(box.takeBack(again))
        assertEquals(listOf(OutgoingState.SENDING), box.items.value.map { it.state })
        pending.complete(true to "")
        runCurrent()
    }

    @Test
    fun deliveredInAnotherRoom_changesNothing() = runTest {
        val relay = Relay()
        relay.next().complete(true to "")
        val box = outbox(FakeSigner(), relay)
        box.send(CHANNEL, "a", emptyList())
        runCurrent()
        val eventId = relay.sent.single().id
        box.delivered("other-room", setOf(eventId))
        assertEquals(1, box.items.value.size)
    }

    /** A thread reply, a new topic and a comment wait in the same outbox, each in the tag shape of the Buzz apps. */
    @Test
    fun repliesTopicsAndComments_goOutInTheirShapes_andStayApart() = runTest {
        val relay = Relay()
        repeat(3) { relay.next().complete(true to "") }
        val box = outbox(FakeSigner(), relay)
        val root = CommunityTestEvents.id(10)
        box.send(CHANNEL, "re", emptyList(), replyTo = ThreadRef(root, root))
        box.send(CHANNEL, "Title\n\nBody", emptyList(), kind = CommunityKinds.FORUM_POST)
        box.send(CHANNEL, "comment", emptyList(), replyTo = ThreadRef(root, root), kind = CommunityKinds.FORUM_COMMENT)
        runCurrent()
        val (reply, topic, comment) = relay.sent
        assertEquals(CommunityKinds.STREAM_MESSAGE, reply.kind)
        assertEquals(listOf(listOf("h", CHANNEL), listOf("e", root, "", "reply")), reply.tags)
        assertEquals(CommunityKinds.FORUM_POST, topic.kind)
        assertEquals(listOf(listOf("h", CHANNEL)), topic.tags)
        assertEquals(CommunityKinds.FORUM_COMMENT, comment.kind)
        assertEquals(listOf(listOf("h", CHANNEL), listOf("e", root, "", "reply")), comment.tags)
        val items = box.items.value
        assertEquals(listOf(false, false, false), items.map { it.inRoomTimeline })
        assertEquals(listOf(true, false, true), items.map { it.inThread(root) })
        assertEquals(listOf(false, true, false), items.map { it.isTopic })
    }

    /** A reply that failed signs anew as a reply again, with its thread tags. */
    @Test
    fun failedReply_resendsAsAReply() = runTest {
        val relay = Relay()
        relay.next().complete(false to "rate-limited: slow down")
        relay.next().complete(true to "")
        val box = outbox(FakeSigner(), relay)
        val root = CommunityTestEvents.id(10)
        val id = box.send(CHANNEL, "re", emptyList(), replyTo = ThreadRef(root, root))
        runCurrent()
        assertEquals(OutgoingState.FAILED, box.items.value.single().state)
        box.resend(id)
        runCurrent()
        assertEquals(listOf(listOf("h", CHANNEL), listOf("e", root, "", "reply")), relay.sent[1].tags)
        assertEquals(OutgoingState.SENT, box.items.value.single().state)
    }

    /**
     * A message the timeline showed leaves the outbox, and the outbox remembers which local id it
     * had under every id it went out as (also an earlier try the relay may have), so a screen
     * keeps the row it showed on the way. Another room's delivery remembers nothing.
     */
    @Test
    fun delivered_remembersTheLocalIdUnderEveryIdItWentOutAs() = runTest {
        val relay = Relay()
        relay.next().complete(false to "timeout: no answer from the relay")
        val box = outbox(FakeSigner(), relay)
        val id = box.send(CHANNEL, "went out twice", emptyList())
        runCurrent()
        val first = relay.sent.single().id
        // Past the window: signed again, and this time the relay takes it.
        now += 20 * 60
        relay.next().complete(true to "")
        box.resend(id)
        runCurrent()
        val second = relay.sent[1].id
        box.delivered("other-room", setOf(second))
        assertTrue(box.shownAs.isEmpty())
        assertTrue(box.items.value.single().shownIn(setOf(second)))
        box.delivered(CHANNEL, setOf(second))
        assertTrue(box.items.value.isEmpty())
        assertEquals(mapOf(second to DeliveredAs(id, second), first to DeliveredAs(id, second)), box.shownAs)
    }

    /**
     * Both tries came back (the relay stored the first one after all): the row stays with the
     * newest try. Only the first came back: with that one. Either way one copy keeps the row.
     */
    @Test
    fun delivered_keepsTheRowWithTheNewestTryShown() = runTest {
        for (shown in listOf(listOf(0, 1), listOf(0))) {
            val relay = Relay()
            relay.next().complete(false to "timeout: no answer from the relay")
            val box = outbox(FakeSigner(), relay)
            val id = box.send(CHANNEL, "went out twice", emptyList())
            runCurrent()
            now += 20 * 60
            relay.next().complete(true to "")
            box.resend(id)
            runCurrent()
            val tries = relay.sent.map { it.id }
            box.delivered(CHANNEL, shown.mapTo(HashSet()) { tries[it] })
            val kept = DeliveredAs(id, tries[shown.max()])
            assertEquals(mapOf(tries[1] to kept, tries[0] to kept), box.shownAs, "shown: $shown")
        }
    }

    /** Amber never answered: its own reason, kept as no refusal and no lost connection, and "Retry" signs anew. */
    @Test
    fun noAnswerFromTheSigner_isAFailureOfItsOwn_andResendSignsAgain() = runTest {
        val relay = Relay()
        var silent = true
        val signer = FakeSigner()
        val box = RoomOutbox(this, { if (silent) throw SignerNoAnswerException() else signer.sign(it) }, relay::publish, { now }, connection = { connected })
        val id = box.send(CHANNEL, "x", emptyList())
        runCurrent()
        val failed = box.items.value.single()
        assertEquals(OutgoingState.FAILED, failed.state)
        assertEquals(SIGNER_NO_ANSWER, failed.error)
        assertTrue(!failed.signFailed && !failed.waitsForConnection)
        assertTrue(relay.sent.isEmpty())

        silent = false
        relay.next().complete(true to "")
        box.resend(id)
        runCurrent()
        assertEquals(OutgoingState.SENT, box.items.value.single().state)
    }
}
