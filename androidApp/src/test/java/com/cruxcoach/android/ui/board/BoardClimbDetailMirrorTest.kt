package com.cruxcoach.android.ui.board

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import com.cruxcoach.android.ble.BoardBleConnection
import com.cruxcoach.android.ble.BoardLayerManager
import com.cruxcoach.android.ble.BoardLayerState
import com.cruxcoach.android.ble.ConnectionState
import com.cruxcoach.android.ble.QuantumControllerState
import com.cruxcoach.android.data.BleShareManager
import com.cruxcoach.android.data.BleShareUiState
import com.cruxcoach.android.data.BoardSendMode
import com.cruxcoach.android.data.BoardSessionManager
import com.cruxcoach.android.data.CruxRelayManager
import com.cruxcoach.android.data.CruxRelayState
import com.cruxcoach.android.data.GradeScale
import com.cruxcoach.android.data.IntensityZoneManager
import com.cruxcoach.android.data.LedHoldColors
import com.cruxcoach.android.data.RestTimerState
import com.cruxcoach.android.data.SessionQueueManager
import com.cruxcoach.android.data.SessionQueueState
import com.cruxcoach.android.data.UserPreferences
import com.cruxcoach.data.repository.BoardPlacement
import com.cruxcoach.data.repository.BoardRepository
import com.cruxcoach.data.repository.BoardSize
import com.cruxcoach.data.repository.ClimbWithStats
import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.domain.board.BoardHold
import com.cruxcoach.domain.board.IntensityZones
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The mirror button, the picture and the holds that go to the wall show the same
 * side of the board, also after the climb is read again for another angle.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BoardClimbDetailMirrorTest {

    private val dispatcher = UnconfinedTestDispatcher()

    private val boardRepository = mockk<BoardRepository>(relaxed = true)
    private val userPreferences = mockk<UserPreferences>(relaxed = true)
    private val bleConnection = mockk<BoardBleConnection>(relaxed = true)
    private val boardLayerManager = mockk<BoardLayerManager>(relaxed = true)
    private val sessionManager = mockk<BoardSessionManager>(relaxed = true)
    private val zoneManager = mockk<IntensityZoneManager>(relaxed = true)
    private val sessionQueueManager = mockk<SessionQueueManager>(relaxed = true)
    private val cruxRelayManager = mockk<CruxRelayManager>(relaxed = true)
    private val bleShareManager = mockk<BleShareManager>(relaxed = true)

    private val climbUuid = "11111111-aaaa-bbbb-cccc-000000000002"
    private val otherUuid = "11111111-aaaa-bbbb-cccc-000000000003"
    private val connection = MutableStateFlow(ConnectionState.DISCONNECTED)

    /** Every set of placements that went to the wall, in order. */
    private val sent = CopyOnWriteArrayList<List<Int>>()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        every { bleConnection.connectionState } returns connection
        every { bleConnection.wallClimbs } returns MutableStateFlow(emptyList())
        every { bleConnection.wallChoice } returns MutableStateFlow(com.cruxcoach.android.ble.WallChoice())
        every { bleConnection.connectedBoardDescriptor } returns MutableStateFlow(null)
        every { bleConnection.connectedBoardBrand } returns MutableStateFlow(BoardBrand.KILTER)
        every { bleConnection.connectedQuantumModel } returns MutableStateFlow(null)
        every { bleConnection.quantumControllerState } returns MutableStateFlow(QuantumControllerState())
        every { bleConnection.automaticProjectionPaused } returns false
        coEvery {
            bleConnection.sendClimb(
                holds = any(), placementToLed = any(), roleColors = any(), climbUuid = any(), expectedBrand = any(), shows = any(),
            )
        } answers {
            sent += firstArg<List<BoardHold>>().map { it.placementId }
            true
        }
        every { boardLayerManager.state } returns MutableStateFlow(BoardLayerState())
        every { sessionManager.restTimer } returns MutableStateFlow(RestTimerState())
        every { sessionQueueManager.state } returns MutableStateFlow(SessionQueueState())
        every { bleShareManager.uiState } returns MutableStateFlow(BleShareUiState())
        every { cruxRelayManager.state } returns MutableStateFlow(CruxRelayState())
        every { userPreferences.gradeScale } returns flowOf(GradeScale.V_SCALE)
        every { userPreferences.ledHoldColors } returns flowOf(LedHoldColors())
        every { userPreferences.singleConnectionBoardSendMode } returns flowOf(BoardSendMode.AUTOMATIC)
        every { userPreferences.multiConnectionBoardSendMode } returns flowOf(BoardSendMode.AUTOMATIC)
        every { zoneManager.zones } returns
            MutableStateFlow(IntensityZones(warmUpCeiling = 10.0, optimalCeiling = 20.0, isPersonalized = false))
        every { userPreferences.routeFrameSpeed } returns flowOf(5f)
        every { userPreferences.routeAutoLoop } returns flowOf(false)
        every { userPreferences.routeUseSetterSpeed } returns flowOf(false)
        every { userPreferences.restTimerDurationSeconds } returns flowOf(180)
        every { userPreferences.restTimerAutoStart } returns flowOf(false)
        every { userPreferences.boardBrand } returns flowOf("kilter")
        every { userPreferences.boardProductSizeId } returns MutableStateFlow(10)
        every { userPreferences.boardLayoutId } returns MutableStateFlow(1)

        for (uuid in listOf(climbUuid, otherUuid)) for (angle in listOf(40, 45)) {
            every { boardRepository.getClimbByUuid(uuid, angle) } returns climb(uuid)
        }
        every { boardRepository.canRenderClimbOnSize(any(), any(), "kilter") } returns true
        every { boardRepository.getProductSize(10, "kilter") } returns
            BoardSize(10, 1, "12 x 12 with kickboard", 0, 144, 0, 156, null)
        // Two pairs around the middle of the wall: 1 and 2, 3 and 4.
        every { boardRepository.getAllPlacements("kilter") } returns listOf(
            placement(1, x = 40, y = 40), placement(2, x = 104, y = 40),
            placement(3, x = 56, y = 80), placement(4, x = 88, y = 80),
        )
        every { boardRepository.getPlacementLedMap(10, "kilter") } returns mapOf(1 to 1, 2 to 2, 3 to 3, 4 to 4)
        every { boardRepository.getRoleColorMapForBrand("kilter") } returns mapOf(12 to 0x00FF00, 14 to 0xFF00FF)
    }

    @After
    fun tearDown() {
        // Let the IO tail of the load resume while Main is still installed.
        Thread.sleep(200)
        Dispatchers.resetMain()
    }

    private fun climb(uuid: String) = ClimbWithStats(
        uuid = uuid,
        layoutId = 1L,
        setterUsername = "setter",
        name = "Boulder",
        frames = "p1r12p3r14",
        framesCount = 1L,
        difficultyAverage = 17.0,
        qualityAverage = 2.5,
        ascensionistCount = 3L,
        origin = "kilter",
        source = "kilter",
        syncStatus = "synced",
    )

    private fun placement(id: Long, x: Long, y: Long) = BoardPlacement(
        placementId = id, holeId = id, setId = 1L, x = x, y = y,
    )

    private fun buildViewModel() = BoardClimbDetailViewModel(
        savedStateHandle = SavedStateHandle(mapOf("climbUuid" to climbUuid, "angle" to "40")),
        boardRepository = boardRepository,
        personalBoardRepo = mockk(relaxed = true),
        userPreferences = userPreferences,
        bleConnection = bleConnection,
        boardLayerManager = boardLayerManager,
        quantumWaitingClimbs = idleQuantumWaitingClimbs(),
        sessionManager = sessionManager,
        zoneManager = zoneManager,
        climbAdvertiser = mockk(relaxed = true),
        sessionQueueManager = sessionQueueManager,
        cruxRelayManager = cruxRelayManager,
        bleShareManager = bleShareManager,
        kilterSyncEngine = mockk(relaxed = true),
        nostrSigner = mockk(relaxed = true),
        nostrProfileManager = mockk(relaxed = true),
        communityClimbDeleter = mockk(relaxed = true),
        ownClimbPublisher = mockk(relaxed = true),
        climbNavState = mockk(relaxed = true),
        ledAnimationEngine = mockk(relaxed = true),
        ledEffectsController = mockk(relaxed = true),
        playbackCoordinator = mockk(relaxed = true),
        context = mockk<Context>(relaxed = true),
    )

    private fun ClimbDetailState.placements() = holds.map(BoardHold::placementId)

    @Test
    fun anotherAngle_keepsTheClimbMirrored() = runTest {
        val vm = buildViewModel()
        vm.state.test {
            var s = awaitItem()
            while (s.isLoading) s = awaitItem()
            assertEquals(listOf(1, 3), s.placements())

            vm.toggleMirror()
            while (!s.isMirrored) s = awaitItem()
            assertEquals(listOf(2, 4), s.placements())

            vm.onAngleSelected(45)
            while (s.angle != 45 || s.isLoading) s = awaitItem()
            assertTrue(s.isMirrored)
            assertEquals(listOf(2, 4), s.placements())
            assertEquals(listOf(listOf(2, 4)), s.playback.allFrames.map { frame -> frame.map { it.placementId } })

            // And back: the button still leads to the side the climb was set on.
            vm.toggleMirror()
            while (s.isMirrored) s = awaitItem()
            assertEquals(listOf(1, 3), s.placements())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun anotherAngle_sendsTheMirroredHolds() = runTest {
        connection.value = ConnectionState.CONNECTED
        val vm = buildViewModel()
        awaitSends(1)
        vm.toggleMirror()
        awaitSends(2)
        vm.onAngleSelected(45)
        awaitSends(3)
        assertEquals(listOf(listOf(1, 3), listOf(2, 4), listOf(2, 4)), sent.toList())
    }

    @Test
    fun swipingAwayAndBack_opensTheClimbUnmirrored_withMatchingHolds() = runTest {
        val vm = buildViewModel()
        vm.state.test {
            var s = awaitItem()
            while (s.isLoading) s = awaitItem()
            vm.toggleMirror()
            vm.onAngleSelected(45)
            while (s.angle != 45 || s.isLoading) s = awaitItem()
            assertTrue(s.isMirrored)

            val cached = vm.pageCache.value.getValue(climbUuid)
            assertFalse(cached.isMirrored)
            assertEquals(listOf(1, 3), cached.placements())

            vm.switchClimb(otherUuid, 45)
            while (s.climb?.uuid != otherUuid || s.isLoading) s = awaitItem()
            assertFalse(s.isMirrored)

            vm.switchClimb(climbUuid, 45)
            while (s.climb?.uuid != climbUuid || s.isLoading) s = awaitItem()
            assertFalse(s.isMirrored)
            assertEquals(listOf(1, 3), s.placements())
            cancelAndIgnoreRemainingEvents()
        }
    }

    /** The load runs on the real IO dispatcher. */
    private fun awaitSends(count: Int) {
        val end = System.currentTimeMillis() + 5_000
        while (sent.size < count && System.currentTimeMillis() < end) Thread.sleep(10)
        assertEquals(count, sent.size)
    }
}
