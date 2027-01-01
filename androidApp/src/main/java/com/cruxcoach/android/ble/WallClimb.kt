package com.cruxcoach.android.ble

import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.domain.board.BoardHold
import com.cruxcoach.domain.board.WallClimbColor

/** A climb this phone put on the wall, as it was sent. See [BoardBleConnection.wallClimbs]. */
data class WallClimb(
    val uuid: String,
    val name: String,
    val angle: Int,
    val difficultyAverage: Double?,
    val brand: BoardBrand,
    val layoutId: Long,
    /** The board size its LEDs were looked up for; null on boards without sizes. */
    val productSizeId: Long?,
    /** The holds that went out, mirrored if the climb was. Empty on a MoonBoard. */
    val holds: List<BoardHold>,
    val frames: String,
    /** Its colour while another climb is lit too; alone it shows its role colours. */
    val color: WallClimbColor,
    /** Every LED it needs. */
    val leds: Set<Int>,
)

/** What kind of picture this phone put on the wall last. See [BoardBleConnection.wallContent]. */
enum class WallContent {
    /** A climb; whoever sent it says which. */
    CLIMB,

    /** A relay guest's bytes. */
    GUEST_CLIMB,

    /** A game, a PaintBox picture, the editor's holds or an LED show: the climb that was lit before is gone,
     *  and nothing may go on calling it the one on the board. */
    OTHER_PICTURE,
}

/** A lit climb, or several, as they went out, for [BoardBleConnection.showAgain]. */
class SentPicture internal constructor(
    val holds: List<BoardHold>,
    val placementToLed: Map<Int, Int>,
    val roleColors: Map<Int, Int>?,
    val holdColors: Map<Int, Int>?,
    val climbUuid: String?,
    val shows: List<WallClimb>,
)

/** What the climber has chosen for the next climb while others are lit; it ends with them. */
data class WallChoice(
    /** The plus is on: the next climb the lamp lights joins the lit ones. */
    val plus: Boolean = false,
    /** The lit climb the lamp replaces next while several are lit; null is the first. */
    val replaces: String? = null,
    /** The list and a swipe go only to climbs that fit beside the lit ones. On with the plus;
     *  the climber can take it away, and then it stays away until the plus is pressed again. */
    val fitsOnly: Boolean = true,
)
