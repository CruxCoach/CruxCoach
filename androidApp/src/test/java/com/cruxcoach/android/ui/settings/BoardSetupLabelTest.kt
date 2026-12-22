package com.cruxcoach.android.ui.settings

import com.cruxcoach.android.data.BoardSetup
import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.domain.board.MoonBoardVariant
import com.cruxcoach.domain.board.ShinyWallVariant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

class BoardSetupLabelTest {
    @Test
    fun `the two Tension Board 2 layouts read differently`() {
        val mirror = boardSetupLabel(BoardSetup(BoardBrand.TENSION, 10, 6))
        val spray = boardSetupLabel(BoardSetup(BoardBrand.TENSION, 11, 6))
        assertEquals("Tension Board 2 (Mirror) · 12 high x 12 wide", mirror)
        assertEquals("Tension Board 2 (Spray) · 12 high x 12 wide", spray)
    }

    @Test
    fun `every family names its layout without a catalogue`() {
        assertEquals("MoonBoard 2016", boardSetupLabel(BoardSetup(BoardBrand.MOONBOARD, MoonBoardVariant.MOONBOARD_2016.layoutId.toInt(), null)))
        assertNotEquals(
            boardSetupLabel(BoardSetup(BoardBrand.SHINYWALL, ShinyWallVariant.ST1.layoutId.toInt(), null)),
            boardSetupLabel(BoardSetup(BoardBrand.SHINYWALL, ShinyWallVariant.ST2.layoutId.toInt(), null)),
        )
        assertNotEquals(boardSetupLabel(BoardSetup(BoardBrand.KILTER, 1, 10)), boardSetupLabel(BoardSetup(BoardBrand.KILTER, 8, 17)))
        assertNotNull(boardSetupLabel(BoardSetup(BoardBrand.SOILL, 1, 1)))
    }

    @Test
    fun `an unknown layout and a Quantum model have no label`() {
        assertNull(boardSetupLabel(BoardSetup(BoardBrand.TENSION, 99, 6)))
        assertNull(boardSetupLabel(BoardSetup(BoardBrand.KILTER, 99, 10)))
        assertNull(boardSetupLabel(BoardSetup(BoardBrand.QUANTUM, 9101, 9201)))
    }

    @Test
    fun `switching the family starts at the layout remembered for the connected board`() {
        val mismatch = assertNotNull(connectedBoardConfigurationMismatch(BoardBrand.KILTER, BoardBrand.TENSION))
        assertNull(mismatch.prefill.layoutId)
        val guided = mismatch.withRememberedSetup(BoardSetup(BoardBrand.TENSION, 11, 8)).prefill
        assertEquals(11L, guided.layoutId)
        assertEquals(8, guided.productSizeId)
        // Nothing remembered, or something from another family: the usual landing choice.
        assertSame(mismatch, mismatch.withRememberedSetup(null))
        assertSame(mismatch, mismatch.withRememberedSetup(BoardSetup(BoardBrand.KILTER, 1, 10)))
    }

    @Test
    fun `a Shiny Wall name still raises its own variant suggestion`() {
        val suggestion = assertNotNull(connectedBoardConfigurationMismatch(
            activeBrand = BoardBrand.SHINYWALL,
            connectedBrand = BoardBrand.SHINYWALL,
            activeLayoutId = ShinyWallVariant.ST1.layoutId,
            connectedShinyVariantHint = ShinyWallVariant.ST4,
        ))
        assertSame(suggestion, suggestion.withRememberedSetup(BoardSetup(BoardBrand.SHINYWALL, ShinyWallVariant.ST1.layoutId.toInt(), null)))
    }
}
