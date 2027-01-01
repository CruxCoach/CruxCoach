package com.cruxcoach.android.ui.board

import com.cruxcoach.android.R
import com.cruxcoach.android.ble.BoardBleConnection
import com.cruxcoach.android.ble.BoardLayerManager
import com.cruxcoach.android.ble.BoardWrite
import com.cruxcoach.android.ble.ClimbBleAdvertiser
import com.cruxcoach.android.ble.ConnectionState
import com.cruxcoach.android.ble.DiscoveredBoard
import com.cruxcoach.android.ble.WallChoice
import com.cruxcoach.android.ble.WallClimb
import com.cruxcoach.android.data.LedHoldColors
import com.cruxcoach.android.data.SessionQueueManager
import com.cruxcoach.android.data.SessionQueueState
import com.cruxcoach.android.data.UserPreferences
import com.cruxcoach.data.repository.BoardRepository
import com.cruxcoach.data.repository.ClimbWithStats
import com.cruxcoach.data.repository.PersonalBoardRepository
import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.domain.board.BoardHold
import com.cruxcoach.domain.board.HoldRole
import com.cruxcoach.domain.board.MoonBoardLedMode
import com.cruxcoach.domain.board.MoonBoardVariant
import com.cruxcoach.domain.board.ShinyWallVariant
import com.cruxcoach.domain.board.WallClimbColor
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** Several climbs leave in one picture, whatever the board's protocol. */
@OptIn(ExperimentalCoroutinesApi::class)
class WallClimbSendTest {

    private class Run(
        val ble: BoardBleConnection,
        val state: MutableStateFlow<ClimbDetailState>,
        val advertiser: ClimbBleAdvertiser,
        val controller: BoardSendController,
        val scope: CoroutineScope,
    )

    private var darkWalls = 0

    private fun wall(uuid: String, brand: BoardBrand, layoutId: Long, hold: Int, color: WallClimbColor) = WallClimb(
        uuid = uuid, name = uuid, angle = 40, difficultyAverage = 16.0, brand = brand, layoutId = layoutId,
        productSizeId = 10, holds = listOf(BoardHold(hold, HoldRole.START), BoardHold(hold + 1, HoldRole.FOOT)),
        frames = "p${hold}r42", color = color, leds = setOf(hold, hold + 1),
    )

    private fun TestScope.run(brand: BoardBrand, layoutId: Long, lit: List<WallClimb>, apiLevel: Int = 3): Run {
        val climb = ClimbWithStats(
            uuid = "page", layoutId = layoutId, setterUsername = null, name = "page", frames = "p9r42", framesCount = 1,
            difficultyAverage = 16.0, qualityAverage = null, ascensionistCount = null,
            boardBrand = brand.wireValue,
        )
        val state = MutableStateFlow(
            ClimbDetailState(
                isLoading = false, climb = climb, angle = 40,
                ble = BoardSendState(connectionState = ConnectionState.CONNECTED),
            ),
        )
        val ble = mockk<BoardBleConnection>(relaxed = true) {
            every { connectionState } returns MutableStateFlow(ConnectionState.CONNECTED)
            every { connectedBoardBrand } returns MutableStateFlow(brand)
            every { connectedBoard } returns DiscoveredBoard("Board", "1", apiLevel, "00:11:22:33:44:55", -40, brand)
            every { wallClimbs } returns MutableStateFlow(lit)
            every { wallChoice } returns MutableStateFlow(WallChoice(plus = true, fitsOnly = false))
            coEvery { sendClimb(any(), any(), any(), climbUuid = any(), expectedBrand = any(), shows = any(), onWall = any(), holdColors = any()) } returns true
            coEvery { sendMoonBoardClimb(any(), any(), any(), shows = any(), onWall = any()) } returns true
            coEvery { sendShinyWallClimb(any(), any(), shows = any(), onWall = any()) } returns true
            coEvery { clearBoardWrite(expectedBrand = any(), onWall = any()) } returns BoardWrite(true, 2)
        }
        val advertiser = mockk<ClimbBleAdvertiser>(relaxed = true)
        every { advertiser.getActiveClimb() } returns null
        val queue = mockk<SessionQueueManager>(relaxed = true)
        every { queue.state } returns MutableStateFlow(SessionQueueState())
        val scope = CoroutineScope(coroutineContext + Job())
        val controller = BoardSendController(
            scope = scope,
            state = state,
            boardRepository = mockk<BoardRepository>(relaxed = true) {
                every { getPlacementLedMap(any(), any()) } returns (1..12).associateWith { it }
            },
            personalBoardRepo = mockk<PersonalBoardRepository>(relaxed = true),
            bleConnection = ble,
            userPreferences = mockk<UserPreferences>(relaxed = true) {
                every { boardBrand } returns flowOf(brand.wireValue)
                every { boardLayoutId } returns flowOf(layoutId.toInt())
                every { moonBoardLedMode } returns flowOf(MoonBoardLedMode.BELOW)
                every { ledHoldColors } returns flowOf(LedHoldColors())
            },
            climbAdvertiser = advertiser,
            sessionQueueManager = queue,
            isSharingEnabled = { true },
            boardLayerManager = mockk<BoardLayerManager>(relaxed = true),
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
            onWallDark = { darkWalls++ },
        )
        return Run(ble, state, advertiser, controller, scope)
    }

    @Test
    fun `a Kilter pair is one picture with a colour per hold, starts white, feet darker`() = runTest(UnconfinedTestDispatcher()) {
        val a = wall("a", BoardBrand.KILTER, 1, 1, WallClimbColor.CYAN)
        val b = wall("b", BoardBrand.KILTER, 1, 3, WallClimbColor.MAGENTA)
        val run = run(BoardBrand.KILTER, 1, listOf(a, b))
        run.controller.showOnWall(listOf(b, a), listOf(a, b))
        advanceUntilIdle()
        coVerify(exactly = 1) {
            run.ble.sendClimb(
                b.holds + a.holds, any(), any(), climbUuid = any(), expectedBrand = BoardBrand.KILTER,
                shows = listOf(b, a), onWall = listOf(a, b),
                holdColors = mapOf(1 to 0xFF, 2 to 0x0D, 3 to 0xFF, 4 to 0x61),
            )
        }
        run.scope.cancel()
    }

    @Test
    fun `the last one left has its role colours again`() = runTest(UnconfinedTestDispatcher()) {
        val a = wall("a", BoardBrand.KILTER, 1, 1, WallClimbColor.CYAN)
        val b = wall("b", BoardBrand.KILTER, 1, 3, WallClimbColor.MAGENTA)
        val run = run(BoardBrand.KILTER, 1, listOf(a, b))
        run.controller.showOnWall(listOf(b), listOf(a, b))
        advanceUntilIdle()
        coVerify(exactly = 1) {
            run.ble.sendClimb(
                b.holds, any(), any(), climbUuid = "b", expectedBrand = BoardBrand.KILTER,
                shows = listOf(b), onWall = listOf(a, b), holdColors = null,
            )
        }
        verify { run.advertiser.advertiseClimb(climbUuid = "b", angle = 40, sharingEnabled = true, projectionSurvivesDisconnect = any(), board = any()) }
        assertFalse(run.state.value.ble.isSending)
        run.scope.cancel()
    }

    @Test
    fun `a MoonBoard gets both climbs in one frame`() = runTest(UnconfinedTestDispatcher()) {
        val layout = MoonBoardVariant.MOONBOARD_2016.layoutId
        val a = wall("a", BoardBrand.MOONBOARD, layout, 1, WallClimbColor.BLUE)
        val b = wall("b", BoardBrand.MOONBOARD, layout, 30, WallClimbColor.RED)
        val run = run(BoardBrand.MOONBOARD, layout, listOf(a))
        run.controller.showOnWall(listOf(a, b), listOf(a))
        advanceUntilIdle()
        coVerify(exactly = 1) {
            run.ble.sendMoonBoardClimb(
                any(), MoonBoardVariant.MOONBOARD_2016, MoonBoardLedMode.BELOW, shows = listOf(a, b), onWall = listOf(a),
            )
        }
        run.scope.cancel()
    }

    @Test
    fun `a Shiny Wall shows each climb in one of its fixed colours`() = runTest(UnconfinedTestDispatcher()) {
        val layout = ShinyWallVariant.entries.first().layoutId
        val a = wall("a", BoardBrand.SHINYWALL, layout, 1, WallClimbColor.CYAN)
        val b = wall("b", BoardBrand.SHINYWALL, layout, 3, WallClimbColor.MAGENTA)
        val run = run(BoardBrand.SHINYWALL, layout, listOf(a))
        run.controller.showOnWall(listOf(a, b), listOf(a))
        advanceUntilIdle()
        coVerify(exactly = 1) {
            run.ble.sendShinyWallClimb(
                // Each start has the start's colour, the foot beside it the climb's.
                listOf(BoardHold(1, HoldRole.START), BoardHold(2, HoldRole.HAND), BoardHold(3, HoldRole.START), BoardHold(4, HoldRole.FOOT)),
                any(), shows = listOf(a, b), onWall = listOf(a),
            )
        }
        run.scope.cancel()
    }

    @Test
    fun `the last climb off clears the wall and nothing is named nearby`() = runTest(UnconfinedTestDispatcher()) {
        val a = wall("a", BoardBrand.KILTER, 1, 1, WallClimbColor.CYAN)
        val run = run(BoardBrand.KILTER, 1, listOf(a))
        run.controller.showOnWall(emptyList(), listOf(a))
        advanceUntilIdle()
        coVerify(exactly = 1) { run.ble.clearBoardWrite(expectedBrand = BoardBrand.KILTER, onWall = listOf(a)) }
        verify(exactly = 1) { run.advertiser.clearClimb() }
        assertEquals("the saved last climb is no longer visible", 1, darkWalls)
        run.scope.cancel()
    }

    @Test
    fun `an added climb ends the plus and is the one the lamp replaces next`() = runTest(UnconfinedTestDispatcher()) {
        val a = wall("a", BoardBrand.KILTER, 1, 1, WallClimbColor.CYAN)
        val page = wall("page", BoardBrand.KILTER, 1, 9, WallClimbColor.MAGENTA)
        val run = run(BoardBrand.KILTER, 1, listOf(a))
        run.controller.showOnWall(listOf(a, page), listOf(a), added = page)
        advanceUntilIdle()
        // Whether the list shows only climbs that fit is the climber's choice, and it stays.
        verify(exactly = 1) { run.ble.chooseOnWall(WallChoice(replaces = "page", fitsOnly = false)) }
        run.scope.cancel()
    }

    @Test
    fun `a new colour adds no climb`() = runTest(UnconfinedTestDispatcher()) {
        val a = wall("a", BoardBrand.KILTER, 1, 1, WallClimbColor.CYAN)
        val b = wall("b", BoardBrand.KILTER, 1, 3, WallClimbColor.MAGENTA)
        val run = run(BoardBrand.KILTER, 1, listOf(a, b))
        run.controller.showOnWall(listOf(a, b), listOf(a, b))
        advanceUntilIdle()
        verify(exactly = 0) { run.ble.chooseOnWall(any()) }
        run.scope.cancel()
    }

    @Test
    fun `a refused write is an error and names nothing`() = runTest(UnconfinedTestDispatcher()) {
        val a = wall("a", BoardBrand.KILTER, 1, 1, WallClimbColor.CYAN)
        val b = wall("b", BoardBrand.KILTER, 1, 3, WallClimbColor.MAGENTA)
        val run = run(BoardBrand.KILTER, 1, listOf(a, b))
        coEvery { run.ble.sendClimb(any(), any(), any(), climbUuid = any(), expectedBrand = any(), shows = any(), onWall = any(), holdColors = any()) } returns false
        run.controller.showOnWall(listOf(b), listOf(a, b))
        advanceUntilIdle()
        assertEquals(R.string.board_send_error_send_failed, run.state.value.ble.error)
        assertFalse(run.state.value.ble.isSending)
        verify(exactly = 0) { run.advertiser.advertiseClimb(any(), any(), any(), any(), any()) }
        run.scope.cancel()
    }

    @Test
    fun `nothing is sent when the wall changed before the press`() = runTest(UnconfinedTestDispatcher()) {
        val a = wall("a", BoardBrand.KILTER, 1, 1, WallClimbColor.CYAN)
        val b = wall("b", BoardBrand.KILTER, 1, 3, WallClimbColor.MAGENTA)
        val run = run(BoardBrand.KILTER, 1, emptyList())
        run.controller.showOnWall(listOf(b), listOf(a, b))
        advanceUntilIdle()
        coVerify(exactly = 0) { run.ble.sendClimb(any(), any(), any(), climbUuid = any(), expectedBrand = any(), shows = any(), onWall = any(), holdColors = any()) }
        assertFalse(run.state.value.ble.isSending)
        run.scope.cancel()
    }

    @Test
    fun `leaving the page does not stop a write that has begun`() = runTest(UnconfinedTestDispatcher()) {
        val a = wall("a", BoardBrand.KILTER, 1, 1, WallClimbColor.CYAN)
        val b = wall("b", BoardBrand.KILTER, 1, 3, WallClimbColor.MAGENTA)
        val run = run(BoardBrand.KILTER, 1, listOf(a, b))
        val gate = CompletableDeferred<Boolean>()
        coEvery { run.ble.sendClimb(any(), any(), any(), climbUuid = any(), expectedBrand = any(), shows = any(), onWall = any(), holdColors = any()) } coAnswers { gate.await() }
        run.controller.showOnWall(listOf(b), listOf(a, b))
        run.scope.cancel()
        gate.complete(true)
        advanceUntilIdle()
        verify(exactly = 1) { run.advertiser.advertiseClimb(climbUuid = "b", angle = any(), sharingEnabled = any(), projectionSurvivesDisconnect = any(), board = any()) }
    }
}
