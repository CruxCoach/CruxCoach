package com.cruxcoach.android.ui.board

import android.app.Application
import androidx.lifecycle.viewModelScope
import com.cruxcoach.android.ble.ActiveBoardSelection
import com.cruxcoach.android.ble.BoardBleConnection
import com.cruxcoach.android.ble.BoardBleScanner
import com.cruxcoach.android.ble.BlePermissionHelper
import com.cruxcoach.android.ble.BoardLayerManager
import com.cruxcoach.android.ble.BoardLayerState
import com.cruxcoach.android.ble.BoardSetupRecorder
import com.cruxcoach.android.ble.ConnectionState
import com.cruxcoach.android.ble.DiscoveredBoard
import com.cruxcoach.android.ble.NearbyClimbScanner
import com.cruxcoach.android.data.BoardSetup
import com.cruxcoach.android.data.SessionQueueManager
import com.cruxcoach.android.data.SessionQueueState
import com.cruxcoach.android.data.SessionRole
import com.cruxcoach.android.data.UserPreferences
import com.cruxcoach.android.data.recordOf
import com.cruxcoach.android.data.setup
import com.cruxcoach.android.data.toRemembered
import com.cruxcoach.android.fakes.FakeBoardLocationRepository
import com.cruxcoach.android.fakes.createTestUserPreferences
import com.cruxcoach.data.repository.BoardWall
import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.domain.board.QuantumBoardModel
import com.cruxcoach.domain.board.ShinyWallVariant
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Names and layouts of remembered boards through the connection view model. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class BleConnectionBoardNamesTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val main = UnconfinedTestDispatcher()
    private lateinit var preferences: UserPreferences
    private val viewModels = mutableListOf<BleConnectionViewModel>()
    private val link = MutableStateFlow(ConnectionState.DISCONNECTED)
    private val descriptor = MutableStateFlow<DiscoveredBoard?>(null)
    private val quantumModel = MutableStateFlow<QuantumBoardModel?>(null)
    private val queue = MutableStateFlow(SessionQueueState())
    private val connection = mockk<BoardBleConnection>(relaxed = true) {
        every { connectionState } returns link
        every { connectedBoardDescriptor } returns descriptor
        every { connectedBoard } answers { descriptor.value }
        every { connectedBoardName } returns MutableStateFlow(null)
        every { connectedBoardBrand } returns MutableStateFlow(null)
        every { connectedQuantumModel } returns quantumModel
        every { connectFailureReason } returns MutableStateFlow(null)
    }
    private val found = MutableStateFlow(emptyList<DiscoveredBoard>())
    private val searching = MutableStateFlow(false)
    private val scanner = mockk<BoardBleScanner>(relaxed = true) {
        every { discoveredBoards } returns found
        every { isScanning } returns searching
        every { bluetoothEnabled } returns MutableStateFlow(true)
    }
    private val nearby = mockk<NearbyClimbScanner>(relaxed = true) {
        every { nearbySessions } returns MutableStateFlow(emptyList())
        every { nearbyClimbs } returns MutableStateFlow(emptyList())
        every { disconnectRequests } returns MutableSharedFlow()
    }
    private val sessions = mockk<SessionQueueManager>(relaxed = true) { every { state } returns queue }
    private val layers = mockk<BoardLayerManager>(relaxed = true) { every { state } returns MutableStateFlow(BoardLayerState()) }
    private val recorder = mockk<BoardSetupRecorder>(relaxed = true)
    private val gyms = FakeBoardLocationRepository()

    private val mirrorWall = DiscoveredBoard("Tension Board", "", 3, "AA:01", -50, BoardBrand.TENSION)
    private val sprayWall = mirrorWall.copy(address = "AA:02")
    private val mirror = BoardSetup(BoardBrand.TENSION, 10, 6)
    private val spray = BoardSetup(BoardBrand.TENSION, 11, 6)

    @Before
    fun setUp() {
        Dispatchers.setMain(main)
        preferences = createTestUserPreferences(scope)
        runBlocking {
            preferences.setRememberedBoardController(sprayWall.toRemembered())
            preferences.setRememberedBoardSetup(sprayWall.toRemembered(), spray)
            preferences.setRememberedBoardController(mirrorWall.toRemembered())
            preferences.setRememberedBoardSetup(mirrorWall.toRemembered(), mirror)
            preferences.applyBoardSetup(mirror)
        }
    }

    @After
    fun tearDown() {
        // Work on the store's threads must be over before Main is taken away.
        runBlocking { viewModels.forEach { it.viewModelScope.coroutineContext.job.cancelAndJoin() } }
        Dispatchers.resetMain()
        scope.cancel()
    }

    private fun viewModel() = BleConnectionViewModel(
        application = RuntimeEnvironment.getApplication(),
        bleScanner = scanner,
        bleConnection = connection,
        userPreferences = preferences,
        nearbyClimbScanner = nearby,
        climbAdvertiser = mockk(relaxed = true),
        sessionQueueManager = sessions,
        nearbyPresenceManager = mockk(relaxed = true),
        sessionGattBridge = mockk(relaxed = true),
        boardSessionManager = mockk(relaxed = true),
        capacityProbe = mockk(relaxed = true),
        boardLayerManager = layers,
        setupRecorder = recorder,
        boardLocations = gyms,
    ).also { viewModels += it }

    /** DataStore answers on another thread. */
    private fun BleConnectionViewModel.await(condition: (BleConnectionState) -> Boolean): BleConnectionState =
        runBlocking { withTimeout(5_000) { state.first(condition) } }

    private fun connected(board: DiscoveredBoard) {
        descriptor.value = board
        link.value = ConnectionState.CONNECTED
    }

    @Test
    fun `the climber's name shows for the connected board and the Bluetooth name goes to the connection`() {
        val viewModel = viewModel()
        val stored = viewModel.await { it.rememberedBoards.size == 2 }.rememberedBoards.recordOf(sprayWall)!!
        viewModel.editBoard(stored, "Spray 🧗")
        viewModel.await { state -> state.rememberedBoards.any { it.customName == "Spray 🧗" } }

        viewModel.tryRememberedControllerFirst(viewModel.state.value.rememberedBoards.recordOf(sprayWall))
        verify(exactly = 1) {
            connection.connect(match { it.address == "AA:02" && it.displayName == "Tension Board" }, any())
        }
        connected(sprayWall)
        val state = viewModel.await { it.connectionState == ConnectionState.CONNECTED && it.connectedBoard != null }
        assertEquals("Spray 🧗", state.connectedBoardShownName)

        viewModel.editBoard(stored, "")
        assertEquals(
            "Tension Board 2 (Spray) · 12 high x 12 wide",
            viewModel.await { s -> s.rememberedBoards.none { it.customName != null } }.connectedBoardShownName,
        )
    }

    @Test
    fun `a search that waits for the last connection to close shows as a search`() {
        val closed = CompletableDeferred<Unit>()
        coEvery { connection.awaitGattClosed() } coAnswers { closed.await() }
        val viewModel = viewModel()
        assertFalse(viewModel.state.value.isScanning)
        viewModel.startScan()
        // The sheet said "No boards found" here, before anything had been searched.
        assertTrue(viewModel.state.value.isScanning)
        verify(exactly = 0) { scanner.startScan() }
        closed.complete(Unit)
        verify(exactly = 1) { scanner.startScan() }
    }

    @Test
    fun `a search stopped while it waits does not start later`() {
        val closed = CompletableDeferred<Unit>()
        coEvery { connection.awaitGattClosed() } coAnswers { closed.await() }
        val viewModel = viewModel()
        viewModel.startScanWithAutoConnect()
        assertTrue(viewModel.state.value.isScanning)
        viewModel.stopScan()
        assertFalse(viewModel.state.value.isScanning)
        closed.complete(Unit)
        verify(exactly = 0) { scanner.startScan() }
    }

    @Test
    fun `reconnecting without a choice takes the board used last`() {
        val viewModel = viewModel()
        viewModel.await { it.rememberedBoards.size == 2 }
        viewModel.tryRememberedControllerFirst()
        verify(exactly = 1) { connection.connect(match { it.address == "AA:01" }, any()) }
    }

    @Test
    fun `a board for which another layout was chosen offers it, and switching applies it`() {
        val viewModel = viewModel()
        viewModel.await { it.rememberedBoards.size == 2 && it.activeSetup == mirror }
        assertNull(viewModel.state.value.setupToOffer)
        connected(sprayWall)
        assertEquals(SetupOffer(spray, SetupSource.CHOSEN), viewModel.await { it.connectedBoard != null }.setupToOffer)
        // Offering alone changes nothing.
        assertEquals(mirror, runBlocking { preferences.activeBoardSetup.first() })

        viewModel.useOfferedSetup()
        assertNull(viewModel.await { it.activeSetup == spray }.setupToOffer)
        // Announced to the link, or the change would drop the board (ReleaseLinkOnBoardSwitchTest).
        verify(exactly = 1) { connection.noteSetupAccepted(ActiveBoardSelection(BoardBrand.TENSION, 11, 6)) }
    }

    @Test
    fun `a layout corrected while connected is not asked about`() {
        runBlocking { preferences.noteRememberedBoardSetupChanged(sprayWall.toRemembered()) }
        val viewModel = viewModel()
        viewModel.await { it.activeSetup == mirror && it.rememberedBoards.recordOf(sprayWall)?.setupChanged == true }
        connected(sprayWall)
        assertNull(viewModel.await { it.connectedBoard != null }.setupToOffer)
    }

    @Test
    fun `keeping stores the active layout for this board and ends the question`() {
        val viewModel = viewModel()
        viewModel.await { it.rememberedBoards.size == 2 && it.activeSetup == mirror }
        connected(sprayWall)
        viewModel.await { it.setupToOffer?.setup == spray }
        viewModel.keepActiveSetup()
        assertEquals(mirror, viewModel.await { it.setupToOffer == null }.activeSetup)
        assertEquals(mirror, viewModel.await { it.rememberedBoards.recordOf(sprayWall)?.setupConfirmed == true }.rememberedBoards.recordOf(sprayWall)?.setup)
    }

    @Test
    fun `during a playlist the app warns but offers no switch, and a matching board needs neither`() {
        queue.value = SessionQueueState(role = SessionRole.HOST)
        val viewModel = viewModel()
        viewModel.await { it.rememberedBoards.size == 2 && it.activeSetup == mirror }
        connected(sprayWall)
        val hosting = viewModel.await { it.connectedBoard != null && it.sessionRole == SessionRole.HOST }
        assertNull(hosting.setupToOffer)
        assertEquals(SetupOffer(spray, SetupSource.CHOSEN), hosting.setupMismatch)
        assertEquals("Tension Board 2 (Spray) · 12 high x 12 wide", hosting.wrongBoardLabel())

        queue.value = SessionQueueState()
        connected(mirrorWall)
        val matching = viewModel.await { it.connectedBoard == mirrorWall && it.sessionRole == SessionRole.NONE }
        assertNull(matching.setupMismatch)
        assertNull(matching.wrongBoardLabel())
    }

    @Test
    fun `the list marks each board against what the app is set to`() {
        listHomewall()
        // Remembered without a word on its layout: what the app was set to then is no proof of it.
        val unknownWall = mirrorWall.copy(address = "AA:03")
        runBlocking { preferences.setRememberedBoardController(unknownWall.toRemembered()) }
        val viewModel = viewModel()
        found.value = listOf(kilterWall, kilterWall.copy(serial = "99999", address = "KK:02"), mirrorWall, sprayWall, unknownWall)
        runBlocking { preferences.applyBoardSetup(homewall) }
        val kilter = viewModel.await { it.activeSetup == homewall && it.listedSetups.isNotEmpty() }
        assertEquals(
            listOf(SetupMatch.SAME, SetupMatch.UNKNOWN, SetupMatch.OTHER, SetupMatch.OTHER, SetupMatch.OTHER),
            kilter.discoveredBoards.map(kilter::matchOf),
        )
        runBlocking { preferences.applyBoardSetup(mirror) }
        val tension = viewModel.await { it.activeSetup == mirror }
        assertEquals(
            listOf(SetupMatch.OTHER, SetupMatch.OTHER, SetupMatch.SAME, SetupMatch.OTHER, SetupMatch.UNKNOWN),
            tension.discoveredBoards.map(tension::matchOf),
        )
        assertNull(tension.setupOf(unknownWall))
    }

    @Test
    fun `choosing in the pencil's dialog what the connected board is warns at once`() {
        val wall = mirrorWall.copy(address = "AA:03")
        val viewModel = viewModel()
        viewModel.await { it.rememberedBoards.size == 2 && it.activeSetup == mirror }
        connectedForTheFirstTime(wall)
        val first = viewModel.await { it.connectedBoard != null && it.rememberedBoards.size == 3 }
        // Nothing is known about it, so nothing is claimed.
        assertNull(first.setupMismatch)
        assertEquals("Tension Board", first.connectedBoardShownName)

        viewModel.editBoard(first.rememberedBoards.recordOf(wall)!!, "", spray)
        assertEquals(SetupOffer(spray, SetupSource.CHOSEN), viewModel.await { it.setupMismatch != null }.setupMismatch)
    }

    @Test
    fun `a Shiny Wall shows the variant in its name, warns, and the climber's word counts more`() {
        val wall = DiscoveredBoard("ShinyWall_STP_000123", "000123", 0, "SW:01", -50, BoardBrand.SHINYWALL)
        val standard = ShinyWallVariant.ST1.setup
        val max = ShinyWallVariant.ST2.setup
        runBlocking { preferences.applyBoardSetup(max) }
        val viewModel = viewModel()
        found.value = listOf(wall)
        val inSight = viewModel.await { it.activeSetup == max && it.discoveredBoards.isNotEmpty() }
        assertEquals(standard, inSight.setupOf(wall))
        assertEquals(SetupMatch.OTHER, inSight.matchOf(wall))
        assertNull(inSight.setupOf(wall.copy(isCruxRelay = true)))

        connectedForTheFirstTime(wall)
        assertEquals(SetupOffer(standard, SetupSource.REPORTED), viewModel.await { it.setupMismatch != null }.setupMismatch)
        // Some Max walls carry the Standard code.
        viewModel.keepActiveSetup()
        val kept = viewModel.await { it.rememberedBoards.recordOf(wall)?.setupConfirmed == true }
        assertNull(kept.setupMismatch)
        assertEquals(max, kept.setupOf(wall))
        assertEquals(SetupMatch.SAME, kept.matchOf(wall))
    }

    @Test
    fun `a Quantum board of another model warns as soon as it is connected and is known from then on`() {
        val board = DiscoveredBoard("QB_020000000001", "020000000001", 0, "QQ:01", -50, BoardBrand.QUANTUM)
        val xl = QuantumBoardModel.XL.setup
        val l = QuantumBoardModel.L.setup
        runBlocking { preferences.applyBoardSetup(l) }
        val viewModel = viewModel()
        found.value = listOf(board)
        // Its name does not say which model it is.
        assertNull(viewModel.await { it.activeSetup == l && it.discoveredBoards.isNotEmpty() }.setupOf(board))

        viewModel.connectToBoard(board)
        quantumModel.value = QuantumBoardModel.XL
        connected(board)
        val wrong = viewModel.await { it.setupMismatch != null }
        assertEquals(SetupOffer(xl, SetupSource.REPORTED), wrong.setupMismatch)
        assertEquals("Quantum Board · XL", wrong.wrongBoardLabel())
        viewModel.await { it.rememberedBoards.recordOf(board)?.setup == xl }

        quantumModel.value = null
        descriptor.value = null
        link.value = ConnectionState.DISCONNECTED
        val away = viewModel.await { it.connectedBoard == null && it.connectedQuantumModel == null }
        assertEquals(xl, away.setupOf(board))
        assertEquals(SetupMatch.OTHER, away.matchOf(board))
        assertNull(away.boardToReconnect)
    }

    @Test
    fun `a Quantum Belay Board is known by its name`() {
        val state = BleConnectionState(activeBoardBrand = BoardBrand.QUANTUM, activeSetup = QuantumBoardModel.BELAY.setup)
        val belay = DiscoveredBoard("QBB_020000000001", "020000000001", 0, "QQ:02", -50, BoardBrand.QUANTUM)
        assertEquals(QuantumBoardModel.BELAY.setup, state.setupOf(belay))
        assertEquals(SetupMatch.SAME, state.matchOf(belay))
        assertEquals(SetupMatch.UNKNOWN, state.matchOf(belay.copy(displayName = "QB_020000000001")))
    }

    @Test
    fun `starting a list takes back the board that fits, not the one used last`() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(*BlePermissionHelper.getReconnectPermissions())
        val viewModel = viewModel()
        // Used last: the mirror wall. The app is set to the spray wall beside it.
        runBlocking { preferences.applyBoardSetup(spray) }
        val state = viewModel.await { it.rememberedBoards.size == 2 && it.activeSetup == spray }
        assertEquals("AA:01", state.rememberedBoardsOfActiveBrand.first().address)
        viewModel.reconnectRememberedBoard()
        verify(exactly = 1) { connection.connect(match { it.address == "AA:02" }, any()) }
        verify(exactly = 0) { connection.connect(match { it.address == "AA:01" }, any()) }
    }

    @Test
    fun `set for the board beside it while still connected - the fitting board is taken, not the one just left`() {
        val viewModel = viewModel()
        viewModel.await { it.rememberedBoards.size == 2 && it.activeSetup == mirror }
        // As releaseLinkOnBoardSwitch does when the climber chooses the spray wall on the mirror wall's link.
        runBlocking {
            preferences.noteRememberedBoardSetupChanged(mirrorWall.toRemembered())
            preferences.applyBoardSetup(spray)
        }
        val moved = viewModel.await { it.activeSetup == spray && it.rememberedBoards.recordOf(mirrorWall)?.setupChanged == true }
        assertEquals("AA:02", moved.boardToReconnect?.address)

        // Without the other board nobody knows whether this one was corrected or left.
        viewModel.forgetBoard(moved.rememberedBoards.recordOf(sprayWall)!!)
        assertNull(viewModel.await { it.rememberedBoards.size == 1 }.boardToReconnect)
    }

    /** A local list makes this phone the host, and a host without a board looks for one. What it then connected to. */
    private fun searchAsHost(vararg inSight: DiscoveredBoard): List<String> {
        val taken = CopyOnWriteArrayList<String>()
        every { connection.connect(any(), any()) } answers { taken += firstArg<DiscoveredBoard>().address }
        searching.value = true
        found.value = inSight.toList()
        queue.value = SessionQueueState(role = SessionRole.HOST)
        // The search waits on the test clock (it gives up after 30 s), the store answers in real time.
        var steps = 0
        while (taken.isEmpty() && steps++ < 80) {
            Thread.sleep(25)
            main.scheduler.advanceTimeBy(300)
        }
        queue.value = SessionQueueState()
        return taken
    }

    @Test
    fun `a list that starts does not take the only board in sight when it is another layout`() {
        listHomewall()
        runBlocking { preferences.applyBoardSetup(original) }
        val unlisted = kilterWall.copy(serial = "99999", address = "KK:02")
        val viewModel = viewModel()
        found.value = listOf(kilterWall, unlisted)
        viewModel.await { it.activeSetup == original && it.listedSetups.isNotEmpty() }
        assertEquals(emptyList<String>(), searchAsHost(kilterWall))
        // Two in sight stay a choice, also when one of them is ruled out.
        assertEquals(emptyList<String>(), searchAsHost(kilterWall, unlisted))
        assertEquals(listOf("KK:02"), searchAsHost(unlisted))
    }

    @Test
    fun `a list that starts does not take the board just left either`() {
        val viewModel = viewModel()
        viewModel.await { it.rememberedBoards.size == 2 && it.activeSetup == mirror }
        runBlocking {
            preferences.noteRememberedBoardSetupChanged(mirrorWall.toRemembered())
            preferences.applyBoardSetup(spray)
        }
        viewModel.await { it.activeSetup == spray && it.rememberedBoards.recordOf(mirrorWall)?.setupChanged == true }
        assertEquals(emptyList<String>(), searchAsHost(mirrorWall))
        assertEquals(listOf("AA:02"), searchAsHost(mirrorWall, sprayWall))
    }

    @Test
    fun `a Quantum board is taken back also after its model was changed`() {
        val quantum = DiscoveredBoard("Quantum", "", 0, "QQ:01", -50, BoardBrand.QUANTUM).toRemembered().copy(setupChanged = true)
        val state = BleConnectionState(
            rememberedBoards = listOf(quantum),
            activeBoardBrand = BoardBrand.QUANTUM,
            activeSetup = BoardSetup(BoardBrand.QUANTUM, 1, 1),
        )
        assertEquals("QQ:01", state.boardToReconnect?.address)
    }

    @Test
    fun `starting a list connects to nothing when the only known board is another layout`() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(*BlePermissionHelper.getReconnectPermissions())
        listHomewall()
        runBlocking {
            preferences.applyBoardSetup(original)
            preferences.setRememberedBoardController(kilterWall.toRemembered())
        }
        val viewModel = viewModel()
        val state = viewModel.await { it.activeSetup == original && it.listedSetups.isNotEmpty() && it.rememberedBoardsOfActiveBrand.size == 1 }
        assertNull(state.boardToReconnect)
        viewModel.reconnectRememberedBoard()
        verify(exactly = 0) { connection.connect(any(), any()) }

        // The sheet, which warns, may still take it.
        viewModel.tryRememberedControllerFirst()
        verify(exactly = 1) { connection.connect(match { it.address == "KK:01" }, any()) }
    }

    @Test
    fun `keeping ends the warning everywhere`() {
        val viewModel = viewModel()
        viewModel.await { it.rememberedBoards.size == 2 && it.activeSetup == mirror }
        connected(sprayWall)
        assertEquals("Tension Board 2 (Spray) · 12 high x 12 wide", viewModel.await { it.setupMismatch != null }.wrongBoardLabel())
        // The board list of another screen has a view model of its own.
        val other = viewModel()
        other.await { it.setupMismatch != null }
        viewModel.keepActiveSetup()
        viewModel.await { it.setupMismatch == null }
        assertNull(other.await { it.setupMismatch == null }.wrongBoardLabel())
    }

    @Test
    fun `a forgotten board leaves the list, the other one stays`() {
        val viewModel = viewModel()
        val stored = viewModel.await { it.rememberedBoards.size == 2 }.rememberedBoards.recordOf(mirrorWall)!!
        viewModel.forgetBoard(stored)
        assertEquals(listOf("AA:02"), viewModel.await { it.rememberedBoards.size == 1 }.rememberedBoards.map { it.address })
    }

    // Three Kilter boards in one gym: every one of them advertises "Kilter Board" and a serial.
    private val homewall = BoardSetup(BoardBrand.KILTER, 8, 25)
    private val original = BoardSetup(BoardBrand.KILTER, 1, 10)
    private val kilterWall = DiscoveredBoard("Kilter Board", "75778", 3, "KK:01", -50, BoardBrand.KILTER)

    private fun listHomewall() {
        gyms.walls += BoardWall(
            wallUuid = "w1", gymUuid = "g1", name = null, productName = null, layoutId = 8, productLayoutUuid = "25", productSizeId = 25,
            sizeLabel = null, isAdjustable = null, minAngle = null, maxAngle = null, angleIncrements = null, fixedAngle = null,
            accumulatedHoldSetValue = null, serialNumber = "#75778", isListed = true,
        )
    }

    /** As the view model does for a board picked in the list. */
    private fun connectedForTheFirstTime(board: DiscoveredBoard) {
        runBlocking { preferences.setRememberedBoardController(board.toRemembered()) }
        connected(board)
    }

    @Test
    fun `a Kilter board used for the first time offers what the gym list says about its serial`() {
        listHomewall()
        runBlocking { preferences.applyBoardSetup(original) }
        val viewModel = viewModel()
        viewModel.await { it.activeSetup == original }
        connectedForTheFirstTime(kilterWall)
        assertEquals(SetupOffer(homewall, SetupSource.LISTED), viewModel.await { it.setupToOffer != null }.setupToOffer)
        // A suggestion alone changes nothing.
        assertEquals(original, runBlocking { preferences.activeBoardSetup.first() })

        viewModel.useOfferedSetup()
        val switched = viewModel.await { it.activeSetup == homewall && it.rememberedBoards.recordOf(kilterWall)?.setupConfirmed == true }
        assertNull(switched.setupToOffer)
        assertEquals(homewall, switched.rememberedBoards.recordOf(kilterWall)?.setup)
        verify(exactly = 1) { connection.noteSetupAccepted(ActiveBoardSelection(BoardBrand.KILTER, 8, 25)) }
    }

    @Test
    fun `the climber's answer counts more than the gym list, also at the next connect`() {
        listHomewall()
        runBlocking { preferences.applyBoardSetup(original) }
        val viewModel = viewModel()
        viewModel.await { it.activeSetup == original }
        connectedForTheFirstTime(kilterWall)
        viewModel.await { it.setupToOffer?.source == SetupSource.LISTED }
        viewModel.keepActiveSetup()
        viewModel.await { it.setupToOffer == null && it.rememberedBoards.recordOf(kilterWall)?.setupConfirmed == true }

        link.value = ConnectionState.DISCONNECTED
        descriptor.value = null
        viewModel.await { it.connectedBoard == null && !it.setupQuestionAnswered }
        connectedForTheFirstTime(kilterWall)
        val again = viewModel.await { it.connectedBoard != null && it.listedSetups.isNotEmpty() }
        assertNull(again.setupToOffer)
        assertEquals(original, again.setupOf(kilterWall))
    }

    @Test
    fun `set for another wall, but the first one connected again - the list still asks`() {
        listHomewall()
        runBlocking { preferences.applyBoardSetup(homewall) }
        val viewModel = viewModel()
        viewModel.await { it.activeSetup == homewall }
        connectedForTheFirstTime(kilterWall)
        assertNull(viewModel.await { it.connectedBoard != null && it.listedSetups.isNotEmpty() }.setupToOffer)

        // The climber sets the 12x12 beside it, which releases the link; the app finds only this board again.
        runBlocking {
            preferences.noteRememberedBoardSetupChanged(kilterWall.toRemembered())
            preferences.applyBoardSetup(original)
        }
        link.value = ConnectionState.DISCONNECTED
        descriptor.value = null
        viewModel.await { it.connectedBoard == null && it.activeSetup == original }
        connectedForTheFirstTime(kilterWall)
        assertEquals(SetupOffer(homewall, SetupSource.LISTED), viewModel.await { it.setupToOffer != null }.setupToOffer)
    }

    @Test
    fun `the sheet can tell a look-up that is not finished from a board that is not listed`() {
        val gate = CountDownLatch(1)
        gyms.beforeWallsBySerial = { gate.await(5, TimeUnit.SECONDS) }
        listHomewall()
        runBlocking { preferences.applyBoardSetup(original) }
        val viewModel = viewModel()
        viewModel.await { it.activeSetup == original }
        connectedForTheFirstTime(kilterWall)
        val waiting = viewModel.await { it.connectedBoard != null }
        assertTrue(waiting.listLookupPending)
        assertNull(waiting.setupToOffer)
        gate.countDown()
        assertEquals(homewall, viewModel.await { !it.listLookupPending }.setupToOffer?.setup)
    }

    @Test
    fun `a gym list that arrives or fails later is read again with the next search`() {
        gyms.beforeWallsBySerial = { error("database is busy") }
        val viewModel = viewModel()
        found.value = listOf(kilterWall)
        assertNull(viewModel.await { it.listLookedUp.isNotEmpty() }.setupOf(kilterWall))
        gyms.beforeWallsBySerial = {}
        listHomewall()
        searching.value = true
        assertEquals(homewall, viewModel.await { it.listedSetups.isNotEmpty() }.setupOf(kilterWall))
    }

    @Test
    fun `the list names a board that was never used, but not another phone's relay`() {
        listHomewall()
        val viewModel = viewModel()
        found.value = listOf(kilterWall, kilterWall.copy(serial = "99999", address = "KK:02"))
        val state = viewModel.await { it.listedSetups.isNotEmpty() }
        assertEquals(listOf(homewall, null), state.discoveredBoards.map(state::setupOf))
        assertNull(state.setupOf(kilterWall.copy(isCruxRelay = true)))
    }

    @Test
    fun `keeping ends the question for a board that was forgotten while connected`() {
        listHomewall()
        runBlocking { preferences.applyBoardSetup(original) }
        val viewModel = viewModel()
        viewModel.await { it.activeSetup == original }
        connected(kilterWall)
        viewModel.await { it.setupToOffer?.source == SetupSource.LISTED }
        viewModel.keepActiveSetup()
        assertNull(viewModel.state.value.setupToOffer)
        assertNull(viewModel.state.value.rememberedBoards.recordOf(kilterWall))
    }
}
