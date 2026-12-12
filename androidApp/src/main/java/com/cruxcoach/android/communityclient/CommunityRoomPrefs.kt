package com.cruxcoach.android.communityclient

import android.content.SharedPreferences
import com.cruxcoach.communityclient.NotifyChoices
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What a room notifies for, as the user chose on this device: [ALL] every message that shows in
 * its timeline, [MENTIONS] (the default) what names the user and the replies in the user's
 * threads, [MUTED] only what names the user, and no dot.
 */
enum class RoomNotifyLevel { ALL, MENTIONS, MUTED }

/**
 * What the user marked on this device: favourite rooms on top, muted ones without the dot, and
 * people whose messages are [hidden] in every room ("Hide person"). For notifications also the
 * rooms set to "all" ([loud]), the threads and forum topics [followed] without having written
 * there, and those kept quiet ([quietThreads]).
 */
data class RoomPrefs(
    val favorites: Set<String> = emptySet(),
    val muted: Set<String> = emptySet(),
    val hidden: Set<String> = emptySet(),
    val loud: Set<String> = emptySet(),
    val followed: Set<String> = emptySet(),
    val quietThreads: Set<String> = emptySet(),
) {
    /** The level of [channelId]; mute wins should both sets ever name it. */
    fun levelOf(channelId: String): RoomNotifyLevel = when (channelId) {
        in muted -> RoomNotifyLevel.MUTED
        in loud -> RoomNotifyLevel.ALL
        else -> RoomNotifyLevel.MENTIONS
    }

    /**
     * The user follows the thread [rootId]: it is one the user wrote in ([mine]) or one followed
     * by hand, and it is not kept quiet.
     */
    fun follows(rootId: String, mine: Boolean): Boolean = rootId !in quietThreads && (mine || rootId in followed)

    /** The same choices as the background check takes them. */
    val notifyChoices: NotifyChoices get() = NotifyChoices(allRooms = loud, followed = followed, quietThreads = quietThreads)
}

/**
 * Favourites, notification levels, followed and quiet threads, and hidden people in the feature's
 * own preferences file, one set of entries per community key and host (`<pubkey>@<host>`), like
 * the read state. Local only for now: the Buzz apps keep theirs in a list of their own, which a
 * later step may sync. [now]: unix seconds, to keep the newest thread choices when there are many.
 */
internal class RoomPrefsStore(
    private val prefs: SharedPreferences,
    private val now: () -> Long = { System.currentTimeMillis() / 1000 },
) {
    private val _changes = MutableStateFlow(0)

    /** Goes up on every change, so a flow can load the prefs again. */
    val changes: StateFlow<Int> = _changes.asStateFlow()

    fun load(scope: String): RoomPrefs = RoomPrefs(
        favorites = prefs.getStringSet(KEY_FAVORITES + scope, null).orEmpty().toSet(),
        muted = prefs.getStringSet(KEY_MUTED + scope, null).orEmpty().toSet(),
        hidden = prefs.getStringSet(KEY_HIDDEN + scope, null).orEmpty().toSet(),
        loud = prefs.getStringSet(KEY_LOUD + scope, null).orEmpty().toSet(),
        followed = threads(KEY_FOLLOWED + scope).keys,
        quietThreads = threads(KEY_QUIET + scope).keys,
    )

    fun setFavorite(scope: String, channelId: String, on: Boolean) = toggle(KEY_FAVORITES + scope, channelId, on)

    /** Mute on or off (a DM's menu); off only takes the mute away, whatever the room's level is. */
    fun setMuted(scope: String, channelId: String, on: Boolean) =
        if (on) setLevel(scope, channelId, RoomNotifyLevel.MUTED) else toggle(KEY_MUTED + scope, channelId, false)

    /** What [channelId] notifies for; one level per room. */
    @Synchronized
    fun setLevel(scope: String, channelId: String, level: RoomNotifyLevel) {
        val muted = prefs.getStringSet(KEY_MUTED + scope, null).orEmpty().toSet()
        val loud = prefs.getStringSet(KEY_LOUD + scope, null).orEmpty().toSet()
        val nextMuted = if (level == RoomNotifyLevel.MUTED) muted + channelId else muted - channelId
        val nextLoud = if (level == RoomNotifyLevel.ALL) loud + channelId else loud - channelId
        if (nextMuted == muted && nextLoud == loud) return
        prefs.edit().apply {
            put(KEY_MUTED + scope, nextMuted)
            put(KEY_LOUD + scope, nextLoud)
        }.apply()
        _changes.value++
    }

    /**
     * Follows the thread or forum topic [rootId], or stops. [mine]: the user wrote there, so it is
     * followed without a choice: stopping keeps it quiet, and following again only lifts that. A
     * thread of others is followed by hand, and stopping only takes that back, so a later reply
     * of the user's follows it again.
     */
    @Synchronized
    fun setThreadFollowed(scope: String, rootId: String, follow: Boolean, mine: Boolean) {
        val followed = threads(KEY_FOLLOWED + scope)
        val quiet = threads(KEY_QUIET + scope)
        val at = now()
        val nextFollowed = if (follow && !mine) followed + (rootId to (followed[rootId] ?: at)) else followed - rootId
        val nextQuiet = if (!follow && mine) quiet + (rootId to (quiet[rootId] ?: at)) else quiet - rootId
        if (nextFollowed == followed && nextQuiet == quiet) return
        prefs.edit().apply {
            put(KEY_FOLLOWED + scope, encode(nextFollowed))
            put(KEY_QUIET + scope, encode(nextQuiet))
        }.apply()
        _changes.value++
    }

    /** Hides [pubkey]'s messages in every room on this device, or shows them again. */
    fun setHidden(scope: String, pubkey: String, on: Boolean) = toggle(KEY_HIDDEN + scope, pubkey, on)

    /**
     * The user left [channelId]: neither favourite nor muted or "all" any more, so a rejoin starts
     * plain. Thread choices are kept by thread, not by room: they stay, and say nothing while the
     * user is not in the room.
     */
    @Synchronized
    fun forgetRoom(scope: String, channelId: String) {
        val edit = prefs.edit()
        var changed = false
        for (key in listOf(KEY_FAVORITES + scope, KEY_MUTED + scope, KEY_LOUD + scope)) {
            val current = prefs.getStringSet(key, null).orEmpty().toSet()
            if (channelId !in current) continue
            val next = current - channelId
            if (next.isEmpty()) edit.remove(key) else edit.putStringSet(key, next)
            changed = true
        }
        if (!changed) return
        edit.apply()
        _changes.value++
    }

    /** The community was forgotten on this device: everything the user marked there goes too. */
    @Synchronized
    fun clear(scope: String) {
        val keys = listOf(KEY_FAVORITES, KEY_MUTED, KEY_HIDDEN, KEY_LOUD, KEY_FOLLOWED, KEY_QUIET).map { it + scope }
        if (keys.none(prefs::contains)) return
        prefs.edit().apply { keys.forEach(::remove) }.apply()
        _changes.value++
    }

    @Synchronized
    private fun toggle(key: String, value: String, on: Boolean) {
        // The set SharedPreferences returns must not be changed in place: copy it.
        val current = prefs.getStringSet(key, null).orEmpty().toSet()
        val next = if (on) current + value else current - value
        if (next == current) return
        prefs.edit().apply { put(key, next) }.apply()
        _changes.value++
    }

    private fun SharedPreferences.Editor.put(key: String, values: Set<String>) {
        if (values.isEmpty()) remove(key) else putStringSet(key, values)
    }

    /** Thread id → when it was chosen (unix seconds), from entries `<id>@<seconds>`. */
    private fun threads(key: String): Map<String, Long> =
        prefs.getStringSet(key, null).orEmpty().mapNotNull { entry ->
            val at = entry.substringAfterLast(SEPARATOR, "").toLongOrNull() ?: return@mapNotNull null
            entry.substringBeforeLast(SEPARATOR).takeIf { it.isNotEmpty() }?.let { it to at }
        }.toMap()

    /** The newest [MAX_THREADS] choices; older ones fall back to the default. */
    private fun encode(threads: Map<String, Long>): Set<String> =
        threads.entries.sortedWith(compareByDescending<Map.Entry<String, Long>> { it.value }.thenBy { it.key })
            .take(MAX_THREADS)
            .mapTo(HashSet()) { "${it.key}$SEPARATOR${it.value}" }

    companion object {
        private const val KEY_FAVORITES = "room_favorites:"
        private const val KEY_MUTED = "room_muted:"
        private const val KEY_HIDDEN = "hidden_people:"
        private const val KEY_LOUD = "room_notify_all:"
        private const val KEY_FOLLOWED = "threads_followed:"
        private const val KEY_QUIET = "threads_quiet:"
        private const val SEPARATOR = "@"

        /** Thread choices kept per list; a thread is an event id, so this stays well under 100 KB. */
        const val MAX_THREADS = 500

        /** Whose prefs: the key the community sees, on that host. Null before a community is joined. */
        fun scopeOf(setup: CommunitySetup): String? {
            val host = setup.joined?.host ?: return null
            val pubkey = setup.pubkey ?: return null
            return "$pubkey@$host"
        }
    }
}
