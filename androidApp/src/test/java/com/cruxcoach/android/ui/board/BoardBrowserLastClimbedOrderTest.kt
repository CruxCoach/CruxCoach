package com.cruxcoach.android.ui.board

import com.cruxcoach.android.ble.BoardBleConnection
import com.cruxcoach.android.ble.BoardLayerManager
import com.cruxcoach.android.ble.BoardLayerState
import com.cruxcoach.android.ble.ConnectionState
import com.cruxcoach.android.data.BoardFilterSnapshot
import com.cruxcoach.android.data.BoardSessionManager
import com.cruxcoach.android.data.BoardSessionState
import com.cruxcoach.android.data.BoardSyncManager
import com.cruxcoach.android.data.BoardSyncState
import com.cruxcoach.android.data.GradeScale
import com.cruxcoach.android.data.IntensityZoneManager
import com.cruxcoach.android.data.SessionQueueManager
import com.cruxcoach.android.data.SessionQueueState
import com.cruxcoach.android.data.UserPreferences
import com.cruxcoach.android.fakes.FakeBoardRepository
import com.cruxcoach.android.fakes.FakePersonalBoardRepository
import com.cruxcoach.android.fakes.TestClimb
import com.cruxcoach.android.ui.navigation.ClimbNavigationState
import com.cruxcoach.data.repository.BoardRepository
import com.cruxcoach.data.repository.BoardSize
import com.cruxcoach.data.repository.ClimbSortField
import com.cruxcoach.data.repository.PersonalBoardRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/**
 * The browser's "not climbed for long" order through the real view model: the log dates come from the
 * logbook, the climbs from the catalogue, and both name a climb by its canonical uuid.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BoardBrowserLastClimbedOrderTest {

    private val fake = FakeBoardRepository()
    private var aliases = emptyMap<String, String>()
    private val lastClimbed = mutableMapOf<String, String>()

    private val repository = object : BoardRepository by fake {
        override fun hasAnyClimbs() = true
        override fun hasClimbsForBrand(boardBrand: String) = true
        /** Without a size every return to the list counts as a board switch and reads it again. */
        override fun getProductSize(id: Int, boardBrand: String) =
            BoardSize(id.toLong(), 1L, "Size", -1000L, 1000L, -1000L, 1000L, null)
        override fun canonicalizeClimbUuids(uuids: Collection<String>) =
            uuids.mapTo(linkedSetOf()) { aliases[it] ?: it }
    }
    private val built = mutableListOf<BoardBrowserViewModel>()
    private val logs = FakePersonalBoardRepository()
    private val personal = object : PersonalBoardRepository by logs {
        override fun getUserLastClimbedAtAngle(angle: Long): Map<String, String> =
            if (angle == 40L) lastClimbed.toMap() else emptyMap()
    }

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        fake.addClimbs(
            TestClimb.stats("quiet", ascensionists = 10),
            TestClimb.stats("latest", ascensionists = 500),
            TestClimb.stats("oldest", ascensionists = 700),
            TestClimb.stats("popular", ascensionists = 900),
        )
        logs.markSent("oldest")
        logs.markAttempted("latest")
        lastClimbed["oldest"] = "2026-01-02T18:00:00"
        lastClimbed["latest"] = "2026-12-01T18:00:00"
    }

    @After fun tearDown() {
        endViewModels(built)
        Dispatchers.resetMain()
    }

    @Test
    fun `it opens on the never climbed, the most popular first, then the longest ago`() {
        val viewModel = viewModel()
        viewModel.updateSortField(ClimbSortField.LAST_CLIMBED)
        viewModel.awaitOrder("popular", "quiet", "oldest", "latest")
        viewModel.toggleSortDirection()
        viewModel.awaitOrder("latest", "oldest", "popular", "quiet")
    }

    @Test
    fun `a status shows its climbs alone, the longest ago first`() {
        logs.markSent("popular")
        lastClimbed["popular"] = "2026-06-01T18:00:00"
        val viewModel = viewModel()
        viewModel.updateSortField(ClimbSortField.LAST_CLIMBED)
        viewModel.updateStatusFilter(setOf(ClimbStatusFilter.SENT))
        viewModel.awaitOrder("oldest", "popular")
        viewModel.updateStatusFilter(setOf(ClimbStatusFilter.ATTEMPTED))
        viewModel.awaitOrder("latest")
        viewModel.updateStatusFilter(setOf(ClimbStatusFilter.NEW))
        viewModel.awaitOrder("quiet")
    }

    @Test
    fun `status and date name the same climb when it was logged under an alias`() {
        aliases = mapOf("alias" to "quiet")
        logs.markSent("alias")
        lastClimbed["alias"] = "2026-06-01T18:00:00"
        val viewModel = viewModel()
        viewModel.updateSortField(ClimbSortField.LAST_CLIMBED)
        viewModel.awaitOrder("popular", "oldest", "quiet", "latest")
        viewModel.updateStatusFilter(setOf(ClimbStatusFilter.SENT))
        viewModel.awaitOrder("oldest", "quiet")
    }

    @Test
    fun `a new log moves the climb once the list is read again`() {
        val viewModel = viewModel()
        viewModel.updateSortField(ClimbSortField.LAST_CLIMBED)
        viewModel.awaitOrder("popular", "quiet", "oldest", "latest")
        logs.markSent("popular")
        lastClimbed["popular"] = "2026-12-20T18:00:00"
        viewModel.refreshBoardData(force = true)
        viewModel.awaitOrder("quiet", "oldest", "latest", "popular")
    }

    @Test
    fun `deleting the latest of two sends in the logbook moves the climb back`() {
        logs.markSent("popular")
        lastClimbed["popular"] = "2026-12-20T18:00:00"
        val viewModel = viewModel()
        viewModel.updateSortField(ClimbSortField.LAST_CLIMBED)
        viewModel.awaitOrder("quiet", "oldest", "latest", "popular")
        // Still sent, so its badge stays: only the date changed.
        lastClimbed["popular"] = "2025-06-01T18:00:00"
        viewModel.refreshBoardData()
        viewModel.awaitOrder("quiet", "popular", "oldest", "latest")
    }

    private fun BoardBrowserViewModel.awaitOrder(vararg uuids: String) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (state.value.isLoading || state.value.isLoadingMore || state.value.climbs.map { it.uuid } != uuids.toList()) {
            if (System.nanoTime() > deadline) break
            Thread.sleep(10)
        }
        assertEquals(uuids.toList(), state.value.climbs.map { it.uuid })
    }

    private fun viewModel(): BoardBrowserViewModel {
        val preferences = mockk<UserPreferences>(relaxed = true) {
            coEvery { getBoardFilterSnapshot() } returns BoardFilterSnapshot(
                angle = 40, layoutId = 1, minGrade = 0, maxGrade = 100, minAscensionists = 0,
                gradeScale = GradeScale.V_SCALE, sortField = "NAME", sortDirection = "ASC",
                statusFilter = "", climbType = "BOULDER", benchmarkOnly = false,
                originFilter = "ALL", myClimbsOnly = false,
            )
            every { boardBrand } returns flowOf("kilter")
            every { boardLayoutId } returns flowOf(1)
            every { boardProductSizeId } returns flowOf(0)
            every { boardAngle } returns flowOf(40)
            every { gradeScale } returns flowOf(GradeScale.V_SCALE)
            every { easterAnimationsUnlocked } returns flowOf(false)
        }
        return BoardBrowserViewModel(
            boardRepository = repository,
            personalBoardRepo = personal,
            userPreferences = preferences,
            bleConnection = mockk<BoardBleConnection>(relaxed = true) {
                every { connectionState } returns MutableStateFlow(ConnectionState.DISCONNECTED)
                every { connectedBoardName } returns MutableStateFlow(null)
                every { wallClimbs } returns MutableStateFlow(emptyList())
                every { wallChoice } returns MutableStateFlow(com.cruxcoach.android.ble.WallChoice())
            },
            boardLayerManager = mockk<BoardLayerManager>(relaxed = true) {
                every { state } returns MutableStateFlow(BoardLayerState())
            },
            sessionManager = mockk<BoardSessionManager>(relaxed = true) {
                every { state } returns MutableStateFlow(BoardSessionState())
            },
            zoneManager = IntensityZoneManager(personal),
            syncManager = mockk<BoardSyncManager>(relaxed = true) {
                every { state } returns MutableStateFlow(BoardSyncState())
            },
            gattBridge = mockk(relaxed = true),
            sessionQueueManager = mockk<SessionQueueManager>(relaxed = true) {
                every { state } returns MutableStateFlow(SessionQueueState())
            },
            bleShareManager = mockk(relaxed = true),
            nostrSigner = mockk(relaxed = true),
            playbackCoordinator = mockk(relaxed = true),
            climbNavState = ClimbNavigationState(),
            ledAnimationEngine = mockk(relaxed = true),
        ).also { built += it }
    }
}
