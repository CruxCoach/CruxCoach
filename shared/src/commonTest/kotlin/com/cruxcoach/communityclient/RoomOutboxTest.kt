package com.cruxcoach.communityclient

import com.cruxcoach.communityclient.CommunityTestEvents.CHANNEL
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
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

    private fun TestScope.outbox(signer: FakeSigner, relay: Relay, failSigning: () -> Boolean = { false }) =
        RoomOutbox(this, { if (failSigning()) error("refused") else signer.sign(it) }, relay::publish, { 1_000 })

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
    fun refusal_keepsTheText_andResendSendsTheSameEvent() = runTest {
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

        relay.next().complete(false to "duplicate: already have this event")
        box.resend(id)
        runCurrent()
        assertEquals(2, relay.sent.size)
        assertEquals(relay.sent[0], relay.sent[1], "the same signed event goes again")
        assertEquals(1, signer.count, "no new signature")
        assertEquals(OutgoingState.SENT, box.items.value.single().state, "a duplicate means the relay has it")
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
}
