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
 * notification show the rooms sooner. The app left the screen (MainActivity stopped, not only
 * turned): a file opened ahead and not taken closes at once ([CommunityClientHolder.offScreen]),
 * so none stays open off screen. All of it off the main thread, one step after the other in the
 * order asked, the check whether a community is joined too; on a phone that never joined, nothing
 * more than that check runs and no holder is built. Errors stay here: the client opens the file
 * itself then.
 */
@Singleton
class CommunityAhead internal constructor(
    private val joined: () -> Boolean,
    private val prebuild: () -> Unit,
    private val leave: () -> Unit,
    /** One step at a time, in the order asked: a quick leave closes what the start before opened. */
    private val scope: CoroutineScope,
) {
    @Inject
    constructor(presence: CommunityPresence, holder: dagger.Lazy<CommunityClientHolder>) : this(
        presence::joined,
        { holder.get().prebuild() },
        { holder.get().offScreen() },
        CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1)),
    )

    /** On screen, as the activity said last. */
    @Volatile
    private var shown = false

    /** A file may have been opened ahead (the holder was asked): only then is there one to close. */
    @Volatile
    private var asked = false

    /** The app shows now. */
    fun onScreen() {
        shown = true
        step {
            // Gone again before this step ran: nothing to open.
            if (shown && joined()) {
                asked = true
                prebuild()
            }
        }
    }

    /** The app no longer shows. */
    fun offScreen() {
        shown = false
        step { if (asked) leave() }
    }

    private fun step(work: () -> Unit) {
        scope.launch {
            try {
                work()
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
