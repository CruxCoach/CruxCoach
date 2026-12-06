package com.cruxcoach.android.communityclient

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.cruxcoach.communityclient.BuzzLink
import com.cruxcoach.communityclient.ChannelMember
import com.cruxcoach.communityclient.ChannelType
import com.cruxcoach.communityclient.CommunityClient
import com.cruxcoach.communityclient.ForumView
import com.cruxcoach.communityclient.Mentions
import com.cruxcoach.communityclient.MentionCandidate
import com.cruxcoach.communityclient.OutgoingMessage
import com.cruxcoach.communityclient.OutgoingState
import com.cruxcoach.communityclient.StreamTimeline
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import javax.inject.Inject

/** What the room screen keeps besides the client's flows. */
private data class RoomLocal(
    /** Null until the relay's member list came (or failed: then empty). */
    val members: List<ChannelMember>? = null,
    val canvas: String? = null,
    /** The read mark when the room opened, taken once with the first page: the "New" line does not jump. */
    val readMark: Long? = null,
    val expanded: Set<String> = emptySet(),
    val infoOpen: Boolean = false,
    val sending: Boolean = false,
    val sendError: PublishError? = null,
    val sentCount: Int = 0,
    val joining: Boolean = false,
    /** The newest row time the user reached on this visit (and marked read). */
    val reachedUpTo: Long = 0,
    val restored: RestoredDraft? = null,
)

/**
 * A room: the stream timeline with dates, runs, the "New" line, folded joins and the user's
 * messages on their way, or a forum's topics; the header with members, read-only and timer; the
 * canvas. Builds the whole [RoomScreenState]; the screen keeps only its scroll position.
 *
 * The timeline lives as long as the view model (a thread opened on top keeps it, however long),
 * and the user's unsent messages of this room are mirrored into the saved state.
 */
@HiltViewModel
class CommunityRoomViewModel @Inject constructor(
    holder: CommunityClientHolder,
    private val savedState: SavedStateHandle,
) : ViewModel() {
    val channelId: String = checkNotNull(savedState["channelId"])
    private val isForum: Boolean = savedState.get<String>("type") == ChannelType.FORUM.wire
    private val focus: String? = savedState.get<String>("focus")?.takeIf { it.isNotBlank() }
    private val client: CommunityClient? = holder.client()
    private val local = MutableStateFlow(RoomLocal())
    val actions = CommunityMessageActions(client, channelId, viewModelScope)
    private val olderRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val zone: ZoneId = ZoneId.systemDefault()

    /** Mentions as the user picked them, by local id: the text names them by these labels. */
    private val pickedMentions = HashMap<String, List<MentionCandidate>>()

    /** Messages put back from the saved state: the relay may have them after all (see [onContent]). */
    private val restoredFromSaved = HashMap<String, UnsentDraft>()

    init {
        client?.let { c ->
            if (!isForum) keepUnsent(c)
            viewModelScope.launch {
                val members = runCatchingNotCancelled { c.roomMembers(channelId) }.orEmpty()
                c.requestProfiles(members.map { it.pubkey })
                local.update { it.copy(members = members) }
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
        val source: Flow<Pair<StreamTimeline, ForumView>> =
            if (isForum) c.forum(channelId).map { StreamTimeline(loading = false) to it }
            else c.streamTimeline(channelId, older = olderRequests).map { it to ForumView(loading = false) }
        // Started once and kept until the view model ends: a restart would load from the newest
        // page again and lose the older pages and the place in the list.
        val content = source.onEach { (s, f) -> onContent(c, s, f) }.stateIn(viewModelScope, SharingStarted.Lazily, null).filterNotNull()
        val loaded = combine(content, rooms, c.profiles) { pair, list, profiles -> Triple(pair, list, profiles) }
        combine(loaded, local, actions.feedback, c.outbox.items) { (pair, list, profiles), l, feedback, outbox ->
            val (stream, forum) = pair
            val room = list.firstOrNull { it.channel.id == channelId }
            val now = System.currentTimeMillis() / 1000
            val members = l.members.orEmpty()
            RoomScreenState(
                channelId = channelId,
                room = room,
                isForum = isForum,
                header = roomHeader(room, l.members, l.canvas, now, newestActivity = if (isForum) forum.newestAt else stream.messages.maxOfOrNull { it.createdAt }),
                items = if (isForum) emptyList() else buildTimeline(
                    messages = stream.messages,
                    threads = stream.threads,
                    outgoing = outbox.filter { it.channelId == channelId },
                    me = c.me,
                    readMark = l.readMark,
                    quietJoiners = quietJoiners(room?.channel?.name, members, profiles),
                    expanded = l.expanded,
                    dayOf = ::dayOf,
                ),
                loading = if (isForum) forum.loading else stream.loading,
                loadingOlder = stream.loadingOlder,
                hasMore = stream.hasMore,
                error = if (isForum) forum.error else stream.error,
                forum = forum,
                profiles = profiles,
                me = c.me,
                today = dayOf(now),
                roomNames = list.associate { it.channel.id to it.channel.name },
                members = members.map { it.pubkey },
                focus = focus,
                infoOpen = l.infoOpen,
                sending = l.sending,
                sendError = l.sendError,
                sentCount = l.sentCount,
                joining = l.joining,
                feedback = feedback,
                readUpTo = maxOf(l.readMark ?: 0L, l.reachedUpTo),
                restored = l.restored,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), RoomScreenState(channelId = channelId, isForum = isForum, me = c.me))
    }

    private fun dayOf(unixSeconds: Long): Long = Instant.ofEpochSecond(unixSeconds).atZone(zone).toLocalDate().toEpochDay()

    private fun onContent(c: CommunityClient, stream: StreamTimeline, forum: ForumView) {
        // A notice is signed by the relay; the people it names are actor and target.
        val authors = stream.messages.flatMap { it.notice?.pubkeys ?: listOf(it.author) } +
            stream.threads.values.flatMap { it.participants } + forum.posts.map { it.author }
        c.requestProfiles(authors.distinct())
        if (isForum) {
            // A forum's topic list reads it through its last activity, comments included, as the
            // Buzz phone app does (channel_detail_page.dart `_openReadTimestamp`).
            forum.newestAt.takeIf { !forum.loading }?.let { c.markRead(channelId, it) }
            return
        }
        if (!stream.loading && local.value.readMark == null) {
            // Before the screen marks anything read: what was unread when the room opened.
            val mark = openReadMark(c.readState.readAt.value, channelId, System.currentTimeMillis() / 1000)
            local.update { if (it.readMark == null) it.copy(readMark = mark) else it }
        }
        // Own messages the timeline now has are done.
        c.outbox.delivered(channelId, stream.messages.mapTo(HashSet()) { it.id })
        // A message put back from the saved state has no event id: it went out before the app
        // ended if the timeline has my message with its text from then on.
        if (restoredFromSaved.isNotEmpty()) {
            val mine = stream.messages.filter { it.author == c.me }
            restoredFromSaved.values.filter { draft -> mine.any { it.content == draft.text && it.createdAt >= draft.createdAt - CLOCK_SLACK_SECONDS } }
                .forEach { draft ->
                    restoredFromSaved.remove(draft.localId)
                    c.outbox.discard(draft.localId)
                }
        }
    }

    /**
     * Mirrors this room's unsent messages into the saved state (text and mentions, never the
     * signed event), and puts back those the client lost when Android ended the app: as failed
     * messages, which are signed anew when sent again.
     */
    private fun keepUnsent(c: CommunityClient) {
        val saved = UnsentDrafts.decode(savedState.get<ArrayList<String>>(UNSENT_KEY))
        val known = c.outbox.items.value.mapTo(HashSet()) { it.localId }
        val back = saved.filter { it.localId !in known }
        back.forEach {
            restoredFromSaved[it.localId] = it
            pickedMentions[it.localId] = it.mentions
        }
        c.outbox.restore(back.map { OutgoingMessage(it.localId, channelId, it.text, it.mentions.map { m -> m.pubkey }, it.createdAt) })
        viewModelScope.launch {
            c.outbox.items.collect { all ->
                val unsent = all.filter { it.channelId == channelId && it.state != OutgoingState.SENT }
                val drafts = unsent.map { UnsentDraft(it.localId, it.text, it.createdAt, mentionsOf(c, it)) }
                savedState[UNSENT_KEY] = UnsentDrafts.encode(UnsentDrafts.bounded(drafts))
            }
        }
    }

    /** The mentions of an own message with the labels its text uses: as picked, else as the composer would offer them now. */
    private fun mentionsOf(c: CommunityClient, item: OutgoingMessage): List<MentionCandidate> {
        val picked = pickedMentions[item.localId].orEmpty()
        val offered by lazy { mentionCandidates(item.mentions, c.profiles.value, c.me) }
        return item.mentions.mapNotNull { pubkey -> picked.firstOrNull { it.pubkey == pubkey } ?: offered.firstOrNull { it.pubkey == pubkey } }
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

    fun send(text: String, chosen: List<MentionCandidate>) {
        val c = client ?: return
        val mentions = Mentions.recipients(text, chosen, state.value.members.toSet())
        if (!isForum) {
            // Shown at once in the timeline, which keeps the text until the relay has it.
            val localId = c.outbox.send(channelId, text, mentions)
            pickedMentions[localId] = chosen.filter { it.pubkey in mentions }.distinctBy { it.pubkey }
            local.update { it.copy(sendError = null, sentCount = it.sentCount + 1) }
            return
        }
        if (local.value.sending) return
        local.update { it.copy(sending = true, sendError = null) }
        viewModelScope.launch {
            val error = publishError { c.createForumPost(channelId, text, mentions) }
            local.update { it.copy(sending = false, sendError = error, sentCount = it.sentCount + if (error == null) 1 else 0) }
        }
    }

    fun resend(localId: String) {
        client?.outbox?.resend(localId)
    }

    /** A failed message goes back into the composer (text and mentions) and leaves the timeline. */
    fun restore(localId: String) {
        val c = client ?: return
        val item = c.outbox.items.value.firstOrNull { it.localId == localId && it.state == OutgoingState.FAILED } ?: return
        local.update { it.copy(restored = RestoredDraft(localId, item.text, mentionsOf(c, item))) }
        restoredFromSaved.remove(localId)
        c.outbox.discard(localId)
    }

    fun join() {
        val c = client ?: return
        if (local.value.joining) return
        local.update { it.copy(joining = true, sendError = null) }
        viewModelScope.launch {
            val error = publishError { c.joinRoom(channelId) }
            local.update { it.copy(joining = false, sendError = error) }
        }
    }

    fun toggleJoins(id: String) = local.update { it.copy(expanded = if (id in it.expanded) it.expanded - id else it.expanded + id) }

    fun openInfo() = local.update { it.copy(infoOpen = true) }

    fun closeInfo() = local.update { it.copy(infoOpen = false) }

    /** Where a tapped buzz:// link goes, with the rooms and messages known now. */
    fun route(link: BuzzLink): LinkTarget {
        val now = state.value
        val loaded = now.items.mapNotNullTo(HashSet()) { (it as? TimelineItem.Message)?.message?.id }
        val rooms = client?.rooms?.value?.rooms.orEmpty()
        return routeBuzzLink(link, channelId, loaded) { id -> rooms.firstOrNull { it.channel.id == id }?.channel?.type }
    }
}

/** Saved-state key of the room's unsent messages. */
private const val UNSENT_KEY = "unsentMessages"

/** How far the relay's time of an own message may be before the phone's time when it was written. */
private const val CLOCK_SLACK_SECONDS = 60L

private suspend fun <T> runCatchingNotCancelled(block: suspend () -> T): T? = try {
    block()
} catch (e: kotlinx.coroutines.CancellationException) {
    throw e
} catch (e: Exception) {
    null
}
