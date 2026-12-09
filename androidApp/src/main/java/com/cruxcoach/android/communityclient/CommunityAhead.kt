package com.cruxcoach.android.communityclient

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException

/**
 * The app came to the screen (MainActivity started): with a community joined, its cache file opens
 * ahead of the client ([CommunityClientHolder.prebuild]), so Settings → Community and a tapped
 * notification show the rooms sooner. All of it off the main thread, the check whether a community
 * is joined too; on a phone that never joined, nothing more than that check runs and no holder is
 * built. Off screen nothing starts. Errors stay here: the client opens the file itself then.
 */
@Singleton
class CommunityAhead internal constructor(
    private val joined: () -> Boolean,
    private val prebuild: () -> Unit,
    private val scope: CoroutineScope,
) {
    @Inject
    constructor(presence: CommunityPresence, holder: dagger.Lazy<CommunityClientHolder>) : this(
        presence::joined,
        { holder.get().prebuild() },
        CoroutineScope(SupervisorJob() + Dispatchers.Default),
    )

    /** The app shows now. */
    fun onScreen() {
        scope.launch {
            try {
                if (joined()) prebuild()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The class only, never what failed to open.
                Log.w(TAG, "event=cache_ahead_error type=${e.javaClass.simpleName}")
            }
        }
    }

    private companion object {
        const val TAG = "CommunityClient"
    }
}
