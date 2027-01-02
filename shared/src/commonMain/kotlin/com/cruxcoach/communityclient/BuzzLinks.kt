package com.cruxcoach.communityclient

/**
 * A `buzz://` link as the Buzz apps write them at the pinned version (d676c7b):
 * - `buzz://channel/<uuid>`: a room (mobile/lib/shared/deeplink/deep_link.dart, the sole path
 *   segment, no query or fragment). The desktop also writes `buzz://channel/<uuid>/<event-id>`
 *   for a message (desktop/src/features/messages/lib/channelLink.ts).
 * - `buzz://message?channel=<uuid>&id=<hex64>[&thread=<hex64>]`: a message, maybe inside a
 *   thread (deep_link.dart, crates/buzz-cli/src/links.rs); only these parameters, each once.
 * - `buzz://join?…` invites, `repo|pr|issue` code links and `nostr-bind`/`add-community`: the
 *   phone app handles them outside a room or shows them only; this client does not follow them.
 */
sealed interface BuzzLink {
    data class Channel(val channelId: String, val messageId: String? = null) : BuzzLink

    data class Message(val channelId: String, val messageId: String, val threadRootId: String? = null) : BuzzLink

    /** A form Buzz knows that this client does not open. */
    data class Unsupported(val form: String) : BuzzLink

    /** A buzz:// link of no known shape. */
    data object Invalid : BuzzLink
}

object BuzzLinks {
    private const val SCHEME = "buzz://"
    private val UUID = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$")
    private val UNSUPPORTED = setOf("join", "repo", "pr", "issue", "nostr-bind", "add-community")

    fun isBuzz(url: String): Boolean = url.trim().startsWith(SCHEME, ignoreCase = true)

    /** Parses [url] strictly, like the phone app: anything off the known shapes is [BuzzLink.Invalid]. */
    fun parse(url: String): BuzzLink {
        val s = url.trim()
        if (!isBuzz(s) || s.length > MAX_LINK_LENGTH) return BuzzLink.Invalid
        val rest = s.substring(SCHEME.length)
        if ('#' in rest) return BuzzLink.Invalid
        val q = rest.indexOf('?')
        val hostPath = if (q < 0) rest else rest.substring(0, q)
        val query = if (q < 0) null else rest.substring(q + 1)
        val segments = hostPath.split('/')
        val host = segments.first().lowercase()
        val path = segments.drop(1)
        return when (host) {
            "channel" -> when {
                query != null -> BuzzLink.Invalid
                path.size == 1 && isUuid(path[0]) -> BuzzLink.Channel(path[0].lowercase())
                path.size == 2 && isUuid(path[0]) && isEventId(path[1]) -> BuzzLink.Channel(path[0].lowercase(), path[1].lowercase())
                else -> BuzzLink.Invalid
            }
            "message" -> if (path.isNotEmpty()) BuzzLink.Invalid else message(query)
            in UNSUPPORTED -> BuzzLink.Unsupported(host)
            else -> BuzzLink.Invalid
        }
    }

    private fun message(query: String?): BuzzLink {
        if (query.isNullOrEmpty()) return BuzzLink.Invalid
        val params = HashMap<String, String>()
        for (pair in query.split('&')) {
            val key = pair.substringBefore('=', "")
            val value = pair.substringAfter('=', "")
            if (key !in setOf("channel", "id", "thread") || params.put(key, value) != null) return BuzzLink.Invalid
        }
        val channel = params["channel"]?.takeIf(::isUuid) ?: return BuzzLink.Invalid
        val id = params["id"]?.takeIf(::isEventId) ?: return BuzzLink.Invalid
        val thread = params["thread"]
        if (thread != null && !isEventId(thread)) return BuzzLink.Invalid
        return BuzzLink.Message(channel.lowercase(), id.lowercase(), thread?.lowercase())
    }

    private fun isUuid(value: String) = UUID.matches(value.lowercase())

    private fun isEventId(value: String) = value.lowercase().isHex(64)

    /**
     * Makes bare buzz:// addresses in [markdown] tappable, as the phone app's link normalizer does
     * (mobile/lib/features/channels/message_content/link_normalizer.dart): CommonMark links only
     * http(s) and mail addresses by itself. An address whose [label] is known becomes `[label](url)`
     * (the phone app shows such links as a pill with the room's name), else `<url>`. Code the line
     * scanner recognises (fences, indented lines, code spans) and links already written stay as they are.
     */
    fun linkify(markdown: String, label: (BuzzLink) -> String? = { null }): String = outsideCode(markdown, SCHEME) { linkifyText(it, label) }

    /**
     * [markdown] with [change] on its text outside the code the line scanner recognises, in pieces
     * of at most a line; only lines with [mark] (in any case) are looked at.
     */
    internal fun outsideCode(markdown: String, mark: String, change: (String) -> String): String {
        if (!markdown.contains(mark, ignoreCase = true)) return markdown
        val out = StringBuilder(markdown.length + 32)
        var fence: String? = null
        markdown.split('\n').forEachIndexed { index, line ->
            if (index > 0) out.append('\n')
            val trimmed = line.trimStart(' ')
            val marker = if (line.length - trimmed.length <= 3) SafeMarkdown.fenceMarker(trimmed) else null
            when {
                fence != null -> {
                    out.append(line)
                    if (marker != null && marker.first() == fence!!.first() && marker.length >= fence!!.length &&
                        trimmed.removePrefix(marker).isBlank()
                    ) {
                        fence = null
                    }
                }
                marker != null -> { out.append(line); fence = marker }
                line.startsWith("    ") || line.startsWith("\t") || !line.contains(mark, ignoreCase = true) -> out.append(line)
                else -> changeLine(line, out, change)
            }
        }
        return out.toString()
    }

    /**
     * One line, in time linear in its length (a message may be one long line): the closing run of
     * each code span comes from one pass over the line, as in SafeMarkdown.
     */
    private fun changeLine(line: String, out: StringBuilder, change: (String) -> String) {
        val runs = backtickRuns(line)
        var i = 0
        var textStart = 0
        while (true) {
            val tick = line.indexOf('`', i)
            if (tick < 0) break
            var j = tick
            while (j < line.length && line[j] == '`') j++
            val length = j - tick
            // As in CommonMark: a code span closes at the next run of exactly this length.
            val starts = runs[length]
            while (starts != null && starts.isNotEmpty() && starts.first() < j) starts.removeFirst()
            val close = starts?.firstOrNull()
            if (close == null) {
                i = j
                continue
            }
            out.append(change(line.substring(textStart, tick)))
            out.append(line, tick, close + length)
            i = close + length
            textStart = i
        }
        out.append(change(line.substring(textStart)))
    }

    /** Maximal backtick runs by length, their starts ascending. */
    private fun backtickRuns(line: String): Map<Int, ArrayDeque<Int>> {
        val runs = HashMap<Int, ArrayDeque<Int>>()
        var i = line.indexOf('`')
        while (i >= 0) {
            var j = i
            while (j < line.length && line[j] == '`') j++
            runs.getOrPut(j - i) { ArrayDeque() }.addLast(i)
            i = line.indexOf('`', j)
        }
        return runs
    }

    private fun linkifyText(text: String, label: (BuzzLink) -> String?): String {
        if (!text.contains(SCHEME, ignoreCase = true)) return text
        return BARE.replace(text) { match ->
            val raw = match.value
            val url = raw.trimEnd(*TRAILING)
            val tail = raw.substring(url.length)
            val name = label(parse(url))
            (if (name.isNullOrBlank()) "<$url>" else "[${escape(name)}]($url)") + tail
        }
    }

    /** A bare address: not right after `(`, `[`, `<`, `]`, `=` (already a link or an attribute). */
    private val BARE = Regex("(?<![(\\[<\\]=])(?i:buzz://)[^\\s<>()\\[\\]`]+")

    /** Punctuation that ends a sentence rather than the address. */
    private val TRAILING = charArrayOf('.', ',', ';', ':', '!', '?', '\'', '"')

    /** Backslash before every ASCII punctuation mark: a room name reads as written inside `[...]`. */
    internal fun escape(text: String): String = buildString {
        text.forEach { c ->
            if (c in '!'..'/' || c in ':'..'@' || c in '['..'`' || c in '{'..'~') append('\\')
            append(c)
        }
    }

    private const val MAX_LINK_LENGTH = 512
}
