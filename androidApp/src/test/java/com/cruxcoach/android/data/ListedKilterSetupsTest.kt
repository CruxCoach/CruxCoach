package com.cruxcoach.android.data

import com.cruxcoach.data.repository.BoardWall
import com.cruxcoach.domain.board.BoardBrand
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ListedKilterSetupsTest {
    private fun wall(serial: String?, layoutId: Int?, sizeId: Int?) = BoardWall(
        wallUuid = "$serial $sizeId", gymUuid = "g", name = null, productName = null, layoutId = layoutId, productLayoutUuid = null,
        productSizeId = sizeId, sizeLabel = null, isAdjustable = null, minAngle = null, maxAngle = null, angleIncrements = null,
        fixedAngle = null, accumulatedHoldSetValue = null, serialNumber = serial, isListed = true,
    )

    private fun kilter(layoutId: Int, sizeId: Int) = BoardSetup(BoardBrand.KILTER, layoutId, sizeId)

    @Test
    fun `three boards of one gym get their own layout and size`() {
        assertEquals(
            mapOf("75778" to kilter(8, 25), "751256" to kilter(1, 10), "751594" to kilter(1, 28)),
            ListedKilterSetups.of(listOf(wall("75778", 8, 25), wall("751256", 1, 10), wall("751594", 1, 28))),
        )
    }

    @Test
    fun `a serial is read however the gym typed it`() {
        val listed = ListedKilterSetups.of(listOf(wall("#751649", 1, 10), wall(" K000190", 1, 8), wall("k000423 ", 1, 10)))
        assertEquals(setOf("751649", "k000190", "k000423"), listed.keys)
    }

    @Test
    fun `a serial entered for two different walls is no answer`() {
        assertTrue(ListedKilterSetups.of(listOf(wall("751229", 1, 10), wall("751229", 8, 25))).isEmpty())
        // One of the two is unknown to this version: still not certain.
        assertTrue(ListedKilterSetups.of(listOf(wall("751229", 1, 10), wall("751229", null, 33))).isEmpty())
        // Entered twice for walls of one kind: certain enough.
        assertEquals(kilter(1, 10), ListedKilterSetups.of(listOf(wall("75977", 1, 10), wall("75977", 1, 10)))["75977"])
    }

    @Test
    fun `a wall without a usable size or serial is left out`() {
        val walls = listOf(wall("1", 1, null), wall("2", null, 33), wall("3", 8, 10), wall(null, 1, 10), wall(" ", 1, 10))
        assertTrue(ListedKilterSetups.of(walls).isEmpty())
    }
}
