package com.cruxcoach.android.communityclient

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.cruxcoach.communityclient.BuzzLink
import com.cruxcoach.communityclient.ChannelMember
import com.cruxcoach.communityclient.ChannelType
import com.cruxcoach.communityclient.CommunityClient
import com.cruxcoach.communityclient.CommunityKinds
import com.cruxcoach.communityclient.CommunityMessage
import com.cruxcoach.communityclient.CommunityProfile
import com.cruxcoach.communityclient.ForumView
import com.cruxcoach.communityclient.Mentions
import com.cruxcoach.communityclient.MentionCandidate
import com.cruxcoach.communityclient.OutgoingMessage
import com.cruxcoach.communityclient.RoomListItem
import com.cruxcoach.communityclient.SessionState
import com.cruxcoach.communityclient.StreamTimeline
import com.cruxcoach.communityclient.offMainThread
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import javax.inject.Inject

/** What the room screen shows beside the content: hidden people, wording, read marks, a connection problem. */
private data class RoomView(
    val hidden: Set<String>,
    val words: PeopleWording,
    val marks: Map<String, Long>,
    val connection: ConnectionProblem?,
    /** What the room notifies for, as chosen on this device. */
    val level: RoomNotifyLevel,
    /** "Retry" was tapped a moment ago: the line says "Connecting…" a little longer ([RetryShown]). */
    val retrying: Boolean = false,
    /** Signed in to the relay: what the room has comes within its answer, also a message sent now. */
    val ready: Boolean = false,
)

/** What the room screen keeps besides the client's flows. */
private data class RoomLocal(
    /** Null until the relay's member list came (or failed: then empty). */
    val members: List<ChannelMember>? = null,
    val canvas: String? = null,
    /**
     * The read mark when the room opened, taken once with the first page: the "New" line does
     * not jump. Moved to the oldest loaded row if the catch-up stopped before the first unread one.
     */
    val readMark: Long? = null,
    /** Older pages load before the list is placed, until the first unread message is in (see [needsOlderBeforePlacing]). */
    val catchingUp: Boolean = false,
    val expanded: Set<String> = emptySet(),
    val infoOpen: Boolean = false,
    val sendError: PublishError? = null,
    val sentCount: Int = 0,
    val joining: Boolean = false,
    /** The newest row time the user reached on this visit (and marked read). */
    val reachedUpTo: Long = 0,
    val restored: RestoredDraft? = null,
    /** A forum: the order of its topics. */
    val sort: ForumSort = ForumSort.ACTIVE,
    /** A forum: topic → its newest activity when its card was on screen on this visit. */
    val seenTopics: Map<String, Long> = emptyMap(),
    /** A forum: topic → its newest activity when the user opened it on this visit. */
    val seenUpTo: Map<String, Long> = emptyMap(),
    /** The rows no longer wait for a room the client's list lacks ([roomListCame]). */
    val listCame: Boolean = false,
)

/**
 * A room: the stream timeline with dates, runs, the "New" line, folded joins and the user's
 * messages on their way, or a forum's topic cards (sorted, with unread dots, paged, and the
 * user's new topics on their way); the header with members, read-only and timer; the canvas;
 * who is who (names, roles, agents) and the people the user hid. Builds the whole
 * [RoomScreenState]; the screen keeps only its scroll position and open sheets.
 *
 * The timeline lives as long as the view model (a thread opened on top keeps it, however long),
 * and the user's unsent messages (a forum: topics) of this room are mirrored into the saved state.
 */
@HiltViewModel
class CommunityRoomViewModel internal constructor(
    private val holder: CommunityRoomHost,
    private val savedState: SavedStateHandle,
) : ViewModel() {
    @Inject constructor(holder: CommunityClientHolder, savedState: SavedStateHandle) : this(holder.roomHost(), savedState)

    val channelId: String = checkNotNull(savedState["channelId"])
    private val isForum: Boolean = savedState.get<String>("type") == ChannelType.FORUM.wire
    private val focus: String? = savedState.get<String>("focus")?.takeIf { it.isNotBlank() }
    private val client: CommunityClient? = holder.client()

    // On screen (also from a notification): the room's notification goes.
    init { holder.roomOpened(channelId) }

    /** The screen shows, or no longer does: while it shows, the room's messages notify nothing. */
    fun onScreen(shown: Boolean) = holder.roomOnScreen(channelId, shown)

    /** The community's media (images, videos, voice notes, files) on this phone. */
    val media: CommunityMediaStore? = holder.media()
    private val local = MutableStateFlow(RoomLocal())
    private val wording = MutableStateFlow(PeopleWording())
    val actions = CommunityMessageActions(client, channelId, viewModelScope)

    /** Where this room's timeline was left, in memory: it opens there again ([initialPlacement]). */
    private val place = PlaceKeeper(holder.placesOf(client), PlaceKey(channelId))

    /** Taken once, as the room opens: the place it opens at; none with a link's message to show. */
    private val openAt: TimelinePlace? = place.opening(focus)

    /** The room's title while the client has no room list yet (a cold start from a notification): the name the background check keeps. */
    private val knownName: String? = client?.takeIf { c -> c.rooms.value.rooms.none { it.channel.id == channelId } }?.let { holder.knownRoomName(channelId) }

    /** "Message" on a person's sheet, and a DM's menu, sheets and stranger line. */
    internal val dm = DmControls(holder, client, channelId, viewModelScope, routeDm = savedState.get<String>("type") == ChannelType.DM.wire, wording = wording)
    private val olderRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    /** "Retry" on the connection line: the first page again, if it has not come. */
    private val firstPageRetries = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val retry = RetryShown(viewModelScope)
    private val zone: ZoneId = ZoneId.systemDefault()
    private val outgoingKind = if (isForum) CommunityKinds.FORUM_POST else CommunityKinds.STREAM_MESSAGE
    private val mirror: OutboxMirror? = client?.let { c ->
        OutboxMirror(
            c, savedState, UNSENT_KEY,
            belongs = { it.channelId == channelId && if (isForum) it.isTopic else it.inRoomTimeline },
            rebuild = { OutgoingMessage(it.localId, channelId, it.text, it.mentions.map { m -> m.pubkey }, it.createdAt, kind = outgoingKind, attachments = it.attachments) },
            release = { gone -> media?.outgoing?.delete(gone.map { a -> a.localName }) },
        )
    }

    /** The room's messages from the tap that sends them until [state] has their rows; not in a forum. */
    internal val justSent: InstantSends? = client?.takeIf { !isForum }?.let { c ->
        InstantSends(c.me, ::dayOf).also { sends -> sends.follow(c.outbox.items, viewModelScope) { it.channelId == channelId && it.inRoomTimeline } }
    }

    /** Pictures and files picked for the composer (a forum: the new-topic sheet); null without a client or media. */
    internal val attach: AttachmentDraft? = if (client != null && media != null) {
        AttachmentDraft(media.preparer, media.outgoing, savedState, ATTACH_KEY, viewModelScope)
    } else {
        null
    }

    /** What the composer keeps unsent for this room or DM, in the community cache ([CommunityDrafts]). */
    internal val composerDraft = ComposerDraftSlot(holder.draftsOf(client), DraftKey(channelId))

    // The catch-up before the list is placed: done, pages asked for, and the count of ended
    // older-page loads when the last one was asked for (its end raises it).
    private var caughtUp = false
    private var catchUpPages = 0
    private var catchUpAskedAt: Int? = null
    private var latestStream = StreamTimeline()

    /** Counts who came or went since the room opened, and the user's own join: the member list is read again then. */
    private val memberChanges = MutableStateFlow(0)
    private var memberNotice: String? = null
    private var memberNoticeKnown = false

    init {
        client?.let { c ->
            mirror?.start(viewModelScope)
            c.loadAgentOwners(viewModelScope)
            viewModelScope.launch {
                combine(c.rooms, c.session.state) { rooms, session -> roomListCame(rooms, session) }.first { it }
                local.update { it.copy(listCame = true) }
            }
            viewModelScope.launch {
                c.memberLists(channelId, memberChanges).collect { members ->
                    c.requestProfiles(members.map { it.pubkey })
                    local.update { it.copy(members = members) }
                }
            }
            if (!isForum) {
                viewModelScope.launch {
                    val canvas = runCatchingNotCancelled { c.roomCanvas(channelId) }
                    local.update { it.copy(canvas = canvas) }
                }
            }
        }
    }

    val state: StateFlow<RoomScreenState> = run {
        val c = client ?: return@run MutableStateFlow(RoomScreenState(channelId = channelId, isForum = isForum, loading = false)).asStateFlow()
        val rooms = c.rooms.map { it.rooms }.distinctUntilChanged()
        // Pages, signatures and rows are made in the background; only what they make comes here.
        val source: Flow<Pair<StreamTimeline, ForumView>> =
            if (isForum) c.forum(channelId, older = olderRequests).offMainThread().map { StreamTimeline(loading = false) to it }
            else c.streamTimeline(channelId, pageSize = ROOM_FIRST_PAGE, older = olderRequests, retry = firstPageRetries).offMainThread().map { shownStream(it) to ForumView(loading = false) }
        // Started once and kept until the view model ends: a restart would load from the newest
        // page again and lose the older pages and the place in the list. Null until its first
        // content (the cache read, the relay asked): the screen shows its title, chips and composer
        // with a spinner meanwhile, not an empty page.
        val content = source.onEach { (s, f) -> onContent(c, s, f) }.stateIn(viewModelScope, SharingStarted.Lazily, null)
        val loaded = combine(content, rooms, c.profiles) { pair, list, profiles -> Triple(pair, list, profiles) }
        val connection = c.session.state.map { connectionProblem(it) to (it == SessionState.Ready) }.distinctUntilChanged()
        val chosen = holder.roomPrefs.map { it.hidden to it.levelOf(channelId) }.distinctUntilChanged()
        val view = combine(chosen, wording, c.readState.readAt, connection, retry.retrying) { (hidden, level), words, marks, (problem, ready), retrying ->
            RoomView(hidden, words, marks, problem, level, retrying, ready)
        }
        // The screen's first frame, made here from what is in memory: the room's title, chips and composer at once.
        val prefs = holder.roomPrefsFor(holder.setup.value)
        val session = c.session.state.value
        val now = RoomView(prefs.hidden, wording.value, c.readState.readAt.value, connectionProblem(session), prefs.levelOf(channelId), ready = session == SessionState.Ready)
        val opening = screenOf(c, null, c.rooms.value.rooms, c.profiles.value, local.value, actions.feedback.value, c.outbox.items.value, now)
            .state.copy(dm = dm.infoNow(wording.value))
        combine(loaded, local, actions.feedback, c.outbox.items, view) { (pair, list, profiles), l, feedback, outbox, v -> screenOf(c, pair, list, profiles, l, feedback, outbox, v) }
            .let { base -> combine(base, dm.info) { built, info -> BuiltState(built.state.copy(dm = info), built.own) } }
            // Built in the background: the steps read only their inputs and the view model's fixed values.
            .shownThen(Dispatchers.Default) { own -> delivered(c, own) }
            // Made as long as the room's screen is open, also under a thread: back on top, its first
            // frame has what changed meanwhile (a reply's chip on the newest row), not the state from
            // before and a frame later the rows moving.
            .stateIn(viewModelScope, SharingStarted.Lazily, opening)
    }

    /**
     * The screen's state from the room's [pair] of contents (null before the first: no rows, the
     * spinner) and the rest. Reads only its inputs and the view model's fixed values.
     */
    private fun screenOf(
        c: CommunityClient,
        pair: Pair<StreamTimeline, ForumView>?,
        list: List<RoomListItem>,
        profiles: Map<String, CommunityProfile>,
        l: RoomLocal,
        feedback: ActionFeedback?,
        outbox: List<OutgoingMessage>,
        view: RoomView,
    ): BuiltState<RoomScreenState> {
        val (hidden, words, marks, problem, level, retrying, ready) = view
        val (stream, forum) = pair ?: (StreamTimeline() to ForumView())
        val room = list.firstOrNull { it.channel.id == channelId }
        // Not known before the room list: the spinner, not rows the composer and chips would push up.
        val roomPending = room == null && !l.listCame
        val now = System.currentTimeMillis() / 1000
        val members = l.members.orEmpty()
        val shown = shownPeople(stream.messages) + stream.threads.values.flatMap { it.participants } + forum.posts.map { it.author }
        // The user's own messages without the relay's first page are no history either ([shownStream]).
        val firstLoading = if (pair == null || isForum) stream.loading else shownStream(stream, ownRows = outbox.any { it.channelId == channelId && it.inRoomTimeline }).loading
        val screen = RoomScreenState(
            channelId = channelId,
            room = room,
            isForum = isForum,
            header = roomHeader(room, l.members, l.canvas, now, newestActivity = if (isForum) forum.newestAt else newestActivity(stream.messages, stream.threads))
                .let { h -> if (room == null && knownName != null) h.copy(name = knownName) else h },
            // While the catch-up runs the screen shows its spinner, not rows it would place wrong;
            // before the first content too, not the own messages on their way alone.
            items = if (pair == null || isForum || l.catchingUp || roomPending) emptyList() else buildTimeline(
                messages = stream.messages,
                threads = stream.threads,
                outgoing = outbox.filter { it.channelId == channelId && it.inRoomTimeline },
                me = c.me,
                readMark = l.readMark,
                quietJoiners = quietJoiners(room?.channel?.name, members, profiles),
                expanded = l.expanded,
                dayOf = ::dayOf,
                hidden = hidden,
            ).ownRows(outbox, c.outbox.shownAs, c.me),
            loading = if (isForum) forum.loading else firstLoading || l.catchingUp || roomPending,
            loadingOlder = if (isForum) forum.loadingOlder else stream.loadingOlder,
            hasMore = if (isForum) forum.hasMore else stream.hasMore,
            error = if (isForum) forum.error else stream.error,
            olderError = if (isForum) forum.olderError else stream.olderError,
            forum = forum,
            topics = if (isForum) forumCards(forum, l.sort, c.me, hidden, marks, l.readMark, l.seenUpTo) else emptyList(),
            sort = l.sort,
            pendingTopics = if (isForum && pair != null) pendingTopics(outbox, channelId, forum) else emptyList(),
            people = roomPeople(profiles, members, shown, c.me, words),
            hidden = hidden,
            me = c.me,
            today = dayOf(now),
            roomNames = list.associate { it.channel.id to it.channel.name },
            members = members.map { it.pubkey },
            focus = focus,
            infoOpen = l.infoOpen,
            sendError = l.sendError,
            sentCount = l.sentCount,
            joining = l.joining,
            feedback = feedback,
            // While only the cache shows (no read mark yet): the stored marks, read without moving them.
            readUpTo = shownReadUpTo(l.readMark, l.reachedUpTo, marks, channelId, now),
            restored = l.restored,
            connection = shownProblem(problem ?: firstPageProblem(firstLoading, stream.error), retrying),
            // A DM notifies for every message; its mute is in the list's menu.
            notifyLevel = level.takeIf { room?.isMember == true && room.channel.type != ChannelType.DM },
            place = openAt,
            // Signed in, a stream room's content comes with the relay's answer, and a message sent
            // now with it: a room opened from the list takes a send from its first frame.
            beforeContent = pair == null && (isForum || !ready),
        )
        return BuiltState(screen, own = (if (isForum) forum.posts else stream.messages).filter { it.author == c.me })
    }

    private fun dayOf(unixSeconds: Long): Long = Instant.ofEpochSecond(unixSeconds).atZone(zone).toLocalDate().toEpochDay()

    private fun onContent(c: CommunityClient, stream: StreamTimeline, forum: ForumView) {
        // A notice is signed by the relay; the people it names are actor and target.
        val authors = stream.messages.flatMap { it.notice?.pubkeys ?: listOf(it.author) } +
            stream.threads.values.flatMap { it.participants } + forum.posts.map { it.author }
        c.requestProfiles(authors.distinct())
        val answered = if (isForum) !forum.loading else firstPageIn(stream)
        if (answered && local.value.readMark == null) {
            // Before the screen marks anything read: what was unread when the room opened.
            val mark = openReadMark(c.readState.readAt.value, channelId, System.currentTimeMillis() / 1000)
            local.update { if (it.readMark == null) it.copy(readMark = mark) else it }
        }
        if (isForum) return
        latestStream = stream
        if (firstPageIn(stream)) {
            val newest = newestMemberChange(stream)
            // What the first page has is no change: the list is read as the room opens anyway.
            if (memberNoticeKnown && newest != memberNotice) memberChanges.update { it + 1 }
            memberNotice = newest
            memberNoticeKnown = true
        }
        catchUp(stream)
    }

    /**
     * Own messages (a forum: topics) that a state made from the relay's content shows are done;
     * one put back after the app ended that it shows went out after all.
     */
    private fun delivered(c: CommunityClient, own: List<CommunityMessage>) {
        c.outbox.delivered(channelId, own.mapTo(HashSet()) { it.id })
        mirror?.shown(own)
    }

    /**
     * Before the list is placed: loads older pages while the first unread message is not in yet,
     * one at a time, at most [CATCH_UP_PAGES] and [CATCH_UP_ROWS] rows, and places the list
     * anyway after [CATCH_UP_TIMEOUT_MS]. Upstream Buzz loads up to the oldest unread message
     * before positioning too (channel_detail_page.dart `_loadDeepLinkEvents`).
     */
    private fun catchUp(stream: StreamTimeline) {
        if (caughtUp || !firstPageIn(stream)) return
        val mark = local.value.readMark ?: return
        // The page asked for is still on its way (a load that ends, also a failed one, raises the count).
        val asked = catchUpAskedAt
        if (asked != null && stream.olderLoads <= asked) return
        if (catchUpPages < CATCH_UP_PAGES && needsOlderBeforePlacing(stream.messages, mark, stream.hasMore)) {
            if (catchUpPages == 0) {
                viewModelScope.launch {
                    delay(CATCH_UP_TIMEOUT_MS)
                    if (!caughtUp) placeNow(latestStream)
                }
            }
            catchUpPages++
            catchUpAskedAt = stream.olderLoads
            local.update { it.copy(catchingUp = true) }
            olderRequests.tryEmit(Unit)
            return
        }
        placeNow(stream)
    }

    private fun placeNow(stream: StreamTimeline) {
        caughtUp = true
        local.update { l -> l.copy(catchingUp = false, readMark = l.readMark?.let { placedReadMark(stream.messages, it) }) }
    }

    /** Offline: connects now instead of waiting for the next try; a first page that failed is asked for again. */
    fun retryConnection() {
        retry.tapped()
        client?.retryNow()
        firstPageRetries.tryEmit(Unit)
    }

    /** Loads the next older page when the user scrolls to the oldest message. */
    fun loadOlder() {
        olderRequests.tryEmit(Unit)
    }

    /**
     * The user scrolled down to a row of time [at]: the room is read up to there (the room mark is
     * the newest top-level message reached; newer thread replies are read in their thread).
     */
    fun reached(at: Long) {
        val c = client ?: return
        if (isForum || state.value.loading || at <= local.value.reachedUpTo) return
        local.update { it.copy(reachedUpTo = maxOf(it.reachedUpTo, at)) }
        c.markRead(channelId, at)
    }

    /**
     * A forum: these topic cards were on screen for a moment, showing activity up to the times
     * given ([shown]). The room mark follows as far as no newer activity was left unseen
     * ([forumReadMark]), checked against every loaded topic, also those "New" leaves out.
     */
    fun seenTopics(shown: Map<String, Long>) {
        val c = client ?: return
        val now = state.value
        val open = local.value.readMark
        if (!isForum || now.loading || open == null || shown.isEmpty()) return
        val l = local.updateAndGet { old -> old.copy(seenTopics = old.seenTopics + shown.mapValues { (id, at) -> maxOf(at, old.seenTopics[id] ?: 0L) }) }
        val all = forumCards(now.forum, ForumSort.ACTIVE, c.me, now.hidden, c.readState.readAt.value, open, l.seenUpTo)
        val mark = forumReadMark(all, l.seenTopics, open) ?: return
        if (mark <= local.value.reachedUpTo) return
        local.update { it.copy(reachedUpTo = maxOf(it.reachedUpTo, mark)) }
        c.markRead(channelId, mark)
    }

    /**
     * A forum: the user opens a topic. The topic gets the mark its card's dot used, so its "New"
     * line shows what the dot announced, though the list may have moved the room mark past it
     * already; and what the topic shows now counts as seen for the dot.
     */
    fun openedTopic(id: String) {
        val card = state.value.topics.firstOrNull { it.id == id } ?: return
        val l = local.value
        val marks = client?.readState?.readAt?.value
        if (l.readMark != null && marks != null) holder.handTopicMark(id, topicCommentMark(id, marks, l.readMark, l.seenUpTo))
        local.update { it.copy(seenUpTo = it.seenUpTo + (id to card.activityAt)) }
    }

    fun setSort(sort: ForumSort) = local.update { it.copy(sort = sort) }

    /**
     * Sends a message (a forum: a new topic). It shows at once, in the timeline or as a card
     * on its way, which keeps the text until the relay has it. False if nothing went: the
     * composer keeps the text then.
     */
    fun send(text: String, chosen: List<MentionCandidate>): Boolean {
        val c = client ?: return false
        // Before anything of the room came it would not show (the composer waits too): the text stays.
        if (state.value.beforeContent) return false
        // More than a message takes (the line about the limit shows): nothing goes, the text stays.
        val attachments = if (attach == null) emptyList() else attach.take() ?: return false
        if (text.isBlank() && attachments.isEmpty()) return false
        val now = state.value
        val offered = mentionCandidates(now.members, now.people, now.me)
        val mentions = Mentions.recipients(text, chosen, now.members.toSet(), offered)
        val localId = c.outbox.send(channelId, text, mentions, kind = outgoingKind, attachments = attachments)
        composerDraft.sent()
        mirror?.sent(localId, chosen + offered, mentions)
        local.update { it.copy(sendError = null, sentCount = it.sentCount + 1) }
        // The user wrote: the room opens at the newest next time, also if the screen goes before it followed.
        place.sent()
        return true
    }

    /** Where the user is in the timeline ([RoomActions.onPlace]): the room opens there next time; null at the newest row. */
    fun leftAt(at: TimelinePlace?) = place.left(at)

    fun resend(localId: String) {
        client?.outbox?.resend(localId)
    }

    /** A failed message goes back into the composer (a forum: the new-topic sheet), text, mentions and attachments, and leaves the list. */
    fun restore(localId: String) {
        val draft = mirror?.takeBackInto(attach, localId) ?: return
        local.update { it.copy(restored = draft) }
    }

    /** The room screen is gone for good: pictures and files picked and not sent go with it (the composer's text stays, as its [composerDraft]). */
    override fun onCleared() {
        attach?.discardAll()
    }

    fun join() {
        val c = client ?: return
        if (local.value.joining) return
        local.update { it.copy(joining = true, sendError = null) }
        viewModelScope.launch {
            val error = publishError { c.joinRoom(channelId) }
            if (error == null) memberChanges.update { it + 1 }
            local.update { it.copy(joining = false, sendError = error) }
        }
    }

    fun toggleJoins(id: String) = local.update { it.copy(expanded = if (id in it.expanded) it.expanded - id else it.expanded + id) }

    /** On this device only: what this room notifies for. */
    fun setNotifyLevel(level: RoomNotifyLevel) = holder.setNotifyLevel(channelId, level)

    fun openInfo() = local.update { it.copy(infoOpen = true) }

    fun closeInfo() = local.update { it.copy(infoOpen = false) }

    /** "Hide person" from the action sheet, or "Show" on a hidden line: in every room on this device. */
    fun setHidden(pubkey: String, on: Boolean) {
        if (pubkey != client?.me) holder.setHidden(pubkey, on)
    }

    /** How agents' names read in the app's language; the screen passes it from the resources. */
    fun setWording(words: PeopleWording) {
        wording.value = words
    }

    /** Where a tapped buzz:// link goes, with the rooms and messages known now. */
    fun route(link: BuzzLink): LinkTarget {
        val now = state.value
        val loaded = now.items.mapNotNullTo(HashSet()) { (it as? TimelineItem.Message)?.message?.id }
        val rooms = client?.rooms?.value?.rooms.orEmpty()
        return routeBuzzLink(link, channelId, loaded) { id -> rooms.firstOrNull { it.channel.id == id }?.channel?.type }
    }
}

/** Older pages the room loads at most before its list is placed (with the first page, [CATCH_UP_ROWS] rows). */
private const val CATCH_UP_PAGES = 3

/** The list is placed after this long even if an older page has not come. */
private const val CATCH_UP_TIMEOUT_MS = 15_000L

/** Saved-state key of the room's unsent messages. */
private const val UNSENT_KEY = "unsentMessages"

/** Saved-state key of the pictures and files picked for the composer or the new-topic sheet. */
private const val ATTACH_KEY = "pickedAttachments"

private suspend fun <T> runCatchingNotCancelled(block: suspend () -> T): T? = try {
    block()
} catch (e: kotlinx.coroutines.CancellationException) {
    throw e
} catch (e: Exception) {
    null
}
