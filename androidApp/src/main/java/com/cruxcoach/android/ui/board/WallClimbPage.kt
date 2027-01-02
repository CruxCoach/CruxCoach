package com.cruxcoach.android.ui.board

import android.content.res.Resources
import androidx.compose.ui.graphics.Color
import com.cruxcoach.android.R
import com.cruxcoach.android.ble.WallChoice
import com.cruxcoach.android.ble.WallClimb
import com.cruxcoach.data.repository.ClimbWithStats
import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.domain.board.BoardHold
import com.cruxcoach.domain.board.HoldRole
import com.cruxcoach.data.repository.brand
import com.cruxcoach.domain.board.MoonBoardFrameEncoder
import com.cruxcoach.domain.board.WallClimbColor
import com.cruxcoach.domain.board.WallClimbPolicy

/** Why a climb cannot light beside the lit ones. */
internal enum class WallMisfit {
    /** A hold, or on a MoonBoard its LED, belongs to another lit climb. */
    HOLDS,

    /** The lit climbs are at another angle. */
    ANGLE,

    /** Another board, layout or size. */
    BOARD,

    /** A route with several pictures. */
    ROUTE,

    /** More LEDs than the controller takes or can power. */
    TOO_MANY;

    /** One short sentence; [page] has the numbers. */
    fun message(resources: Resources, page: WallClimbPage?): String = when (this) {
        HOLDS -> (page?.blocked?.size ?: 0).coerceAtLeast(1)
            .let { resources.getQuantityString(R.plurals.wall_climb_misfit_holds, it, it) }
        ANGLE -> resources.getString(R.string.wall_climb_misfit_angle, page?.lit?.firstOrNull()?.angle ?: 0)
        BOARD -> resources.getString(R.string.wall_climb_misfit_board)
        ROUTE -> resources.getString(R.string.wall_climb_misfit_route)
        TOO_MANY -> resources.getString(R.string.wall_climb_misfit_too_many)
    }
}

/** What a press on the lamp does while climbs of this phone are lit. */
internal sealed interface WallLampAction {
    /** The ordinary send: the climb goes on the wall alone, in its role colours. */
    data object Alone : WallLampAction

    /** The climb is lit: only [rest] stays. */
    data class Off(val rest: List<WallClimb>) : WallLampAction

    /** [target] is the whole picture, [added] the climb of the page in it. */
    data class Light(val target: List<WallClimb>, val added: WallClimb) : WallLampAction

    data class No(val why: WallMisfit) : WallLampAction
}

/** The climb of a page as it would go on the wall. */
internal data class WallCandidate(
    /** Its colour is not decided yet. */
    val climb: WallClimb,
    val ledsByHold: Map<Int, Set<Int>>,
    /** A boulder, not a route with several pictures. */
    val onePicture: Boolean,
)

/** What the connected board can show; see [WallClimbBoard]. */
internal data class WallLimits(
    val maxClimbs: Int,
    /** False where another phone can write without this one knowing: the lamp of a
     *  climb that is lit alone then sends it again instead of clearing the wall. */
    val lampTurnsOffAlone: Boolean,
    /** The LEDs a lit climb needs now (a MoonBoard's depend on its LED setting). */
    val leds: (WallClimb) -> Set<Int> = WallClimb::leds,
    /** Whether the controller takes these climbs in one picture. */
    val takes: (List<WallClimb>) -> Boolean = { true },
)

/**
 * The wall as a climb page shows it while this phone has climbs lit, on boards
 * that show one picture: lamp, plus, dots, colours. Same look and logic as
 * [QuantumWallPage]; these boards count no play time and have no other
 * climbers' routes, so nothing waits.
 */
internal data class WallClimbPage(
    /** The climb of the page this was decided for. */
    val candidate: WallClimb,
    val lit: List<WallClimb>,
    val action: WallLampAction,
    val lamp: QuantumLampPlan,
    val dots: List<QuantumWallDot>,
    val plusOffered: Boolean,
    val plusArmed: Boolean,
    val plusColor: Int?,
    /** Each climb has one colour: several are lit, or the plus is on and the next one makes it so. */
    val oneColour: Boolean,
    /** Holds of the page's climb another lit climb needs, with that climb's colour. */
    val blocked: Map<Int, Int>,
    /** Colours a lit climb can change to. */
    val freeColors: List<Int>,
    /** One of several lit climbs, which this page's climb would take the place of. */
    val leaving: WallClimb?,
) {
    /** The picture of [climb], this page's or its neighbour in a swipe; null: role colours as ever.
     *  A list can mix boards: another board's climb has nothing to do with this wall. */
    fun picture(climb: ClimbWithStats?, holds: List<BoardHold>, unlit: Color): WallPicture? {
        val uuid = climb?.uuid
        if (!oneColour || uuid == null || climb.brand != lit.first().brand || climb.layoutId != lit.first().layoutId) return null
        // Still alone on the wall it has its role colours there, with the plus on or off.
        if (lit.singleOrNull()?.uuid == uuid) return null
        // Lit as this page draws it. The other side of a mirrored climb is as unlit as any other climb.
        val here = lit.firstOrNull { it.uuid == uuid && it.holds.toSet() == holds.toSet() }
            ?: lit.firstOrNull { it.uuid == uuid && it.holds.isEmpty() }
        val onPage = uuid == candidate.uuid
        val others = lit.filterNot { it == here }
        // A hold this climb needs too is drawn as this climb's.
        val own = pictureHolds(climb.brand, holds, climb.frames).mapTo(HashSet()) { it.placementId }
        return WallPicture(
            ownColor = here?.let { Color(it.color.argb) } ?: unlit,
            otherHolds = buildMap {
                others.forEach { other ->
                    val color = Color(other.color.argb).copy(alpha = if (onPage && other == leaving) LEAVING_ALPHA else 1f)
                    other.pictureHolds().forEach { put(it.placementId, color) }
                }
            },
            otherFeet = others.flatMap { it.holds }
                .filter { HoldRole.roleClass(it.roleId) == HoldRole.FOOT }.map { it.placementId }.toSet(),
            marks = buildMap {
                fun mark(climb: WallClimb, hold: BoardHold) =
                    WallClimbPolicy.holdMark(climb.brand, hold.roleId)?.let { put(hold.placementId, Color(it.argb)) }
                others.forEach { other -> other.pictureHolds().filter { it.placementId !in own }.forEach { mark(other, it) } }
                here?.let { shown -> shown.pictureHolds().forEach { mark(shown, it) } }
            },
            blocked = if (onPage) blocked else emptyMap(),
        )
    }
}

/** How strongly the climb that goes off with the next press is drawn. */
private const val LEAVING_ALPHA = 0.4f

/** A climb and the ones lit beside it, each in one colour. */
internal data class WallPicture(
    val ownColor: Color,
    val otherHolds: Map<Int, Color>,
    /** Those of [otherHolds] that are feet only: smaller rings, as on the climb's own page. */
    val otherFeet: Set<Int>,
    /** Start and top holds of the lit climbs, this one's too once it is lit, in the colour they have on the wall. */
    val marks: Map<Int, Color>,
    /** This climb's holds another one needs, with that one's colour. */
    val blocked: Map<Int, Int>,
)

/** The holds of a climb as the picture knows them. */
private fun WallClimb.pictureHolds(): List<BoardHold> = pictureHolds(brand, holds, frames)

private fun pictureHolds(brand: BoardBrand, holds: List<BoardHold>, frames: String): List<BoardHold> =
    if (brand != BoardBrand.MOONBOARD) holds else MoonBoardFrameEncoder.parseHolds(frames).map { (id, role) -> BoardHold(id, role) }

/**
 * Several climbs on boards that show one picture: what the page offers. Pure.
 *
 * - Without the plus one climb replaces the other, as it always did.
 * - With the plus the next climb joins, when no LED belongs to both.
 * - Several lit: the lamp replaces the one marked in the overview, else the first.
 */
internal object WallClimbPages {

    /** The dot of a climb that is lit alone: it has its role colours, not one of its own. */
    const val ALONE = 0xFFFFFFFF.toInt()

    /** Several climbs are what this is about: the plus is on, or several are lit. With one lit and no
     *  plus the next climb replaces it, and every climb can. */
    fun several(lit: List<WallClimb>, choice: WallChoice): Boolean = lit.isNotEmpty() && (choice.plus || lit.size > 1)

    /** The lit climb the next one takes the place of; null when it joins them. */
    private fun replacedNext(lit: List<WallClimb>, choice: WallChoice): WallClimb? =
        if (choice.plus) null else lit.firstOrNull { it.uuid == choice.replaces } ?: lit.first()

    /** The colour the next climb gets; null when the wall is full. */
    fun nextColor(lit: List<WallClimb>, choice: WallChoice): WallClimbColor? =
        replacedNext(lit, choice)?.color ?: WallClimbPolicy.nextColor(lit.first().brand, lit.map { it.color })

    /** Null when this phone has nothing lit: the page is then the ordinary one. */
    fun page(
        lit: List<WallClimb>,
        choice: WallChoice,
        candidate: WallCandidate,
        limits: WallLimits,
    ): WallClimbPage? {
        if (lit.isEmpty()) return null
        val climb = candidate.climb
        val armed = choice.plus
        val here = lit.firstOrNull { it.uuid == climb.uuid }
        val showsPage = here != null && here.frames == climb.frames && here.holds.toSet() == climb.holds.toSet()
        // The lit climb this one takes the place of: itself in another form, else the marked one.
        val replaced = here ?: replacedNext(lit, choice)
        val others = lit.filterNot { it == replaced }
        val color = replaced?.color ?: WallClimbPolicy.nextColor(climb.brand, lit.map { it.color })
        val action = when {
            showsPage && (lit.size > 1 || limits.lampTurnsOffAlone) -> WallLampAction.Off(others)
            others.isEmpty() -> WallLampAction.Alone
            else -> misfit(others, candidate, color, limits)?.let(WallLampAction::No) ?: run {
                val added = climb.copy(color = requireNotNull(color))
                WallLampAction.Light(
                    target = if (replaced != null) lit.map { if (it == replaced) added else it } else lit + added,
                    added = added,
                )
            }
        }
        val leaving = replaced.takeIf { here == null && lit.size > 1 }
        val oneColour = lit.size > 1 || armed
        val roomLeft = lit.size < limits.maxClimbs
        val nextColor = WallClimbPolicy.nextColor(climb.brand, lit.map { it.color }).takeIf { roomLeft }
        val blocked = if (action is WallLampAction.No && action.why == WallMisfit.HOLDS) {
            blockedHolds(others, candidate, limits)
        } else emptyMap()
        return WallClimbPage(
            candidate = climb,
            lit = lit,
            action = action,
            lamp = when (action) {
                is WallLampAction.Off -> QuantumLampPlan.Off(
                    slot = lit.indexOf(here),
                    color = if (lit.size > 1) requireNotNull(here).color.argb else ALONE,
                )
                is WallLampAction.No -> QuantumLampPlan.NoFit(color?.argb)
                WallLampAction.Alone, is WallLampAction.Light -> QuantumLampPlan.Light(
                    move = !armed,
                    slot = null,
                    color = color?.argb.takeIf { action is WallLampAction.Light },
                    blockers = emptyList(),
                    noRoom = false,
                )
            },
            dots = lit.mapIndexed { index, shown ->
                QuantumWallDot(
                    // As the picture on this page: alone, a climb has its role colours on its own page.
                    color = if (lit.size > 1 || armed && here == null) shown.color.argb else ALONE,
                    own = true,
                    slot = index,
                    name = shown.name,
                    climbUuid = shown.uuid,
                    remainingSeconds = null,
                    onPage = shown.uuid == climb.uuid,
                    lampTarget = shown == leaving,
                    blocking = false,
                    resendable = lit.size > 1,
                )
            },
            plusOffered = nextColor != null,
            plusArmed = armed && nextColor != null,
            plusColor = nextColor?.argb,
            oneColour = oneColour,
            blocked = blocked,
            freeColors = WallClimbPolicy.palette(climb.brand).map(WallClimbColor::argb)
                .filterNot { argb -> lit.any { it.color.argb == argb } },
            leaving = leaving,
        )
    }

    /** Whether the lamp would light this climb beside others of [lit], while [several] are wanted. */
    fun fits(lit: List<WallClimb>, choice: WallChoice, candidate: WallCandidate, limits: WallLimits): Boolean =
        misfit(lit - setOfNotNull(replacedNext(lit, choice)), candidate, nextColor(lit, choice), limits) == null

    private fun misfit(
        others: List<WallClimb>,
        candidate: WallCandidate,
        color: WallClimbColor?,
        limits: WallLimits,
    ): WallMisfit? {
        val climb = candidate.climb
        val wall = others.first()
        return when {
            climb.brand != wall.brand || climb.layoutId != wall.layoutId ||
                climb.productSizeId != wall.productSizeId || candidate.ledsByHold.isEmpty() ||
                // Part of a climb beside another one would be hard to spot on the wall.
                climb.holds.any { it.placementId !in candidate.ledsByHold } -> WallMisfit.BOARD
            !candidate.onePicture -> WallMisfit.ROUTE
            others.any { it.angle != climb.angle } -> WallMisfit.ANGLE
            blockedHolds(others, candidate, limits).isNotEmpty() -> WallMisfit.HOLDS
            color == null || others.size >= limits.maxClimbs ||
                !limits.takes(others + climb.copy(color = color)) -> WallMisfit.TOO_MANY
            else -> null
        }
    }

    private fun blockedHolds(
        others: List<WallClimb>,
        candidate: WallCandidate,
        limits: WallLimits,
    ): Map<Int, Int> = buildMap {
        others.forEach { other ->
            WallClimbPolicy.blockedHolds(candidate.ledsByHold, limits.leds(other))
                .forEach { putIfAbsent(it, other.color.argb) }
        }
    }
}
