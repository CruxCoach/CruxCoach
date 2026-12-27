package com.cruxcoach.android.ui.board

import com.cruxcoach.data.repository.ClimbWithStats
import com.cruxcoach.domain.board.BoardHold
import org.junit.Assert.assertEquals
import org.junit.Test

class DualBoulderBrowserFilterTest {

    private fun climb(
        uuid: String,
        frames: String = "",
        boardBrand: String = "kilter",
        layoutId: Long = 1L,
    ) = ClimbWithStats(
        uuid = uuid,
        layoutId = layoutId,
        setterUsername = "setter",
        name = uuid,
        frames = frames,
        framesCount = 1L,
        difficultyAverage = 18.0,
        qualityAverage = 3.0,
        ascensionistCount = 10L,
        boardBrand = boardBrand,
    )

    @Test
    fun `kilter filter uses hydrated frames excludes self wrong board and respects overlap rules`() {
        val xByPlacement = mapOf(
            10 to 10L,
            11 to 30L,
            20 to 25L,
            21 to 70L,
            30 to 50L,
            31 to 80L,
        )
        val reference = BrowserDualBoulderReference(
            climbUuid = "ref",
            climbName = "Active",
            angle = 40,
            boardBrand = "kilter",
            layoutId = 1L,
            frames = "p10r12p11r14",
            holds = listOf(BoardHold(10, 12), BoardHold(11, 14)),
            isRemote = true,
        )
        val candidates = listOf(
            climb("ref", frames = "p10r12p11r14"), // self
            climb("disjoint-hydrated", frames = ""), // hydrated frames -> x in [50, 80]
            climb("overlap-no-shared", frames = "p20r12p21r14"), // x in [25, 70], no shared holds
            climb("shared-hold", frames = "p11r12p31r14"), // shares hold 11
            climb("missing-frames", frames = ""), // no hydrated frames
            climb("wrong-layout", frames = "p30r12p31r14", layoutId = 2L),
            climb("wrong-brand", frames = "p30r12p31r14", boardBrand = "tension"),
        )
        val hydrated = mapOf("disjoint-hydrated" to "p30r12p31r14")

        val strict = filterDualBoulderCompatibleClimbs(
            climbs = candidates,
            hydratedFrames = hydrated,
            reference = reference,
            xByPlacement = xByPlacement,
            allowOverlap = false,
        )
        assertEquals(listOf("disjoint-hydrated"), strict.map { it.uuid })

        val overlapAllowed = filterDualBoulderCompatibleClimbs(
            climbs = candidates,
            hydratedFrames = hydrated,
            reference = reference,
            xByPlacement = xByPlacement,
            allowOverlap = true,
        )
        assertEquals(
            listOf("disjoint-hydrated", "overlap-no-shared"),
            overlapAllowed.map { it.uuid },
        )
    }

    @Test
    fun `moonboard filter separates columns allows same-column overlap when enabled and always rejects shared holds`() {
        // MoonBoard 11x18:
        // col 0 (A): holdId 1 (A1)
        // col 3 (D): holdId 4 (D1), holdId 15 (D2)
        // col 5 (F): holdId 6 (F1)
        // col 10 (K): holdId 11 (K1)
        val reference = BrowserDualBoulderReference(
            climbUuid = "mb-ref",
            climbName = "MB Active",
            angle = 40,
            boardBrand = "moonboard",
            layoutId = 1L,
            frames = "p1r42p4r44", // cols 0..3, holds {1, 4}
        )
        val candidates = listOf(
            climb("mb-ref", frames = "p1r42p4r44", boardBrand = "moonboard"),
            climb("mb-disjoint", frames = "p6r42p11r44", boardBrand = "moonboard"),
            climb("mb-same-col-diff-hold", frames = "", boardBrand = "moonboard"),
            climb("mb-shared-hold", frames = "p4r42p11r44", boardBrand = "moonboard"),
        )
        val hydrated = mapOf("mb-same-col-diff-hold" to "p15r42p11r44")

        val strict = filterDualBoulderCompatibleClimbs(
            climbs = candidates,
            hydratedFrames = hydrated,
            reference = reference,
            xByPlacement = emptyMap(),
            allowOverlap = false,
        )
        assertEquals(listOf("mb-disjoint"), strict.map { it.uuid })

        val overlapAllowed = filterDualBoulderCompatibleClimbs(
            climbs = candidates,
            hydratedFrames = hydrated,
            reference = reference,
            xByPlacement = emptyMap(),
            allowOverlap = true,
        )
        assertEquals(
            listOf("mb-disjoint", "mb-same-col-diff-hold"),
            overlapAllowed.map { it.uuid },
        )
    }

    @Test
    fun `ineligible board brand leaves list unfiltered`() {
        val reference = BrowserDualBoulderReference(
            climbUuid = "q-ref",
            climbName = "Quantum Active",
            angle = 40,
            boardBrand = "quantum",
            layoutId = 1L,
            frames = "p1r12",
        )
        val candidates = listOf(climb("a", boardBrand = "quantum"), climb("b", boardBrand = "quantum"))

        val result = filterDualBoulderCompatibleClimbs(
            climbs = candidates,
            hydratedFrames = emptyMap(),
            reference = reference,
            xByPlacement = emptyMap(),
            allowOverlap = false,
        )
        assertEquals(candidates, result)
    }
}
