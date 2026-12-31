package com.cruxcoach.android.data

import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.domain.board.MoonBoardVariant
import com.cruxcoach.domain.board.QuantumBoardModel
import com.cruxcoach.domain.board.ShinyWallName
import com.cruxcoach.domain.board.ShinyWallVariant

internal val QuantumBoardModel.setup: BoardSetup
    get() = BoardSetup(BoardBrand.QUANTUM, layoutId.toInt(), productSizeId.toInt())

internal val ShinyWallVariant.setup: BoardSetup
    get() = BoardSetup(BoardBrand.SHINYWALL, layoutId.toInt(), productSizeId.toInt())

/**
 * What a board's Bluetooth name says about its kind; null for the brands whose
 * boards all advertise the same name. The variant in a Shiny Wall's name is not
 * always right, so the climber's own choice for that wall counts more. Quantum
 * names only its Belay Board (`QBB_`); the other models show once connected.
 */
internal fun advertisedSetup(brand: BoardBrand, bluetoothName: String): BoardSetup? = when (brand) {
    BoardBrand.SHINYWALL -> ShinyWallName.parse(bluetoothName)?.variantHint?.setup
    BoardBrand.QUANTUM -> QuantumBoardModel.BELAY.setup.takeIf { bluetoothName.startsWith("QBB_") }
    else -> null
}

/**
 * The kinds a climber can choose for a board of [brand], common ones first.
 * From the bundled tables, so it needs no catalogue. Empty where there is
 * nothing to choose: one kind only, or a controller that reports its model.
 */
internal fun selectableSetups(brand: BoardBrand): List<BoardSetup> = when (brand) {
    BoardBrand.KILTER -> BoardConstants.KILTER_KNOWN_SIZES
        .map { BoardSetup(brand, BoardConstants.layoutIdForProduct(it.productId.toInt()), it.id.toInt()) }
        .sortedWith(compareBy({ it.layoutId }, { -(BoardConstants.DEFAULT_SIZE_FREQUENCY[it.productSizeId] ?: 0L) }))
    BoardBrand.MOONBOARD -> MoonBoardVariant.entries.map { BoardSetup(brand, it.layoutId.toInt(), null) }
    BoardBrand.SHINYWALL -> ShinyWallVariant.SUPPORTED.map { it.setup }
    BoardBrand.QUANTUM -> emptyList()
    else -> {
        val sizes = BoardConstants.auroraBundledSizes(brand)
        val variants = BoardConstants.auroraVariants(brand)
        if (variants.isNotEmpty()) {
            variants.flatMap { variant ->
                sizes.filter { it.productId.toInt() == variant.productId }.map { BoardSetup(brand, variant.layoutId, it.id.toInt()) }
            }
        } else {
            val layoutId = BoardConstants.AURORA_SINGLE_LAYOUT_DEFAULTS[brand]?.first
            if (layoutId == null) emptyList() else sizes.map { BoardSetup(brand, layoutId, it.id.toInt()) }
        }
    }
}.takeIf { it.size > 1 }.orEmpty()
