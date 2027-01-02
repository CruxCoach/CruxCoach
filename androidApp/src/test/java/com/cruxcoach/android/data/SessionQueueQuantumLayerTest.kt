package com.cruxcoach.android.data

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.cruxcoach.android.ui.board.endScope
import com.cruxcoach.android.ble.BoardBleConnection
import com.cruxcoach.android.ble.BoardLayerManager
import com.cruxcoach.android.ble.BoardLayerStatus
import com.cruxcoach.android.ble.ConnectionState
import com.cruxcoach.android.ble.DiscoveredBoard
import com.cruxcoach.android.ble.QuantumControllerState
import com.cruxcoach.android.ble.QueueItem
import com.cruxcoach.android.ble.planKey
import com.cruxcoach.data.repository.BoardRepository
import com.cruxcoach.data.repository.ClimbWithStats
import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.domain.board.BoardHold
import com.cruxcoach.domain.board.MoonBoardLedMode
import com.cruxcoach.domain.board.QuantumActivePlayer
import com.cruxcoach.domain.board.QuantumBoardPacketEncoder
import com.cruxcoach.domain.board.QuantumBoardModel
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Playlist-specific Quantum boundary: local playback may use the rack, but
 * it must never fall back to the anonymous vendor user or overwrite state it
 * cannot prove safe. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SessionQueueQuantumLayerTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var scope: CoroutineScope
    private lateinit var ble: BoardBleConnection
    private lateinit var repository: BoardRepository
    private lateinit var layers: BoardLayerManager
    private lateinit var queue: SessionQueueManager
    private lateinit var controllerState: MutableStateFlow<QuantumControllerState>

    private val routeUuid = "11111111-2222-4333-8444-555555555555"
    private val climbUuid = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"
    private val descriptor = DiscoveredBoard(
        displayName = "Quantum#test",
        serial = "quantum-test",
        apiLevel = 1,
        address = "00:11:22:33:44:55",
        rssi = -40,
        boardBrand = BoardBrand.QUANTUM,
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        context.getSharedPreferences("board_layer_identity", Context.MODE_PRIVATE)
            .edit().clear().commit()
        scope = CoroutineScope(SupervisorJob() + dispatcher)
        ble = mockk(relaxed = true)
        repository = mockk(relaxed = true)
        layers = BoardLayerManager(context)
        controllerState = MutableStateFlow(QuantumControllerState())

        every { ble.connectionState } returns MutableStateFlow(ConnectionState.CONNECTED)
        every { ble.connectedBoardBrand } returns MutableStateFlow(BoardBrand.QUANTUM)
        every { ble.connectedBoardDescriptor } returns MutableStateFlow(descriptor)
        every { ble.connectedQuantumModel } returns MutableStateFlow(QuantumBoardModel.M)
        every { ble.connectedBoard } returns descriptor
        every { ble.quantumControllerState } returns controllerState
        every { repository.getClimbByUuid(any(), any()) } returns quantumClimb(climbUuid)
        every { repository.getPlacementLedMap(9203, BoardBrand.QUANTUM.wireValue) } returns
            mapOf(19_100_001 to 1, 19_100_002 to 2)
        every { repository.getRoleColorMapForBrand(BoardBrand.QUANTUM.wireValue) } returns emptyMap()
        every { repository.getQuantumExternalRouteUuid(climbUuid) } returns routeUuid

        val preferences = mockk<UserPreferences>(relaxed = true).also {
            every { it.boardProductSizeId } returns flowOf(9203)
            every { it.singleConnectionBoardSendMode } returns flowOf(BoardSendMode.AUTOMATIC)
            every { it.multiConnectionBoardSendMode } returns flowOf(BoardSendMode.AUTOMATIC)
            every { it.moonBoardLedMode } returns flowOf(MoonBoardLedMode.BELOW)
        }
        queue = SessionQueueManager(
            bleConnection = ble,
            boardRepository = repository,
            climbNameResolver = mockk(relaxed = true),
            userPreferences = preferences,
            scope = scope,
            boardLayerManager = layers,
        )
    }

    @After
    fun tearDown() {
        endScope(scope)
        Dispatchers.resetMain()
    }

    @Test
    fun `local playlist sends with a stable owned identity and confirms its rack slot`() {
        controllerState.value =
            QuantumControllerState(authoritative = true, authoritativeRevision = 1)
        coEvery { ble.refreshQuantumState() } returns true
        coEvery {
            ble.sendClimb(any(), any(), any(), any(), any(), any(), any(), any(), quantumHoldTypes = any())
        } returns true

        queue.loadPlaylist("Local playlist", listOf(QueueItem(climbUuid, 30)))

        val projected = runBlocking {
            withTimeout(2_000) {
                layers.state.first { state ->
                    state.layers.singleOrNull()?.status == BoardLayerStatus.CONFIRMED
                }.layers.single()
            }
        }
        assertEquals(routeUuid, projected.routeUuid)
        assertEquals(BoardLayerStatus.CONFIRMED, projected.status)
        assertNotEquals(QuantumBoardPacketEncoder.ZERO_UUID, projected.userUuid)
        assertTrue(queue.state.value.isPlaylist)
        assertEquals(SessionVisibility.LOCAL_ONLY, queue.state.value.visibility)
        coVerify(exactly = 2) { ble.refreshQuantumState() }
        coVerify(exactly = 1) {
            ble.sendClimb(
                holds = any(),
                placementToLed = any(),
                roleColors = emptyMap(),
                routeId = routeUuid,
                quantumUserId = projected.userUuid,
                quantumColor = projected.color,
                expectedQuantumPlayers = any(),
                expectedQuantumBoard = layers.state.value.board,
                // Nothing else lit: start/finish hold types, as on detail.
                quantumHoldTypes = true,
            )
        }
    }

    @Test
    fun `unknown foreign controller route blocks playlist write conservatively`() {
        // Encodes the 0.2.6 rule "an unknown route blocks"; skipped while the colour model has it off.
        org.junit.Assume.assumeTrue(com.cruxcoach.android.ble.BoardLayerConflictPolicy.UNKNOWN_OTHER_ROUTE_BLOCKS)
        val foreign = QuantumActivePlayer(
            routeId = "99999999-8888-4777-8666-555555555555",
            userId = "12345678-1234-4234-8234-123456789abc",
            remainingSeconds = 120,
            color = 0x123456,
        )
        controllerState.value =
            QuantumControllerState(
                players = listOf(foreign),
                authoritative = true,
                authoritativeRevision = 1,
            )
        every {
            repository.getQuantumClimbByExternalRoute(foreign.routeId, "m", false)
        } returns null
        coEvery { ble.refreshQuantumState() } returns true

        queue.loadPlaylist("Local playlist", listOf(QueueItem(climbUuid, 30)))

        val projected = runBlocking {
            withTimeout(2_000) {
                layers.state.first { state ->
                    state.externalLayers.singleOrNull()?.routeUuid == foreign.routeId
                }
            }
        }
        assertEquals(1, projected.externalLayers.size)
        assertTrue(projected.layers.isEmpty())
        coVerify(exactly = 0) {
            ble.sendClimb(any(), any(), any(), any(), any(), any(), quantumHoldTypes = any())
        }
    }

    @Test
    fun `a playlist climb the checks refuse leaves this phone's PaintBox picture on`() {
        // Refused for a hold another climber's known route holds: that does not depend on how unknown routes count.
        val paint = QuantumActivePlayer(
            routeId = "77777777-6666-4555-8444-333333333333",
            userId = layers.paintIdentity(0),
            remainingSeconds = 120,
            color = 0x00ff00,
        )
        val foreign = QuantumActivePlayer(
            routeId = "99999999-8888-4777-8666-555555555555",
            userId = "12345678-1234-4234-8234-123456789abc",
            remainingSeconds = 120,
            color = 0x123456,
        )
        controllerState.value =
            QuantumControllerState(
                players = listOf(paint, foreign),
                authoritative = true,
                authoritativeRevision = 1,
            )
        every {
            repository.getQuantumClimbByExternalRoute(foreign.routeId, "m", false)
        } returns quantumClimb("bbbbbbbb-cccc-4ddd-8eee-ffffffffffff").copy(
            name = "Known foreign route",
            frames = "p19100001r12",
        )
        coEvery { ble.refreshQuantumState() } returns true

        queue.loadPlaylist("Local playlist", listOf(QueueItem(climbUuid, 30)))

        runBlocking {
            withTimeout(2_000) {
                layers.state.first { state ->
                    state.externalLayers.singleOrNull()?.climbName == "Known foreign route"
                }
            }
        }
        coVerify(exactly = 0) { ble.removeQuantumLayer(any(), any()) }
        coVerify(exactly = 0) {
            ble.sendClimb(any(), any(), any(), any(), any(), any(), quantumHoldTypes = any())
        }
    }

    @Test
    fun `known foreign controller holds hydrate and block playlist overlap`() {
        val foreign = QuantumActivePlayer(
            routeId = "99999999-8888-4777-8666-555555555555",
            userId = "12345678-1234-4234-8234-123456789abc",
            remainingSeconds = 120,
            color = 0x123456,
        )
        controllerState.value = QuantumControllerState(
            players = listOf(foreign),
            authoritative = true,
            authoritativeRevision = 1,
        )
        every {
            repository.getQuantumClimbByExternalRoute(foreign.routeId, "m", false)
        } returns quantumClimb("bbbbbbbb-cccc-4ddd-8eee-ffffffffffff").copy(
            name = "Known foreign route",
            frames = "p19100001r12",
        )
        coEvery { ble.refreshQuantumState() } returns true

        queue.loadPlaylist("Local playlist", listOf(QueueItem(climbUuid, 30)))

        val external = runBlocking {
            withTimeout(2_000) {
                layers.state.first { state ->
                    state.externalLayers.singleOrNull()?.climbName == "Known foreign route"
                }.externalLayers.single()
            }
        }
        assertEquals("Known foreign route", external.climbName)
        assertEquals(listOf(BoardHold(19_100_001, 12)), external.holds)
        coVerify(exactly = 0) {
            ble.sendClimb(any(), any(), any(), any(), any(), any(), quantumHoldTypes = any())
        }
    }

    @Test
    fun `foreign eWalls climb hydrates globally without a local playlist`() {
        val foreign = QuantumActivePlayer(
            routeId = "99999999-8888-4777-8666-555555555555",
            userId = "12345678-1234-4234-8234-123456789abc",
            remainingSeconds = 120,
            color = 0x123456,
        )
        every {
            repository.getQuantumClimbByExternalRoute(foreign.routeId, "m", false)
        } returns quantumClimb("bbbbbbbb-cccc-4ddd-8eee-ffffffffffff").copy(
            name = "eWalls route",
            frames = "p19100001r12",
        )

        controllerState.value = QuantumControllerState(
            players = listOf(foreign),
            authoritative = true,
            authoritativeRevision = 1,
        )

        val external = runBlocking {
            withTimeout(2_000) {
                layers.state.first { state ->
                    state.externalLayers.singleOrNull()?.holds != null
                }.externalLayers.single()
            }
        }
        assertEquals("eWalls route", external.climbName)
        assertEquals(listOf(BoardHold(19_100_001, 12)), external.holds)
        assertTrue(queue.state.value.role == SessionRole.NONE)
    }

    @Test
    fun `owned direct UUID proof does not hydrate a foreign duplicate route`() {
        val sharedRoute = climbUuid
        val owned = QuantumActivePlayer(
            routeId = sharedRoute,
            userId = layers.identityForSlot(0),
            remainingSeconds = 120,
            color = 0x00ffff,
        )
        val foreign = owned.copy(
            userId = "12345678-1234-4234-8234-123456789abc",
            color = 0x123456,
        )
        controllerState.value = QuantumControllerState(
            players = listOf(owned, foreign),
            authoritative = true,
            authoritativeRevision = 1,
        )
        every {
            repository.getQuantumClimbByExternalRoute(sharedRoute, "m", true)
        } returns quantumClimb(climbUuid)
        every {
            repository.getQuantumClimbByExternalRoute(sharedRoute, "m", false)
        } returns null
        coEvery { ble.refreshQuantumState() } returns true

        queue.loadPlaylist("Local playlist", listOf(QueueItem(climbUuid, 30)))

        verify(timeout = 2_000) {
            repository.getQuantumClimbByExternalRoute(sharedRoute, "m", true)
            repository.getQuantumClimbByExternalRoute(sharedRoute, "m", false)
        }
        // The lookups finishing does not mean the projection has landed: wait
        // for the state itself (the same race c496d3d4a fixed in the tests above).
        val projected = runBlocking {
            withTimeout(2_000) {
                layers.state.first { state ->
                    state.layers.singleOrNull()?.confirmedHolds?.isNotEmpty() == true &&
                        state.externalLayers.size == 1
                }
            }
        }
        assertEquals(listOf(BoardHold(19_100_001, 12), BoardHold(19_100_002, 14)),
            projected.layers.single().confirmedHolds)
        assertNull(projected.externalLayers.single().holds)
        coVerify(exactly = 0) {
            ble.sendClimb(any(), any(), any(), any(), any(), any(), quantumHoldTypes = any())
        }
    }

    private val nextClimbUuid = "bbbbbbbb-cccc-4ddd-8eee-ffffffffffff"
    private val nextRouteUuid = "22222222-3333-4444-8555-666666666666"

    /** A queue under the explicit send mode, the default for a board several phones share. */
    private fun explicitQueue(): SessionQueueManager {
        val preferences = mockk<UserPreferences>(relaxed = true).also {
            every { it.boardProductSizeId } returns flowOf(9203)
            every { it.singleConnectionBoardSendMode } returns flowOf(BoardSendMode.EXPLICIT)
            every { it.multiConnectionBoardSendMode } returns flowOf(BoardSendMode.EXPLICIT)
            every { it.moonBoardLedMode } returns flowOf(MoonBoardLedMode.BELOW)
        }
        return SessionQueueManager(
            bleConnection = ble,
            boardRepository = repository,
            climbNameResolver = mockk(relaxed = true),
            userPreferences = preferences,
            scope = scope,
            boardLayerManager = layers,
        )
    }

    /**
     * Starts a playlist of two climbs, which lights the first, on a board that
     * lists what it plays: every accepted send becomes the one route of its
     * identity in the roster, as on the controller.
     */
    private fun lightFirstOfTwo(explicit: SessionQueueManager): com.cruxcoach.android.ble.BoardClimbLayer {
        controllerState.value = QuantumControllerState(
            authoritative = true,
            authoritativeRevision = 1,
            syncStatus = com.cruxcoach.android.ble.QuantumControllerSyncStatus.LIVE,
        )
        every { repository.getQuantumExternalRouteUuid(nextClimbUuid) } returns nextRouteUuid
        every { repository.getClimbByUuid(nextClimbUuid, any()) } returns quantumClimb(nextClimbUuid)
        coEvery { ble.refreshQuantumState() } returns true
        coEvery {
            ble.sendClimb(any(), any(), any(), any(), any(), any(), any(), any(), quantumHoldTypes = any())
        } answers {
            val user = arg<String>(4)
            controllerState.value = controllerState.value.copy(
                players = controllerState.value.players.filterNot { it.userId == user } +
                    QuantumActivePlayer(requireNotNull(arg<String?>(3)), user, 1_800, arg<Int>(5)),
                authoritativeRevision = controllerState.value.authoritativeRevision + 1,
            )
            true
        }
        explicit.loadPlaylist(
            "Local playlist",
            listOf(QueueItem(climbUuid, 30), QueueItem(nextClimbUuid, 30)),
        )
        // Lit, listed, and recorded as sent: the send path is through.
        return runBlocking {
            withTimeout(2_000) {
                while (!explicit.isCurrentClimbOnBoard()) kotlinx.coroutines.delay(10)
                layers.state.first { state ->
                    state.layers.singleOrNull()?.status == BoardLayerStatus.CONFIRMED
                }.layers.single()
            }
        }
    }

    @Test
    fun `moving on from a lit climb takes the next one to the same layer under the explicit mode too`() {
        val explicit = explicitQueue()
        val lit = lightFirstOfTwo(explicit)

        explicit.nextClimb()

        val followed = runBlocking {
            withTimeout(2_000) {
                layers.state.first { state ->
                    state.layers.singleOrNull()?.confirmedRouteUuid == nextRouteUuid
                }.layers.single()
            }
        }
        // The same identity and colour: the route moved, no second one was lit.
        assertEquals(lit.slot, followed.slot)
        assertEquals(lit.userUuid, followed.userUuid)
        assertEquals(lit.color, followed.color)
        assertTrue(!explicit.state.value.awaitingExplicitSend)
        coVerify(exactly = 1) {
            ble.sendClimb(
                holds = any(),
                placementToLed = any(),
                roleColors = emptyMap(),
                routeId = nextRouteUuid,
                quantumUserId = lit.userUuid,
                quantumColor = lit.color,
                expectedQuantumPlayers = any(),
                expectedQuantumBoard = layers.state.value.board,
                quantumHoldTypes = any(),
            )
        }
    }

    @Test
    fun `a route this phone turned off is no longer the playlist's climb on the board`() {
        val explicit = explicitQueue()
        val lit = lightFirstOfTwo(explicit)
        assertTrue(explicit.isCurrentClimbOnBoard())

        // The lamp, "Disconnect" or the board's play time took it off the wall.
        layers.removeOwned(lit.planKey())

        // Ending the playlist now must not leave "still visible" behind.
        assertTrue(!explicit.isCurrentClimbOnBoard())
    }

    @Test
    fun `moving on with a dark wall waits for the lamp under the explicit mode`() {
        val explicit = explicitQueue()
        val lit = lightFirstOfTwo(explicit)
        // The climber turned the route off.
        layers.removeOwned(lit.planKey())
        controllerState.value = controllerState.value.copy(players = emptyList(), authoritativeRevision = 3)

        explicit.nextClimb()

        // The decision is taken on the send path, after its preference reads.
        runBlocking { withTimeout(2_000) { explicit.state.first { it.awaitingExplicitSend } } }
        coVerify(exactly = 0) {
            ble.sendClimb(
                any(), any(), any(), nextRouteUuid, any(), any(), any(), any(), quantumHoldTypes = any(),
            )
        }
    }

    private fun quantumClimb(uuid: String) = ClimbWithStats(
        uuid = uuid,
        layoutId = 9103,
        setterUsername = "setter",
        name = "Quantum playlist climb",
        frames = "p19100001r12p19100002r14",
        framesCount = 1,
        difficultyAverage = 15.0,
        qualityAverage = 3.0,
        ascensionistCount = 1,
        boardBrand = BoardBrand.QUANTUM.wireValue,
    )
}
