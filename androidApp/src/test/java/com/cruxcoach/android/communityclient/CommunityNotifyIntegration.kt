package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.CommunityClient
import com.cruxcoach.communityclient.CommunityEndpoint
import com.cruxcoach.communityclient.CommunityNotifyCheck
import com.cruxcoach.communityclient.CommunityNotifyPoller
import com.cruxcoach.communityclient.MemoryNotifyStateStore
import com.cruxcoach.communityclient.NotifyOutcome
import com.cruxcoach.communityclient.NotifyRoom
import com.cruxcoach.communityclient.NotifyState
import com.cruxcoach.communityclient.PublishResult
import com.cruxcoach.communityclient.ThreadRef
import com.cruxcoach.communityclient.UnixClock
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Notifications against the real relay (slice 11, CI only): the owner names the joiner and answers
 * in a thread the joiner started; the joiner's background check reports exactly those two, and
 * nothing once the joiner's read mark passed them.
 */
internal suspend fun checkNotify(
    endpoint: CommunityEndpoint,
    owner: CommunityClient,
    joiner: CommunityClient,
    joinerSigner: JvmTestSigner,
    streamId: String,
    clock: UnixClock,
    http: OkHttpClient,
) {
    fun accepted(result: PublishResult) = result.also {
        if (!it.accepted) println("community-it: relay refused kind ${it.event.kind}: ${it.message}")
        assertTrue(it.accepted, "relay refused kind ${it.event.kind}: ${it.message}")
    }.event

    // From a fresh second on: what came before is not this check's business.
    delay(1_100)
    val start = clock.nowSeconds()
    val rooms = listOf(NotifyRoom(streamId, "notify"))
    fun poller(store: MemoryNotifyStateStore) = CommunityNotifyPoller(store, clock)
    // As after a first run: the check asks from the cursor itself, here from `start`.
    fun fresh() = MemoryNotifyStateStore(NotifyState(cursor = start, fromCursor = true, rooms = rooms))
    fun check() = CommunityNotifyCheck(endpoint, OkHttpCommunitySocketFactory(http), joinerSigner, JvmTestVerifier, clock)

    val joinerRoot = accepted(joiner.sendMessage(streamId, "a question from the joiner"))
    val mention = accepted(owner.sendMessage(streamId, "@CI joiner have a look", mentions = listOf(joiner.me)))
    // The reply strictly newer than the mention, so it is the notice's newest whatever the ids.
    while (clock.nowSeconds() <= mention.createdAt) delay(100)
    val reply = accepted(owner.sendMessage(streamId, "an answer", ThreadRef(joinerRoot.id, joinerRoot.id)))
    accepted(owner.sendMessage(streamId, "nothing for the joiner"))

    val state = fresh()
    val plan = poller(state).poll(check(), emptySet(), emptySet(), joiner.readState.readAt.value)
    assertEquals(NotifyOutcome.CHECKED, plan.outcome)
    assertEquals(setOf(mention.id, reply.id), state.load().notified.keys, "exactly the mention and the reply in the joiner's thread")
    val notice = plan.post.single()
    assertEquals(2, notice.count)
    assertEquals(reply.id, notice.latest.id)
    println("community-it: the joiner's check reported the mention and the reply")

    // Read in the app: the room's mark passes both; the notification goes, and a check finds nothing.
    joiner.markRead(streamId, reply.createdAt)
    val marks = withTimeout(10_000) { joiner.readState.readAt.first { (it[streamId] ?: 0) >= reply.createdAt } }
    assertEquals(setOf(streamId), poller(state).reconcile(marks))
    val again = fresh()
    val after = poller(again).poll(check(), emptySet(), emptySet(), marks)
    assertEquals(NotifyOutcome.CHECKED, after.outcome)
    assertTrue(after.post.isEmpty() && again.load().notified.isEmpty(), "nothing after the read mark: ${again.load().notified}")
}
