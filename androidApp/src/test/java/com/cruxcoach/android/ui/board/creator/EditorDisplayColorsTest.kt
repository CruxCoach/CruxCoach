package com.cruxcoach.android.ui.board.creator

import com.cruxcoach.android.data.LedHoldColors
import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.domain.community.ClimbEditorState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** A colour must mean the same role in the editor and on the climb page. */
class EditorDisplayColorsTest {
    // A personal Kilter palette: nothing a board standard uses.
    private val personal = LedHoldColors(start = 0x1F, hand = 0xFC, finish = 0x1C, foot = 0xE0)

    private fun editorOn(brand: BoardBrand) = ClimbEditorUiState(
        editor = ClimbEditorState(boardBrand = brand.wireValue),
        ledColors = personal,
    )

    @Test
    fun `Quantum and Shiny Wall are drawn in the colours of their climb page`() {
        assertEquals(LedHoldColors.standardFor(BoardBrand.QUANTUM), editorOn(BoardBrand.QUANTUM).displayColors())
        assertEquals(LedHoldColors.standardFor(BoardBrand.SHINYWALL), editorOn(BoardBrand.SHINYWALL).displayColors())
        // The Quantum climb page shows the top in red; the editor used to show the foot in red.
        val quantum = editorOn(BoardBrand.QUANTUM).displayColors()
        assertNotEquals(quantum.finish, quantum.foot)
        assertEquals(LedHoldColors.standardFor(BoardBrand.QUANTUM).finish, quantum.finish)
    }

    @Test
    fun `every other board is drawn in its own colours, not in the Kilter palette`() {
        BoardBrand.entries.filter { it != BoardBrand.KILTER }.forEach { brand ->
            assertEquals(brand.name, LedHoldColors.standardFor(brand), editorOn(brand).displayColors())
        }
        // Decoy: green start, blue hands, red top, magenta feet.
        val decoy = editorOn(BoardBrand.DECOY).displayColors()
        assertEquals(listOf(0x1C, 0x03, 0xE0, 0xE3), listOf(decoy.start, decoy.hand, decoy.finish, decoy.foot))
    }

    @Test
    fun `the live preview lights a board in its catalogue's colours, else in its standard ones`() {
        val catalogue = mapOf(1 to 0x10, 2 to 0x11, 3 to 0x12, 4 to 0x13)
        assertEquals(catalogue, editorOn(BoardBrand.DECOY).copy(boardRoleColors = catalogue).wallColors())
        assertEquals(LedHoldColors.standardFor(BoardBrand.DECOY).toRoleColorMap(), editorOn(BoardBrand.DECOY).wallColors())
        assertEquals(personal.toRoleColorMap(), editorOn(BoardBrand.KILTER).wallColors())
    }

    @Test
    fun `Kilter keeps the personal palette`() {
        assertEquals(personal, editorOn(BoardBrand.KILTER).displayColors())
    }
}
