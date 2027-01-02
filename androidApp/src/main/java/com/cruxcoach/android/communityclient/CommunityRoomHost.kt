package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.CommunityClient
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * What a room's or a thread's view model takes from [CommunityClientHolder]: the client, the stores
 * kept for it and the user's choices for rooms. Its own type so the view models also run in a JVM
 * test, without the holder (the test JVM cannot load the holder's signer types).
 */
internal interface CommunityRoomHost {
    fun client(): CommunityClient?
    fun media(): CommunityMediaStore?
    fun placesOf(running: CommunityClient?): TimelinePlaces?
    fun draftsOf(running: CommunityClient?): CommunityDrafts?
    val setup: StateFlow<CommunitySetup>
    val roomPrefs: Flow<RoomPrefs>
    fun roomPrefsFor(setup: CommunitySetup): RoomPrefs
    fun roomOpened(channelId: String)
    fun roomOnScreen(channelId: String, shown: Boolean)
    fun knownRoomName(channelId: String): String?
    fun setNotifyLevel(channelId: String, level: RoomNotifyLevel)
    fun setThreadFollowed(rootId: String, follow: Boolean, mine: Boolean)
    fun setHidden(pubkey: String, on: Boolean)
    fun handTopicMark(rootId: String, mark: Long)
    fun takeTopicMark(rootId: String): Long?
}

/** The holder as a room's or a thread's view model takes it. */
internal fun CommunityClientHolder.roomHost(): CommunityRoomHost {
    val holder = this
    return object : CommunityRoomHost {
        override fun client() = holder.client()
        override fun media() = holder.media()
        override fun placesOf(running: CommunityClient?) = holder.placesOf(running)
        override fun draftsOf(running: CommunityClient?) = holder.draftsOf(running)
        override val setup get() = holder.setup
        override val roomPrefs get() = holder.roomPrefs
        override fun roomPrefsFor(setup: CommunitySetup) = holder.roomPrefsFor(setup)
        override fun roomOpened(channelId: String) = holder.roomOpened(channelId)
        override fun roomOnScreen(channelId: String, shown: Boolean) = holder.roomOnScreen(channelId, shown)
        override fun knownRoomName(channelId: String) = holder.knownRoomName(channelId)
        override fun setNotifyLevel(channelId: String, level: RoomNotifyLevel) = holder.setNotifyLevel(channelId, level)
        override fun setThreadFollowed(rootId: String, follow: Boolean, mine: Boolean) = holder.setThreadFollowed(rootId, follow, mine)
        override fun setHidden(pubkey: String, on: Boolean) = holder.setHidden(pubkey, on)
        override fun handTopicMark(rootId: String, mark: Long) = holder.handTopicMark(rootId, mark)
        override fun takeTopicMark(rootId: String) = holder.takeTopicMark(rootId)
    }
}
