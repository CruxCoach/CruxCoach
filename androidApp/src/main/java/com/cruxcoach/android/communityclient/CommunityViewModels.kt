package com.cruxcoach.android.communityclient

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.cruxcoach.communityclient.ChannelType
import com.cruxcoach.communityclient.ClaimRefusal
import com.cruxcoach.communityclient.ClaimResult
import com.cruxcoach.communityclient.CommunityClient
import com.cruxcoach.communityclient.CommunityException
import com.cruxcoach.communityclient.CommunityInvite
import com.cruxcoach.communityclient.CommunityProfile
import com.cruxcoach.communityclient.ForumView
import com.cruxcoach.communityclient.JoinPolicy
import com.cruxcoach.communityclient.MAX_DISPLAY_NAME_LENGTH
import com.cruxcoach.communityclient.MentionCandidate
import com.cruxcoach.communityclient.Mentions
import com.cruxcoach.communityclient.ProfileBase
import com.cruxcoach.communityclient.PublishResult
import com.cruxcoach.communityclient.RoomListItem
import com.cruxcoach.communityclient.RoomsState
import com.cruxcoach.communityclient.SessionState
import com.cruxcoach.communityclient.StreamTimeline
import com.cruxcoach.communityclient.ThreadRef
import com.cruxcoach.communityclient.ThreadView
import com.cruxcoach.communityclient.relayReasonPrefix
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import javax.inject.Inject

/** The join steps the home screen walks through. */
sealed interface JoinStep {
    /** Waiting for an invite link. */
    data class EnterInvite(val error: JoinError? = null) : JoinStep
    data object LoadingRules : JoinStep

    /** Showing the community rules for [invite]. */
    data class Rules(val invite: CommunityInvite, val policy: JoinPolicy?, val error: JoinError? = null) : JoinStep
    data object Joining : JoinStep
}

/** User-facing join problems; the screen maps them to strings. */
enum class JoinError { BAD_LINK, EXPIRED, USED_UP, INVALID, RATE_LIMITED, SIGN_REFUSED, NETWORK, SERVER, NOT_MEMBER }

/** Why a message, a room join or a name was not saved; the screen maps them to strings. */
enum class PublishError { SIGN_REFUSED, NETWORK, RATE_LIMITED, NOT_ALLOWED, REFUSED, PROFILE_UNAVAILABLE }

/** State of the community home: off, joining, or the room list. */
data class CommunityHomeState(
    val enabled: Boolean,
    val joined: Boolean,
    val join: JoinStep = JoinStep.EnterInvite(),
    val session: SessionState = SessionState.Idle,
    val rooms: RoomsState = RoomsState(),
    val pubkey: String = "",
    val npub: String = "",
    val usesAmber: Boolean = false,
    /** Why the last room join failed, until the next try. */
    val joinRoomError: PublishError? = null,
    /** Just joined: ask for the name people see. */
    val askName: Boolean = false,
    /** Room id → new messages since the user last read it. */
    val unread: Map<String, Long> = emptyMap(),
    /** The user's display name on the community, if set. */
    val myName: String? = null,
    val name: NameEdit = NameEdit(),
    /** Which key the community sees. */
    val mode: CommunityAccountMode = CommunityAccountMode.OWN,
    /** The own key is a member, so "Already a member?" does not offer to replace it. */
    val ownIsMember: Boolean = false,
    /** Keys this device used before, to try when the server does not know the current one. */
    val earlierKeys: Int = 0,
    val account: AccountEdit = AccountEdit(),
)

/** "Already a member?" and the export, while their dialogs are open. */
data class AccountEdit(
    val importing: Boolean = false,
    val importError: AccountImportError? = null,
    /** Keys brought in from this screen; the import dialog closes when this goes up. */
    val importedCount: Int = 0,
    val exporting: Boolean = false,
    /** The own key as ncryptsec while the export dialog shows it (encrypted with the user's password). */
    val exported: String? = null,
    /** The own key as a plain nsec, after the extra tap "for the Buzz app". */
    val exportedNsec: String? = null,
)

/** Why a pasted key was not taken; the screen maps them to strings. */
enum class AccountImportError { INVALID, NEEDS_PASSWORD, WRONG_PASSWORD, FAILED }

/** Setting the display name: the suggestion from the public profile, and the save in progress. */
data class NameEdit(
    val suggested: String = "",
    val saving: Boolean = false,
    val error: PublishError? = null,
    /** Names saved from this screen; a name dialog closes when this goes up. */
    val savedCount: Int = 0,
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class CommunityHomeViewModel @Inject constructor(
    private val holder: CommunityClientHolder,
) : ViewModel() {
    private val join = MutableStateFlow<JoinStep>(JoinStep.EnterInvite())
    private val joinRoomError = MutableStateFlow<PublishError?>(null)
    private val nameEdit = MutableStateFlow(NameEdit())
    private val account = MutableStateFlow(AccountEdit())
    private var suggestionJob: Job? = null

    val state: StateFlow<CommunityHomeState> = holder.setup.flatMapLatest { setup ->
        val client = holder.client()
        val base = CommunityHomeState(
            enabled = setup.enabled,
            joined = client != null,
            pubkey = setup.pubkey.orEmpty(),
            npub = holder.npub,
            usesAmber = holder.usesAmber,
            askName = setup.askName,
            mode = setup.mode,
            ownIsMember = setup.ownIsMember,
            earlierKeys = setup.earlierKeys,
        )
        if (client == null) {
            combine(join, nameEdit, account) { step, name, edit -> base.copy(join = step, name = name, account = edit) }
        } else {
            client.requestProfiles(listOf(client.me))
            val roomsAndUnread = combine(client.rooms, client.unread) { rooms, unread -> rooms to unread }
            val edits = combine(nameEdit, account) { name, edit -> name to edit }
            combine(client.session.state, roomsAndUnread, joinRoomError, client.profiles, edits) { session, (rooms, unread), joinError, profiles, (name, edit) ->
                base.copy(session = session, rooms = rooms, unread = unread, joinRoomError = joinError, myName = profiles[client.me]?.label, name = name, account = edit)
            }
        }
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        // Start from the stored setup, so a member does not see the intro flash by.
        holder.setup.value.let { CommunityHomeState(enabled = it.enabled, joined = it.enabled && it.joined != null) },
    )

    fun setEnabled(enabled: Boolean) = holder.setEnabled(enabled)

    /** Reads the rules for a pasted or opened invite link. */
    fun useInvite(text: String) {
        val invite = CommunityInvite.parse(text)
        if (invite == null) {
            join.value = JoinStep.EnterInvite(JoinError.BAD_LINK)
            return
        }
        join.value = JoinStep.LoadingRules
        viewModelScope.launch {
            join.value = runCatching { holder.joinSteps(invite.endpoint).rules() }
                .fold({ JoinStep.Rules(invite, it) }, { JoinStep.EnterInvite(JoinError.NETWORK) })
        }
    }

    /** Accepts the rules shown and claims the invite. */
    fun acceptAndJoin(ageConfirmed: Boolean) {
        val step = join.value as? JoinStep.Rules ?: return
        join.value = JoinStep.Joining
        viewModelScope.launch {
            val result = runCatching { holder.inviteSteps(step.invite.endpoint).join(step.invite, step.policy, ageConfirmed) }
            val error = result.fold(
                onSuccess = { claim ->
                    when (claim) {
                        is ClaimResult.Joined -> null
                        is ClaimResult.Refused -> when (claim.reason) {
                            ClaimRefusal.EXPIRED -> JoinError.EXPIRED
                            ClaimRefusal.EXHAUSTED -> JoinError.USED_UP
                            ClaimRefusal.RATE_LIMITED -> JoinError.RATE_LIMITED
                            else -> JoinError.INVALID
                        }
                    }
                },
                onFailure = {
                    when (it) {
                        is java.io.IOException -> JoinError.NETWORK
                        // The server answered but refused (e.g. the rules changed meanwhile).
                        is CommunityException -> JoinError.SERVER
                        else -> JoinError.SIGN_REFUSED
                    }
                },
            )
            if (error == null) {
                join.value = JoinStep.EnterInvite()
                // A key that was a member already has its name here; asking again would overwrite it.
                val newMember = (result.getOrNull() as? ClaimResult.Joined)?.alreadyMember == false
                holder.markJoined(step.invite.endpoint, askName = newMember, confirmed = result.getOrNull() is ClaimResult.Joined)
            } else {
                join.value = step.copy(error = error)
            }
        }
    }

    /** For keys that are already members: connect to the CruxCoach community directly. */
    fun connectAsMember() {
        // Fails only if the stored community key cannot be read; then the screen stays as it is.
        runCatching { holder.markJoined(CommunityClientHolder.DEFAULT_COMMUNITY) }
    }

    /** "Already a member?": takes the key from the Buzz app as the own community account and connects. */
    fun importAccount(input: String, password: String?) {
        if (account.value.importing) return
        account.update { it.copy(importing = true, importError = null) }
        viewModelScope.launch {
            val error = withContext(Dispatchers.Default) {
                when (val pasted = parsePastedKey(input, password)) {
                    is PastedKey.Secret -> runCatching { holder.importAccount(pasted.secret) }.fold({ null }, { AccountImportError.FAILED })
                    PastedKey.NeedsPassword -> AccountImportError.NEEDS_PASSWORD
                    PastedKey.WrongPassword -> AccountImportError.WRONG_PASSWORD
                    PastedKey.Invalid -> AccountImportError.INVALID
                }
            }
            account.update { it.copy(importing = false, importError = error, importedCount = it.importedCount + if (error == null) 1 else 0) }
        }
    }

    fun clearImportError() {
        account.update { it.copy(importError = null) }
    }

    /** Encrypts the own community key with [password] for the export dialog (scrypt, so off the main thread). */
    fun exportAccount(password: String) {
        if (account.value.exporting) return
        account.update { it.copy(exporting = true, exported = null) }
        viewModelScope.launch {
            val text = withContext(Dispatchers.Default) { runCatching { holder.exportAccount(password) }.getOrNull() }
            account.update { it.copy(exporting = false, exported = text) }
        }
    }

    /** Shows the own key as a plain nsec, the only form the Buzz app reads. */
    fun showNsec() {
        viewModelScope.launch {
            val nsec = withContext(Dispatchers.Default) { runCatching { holder.exportAccountNsec() }.getOrNull() }
            account.update { it.copy(exportedNsec = nsec) }
        }
    }

    fun closeExport() {
        account.update { it.copy(exporting = false, exported = null, exportedNsec = null) }
    }

    /** Uses the CruxCoach identity instead of the own community account, or back. */
    fun setUseAppIdentity(use: Boolean) =
        holder.setAccountMode(if (use) CommunityAccountMode.APP_IDENTITY else CommunityAccountMode.OWN)

    fun backToInvite() {
        join.value = JoinStep.EnterInvite()
    }

    /** Leaves the joined state on this device, e.g. after "not a member". */
    fun forgetCommunity() = holder.forgetCommunity()

    /** "Not a member": tries the community key this device used before. */
    fun useEarlierAccount() {
        // Fails only if a stored key cannot be read; then the screen stays as it is.
        runCatching { holder.useEarlierAccount() }
    }

    fun refreshRooms() {
        val client = holder.client() ?: return
        viewModelScope.launch { client.refreshRooms() }
    }

    /** Looks up the name to suggest in the public profile, once per screen (again after a miss). */
    fun loadSuggestion() {
        if (suggestionJob?.isActive == true || nameEdit.value.suggested.isNotEmpty()) return
        suggestionJob = viewModelScope.launch {
            val found = runCatching { holder.publicProfile() }.getOrNull() as? PublicProfile.Found
            nameEdit.update { it.copy(suggested = found?.name.orEmpty().take(MAX_DISPLAY_NAME_LENGTH)) }
        }
    }

    /** Publishes [name] as the user's display name on the community. */
    fun saveName(name: String) {
        val client = holder.client() ?: return
        if (nameEdit.value.saving) return
        nameEdit.update { it.copy(saving = true, error = null) }
        viewModelScope.launch {
            val error = publishError { client.setDisplayName(name, firstBase = ::firstProfileBase) }
            nameEdit.update { it.copy(saving = false, error = error, savedCount = it.savedCount + if (error == null) 1 else 0) }
            if (error == null) holder.nameAsked()
        }
    }

    /** The first community profile starts from the public one, so it loses nothing if it travels. */
    private suspend fun firstProfileBase(): ProfileBase? = when (val profile = holder.publicProfile()) {
        is PublicProfile.Found -> profile.base
        PublicProfile.None -> null
        PublicProfile.Unavailable -> throw PublicProfileUnavailableException()
    }

    fun skipName() = holder.nameAsked()

    fun clearNameError() {
        nameEdit.update { it.copy(error = null) }
    }

    fun joinRoom(channelId: String) {
        val client = holder.client() ?: return
        joinRoomError.value = null
        viewModelScope.launch { joinRoomError.value = publishError { client.joinRoom(channelId) } }
    }
}

/** A room screen: stream timeline or forum topics, plus what the user may do there. */
data class CommunityRoomState(
    val room: RoomListItem? = null,
    val isForum: Boolean = false,
    val stream: StreamTimeline = StreamTimeline(),
    val forum: ForumView = ForumView(),
    val profiles: Map<String, CommunityProfile> = emptyMap(),
    val me: String = "",
    val sending: Boolean = false,
    val sendError: PublishError? = null,
    /** Messages sent from this screen; the composer clears its text when this goes up. */
    val sentCount: Int = 0,
    val joining: Boolean = false,
    /** The outcome of the last reaction, edit, deletion or report, until it was shown. */
    val feedback: ActionFeedback? = null,
    /** Room members, for `@` mentions. */
    val members: List<String> = emptyList(),
)

@HiltViewModel
class CommunityRoomViewModel @Inject constructor(
    holder: CommunityClientHolder,
    savedState: SavedStateHandle,
) : ViewModel() {
    val channelId: String = checkNotNull(savedState["channelId"])
    private val isForum: Boolean = savedState.get<String>("type") == ChannelType.FORUM.wire
    private val client: CommunityClient? = holder.client()
    private val local = MutableStateFlow(CommunityRoomState(isForum = isForum, me = client?.me.orEmpty()))
    val actions = CommunityMessageActions(client, channelId, viewModelScope)
    private val olderRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Loads the next older page when the user scrolls to the oldest message. */
    fun loadOlder() {
        olderRequests.tryEmit(Unit)
    }

    init {
        // Read the state only after the members arrived: the load can take seconds, and a copy of
        // the state from before it would undo a send that finished meanwhile.
        client?.let { c ->
            c.roomOpened(channelId)
            viewModelScope.launch {
                val members = loadMembers(c, channelId)
                local.update { it.copy(members = members) }
            }
        }
    }

    override fun onCleared() {
        client?.roomClosed(channelId)
    }

    /**
     * The room's timeline on screen counts as read up to its newest top-level message. A forum's
     * topic list reads it through its last activity, comments included, as the Buzz phone app
     * does (channel_detail_page.dart `_openReadTimestamp`). Newer thread replies are read in
     * their thread.
     */
    private fun markRead(c: CommunityClient, stream: StreamTimeline, forum: ForumView) {
        val newest = if (isForum) {
            forum.newestAt.takeIf { !forum.loading }
        } else {
            stream.messages.maxOfOrNull { it.createdAt }.takeIf { !stream.loading }
        }
        newest?.let { c.markRead(channelId, it) }
    }

    val state: StateFlow<CommunityRoomState> = run {
        val c = client ?: return@run local.asStateFlow()
        val room = c.rooms.map { s -> s.rooms.firstOrNull { it.channel.id == channelId } }.distinctUntilChanged()
        val content: Flow<Pair<StreamTimeline, ForumView>> =
            if (isForum) c.forum(channelId).map { StreamTimeline(loading = false) to it }
            else c.streamTimeline(channelId, older = olderRequests).map { it to ForumView(loading = false) }
        combine(content.onEach { (s, f) -> requestAuthors(c, s, f); markRead(c, s, f) }, room, c.profiles, local, actions.feedback) { (s, f), item, profiles, l, feedback ->
            l.copy(room = item, stream = s, forum = f, profiles = profiles, feedback = feedback)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), local.value)
    }

    private fun requestAuthors(c: CommunityClient, stream: StreamTimeline, forum: ForumView) {
        // A notice is signed by the relay; the people it names are actor and target.
        val authors = stream.messages.flatMap { it.notice?.pubkeys ?: listOf(it.author) } +
            stream.threads.values.flatMap { it.participants } + forum.posts.map { it.author }
        c.requestProfiles(authors.distinct())
    }

    fun send(text: String, chosen: List<MentionCandidate>) {
        val c = client ?: return
        if (local.value.sending) return
        val mentions = Mentions.recipients(text, chosen, local.value.members.toSet())
        local.update { it.copy(sending = true, sendError = null) }
        viewModelScope.launch {
            val error = publishError {
                if (isForum) c.createForumPost(channelId, text, mentions) else c.sendMessage(channelId, text, mentions = mentions)
            }
            local.update { it.copy(sending = false, sendError = error, sentCount = it.sentCount + if (error == null) 1 else 0) }
        }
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
}

/** A thread: head, replies, and the reply composer. */
data class CommunityThreadState(
    val thread: ThreadView = ThreadView(),
    val isForum: Boolean = false,
    val room: RoomListItem? = null,
    val profiles: Map<String, CommunityProfile> = emptyMap(),
    val me: String = "",
    val sending: Boolean = false,
    val sendError: PublishError? = null,
    /** Replies sent from this screen; the composer clears its text when this goes up. */
    val sentCount: Int = 0,
    /** The outcome of the last reaction, edit, deletion or report, until it was shown. */
    val feedback: ActionFeedback? = null,
    /** Room members, for `@` mentions. */
    val members: List<String> = emptyList(),
)

@HiltViewModel
class CommunityThreadViewModel @Inject constructor(
    holder: CommunityClientHolder,
    savedState: SavedStateHandle,
) : ViewModel() {
    private val channelId: String = checkNotNull(savedState["channelId"])
    private val rootId: String = checkNotNull(savedState["rootId"])
    private val isForum: Boolean = savedState.get<String>("type") == ChannelType.FORUM.wire
    private val client: CommunityClient? = holder.client()
    private val local = MutableStateFlow(CommunityThreadState(isForum = isForum, me = client?.me.orEmpty()))
    val actions = CommunityMessageActions(client, channelId, viewModelScope)
    private val olderRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Loads earlier replies of a long thread. */
    fun loadOlder() {
        olderRequests.tryEmit(Unit)
    }

    init {
        // Read the state only after the members arrived: the load can take seconds, and a copy of
        // the state from before it would undo a send that finished meanwhile.
        client?.let { c ->
            viewModelScope.launch {
                val members = loadMembers(c, channelId)
                local.update { it.copy(members = members) }
            }
        }
    }

    val state: StateFlow<CommunityThreadState> = run {
        val c = client ?: return@run local.asStateFlow()
        val room = c.rooms.map { s -> s.rooms.firstOrNull { it.channel.id == channelId } }.distinctUntilChanged()
        combine(
            c.thread(channelId, rootId, older = olderRequests).onEach { t ->
                c.requestProfiles(listOfNotNull(t.root?.author) + t.replies.map { it.author })
                // The replies (in a forum: comments) on screen are read, as the Buzz apps mark a thread they show.
                if (!t.loading) t.replies.maxOfOrNull { it.createdAt }?.let { c.markThreadRead(rootId, it) }
            },
            room,
            c.profiles,
            local,
            actions.feedback,
        ) { thread, item, profiles, l, feedback -> l.copy(thread = thread, room = item, profiles = profiles, feedback = feedback) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), local.value)
    }

    fun reply(text: String, chosen: List<MentionCandidate>) {
        val c = client ?: return
        if (local.value.sending) return
        val mentions = Mentions.recipients(text, chosen, local.value.members.toSet())
        local.update { it.copy(sending = true, sendError = null) }
        viewModelScope.launch {
            val error = publishError {
                if (isForum) c.commentOnForumPost(channelId, rootId, text, mentions)
                else c.sendMessage(channelId, text, ThreadRef(rootId, rootId), mentions)
            }
            local.update { it.copy(sending = false, sendError = error, sentCount = it.sentCount + if (error == null) 1 else 0) }
        }
    }
}

/** The room's members, with their profiles requested for the mention suggestions; empty on failure. */
private suspend fun loadMembers(client: CommunityClient, channelId: String): List<String> {
    val members = try {
        client.roomMembers(channelId).map { it.pubkey }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        emptyList()
    }
    client.requestProfiles(members)
    return members
}

/** Null when the relay accepted the event, else why not (relay refusal, connection, or signer). */
internal suspend fun publishError(block: suspend () -> PublishResult): PublishError? =
    try {
        block().let { if (it.accepted) null else publishErrorOf(it.message) }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: PublicProfileUnavailableException) {
        PublishError.PROFILE_UNAVAILABLE
    } catch (e: CommunityException) {
        // offline, timeout, or a query the relay closed ("closed: <reason>")
        publishErrorOf(e.message.orEmpty().removePrefix("closed:").trim())
    } catch (e: java.io.IOException) {
        PublishError.NETWORK
    } catch (e: Exception) {
        // As in the join flow: anything else comes from the signer, e.g. a refusal in Amber.
        PublishError.SIGN_REFUSED
    }

/** The relay's machine-readable prefix (NIP-01) decides which text the user sees. */
internal fun publishErrorOf(message: String): PublishError = when (relayReasonPrefix(message)) {
    "offline", "timeout", "auth-required" -> PublishError.NETWORK
    "rate-limited" -> PublishError.RATE_LIMITED
    "restricted", "blocked" -> PublishError.NOT_ALLOWED
    else -> PublishError.REFUSED
}
