package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.CommunityException
import com.cruxcoach.communityclient.PublishResult
import com.cruxcoach.communityclient.relayReasonPrefix

/**
 * Why a message, a room join or a name was not saved; the screen maps them to strings.
 * [ONLY_OWNER]: a leave the relay refused because the user is the room's only owner.
 */
enum class PublishError { SIGN_REFUSED, NETWORK, RATE_LIMITED, NOT_ALLOWED, REFUSED, PROFILE_UNAVAILABLE, ONLY_OWNER }

/** Null when the relay accepted the event, else why not (relay refusal, connection, or signer). */
internal suspend fun publishError(block: suspend () -> PublishResult): PublishError? =
    try {
        block().let { if (it.accepted) null else publishErrorOf(it.message) }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: PublicProfileUnavailableException) {
        PublishError.PROFILE_UNAVAILABLE
    } catch (e: CommunityException) {
        // offline, timeout, or a query the relay closed ("closed: <reason>")
        publishErrorOf(e.message.orEmpty().removePrefix("closed:").trim())
    } catch (e: java.io.IOException) {
        PublishError.NETWORK
    } catch (e: Exception) {
        // As in the join flow: anything else comes from the signer, e.g. a refusal in Amber.
        PublishError.SIGN_REFUSED
    }

/** The relay's machine-readable prefix (NIP-01) decides which text the user sees. */
internal fun publishErrorOf(message: String): PublishError = when {
    // The Buzz relay's answer to a leave by a room's only owner (`invalid: cannot remove the last owner`).
    relayReasonPrefix(message) == "invalid" && LAST_OWNER_REASON in message -> PublishError.ONLY_OWNER
    else -> when (relayReasonPrefix(message)) {
        "offline", "timeout", "auth-required" -> PublishError.NETWORK
        "rate-limited" -> PublishError.RATE_LIMITED
        "restricted", "blocked" -> PublishError.NOT_ALLOWED
        else -> PublishError.REFUSED
    }
}

/** What the Buzz relay says when the last owner tries to leave (at d676c7b). */
private const val LAST_OWNER_REASON = "cannot remove the last owner"
