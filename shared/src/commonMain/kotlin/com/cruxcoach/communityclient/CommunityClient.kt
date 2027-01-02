package com.cruxcoach.communityclient

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.ContinuationInterceptor

/** The room list as the screen shows it. */
data class RoomsState(
    val rooms: List<RoomListItem> = emptyList(),
    val loading: Boolean = true,
    val error: String? = null,
    /** Unix seconds from start to the first loaded list, for the report. */
    val firstListAfterSeconds: Double? = null,
    /** Everyone in the rooms and DMs the user is in, from the relay's member lists, without the user: whom a DM can go to. */
    val people: Set<String> = emptySet(),
)

/**
 * The community client: one session with one community, the room list and the
 * views of single rooms. Nothing connects before [start].
 */
class CommunityClient(
    val endpoint: CommunityEndpoint,
    socketFactory: CommunitySocketFactory,
    http: CommunityHttp,
    private val signer: CommunitySigner,
    verifier: EventVerifier,
    private val clock: UnixClock,
    private val scope: CoroutineScope,
    /** Monotonic milliseconds, for timing the first room list. */
    private val elapsedMillis: () -> Long = { clock.nowSeconds() * 1000 },
    /** Steps to the first room list, with milliseconds since [start] (diagnostics only). */
    private val onTiming: (step: String, millis: Long) -> Unit = { _, _ -> },
    /** Encrypts the read state to the user's own key; without it, read state stays on this device. */
    cipher: SelfCipher? = null,
    readStore: ReadStateStore = MemoryReadStateStore(),
    /** Checks NIP-OA owner signatures; without it no profile counts as an agent's. */
    ownerSignatures: SchnorrVerifier? = null,
    /** Puts attached pictures and files on the community's media server; without it messages go without them. */
    uploader: MediaUploader? = null,
    /** Keeps the last room list, profiles and messages between runs ([CommunityCache]); null keeps nothing. */
    private val cache: CommunityCache? = null,
    /** Where HTTP answers are read and their signatures checked ([CommunityApi]); by default [scope]'s dispatcher. */
    work: CoroutineDispatcher = scope.coroutineContext[ContinuationInterceptor] as? CoroutineDispatcher ?: Dispatchers.Default,
) {
    val session = CommunitySession(endpoint, socketFactory, signer, verifier, clock, scope)
    private val owners = OwnerAttestations(ownerSignatures, verifier)
    val api = CommunityApi(endpoint, http, signer, verifier, clock, work)

    /** How far the user has read in each room, synced across their devices. */
    val readState = ReadStateSync(session, signer.pubkey, cipher, readStore, clock, scope)

    // Room id → unread message id → the message. Ids keep counting idempotent (a recount and the
    // live subscription can both deliver a message), and each read mark clears exactly the
    // messages it covers.
    private val unreadIds = MutableStateFlow<Map<String, Map<String, UnreadRules.Item>>>(emptyMap())

    // Messages deleted while the app watched, newest last: a recount that started before the
    // deletion must not count them again.
    private val liveDeleted = MutableStateFlow<Set<String>>(emptySet())

    // One recount at a time (Ready, a pull to refresh and membership notices can each ask for one),
    // and the HTTP requests of a recount share these permits. Requests are counted: a recount that
    // began after a request covers it, so requests made while one runs cause one more, not one each.
    // Membership notices the relay replays after a reconnect are merged before they ask (conflate).
    private val recountLock = Mutex()
    private val unreadGate = Semaphore(UNREAD_PARALLEL_QUERIES)
    private val recountsAsked = MutableStateFlow(0L)
    private var recountedUpTo = 0L // under recountLock

    /** Threads the user started or answered: replies there count as unread ([UnreadRules]). */
    private val myThreads = MutableStateFlow<Set<String>>(emptySet())

    /** The same threads, for the thread screen's bell: there the user follows without having asked to. */
    val ownThreads: StateFlow<Set<String>> = myThreads.asStateFlow()

    /** People the user hid on this device; their messages do not count ([setHiddenAuthors]). */
    private val hiddenAuthors = MutableStateFlow<Set<String>>(emptySet())

    /** Threads the user follows without having written there; replies count as in the user's own ([setThreadChoices]). */
    private val followedThreads = MutableStateFlow<Set<String>>(emptySet())

    /** Threads the user keeps quiet on this device; their replies do not count ([setThreadChoices]). */
    private val quietThreads = MutableStateFlow<Set<String>>(emptySet())

    /** Which DMs the user hid: the relay's snapshot (kind:30622) and what this device did since. */
    private val dmHides = MutableStateFlow(DmHides())

    /** DM id → whether the user wrote there; a DM not looked up yet is missing. */
    private val dmWrote = MutableStateFlow<Map<String, Boolean>>(emptyMap())

    /** DMs this client is opening again everywhere after someone wrote ([resurface]): one try loop each. */
    private val resurfacing = MutableStateFlow<Map<String, Job>>(emptyMap())

    /**
     * Room id → unread messages by others (member rooms only), as the Buzz phone app counts
     * them: top-level messages and topics, mentions of the user, broadcasts, and replies in
     * the user's threads; never those of people the user hid. At most [UNREAD_LIMIT] per room.
     */
    val unread: StateFlow<Map<String, Long>> = combine(unreadIds, hiddenAuthors, quietThreads) { rooms, hidden, quiet ->
        rooms.mapValues { (_, items) -> UnreadRules.withoutQuiet(UnreadRules.visible(items.values, hidden), quiet).size.toLong() }
    }.stateIn(scope, SharingStarted.Eagerly, emptyMap())

    /** The same counts as [unread], each with whether an unread message names the user (the list's `@`). */
    val unreadRooms: StateFlow<Map<String, RoomUnread>> = combine(unreadIds, hiddenAuthors, quietThreads) { rooms, hidden, quiet ->
        rooms.mapValues { (_, items) -> UnreadRules.summary(UnreadRules.withoutQuiet(UnreadRules.visible(items.values, hidden), quiet)) }
    }.stateIn(scope, SharingStarted.Eagerly, emptyMap())

    /**
     * The people the user hid on this device ("Hide person"): their messages leave [unread] and
     * [unreadRooms] at once, and come back when they are shown again. Kept by the app, per key and host.
     */
    fun setHiddenAuthors(pubkeys: Set<String>) {
        hiddenAuthors.value = pubkeys
    }

    /**
     * The threads and forum topics the user chose on this device: in a [followed] one, replies
     * that come from now on count as unread like those in the user's own threads; a [quiet] one
     * leaves [unread] and [unreadRooms] at once, except for a reply that names the user or also
     * shows in the room. A thread of others that is no longer followed takes the replies counted
     * for it along. Kept by the app, per key and host.
     */
    fun setThreadChoices(followed: Set<String>, quiet: Set<String>) {
        val left = followedThreads.value - followed - myThreads.value
        followedThreads.value = followed
        quietThreads.value = quiet
        // Counted only because the thread was followed: not the user's own, not naming the user.
        if (left.isNotEmpty()) {
            unreadIds.update { all -> all.mapValues { (_, items) -> items.filterValues { it.rootId == null || it.rootId !in left || it.mentionsMe } } }
        }
    }

    val me: String get() = signer.pubkey

    /**
     * Own room messages from send until the room shows them; they outlive room screens. Those that
     * failed for want of a connection go again by themselves on the next one.
     */
    val outbox = RoomOutbox(scope, signer::sign, { session.publishSigned(it) }, clock, uploader) {
        session.signIns.takeIf { session.state.value == SessionState.Ready }
    }

    /**
     * Replies thread views loaded, per room, by id: when one of them is deleted, the room takes
     * it off its head's reply count, also where the relay's summary counted it.
     */
    private val loadedReplies = MutableStateFlow<Map<String, Map<String, KnownReply>>>(emptyMap())

    private fun rememberReplies(channelId: String, replies: List<CommunityMessage>) {
        val known = loadedReplies.value[channelId].orEmpty()
        val new = replies.mapNotNull { reply -> reply.thread?.takeIf { reply.id !in known }?.let { reply.id to KnownReply(it.rootId, it.parentId, reply.createdAt) } }
        if (new.isEmpty()) return
        loadedReplies.update { all ->
            val room = LinkedHashMap(all[channelId].orEmpty())
            new.forEach { (id, reply) -> room[id] = reply }
            // The oldest go first past the cap.
            room.keys.take(maxOf(0, room.size - MAX_LOADED_REPLIES)).forEach(room::remove)
            all + (channelId to room)
        }
    }

    private val _rooms = MutableStateFlow(RoomsState())
    val rooms: StateFlow<RoomsState> = _rooms.asStateFlow()

    private val dmPreviews = DmPreviews(endpoint)

    /**
     * DM id → its newest message as far as known, for the room list's line and order: from the
     * cache (set before the cached room list shows), then live, from an open DM and from one
     * lookup per sign-in ([lookUpDmPreviews]).
     */
    val dmLastMessages: StateFlow<Map<String, DmPreview>> = dmPreviews.previews

    /** What [showCached] took from the cache: written back only when it changes ([saveDmPreviews]). */
    private var cachedPreviews: Map<String, DmPreview> = emptyMap()

    /** The sign-in the lookup of DMs' newest messages counts for, and the DMs asked about since. */
    private val previewsAsked = MutableStateFlow(-1 to emptySet<String>())

    private val _profiles = MutableStateFlow<Map<String, CommunityProfile>>(emptyMap())

    /** Profiles fetched so far, by pubkey. Ask for more with [requestProfiles]. */
    val profiles: StateFlow<Map<String, CommunityProfile>> = _profiles.asStateFlow()

    /** The relay's own key once NIP-11 named it. Nothing relay-signed is trusted before. */
    private val relayKey = MutableStateFlow<String?>(null)

    /** The relay's own key (NIP-11 `self`) once known: the notification check trusts its notices by it. */
    val relayPubkey: StateFlow<String?> = relayKey.asStateFlow()

    private val live = MutableSharedFlow<CommunityEvent>(extraBufferCapacity = LIVE_BUFFER, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /**
     * Messages in the user's rooms as the live subscription brings them, the user's own too, for
     * the notifications while the app is open ([NotifyRules]). Only while collected: nothing is
     * kept for a later collector.
     */
    val liveMessages: SharedFlow<CommunityEvent> = live.asSharedFlow()

    private var watcher: Job? = null
    private var startedAt: Long = 0
    private val roomsLock = Mutex()
    private val profilesLock = Mutex()
    private val requestedProfiles = HashSet<String>()

    /** Keys the relay answered without a profile, as long as this client runs: nobody waits for their names again. */
    private val withoutProfile = MutableStateFlow<Set<String>>(emptySet())

    /** Search: messages on the relay (offline: in the cache), rooms in the list, people ([CommunitySearch]). */
    val search: CommunitySearch = CommunitySearch(
        find = { api.query(listOf(it)) },
        changes = { session.query(listOf(it), timeoutMs = CommunitySearch.CHANGES_TIMEOUT_MS) },
        findPeople = { query, limit -> api.searchProfiles(query, limit) },
        cache = cache,
        roomList = { _rooms.value.rooms },
        hidden = { hiddenAuthors.value },
        profiles = { _profiles.value },
        profileOf = { CommunityProfile.fromEvent(it, owners) },
        me = signer.pubkey,
    )

    fun start() {
        if (watcher != null) return
        startedAt = elapsedMillis()
        watcher = scope.launch {
            // The room list and names seen last first, before anything is on the network.
            launch {
                showCached()
                cache?.let { c -> saveDmPreviews(c) }
            }
            cache?.let { c -> launch { writeCache(c) } }
            // The relay key comes over HTTP while the socket signs in; relay-only kinds wait for it.
            launch {
                val key = fetchRelayKey()
                session.relayPubkey = key
                relayKey.value = key
                timing("relay_info")
            }
            session.start()
            // Each sign-in: what failed for want of a connection goes out by itself.
            launch { session.state.collect { if (it == SessionState.Ready) outbox.reconnected() } }
            launch {
                combine(session.state, relayKey) { state, key -> state == SessionState.Ready && key != null }
                    .distinctUntilChanged()
                    .collect { ready ->
                        if (ready) {
                            timing("signed_in")
                            refreshRooms()
                        }
                    }
            }
            launch {
                awaitReady()
                // The relay sends the stored notices again after every sign-in: while one reload
                // runs, the ones that come in meanwhile cause a single further reload.
                // A new snapshot of the hidden DMs (another device hid one) loads the list again too.
                val now = clock.nowSeconds()
                session.follow(listOf(CommunityFilters.myMembershipNotices(me, now), CommunityFilters.dmVisibility(me, now)))
                    .filter { it is SubscriptionItem.Event }
                    // Each snapshot in the order it came, before the reloads are merged: one shown and
                    // hidden again meanwhile must not look like one listed all along.
                    .onEach { item ->
                        val event = (item as SubscriptionItem.Event).event
                        if (event.kind == CommunityKinds.DM_VISIBILITY) {
                            dmHides.update { it.withSnapshot(DirectMessages.visibilityOf(listOf(event), relayKey.value, me), session.signIns) }
                        }
                    }
                    .conflate()
                    .collect { refreshRooms() }
            }
            launch {
                awaitReady()
                readState.follow()
            }
            // DMs hidden, shown again, or found to be a stranger's: the list's marks follow.
            launch {
                combine(dmHides, dmWrote, relayKey) { _, _, _ -> }.collect { _rooms.update { it.copy(rooms = withDmFlags(it.rooms)) } }
            }
            // Someone wrote in a hidden DM after it was hidden: it shows again (the relay does not do that itself).
            launch {
                combine(unreadIds, hiddenAuthors, dmHides) { all, hidden, hides ->
                    hides.written(all.mapValues { (_, items) -> UnreadRules.visible(items.values, hidden) })
                }.collect { written -> written.forEach { (id, at) -> resurface(id, at) } }
            }
            // Marks from here or another device clear the messages they read.
            launch {
                readState.readAt.collect { marks -> unreadIds.update { all -> all.readAgainst(marks) } }
            }
            // New messages in my rooms count up live, wherever the user is in the app.
            launch {
                awaitReady()
                _rooms.map { s -> s.rooms.filter { it.isMember }.map { it.channel.id }.toSet() }
                    .distinctUntilChanged()
                    .collectLatest { mine ->
                        if (mine.isEmpty()) return@collectLatest
                        session.follow(listOf(UnreadRecount.liveFilter(mine, clock.nowSeconds()))).collect { item ->
                            val event = (item as? SubscriptionItem.Event)?.event ?: return@collect
                            dmPreviews.live(event, hiddenAuthors.value, ::isDm)
                            if (event.kind == CommunityKinds.DELETION || event.kind == CommunityKinds.GROUP_DELETE_EVENT) {
                                // A deleted message no longer counts (the relay checked who may delete it).
                                val gone = event.tagValues("e").toSet()
                                liveDeleted.update { (it + gone).let { all -> if (all.size <= MAX_LIVE_DELETED) all else all.drop(all.size - MAX_LIVE_DELETED).toSet() } }
                                unreadIds.update { all -> all.mapValues { (_, items) -> items - gone } }
                                return@collect
                            }
                            val room = event.channelId?.takeIf { it in mine } ?: return@collect
                            if (event.pubkey == me && room in dmWrote.value) dmWrote.update { it + (room to true) }
                            myThreads.update { it + UnreadRules.threadsOf(listOf(event), me) }
                            // Also what does not count here: a DM reply in a thread of others still notifies.
                            live.tryEmit(event)
                            val unreadItem = UnreadRules.item(event, me, myThreads.value + followedThreads.value) ?: return@collect
                            unreadIds.update { all ->
                                if (!UnreadRules.isUnread(unreadItem, room, readState.readAt.value, ReadStateBlob.floor(clock.nowSeconds()))) all
                                else all + (room to (all[room].orEmpty() + (unreadItem.id to unreadItem)).newest())
                            }
                        }
                    }
            }
        }
    }

    /**
     * "Mark all read": every room the user is in is read up to its newest unread message
     * ([UnreadRules.markAllTargets]), so the marks other devices and the Buzz apps get are message
     * times, not this device's clock. Messages dated after now stay unread. Returns the rooms marked.
     */
    fun markAllRead(): List<String> {
        val members = _rooms.value.rooms.filter { it.isMember }.mapTo(HashSet()) { it.channel.id }
        val unread = unreadIds.value.filterKeys { it in members }.mapValues { (_, items) -> items.values }
        val targets = UnreadRules.markAllTargets(unread, clock.nowSeconds())
        targets.forEach { (room, at) -> markRead(room, at) }
        return targets.keys.toList()
    }

    /**
     * The user caught up with [channelId]'s timeline up to [at], the newest top-level message (in
     * a forum: topic or comment) on screen. Moves the room mark only (NIP-RS write discipline, Buzz
     * frontier-only profile). Like in the Buzz apps it also reads thread replies older than [at];
     * newer replies stay unread until their thread is read. Never past now: one message dated ahead
     * must not mark the next minutes read on every device.
     */
    fun markRead(channelId: String, at: Long) = markUpTo(channelId, at)

    /** The user read a thread's replies up to [at]: moves `thread:<root>` only. */
    fun markThreadRead(rootId: String, at: Long) = markUpTo(ReadStateBlob.threadKey(rootId), at)

    /** Marks wanted ahead of this phone's clock, by key, and the job that writes each once the clock got there. */
    private val laterMarks = MutableStateFlow<Map<String, Long>>(emptyMap())
    private val laterJobs = MutableStateFlow<Map<String, Job>>(emptyMap())

    /**
     * Marks [key] up to [at], never past now. A message dated a little ahead of this phone's clock
     * (the sender's clock runs ahead) is marked as far as now at once and the rest once the clock
     * got there, on the client's scope, so it also happens after the screen is gone. One waiting
     * job per key; a later [at] replaces it. It waits at most [LATER_MARK_MAX_SECONDS], the
     * relay's clock tolerance.
     */
    private fun markUpTo(key: String, at: Long) {
        val now = clock.nowSeconds()
        mark(key, minOf(at, now))
        if (at <= now) return
        var later = false
        laterMarks.update { wanted -> later = (wanted[key] ?: Long.MIN_VALUE) < at; if (later) wanted + (key to at) else wanted }
        if (!later) return
        val job = scope.launch {
            delay(minOf(at - now + 1, LATER_MARK_MAX_SECONDS) * 1000)
            if (laterMarks.value[key] != at) return@launch
            laterMarks.update { if (it[key] == at) it - key else it }
            mark(key, minOf(at, clock.nowSeconds()))
        }
        laterJobs.getAndUpdate { it + (key to job) }[key]?.cancel()
        job.invokeOnCompletion { laterJobs.update { jobs -> if (jobs[key] === job) jobs - key else jobs } }
    }

    private fun mark(key: String, at: Long) {
        readState.markRead(listOf(key), at)
        // Cleared at once, not only when the stored marks catch up.
        val now = readState.readAt.value
        val next = now + (key to maxOf(at, now[key] ?: -1))
        unreadIds.update { all -> all.readAgainst(next) }
    }

    /**
     * Loads, per member room, the messages by others since its room mark (a room never read
     * looks back to the 30-day retention floor), and which threads the user is in.
     * Over HTTP like the Buzz phone app's batch: a large answer on the socket could fill the
     * relay's send buffer for this connection and hold up the live events. One recount runs at
     * a time, and requests that came while one ran share the next. At most
     * [UNREAD_PARALLEL_QUERIES] requests run at once; the answers for a group of rooms become
     * small items before its permit goes back, so at most that many groups' answers are held. A
     * room whose messages could not be loaded keeps the count it had.
     */
    suspend fun refreshUnread() {
        val asked = recountsAsked.updateAndGet { it + 1 }
        recountLock.withLock {
            // A recount that began after this request already ran, and covered it.
            if (recountedUpTo >= asked) return
            val upTo = recountsAsked.value
            recount()
            recountedUpTo = upTo
        }
    }

    private suspend fun recount() {
        val rooms = _rooms.value.rooms.filter { it.isMember }
        if (rooms.isEmpty()) return
        val startedAt = clock.nowSeconds()
        val floor = ReadStateBlob.floor(startedAt)
        val roomIds = rooms.map { it.channel.id }
        val types = rooms.associate { it.channel.id to it.channel.type }
        fun filter(room: String, limit: Int): RelayFilter {
            // Only the room mark reads everything older; the narrower marks are checked per message.
            val since = maxOf(floor, (readState.readAt.value[room] ?: floor) + 1)
            return RelayFilter(kinds = unreadKinds(types.getValue(room)), tags = mapOf('h' to listOf(room)), since = since, limit = limit)
        }
        val found = coroutineScope {
            // The user's own messages tell which threads they are in; threads stay inside one room.
            // Started undispatched, it holds its permit before the rooms ask, so they, waiting for
            // it while holding theirs, can never take all permits.
            val mine = async(start = CoroutineStart.UNDISPATCHED) {
                val events = unreadGate.withPermit {
                    unreadQuery(listOf(RelayFilter(kinds = UnreadRules.KINDS, authors = listOf(me), tags = mapOf('h' to roomIds), since = floor, limit = UNREAD_QUERY_LIMIT)))
                }.orEmpty()
                myThreads.update { it + UnreadRules.threadsOf(events, me) }
            }
            roomIds.chunked(UNREAD_ROOMS_PER_QUERY).map { chunk ->
                async {
                    unreadGate.withPermit {
                        val perRoom = UnreadRecount.eventsByRoom(chunk, UNREAD_QUERY_LIMIT, UNREAD_SMALL_QUERY_LIMIT, ::filter, ::unreadQuery)
                        mine.await()
                        perRoom.map { (id, events) ->
                            myThreads.update { it + UnreadRules.threadsOf(events, me) }
                            val counted = myThreads.value + followedThreads.value
                            id to events.mapNotNull { UnreadRules.item(it, me, counted) }
                        }
                    }
                }
            }.awaitAll().flatten()
        }
        // Checked against the marks of now, not of when the queries left, so a room read meanwhile stays read.
        unreadIds.update { all ->
            UnreadRecount.merge(all, found, liveDeleted.value, startedAt, UNREAD_LIMIT).readAgainst(readState.readAt.value)
        }
    }

    private suspend fun unreadQuery(filters: List<RelayFilter>): List<CommunityEvent>? = try {
        api.query(filters)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private fun Map<String, Map<String, UnreadRules.Item>>.readAgainst(marks: Map<String, Long>): Map<String, Map<String, UnreadRules.Item>> {
        val floor = ReadStateBlob.floor(clock.nowSeconds())
        return mapValues { (room, items) -> items.filterValues { UnreadRules.isUnread(it, room, marks, floor) } }
    }

    private fun Map<String, UnreadRules.Item>.newest(): Map<String, UnreadRules.Item> = UnreadRecount.newest(this, UNREAD_LIMIT)

    /** The room list and profiles seen last, at once and also offline, until the relay's list comes. */
    private suspend fun showCached() {
        val profiles = cached(CacheView.PROFILES).mapNotNull { CommunityProfile.fromEvent(it, owners) }
        if (profiles.isNotEmpty()) mergeProfiles(profiles)
        val events = cached(CacheView.ROOMS)
        if (events.isEmpty()) return
        // Taken from the relay before; the relay's key is not known yet.
        dmHides.update { it.withSnapshot(DirectMessages.visibilityOf(events, null, me), signIn = null) }
        val list = withDmFlags(roomListFrom(events))
        // The DMs' newest messages before their rows: the list shows them in its first frame, in their order.
        showCachedPreviews(list)
        // The relay's list wins if it was faster, even an empty one.
        _rooms.update { if (it.firstListAfterSeconds == null) it.copy(rooms = list, people = peopleFrom(events)) else it }
    }

    /** What the cache holds for [view]; a cache that cannot be read is an empty one. */
    private suspend fun cached(view: CacheView): List<CommunityEvent> {
        val c = cache ?: return emptyList()
        return try {
            c.load(view)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
    }

    // Writes of the room list and profiles, in the order they came, off the paths that load them.
    private val cacheWrites = Channel<suspend (CommunityCache) -> Unit>(Channel.UNLIMITED)

    private fun saveToCache(write: suspend (CommunityCache) -> Unit) {
        if (cache != null) cacheWrites.trySend(write)
    }

    private suspend fun writeCache(c: CommunityCache) {
        for (write in cacheWrites) {
            try {
                write(c)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // The cache only saves time; the relay stays the source.
            }
        }
    }

    private suspend fun mergeProfiles(found: List<CommunityProfile>) = profilesLock.withLock {
        val next = _profiles.value.toMutableMap()
        found.forEach { p -> if ((next[p.pubkey]?.updatedAt ?: -1) < p.updatedAt) next[p.pubkey] = p }
        _profiles.value = next
    }

    /** Ends the client for good: the socket closes and the session's coroutine ends. */
    fun stop() {
        watcher?.cancel()
        watcher = null
        session.close()
    }

    /** Disconnects while nobody looks (the app is in the background); [resume] reconnects. */
    fun pause() = session.stop()

    fun resume() = session.start()

    /** Signed in, and the relay's key is known. */
    private suspend fun awaitReady() {
        relayKey.first { it != null }
        session.state.first { it == SessionState.Ready }
    }

    /**
     * NIP-11 `self`, retried until the relay names it. A relay without a stable key
     * cannot prove which room lists and notices are its own, so the client waits.
     * The next try comes after a wait, or as soon as the session signs in again: started
     * offline, the server is reachable once the network is back, not a minute later.
     */
    private suspend fun fetchRelayKey(): String {
        var attempt = 0
        while (true) {
            val signedIn = session.signIns
            val key = try {
                api.relayInfo().relayPubkey
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (key != null) return key
            _rooms.value = _rooms.value.copy(loading = false, error = "the community server did not name its key; trying again")
            val waitMs = RELAY_KEY_RETRY_SECONDS[minOf(attempt++, RELAY_KEY_RETRY_SECONDS.lastIndex)] * 1000
            withTimeoutOrNull(waitMs) { session.state.first { it == SessionState.Ready && session.signIns != signedIn } }
        }
    }

    /** Loads my memberships, their metadata and the open-room directory. */
    suspend fun refreshRooms() {
        awaitReady()
        roomsLock.withLock { loadRooms() }
        scope.launch { lookUpDmPreviews() }
        refreshUnread()
    }

    private suspend fun loadRooms() {
        _rooms.value = _rooms.value.copy(loading = true, error = null)
        val signIn = session.signIns
        var membershipsWhole = false
        try {
            // The open-room directory does not depend on my memberships: fetch both at once.
            val events = coroutineScope {
                val directory = async {
                    session.query(listOf(CommunityFilters.channelDirectory())).also { timing("directory") }
                }
                // The hidden-DM snapshot comes along: both are asked by the user's own `#p`.
                val memberFilter = CommunityFilters.myMemberships(me)
                val memberEvents = session.query(listOf(memberFilter, CommunityFilters.dmVisibility(me)))
                // Sure only between none and as many as asked for: a relay whose query failed may still end
                // an empty answer, and a full one may be cut off; a room missing from either is no room left.
                // Only from one connection, too: after a drop the query keeps what the old one sent and asks
                // again, and the new answer (an empty one if its query failed) ends it.
                val held = memberEvents.count { it.kind == CommunityKinds.GROUP_MEMBERS }
                membershipsWhole = held > 0 && held < (memberFilter.limit ?: Int.MAX_VALUE) && session.signIns == signIn
                timing("memberships")
                val mine = myRoomIds(memberEvents)
                val myMetas = if (mine.isEmpty()) emptyList() else session.query(listOf(CommunityFilters.channelMetadata(mine.toList())))
                timing("my_rooms")
                memberEvents + myMetas + directory.await()
            }
            // On the connection it was asked on, or (signed in again meanwhile) as after a gap.
            dmHides.update { it.withSnapshot(DirectMessages.visibilityOf(events, relayKey.value, me), session.signIns.takeIf { it == signIn }) }
            val list = withDmFlags(roomListFrom(events))
            val first = _rooms.value.firstListAfterSeconds ?: ((elapsedMillis() - startedAt) / 1000.0)
            _rooms.value = RoomsState(list, loading = false, error = null, firstListAfterSeconds = first, people = peopleFrom(events))
            scope.launch { lookUpDmWrites(list) }
            // A room the user left (or was removed from) no longer counts.
            val mine = myRoomIds(events)
            unreadIds.update { all -> all.filterKeys { it in mine } }
            val shown = list.mapTo(HashSet()) { it.channel.id }
            saveToCache { c ->
                c.replace(CacheView.ROOMS, events.distinctBy { it.id })
                c.keepRooms(shown)
                // An open room stays listed after the user left it (also on another device): what
                // is kept for the user's own rooms follows the memberships, not the list; only
                // when the relay's answer holds them all.
                if (membershipsWhole) c.keepMemberRooms(mine)
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException && e !is kotlinx.coroutines.TimeoutCancellationException) {
                // The caller left (e.g. a screen's scope); the list must not keep spinning.
                _rooms.value = _rooms.value.copy(loading = false)
                throw e
            }
            _rooms.value = _rooms.value.copy(loading = false, error = e.message ?: "loading rooms failed")
        }
    }

    /** The newest member list per room, from relay-signed kind:39002 events. */
    private fun memberLists(events: List<CommunityEvent>): Map<String, ChannelMembers> =
        events.mapNotNull { ChannelMembers.fromEvent(it) }
            .groupBy { it.channelId }
            .mapValues { (_, lists) -> lists.maxBy { it.revisionAt } }

    private fun myRoomIds(events: List<CommunityEvent>): Set<String> =
        memberLists(events).values.filter { it.contains(me) }.map { it.channelId }.toSet()

    /** The room list from member lists and room metadata, fresh or cached. */
    private fun roomListFrom(events: List<CommunityEvent>): List<RoomListItem> {
        val lists = memberLists(events)
        val mine = lists.values.filter { it.contains(me) }.map { it.channelId }.toSet()
        val roles = lists.filterKeys { it in mine }.mapValues { (_, list) -> list.roleOf(me) }
        val onlyOwner = lists.filter { (id, list) -> id in mine && list.isOnlyOwner(me) }.keys
        val metas = events.mapNotNull { CommunityChannel.fromEvent(it) }
        return buildRoomList(metas, mine, emptyMap(), roles, onlyOwner)
    }

    /** Everyone in the user's rooms and DMs as their member lists name them, without the user and the relay. */
    private fun peopleFrom(events: List<CommunityEvent>): Set<String> =
        memberLists(events).values.filter { it.contains(me) }.flatMapTo(HashSet()) { list -> list.members.map { it.pubkey } } - me - setOfNotNull(relayKey.value)

    /** [items] with each DM's hidden and stranger marks as known now. */
    private fun withDmFlags(items: List<RoomListItem>): List<RoomListItem> {
        val hides = dmHides.value
        val wrote = dmWrote.value
        val relay = relayKey.value
        return items.map { item ->
            val channel = item.channel
            if (channel.type != ChannelType.DM) return@map item
            item.copy(
                dmHidden = hides.hiddenSince(channel.id) != null,
                dmStranger = DirectMessages.isStranger(channel, me, relay, wrote[channel.id]),
            )
        }
    }

    /** Whether the user wrote in the DMs others opened, for the ones not looked up yet: one message each is enough. */
    private suspend fun lookUpDmWrites(list: List<RoomListItem>) {
        val unknown = list.filter { it.isMember && it.channel.type == ChannelType.DM && it.channel.creator != me && it.channel.id !in dmWrote.value }
            .map { it.channel.id }
        // One request per chunk the relay takes, each on its own: one that fails leaves the others known.
        for (chunk in unknown.chunked(MAX_FILTERS_PER_REQ)) {
            val events = try {
                session.query(chunk.map { CommunityFilters.ownMessage(it, me) }, DM_LOOKUP_TIMEOUT_MS)
            } catch (e: CommunityException) {
                // Not known this time; the next list asks again.
                continue
            }
            val wrote = events.filter { it.pubkey == me }.mapNotNullTo(HashSet()) { it.channelId }
            dmWrote.update { known -> known + chunk.associateWith { it in wrote } }
        }
    }

    private fun isDm(id: String): Boolean = _rooms.value.rooms.any { it.channel.id == id && it.channel.type == ChannelType.DM }

    /** The newest messages of the DMs in [list] the cache holds: each DM's own entry, else what its view kept. */
    private suspend fun showCachedPreviews(list: List<RoomListItem>) {
        val c = cache ?: return
        val dms = list.filter { it.isMember && it.channel.type == ChannelType.DM }.map { it.channel.id }
        if (dms.isEmpty()) return
        val views = dms.flatMap { listOf(CacheView.dmLast(it), CacheView.stream(it)) }
        val held = try {
            c.newest(views, CACHED_PREVIEW_EVENTS)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            return
        }
        // A DM's own entry wins: its timeline view keeps what it held when the DM was last open, a
        // message deleted since included, which the entry may have been corrected for.
        val events = dms.associateWith { dm -> held[CacheView.dmLast(dm).key].orEmpty().ifEmpty { held[CacheView.stream(dm).key].orEmpty() } }
        dmPreviews.seed(events, hiddenAuthors.value)
        cachedPreviews = dmPreviews.previews.value
    }

    /** Each DM's newest message, once it changed, into its own view of the cache; one gone takes its view along. */
    private suspend fun saveDmPreviews(c: CommunityCache) {
        var saved = cachedPreviews
        dmPreviews.previews.collect { now ->
            for (dm in now.keys + saved.keys) {
                val events = now[dm]?.events.orEmpty()
                if (events != saved[dm]?.events.orEmpty()) saveToCache { it.replace(CacheView.dmLast(dm), events) }
            }
            saved = now
        }
    }

    /**
     * The newest message of up to [MAX_FILTERS_PER_REQ] DMs not asked about since the session
     * signed in, in one request (`limit` 1 each): DMs with unread messages first, then those
     * written in last. From then on the live subscription keeps them current.
     */
    private suspend fun lookUpDmPreviews() {
        val signIn = session.signIns
        val dms = _rooms.value.rooms.filter { it.isMember && it.channel.type == ChannelType.DM && !it.dmHidden }.map { it.channel.id }
        val unread = unreadIds.value
        val known = dmPreviews.previews.value
        var ask = emptyList<String>()
        previewsAsked.update { (at, asked) ->
            val before = if (at == signIn) asked else emptySet()
            ask = dms.filter { it !in before }
                .sortedWith(compareByDescending<String> { unread[it].orEmpty().isNotEmpty() }.thenByDescending { known[it]?.createdAt ?: 0L })
                .take(MAX_FILTERS_PER_REQ)
            signIn to (before + ask)
        }
        if (ask.isEmpty()) return
        val askedAt = clock.nowSeconds()
        fun askAgain() = previewsAsked.update { (at, asked) -> at to (if (at == signIn) asked - ask.toSet() else asked) }
        val events = try {
            session.query(ask.map { CommunityFilters.newestMessage(it) }, DM_LOOKUP_TIMEOUT_MS)
        } catch (e: CommunityException) {
            // Asked again with the next list.
            askAgain()
            return
        }
        // No message at all is how a failed query ends too: asked again with the next list.
        if (!dmPreviews.answered(ask, events, askedAt, hiddenAuthors.value)) askAgain()
    }

    /**
     * Opens the DM with [others] (1 to 8 people), or the one the user already has with them
     * (kind:41010); one the user had hidden shows again. Returns with the relay's answer and the
     * DM's id; the list follows in the background.
     */
    suspend fun openDm(others: Collection<String>): DmOpened {
        val keys = others.filter { it != me }.distinct()
        val result = session.publish(DirectMessages.openRequest(keys, clock.nowSeconds()))
        return opened(result, keys.toSet() + me)
    }

    /**
     * Everyone of the DM [channelId] and [pubkeys] (kind:41011): the relay opens the DM of all of
     * them, a new one, and names it; [channelId] stays as it was.
     */
    suspend fun addToDm(channelId: String, pubkeys: Collection<String>): DmOpened {
        val before = _rooms.value.rooms.firstOrNull { it.channel.id == channelId }?.channel?.participants.orEmpty()
        val result = session.publish(DirectMessages.addRequest(channelId, pubkeys.filter { it != me }, clock.nowSeconds()))
        return opened(result, before.toSet() + pubkeys + me)
    }

    private suspend fun opened(result: PublishResult, people: Set<String>): DmOpened {
        if (!result.accepted) return DmOpened(result, null, null)
        val response = DirectMessages.responseOf(result.message)
        val id = response?.channelId
        if (id == null) {
            // Sent twice (`duplicate:`), so no id in the answer: the list has the DM of these people.
            withTimeoutOrNull(READY_TIMEOUT_MS) { refreshRooms() }
            return DmOpened(result, DirectMessages.find(_rooms.value.rooms, people), null)
        }
        dmHides.update { it.show(id, clock.nowSeconds()) }
        if (response.created != true && !isMemberDm(id)) {
            // Found, not made, and not in the list: the relay finds a DM by everyone it started with,
            // also one the user left or was removed from, and does not add them back. No use to go there.
            withTimeoutOrNull(READY_TIMEOUT_MS) { refreshRooms() }
            if (!isMemberDm(id)) return DmOpened(result, null, response.created)
            return DmOpened(result, id, response.created)
        }
        scope.launch { refreshRooms() }
        return DmOpened(result, id, response.created)
    }

    private fun isMemberDm(id: String): Boolean =
        _rooms.value.rooms.any { it.channel.id == id && it.isMember && it.channel.type == ChannelType.DM }

    /**
     * Hides the DM [channelId] for the user (kind:41012) until someone writes in it again; the
     * membership stays. What is unread there now does not bring it back.
     */
    suspend fun hideDm(channelId: String): PublishResult {
        // A try to open it again everywhere would undo this hide.
        resurfacing.value[channelId]?.cancel()
        val result = session.publish(DirectMessages.hideRequest(channelId, clock.nowSeconds()))
        if (result.accepted) {
            val newest = unreadIds.value[channelId]?.values?.maxOfOrNull { it.createdAt } ?: 0
            dmHides.update { it.hide(channelId, maxOf(clock.nowSeconds(), newest)) }
            scope.launch { refreshRooms() }
        }
        return result
    }

    /**
     * Someone wrote in the hidden DM [id] (newest at [at]): it shows here at once, and, while it has
     * everyone it started with, everywhere (kind:41010 to its others, as the Buzz phone app does).
     * A try that fails is made again a little later, while the relay still lists the DM hidden.
     */
    private fun resurface(id: String, at: Long) {
        dmHides.update { it.show(id, at) }
        val channel = _rooms.value.rooms.firstOrNull { it.channel.id == id }?.channel ?: return
        if (!DirectMessages.canReopen(channel, me)) return
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                for ((n, wait) in RESURFACE_WAITS_MS.withIndex()) {
                    delay(wait)
                    // Again only while the relay still lists it and it still shows here: never over a new hide.
                    if (n > 0 && dmHides.value.let { !it.listed(id) || it.hiddenSince(id) != null }) return@launch
                    val result = try {
                        session.publish(DirectMessages.openRequest(DirectMessages.others(channel, me), clock.nowSeconds()))
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        null
                    }
                    if (result?.accepted == true) {
                        refreshRooms()
                        return@launch
                    }
                }
            } finally {
                val self = coroutineContext[Job]
                resurfacing.update { if (it[id] === self) it - id else it }
            }
        }
        var mine = false
        resurfacing.update { loops -> if (loops[id]?.isCompleted == false) loops.also { mine = false } else (loops + (id to job)).also { mine = true } }
        if (mine) job.start() else job.cancel()
    }

    /** Reports a step until the first room list is there. */
    private fun timing(step: String) {
        if (_rooms.value.firstListAfterSeconds == null) onTiming(step, elapsedMillis() - startedAt)
    }

    /** Fetches the kind:0 profiles of [pubkeys] not asked for yet. */
    fun requestProfiles(pubkeys: Collection<String>) {
        scope.launch {
            val missing = profilesLock.withLock {
                pubkeys.filter { it.isHex(64) && requestedProfiles.add(it) }
            }
            if (missing.isEmpty()) return@launch
            session.state.first { it == SessionState.Ready }
            missing.chunked(100).forEach { chunk ->
                val events = runCatching { session.query(listOf(CommunityFilters.profiles(chunk))) }
                    .getOrElse {
                        profilesLock.withLock { requestedProfiles.removeAll(chunk.toSet()) }
                        return@forEach
                    }
                val shown = events.filter { it.kind == CommunityKinds.PROFILE }
                saveToCache { it.add(CacheView.PROFILES, shown, CachePolicy.MAX_PROFILES) }
                val found = shown.mapNotNull { CommunityProfile.fromEvent(it, owners) }
                mergeProfiles(found)
                val named = found.mapTo(HashSet()) { it.pubkey }
                val nameless = chunk.filter { it !in named }
                if (nameless.isNotEmpty()) withoutProfile.update { it + nameless }
            }
        }
    }

    /**
     * The profiles of those of [pubkeys] that have one, asked for if need be ([requestProfiles]).
     * Waits at most [timeoutMs], and only while a query for one of them is still open: a key the
     * relay answered without a profile is not waited for again.
     */
    suspend fun awaitProfiles(pubkeys: Set<String>, timeoutMs: Long): Map<String, CommunityProfile> {
        val open = pubkeys.filter { it.isHex(64) && it !in _profiles.value && it !in withoutProfile.value }
        if (open.isNotEmpty()) {
            requestProfiles(open)
            withTimeoutOrNull(timeoutMs) {
                combine(_profiles, withoutProfile) { known, without -> open.all { it in known || it in without } }.first { it }
            }
        }
        val known = _profiles.value
        return pubkeys.mapNotNull { key -> known[key]?.let { key to it } }.toMap()
    }

    /**
     * Sets the user's display name on this community. Reads the newest profile first, so
     * the other fields (picture, about, set in a Buzz app) and tags stay as they are. With
     * no profile here yet, it starts from [firstBase], the user's public profile.
     */
    suspend fun setDisplayName(displayName: String, firstBase: suspend () -> ProfileBase? = { null }): PublishResult {
        withTimeoutOrNull(READY_TIMEOUT_MS) { awaitReady() } ?: throw CommunityException("offline: not connected to the community")
        val current = ownNewestProfile(session.query(listOf(CommunityFilters.profiles(listOf(me)))), me)
        val base = current?.let(ProfileBase::of) ?: firstBase()
        val result = session.publish(CommunityEventTemplates.displayName(base, displayName, clock.nowSeconds()))
        if (result.accepted) {
            saveToCache { it.add(CacheView.PROFILES, listOf(result.event), CachePolicy.MAX_PROFILES) }
            CommunityProfile.fromEvent(result.event, owners)?.let { profile ->
                profilesLock.withLock { _profiles.value = _profiles.value + (me to profile) }
            }
        }
        return result
    }

    /**
     * Joins an open room (kind:9021). Returns with the relay's answer; the list follows in the
     * background (so does the relay's membership notice).
     */
    suspend fun joinRoom(channelId: String): PublishResult {
        val result = session.publish(CommunityEventTemplates.joinRequest(channelId, clock.nowSeconds()))
        if (result.accepted) scope.launch { refreshRooms() }
        return result
    }

    /**
     * Leaves a room (kind:9022). The relay removes the membership (a room's only owner cannot
     * leave, see [RoomListItem.onlyOwner]). Returns with the relay's answer; the list follows in
     * the background: an open room moves to the rooms the user may join.
     */
    suspend fun leaveRoom(channelId: String): PublishResult {
        val result = session.publish(CommunityEventTemplates.leaveRequest(channelId, clock.nowSeconds()))
        if (result.accepted) scope.launch { refreshRooms() }
        return result
    }

    /** Offline: tries to connect now instead of waiting for the next retry. */
    fun retryNow() = session.retryNow()

    /** Sends a message, or a thread reply when [replyTo] is set. */
    suspend fun sendMessage(channelId: String, text: String, replyTo: ThreadRef? = null, mentions: List<String> = emptyList()): PublishResult =
        session.publish(CommunityEventTemplates.streamMessage(channelId, text, clock.nowSeconds(), replyTo, mentions))

    /**
     * Reacts to a message with [emoji]. A second tap before the first reaction came back
     * finds it already there; the relay answers `duplicate:`, which is no failure.
     */
    suspend fun react(messageId: String, emoji: String): PublishResult =
        session.publish(CommunityEventTemplates.reaction(messageId, emoji, clock.nowSeconds()))
            .let { if (!it.accepted && it.message.startsWith("duplicate:")) it.copy(accepted = true) else it }

    /** Takes back your reaction [reactionId]. */
    suspend fun removeReaction(reactionId: String): PublishResult =
        session.publish(CommunityEventTemplates.removeReaction(reactionId, clock.nowSeconds()))

    /** Replaces the text of your own message; [mentions] are the members it names, [broadcast] keeps that mark. */
    suspend fun editMessage(
        channelId: String,
        messageId: String,
        text: String,
        mentions: List<String> = emptyList(),
        broadcast: Boolean = false,
        carried: List<List<String>> = emptyList(),
    ): PublishResult =
        session.publish(CommunityEventTemplates.edit(channelId, messageId, text, clock.nowSeconds(), mentions, broadcast, carried))

    /** Deletes your own message. */
    suspend fun deleteMessage(channelId: String, messageId: String): PublishResult =
        session.publish(CommunityEventTemplates.deleteOwn(channelId, messageId, clock.nowSeconds()))

    /** Removes someone's message as a room admin. */
    suspend fun removeMessage(channelId: String, messageId: String): PublishResult =
        session.publish(CommunityEventTemplates.removeMessage(channelId, messageId, clock.nowSeconds()))

    /** Reports a message or a person to the community's moderators. */
    suspend fun report(target: ReportTarget, type: ReportType, reason: String): PublishResult =
        session.publish(CommunityEventTemplates.report(target, type, reason, clock.nowSeconds()))

    suspend fun createForumPost(channelId: String, text: String, mentions: List<String> = emptyList()): PublishResult =
        session.publish(CommunityEventTemplates.forumPost(channelId, text, clock.nowSeconds(), mentions))

    suspend fun commentOnForumPost(channelId: String, postId: String, text: String, mentions: List<String> = emptyList()): PublishResult =
        session.publish(CommunityEventTemplates.forumComment(channelId, postId, text, clock.nowSeconds(), mentions))

    /**
     * The room's canvas (Markdown set by a member who can post), or null if it has none. Loaded
     * once per call like the phone app's channelCanvasProvider: kind:40100, `#h`, limit 1.
     */
    suspend fun roomCanvas(channelId: String): String? {
        awaitReady()
        return latestCanvas(session.query(listOf(CommunityFilters.canvas(channelId))), channelId)
    }

    /** The members of one room, from the relay's newest member list; empty if it has none. */
    suspend fun roomMembers(channelId: String): List<ChannelMember> {
        awaitReady()
        return session.query(listOf(CommunityFilters.channelMembers(channelId)))
            .mapNotNull { ChannelMembers.fromEvent(it) }
            .filter { it.channelId == channelId }
            .maxByOrNull { it.revisionAt }
            ?.members
            .orEmpty()
    }

    /**
     * A stream room: the newest top-level rows from the NIP-CW window, then live
     * events. Falls back to a plain REQ if the window query fails. What the user saw last shows at
     * once from the cache, also offline, as still loading; from the first network page on the relay
     * decides what is there (deleted messages and taken-back reactions go), and the cache follows.
     * A first page that fails is asked for again once the session is back after a drop, or at once
     * on [retry] (the room's "Retry"); until it comes, cached rows stay as still loading. The cache
     * is read next to the network, never before it: a cache file that is slow to open does not hold
     * the first page back, and rows it brings after that page are left out.
     */
    fun streamTimeline(
        channelId: String,
        pageSize: Int = 50,
        older: Flow<Unit> = emptyFlow(),
        retry: Flow<Unit> = emptyFlow(),
    ): Flow<StreamTimeline> = callbackFlow {
        val saver = CacheSaver(cache, CacheView.stream(channelId), scope) { CachePolicy.stream(it, clock.nowSeconds()) }
        var buffer = TimelineBuffer(channelId, topLevelOnly = true)
        var state = StreamTimeline()
        // When the relay's first page came; null while only the cache spoke.
        var answeredAt: Long? = null
        // The cache's rows show (until the first page replaces them).
        var cacheShown = false
        // The first page failed while the cache was still being read: still loading until it is.
        var failedBeforeCache = false
        fun emit(update: StreamTimeline.() -> StreamTimeline = { this }) {
            state = state.update().copy(
                messages = buffer.messages(),
                threads = buffer.threadSummaries(loadedReplies.value[channelId].orEmpty()),
                answered = answeredAt != null,
            )
            trySend(state)
            saver.changed { buffer.events() }
            // An open DM, once the relay answered: its newest message, with an edit seen here, is the
            // list's line too (asked each time: a DM opened from a notification may come before the
            // room list). Never from the cache alone, which may hold a message deleted since.
            answeredAt?.let { at -> if (isDm(channelId)) dmPreviews.viewed(channelId, buffer.events(), hiddenAuthors.value, at) }
        }
        try {
            // Started first, so an open cache still shows before the network; one still opening
            // shows only while the relay has not answered. Check and show run without a pause.
            val cacheRead = launch(start = CoroutineStart.UNDISPATCHED) {
                val saved = cached(CacheView.stream(channelId))
                if (answeredAt != null) return@launch
                if (saved.isEmpty()) {
                    // Nothing to show after all: a first page that failed meanwhile is no longer loading.
                    if (failedBeforeCache) emit { copy(loading = false) }
                    return@launch
                }
                cacheShown = true
                if (buffer.add(saved)) emit { copy(loading = true) }
            }
            awaitReady()
            // Live events until the first page, laid over it: the page replaces what the cache showed.
            val beforePage = ArrayList<CommunityEvent>()
            fun replaceWith(events: List<CommunityEvent>, summaries: List<ThreadSummary> = emptyList()) {
                buffer = TimelineBuffer(channelId, topLevelOnly = true).apply {
                    add(events)
                    addSummaries(summaries)
                    add(beforePage)
                }
                beforePage.clear()
                saver.answered()
                answeredAt = clock.nowSeconds()
            }
            val firstPage = CompletableDeferred<Unit>()
            // Live first, so nothing falls between the stored page and the live stream.
            var liveEnded: String? = null
            val live = launch {
                session.follow(listOf(CommunityFilters.streamLive(channelId, clock.nowSeconds() - 2))).collect { item ->
                    if (item is SubscriptionItem.Event) {
                        if (!firstPage.isCompleted) beforePage += item.event
                        if (buffer.add(listOf(item.event))) emit()
                    }
                    if (item is SubscriptionItem.Closed) {
                        liveEnded = item.reason
                        emit { copy(error = item.reason) }
                    }
                    // Open again: the line about its end goes, one about a page stays.
                    if (item == SubscriptionItem.Eose) liveEnded?.let { ended ->
                        liveEnded = null
                        if (state.error == ended) emit { copy(error = null) }
                    }
                }
            }
            // Where the next older window page starts; null without window paging.
            var next: WindowCursor? = null
            // Older pages one at a time, each from where the last one ended (NIP-CW cursor). Subscribed
            // before the first page, so a request right after it is not lost.
            val olderPages = launch(start = CoroutineStart.UNDISPATCHED) {
                older.collect {
                    firstPage.await()
                    val cursor = next
                    if (cursor == null || !state.hasMore || state.loadingOlder) return@collect
                    emit { copy(loadingOlder = true, olderError = null) }
                    try {
                        val page = api.channelWindow(channelId, cursor, pageSize, session.relayPubkey)
                        buffer.add(page.rows + page.aux + page.summaryEvents)
                        buffer.addSummaries(page.summaries)
                        next = page.bounds.nextCursor
                        emit { copy(loadingOlder = false, hasMore = page.bounds.hasMore && next != null, error = null, olderLoads = olderLoads + 1) }
                    } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException && e !is kotlinx.coroutines.TimeoutCancellationException) throw e
                        val reason = e.message ?: "loading older messages failed"
                        emit { copy(loadingOlder = false, error = reason, olderError = reason, olderLoads = olderLoads + 1) }
                    }
                }
            }
            // The first page, the window or else the plain history; false if neither came.
            suspend fun firstPageLoaded(): Boolean {
                try {
                    val page = api.channelWindow(channelId, null, pageSize, session.relayPubkey)
                    replaceWith(page.rows + page.aux + page.summaryEvents, page.summaries)
                    next = page.bounds.nextCursor
                    emit { copy(loading = false, hasMore = page.bounds.hasMore && next != null, error = null) }
                    return true
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException && e !is kotlinx.coroutines.TimeoutCancellationException) throw e
                }
                val history = try {
                    session.query(listOf(CommunityFilters.streamHistory(channelId)))
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException && e !is kotlinx.coroutines.TimeoutCancellationException) throw e
                    // What the cache showed stays, still as loading: no read mark moves on it. A cache
                    // still being read counts as showing until it is: it may bring rows.
                    failedBeforeCache = !cacheShown && cacheRead.isActive
                    emit { copy(loading = cacheShown || failedBeforeCache, error = e.message ?: "loading messages failed") }
                    return false
                }
                replaceWith(history)
                emit { copy(loading = false, hasMore = false, error = null) }
                return true
            }
            // Until the first page came: again once the session is back after a drop, or at once on "Retry".
            val asked = Channel<Unit>(Channel.CONFLATED)
            val retries = launch(start = CoroutineStart.UNDISPATCHED) { retry.collect { asked.trySend(Unit) } }
            while (!firstPageLoaded()) {
                merge(asked.receiveAsFlow(), flow<Unit> { session.state.first { it != SessionState.Ready }; this.emit(Unit) }).first()
                awaitReady()
                failedBeforeCache = false
                emit { copy(loading = loading || messages.isEmpty(), error = null) }
            }
            retries.cancel()
            firstPage.complete(Unit)
            awaitClose { live.cancel(); olderPages.cancel() }
        } finally {
            saver.close()
        }
    }.conflate()

    /**
     * A thread: its head and every reply, live. The head lookup runs next to the
     * reply subscription and gives up after a few seconds, so a lost head never holds
     * the replies back for long. Edits,
     * deletions and reactions of a reply tag only that reply, so they come from a
     * lookup by the replies' ids and from the room's live aux stream. The newest [pageSize]
     * events come first; earlier replies a page of [olderPageSize] at a time on [older]. The
     * replies loaded last show at once from the cache, also offline, as still loading, until the
     * relay's first page replaces them. The cache is read next to the network, never before it.
     */
    fun thread(
        channelId: String,
        rootId: String,
        older: Flow<Unit> = emptyFlow(),
        pageSize: Int = CommunityFilters.THREAD_PAGE,
        olderPageSize: Int = CommunityFilters.THREAD_OLDER_PAGE,
    ): Flow<ThreadView> = channelFlow {
        val saver = CacheSaver(cache, CacheView.thread(channelId, rootId), scope) { CachePolicy.thread(it, rootId, clock.nowSeconds()) }
        // Every view goes out under it; the relay's first one ends what the cache may show.
        val lock = Mutex()
        var relayShown = false
        try {
            launch(start = CoroutineStart.UNDISPATCHED) {
                val saved = cached(CacheView.thread(channelId, rootId))
                if (saved.isEmpty()) return@launch
                val shown = TimelineBuffer(channelId, topLevelOnly = false).apply { add(saved) }.messages()
                lock.withLock {
                    if (!relayShown) send(ThreadView(shown.firstOrNull { it.id == rootId }, shown.filter { it.id != rootId }, loading = true))
                }
            }
            awaitReady()
            threadFromRelay(channelId, rootId, older, pageSize, olderPageSize, saver, lock) { relayShown = true }
        } finally {
            saver.close()
        }
    }.conflate()

    private suspend fun ProducerScope<ThreadView>.threadFromRelay(
        channelId: String,
        rootId: String,
        older: Flow<Unit>,
        pageSize: Int,
        olderPageSize: Int,
        saver: CacheSaver,
        lock: Mutex,
        /** Told under [lock] right before the first view of the relay goes out. */
        onShown: () -> Unit,
    ) {
        val buffer = TimelineBuffer(channelId, topLevelOnly = false)
        var repliesLoaded = false
        var rootLoaded = false
        var error: String? = null
        var firstPageEvents = 0
        var firstPageDone = false
        var hasOlder = false
        // The last event the thread filter returned in the relay's order (oldest first by time, then
        // the highest id in that second), replies and the root's aux alike: the paging cursor.
        var cursor: WindowCursor? = null
        fun moveCursor(event: CommunityEvent) {
            val c = cursor
            if (c == null || event.createdAt < c.createdAt || (event.createdAt == c.createdAt && event.id > c.id)) {
                cursor = WindowCursor(event.createdAt, event.id)
            }
        }
        var loadingOlder = false
        var olderError: String? = null
        suspend fun update(change: () -> Boolean) = lock.withLock {
            // First show waits for the head too (it has its own short timeout), so it does not jump in later.
            if (change() && repliesLoaded && rootLoaded) {
                // Every row of the reply subscription tags the root, so all but the root are replies.
                val all = buffer.messages()
                rememberReplies(channelId, all.filter { it.id != rootId })
                onShown()
                send(
                    ThreadView(
                        all.firstOrNull { it.id == rootId }, all.filter { it.id != rootId },
                        loading = !rootLoaded, hasOlder = hasOlder, loadingOlder = loadingOlder, error = error, olderError = olderError,
                    ),
                )
                saver.changed { buffer.events() }
            }
        }
        // Edits, deletions and reactions of replies tag only the reply, so they come by the replies' ids.
        suspend fun auxOf(messageIds: Collection<String>) {
            val ids = messageIds.filter { it != rootId }
            if (ids.isEmpty()) return
            val aux = try {
                ids.chunked(AUX_LOOKUP_CHUNK).flatMap { session.query(listOf(CommunityFilters.auxFor(channelId, it))) }
            } catch (e: CommunityException) {
                emptyList()
            }
            update { buffer.add(aux) }
        }
        launch(start = CoroutineStart.UNDISPATCHED) {
            older.collect {
                val before = lock.withLock { if (!hasOlder || loadingOlder) null else cursor } ?: return@collect
                update { loadingOlder = true; olderError = null; true }
                val page = try {
                    session.query(listOf(CommunityFilters.thread(channelId, rootId, olderPageSize, before = before)))
                } catch (e: CommunityException) {
                    update { loadingOlder = false; error = e.message; olderError = e.message ?: "loading earlier replies failed"; true }
                    return@collect
                }
                // The composite cursor always moves, so a full page may have more behind it.
                update {
                    buffer.add(page)
                    page.forEach(::moveCursor)
                    hasOlder = page.size >= olderPageSize
                    loadingOlder = false
                    true
                }
                auxOf(page.filter { it.kind !in CommunityKinds.AUX }.map { it.id })
            }
        }
        launch {
            val event = try {
                session.query(listOf(CommunityFilters.threadRoot(channelId, rootId)), ROOT_LOOKUP_TIMEOUT_MS).firstOrNull()
            } catch (e: CommunityException) {
                null
            }
            update { rootLoaded = true; event?.let { buffer.add(listOf(it)) }; true }
        }
        launch {
            session.follow(listOf(CommunityFilters.roomAuxLive(channelId, clock.nowSeconds() - 2))).collect { item ->
                if (item is SubscriptionItem.Event) update { buffer.add(listOf(item.event)) }
            }
        }
        session.follow(listOf(CommunityFilters.thread(channelId, rootId, pageSize))).collect { item ->
            when (item) {
                is SubscriptionItem.Event -> update {
                    if (!firstPageDone) {
                        firstPageEvents++
                        moveCursor(item.event)
                    }
                    buffer.add(listOf(item.event))
                }
                SubscriptionItem.Eose -> {
                    // The relay's page replaces what the cache showed, here and in the cache.
                    saver.answered()
                    // Only the first page decides about older replies: after a reconnect the relay sends
                    // the newest page again, which says nothing about how far paging already got.
                    update {
                        repliesLoaded = true
                        error = null
                        if (!firstPageDone) hasOlder = firstPageEvents >= pageSize
                        firstPageDone = true
                        true
                    }
                    val ids = lock.withLock { buffer.messages().map { it.id } }
                    launch { auxOf(ids) }
                }
                is SubscriptionItem.Closed -> update { repliesLoaded = true; error = item.reason; firstPageEvents = 0; true }
            }
        }
    }

    /**
     * A forum room: its newest topics, newest first, with their comments, live. Older topics come
     * a page at a time on [older] ([pageSize] each, from the relay's composite cursor; the Buzz
     * phone app stops at its first 50), each page with its topics' comments. A topic with fresh
     * comments that is older than the loaded pages is looked up by id, so the newest activity is
     * always in the list. Edits and deletions of topics come by the topics' ids and from the
     * room's live aux stream; deleted topics are left out. The topics and comments loaded last show
     * at once from the cache, also offline, as still loading, until the relay's replace them. The
     * cache is read next to the network, never before it.
     */
    fun forum(channelId: String, pageSize: Int = CommunityFilters.FORUM_PAGE, older: Flow<Unit> = emptyFlow()): Flow<ForumView> = channelFlow {
        val saver = CacheSaver(cache, CacheView.forum(channelId), scope) { CachePolicy.forum(it, clock.nowSeconds()) }
        // Every view goes out under it; the relay's first one ends what the cache may show.
        val lock = Mutex()
        var relayShown = false
        try {
            launch(start = CoroutineStart.UNDISPATCHED) {
                val saved = cached(CacheView.forum(channelId))
                if (saved.isEmpty()) return@launch
                val shown = ForumBuffer(channelId).apply { addAll(saved) }.view(false, false, null, null, null, loading = true)
                lock.withLock { if (!relayShown) send(shown) }
            }
            awaitReady()
            forumFromRelay(channelId, pageSize, older, saver, lock) { relayShown = true }
        } finally {
            saver.close()
        }
    }.conflate()

    /** [onShown] is told under [lock] right before the first view of the relay goes out. */
    private suspend fun ProducerScope<ForumView>.forumFromRelay(
        channelId: String,
        pageSize: Int,
        older: Flow<Unit>,
        saver: CacheSaver,
        lock: Mutex,
        onShown: () -> Unit,
    ) {
        val forum = ForumBuffer(channelId)
        val lookedUp = HashSet<String>()
        var topicsLoaded = false
        var commentsLoaded = false
        var firstPageEvents = 0
        var firstPageDone = false
        var hasMore = false
        var loadingOlder = false
        var error: String? = null
        var olderError: String? = null
        // The oldest topic of the pages in the relay's order (newest first, then the highest id in that second).
        var cursor: WindowCursor? = null
        val firstPage = CompletableDeferred<Unit>()
        fun moveCursor(event: CommunityEvent) {
            val c = cursor
            if (c == null || event.createdAt < c.createdAt || (event.createdAt == c.createdAt && event.id > c.id)) {
                cursor = WindowCursor(event.createdAt, event.id)
            }
        }
        suspend fun update(change: () -> Boolean) = lock.withLock {
            // The first show waits for topics and comments, so the order by activity does not jump.
            if (change() && topicsLoaded && commentsLoaded) {
                onShown()
                send(forum.view(hasMore, loadingOlder, error, olderError, pagedThrough = cursor?.createdAt?.takeIf { hasMore }))
                saver.changed { forum.events() }
            }
        }
        suspend fun auxOf(ids: Collection<String>) {
            if (ids.isEmpty()) return
            val aux = try {
                ids.chunked(AUX_LOOKUP_CHUNK).flatMap { session.query(listOf(CommunityFilters.auxFor(channelId, it))) }
            } catch (e: CommunityException) {
                emptyList()
            }
            update { forum.addAux(aux) }
        }
        // Topics with comments that no page brought: one lookup per topic.
        suspend fun lookUpCommentedTopics() {
            val missing = lock.withLock {
                val known = forum.topics.messages().mapTo(HashSet()) { it.id }
                (forum.commentedTopics - known - lookedUp).toList().also { lookedUp += it }
            }
            if (missing.isEmpty()) return
            val found = try {
                missing.chunked(TOPIC_LOOKUP_CHUNK).flatMap { session.query(listOf(CommunityFilters.forumTopicsById(channelId, it))) }
            } catch (e: CommunityException) {
                // Not given up: the next comments EOSE (after a reconnect) or live comment asks again.
                lock.withLock { lookedUp -= missing.toSet() }
                return
            }
            val ids = found.filter { it.kind == CommunityKinds.FORUM_POST }.map { it.id }
            update { forum.topics.add(found.filter { it.kind == CommunityKinds.FORUM_POST }) }
            auxOf(ids)
        }
        launch(start = CoroutineStart.UNDISPATCHED) {
            older.collect {
                firstPage.await()
                val before = lock.withLock { if (!hasMore || loadingOlder) null else cursor } ?: return@collect
                update { loadingOlder = true; olderError = null; true }
                val page = try {
                    session.query(listOf(CommunityFilters.forumPosts(channelId, pageSize, before = before)))
                } catch (e: CommunityException) {
                    update { loadingOlder = false; olderError = e.message ?: "loading older topics failed"; true }
                    return@collect
                }
                val posts = page.filter { it.kind == CommunityKinds.FORUM_POST }
                val pageComments = if (posts.isEmpty()) emptyList() else try {
                    session.query(listOf(CommunityFilters.forumComments(channelId, posts.map { it.id })))
                } catch (e: CommunityException) {
                    emptyList()
                }
                // The composite cursor always moves, so a full page may have more behind it.
                update {
                    forum.topics.add(posts)
                    pageComments.forEach(forum::addComment)
                    page.forEach(::moveCursor)
                    hasMore = page.size >= pageSize
                    loadingOlder = false
                    error = null
                    true
                }
                auxOf(posts.map { it.id })
            }
        }
        launch {
            session.follow(listOf(CommunityFilters.roomAuxLive(channelId, clock.nowSeconds() - 2))).collect { item ->
                if (item is SubscriptionItem.Event) update { forum.addAux(listOf(item.event)) }
            }
        }
        launch {
            session.follow(listOf(CommunityFilters.forumComments(channelId))).collect { item ->
                when (item) {
                    is SubscriptionItem.Event -> {
                        update { forum.addComment(item.event) }
                        if (lock.withLock { commentsLoaded }) lookUpCommentedTopics()
                    }
                    SubscriptionItem.Eose -> {
                        update { commentsLoaded = true; true }
                        firstPage.await()
                        lookUpCommentedTopics()
                    }
                    is SubscriptionItem.Closed -> update { commentsLoaded = true; true }
                }
            }
        }
        session.follow(listOf(CommunityFilters.forumPosts(channelId, pageSize))).collect { item ->
            when (item) {
                is SubscriptionItem.Event -> update {
                    if (!firstPageDone) {
                        firstPageEvents++
                        moveCursor(item.event)
                    }
                    forum.topics.add(listOf(item.event))
                }
                SubscriptionItem.Eose -> {
                    // The relay's topics replace what the cache showed, here and in the cache.
                    saver.answered()
                    // Only the first page decides about older topics: after a reconnect the relay sends
                    // the newest page again, which says nothing about how far paging already got.
                    update {
                        topicsLoaded = true
                        error = null
                        if (!firstPageDone) hasMore = firstPageEvents >= pageSize
                        firstPageDone = true
                        true
                    }
                    firstPage.complete(Unit)
                    val ids = lock.withLock { forum.topics.messages().map { it.id } }
                    launch { auxOf(ids) }
                }
                is SubscriptionItem.Closed -> {
                    update { topicsLoaded = true; error = item.reason; firstPageEvents = 0; true }
                    firstPage.complete(Unit)
                }
            }
        }
    }
}

/** How long a thread waits for its head before showing the replies without it. */
private const val ROOT_LOOKUP_TIMEOUT_MS = 8_000L

/** The message kinds of a stream room and of a forum. */
private fun unreadKinds(type: ChannelType): List<Int> =
    if (type == ChannelType.FORUM) listOf(CommunityKinds.FORUM_POST, CommunityKinds.FORUM_COMMENT)
    else listOf(CommunityKinds.STREAM_MESSAGE, CommunityKinds.STREAM_MESSAGE_V2)

/**
 * The most unread messages kept per room, as many as one query brings (the Buzz phone app keeps
 * as many): with fewer, reading one thread could drop the count of a room below what is left.
 * The badge shows "99+" above 99.
 */
private const val UNREAD_LIMIT = 1_000

/** Messages fetched per room for counting: replies come too and only some count (the Buzz phone app's limit). */
private const val UNREAD_QUERY_LIMIT = 1_000

/** The limit for a room whose full answer did not come through. */
private const val UNREAD_SMALL_QUERY_LIMIT = 200

/** Rooms per unread query, to keep one HTTP answer small. */
private const val UNREAD_ROOMS_PER_QUERY = 5

/** Unread queries at once, as in the Buzz phone app. */
private const val UNREAD_PARALLEL_QUERIES = 3

/** Live deletions remembered for recounts. */
private const val MAX_LIVE_DELETED = 2_000

/** Live messages waiting for the notifications; the oldest go when they fall that far behind. */
private const val LIVE_BUFFER = 64

/** Replies remembered per room from thread views, for the room's reply counts. */
private const val MAX_LOADED_REPLIES = 2_000

/** How long a user action waits for the connection before it gives up. */
private const val READY_TIMEOUT_MS = 15_000L

/** Before each try to open a hidden DM again everywhere: at once, then a little later twice. */
private val RESURFACE_WAITS_MS = listOf(0L, 5_000L, 30_000L)

/** One chunk of the lookup whether the user wrote in DMs others opened: short, it only marks "New". */
private const val DM_LOOKUP_TIMEOUT_MS = 8_000L

/** Events read per DM view at start for its preview: the newest message is among them unless reactions crowd it out. */
private const val CACHED_PREVIEW_EVENTS = 30

/** Reply ids per aux lookup, to keep one filter small. */
private const val AUX_LOOKUP_CHUNK = 200

/** Topics per lookup by id. */
private const val TOPIC_LOOKUP_CHUNK = 100

/** Waits between tries to learn the relay's key. */
private val RELAY_KEY_RETRY_SECONDS = listOf(1L, 2, 5, 10, 30, 60)

/**
 * The join steps before the first connection: read the rules, accept them, claim
 * the invite. Kept apart from [CommunityClient] because a not-yet-member cannot
 * authenticate on the relay.
 */
class CommunityJoin(private val api: CommunityApi) {
    suspend fun rules(): JoinPolicy? = api.joinPolicy()

    /** Accepts [policy] for [invite]: a short-lived receipt bound to the invite's code. */
    suspend fun accept(invite: CommunityInvite, policy: JoinPolicy, ageConfirmed: Boolean): String =
        api.acceptPolicy(invite.code, policy, ageConfirmed)

    /** Claims [invite] with the receipt of [accept] (null when the community has no rules). */
    suspend fun claim(invite: CommunityInvite, receipt: String?): ClaimResult = api.claimInvite(invite.code, receipt)

    /** Accepts [policy] (if any) and claims [invite]. */
    suspend fun join(invite: CommunityInvite, policy: JoinPolicy?, ageConfirmed: Boolean): ClaimResult {
        val receipt = policy?.let { api.acceptPolicy(invite.code, it, ageConfirmed) }
        return api.claimInvite(invite.code, receipt)
    }
}

/** How long a mark wanted ahead of the clock waits at most: the relay refuses events more than 900 s ahead. */
private const val LATER_MARK_MAX_SECONDS = 900L

/**
 * A room's or thread's content ([CommunityClient.streamTimeline], [CommunityClient.forum],
 * [CommunityClient.thread]) made on a background thread for a screen that collects it on the main
 * thread: reading pages, checking signatures and rebuilding the rows stay off it. One thread at a
 * time, because the producer keeps its rows unsynchronized; what it sends arrives in order.
 */
fun <T> Flow<T>.offMainThread(): Flow<T> = flowOn(Dispatchers.Default.limitedParallelism(1))
