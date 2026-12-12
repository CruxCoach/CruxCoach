package com.cruxcoach.android.ui.board

import android.os.SystemClock
import android.util.Log
import androidx.annotation.ColorInt
import androidx.annotation.StringRes
import com.cruxcoach.android.R
import com.cruxcoach.android.ble.BoardBleConnection
import com.cruxcoach.android.ble.BoardConnectionOwner
import com.cruxcoach.android.ble.BoardLayerManager
import com.cruxcoach.android.ble.BoardLayerState
import com.cruxcoach.android.ble.BoardLayerStatus
import com.cruxcoach.android.ble.ClimbBleAdvertiser
import com.cruxcoach.android.ble.ConnectionState
import com.cruxcoach.android.ble.QuantumControllerSyncStatus
import com.cruxcoach.android.data.SessionQueueManager
import com.cruxcoach.android.data.UserPreferences
import com.cruxcoach.data.repository.BoardRepository
import com.cruxcoach.data.repository.PersonalBoardRepository
import com.cruxcoach.util.DateTimeUtil
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Refusals of the wall that mean "not now": the climb waits instead of showing an error. */
internal val QUANTUM_WAIT_ERRORS = setOf(
    R.string.board_layer_error_shared_hold,
    R.string.board_layer_error_shared_hold_local,
    R.string.board_layer_error_shared_hold_other_app,
    R.string.board_layer_error_board_full,
    R.string.board_layer_error_color_taken,
)

/** What a waiting climb needs of the wall and of the connection to it. */
internal interface QuantumWaitingWall {
    val layers: StateFlow<BoardLayerState>
    val connection: StateFlow<ConnectionState>

    /** This phone commands the wall itself; false once a session's queue owns it. */
    val localControl: StateFlow<Boolean>

    /** The climber has turned the wall to something else (the PaintBox editor is open). */
    val paused: StateFlow<Boolean>

    /** Whether [light] could start now. */
    fun canLight(): Boolean

    /** Send [request] to [slot] in [color]. Whether it lit is in [layers] once the job has ended; null when nothing started. */
    fun light(request: QuantumWaitingClimb, slot: Int, @ColorInt color: Int?): Job?

    /** Why the last [light] did not light, as far as the send said so. */
    @get:StringRes
    val lastError: Int?

    /** A plan on [slot] that is not on the wall goes back to what the wall shows. */
    fun revertToWall(slot: Int)

    /** The link stays up while a climb waits: the idle timer does not end it. */
    fun holdConnection(hold: Boolean)

    /** [request] has lit: it goes into the history of climbs sent to the board, which no page writes for it. */
    fun lit(request: QuantumWaitingClimb)
}

/**
 * The climb that waits for the wall (colour model, see [QuantumWallColourPolicy]).
 *
 * It belongs to the connection, not to a climb page: whoever goes back to the
 * list or opens another climb still gets the light that was promised, and two
 * pages that are alive at once show and command the same wait. One climb waits
 * at a time.
 *
 * The wait ends when the climb lights, when the climber gives it up or opens
 * the PaintBox editor, when the connection ends, when a session takes the wall
 * over, after its send got lost [QuantumWallColourPolicy.MAX_WAIT_FAILURES]
 * times in a row, and after [MAX_WAIT_MS]: a climb nobody thinks of any more
 * does not light up on somebody else.
 */
@Singleton
class QuantumWaitingClimbs internal constructor(
    private val wall: QuantumWaitingWall,
    private val scope: CoroutineScope,
    /** Milliseconds on a clock that also runs while the phone sleeps; `delay` does not. */
    private val now: () -> Long = { SystemClock.elapsedRealtime() },
) {
    @Inject
    constructor(
        bleConnection: BoardBleConnection,
        boardLayerManager: BoardLayerManager,
        sessionQueueManager: SessionQueueManager,
        boardRepository: BoardRepository,
        personalBoardRepo: PersonalBoardRepository,
        userPreferences: UserPreferences,
        climbAdvertiser: ClimbBleAdvertiser,
    ) : this(
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
        bleConnection,
        boardLayerManager,
        sessionQueueManager,
        boardRepository,
        personalBoardRepo,
        userPreferences,
        climbAdvertiser,
    )

    private constructor(
        scope: CoroutineScope,
        bleConnection: BoardBleConnection,
        boardLayerManager: BoardLayerManager,
        sessionQueueManager: SessionQueueManager,
        boardRepository: BoardRepository,
        personalBoardRepo: PersonalBoardRepository,
        userPreferences: UserPreferences,
        climbAdvertiser: ClimbBleAdvertiser,
    ) : this(
        ConnectedQuantumWall(
            scope,
            bleConnection,
            boardLayerManager,
            sessionQueueManager,
            boardRepository,
            personalBoardRepo,
            userPreferences,
            climbAdvertiser,
        ),
        scope,
    )

    /** A wait that ended without the climb lighting and without the climber's word. */
    data class GivenUp(
        val climbUuid: String,
        /** Why its sends did not light; null when it only waited too long. */
        @StringRes val error: Int?,
    )

    private val _waiting = MutableStateFlow<QuantumWaitingClimb?>(null)

    /** The climb that waits, for every page that shows the wall. */
    val waiting: StateFlow<QuantumWaitingClimb?> = _waiting.asStateFlow()

    private val _lit = MutableSharedFlow<Int>(extraBufferCapacity = 4)

    /** The place on which a climb that waited has just lit. */
    val lit: SharedFlow<Int> = _lit.asSharedFlow()

    private val _gaveUp = MutableSharedFlow<GivenUp>(extraBufferCapacity = 4)

    /** A wait was given up for the climber; the page of that climb says why. */
    val gaveUp: SharedFlow<GivenUp> = _gaveUp.asSharedFlow()

    /** The wall on which the climb was last tried and did not light: a route list alone starts no new try on it. */
    private var triedOn: List<String>? = null

    /** Sends in a row that got lost; see [QuantumWallColourPolicy.afterFailure]. */
    private var failures = 0

    /** Looks again shortly: another send is on its way. */
    private var soonJob: Job? = null

    /** Tries the same wall again after a while: a send got lost, or the wall said no. */
    private var againJob: Job? = null

    /** Ends a wait that has not lit after [MAX_WAIT_MS]. */
    private var expiryJob: Job? = null
    private var sendJob: Job? = null
    private var holdsConnection = false

    /** The plans that stand in the rack and are not on the wall, and since when on [now]; see [lightIfFree]. */
    private var plannedSeen = emptyList<String>()
    private var plannedSince = 0L

    /** When the wait ends at the latest, on [now]. */
    private var waitUntil = 0L

    /** Open climb pages; each says whether a send of its own is on its way. */
    private val pages = mutableListOf<() -> Boolean>()

    init {
        scope.launch { wall.layers.collect { lightIfFree() } }
        // The wait belongs to this connection: a wall that is gone lights nothing later.
        scope.launch { wall.connection.collect { if (it == ConnectionState.DISCONNECTED) stop() } }
        // A session's queue decides what lights from now on, and no lamp shows this wait any more.
        scope.launch { wall.localControl.collect { if (!it) stop() } }
        // The PaintBox editor is open: a climb lighting later would take the picture down.
        scope.launch { wall.paused.collect { if (it) stop() } }
    }

    /** Whether a send of the waiting climb is on its way. */
    val sending: Boolean
        get() = sendJob?.isActive == true

    /**
     * [request] waits from now on, in place of a climb that waited before.
     * [refused]: the wall has just said no to it. False when nothing can wait:
     * there is no connection, or a session owns the wall.
     */
    fun wait(request: QuantumWaitingClimb, refused: Boolean = false): Boolean {
        if (wall.connection.value == ConnectionState.DISCONNECTED || !wall.localControl.value) return false
        if (_waiting.value?.climbUuid != request.climbUuid) cancelSend()
        cancelTimers()
        failures = 0
        plannedSeen = emptyList()
        triedOn = null
        _waiting.value = request
        holdConnection()
        // The timer stands still while the phone sleeps in a pocket; [lightIfFree] asks the other clock too.
        waitUntil = now() + MAX_WAIT_MS
        expiryJob = scope.launch {
            delay(MAX_WAIT_MS)
            expiryJob = null
            giveUp(error = null)
        }
        if (refused) refusedOn(wall.layers.value)
        return true
    }

    /** The wait is given up; nothing was on the wall for it. A send of the climb that is on its way is stopped. */
    fun stop() {
        cancelSend()
        clear()
    }

    /** [climbUuid] was lit by hand meanwhile: if it is the climb that waits, nothing is left to wait for. */
    fun stopIfWaiting(climbUuid: String) {
        if (_waiting.value?.climbUuid == climbUuid) stop()
    }

    /**
     * A command of the climber goes first: a send of the waiting climb that is
     * on its way ends, and the climb keeps waiting for the wall the command
     * leaves behind.
     */
    fun yieldToCommand() = cancelSend()

    /** A climb page is open: while [busy] says so, a send of that page is on its way and the waiting climb holds back. */
    fun attachPage(busy: () -> Boolean) {
        pages += busy
    }

    fun detachPage(busy: () -> Boolean) {
        pages -= busy
    }

    private fun cancelSend() {
        sendJob?.cancel()
        sendJob = null
    }

    private fun cancelTimers() {
        soonJob?.cancel()
        soonJob = null
        againJob?.cancel()
        againJob = null
        expiryJob?.cancel()
        expiryJob = null
    }

    /** Nothing waits any more: it lit, or it was given up. */
    private fun clear() {
        triedOn = null
        failures = 0
        plannedSeen = emptyList()
        cancelTimers()
        _waiting.value = null
        holdConnection()
    }

    /** The wait ends without the climber's word; the page of the climb is told. */
    private fun giveUp(@StringRes error: Int?) {
        val climb = _waiting.value ?: return
        cancelSend()
        clear()
        _gaveUp.tryEmit(GivenUp(climb.climbUuid, error))
    }

    private fun holdConnection() {
        val waits = _waiting.value != null
        if (waits == holdsConnection) return
        holdsConnection = waits
        wall.holdConnection(waits)
    }

    /**
     * The wall said no (a hold is taken, no place, no colour): the lamp never
     * does, the climb keeps waiting. It is tried again once the wall has
     * changed. What is in the way may not be in the route list at all (a route
     * the controller does not list, a picture of another phone) and goes off
     * without the list changing, so a clock tries again as well.
     */
    private fun refusedOn(layers: BoardLayerState) {
        failures = 0
        triedOn = QuantumWallColourPolicy.wallSignature(layers)
        tryAgainAfter(REFUSED_RETRY_MS)
    }

    private fun tryAgainAfter(ms: Long) {
        againJob?.cancel()
        againJob = scope.launch {
            delay(ms)
            againJob = null
            triedOn = null
            lightIfFree()
        }
    }

    /** Called with every route list: the waiting climb lights as soon as nothing is in its way. */
    private fun lightIfFree() {
        val waiting = _waiting.value ?: return
        // The phone slept, and the timer with it: the climb has waited too long all the same.
        if (now() >= waitUntil) return giveUp(error = null)
        if (wall.paused.value) return stop()
        val layers = wall.layers.value
        // Every look notes which plans stand in the rack, so that their age below is their real one.
        val planned = layers.layers.filter {
            it.status == BoardLayerStatus.PREVIEW || it.status == BoardLayerStatus.SENDING
        }
        val plannedNow = planned.map { "${it.slot}:${it.climbUuid}" }
        if (plannedNow != plannedSeen) {
            plannedSeen = plannedNow
            plannedSince = now()
        }
        if (layers.quantumSyncStatus != QuantumControllerSyncStatus.LIVE) return
        // A command of this phone is on its way (the route that was in the way
        // is just being turned off; the connection reports SENDING meanwhile):
        // the wall change that frees the climb comes in under it and no other
        // follows, so look again shortly.
        val connection = wall.connection.value
        if (connection == ConnectionState.SENDING || sending || pages.any { it() }) return lookAgainSoon()
        if (connection != ConnectionState.CONNECTED) return
        // Lit meanwhile, by this phone or by someone else: there is nothing left to wait for.
        if (QuantumWallColourPolicy.isLit(layers, waiting.climbUuid)) return clear()
        val plan = QuantumWallColourPolicy.waitingPlan(layers, waiting)
        if (plan.later) return
        val signature = QuantumWallColourPolicy.wallSignature(layers)
        if (signature == triedOn) return
        val slot = plan.slot ?: return lookAgainSoon()
        // A plan stands in the rack that is not on the wall. It may be a send that
        // is being prepared by somebody who is no climb page (the private
        // playlist): that one goes first. When the same plan still stands there
        // after [PLANNED_GRACE_MS] it is what an earlier send left behind, and it
        // is taken away below: no rack is on screen, and it would reserve a colour
        // and holds unseen.
        if (planned.any { it.status == BoardLayerStatus.SENDING } ||
            (planned.isNotEmpty() && now() - plannedSince < PLANNED_GRACE_MS)
        ) {
            return lookAgainSoon()
        }
        if (!wall.canLight()) return lookAgainSoon()
        layers.layers
            .filter { it.status == BoardLayerStatus.PREVIEW || it.status == BoardLayerStatus.FAILED }
            .forEach { wall.revertToWall(it.slot) }
        val request = waiting.copy(newColour = !plan.move, slot = plan.slot.takeIf { plan.move })
        val job = wall.light(request, slot, plan.color) ?: return lookAgainSoon()
        triedOn = signature
        sendJob = job
        scope.launch {
            job.join()
            afterLight(request, job)
        }
    }

    private fun afterLight(request: QuantumWaitingClimb, job: Job) {
        if (sendJob === job) sendJob = null
        val layers = wall.layers.value
        val lit = QuantumWallColourPolicy.ownLit(layers).firstOrNull {
            it.climbUuid == request.climbUuid && it.confirmedClimbUuid == request.climbUuid &&
                it.status == BoardLayerStatus.CONFIRMED
        }
        if (lit != null) {
            if (_waiting.value?.climbUuid == request.climbUuid) clear()
            wall.lit(request)
            _lit.tryEmit(lit.slot)
            return
        }
        // It did not light. There is no rack on screen in which a left-over plan
        // could be seen or removed: the layer goes back to what the wall shows.
        layers.layers
            .filter { it.climbUuid == request.climbUuid && it.status != BoardLayerStatus.SENDING }
            .forEach { wall.revertToWall(it.slot) }
        // Given up, or another climb waits by now: nothing more is done for this one.
        if (_waiting.value?.climbUuid != request.climbUuid) return
        if (job.isCancelled) {
            // A command of the climber went first. The climb is tried again on the wall that command leaves behind.
            triedOn = null
            lookAgainSoon()
            return
        }
        val outcome = QuantumWallColourPolicy.afterFailure(
            refused = wall.lastError in QUANTUM_WAIT_ERRORS,
            wasWaiting = true,
            failures = failures + 1,
        )
        when (outcome) {
            QuantumWallColourPolicy.AfterFailure.REPORT -> Unit
            QuantumWallColourPolicy.AfterFailure.GIVE_UP ->
                giveUp(wall.lastError ?: R.string.board_send_error_send_failed)
            QuantumWallColourPolicy.AfterFailure.TRY_AGAIN -> {
                // The answer got lost, or the route list changed under the send. The wall looks the
                // same afterwards, so no route list would start the next attempt: a clock does.
                failures += 1
                triedOn = QuantumWallColourPolicy.wallSignature(wall.layers.value)
                tryAgainAfter(FAILED_RETRY_MS)
            }
            QuantumWallColourPolicy.AfterFailure.WAIT_FOR_WALL -> refusedOn(wall.layers.value)
        }
    }

    /** The wall is free for the waiting climb but the send cannot start yet. */
    private fun lookAgainSoon() {
        if (soonJob?.isActive == true) return
        soonJob = scope.launch {
            delay(RETRY_MS)
            soonJob = null
            lightIfFree()
        }
    }

    internal companion object {
        /** How soon the wall is looked at again while another send is on its way. */
        const val RETRY_MS = 1_200L

        /** How long after a waiting climb's send got lost the next one starts. */
        const val FAILED_RETRY_MS = 5_000L

        /** How long after the wall said no the same wall is tried again. */
        const val REFUSED_RETRY_MS = 30_000L

        /** How long a climb waits at most. */
        const val MAX_WAIT_MS = 30 * 60_000L

        /** How long a plan in the rack counts as a send in preparation, not as a left-over. */
        const val PLANNED_GRACE_MS = 10_000L
    }
}

/**
 * The connected Quantum wall for a climb that waits. The send is the one of
 * the climb pages ([BoardSendController]), run without a page: its state is
 * nobody's screen, so no climb is "on the page", every send reports through
 * [BoardSendController.offPageLightError], and it lives as long as the app.
 */
private class ConnectedQuantumWall(
    private val scope: CoroutineScope,
    private val bleConnection: BoardBleConnection,
    private val boardLayerManager: BoardLayerManager,
    sessionQueueManager: SessionQueueManager,
    boardRepository: BoardRepository,
    private val personalBoardRepo: PersonalBoardRepository,
    userPreferences: UserPreferences,
    climbAdvertiser: ClimbBleAdvertiser,
) : QuantumWaitingWall {
    private val noPage = MutableStateFlow(ClimbDetailState(isLoading = false))
    private val sender = BoardSendController(
        scope = scope,
        state = noPage,
        boardRepository = boardRepository,
        personalBoardRepo = personalBoardRepo,
        bleConnection = bleConnection,
        userPreferences = userPreferences,
        climbAdvertiser = climbAdvertiser,
        sessionQueueManager = sessionQueueManager,
        isSharingEnabled = { false },
        boardLayerManager = boardLayerManager,
    )

    override val layers: StateFlow<BoardLayerState>
        get() = boardLayerManager.state

    override val connection: StateFlow<ConnectionState>
        get() = bleConnection.connectionState

    override val localControl: StateFlow<Boolean> = sessionQueueManager.state
        .map { localQuantumLayerManagementAllowed(it) }
        .stateIn(
            scope,
            SharingStarted.Eagerly,
            localQuantumLayerManagementAllowed(sessionQueueManager.state.value),
        )

    override val paused: StateFlow<Boolean>
        get() = bleConnection.automaticProjectionPausedFlow

    override fun canLight(): Boolean {
        readConnection()
        return sender.canLightQuantumClimb()
    }

    override fun light(request: QuantumWaitingClimb, slot: Int, color: Int?): Job? {
        readConnection()
        noPage.update { it.copy(ble = it.ble.copy(error = null)) }
        return sender.lightQuantumClimb(request, slot, color)
    }

    /** Most errors of a send without a page are kept by the controller; a few are written to the state it was given. */
    override val lastError: Int?
        get() = sender.offPageLightError ?: noPage.value.ble.error

    override fun revertToWall(slot: Int) {
        boardLayerManager.revertToWall(slot)
    }

    override fun holdConnection(hold: Boolean) {
        if (hold) {
            bleConnection.acquireKeepAlive(BoardConnectionOwner.WAITING_CLIMB)
        } else {
            bleConnection.releaseKeepAlive(BoardConnectionOwner.WAITING_CLIMB)
        }
    }

    override fun lit(request: QuantumWaitingClimb) {
        val brand = request.boardBrand ?: return
        scope.launch {
            val now = DateTimeUtil.nowIso()
            runCatching {
                personalBoardRepo.recordClimbHistory(
                    climbUuid = request.climbUuid,
                    climbName = request.climbName,
                    angle = request.angle.toLong(),
                    difficultyAverage = request.difficultyAverage,
                    boardBrand = brand,
                    layoutId = request.layoutId,
                    climbedAt = now,
                    recordedAt = now,
                )
            }.onFailure { Log.w(TAG, "recordClimbHistory(waiting climb) failed", it) }
        }
    }

    /** The send asks its page for the connection; with no page to keep it current, it is read when asked. */
    private fun readConnection() {
        val now = bleConnection.connectionState.value
        noPage.update { it.copy(ble = it.ble.copy(connectionState = now)) }
    }

    private companion object {
        const val TAG = "QuantumWaitingClimbs"
    }
}
