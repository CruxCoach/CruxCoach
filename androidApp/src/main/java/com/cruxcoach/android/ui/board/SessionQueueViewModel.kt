package com.cruxcoach.android.ui.board

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.cruxcoach.android.data.ClimbAtAngle
import com.cruxcoach.android.data.ClimbDisplayInfo
import com.cruxcoach.android.data.ClimbNameResolver
import com.cruxcoach.android.data.SessionGattBridge
import com.cruxcoach.android.data.SessionQueueManager
import com.cruxcoach.android.data.SessionQueueState
import com.cruxcoach.android.data.SessionRole
import com.cruxcoach.android.data.gradeLabel
import com.cruxcoach.android.ui.navigation.ClimbNavigationState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** Resolved display payload for one queue row. */
data class QueueRowInfo(val name: String, val gradeLabel: String?)

@HiltViewModel
class SessionQueueViewModel @Inject constructor(
    private val queueManager: SessionQueueManager,
    private val gattBridge: SessionGattBridge,
    private val climbNameResolver: ClimbNameResolver,
    private val playback: com.cruxcoach.android.data.PlaylistPlaybackCoordinator,
    private val userPreferences: com.cruxcoach.android.data.UserPreferences,
    val climbNavState: ClimbNavigationState
) : ViewModel() {

    val state: StateFlow<SessionQueueState> = queueManager.state
    val pendingCommandCount = gattBridge.pendingCommandCount
    val commandFeedback = gattBridge.commandFeedback

    /** Null: looked up and not found. */
    private val looked = MutableStateFlow<Map<ClimbAtAngle, ClimbDisplayInfo?>>(emptyMap())

    /** Name and grade for the queue rows, in the scale set now. The grade belongs to the row's angle. */
    val climbInfos: StateFlow<Map<ClimbAtAngle, QueueRowInfo>> =
        combine(looked, userPreferences.gradeScale) { infos, scale ->
            buildMap<ClimbAtAngle, QueueRowInfo> {
                infos.forEach { (climb, info) ->
                    if (info != null) put(climb, QueueRowInfo(info.name, info.gradeLabel(scale)))
                }
            }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    init {
        // Resolve climb names + grades whenever the queue changes.
        viewModelScope.launch {
            queueManager.state.collect { s ->
                val missing = s.queue.mapTo(mutableSetOf()) { ClimbAtAngle(it.climbUuid, it.angle) } - looked.value.keys
                if (missing.isNotEmpty()) {
                    looked.value += withContext(Dispatchers.IO) {
                        missing.associateWith { climbNameResolver.resolveInfo(it.uuid, it.angle) }
                    }
                }
            }
        }
    }

    fun next() {
        if (state.value.role == SessionRole.PARTICIPANT) {
            gattBridge.sendNext()
        } else {
            queueManager.nextClimb()
        }
    }

    fun prev() {
        if (state.value.role == SessionRole.PARTICIPANT) {
            gattBridge.sendPrev()
        } else {
            queueManager.previousClimb()
        }
    }

    fun setCurrent(index: Int) {
        if (state.value.role == SessionRole.PARTICIPANT) {
            gattBridge.sendSetCurrent(index)
        } else {
            queueManager.setCurrentClimb(index)
        }
    }

    fun removeClimb(index: Int) {
        if (state.value.role == SessionRole.PARTICIPANT) {
            gattBridge.sendRemoveClimb(index)
        } else {
            queueManager.removeClimb(index)
        }
    }

    fun moveClimb(from: Int, to: Int) {
        if (state.value.role == SessionRole.PARTICIPANT) {
            gattBridge.sendMove(from, to)
        } else {
            queueManager.moveClimb(from, to)
        }
    }

    fun endOrLeave() {
        // Single stop implementation lives in the coordinator (end-vs-leave
        // split + last-climb handover). The summary is only staged when the
        // player drives the stop — standalone sheet contexts skip it.
        playback.stop()
    }
}
