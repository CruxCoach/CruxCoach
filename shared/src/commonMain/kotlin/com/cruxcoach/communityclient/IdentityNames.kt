package com.cruxcoach.communityclient

/**
 * One naming fact: [name] as the person shows it, and for an agent ([isAgent]) the NIP-OA
 * [owner]. Keys are 64-character hex public keys.
 */
data class NamingIdentity(val pubkey: String, val name: String, val isAgent: Boolean = false, val owner: String? = null)

/** A label to show; [qualifier] is the key suffix when one was added. */
data class ResolvedName(val name: String, val qualifier: String? = null)

/**
 * How an agent's name reads when it meets someone else's: with its owner's name ("Wes’s Honey"
 * in Buzz) or marked as an agent ("Honey (agent)"). [BUZZ] is the English of the Buzz apps.
 */
class AgentWording(val ofOwner: (owner: String, name: String) -> String, val marked: (name: String) -> String) {
    companion object {
        val BUZZ = AgentWording({ owner, name -> "$owner’s $name" }, { name -> "$name (agent)" })
    }
}

/**
 * Distinct names for the people of one view, by the Buzz identity-naming contract v1
 * (mobile/lib/shared/identity_names/identity_name_policy.dart at d676c7b): where several keys
 * show the same trimmed name, the viewer keeps it against other people, a person against
 * agents, the viewer's agents against others' agents. An agent that loses first takes its
 * owner's name or the agent mark; anyone still sharing a name gets the last four characters of
 * their npub, one more each round until all differ ("Tom · 3fa2"). Display only: the key stays
 * what every action uses.
 *
 * [candidates] are the keys to label (null: all facts); facts of other keys, such as owners,
 * only lend their names. The last fact per key wins.
 */
object IdentityNames {
    fun resolve(
        identities: List<NamingIdentity>,
        viewer: String?,
        candidates: Collection<String>?,
        npubOf: (String) -> String,
        wording: AgentWording = AgentWording.BUZZ,
    ): Map<String, ResolvedName> {
        val selected = candidates?.mapTo(HashSet()) { it.lowercase() }
        val me = viewer?.lowercase()
        val preferred = LinkedHashMap<String, NamingIdentity>()
        identities.forEach { preferred[it.pubkey.lowercase()] = it }
        // One row per key and trimmed name; the last fact brings the rest.
        val aliases = LinkedHashMap<Pair<String, String>, NamingIdentity>()
        identities.forEach { aliases[it.pubkey.lowercase() to trim(it.name)] = it }
        val rows = aliases.entries.filter { selected == null || it.key.first in selected }.map { (alias, identity) ->
            val key = alias.first
            val mine = me != null && (key == me || identity.owner?.lowercase() == me)
            val priority = if (identity.isAgent) (if (mine) 2 else 3) else (if (key == me) 0 else 1)
            Row(key, identity, alias.second, priority, mine)
        }
        val npubs = HashMap<String, String>()
        while (true) {
            val collisions = rows.groupBy { it.label }.values.filter { group -> group.mapTo(HashSet()) { it.key }.size > 1 }
            if (collisions.isEmpty()) break
            for (group in collisions) {
                val best = group.minOf { it.priority }
                val winners = group.filter { it.priority == best }.mapTo(HashSet()) { it.key }
                val changing = group.filter { winners.size != 1 || it.key !in winners }
                val withPerson = group.any { !it.identity.isAgent }
                var qualified = false
                for (row in changing) {
                    if (!row.identity.isAgent || row.length != 0) continue
                    val owner = row.identity.owner?.lowercase()?.let { preferred[it] }?.let { trim(it.name) }.orEmpty()
                    val readable = when {
                        !row.mine && owner.isNotEmpty() -> wording.ofOwner(owner, row.original)
                        withPerson -> wording.marked(row.original)
                        else -> row.base
                    }
                    if (readable != row.base) {
                        row.base = readable
                        row.label = readable
                        qualified = true
                    }
                }
                if (qualified) continue
                for (row in changing) {
                    row.length = if (row.length == 0) 4 else row.length + 1
                    val npub = npubs.getOrPut(row.key) { npubOf(row.key) }
                    val suffix = if (row.length <= npub.length) npub.substring(npub.length - row.length) else "$npub · ${row.length - npub.length}"
                    row.suffix = suffix
                    row.label = "${row.base} · $suffix"
                }
            }
        }
        return rows.filter { it.original == trim(preferred.getValue(it.key).name) }.associate { it.key to ResolvedName(it.label, it.suffix) }
    }

    /** Trims as the contract does: ECMAScript's whitespace, so U+0085 stays. */
    fun trim(value: String): String {
        var start = 0
        var end = value.length
        while (start < end && isContractSpace(value[start].code)) start++
        while (end > start && isContractSpace(value[end - 1].code)) end--
        return value.substring(start, end)
    }

    private fun isContractSpace(c: Int): Boolean =
        c in 0x09..0x0D || c == 0x20 || c == 0xA0 || c == 0x1680 || c in 0x2000..0x200A ||
            c == 0x2028 || c == 0x2029 || c == 0x202F || c == 0x205F || c == 0x3000 || c == 0xFEFF

    private class Row(val key: String, val identity: NamingIdentity, val original: String, val priority: Int, val mine: Boolean) {
        var base = original
        var label = original
        var length = 0
        var suffix: String? = null
    }
}

/**
 * The NIP-19 npub of a 64-character hex key (bech32, BIP-173), whose end is the short key of
 * [IdentityNames]; anything else comes back as it is. Plain Kotlin, so the suffixes are the same
 * on every platform and in tests.
 */
object Npub {
    private const val CHARSET = "qpzry9x8gf2tvdw0s3jn54khce6mua7l"
    private val GENERATOR = intArrayOf(0x3b6a57b2, 0x26508e6d, 0x1ea119fa, 0x3d4233dd, 0x2a1462b3)

    fun of(pubkey: String): String {
        val key = pubkey.lowercase()
        if (!key.isHex(64)) return pubkey
        // 8-bit bytes to 5-bit groups, the last one padded with zeros.
        val data = ArrayList<Int>(52)
        var acc = 0
        var bits = 0
        for (i in 0 until 64 step 2) {
            acc = (acc shl 8) or key.substring(i, i + 2).toInt(16)
            bits += 8
            while (bits >= 5) {
                bits -= 5
                data += (acc shr bits) and 31
            }
            acc = acc and ((1 shl bits) - 1)
        }
        if (bits > 0) data += (acc shl (5 - bits)) and 31
        val hrp = "npub"
        val mod = polymod(hrp.map { it.code shr 5 } + 0 + hrp.map { it.code and 31 } + data + List(6) { 0 }) xor 1
        val checksum = (0 until 6).map { (mod shr (5 * (5 - it))) and 31 }
        return hrp + "1" + (data + checksum).joinToString("") { CHARSET[it].toString() }
    }

    private fun polymod(values: List<Int>): Int {
        var chk = 1
        for (v in values) {
            val top = chk ushr 25
            chk = ((chk and 0x1ffffff) shl 5) xor v
            for (i in 0 until 5) if ((top shr i) and 1 == 1) chk = chk xor GENERATOR[i]
        }
        return chk
    }
}
