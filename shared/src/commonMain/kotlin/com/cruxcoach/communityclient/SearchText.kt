package com.cruxcoach.communityclient

/**
 * [text] as search compares it: lower case and without accents (`Über` → `uber`), one character
 * for each character of [text], so a match found in it is at the same place in [text].
 */
internal expect fun foldForSearch(text: String): String

/**
 * A search term as the client uses it: the words typed, each compared without case and accents.
 * A term counts from [MIN_LENGTH] characters on (spaces aside); shorter ones search nothing.
 */
class SearchTerm private constructor(
    /** The term as typed, trimmed: what goes to the server. */
    val text: String,
    /** Its words, folded ([foldForSearch]), each once. */
    val words: List<String>,
) {
    /** Every word of the term is in [text] (case and accents aside). */
    fun matches(text: String): Boolean {
        if (words.isEmpty()) return false
        val folded = foldForSearch(text)
        return words.all { it in folded }
    }

    /** Where the words are in [text], merged and in order: what the result shows in bold. */
    fun ranges(text: String): List<IntRange> {
        val folded = foldForSearch(text)
        val found = ArrayList<IntRange>()
        for (word in words) {
            var from = 0
            while (found.size < MAX_RANGES) {
                val at = folded.indexOf(word, from)
                if (at < 0) break
                found += at until at + word.length
                from = at + word.length
            }
        }
        return merge(found)
    }

    override fun equals(other: Any?): Boolean = other is SearchTerm && other.text == text
    override fun hashCode(): Int = text.hashCode()
    override fun toString(): String = "SearchTerm(${words.size} words)"

    companion object {
        const val MIN_LENGTH = 2

        /** At most this long, as the relay takes it (longer input is cut). */
        const val MAX_LENGTH = 200
        private const val MAX_RANGES = 50
        private val SPACE = Regex("\\s+")

        /** [input] as a term, or null when it is too short to search. */
        fun of(input: String): SearchTerm? {
            val text = input.trim().replace(SPACE, " ").take(MAX_LENGTH)
            if (text.replace(" ", "").length < MIN_LENGTH) return null
            val words = foldForSearch(text).split(' ').filter { it.isNotEmpty() }.distinct()
            return SearchTerm(text, words)
        }

        private fun merge(ranges: List<IntRange>): List<IntRange> {
            val sorted = ranges.sortedBy { it.first }
            val out = ArrayList<IntRange>()
            for (r in sorted) {
                val last = out.lastOrNull()
                if (last != null && r.first <= last.last + 1) out[out.lastIndex] = last.first..maxOf(last.last, r.last)
                else out += r
            }
            return out
        }
    }
}

/** A piece of a message for a result row: on one line, starting a little before the first match. */
data class SearchSnippet(val text: String, val bold: List<IntRange>) {
    companion object {
        /** How many characters before the first match the snippet starts at most. */
        const val LEAD = 40

        fun of(text: String, term: SearchTerm, max: Int = 300): SearchSnippet {
            val flat = text.replace(Regex("\\s+"), " ").trim()
            val ranges = term.ranges(flat)
            val first = ranges.firstOrNull()?.first ?: 0
            // Starts at a word near LEAD characters before the match, marked with "…".
            val cut = if (first <= LEAD) 0 else flat.lastIndexOf(' ', first - LEAD).let { if (it < 0) first - LEAD else it + 1 }
            val prefix = if (cut > 0) "…" else ""
            val rest = flat.substring(cut)
            val body = rest.take(max)
            val shift = prefix.length - cut
            val shown = ranges.map { (it.first + shift)..(it.last + shift) }
                .filter { it.first >= prefix.length && it.last < prefix.length + body.length }
            return SearchSnippet(prefix + body + (if (rest.length > max) "…" else ""), shown)
        }
    }
}
