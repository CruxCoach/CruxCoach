package com.cruxcoach.android.communityclient

import android.content.SharedPreferences
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.cruxcoach.communityclient.CommunityNotifyCheck
import com.cruxcoach.communityclient.CommunityNotifyPoller
import com.cruxcoach.communityclient.NotifyRoom
import com.cruxcoach.communityclient.NotifyState
import com.cruxcoach.communityclient.NotifyStateStore
import com.cruxcoach.communityclient.UnixClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/**
 * The notification state in the feature's own preferences file, one entry per key and community.
 * Written with commit: the worker's process may end right after its run.
 */
internal class PrefsNotifyStateStore(private val prefs: SharedPreferences, private val key: String) : NotifyStateStore {
    override fun load(): NotifyState = NotifyState.decode(prefs.getString(key, null))

    override fun update(change: (NotifyState) -> NotifyState): NotifyState = synchronized(LOCK) {
        val current = load()
        val next = change(current)
        if (next != current) prefs.edit().putString(key, next.encode()).commit()
        next
    }

    private companion object {
        /** The worker and the app share one process: one lock for every store. */
        val LOCK = Any()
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
    fun marksMoved(target: NotifyTarget, marks: Map<String, Long>) {
        val gone = poller(target).reconcile(marks)
        if (gone.isNotEmpty()) sink.cancel(gone)
    }

    /** The rooms the user is in, as the app loaded them; rooms the user left lose their notification. */
    fun roomsLoaded(target: NotifyTarget, rooms: List<NotifyRoom>, relayKey: String? = null) {
        val gone = poller(target).rememberRooms(rooms, relayKey)
        if (gone.isNotEmpty()) sink.cancel(gone)
    }

    /** The community is forgotten, the key switched or the feature off: notifications and [target]'s state go. */
    fun clear(target: NotifyTarget?) {
        sink.cancelAll()
        if (target != null) prefs.edit().remove(KEY_STATE_PREFIX + target.scope).commit()
    }

    /** The preferences file was wiped ("Remove from device"): the switch is back to on, nothing shows. */
    fun wiped() {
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
