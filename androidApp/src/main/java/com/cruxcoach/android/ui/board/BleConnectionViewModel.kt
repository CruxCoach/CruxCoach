package com.cruxcoach.android.ui.board

import android.app.Application
import android.os.Build
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.cruxcoach.android.ble.BoardBleConnection
import com.cruxcoach.android.ble.BoardBleScanner
import com.cruxcoach.android.ble.BoardCapacityProbe
import com.cruxcoach.android.ble.BlePermissionHelper
import com.cruxcoach.android.ble.ClimbBleAdvertiser
import com.cruxcoach.android.ble.ConnectionState
import com.cruxcoach.android.ble.DiscoveredBoard
import com.cruxcoach.android.ble.ActiveBoardSelection
import com.cruxcoach.android.ble.BoardConnectFlowPolicy
import com.cruxcoach.android.ble.BoardConnectionCapacity
import com.cruxcoach.android.ble.BoardControllerProfiles
import com.cruxcoach.android.ble.BoardSetupRecorder
import com.cruxcoach.android.ble.NearbyClimbScanner
import com.cruxcoach.android.ble.NearbySession
import com.cruxcoach.android.ble.turnOffOwnQuantumClimbs
import com.cruxcoach.android.data.BoardSessionManager
import com.cruxcoach.android.data.BoardSetup
import com.cruxcoach.android.data.ListedKilterSetups
import com.cruxcoach.android.data.NearbyPresenceManager
import com.cruxcoach.android.data.RememberedBoardController
import com.cruxcoach.android.data.SessionGattBridge
import com.cruxcoach.android.data.SessionQueueManager
import com.cruxcoach.android.data.SessionRole
import com.cruxcoach.android.data.UserPreferences
import com.cruxcoach.android.data.advertisedSetup
import com.cruxcoach.android.data.isBoard
import com.cruxcoach.android.data.recordOf
import com.cruxcoach.android.data.setup
import com.cruxcoach.android.data.toDiscoveredBoard
import com.cruxcoach.android.data.toRemembered
import com.cruxcoach.android.data.withModel
import com.cruxcoach.data.repository.BoardLocationRepository
import com.cruxcoach.data.repository.boardSerialKey
import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.domain.board.QuantumBoardModel
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import com.cruxcoach.android.util.safeLaunch

/** Where a board's layout and size come from. */
enum class SetupSource {
    /** The climber's choice for this board. */
    CHOSEN,

    /** Kilter's gym list, by the serial. */
    LISTED,

    /** The board itself: its Bluetooth name, or a Quantum controller's own answer. */
    REPORTED,
}

data class SetupOffer(val setup: BoardSetup, val source: SetupSource)

data class BleConnectionState(
    val hasPermissions: Boolean = false,
    /** Permission needed for an existing/direct GATT link, without discovery scanning. */
    val hasConnectionPermission: Boolean = false,
    val isBluetoothEnabled: Boolean = false,
    /**
     * System-wide location-services switch. Only relevant for the discovery
     * scan on API ≤ 30 (see [BlePermissionHelper.isLocationRequired]); an
     * established or in-flight GATT connection never depends on it. Defaults
     * to true so no location prompt flashes before the first [checkState].
     */
    val isLocationEnabled: Boolean = true,
    /** Searching, or about to: the search waits for the last connection to close. */
    val isScanning: Boolean = false,
    val discoveredBoards: List<DiscoveredBoard> = emptyList(),
    val nearbySessions: List<NearbySession> = emptyList(),
    val lastUsedBoardAddresses: Map<BoardBrand, String> = emptyMap(),
    /** Every remembered physical board, last used first. */
    val rememberedBoards: List<RememberedBoardController> = emptyList(),
    /** Kilter controllers in sight or remembered that Kilter's gym list knows, by [boardSerialKey]. */
    val listedSetups: Map<String, BoardSetup> = emptyMap(),
    /** The serials [listedSetups] was looked up for, listed or not. */
    val listLookedUp: Set<String> = emptySet(),
    /** Brand, layout and size the app is set to; null until one was chosen. */
    val activeSetup: BoardSetup? = null,
    val activeBoardBrand: BoardBrand = BoardBrand.KILTER,
    val rememberedBoardControllersLoaded: Boolean = false,
    val connectionState: ConnectionState = ConnectionState.DISCONNECTED,
    val connectedBoardName: String? = null,
    val connectedBoardBrand: BoardBrand? = null,
    val connectedQuantumModel: QuantumBoardModel? = null,
    val connectedBoard: DiscoveredBoard? = null,
    /** One correction prompt per physical connection; the send fence remains
     * active even after the user deliberately dismisses it. */
    val connectionMismatchPromptDismissed: Boolean = false,
    /** "Keep" was tapped for this connection; also ends the question for a board forgotten meanwhile. */
    val setupQuestionAnswered: Boolean = false,
    val isRequestingDisconnect: Boolean = false,
    val disconnectRequestNoResponse: Boolean = false,
    val climbSharingEnabled: Boolean = false,
    val allowRemoteDisconnect: Boolean = false,
    val showDisconnectRequestDialog: Boolean = false,
    val sessionRole: SessionRole = SessionRole.NONE,
    /**
     * True while a scan started via [BleConnectionViewModel.startScanWithAutoConnect]
     * is still inside its 2 s settling window. The sheet uses this to know whether
     * a 1-board result should auto-resolve into a connect (true) or whether the
     * user explicitly opened the sheet to inspect the list (false).
     */
    val isAutoConnectScan: Boolean = false,
    /** Climbs this phone has lit on the connected Quantum board. "Disconnect"
     *  turns them off first, and the sheet says so beforehand. */
    val ownQuantumClimbsLit: Int = 0,
    /** That turning off is running; the link drops when it is done. */
    val turningOffBeforeDisconnect: Boolean = false,
    /**
     * A speculative direct connect to the remembered controller is running.
     * Only ever on Android ≤ 11, where scanning would cost a location grant —
     * see [BoardConnectFlowPolicy].
     */
    val directReconnectInFlight: Boolean = false,
    /**
     * That attempt came back empty-handed, so the board is not where it was.
     * Discovery — and, on those versions, its location prompt — is justified now.
     */
    val directReconnectFailed: Boolean = false,
    /** Localized reason (string-res id) why the last connect attempt was torn
     *  down at service discovery (e.g. unsupported RedBear-UART MoonBoard
     *  LED-kit generation). Null = none. */
    @androidx.annotation.StringRes val connectFailureReason: Int? = null,
) {
    /** The remembered boards of the active family, last used first. */
    val rememberedBoardsOfActiveBrand: List<RememberedBoardController>
        get() = rememberedBoards.filter { it.boardBrand == activeBoardBrand }

    /**
     * The board to take back without asking: the one used last whose layout and
     * size are what the app is set to, else one of which nothing is known. In a
     * gym with several boards of one brand the one used last may be another
     * layout, whose holds would light wrong.
     */
    val boardToReconnect: RememberedBoardController?
        get() {
            val possible = rememberedBoardsOfActiveBrand.filter { mayTakeUnasked(it.boardBrand, matchOf(it), it) }
            return possible.firstOrNull { setupOf(it) != null } ?: possible.firstOrNull()
        }

    /** Whether [board] may be connected where nobody is asked. */
    fun mayTakeUnasked(board: DiscoveredBoard): Boolean =
        mayTakeUnasked(board.boardBrand, matchOf(board), rememberedBoards.recordOf(board))

    private fun mayTakeUnasked(brand: BoardBrand, match: SetupMatch, record: RememberedBoardController?): Boolean = when (match) {
        SetupMatch.SAME -> true
        // The layout was changed on its link: to correct it, or for the board beside it.
        // A Quantum board of which only that is known reports its model once connected.
        SetupMatch.UNKNOWN -> record?.setupChanged != true || brand == BoardBrand.QUANTUM
        SetupMatch.OTHER -> false
    }

    /** What to call the board on the link: the climber's name, else its layout and size, else the Bluetooth name. */
    val connectedBoardShownName: String?
        get() = connectedBoard?.let { boardRowText(it, rememberedBoards.recordOf(it), setupOf(it)).title } ?: connectedBoardName

    /** Layout and size of [board]; null when nothing says what it is. */
    fun setupOf(board: DiscoveredBoard): BoardSetup? = knownSetupOf(board, rememberedBoards.recordOf(board))?.setup

    /** For a remembered board that is out of sight. */
    fun setupOf(record: RememberedBoardController): BoardSetup? = knownSetupOf(record.toDiscoveredBoard(), record)?.setup

    /**
     * What the climber chose for [board], else what Kilter's gym list says about
     * its serial or its Bluetooth name about its variant. A Quantum controller's
     * own answer needs no choice; it is remembered from the last connect. What the
     * app happens to be set to says nothing about a board. Another phone's relay
     * is not a board of its own.
     */
    private fun knownSetupOf(board: DiscoveredBoard, record: RememberedBoardController?): SetupOffer? {
        if (board.isCruxRelay) return null
        val advertised = advertisedSetup(board.boardBrand, board.displayName)
        if (board.boardBrand == BoardBrand.QUANTUM) {
            val connectedModel = connectedQuantumModel?.takeIf { connectedBoard?.address.equals(board.address, ignoreCase = true) }
            return (connectedModel?.setup ?: record?.setup ?: advertised)?.let { SetupOffer(it, SetupSource.REPORTED) }
        }
        if (record?.setupConfirmed != true) {
            if (board.boardBrand == BoardBrand.KILTER) {
                listedSetups[boardSerialKey(board.serial)]?.let { return SetupOffer(it, SetupSource.LISTED) }
            }
            advertised?.let { return SetupOffer(it, SetupSource.REPORTED) }
        }
        return record?.setup?.let { SetupOffer(it, SetupSource.CHOSEN) }
    }

    /** Whether the app is set to [board], for the mark in the list. */
    fun matchOf(board: DiscoveredBoard): SetupMatch {
        val record = rememberedBoards.recordOf(board)
        return matchOf(board.boardBrand, knownSetupOf(board, record), record)
    }

    /** For a remembered board that is out of sight. */
    fun matchOf(record: RememberedBoardController): SetupMatch =
        matchOf(record.boardBrand, knownSetupOf(record.toDiscoveredBoard(), record), record)

    private fun matchOf(brand: BoardBrand, known: SetupOffer?, record: RememberedBoardController?): SetupMatch {
        val active = activeSetup
        val fromElsewhere = known != null && known.source != SetupSource.CHOSEN
        return when {
            active == null -> SetupMatch.UNKNOWN
            brand != active.brand -> SetupMatch.OTHER
            // As in [setupMismatch]: what is stored for it is about to be corrected. The other sources still count then.
            known == null || (record?.setupChanged == true && !fromElsewhere) -> SetupMatch.UNKNOWN
            !known.setup.sameAs(active) -> SetupMatch.OTHER
            // A change made on its link may have been meant for the wall beside it.
            fromElsewhere || record?.setupConfirmed == true -> SetupMatch.SAME
            else -> SetupMatch.UNKNOWN
        }
    }

    /** Whether the gym list knows the connected board is still being looked up. */
    val listLookupPending: Boolean
        get() = connectedBoard?.let {
            it.boardBrand == BoardBrand.KILTER && !it.isCruxRelay && it.serial.isNotBlank() && boardSerialKey(it.serial) !in listLookedUp
        } == true

    /** [setupMismatch] where one tap may also switch: not during a shared playlist. */
    val setupToOffer: SetupOffer?
        get() = setupMismatch.takeIf { sessionRole == SessionRole.NONE }

    /**
     * The connected board's layout and size, when the app is set to something
     * else: its holds would light wrong, so every screen that shows the
     * connection warns.
     */
    val setupMismatch: SetupOffer?
        get() {
            if (connectionState != ConnectionState.CONNECTED && connectionState != ConnectionState.SENDING) return null
            if (sessionRole == SessionRole.PARTICIPANT || setupQuestionAnswered) return null
            val board = connectedBoard ?: return null
            val record = rememberedBoards.recordOf(board)
            // A layout corrected while this board was connected is about to be stored for it.
            if (record?.setupChanged == true) return null
            val known = knownSetupOf(board, record) ?: return null
            val active = activeSetup ?: return null
            return known.takeUnless { it.setup.brand != active.brand || it.setup.sameAs(active) }
        }
}

@HiltViewModel
class BleConnectionViewModel @Inject constructor(
    private val application: Application,
    private val bleScanner: BoardBleScanner,
    private val bleConnection: BoardBleConnection,
    private val userPreferences: UserPreferences,
    private val nearbyClimbScanner: NearbyClimbScanner,
    private val climbAdvertiser: ClimbBleAdvertiser,
    private val sessionQueueManager: SessionQueueManager,
    private val nearbyPresenceManager: NearbyPresenceManager,
    private val sessionGattBridge: SessionGattBridge,
    private val boardSessionManager: BoardSessionManager,
    private val capacityProbe: BoardCapacityProbe,
    private val boardLayerManager: com.cruxcoach.android.ble.BoardLayerManager,
    private val setupRecorder: BoardSetupRecorder,
    private val boardLocations: BoardLocationRepository,
) : ViewModel() {

    companion object {
        private const val TAG = "BleConnectionViewModel"
        /** Upper bound for turning this phone's Quantum climbs off before a disconnect. */
        private const val TURN_OFF_BEFORE_DISCONNECT_MS = 5_000L
        /** Outer deadline for finding the *first* board after scan starts.
         *  If nothing's in range within this, auto-connect bails (manual
         *  pick UI stays). Used as a cap on the event-driven wait, not
         *  as a blind sleep. */
        private const val SETTLING_WINDOW_MS = 2_000L
        /** Cool-down *after* the first board is seen, to give a possible
         *  sibling time to advertise. Sized for the worst common BLE
         *  adv interval (≈1 s on battery-optimised peripherals) so we
         *  never auto-connect to a single board while a slower sibling
         *  is still ramping its first packet. Faster than the prior
         *  blind 2 s sleep, safe against slow sibling adv. */
        private const val SIBLING_WINDOW_MS = 1_000L
        /** Retries for a user-picked board — see BoardBleConnection.connect. */
        private const val DEFAULT_CONNECT_ATTEMPTS = 3
        /**
         * Android 9 commonly rejects the first address-only GATT attempt with
         * a transient status 133 even though the controller is advertising.
         * A second attempt makes the remembered-board path as reliable as a
         * post-scan connect without making an absent board consume the full
         * three-attempt picker budget.
         */
        private const val DIRECT_RECONNECT_ATTEMPTS = 2
        /** Two 10 s attempts plus legacy settle and retry delays. */
        private const val DIRECT_RECONNECT_TIMEOUT_MS = 24_000L
        /** How long an automatic flow waits for the remembered controller to
         *  re-advertise: Aurora boxes often take more than 4 s after a link ends. */
        private const val REMEMBERED_BOARD_WAIT_MS = 10_000L
    }

    private val _state = MutableStateFlow(BleConnectionState())
    val state: StateFlow<BleConnectionState> = _state.asStateFlow()
    private var pendingBoard: DiscoveredBoard? = null

    /** Searches that wait for the last connection to close; a second one may start as the first is called off. */
    private val scansStarting = MutableStateFlow(0)

    init {
        viewModelScope.safeLaunch(TAG) {
            combine(boardLayerManager.state, bleConnection.connectedBoardBrand) { layers, brand ->
                if (brand != BoardBrand.QUANTUM) 0
                else layers.layers.count { it.ownedByThisInstallation && it.confirmedRouteUuid != null }
            }.collect { lit -> _state.update { it.copy(ownQuantumClimbsLit = lit) } }
        }
        viewModelScope.safeLaunch(TAG) {
            bleScanner.discoveredBoards.collect { boards ->
                _state.update { it.copy(discoveredBoards = boards) }
            }
        }
        viewModelScope.safeLaunch(TAG) {
            combine(bleScanner.isScanning, scansStarting) { scanning, starting -> scanning || starting > 0 }
                .collect { searching -> _state.update { it.copy(isScanning = searching) } }
        }
        viewModelScope.safeLaunch(TAG) {
            bleConnection.connectionState.collect { connState ->
                _state.update {
                    it.copy(
                        connectionState = connState,
                        connectionMismatchPromptDismissed =
                            if (connState == ConnectionState.CONNECTING ||
                                connState == ConnectionState.DISCONNECTED
                            ) false else it.connectionMismatchPromptDismissed,
                        setupQuestionAnswered = it.setupQuestionAnswered &&
                            connState != ConnectionState.CONNECTING && connState != ConnectionState.DISCONNECTED,
                        connectedBoard = if (connState == ConnectionState.DISCONNECTED) {
                            null
                        } else {
                            bleConnection.connectedBoard
                        },
                    )
                }
                // Auto-advertise "board connected" so nearby users can send disconnect requests
                if (connState == ConnectionState.CONNECTED) {
                    pendingBoard?.let { board ->
                        if (!board.isCruxRelay) {
                            userPreferences.setRememberedBoardController(
                                board.toRemembered().withModel(bleConnection.connectedQuantumModel.value),
                            )
                        }
                        pendingBoard = null
                    }
                    suppressDisconnectDialog = false
                    if (_state.value.climbSharingEnabled) {
                        val capacity = BoardControllerProfiles.forBoard(bleConnection.connectedBoard)
                            .connectionCapacity
                        climbAdvertiser.advertiseConnected(
                            acceptsDisconnect = _state.value.allowRemoteDisconnect &&
                                capacity == BoardConnectionCapacity.SINGLE,
                            supportsConcurrentConnections =
                                capacity == BoardConnectionCapacity.MULTIPLE,
                        )
                    }
                } else if (connState == ConnectionState.DISCONNECTED) {
                    pendingBoard = null
                    climbAdvertiser.onBoardDisconnected(_state.value.climbSharingEnabled)
                }
                // Successful service discovery restarts nearby scanning after
                // the short capacity probe. This disconnected-state fallback
                // covers cancellation, connect failure and timeout paths.
                if (connState == ConnectionState.DISCONNECTED) {
                    nearbyClimbScanner.startScan(clearExisting = false)
                }
            }
        }
        viewModelScope.safeLaunch(TAG) {
            bleConnection.connectedBoardName.collect { name ->
                _state.update { it.copy(connectedBoardName = name) }
            }
        }
        viewModelScope.safeLaunch(TAG) {
            bleConnection.connectedBoardBrand.collect { brand ->
                _state.update { it.copy(connectedBoardBrand = brand) }
            }
        }
        viewModelScope.safeLaunch(TAG) {
            bleConnection.connectedQuantumModel.collect { model ->
                _state.update { it.copy(connectedQuantumModel = model) }
            }
        }
        viewModelScope.safeLaunch(TAG) {
            bleConnection.connectedBoardDescriptor.collect { board ->
                _state.update { it.copy(connectedBoard = board) }
                if (board != null &&
                    bleConnection.connectionState.value == ConnectionState.CONNECTED &&
                    _state.value.climbSharingEnabled
                ) {
                    val capacity = BoardControllerProfiles.forBoard(board).connectionCapacity
                    climbAdvertiser.advertiseConnected(
                        acceptsDisconnect = _state.value.allowRemoteDisconnect &&
                            capacity == BoardConnectionCapacity.SINGLE,
                        supportsConcurrentConnections =
                            capacity == BoardConnectionCapacity.MULTIPLE,
                    )
                }
            }
        }
        viewModelScope.safeLaunch(TAG) {
            nearbyClimbScanner.nearbySessions.collect { sessions ->
                _state.update { it.copy(nearbySessions = sessions.sortedByDescending(NearbySession::rssi)) }
            }
        }
        viewModelScope.safeLaunch(TAG) {
            bleConnection.connectFailureReason.collect { reason ->
                _state.update { it.copy(connectFailureReason = reason) }
            }
        }
        viewModelScope.safeLaunch(TAG) {
            bleScanner.bluetoothEnabled.collect { enabled ->
                _state.update { it.copy(isBluetoothEnabled = enabled) }
            }
        }
        viewModelScope.safeLaunch(TAG) {
            bleConnection.autoDisconnectSeconds = userPreferences.bleAutoDisconnectSeconds.first()
            userPreferences.bleAutoDisconnectSeconds.collect { seconds ->
                bleConnection.autoDisconnectSeconds = seconds
            }
        }
        viewModelScope.safeLaunch(TAG) {
            userPreferences.nearbyClimbSharing.collect { enabled ->
                _state.update { it.copy(climbSharingEnabled = enabled) }
            }
        }
        viewModelScope.safeLaunch(TAG) {
            userPreferences.allowRemoteDisconnect.collect { allowed ->
                _state.update { it.copy(allowRemoteDisconnect = allowed) }
            }
        }
        viewModelScope.safeLaunch(TAG) {
            combine(
                userPreferences.boardBrand,
                userPreferences.lastUsedBoardAddresses,
                userPreferences.rememberedBoards,
                userPreferences.activeBoardSetup,
            ) { brandWire, addresses, boards, setup ->
                ActiveBoardPrefs(BoardBrand.fromWire(brandWire), addresses, boards, setup)
            }.collect { (activeBrand, addresses, boards, setup) ->
                _state.update {
                    it.copy(
                        activeBoardBrand = activeBrand,
                        lastUsedBoardAddresses = addresses,
                        rememberedBoards = boards,
                        activeSetup = setup,
                        rememberedBoardControllersLoaded = true,
                    )
                }
            }
        }
        viewModelScope.safeLaunch(TAG) {
            // As soon as a board is in sight, so the answer is there when it connects. Again with every
            // search and connect: on a new phone the gym list may arrive in between.
            _state.map { Triple(it.kilterSerials(), it.connectedBoard?.serial, it.isScanning) }.distinctUntilChanged()
                .collectLatest { (serials, _, _) ->
                    val listed = try {
                        withContext(Dispatchers.IO) { ListedKilterSetups.of(boardLocations.getWallsBySerial(serials)) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "Kilter's gym list could not be read", e)
                        // What the search before found still holds.
                        _state.value.listedSetups
                    }
                    _state.update { it.copy(listedSetups = listed, listLookedUp = serials) }
                }
        }
        // Receive disconnect requests from nearby users (works on any screen)
        viewModelScope.safeLaunch(TAG) {
            nearbyClimbScanner.disconnectRequests.collect {
                val s = _state.value
                val now = System.currentTimeMillis()
                if (s.connectionState != ConnectionState.CONNECTED) return@collect
                val isExclusive = BoardControllerProfiles.forBoard(s.connectedBoard)
                    .connectionCapacity == BoardConnectionCapacity.SINGLE
                if (!s.allowRemoteDisconnect || !isExclusive) {
                    // Auto-reject: broadcast rejection so the sender knows immediately
                    climbAdvertiser.advertiseDisconnectResponse(accepted = false)
                    return@collect
                }
                if (!s.showDisconnectRequestDialog
                    && !suppressDisconnectDialog
                    && now >= disconnectCooldownUntil
                ) {
                    _state.update { it.copy(showDisconnectRequestDialog = true) }
                }
            }
        }

        // Only the session host owns the physical board connection. Participants
        // send queue commands to the host and connect to the board only after a
        // host-migration promotion changes their role to HOST.
        var previousQueueRole = SessionRole.NONE
        viewModelScope.safeLaunch(TAG) {
            sessionQueueManager.state.collect { queueState ->
                val newRole = queueState.role
                _state.update { it.copy(sessionRole = newRole) }
                if (newRole != previousQueueRole) {
                    Log.d(TAG, "Queue role changed: $previousQueueRole → $newRole, " +
                        "connectionState=${_state.value.connectionState}")
                }
                if (BoardDeliveryPolicy.shouldAutoConnectSessionHost(
                        newRole,
                        previousQueueRole,
                        _state.value.connectionState,
                    )
                ) {
                    Log.d(TAG, "Role became $newRole while disconnected → triggering auto-connect")
                    startAutoConnectForSession()
                }
                if (BoardDeliveryPolicy.shouldReleaseBoardForSessionParticipant(
                        newRole,
                        previousQueueRole,
                        _state.value.connectionState,
                        BoardControllerProfiles.forBoard(bleConnection.connectedBoard)
                            .connectionCapacity,
                        bleConnection.hasOwnersASessionMustNotInterrupt(),
                    )
                ) {
                    Log.d(TAG, "Participant role acquired — releasing local board connection")
                    bleConnection.disconnect()
                }
                previousQueueRole = newRole
            }
        }

        // Scanner handover around a connect and the capacity observation that
        // follows it live in a singleton, not here: this ViewModel is scoped
        // per nav entry, and the instance that installed the callback last
        // takes them down with it when its screen goes away.
        capacityProbe.install()
        setupRecorder.install()

        checkState()
    }

    fun dismissConnectionMismatchPrompt() {
        _state.update { it.copy(connectionMismatchPromptDismissed = true) }
    }

    /** The climber's own name for a board, on this phone only (blank = the Bluetooth name again), and what kind
     *  of board it is, if they chose one. */
    fun editBoard(board: RememberedBoardController, name: String, setup: BoardSetup? = null) {
        saveBoard { editRememberedBoard(board, name, setup) }
    }

    fun forgetBoard(board: RememberedBoardController) {
        saveBoard { forgetRememberedBoard(board) }
    }

    /** "Switch": the layout and size offered for the connected board become the app's. */
    fun useOfferedSetup() {
        val s = _state.value
        val setup = s.setupToOffer?.setup ?: return
        val board = s.connectedBoard?.toRemembered() ?: return
        saveBoard {
            // Without this the change would count as moving to another board and drop the link.
            val sizeId = setup.productSizeId ?: activeBoardSelection.first().productSizeId
            bleConnection.noteSetupAccepted(ActiveBoardSelection(setup.brand, setup.layoutId, sizeId))
            applyBoardSetup(setup)
            setRememberedBoardSetup(board, setup)
        }
    }

    /** "Keep": what the app is set to is right for the connected board from now on. */
    fun keepActiveSetup() {
        val s = _state.value
        val board = s.connectedBoard?.takeUnless { it.isCruxRelay }?.toRemembered() ?: return
        val setup = s.activeSetup?.takeIf { it.brand == board.boardBrand } ?: return
        _state.update { it.copy(setupQuestionAnswered = true) }
        saveBoard { setRememberedBoardSetup(board, setup) }
    }

    /** The answer may close the screen that owns this view model; the write still has to land. */
    private fun saveBoard(write: suspend UserPreferences.() -> Unit) {
        viewModelScope.safeLaunch(TAG) { withContext(NonCancellable) { userPreferences.write() } }
    }

    fun checkState() {
        _state.update { it.copy(
            hasPermissions = BlePermissionHelper.hasPermissions(application),
            hasConnectionPermission = BlePermissionHelper.hasConnectionPermission(application),
            isBluetoothEnabled = bleScanner.isBluetoothEnabled(),
            isLocationEnabled = BlePermissionHelper.isLocationServicesEnabled(application)
        ) }
    }

    fun onPermissionsGranted() {
        _state.update { it.copy(hasPermissions = true) }
        checkState()
        // Bug 5: Retry nearby scanner after permission grant (first app start)
        nearbyPresenceManager.retryScan()
    }

    fun startScan() {
        scanStartJob?.cancel()
        scanStartJob = viewModelScope.safeLaunch(TAG) { startScanNow() }
    }

    private suspend fun startScanNow() {
        // "No boards found" would be wrong here: nothing has been searched yet.
        scansStarting.update { it + 1 }
        try {
            // Wait for any pending GATT close to finish before scanning.
            // Android suppresses connectable scan results for a device whose GATT
            // handle is still open — the board won't appear until close() completes.
            bleConnection.awaitGattClosed()

            // On Android <12, stop the nearby scanner first to avoid BLE scan conflicts.
            // Some Android 9 BLE stacks fail with SCAN_FAILED_ALREADY_STARTED when
            // multiple scan registrations are active simultaneously.
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                nearbyClimbScanner.stopScan(preserveEntries = true)
            }

            bleScanner.startScan()
        } finally {
            scansStarting.update { it - 1 }
        }
    }

    /**
     * Event-driven wait used by auto-connect / quick-send to decide
     * whether to single-shot connect or fall back to the manual list:
     *  1) Wait for the first discovered board, capped at
     *     [SETTLING_WINDOW_MS]. Bail (empty list) if nothing shows up.
     *  2) Once we have one, wait a short [SIBLING_WINDOW_MS] cool-down
     *     for a possible sibling adv — short-circuits as soon as a
     *     second board appears.
     * Replaces the previous blind [delay] which paid the full 2 s even
     * when only one board was present from the first packet onward.
     */
    private suspend fun awaitBoardsForAutoConnect(): List<DiscoveredBoard> {
        // Phase 1: wait for the first board *from an active scan*. The
        // isScanning gate is critical — without it, a stale
        // discoveredBoards list from a previous scan in this session
        // would resolve `.first { isNotEmpty }` immediately and trigger
        // a wrong-board auto-connect (or an empty-bail if the stale
        // list happens to be empty + we race the new scan start).
        val gated = withTimeoutOrNull(SETTLING_WINDOW_MS) {
            combine(bleScanner.isScanning, bleScanner.discoveredBoards) { scanning, boards ->
                scanning to boards
            }.first { (scanning, boards) -> scanning && boards.isNotEmpty() }
        }
        if (gated == null) {
            Log.i("BleConnectionVM", "awaitBoardsForAutoConnect: timeout, no board seen during active scan")
            return emptyList()
        }
        // Phase 2: short sibling cool-down (short-circuits on a 2nd board).
        val finalSet = withTimeoutOrNull(SIBLING_WINDOW_MS) {
            bleScanner.discoveredBoards.first { it.size >= 2 }
        } ?: bleScanner.discoveredBoards.value
        Log.i("BleConnectionVM", "awaitBoardsForAutoConnect: settled with ${finalSet.size} board(s)")
        return finalSet
    }

    /**
     * Waits for the board an automatic flow may connect to — see
     * [BoardConnectFlowPolicy.automaticTarget]. The remembered controller gets
     * [REMEMBERED_BOARD_WAIT_MS] to re-advertise; then the settled scan decides.
     */
    private suspend fun awaitAutomaticTarget(): DiscoveredBoard? {
        val activeBrand = BoardBrand.fromWire(userPreferences.boardBrand.first())
        val remembered = _state.value.boardToReconnect?.takeIf { it.boardBrand == activeBrand }
        // By serial where it has one: the address it had last time may have changed.
        fun List<DiscoveredBoard>.known() = firstOrNull { !it.isCruxRelay && remembered?.isBoard(it.boardBrand, it.serial, it.address) == true }
        if (remembered != null) {
            withTimeoutOrNull(REMEMBERED_BOARD_WAIT_MS) { bleScanner.discoveredBoards.first { it.known() != null } }
        }
        val boards = awaitBoardsForAutoConnect()
        return BoardConnectFlowPolicy.automaticTarget(boards, activeBrand, boards.known()?.address ?: remembered?.address)
            // Being the only one in sight does not make it the right one.
            ?.takeIf { _state.value.mayTakeUnasked(it) }
    }

    /**
     * Narrow [boards] to those matching the ACTIVE board's brand, falling back
     * to the full list when none match. Auto-connect previously took any
     * discovered board by discovery order — in a gym with e.g. a MoonBoard
     * next to a Kilter (or a neighbour's Tension in BLE range) it could
     * silently grab the wrong wall, and every later send then fails with a
     * brand mismatch that never explains the connection itself is wrong.
     */
    private suspend fun preferActiveBrand(boards: List<DiscoveredBoard>): List<DiscoveredBoard> {
        val activeBrand = BoardBrand.fromWire(userPreferences.boardBrand.first())
        return boards.filter { it.boardBrand == activeBrand }.ifEmpty { boards }
    }

    /**
     * Scan with auto-connect on single result. Uses [awaitBoardsForAutoConnect]
     * — fast when one board is present (typically ~discovery + ~600 ms cool-down,
     * was always a blind 2 s). Outcomes:
     *  - exactly 1 board → connect to it.
     *  - 2+ boards → leave the list visible for manual pick.
     *  - 0 boards → keep scanning, fall back to manual pick after the user waits.
     */
    fun startScanWithAutoConnect(preferSelectedBrand: Boolean = true) {
        autoConnectScanJob?.cancel()
        _state.update { it.copy(isAutoConnectScan = true) }
        scanStartJob?.cancel()
        autoConnectScanJob = viewModelScope.safeLaunch(TAG) {
            // The wait for a board counts from the search, not from the tap.
            startScanNow()
            val boards = awaitBoardsForAutoConnect()
            val s = _state.value
            // Bail out if state changed during the wait: user disconnected the
            // sheet, scan stopped, or a connect already happened in another
            // thread.
            if (s.connectionState != ConnectionState.DISCONNECTED || !s.isScanning) {
                _state.update { it.copy(isAutoConnectScan = false) }
                return@safeLaunch
            }
            val candidates = if (preferSelectedBrand) preferActiveBrand(boards) else boards.filterNot { it.isCruxRelay }
            val target = BoardConnectFlowPolicy.autoConnectTarget(candidates)
            if (target != null) {
                Log.i(
                    "BleConnectionVM",
                    "auto-connect: single ${target.boardBrand} board ${target.address}, connecting"
                )
                connectToBoard(target)
            } else {
                Log.i("BleConnectionVM", "auto-connect: ${candidates.size} candidate boards (${boards.size} discovered), leaving manual pick")
            }
            _state.update { it.copy(isAutoConnectScan = false) }
        }
    }

    fun stopScan() {
        scanStartJob?.cancel()
        autoConnectScanJob?.cancel()
        _state.update { it.copy(isAutoConnectScan = false) }
        bleScanner.stopScan()
        // Restart nearby scanner if it was stopped for the board scan
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            nearbyClimbScanner.startScan(clearExisting = false)
        }
    }

    /** Stop discovery owned by a dismissed picker, without interrupting a
     * connect or the post-connect controller-capacity probe. */
    fun onConnectionSheetDismissed() {
        if (_state.value.connectionState == ConnectionState.DISCONNECTED && _state.value.isScanning) {
            stopScan()
        }
        // A failed direct attempt is about this moment, not about the board:
        // the next time the sheet opens the climber may well be standing in
        // front of the wall, so try it again rather than going straight to a
        // location prompt.
        directReconnectJob?.cancel()
        directReconnectJob = null
        _state.update { it.copy(directReconnectInFlight = false, directReconnectFailed = false) }
    }

    /** Joins the exact session selected by the user; multiple nearby hosts stay unambiguous. */
    fun joinNearbySession(session: NearbySession) {
        val device = session.device
        if (device != null) {
            boardSessionManager.startSession()
            sessionGattBridge.joinSession(device)
        } else {
            Log.w(TAG, "joinNearbySession: selected session has no connectable device")
        }
    }

    fun connectToBoard(board: DiscoveredBoard, maxAttempts: Int = DEFAULT_CONNECT_ATTEMPTS) {
        if (bleConnection.connectionState.value != ConnectionState.DISCONNECTED) return
        pendingBoard = board
        scanStartJob?.cancel()
        bleScanner.stopScan()
        bleConnection.connect(board.withKnownCapacity(), maxAttempts)
    }

    /**
     * Carries an established "accepts several clients" over to a board that
     * came from a scan.
     *
     * A scan result knows nothing about capacity, so connecting through the
     * picker used to throw away what an earlier connection had already proven
     * and left the board looking exclusive again until the next observation
     * happened to succeed. The remembered board holds the answer; match it by
     * address, since the same brand may cover several walls.
     */
    private fun DiscoveredBoard.withKnownCapacity(): DiscoveredBoard {
        if (advertisesWhileConnected != null || isCruxRelay) return this
        val known = _state.value.rememberedBoards.firstOrNull {
            it.boardBrand == boardBrand && it.address.equals(address, ignoreCase = true)
        }?.advertisesWhileConnected ?: return this
        return copy(advertisesWhileConnected = known)
    }

    /**
     * Android ≤ 11 entry point: reach for the remembered controller before
     * anyone is asked for location access.
     *
     * A direct GATT connect needs no scan, so this costs the user nothing. If
     * the board answers, the whole location question never comes up; if it does
     * not, [BleConnectionState.directReconnectFailed] hands the sheet over to
     * discovery, which is the point at which asking for location is honest.
     *
     * Two attempts: Android 9's first address-only connect often fails with a
     * transient status 133. Three would take ~32 s to conclude "not here";
     * two absorb that legacy-stack hiccup while keeping the fallback bounded.
     *
     * [board] is a remembered board the climber picked; null = the one used last.
     */
    fun tryRememberedControllerFirst(board: RememberedBoardController? = null) {
        val s = _state.value
        if (s.directReconnectInFlight || s.connectionState != ConnectionState.DISCONNECTED) return
        // The sheet is open and warns, so a board that does not fit is still better than none.
        val remembered = board ?: s.boardToReconnect ?: s.rememberedBoardsOfActiveBrand.firstOrNull() ?: run {
            _state.update { it.copy(directReconnectFailed = true) }
            return
        }
        directReconnectJob?.cancel()
        _state.update { it.copy(directReconnectInFlight = true, directReconnectFailed = false) }
        directReconnectJob = viewModelScope.safeLaunch(TAG) {
            try {
                connectToBoard(
                    remembered.toDiscoveredBoard(),
                    maxAttempts = DIRECT_RECONNECT_ATTEMPTS,
                )
                val outcome = withTimeoutOrNull(DIRECT_RECONNECT_TIMEOUT_MS) {
                    bleConnection.connectionState.first { it != ConnectionState.CONNECTING }
                }
                val connected = outcome == ConnectionState.CONNECTED ||
                    outcome == ConnectionState.SENDING
                Log.i(TAG, "direct reconnect to ${remembered.address}: connected=$connected")
                _state.update {
                    it.copy(directReconnectInFlight = false, directReconnectFailed = !connected)
                }
            } catch (e: CancellationException) {
                _state.update { it.copy(directReconnectInFlight = false) }
                throw e
            }
        }
    }

    /** Give up on the remembered controller and go to discovery. */
    fun abandonDirectReconnect() {
        directReconnectJob?.cancel()
        directReconnectJob = null
        if (bleConnection.connectionState.value == ConnectionState.CONNECTING) {
            bleConnection.disconnect()
        }
        _state.update { it.copy(directReconnectInFlight = false, directReconnectFailed = true) }
    }

    /**
     * Reuses the active board family's last successful physical-controller
     * descriptor. This is a direct GATT connect and intentionally performs no
     * discovery scan; on Android 8-11 it therefore needs no location access.
     * Nobody is asked here, so only a board that fits what the app is set to.
     */
    fun reconnectRememberedBoard() {
        checkState()
        if (!_state.value.hasConnectionPermission) return
        val remembered = _state.value.boardToReconnect ?: return
        connectToBoard(remembered.toDiscoveredBoard())
    }

    /**
     * Whether the currently-connected board is a MoonBoard (FEAT-027).
     * Derived from the advertising name — MoonBoard advertises a bare
     * "MoonBoard…" name, Aurora boards a Kilter-style parsed name. Used by
     * the connection sheet to brand-label the connected device.
     */
    fun isConnectedBoardMoonBoard(): Boolean {
        val name = _state.value.connectedBoardName ?: return false
        return bleScanner.isMoonBoardName(name)
    }

    /**
     * The climber's own "Disconnect". On a Quantum board the climbs this phone
     * has lit go off first: the controller keeps a route for its whole play
     * time (31 minutes unless the gym changed it), and one left behind holds a
     * place and its holds against everybody still climbing. eWalls does the
     * same. A PaintBox picture stays, and so does everything when the link
     * drops by itself: only this button is the climber leaving.
     */
    fun disconnect() {
        if (disconnectingJob?.isActive == true) return
        if (bleConnection.connectedBoardBrand.value != BoardBrand.QUANTUM ||
            boardLayerManager.state.value.layers.none {
                it.ownedByThisInstallation && it.confirmedRouteUuid != null
            }
        ) {
            bleConnection.disconnect()
            return
        }
        _state.update { it.copy(turningOffBeforeDisconnect = true) }
        disconnectingJob = viewModelScope.launch {
            try {
                // A board that does not answer must not keep the climber connected.
                withTimeoutOrNull(TURN_OFF_BEFORE_DISCONNECT_MS) {
                    runCatching { bleConnection.turnOffOwnQuantumClimbs(boardLayerManager) }
                        .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
                }
            } finally {
                _state.update { it.copy(turningOffBeforeDisconnect = false) }
                bleConnection.disconnect()
            }
        }
    }

    private var disconnectingJob: Job? = null

    private var disconnectTimeoutJob: Job? = null
    private var autoConnectJob: Job? = null
    private var autoConnectScanJob: Job? = null
    private var scanStartJob: Job? = null
    private var directReconnectJob: Job? = null
    private var disconnectCooldownUntil = 0L
    /** Set after accepting a remote disconnect — suppresses the dialog until next connect. */
    private var suppressDisconnectDialog = false

    fun requestDisconnect() {
        climbAdvertiser.advertiseDisconnectRequest()
        _state.update { it.copy(
            isRequestingDisconnect = true,
            disconnectRequestNoResponse = false
        ) }

        // Watch nearby advertising and wait until no sender still owns an
        // active connection. LastClimb is metadata from an already-released
        // connection; its retention flag separately says whether LEDs remain.
        autoConnectJob?.cancel()
        autoConnectJob = viewModelScope.safeLaunch(TAG) {
            nearbyClimbScanner.nearbyClimbs.first { climbs ->
                climbs.none { !it.isLastClimb } && _state.value.isRequestingDisconnect
            }
            // Other user disconnected (stopped advertising) — now connect to
            // the board we were waiting for, not whatever advertises first.
            disconnectTimeoutJob?.cancel()
            climbAdvertiser.endDisconnectRequest()
            bleScanner.startScan()
            val board = awaitAutomaticTarget()
            _state.update { it.copy(
                isRequestingDisconnect = false,
                disconnectRequestNoResponse = false
            ) }
            if (board == null) {
                // Several walls and none remembered: the list stays up, the
                // climber picks. The scan keeps running for that list.
                Log.i(TAG, "requestDisconnect: no unambiguous board, leaving the list")
                return@safeLaunch
            }
            bleScanner.stopScan()
            connectToBoard(board)
        }

        // Over after 20s without a response, or at once when the other phone keeps the board.
        disconnectTimeoutJob?.cancel()
        disconnectTimeoutJob = viewModelScope.safeLaunch(TAG) {
            withTimeoutOrNull(20_000L) { nearbyClimbScanner.disconnectResponses.first { accepted -> !accepted } }
            climbAdvertiser.endDisconnectRequest()
            autoConnectJob?.cancel()
            bleScanner.stopScan()
            _state.update { it.copy(
                isRequestingDisconnect = false,
                disconnectRequestNoResponse = false
            ) }
        }
    }

    fun dismissDisconnectNoResponse() {
        _state.update { it.copy(disconnectRequestNoResponse = false) }
    }

    fun acceptRemoteDisconnect() {
        if (BoardControllerProfiles.forBoard(_state.value.connectedBoard)
                .connectionCapacity != BoardConnectionCapacity.SINGLE
        ) {
            dismissDisconnectRequest()
            climbAdvertiser.advertiseDisconnectResponse(accepted = false)
            return
        }
        _state.update { it.copy(showDisconnectRequestDialog = false) }
        suppressDisconnectDialog = true
        disconnectCooldownUntil = System.currentTimeMillis() + 30_000L
        climbAdvertiser.advertiseDisconnectResponse(accepted = true)
        bleConnection.disconnect()
        // Don't call stopAdvertising() here — the connection state collector calls
        // onBoardDisconnected() when DISCONNECTED fires, which transitions to
        // LAST_CLIMB advertising (keeping the last boulder visible to nearby users).
    }

    fun dismissDisconnectRequest() {
        _state.update { it.copy(showDisconnectRequestDialog = false) }
        disconnectCooldownUntil = System.currentTimeMillis() + 30_000L
    }

    /**
     * Waits for the board to become vacant (no active climb connections), then scans + connects.
     * Called automatically when entering a session (HOST or PARTICIPANT) while not connected.
     * For HOST: the disconnect request was already sent by [SessionGattBridge.startSharing].
     * For PARTICIPANT: connects to the board for LED control after GATT join succeeds.
     */
    private fun startAutoConnectForSession() {
        Log.d(TAG, "startAutoConnectForSession: connectionState=${_state.value.connectionState}")
        if (_state.value.connectionState != ConnectionState.DISCONNECTED) {
            Log.d(TAG, "startAutoConnectForSession: already connected, skipping")
            return
        }
        autoConnectJob?.cancel()
        autoConnectJob = viewModelScope.safeLaunch(TAG) {
            Log.d(TAG, "startAutoConnectForSession: waiting for board to become vacant")
            nearbyClimbScanner.nearbyClimbs.first { climbs ->
                val vacant = climbs.none {
                    !it.isLastClimb && !it.supportsConcurrentConnections
                }
                Log.d(TAG, "startAutoConnectForSession: nearbyClimbs=${climbs.size}, " +
                    "activeClimbs=${climbs.count { !it.isLastClimb }}, vacant=$vacant")
                vacant
            }
            val currentRole = sessionQueueManager.state.value.role
            if (currentRole == SessionRole.NONE) {
                Log.d(TAG, "startAutoConnectForSession: role is NONE, aborting")
                return@safeLaunch
            }
            if (_state.value.connectionState != ConnectionState.DISCONNECTED) {
                Log.d(TAG, "startAutoConnectForSession: connected while waiting, aborting")
                return@safeLaunch
            }
            Log.d(TAG, "startAutoConnectForSession: board vacant, awaiting GATT close then scanning")
            bleConnection.awaitGattClosed()
            bleScanner.startScan()
            // The session projects onto the active board; grabbing whatever
            // advertised first could light a different wall.
            val board = awaitAutomaticTarget() ?: run {
                Log.i(TAG, "startAutoConnectForSession: no unambiguous board, leaving the list")
                return@safeLaunch
            }
            bleScanner.stopScan()
            Log.d(TAG, "startAutoConnectForSession: found board '${board.displayName}', connecting")
            connectToBoard(board)
        }
        // Timeout: stop trying after 30s
        disconnectTimeoutJob?.cancel()
        disconnectTimeoutJob = viewModelScope.safeLaunch(TAG) {
            delay(30_000L)
            autoConnectJob?.cancel()
            bleScanner.stopScan()
        }
    }

}

private fun BleConnectionState.kilterSerials(): Set<String> =
    (discoveredBoards.map { it.boardBrand to it.serial } + rememberedBoards.map { it.boardBrand to it.serial } +
        listOfNotNull(connectedBoard?.let { it.boardBrand to it.serial }))
        .filter { (brand, serial) -> brand == BoardBrand.KILTER && serial.isNotBlank() }
        .mapTo(mutableSetOf()) { (_, serial) -> boardSerialKey(serial) }

private data class ActiveBoardPrefs(
    val brand: BoardBrand,
    val addresses: Map<BoardBrand, String>,
    val boards: List<RememberedBoardController>,
    val setup: BoardSetup?,
)
