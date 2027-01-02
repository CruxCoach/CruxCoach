package com.cruxcoach.android.data

import com.cruxcoach.data.repository.BoardWall
import com.cruxcoach.data.repository.boardSerialKey
import com.cruxcoach.domain.board.BoardBrand

/**
 * What Kilter's gym list says about a controller. Every Kilter board advertises
 * "Kilter Board" and a serial, and neither tells the layout or size; the gyms
 * enter the serial with the wall. They keep that list by hand, so this is a
 * suggestion and never replaces what the climber chose for a board.
 */
internal object ListedKilterSetups {

    /** [boardSerialKey] of a listed controller to its layout and size. */
    fun of(walls: List<BoardWall>): Map<String, BoardSetup> = walls
        .filter { !it.serialNumber.isNullOrBlank() }
        .groupBy({ boardSerialKey(it.serialNumber.orEmpty()) }, { it.setup() })
        // One serial entered for two different walls: one of them is wrong.
        .mapNotNull { (serial, setups) -> setups.distinct().singleOrNull()?.let { serial to it } }
        .toMap()

    /** Null for a layout or size this version cannot light, or a pair that does not belong together. */
    private fun BoardWall.setup(): BoardSetup? {
        val size = BoardConstants.KILTER_KNOWN_SIZES.firstOrNull { it.id.toInt() == productSizeId } ?: return null
        val layout = BoardConstants.layoutIdForProduct(size.productId.toInt())
        return BoardSetup(BoardBrand.KILTER, layout, size.id.toInt()).takeIf { layout == layoutId }
    }
}
