package com.cruxcoach.communityclient

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** The parts of a kind:0 profile the client shows. */
data class CommunityProfile(
    val pubkey: String,
    val displayName: String?,
    val name: String?,
    val picture: String?,
    val updatedAt: Long,
    /**
     * The profile carries a valid NIP-OA `auth` tag: an agent acting for someone, its owner's
     * signature and conditions checked ([OwnerAttestations]). The client keeps the agent's joins
     * quiet and shows an agent chip, never trusts the agent more.
     */
    val isAgent: Boolean = false,
    /** That owner's key, from the same verified tag (for "Wes’s Honey" and the agent line). */
    val owner: String? = null,
) {
    /** What to call this person: display name, then name, else null (the UI shows a short key). */
    val label: String? get() = displayName?.takeIf { it.isNotBlank() } ?: name?.takeIf { it.isNotBlank() }

    companion object {
        /** [event] as a profile; agent and owner only from an `auth` tag that [owners] verifies (none without). */
        fun fromEvent(event: CommunityEvent, owners: OwnerAttestations? = null): CommunityProfile? {
            if (event.kind != CommunityKinds.PROFILE) return null
            val obj = runCatching { CommunityJson.parseToJsonElement(event.content).jsonObject }.getOrNull() ?: return null
            fun str(key: String) = (obj[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.take(100)
            val owner = owners?.verifiedOwner(event)
            return CommunityProfile(
                pubkey = event.pubkey,
                displayName = str("display_name"),
                name = str("name"),
                picture = (obj["picture"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.startsWith("https://") },
                updatedAt = event.createdAt,
                isAgent = owner != null,
                owner = owner,
            )
        }
    }
}

/** The longest display name the client writes. */
const val MAX_DISPLAY_NAME_LENGTH = 50

/** A kind:0 to build the next one on: its JSON content, its tags, and when it was signed. */
data class ProfileBase(val content: String, val tags: List<List<String>>, val createdAt: Long) {
    companion object {
        fun of(event: CommunityEvent): ProfileBase = ProfileBase(event.content, event.tags, event.createdAt)
    }
}

/**
 * The newest kind:0 of [me] in [events]. The session checks only signatures, so a relay
 * could hand back another member's profile; signing that would take over their data.
 */
fun ownNewestProfile(events: List<CommunityEvent>, me: String): CommunityEvent? =
    events.filter { it.pubkey == me && it.kind == CommunityKinds.PROFILE }.maxByOrNull { it.createdAt }

/**
 * The kind:0 that sets [displayName] on top of [base]: the user's newest profile on this
 * community, or for the first write their public profile, so the event loses nothing if
 * it reaches public relays. Every other field and every tag is kept, as the Buzz apps do
 * (an agent key keeps its auth tag); a blank name removes `display_name` and `name`.
 * [createdAt] is moved past [base] so the new one wins.
 */
fun CommunityEventTemplates.displayName(base: ProfileBase?, displayName: String, createdAt: Long): UnsignedEvent {
    val fields = base?.let { runCatching { CommunityJson.parseToJsonElement(it.content).jsonObject }.getOrNull() }
        .orEmpty()
        .toMutableMap()
    val name = displayName.trim().take(MAX_DISPLAY_NAME_LENGTH)
    if (name.isEmpty()) {
        fields.remove("display_name")
        fields.remove("name")
    } else {
        fields["display_name"] = JsonPrimitive(name)
    }
    return UnsignedEvent(
        createdAt = maxOf(createdAt, (base?.createdAt ?: 0) + 1),
        kind = CommunityKinds.PROFILE,
        tags = base?.tags.orEmpty(),
        content = JsonObject(fields).toString(),
    )
}

/** Filter for the profiles of [pubkeys]. */
fun CommunityFilters.profiles(pubkeys: Collection<String>): RelayFilter =
    RelayFilter(kinds = listOf(CommunityKinds.PROFILE), authors = pubkeys.toList(), limit = pubkeys.size)
