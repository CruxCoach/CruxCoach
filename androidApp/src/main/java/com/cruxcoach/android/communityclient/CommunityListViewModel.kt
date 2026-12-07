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
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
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

    val state: StateFlow<CommunityListState> = holder.setup.flatMapLatest {
        val client = holder.client()
        if (client == null) {
            flowOf(CommunityListState(loading = true))
        } else {
            combine(client.rooms, client.unreadRooms, client.session.state, holder.roomPrefs, choices) { rooms, unread, session, prefs, chosen ->
                buildListState(rooms, unread, prefs, session, chosen)
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CommunityListState(loading = true))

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

    fun askLeave(channelId: String) = choices.update { it.copy(menuFor = null, confirmLeave = channelId) }

    fun cancelLeave() = choices.update { it.copy(confirmLeave = null) }

    fun leave(channelId: String) = act(RoomAction.LEAVE, channelId)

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
 * The dot at Settings → Community, for the settings screens that show the row. A phone that never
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
