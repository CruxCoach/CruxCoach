package com.cruxcoach.android.communityclient

import android.content.SharedPreferences
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.cruxcoach.communityclient.CommunityNotifyCheck
import com.cruxcoach.communityclient.CommunityNotifyPoller
import com.cruxcoach.communityclient.NotifyRoom
import com.cruxcoach.communityclient.NotifyState
import com.cruxcoach.communityclient.NotifyStateStore
import com.cruxcoach.communityclient.SessionState
import com.cruxcoach.communityclient.UnixClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.withContext

/**
 * The notification state in the feature's own preferences file, one entry per key and community.
 * Written with commit: the worker's process may end right after its run. While [writes] says no
 * (a closed session's store, see [CommunityNotices.session]), nothing is written, checked under the
 * same lock as every write.
 */
internal class PrefsNotifyStateStore(
    private val prefs: SharedPreferences,
    private val key: String,
    private val writes: () -> Boolean = { true },
) : NotifyStateStore {
    override fun load(): NotifyState = NotifyState.decode(prefs.getString(key, null))

    override fun update(change: (NotifyState) -> NotifyState): NotifyState = synchronized(LOCK) {
        val current = load()
        if (!writes()) return@synchronized current
        val next = change(current)
        if (next != current) prefs.edit().putString(key, next.encode()).commit()
        next
    }

    companion object {
        /** The worker and the app share one process: one lock for every store. */
        private val LOCK = Any()

        /** Runs [block] while no store writes. */
        fun <T> locked(block: () -> T): T = synchronized(LOCK, block)
    }
}

/**
 * The switch "Benachrichtigungen" and the notification state of the joined community: what the
 * screens change (switch, a room opened, read marks that moved, rooms the user left) and what goes
 * with "Remove from device". Both live in the feature's preferences file, so its wipe resets the
 * switch to on and forgets the state.
 */
internal class CommunityNotices(
    private val prefs: SharedPreferences,
    val sink: CommunityNotifications,
    private val clock: UnixClock,
) {
    private val _switchOn = MutableStateFlow(readSwitch())

    /** On by default: a member gets mentions and replies unless they turn it off. */
    val switchOn: StateFlow<Boolean> = _switchOn.asStateFlow()

    fun permission(): NotifyPermission = sink.permission()

    fun store(target: NotifyTarget): NotifyStateStore = PrefsNotifyStateStore(prefs, KEY_STATE_PREFIX + target.scope)

    private fun poller(target: NotifyTarget) = CommunityNotifyPoller(store(target), clock)

    /** Moves on, under the stores' lock, whenever what a running session writes must end ([session]). */
    @Volatile
    private var sessions = 0L

    /**
     * The store of the open app's session for [target]: what it writes there (the rooms it loaded,
     * read marks that moved, notifications it showed) until the state is cleared ([clear]) or wiped
     * ([wiped]) or its client closes ([endSessions]). From then on it writes nothing, so a sign-in, a
     * list or a message that comes while the client closes cannot bring a removed state back.
     */
    fun session(target: NotifyTarget): NotifyStateStore {
        val mine = sessions
        return PrefsNotifyStateStore(prefs, KEY_STATE_PREFIX + target.scope) { sessions == mine }
    }

    /** The open client closes: what its session still runs writes nothing from now on. */
    fun endSessions() {
        PrefsNotifyStateStore.locked { sessions++ }
    }

    /** Off: every community notification goes. On: the next check starts from now, without a backlog. */
    fun setSwitch(on: Boolean, target: NotifyTarget?) {
        prefs.edit().putBoolean(KEY_SWITCH, on).commit()
        _switchOn.value = on
        if (target != null) {
            val poller = poller(target)
            poller.skip(onScreen = false)
            if (on) poller.skip(onScreen = true)
        }
        if (!on) sink.cancelAll()
    }

    /** The user opened [roomId] or a thread in it. */
    fun roomOpened(target: NotifyTarget, roomId: String) {
        poller(target).opened(roomId)
        sink.cancel(setOf(roomId))
    }

    /** The read marks moved (this device or another): notifications they passed go. */
    fun marksMoved(target: NotifyTarget, marks: Map<String, Long>, store: NotifyStateStore = store(target)) {
        val gone = CommunityNotifyPoller(store, clock).reconcile(marks)
        if (gone.isNotEmpty()) sink.cancel(gone)
    }

    /** The rooms the user is in, as the app loaded them; rooms the user left lose their notification. */
    fun roomsLoaded(target: NotifyTarget, rooms: List<NotifyRoom>, relayKey: String? = null, store: NotifyStateStore = store(target)) {
        val gone = CommunityNotifyPoller(store, clock).rememberRooms(rooms, relayKey)
        if (gone.isNotEmpty()) sink.cancel(gone)
    }

    /**
     * The relay refused the key in the open app's session (left or removed): as after a check it
     * refused, nothing of that membership shows, and nothing signs in for notifications until the
     * session is let in again ([followSession]).
     */
    fun refused(target: NotifyTarget, store: NotifyStateStore = store(target)) {
        CommunityNotifyPoller(store, clock).refused()
        sink.cancelAll()
    }

    /**
     * Keeps the room list notifications use in step with the open app's session: each list it
     * loaded ([lists], with the relay's own key) is remembered as it comes, unless the same one is
     * remembered already; after a check the relay refused, the next one counts again, the same or
     * not. When the relay refuses the key to the session ([SessionState.NotMember]) the list goes
     * ([refused]) and later lists wait. Once the session is let in again ([SessionState.Ready]),
     * the list it has then is remembered, also when it equals the one from before (no new list
     * comes for it), and also when a check found the key refused meanwhile. All of it goes to
     * [store], the session's own ([session]): nothing once the state went or the client closed.
     */
    suspend fun followSession(
        target: NotifyTarget,
        states: Flow<SessionState>,
        lists: Flow<List<NotifyRoom>>,
        relayKey: Flow<String?>,
        store: NotifyStateStore = session(target),
    ) {
        var latest: SessionEvent.Listed? = null
        var remembered: SessionEvent.Listed? = null
        var refusedSince = false
        fun remember(list: SessionEvent.Listed) {
            remembered = list
            roomsLoaded(target, list.rooms, list.relayKey, store)
        }
        merge(
            states.mapNotNull { state ->
                when (state) {
                    is SessionState.NotMember -> SessionEvent.Member(admitted = false)
                    SessionState.Ready -> SessionEvent.Member(admitted = true)
                    else -> null
                }
            },
            combine(lists, relayKey) { rooms, key -> SessionEvent.Listed(rooms, key) },
        ).collect { event ->
            when (event) {
                is SessionEvent.Listed -> {
                    latest = event
                    if (!refusedSince && (event != remembered || store.load().rooms == null)) remember(event)
                }
                is SessionEvent.Member -> if (!event.admitted) {
                    refused(target, store)
                    remembered = null
                    refusedSince = true
                } else if (refusedSince || store.load().rooms == null) {
                    refusedSince = false
                    latest?.let(::remember)
                }
            }
        }
    }

    /** What [followSession] hears from the session. */
    private sealed interface SessionEvent {
        data class Member(val admitted: Boolean) : SessionEvent

        data class Listed(val rooms: List<NotifyRoom>, val relayKey: String?) : SessionEvent
    }

    /**
     * The community is forgotten, the key switched or the feature off: notifications and [target]'s
     * state go, and the open session writes nothing more ([session]).
     */
    fun clear(target: NotifyTarget?) {
        sink.cancelAll()
        PrefsNotifyStateStore.locked {
            sessions++
            if (target != null) prefs.edit().remove(KEY_STATE_PREFIX + target.scope).commit()
        }
    }

    /**
     * The preferences file was wiped ("Remove from device"): the switch is back to on, nothing shows,
     * and the open session writes nothing more ([session]).
     */
    fun wiped() {
        endSessions()
        sink.cancelAll()
        _switchOn.value = readSwitch()
    }

    private fun readSwitch() = prefs.getBoolean(KEY_SWITCH, true)

    companion object {
        internal const val KEY_SWITCH = "notify_enabled"
        internal const val KEY_STATE_PREFIX = "notify_state:"
    }
}

/** The background check's view of the holder. */
internal class HolderNotifyPort(private val holder: CommunityClientHolder) : CommunityNotifyPort {
    override fun target(): NotifyTarget? = holder.notifyTarget(fresh = true)
    override val usesAmber: Boolean get() = holder.usesAmber
    override fun switchOn(): Boolean = holder.notices.switchOn.value
    override fun permission(): NotifyPermission = holder.notices.permission()

    override suspend fun onScreen(): Boolean = withContext(Dispatchers.Main) {
        ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    }

    override fun store(target: NotifyTarget): NotifyStateStore = holder.notices.store(target)
    override fun roomPrefs(target: NotifyTarget): RoomPrefs = holder.roomPrefsOf(target)
    override fun localMarks(target: NotifyTarget): Map<String, Long> = holder.localMarks(target)
    override fun check(target: NotifyTarget): CommunityNotifyCheck = holder.notifyCheck(target)
}
