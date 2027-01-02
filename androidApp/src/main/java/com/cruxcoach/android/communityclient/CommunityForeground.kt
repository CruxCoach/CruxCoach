package com.cruxcoach.android.communityclient

import android.content.Context
import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException

/**
 * The community on the app's way to and from the screen. Back on screen: the follow-up checks that
 * still wait go, and with notifications on and allowed, the community key on this phone (never
 * Amber) and the room list known (the relay did not refuse the key since), the session signs in
 * right away, so messages for rooms not on screen notify at once ([CommunityLiveNotices]) instead
 * of with the next check. A session started this way signs in again on later returns only while
 * that still holds ([CommunitySessionUse]). Off screen, with the same conditions: three follow-up
 * checks at about 1, 3 and 8 minutes ([CommunityFollowUps]); without them (Amber, say) none is
 * planned. Nothing of it on a phone that never joined: no holder is built.
 */
@Singleton
class CommunityForeground internal constructor(
    private val joined: () -> Boolean,
    makeParts: () -> Parts,
    private val followUps: FollowUpScheduler,
    scope: CoroutineScope,
    /** Where the session starts: the holder follows the screen there. */
    private val main: CoroutineContext,
) : DefaultLifecycleObserver {
    /** What it needs of the holder, built only for a joined community. */
    internal class Parts(val port: CommunityNotifyPort, val signIn: () -> Unit)

    private val parts by lazy(makeParts)

    /** On screen or not, as the process lifecycle tells; null before the first start. */
    private val onScreen = MutableStateFlow<Boolean?>(null)

    @Inject
    constructor(presence: CommunityPresence, holder: dagger.Lazy<CommunityClientHolder>, @ApplicationContext context: Context) : this(
        presence::joined,
        { holder.get().let { h -> Parts(h.notifyPort) { h.signInForNotifications() } } },
        CommunityFollowUps(context),
        CoroutineScope(SupervisorJob() + Dispatchers.IO),
        Dispatchers.Main,
    )

    init {
        // Off the main thread, each change in turn; when they come faster, the newest wins, so a
        // quick trip away and back plans nothing.
        scope.launch {
            onScreen.filterNotNull().collect { shown ->
                try {
                    if (shown) started() else stopped()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // The class only; the next change tries again.
                    Log.w(TAG, "event=community_foreground_error type=${e.javaClass.simpleName}")
                }
            }
        }
    }

    override fun onStart(owner: LifecycleOwner) {
        onScreen.value = true
    }

    override fun onStop(owner: LifecycleOwner) {
        onScreen.value = false
    }

    /** Back on screen. */
    internal suspend fun started() {
        if (!joined()) return
        followUps.cancel()
        if (!parts.port.maySignIn()) return
        // On the main thread, after the holder (perhaps built just now) began to follow the screen:
        // if the app left meanwhile, nothing signs in, and the holder knows it is off screen.
        withContext(main) { if (onScreen.value == true) parts.signIn() }
    }

    /** Off screen. */
    internal fun stopped() {
        if (!joined()) return
        if (parts.port.maySignIn()) followUps.schedule() else followUps.cancel()
    }

    private companion object {
        const val TAG = "CommunityNotify"
    }
}
