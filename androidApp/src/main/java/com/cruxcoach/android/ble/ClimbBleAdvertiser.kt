package com.cruxcoach.android.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertisingSet
import android.bluetooth.le.AdvertisingSetCallback
import android.bluetooth.le.AdvertisingSetParameters
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.ParcelUuid
import android.os.SystemClock
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.cruxcoach.android.data.ProjectedBoard
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch


/**
 * Advertises climb data to nearby CruxCoach users via BLE.
 *
 * Uses the AdvertisingSet API (API 26+) instead of the legacy startAdvertising/stopAdvertising.
 * This keeps the same BLE MAC address when updating payloads via [AdvertisingSet.setAdvertisingData],
 * so the receiving scanner sees one stable device address instead of a new one per climb switch.
 */
class ClimbBleAdvertiser(
    private val context: Context,
    private val boardStateManager: com.cruxcoach.android.data.BoardStateManager,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob()),
) {

    /** Stable for this process; never persisted and not a user/device identifier. */
    val localPresenceToken: Int = java.security.SecureRandom().nextInt()

    companion object {
        private const val TAG = "CruxBLE/Advertiser"
        private const val DISCONNECT_REQUEST_TIMEOUT_MS = 20_000L
        /** Long enough for phones nearby to hear a message that is sent only once. */
        private const val GONE_MS = 200L
        private const val ANSWER_MS = 400L
        /** A request is on the air for seconds, several times each; a "no" to it is not repeated sooner. */
        private const val SAME_REJECTION_MS = 2_000L
    }

    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val bluetoothAdapter = bluetoothManager?.adapter
    private val advertiser get() = bluetoothAdapter?.bluetoothLeAdvertiser

    private val _isAdvertising = MutableStateFlow(false)
    val isAdvertising: StateFlow<Boolean> = _isAdvertising.asStateFlow()

    private val _isSupported = MutableStateFlow<Boolean?>(null)
    val isSupported: StateFlow<Boolean?> = _isSupported.asStateFlow()

    private var disconnectTimeoutJob: Job? = null
    private var goneStopJob: Job? = null

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    // Priority state: session > climb > boardConnected > nothing.
    // When a session queue is active, individual climb advertising is suppressed —
    // the session handles sharing via GATT, not per-climb advertising.
    private data class ActiveClimb(
        val uuid: String,
        val angle: Int,
        val projectionSurvivesDisconnect: Boolean,
        val board: ProjectedBoard?,
    )

    private var activeClimb: ActiveClimb? = null
    private var boardConnected: Boolean = false
    private var acceptsDisconnectRequests: Boolean = true
    private var supportsConcurrentConnections: Boolean = false

    /** True when the local user has sent a climb to the board and is still connected. */
    fun hasActiveClimb(): Boolean = activeClimb != null

    /** Clears the active climb state without affecting BLE advertising.
     *  Used when a remote user overwrites the board LEDs — our climb is no longer displayed. */
    fun clearActiveClimb() {
        activeClimb = null
    }

    /** True when the board is connected (may or may not have an active climb). */
    fun isBoardConnected(): Boolean = boardConnected

    /** Returns the currently active climb (uuid, angle) or null. */
    fun getActiveClimb(): Pair<String, Int>? = activeClimb?.let { it.uuid to it.angle }

    /** Whether the active board is expected to retain its LEDs after disconnect. */
    fun activeProjectionSurvivesDisconnect(): Boolean =
        activeClimb?.projectionSurvivesDisconnect ?: true

    /** The board the active climb was lit on, or null when there is none or it is unknown. */
    fun activeBoard(): ProjectedBoard? = activeClimb?.board

    /**
     * When true, [advertiseClimb] and [advertiseConnected] are suppressed and
     * any active climb advertising is stopped. Set by [SessionGattBridge] when
     * a session starts (host or participant) and cleared when it ends.
     */
    @Volatile
    var suppressClimbAdvertising: Boolean = false
        set(value) {
            field = value
            if (value) {
                Log.d(TAG, "SUPPRESS climb ads (session starting)")
                stopClimbAdvertising()
            } else {
                Log.d(TAG, "UNSUPPRESS climb ads")
            }
        }

    // Primary advertisement — for climb/boardConnected/disconnectRequest
    @SuppressLint("MissingPermission")
    private val climbSet = AdvertisingSlot(
        name = "Climb",
        advertiser = { advertiser },
        start = { data, _, callback ->
            startAdvertisingSet(advertisingParameters(connectable = false), data, null, null, null, callback)
        },
        onChanged = { onAir, error ->
            _isAdvertising.value = onAir
            if (onAir) _lastError.value = null else if (error != null) _lastError.value = error
        },
    )

    /** Guards what [climbSet] shows: the four below. */
    private val airLock = Any()
    /** What stays on the air until something else is said; null for nothing. */
    private var lasting: AdvertiseData? = null
    /** Our request for the board while it is the [lasting] one. */
    private var request: AdvertiseData? = null
    /** An answer to another phone's request is on the air; [lasting] goes on after it. */
    private var answerJob: Job? = null
    private var rejectedAt: Long? = null

    // Dedicated session advertisement — runs in parallel, independent of climb advertising.
    // Connectable so GATT clients can connect using the same address they see in the scan result.
    @SuppressLint("MissingPermission")
    private val sessionSet = AdvertisingSlot(
        name = "Session",
        advertiser = { advertiser },
        start = { data, scanResponse, callback ->
            startAdvertisingSet(advertisingParameters(connectable = true), data, scanResponse, null, null, callback)
        },
    )
    private var sessionStopJob: Job? = null

    private fun advertisingParameters(connectable: Boolean): AdvertisingSetParameters =
        AdvertisingSetParameters.Builder()
            .setLegacyMode(true) // BLE 4.x compatible (wider device support)
            .setConnectable(connectable)
            .setScannable(connectable)
            .setInterval(AdvertisingSetParameters.INTERVAL_LOW) // ~100ms
            .setTxPowerLevel(AdvertisingSetParameters.TX_POWER_MEDIUM)
            .build()

    private val bluetoothReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
            if (state != BluetoothAdapter.STATE_TURNING_OFF && state != BluetoothAdapter.STATE_OFF) return
            synchronized(airLock) {
                lasting = null
                climbSet.lost()
            }
            sessionSet.lost()
        }
    }

    init {
        // Never unregistered: this class is a @Singleton, the receiver lives as long as the process.
        context.registerReceiver(bluetoothReceiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED))
    }

    /**
     * Returns `true` if advertising is supported, `false` if definitely not,
     * or `null` if we can't determine yet (e.g. Bluetooth is off).
     */
    fun checkSupported(): Boolean? {
        val adapter = bluetoothAdapter ?: run {
            _isSupported.value = false
            return false
        }
        if (!adapter.isEnabled) {
            _isSupported.value = null
            return null
        }
        val supported = adapter.bluetoothLeAdvertiser != null
        _isSupported.value = supported
        return supported
    }

    /** Advertises a specific climb. Highest priority — takes precedence over boardConnected.
     *  Suppressed when a session queue is active ([suppressClimbAdvertising] = true).
     *  [board] is the board the climb was lit on (null when the caller cannot tell);
     *  it is recorded with the last climb, not advertised. */
    @SuppressLint("MissingPermission")
    fun advertiseClimb(
        climbUuid: String,
        angle: Int,
        sharingEnabled: Boolean = true,
        projectionSurvivesDisconnect: Boolean = true,
        board: ProjectedBoard?,
    ): String {
        activeClimb = ActiveClimb(climbUuid, angle, projectionSurvivesDisconnect, board)
        scope.launch {
            boardStateManager.setLastClimb(climbUuid, angle, projectionSurvivesDisconnect, board)
        }
        if (suppressClimbAdvertising) {
            Log.d(TAG, "advertiseClimb: suppressed (session active)")
            return "suppressed (session active)"
        }
        if (!sharingEnabled) return "sharing off (local only)"
        if (!BlePermissionHelper.hasAdvertisingPermission(context)) {
            return "no permission"
        }
        advertiser ?: return "no advertiser (BT off?)"
        disconnectTimeoutJob?.cancel()

        val payload = NearbyClimbProtocol.encodeClimbData(
            climbUuid,
            angle,
            projectionSurvivesDisconnect,
            acceptsDisconnectRequests,
            supportsConcurrentConnections,
        )
        val data = buildAdvertiseData(payload)
        Log.d(TAG, "START ClimbData uuid=${climbUuid.take(8)} angle=$angle sharing=$sharingEnabled")

        return updateOrStartAdvertising(data)
    }

    /**
     * Marks the board as connected. Only broadcasts TYPE_BOARD_CONNECTED if no
     * climb is currently being advertised (climb has higher priority).
     */
    @SuppressLint("MissingPermission")
    fun advertiseConnected(
        acceptsDisconnect: Boolean = acceptsDisconnectRequests,
        supportsConcurrentConnections: Boolean = this.supportsConcurrentConnections,
    ): String {
        boardConnected = true
        acceptsDisconnectRequests = acceptsDisconnect
        this.supportsConcurrentConnections = supportsConcurrentConnections
        if (suppressClimbAdvertising) {
            Log.d(TAG, "advertiseConnected: suppressed (session active)")
            return "suppressed (session active)"
        }
        if (activeClimb != null) {
            Log.d(TAG, "advertiseConnected: skipped, climb is active")
            return "skipped (climb active)"
        }
        if (!BlePermissionHelper.hasAdvertisingPermission(context)) {
            return "no permission"
        }
        advertiser ?: return "no advertiser (BT off?)"
        disconnectTimeoutJob?.cancel()

        val payload = NearbyClimbProtocol.encodeBoardConnected(
            acceptsDisconnect,
            supportsConcurrentConnections,
            localPresenceToken,
        )
        val data = buildAdvertiseData(payload)
        return updateOrStartAdvertising(data)
    }

    /**
     * Clears the active climb. Falls back to advertising boardConnected
     * if the board is still connected; otherwise stops advertising.
     */
    @SuppressLint("MissingPermission")
    fun clearClimb() {
        activeClimb = null
        if (boardConnected) {
            Log.d(TAG, "clearClimb: falling back to boardConnected")
            if (!BlePermissionHelper.hasAdvertisingPermission(context)) return
            advertiser ?: return
            disconnectTimeoutJob?.cancel()
            val payload = NearbyClimbProtocol.encodeBoardConnected(
                acceptsDisconnectRequests,
                supportsConcurrentConnections,
                localPresenceToken,
            )
            val data = buildAdvertiseData(payload)
            updateOrStartAdvertising(data)
        } else {
            stopAdvertising()
        }
    }

    /**
     * Called when the board disconnects. If a climb was active, switches to
     * TYPE_LAST_CLIMB advertising for 30 seconds, then sends GONE
     * and stops. The payload explicitly distinguishes retained LEDs from a
     * MoonBoard climb that is only available for reconnect/resend.
     */
    @SuppressLint("MissingPermission")
    fun onBoardDisconnected(sharingEnabled: Boolean = true) {
        val lastClimb = activeClimb
        val wasConnected = boardConnected
        activeClimb = null
        boardConnected = false

        // Guard: duplicate call (e.g., second BleConnectionViewModel instance on another screen)
        // or initial DISCONNECTED emission on ViewModel creation. Don't touch lastProjectedClimb.
        if (lastClimb == null && !wasConnected) return

        if (lastClimb != null) {
            Log.d(TAG, "DISCONNECT lastClimb=${lastClimb.uuid.take(8)} retained=${lastClimb.projectionSurvivesDisconnect} wasConnected=$wasConnected → advertising LastClimb for 30s")
            // Dedup: setLastClimb was already called in advertiseClimb() (same UUID+angle → skip)
            scope.launch {
                boardStateManager.setLastClimb(
                    lastClimb.uuid,
                    lastClimb.angle,
                    lastClimb.projectionSurvivesDisconnect,
                    lastClimb.board,
                )
            }

            // Try BLE advertising for remote visibility (only with sharing enabled)
            if (sharingEnabled && BlePermissionHelper.hasAdvertisingPermission(context) && advertiser != null) {
                val payload = NearbyClimbProtocol.encodeLastClimb(
                    lastClimb.uuid,
                    lastClimb.angle,
                    lastClimb.projectionSurvivesDisconnect,
                )
                val data = buildAdvertiseData(payload)
                updateOrStartAdvertising(data)
                // Bug 2: LastClimb advertising for 30s so remote scanners reliably receive it.
                // After 30s, send GONE and stop. If a new advertiseClimb()/advertiseConnected()
                // arrives before 30s, goneStopJob is cancelled by updateOrStartAdvertising().
                goneStopJob?.cancel()
                goneStopJob = scope.launch {
                    delay(30_000)
                    Log.d(TAG, "DISCONNECT LastClimb 30s expired → sending GONE")
                    sendGoneAndStop()
                }
            }
        } else if (sharingEnabled) {
            // Was connected but no climb was active — stop advertising.
            // Preserve the manager's previous last-climb metadata: a connection
            // without a new send gives us no evidence that it was overwritten.
            sendGoneAndStop()
        }
    }

    /**
     * Advertises a session queue on a **dedicated AdvertisingSet**, independent of
     * climb advertising. Both sets run in parallel so nearby users always see the
     * session, even while the host is projecting climbs.
     */
    @SuppressLint("MissingPermission")
    fun advertiseSession(
        sessionId: Int,
        participantCount: Int,
        hostName: String,
        climbUuid: String? = null,
        climbAngle: Int = 0
    ): String {
        Log.d(TAG, "advertiseSession: sessionId=$sessionId, count=$participantCount, " +
            "host='$hostName', climb=${climbUuid?.take(8)}, sessionSet=${sessionSet.isUsed}")
        if (!BlePermissionHelper.hasAdvertisingPermission(context)) {
            Log.w(TAG, "advertiseSession: no advertising permission")
            return "no permission"
        }
        advertiser ?: run {
            Log.w(TAG, "advertiseSession: advertiser is null (BT off?)")
            return "no advertiser (BT off?)"
        }

        val payload = NearbyClimbProtocol.encodeSessionAdvertisement(sessionId, participantCount, hostName)
        val advData = buildAdvertiseData(payload)
        val scanResponse = buildSessionScanResponse(climbUuid, climbAngle)
        Log.d(TAG, "advertiseSession: payload=${payload.size} bytes (in ADV_IND, climb in SCAN_RSP)")

        // Updates ADV_IND + SCAN_RSP in place — keeps the same MAC — or starts the set.
        sessionStopJob?.cancel()
        val result = sessionSet.show(advData, scanResponse)
        Log.d(TAG, "Session advertising: $result")
        return result
    }

    /** Stops session advertising. Sends GONE via the session set first so scanners clean up
     *  immediately instead of waiting for stale timeout. Does NOT affect climb advertising. */
    fun stopSessionAdvertising() {
        sessionStopJob?.cancel()
        if (!sessionSet.isUsed || !BlePermissionHelper.hasAdvertisingPermission(context)) {
            sessionSet.stop()
            return
        }
        sessionSet.show(buildAdvertiseData(NearbyClimbProtocol.encodeGone()))
        // Brief delay for scanner to pick up GONE, then stop
        sessionStopJob = scope.launch {
            delay(GONE_MS)
            sessionSet.stop()
        }
        Log.d(TAG, "Session advertising: sent GONE, stopping shortly")
    }

    // --- CruxRelay board-emulation advertising (FEAT-044) ---
    private var relaySet: AdvertisingSet? = null
    private var relaySetCallback: AdvertisingSetCallback? = null
    /** Async start result of the current [startRelayAdvertising] attempt —
     *  completed with the controller status from [relaySetCallback] so the
     *  relay manager can surface a failure instead of assuming success. */
    private var relayStartResult: CompletableDeferred<Int>? = null
    /**
     * Advertise as a board so compatible official apps list CruxCoach. The
     * listing gate is the board ADVERTISING service UUID (4488B571), placed in
     * the connectable ADV_IND; the transparent name (set on the adapter by
     * [com.cruxcoach.android.data.CruxRelayManager]) rides the SCAN_RESPONSE —
     * the 128-bit UUID already fills the 31-byte ADV_IND. Connectable so the app
     * opens a GATT link to [RelayGattServer].
     */
    @SuppressLint("MissingPermission")
    fun startRelayAdvertising(): String {
        if (!BlePermissionHelper.hasAdvertisingPermission(context)) return "no permission"
        val adv = advertiser ?: return "no advertiser (BT off?)"
        stopRelayAdvertisingInternal()
        val params = AdvertisingSetParameters.Builder()
            .setLegacyMode(true)
            .setConnectable(true)
            .setScannable(true)
            .setInterval(AdvertisingSetParameters.INTERVAL_LOW)
            .setTxPowerLevel(AdvertisingSetParameters.TX_POWER_MEDIUM)
            .build()
        val advData = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .addServiceUuid(ParcelUuid(BoardBleUuids.ADVERTISING_SERVICE))
            .build()
        val scanResponse = AdvertiseData.Builder()
            .setIncludeDeviceName(true) // the adapter's (transparent) name
            .build()
        val started = CompletableDeferred<Int>()
        relayStartResult = started
        // A fresh callback per attempt is intentional. Android may deliver a
        // late start callback after stopAdvertisingSet(). With one shared
        // callback that stale success could resurrect a relay after the real
        // board disconnected. An obsolete callback immediately stops only its
        // own set and can never become the current relay.
        val callback = object : AdvertisingSetCallback() {
            override fun onAdvertisingSetStarted(
                advertisingSet: AdvertisingSet?,
                txPower: Int,
                status: Int,
            ) {
                if (relaySetCallback !== this) {
                    if (status == ADVERTISE_SUCCESS) {
                        runCatching { adv.stopAdvertisingSet(this) }
                            .onFailure { Log.e(TAG, "Error stopping stale relay advertising", it) }
                    }
                    return
                }
                if (status == ADVERTISE_SUCCESS) {
                    relaySet = advertisingSet
                    Log.d(TAG, "Relay advertising started (txPower=$txPower)")
                } else {
                    Log.e(TAG, "Relay advertising failed: status=$status")
                    relaySet = null
                }
                started.complete(status)
            }

            override fun onAdvertisingEnabled(
                advertisingSet: AdvertisingSet?,
                enable: Boolean,
                status: Int,
            ) {
                if (relaySetCallback === this && !enable && relaySet === advertisingSet) {
                    Log.d(TAG, "Relay advertising disabled by controller (client connected?)")
                    relaySet = null
                }
            }

            override fun onAdvertisingSetStopped(advertisingSet: AdvertisingSet?) {
                if (relaySetCallback === this) relaySet = null
            }
        }
        relaySetCallback = callback
        return try {
            adv.startAdvertisingSet(params, advData, scanResponse, null, null, callback)
            "started"
        } catch (e: Exception) {
            Log.e(TAG, "startRelayAdvertising failed", e)
            if (relaySetCallback === callback) {
                relaySetCallback = null
                relayStartResult = null
            }
            "failed: ${e.message}"
        }
    }

    /** Await the async controller result ([AdvertisingSetCallback.onAdvertisingSetStarted])
     *  of the in-flight [startRelayAdvertising]. Null when nothing is in flight
     *  (stopped meanwhile); otherwise the status ([AdvertisingSetCallback.ADVERTISE_SUCCESS]
     *  = 0 on success). The caller bounds the wait with its own timeout. */
    suspend fun awaitRelayAdvertisingStart(): Int? = relayStartResult?.await()

    @SuppressLint("MissingPermission")
    fun stopRelayAdvertising() = stopRelayAdvertisingInternal()

    @SuppressLint("MissingPermission")
    private fun stopRelayAdvertisingInternal() {
        val callback = relaySetCallback
        // Invalidate before asking Android to stop. A late start callback sees
        // that it is obsolete and stops its own set instead of reviving it.
        relaySetCallback = null
        if (callback != null) {
            try { advertiser?.stopAdvertisingSet(callback) } catch (e: Exception) {
                Log.e(TAG, "Error stopping relay advertising", e)
            }
        }
        relaySet = null
        relayStartResult = null
    }

    /**
     * Broadcasts a disconnect response (accepted/rejected) for a moment. What was on the air goes on
     * afterwards: a phone that keeps its board after a "no" still says so, and which climb it lit.
     */
    fun advertiseDisconnectResponse(accepted: Boolean) {
        if (!BlePermissionHelper.hasAdvertisingPermission(context)) return
        advertiser ?: return
        synchronized(airLock) {
            val now = SystemClock.elapsedRealtime()
            if (!accepted) {
                // The request is heard about ten times a second for as long as the other phone asks.
                if (answerJob != null || rejectedAt?.let { now - it < SAME_REJECTION_MS } == true) return
                rejectedAt = now
            }
            // A GONE on its way out is over; LastClimb's own end stays planned.
            if (lasting == null) goneStopJob?.cancel()
            climbSet.show(buildAdvertiseData(NearbyClimbProtocol.encodeDisconnectResponse(accepted)))
            answerJob?.cancel()
            answerJob = scope.launch {
                delay(ANSWER_MS)
                synchronized(airLock) { if (isActive) goOnAfterAnswer() }
            }
        }
    }

    /** Under [airLock]. */
    private fun goOnAfterAnswer() {
        answerJob = null
        val next = lasting
        if (next != null) climbSet.show(next) else sendGoneAndStop()
    }

    @SuppressLint("MissingPermission")
    fun advertiseDisconnectRequest() {
        if (!BlePermissionHelper.hasAdvertisingPermission(context)) {
            Log.w(TAG, "Missing BLUETOOTH_ADVERTISE permission")
            return
        }
        advertiser ?: run {
            Log.w(TAG, "BLE advertiser unavailable (Bluetooth off?)")
            return
        }
        disconnectTimeoutJob?.cancel()
        val data = buildAdvertiseData(NearbyClimbProtocol.encodeDisconnectRequest())
        synchronized(airLock) {
            updateOrStartAdvertising(data)
            request = data
        }

        disconnectTimeoutJob = scope.launch {
            delay(DISCONNECT_REQUEST_TIMEOUT_MS)
            stopAdvertising()
        }
    }

    /** The request of [advertiseDisconnectRequest] was answered or is given up; anything else stays on the air. */
    fun endDisconnectRequest() = synchronized(airLock) {
        if (request == null || lasting !== request) return@synchronized
        disconnectTimeoutJob?.cancel()
        disconnectTimeoutJob = null
        sendGoneAndStop()
    }

    /**
     * Advertises the last climb via BLE LAST_CLIMB payload (remote visibility only).
     * Does NOT manage state — [BoardStateManager] is the single source of truth.
     */
    @SuppressLint("MissingPermission")
    fun advertiseLastClimb(
        climbUuid: String,
        angle: Int,
        projectionSurvivesDisconnect: Boolean = true,
    ) {
        Log.d(TAG, "advertiseLastClimb: $climbUuid angle=$angle retained=$projectionSurvivesDisconnect")
        if (BlePermissionHelper.hasAdvertisingPermission(context) && advertiser != null) {
            val payload = NearbyClimbProtocol.encodeLastClimb(
                climbUuid,
                angle,
                projectionSurvivesDisconnect,
            )
            val data = buildAdvertiseData(payload)
            updateOrStartAdvertising(data)
        }
    }

    /** Stops climb advertising (currentSet) without touching session advertising.
     *  Called when [suppressClimbAdvertising] is set to true. */
    private fun stopClimbAdvertising() {
        activeClimb = null
        // Preserve last-climb metadata while the session takes over.
        disconnectTimeoutJob?.cancel()
        disconnectTimeoutJob = null
        sendGoneAndStop()
    }

    @SuppressLint("MissingPermission")
    fun stopAdvertising() {
        disconnectTimeoutJob?.cancel()
        disconnectTimeoutJob = null
        // Advertising lifecycle is separate from saved last-climb metadata.
        sendGoneAndStop()
    }

    /**
     * Sends a TYPE_GONE payload via the existing AdvertisingSet (preserving MAC so the
     * scanner recognises the sender), waits briefly for it to broadcast, then stops.
     * If no set is active, just stops immediately.
     */
    private fun sendGoneAndStop() = synchronized(airLock) {
        goneStopJob?.cancel()
        goneStopJob = null
        lasting = null
        // An answer is on the air: it is followed by this.
        if (answerJob != null || !climbSet.isUsed) return@synchronized
        if (!BlePermissionHelper.hasAdvertisingPermission(context)) {
            climbSet.stop()
            return@synchronized
        }
        climbSet.show(buildAdvertiseData(NearbyClimbProtocol.encodeGone()))
        // Give the scanner ~200ms to pick up the GONE packet before tearing down
        goneStopJob = scope.launch {
            delay(GONE_MS)
            synchronized(airLock) { if (isActive) climbSet.stop() }
        }
    }

    // --- Internal ---

    /**
     * Builds a non-empty scan response for session advertising.
     * Samsung BLE stacks silently drop ADV_IND results when SCAN_RSP is missing,
     * because ADV_IND is scannable by spec — Samsung sends SCAN_REQ and waits for
     * SCAN_RSP. Without a valid response, onScanResult() is never called.
     *
     * This is why Climb Share (non-scannable) works without scan response,
     * but Session Share (scannable+connectable) requires one.
     */
    @VisibleForTesting
    internal fun buildSessionScanResponse(climbUuid: String? = null, climbAngle: Int = 0): AdvertiseData {
        val builder = AdvertiseData.Builder()
            .setIncludeTxPowerLevel(true)
        if (climbUuid != null) {
            val climbPayload = NearbyClimbProtocol.encodeClimbData(climbUuid, climbAngle)
            builder.addManufacturerData(NearbyClimbProtocol.SESSION_CLIMB_COMPANY_ID, climbPayload)
        }
        return builder.build()
    }

    @VisibleForTesting
    internal fun buildAdvertiseData(payload: ByteArray): AdvertiseData {
        return AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .addManufacturerData(NearbyClimbProtocol.COMPANY_ID, payload)
            .build()
    }

    /**
     * Puts [data] on the air until something else is said. A set that runs keeps its MAC address
     * and only changes its payload; otherwise a new one starts.
     */
    private fun updateOrStartAdvertising(data: AdvertiseData): String = synchronized(airLock) {
        // Cancel any pending GONE delayed stop — it would kill this new advertising.
        goneStopJob?.cancel()
        goneStopJob = null
        lasting = data
        if (answerJob != null) "updated" else climbSet.show(data)
    }
}
