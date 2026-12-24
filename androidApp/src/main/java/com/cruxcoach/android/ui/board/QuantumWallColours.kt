package com.cruxcoach.android.ui.board

import android.os.SystemClock
import androidx.annotation.ColorInt
import com.cruxcoach.android.ble.BoardClimbLayer
import com.cruxcoach.android.ble.BoardLayerManager
import com.cruxcoach.android.ble.BoardLayerState
import com.cruxcoach.android.ble.ExternalBoardLayer
import com.cruxcoach.android.ble.QuantumControllerSyncStatus
import com.cruxcoach.domain.board.BoardHold

/**
 * A climb whose lamp was pressed while its holds, or every place on the wall,
 * were taken. It lights by itself once they are free; nothing else is asked of
 * the climber. It belongs to no layer and is not on the wall.
 */
data class QuantumWaitingClimb(
    val climbUuid: String,
    val climbName: String,
    val angle: Int,
    val holds: List<BoardHold>,
    /** It asked for a colour of its own, next to this phone's lit routes. */
    val newColour: Boolean,
    /** The lit route of this phone whose place it takes otherwise. */
    val slot: Int?,
    /** The colour the lamp showed when it was pressed. It is kept while nobody
     * else takes it: what was promised is what lights. */
    @ColorInt val color: Int? = null,
    /** The route that was lit on [slot] when the lamp was pressed, see
     * [QuantumWallColourPolicy.replaceKey]: only that one is replaced. */
    val replaces: String? = null,
    /** For the history of climbs sent to the board: it is written when the climb lights, and no page may be open then. */
    val difficultyAverage: Double? = null,
    val boardBrand: String? = null,
    val layoutId: Long? = null,
)

/** A lit route that holds a hold the climb needs. */
internal data class QuantumWallBlocker(
    @ColorInt val color: Int,
    /** This phone's own route; otherwise another climber's. */
    val own: Boolean,
    /** This phone's layer; null for another climber's route. */
    val slot: Int?,
    /** The holds both routes use. */
    val placements: Set<Int>,
    val remainingSeconds: Int?,
)

/** What the lamp of a climb page does next, decided before it is pressed. */
internal sealed interface QuantumLampPlan {
    /** This phone's route on the wall is the climb on the page: the lamp turns it off. */
    data class Off(val slot: Int, @ColorInt val color: Int) : QuantumLampPlan

    /** Another climber has lit this very climb: a state, nothing to press. */
    data class Theirs(@ColorInt val color: Int) : QuantumLampPlan

    /** The climb waits; the lamp cancels that. */
    data class Waiting(
        /** The colour it will have: of the route it replaces, or the next free one. */
        @ColorInt val color: Int?,
        val blockers: List<QuantumWallBlocker>,
        /** Seconds until the wall frees what it waits for by itself; null when unknown. */
        val etaSeconds: Int?,
    ) : QuantumLampPlan

    data class Light(
        /** It takes the place of this phone's lit route on [slot]; otherwise a place of its own. */
        val move: Boolean,
        /** The layer it goes to: the route it replaces, or a free one. Null when none is free. */
        val slot: Int?,
        /** The colour it will have. Null when none is free. */
        @ColorInt val color: Int?,
        val blockers: List<QuantumWallBlocker>,
        /** The wall has four routes, or no colour is left. */
        val noRoom: Boolean,
    ) : QuantumLampPlan {
        /** It cannot light now: the lamp says so with a clock, and a press lets it wait. */
        val later: Boolean get() = noRoom || blockers.isNotEmpty()
    }

    /** It does not fit beside the lit climbs, and nothing will free its holds by itself:
     *  a press says why. Never on a Quantum wall, where the climb waits ([WallClimbPages]). */
    data class NoFit(@ColorInt val color: Int?) : QuantumLampPlan
}

/** One route the wall shows, as a dot in the climb page's title row and a row in the overview. */
internal data class QuantumWallDot(
    @ColorInt val color: Int,
    val own: Boolean,
    /** This phone's layer; null for another climber's route. */
    val slot: Int?,
    /** Null when the route is not in the catalogue. */
    val name: String?,
    /** The catalogue's climb, to open its page; null when unknown. */
    val climbUuid: String?,
    /** Seconds until the wall turns it off; null while the controller has not said. */
    val remainingSeconds: Int?,
    /** It is the climb on the page. */
    val onPage: Boolean,
    /** The lamp takes this route's place next; marked only when this phone has several. */
    val lampTarget: Boolean,
    /** It holds a hold the climb on the page needs. */
    val blocking: Boolean,
    /** This phone has the route's climb and holds: it can be sent again, for
     * the full play time or in another colour. */
    val resendable: Boolean = true,
    /** Its grade, on boards that count no play time. */
    val detail: String? = null,
) {
    val unknown: Boolean get() = name == null
}

/** The wall as one climb page shows it: lamp, dots, plus, rings. See [QuantumWallColourPolicy.page]. */
internal data class QuantumWallPage(
    /** The route list is read live; otherwise the dots are the last known wall and the lamp is the ordinary one. */
    val live: Boolean,
    val plan: QuantumLampPlan?,
    val dots: List<QuantumWallDot>,
    @ColorInt val ghostColor: Int?,
    val ghostWaiting: Boolean,
    val ghostShown: Boolean,
    val plusOffered: Boolean,
    @ColorInt val plusColor: Int?,
    /** Holds of the page's climb another lit route holds, with that route's colour. */
    val blocked: Map<Int, Int>,
    /** The climb on the page is the one that waits. */
    val waitingOnPage: Boolean,
    val waitingEtaSeconds: Int?,
    /** Colours nobody uses on the wall. */
    val freeColors: List<Int>,
    /** The [SystemClock.elapsedRealtime] at which every time in here was true. */
    val asOfElapsedMs: Long = 0L,
)

/**
 * Colour instead of layers: the rules of the Quantum climb page.
 *
 * - A colour means "lit". Every lit route is a dot in its wall colour.
 * - Only the lamp changes the wall. Before the press it shows the colour the
 *   climb will have: the colour of this phone's lit route (it takes its place),
 *   or the next free one after the plus was armed.
 * - The lamp never refuses. When another route holds a hold, or the wall is
 *   full, it shows a clock; a press lets the climb wait, and it lights by itself.
 *
 * Pure: it reads [BoardLayerState] and decides, the view model acts.
 */
internal object QuantumWallColourPolicy {

    private fun BoardClimbLayer.isLit() = ownedByThisInstallation && confirmedRouteUuid != null
    private fun BoardClimbLayer.litColor() = confirmedColor ?: color

    /** This phone's routes that are on the wall, by layer. */
    fun ownLit(state: BoardLayerState): List<BoardClimbLayer> =
        state.layers.filter { it.isLit() }.sortedBy { it.slot }

    /** The lit route of this phone the lamp replaces: the chosen one, or the first. */
    fun lampTarget(state: BoardLayerState, lampSlot: Int?): BoardClimbLayer? {
        val lit = ownLit(state)
        return lit.firstOrNull { it.slot == lampSlot } ?: lit.firstOrNull()
    }

    /**
     * The next colour nobody uses on the wall; null when all four are taken.
     * [reserved] is the colour a waiting climb was promised: taken last.
     */
    @ColorInt
    fun freeColor(state: BoardLayerState, @ColorInt preferred: Int? = null, @ColorInt reserved: Int? = null): Int? {
        val taken = buildSet {
            ownLit(state).forEach { add(it.litColor()) }
            state.externalLayers.forEach { add(it.color) }
        }
        val free = BoardLayerManager.LAYER_COLORS.filter { it !in taken }
        return preferred?.takeIf { it in free } ?: free.firstOrNull { it != reserved } ?: free.firstOrNull()
    }

    /**
     * The colour the climb that waits is shown with, while it lights with a
     * colour of its own: other climbs leave it alone as long as another is free.
     */
    @ColorInt
    fun promisedColor(
        state: BoardLayerState,
        waiting: QuantumWaitingClimb?,
        nowElapsedMs: Long = SystemClock.elapsedRealtime(),
    ): Int? = waiting?.let { waitingPlan(state, it, nowElapsedMs) }?.takeIf { !it.move }?.color

    /** The first of this phone's four layers that has nothing on the wall. */
    fun freeSlot(state: BoardLayerState): Int? {
        val used = ownLit(state).mapTo(mutableSetOf()) { it.slot }
        return (0 until BoardLayerManager.MAX_LAYER_IDENTITIES).firstOrNull { it !in used }
    }

    /**
     * Seconds until a route of this phone goes out. The wall's own value counts
     * only once it was seen to fall; else this phone's clock, started when the
     * wall accepted the route. Null when neither is known.
     */
    private fun remaining(layer: BoardClimbLayer, nowElapsedMs: Long): Int? =
        layer.confirmedRemainingSeconds?.takeIf { layer.wallCountsDown }
            ?: (layer.litUntilElapsedMs ?: layer.unlistedUntilElapsedMs)
                ?.let { ((it - nowElapsedMs) / 1000L).coerceAtLeast(0L).toInt() }

    /** Seconds until someone else's route goes out: only what the wall itself counts down. */
    private fun remaining(layer: ExternalBoardLayer): Int? = layer.remainingSeconds.takeIf { layer.countsDown }

    /**
     * Lit routes that use one of [placements]. [exceptSlot] is the route of
     * this phone the climb replaces: its holds are free the moment it lights.
     * A route whose holds are not known is no blocker here: the controller
     * refuses a hold that is taken, and the climb then waits.
     */
    fun blockers(
        state: BoardLayerState,
        placements: Set<Int>,
        exceptSlot: Int?,
        nowElapsedMs: Long = SystemClock.elapsedRealtime(),
    ): List<QuantumWallBlocker> = buildList {
        if (placements.isEmpty()) return@buildList
        ownLit(state).filterNot { it.slot == exceptSlot }.forEach { layer ->
            val shared = layer.confirmedHolds.orEmpty().mapTo(mutableSetOf()) { it.placementId }
                .apply { retainAll(placements) }
            if (shared.isNotEmpty()) {
                add(QuantumWallBlocker(layer.litColor(), own = true, slot = layer.slot, shared, remaining(layer, nowElapsedMs)))
            }
        }
        state.externalLayers.forEach { layer ->
            val shared = layer.holds.orEmpty().mapTo(mutableSetOf()) { it.placementId }
                .apply { retainAll(placements) }
            if (shared.isNotEmpty()) {
                add(QuantumWallBlocker(layer.color, own = false, slot = null, shared, remaining(layer)))
            }
        }
    }

    /** Lighting a climb with [placements]: in the place of a lit route, or with a colour of its own. */
    fun lightPlan(
        state: BoardLayerState,
        placements: Set<Int>,
        newColour: Boolean,
        lampSlot: Int?,
        nowElapsedMs: Long = SystemClock.elapsedRealtime(),
        @ColorInt preferredColor: Int? = null,
        @ColorInt reservedColor: Int? = null,
    ): QuantumLampPlan.Light {
        val target = if (newColour) null else lampTarget(state, lampSlot)
        if (target != null) {
            return QuantumLampPlan.Light(
                move = true,
                slot = target.slot,
                color = target.litColor(),
                blockers = blockers(state, placements, exceptSlot = target.slot, nowElapsedMs),
                noRoom = false,
            )
        }
        val color = freeColor(state, preferredColor, reservedColor)
        val slot = freeSlot(state)
        return QuantumLampPlan.Light(
            move = false,
            slot = slot,
            color = color,
            blockers = blockers(state, placements, exceptSlot = null, nowElapsedMs),
            noRoom = color == null || slot == null ||
                state.occupiedCount >= BoardLayerManager.MAX_LAYER_IDENTITIES,
        )
    }

    /**
     * Seconds until the wall frees what [plan] waits for: every blocking route
     * has run out, and, on a full wall, the first route of all.
     */
    fun etaSeconds(state: BoardLayerState, plan: QuantumLampPlan.Light, nowElapsedMs: Long = SystemClock.elapsedRealtime()): Int? {
        val holds = plan.blockers.map { it.remainingSeconds ?: return null }.maxOrNull()
        val room = if (plan.noRoom) {
            (ownLit(state).map { remaining(it, nowElapsedMs) } + state.externalLayers.map { remaining(it) })
                .map { it ?: return null }.minOrNull()
        } else null
        return listOfNotNull(holds, room).maxOrNull()
    }

    /**
     * What names the lit route of this phone on [slot] for a climb that waits
     * for its place: the climb, or the route id when the climb is not known.
     * Sending the same climb again (more time, another colour) keeps it.
     */
    fun replaceKey(state: BoardLayerState, slot: Int?): String? =
        ownLit(state).firstOrNull { it.slot == slot }?.let { it.confirmedClimbUuid ?: it.confirmedRouteUuid }

    /**
     * How [waiting] lights once it can. It asked for the place of one lit
     * route; when that route has gone off meanwhile, or another climb was lit
     * in its place, it takes a place of its own, never the place of another
     * route of this phone.
     */
    fun waitingPlan(
        state: BoardLayerState,
        waiting: QuantumWaitingClimb,
        nowElapsedMs: Long = SystemClock.elapsedRealtime(),
    ): QuantumLampPlan.Light {
        val target = waiting.slot?.let { replaceKey(state, it) }
        val targetLit = target != null && (waiting.replaces == null || waiting.replaces == target)
        return lightPlan(
            state = state,
            placements = waiting.holds.mapTo(mutableSetOf()) { it.placementId },
            newColour = waiting.newColour || !targetLit,
            lampSlot = waiting.slot,
            nowElapsedMs = nowElapsedMs,
            preferredColor = waiting.color,
        )
    }

    /** Whether [climbUuid] is on the wall already, lit by this phone or by someone else. */
    fun isLit(state: BoardLayerState, climbUuid: String): Boolean =
        ownLit(state).any { it.confirmedClimbUuid == climbUuid } ||
            state.externalLayers.any { it.climbUuid == climbUuid }

    /**
     * Who is on the wall, without the countdowns: a climb the wall refused is
     * tried again only on a different wall.
     */
    fun wallSignature(state: BoardLayerState): List<String> =
        (state.layers.mapNotNull { layer ->
            layer.confirmedRouteUuid?.let { "${layer.userUuid}|$it|${layer.confirmedColor}" }
        } + state.externalLayers.map { "${it.userUuid}|${it.routeUuid}|${it.color}" }).sorted()

    /** What the lamp of the page showing [climbUuid] does. Null on a wall that is not read live. */
    fun lampPlan(
        state: BoardLayerState,
        climbUuid: String?,
        placements: Set<Int>,
        newColour: Boolean,
        lampSlot: Int?,
        waiting: QuantumWaitingClimb?,
        nowElapsedMs: Long = SystemClock.elapsedRealtime(),
    ): QuantumLampPlan? {
        if (climbUuid == null || state.quantumSyncStatus != QuantumControllerSyncStatus.LIVE) return null
        QuantumLayerUiPolicy.litLayerFor(state, climbUuid)?.let { return QuantumLampPlan.Off(it.slot, it.litColor()) }
        ownLit(state).firstOrNull { it.confirmedClimbUuid == climbUuid }
            ?.let { return QuantumLampPlan.Off(it.slot, it.litColor()) }
        state.externalLayers.firstOrNull { it.climbUuid == climbUuid }?.let { return QuantumLampPlan.Theirs(it.color) }
        if (waiting != null && waiting.climbUuid == climbUuid) {
            val plan = waitingPlan(state, waiting, nowElapsedMs)
            return QuantumLampPlan.Waiting(plan.color, plan.blockers, etaSeconds(state, plan, nowElapsedMs))
        }
        return lightPlan(
            state, placements, newColour, lampSlot, nowElapsedMs,
            reservedColor = promisedColor(state, waiting, nowElapsedMs),
        )
    }

    /**
     * Whether the plus is offered: a second colour makes sense only next to a
     * route this phone has lit, while a colour and a place are left. It is
     * offered on the lit route's own page too: that is where the climber stands
     * when the next climb is to be added, and a swipe would otherwise take the
     * route along. Not on a climb that waits or that somebody else has lit.
     */
    fun plusOffered(state: BoardLayerState, plan: QuantumLampPlan?): Boolean =
        (plan is QuantumLampPlan.Light || plan is QuantumLampPlan.Off) && roomForNewColour(state)

    /**
     * Whether a further route of this phone fits next to its lit ones: a
     * layer, a place on the wall and a colour are left. An armed plus ends
     * when this does.
     */
    fun roomForNewColour(state: BoardLayerState): Boolean {
        val own = ownLit(state)
        return own.isNotEmpty() && own.size < BoardLayerManager.MAX_LAYER_IDENTITIES &&
            state.occupiedCount < BoardLayerManager.MAX_LAYER_IDENTITIES && freeColor(state) != null
    }

    /** What becomes of a climb whose send did not light it. */
    enum class AfterFailure {
        /** An ordinary failed send: the page says why. */
        REPORT,

        /** The wall said "not now": the climb waits until the wall has changed. */
        WAIT_FOR_WALL,

        /** A waiting climb's send got lost: once more, shortly. */
        TRY_AGAIN,

        /** A waiting climb's send got lost too often: the wait ends. */
        GIVE_UP,
    }

    /** How often in a row a waiting climb's send may get lost. */
    const val MAX_WAIT_FAILURES = 3

    /**
     * [refused]: the wall or the checks said a hold, a place or the colour is
     * taken. [failures] counts this send among the waiting climb's lost ones.
     */
    fun afterFailure(refused: Boolean, wasWaiting: Boolean, failures: Int): AfterFailure = when {
        refused -> AfterFailure.WAIT_FOR_WALL
        !wasWaiting -> AfterFailure.REPORT
        failures >= MAX_WAIT_FAILURES -> AfterFailure.GIVE_UP
        else -> AfterFailure.TRY_AGAIN
    }

    /** Every route on the wall: this phone's first, then other climbers'. */
    fun dots(
        state: BoardLayerState,
        climbUuid: String?,
        lampSlot: Int?,
        blockers: List<QuantumWallBlocker> = emptyList(),
        nowElapsedMs: Long = SystemClock.elapsedRealtime(),
    ): List<QuantumWallDot> {
        val own = ownLit(state)
        val target = if (own.size > 1) lampTarget(state, lampSlot)?.slot else null
        val blockingOwn = blockers.filter { it.own }.mapTo(mutableSetOf()) { it.slot }
        val blockingColors = blockers.filterNot { it.own }.mapTo(mutableSetOf()) { it.color }
        return own.map { layer ->
            QuantumWallDot(
                color = layer.litColor(),
                own = true,
                slot = layer.slot,
                name = layer.confirmedClimbName?.takeIf { layer.confirmedClimbUuid != null || layer.controllerDetailsKnown },
                climbUuid = layer.confirmedClimbUuid,
                remainingSeconds = remaining(layer, nowElapsedMs),
                onPage = climbUuid != null && layer.confirmedClimbUuid == climbUuid,
                lampTarget = layer.slot == target,
                blocking = layer.slot in blockingOwn,
                resendable = layer.confirmedClimbUuid != null && !layer.confirmedHolds.isNullOrEmpty(),
            )
        } + state.externalLayers.map { layer: ExternalBoardLayer ->
            QuantumWallDot(
                color = layer.color,
                own = false,
                slot = null,
                name = layer.climbName,
                climbUuid = layer.climbUuid,
                remainingSeconds = remaining(layer),
                onPage = climbUuid != null && layer.climbUuid == climbUuid,
                lampTarget = false,
                blocking = layer.color in blockingColors,
                resendable = false,
            )
        }
    }

    /** Everything the climb page shows of the wall, decided in one place. */
    fun page(
        state: BoardLayerState,
        climbUuid: String?,
        placements: Set<Int>,
        newColour: Boolean,
        lampSlot: Int?,
        waiting: QuantumWaitingClimb?,
        nowElapsedMs: Long = SystemClock.elapsedRealtime(),
    ): QuantumWallPage {
        val live = state.quantumSyncStatus == QuantumControllerSyncStatus.LIVE
        val plan = lampPlan(state, climbUuid, placements, newColour, lampSlot, waiting, nowElapsedMs)
        val blockers = when (plan) {
            is QuantumLampPlan.Light -> plan.blockers
            is QuantumLampPlan.Waiting -> plan.blockers
            else -> emptyList()
        }
        val waitingLight = waiting?.takeIf { live }?.let { waitingPlan(state, it, nowElapsedMs) }
        val promised = waitingLight?.takeIf { !it.move }?.color
        val plus = plusOffered(state, plan)
        return QuantumWallPage(
            live = live,
            plan = plan,
            // With the plus armed the lamp replaces no route: none is marked.
            dots = dots(state, climbUuid, lampSlot, blockers, nowElapsedMs)
                .let { all -> if (newColour) all.map { it.copy(lampTarget = false) } else all },
            // One dashed dot at most: the climb that waits, else the colour the plus has ready.
            ghostColor = when {
                waiting != null -> waitingLight?.color
                newColour && plus -> freeColor(state)
                else -> null
            },
            ghostWaiting = waiting != null,
            ghostShown = waiting != null || (newColour && plus),
            plusOffered = plus,
            plusColor = freeColor(state, reserved = promised),
            blocked = blockedPlacements(blockers),
            waitingOnPage = plan is QuantumLampPlan.Waiting,
            waitingEtaSeconds = waitingLight?.let { etaSeconds(state, it, nowElapsedMs) },
            // The colour a waiting climb was promised is not offered for another route.
            freeColors = BoardLayerManager.LAYER_COLORS.filter { colour ->
                colour != promised &&
                    ownLit(state).none { it.litColor() == colour } && state.externalLayers.none { it.color == colour }
            },
            asOfElapsedMs = nowElapsedMs,
        )
    }

    /**
     * The colour ring a hold of the climb on the page gets when another lit
     * route holds it, by placement: the picture then says which route is in the way.
     */
    fun blockedPlacements(blockers: List<QuantumWallBlocker>): Map<Int, Int> = buildMap {
        blockers.forEach { blocker -> blocker.placements.forEach { putIfAbsent(it, blocker.color) } }
    }
}
