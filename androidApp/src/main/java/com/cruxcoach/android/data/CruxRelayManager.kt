package com.cruxcoach.android.data

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertisingSetCallback
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.cruxcoach.android.R
import com.cruxcoach.android.ble.BoardBleConnection
import com.cruxcoach.android.ble.BoardConnectionOwner
import com.cruxcoach.android.ble.BlePermissionHelper
import com.cruxcoach.android.ble.ClimbBleAdvertiser
import com.cruxcoach.android.ble.ConnectionState
import com.cruxcoach.android.ble.DiscoveredBoard
import com.cruxcoach.android.ble.GattConnectionEvent
import com.cruxcoach.android.ble.RelayGattServer
import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.domain.relay.RelayBoardName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Why the relay failed or stopped — mapped to localized strings in the UI
 *  (FEAT-044 §12: never fail silently). */
enum class RelayError {
    SERVER_START_FAILED,
    ADVERTISE_FAILED,
    NAME_SET_FAILED,

    /** The phone already carries a CruxCoach sharing name this app did not set
     *  (another CruxCoach app shares, or an earlier name never came back). */
    NAME_IN_USE,

    /** The phone connected to a car, so sharing ended (see [RelayCarPolicy]).
     *  Not a failure: shown as the reason, and sharing does not restart on its
     *  own while that car stays connected. */
    STOPPED_FOR_CAR,
    BOARD_LOST,
    UNSUPPORTED_BOARD,

    /**
     * A relayed climb was accepted from the guest and then refused by the
     * board, with the link still up. Reported but not fatal: the guest's app
     * has already been told the write succeeded, so without this the wall
     * simply stayed dark on both sides of a relay that looked healthy.
     */
    FORWARD_FAILED,
}

data class CruxRelayState(
    val enabled: Boolean = false,
    val advertising: Boolean = false,
    val clientCount: Int = 0,
    val advertisedName: String? = null,
    val boardName: String? = null,
    val error: RelayError? = null,
    /** Raw technical detail for [error] (log-grade, appended to the message). */
    val errorDetail: String? = null,
    /** The one-time Bluetooth-name/non-affiliation disclosure is app-global,
     * so this state is rendered at the navigation root, not only in the
     * connection sheet. */
    val pendingDisclosure: Boolean = false,
    /** Sharing was stopped from the notification: automatic sharing waits for the next board connection. */
    val stoppedForConnection: Boolean = false,
)

/**
 * CruxRelay orchestration (FEAT-044): CruxCoach fronts the real board so
 * official-Kilter-app users can send climbs through it, transparently.
 *
 * Runs the board-emulation [RelayGattServer] + advertises the board's
 * 4488B571 UUID under a transparent [RelayBoardName]. A completed climb is
 * forwarded byte-faithfully to the real board via [BoardBleConnection.sendRawChunks]
 * (last-write-wins; the board's own writeMutex + one send-per-climb keep whole
 * climbs atomic). Queue and relay have independent lifecycles; the narrow
 * [BoardProjectionCoordinator] notification only prevents stale projection UI.
 *
 * The advertised name is the phone's GLOBAL, persistent Bluetooth name (no
 * per-advertiser API). [RelayAdapterNameGuard] lends it for exactly as long as
 * the relay advertises and gives it back on every path, abrupt ones included.
 *
 * NOTE: behaviour is validated on-device only (official app + real board) — see
 * docs/specs/0.2.2/FEAT-044 §10.
 */
class CruxRelayManager(
    private val context: Context,
    private val relayServer: RelayGattServer,
    private val advertiser: ClimbBleAdvertiser,
    private val bleConnection: BoardBleConnection,
    private val projectionCoordinator: BoardProjectionCoordinator,
    private val userPreferences: UserPreferences,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main),
    adapterProvider: () -> BluetoothAdapter? = {
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
    },
    /** The app shares one guard (see AppModule); tests get their own. */
    private val nameGuard: RelayAdapterNameGuard =
        RelayAdapterNameGuard(context, adapterProvider, scope),
) {
    companion object {
        private const val TAG = "CruxRelay/Manager"
        internal const val PREFS = RelayAdapterNameGuard.PREFS
        internal const val KEY_NAME_DIRTY = RelayAdapterNameGuard.KEY_NAME_DIRTY
        internal const val KEY_ORIGINAL_NAME = RelayAdapterNameGuard.KEY_ORIGINAL_NAME
        private const val ADVERTISE_START_TIMEOUT_MS = 3_000L
    }

    private val _state = MutableStateFlow(CruxRelayState())
    val state: StateFlow<CruxRelayState> = _state.asStateFlow()
    // Not persisted: this is runtime state, rebuilt on every process from the
    // board link and the user's standing choice. A lost board still turns it
    // off — sharing never outlives the connection it belongs to.
    private val enabledFlow = MutableStateFlow(false)

    private var running = false
    private var forwardJob: Job? = null
    private var eventJob: Job? = null
    /** Climb identification for the most recent relayed write; see forwardJob. */
    private var identifyJob: Job? = null
    private var disclosureJob: Job? = null
    /** Board identity for the disclosure currently shown. A consent answer
     * must never carry across a disconnect/reconnect to a different wall. */
    private var pendingDisclosureBoardAddress: String? = null
    /** A cancelled automatic disclosure, or a stop from the notification, stays for this
     * physical connection. Board writes briefly transition CONNECTED -> SENDING ->
     * CONNECTED and must not turn that transition into another prompt or start. */
    private var autoDisclosureDismissedBoardAddress: String? = null
    private var pendingDisclosureIsAutomatic = false
    /** Set when the caller showed the disclosure inline, so the deliberate tap is the consent. */
    private var disclosureShownInline = false
    /** A car this process saw connect and not yet disconnect. */
    private var connectedCar: String? = null
    private val carReceiver = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(receiverContext: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            val device = IntentCompat.getParcelableExtra(
                intent,
                BluetoothDevice.EXTRA_DEVICE,
                BluetoothDevice::class.java,
            ) ?: return
            val address = runCatching { device.address }.getOrNull() ?: return
            when (action) {
                BluetoothDevice.ACTION_ACL_CONNECTED -> onBluetoothDevice(
                    address,
                    // Unknown without the permission: then nothing happens.
                    runCatching { device.bluetoothClass?.deviceClass }.getOrNull(),
                    connected = true,
                )
                BluetoothDevice.ACTION_ACL_DISCONNECTED ->
                    onBluetoothDevice(address, null, connected = false)
            }
        }
    }
    init {
        // Exported on purpose: these come from the Bluetooth process, which a
        // not-exported receiver never hears; both are protected broadcasts.
        ContextCompat.registerReceiver(
            context,
            carReceiver,
            IntentFilter().apply {
                addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
                addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            },
            ContextCompat.RECEIVER_EXPORTED,
        )
        // The phone carries the sharing name only while the relay runs on a
        // connected board. Whenever sharing is off or the board link is not up,
        // whatever the reason, the name goes back: also one a previous run left
        // behind, and one an interrupted stop never returned. Free when nothing
        // is out.
        scope.launch {
            combine(enabledFlow, bleConnection.connectionState) { enabled, st ->
                !enabled || st !in setOf(ConnectionState.CONNECTED, ConnectionState.SENDING)
            }.distinctUntilChanged().collect { mustNotShare ->
                if (mustNotShare) nameGuard.returnUnless { running }
            }
        }
        // The relay runs only while enabled AND the real board link is up
        // (WAIT_BEFORE_ADVERTISE). A falling board link disables sharing
        // entirely, so it never outlives the connection it was started for.
        scope.launch {
            combine(enabledFlow, bleConnection.connectionState) { enabled, st ->
                enabled to st
            }.collect { (enabled, st) -> reconcile(enabled, st) }
        }
        // What went wrong with one board says nothing about the next. Only a car that
        // is still connected keeps its reason: it holds sharing back there too.
        scope.launch {
            bleConnection.connectionState.collect { st ->
                if (st == ConnectionState.DISCONNECTED &&
                    (_state.value.error != RelayError.STOPPED_FOR_CAR || connectedCar == null)
                ) clearError()
            }
        }
        // The capacity probe updates the live descriptor a few seconds after
        // connect. Observe it independently so an already-running relay or an
        // in-flight disclosure is withdrawn as soon as it proves unnecessary.
        scope.launch {
            bleConnection.connectedBoardDescriptor.collect { board ->
                if (bleConnection.connectionState.value == ConnectionState.CONNECTED) {
                    when (BoardRelayPolicy.availability(board)) {
                        BoardRelayAvailability.MULTI_CONNECT_NOT_NEEDED -> {
                            if (running) stopRelay()
                            settleMultiConnectCapacity()
                        }
                        BoardRelayAvailability.AVAILABLE -> {
                            // A fresh controller is UNKNOWN for the brief
                            // post-connect capacity probe. Do not flash a relay
                            // disclosure that becomes a no-op as soon as the
                            // same controller proves multi-connect. A completed
                            // single-connect observation re-enters here with
                            // `advertisesWhileConnected == false`.
                            if (board?.advertisesWhileConnected != null &&
                                !userPreferences.relayManualStart.first()
                            ) {
                                requestAutomaticEnable()
                            }
                        }
                        else -> Unit
                    }
                }
            }
        }
        // Normal mode follows the physical board connection. Users who opt in
        // to manual start keep the explicit button in the connection sheet.
        scope.launch {
            combine(
                userPreferences.relayManualStart,
                bleConnection.connectionState,
            ) { manual, st ->
                when {
                    manual -> false
                    st == ConnectionState.CONNECTED -> true
                    // SENDING is the same board link in the middle of the host's own
                    // write: no reason to start and none to stop. Read as "board gone",
                    // every climb the host lit stopped the relay and dropped its guests,
                    // and with no guest left the host's send mode fell back to the
                    // single-connection one.
                    st == ConnectionState.SENDING -> null
                    else -> false
                }
            }
                .distinctUntilChanged()
                .collect { shouldShare ->
                    when (shouldShare) {
                        true -> if (!enabledFlow.value) requestAutomaticEnable()
                        false -> {
                            // The switch is authoritative: switching it off stops sharing right
                            // away, and a lost board link stops it too.
                            if (bleConnection.connectionState.value == ConnectionState.DISCONNECTED) {
                                autoDisclosureDismissedBoardAddress = null
                                _state.update { it.copy(stoppedForConnection = false) }
                            }
                            disable()
                        }
                        null -> Unit
                    }
                }
        }
    }

    /** The sole start entry point for manual, automatic and permission-retry
     * paths. No caller can enable transport before the persisted disclosure. */
    fun requestEnable() = requestEnable(disclosureShown = false)

    private fun requestEnable(disclosureShown: Boolean) {
        autoDisclosureDismissedBoardAddress = null
        _state.update { it.copy(stoppedForConnection = false) }
        pendingDisclosureIsAutomatic = false
        // Bound to this very request: an early rejection must not leave a consent behind.
        disclosureShownInline = disclosureShown
        requestEnableInternal()
    }

    /** Manual start from a surface that displays the disclosure text itself: the tap is the
     *  one-time consent, so no separate dialog is needed. */
    fun requestEnableWithShownDisclosure() = requestEnable(disclosureShown = true)

    /** Whether the one-time disclosure was accepted; drives the inline info card. */
    val disclosureSeen get() = userPreferences.relayDisclosureSeen

    /** False means sharing follows the board connection (after the one-time consent). */
    val manualStart get() = userPreferences.relayManualStart

    /** The one control the sharing surfaces offer. Switching it on is the informed consent —
     *  the disclosure sits directly above the switch — and starts sharing on the connected
     *  board straight away; switching it off stops it and keeps it off. */
    fun setSharingEnabled(enabled: Boolean) {
        scope.launch {
            if (enabled) {
                userPreferences.setRelayDisclosureSeen()
                autoDisclosureDismissedBoardAddress = null
                userPreferences.setRelayManualStart(false)
                if (!enabledFlow.value) requestEnableWithShownDisclosure()
            } else {
                userPreferences.setRelayManualStart(true)
                _state.update { it.copy(stoppedForConnection = false) }
                disable()
            }
        }
    }

    private fun requestAutomaticEnable() {
        val board = bleConnection.connectedBoard ?: return
        val address = board.address
        if (autoDisclosureDismissedBoardAddress == address) return
        // Sharing ended because the phone is in a car: not again on its own while
        // that car is connected. A deliberate "share" by the user still works.
        if (connectedCar != null) return
        // When scanning is available, BoardCapacityProbe will shortly replace
        // UNKNOWN with authoritative true/false evidence. Waiting prevents a
        // multi-connect wall from showing a consent dialog whose confirm action
        // must then be rejected. If probing is impossible, preserve the safe
        // historical fallback: UNKNOWN is treated as an exclusive controller.
        if (board.advertisesWhileConnected == null &&
            BlePermissionHelper.wantsCapacityProbe(
                capacityKnown = false,
                hasScanPermission = BlePermissionHelper.hasScanPermission(context),
                locationEnabled = BlePermissionHelper.isLocationServicesEnabled(context),
            )
        ) return
        pendingDisclosureIsAutomatic = true
        disclosureShownInline = false
        requestEnableInternal()
    }

    private fun requestEnableInternal() {
        val board = bleConnection.connectedBoard ?: return
        val availability = BoardRelayPolicy.availability(board)
        if (availability == BoardRelayAvailability.MULTI_CONNECT_NOT_NEEDED) {
            settleMultiConnectCapacity()
            return
        }
        if (bleConnection.connectionState.value != ConnectionState.CONNECTED ||
            availability != BoardRelayAvailability.AVAILABLE) {
            // Nobody asked for it when sharing only follows the connection.
            if (!pendingDisclosureIsAutomatic) rejectEnable(RelayError.UNSUPPORTED_BOARD)
            return
        }
        val expectedAddress = board.address
        disclosureJob?.cancel()
        pendingDisclosureBoardAddress = null
        _state.update { it.copy(pendingDisclosure = false) }
        disclosureJob = scope.launch {
            val seen = userPreferences.relayDisclosureSeen.first()
            val currentBoard = bleConnection.connectedBoard
            if (bleConnection.connectionState.value != ConnectionState.CONNECTED ||
                currentBoard?.address != expectedAddress ||
                BoardRelayPolicy.availability(currentBoard) != BoardRelayAvailability.AVAILABLE
            ) return@launch
            if (seen) enableInternal()
            else if (pendingDisclosureIsAutomatic) {
                // Never interrupt with an unprompted consent: automatic sharing simply waits
                // until the user has started sharing once from the connection sheet.
                return@launch
            } else if (disclosureShownInline) {
                disclosureShownInline = false
                userPreferences.setRelayDisclosureSeen()
                enableInternal()
            } else {
                pendingDisclosureBoardAddress = expectedAddress
                _state.update {
                    it.copy(
                        enabled = false,
                        pendingDisclosure = true,
                        error = null,
                        errorDetail = null,
                    )
                }
            }
        }
    }

    /** Persist first, then revalidate the exact connected board before the
     * transport can become enabled. */
    fun confirmDisclosureAndEnable() {
        if (!_state.value.pendingDisclosure) return
        val expectedAddress = pendingDisclosureBoardAddress ?: return
        pendingDisclosureBoardAddress = null
        _state.update { it.copy(pendingDisclosure = false) }
        disclosureJob?.cancel()
        disclosureJob = scope.launch {
            userPreferences.setRelayDisclosureSeen()
            val board = bleConnection.connectedBoard
            if (bleConnection.connectionState.value == ConnectionState.CONNECTED &&
                board?.address == expectedAddress &&
                BoardRelayPolicy.availability(board) == BoardRelayAvailability.AVAILABLE
            ) {
                enableInternal()
            }
        }
    }

    fun dismissDisclosure() {
        autoDisclosureDismissedBoardAddress = pendingDisclosureBoardAddress
        disclosureJob?.cancel()
        disclosureJob = null
        pendingDisclosureBoardAddress = null
        _state.update { it.copy(pendingDisclosure = false) }
    }

    /** The notification's "Stop sharing": ends sharing and keeps automatic sharing from starting it again
     * on this board connection, which the host's next send would otherwise do (it passes CONNECTED again).
     * A new connection, or the user's own "share", starts sharing as usual. */
    fun stopForThisConnection() {
        autoDisclosureDismissedBoardAddress = bleConnection.connectedBoard?.address
        disable()
        _state.update { it.copy(stoppedForConnection = true) }
    }

    /** One-tap stop used by every UI/service surface. */
    fun disable() {
        disclosureJob?.cancel()
        disclosureJob = null
        pendingDisclosureBoardAddress = null
        _state.update { it.copy(pendingDisclosure = false) }
        disableInternal()
    }

    private fun enableInternal() {
        pendingDisclosureBoardAddress = null
        enabledFlow.value = true
        _state.update {
            it.copy(
                pendingDisclosure = false,
                error = null,
                errorDetail = null,
            )
        }
    }

    private fun disableInternal() {
        enabledFlow.value = false
    }

    fun clearError() {
        _state.update { it.copy(error = null, errorDetail = null) }
    }

    /**
     * A Bluetooth device connected or disconnected. A car ends sharing at once
     * and with it the borrowed name; headphones, speakers and devices of
     * unknown class change nothing ([RelayCarPolicy]).
     */
    internal fun onBluetoothDevice(address: String, deviceClass: Int?, connected: Boolean) {
        if (!connected) {
            if (connectedCar.equals(address, ignoreCase = true)) connectedCar = null
            return
        }
        if (!RelayCarPolicy.isCar(deviceClass)) return
        connectedCar = address
        if (!enabledFlow.value && !running) return
        Log.i(TAG, "Phone connected to a car: sharing ends")
        disable()
        _state.update { it.copy(error = RelayError.STOPPED_FOR_CAR, errorDetail = null) }
    }

    private suspend fun reconcile(
        enabled: Boolean,
        boardState: ConnectionState,
    ) {
        _state.update { it.copy(enabled = enabled) }
        val board: DiscoveredBoard? = bleConnection.connectedBoard
        val availability = BoardRelayPolicy.availability(board)
        if (boardState == ConnectionState.CONNECTED &&
            availability == BoardRelayAvailability.MULTI_CONNECT_NOT_NEEDED
        ) {
            // The observation may arrive while transport startup or the
            // disclosure is already in flight. Settle every such race as a
            // normal capability result, never as a relay failure.
            if (running) stopRelay()
            settleMultiConnectCapacity()
            return
        }
        // Only front the board while actually CONNECTED to it. (SENDING is a
        // transient connected sub-state during a write — neither starts nor
        // stops the relay, so a relayed send never tears itself down.)
        if (enabled && boardState == ConnectionState.CONNECTED && !running) {
            when (availability) {
                BoardRelayAvailability.AVAILABLE -> startRelay()
                BoardRelayAvailability.MULTI_CONNECT_NOT_NEEDED ->
                    settleMultiConnectCapacity()
                BoardRelayAvailability.UNSUPPORTED_PROTOCOL,
                BoardRelayAvailability.RELAY_ENDPOINT,
                ->
                    rejectEnable(RelayError.UNSUPPORTED_BOARD)
                BoardRelayAvailability.NO_BOARD -> Unit
            }
        } else if (running &&
            (!enabled || boardState !in setOf(ConnectionState.CONNECTED, ConnectionState.SENDING))
        ) {
            stopRelay()
            if (boardState !in setOf(ConnectionState.CONNECTED, ConnectionState.SENDING) && enabled) {
                // Board loss while sharing: hard-disable so a later reconnect
                // never re-activates sharing without a fresh user action, and
                // surface the loss (never silent — §12). The persistent FGS
                // notification dies with enabled=false, so leave a final
                // auto-dismissible one for background users.
                disableInternal()
                _state.update { it.copy(enabled = false, boardName = null, error = null, errorDetail = null) }
            }
        }
    }

    private fun settleMultiConnectCapacity() {
        disclosureJob?.cancel()
        disclosureJob = null
        pendingDisclosureBoardAddress = null
        disableInternal()
        _state.update {
            it.copy(
                enabled = false,
                boardName = null,
                error = null,
                errorDetail = null,
            )
        }
    }

    private fun rejectEnable(error: RelayError) {
        pendingDisclosureBoardAddress = null
        enabledFlow.value = false
        _state.update {
            it.copy(enabled = false, pendingDisclosure = false, error = error, errorDetail = null)
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun startRelay() {
        val board = bleConnection.connectedBoard
        if (board == null) {
            Log.w(TAG, "startRelay: no connected board descriptor")
            rejectEnable(RelayError.UNSUPPORTED_BOARD)
            return
        }
        // ADVERTISE can be missing even though SCAN and CONNECT were already
        // granted. Fail before renaming the adapter or opening a GATT server;
        // the root UI observes this precise result, shows Android's runtime
        // permission dialog, and retries after a grant.
        if (!BlePermissionHelper.hasAdvertisingPermission(context)) {
            Log.w(TAG, "startRelay: Bluetooth advertising permission missing")
            enabledFlow.value = false
            _state.update {
                it.copy(
                    enabled = false,
                    advertising = false,
                    error = RelayError.ADVERTISE_FAILED,
                    errorDetail = "no permission",
                )
            }
            return
        }
        running = true

        // 1) Borrow the phone's name for the transparent board name (recorded
        // first, crash-safe). An unset name would advertise the relay under the
        // phone's own name — abort instead.
        val desired = RelayBoardName.transparentBoard(board.displayName, board.apiLevel)
        when (val lend = nameGuard.lend(desired)) {
            RelayNameLend.LENT -> Unit
            RelayNameLend.ALREADY_SHARING_NAME -> {
                Log.w(TAG, "phone already carries a sharing name this app did not set")
                abortStart(RelayError.NAME_IN_USE, null)
                return
            }
            else -> {
                Log.e(TAG, "adapter name change failed: $lend")
                abortStart(RelayError.NAME_SET_FAILED, null)
                return
            }
        }

        // 2) Keep the real board link parked while this independent transport
        // is enabled. Relay never creates or tears down a shared queue.
        bleConnection.acquireKeepAlive(BoardConnectionOwner.RELAY)
        // Our own board link would otherwise register as the first relay
        // client the moment the server opens (see RelayGattServer).
        relayServer.boardAddressProvider = { bleConnection.connectedBoard?.address }
        if (!relayServer.start()) {
            Log.e(TAG, "relay server failed to start")
            abortStart(RelayError.SERVER_START_FAILED, null)
            return
        }

        // Identifying a relayed climb needs a one-time index build; start it
        // now so the first official-app write does not wait for it.
        scope.launch { projectionCoordinator.prepareForExternalWrites() }

        // Subscribe before advertising: MutableSharedFlow does not replay a
        // write that arrives while there is no collector.
        forwardJob = scope.launch {
            if (board.boardBrand == BoardBrand.MOONBOARD) {
                // MoonBoard speaks an ASCII Nordic-UART stream. Forward each
                // guest write in order and byte-for-byte; there is no Aurora
                // packet grouping for RelayFrameReassembler to perform.
                relayServer.writes.collect { inbound ->
                    if (bleConnection.sendRawChunks(
                            listOf(inbound.value),
                            expectedBrand = board.boardBrand,
                        )
                    ) {
                        advertiser.clearActiveClimb()
                    } else {
                        Log.w(TAG, "sendRawChunks failed for a relayed MoonBoard write")
                        _state.update { it.copy(error = RelayError.FORWARD_FAILED) }
                    }
                }
            } else {
                relayServer.climbs.collect { inbound ->
                    val ok = bleConnection.sendRawChunks(
                        inbound.climb.chunks,
                        expectedBrand = board.boardBrand,
                    )
                    if (ok) {
                        advertiser.clearActiveClimb()
                        // Hand the raw climb along: it is the only thing that can
                        // still name what an official app just put on the wall.
                        // Identification stays off the forwarding path.
                        identifyJob?.cancel()
                        identifyJob = scope.launch {
                            projectionCoordinator.onExternalBoardWrite(inbound.climb)
                        }
                    } else {
                        Log.w(TAG, "sendRawChunks failed for a relayed climb")
                        _state.update { it.copy(error = RelayError.FORWARD_FAILED) }
                    }
                }
            }
        }
        eventJob = scope.launch {
            relayServer.connectionEvents.collect { event ->
                _state.update { it.copy(clientCount = relayServer.getConnectedCount()) }
                if (event is GattConnectionEvent.Connected) {
                    // A connectable legacy advertising set may stop after one
                    // connection. Restart it so further clients can join the
                    // same relay without queue semantics.
                    restartRelayAdvertising()
                }
            }
        }

        val advertisingFailure = startRelayAdvertisingAndAwait()
        if (advertisingFailure != null) {
            abortStart(RelayError.ADVERTISE_FAILED, advertisingFailure)
            return
        }
        val boardLabel = if (board.serial.isNotBlank()) {
            "${board.displayName} #${board.serial}"
        } else board.displayName
        _state.update { it.copy(advertising = true, advertisedName = desired, boardName = boardLabel) }

        // FGS keeps advertising alive (Android 12+ throttles background
        // advertising) + shows the mandatory persistent sharing notification.
        runCatching { CruxRelayService.start(context) }
            .onFailure { Log.e(TAG, "failed to start relay foreground service", it) }

        Log.i(TAG, "CruxRelay started as \"$desired\"")
    }

    private suspend fun startRelayAdvertisingAndAwait(): String? {
        val result = advertiser.startRelayAdvertising()
        if (result != "started" && result != "updated") return result
        val status = withTimeoutOrNull(ADVERTISE_START_TIMEOUT_MS) {
            advertiser.awaitRelayAdvertisingStart()
        }
        return if (status == AdvertisingSetCallback.ADVERTISE_SUCCESS) {
            null
        } else {
            status?.let { "status=$it" } ?: "timeout"
        }
    }

    private suspend fun restartRelayAdvertising() {
        if (!running) return
        _state.update { it.copy(advertising = false) }
        val failure = startRelayAdvertisingAndAwait()
        if (!running) return
        if (failure == null) {
            _state.update { it.copy(advertising = true, error = null, errorDetail = null) }
        } else {
            Log.e(TAG, "relay re-advertising failed: $failure")
            _state.update {
                it.copy(advertising = false, error = RelayError.ADVERTISE_FAILED, errorDetail = failure)
            }
        }
    }

    /** Failed mid-start: unwind what was set up (board stays connected — the
     *  user is still using it), disable the toggle, surface the error. */
    private suspend fun abortStart(error: RelayError, detail: String?) {
        stopRelay()
        enabledFlow.value = false
        _state.update { it.copy(enabled = false, error = error, errorDetail = detail) }
    }

    /** Stop only the relay transport. The direct board connection remains. */
    @SuppressLint("MissingPermission")
    private suspend fun stopRelay() {
        if (!running) return
        running = false
        forwardJob?.cancel(); forwardJob = null
        eventJob?.cancel(); eventJob = null
        identifyJob?.cancel(); identifyJob = null
        bleConnection.releaseKeepAlive(BoardConnectionOwner.RELAY)

        // Nothing advertises the sharing name any more: give the phone its own
        // name back before the slower server teardown, so a process killed in
        // between leaves as little as possible behind.
        advertiser.stopRelayAdvertising()
        nameGuard.giveBack()
        relayServer.stop()

        _state.update { it.copy(advertising = false, clientCount = 0, advertisedName = null, boardName = null) }
        Log.i(TAG, "CruxRelay stopped; direct board connection preserved")
    }

    /**
     * The app's task was swiped away, and on many phones the process goes with
     * it. Stop advertising and send the phone's own name back first, at once,
     * then wind sharing down the orderly way (which verifies the name).
     */
    fun stopBeforeProcessMayEnd() {
        if (running) {
            advertiser.stopRelayAdvertising()
            nameGuard.giveBackNow()
        }
        disable()
    }
}
