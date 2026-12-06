package com.cruxcoach.android.communityclient

import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The rooms the user marked on this device: favourites on top, muted ones without the dot. */
data class RoomPrefs(
    val favorites: Set<String> = emptySet(),
    val muted: Set<String> = emptySet(),
)

/**
 * Favourites and muted rooms in the feature's own preferences file, one pair of entries per
 * community key and host (`<pubkey>@<host>`), like the read state. Local only for now: the Buzz
 * apps keep theirs in a list of their own, which a later step may sync.
 */
internal class RoomPrefsStore(private val prefs: SharedPreferences) {
    private val _changes = MutableStateFlow(0)

    /** Goes up on every change, so a flow can load the prefs again. */
    val changes: StateFlow<Int> = _changes.asStateFlow()

    fun load(scope: String): RoomPrefs = RoomPrefs(
        favorites = prefs.getStringSet(KEY_FAVORITES + scope, null).orEmpty().toSet(),
        muted = prefs.getStringSet(KEY_MUTED + scope, null).orEmpty().toSet(),
    )

    fun setFavorite(scope: String, channelId: String, on: Boolean) = toggle(KEY_FAVORITES + scope, channelId, on)

    fun setMuted(scope: String, channelId: String, on: Boolean) = toggle(KEY_MUTED + scope, channelId, on)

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

    /** The community was forgotten on this device: its favourites and muted rooms go too. */
    @Synchronized
    fun clear(scope: String) {
        if (!prefs.contains(KEY_FAVORITES + scope) && !prefs.contains(KEY_MUTED + scope)) return
        prefs.edit().remove(KEY_FAVORITES + scope).remove(KEY_MUTED + scope).apply()
        _changes.value++
    }

    @Synchronized
    private fun toggle(key: String, channelId: String, on: Boolean) {
        // The set SharedPreferences returns must not be changed in place: copy it.
        val current = prefs.getStringSet(key, null).orEmpty().toSet()
        val next = if (on) current + channelId else current - channelId
        if (next == current) return
        prefs.edit().apply { if (next.isEmpty()) remove(key) else putStringSet(key, next) }.apply()
        _changes.value++
    }

    companion object {
        private const val KEY_FAVORITES = "room_favorites:"
        private const val KEY_MUTED = "room_muted:"

        /** Whose prefs: the key the community sees, on that host. Null before a community is joined. */
        fun scopeOf(setup: CommunitySetup): String? {
            val host = setup.joined?.host ?: return null
            val pubkey = setup.pubkey ?: return null
            return "$pubkey@$host"
        }
    }
}
