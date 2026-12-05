package com.cruxcoach.android.data

import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.domain.board.QuantumBoardModel
import com.cruxcoach.domain.board.ShinyWallVariant
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rule behind the "on the board" banner after a board switch (0.2.6): a
 * climb this phone lit is named only while the board it was lit on is the
 * selected one. Device case: Shiny Wall climb "Croxi" lit, then Quantum M
 * selected, and the banner still said '"Croxi" 30° · Noch sichtbar'.
 */
class ProjectedBoardTest {

    private val shinyStandard = ProjectedBoard(BoardBrand.SHINYWALL, ShinyWallVariant.ST1.layoutId)
    private val quantumM = ProjectedBoard(BoardBrand.QUANTUM, QuantumBoardModel.M.layoutId)

    private fun croxi(board: ProjectedBoard?) =
        BoardStateManager.LastBoardClimb("croxi", 30, "Croxi", board = board)

    @Test
    fun `same board - shown`() {
        assertTrue(croxi(shinyStandard).isOn(shinyStandard))
    }

    @Test
    fun `other brand - hidden`() {
        assertFalse(croxi(shinyStandard).isOn(quantumM))
    }

    @Test
    fun `other layout of the same brand - hidden`() {
        val shinyMax = ProjectedBoard(BoardBrand.SHINYWALL, ShinyWallVariant.ST2.layoutId)
        assertFalse(croxi(shinyStandard).isOn(shinyMax))
        val kilterHomewall = ProjectedBoard(BoardBrand.KILTER, 8L)
        assertFalse(croxi(ProjectedBoard(BoardBrand.KILTER, 1L)).isOn(kilterHomewall))
    }

    @Test
    fun `layout unknown on either side - the brand decides`() {
        assertTrue(croxi(ProjectedBoard(BoardBrand.SHINYWALL)).isOn(shinyStandard))
        assertTrue(croxi(shinyStandard).isOn(ProjectedBoard(BoardBrand.SHINYWALL)))
        assertFalse(croxi(ProjectedBoard(BoardBrand.SHINYWALL)).isOn(quantumM))
    }

    @Test
    fun `legacy record without a board - shown on every board`() {
        val legacy = croxi(board = null)
        assertTrue(legacy.isOn(shinyStandard))
        assertTrue(legacy.isOn(quantumM))
        assertTrue(legacy.isOn(ProjectedBoard(BoardBrand.KILTER, 1L)))
    }
}
