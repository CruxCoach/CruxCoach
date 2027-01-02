package com.cruxcoach.android.communityclient

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.cruxcoach.communityclient.SessionState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/**
 * The room list: sections, filter, favourites and muted rooms, joining and leaving. Builds the
 * whole [CommunityListState]; the screen only shows it and calls back.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class CommunityListViewModel @Inject constructor(
    private val holder: CommunityClientHolder,
) : ViewModel() {
    private val choices = MutableStateFlow(RoomListChoices())

    /** The people picker for a new DM, while open. */
    private val picker = MutableStateFlow<PickerChoices?>(null)

    /** A DM the picker opened, until the screen went there. */
    private val opened = MutableStateFlow<String?>(null)

    /** Words for DM names in the user's language ("+2 more"), from the screen. */
    private val wording = MutableStateFlow(PeopleWording())

    /** "Retry" on the connection line: "Connecting…" shows a moment at least. */
    private val retry = RetryShown(viewModelScope)

    private val built: Flow<CommunityListState> = holder.setup.flatMapLatest {
        val client = holder.client()
        if (client == null) {
            flowOf(CommunityListState(loading = true))
        } else {
            // DMs are named after their people: their profiles are asked for as DMs come in.
            // Each DM with its newest message, as the client has it from the cache before the first list.
            // An own message still in the outbox (offline, sending, not sent) is the DM's newest until the relay's copy comes.
            // With the session: the clock for one waiting for the connection only while there is none.
            val outgoing = combine(client.outbox.items, client.session.state) { items, session -> ownOnItsWay(items, session) }.distinctUntilChanged()
            val looks = combine(
                client.rooms.onEach { r -> client.requestProfiles(r.rooms.flatMap { it.channel.participants }) },
                client.profiles,
                wording,
                combine(client.dmLastMessages, outgoing) { previews, own -> previews to own },
                holder.roomPrefs.map { it.hidden }.distinctUntilChanged(),
            ) { rooms, profiles, words, (previews, own), hidden ->
                dmLooks(rooms.rooms, profiles, client.me, words, previews = previews, hidden = hidden, outgoing = own)
            }
            val people = combine(picker, client.rooms.map { it.people }.distinctUntilChanged(), client.profiles, holder.roomPrefs.map { it.hidden }.distinctUntilChanged(), wording) { chosen, keys, profiles, hidden, words ->
                chosen?.let { buildPicker(pickablePeople(keys, profiles, client.me, hidden, wording = words), it) }
            }
            val dm = combine(looks, people, opened) { l, p, o -> Triple(l, p, o) }
            // Rooms and DMs with unsent text: a pen in their row.
            val drafted = holder.draftsOf(client)?.rooms ?: flowOf(emptySet())
            val chosen = combine(choices, dm, drafted, retry.retrying) { c, d, r, t -> Triple(c, d, r) to t }
            combine(client.rooms, client.unreadRooms, client.session.state, holder.roomPrefs, chosen) { rooms, unread, session, prefs, (made, retrying) ->
                val (choice, d, draftRooms) = made
                val list = buildListState(rooms, unread, prefs, session, choice, dmLooks = d.first, draftRooms = draftRooms)
                list.copy(picker = d.second, openDm = d.third, connection = shownProblem(list.connection, retrying))
            }
        }
    }
        // Built in the background, the client looked up there too: the steps read only their inputs.
        .flowOn(Dispatchers.Default)

    /**
     * The list. Its first state is the client that runs already, as it is now ([listStartState]):
     * the rooms its cache holds in the screen's first frame, never a spinner. Made at the first
     * read, which [stateWith] gives the screen's words, so DMs carry their names in the user's
     * language from that frame on.
     */
    val state: StateFlow<CommunityListState> by lazy {
        val setup = holder.setup.value
        // The favourites, mutes and hidden people as the background reads them ([CommunityClientHolder.roomPrefs]).
        roomListState(viewModelScope, built, holder.running.value, setup, choices.value, wording.value) { holder.roomPrefsFor(setup) }
    }

    /** [state], read first with the screen's [words] ("+2 more" in the user's language). */
    fun stateWith(words: PeopleWording): StateFlow<CommunityListState> {
        setWording(words)
        return state
    }

    fun setFilter(filter: RoomFilter) = choices.update { it.copy(filter = filter) }

    fun toggleMore() = choices.update { it.copy(moreOpen = !it.moreOpen) }

    fun openMenu(channelId: String) = choices.update { it.copy(menuFor = channelId) }

    fun closeMenu() = choices.update { it.copy(menuFor = null) }

    /** On this device only, for the key and community in use. */
    fun setFavorite(channelId: String, on: Boolean) {
        holder.setFavorite(channelId, on)
        closeMenu()
    }

    /** On this device only: the room keeps its count but lights the dot in Settings only for a mention. */
    fun setMuted(channelId: String, on: Boolean) {
        holder.setMuted(channelId, on)
        closeMenu()
    }

    /** On this device only: what the room notifies for ([RoomNotifyLevel]). */
    fun setNotifyLevel(channelId: String, level: RoomNotifyLevel) {
        holder.setNotifyLevel(channelId, level)
        closeMenu()
    }

    fun askLeave(channelId: String) = choices.update { it.copy(menuFor = null, confirmLeave = channelId) }

    fun cancelLeave() = choices.update { it.copy(confirmLeave = null) }

    fun leave(channelId: String) = act(RoomAction.LEAVE, channelId)

    /** A DM out of the list for the user (kind:41012) until someone writes in it. */
    fun hideDm(channelId: String) {
        closeMenu()
        act(RoomAction.HIDE, channelId)
    }

    /** "+" at "Direct": the people picker, with everyone's names asked for. */
    fun startDm() {
        val client = holder.client() ?: return
        client.requestProfiles(client.rooms.value.people)
        picker.value = PickerChoices()
    }

    fun pickerQuery(query: String) = picker.update { it?.copy(query = query) }

    fun togglePick(pubkey: String) = picker.update { it?.toggle(pubkey) }

    fun closePicker() {
        if (picker.value?.busy != true) picker.value = null
    }

    /** Opens the DM with the people picked (or the one the user has with them); the screen goes there. */
    fun openPicked() {
        val client = holder.client() ?: return
        val chosen = picker.value?.takeIf { !it.busy && it.picked.isNotEmpty() } ?: return
        picker.value = chosen.copy(busy = true, error = null)
        viewModelScope.launch {
            val (id, error) = openDmOrError { client.openDm(chosen.picked) }
            if (id != null) {
                picker.value = null
                opened.value = id
            } else {
                picker.update { it?.copy(busy = false, error = error) }
            }
        }
    }

    /** The screen went to the DM the picker opened. */
    fun dmOpened() {
        opened.value = null
    }

    fun setWording(words: PeopleWording) {
        wording.value = words
    }

    fun join(channelId: String) = act(RoomAction.JOIN, channelId)

    fun retryFailed() {
        val failed = choices.value.failure ?: return
        act(failed.action, failed.roomId)
    }

    fun dismissFailure() = choices.update { it.copy(failure = null) }

    /** Every room the user is in is read up to its newest unread message ([com.cruxcoach.communityclient.CommunityClient.markAllRead]). */
    fun markAllRead() {
        holder.client()?.markAllRead()
    }

    /** Offline: connects now instead of waiting for the next try. */
    fun retryConnection() {
        retry.tapped()
        holder.client()?.retryNow()
    }

    /** Pulled down: loads the rooms again; offline, it connects now instead. */
    fun refresh() {
        val client = holder.client() ?: return
        if (client.session.state.value != SessionState.Ready) {
            client.retryNow()
            return
        }
        if (choices.value.refreshing) return
        choices.update { it.copy(refreshing = true) }
        viewModelScope.launch {
            try {
                withTimeoutOrNull(REFRESH_TIMEOUT_MS) { client.refreshRooms() }
            } finally {
                choices.update { it.copy(refreshing = false) }
            }
        }
    }

    /** Joins or leaves; the row's spinner turns until the relay answered, the list follows by itself. */
    private fun act(action: RoomAction, channelId: String) {
        val client = holder.client() ?: return
        if (channelId in choices.value.busy) return
        choices.update { it.copy(busy = it.busy + channelId, failure = null, confirmLeave = null) }
        viewModelScope.launch {
            val error = publishError {
                when (action) {
                    RoomAction.JOIN -> client.joinRoom(channelId)
                    RoomAction.LEAVE -> client.leaveRoom(channelId)
                    RoomAction.HIDE -> client.hideDm(channelId)
                }
            }
            // Left: favourite and mute belonged to that membership.
            if (error == null && action == RoomAction.LEAVE) holder.forgetRoom(channelId)
            choices.update { now ->
                now.copy(busy = now.busy - channelId, failure = error?.let { RoomActionFailure(action, channelId, it) } ?: now.failure)
            }
        }
    }
}

/** How long the pull-down spinner waits for the rooms at most. */
private const val REFRESH_TIMEOUT_MS = 30_000L

/**
 * The dot at Community, for the main menu and the settings screens that show the row. A phone that never
 * joined builds no [CommunityClientHolder], which opens the community key store and reads the app
 * key: the feature's plain preferences say so first ([CommunityPresence]).
 */
@HiltViewModel
class CommunityDotViewModel internal constructor(joined: () -> Boolean, unread: () -> Flow<Boolean>) : ViewModel() {
    @Inject
    constructor(presence: CommunityPresence, holder: dagger.Lazy<CommunityClientHolder>) :
        this(presence::joined, { holder.get().unreadDot })

    val dot: StateFlow<Boolean> = communityDot(joined, unread).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)
}

/** False without a joined community, and [unread] is never made then; otherwise [unread], made and read off the main thread. */
internal fun communityDot(joined: () -> Boolean, unread: () -> Flow<Boolean>): Flow<Boolean> = flow {
    if (joined()) emitAll(unread()) else emit(false)
}.flowOn(Dispatchers.Default)
