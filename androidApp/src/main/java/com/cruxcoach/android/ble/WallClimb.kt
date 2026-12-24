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

/** What the climber has chosen for the next climb while others are lit; it ends with them. */
data class WallChoice(
    /** The plus is on: the next climb the lamp lights joins the lit ones. */
    val plus: Boolean = false,
    /** The lit climb the lamp replaces next while several are lit; null is the first. */
    val replaces: String? = null,
)
