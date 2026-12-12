package com.cruxcoach.communityclient

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.serialization.Serializable

/** A message a shown notification counts: enough to check it against later read marks, no text. */
@Serializable
data class NotifyPosted(
    val id: String,
    val createdAt: Long,
    val rootId: String? = null,
    val catchUp: Boolean = false,
    val inThread: Boolean = false,
    /** The thread a tap opens for it (a forum comment: its topic); null for a top-level message. */
    val thread: String? = null,
) {
    val unread: UnreadRules.Item get() = UnreadRules.Item(id, createdAt, rootId, catchUp, inThread)

    companion object {
        fun of(item: NotifyItem) = NotifyPosted(item.id, item.createdAt, item.unread.rootId, item.unread.channelCatchUp, item.unread.inThread, item.rootId)
    }
}

/**
 * What the background check keeps between runs, for one community key and host: times, ids and
 * room names, never a message's text or a person's name.
 */
@Serializable
data class NotifyState(
    /** Covered up to here (unix seconds): checked, or the app was on screen. Null: the next run starts from now. */
    val cursor: Long? = null,
    /** The user's own messages back to the retention floor were read once, for their threads. */
    val seeded: Boolean = false,
    /**
     * When notifications last started fresh (first run, switch on, allowed again): no check asks
     * from before it, so the overlap never brings back what came before the user turned them on.
     */
    val startedAt: Long? = null,
    /** Threads the user started or answered: root → the user's newest message there. */
    val threads: Map<String, Long> = emptyMap(),
    /** Messages notified: id → created_at, kept while a check still asks that far back. */
    val notified: Map<String, Long> = emptyMap(),
    /** Room → the messages its notification counts, while it shows. */
    val posted: Map<String, List<NotifyPosted>> = emptyMap(),
    /** The rooms the user is in, as the app last loaded them; null before it did. */
    val rooms: List<NotifyRoom>? = null,
    /** When a regular check (every 15 minutes) last connected (unix seconds), answered or not. */
    val asked: Long? = null,
    /**
     * When one of the follow-up checks after the app left the screen last connected: kept apart,
     * so that they never hold back a regular check for long ([AskGap]).
     */
    val followUpAsked: Long? = null,
    /** The relay's own key as the app learned it (NIP-11 `self`): only notices it signed count. */
    val relayKey: String? = null,
    /** DMs whose messages a check could not read yet (a new DM's first ones): asked again from where they were left. */
    val catchUp: Map<String, NotifyCatchUp> = emptyMap(),
) {
    fun encode(): String = CommunityJson.encodeToString(serializer(), this)

    companion object {
        fun decode(text: String?): NotifyState =
            text?.let { runCatching { CommunityJson.decodeFromString(serializer(), it) }.getOrNull() } ?: NotifyState()
    }
}

/** A DM whose messages a check could not read: from when the next check asks, and how often it failed. */
@Serializable
data class NotifyCatchUp(val from: Long, val tries: Int = 1)

/** Where the state lives. The poller and the app both change it, each through [update]. */
interface NotifyStateStore {
    fun load(): NotifyState

    /** Replaces the state with [change] of the current one, atomically; [change] may run more than once. */
    fun update(change: (NotifyState) -> NotifyState): NotifyState
}

/** State kept in memory only, e.g. in tests. */
class MemoryNotifyStateStore(initial: NotifyState = NotifyState()) : NotifyStateStore {
    private val state = MutableStateFlow(initial)
    override fun load(): NotifyState = state.value
    override fun update(change: (NotifyState) -> NotifyState): NotifyState = state.updateAndGet(change)
}

/** One notification: one room, its messages counted, the newest one shown. */
data class RoomNotice(
    val room: NotifyRoom,
    /** Unread messages it counts: those still unread from before and the new ones. */
    val count: Int,
    /** The newest message: its sender and excerpt show. */
    val latest: NotifyItem,
    /** The newest sender's display name, if the relay had a profile. */
    val senderName: String?,
    /** Every message counted is in this thread (a forum: topic): a tap opens it. */
    val threadRoot: String?,
)

/**
 * How long after earlier checks a run may connect, in seconds: [afterRegular] after the last
 * regular one, [afterFollowUp] after the last follow-up. [followUp]: the run is a follow-up.
 */
data class AskGap(val afterRegular: Long, val afterFollowUp: Long, val followUp: Boolean = false)

/** How a run ended, for the log (no content). */
enum class NotifyOutcome { FIRST_RUN, NO_ROOMS, TOO_SOON, NO_ANSWER, NOT_MEMBER, CHECKED }

/** What a run changes on the phone: notifications to show (or update) and rooms whose notification goes. */
data class NotifyPlan(
    val outcome: NotifyOutcome,
    val post: List<RoomNotice> = emptyList(),
    val cancel: Set<String> = emptySet(),
)

/**
 * The background check between runs: from where it asks, what was notified, which notifications
 * show and when they go. The first run after joining, after the switch went on or after
 * notifications were allowed again starts from now, without a connection: no backlog.
 */
class CommunityNotifyPoller(private val store: NotifyStateStore, private val clock: UnixClock) {

    /**
     * A run that may not ask the relay. [onScreen]: the app is open and shows unread itself; the
     * next run in the background asks from where the last one ended, so what is still unread then
     * notifies (a first run starts from now). Otherwise (switch off, notifications not allowed,
     * Amber) nothing shows, and the next run that may ask starts from then.
     */
    fun skip(onScreen: Boolean) {
        store.update { state ->
            when {
                onScreen -> if (state.cursor == null) clock.nowSeconds().let { state.copy(cursor = it, startedAt = it, catchUp = emptyMap()) } else state
                state.cursor == null && state.posted.isEmpty() && !state.seeded && state.catchUp.isEmpty() -> state
                // Threads the user starts or answers meanwhile are not seen: the next check reads the
                // user's own messages back to the floor again. The threads known stay. DMs not read
                // yet are not asked again: what came before the next start stays without a notification.
                else -> state.copy(cursor = null, startedAt = null, posted = emptyMap(), seeded = false, catchUp = emptyMap())
            }
        }
    }

    /** No check of either kind connected in the last [gapSeconds] (a clock that went back counts as none). */
    fun mayAsk(gapSeconds: Long): Boolean = mayAsk(AskGap(gapSeconds, gapSeconds))

    /** No check connected too recently for [gap] (a clock that went back counts as none). */
    fun mayAsk(gap: AskGap): Boolean = mayAsk(store.load(), gap)

    private fun mayAsk(state: NotifyState, gap: AskGap): Boolean {
        val now = clock.nowSeconds()
        fun past(at: Long?, seconds: Long) = at == null || now < at || now - at >= seconds
        return past(state.asked, gap.afterRegular) && past(state.followUpAsked, gap.afterFollowUp)
    }

    /**
     * Takes the turn to connect, in one step with the gate: of two runs that passed [mayAsk]
     * together (follow-ups released at once, with the worker), only one asks. Without a [gap]
     * the run always may, as a regular one.
     */
    private fun claim(gap: AskGap?): Boolean {
        var claimed = false
        store.update { state ->
            claimed = gap == null || mayAsk(state, gap)
            val now = clock.nowSeconds()
            when {
                !claimed -> state
                gap?.followUp == true -> state.copy(followUpAsked = now)
                else -> state.copy(asked = now)
            }
        }
        return claimed
    }

    /**
     * One run with [check]; [muted], [hidden] and [choices] (rooms on "all", threads followed or
     * quiet) as the user set them on this device, [localMarks] as the room list has them. With a
     * [gap] it connects only when no check did too recently, also one that started together with
     * it ([NotifyOutcome.TOO_SOON]).
     */
    suspend fun poll(
        check: CommunityNotifyCheck,
        muted: Set<String>,
        hidden: Set<String>,
        localMarks: Map<String, Long>,
        choices: NotifyChoices = NotifyChoices(),
        gap: AskGap? = null,
    ): NotifyPlan {
        val state = store.load()
        val rooms = state.rooms?.takeIf { it.isNotEmpty() } ?: return NotifyPlan(NotifyOutcome.NO_ROOMS)
        val cursor = state.cursor
        if (cursor == null) {
            store.update { if (it.cursor == null) clock.nowSeconds().let { now -> it.copy(cursor = now, startedAt = now, catchUp = emptyMap()) } else it }
            return NotifyPlan(NotifyOutcome.FIRST_RUN)
        }
        val ask = NotifyAsk(
            rooms = rooms,
            since = maxOf(cursor - OVERLAP_SECONDS, state.startedAt ?: Long.MIN_VALUE),
            myThreads = state.threads.keys,
            seedThreads = !state.seeded,
            localMarks = localMarks,
            muted = muted,
            hidden = hidden,
            notified = state.notified.keys,
            relayKey = state.relayKey,
            // Never from before notifications started (a check that ended after they were turned off may have kept one).
            catchUp = state.catchUp.filterValues { it.from >= (state.startedAt ?: Long.MIN_VALUE) }.mapValues { it.value.from },
            choices = choices,
        )
        if (!claim(gap)) return NotifyPlan(NotifyOutcome.TOO_SOON)
        val found = when (val result = check.run(ask)) {
            is NotifyCheckResult.Found -> result.findings
            NotifyCheckResult.NoAnswer -> return NotifyPlan(NotifyOutcome.NO_ANSWER)
            NotifyCheckResult.NotMember -> return NotifyPlan(NotifyOutcome.NOT_MEMBER, cancel = refused())
        }
        var plan = NotifyPlan(NotifyOutcome.CHECKED)
        store.update { fresh -> commit(fresh, found).also { plan = it.second }.first }
        return plan
    }

    /**
     * The relay refused the key (left or removed), to a check or to the open app's session: no room
     * list, so no run connects or signs again until the app loads one (a new membership); that one
     * starts from then, as after joining. Returns the rooms whose notification goes.
     */
    fun refused(): Set<String> {
        var shown = emptySet<String>()
        store.update { s -> shown = s.posted.keys; s.copy(rooms = null, posted = emptyMap(), cursor = null, startedAt = null, seeded = false, catchUp = emptyMap()) }
        return shown
    }

    private fun commit(state: NotifyState, found: NotifyFindings): Pair<NotifyState, NotifyPlan> {
        val floor = ReadStateBlob.floor(found.at)
        // DMs others opened while the app was closed: asked about from now on, until the app loads its list.
        val known = state.rooms.orEmpty()
        val withNew = known + found.newRooms.filter { new -> known.none { it.id == new.id } }
        val rooms = withNew.associateBy { it.id }
        val posted = state.posted.toMutableMap()
        // The open app's session may have notified some of them while this check ran ([live]): not twice.
        val notices = show(posted, found.items.filter { it.id !in state.notified }, rooms, found.marks, found.names, floor)
        val cancel = goneFrom(posted, found.marks, floor, rooms.keys) - notices.mapTo(HashSet()) { it.room.id }
        cancel.forEach(posted::remove)
        // Read now, or left: done. Not read: asked again from where it was left, a few times, while kept.
        val failedAgain = found.askAgain.mapValues { (id, from) -> NotifyCatchUp(from, (state.catchUp[id]?.tries ?: 0) + 1) }
        val catchUp = (state.catchUp - found.followedUp - found.askAgain.keys + failedAgain)
            .filter { (id, c) -> id in rooms && c.tries <= MAX_CATCH_UP_TRIES && c.from >= floor }
        // Kept as far back as a check still asks: the next one, or one that asks a DM again from earlier.
        val since = found.at - OVERLAP_SECONDS
        val keepFrom = minOf(since, catchUp.values.minOfOrNull { it.from } ?: since)
        val notified = (state.notified + found.items.associate { it.id to it.createdAt })
            .filterValues { it >= keepFrom }
            .newest(MAX_NOTIFIED)
        val threads = (state.threads + found.myThreads.mapValues { (root, at) -> maxOf(at, state.threads[root] ?: 0) })
            .filterValues { it > floor }
            .newest(MAX_THREADS)
        val next = state.copy(
            catchUp = catchUp,
            rooms = if (withNew.size == known.size) state.rooms else withNew,
            cursor = maxOf(state.cursor ?: 0, found.at),
            seeded = true,
            threads = threads,
            notified = notified,
            posted = posted,
        )
        return next to NotifyPlan(NotifyOutcome.CHECKED, notices, cancel)
    }

    /**
     * [items] (new, each once) as one notification per room of [rooms], each counting with them
     * the messages it counted before that are still unread ([marks]); [posted] takes them in.
     */
    private fun show(
        posted: MutableMap<String, List<NotifyPosted>>,
        items: List<NotifyItem>,
        rooms: Map<String, NotifyRoom>,
        marks: Map<String, Long>,
        names: Map<String, String>,
        floor: Long,
    ): List<RoomNotice> {
        val notices = ArrayList<RoomNotice>()
        for ((roomId, fresh) in items.filter { it.channelId in rooms }.groupBy { it.channelId }) {
            val earlier = posted[roomId].orEmpty().filter { old -> fresh.none { it.id == old.id } && UnreadRules.isUnread(old.unread, roomId, marks, floor) }
            val all = earlier + fresh.map(NotifyPosted::of)
            val latest = fresh.maxWith(NotifyRules.NEWEST_LAST)
            val threads = all.map { it.thread }.distinct()
            notices += RoomNotice(rooms.getValue(roomId), all.size, latest, names[latest.author], threads.singleOrNull())
            posted[roomId] = all.sortedBy { it.createdAt }.takeLast(MAX_POSTED_PER_ROOM)
        }
        return notices
    }

    /**
     * What of [events], messages the open app's session got as they came, notifies: picked as a
     * check picks ([NotifyRules.pick]), with the threads the checks learned and those the session
     * knows ([ownThreads]), against what either notified so far. [rooms]: the user's rooms as the
     * session loaded them; a message elsewhere is not picked, and every message in a DM is for the user.
     */
    fun pickLive(
        events: Collection<CommunityEvent>,
        me: String,
        ownThreads: Set<String>,
        rooms: List<NotifyRoom>,
        marks: Map<String, Long>,
        muted: Set<String>,
        hidden: Set<String>,
        choices: NotifyChoices = NotifyChoices(),
    ): List<NotifyItem> {
        val state = store.load()
        val ids = rooms.mapTo(HashSet()) { it.id }
        val direct = rooms.filter { it.type == ChannelType.DM.wire }.mapTo(HashSet()) { it.id }
        val floor = ReadStateBlob.floor(clock.nowSeconds())
        return NotifyRules.pick(events.filter { it.channelId in ids }, me, state.threads.keys + ownThreads, direct, marks, floor, muted, hidden, state.notified.keys, choices)
    }

    /**
     * Shows [items] ([pickLive]) now: their room's notification counts them with what it counted
     * before and is still unread ([marks]), as after a check. They count as notified, so neither a
     * check nor the session notifies them again; one that either notified meanwhile is left out.
     * The cursor stays where the last check left it, so the next check in the background still
     * asks from there, for what the session did not hear (it hears only what comes while it is
     * connected). Before any check (no cursor) notifications start with [items], as after a first
     * run: the session hears only new messages, so these are new, also when the wait for a name or
     * the sender's clock puts them a few seconds back (at most [LIVE_START_SLACK_SECONDS]).
     */
    fun live(items: List<NotifyItem>, rooms: List<NotifyRoom>, marks: Map<String, Long>, names: Map<String, String>): List<RoomNotice> {
        var notices = emptyList<RoomNotice>()
        store.update { current ->
            val now = clock.nowSeconds()
            val state = if (current.cursor == null) {
                val start = (items.minOfOrNull { it.createdAt } ?: now).coerceIn(now - LIVE_START_SLACK_SECONDS, now)
                current.copy(cursor = now, startedAt = start, catchUp = emptyMap())
            } else {
                current
            }
            val from = state.startedAt ?: Long.MIN_VALUE
            val fresh = items.filter { it.id !in state.notified && it.createdAt >= from }
            val posted = state.posted.toMutableMap()
            notices = show(posted, fresh, rooms.associateBy { it.id }, marks, names, ReadStateBlob.floor(now))
            if (notices.isEmpty()) {
                state
            } else {
                val shown = fresh.filter { item -> notices.any { it.room.id == item.channelId } }
                state.copy(posted = posted, notified = (state.notified + shown.associate { it.id to it.createdAt }).newest(MAX_NOTIFIED))
            }
        }
        return notices
    }

    /**
     * The read marks moved ([marks], the merged view): rooms whose notification counts nothing
     * unread any more. They are forgotten here; the caller takes the notifications away.
     */
    fun reconcile(marks: Map<String, Long>): Set<String> {
        var gone = emptySet<String>()
        store.update { state ->
            if (state.posted.isEmpty()) return@update state
            gone = goneFrom(state.posted, marks, ReadStateBlob.floor(clock.nowSeconds()), state.rooms?.map { it.id }?.toSet())
            if (gone.isEmpty()) state else state.copy(posted = state.posted - gone)
        }
        return gone
    }

    /** The user opened [roomId] (or a thread in it): its notification goes. */
    fun opened(roomId: String) {
        store.update { state -> if (roomId in state.posted) state.copy(posted = state.posted - roomId) else state }
    }

    /**
     * The rooms the user is in, as the app loaded them: their names title the notifications. Rooms
     * the user left lose theirs; returned, for the caller to take away. [relayKey]: the relay's own
     * key once the app knows it (null keeps the one known).
     */
    fun rememberRooms(rooms: List<NotifyRoom>, relayKey: String? = null): Set<String> {
        var gone = emptySet<String>()
        store.update { state ->
            val ids = rooms.map { it.id }.toSet()
            gone = state.posted.keys - ids
            val key = relayKey ?: state.relayKey
            if (state.rooms == rooms && gone.isEmpty() && key == state.relayKey) state
            else state.copy(rooms = rooms, posted = state.posted - gone, relayKey = key)
        }
        return gone
    }

    /** Rooms in [posted] that count nothing unread against [marks], or that are no longer the user's ([rooms], when known). */
    private fun goneFrom(posted: Map<String, List<NotifyPosted>>, marks: Map<String, Long>, floor: Long, rooms: Set<String>?): Set<String> =
        posted.filter { (room, items) ->
            (rooms != null && room !in rooms) || items.none { UnreadRules.isUnread(it.unread, room, marks, floor) }
        }.keys

    private fun Map<String, Long>.newest(limit: Int): Map<String, Long> =
        if (size <= limit) this else entries.sortedByDescending { it.value }.take(limit).associate { it.key to it.value }

    companion object {
        /**
         * Each check asks this far before the last one: a message may reach the relay after its
         * `created_at` (a sender's clock, "send again" with the same signed event), and the relay
         * takes `created_at` up to 900 s in the past. What was notified in the overlap is not
         * notified again: the notified ids are kept for the same window. Never before
         * [NotifyState.startedAt].
         */
        const val OVERLAP_SECONDS = 900L

        /**
         * How far back the first messages the open app's session shows may start notifications
         * ([live], before any check): it hears only new messages, so one that arrives now is new,
         * even when its `created_at` is a little older.
         */
        const val LIVE_START_SLACK_SECONDS = 60L

        /** How often a check asks again for the messages of a DM it could not read, after the first try. */
        const val MAX_CATCH_UP_TRIES = 3
        private const val MAX_NOTIFIED = 2_000
        private const val MAX_THREADS = 500
        private const val MAX_POSTED_PER_ROOM = 100
    }
}
