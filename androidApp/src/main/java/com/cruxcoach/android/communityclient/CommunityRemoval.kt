package com.cruxcoach.android.communityclient

import android.content.SharedPreferences

/**
 * The feature's own preferences file as "Remove from device" leaves it. Everything the community
 * kept on this phone goes: the joined community and the switch, the key mode and the confirmed
 * member, the read state of every key and community, favourites, muted rooms and hidden people.
 * Only a clipboard clear still due stays, so a copied key still leaves the clipboard. The keys
 * themselves are in their own encrypted file ([CommunityAccounts.forgetAll]).
 */
internal object CommunityLocalData {
    private val KEEP = setOf(PendingClipClear.KEY_LABEL, PendingClipClear.KEY_DUE)

    fun wipe(prefs: SharedPreferences) {
        val edit = prefs.edit()
        prefs.all.keys.filter { it !in KEEP }.forEach { edit.remove(it) }
        // commit: the next screen reads the file at once.
        check(edit.commit()) { "community data not removed" }
    }
}
