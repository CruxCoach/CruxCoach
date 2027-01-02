package com.cruxcoach.android.ui.board

import com.cruxcoach.android.R
import com.cruxcoach.android.ble.BoardBleConnection
import com.cruxcoach.android.ble.BoardLayerManager
import com.cruxcoach.android.ble.BoardLayerPlanKey
import com.cruxcoach.android.ble.BoardLayerBoardIdentity
import com.cruxcoach.android.ble.BoardLayerState
import com.cruxcoach.android.ble.BoardClimbLayer
import com.cruxcoach.android.ble.ClimbBleAdvertiser
import com.cruxcoach.android.ble.DiscoveredBoard
import com.cruxcoach.android.ble.ConnectionState
import com.cruxcoach.android.ble.ExternalBoardLayer
import com.cruxcoach.android.ble.QuantumControllerState
import com.cruxcoach.android.ble.planKey
import com.cruxcoach.android.data.ProjectedBoard
import com.cruxcoach.android.data.SessionQueueManager
import com.cruxcoach.android.data.SessionQueueState
import com.cruxcoach.android.data.SessionRole
import com.cruxcoach.android.data.SessionVisibility
import com.cruxcoach.android.data.UserPreferences
import com.cruxcoach.data.repository.BoardRepository
import com.cruxcoach.data.repository.ClimbWithStats
import com.cruxcoach.data.repository.PersonalBoardRepository
import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.domain.board.BoardHold
import com.cruxcoach.domain.board.MoonBoardLedMode
import com.cruxcoach.domain.board.MoonBoardVariant
import com.cruxcoach.domain.board.QuantumActivePlayer
import com.cruxcoach.domain.board.QuantumBoardModel
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse

@OptIn(ExperimentalCoroutinesApi::class)
class BoardSendControllerTest {

    private val moonClimb = ClimbWithStats(
        uuid = "moon-climb-1",
        layoutId = MoonBoardVariant.MOONBOARD_2016.layoutId,
        setterUsername = "setter",
        name = "Moon test",
        frames = "p1r42p2r43p3r44",
        framesCount = 1,
        difficultyAverage = 10.0,
        qualityAverage = null,
        ascensionistCount = null,
        boardBrand = BoardBrand.MOONBOARD.wireValue,
    )

    @Test
    fun `successful MoonBoard send applies LED mode and records volatile last climb`() = runTest {
        val climb = moonClimb
        val state = MutableStateFlow(
            ClimbDetailState(
                isLoading = false,
                climb = climb,
                angle = 40,
                ble = BoardSendState(connectionState = ConnectionState.CONNECTED),
            )
        )
        val bleConnection = mockk<BoardBleConnection>(relaxed = true) {
            every { connectedBoardBrand } returns MutableStateFlow(BoardBrand.MOONBOARD)
            coEvery { sendMoonBoardClimb(any(), any(), any(), shows = any()) } returns true
        }
        val preferences = mockk<UserPreferences>(relaxed = true) {
            every { boardBrand } returns flowOf(BoardBrand.MOONBOARD.wireValue)
            every { boardLayoutId } returns flowOf(MoonBoardVariant.MOONBOARD_2016.layoutId.toInt())
            every { moonBoardLedMode } returns flowOf(MoonBoardLedMode.ABOVE)
        }
        val advertiser = mockk<ClimbBleAdvertiser>(relaxed = true) {
            every { advertiseClimb(any(), any(), any(), any(), any()) } returns "started"
        }
        val queueManager = mockk<SessionQueueManager>(relaxed = true)
        every { queueManager.state } returns MutableStateFlow(SessionQueueState())
        val controller = BoardSendController(
            scope = this,
            state = state,
            boardRepository = mockk<BoardRepository>(relaxed = true),
            personalBoardRepo = mockk<PersonalBoardRepository>(relaxed = true),
            bleConnection = bleConnection,
            userPreferences = preferences,
            climbAdvertiser = advertiser,
            sessionQueueManager = queueManager,
            isSharingEnabled = { true },
            boardLayerManager = mockk<BoardLayerManager>(relaxed = true),
        )

        controller.sendToBoard()
        advanceUntilIdle()

        coVerify(exactly = 1) {
            bleConnection.sendMoonBoardClimb(
                climb.frames,
                MoonBoardVariant.MOONBOARD_2016,
                MoonBoardLedMode.ABOVE,
                shows = any(),
            )
        }
        verify(exactly = 1) {
            advertiser.advertiseClimb(
                climbUuid = climb.uuid,
                angle = 40,
                sharingEnabled = true,
                projectionSurvivesDisconnect = false,
                board = ProjectedBoard(BoardBrand.MOONBOARD, MoonBoardVariant.MOONBOARD_2016.layoutId),
            )
        }
    }

    @Test
    fun `only an explicit detail light overrides a private MoonBoard playlist`() = runTest {
        val state = MutableStateFlow(
            ClimbDetailState(
                isLoading = false,
                climb = moonClimb,
                angle = 40,
                ble = BoardSendState(connectionState = ConnectionState.CONNECTED),
            )
        )
        val bleConnection = mockk<BoardBleConnection>(relaxed = true) {
            every { connectedBoardBrand } returns MutableStateFlow(BoardBrand.MOONBOARD)
            coEvery { sendMoonBoardClimb(any(), any(), any(), shows = any()) } returns true
        }
        val preferences = mockk<UserPreferences>(relaxed = true) {
            every { boardBrand } returns flowOf(BoardBrand.MOONBOARD.wireValue)
            every { boardLayoutId } returns flowOf(MoonBoardVariant.MOONBOARD_2016.layoutId.toInt())
            every { moonBoardLedMode } returns flowOf(MoonBoardLedMode.BELOW)
        }
        val queueManager = mockk<SessionQueueManager>(relaxed = true)
        every { queueManager.state } returns MutableStateFlow(
            SessionQueueState(
                role = SessionRole.HOST,
                isPlaylist = true,
                visibility = SessionVisibility.LOCAL_ONLY,
                visibilityRequested = SessionVisibility.LOCAL_ONLY,
            )
        )
        val controller = BoardSendController(
            scope = this,
            state = state,
            boardRepository = mockk(relaxed = true),
            personalBoardRepo = mockk(relaxed = true),
            bleConnection = bleConnection,
            userPreferences = preferences,
            climbAdvertiser = mockk(relaxed = true),
            sessionQueueManager = queueManager,
            isSharingEnabled = { false },
            boardLayerManager = mockk(relaxed = true),
        )

        controller.sendToBoard()
        advanceUntilIdle()
        coVerify(exactly = 0) { bleConnection.sendMoonBoardClimb(any(), any(), any(), shows = any()) }

        controller.sendToBoard(userInitiated = true)
        advanceUntilIdle()

        coVerify(exactly = 1) { bleConnection.sendMoonBoardClimb(any(), any(), any(), shows = any()) }
        verify(exactly = 1) { queueManager.markExternalBoardWrite(moonClimb.uuid, 40) }
    }

    @Test
    fun `failed MoonBoard send is not recorded as projected`() = runTest(UnconfinedTestDispatcher()) {
        val state = MutableStateFlow(
            ClimbDetailState(
                isLoading = false,
                climb = moonClimb,
                angle = 40,
                ble = BoardSendState(connectionState = ConnectionState.CONNECTED),
            )
        )
        val bleConnection = mockk<BoardBleConnection>(relaxed = true) {
            every { connectedBoardBrand } returns MutableStateFlow(BoardBrand.MOONBOARD)
            coEvery { sendMoonBoardClimb(any(), any(), any(), shows = any()) } returns false
        }
        val preferences = mockk<UserPreferences>(relaxed = true) {
            every { boardBrand } returns flowOf(BoardBrand.MOONBOARD.wireValue)
            every { boardLayoutId } returns flowOf(MoonBoardVariant.MOONBOARD_2016.layoutId.toInt())
            every { moonBoardLedMode } returns flowOf(MoonBoardLedMode.BELOW)
        }
        val advertiser = mockk<ClimbBleAdvertiser>(relaxed = true)
        val queueManager = mockk<SessionQueueManager>(relaxed = true)
        every { queueManager.state } returns MutableStateFlow(SessionQueueState())
        val controller = BoardSendController(
            scope = this,
            state = state,
            boardRepository = mockk<BoardRepository>(relaxed = true),
            personalBoardRepo = mockk<PersonalBoardRepository>(relaxed = true),
            bleConnection = bleConnection,
            userPreferences = preferences,
            climbAdvertiser = advertiser,
            sessionQueueManager = queueManager,
            isSharingEnabled = { true },
            boardLayerManager = mockk<BoardLayerManager>(relaxed = true),
        )

        controller.sendToBoard()
        advanceUntilIdle()

        verify(exactly = 0) { advertiser.advertiseClimb(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a MoonBoard climb the box cannot take whole is refused with its reason`() = runTest(UnconfinedTestDispatcher()) {
        // 27 hand holds of rows 2 to 4: 54 LEDs with LEDs above and below, 27 below them.
        val big = moonClimb.copy(frames = (12..38).joinToString("") { "p${it}r43" })
        val state = MutableStateFlow(
            ClimbDetailState(
                isLoading = false,
                climb = big,
                angle = 40,
                ble = BoardSendState(connectionState = ConnectionState.CONNECTED),
            )
        )
        val bleConnection = mockk<BoardBleConnection>(relaxed = true) {
            every { connectedBoardBrand } returns MutableStateFlow(BoardBrand.MOONBOARD)
            coEvery { sendMoonBoardClimb(any(), any(), any(), shows = any()) } returns true
        }
        val ledMode = MutableStateFlow(MoonBoardLedMode.BOTH)
        val preferences = mockk<UserPreferences>(relaxed = true) {
            every { boardBrand } returns flowOf(BoardBrand.MOONBOARD.wireValue)
            every { boardLayoutId } returns flowOf(MoonBoardVariant.MOONBOARD_2016.layoutId.toInt())
            every { moonBoardLedMode } returns ledMode
        }
        val queueManager = mockk<SessionQueueManager>(relaxed = true)
        every { queueManager.state } returns MutableStateFlow(SessionQueueState())
        val controller = BoardSendController(
            scope = this,
            state = state,
            boardRepository = mockk<BoardRepository>(relaxed = true),
            personalBoardRepo = mockk<PersonalBoardRepository>(relaxed = true),
            bleConnection = bleConnection,
            userPreferences = preferences,
            climbAdvertiser = mockk<ClimbBleAdvertiser>(relaxed = true),
            sessionQueueManager = queueManager,
            isSharingEnabled = { true },
            boardLayerManager = mockk<BoardLayerManager>(relaxed = true),
        )

        controller.sendToBoard()
        advanceUntilIdle()
        coVerify(exactly = 0) { bleConnection.sendMoonBoardClimb(any(), any(), any(), shows = any()) }
        assertEquals(R.string.board_send_error_moonboard_too_big, state.value.ble.error)
        assertFalse(state.value.ble.isSending)

        ledMode.value = MoonBoardLedMode.BELOW
        controller.sendToBoard()
        advanceUntilIdle()
        coVerify(exactly = 1) { bleConnection.sendMoonBoardClimb(any(), any(), MoonBoardLedMode.BELOW, shows = any()) }
    }

    @Test
    fun `assigning a Quantum layer changes only the local rack`() =
        runTest(UnconfinedTestDispatcher()) {
            val climb = moonClimb.copy(
                uuid = "11111111-2222-3333-4444-555555555555",
                name = "Local preview",
                boardBrand = BoardBrand.QUANTUM.wireValue,
                layoutId = 9101,
            )
            val holds = listOf(BoardHold(10, 1), BoardHold(20, 2), BoardHold(30, 3))
            val detailState = MutableStateFlow(ClimbDetailState(
                climb = climb,
                holds = holds,
                angle = 40,
                ble = BoardSendState(connectionState = ConnectionState.CONNECTED),
                selectedBoardLayerSlot = 2,
                selectedBoardLayerColor = BoardLayerManager.LAYER_COLORS[2],
            ))
            val layerState = MutableStateFlow(BoardLayerState())
            val layerManager = mockk<BoardLayerManager>(relaxed = true) {
                every { state } returns layerState
                every { layerForClimb(climb.uuid) } returns null
                every { identityForSlot(2) } returns "99999999-8888-7777-6666-555555555555"
                every { assignPreviewIfCurrent(any(), null) } answers {
                    layerState.value = BoardLayerState(
                        brand = BoardBrand.QUANTUM,
                        layers = listOf(firstArg()),
                    )
                    true
                }
            }
            val repository = mockk<BoardRepository>(relaxed = true) {
                every { getQuantumExternalRouteUuid(climb.uuid) } returns climb.uuid
            }
            val ble = mockk<BoardBleConnection>(relaxed = true)
            val queue = mockk<SessionQueueManager>(relaxed = true) {
                every { state } returns MutableStateFlow(SessionQueueState())
            }
            val controller = BoardSendController(
                scope = this,
                state = detailState,
                boardRepository = repository,
                personalBoardRepo = mockk(relaxed = true),
                bleConnection = ble,
                userPreferences = mockk(relaxed = true),
                climbAdvertiser = mockk(relaxed = true),
                sessionQueueManager = queue,
                isSharingEnabled = { false },
                boardLayerManager = layerManager,
                ioDispatcher = UnconfinedTestDispatcher(testScheduler),
            )

            controller.assignCurrentToBoardLayer()
            advanceUntilIdle()

            val preview = layerState.value.layers.single()
            assertEquals(2, preview.slot)
            assertEquals(BoardLayerManager.LAYER_COLORS[2], preview.color)
            assertEquals(com.cruxcoach.android.ble.BoardLayerStatus.PREVIEW, preview.status)
            coVerify(exactly = 0) { ble.sendClimb(any(), any(), any(), any(), any(), any()) }
        }

    @Test
    fun `Quantum assignment cannot overwrite a plan replaced during route lookup`() =
        runTest(UnconfinedTestDispatcher()) {
            val climb = moonClimb.copy(
                uuid = "11111111-2222-3333-4444-555555555555",
                name = "Delayed preview",
                boardBrand = BoardBrand.QUANTUM.wireValue,
                layoutId = 9101,
            )
            val original = BoardClimbLayer(
                slot = 2,
                climbUuid = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee",
                routeUuid = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee",
                climbName = "Original plan",
                angle = 40,
                userUuid = "99999999-8888-4777-8666-555555555555",
                color = BoardLayerManager.LAYER_COLORS[2],
                holds = listOf(BoardHold(1, 12)),
                status = com.cruxcoach.android.ble.BoardLayerStatus.PREVIEW,
            )
            val replacement = original.copy(
                climbUuid = "bbbbbbbb-cccc-4ddd-8eee-ffffffffffff",
                routeUuid = "bbbbbbbb-cccc-4ddd-8eee-ffffffffffff",
                climbName = "Newer plan",
                planToken = "replacement-token",
            )
            val layerState = MutableStateFlow(BoardLayerState(
                brand = BoardBrand.QUANTUM,
                layers = listOf(original),
            ))
            val layers = mockk<BoardLayerManager>(relaxed = true) {
                every { state } returns layerState
                every { layerForClimb(climb.uuid) } returns null
                every { identityForSlot(2) } returns original.userUuid
                every { assignPreviewIfCurrent(any(), original.planKey()) } answers {
                    layerState.value.layers.single().planKey() == secondArg<BoardLayerPlanKey>()
                }
            }
            val repository = mockk<BoardRepository>(relaxed = true) {
                every { getQuantumExternalRouteUuid(climb.uuid) } answers {
                    // Simulates another detail/playlist surface replacing the
                    // slot while buildQuantumLayer is suspended on disk work.
                    layerState.value = layerState.value.copy(layers = listOf(replacement))
                    climb.uuid
                }
            }
            val detailState = MutableStateFlow(ClimbDetailState(
                climb = climb,
                holds = listOf(BoardHold(10, 12), BoardHold(20, 14)),
                angle = 40,
                ble = BoardSendState(connectionState = ConnectionState.CONNECTED),
                selectedBoardLayerSlot = 2,
                selectedBoardLayerColor = BoardLayerManager.LAYER_COLORS[2],
            ))
            val queue = mockk<SessionQueueManager>(relaxed = true) {
                every { state } returns MutableStateFlow(SessionQueueState())
            }
            val controller = BoardSendController(
                scope = this,
                state = detailState,
                boardRepository = repository,
                personalBoardRepo = mockk(relaxed = true),
                bleConnection = mockk(relaxed = true),
                userPreferences = mockk(relaxed = true),
                climbAdvertiser = mockk(relaxed = true),
                sessionQueueManager = queue,
                isSharingEnabled = { false },
                boardLayerManager = layers,
                ioDispatcher = UnconfinedTestDispatcher(testScheduler),
            )

            controller.assignCurrentToBoardLayer()
            advanceUntilIdle()

            assertEquals(replacement.planKey(), layerState.value.layers.single().planKey())
            assertEquals(R.string.board_layer_error_state_unavailable, detailState.value.ble.error)
            verify(exactly = 1) {
                layers.assignPreviewIfCurrent(any(), original.planKey())
            }
        }

    @Test
    fun `explicit target never silently moves a climb already assigned to another identity`() =
        runTest(UnconfinedTestDispatcher()) {
            val climb = moonClimb.copy(
                uuid = "11111111-2222-3333-4444-555555555555",
                boardBrand = BoardBrand.QUANTUM.wireValue,
                layoutId = 9101,
            )
            val existing = BoardClimbLayer(
                slot = 0,
                climbUuid = climb.uuid,
                routeUuid = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee",
                climbName = climb.name,
                angle = 40,
                userUuid = "10000000-0000-4000-8000-000000000000",
                color = BoardLayerManager.LAYER_COLORS[0],
                holds = listOf(BoardHold(10, 1)),
                status = com.cruxcoach.android.ble.BoardLayerStatus.CONFIRMED,
                confirmedRouteUuid = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee",
                confirmedColor = BoardLayerManager.LAYER_COLORS[0],
            )
            val detailState = MutableStateFlow(
                ClimbDetailState(
                    climb = climb,
                    holds = existing.holds,
                    selectedBoardLayerSlot = 2,
                    selectedBoardLayerColor = BoardLayerManager.LAYER_COLORS[2],
                    ble = BoardSendState(connectionState = ConnectionState.CONNECTED),
                ),
            )
            val layers = mockk<BoardLayerManager>(relaxed = true) {
                every { state } returns MutableStateFlow(
                    BoardLayerState(brand = BoardBrand.QUANTUM, layers = listOf(existing)),
                )
                every { layerForClimb(climb.uuid) } returns existing
            }
            val ble = mockk<BoardBleConnection>(relaxed = true)
            val queue = mockk<SessionQueueManager>(relaxed = true) {
                every { state } returns MutableStateFlow(SessionQueueState())
            }
            val controller = BoardSendController(
                scope = this,
                state = detailState,
                boardRepository = mockk(relaxed = true),
                personalBoardRepo = mockk(relaxed = true),
                bleConnection = ble,
                userPreferences = mockk(relaxed = true),
                climbAdvertiser = mockk(relaxed = true),
                sessionQueueManager = queue,
                isSharingEnabled = { false },
                boardLayerManager = layers,
                ioDispatcher = UnconfinedTestDispatcher(testScheduler),
            )

            controller.assignCurrentToBoardLayer()
            advanceUntilIdle()

            assertEquals(
                R.string.quantum_layer_already_assigned_error,
                detailState.value.ble.error,
            )
            verify(exactly = 0) { layers.assignPreviewIfCurrent(any(), any()) }

            detailState.update { it.copy(ble = it.ble.copy(error = null)) }
            controller.sendToBoard()
            advanceUntilIdle()

            assertEquals(
                R.string.quantum_layer_already_assigned_error,
                detailState.value.ble.error,
            )
            coVerify(exactly = 0) {
                ble.sendClimb(any(), any(), any(), any(), any(), any(), any(), any(), quantumHoldTypes = any())
            }
        }

    @Test
    fun `explicit Quantum send allocates independent identity color and confirms layer`() =
        runTest(UnconfinedTestDispatcher()) {
            val climb = moonClimb.copy(
                uuid = "11111111-2222-3333-4444-555555555555",
                name = "Quantum test",
                boardBrand = BoardBrand.QUANTUM.wireValue,
                layoutId = 9101,
                frames = "p10r1p20r2p30r3",
            )
            val holds = listOf(BoardHold(10, 1), BoardHold(20, 2), BoardHold(30, 3))
            val state = MutableStateFlow(ClimbDetailState(
                isLoading = false,
                climb = climb,
                holds = holds,
                angle = 40,
                ble = BoardSendState(connectionState = ConnectionState.CONNECTED),
                selectedBoardLayerSlot = 1,
                selectedBoardLayerColor = BoardLayerManager.LAYER_COLORS[1],
            ))
            val routeId = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"
            val userId = "99999999-8888-7777-6666-555555555555"
            val expectedBoard = BoardLayerBoardIdentity("quantum:serial:ser-1", 9201)
            val repository = mockk<BoardRepository>(relaxed = true) {
                every { getPlacementLedMap(9201, BoardBrand.QUANTUM.wireValue) } returns
                    mapOf(10 to 100, 20 to 200, 30 to 300)
                every { getRoleColorMapForBrand(BoardBrand.QUANTUM.wireValue) } returns emptyMap()
                every { getQuantumExternalRouteUuid(climb.uuid) } returns routeId
            }
            val ble = mockk<BoardBleConnection>(relaxed = true) {
                // Brand guard is covered independently; null means an older
                // descriptor without an inferred family and lets this test
                // focus on the Quantum layer payload.
                every { connectedBoardBrand } returns MutableStateFlow(null)
                every { connectionState } returns MutableStateFlow(ConnectionState.CONNECTED)
                every { quantumControllerState } returns MutableStateFlow(
                    QuantumControllerState(authoritative = true, authoritativeRevision = 1),
                )
                // The rack is staged for the board on the link — the ordinary
                // case. Sending a rack staged for a different board is its own
                // test in BoardLayerBoardBindingTest.
                every { connectedBoardDescriptor } returns MutableStateFlow(
                    DiscoveredBoard(
                        displayName = "Quantum", serial = "SER-1", apiLevel = 3,
                        address = "AA:BB:CC:DD:EE:FF", rssi = -40,
                        boardBrand = BoardBrand.QUANTUM,
                    )
                )
                every { connectedQuantumModel } returns MutableStateFlow(QuantumBoardModel.XL)
                coEvery {
                    sendClimb(
                        holds, any(), any(), routeId, userId,
                        BoardLayerManager.LAYER_COLORS[1], any(), expectedBoard,
                        BoardBrand.QUANTUM, quantumHoldTypes = any(),
                    )
                } returns true
                coEvery { refreshQuantumState() } returns true
            }
            val preferences = mockk<UserPreferences>(relaxed = true) {
                every { boardBrand } returns flowOf(BoardBrand.QUANTUM.wireValue)
                every { boardProductSizeId } returns flowOf(9201)
            }
            val queue = mockk<SessionQueueManager>(relaxed = true)
            every { queue.state } returns MutableStateFlow(SessionQueueState())
            val layerManager = mockk<BoardLayerManager>(relaxed = true)
            val layerState = MutableStateFlow(BoardLayerState())
            every { layerManager.state } returns layerState
            with(layerManager) {
                every { isBoundTo(any()) } returns true
                every { layerForClimb(climb.uuid) } returns null
                every { nextAvailableSlot(BoardBrand.QUANTUM, 1) } returns 1
                every { identityForSlot(1) } returns userId
                every { defaultColor(1) } returns BoardLayerManager.LAYER_COLORS[1]
                every { hasControllerCapacityFor(1, any()) } returns true
                every { beginProjection(any<BoardLayerPlanKey>()) } returns true
                every { assignPreviewIfCurrent(any(), null) } answers {
                    layerState.value = BoardLayerState(
                        brand = BoardBrand.QUANTUM,
                        board = expectedBoard,
                        layers = listOf(firstArg()),
                    )
                    true
                }
            }
            val controller = BoardSendController(
                scope = this,
                state = state,
                boardRepository = repository,
                personalBoardRepo = mockk(relaxed = true),
                bleConnection = ble,
                userPreferences = preferences,
                climbAdvertiser = mockk(relaxed = true),
                sessionQueueManager = queue,
                isSharingEnabled = { false },
                boardLayerManager = layerManager,
                ioDispatcher = UnconfinedTestDispatcher(testScheduler),
            )

            controller.sendToBoard()
            advanceUntilIdle()

            assertTrue(state.value.nearby.debugInfo, state.value.ble.success)
            // One lamp on an otherwise empty rack asks for start/finish hold types.
            coVerify(exactly = 1) {
                ble.sendClimb(
                    holds,
                    any(),
                    any(),
                    routeId,
                    userId,
                    BoardLayerManager.LAYER_COLORS[1],
                    any(),
                    expectedBoard,
                    BoardBrand.QUANTUM,
                    quantumHoldTypes = true,
                )
            }
            coVerify(exactly = 2) { ble.refreshQuantumState() }
            verify(exactly = 1) {
                layerManager.assignPreviewIfCurrent(
                    match<BoardClimbLayer> {
                        it.slot == 1 && it.userUuid == userId && it.routeUuid == routeId &&
                            it.color == BoardLayerManager.LAYER_COLORS[1]
                    },
                    null,
                )
                layerManager.beginProjection(match<BoardLayerPlanKey> { it.slot == 1 })
                layerManager.confirmProjection(match<BoardLayerPlanKey> { it.slot == 1 }, any(), any())
            }
        }

    private val paintUser = "12121212-3434-5656-7878-909090909090"
    private val paintRoute = "abababab-cdcd-efef-0101-232323232323"
    private val paintClimbRoute = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"
    private val paintClimbUser = "99999999-8888-7777-6666-555555555555"
    private val paintBoard = BoardLayerBoardIdentity("quantum:serial:ser-1", 9201)
    private val paintClimbHolds = listOf(BoardHold(10, 1), BoardHold(20, 2), BoardHold(30, 3))

    private class PaintPictureClimb(
        val controller: BoardSendController,
        val state: MutableStateFlow<ClimbDetailState>,
        val ble: BoardBleConnection,
        val layers: BoardLayerManager,
    )

    /** A Quantum climb is lit while this phone's PaintBox picture is on the board.
     *  [foreign] is a climber already on the board when the climb is checked. */
    private fun kotlinx.coroutines.test.TestScope.paintPictureClimb(
        foreign: ExternalBoardLayer? = null,
        ledMap: Map<Int, Int> = mapOf(10 to 100, 20 to 200, 30 to 300),
    ): PaintPictureClimb {
        val climb = moonClimb.copy(
            uuid = "11111111-2222-3333-4444-555555555555",
            name = "Quantum test",
            boardBrand = BoardBrand.QUANTUM.wireValue,
            layoutId = 9101,
            frames = "p10r1p20r2p30r3",
        )
        val state = MutableStateFlow(ClimbDetailState(
            isLoading = false,
            climb = climb,
            holds = paintClimbHolds,
            angle = 40,
            ble = BoardSendState(connectionState = ConnectionState.CONNECTED),
            selectedBoardLayerSlot = 1,
            selectedBoardLayerColor = BoardLayerManager.LAYER_COLORS[1],
        ))
        val controllerState = MutableStateFlow(QuantumControllerState(
            players = listOf(QuantumActivePlayer(paintRoute, paintUser, 30, 0x00ff00)),
            authoritative = true, authoritativeRevision = 1,
        ))
        val repository = mockk<BoardRepository>(relaxed = true) {
            every { getPlacementLedMap(9201, BoardBrand.QUANTUM.wireValue) } returns ledMap
            every { getRoleColorMapForBrand(BoardBrand.QUANTUM.wireValue) } returns emptyMap()
            every { getQuantumExternalRouteUuid(climb.uuid) } returns paintClimbRoute
        }
        val ble = mockk<BoardBleConnection>(relaxed = true) {
            // Brand guard is covered independently; null means an older
            // descriptor without an inferred family and lets this test
            // focus on the Quantum layer payload.
            every { connectedBoardBrand } returns MutableStateFlow(null)
            every { connectionState } returns MutableStateFlow(ConnectionState.CONNECTED)
            every { quantumControllerState } returns controllerState
            coEvery { removeQuantumLayer(paintUser, paintBoard) } coAnswers {
                controllerState.value = QuantumControllerState(authoritative = true, authoritativeRevision = 2)
                true
            }
            // The rack is staged for the board on the link — the ordinary
            // case. Sending a rack staged for a different board is its own
            // test in BoardLayerBoardBindingTest.
            every { connectedBoardDescriptor } returns MutableStateFlow(
                DiscoveredBoard(
                    displayName = "Quantum", serial = "SER-1", apiLevel = 3,
                    address = "AA:BB:CC:DD:EE:FF", rssi = -40,
                    boardBrand = BoardBrand.QUANTUM,
                )
            )
            every { connectedQuantumModel } returns MutableStateFlow(QuantumBoardModel.XL)
            coEvery {
                sendClimb(
                    paintClimbHolds, any(), any(), paintClimbRoute, paintClimbUser,
                    BoardLayerManager.LAYER_COLORS[1], any(), paintBoard,
                    BoardBrand.QUANTUM, quantumHoldTypes = any(),
                )
            } returns true
            coEvery { refreshQuantumState() } returns true
        }
        val preferences = mockk<UserPreferences>(relaxed = true) {
            every { boardBrand } returns flowOf(BoardBrand.QUANTUM.wireValue)
            every { boardProductSizeId } returns flowOf(9201)
        }
        val queue = mockk<SessionQueueManager>(relaxed = true)
        every { queue.state } returns MutableStateFlow(SessionQueueState())
        val layerManager = mockk<BoardLayerManager>(relaxed = true)
        val layerState = MutableStateFlow(BoardLayerState())
        every { layerManager.state } returns layerState
        with(layerManager) {
            every { isBoundTo(any()) } returns true
            every { layerForClimb(climb.uuid) } returns null
            every { nextAvailableSlot(BoardBrand.QUANTUM, 1) } returns 1
            every { identityForSlot(1) } returns paintClimbUser
            every { defaultColor(1) } returns BoardLayerManager.LAYER_COLORS[1]
            every { hasControllerCapacityFor(1, any()) } returns true
            every { ownsPaintIdentity(paintUser) } returns true
            every { beginProjection(any<BoardLayerPlanKey>()) } returns true
            every { assignPreviewIfCurrent(any(), null) } answers {
                layerState.value = BoardLayerState(
                    brand = BoardBrand.QUANTUM,
                    board = paintBoard,
                    layers = listOf(firstArg()),
                    externalLayers = listOfNotNull(foreign),
                )
                true
            }
        }
        val controller = BoardSendController(
            scope = this,
            state = state,
            boardRepository = repository,
            personalBoardRepo = mockk(relaxed = true),
            bleConnection = ble,
            userPreferences = preferences,
            climbAdvertiser = mockk(relaxed = true),
            sessionQueueManager = queue,
            isSharingEnabled = { false },
            boardLayerManager = layerManager,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        )
        return PaintPictureClimb(controller, state, ble, layerManager)
    }

    @Test
    fun `a Quantum climb first turns off this phone's PaintBox picture`() =
        runTest(UnconfinedTestDispatcher()) {
            val run = paintPictureClimb()
            val ble = run.ble

            run.controller.sendToBoard()
            advanceUntilIdle()

            assertTrue(run.state.value.nearby.debugInfo, run.state.value.ble.success)
            coVerify(exactly = 1) {
                ble.sendClimb(
                    paintClimbHolds,
                    any(),
                    any(),
                    paintClimbRoute,
                    paintClimbUser,
                    BoardLayerManager.LAYER_COLORS[1],
                    any(),
                    paintBoard,
                    BoardBrand.QUANTUM,
                    quantumHoldTypes = any(),
                )
            }
            coVerifyOrder {
                ble.removeQuantumLayer(paintUser, paintBoard)
                ble.sendClimb(paintClimbHolds, any(), any(), paintClimbRoute, paintClimbUser, BoardLayerManager.LAYER_COLORS[1], any(), paintBoard, BoardBrand.QUANTUM, quantumHoldTypes = any())
            }
            // Read again after the picture is gone, before the climb's own write.
            coVerify(exactly = 3) { ble.refreshQuantumState() }
            verify(exactly = 1) {
                run.layers.assignPreviewIfCurrent(
                    match<BoardClimbLayer> {
                        it.slot == 1 && it.userUuid == paintClimbUser && it.routeUuid == paintClimbRoute &&
                            it.color == BoardLayerManager.LAYER_COLORS[1]
                    },
                    null,
                )
                run.layers.beginProjection(match<BoardLayerPlanKey> { it.slot == 1 })
                run.layers.confirmProjection(match<BoardLayerPlanKey> { it.slot == 1 }, any(), any())
            }
        }

    @Test
    fun `a Quantum climb the checks refuse leaves the PaintBox picture on`() =
        runTest(UnconfinedTestDispatcher()) {
            // Another climber already lights hold 10, which the climb needs too.
            val run = paintPictureClimb(foreign = ExternalBoardLayer(
                routeUuid = "cccccccc-cccc-cccc-cccc-cccccccccccc",
                userUuid = "dddddddd-dddd-dddd-dddd-dddddddddddd",
                color = 0xffff0000.toInt(),
                remainingSeconds = 30,
                holds = listOf(BoardHold(10, 1)),
            ))

            run.controller.sendToBoard()
            advanceUntilIdle()

            assertFalse(run.state.value.ble.success)
            assertTrue(run.state.value.ble.error != null)
            coVerify(exactly = 0) { run.ble.removeQuantumLayer(any(), any()) }
            coVerify(exactly = 0) {
                run.ble.sendClimb(any(), any(), any(), any(), any(), any(), any(), any(), any(), quantumHoldTypes = any())
            }
        }

    @Test
    fun `a Quantum climb without LED data leaves the PaintBox picture on`() =
        runTest(UnconfinedTestDispatcher()) {
            val run = paintPictureClimb(ledMap = mapOf(10 to 100, 20 to 200))

            run.controller.sendToBoard()
            advanceUntilIdle()

            assertFalse(run.state.value.ble.success)
            coVerify(exactly = 0) { run.ble.removeQuantumLayer(any(), any()) }
            coVerify(exactly = 0) {
                run.ble.sendClimb(any(), any(), any(), any(), any(), any(), any(), any(), any(), quantumHoldTypes = any())
            }
        }

    @Test
    fun `Quantum encoder exception cannot strand a sending layer or spinner`() =
        runTest(UnconfinedTestDispatcher()) {
            val climb = moonClimb.copy(
                uuid = "11111111-2222-3333-4444-555555555555",
                boardBrand = BoardBrand.QUANTUM.wireValue,
                layoutId = 9101,
            )
            val holds = listOf(BoardHold(10, 1))
            val expectedBoard = BoardLayerBoardIdentity("quantum:serial:ser-1", 9201)
            val layer = BoardClimbLayer(
                slot = 0,
                climbUuid = climb.uuid,
                routeUuid = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee",
                climbName = climb.name,
                angle = 40,
                userUuid = "10000000-0000-4000-8000-000000000000",
                color = BoardLayerManager.LAYER_COLORS[0],
                holds = holds,
                status = com.cruxcoach.android.ble.BoardLayerStatus.PREVIEW,
            )
            val detailState = MutableStateFlow(
                ClimbDetailState(
                    climb = climb,
                    holds = holds,
                    ble = BoardSendState(connectionState = ConnectionState.CONNECTED),
                ),
            )
            val layerState = MutableStateFlow(
                BoardLayerState(
                    brand = BoardBrand.QUANTUM,
                    board = expectedBoard,
                    layers = listOf(layer),
                ),
            )
            val layers = mockk<BoardLayerManager>(relaxed = true) {
                every { state } returns layerState
                every { isBoundTo(expectedBoard) } returns true
                every { hasControllerCapacityFor(0, any()) } returns true
                every { beginProjection(any<BoardLayerPlanKey>()) } answers {
                    layerState.update { current ->
                        current.copy(
                            layers = current.layers.map {
                                it.copy(status = com.cruxcoach.android.ble.BoardLayerStatus.SENDING)
                            },
                        )
                    }
                    true
                }
                every { failProjection(any<BoardLayerPlanKey>()) } answers {
                    layerState.update { current ->
                        current.copy(
                            layers = current.layers.map {
                                it.copy(status = com.cruxcoach.android.ble.BoardLayerStatus.FAILED)
                            },
                        )
                    }
                    true
                }
            }
            val repository = mockk<BoardRepository>(relaxed = true) {
                every { getPlacementLedMap(9201, BoardBrand.QUANTUM.wireValue) } returns
                    mapOf(10 to 100)
            }
            val ble = mockk<BoardBleConnection>(relaxed = true) {
                every { connectedBoardBrand } returns MutableStateFlow(BoardBrand.QUANTUM)
                every { connectionState } returns MutableStateFlow(ConnectionState.CONNECTED)
                every { quantumControllerState } returns MutableStateFlow(
                    QuantumControllerState(authoritative = true, authoritativeRevision = 1),
                )
                every { connectedBoardDescriptor } returns MutableStateFlow(
                    DiscoveredBoard(
                        displayName = "Quantum",
                        serial = "SER-1",
                        apiLevel = 3,
                        address = "AA:BB:CC:DD:EE:FF",
                        rssi = -40,
                        boardBrand = BoardBrand.QUANTUM,
                    ),
                )
                every { connectedQuantumModel } returns MutableStateFlow(QuantumBoardModel.XL)
                coEvery { refreshQuantumState() } returns true
                coEvery {
                    sendClimb(any(), any(), any(), any(), any(), any(), any(), any(), BoardBrand.QUANTUM, quantumHoldTypes = any())
                } throws IllegalStateException("encoder failed")
            }
            val preferences = mockk<UserPreferences>(relaxed = true) {
                every { boardBrand } returns flowOf(BoardBrand.QUANTUM.wireValue)
                every { boardProductSizeId } returns flowOf(9201)
            }
            val queue = mockk<SessionQueueManager>(relaxed = true) {
                every { state } returns MutableStateFlow(SessionQueueState())
            }
            val controller = BoardSendController(
                scope = this,
                state = detailState,
                boardRepository = repository,
                personalBoardRepo = mockk(relaxed = true),
                bleConnection = ble,
                userPreferences = preferences,
                climbAdvertiser = mockk(relaxed = true),
                sessionQueueManager = queue,
                isSharingEnabled = { false },
                boardLayerManager = layers,
                ioDispatcher = UnconfinedTestDispatcher(testScheduler),
            )

            controller.sendBoardLayer(0)
            advanceUntilIdle()

            assertFalse(detailState.value.ble.isSending)
            assertEquals(R.string.board_send_error_generic, detailState.value.ble.error)
            assertEquals(
                com.cruxcoach.android.ble.BoardLayerStatus.FAILED,
                layerState.value.layers.single().status,
            )
        }

    @Test
    fun `Quantum removal hydration exception always lowers the spinner`() =
        runTest(UnconfinedTestDispatcher()) {
            val climb = moonClimb.copy(
                uuid = "11111111-2222-3333-4444-555555555555",
                boardBrand = BoardBrand.QUANTUM.wireValue,
                layoutId = 9101,
            )
            val expectedBoard = BoardLayerBoardIdentity("quantum:serial:ser-1", 9201)
            val confirmed = BoardClimbLayer(
                slot = 0,
                climbUuid = climb.uuid,
                routeUuid = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee",
                climbName = climb.name,
                angle = 40,
                userUuid = "10000000-0000-4000-8000-000000000000",
                color = BoardLayerManager.LAYER_COLORS[0],
                holds = listOf(BoardHold(10, 1)),
                status = com.cruxcoach.android.ble.BoardLayerStatus.CONFIRMED,
                confirmedRouteUuid = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee",
                confirmedColor = BoardLayerManager.LAYER_COLORS[0],
                confirmedHolds = listOf(BoardHold(10, 1)),
            )
            val detailState = MutableStateFlow(
                ClimbDetailState(
                    climb = climb,
                    holds = confirmed.holds,
                    ble = BoardSendState(connectionState = ConnectionState.CONNECTED),
                ),
            )
            val layerState = MutableStateFlow(
                BoardLayerState(
                    brand = BoardBrand.QUANTUM,
                    board = expectedBoard,
                    layers = listOf(confirmed),
                ),
            )
            val layers = mockk<BoardLayerManager>(relaxed = true) {
                every { state } returns layerState
                every { isBoundTo(expectedBoard) } returns true
                every { failProjection(any<BoardLayerPlanKey>()) } answers {
                    layerState.update { current ->
                        current.copy(
                            layers = current.layers.map {
                                it.copy(status = com.cruxcoach.android.ble.BoardLayerStatus.FAILED)
                            },
                        )
                    }
                    true
                }
            }
            val repository = mockk<BoardRepository>(relaxed = true) {
                every { getPlacementLedMap(9201, BoardBrand.QUANTUM.wireValue) } throws
                    IllegalStateException("catalogue failed")
            }
            val ble = mockk<BoardBleConnection>(relaxed = true) {
                every { connectedBoardBrand } returns MutableStateFlow(BoardBrand.QUANTUM)
                every { connectionState } returns MutableStateFlow(ConnectionState.CONNECTED)
                every { quantumControllerState } returns MutableStateFlow(
                    QuantumControllerState(authoritative = true, authoritativeRevision = 1),
                )
                every { connectedBoardDescriptor } returns MutableStateFlow(
                    DiscoveredBoard(
                        displayName = "Quantum",
                        serial = "SER-1",
                        apiLevel = 3,
                        address = "AA:BB:CC:DD:EE:FF",
                        rssi = -40,
                        boardBrand = BoardBrand.QUANTUM,
                    ),
                )
                every { connectedQuantumModel } returns MutableStateFlow(QuantumBoardModel.XL)
                coEvery { refreshQuantumState() } returns true
            }
            val preferences = mockk<UserPreferences>(relaxed = true) {
                every { boardBrand } returns flowOf(BoardBrand.QUANTUM.wireValue)
                every { boardProductSizeId } returns flowOf(9201)
            }
            val queue = mockk<SessionQueueManager>(relaxed = true) {
                every { state } returns MutableStateFlow(SessionQueueState())
            }
            val controller = BoardSendController(
                scope = this,
                state = detailState,
                boardRepository = repository,
                personalBoardRepo = mockk(relaxed = true),
                bleConnection = ble,
                userPreferences = preferences,
                climbAdvertiser = mockk(relaxed = true),
                sessionQueueManager = queue,
                isSharingEnabled = { false },
                boardLayerManager = layers,
                ioDispatcher = UnconfinedTestDispatcher(testScheduler),
            )

            controller.removeBoardLayer(0)
            advanceUntilIdle()

            assertFalse(detailState.value.ble.isSending)
            assertEquals(R.string.board_send_error_generic, detailState.value.ble.error)
            coVerify(exactly = 0) {
                ble.removeQuantumLayer(any(), any())
            }
        }

    @Test fun `only a private local playlist permits detail layer management`() {
        assertTrue(localQuantumLayerManagementAllowed(SessionQueueState()))
        assertTrue(localQuantumLayerManagementAllowed(SessionQueueState(
            role = SessionRole.HOST,
            isPlaylist = true,
            visibility = SessionVisibility.LOCAL_ONLY,
            visibilityRequested = SessionVisibility.LOCAL_ONLY,
        )))
        assertFalse(localQuantumLayerManagementAllowed(SessionQueueState(
            role = SessionRole.HOST,
            isPlaylist = true,
            visibility = SessionVisibility.LOCAL_ONLY,
            visibilityRequested = SessionVisibility.JOINABLE,
        )))
        assertFalse(localQuantumLayerManagementAllowed(SessionQueueState(
            role = SessionRole.PARTICIPANT,
            isPlaylist = true,
        )))
        assertFalse(localQuantumLayerManagementAllowed(SessionQueueState(isConnecting = true)))
    }

    @Test fun `only a private local host playlist permits explicit detail light`() {
        assertTrue(privatePlaylistDetailLightAllowed(SessionQueueState(
            role = SessionRole.HOST,
            isPlaylist = true,
            visibility = SessionVisibility.LOCAL_ONLY,
            visibilityRequested = SessionVisibility.LOCAL_ONLY,
        )))
        assertFalse(privatePlaylistDetailLightAllowed(SessionQueueState(
            role = SessionRole.HOST,
            isPlaylist = true,
            visibility = SessionVisibility.LOCAL_ONLY,
            visibilityRequested = SessionVisibility.JOINABLE,
        )))
        assertFalse(privatePlaylistDetailLightAllowed(SessionQueueState(
            role = SessionRole.PARTICIPANT,
            isPlaylist = true,
        )))
        assertFalse(privatePlaylistDetailLightAllowed(SessionQueueState(
            role = SessionRole.HOST,
            isPlaylist = false,
        )))
        assertFalse(privatePlaylistDetailLightAllowed(SessionQueueState(
            role = SessionRole.HOST,
            isPlaylist = true,
            isConnecting = true,
        )))
    }

    @Test fun `automatic Quantum send fails closed for unknown foreign holds`() =
        runTest(UnconfinedTestDispatcher()) {
        // Encodes the 0.2.6 rule "an unknown route blocks"; skipped while the colour model has it off.
        org.junit.Assume.assumeTrue(com.cruxcoach.android.ble.BoardLayerConflictPolicy.UNKNOWN_OTHER_ROUTE_BLOCKS)
            val climb = moonClimb.copy(
                uuid = "11111111-2222-3333-4444-555555555555",
                boardBrand = BoardBrand.QUANTUM.wireValue,
                layoutId = 9101,
            )
            val detailState = MutableStateFlow(ClimbDetailState(
                climb = climb,
                holds = listOf(BoardHold(10, 1)),
                ble = BoardSendState(connectionState = ConnectionState.CONNECTED),
            ))
            val layerState = MutableStateFlow(BoardLayerState(
                brand = BoardBrand.QUANTUM,
                externalLayers = listOf(ExternalBoardLayer(
                    routeUuid = "unknown-route",
                    userUuid = "foreign-user",
                    color = BoardLayerManager.LAYER_COLORS[0],
                    remainingSeconds = 10,
                    holds = null,
                )),
            ))
            val layers = mockk<BoardLayerManager>(relaxed = true) {
                every { state } returns layerState
                every { layerForClimb(climb.uuid) } returns null
            }
            val queue = mockk<SessionQueueManager>(relaxed = true) {
                every { state } returns MutableStateFlow(SessionQueueState())
            }
            val controller = BoardSendController(
                scope = this,
                state = detailState,
                boardRepository = mockk(relaxed = true),
                personalBoardRepo = mockk(relaxed = true),
                bleConnection = mockk(relaxed = true),
                userPreferences = mockk(relaxed = true),
                climbAdvertiser = mockk(relaxed = true),
                sessionQueueManager = queue,
                isSharingEnabled = { false },
                boardLayerManager = layers,
                ioDispatcher = UnconfinedTestDispatcher(testScheduler),
            )

            controller.sendToBoard(automaticLayer = true)
            advanceUntilIdle()

            assertEquals(R.string.board_layer_error_external_unknown, detailState.value.ble.error)
            verify(exactly = 0) { layers.assignPreviewIfCurrent(any(), any()) }
        }
    /**
     * Review 2, finding 1. The pass-2 fence identified a variant by climb and
     * angle, and a mirror flip changes neither — so an unmirrored send came
     * back and reported the mirrored view as lit. The fence now identifies a
     * variant by the holds that actually go to the wall, which is what mirror,
     * frame stepping and anything else that swaps the hold set all change.
     */
    @Test
    fun `a mirror flip during the write cannot be reported as a mirrored send`() =
        runTest(UnconfinedTestDispatcher()) {
            val climb = moonClimb.copy(
                uuid = "11111111-2222-3333-4444-555555555555",
                boardBrand = BoardBrand.KILTER.wireValue,
                layoutId = 1,
            )
            val unmirrored = listOf(BoardHold(10, 12))
            val mirrored = listOf(BoardHold(90, 12))
            val detailState = MutableStateFlow(ClimbDetailState(
                isLoading = false,
                climb = climb,
                holds = unmirrored,
                angle = 40,
                isMirrored = false,
                ble = BoardSendState(connectionState = ConnectionState.CONNECTED),
            ))
            val personal = mockk<PersonalBoardRepository>(relaxed = true)
            val repository = mockk<BoardRepository>(relaxed = true) {
                every { getPlacementLedMap(any(), BoardBrand.KILTER.wireValue) } returns
                    mapOf(10 to 100, 90 to 900)
                every { getRoleColorMapForBrand(BoardBrand.KILTER.wireValue) } returns mapOf(12 to 1)
            }
            val ble = mockk<BoardBleConnection>(relaxed = true) {
                every { connectedBoardBrand } returns MutableStateFlow(BoardBrand.KILTER)
                every { connectionState } returns MutableStateFlow(ConnectionState.CONNECTED)
                // The user flips the mirror while the controller is still
                // answering — exactly what toggleMirror() writes, reset included.
                coEvery {
                    sendClimb(any(), any(), any(), any(), any(), any(), any(), any(), BoardBrand.KILTER, any(), shows = any())
                } answers {
                    detailState.update { current ->
                        current.copy(
                            isMirrored = true,
                            holds = mirrored,
                            ble = current.ble.copy(isSending = false, success = false, error = null),
                        )
                    }
                    true
                }
            }
            val preferences = mockk<UserPreferences>(relaxed = true) {
                every { boardBrand } returns flowOf(BoardBrand.KILTER.wireValue)
                every { boardProductSizeId } returns flowOf(10)
            }
            val queue = mockk<SessionQueueManager>(relaxed = true)
            every { queue.state } returns MutableStateFlow(SessionQueueState())
            val controller = BoardSendController(
                scope = this,
                state = detailState,
                boardRepository = repository,
                personalBoardRepo = personal,
                bleConnection = ble,
                userPreferences = preferences,
                climbAdvertiser = mockk(relaxed = true),
                sessionQueueManager = queue,
                isSharingEnabled = { false },
                boardLayerManager = mockk(relaxed = true),
                ioDispatcher = UnconfinedTestDispatcher(testScheduler),
            )

            controller.sendToBoard()
            advanceUntilIdle()

            assertTrue(detailState.value.isMirrored)
            assertFalse(
                "the unmirrored holds are on the wall; the mirrored view was never sent",
                detailState.value.ble.success,
            )
            assertFalse("and the spinner still has to come down", detailState.value.ble.isSending)
        }

    /**
     * The window cancellation cannot close.
     *
     * A send is a chain of suspensions — preference reads, an LED-map query,
     * the BLE write. Cancelling it stops everything still suspended, but a job
     * already past its last suspension point runs to its next statement, and
     * that statement is the one that says "sent". After an angle change that
     * claim lands on a climb variant whose holds were never on the wall.
     */
    @Test
    fun `a send that finishes after an angle change cannot mark the new angle sent`() =
        runTest(UnconfinedTestDispatcher()) {
            val climb = moonClimb.copy(
                uuid = "11111111-2222-3333-4444-555555555555",
                boardBrand = BoardBrand.KILTER.wireValue,
                layoutId = 1,
            )
            val holds = listOf(BoardHold(10, 12))
            val detailState = MutableStateFlow(ClimbDetailState(
                isLoading = false,
                climb = climb,
                holds = holds,
                angle = 40,
                ble = BoardSendState(connectionState = ConnectionState.CONNECTED),
            ))
            val personal = mockk<PersonalBoardRepository>(relaxed = true)
            val repository = mockk<BoardRepository>(relaxed = true) {
                every { getPlacementLedMap(any(), BoardBrand.KILTER.wireValue) } returns mapOf(10 to 100)
                every { getRoleColorMapForBrand(BoardBrand.KILTER.wireValue) } returns mapOf(12 to 1)
            }
            val ble = mockk<BoardBleConnection>(relaxed = true) {
                every { connectedBoardBrand } returns MutableStateFlow(BoardBrand.KILTER)
                every { connectionState } returns MutableStateFlow(ConnectionState.CONNECTED)
                // The user changes the angle while the controller is still
                // answering: by the time this returns, the screen has moved on.
                coEvery {
                    sendClimb(any(), any(), any(), any(), any(), any(), any(), any(), BoardBrand.KILTER, any(), shows = any())
                } answers {
                    // Exactly what onAngleSelected() writes, including its
                    // reset of the send flags.
                    detailState.update { current ->
                        current.copy(
                            angle = 45,
                            holds = listOf(BoardHold(20, 12)),
                            ble = current.ble.copy(isSending = false, success = false, error = null),
                        )
                    }
                    true
                }
            }
            val preferences = mockk<UserPreferences>(relaxed = true) {
                every { boardBrand } returns flowOf(BoardBrand.KILTER.wireValue)
                every { boardProductSizeId } returns flowOf(10)
            }
            val queue = mockk<SessionQueueManager>(relaxed = true)
            every { queue.state } returns MutableStateFlow(SessionQueueState())
            val controller = BoardSendController(
                scope = this,
                state = detailState,
                boardRepository = repository,
                personalBoardRepo = personal,
                bleConnection = ble,
                userPreferences = preferences,
                climbAdvertiser = mockk(relaxed = true),
                sessionQueueManager = queue,
                isSharingEnabled = { false },
                boardLayerManager = mockk(relaxed = true),
                ioDispatcher = UnconfinedTestDispatcher(testScheduler),
            )

            controller.sendToBoard()
            advanceUntilIdle()

            assertEquals(45, detailState.value.angle)
            assertFalse(
                "40° succeeded, not 45° — the screen must not claim the new angle is lit",
                detailState.value.ble.success,
            )
            assertFalse(detailState.value.ble.isSending)
            coVerify(exactly = 0) { personal.recordClimbHistory(any(), any(), 45L, any(), any(), any(), any(), any()) }
        }

    // --- 0.2.6: one climber, one route ---

    private val wallBoard = BoardLayerBoardIdentity("quantum:serial:ser-1", 9201)
    private val wallClimb = moonClimb.copy(
        uuid = "11111111-2222-3333-4444-555555555555",
        name = "Next climb",
        boardBrand = BoardBrand.QUANTUM.wireValue,
        layoutId = 9101,
        frames = "p10r1p20r2",
    )
    private val wallHolds = listOf(BoardHold(10, 1), BoardHold(20, 2))

    private fun litLayer(slot: Int, hold: Int) = BoardClimbLayer(
        slot = slot,
        climbUuid = "lit-climb-$slot",
        routeUuid = "lit-route-$slot",
        climbName = "Lit $slot",
        angle = 40,
        userUuid = "user-$slot",
        color = BoardLayerManager.LAYER_COLORS[slot],
        holds = listOf(BoardHold(hold, 1)),
        status = com.cruxcoach.android.ble.BoardLayerStatus.CONFIRMED,
        confirmedRouteUuid = "lit-route-$slot",
        confirmedColor = BoardLayerManager.LAYER_COLORS[slot],
        confirmedClimbUuid = "lit-climb-$slot",
        confirmedHolds = listOf(BoardHold(hold, 1)),
    )

    private class WallRun(
        val controller: BoardSendController,
        val state: MutableStateFlow<ClimbDetailState>,
        val ble: BoardBleConnection,
        val layers: BoardLayerManager,
        val layerState: MutableStateFlow<BoardLayerState>,
    )

    /** A connected Quantum board whose rack holds [lit], with [wallClimb] on the page. */
    private fun kotlinx.coroutines.test.TestScope.wallRun(lit: List<BoardClimbLayer>): WallRun {
        val state = MutableStateFlow(ClimbDetailState(
            isLoading = false,
            climb = wallClimb,
            holds = wallHolds,
            angle = 40,
            ble = BoardSendState(connectionState = ConnectionState.CONNECTED),
        ))
        val repository = mockk<BoardRepository>(relaxed = true) {
            every { getPlacementLedMap(9201, BoardBrand.QUANTUM.wireValue) } returns
                mapOf(10 to 100, 20 to 200, 50 to 500, 60 to 600)
            every { getQuantumExternalRouteUuid(wallClimb.uuid) } returns "next-route"
        }
        val ble = mockk<BoardBleConnection>(relaxed = true) {
            every { connectedBoardBrand } returns MutableStateFlow(BoardBrand.QUANTUM)
            every { connectionState } returns MutableStateFlow(ConnectionState.CONNECTED)
            // The controller lists what the rack shows as lit: the send path
            // refuses to write over a roster it does not recognise.
            every { quantumControllerState } returns MutableStateFlow(
                QuantumControllerState(
                    players = lit.map { layer ->
                        QuantumActivePlayer(
                            routeId = requireNotNull(layer.confirmedRouteUuid),
                            userId = layer.userUuid,
                            remainingSeconds = 1_800,
                            color = layer.color,
                        )
                    },
                    authoritative = true,
                    authoritativeRevision = 1,
                ),
            )
            every { connectedBoardDescriptor } returns MutableStateFlow(
                DiscoveredBoard(
                    displayName = "Quantum", serial = "SER-1", apiLevel = 3,
                    address = "AA:BB:CC:DD:EE:FF", rssi = -40,
                    boardBrand = BoardBrand.QUANTUM,
                )
            )
            every { connectedQuantumModel } returns MutableStateFlow(QuantumBoardModel.XL)
            coEvery { refreshQuantumState() } returns true
            coEvery {
                sendClimb(any(), any(), any(), any(), any(), any(), any(), any(), any(), quantumHoldTypes = any())
            } returns true
        }
        val preferences = mockk<UserPreferences>(relaxed = true) {
            every { boardBrand } returns flowOf(BoardBrand.QUANTUM.wireValue)
            every { boardProductSizeId } returns flowOf(9201)
        }
        val queue = mockk<SessionQueueManager>(relaxed = true)
        every { queue.state } returns MutableStateFlow(SessionQueueState())
        val layerState = MutableStateFlow(
            BoardLayerState(
                brand = BoardBrand.QUANTUM,
                board = wallBoard,
                layers = lit,
                quantumSyncStatus = com.cruxcoach.android.ble.QuantumControllerSyncStatus.LIVE,
            ),
        )
        val layers = mockk<BoardLayerManager>(relaxed = true)
        every { layers.state } returns layerState
        with(layers) {
            every { isBoundTo(any()) } returns true
            every { layerForClimb(any()) } answers {
                layerState.value.layers.firstOrNull { it.climbUuid == firstArg<String>() }
            }
            every { identityForSlot(any()) } answers { "user-${firstArg<Int>()}" }
            every { defaultColor(any()) } answers { BoardLayerManager.LAYER_COLORS[firstArg<Int>()] }
            every { hasControllerCapacityFor(any(), any()) } returns true
            every { beginProjection(any<BoardLayerPlanKey>()) } returns true
            every { assignPreviewIfCurrent(any(), any()) } answers {
                val layer = firstArg<BoardClimbLayer>()
                val previous = layerState.value.layers.firstOrNull { it.slot == layer.slot }
                layerState.value = layerState.value.copy(
                    layers = layerState.value.layers.filterNot { it.slot == layer.slot } + layer.copy(
                        confirmedRouteUuid = previous?.confirmedRouteUuid,
                        confirmedColor = previous?.confirmedColor,
                        confirmedClimbUuid = previous?.confirmedClimbUuid,
                        confirmedHolds = previous?.confirmedHolds,
                    ),
                )
                true
            }
            every { removeOwned(any()) } answers {
                val key = firstArg<BoardLayerPlanKey>()
                layerState.value = layerState.value.copy(
                    layers = layerState.value.layers.filterNot { it.planKey() == key },
                )
                true
            }
        }
        val controller = BoardSendController(
            scope = this,
            state = state,
            boardRepository = repository,
            personalBoardRepo = mockk(relaxed = true),
            bleConnection = ble,
            userPreferences = preferences,
            climbAdvertiser = mockk(relaxed = true),
            sessionQueueManager = queue,
            isSharingEnabled = { false },
            boardLayerManager = layers,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        )
        return WallRun(controller, state, ble, layers, layerState)
    }

    @Test
    fun `the lamp replaces this phone's only lit climb instead of adding a second route`() =
        runTest(UnconfinedTestDispatcher()) {
            // Nothing shared with the lit climb: before 0.2.6 this took layer 2.
            val lit = litLayer(slot = 0, hold = 50)
            val run = wallRun(listOf(lit))

            run.controller.sendToBoard(automaticLayer = true, userInitiated = true)
            advanceUntilIdle()

            assertTrue(run.state.value.nearby.debugInfo, run.state.value.ble.success)
            verify(exactly = 1) {
                run.layers.assignPreviewIfCurrent(
                    match<BoardClimbLayer> {
                        it.slot == 0 && it.climbUuid == wallClimb.uuid && it.color == lit.color
                    },
                    lit.planKey(),
                )
            }
            coVerify(exactly = 1) {
                run.ble.sendClimb(
                    wallHolds, any(), any(), "next-route", "user-0", lit.color, any(), wallBoard,
                    BoardBrand.QUANTUM, quantumHoldTypes = any(),
                )
            }
        }

    @Test
    fun `a climb lit as well takes a free layer and leaves the lit route on`() =
        runTest(UnconfinedTestDispatcher()) {
            val lit = litLayer(slot = 0, hold = 50)
            val run = wallRun(listOf(lit))

            run.controller.sendToBoard(automaticLayer = true, userInitiated = true, quantumAdditional = true)
            advanceUntilIdle()

            assertTrue(run.state.value.nearby.debugInfo, run.state.value.ble.success)
            coVerify(exactly = 1) {
                run.ble.sendClimb(
                    wallHolds, any(), any(), "next-route", "user-1", BoardLayerManager.LAYER_COLORS[1], any(),
                    wallBoard, BoardBrand.QUANTUM, quantumHoldTypes = any(),
                )
            }
            assertTrue(run.layerState.value.layers.any { it.slot == 0 && it.climbUuid == lit.climbUuid })
        }

    @Test
    fun `a swipe takes the layer it follows also next to a second layer of this phone`() =
        runTest(UnconfinedTestDispatcher()) {
            // Two own layers: the automatic answer would be the free layer 3.
            val first = litLayer(slot = 0, hold = 50)
            val followed = litLayer(slot = 1, hold = 60)
            val run = wallRun(listOf(first, followed))

            run.controller.sendToBoard(automaticLayer = true, quantumFollowSlot = 1)
            advanceUntilIdle()

            assertTrue(run.state.value.nearby.debugInfo, run.state.value.ble.success)
            coVerify(exactly = 1) {
                run.ble.sendClimb(
                    wallHolds, any(), any(), "next-route", "user-1", followed.color, any(), wallBoard,
                    BoardBrand.QUANTUM, quantumHoldTypes = any(),
                )
            }
            // The other layer is not touched.
            assertTrue(run.layerState.value.layers.any { it.slot == 0 && it.climbUuid == first.climbUuid })
        }

    @Test
    fun `a followed layer that has gone dark is not lit again by the swipe's slot`() =
        runTest(UnconfinedTestDispatcher()) {
            // The route was turned off in between; one other layer is still lit.
            val other = litLayer(slot = 0, hold = 50)
            val run = wallRun(listOf(other))

            run.controller.sendToBoard(automaticLayer = true, quantumFollowSlot = 2)
            advanceUntilIdle()

            coVerify(exactly = 0) {
                run.ble.sendClimb(
                    any(), any(), any(), any(), "user-2", any(), any(), any(), any(), quantumHoldTypes = any(),
                )
            }
        }

    @Test
    fun `turning off this phone's routes removes each own identity and nobody else`() =
        runTest(UnconfinedTestDispatcher()) {
            val first = litLayer(slot = 0, hold = 50)
            val second = litLayer(slot = 2, hold = 60)
            val run = wallRun(listOf(first, second))
            coEvery { run.ble.removeQuantumLayer(any(), wallBoard) } returns true

            run.controller.turnOffOwnLayers()
            advanceUntilIdle()

            coVerify(exactly = 1) { run.ble.removeQuantumLayer("user-0", wallBoard) }
            coVerify(exactly = 1) { run.ble.removeQuantumLayer("user-2", wallBoard) }
            coVerify(exactly = 0) { run.ble.clearQuantumBoardExplicitly(any()) }
            assertTrue(run.layerState.value.layers.isEmpty())
            assertFalse(run.state.value.ble.isSending)
            assertFalse("nothing is lit, so nothing is reported as sent", run.state.value.ble.success)
            assertEquals(null, run.state.value.ble.error)
        }

    @Test
    fun `clearing the wall is the one path to the global turn off and resets the rack`() =
        runTest(UnconfinedTestDispatcher()) {
            val run = wallRun(listOf(litLayer(slot = 0, hold = 50)))
            coEvery { run.ble.clearQuantumBoardExplicitly(wallBoard) } returns true

            run.controller.clearWall()
            advanceUntilIdle()

            coVerify(exactly = 1) { run.ble.clearQuantumBoardExplicitly(wallBoard) }
            verify(exactly = 1) { run.layers.wallCleared() }
            assertFalse(run.state.value.ble.isSending)
            assertEquals(null, run.state.value.ble.error)
        }

    @Test
    fun `a wall that could not be cleared keeps the rack and says so`() =
        runTest(UnconfinedTestDispatcher()) {
            val run = wallRun(listOf(litLayer(slot = 0, hold = 50)))
            coEvery { run.ble.clearQuantumBoardExplicitly(wallBoard) } returns false

            run.controller.clearWall()
            advanceUntilIdle()

            verify(exactly = 0) { run.layers.wallCleared() }
            assertFalse(run.state.value.ble.isSending)
            assertEquals(R.string.board_layer_error_state_unavailable, run.state.value.ble.error)
        }

    @Test
    fun `a removed layer is not reported as sent`() =
        runTest(UnconfinedTestDispatcher()) {
            val lit = litLayer(slot = 0, hold = 50)
            val run = wallRun(listOf(lit))
            coEvery { run.ble.removeQuantumLayer("user-0", wallBoard) } returns true

            run.controller.removeBoardLayer(0)
            advanceUntilIdle()

            coVerify(exactly = 1) { run.ble.removeQuantumLayer("user-0", wallBoard) }
            assertFalse(run.state.value.ble.success)
            assertFalse(run.state.value.ble.isSending)
        }
}
