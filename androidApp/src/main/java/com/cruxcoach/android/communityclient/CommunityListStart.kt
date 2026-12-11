package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.CommunityClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

/**
 * The room list for a screen ([CommunityListViewModel]): what [built] makes in the background,
 * starting from [listStartState] of the client that runs now, so the screen's first frame shows
 * the rooms it holds instead of a spinner.
 */
internal fun roomListState(
    scope: CoroutineScope,
    built: Flow<CommunityListState>,
    running: CommunityClient?,
    setup: CommunitySetup,
    choices: RoomListChoices,
    words: PeopleWording,
    prefs: () -> RoomPrefs,
): StateFlow<CommunityListState> =
    built.stateIn(scope, SharingStarted.WhileSubscribed(5_000), listStartState(running, setup, choices, words, prefs))

/**
 * The room list's first state, made on the caller's thread from what is in memory: it reads no
 * file, opens no key store and makes no client.
 *
 * With [running] the client for the joined key and community (the dot in Settings, a notification
 * or an earlier visit started it), it is that client's list as it is now: the rooms from the
 * cache until the relay's list came, their counts, the user's favourites and mutes ([prefs], read
 * only then) and the connection chip, sorted as the background sorts them. Without one, or with
 * one for another key or community, no rows and no spinner, only "Connecting": the client is made
 * in the background, and the rooms its cache holds follow a moment later.
 */
internal fun listStartState(
    running: CommunityClient?,
    setup: CommunitySetup,
    choices: RoomListChoices,
    words: PeopleWording,
    prefs: () -> RoomPrefs,
): CommunityListState {
    val client = running?.takeIf { setup.enabled && it.endpoint == setup.joined && it.me == setup.pubkey }
        ?: return CommunityListState(connection = ConnectionProblem.CONNECTING)
    val rooms = client.rooms.value
    val looks = dmLooks(rooms.rooms, client.profiles.value, client.me, words)
    return buildListState(rooms, client.unreadRooms.value, prefs(), client.session.state.value, choices, dmLooks = looks)
}
