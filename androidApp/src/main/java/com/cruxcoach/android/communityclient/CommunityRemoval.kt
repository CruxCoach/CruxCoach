package com.cruxcoach.android.communityclient

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.CoroutineScope

/**
 * The feature's own preferences file as "Remove from device" leaves it. Everything the community
 * kept on this phone goes: the joined community and the switch, the confirmed member, the read
 * state of every key and community, favourites, muted rooms and hidden people. Two things stay:
 * the identity choice, so a join with the CruxCoach identity does not make a second account, and a
 * clipboard clear still due, so a copied key still leaves the clipboard. The keys themselves are
 * in their own encrypted file ([CommunityAccounts.forgetAll]).
 */
internal object CommunityLocalData {
    private val KEEP = setOf(PrefsAccountModeStore.KEY_MODE, PendingClipClear.KEY_LABEL, PendingClipClear.KEY_DUE)

    fun wipe(prefs: SharedPreferences) {
        val edit = prefs.edit()
        prefs.all.keys.filter { it !in KEEP }.forEach { edit.remove(it) }
        // commit: the next screen reads the file at once.
        check(edit.commit()) { "community data not removed" }
    }

    /**
     * The media "Remove from device" leaves: none. The [open] store's images in memory, downloads
     * and read token go, and the media folders of every community under the cache directory.
     */
    fun wipeMedia(context: Context, open: CommunityMediaStore?) {
        open?.wipe()
        CommunityMediaStore.wipeAll(context)
    }

    /**
     * The offline caches "Remove from device", "Leave" and forgetting the community leave: none, of
     * any community key on this phone. Deleted off the main thread, after the open file closed
     * ([SqlCommunityCache.close] goes first on the same queue).
     */
    fun wipeCaches(context: Context, scope: CoroutineScope) = CommunityCacheFiles.deleteAllLater(context, scope)
}
