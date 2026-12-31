package com.cruxcoach.communityclient

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * What came of a request to leave the community. [NOT_MEMBER]: the relay did not know the key as
 * a member any more (left elsewhere, or removed), which ends in the same place as [LEFT].
 * [OWNER]: the relay keeps its owner. [SIGN_REFUSED] is set by the app when the signer refused,
 * [SIGN_NO_ANSWER] when it never answered.
 */
enum class LeaveOutcome { LEFT, NOT_MEMBER, OWNER, OFFLINE, RATE_LIMITED, SIGN_REFUSED, SIGN_NO_ANSWER, REFUSED }

/**
 * Leaving the community itself, not a room (NIP-43), as Buzz desktop does it
 * (`desktop/src/features/communities/leaveCommunity.ts` at d676c7b; the phone app can only remove
 * a community from the device). The relay (`buzz-relay` `handlers/ingest.rs`) takes kind 28936
 * from any member but the owner, within ±120 s of its clock and with the NIP-70 `-` tag. It deletes
 * the member row and its policy acceptances, nothing else: messages, profile and room memberships
 * stay. Then it closes the member's sockets, each with a last `OK false "restricted: you left this
 * relay"` for this event, usually before its own `OK true` can go out; both mean the user left.
 */
object CommunityLeave {
    const val KIND = 28936

    /** The relay-signed NIP-43 member list: `["member", <pubkey>, <role>]` per member. */
    const val MEMBERSHIP_LIST_KIND = 13534

    private const val LEFT_REASON = "you left this relay"
    private const val NOT_MEMBER_REASON = "not a relay member"
    private const val OWNER_REASON = "relay owner cannot leave"

    fun request(createdAt: Long): UnsignedEvent = UnsignedEvent(createdAt, KIND, listOf(listOf("-")), "")

    fun outcomeOf(result: PublishResult): LeaveOutcome {
        val message = result.message
        return when {
            result.accepted || LEFT_REASON in message -> LeaveOutcome.LEFT
            // "invalid: you are not a relay member" from the leave, "restricted: not a relay member" from a sign-in.
            NOT_MEMBER_REASON in message -> LeaveOutcome.NOT_MEMBER
            OWNER_REASON in message -> LeaveOutcome.OWNER
            else -> when (relayReasonPrefix(message)) {
                "offline", "timeout", "auth-required" -> LeaveOutcome.OFFLINE
                "rate-limited" -> LeaveOutcome.RATE_LIMITED
                else -> LeaveOutcome.REFUSED
            }
        }
    }

    /** The member list, as Buzz desktop reads it (`kinds [13534]`, `limit 1`). Members may read it. */
    fun membershipFilter(): RelayFilter = RelayFilter(kinds = listOf(MEMBERSHIP_LIST_KIND), limit = 1)

    /** [me]'s role in the newest member list [relayKey] signed; null when no such list names [me]. */
    fun roleOf(events: List<CommunityEvent>, relayKey: String, me: String): String? =
        events.filter { it.kind == MEMBERSHIP_LIST_KIND && it.pubkey == relayKey }
            .maxByOrNull { it.createdAt }
            ?.tags
            ?.firstOrNull { it.size >= 3 && it[0] == "member" && it[1] == me }
            ?.get(2)
            ?.takeIf { it.isNotBlank() }
}

/** How long leaving and the role wait for a connection. */
private const val CONNECTED_WAIT_MS = 15_000L

/**
 * The user's role in the community (`owner`, `admin`, `member`), from the relay's member list;
 * null when the list does not name the user or the relay's key is not known yet. Throws like
 * [CommunitySession.query] when the relay does not answer.
 */
suspend fun CommunityClient.relayRole(): String? {
    withTimeoutOrNull(CONNECTED_WAIT_MS) { session.state.first { it == SessionState.Ready } } ?: return null
    val events = session.query(listOf(CommunityLeave.membershipFilter()))
    val relayKey = session.relayPubkey ?: return null
    return CommunityLeave.roleOf(events, relayKey, me)
}

/**
 * Leaves the community on the server (kind 28936, dated [nowSeconds]). A session the relay already
 * refused as no member counts as [LeaveOutcome.NOT_MEMBER] without sending anything. Throws when
 * the signer refuses.
 */
suspend fun CommunityClient.leaveCommunity(nowSeconds: Long): LeaveOutcome {
    val state = withTimeoutOrNull(CONNECTED_WAIT_MS) {
        session.state.first { it == SessionState.Ready || it is SessionState.NotMember }
    }
    return when (state) {
        is SessionState.NotMember -> LeaveOutcome.NOT_MEMBER
        SessionState.Ready -> CommunityLeave.outcomeOf(session.publish(CommunityLeave.request(nowSeconds)))
        else -> LeaveOutcome.OFFLINE
    }
}
