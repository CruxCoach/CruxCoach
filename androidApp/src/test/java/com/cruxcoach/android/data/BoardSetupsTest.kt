package com.cruxcoach.android.data

import com.cruxcoach.android.ui.settings.boardSetupLabel
import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.domain.board.QuantumBoardModel
import com.cruxcoach.domain.board.ShinyWallVariant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BoardSetupsTest {
    @Test
    fun `every kind to choose has a label of its own`() {
        for (brand in BoardBrand.entries) {
            val labels = selectableSetups(brand).map { boardSetupLabel(it) }
            assertTrue(labels.none { it.isNullOrBlank() }, "$brand: $labels")
            assertEquals(labels.size, labels.toSet().size, "$brand: $labels")
        }
    }

    @Test
    fun `there is something to choose except where one kind exists or the board says it itself`() {
        assertEquals(
            setOf(
                BoardBrand.KILTER, BoardBrand.MOONBOARD, BoardBrand.TENSION, BoardBrand.GRASSHOPPER,
                BoardBrand.DECOY, BoardBrand.SOILL, BoardBrand.SHINYWALL,
            ),
            BoardBrand.entries.filter { selectableSetups(it).isNotEmpty() }.toSet(),
        )
        // The common Kilter board first, no Tension 2 size under the first Tension Board.
        assertEquals(BoardSetup(BoardBrand.KILTER, 1, 10), selectableSetups(BoardBrand.KILTER).first())
        assertEquals(5 + 4 + 4, selectableSetups(BoardBrand.TENSION).size)
    }

    @Test
    fun `the Bluetooth name tells the kind of a Shiny Wall and of a Quantum Belay Board only`() {
        assertEquals(ShinyWallVariant.ST2.setup, advertisedSetup(BoardBrand.SHINYWALL, "ShinyWall_STM_000123"))
        assertEquals(ShinyWallVariant.ST0.setup, advertisedSetup(BoardBrand.SHINYWALL, "Shiny Wall ST0 000123"))
        assertNull(advertisedSetup(BoardBrand.SHINYWALL, "ShinyWall_STX_000123"))
        assertEquals(QuantumBoardModel.BELAY.setup, advertisedSetup(BoardBrand.QUANTUM, "QBB_020000000001"))
        assertNull(advertisedSetup(BoardBrand.QUANTUM, "QB_020000000001"))
        assertNull(advertisedSetup(BoardBrand.TENSION, "Tension Board"))
    }
}
