package com.cruxcoach.android.ui.settings

import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.domain.board.MoonBoardVariant
import com.cruxcoach.domain.board.QuantumBoardModel
import com.cruxcoach.domain.board.ShinyWallVariant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class BoardConfigurationMismatchTest {
    @Test
    fun `a Quantum model read from the board leaves nothing to choose`() {
        val proved = connectedBoardConfigurationMismatch(
            activeBrand = BoardBrand.KILTER,
            connectedBrand = BoardBrand.QUANTUM,
            connectedQuantumModel = QuantumBoardModel.M,
        )
        assertNotNull(proved)
        assertEquals(QuantumBoardModel.M.layoutId, proved.prefill.layoutId)
        assertTrue(proved.prefill.controllerProvedModel)

        // The model was not read yet: the user still has to pick it.
        val brandOnly = connectedBoardConfigurationMismatch(
            activeBrand = BoardBrand.KILTER,
            connectedBrand = BoardBrand.QUANTUM,
        )
        assertNotNull(brandOnly)
        assertFalse(brandOnly.prefill.controllerProvedModel)

        // Kilter and MoonBoard names prove only the brand; their layout is a default.
        val moon = connectedBoardConfigurationMismatch(
            activeBrand = BoardBrand.KILTER,
            connectedBrand = BoardBrand.MOONBOARD,
        )
        assertNotNull(moon)
        assertFalse(moon.prefill.controllerProvedModel)
    }

    @Test
    fun `connection mismatch prefills common MoonBoard 2016 landing choice`() {
        val mismatch = connectedBoardConfigurationMismatch(
            activeBrand = BoardBrand.KILTER,
            connectedBrand = BoardBrand.MOONBOARD,
        )

        assertNotNull(mismatch)
        assertEquals(BoardMismatchKind.ACTIVE_BRAND, mismatch.kind)
        assertEquals(BoardBrand.MOONBOARD, mismatch.prefill.brand)
        assertEquals(BoardPickerPrefillSource.CONNECTED_CONTROLLER, mismatch.prefill.source)
        assertEquals(MoonBoardVariant.MOONBOARD_2016.layoutId, mismatch.prefill.layoutId)
        assertNull(mismatch.prefill.productSizeId)
    }

    @Test
    fun `matching connection does not interrupt the user`() {
        assertNull(
            connectedBoardConfigurationMismatch(
                activeBrand = BoardBrand.TENSION,
                connectedBrand = BoardBrand.TENSION,
            ),
        )
    }

    @Test
    fun `a Shiny Wall connected under another board prefills the hinted variant`() {
        val mismatch = connectedBoardConfigurationMismatch(
            activeBrand = BoardBrand.KILTER,
            connectedBrand = BoardBrand.SHINYWALL,
            connectedShinyVariantHint = ShinyWallVariant.ST5,
        )
        assertNotNull(mismatch)
        assertEquals(BoardMismatchKind.ACTIVE_BRAND, mismatch.kind)
        assertEquals(ShinyWallVariant.ST5.layoutId, mismatch.prefill.layoutId)
        val noHint = connectedBoardConfigurationMismatch(BoardBrand.KILTER, BoardBrand.SHINYWALL)
        assertEquals(ShinyWallVariant.ST1.layoutId, noHint?.prefill?.layoutId)
    }

    @Test
    fun `another layout of the connected brand is no question of the brand`() {
        assertNull(
            connectedBoardConfigurationMismatch(
                activeBrand = BoardBrand.SHINYWALL,
                connectedBrand = BoardBrand.SHINYWALL,
                connectedShinyVariantHint = ShinyWallVariant.ST1,
            ),
        )
        assertNull(connectedBoardConfigurationMismatch(BoardBrand.QUANTUM, BoardBrand.QUANTUM, QuantumBoardModel.XL))
    }

    @Test
    fun `the Shiny Wall hint comes only from a Shiny Wall controller name`() {
        assertEquals(ShinyWallVariant.ST5, shinyWallVariantHint(BoardBrand.SHINYWALL, "ShinyWall_STMF_Gym2"))
        assertNull(shinyWallVariantHint(BoardBrand.KILTER, "ShinyWall_STP_Gym3"))
        assertNull(shinyWallVariantHint(BoardBrand.SHINYWALL, null))
        assertNull(shinyWallVariantHint(BoardBrand.SHINYWALL, "Kilter Board#1234@3"))
    }

    @Test
    fun `connection mismatch trusts verified Quantum model`() {
        val mismatch = connectedBoardConfigurationMismatch(
            activeBrand = BoardBrand.KILTER,
            connectedBrand = BoardBrand.QUANTUM,
            connectedQuantumModel = QuantumBoardModel.XL,
        )

        assertNotNull(mismatch)
        assertEquals(QuantumBoardModel.XL.layoutId, mismatch.prefill.layoutId)
        assertEquals(QuantumBoardModel.XL.productSizeId.toInt(), mismatch.prefill.productSizeId)
    }

    @Test
    fun `connected Kilter controller wins and prefills 12x12 with kickboard`() {
        val mismatch = resolveBoardConfigurationMismatch(
            BoardSendIdentity(
                climbBrand = BoardBrand.MOONBOARD,
                climbLayoutId = MoonBoardVariant.MOONBOARD_2016.layoutId,
                activeBrand = BoardBrand.MOONBOARD,
                activeLayoutId = MoonBoardVariant.MOONBOARD_2016.layoutId,
                activeProductSizeId = null,
                connectedBrand = BoardBrand.KILTER,
            )
        )

        assertNotNull(mismatch)
        assertEquals(BoardMismatchKind.CONNECTED_BRAND, mismatch.kind)
        assertEquals(BoardBrand.KILTER, mismatch.prefill.brand)
        assertEquals(BoardPickerPrefillSource.CONNECTED_CONTROLLER, mismatch.prefill.source)
        assertEquals(1L, mismatch.prefill.layoutId)
        assertEquals(10, mismatch.prefill.productSizeId)
    }

    @Test
    fun `verified Quantum controller prefills exact model`() {
        val model = QuantumBoardModel.M
        val mismatch = resolveBoardConfigurationMismatch(
            BoardSendIdentity(
                climbBrand = BoardBrand.QUANTUM,
                climbLayoutId = QuantumBoardModel.XL.layoutId,
                activeBrand = BoardBrand.QUANTUM,
                activeLayoutId = QuantumBoardModel.XL.layoutId,
                activeProductSizeId = QuantumBoardModel.XL.productSizeId.toInt(),
                connectedBrand = BoardBrand.QUANTUM,
                connectedQuantumModel = model,
            )
        )

        assertNotNull(mismatch)
        assertEquals(BoardMismatchKind.CONNECTED_MODEL, mismatch.kind)
        assertEquals(model.layoutId, mismatch.prefill.layoutId)
        assertEquals(model.productSizeId.toInt(), mismatch.prefill.productSizeId)
    }

    @Test
    fun `zero overlap keeps size unresolved`() {
        val identity = BoardSendIdentity(
            climbBrand = BoardBrand.KILTER,
            climbLayoutId = 8L,
            activeBrand = BoardBrand.KILTER,
            activeLayoutId = 8L,
            activeProductSizeId = 12,
            connectedBrand = BoardBrand.KILTER,
        )

        val mismatch = boardSizeMismatch(identity)

        assertEquals(BoardMismatchKind.ACTIVE_SIZE, mismatch.kind)
        assertEquals(8L, mismatch.prefill.layoutId)
        assertNull(mismatch.prefill.productSizeId)
    }

}
