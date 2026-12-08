package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.ChannelType
import com.cruxcoach.communityclient.CommunityClient
import com.cruxcoach.communityclient.CommunityEndpoint
import com.cruxcoach.communityclient.CommunityException
import com.cruxcoach.communityclient.CommunityFilters
import com.cruxcoach.communityclient.CommunityKinds
import com.cruxcoach.communityclient.CommunityNotifyCheck
import com.cruxcoach.communityclient.CommunityNotifyPoller
import com.cruxcoach.communityclient.DirectMessages
import com.cruxcoach.communityclient.DmVisibility
import com.cruxcoach.communityclient.MemoryNotifyStateStore
import com.cruxcoach.communityclient.NotifyOutcome
import com.cruxcoach.communityclient.NotifyRoom
import com.cruxcoach.communityclient.NotifyState
import com.cruxcoach.communityclient.PublishResult
import com.cruxcoach.communityclient.RelayFilter
import com.cruxcoach.communityclient.UnixClock
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Direct messages against the real relay (slice 14, CI only): the owner opens a DM with the joiner
 * (kind:41010), the joiner's open finds the same one, both write and read; the joiner hides it
 * (kind:41012) and the relay's kind:30622 lists it; the owner's next message brings it back; the
 * joiner's background check reports a DM message once.
 */
internal suspend fun checkDms(
    endpoint: CommunityEndpoint,
    owner: CommunityClient,
    joiner: CommunityClient,
    joinerSigner: JvmTestSigner,
    clock: UnixClock,
    http: OkHttpClient,
) {
    fun accepted(result: PublishResult) = result.also {
        if (!it.accepted) println("community-it: relay refused kind ${it.event.kind}: ${it.message}")
        assertTrue(it.accepted, "relay refused kind ${it.event.kind}: ${it.message}")
    }.event

    // Opened by the owner, found again by the joiner: one DM, one id.
    val opened = owner.openDm(listOf(joiner.me))
    accepted(opened.result)
    val dmId = assertNotNull(opened.channelId, "the relay names the DM: ${opened.result.message}")
    val again = joiner.openDm(listOf(owner.me))
    accepted(again.result)
    assertEquals(dmId, again.channelId, "the same DM for the same two people")
    println("community-it: DM opened (created=${opened.created}), the joiner's open found it (created=${again.created})")
    val listed = withTimeout(30_000) { joiner.rooms.first { s -> s.rooms.any { it.channel.id == dmId } } }
    val dm = listed.rooms.first { it.channel.id == dmId }
    assertEquals(ChannelType.DM, dm.channel.type)
    assertEquals(setOf(owner.me, joiner.me), dm.channel.participants.toSet())

    // Both ways.
    val fromOwner = accepted(owner.sendMessage(dmId, "a direct hello"))
    withTimeout(30_000) { joiner.streamTimeline(dmId).first { s -> s.messages.any { it.id == fromOwner.id } } }
    val fromJoiner = accepted(joiner.sendMessage(dmId, "a direct answer"))
    withTimeout(30_000) { owner.streamTimeline(dmId).first { s -> s.messages.any { it.id == fromJoiner.id } } }
    println("community-it: DM messages went both ways")

    // Hidden by the joiner: out of its list, and in the relay's snapshot of hidden DMs.
    joiner.markRead(dmId, fromOwner.createdAt)
    accepted(joiner.hideDm(dmId))
    val hiddenAt = clock.nowSeconds()
    withTimeout(30_000) { joiner.rooms.first { s -> s.rooms.any { it.channel.id == dmId && it.dmHidden } } }
    val snapshot = withTimeout(30_000) {
        var seen: DmVisibility? = null
        while (seen == null || dmId !in seen.hidden) {
            seen = DirectMessages.visibilityOf(joiner.session.query(listOf(CommunityFilters.dmVisibility(joiner.me))), joiner.session.relayPubkey, joiner.me)
            if (seen == null || dmId !in seen.hidden) delay(500)
        }
        seen
    }
    assertTrue(dmId in snapshot.hidden)
    println("community-it: the joiner hid the DM; kind:30622 lists it")

    // Print only, for SECURITY.md: whether the DM's other person can read the joiner's requests (counts, no content).
    val seen = try {
        val events = owner.session.query(
            listOf(
                RelayFilter(kinds = listOf(CommunityKinds.DM_HIDE), authors = listOf(joiner.me), tags = mapOf('h' to listOf(dmId))),
                RelayFilter(kinds = listOf(CommunityKinds.DM_OPEN), authors = listOf(joiner.me)),
            ),
        )
        "41012=${events.count { it.kind == CommunityKinds.DM_HIDE }} 41010=${events.count { it.kind == CommunityKinds.DM_OPEN }}"
    } catch (e: CommunityException) {
        "refused (${e.message.orEmpty().take(80)})"
    }
    println("community-it: the owner reads the joiner's DM requests: $seen")

    // The owner writes again, after the hide and after the snapshot (the relay may date it a second on): the DM is back for the joiner.
    val past = maxOf(hiddenAt, snapshot.at)
    while (clock.nowSeconds() <= past) delay(200)
    val back = accepted(owner.sendMessage(dmId, "still there?"))
    withTimeout(30_000) { joiner.rooms.first { s -> s.rooms.any { it.channel.id == dmId && !it.dmHidden } } }
    println("community-it: a new message brought the DM back (${back.id.take(8)})")

    // The background check reports a DM message, once.
    delay(1_100)
    val start = clock.nowSeconds()
    // With the relay's key, so the check also asks for the relay's notices of new DMs (kind:44100).
    val store = MemoryNotifyStateStore(
        NotifyState(cursor = start, startedAt = start, rooms = listOf(NotifyRoom(dmId, "", ChannelType.DM.wire)), relayKey = joiner.session.relayPubkey),
    )
    fun check() = CommunityNotifyCheck(endpoint, OkHttpCommunitySocketFactory(http), joinerSigner, JvmTestVerifier, clock)
    val ping = accepted(owner.sendMessage(dmId, "one more"))
    val plan = CommunityNotifyPoller(store, clock).poll(check(), emptySet(), emptySet(), emptyMap())
    assertEquals(NotifyOutcome.CHECKED, plan.outcome)
    assertEquals(setOf(ping.id), store.load().notified.keys, "exactly the owner's DM message")
    val twice = CommunityNotifyPoller(store, clock).poll(check(), emptySet(), emptySet(), emptyMap())
    assertTrue(twice.post.isEmpty(), "not reported twice")
    println("community-it: the joiner's check reported the DM message once")
}
