package com.cruxcoach.android.ui.board

import com.cruxcoach.android.ble.ConnectionState
import com.cruxcoach.android.ble.WallChoice
import com.cruxcoach.android.ble.WallClimb
import com.cruxcoach.android.ble.WallContent
import com.cruxcoach.android.ui.navigation.ClimbNavigationState
import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.domain.board.BoardHold
import com.cruxcoach.domain.board.WallClimbColor
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * With the plus on or several climbs lit, only the lamp changes the wall: opening a
 * climb, swiping and picking an angle send nothing.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BoardClimbDetailWallTest : BoardClimbDetailTestBase() {

    private fun wall(uuid: String, color: WallClimbColor, vararg holds: Int) = WallClimb(
        uuid = uuid, name = uuid, angle = 40, difficultyAverage = 17.0, brand = BoardBrand.KILTER, layoutId = 1,
        productSizeId = 10, holds = holds.toList().zip(listOf(12, 14)) { hold, role -> BoardHold(hold, role) },
        frames = "p1r12p3r14", color = color, leds = holds.toSet(),
    )

    private val here = wall(climbUuid, WallClimbColor.CYAN, 1, 3)
    private val other = wall("lit elsewhere", WallClimbColor.MAGENTA, 2, 4)

    private fun settle() = Thread.sleep(400)

    override val climbNavState = ClimbNavigationState()

    private fun listOfClimbs(vararg frames: Pair<String, String>) {
        val rows = frames.associate { (uuid, holds) -> uuid to climb(uuid).copy(frames = holds) }
        every { boardRepository.getClimbsByUuidsAnyAngle(any()) } answers { firstArg<Collection<String>>().mapNotNull(rows::get) }
        every { boardRepository.getClimbFramesByUuids(any()) } returns emptyMap()
    }

    private suspend fun BoardClimbDetailViewModel.awaitSwipe(vararg pages: String) = withTimeout(5_000) {
        wallSwipe.first { it?.pages(null) == pages.toList() }
    }

    @Test
    fun whileSeveralAreWanted_aSwipeGoesOnlyToClimbsThatFit() = runBlocking<Unit> {
        listOfClimbs(climbUuid to "p1r12p3r14", "on it" to "p1r12p4r14", otherUuid to "p2r12p4r14", "found" to "p4r12")
        lit.value = listOf(here)
        val vm = buildViewModel()
        vm.setSwipeList(listOf(climbUuid, "on it", otherUuid), fromBrowser = true)
        settle()
        assertEquals("one climb replaces the other: a swipe goes to all", null, vm.wallSwipe.value)

        wallChoice.value = WallChoice(plus = true)
        vm.awaitSwipe(climbUuid, otherUuid)
        assertEquals("climbed at the wall's angle", 40, vm.wallSwipe.value?.angle)
        // What the list finds beside the lit climb follows, and keeps its place when it is lit itself.
        climbNavState.climbsThatFit.value = listOf(otherUuid, "found")
        vm.awaitSwipe(climbUuid, otherUuid, "found")
        lit.value = listOf(here, wall("found", WallClimbColor.MAGENTA, 4))
        wallChoice.value = WallChoice(replaces = climbUuid)
        climbNavState.climbsThatFit.value = emptyList()
        vm.awaitSwipe(climbUuid, "found")

        wallChoice.value = WallChoice(replaces = climbUuid, fitsOnly = false)
        withTimeout(5_000) { vm.wallSwipe.first { it == null } }
    }

    @Test
    fun aPlaylistAndAnotherListKeepTheirClimbs() = runBlocking<Unit> {
        listOfClimbs(climbUuid to "p1r12p3r14", otherUuid to "p2r12p4r14", "found" to "p4r12")
        lit.value = listOf(here)
        wallChoice.value = WallChoice(plus = true)
        climbNavState.climbsThatFit.value = listOf("found")
        val vm = buildViewModel()
        vm.setSwipeList(emptyList(), fromBrowser = false)
        settle()
        assertEquals(null, vm.wallSwipe.value)
        vm.setSwipeList(listOf(climbUuid, otherUuid), fromBrowser = false)
        vm.awaitSwipe(climbUuid, otherUuid)
    }

    @Test
    fun thePlus_bringsBackTheClimbsThatFit() = runBlocking<Unit> {
        lit.value = listOf(here)
        wallChoice.value = WallChoice(fitsOnly = false)
        val vm = buildViewModel()
        vm.toggleWallPlus()
        verify { bleConnection.chooseOnWall(WallChoice(plus = true)) }
        wallChoice.value = WallChoice(plus = true, fitsOnly = false)
        vm.toggleWallPlus()
        verify { bleConnection.chooseOnWall(WallChoice(fitsOnly = false)) }
    }

    private suspend fun BoardClimbDetailViewModel.awaitWall(): WallClimbPage =
        withTimeout(5_000) { wall.first { it?.candidate?.uuid == state.value.climb?.uuid && it?.lit == lit.value } }!!

    @Test
    fun withThePlusOn_openingAnotherClimbSendsNothing() = runBlocking<Unit> {
        connection.value = ConnectionState.CONNECTED
        lit.value = listOf(other)
        wallChoice.value = WallChoice(plus = true)
        val vm = buildViewModel()
        settle()
        assertEquals(emptyList<List<Int>>(), sent.toList())
        assertTrue(vm.awaitWall().action is WallLampAction.Light)
    }

    @Test
    fun withoutThePlus_openingAnotherClimbSendsItAsEver() = runBlocking<Unit> {
        connection.value = ConnectionState.CONNECTED
        lit.value = listOf(other)
        buildViewModel()
        awaitSends(1)
        assertEquals(listOf(listOf(1, 3)), sent.toList())
    }

    @Test
    fun withSeveralLit_swipingAndAnotherAngleSendNothing() = runBlocking<Unit> {
        connection.value = ConnectionState.CONNECTED
        lit.value = listOf(here, other)
        val vm = buildViewModel()
        vm.awaitWall()
        vm.switchClimb(otherUuid, 40)
        settle()
        vm.switchClimb(climbUuid, 40)
        settle()
        vm.onAngleSelected(45)
        settle()
        assertEquals(emptyList<List<Int>>(), sent.toList())
        coVerify { bleConnection.relabelWallClimbs(45, match { it.keys == setOf(climbUuid, "lit elsewhere") }) }
    }

    @Test
    fun aNewAngleOfTheLitClimbs_isWhatPhonesNearbyRead() = runBlocking<Unit> {
        connection.value = ConnectionState.CONNECTED
        lit.value = listOf(here, other)
        // The climb that is named nearby is not the one of this page: the wall has one angle.
        every { climbAdvertiser.getActiveClimb() } returns ("lit elsewhere" to 40)
        val vm = buildViewModel()
        vm.awaitWall()
        vm.onAngleSelected(45)
        coVerify(timeout = 5_000, exactly = 1) {
            climbAdvertiser.advertiseClimb("lit elsewhere", 45, any(), any(), any())
        }
        assertEquals(emptyList<List<Int>>(), sent.toList())
    }

    @Test
    fun aGameOnTheWall_endsTheLineThatTheClimbWasSent() = runBlocking<Unit> {
        connection.value = ConnectionState.CONNECTED
        val content = MutableStateFlow(WallContent.CLIMB)
        every { bleConnection.wallContent } returns content
        val vm = buildViewModel()
        awaitSends(1)
        lit.value = listOf(here)
        withTimeout(5_000) { vm.state.first { it.ble.success } }

        // The link went, not the climb: it was sent, and still is.
        lit.value = emptyList()
        settle()
        assertTrue(vm.state.value.ble.success)

        lit.value = listOf(here)
        settle()
        content.value = WallContent.OTHER_PICTURE
        lit.value = emptyList()
        withTimeout(5_000) { vm.state.first { !it.ble.success } }
    }

    @Test
    fun theLampOfALitClimb_turnsOnlyThatOneOff() = runBlocking<Unit> {
        connection.value = ConnectionState.CONNECTED
        lit.value = listOf(here, other)
        coEvery {
            bleConnection.sendClimb(
                any(), any(), any(), climbUuid = any(), expectedBrand = any(), shows = any(), onWall = any(), holdColors = any(),
            )
        } returns true
        val vm = buildViewModel()
        assertEquals(WallLampAction.Off(listOf(other)), vm.awaitWall().action)
        vm.turnOffLitClimb()
        coVerify(timeout = 5_000, exactly = 1) {
            bleConnection.sendClimb(
                other.holds, any(), any(), climbUuid = "lit elsewhere", expectedBrand = BoardBrand.KILTER,
                shows = listOf(other), onWall = listOf(here, other), holdColors = null,
            )
        }
    }

    @Test
    fun whileSeveralAreLit_aRouteStaysOnTheScreen() = runBlocking<Unit> {
        connection.value = ConnectionState.CONNECTED
        every { boardRepository.getClimbByUuid(climbUuid, 40) } returns
            climb(climbUuid).copy(frames = "p1r12,p3r14", framesCount = 2L)
        lit.value = listOf(wall("first", WallClimbColor.CYAN, 2), other)
        val vm = buildViewModel()
        withTimeout(5_000) { vm.state.first { it.playback.isRoute && it.playback.climbsLit } }
        vm.nextFrame()
        settle()
        assertEquals(1, vm.state.value.playback.currentFrameIndex)
        assertEquals(false, vm.state.value.playback.canReachBoard)
        assertEquals(emptyList<List<Int>>(), sent.toList())

        lit.value = emptyList()
        withTimeout(5_000) { vm.state.first { it.playback.canReachBoard } }
        vm.previousFrame()
        awaitSends(1)
    }

    @Test
    fun choosingTheOnlyLitClimb_keepsThePlus() = runBlocking<Unit> {
        lit.value = listOf(other)
        wallChoice.value = WallChoice(plus = true)
        val vm = buildViewModel()
        vm.chooseWallClimb("lit elsewhere")
        verify(exactly = 0) { bleConnection.chooseOnWall(any()) }
        lit.value = listOf(here, other)
        vm.chooseWallClimb("lit elsewhere")
        verify { bleConnection.chooseOnWall(WallChoice(replaces = "lit elsewhere")) }
    }

    @Test
    fun aMirroredLitClimb_opensAsTheWallShowsIt() = runBlocking<Unit> {
        connection.value = ConnectionState.CONNECTED
        // The mirror partners of 1 and 3 are 2 and 4.
        val mirrored = wall(climbUuid, WallClimbColor.CYAN, 2, 4)
        lit.value = listOf(mirrored, wall("lit elsewhere", WallClimbColor.MAGENTA, 1, 3))
        val vm = buildViewModel()
        val page = vm.awaitWall()
        assertTrue(vm.state.value.isMirrored)
        assertEquals(listOf(2, 4), vm.state.value.placements())
        assertTrue("its lamp turns it off", page.action is WallLampAction.Off)
    }

    @Test
    fun aClimbLitAlone_opensOnItsOwnSideAsEver() = runBlocking<Unit> {
        lit.value = listOf(wall(climbUuid, WallClimbColor.CYAN, 2, 4))
        val vm = buildViewModel()
        settle()
        assertEquals(listOf(1, 3), vm.state.value.placements())
    }
}
