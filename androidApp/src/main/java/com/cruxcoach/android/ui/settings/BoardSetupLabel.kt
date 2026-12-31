package com.cruxcoach.android.ui.settings

import com.cruxcoach.android.data.BoardConstants
import com.cruxcoach.android.data.BoardSetup
import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.domain.board.MoonBoardVariant
import com.cruxcoach.domain.board.QuantumBoardModel
import com.cruxcoach.domain.board.ShinyWallVariant

/**
 * [boardSelectionLabel] for a remembered layout, from the bundled tables, so it
 * needs no catalogue. Null for a layout this version does not know.
 */
internal fun boardSetupLabel(setup: BoardSetup): String? {
    val sizeId = setup.productSizeId
    val detail = when (setup.brand) {
        BoardBrand.KILTER -> {
            if (setup.layoutId != BoardConstants.KILTER_ORIGINAL_LAYOUT &&
                setup.layoutId != BoardConstants.KILTER_HOMEWALL_LAYOUT
            ) return null
            sizeId?.let { BoardConstants.sizeLabel(BoardConstants.KILTER_KNOWN_SIZES, it) }
        }
        BoardBrand.MOONBOARD -> MoonBoardVariant.fromLayoutId(setup.layoutId.toLong())?.displayName ?: return null
        BoardBrand.SHINYWALL -> ShinyWallVariant.fromLayoutId(setup.layoutId.toLong())?.displayName ?: return null
        BoardBrand.QUANTUM -> QuantumBoardModel.fromLayoutId(setup.layoutId.toLong())?.displayName ?: return null
        else -> {
            val variants = BoardConstants.auroraVariants(setup.brand)
            val variant = variants.firstOrNull { it.layoutId == setup.layoutId }
            if (variants.isNotEmpty() && variant == null) return null
            val size = BoardConstants.auroraBundledSizes(setup.brand).firstOrNull { it.id.toInt() == sizeId }
            listOfNotNull(variant?.displayName, size?.let { BoardConstants.auroraSizeLabel(setup.brand, it) })
                .joinToString(" · ")
        }
    }
    return boardSelectionLabel(setup.brand, setup.layoutId, detail)
}
