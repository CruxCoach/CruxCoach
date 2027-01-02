package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.CommunityEvent
import com.cruxcoach.communityclient.CommunityMessage
import com.cruxcoach.communityclient.PublishResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The user's reactions from the tap until the relay's copy has them. Invented content, no network. */
@OptIn(ExperimentalCoroutinesApi::class)
class CommunityPendingReactionsTest {
    private val me = "b0".repeat(32)
    private val mira = "a1".repeat(32)
    private val message = CommunityMessage(
        "01".repeat(32), "room-1", mira, 1_780_000_000L, 9, "Wer kommt heute?", null, false, emptyList(),
        reactions = mapOf("👍" to setOf(mira)),
    )
    private val event = CommunityEvent("02".repeat(32), me, 1_780_000_060L, 7, emptyList(), "👍", "5a".repeat(64))

    private val answers = ArrayList<CompletableDeferred<PublishResult>>()
    private val sent = ArrayList<String>()
    private val notes = ArrayList<PublishError>()

    private fun kotlinx.coroutines.test.TestScope.reactions() = PendingReactions(
        this,
        react = { _, emoji -> sent += emoji; CompletableDeferred<PublishResult>().also { answers += it }.await() },
        refused = { notes += it },
    )

    /**
     * Drawn from the tap, also a new emoji; a second tap while it goes sends nothing more.
     * Refused or unanswered (the session's timeout), the chip goes again and the note says why.
     */
    @Test
    fun drawnAtOnce_andTakenBackWithTheReason_whenRefusedOrUnanswered() = runTest {
        val reactions = reactions()
        reactions.add(message.id, "👍")
        reactions.add(message.id, "🔥")
        assertEquals(mapOf("👍" to setOf(mira, me), "🔥" to setOf(me)), reactions.on(message, me).reactions)
        reactions.add(message.id, "👍")
        runCurrent()
        assertEquals(listOf("👍", "🔥"), sent)
        answers[0].complete(PublishResult(event, false, "invalid: refused"))
        answers[1].complete(PublishResult(event, false, "timeout: no answer from the relay"))
        runCurrent()
        assertSame(message, reactions.on(message, me))
        assertEquals(listOf(PublishError.REFUSED, PublishError.NETWORK), notes)
    }

    /** Taken: drawn until its copy can have come, no note; the copy draws the same chip, once. */
    @Test
    fun taken_isDrawnUntilItsCopyCanHaveCome() = runTest {
        val reactions = reactions()
        reactions.add(message.id, "👍")
        runCurrent()
        answers.single().complete(PublishResult(event, true, ""))
        runCurrent()
        val copy = message.copy(reactions = mapOf("👍" to setOf(mira, me)))
        assertSame(copy, reactions.on(copy, me))
        assertEquals(copy.reactions, reactions.on(message, me).reactions)
        advanceTimeBy(10_001)
        assertSame(message, reactions.on(message, me))
        assertTrue(notes.isEmpty())
    }

    /** Another message is drawn as it is; taken back (the copy came), the chip is no longer drawn from here. */
    @Test
    fun onlyItsMessage_andNotOnceDropped() = runTest {
        val reactions = reactions()
        reactions.add(message.id, "👍")
        val other = message.copy(id = "03".repeat(32))
        assertSame(other, reactions.on(other, me))
        reactions.drop(message.id, "👍")
        assertSame(message, reactions.on(message, me))
        runCurrent()
        answers.single().complete(PublishResult(event, true, ""))
        advanceTimeBy(10_001)
        assertTrue(notes.isEmpty())
    }
}
