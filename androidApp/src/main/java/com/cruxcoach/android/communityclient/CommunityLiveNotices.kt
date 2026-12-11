package com.cruxcoach.android.communityclient

import android.util.Log
import com.cruxcoach.communityclient.CommunityClient
import com.cruxcoach.communityclient.CommunityEvent
import com.cruxcoach.communityclient.CommunityNotifyPoller
import com.cruxcoach.communityclient.NotifyRoom
import com.cruxcoach.communityclient.NotifyStateStore
import com.cruxcoach.communityclient.UnixClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** What the open app's session gives the notifications; nothing of it names a Quartz type, so tests fake it. */
internal interface LiveNoticeSource {
    /** Messages in the user's rooms as the session gets them, the user's own too. */
    val messages: Flow<CommunityEvent>
    val me: String

    /** Threads the user started or answered, as far as the session saw. */
    fun ownThreads(): Set<String>

    /** The read marks: this device's merged with the user's other devices'. */
    fun marks(): Map<String, Long>

    /** The rooms the user is in, as the session loaded them. */
    fun rooms(): List<NotifyRoom>

    /** Display names of [pubkeys] the session knows or gets within a moment; the others are left out. */
    suspend fun names(pubkeys: Set<String>): Map<String, String>
}

/** The running client as [CommunityLiveNotices] reads it. */
internal class ClientLiveSource(private val client: CommunityClient) : LiveNoticeSource {
    override val messages: Flow<CommunityEvent> get() = client.liveMessages
    override val me: String get() = client.me
    override fun ownThreads(): Set<String> = client.ownThreads.value
    override fun marks(): Map<String, Long> = client.readState.readAt.value
    override fun rooms(): List<NotifyRoom> = notifyRoomsOf(client.rooms.value.rooms)

    override suspend fun names(pubkeys: Set<String>): Map<String, String> {
        val missing = pubkeys - client.profiles.value.keys
        if (missing.isNotEmpty()) {
            // As the background check does: the sender's profile only for a message that notifies.
            client.requestProfiles(missing)
            withTimeoutOrNull(NAME_WAIT_MS) { client.profiles.first { known -> missing.all { it in known } } }
        }
        val profiles = client.profiles.value
        return pubkeys.mapNotNull { key -> profiles[key]?.label?.let { key to it } }.toMap()
    }

    private companion object {
        /** A name the session does not know yet is waited for this long; then the notification goes without it. */
        const val NAME_WAIT_MS = 1_000L
    }
}

/**
 * Notifications while the app is open, and for the minute its session stays after the app left
 * the screen: each message the session gets as it comes notifies exactly when the background check
 * would ([CommunityNotifyPoller.pickLive], the same rules and the user's same choices), with the
 * same notification, and only once, whichever of the two sees it first. Never for the room on
 * screen (also while one of its threads or topics shows): the user sees it there. Nothing with
 * Amber, the switch off or notifications not allowed ([blocked]). It never throws and never logs a
 * message, a name or a room.
 */
internal class CommunityLiveNotices(
    private val target: NotifyTarget,
    private val port: CommunityNotifyPort,
    private val sink: CommunityNoticeSink,
    private val clock: UnixClock,
    /** Where what it notifies counts as notified: the session's own ([CommunityNotices.session]). */
    private val store: NotifyStateStore = port.store(target),
    /** Rooms whose screen shows now. */
    private val onScreen: () -> Set<String>,
) {
    /** Follows [source] until the session ends. */
    suspend fun follow(source: LiveNoticeSource) {
        source.messages.collect { onMessage(source, it) }
    }

    /** One message of [source]; how many notifications it showed or updated. */
    internal suspend fun onMessage(source: LiveNoticeSource, event: CommunityEvent): Int = try {
        show(source, event)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // The class only: a message could carry content.
        Log.w(TAG, "event=community_notify_live_error type=${e.javaClass.simpleName}")
        0
    }

    private suspend fun show(source: LiveNoticeSource, event: CommunityEvent): Int {
        val room = event.channelId ?: return 0
        if (room in onScreen()) return 0
        val prefs = port.roomPrefs(target)
        val poller = CommunityNotifyPoller(store, clock)
        val rooms = source.rooms()
        val items = poller.pickLive(listOf(event), source.me, source.ownThreads(), rooms, source.marks(), prefs.muted, prefs.hidden, prefs.notifyChoices)
        if (items.isEmpty() || port.blocked() != null) return 0
        val names = source.names(items.mapTo(HashSet()) { it.author })
        // Meanwhile opened (the room shows it), turned off, not allowed, or the community or key
        // changed (its state may be gone): nothing shows, and nothing is written.
        if (room in onScreen() || port.blocked() != null || port.target() != target) return 0
        val post = poller.live(items, rooms, source.marks(), names)
        if (post.isNotEmpty()) sink.post(target, post)
        Log.i(TAG, "event=community_notify_live posted=${post.size}")
        return post.size
    }

    private companion object {
        const val TAG = "CommunityNotify"
    }
}
