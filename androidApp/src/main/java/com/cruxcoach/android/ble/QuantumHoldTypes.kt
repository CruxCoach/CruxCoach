package com.cruxcoach.android.ble

import com.cruxcoach.domain.board.BoardHold
import com.cruxcoach.domain.board.HoldRole
import com.cruxcoach.domain.board.QuantumActivePlayer
import com.cruxcoach.domain.board.QuantumBoardPacketEncoder
import com.cruxcoach.domain.board.QuantumCommand

/*
 * Start and finish holds on the Quantum board, as eWalls 2.6.5 shows them.
 *
 * Evidence (eWalls 2.6.5 -> BoardSimulator capture, 29 Nov 2026, and static
 * analysis of 2.6.5): in "single mode", when the board's roster names no other
 * player, eWalls plays a route with its BOARD_SWIPE and then sends
 * SET_START_HOLDS (green) and SET_FINISH_HOLDS (red). The hold-type frames
 * carry no route or user, so they apply to the whole board. When the roster
 * later shows another player, eWalls repaints its own route in one colour so its
 * hold types do not linger.
 *
 * CruxCoach's choice: start holds white, not eWalls' green. The first layer's
 * default colour is green, so green starts would not stand out on the most
 * common lamp, and the Quantum climb picture shows starts white. Finish stays
 * red, as in eWalls.
 *
 * Assumption, not hardware evidence (BoardSimulator's model): hold types belong
 * to the route painted just before them; repainting that route, the same user's
 * next route, TURN_OFF_USER and TURN_OFF_ALL clear them.
 */

/** Diodes of one climb's start and finish holds. */
internal data class QuantumHoldTypeDiodes(val start: List<Int>, val finish: List<Int>) {
    val isEmpty: Boolean get() = start.isEmpty() && finish.isEmpty()

    /** SET_START_HOLDS in white, then SET_FINISH_HOLDS in red; an empty type is left out. */
    fun frames(): List<ByteArray> = buildList {
        if (start.isNotEmpty()) {
            addAll(QuantumBoardPacketEncoder.holdTypes(QuantumCommand.SET_START_HOLDS, QuantumHoldTypePolicy.START_RGB, start))
        }
        if (finish.isNotEmpty()) {
            addAll(QuantumBoardPacketEncoder.holdTypes(QuantumCommand.SET_FINISH_HOLDS, QuantumHoldTypePolicy.FINISH_RGB, finish))
        }
    }
}

/** This phone's route that may carry hold types, and what it takes to repaint it. */
internal data class QuantumMarkedRoute(
    val board: BoardLayerBoardIdentity,
    val routeId: String,
    val userId: String,
    /** Protocol RGB, low 24 bits. */
    val color: Int,
    /** Every diode of the route, for the repaint. */
    val diodes: List<Int>,
)

internal enum class QuantumHoldTypeStep {
    /** Nothing to do. */
    KEEP,
    /** Repaint the marked route with its own play frame, which clears its hold types. */
    REPAINT,
    /** The marked route is no longer on the board: forget it, write nothing. */
    FORGET,
}

internal object QuantumHoldTypePolicy {

    /** Start holds: white. eWalls 2.6.5 sends green 00ff00, which is also the
     * first layer's default colour; white matches the climb picture. */
    const val START_RGB = 0xffffff

    /** Finish holds: red, as in eWalls 2.6.5. */
    const val FINISH_RGB = 0xff0000

    /** Start and finish diodes by role class, the classification the board
     * picture uses. Holds without a diode are left out. */
    fun diodes(holds: List<BoardHold>, placementToLed: Map<Int, Int>): QuantumHoldTypeDiodes {
        fun of(roleClass: Int) = holds
            .filter { HoldRole.roleClass(it.roleId) == roleClass }
            .mapNotNull { placementToLed[it.placementId] }
            .distinct()
        return QuantumHoldTypeDiodes(start = of(HoldRole.START), finish = of(HoldRole.FINISH))
    }

    /** eWalls' single mode for the route just played: the roster names exactly
     * one player, and it is this route of this user in this colour. */
    fun isSingleMode(
        players: List<QuantumActivePlayer>,
        routeId: String,
        userId: String,
        color: Int,
    ): Boolean = players.size == 1 && players.single().matches(routeId, userId, color)

    /** Whether the roster still names [marked]. */
    fun names(players: List<QuantumActivePlayer>, marked: QuantumMarkedRoute): Boolean =
        players.any { it.matches(marked.routeId, marked.userId, marked.color) }

    /**
     * Before this phone plays a route for [userId] on [board], with [players]
     * the precondition roster. A route of another identity would leave the
     * marked route's hold types next to a second route: repaint it first, as
     * eWalls does. A route of the same identity takes the marked one's place
     * and clears them itself.
     */
    fun beforePlay(
        marked: QuantumMarkedRoute?,
        board: BoardLayerBoardIdentity?,
        userId: String,
        players: List<QuantumActivePlayer>,
    ): QuantumHoldTypeStep = when {
        marked == null || marked.board != board -> QuantumHoldTypeStep.KEEP
        // Gone (play time over, removed elsewhere): never light it again.
        !names(players, marked) -> QuantumHoldTypeStep.FORGET
        marked.userId.equals(userId, ignoreCase = true) -> QuantumHoldTypeStep.KEEP
        else -> QuantumHoldTypeStep.REPAINT
    }

    /**
     * After an authoritative roster from the connected board. [connectedToMarkedBoard]:
     * the link is fenced to [QuantumMarkedRoute.board]; another board's roster
     * says nothing about the marked route.
     */
    fun afterRoster(
        marked: QuantumMarkedRoute?,
        players: List<QuantumActivePlayer>,
        connectedToMarkedBoard: Boolean,
    ): QuantumHoldTypeStep = when {
        marked == null || !connectedToMarkedBoard -> QuantumHoldTypeStep.KEEP
        !names(players, marked) -> QuantumHoldTypeStep.FORGET
        players.any { !it.matches(marked.routeId, marked.userId, marked.color) } -> QuantumHoldTypeStep.REPAINT
        else -> QuantumHoldTypeStep.KEEP
    }

    private fun QuantumActivePlayer.matches(routeId: String, userId: String, color: Int): Boolean =
        this.routeId.equals(routeId, ignoreCase = true) &&
            this.userId.equals(userId, ignoreCase = true) &&
            (this.color and 0xffffff) == (color and 0xffffff)
}

/**
 * Whether the rack knows of nothing else lit on the board besides [slot]: no
 * other own layer (also one the board accepted without listing it), no other
 * app's route and no PaintBox colour. The transport adds the roster check
 * after the play; both must hold before hold types are sent.
 */
internal fun BoardLayerState.quantumHoldTypesAllowed(slot: Int): Boolean =
    externalLayers.isEmpty() &&
        litPaintUsers.isEmpty() &&
        layers.none { it.slot != slot && it.confirmedRouteUuid != null }
