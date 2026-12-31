package com.cruxcoach.android.communityclient

import android.content.Context
import android.content.SharedPreferences
import com.cruxcoach.android.communityclient.CommunityClientHolder.Companion.KEY_ASK_NAME_PUBKEY
import com.cruxcoach.android.communityclient.CommunityClientHolder.Companion.KEY_ENABLED
import com.cruxcoach.android.communityclient.CommunityClientHolder.Companion.KEY_HOST
import com.cruxcoach.android.communityclient.CommunityClientHolder.Companion.KEY_JOINED_PUBKEY
import com.cruxcoach.android.communityclient.CommunityClientHolder.Companion.KEY_SECURE
import com.cruxcoach.communityclient.CommunityEndpoint
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/**
 * What the feature's plain preferences say, without the community key store or the app key:
 * whether a community is joined with the feature on. The Settings dot and the background check
 * ask it first and build [CommunityClientHolder], which opens that key store, only then, so a
 * phone that never joined gets no community key store and no read of the app key from them.
 */
class CommunityPresence @Inject constructor(@param:ApplicationContext private val context: Context) {
    fun joined(): Boolean = joinedIn(context.getSharedPreferences(CommunityClientHolder.PREFS, Context.MODE_PRIVATE))
}

/**
 * A community is joined with the feature on, as far as the feature's plain preferences tell: what
 * [CommunitySetup.enabled] with [CommunitySetup.joined] needs. Reads no key.
 */
internal fun joinedIn(prefs: SharedPreferences): Boolean =
    prefs.getBoolean(KEY_ENABLED, false) && prefs.getString(KEY_HOST, null) != null &&
        prefs.getString(KEY_JOINED_PUBKEY, null) != null

/**
 * The setup of a phone where no community was joined and no community account exists
 * ([vaultExists] false), from the feature's plain preferences alone: it opens no key store
 * (opening creates one, with its keys in the Android Keystore), writes no mode and reads no app
 * key. Null when there is more to read. Without Amber the own key would be the one the app key
 * derives, which may be a member already, so "Already a member?" connects with it first
 * ([CommunitySetup.canConnect]). The key is made when the user starts joining: the join steps,
 * an invite or "Already a member?".
 */
internal fun neverUsedSetup(prefs: SharedPreferences, vaultExists: Boolean, usesAmber: () -> Boolean): CommunitySetup? {
    if (vaultExists) return null
    if (prefs.getString(KEY_HOST, null) != null || prefs.getString(KEY_JOINED_PUBKEY, null) != null) return null
    if (prefs.getString(PrefsAccountModeStore.KEY_OWN_MEMBER, null) != null) return null
    val mode = prefs.getString(PrefsAccountModeStore.KEY_MODE, null)
    if (mode != null && mode != CommunityAccountMode.OWN.name) return null
    val amber = runCatching(usesAmber).getOrNull()
    return CommunitySetup(
        enabled = prefs.getBoolean(KEY_ENABLED, false),
        joined = null,
        mode = CommunityAccountMode.OWN,
        canConnect = amber == false,
        amber = amber == true,
    )
}

/**
 * The setup as stored: the feature's preferences and the community account ([accounts]). A key
 * store that does not open gives no key, so nothing counts as joined until it opens again.
 */
internal fun storedSetup(prefs: SharedPreferences, accounts: CommunityAccounts, usesAmber: () -> Boolean = { false }): CommunitySetup {
    val host = prefs.getString(KEY_HOST, null)
    val joinedBy = prefs.getString(KEY_JOINED_PUBKEY, null)
    val mode = runCatching { accounts.mode() }.getOrDefault(CommunityAccountMode.OWN)
    val current = runCatching { accounts.currentPubkey() }.getOrNull()
    // A membership belongs to one key; after a switch of mode the user joins again.
    val joined = if (host != null && current != null && joinedBy == current) {
        CommunityEndpoint(host, prefs.getBoolean(KEY_SECURE, true))
    } else {
        null
    }
    return CommunitySetup(
        enabled = prefs.getBoolean(KEY_ENABLED, false),
        joined = joined,
        askName = joined != null && prefs.getString(KEY_ASK_NAME_PUBKEY, null) == joinedBy,
        mode = mode,
        pubkey = current,
        ownIsMember = runCatching { accounts.ownIsMember() }.getOrDefault(false),
        earlierKeys = runCatching { accounts.earlierCount() }.getOrDefault(0),
        hasOwnKey = runCatching { accounts.own() != null }.getOrDefault(false),
        canConnect = mode == CommunityAccountMode.APP_IDENTITY ||
            runCatching { accounts.ownIsMember() || accounts.ownIsDerived() }.getOrDefault(false),
        backup = runCatching { accounts.backup() }.getOrDefault(CommunityKeyBackup.NOT_NEEDED),
        amber = runCatching(usesAmber).getOrDefault(false),
    )
}
