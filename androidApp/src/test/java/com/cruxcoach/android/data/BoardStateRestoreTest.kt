package com.cruxcoach.android.data

import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.domain.board.QuantumBoardModel
import com.cruxcoach.domain.board.ShinyWallVariant
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Restoring the last board climb must not restart its 30-minute window. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class BoardStateRestoreTest {
    private val userPreferences = mockk<UserPreferences>(relaxed = true)
    private val nameResolver = mockk<ClimbNameResolver> {
        every { resolveName(any(), any()) } returns "wu"
    }

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    private fun persisted(
        minutesAgo: Long,
        boardBrand: String? = null,
        boardLayoutId: Long? = null,
    ) {
        every { userPreferences.lastClimbUuid } returns flowOf("c1f3ebca")
        every { userPreferences.lastClimbAngle } returns flowOf(40)
        every { userPreferences.lastClimbTimestamp } returns
            flowOf(System.currentTimeMillis() - minutesAgo * 60_000L)
        every { userPreferences.lastClimbProjectionSurvivesDisconnect } returns flowOf(true)
        every { userPreferences.lastClimbBoardBrand } returns flowOf(boardBrand)
        every { userPreferences.lastClimbBoardLayoutId } returns flowOf(boardLayoutId)
    }

    private val shinyStandard = ProjectedBoard(BoardBrand.SHINYWALL, ShinyWallVariant.ST1.layoutId)
    private val quantumM = ProjectedBoard(BoardBrand.QUANTUM, QuantumBoardModel.M.layoutId)

    @Test
    fun `a recent climb comes back with its original time and is not saved again`() = runTest {
        persisted(minutesAgo = 25)
        val manager = BoardStateManager(userPreferences, nameResolver)

        manager.restore()

        val restored = manager.lastClimb.value
        assertEquals("c1f3ebca", restored?.uuid)
        assertEquals(
            25L,
            (System.currentTimeMillis() - restored!!.timestamp) / 60_000L,
        )
        coVerify(exactly = 0) { userPreferences.setLastClimb(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a climb comes back with the board it was lit on`() = runTest {
        persisted(minutesAgo = 5, boardBrand = "shinywall", boardLayoutId = ShinyWallVariant.ST1.layoutId)
        val manager = BoardStateManager(userPreferences, nameResolver)

        manager.restore()

        assertEquals(shinyStandard, manager.lastClimb.value?.board)
    }

    @Test
    fun `a record from before 0_2_6 comes back without a board and stays shown on every board`() = runTest {
        persisted(minutesAgo = 5)
        val manager = BoardStateManager(userPreferences, nameResolver)

        manager.restore()

        val restored = manager.lastClimb.value!!
        assertNull(restored.board)
        assertTrue(restored.isOn(quantumM))
    }

    @Test
    fun `a set climb is saved with its board`() = runTest {
        val manager = BoardStateManager(userPreferences, nameResolver)

        manager.setLastClimb("croxi", 30, true, shinyStandard)

        assertEquals(shinyStandard, manager.lastClimb.value?.board)
        coVerify(exactly = 1) {
            userPreferences.setLastClimb("croxi", 30, true, "shinywall", ShinyWallVariant.ST1.layoutId)
        }
    }

    @Test
    fun `the same climb set again by a path that cannot tell its board keeps the board`() {
        val manager = BoardStateManager(userPreferences, nameResolver)

        manager.setLastClimbQuick("croxi", 30, true, shinyStandard)
        manager.setLastClimbQuick("croxi", 35, true, board = null)

        assertEquals(shinyStandard, manager.lastClimb.value?.board)
        manager.setLastClimbQuick("other", 35, true, board = null)
        assertNull(manager.lastClimb.value?.board)
    }

    @Test
    fun `a climb older than the window stays gone`() = runTest {
        persisted(minutesAgo = 40)
        val manager = BoardStateManager(userPreferences, nameResolver)

        manager.restore()

        assertNull(manager.lastClimb.value)
    }
}
