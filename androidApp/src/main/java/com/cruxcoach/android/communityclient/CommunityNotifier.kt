package com.cruxcoach.android.communityclient

import android.util.Log
import com.cruxcoach.communityclient.AskGap
import com.cruxcoach.communityclient.CommunityEndpoint
import com.cruxcoach.communityclient.CommunityNotifyCheck
import com.cruxcoach.communityclient.CommunityNotifyPoller
import com.cruxcoach.communityclient.NotifyOutcome
import com.cruxcoach.communityclient.NotifyStateStore
import com.cruxcoach.communityclient.RoomNotice
import com.cruxcoach.communityclient.UnixClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/** The community and the key whose messages notify. */
internal data class NotifyTarget(val endpoint: CommunityEndpoint, val pubkey: String) {
    /** Where its notification state lives, as the read state does: per key and community. */
    val scope: String get() = "$pubkey@${endpoint.host}"
}

/** What the phone lets the app show. */
enum class NotifyPermission { ALLOWED, NOT_ALLOWED, CHANNEL_BLOCKED }

/** What the background check reads from the app; nothing of it names a Quartz type, so tests fake it. */
internal interface CommunityNotifyPort {
    /** The joined community and the key it knows, when the feature is on; null otherwise. */
    fun target(): NotifyTarget?

    /** Signatures need Amber: the background never asks for one. */
    val usesAmber: Boolean

    /** The switch "Benachrichtigungen" (on by default). */
    fun switchOn(): Boolean
    fun permission(): NotifyPermission

    /** The app is on screen: it shows unread itself. */
    suspend fun onScreen(): Boolean
    fun store(target: NotifyTarget): NotifyStateStore

    /** Notification levels, followed and quiet threads, and hidden people of this key and community on this device. */
    fun roomPrefs(target: NotifyTarget): RoomPrefs

    /** The read marks this device keeps (the room list's merged view). */
    fun localMarks(target: NotifyTarget): Map<String, Long>

    /** One check, signed with the target's key on this phone. */
    fun check(target: NotifyTarget): CommunityNotifyCheck
}

/** Where notifications go: the phone's notification shade, or a list in tests. */
internal interface CommunityNoticeSink {
    fun post(target: NotifyTarget, notices: List<RoomNotice>)
    fun cancel(rooms: Set<String>)
    fun cancelAll()
}

/** How a background run of the community leg ended; logged, nothing else. */
internal enum class NotifyRun { OFF, AMBER, SWITCH_OFF, NOT_ALLOWED, ON_SCREEN, TOO_SOON, FIRST_RUN, NO_ROOMS, NO_ANSWER, NOT_MEMBER, CHECKED, TIMEOUT, FAILED }

/**
 * Why nothing of the community may notify now, whichever way it would: Amber (nothing signs
 * without the user), the switch off, or notifications not allowed. Null: they may.
 */
internal fun CommunityNotifyPort.blocked(): NotifyRun? = when {
    usesAmber -> NotifyRun.AMBER
    !switchOn() -> NotifyRun.SWITCH_OFF
    permission() != NotifyPermission.ALLOWED -> NotifyRun.NOT_ALLOWED
    else -> null
}

/**
 * Whether the session may sign in for notifications alone, with no screen asking for it: a
 * community joined with the feature on, no gate holds ([blocked]), and its room list known (none
 * after the relay refused the key, until the app loads one again).
 */
internal fun CommunityNotifyPort.maySignIn(): Boolean {
    val target = target() ?: return false
    return blocked() == null && !store(target).load().rooms.isNullOrEmpty()
}

/**
 * The community leg of the notification worker: every 15 minutes, while the app is not on screen,
 * one short check for mentions and replies, and for every message of the rooms the user set to
 * "all" ([CommunityNotifyPoller], [CommunityNotifyCheck]).
 * It runs only for a joined community with the feature on, a key on this phone (never Amber), the
 * switch on and notifications allowed; otherwise it connects to nothing and signs nothing. It
 * never throws and never logs a message, a name or a room: only how it ended and, switched on for
 * measuring ([CommunityPerf]), how old each notification's newest message is.
 */
class CommunityNotifier internal constructor(
    private val joined: () -> Boolean,
    makeParts: () -> NotifierParts,
    private val legTimeoutMs: Long = LEG_TIMEOUT_MS,
) {
    /** What a run reads and where it posts; made, with the holder, only for a joined community. */
    internal class NotifierParts(val port: CommunityNotifyPort, val sink: CommunityNoticeSink, val clock: UnixClock)

    private val parts by lazy(makeParts)

    internal constructor(port: CommunityNotifyPort, sink: CommunityNoticeSink, clock: UnixClock, legTimeoutMs: Long = LEG_TIMEOUT_MS) :
        this({ true }, { NotifierParts(port, sink, clock) }, legTimeoutMs)

    /**
     * A phone that never joined builds no holder, which would open (and create) the community key
     * store and read the app key every 15 minutes ([CommunityPresence]).
     */
    @Inject
    constructor(presence: CommunityPresence, holder: dagger.Lazy<CommunityClientHolder>) : this(
        presence::joined,
        { holder.get().let { NotifierParts(it.notifyPort, it.notices.sink, it.unixClock) } },
    )

    /**
     * One run; whatever happens, the worker's own result stays as it is. [followUp]: one of the
     * checks shortly after the app left the screen ([CommunityFollowUps]).
     */
    suspend fun run(followUp: Boolean = false) {
        val started = System.nanoTime()
        val outcome = try {
            withTimeoutOrNull(legTimeoutMs) { runGated(followUp) } ?: NotifyRun.TIMEOUT
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The class only: a message could carry content.
            Log.w(TAG, "event=community_notify_error type=${e.javaClass.simpleName}")
            NotifyRun.FAILED
        }
        Log.i(TAG, "event=community_notify outcome=$outcome ms=${(System.nanoTime() - started) / 1_000_000}" + if (followUp) " follow_up=true" else "")
    }

    internal suspend fun runGated(followUp: Boolean = false): NotifyRun {
        if (!joined()) return NotifyRun.OFF
        val port = parts.port
        val sink = parts.sink
        val target = port.target() ?: return NotifyRun.OFF
        val clock = parts.clock
        val poller = CommunityNotifyPoller(port.store(target), clock)
        val blocked = port.blocked()
        if (blocked != null) {
            // Nothing shows now; the next run that may ask starts from then.
            poller.skip(onScreen = false)
            sink.cancelAll()
            return blocked
        }
        if (port.onScreen()) {
            poller.skip(onScreen = true)
            return NotifyRun.ON_SCREEN
        }
        val gap = if (followUp) AskGap(FOLLOW_UP_GAP_SECONDS, FOLLOW_UP_GAP_SECONDS, followUp = true) else AskGap(MIN_GAP_SECONDS, FOLLOW_UP_GAP_SECONDS)
        if (!poller.mayAsk(gap)) return NotifyRun.TOO_SOON
        val prefs = port.roomPrefs(target)
        val plan = poller.poll(port.check(target), prefs.muted, prefs.hidden, port.localMarks(target), prefs.notifyChoices, gap)
        if (plan.outcome == NotifyOutcome.NOT_MEMBER) {
            // The relay refused the key: nothing of that membership shows, and no run asks again
            // until the app loads the room list again.
            sink.cancelAll()
        } else if (plan.cancel.isNotEmpty()) {
            sink.cancel(plan.cancel)
        }
        if (plan.post.isNotEmpty()) {
            sink.post(target, plan.post)
            // For measuring delivery on a phone: each one's age and source, silent unless switched on there.
            CommunityPerf.noticesPosted(plan.post, clock.nowSeconds(), NotifySource.POLL)
        }
        Log.i(TAG, "event=community_notify_plan posted=${plan.post.size} cancelled=${plan.cancel.size}")
        return when (plan.outcome) {
            NotifyOutcome.FIRST_RUN -> NotifyRun.FIRST_RUN
            NotifyOutcome.NO_ROOMS -> NotifyRun.NO_ROOMS
            NotifyOutcome.TOO_SOON -> NotifyRun.TOO_SOON
            NotifyOutcome.NO_ANSWER -> NotifyRun.NO_ANSWER
            NotifyOutcome.NOT_MEMBER -> NotifyRun.NOT_MEMBER
            NotifyOutcome.CHECKED -> NotifyRun.CHECKED
        }
    }

    companion object {
        private const val TAG = "CommunityNotify"

        /** The whole leg, gates to the last notification; the check itself gives up a little earlier. */
        const val LEG_TIMEOUT_MS = 20_000L

        /**
         * A retry of the worker (its other legs failed) or a second run soon after asks nothing
         * again: a regular run waits this long after the last regular check.
         */
        const val MIN_GAP_SECONDS = 10 * 60L

        /**
         * The one exception to [MIN_GAP_SECONDS]: the three follow-ups after the app left the
         * screen ([CommunityFollowUps], at about 1, 3 and 8 minutes) ask when no check connected
         * in the last minute. They are counted apart, so a regular run waits only this long after
         * a follow-up and keeps its 10 minutes after the last regular check: the follow-ups never
         * take the place of the next regular check.
         */
        const val FOLLOW_UP_GAP_SECONDS = 60L
    }
}
