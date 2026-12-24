package com.cruxcoach.android.data

import android.util.Log
import com.cruxcoach.android.ble.NearbyClimb
import com.cruxcoach.android.ble.NearbyClimbScanner
import com.cruxcoach.android.util.PerfLogger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** A climb as a banner names it. The grade belongs to the angle, so the uuid alone is not enough. */
data class ClimbAtAngle(val uuid: String, val angle: Int)

/**
 * Centralized nearby-climb presence tracking, and the one place that looks up name and grade of
 * every climb the banners name: climbs and sessions nearby, the last climb on the board (whoever
 * sent it, a relayed app included) and the current climb of the own session.
 *
 * Process-wide singleton, provided by AppModule.
 */
class NearbyPresenceManager(
    private val nearbyClimbScanner: NearbyClimbScanner,
    private val climbNameResolver: ClimbNameResolver,
    boardStateManager: BoardStateManager,
    sessionQueueManager: SessionQueueManager,
    /** Advances when the catalogue was loaded or deleted. */
    catalogueRevision: Flow<Int>,
    /** Emits when single climbs or grades were written, e.g. an own draft. */
    climbChanges: Flow<Unit>,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    private val lookupDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val _climbs = MutableStateFlow<List<NearbyClimb>>(emptyList())
    val climbs: StateFlow<List<NearbyClimb>> = _climbs.asStateFlow()

    private val _climbInfos = MutableStateFlow<Map<ClimbAtAngle, ClimbDisplayInfo>>(emptyMap())
    /** Name and grade per climb and angle. Missing: not looked up yet, or not in the catalogue. */
    val climbInfos: StateFlow<Map<ClimbAtAngle, ClimbDisplayInfo>> = _climbInfos.asStateFlow()

    /** The climbs a banner may name right now. */
    private val wanted = MutableStateFlow<Set<ClimbAtAngle>>(emptySet())

    /** Looked up and not found. Every miss scans the whole catalogue, so it waits for new data. */
    private val unknown = mutableSetOf<ClimbAtAngle>()
    private val lookups = Mutex()

    init {
        PerfLogger.log("📡 NearbyPresenceManager.init — starting BLE scan")
        nearbyClimbScanner.startScan()
        Log.d(TAG, "Scanner autostart requested")

        scope.launch { nearbyClimbScanner.nearbyClimbs.collect { _climbs.value = it } }
        scope.launch {
            combine(
                nearbyClimbScanner.nearbyClimbs,
                nearbyClimbScanner.nearbySessions,
                boardStateManager.lastClimb,
                sessionQueueManager.state,
            ) { climbs, sessions, lastClimb, queue ->
                buildSet {
                    climbs.forEach {
                        if (!it.connectedOnly && it.climbUuid.isNotEmpty()) add(ClimbAtAngle(it.climbUuid, it.angle))
                    }
                    sessions.forEach { session ->
                        session.currentClimbUuid?.let { add(ClimbAtAngle(it, session.currentClimbAngle)) }
                    }
                    lastClimb?.let { add(ClimbAtAngle(it.uuid, it.angle)) }
                    listOfNotNull(queue.currentClimb, queue.externalBoardClimb)
                        .forEach { add(ClimbAtAngle(it.climbUuid, it.angle)) }
                }
            }.collect { wanted.value = it }
        }
        scope.launch {
            var before = emptySet<ClimbAtAngle>()
            wanted.collect { now ->
                lookUp(now - before - unknown)
                before = now
            }
        }
        scope.launch {
            catalogueRevision.collect {
                unknown.retainAll(wanted.value)
                lookUp(wanted.value)
            }
        }
        scope.launch {
            climbChanges.conflate().collect {
                lookUp(wanted.value - unknown)
                delay(CHANGE_PAUSE_MS)
            }
        }
        scope.launch {
            climbChanges.conflate().collect {
                unknown.retainAll(wanted.value)
                lookUp(unknown.toSet())
                delay(UNKNOWN_PAUSE_MS)
            }
        }
    }

    private suspend fun lookUp(climbs: Set<ClimbAtAngle>) {
        if (climbs.isEmpty()) return
        lookups.withLock {
            val results = withContext(lookupDispatcher) {
                climbs.associateWith { climb ->
                    runCatching { climbNameResolver.resolveInfo(climb.uuid, climb.angle) }
                        .onFailure { Log.w(TAG, "climb lookup failed", it) }
                        .getOrNull()
                }
            }
            val found = buildMap<ClimbAtAngle, ClimbDisplayInfo> { results.forEach { (climb, info) -> if (info != null) put(climb, info) } }
            unknown += results.keys - found.keys
            unknown -= found.keys
            _climbInfos.update { it + found }
            Log.d(TAG, "Looked up ${results.size} climbs, ${found.size} found")
        }
    }

    /** Retry scanning if it failed due to missing permissions at init time. */
    fun retryScan() {
        if (!nearbyClimbScanner.isScanning.value) {
            nearbyClimbScanner.startScan()
            Log.d(TAG, "retryScan: scanner restarted")
        }
    }

    private companion object {
        const val TAG = "CruxBLE/Nearby"
        /** A running sync writes climb after climb; the banner needs no more than one look a second. */
        const val CHANGE_PAUSE_MS = 1_000L
        const val UNKNOWN_PAUSE_MS = 30_000L
    }
}
