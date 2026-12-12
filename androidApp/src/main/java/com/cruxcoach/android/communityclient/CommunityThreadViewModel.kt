package com.cruxcoach.android.communityclient

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.cruxcoach.communityclient.BuzzLink
import com.cruxcoach.communityclient.ChannelMember
import com.cruxcoach.communityclient.ChannelType
import com.cruxcoach.communityclient.CommunityClient
import com.cruxcoach.communityclient.CommunityFilters
import com.cruxcoach.communityclient.CommunityKinds
import com.cruxcoach.communityclient.CommunityProfile
import com.cruxcoach.communityclient.MentionCandidate
import com.cruxcoach.communityclient.Mentions
import com.cruxcoach.communityclient.OutgoingMessage
import com.cruxcoach.communityclient.RoomListItem
import com.cruxcoach.communityclient.ThreadRef
import com.cruxcoach.communityclient.ThreadView
import com.cruxcoach.communityclient.offMainThread
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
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
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import javax.inject.Inject

/** What the thread shows beside its replies: names, hidden people, wording, a connection problem. */
private data class ThreadLook(
    val profiles: Map<String, CommunityProfile>,
    val hidden: Set<String>,
    val words: PeopleWording,
    val connection: ConnectionProblem?,
    val follow: ThreadFollow,
)

/**
 * The user's choices for this thread and its room on this device, and whether the client knows the
 * thread as one the user wrote in ([CommunityClient.ownThreads]): only those does it count by itself.
 */
private data class ThreadFollow(val prefs: RoomPrefs, val known: Boolean)

/** What the thread screen keeps besides the client's flows. */
private data class ThreadVisit(
    /** The relay's member list with roles; null until it came (or failed: then empty). */
    val members: List<ChannelMember>? = null,
    /** The thread's read mark when it opened, taken once with the first page: the "New" line does not jump. */
    val readMark: Long? = null,
    /** The newest row time the user reached on this visit (and marked read). */
    val reachedUpTo: Long = 0,
    val restored: RestoredDraft? = null,
    /** The rows no longer wait for a room the client's list lacks ([roomListCame]). */
    val listCame: Boolean = false,
)

/**
 * A thread or forum topic: the head, the replies (comments) with the room's rows, earlier ones
 * page by page, and the user's replies on their way in the client's outbox (mirrored into the
 * saved state). The thread's mark moves only as far as the user got ([reached]).
 */
@HiltViewModel
class CommunityThreadViewModel internal constructor(
    private val holder: CommunityRoomHost,
    savedState: SavedStateHandle,
) : ViewModel() {
    @Inject constructor(holder: CommunityClientHolder, savedState: SavedStateHandle) : this(holder.roomHost(), savedState)

    val channelId: String = checkNotNull(savedState["channelId"])
    val rootId: String = checkNotNull(savedState["rootId"])
    private val isTopic: Boolean = savedState.get<String>("type") == ChannelType.FORUM.wire
    val type: String = if (isTopic) ChannelType.FORUM.wire else ChannelType.STREAM.wire
    private val client: CommunityClient? = holder.client()

    // On screen (also from a notification): the room's notification goes.
    init { holder.roomOpened(channelId) }

    /** The screen shows, or no longer does: while it shows, the room's messages notify nothing. */
    fun onScreen(shown: Boolean) = holder.roomOnScreen(channelId, shown)

    /** The community's media (images, videos, voice notes, files) on this phone. */
    val media: CommunityMediaStore? = holder.media()
    private val local = MutableStateFlow(ThreadVisit())
    private val wording = MutableStateFlow(PeopleWording())
    val actions = CommunityMessageActions(client, channelId, viewModelScope)

    /** Where this thread or topic was left, in memory: it opens there again ([initialPlacement]). */
    private val place = PlaceKeeper(holder.placesOf(client), PlaceKey(channelId, rootId))

    /** Taken once, as the thread opens: the place it opens at. */
    private val openAt: TimelinePlace? = place.opening(focus = null)

    /** "Message" on a person's sheet: the DM with them; in a DM's thread also "Server can read" and its sheet. */
    internal val dm = DmControls(holder, client, channelId, viewModelScope, wording = wording)
    private val olderRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val retry = RetryShown(viewModelScope)
    private val zone: ZoneId = ZoneId.systemDefault()
    private val replyKind = if (isTopic) CommunityKinds.FORUM_COMMENT else CommunityKinds.STREAM_MESSAGE
    private val replyTo = ThreadRef(rootId, rootId)

    /** A topic opened from its forum card: the mark its dot used ([openTopicMark]); kept in the saved state. */
    private val handedMark: Long? = if (!isTopic) {
        null
    } else {
        savedState.get<Long>(HANDED_MARK_KEY) ?: holder.takeTopicMark(rootId)?.also { savedState[HANDED_MARK_KEY] = it }
    }
    private val mirror: OutboxMirror? = client?.let { c ->
        OutboxMirror(
            c, savedState, UNSENT_REPLIES_KEY,
            belongs = { it.channelId == channelId && it.inThread(rootId) },
            rebuild = { OutgoingMessage(it.localId, channelId, it.text, it.mentions.map { m -> m.pubkey }, it.createdAt, replyTo = replyTo, kind = replyKind, attachments = it.attachments) },
            release = { gone -> media?.outgoing?.delete(gone.map { a -> a.localName }) },
        )
    }

    /** The thread's replies from the tap that sends them until [state] has their rows. */
    internal val justSent: InstantSends? = client?.let { c ->
        InstantSends(c.me, ::dayOf).also { sends -> sends.follow(c.outbox.items, viewModelScope) { it.channelId == channelId && it.inThread(rootId) } }
    }

    /** Pictures and files picked for the reply (a forum: the comment); null without a client or media. */
    internal val attach: AttachmentDraft? = if (client != null && media != null) {
        AttachmentDraft(media.preparer, media.outgoing, savedState, ATTACH_REPLY_KEY, viewModelScope)
    } else {
        null
    }

    /** What the composer keeps unsent for this thread or topic, in the community cache ([CommunityDrafts]). */
    internal val composerDraft = ComposerDraftSlot(holder.draftsOf(client), DraftKey(channelId, rootId))

    init {
        client?.let { c ->
            mirror?.start(viewModelScope)
            c.loadAgentOwners(viewModelScope)
            viewModelScope.launch {
                combine(c.rooms, c.session.state) { rooms, session -> roomListCame(rooms, session) }.first { it }
                local.update { it.copy(listCame = true) }
            }
            viewModelScope.launch {
                val members = try {
                    c.roomMembers(channelId)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    emptyList()
                }
                c.requestProfiles(members.map { it.pubkey })
                local.update { it.copy(members = members) }
            }
        }
    }

    val state: StateFlow<ThreadScreenState> = run {
        val c = client ?: return@run MutableStateFlow(ThreadScreenState(RoomScreenState(channelId = channelId, loading = false), rootId, isTopic)).asStateFlow()
        val rooms = c.rooms.map { it.rooms }.distinctUntilChanged()
        // Started once and kept until the view model ends, with the earlier pages loaded. Made in
        // the background; only what it makes comes here. Null until it first came: the screen has
        // its app bar and composer meanwhile, with a spinner.
        val thread = c.thread(channelId, rootId, older = olderRequests).offMainThread().onEach { onContent(c, it) }
            .stateIn(viewModelScope, SharingStarted.Lazily, null)
        val connection = retry.over(c.session.state.map(::connectionProblem).distinctUntilChanged())
        // Only this thread's choice and its room's mute: other rooms' and threads' leave the screen alone.
        val choice = holder.roomPrefs.map(::choiceOf)
        val follow = combine(choice, c.ownThreads.map { rootId in it }, ::ThreadFollow).distinctUntilChanged()
        val view = combine(c.profiles, holder.roomPrefs.map { it.hidden }.distinctUntilChanged(), wording, connection, follow, ::ThreadLook)
        // Only whether the honesty sheet is open: a thread shows no DM menu, stranger line or picker.
        val honesty = dm.info.map { it?.honestyOpen == true }.distinctUntilChanged()
        // The screen's first frame, made here from what is in memory: the app bar and the composer at once.
        val prefs = holder.roomPrefsFor(holder.setup.value)
        val now = ThreadLook(c.profiles.value, prefs.hidden, wording.value, connectionProblem(c.session.state.value), ThreadFollow(choiceOf(prefs), rootId in c.ownThreads.value))
        val opening = threadOf(c, null, c.rooms.value.rooms, now, honestyOpen = false, local.value, c.outbox.items.value).state
        combine(thread, rooms, combine(view, honesty) { v, h -> v to h }, local, c.outbox.items) { t, list, (shown, honestyOpen), l, outbox ->
            threadOf(c, t, list, shown, honestyOpen, l, outbox)
        }.combine(actions.feedback) { built, feedback -> BuiltState(built.state.copy(timeline = built.state.timeline.copy(feedback = feedback)), built.own) }
            .withConnection(opening, connection)
            // Built in the background: the steps read only their inputs and the view model's fixed values.
            // Own replies the thread shows are done once a state with them is made; put-back ones it shows went out after all.
            .shownThen(Dispatchers.Default) { own ->
                c.outbox.delivered(channelId, own.mapTo(HashSet()) { it.id })
                mirror?.shown(own)
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), opening)
    }

    /** Of the user's choices, this thread's and its room's mute only. */
    private fun choiceOf(prefs: RoomPrefs) = RoomPrefs(
        muted = prefs.muted.intersect(setOf(channelId)),
        followed = prefs.followed.intersect(setOf(rootId)),
        quietThreads = prefs.quietThreads.intersect(setOf(rootId)),
    )

    /**
     * The screen's state from the thread [t] (null before it first came: no rows, the spinner) and
     * the rest. Reads only its inputs and the view model's fixed values.
     */
    private fun threadOf(
        c: CommunityClient,
        t: ThreadView?,
        list: List<RoomListItem>,
        shown: ThreadLook,
        honestyOpen: Boolean,
        l: ThreadVisit,
        outbox: List<OutgoingMessage>,
    ): BuiltState<ThreadScreenState> {
        val (profiles, hidden, words, problem) = shown
        val room = list.firstOrNull { it.channel.id == channelId }
        // Not known before the room list: the spinner, not rows the composer would push up.
        val roomPending = room == null && !l.listCame
        // A DM's thread: the chip names its people, as the DM's screen does.
        val dmLook = room?.takeIf { it.channel.type == ChannelType.DM }?.let { dmLooks(listOf(it), profiles, c.me, words)[channelId] }
        val now = System.currentTimeMillis() / 1000
        val members = l.members.orEmpty()
        val view = t ?: ThreadView()
        val messages = listOfNotNull(view.root) + view.replies
        val waiting = outbox.filter { it.channelId == channelId && it.inThread(rootId) }
        val timeline = RoomScreenState(
            channelId = channelId,
            room = room,
            isForum = isTopic,
            header = RoomHeader(name = dmLook?.title ?: room?.channel?.name.orEmpty()),
            dm = dmLook?.let { DmInfo(it, honestyOpen = honestyOpen) },
            // Before the thread came, not the own replies on their way alone.
            items = if (t == null || roomPending) emptyList() else buildThreadTimeline(
                root = t.root,
                replies = t.replies,
                outgoing = waiting,
                me = c.me,
                readMark = l.readMark,
                hidden = hidden,
                dayOf = ::dayOf,
            ).ownRows(waiting, c.outbox.shownAs, c.me),
            loading = view.loading || roomPending,
            loadingOlder = view.loadingOlder,
            hasMore = view.hasOlder,
            error = view.error,
            olderError = view.olderError,
            people = roomPeople(profiles, members, shownPeople(messages), c.me, words),
            hidden = hidden,
            me = c.me,
            today = dayOf(now),
            // While only the cache shows (no read mark yet): the stored marks, read without moving them.
            readUpTo = maxOf(l.readMark ?: openMark(c.readState.readAt.value, now), l.reachedUpTo),
            restored = l.restored,
            roomNames = list.associate { it.channel.id to it.channel.name },
            members = members.map { it.pubkey },
            connection = problem,
            place = openAt,
            firstPage = CommunityFilters.THREAD_PAGE,
            beforeContent = t == null,
        )
        // The bell says what the counts and the background check do: the thread is the user's when
        // the client knows it as one, not when an old message of the user's happens to be on screen.
        // No bell where it would change nothing: in a DM every message is for the user, and a
        // muted room lets only mentions through.
        val mine = shown.follow.known
        val choosable = room?.isMember == true && dmLook == null && channelId !in shown.follow.prefs.muted
        val following = shown.follow.prefs.follows(rootId, mine).takeIf { choosable }
        return BuiltState(ThreadScreenState(timeline, rootId, isTopic, following, wroteHere = mine), own = view.replies.filter { it.author == c.me })
    }

    private fun dayOf(unixSeconds: Long): Long = Instant.ofEpochSecond(unixSeconds).atZone(zone).toLocalDate().toEpochDay()

    private fun onContent(c: CommunityClient, thread: ThreadView) {
        c.requestProfiles((listOfNotNull(thread.root?.author) + thread.replies.map { it.author }).distinct())
        if (!thread.loading && local.value.readMark == null) {
            // Before the screen marks anything read: what was unread when the thread opened.
            val mark = openMark(c.readState.readAt.value, System.currentTimeMillis() / 1000)
            local.update { if (it.readMark == null) it.copy(readMark = mark) else it }
        }
    }

    /** The thread's mark as it opens: the topic card's handed mark, else the room and thread marks. */
    private fun openMark(marks: Map<String, Long>, now: Long): Long =
        handedMark?.let { openTopicMark(marks, rootId, it, now) } ?: openThreadMark(marks, channelId, rootId, now)

    /** Loads earlier replies when the user scrolls up to the oldest one loaded. */
    fun loadOlder() {
        olderRequests.tryEmit(Unit)
    }

    /** "Retry" on the connection line: connects now instead of waiting for the next try; the replies follow. */
    fun retryConnection() {
        retry.tapped()
        client?.retryNow()
    }

    /** The user got down to a row of time [at] (the list settled there): the thread is read up to there. */
    fun reached(at: Long) {
        val c = client ?: return
        val l = local.value
        val open = l.readMark ?: return
        if (state.value.timeline.loading || at <= maxOf(open, l.reachedUpTo)) return
        local.update { it.copy(reachedUpTo = maxOf(it.reachedUpTo, at)) }
        c.markThreadRead(rootId, at)
    }

    /**
     * A reply (in a forum: a comment). It shows at once at the end, and keeps its text until the
     * relay has it. False if nothing went: the composer keeps the text then.
     */
    fun send(text: String, chosen: List<MentionCandidate>): Boolean {
        val c = client ?: return false
        // Before anything of the thread came it would not show (the composer waits too): the text stays.
        if (state.value.timeline.beforeContent) return false
        // More than a message takes (the line about the limit shows): nothing goes, the text stays.
        val attachments = if (attach == null) emptyList() else attach.take() ?: return false
        if (text.isBlank() && attachments.isEmpty()) return false
        val mentions = Mentions.recipients(text, chosen, state.value.timeline.members.toSet())
        val localId = c.outbox.send(channelId, text, mentions, replyTo = replyTo, kind = replyKind, attachments = attachments)
        composerDraft.sent()
        mirror?.sent(localId, chosen, mentions)
        // The user wrote: the thread opens at the newest next time, also if the screen goes before it followed.
        place.sent()
        return true
    }

    /** Where the user is in the thread ([RoomActions.onPlace]): it opens there next time; null at the newest row. */
    fun leftAt(at: TimelinePlace?) = place.left(at)

    fun resend(localId: String) {
        client?.outbox?.resend(localId)
    }

    /** A failed reply goes back into the composer (text, mentions and attachments) and leaves the thread. */
    fun restore(localId: String) {
        val draft = mirror?.takeBackInto(attach, localId) ?: return
        local.update { it.copy(restored = draft) }
    }

    /** The thread screen is gone for good: pictures and files picked and not sent go with it (the composer's text stays, as its [composerDraft]). */
    override fun onCleared() {
        attach?.discardAll()
    }

    /** "Hide person" from the action sheet, or "Show" on a hidden line: in every room on this device. */
    fun setHidden(pubkey: String, on: Boolean) {
        if (pubkey != client?.me) holder.setHidden(pubkey, on)
    }

    /** The bell: follow this thread (its replies notify and count as unread), or stop. On this device only. */
    fun follow(on: Boolean) {
        holder.setThreadFollowed(rootId, on, mine = state.value.wroteHere)
    }

    /** How agents' names read in the app's language; the screen passes it from the resources. */
    fun setWording(words: PeopleWording) {
        wording.value = words
    }

    /** Where a tapped buzz:// link goes ([routeInThread]). */
    fun route(link: BuzzLink): LinkTarget {
        val items = state.value.timeline.items
        val loaded = items.mapNotNullTo(HashSet()) { item ->
            when (item) {
                is TimelineItem.Message -> item.message.id
                is TimelineItem.Head -> item.message.id
                else -> null
            }
        }
        val rooms = client?.rooms?.value?.rooms.orEmpty()
        return routeInThread(link, channelId, rootId, loaded) { id -> rooms.firstOrNull { it.channel.id == id }?.channel?.type }
    }
}

/** Saved-state key of the thread's unsent replies. */
private const val UNSENT_REPLIES_KEY = "unsentReplies"

/** Saved-state key of the pictures and files picked for the reply. */
private const val ATTACH_REPLY_KEY = "pickedReplyAttachments"

/** Saved-state key of the mark a topic got from its forum card. */
private const val HANDED_MARK_KEY = "handedMark"
