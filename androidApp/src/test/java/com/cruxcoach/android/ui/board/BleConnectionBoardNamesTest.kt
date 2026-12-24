package com.cruxcoach.android.ui.board

import android.app.Application
import androidx.lifecycle.viewModelScope
import com.cruxcoach.android.ble.ActiveBoardSelection
import com.cruxcoach.android.ble.BoardBleConnection
import com.cruxcoach.android.ble.BoardBleScanner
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
import com.cruxcoach.android.fakes.createTestUserPreferences
import com.cruxcoach.domain.board.BoardBrand
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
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
import org.robolectric.annotation.Config

/** Names and layouts of remembered boards through the connection view model. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class BleConnectionBoardNamesTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var preferences: UserPreferences
    private val viewModels = mutableListOf<BleConnectionViewModel>()
    private val link = MutableStateFlow(ConnectionState.DISCONNECTED)
    private val descriptor = MutableStateFlow<DiscoveredBoard?>(null)
    private val queue = MutableStateFlow(SessionQueueState())
    private val connection = mockk<BoardBleConnection>(relaxed = true) {
        every { connectionState } returns link
        every { connectedBoardDescriptor } returns descriptor
        every { connectedBoard } answers { descriptor.value }
        every { connectedBoardName } returns MutableStateFlow(null)
        every { connectedBoardBrand } returns MutableStateFlow(null)
        every { connectedQuantumModel } returns MutableStateFlow(null)
        every { connectFailureReason } returns MutableStateFlow(null)
    }
    private val scanner = mockk<BoardBleScanner>(relaxed = true) {
        every { discoveredBoards } returns MutableStateFlow(emptyList())
        every { isScanning } returns MutableStateFlow(false)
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

    private val mirrorWall = DiscoveredBoard("Tension Board", "", 3, "AA:01", -50, BoardBrand.TENSION)
    private val sprayWall = mirrorWall.copy(address = "AA:02")
    private val mirror = BoardSetup(BoardBrand.TENSION, 10, 6)
    private val spray = BoardSetup(BoardBrand.TENSION, 11, 6)

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        preferences = createTestUserPreferences(scope)
        runBlocking {
            preferences.applyBoardSetup(spray)
            preferences.setRememberedBoardController(sprayWall.toRemembered())
            preferences.applyBoardSetup(mirror)
            preferences.setRememberedBoardController(mirrorWall.toRemembered())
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
        viewModel.renameBoard(stored, "Spray 🧗")
        viewModel.await { state -> state.rememberedBoards.any { it.customName == "Spray 🧗" } }

        viewModel.tryRememberedControllerFirst(viewModel.state.value.rememberedBoards.recordOf(sprayWall))
        verify(exactly = 1) {
            connection.connect(match { it.address == "AA:02" && it.displayName == "Tension Board" }, any())
        }
        connected(sprayWall)
        val state = viewModel.await { it.connectionState == ConnectionState.CONNECTED && it.connectedBoard != null }
        assertEquals("Spray 🧗", state.connectedBoardShownName)

        viewModel.renameBoard(stored, "")
        assertEquals("Tension Board", viewModel.await { s -> s.rememberedBoards.none { it.customName != null } }.connectedBoardShownName)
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
    fun `a board last used with another layout offers it, and switching applies it`() {
        val viewModel = viewModel()
        viewModel.await { it.rememberedBoards.size == 2 && it.activeSetup == mirror }
        assertNull(viewModel.state.value.rememberedSetupToOffer)
        connected(sprayWall)
        assertEquals(spray, viewModel.await { it.connectedBoard != null }.rememberedSetupToOffer)
        // Offering alone changes nothing.
        assertEquals(mirror, runBlocking { preferences.activeBoardSetup.first() })

        viewModel.useRememberedSetup()
        assertNull(viewModel.await { it.activeSetup == spray }.rememberedSetupToOffer)
        // Announced to the link, or the change would drop the board (ReleaseLinkOnBoardSwitchTest).
        verify(exactly = 1) { connection.noteSetupAccepted(ActiveBoardSelection(BoardBrand.TENSION, 11, 6)) }
    }

    @Test
    fun `a layout corrected while connected is not asked about`() {
        runBlocking { preferences.noteRememberedBoardSetupChanged(sprayWall.toRemembered()) }
        val viewModel = viewModel()
        viewModel.await { it.activeSetup == mirror && it.rememberedBoards.recordOf(sprayWall)?.setupChanged == true }
        connected(sprayWall)
        assertNull(viewModel.await { it.connectedBoard != null }.rememberedSetupToOffer)
    }

    @Test
    fun `keeping stores the active layout for this board and ends the question`() {
        val viewModel = viewModel()
        viewModel.await { it.rememberedBoards.size == 2 && it.activeSetup == mirror }
        connected(sprayWall)
        viewModel.await { it.rememberedSetupToOffer == spray }
        viewModel.keepActiveSetup()
        val state = viewModel.await { it.rememberedSetupToOffer == null }
        assertEquals(mirror, state.activeSetup)
        assertEquals(mirror, state.rememberedBoards.recordOf(sprayWall)?.setup)
    }

    @Test
    fun `nothing is offered during a playlist or for a matching board`() {
        queue.value = SessionQueueState(role = SessionRole.HOST)
        val viewModel = viewModel()
        viewModel.await { it.rememberedBoards.size == 2 && it.activeSetup == mirror }
        connected(sprayWall)
        assertNull(viewModel.await { it.connectedBoard != null && it.sessionRole == SessionRole.HOST }.rememberedSetupToOffer)

        queue.value = SessionQueueState()
        connected(mirrorWall)
        assertNull(viewModel.await { it.connectedBoard == mirrorWall && it.sessionRole == SessionRole.NONE }.rememberedSetupToOffer)
    }

    @Test
    fun `a forgotten board leaves the list, the other one stays`() {
        val viewModel = viewModel()
        val stored = viewModel.await { it.rememberedBoards.size == 2 }.rememberedBoards.recordOf(mirrorWall)!!
        viewModel.forgetBoard(stored)
        assertEquals(listOf("AA:02"), viewModel.await { it.rememberedBoards.size == 1 }.rememberedBoards.map { it.address })
    }
}
