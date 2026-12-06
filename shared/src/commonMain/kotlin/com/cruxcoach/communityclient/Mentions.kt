package com.cruxcoach.communityclient

/** The most people one message may mention (the Buzz apps' limit). */
const val MAX_MENTIONS = 32

/** Someone the composer can mention: a room member and the name the user picked them by. */
data class MentionCandidate(val pubkey: String, val label: String)

/**
 * The members of one room (relay-signed kind:39002), newest list only.
 */
fun CommunityFilters.channelMembers(channelId: String): RelayFilter =
    RelayFilter(kinds = listOf(CommunityKinds.GROUP_MEMBERS), tags = mapOf('d' to listOf(channelId)), limit = 1)

object Mentions {
    /**
     * The `@query` the user is typing at [cursor] in [text], or null. The query starts
     * after an `@` at the start of the text or after whitespace, and runs to the cursor
     * without whitespace.
     */
    fun queryAt(text: String, cursor: Int): MentionQuery? {
        if (cursor < 1 || cursor > text.length) return null
        var i = cursor - 1
        while (i >= 0 && !text[i].isWhitespace() && text[i] != '@') i--
        if (i < 0 || text[i] != '@') return null
        if (i > 0 && !text[i - 1].isWhitespace()) return null
        return MentionQuery(start = i, query = text.substring(i + 1, cursor))
    }

    /** Members matching [query], names starting with it first, at most [limit]. */
    fun candidates(members: List<MentionCandidate>, query: String, limit: Int = 6): List<MentionCandidate> {
        val q = query.trim().lowercase()
        val matching = members.filter { q.isEmpty() || it.label.lowercase().contains(q) }
        return matching.sortedWith(compareBy<MentionCandidate> { !it.label.lowercase().startsWith(q) }.thenBy { it.label.lowercase() })
            .take(limit)
    }

    /**
     * The pubkeys to tag for [text]: those of [chosen] whose `@label` still appears in
     * the text, that are room [members], in order, at most [MAX_MENTIONS].
     */
    fun recipients(text: String, chosen: List<MentionCandidate>, members: Set<String>): List<String> =
        chosen.filter { it.pubkey.isHex(64) && it.pubkey in members && names(text, it.label) }
            .map { it.pubkey }
            .distinct()
            .take(MAX_MENTIONS)

    /**
     * A display name as the composer inserts it after `@`, in a message the user signs: one
     * line of at most [MAX_LABEL_LENGTH] characters, letters, digits, `-`, `'` and non-ASCII
     * symbols such as emoji. Without other ASCII punctuation nothing in it reads as Markdown, a
     * link (`https://`, `www.`, an address) or another mention, so someone named
     * `[Mods](https://…)` cannot put a link into other people's messages. Invisible format
     * characters (direction overrides) go too. Empty if nothing is left; the caller then uses
     * the short npub.
     */
    fun safeLabel(label: String): String {
        val kept = buildString {
            for (c in label) {
                when {
                    c.isWhitespace() -> append(' ')
                    c.isLetterOrDigit() || c == '-' || c == '\'' -> append(c)
                    c.code < 128 -> Unit
                    c == ZERO_WIDTH_JOINER -> append(c)
                    c.category == CharCategory.FORMAT || c.category == CharCategory.CONTROL -> Unit
                    else -> append(c)
                }
            }
        }
        val words = kept.split(' ').filter { it.isNotEmpty() }.joinToString(" ").take(MAX_LABEL_LENGTH).trim()
        return if (words.lastOrNull()?.isHighSurrogate() == true) words.dropLast(1).trim() else words
    }

    /**
     * Whether [text] has `@label` as a whole name: the `@` starts the text or follows a space
     * (`info@Bob.de` names no one), and the name ends there ("@Al" is not in "@Alice").
     */
    private fun names(text: String, label: String): Boolean {
        val needle = "@$label"
        var from = 0
        while (true) {
            val at = text.indexOf(needle, from)
            if (at < 0) return false
            val before = text.getOrNull(at - 1)
            val next = text.getOrNull(at + needle.length)
            if ((before == null || before.isWhitespace()) && (next == null || !next.isLetterOrDigit())) return true
            from = at + 1
        }
    }

    private const val MAX_LABEL_LENGTH = 40
    private const val ZERO_WIDTH_JOINER = '\u200D'

}

/** An `@` the user is typing: where it starts and what follows it so far. */
data class MentionQuery(val start: Int, val query: String)
