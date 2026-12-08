package com.cruxcoach.android.communityclient

import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What the user marked on this device: favourite rooms on top, muted ones without the dot, and
 * people whose messages are [hidden] in every room ("Hide person").
 */
data class RoomPrefs(
    val favorites: Set<String> = emptySet(),
    val muted: Set<String> = emptySet(),
    val hidden: Set<String> = emptySet(),
)

/**
 * Favourites, muted rooms and hidden people in the feature's own preferences file, one set of
 * entries per community key and host (`<pubkey>@<host>`), like the read state. Local only for
 * now: the Buzz apps keep theirs in a list of their own, which a later step may sync.
 */
internal class RoomPrefsStore(private val prefs: SharedPreferences) {
    private val _changes = MutableStateFlow(0)

    /** Goes up on every change, so a flow can load the prefs again. */
    val changes: StateFlow<Int> = _changes.asStateFlow()

    fun load(scope: String): RoomPrefs = RoomPrefs(
        favorites = prefs.getStringSet(KEY_FAVORITES + scope, null).orEmpty().toSet(),
        muted = prefs.getStringSet(KEY_MUTED + scope, null).orEmpty().toSet(),
        hidden = prefs.getStringSet(KEY_HIDDEN + scope, null).orEmpty().toSet(),
    )

    fun setFavorite(scope: String, channelId: String, on: Boolean) = toggle(KEY_FAVORITES + scope, channelId, on)

    fun setMuted(scope: String, channelId: String, on: Boolean) = toggle(KEY_MUTED + scope, channelId, on)

    /** Hides [pubkey]'s messages in every room on this device, or shows them again. */
    fun setHidden(scope: String, pubkey: String, on: Boolean) = toggle(KEY_HIDDEN + scope, pubkey, on)

    /** The user left [channelId]: neither favourite nor muted any more, so a rejoin starts plain. */
    @Synchronized
    fun forgetRoom(scope: String, channelId: String) {
        val edit = prefs.edit()
        var changed = false
        for (key in listOf(KEY_FAVORITES + scope, KEY_MUTED + scope)) {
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

    /** The community was forgotten on this device: its favourites, muted rooms and hidden people go too. */
    @Synchronized
    fun clear(scope: String) {
        val keys = listOf(KEY_FAVORITES, KEY_MUTED, KEY_HIDDEN).map { it + scope }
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
        prefs.edit().apply { if (next.isEmpty()) remove(key) else putStringSet(key, next) }.apply()
        _changes.value++
    }

    companion object {
        private const val KEY_FAVORITES = "room_favorites:"
        private const val KEY_MUTED = "room_muted:"
        private const val KEY_HIDDEN = "hidden_people:"

        /** Whose prefs: the key the community sees, on that host. Null before a community is joined. */
        fun scopeOf(setup: CommunitySetup): String? {
            val host = setup.joined?.host ?: return null
            val pubkey = setup.pubkey ?: return null
            return "$pubkey@$host"
        }
    }
}
