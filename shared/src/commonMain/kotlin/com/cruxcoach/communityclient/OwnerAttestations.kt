package com.cruxcoach.communityclient

import kotlin.concurrent.Volatile

/** Checks a BIP-340 Schnorr signature [sigHex] by the x-only key [pubkeyHex] over the 32-byte [digest]. */
fun interface SchnorrVerifier {
    fun verify(pubkeyHex: String, digest: ByteArray, sigHex: String): Boolean
}

/**
 * NIP-OA owner attestations on kind:0 profiles, checked as the Buzz apps check them at d676c7b
 * (phone nip_oa.dart `verifiedProfileOaOwnerPubkey`, desktop `profile_valid_oa_owner_pubkey`):
 * a profile counts as an agent's, with an owner, only when its one `auth` tag verifies. A forged
 * or stale tag never turns a person into an agent. Without [schnorr] no tag verifies.
 * Results are kept per event id, since the same profiles are parsed again and again; the events
 * come verified from the session, and one that does not verify here is not kept.
 */
class OwnerAttestations(private val schnorr: SchnorrVerifier?, private val events: EventVerifier) {
    // Event id → verified owner, "" for none. Copied on write: a lost entry is only checked again.
    @Volatile
    private var known: Map<String, String> = emptyMap()

    /**
     * The owner a kind:0 [event] names in a valid `auth` tag, else null: the event itself verifies,
     * the tag verifies ([verifiedTagOwner]) and every clause of its conditions holds for the event.
     */
    fun verifiedOwner(event: CommunityEvent): String? {
        if (event.kind != CommunityKinds.PROFILE) return null
        val auth = event.tags.filter { it.isNotEmpty() && it[0] == "auth" }
        if (auth.size != 1 || auth[0].size != 4) return null
        known[event.id]?.let { return it.ifEmpty { null } }
        if (!runCatching { events.verify(event) }.getOrDefault(false)) return null
        val owner = verifiedTagOwner(event.tags, event.pubkey)
            ?.takeIf { clauses(auth[0][2]).orEmpty().all { clause -> clause.holdsFor(event.kind, event.createdAt) } }
        val next = if (known.size >= MAX_KNOWN) emptyMap() else known
        known = next + (event.id to owner.orEmpty())
        return owner
    }

    /**
     * The owner of the one `auth` tag in [tags] if it is well formed and the owner signed it for
     * [agentPubkey]: exactly one tag named `auth`, of exactly four elements; a lowercase hex owner
     * key that is not the agent's and a lowercase hex signature; canonical conditions; and a
     * BIP-340 signature by the owner over SHA-256("nostr:agent-auth:" + agent + ":" + conditions).
     * The conditions are not evaluated here.
     */
    fun verifiedTagOwner(tags: List<List<String>>, agentPubkey: String): String? {
        val schnorr = schnorr ?: return null
        val auth = tags.filter { it.isNotEmpty() && it[0] == "auth" }
        if (auth.size != 1 || auth[0].size != 4) return null
        val (_, owner, conditions, sig) = auth[0]
        val agent = agentPubkey.lowercase()
        if (!owner.isHex(64) || !sig.isHex(128) || owner == agent || clauses(conditions) == null) return null
        val digest = sha256Hex(preimage(agent, conditions).encodeToByteArray()).hexToBytes()
        return owner.takeIf { runCatching { schnorr.verify(owner, digest, sig) }.getOrDefault(false) }
    }

    /** One condition of an `auth` tag. */
    data class Clause(val field: Field, val value: Long) {
        enum class Field(val prefix: String) { KIND("kind="), BEFORE("created_at<"), AFTER("created_at>") }

        fun holdsFor(kind: Int, createdAt: Long): Boolean = when (field) {
            Field.KIND -> kind.toLong() == value
            Field.BEFORE -> createdAt < value
            Field.AFTER -> createdAt > value
        }
    }

    companion object {
        private const val MAX_KNOWN = 4096
        private val CLAUSE = Regex("^(kind=|created_at<|created_at>)(0|[1-9][0-9]*)$")

        /** What the owner signs for [agent]: "nostr:agent-auth:" + agent + ":" + [conditions], exactly as written. */
        fun preimage(agent: String, conditions: String): String = "nostr:agent-auth:$agent:$conditions"

        /**
         * The clauses of [conditions], or null if they are not canonical: empty, or `&`-joined
         * `kind=` (up to 65535), `created_at<` and `created_at>` (up to 4294967295) clauses with
         * plain decimals, no whitespace, no empty clause.
         */
        fun clauses(conditions: String): List<Clause>? {
            if (conditions.isEmpty()) return emptyList()
            if (conditions.any { it.isWhitespace() }) return null
            return conditions.split('&').map { text ->
                val match = CLAUSE.matchEntire(text) ?: return null
                val value = match.groupValues[2].toLongOrNull()?.takeIf { it <= 4_294_967_295L } ?: return null
                val field = Clause.Field.entries.first { it.prefix == match.groupValues[1] }
                if (field == Clause.Field.KIND && value > 65_535) return null
                Clause(field, value)
            }
        }

        private fun String.hexToBytes(): ByteArray = ByteArray(length / 2) { i -> substring(2 * i, 2 * i + 2).toInt(16).toByte() }
    }
}
