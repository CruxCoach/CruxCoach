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
    fun `Kilter keeps the personal palette`() {
        assertEquals(personal, editorOn(BoardBrand.KILTER).displayColors())
    }
}
