package com.cruxcoach.communityclient

/** The most people one message may mention (the Buzz apps' limit). */
const val MAX_MENTIONS = 32

/**
 * Someone the composer can mention: a room member and the name the user picked them by, which
 * goes into the text. [pickerLabel] is how the suggestions show them: with a short key where two
 * share a name ("Tom · 3fa2"), as the Buzz apps' picker does; the text keeps the plain name.
 */
data class MentionCandidate(val pubkey: String, val label: String, val pickerLabel: String = label)

/**
 * The members of one room (relay-signed kind:39002), newest list only.
 */
fun CommunityFilters.channelMembers(channelId: String): RelayFilter =
    RelayFilter(kinds = listOf(CommunityKinds.GROUP_MEMBERS), tags = mapOf('d' to listOf(channelId)), limit = 1)

object Mentions {
    /**
     * The `@query` the user is typing at [cursor] in [text], or null. The query starts after an
     * `@` at the start of the text, after whitespace or an opening bracket, and runs to the cursor.
     * As in the Buzz apps it may hold spaces only while it is still the start of one of [names]
     * ("@Kai W" for Kai Weber); a whole name with a space after it is ordinary text again.
     */
    fun queryAt(text: String, cursor: Int, names: Collection<String> = emptyList()): MentionQuery? {
        if (cursor < 1 || cursor > text.length) return null
        var i = cursor - 1
        val stop = maxOf(0, cursor - MAX_QUERY_LENGTH)
        while (i > stop && text[i] != '@' && text[i] != '\n') i--
        if (text[i] != '@' || !(i == 0 || text[i - 1].isWhitespace() || text[i - 1] in "([{")) return null
        val query = text.substring(i + 1, cursor)
        if (query.any { it.isWhitespace() } && !startsAName(query, names)) return null
        return MentionQuery(start = i, query = query)
    }

    private fun startsAName(query: String, names: Collection<String>): Boolean {
        if (query.last().isWhitespace() && names.any { it.equals(query.trimEnd(), ignoreCase = true) }) return false
        return names.any { it.startsWith(query, ignoreCase = true) }
    }

    /**
     * Members matching [query], at most [limit]: names starting with it first, then names with a
     * word starting with it, then names containing it. Someone without a name comes after the named
     * ones and is found by the start of their npub.
     */
    fun candidates(members: List<MentionCandidate>, query: String, limit: Int = MAX_SUGGESTIONS): List<MentionCandidate> {
        val q = query.trim().lowercase()
        fun rank(member: MentionCandidate): Int? {
            val label = member.label.lowercase()
            return when {
                label.startsWith(q) -> 0
                label.split(' ').any { it.startsWith(q) } -> 1
                label.contains(q) -> 2
                q.length > NPUB.length && q.startsWith(NPUB) && Npub.of(member.pubkey).startsWith(q) -> 0
                else -> null
            }
        }
        return members.mapNotNull { member -> rank(member)?.let { it to member } }
            .sortedWith(compareBy({ it.second.label.startsWith(NPUB) }, { it.first }, { it.second.label.lowercase() }))
            .map { it.second }
            .take(limit)
    }

    /**
     * Whom [text] names, with the place of each `@name`: the longest name wins, of the people
     * [chosen] from the suggestions and of the room's [offered] ones (a name typed in full without
     * picking it). A typed name two people share names no one, unless one of them was picked.
     * Only room [members]: the relay refuses a message that tags anyone else.
     */
    fun named(text: String, chosen: List<MentionCandidate>, members: Set<String>, offered: List<MentionCandidate> = emptyList()): List<MentionSpan> {
        val picked = bindings(chosen.filter { it.pubkey.isHex(64) && it.pubkey in members })
        val typed = bindings(offered.filter { it.pubkey.isHex(64) && it.pubkey in members })
        return occurrences(text, picked.keys + typed.keys).mapNotNull { (start, end, label) ->
            val keys = picked[label] ?: typed[label]?.takeIf { it.size == 1 }
            keys?.let { MentionSpan(start, end, it.toList()) }
        }
    }

    private fun bindings(people: List<MentionCandidate>): Map<String, Set<String>> {
        val out = HashMap<String, LinkedHashSet<String>>()
        people.forEach { if (it.label.isNotBlank()) out.getOrPut(it.label.lowercase()) { LinkedHashSet() } += it.pubkey }
        return out
    }

    /** The pubkeys to tag for [text], those it names ([named]), in order, at most [MAX_MENTIONS]. */
    fun recipients(text: String, chosen: List<MentionCandidate>, members: Set<String>, offered: List<MentionCandidate> = emptyList()): List<String> =
        named(text, chosen, members, offered).flatMap { it.pubkeys }.distinct().take(MAX_MENTIONS)

    /**
     * Where a received [text] names the [people] its tags mention (key to the names they go by).
     * A tagged person's first name counts too, as in the Buzz apps. Two tagged people of one name
     * get its places in the order of their tags. At most [MAX_MENTIONS] places.
     */
    fun spans(text: String, people: Map<String, Collection<String>>): List<MentionSpan> =
        if (people.isEmpty() || '@' !in text) emptyList() else TaggedNames(people).spans(text)

    /** The names the people a message tags go by; counts the places of a shared one over several pieces of its text. */
    private class TaggedNames(people: Map<String, Collection<String>>) {
        private val byName = HashMap<String, LinkedHashSet<String>>()
        private val used = HashMap<String, Int>()

        init {
            people.forEach { (key, names) -> names.forEach { bind(it.trim(), key) } }
            val whole = byName.keys.toSet()
            people.forEach { (key, names) ->
                names.map { it.trim().substringBefore(' ') }.forEach { first -> if (first.length > 1 && first.lowercase() !in whole) bind(first, key) }
            }
        }

        private fun bind(name: String, key: String) {
            if (name.isNotBlank()) byName.getOrPut(name.lowercase()) { LinkedHashSet() } += key
        }

        fun spans(text: String): List<MentionSpan> = occurrences(text, byName.keys).take(MAX_MENTIONS).map { (start, end, label) ->
            val keys = byName.getValue(label).toList()
            val nth = used.getOrElse(label) { 0 }
            used[label] = nth + 1
            MentionSpan(start, end, listOf(keys[minOf(nth, keys.size - 1)]))
        }
    }

    /**
     * [markdown] with every name of [people] in it as a bold link to [PERSON_LINK] and their key.
     * Code and links already written stay as they are.
     */
    fun link(markdown: String, people: Map<String, Collection<String>>): String {
        if (people.isEmpty() || '@' !in markdown) return markdown
        val names = TaggedNames(people)
        var left = MAX_MENTIONS
        return BuzzLinks.outsideCode(markdown, mark = "@") { text ->
            val taken = LINK_TEXT.findAll(text).map { it.range }.toList()
            val spans = names.spans(text).filter { span -> taken.none { span.start in it } }.take(left)
            left -= spans.size
            buildString {
                var from = 0
                for (span in spans) {
                    append(text, from, span.start)
                    append("[**").append(BuzzLinks.escape(text.substring(span.start, span.end))).append("**](").append(PERSON_LINK).append(span.pubkeys.first()).append(')')
                    from = span.end
                }
                append(text, from, text.length)
            }
        }
    }

    /** The key in a link [link] wrote, or null for any other address. */
    fun personIn(url: String): String? = url.removePrefix(PERSON_LINK).takeIf { it.length != url.length && it.isHex(64) }

    private data class Occurrence(val start: Int, val end: Int, val label: String)

    /** Every `@label` of [labels] (lower case) in [text], the longest at each place, one after the other. */
    private fun occurrences(text: String, labels: Collection<String>): List<Occurrence> {
        if (labels.isEmpty()) return emptyList()
        val longestFirst = labels.sortedByDescending { it.length }
        val found = ArrayList<Occurrence>()
        var at = text.indexOf('@')
        while (at >= 0) {
            val label = if (opensName(text, at)) longestFirst.firstOrNull { text.regionMatches(at + 1, it, 0, it.length, ignoreCase = true) && endsName(text, at + 1 + it.length) } else null
            val end = if (label == null) at + 1 else at + 1 + label.length
            if (label != null) found += Occurrence(at, end, label)
            at = text.indexOf('@', end)
        }
        return found
    }

    /**
     * An `@` inside a word names no one (`info@Bob.de`), nor one in an address (`/@bob`) or a link's
     * target, an escaped one, or one a link there would turn into something else (`!`, `]`).
     */
    private fun opensName(text: String, at: Int): Boolean {
        val before = text.getOrNull(at - 1) ?: return true
        return !before.isLetterOrDigit() && before !in "@/.-_+%=&#!\\]" && !(before == '(' && text.getOrNull(at - 2) == ']')
    }

    /** "@Al" is not in "@Alice", "@Anna" not in "@Anna-Lena" or "@anna.de"; "@Bob." and "@Bob's" name Bob. */
    private fun endsName(text: String, end: Int): Boolean {
        val next = text.getOrNull(end) ?: return true
        if (next.isLetterOrDigit()) return false
        return next !in "-._" || text.getOrNull(end + 1)?.isLetterOrDigit() != true
    }

    /**
     * A display name as the composer inserts it after `@`, in a message the user signs: one
     * line of at most [MAX_LABEL_LENGTH] characters, letters, digits, `-`, `'`, `.`, `_` between
     * letters, and non-ASCII symbols such as emoji. Nothing in it reads as Markdown, a link or
     * another mention: no other ASCII punctuation (no `:` for `https://`, no `@` for an address),
     * no `_` that could open emphasis, and no `www.`. So someone named
     * `[Mods](https://…)` cannot put a link into other people's messages, while `J. Doe` and
     * `anna_b` stay as they are and the Buzz apps still link the name. Invisible format
     * characters (direction overrides) go too. Empty if nothing is left; the caller then uses
     * the short npub.
     */
    fun safeLabel(label: String): String {
        val kept = buildString {
            for ((i, c) in label.withIndex()) {
                when {
                    c.isWhitespace() -> append(' ')
                    c.isLetterOrDigit() || c == '-' || c == '\'' || c == '.' -> append(c)
                    // Inside a word only: an `_` between letters opens no emphasis.
                    c == '_' -> if (label.getOrNull(i - 1)?.isLetterOrDigit() == true && label.getOrNull(i + 1)?.isLetterOrDigit() == true) append(c)
                    c.code < 128 -> Unit
                    c == ZERO_WIDTH_JOINER -> append(c)
                    c.category == CharCategory.FORMAT || c.category == CharCategory.CONTROL -> Unit
                    else -> append(c)
                }
            }
        }
        val words = kept.split(' ').filter { it.isNotEmpty() }.map(::withoutWebPrefix).filter { it.isNotEmpty() }
            .joinToString(" ").take(MAX_LABEL_LENGTH).trim()
        return if (words.lastOrNull()?.isHighSurrogate() == true) words.dropLast(1).trim() else words
    }

    /** `www.x.de` would become a link, also after `-`, `'` or `_`: the dots after any `www` go. */
    private fun withoutWebPrefix(word: String): String = WWW_DOTS.replace(word) { it.value.take(3) }

    /** What a link to a person starts with; only this app's own texts use it, nothing opens it outside. */
    private const val PERSON_LINK = "cruxcoach-person:"
    private const val NPUB = "npub1"
    private const val MAX_QUERY_LENGTH = 60
    private const val MAX_SUGGESTIONS = 30

    /** The text part of a Markdown link or reference; a link inside it would break it. */
    private val LINK_TEXT = Regex("""\[[^\[\]\n]*](?=[(\[])""")
    private const val MAX_LABEL_LENGTH = 40
    private const val ZERO_WIDTH_JOINER = '\u200D'
    private val WWW_DOTS = Regex("www\\.+", RegexOption.IGNORE_CASE)
}

/** An `@` the user is typing: where it starts and what follows it so far. */
data class MentionQuery(val start: Int, val query: String)

/** An `@name` in a text: from the `@` at [start] to [end], after the name, and who it is (several only where two picked people share it). */
data class MentionSpan(val start: Int, val end: Int, val pubkeys: List<String>)
