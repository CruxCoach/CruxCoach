package com.cruxcoach.communityclient

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable

/** Why a message reaches the user as a notification ([NotifyRules]). */
enum class NotifyReason { MENTION, THREAD_REPLY, TOPIC_COMMENT, DIRECT, ROOM }

/**
 * What the user chose on this device besides mute: rooms that notify for every message
 * ([allRooms]), threads and topics followed without having written there ([followed]), and
 * threads and topics that stay quiet ([quietThreads]). Room and thread ids only.
 */
data class NotifyChoices(
    val allRooms: Set<String> = emptySet(),
    val followed: Set<String> = emptySet(),
    val quietThreads: Set<String> = emptySet(),
)

/** A room the user is in, as the app last saw it: the notification's title and where a tap goes. */
@Serializable
data class NotifyRoom(val id: String, val name: String, val type: String = ChannelType.STREAM.wire)

/**
 * One message for the user. [unread] checks it against later read marks, as the room list counts
 * it. [content] and [tags] stay in memory, for the excerpt; nothing of them is kept or logged.
 */
data class NotifyItem(
    val id: String,
    val channelId: String,
    val author: String,
    val createdAt: Long,
    val reason: NotifyReason,
    /** The thread it answers (a forum comment: its topic); null for a top-level message. */
    val rootId: String?,
    val content: String,
    val tags: List<List<String>>,
    val unread: UnreadRules.Item,
)

/**
 * Which messages notify, as the Buzz relay pushes them at the pinned version: a message that names
 * the user (`p` tag), a reply in a thread the user started or answered, a comment on the user's
 * forum topic. Never the user's own, never one of a person the user hid, never one at or before its
 * read mark ([UnreadRules.isUnread], the same marks as the room list), never one notified before,
 * never a mass mention. A muted room notifies only for a message that names the user, as Buzz pushes
 * a mention whatever the room's mute. Buzz itself pushes replies and comments only when they name
 * the user; like its unread rules, these count them in the user's own threads and topics too.
 * Every message in a DM ([direct] rooms) is for the user: it notifies like a mention, but never in a
 * muted DM, also when it names the user (the Buzz apps name every person of a DM in each message,
 * and Buzz pushes nothing from a muted DM).
 *
 * On top of that, the user's own choices on this device ([NotifyChoices]), which Buzz has no push
 * for: a room set to "all" notifies for every message that shows in its timeline (a forum: every
 * topic), a followed thread counts as one of the user's, and a quiet thread notifies for nothing,
 * a mention included (the room list still marks it with `@`).
 */
object NotifyRules {
    /** More `p` tags than this make a message a mass mention, which Buzz never pushes (`suppress.p_tags_max`). */
    const val MAX_P_TAGS = 20

    fun reasonOf(
        event: CommunityEvent,
        me: String,
        myThreads: Set<String>,
        direct: Set<String> = emptySet(),
        all: Set<String> = emptySet(),
    ): NotifyReason? {
        if (event.kind !in UnreadRules.KINDS || event.pubkey == me) return null
        forUser(event, me, myThreads, direct)?.let { return it }
        // A room set to "all": what shows in its timeline, as the room list counts it. Not a reply
        // that shows only inside a thread the user neither wrote in nor follows.
        val shown = event.channelId in all && UnreadRules.item(event, me, myThreads)?.inThread == false
        return if (shown) NotifyReason.ROOM else null
    }

    /** Why [event] is for the user in particular, as Buzz pushes it; null when it is not. */
    private fun forUser(event: CommunityEvent, me: String, myThreads: Set<String>, direct: Set<String>): NotifyReason? {
        if (event.tags.count { it.size >= 2 && it[0] == "p" } > MAX_P_TAGS) return null
        // Before the mention: in a DM a `p` tag for the user says nothing more, and must not get past mute.
        if (event.channelId in direct) return NotifyReason.DIRECT
        if (event.tags.any { it.size >= 2 && it[0] == "p" && it[1] == me }) return NotifyReason.MENTION
        val root = ThreadRef.of(event)?.rootId ?: return null
        if (root !in myThreads) return null
        return if (event.kind == CommunityKinds.FORUM_COMMENT) NotifyReason.TOPIC_COMMENT else NotifyReason.THREAD_REPLY
    }

    fun item(
        event: CommunityEvent,
        me: String,
        myThreads: Set<String>,
        direct: Set<String> = emptySet(),
        all: Set<String> = emptySet(),
    ): NotifyItem? {
        val reason = reasonOf(event, me, myThreads, direct, all) ?: return null
        val room = event.channelId ?: return null
        val thread = ThreadRef.of(event)
        // A DM reply in someone else's thread does not count in the list, but it is for the user: its own item.
        val unread = UnreadRules.item(event, me, myThreads)
            ?: if (reason == NotifyReason.DIRECT) UnreadRules.Item(event.id, event.createdAt, thread?.rootId, false, thread != null, author = event.pubkey) else return null
        return NotifyItem(event.id, room, event.pubkey, event.createdAt, reason, thread?.rootId, event.content, event.tags, unread)
    }

    /** Oldest first: by `created_at`, then by id, so a tie within one second always ends the same way. */
    val NEWEST_LAST: Comparator<NotifyItem> = compareBy<NotifyItem> { it.createdAt }.thenBy { it.id }

    /** What of [items] the user gets, oldest first, each once. */
    fun select(
        items: Collection<NotifyItem>,
        marks: Map<String, Long>,
        floor: Long,
        muted: Set<String>,
        hidden: Set<String>,
        notified: Set<String>,
        quietThreads: Set<String> = emptySet(),
    ): List<NotifyItem> = items.asSequence()
        .distinctBy { it.id }
        .filter { it.id !in notified && it.author !in hidden }
        // A quiet thread says nothing, whatever the reason.
        .filter { it.rootId == null || it.rootId !in quietThreads }
        .filter { it.channelId !in muted || it.reason == NotifyReason.MENTION }
        .filter { UnreadRules.isUnread(it.unread, it.channelId, marks, floor) }
        .sortedWith(NEWEST_LAST)
        .toList()

    /**
     * What of [events] the user gets, oldest first, each once: why each one is for the user
     * ([item]) with the user's choices on this device, then what of that gets through ([select]).
     * The background check and the open app's session both pick with this. [myThreads]: the
     * threads the user started or answered (a followed one counts like them); [direct]: the DMs.
     */
    fun pick(
        events: Collection<CommunityEvent>,
        me: String,
        myThreads: Set<String>,
        direct: Set<String>,
        marks: Map<String, Long>,
        floor: Long,
        muted: Set<String>,
        hidden: Set<String>,
        notified: Set<String>,
        choices: NotifyChoices,
    ): List<NotifyItem> {
        // A followed thread counts like one the user wrote in.
        val threads = myThreads + choices.followed
        // A muted room is never "all": the app keeps one level per room, and mute wins here too.
        val all = choices.allRooms - muted
        val candidates = events.mapNotNull { item(it, me, threads, direct, all) }
        return select(candidates, marks, floor, muted, hidden, notified, choices.quietThreads)
    }
}

/** A notification's text: plain words, and what the message carries besides. */
data class NotifyExcerpt(val text: String, val attachment: MediaKind? = null)

object NotifyText {
    /** The most characters of a message a notification shows. */
    const val MAX_CHARS = 100

    /**
     * [content] as one plain line of at most [max] characters: Markdown marks, links and code fences
     * out, link texts kept, spoilers hidden, whitespace folded. The first attachment the message carries (its `imeta`
     * on [endpoint]'s media server) is named by kind; its link leaves the text.
     */
    fun excerpt(content: String, tags: List<List<String>>, endpoint: CommunityEndpoint, max: Int = MAX_CHARS): NotifyExcerpt {
        val read = content.take(MAX_READ)
        val media = MessageMedia.of(read, tags, endpoint)
        val plain = plain(media.text, cut = read.length < content.length)
        val text = if (plain.length <= max) plain else plain.take(max - 1).trimEnd() + "…"
        return NotifyExcerpt(text, media.attachments.firstOrNull()?.kind)
    }

    /**
     * How much of a message is read for its one line: far more than shows, also after the links of a
     * message full of pictures. The relay lets 256 KB through, and this runs for every message that notifies.
     */
    private const val MAX_READ = 8_000

    /** Markdown as plain text, one line; of a very long text its start. */
    fun plain(markdown: String): String = plain(markdown.take(MAX_READ), cut = markdown.length > MAX_READ)

    /** [cut]: the message goes on after [markdown]. */
    private fun plain(markdown: String, cut: Boolean): String {
        var text = markdown
            // Code fences: their content stays, the fence lines go.
            .replace(FENCE, " ")
            // Images and links: their words stay, the address goes.
            .let { MarkdownLinks.toText(it, imageWords = true) }
            .replace(AUTOLINK, "$1")
            // A spoiler stays hidden, also on the lock screen of whoever reads along.
            .replace(SPOILER, "…")
        // One that goes on past the part read stays hidden too.
        if (cut) text = text.replace(OPEN_SPOILER, "…")
        text = text.lines().joinToString(" ") { line ->
            line.trim().replace(LINE_MARK, "").replace(HEADING, "")
        }
        return text.replace(EMPHASIS, "").replace(WHITESPACE, " ").trim()
    }

    private val SPOILER = Regex("\\|\\|[^|\\n]+\\|\\|")
    private val OPEN_SPOILER = Regex("\\|\\|[^|\\n]*$")
    private val FENCE = Regex("(?m)^[ \\t]*(```|~~~)[^\\n]*$")
    private val AUTOLINK = Regex("<((?:https?|mailto):[^<>\\s]*)>")
    private val HEADING = Regex("^#{1,6}\\s+")
    private val LINE_MARK = Regex("^(?:>\\s?)++|^(?:[-*+]|\\d{1,3}[.)])\\s+")
    private val EMPHASIS = Regex("\\*\\*|__|~~|[*`]|(?<![\\p{L}\\p{N}])_|_(?![\\p{L}\\p{N}])")
    private val WHITESPACE = Regex("\\s+")
}

/** What one check asks the relay about, besides the user's key. */
data class NotifyAsk(
    /** The rooms the user is in; only these are asked about. */
    val rooms: List<NotifyRoom>,
    /** Messages from this time on (unix seconds; the 30-day retention floor at most). */
    val since: Long,
    /** Threads the user started or answered, as far as earlier checks saw. */
    val myThreads: Set<String> = emptySet(),
    /** Also look back to the retention floor for the user's own messages, to learn their threads (once). */
    val seedThreads: Boolean = false,
    /** Read marks this device has (the room list's merged view). */
    val localMarks: Map<String, Long> = emptyMap(),
    val muted: Set<String> = emptySet(),
    val hidden: Set<String> = emptySet(),
    val notified: Set<String> = emptySet(),
    /** The relay's own key, as the app learned it: its notices of new DMs count only with it. */
    val relayKey: String? = null,
    /** DMs whose messages an earlier check could not read: room → from when to ask (unix seconds). */
    val catchUp: Map<String, Long> = emptyMap(),
    /** Rooms set to "all", threads followed and threads kept quiet on this device. */
    val choices: NotifyChoices = NotifyChoices(),
)

/** How a check ended: findings, a key the relay does not let in, or no answer in time. */
sealed interface NotifyCheckResult {
    data class Found(val findings: NotifyFindings) : NotifyCheckResult

    /** The relay refused the key at sign-in (left or removed): asking again would only sign again. */
    data object NotMember : NotifyCheckResult

    /** No connection, no answer in time, or the relay ended the request. */
    data object NoAnswer : NotifyCheckResult
}

/** What a check found: the messages to notify and what the next check builds on. */
data class NotifyFindings(
    /** New for the user, unread and not notified before, oldest first. */
    val items: List<NotifyItem>,
    /** The read marks: this device's merged with the relay's read state of the user's devices. */
    val marks: Map<String, Long>,
    /** Threads the user started or answered in what this check saw, root → the user's newest message there. */
    val myThreads: Map<String, Long>,
    /** Display names of the newest senders, by pubkey. */
    val names: Map<String, String>,
    /** When the check asked (unix seconds). */
    val at: Long,
    /** DMs others opened with the user that the app has not loaded yet: asked about from now on, without a name. */
    val newRooms: List<NotifyRoom> = emptyList(),
    /** DMs whose messages this check read (or the relay lets the user read none of): no need to ask again. */
    val followedUp: Set<String> = emptySet(),
    /** DMs whose messages this check could not read: room → from when the next check asks. */
    val askAgain: Map<String, Long> = emptyMap(),
)

/**
 * One short, bounded check for notifications: connect, sign in (NIP-42) once, ask in one request
 * for what is new in the user's rooms since the last check, close. Small requests after it only
 * when needed: the messages in DMs others opened that the app does not know yet (the relay's
 * notice that the user is in one came with the first), and the names of the newest senders. It never keeps the connection,
 * never retries, and gives up after [timeoutMs]. A full [CommunityClient] would load the member
 * lists, the room directory, the read state and up to 1 000 messages per room, over HTTP with a
 * signature per request, and stay connected; this asks only what changed since the last check.
 */
class CommunityNotifyCheck(
    private val endpoint: CommunityEndpoint,
    socketFactory: CommunitySocketFactory,
    private val signer: CommunitySigner,
    private val verifier: EventVerifier,
    private val clock: UnixClock,
    /** Decrypts the user's read state from the relay; without it only [NotifyAsk.localMarks] count. */
    private val cipher: SelfCipher? = null,
    private val timeoutMs: Long = TIMEOUT_MS,
) {
    private val sockets = ClosingSockets(socketFactory)

    /** The findings; [NotifyCheckResult.NotMember] when the relay refused the key. */
    suspend fun run(ask: NotifyAsk): NotifyCheckResult {
        if (ask.rooms.isEmpty()) return NotifyCheckResult.NoAnswer
        return try {
            withTimeoutOrNull(timeoutMs) { session(ask) } ?: NotifyCheckResult.NoAnswer
        } finally {
            // Whatever ended the check, the connection goes with it.
            sockets.closeAll()
        }
    }

    private suspend fun session(ask: NotifyAsk): NotifyCheckResult = coroutineScope {
        val scope = CoroutineScope(coroutineContext + Job(coroutineContext.job))
        val session = CommunitySession(endpoint, sockets, signer, verifier, clock, scope, authChallengeTimeoutMs = AUTH_TIMEOUT_MS)
        // Relay-signed events count only with the relay's key: its notices of DMs the user was added to.
        session.relayPubkey = ask.relayKey
        try {
            session.start()
            when (session.state.first { it == SessionState.Ready || it is SessionState.NotMember || it is SessionState.Offline }) {
                SessionState.Ready -> NotifyCheckResult.Found(findings(session, ask))
                is SessionState.NotMember -> NotifyCheckResult.NotMember
                else -> NotifyCheckResult.NoAnswer
            }
        } catch (e: CommunityException) {
            NotifyCheckResult.NoAnswer
        } finally {
            session.close()
            scope.cancel()
        }
    }

    private suspend fun findings(session: CommunitySession, ask: NotifyAsk): NotifyFindings {
        val me = signer.pubkey
        val at = clock.nowSeconds()
        val floor = ReadStateBlob.floor(at)
        val since = maxOf(floor, ask.since)
        val rooms = ask.rooms.map { it.id }
        val direct = ask.rooms.filter { it.type == ChannelType.DM.wire }.mapTo(HashSet()) { it.id }
        // A muted room notifies only for mentions: the second filter covers those.
        val loud = rooms.filter { it !in ask.muted }
        val loudDirect = loud.filter { it in direct }
        // A muted DM stays quiet whatever names the user, so it need not take up the mentions' limit.
        val mentionable = rooms.filter { it !in direct || it !in ask.muted }
        val filters = buildList {
            if (loud.isNotEmpty()) add(RelayFilter(kinds = UnreadRules.KINDS, tags = mapOf('h' to loud), since = since, limit = NEW_LIMIT))
            // DMs again on their own, like mentions: a busy room must not push them out of the limit above.
            if (loudDirect.isNotEmpty()) add(RelayFilter(kinds = UnreadRules.KINDS, tags = mapOf('h' to loudDirect), since = since, limit = DIRECT_LIMIT))
            // Mentions again on their own: a busy hour must not push them out of the limit above.
            if (mentionable.isNotEmpty()) add(RelayFilter(kinds = UnreadRules.KINDS, tags = mapOf('h' to mentionable, 'p' to listOf(me)), since = since, limit = MENTION_LIMIT))
            if (ask.seedThreads) add(RelayFilter(kinds = UnreadRules.KINDS, authors = listOf(me), tags = mapOf('h' to rooms), since = floor, limit = OWN_LIMIT))
            if (cipher != null) add(CommunityFilters.readStates(me).copy(since = since))
            // DMs opened with the user since: not in the app's list while it was closed.
            if (ask.relayKey != null) add(CommunityFilters.dmsAddedTo(me, since, NEW_DM_LIMIT))
        }
        val first = session.query(filters).distinctBy { it.id }
        val newDms = newDmsIn(first, me, rooms.toSet())
        // The new DMs from this check's start, and those an earlier check could not read from where they were left.
        val followUp = ask.catchUp.filter { (id, from) -> id in rooms && from >= floor } + newDms.associateWith { since }
        val answer = if (followUp.isEmpty()) null else messagesIn(session, followUp)
        val events = if (answer !is FollowUp.Read) first else (first + answer.events).distinctBy { it.id }
        // New DMs the relay lets the user read none of (left again meanwhile): not asked about.
        val added = if (answer == FollowUp.Unreadable) emptyList() else newDms
        val asked = rooms + added
        val messages = events.filter { it.kind in UnreadRules.KINDS && it.channelId in asked }
        val mine = messages.filter { it.pubkey == me }
        val newThreads = HashMap<String, Long>()
        for (event in mine) {
            val root = ThreadRef.of(event)?.rootId ?: event.id
            newThreads[root] = maxOf(newThreads[root] ?: 0, event.createdAt)
        }
        val marks = mergeReadState(ask.localMarks, remoteMarks(events.filter { it.kind == CommunityKinds.APP_DATA }, me))
        val items = NotifyRules.pick(messages, me, ask.myThreads + newThreads.keys, direct + added, marks, floor, ask.muted, ask.hidden, ask.notified, ask.choices)
        val failed = answer == FollowUp.Failed
        return NotifyFindings(
            items, marks, newThreads, names(session, items), at,
            newRooms = added.map { NotifyRoom(it, "", ChannelType.DM.wire) },
            followedUp = if (failed) emptySet() else followUp.keys,
            askAgain = if (failed) followUp else emptyMap(),
        )
    }

    /** The DMs the relay's notices in [events] add the user to that are not in [known], newest first. */
    private fun newDmsIn(events: List<CommunityEvent>, me: String, known: Set<String>): List<String> =
        events.filter { e ->
            e.kind == CommunityKinds.MEMBER_ADDED && me in e.tagValues("p") && ChannelType.DM.wire in e.tagValues("t")
        }
            .sortedByDescending { it.createdAt }
            .mapNotNull { it.tagValue("h") }
            .filter { it !in known }
            .distinct()
            .take(NEW_DM_LIMIT)

    /**
     * The messages in the DMs of [from] (room → from when), in one small request. When it fails, the
     * poller keeps the rooms with their times for the next check ([NotifyFindings.askAgain]), a few
     * times at most. The relay leaves out the DMs the user cannot read, and refuses the request
     * (`restricted: not a channel member`) only when that is all of them (req.rs at d676c7b):
     * nothing to ask again then.
     */
    private suspend fun messagesIn(session: CommunitySession, from: Map<String, Long>): FollowUp = try {
        val filter = RelayFilter(kinds = UnreadRules.KINDS, tags = mapOf('h' to from.keys.toList()), since = from.values.min(), limit = DIRECT_LIMIT)
        FollowUp.Read(session.query(listOf(filter), NEW_DMS_TIMEOUT_MS))
    } catch (e: CommunityException) {
        if (e.message == "closed: $NOT_A_MEMBER") FollowUp.Unreadable else FollowUp.Failed
    }

    /** How the request for the messages in new (or not yet read) DMs went. */
    private sealed interface FollowUp {
        data class Read(val events: List<CommunityEvent>) : FollowUp

        /** The relay lets the user read none of them. */
        data object Unreadable : FollowUp

        /** No answer in time, or the relay could not answer: asked again next time. */
        data object Failed : FollowUp
    }

    /** The marks in the user's read-state blobs (any device), as [ReadStateSync] takes them in. */
    private suspend fun remoteMarks(blobs: List<CommunityEvent>, me: String): Map<String, Long> {
        val c = cipher ?: return emptyMap()
        var marks = emptyMap<String, Long>()
        for (event in blobs) {
            if (event.pubkey != me || ReadStateBlob.slotOf(event) == null) continue
            val plaintext = try {
                c.decryptFromSelf(event.content)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                continue
            }
            val blob = ReadStateBlob.parse(plaintext) ?: continue
            marks = mergeReadState(marks, blob.contexts.filterKeys { ReadStateBlob.isUsedContext(it) })
        }
        return marks
    }

    /** The names the newest sender of each room shows; none when the request fails. */
    private suspend fun names(session: CommunitySession, items: List<NotifyItem>): Map<String, String> {
        // The newest of each room, in the same order the notice picks it, so the name belongs to its message.
        val senders = items.groupBy { it.channelId }.values.map { room -> room.maxWith(NotifyRules.NEWEST_LAST).author }.distinct()
        if (senders.isEmpty()) return emptyMap()
        val profiles = try {
            session.query(listOf(CommunityFilters.profiles(senders)), NAMES_TIMEOUT_MS)
        } catch (e: CommunityException) {
            return emptyMap()
        }
        return profiles.mapNotNull { CommunityProfile.fromEvent(it) }
            .filter { it.pubkey in senders }
            .groupBy { it.pubkey }
            .mapNotNull { (pubkey, all) -> all.maxBy { it.updatedAt }.label?.let { pubkey to it } }
            .toMap()
    }

    companion object {
        /** The whole check, connection to close; the worker's leg ends at 20 s whatever happens. */
        const val TIMEOUT_MS = 18_000L
        private const val AUTH_TIMEOUT_MS = 8_000L
        private const val NAMES_TIMEOUT_MS = 5_000L
        private const val NEW_DMS_TIMEOUT_MS = 5_000L
        private const val NEW_DM_LIMIT = 20
        private const val NEW_LIMIT = 500
        private const val MENTION_LIMIT = 100
        private const val DIRECT_LIMIT = 100
        private const val OWN_LIMIT = 500

        /** The relay's refusal when the user can read none of the rooms asked (req.rs at d676c7b). */
        private const val NOT_A_MEMBER = "restricted: not a channel member"
    }
}

/** Opens sockets through [base] and remembers them, so a check can close every one it opened. */
private class ClosingSockets(private val base: CommunitySocketFactory) : CommunitySocketFactory {
    private val open = MutableStateFlow<List<CommunitySocket>>(emptyList())

    override fun open(url: String, listener: CommunitySocketListener): CommunitySocket =
        base.open(url, listener).also { socket -> open.update { it + socket } }

    fun closeAll() {
        open.getAndUpdate { emptyList() }.forEach { runCatching { it.close() } }
    }
}
