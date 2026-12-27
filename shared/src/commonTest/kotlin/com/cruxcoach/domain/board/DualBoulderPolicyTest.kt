package com.cruxcoach.domain.board

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DualBoulderPolicyTest {

    @Test
    fun disjointSpansCanDisplayTogether() {
        val left = HorizontalSpan(minX = 10, maxX = 40)
        val right = HorizontalSpan(minX = 50, maxX = 90)

        assertTrue(DualBoulderPolicy.canDisplayTogether(left, right))
        assertTrue(DualBoulderPolicy.canDisplayTogether(right, left))
        assertEquals(BoulderSide.LEFT, DualBoulderPolicy.sideOf(left, right))
        assertEquals(BoulderSide.RIGHT, DualBoulderPolicy.sideOf(right, left))
        assertEquals(45f, DualBoulderPolicy.dividerX(left, right))
        assertEquals(45f, DualBoulderPolicy.dividerX(right, left))
    }

    @Test
    fun touchingSpansAtSameXCannotDisplayTogether() {
        // Strict inequality: rightmost hold of left boulder must be strictly
        // to the left of leftmost hold of right boulder (maxX < minX).
        val left = HorizontalSpan(minX = 10, maxX = 50)
        val right = HorizontalSpan(minX = 50, maxX = 90)

        assertFalse(DualBoulderPolicy.canDisplayTogether(left, right))
        assertFalse(DualBoulderPolicy.canDisplayTogether(right, left))
        assertNull(DualBoulderPolicy.sideOf(left, right))
        assertNull(DualBoulderPolicy.dividerX(left, right))
    }

    @Test
    fun overlappingSpansWithoutSharedHoldsAllowedOnlyWhenEnabled() {
        val xByPlacement = mapOf(
            100 to 10L,
            101 to 60L,
            200 to 30L,
            201 to 80L,
        )
        val boulderA = listOf(BoardHold(100, 12), BoardHold(101, 14))
        val boulderB = listOf(BoardHold(200, 12), BoardHold(201, 14))

        assertFalse(DualBoulderPolicy.canDisplayTogether(boulderA, boulderB, xByPlacement, allowOverlap = false))
        assertTrue(DualBoulderPolicy.canDisplayTogether(boulderA, boulderB, xByPlacement, allowOverlap = true))

        val match = DualBoulderPolicy.match(
            primarySpan = DualBoulderPolicy.horizontalSpan(boulderA, xByPlacement),
            primaryIds = setOf(100, 101),
            candidateSpan = DualBoulderPolicy.horizontalSpan(boulderB, xByPlacement),
            candidateIds = setOf(200, 201),
            allowOverlap = true,
        )
        assertNotNull(match)
        assertNull(match.side)
        assertNull(match.dividerX)
    }

    @Test
    fun sharedHoldsAreAlwaysRejectedEvenWhenOverlapAllowed() {
        val xByPlacement = mapOf(
            100 to 10L,
            101 to 50L,
            200 to 80L,
        )
        val boulderA = listOf(BoardHold(100, 12), BoardHold(101, 14))
        val boulderB = listOf(BoardHold(101, 12), BoardHold(200, 14)) // shares placement 101

        assertFalse(DualBoulderPolicy.canDisplayTogether(boulderA, boulderB, xByPlacement, allowOverlap = false))
        assertFalse(DualBoulderPolicy.canDisplayTogether(boulderA, boulderB, xByPlacement, allowOverlap = true))
    }

    @Test
    fun auroraHoldsAndFramesSpanComputation() {
        val xByPlacement = mapOf(
            100 to 12L,
            101 to 28L,
            200 to 80L,
            201 to 108L,
        )
        val leftHolds = listOf(BoardHold(100, 12), BoardHold(101, 13))
        val rightHolds = listOf(BoardHold(200, 12), BoardHold(201, 14))

        assertTrue(DualBoulderPolicy.canDisplayTogether(leftHolds, rightHolds, xByPlacement))
        assertEquals(
            HorizontalSpan(12, 28),
            DualBoulderPolicy.horizontalSpanFromFrames("p100r12p101r13", xByPlacement),
        )
        assertEquals(
            setOf(100, 101),
            DualBoulderPolicy.placementIdsFromFrames("p100r12p101r13"),
        )
    }

    @Test
    fun missingPlacementCoordinateFailsClosed() {
        val xByPlacement = mapOf(100 to 12L, 200 to 80L)
        val withUnknownHold = listOf(BoardHold(100, 12), BoardHold(999, 13))
        val validHolds = listOf(BoardHold(200, 12))

        assertNull(DualBoulderPolicy.horizontalSpan(withUnknownHold, xByPlacement))
        assertNull(DualBoulderPolicy.horizontalSpanFromFrames("p100r12p999r13", xByPlacement))
        assertFalse(DualBoulderPolicy.canDisplayTogether(withUnknownHold, validHolds, xByPlacement))
    }

    @Test
    fun moonBoardOverlapAndSharedHoldRules() {
        // Column A (col 0): holdId 1 (A1), holdId 12 (A2)
        // Column D (col 3): holdId 4 (D1), holdId 15 (D2), holdId 26 (D3)
        // Column F (col 5): holdId 6 (F1)
        // Column K (col 10): holdId 11 (K1)
        val leftFrames = "p1r42p4r43p26r44" // cols 0..3, holds {1, 4, 26}
        val rightFrames = "p6r42p11r44" // cols 5..10, holds {6, 11}
        val sameColDifferentHold = "p15r42p11r44" // cols 3..10, holds {15, 11} (no shared hold!)
        val sharedHoldFrames = "p4r42p11r44" // cols 3..10, holds {4, 11} (shares hold 4!)

        assertTrue(DualBoulderPolicy.canDisplayMoonBoardTogether(leftFrames, rightFrames, allowOverlap = false))
        assertFalse(DualBoulderPolicy.canDisplayMoonBoardTogether(leftFrames, sameColDifferentHold, allowOverlap = false))
        assertTrue(DualBoulderPolicy.canDisplayMoonBoardTogether(leftFrames, sameColDifferentHold, allowOverlap = true))
        assertFalse(DualBoulderPolicy.canDisplayMoonBoardTogether(leftFrames, sharedHoldFrames, allowOverlap = false))
        assertFalse(DualBoulderPolicy.canDisplayMoonBoardTogether(leftFrames, sharedHoldFrames, allowOverlap = true))
    }

    @Test
    fun moonBoardOutOfRangeHoldFailsClosed() {
        // Mini MoonBoard has 12 rows -> max holdId = 132. Hold 150 is out of range.
        assertNull(DualBoulderPolicy.moonBoardHorizontalSpan("p1r42p150r44", gridRows = 12))
        assertNull(DualBoulderPolicy.moonBoardHoldIds("p1r42p150r44", gridRows = 12))
    }

    @Test
    fun boardBrandEligibilityExcludesQuantumAndInfoLayer() {
        assertTrue(DualBoulderPolicy.isEligibleBoardBrand(BoardBrand.KILTER))
        assertTrue(DualBoulderPolicy.isEligibleBoardBrand(BoardBrand.MOONBOARD))
        assertTrue(DualBoulderPolicy.isEligibleBoardBrand(BoardBrand.TENSION))
        assertTrue(DualBoulderPolicy.isEligibleBoardBrand(BoardBrand.GRASSHOPPER))
        assertTrue(DualBoulderPolicy.isEligibleBoardBrand(BoardBrand.DECOY))
        assertTrue(DualBoulderPolicy.isEligibleBoardBrand(BoardBrand.SOILL))
        assertTrue(DualBoulderPolicy.isEligibleBoardBrand(BoardBrand.TOUCHSTONE))
        assertTrue(DualBoulderPolicy.isEligibleBoardBrand(BoardBrand.SHINYWALL))
        assertFalse(DualBoulderPolicy.isEligibleBoardBrand(BoardBrand.QUANTUM))
        assertFalse(DualBoulderPolicy.isEligibleBoardBrand(BoardBrand.AURORA))
        assertFalse(DualBoulderPolicy.isEligibleBoardBrand(BoardBrand.TWELVECLIMB))
    }

    @Test
    fun conflictReasonClassifiesSharedHoldsOverlapAndInvalidGeometry() {
        val left = HorizontalSpan(minX = 10, maxX = 40)
        val overlapping = HorizontalSpan(minX = 30, maxX = 80)
        val right = HorizontalSpan(minX = 50, maxX = 90)

        assertEquals(
            DualBoulderConflictReason.SHARED_HOLDS,
            DualBoulderPolicy.conflictReason(
                primarySpan = left,
                primaryIds = setOf(1, 2),
                candidateSpan = right,
                candidateIds = setOf(2, 3),
                allowOverlap = false,
            ),
        )
        assertEquals(
            DualBoulderConflictReason.SHARED_HOLDS,
            DualBoulderPolicy.conflictReason(
                primarySpan = left,
                primaryIds = setOf(1, 2),
                candidateSpan = right,
                candidateIds = setOf(2, 3),
                allowOverlap = true,
            ),
        )
        assertEquals(
            DualBoulderConflictReason.HORIZONTAL_OVERLAP,
            DualBoulderPolicy.conflictReason(
                primarySpan = left,
                primaryIds = setOf(1, 2),
                candidateSpan = overlapping,
                candidateIds = setOf(3, 4),
                allowOverlap = false,
            ),
        )
        assertNull(
            DualBoulderPolicy.conflictReason(
                primarySpan = left,
                primaryIds = setOf(1, 2),
                candidateSpan = overlapping,
                candidateIds = setOf(3, 4),
                allowOverlap = true,
            ),
        )
        assertEquals(
            DualBoulderConflictReason.INVALID_GEOMETRY,
            DualBoulderPolicy.conflictReason(
                primarySpan = left,
                primaryIds = emptySet(),
                candidateSpan = right,
                candidateIds = setOf(3, 4),
                allowOverlap = false,
            ),
        )
        assertEquals(
            DualBoulderConflictReason.INVALID_GEOMETRY,
            DualBoulderPolicy.conflictReason(
                primarySpan = left,
                primaryIds = setOf(1, 2),
                candidateSpan = right,
                candidateIds = null,
                allowOverlap = true,
            ),
        )
        assertEquals(
            DualBoulderConflictReason.INVALID_GEOMETRY,
            DualBoulderPolicy.conflictReason(
                primarySpan = null,
                primaryIds = setOf(1, 2),
                candidateSpan = right,
                candidateIds = setOf(3, 4),
                allowOverlap = false,
            ),
        )
    }
}
