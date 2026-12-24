package com.cruxcoach.android.ui.board

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.cruxcoach.android.ble.BoardBleConnection
import com.cruxcoach.android.ble.BoardLayerManager
import com.cruxcoach.android.ble.BoardLayerState
import com.cruxcoach.android.ble.ConnectionState
import com.cruxcoach.android.ble.QuantumControllerState
import com.cruxcoach.android.ble.WallChoice
import com.cruxcoach.android.ble.WallClimb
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
import com.cruxcoach.domain.board.MoonBoardLedMode
import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.domain.board.BoardHold
import com.cruxcoach.domain.board.IntensityZones
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import java.util.concurrent.CopyOnWriteArrayList

/** A climb's page over fake repositories and a fake connection: a Kilter wall of four holds. */
@OptIn(ExperimentalCoroutinesApi::class)
abstract class BoardClimbDetailTestBase {

    protected val dispatcher = UnconfinedTestDispatcher()

    protected val boardRepository = mockk<BoardRepository>(relaxed = true)
    protected val userPreferences = mockk<UserPreferences>(relaxed = true)
    protected val bleConnection = mockk<BoardBleConnection>(relaxed = true)
    protected val boardLayerManager = mockk<BoardLayerManager>(relaxed = true)
    protected val sessionManager = mockk<BoardSessionManager>(relaxed = true)
    protected val zoneManager = mockk<IntensityZoneManager>(relaxed = true)
    protected val sessionQueueManager = mockk<SessionQueueManager>(relaxed = true)
    protected val cruxRelayManager = mockk<CruxRelayManager>(relaxed = true)
    protected val bleShareManager = mockk<BleShareManager>(relaxed = true)

    protected val climbUuid = "11111111-aaaa-bbbb-cccc-000000000002"
    protected val otherUuid = "11111111-aaaa-bbbb-cccc-000000000003"
    protected val connection = MutableStateFlow(ConnectionState.DISCONNECTED)

    protected val lit = MutableStateFlow<List<WallClimb>>(emptyList())
    protected val wallChoice = MutableStateFlow(WallChoice())

    /** Every set of placements that went to the wall, in order. */
    protected val sent = CopyOnWriteArrayList<List<Int>>()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        every { bleConnection.connectionState } returns connection
        every { bleConnection.wallClimbs } returns lit
        every { bleConnection.wallChoice } returns wallChoice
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
        every { userPreferences.moonBoardLedMode } returns flowOf(MoonBoardLedMode.BELOW)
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
        // The IO tail of a page must end while Main is still installed: later it would throw
        // where nobody catches it, and fail whichever test runs next.
        runBlocking { withTimeoutOrNull(5_000) { built.forEach { it.viewModelScope.coroutineContext.job.cancelAndJoin() } } }
        Dispatchers.resetMain()
    }

    protected fun climb(uuid: String) = ClimbWithStats(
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

    protected fun placement(id: Long, x: Long, y: Long) = BoardPlacement(
        placementId = id, holeId = id, setId = 1L, x = x, y = y,
    )

    private val built = CopyOnWriteArrayList<BoardClimbDetailViewModel>()

    protected fun buildViewModel() = newViewModel().also { built += it }

    private fun newViewModel() = BoardClimbDetailViewModel(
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

    protected fun ClimbDetailState.placements() = holds.map(BoardHold::placementId)

    /** The load runs on the real IO dispatcher. */
    protected fun awaitSends(count: Int) {
        val end = System.currentTimeMillis() + 5_000
        while (sent.size < count && System.currentTimeMillis() < end) Thread.sleep(10)
        assertEquals(count, sent.size)
    }
}
