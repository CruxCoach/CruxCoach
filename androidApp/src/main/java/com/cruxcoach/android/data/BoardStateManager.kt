package com.cruxcoach.android.data

import android.util.Log
import com.cruxcoach.domain.board.BoardBrand
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The board a climb was lit on: its brand, and its layout when the caller
 * knows it (Kilter Original/Homewall, MoonBoard variant, Quantum model,
 * Shiny Wall variant). Kept with [BoardStateManager.LastBoardClimb] so the
 * "on the board" banner can tell a climb on this wall from one that was left
 * on another board before the user switched.
 */
data class ProjectedBoard(
    val brand: BoardBrand,
    /** Null when only the brand is known; the brand alone then decides. */
    val layoutId: Long? = null,
) {
    /**
     * True while [active] is still this board: the same brand and, when both
     * sides name a layout, the same layout.
     */
    fun matches(active: ProjectedBoard): Boolean =
        brand == active.brand &&
            (layoutId == null || active.layoutId == null || layoutId == active.layoutId)
}

/** The board selected in the app, in the form [ProjectedBoard] records it. */
internal fun UserPreferences.activeProjectedBoard(): Flow<ProjectedBoard> =
    combine(boardBrand, boardLayoutId) { brand, layoutId ->
        ProjectedBoard(BoardBrand.fromWire(brand), layoutId.toLong())
    }

/**
 * Single source of truth for "what climb is currently on the physical board".
 *
 * The board state changes via [setLastClimb] (new climb overwrites old)
 * or [restore] (app start). Stale climbs (older than [STALE_THRESHOLD_MS])
 * are automatically suppressed — the chip disappears after 30 minutes of
 * inactivity so users don't see a days-old climb in the BLE status area.
 */
@Singleton
class BoardStateManager @Inject constructor(
    private val userPreferences: UserPreferences,
    private val climbNameResolver: ClimbNameResolver
) {
    data class LastBoardClimb(
        val uuid: String,
        val angle: Int,
        val name: String?,
        val timestamp: Long = System.currentTimeMillis(),
        /** Whether the physical controller retains this projection without GATT. */
        val projectionSurvivesDisconnect: Boolean = true,
        /**
         * The board the climb was lit on. Null for a record saved before 0.2.6
         * or by a path that cannot tell (a nearby phone's climb, a session
         * participant without its own board connection): such a climb is
         * shown on every board, as it always was.
         */
        val board: ProjectedBoard? = null,
    ) {
        /** Whether this climb is on the [active] board and may be named there. */
        fun isOn(active: ProjectedBoard): Boolean = board?.matches(active) ?: true
    }

    private var staleJob: Job? = null

    /** The climb [setLastClimb] or [restore] recorded last. [setLastClimbQuick] leaves it behind. */
    @Volatile private var recorded: LastBoardClimb? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val _lastClimb = MutableStateFlow<LastBoardClimb?>(null)

    /**
     * The last climb on the physical board, cleared once it goes stale.
     *
     * The clearing is done by [scheduleStaleCleanup], and only by it. An
     * earlier attempt to make that a guarantee rather than a promise filtered
     * the flow on the age as well — but a `map` runs when a value is emitted,
     * `stateIn` does not re-evaluate it per read, and every emitted value
     * carries a just-taken timestamp. The predicate could therefore never be
     * true, and the filter read as a safety net while catching nothing.
     *
     * What actually holds the guarantee: both setters call
     * [scheduleStaleCleanup] before returning, [clearLastClimb] cancels the
     * job *and* nulls the value, and [restore] refuses a persisted climb that
     * is already too old. A new mutation path has to keep that up — there is
     * no read-time backstop underneath it.
     */
    val lastClimb: StateFlow<LastBoardClimb?> = _lastClimb.asStateFlow()

    /**
     * Sets the last board climb with name resolution from DB.
     * Deduplicates: if uuid + angle (+ board) match current value, no update.
     * Persists to DataStore for app-restart survival.
     *
     * [board] is the board the climb was lit on. A caller that cannot tell
     * passes null; the same climb then keeps the board it was recorded with.
     */
    suspend fun setLastClimb(
        uuid: String,
        angle: Int,
        projectionSurvivesDisconnect: Boolean = true,
        board: ProjectedBoard?,
    ) {
        val current = _lastClimb.value
        val recordedBoard = board ?: current?.board?.takeIf { current.uuid == uuid }
        if (current != null && current.uuid == uuid && current.angle == angle &&
            // A climb the catalogue does not know stays nameless; recording it again would only
            // make the next emission, and with it the next record.
            (current.name != null || current === recorded) &&
            current.projectionSurvivesDisconnect == projectionSurvivesDisconnect &&
            current.board == recordedBoard
        ) {
            Log.d(TAG, "SKIP dedup uuid=${uuid.take(8)} angle=$angle (unchanged)")
            return
        }

        val name = withContext(Dispatchers.IO) {
            climbNameResolver.resolveName(uuid, angle)
        }

        val climb = LastBoardClimb(
            uuid = uuid,
            angle = angle,
            name = name,
            projectionSurvivesDisconnect = projectionSurvivesDisconnect,
            board = recordedBoard,
        )
        recorded = climb
        _lastClimb.value = climb
        userPreferences.setLastClimb(
            uuid,
            angle,
            projectionSurvivesDisconnect,
            boardBrand = recordedBoard?.brand?.wireValue,
            boardLayoutId = recordedBoard?.layoutId,
        )
        scheduleStaleCleanup()
        Log.d(TAG, "SET uuid=${uuid.take(8)} angle=$angle name=${name ?: "unknown"} board=${recordedBoard.describe()}")
    }

    /**
     * Restores last climb from DataStore on app start.
     * Called once from BleShareManager.init.
     * Skips restore if the persisted climb is older than [STALE_THRESHOLD_MS].
     */
    suspend fun restore() {
        val uuid = userPreferences.lastClimbUuid.first()
        if (uuid != null) {
            val angle = userPreferences.lastClimbAngle.first()
            val persistedAt = userPreferences.lastClimbTimestamp.first()
            val projectionSurvivesDisconnect =
                userPreferences.lastClimbProjectionSurvivesDisconnect.first()
            val age = System.currentTimeMillis() - persistedAt
            if (persistedAt > 0 && age > STALE_THRESHOLD_MS) {
                Log.d(TAG, "RESTORE skipped — stale (${age / 60_000}min old)")
                return
            }
            // A record from before 0.2.6 has no board (and an unknown brand
            // name reads as none): it restores without one and stays shown on
            // every board, exactly as before.
            val board = userPreferences.lastClimbBoardBrand.first()
                ?.let(BoardBrand::fromWireOrNull)
                ?.let { ProjectedBoard(it, userPreferences.lastClimbBoardLayoutId.first()) }
            Log.d(TAG, "RESTORE uuid=${uuid.take(8)} angle=$angle board=${board.describe()}")
            // Keep the original time. Restoring through setLastClimb saved it
            // as new, so every app start inside the window began another 30
            // minutes and a climb could stay "on the board" indefinitely.
            val name = withContext(Dispatchers.IO) {
                climbNameResolver.resolveName(uuid, angle)
            }
            val restored = LastBoardClimb(
                uuid = uuid,
                angle = angle,
                name = name,
                timestamp = persistedAt.takeIf { it > 0 } ?: System.currentTimeMillis(),
                projectionSurvivesDisconnect = projectionSurvivesDisconnect,
                board = board,
            )
            // A climb set while the name was resolving is newer; keep it.
            if (_lastClimb.compareAndSet(null, restored)) {
                recorded = restored
                val elapsed = if (persistedAt > 0) age.coerceIn(0L, STALE_THRESHOLD_MS) else 0L
                scheduleStaleCleanup(STALE_THRESHOLD_MS - elapsed)
            }
        }
    }

    /**
     * Synchronously updates the StateFlow (no DB name resolution, no DataStore persist).
     * Call before endQueue() to prevent stale data flashing in the combine flow.
     * Always follow up with the full [setLastClimb] for persistence + name resolution.
     */
    fun setLastClimbQuick(
        uuid: String,
        angle: Int,
        projectionSurvivesDisconnect: Boolean = true,
        board: ProjectedBoard?,
    ) {
        val current = _lastClimb.value
        val recordedBoard = board ?: current?.board?.takeIf { current.uuid == uuid }
        if (current != null && current.uuid == uuid && current.angle == angle &&
            current.projectionSurvivesDisconnect == projectionSurvivesDisconnect &&
            current.board == recordedBoard
        ) return
        // Keep existing name if same UUID (just angle changed), otherwise null
        val existingName = current?.name?.takeIf { current.uuid == uuid }
        _lastClimb.value = LastBoardClimb(
            uuid = uuid,
            angle = angle,
            name = existingName,
            projectionSurvivesDisconnect = projectionSurvivesDisconnect,
            board = recordedBoard,
        )
        scheduleStaleCleanup()
        Log.d(TAG, "QUICK uuid=${uuid.take(8)} angle=$angle name=${existingName ?: "pending"} board=${recordedBoard.describe()}")
    }

    /** Clears state when the board was overwritten by a frame without a CruxCoach climb ID. */
    suspend fun clearLastClimb() {
        staleJob?.cancel()
        staleJob = null
        _lastClimb.value = null
        userPreferences.clearLastClimb()
        Log.d(TAG, "CLEAR external board write")
    }

    /**
     * Schedules a coroutine that clears [_lastClimb] after [STALE_THRESHOLD_MS].
     * Resets on every new climb so only truly idle boards get cleared.
     */
    private fun scheduleStaleCleanup(delayMs: Long = STALE_THRESHOLD_MS) {
        staleJob?.cancel()
        staleJob = scope.launch {
            delay(delayMs)
            Log.d(TAG, "STALE — clearing last climb after ${STALE_THRESHOLD_MS / 60_000}min")
            _lastClimb.value = null
        }
    }

    private fun ProjectedBoard?.describe(): String =
        this?.let { "${it.brand.wireValue}/${it.layoutId ?: "-"}" } ?: "unknown"

    companion object {
        private const val TAG = "CruxBLE/BoardState"
        /** 30 minutes in milliseconds. */
        private const val STALE_THRESHOLD_MS = 30 * 60_000L
    }
}
