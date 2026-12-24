package com.cruxcoach.android.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.util.Log
import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.domain.board.ShinyWallName
import com.cruxcoach.domain.relay.RelayBoardName
import java.util.concurrent.ConcurrentHashMap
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
import kotlinx.coroutines.withTimeoutOrNull

internal enum class ConnectedAdvertisingProbeResult {
    CONNECTABLE_ADVERTISEMENT_OBSERVED,
    NOT_OBSERVED,
    INCONCLUSIVE,
}

data class DiscoveredBoard(
    val displayName: String,
    val serial: String,
    val apiLevel: Int,
    val address: String,
    val rssi: Int,
    /** Board family — drives which BLE send protocol the connection
     *  speaks (Aurora binary vs MoonBoard ASCII). Defaults to KILTER
     *  so existing Aurora call sites are unaffected (FEAT-027). */
    val boardBrand: BoardBrand = BoardBrand.KILTER,
    /** True when the endpoint is another CruxCoach user's connectable relay. */
    val isCruxRelay: Boolean = false,
    /**
     * Runtime-only result from scanning for this controller after GATT became
     * ready. Null means the probe has not completed or failed; false is an
     * operational hint for this connection and must not be persisted as a
     * firmware fact.
     */
    val advertisesWhileConnected: Boolean? = null,
)

/**
 * Scans for Aurora Climbing boards, MoonBoard, Quantum and Shiny Wall via BLE.
 * Scans without a UUID filter; identifies boards by advertising name —
 * Aurora boards as "BoardName#serial@apiLevel" / "BoardName@apiLevel" or,
 * for Kilter-built boxes, a bare "Kilter Board" (see [parseAuroraName]);
 * MoonBoard as a bare "MoonBoard…" name (FEAT-027).
 */
class BoardBleScanner(
    private val context: Context,
    private val budget: BleScanBudget = BleScanBudget(),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob()),
) {

    companion object {
        private const val TAG = "BoardBleScanner"
        private const val MAX_REGISTRATION_RETRIES = 3
        private const val REGISTRATION_RETRY_DELAY_MS = 1000L
        private const val CONNECTED_ADVERTISING_PROBE_MS = 4_000L
        /** Retried, not lengthened: a controller puts advertising back up a
         *  moment after the connection completes, and the first window starts
         *  while the stack is still finishing service discovery. */
        private const val CONNECTED_ADVERTISING_PROBE_WINDOWS = 3
        private const val CONNECTED_ADVERTISING_PROBE_GAP_MS = 1_500L
    }

    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val bluetoothAdapter = bluetoothManager?.adapter

    /** Always fetch fresh — bluetoothLeScanner is null when BT is off. */
    private val scanner get() = bluetoothAdapter?.bluetoothLeScanner

    private val _discoveredBoards = MutableStateFlow<List<DiscoveredBoard>>(emptyList())
    val discoveredBoards: StateFlow<List<DiscoveredBoard>> = _discoveredBoards.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _bluetoothEnabled = MutableStateFlow(bluetoothAdapter?.isEnabled == true)
    val bluetoothEnabled: StateFlow<Boolean> = _bluetoothEnabled.asStateFlow()

    private val boardMap = ConcurrentHashMap<String, DiscoveredBoard>()

    /** Tracks the number of consecutive errorCode=2 failures for retry logic. */
    private var registrationRetryCount = 0

    /** Guards the two below. */
    private val scanLock = Any()
    /** When the running scan began, for [budget]; null while none runs. */
    private var beganAt: Long? = null
    /** A search that waits until Android takes another scan of this app; [isScanning] is on meanwhile. */
    private var laterStart: Job? = null

    /** A board scan was running when Bluetooth went off and resumes when it is back. */
    @Volatile private var resumeScanWhenBluetoothOn = false

    private val btStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == BluetoothAdapter.ACTION_STATE_CHANGED) {
                onBluetoothStateChanged(
                    intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                )
            }
        }
    }

    /**
     * Android ends a scan without onScanFailed when the adapter goes off, and
     * bluetoothLeScanner is null until it is back, so stopScan() cannot clear
     * the flag either. A stale isScanning made every later startScan() return
     * early: the sheet spun forever without listing a board. Mirror
     * NearbyClimbScanner: mark the scan stopped, drop what it found, and
     * resume a scan that was running once Bluetooth is on again.
     */
    internal fun onBluetoothStateChanged(state: Int) {
        _bluetoothEnabled.value = state == BluetoothAdapter.STATE_ON
        when (state) {
            BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> {
                if (_isScanning.value) {
                    Log.d(TAG, "Bluetooth turning off — board scan stopped, resumes when it is back")
                    resumeScanWhenBluetoothOn = true
                    scanEnded()
                }
                boardMap.clear()
                _discoveredBoards.value = emptyList()
            }
            BluetoothAdapter.STATE_ON -> {
                // BT toggle clears leaked scan registrations — reset retry counter
                registrationRetryCount = 0
                if (resumeScanWhenBluetoothOn) {
                    resumeScanWhenBluetoothOn = false
                    Log.d(TAG, "Bluetooth on again — resuming the board scan")
                    startScan()
                }
            }
        }
    }

    init {
        context.registerReceiver(btStateReceiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED))
    }

    private val scanCallback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device
            // Prefer the freshly-advertised local name from the scan record
            // over BluetoothDevice.getName(): Android caches getName() per MAC
            // address, so a board that re-advertises under a different name on
            // the same adapter (e.g. the BoardSimulator switching board type)
            // would otherwise keep showing the first name ever seen for that MAC.
            val name = result.scanRecord?.deviceName
                ?: device.name
                ?: return
            Log.d(TAG, "BLE scan result: name=$name addr=${device.address} rssi=${result.rssi}")

            val isRelay = RelayBoardName.isRelayName(name)
            val boardName = RelayBoardName.unwrap(name)
            val quantumSerial = quantumSerialOrNull(boardName)
            val shinyWall = shinyWallBoardOrNull(boardName, isRelay, device.address, result.rssi)
            val board = if (shinyWall != null) {
                shinyWall
            } else if (quantumSerial != null) {
                DiscoveredBoard(
                    displayName = boardName,
                    serial = quantumSerial,
                    apiLevel = 1,
                    address = device.address,
                    rssi = result.rssi,
                    boardBrand = BoardBrand.QUANTUM,
                    isCruxRelay = isRelay,
                )
            } else if (isMoonBoardName(boardName)) {
                // MoonBoard advertises a bare "MoonBoard…" name with no
                // Aurora #serial@apiLevel suffix. apiLevel is an Aurora
                // concept and stays 0 for MoonBoard.
                DiscoveredBoard(
                    displayName = boardName,
                    serial = "",
                    apiLevel = 0,
                    address = device.address,
                    rssi = result.rssi,
                    boardBrand = BoardBrand.MOONBOARD,
                    isCruxRelay = isRelay,
                )
            } else {
                val advertisesAuroraService = result.scanRecord?.serviceUuids
                    ?.any { it.uuid == BoardBleUuids.ADVERTISING_SERVICE } == true
                val parsed = parseAuroraName(boardName, advertisesAuroraService) ?: return
                DiscoveredBoard(
                    displayName = parsed.first,
                    serial = parsed.second,
                    apiLevel = parsed.third,
                    address = device.address,
                    rssi = result.rssi,
                    // FEAT-031: infer the Aurora-family brand from the advertised
                    // name so the correct LED map + colours are selected; KILTER
                    // for "Kilter Board" and any unrecognised Aurora-named board.
                    boardBrand = auroraBrandFromName(parsed.first),
                    isCruxRelay = isRelay,
                )
            }
            boardMap[device.address] = board
            _discoveredBoards.value = boardMap.values.toList()
        }

        override fun onScanFailed(errorCode: Int) {
            val reason = when (errorCode) {
                SCAN_FAILED_ALREADY_STARTED -> "ALREADY_STARTED"
                SCAN_FAILED_APPLICATION_REGISTRATION_FAILED -> "APP_REGISTRATION_FAILED"
                SCAN_FAILED_INTERNAL_ERROR -> "INTERNAL_ERROR"
                SCAN_FAILED_FEATURE_UNSUPPORTED -> "FEATURE_UNSUPPORTED"
                else -> "UNKNOWN"
            }
            Log.e(TAG, "BLE scan failed: $reason (code=$errorCode)")
            scanEnded()

            if (errorCode == BleScanBudget.SCANNING_TOO_FREQUENTLY) {
                synchronized(scanLock) { startLater(BleScanBudget.WINDOW_MS) }
                return
            }

            // ErrorCode 2 = APPLICATION_REGISTRATION_FAILED: BLE scan client slots are
            // exhausted. Common on Android 9 after app reinstall or crash. Retry after
            // a delay — the BLE stack sometimes frees slots asynchronously.
            if (errorCode == SCAN_FAILED_APPLICATION_REGISTRATION_FAILED
                && registrationRetryCount < MAX_REGISTRATION_RETRIES
            ) {
                registrationRetryCount++
                Log.w(TAG, "Retrying scan registration (attempt $registrationRetryCount/$MAX_REGISTRATION_RETRIES)")
                scope.launch {
                    delay(REGISTRATION_RETRY_DELAY_MS * registrationRetryCount)
                    startScan()
                }
            } else if (errorCode == SCAN_FAILED_APPLICATION_REGISTRATION_FAILED) {
                Log.e(TAG, "Scan registration failed after $MAX_REGISTRATION_RETRIES retries. " +
                    "Toggling Bluetooth off/on should fix this.")
            }
        }
    }

    /**
     * A Shiny Wall Standard controller, or null. Custom walls (`ShinyWall_CTM_…`)
     * and unrelated ESP32 devices that reuse the same example GATT UUID are not
     * offered. A relay cannot carry the Shiny Wall protocol, so a relayed name
     * is ignored.
     */
    internal fun shinyWallBoardOrNull(
        name: String,
        isRelay: Boolean,
        address: String,
        rssi: Int,
    ): DiscoveredBoard? {
        if (isRelay) return null
        val parsed = ShinyWallName.parse(name) ?: return null
        return DiscoveredBoard(
            displayName = name,
            serial = parsed.serial,
            apiLevel = 0,
            address = address,
            rssi = rssi,
            boardBrand = BoardBrand.SHINYWALL,
        )
    }

    internal fun quantumSerialOrNull(name: String): String? {
        // eWalls 2.0.14's explicit local-name prefixes are eWalls_, QB_
        // and QBB_. The final segment is the 12-hex controller MAC identity;
        // reject lookalike advertisements instead of opening an arbitrary
        // fff2 peripheral as a climbing board.
        if (!(name.startsWith("eWalls_") || name.startsWith("QB_") || name.startsWith("QBB_"))) {
            return null
        }
        return name.substringAfterLast('_').takeIf { it.matches(Regex("[0-9A-Fa-f]{12}")) }
    }

    fun startScan() = synchronized(scanLock) {
        val s = scanner ?: run {
            Log.w(TAG, "BLE scanner is null (Bluetooth off?)")
            return@synchronized
        }
        if (_isScanning.value) return@synchronized
        boardMap.clear()
        _discoveredBoards.value = emptyList()
        val wait = budget.waitMs()
        if (wait > 0L) startLater(wait) else beginScan(s)
    }

    /** The search goes on, but Android would leave its scan out now: it begins in [ms]. Under [scanLock]. */
    private fun startLater(ms: Long) {
        Log.d(TAG, "Android takes no more scans for now — board scan starts in $ms ms")
        _isScanning.value = true
        laterStart?.cancel()
        laterStart = scope.launch {
            delay(ms)
            synchronized(scanLock) { if (isActive) startNow() }
        }
    }

    private fun startNow() {
        laterStart = null
        val s = scanner
        if (s != null) beginScan(s) else _isScanning.value = false
    }

    /** The scan is over, whoever ended it. */
    private fun scanEnded() = synchronized(scanLock) {
        laterStart?.cancel()
        laterStart = null
        beganAt?.let(budget::end)
        beganAt = null
        _isScanning.value = false
    }

    /** Under [scanLock]. */
    @SuppressLint("MissingPermission")
    private fun beginScan(s: BluetoothLeScanner) {
        // Scan without UUID filter — rely on name parsing for board identification.
        // Some BLE peripherals (e.g. BlueZ bless) don't always include the service
        // UUID in ad data in a way Android's ScanFilter recognizes.
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        Log.d(TAG, "Starting BLE scan (no UUID filter, name-based detection)")
        try {
            s.startScan(null, settings, scanCallback)
            beganAt = budget.begin()
            _isScanning.value = true
            registrationRetryCount = 0
        } catch (e: SecurityException) {
            Log.e(TAG, "BLE scan SecurityException (missing permission?)", e)
            _isScanning.value = false
        } catch (e: Exception) {
            Log.e(TAG, "BLE scan failed to start", e)
            _isScanning.value = false
        }
    }

    @SuppressLint("MissingPermission")
    fun stopScan() {
        // An explicit stop also cancels a resume pending from a Bluetooth toggle.
        resumeScanWhenBluetoothOn = false
        synchronized(scanLock) {
            if (!_isScanning.value) return
            if (beganAt != null) {
                try {
                    scanner?.stopScan(scanCallback)
                } catch (e: Exception) {
                    Log.e(TAG, "Error stopping scan", e)
                }
            }
            scanEnded()
        }
    }

    /**
     * Watches for the connected controller's own advertisement.
     *
     * A peripheral can only be connected to while it advertises connectably, so
     * seeing that advertisement while WE hold the link is proof the controller
     * has a slot left for someone else. This is the only capacity evidence a
     * single phone can gather — a second `connectGatt` from this app would
     * share the same ACL link and prove nothing.
     *
     * The observation has to be made as permissively as the radio allows,
     * because every restriction here turns into a false "exclusive":
     *  - **no [ScanFilter]**. An address filter is offloaded to the controller,
     *    and offloaded filters are exactly what the main scan already avoids
     *    ("BlueZ peripherals don't always advertise in a way Android's
     *    ScanFilter recognizes"). The address is matched in software instead.
     *  - **[ScanSettings.Builder.setLegacy] `false`**. The default reports
     *    LEGACY advertisements ONLY. A controller that re-enables advertising
     *    after a connection may well do it on an extended advertising set — the
     *    BoardSimulator does — and a legacy-only scan cannot see one at all.
     *  - **several short windows**. The first one starts right after service
     *    discovery, when the stack is still busy, and BlueZ takes a moment to
     *    put advertising back up after a connection completes.
     *
     * A window that saw any device keeps its scan for the next one: Android takes only a few scans
     * in half a minute ([BleScanBudget]), and the climber's next search needs one of them.
     *
     * A scan that could not complete stays inconclusive and changes nothing, and so does one that
     * Android would leave out: it would see nothing, whatever the controller does.
     * A scan that ran to the end and saw no advertisement is evidence in its
     * own right, and the caller does downgrade on it — that is the only way a
     * controller swapped for an exclusive one gets corrected.
     */
    @SuppressLint("MissingPermission")
    internal suspend fun probeAdvertisingWhileConnected(
        address: String,
        windowMs: Long = CONNECTED_ADVERTISING_PROBE_MS,
        windows: Int = CONNECTED_ADVERTISING_PROBE_WINDOWS,
    ): ConnectedAdvertisingProbeResult {
        // Scan permission only. The probe observes advertisements; requiring
        // the connect permission as well made it bail on every reconnect,
        // which is exactly the flow that runs without scan rights on legacy
        // Android — the capacity then stayed unverified forever.
        if (!BlePermissionHelper.hasScanPermission(context)) {
            return ConnectedAdvertisingProbeResult.INCONCLUSIVE
        }
        val s = scanner ?: return ConnectedAdvertisingProbeResult.INCONCLUSIVE

        // A manual board scan should already have stopped before connect, but
        // make the probe self-contained and avoid two callbacks competing for
        // the same Android BLE scan client.
        stopScan()

        var failed = false
        var probe: ProbeScan? = null
        try {
            repeat(windows) { attempt ->
                val scan = probe ?: run {
                    if (budget.waitMs() > 0L) {
                        Log.d(TAG, "Android takes no more scans for now — capacity stays unknown")
                        return ConnectedAdvertisingProbeResult.INCONCLUSIVE
                    }
                    ProbeScan(s, address).also {
                        probe = it
                        try {
                            it.start()
                        } catch (e: SecurityException) {
                            Log.w(TAG, "Connected-advertising probe lacks permission", e)
                            return ConnectedAdvertisingProbeResult.INCONCLUSIVE
                        } catch (e: Exception) {
                            Log.w(TAG, "Connected-advertising probe could not start", e)
                            return ConnectedAdvertisingProbeResult.INCONCLUSIVE
                        }
                    }
                }
                val outcome = withTimeoutOrNull(windowMs) { scan.result.await() }
                // Which devices the window DID see separates "the board is silent"
                // from "this phone reports nothing while connected" — the two
                // failure modes look identical from the result alone.
                Log.d(
                    TAG,
                    "capacity probe window ${attempt + 1}/$windows for $address: " +
                        "${outcome ?: "no advertisement"} — saw ${scan.seen.size} device(s) ${scan.seen}"
                )
                if (outcome == ConnectedAdvertisingProbeResult.CONNECTABLE_ADVERTISEMENT_OBSERVED) {
                    return outcome
                }
                if (outcome != null) failed = true
                if (outcome != null || scan.seen.isEmpty()) {
                    scan.stop()
                    probe = null
                }
                if (attempt < windows - 1) delay(CONNECTED_ADVERTISING_PROBE_GAP_MS)
            }
        } finally {
            probe?.stop()
        }
        return if (failed) {
            ConnectedAdvertisingProbeResult.INCONCLUSIVE
        } else {
            ConnectedAdvertisingProbeResult.NOT_OBSERVED
        }
    }

    /** One scan of [probeAdvertisingWhileConnected]. */
    private inner class ProbeScan(private val scanner: BluetoothLeScanner, private val address: String) : ScanCallback() {
        val result = CompletableDeferred<ConnectedAdvertisingProbeResult>()
        val seen: MutableSet<String> = ConcurrentHashMap.newKeySet()
        private var beganAt: Long? = null

        @SuppressLint("MissingPermission")
        fun start() {
            val settings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .setMatchMode(ScanSettings.MATCH_MODE_AGGRESSIVE)
                .setNumOfMatches(ScanSettings.MATCH_NUM_MAX_ADVERTISEMENT)
                .apply { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) setLegacy(false) }
                .build()
            scanner.startScan(null, settings, this)
            beganAt = budget.begin()
        }

        @SuppressLint("MissingPermission")
        fun stop() {
            runCatching { scanner.stopScan(this) }
                .onFailure { Log.w(TAG, "Could not stop connected-advertising probe", it) }
            beganAt?.let(budget::end)
            beganAt = null
        }

        override fun onScanResult(callbackType: Int, scanResult: ScanResult) {
            seen.add(scanResult.device.address)
            if (scanResult.device.address.equals(address, ignoreCase = true) && scanResult.isConnectable) {
                result.complete(ConnectedAdvertisingProbeResult.CONNECTABLE_ADVERTISEMENT_OBSERVED)
            }
        }

        override fun onScanFailed(errorCode: Int) {
            Log.w(TAG, "Connected-advertising probe failed: code=$errorCode")
            result.complete(ConnectedAdvertisingProbeResult.INCONCLUSIVE)
        }
    }

    /**
     * True if a BLE advertising name looks like a MoonBoard. MoonBoard
     * hardware (and the MoonSimulator) advertises a bare "MoonBoard…" /
     * "Moonboard…" name with no Aurora-style #serial@apiLevel suffix.
     */
    fun isMoonBoardName(name: String): Boolean =
        name.startsWith("MoonBoard") || name.startsWith("Moonboard")

    /**
     * Infer the Aurora-family brand from an advertised board name (FEAT-031).
     * Normalises like BoardSesh's parser — lowercase, strip spaces/hyphens —
     * then matches the family prefix ("Tension Board" → TENSION, "So iLL
     * Board" / "So-iLL Board" → SOILL). Defaults to [BoardBrand.KILTER] for
     * "Kilter Board" and any unrecognised Aurora-named board (the historical
     * default; the Aurora BLE transport is identical across the family, so a
     * misread only mis-selects the LED map/colour table, never the protocol).
     */
    fun auroraBrandFromName(displayName: String): BoardBrand =
        auroraFamilyOrNull(displayName) ?: BoardBrand.KILTER

    private fun normalizedName(name: String): String =
        name.lowercase().replace(" ", "").replace("-", "")

    /** The Aurora family a name starts with, or null for any other name. */
    private fun auroraFamilyOrNull(name: String): BoardBrand? {
        val n = normalizedName(name)
        return when {
            n.startsWith("tension") -> BoardBrand.TENSION
            n.startsWith("grasshopper") -> BoardBrand.GRASSHOPPER
            n.startsWith("decoy") -> BoardBrand.DECOY
            n.startsWith("soill") -> BoardBrand.SOILL
            n.startsWith("touchstone") -> BoardBrand.TOUCHSTONE
            n.startsWith("kilter") -> BoardBrand.KILTER
            else -> null
        }
    }

    /**
     * Parse an Aurora-protocol board name, including the bare form.
     *
     * Kilter-built LED boxes (shipped since mid-2025) advertise only
     * "Kilter Board", with no #serial and no @apiLevel. [parseBoardName]
     * cannot read that, so such boards never showed up and the scan spun
     * forever.
     *
     * The scan has no UUID filter, so a name counts only with evidence that
     * it is a board. The advertised Aurora board service is always enough.
     * Without it, a suffixed name must contain an Aurora family name, as the
     * official apps require ("Printer #751737" is no Kilter, "Boulderhalle
     * Kilter#12@3" is), and a bare name must start with "<family> Board"
     * ("Tensioner" is no Tension board).
     *
     * Without "@apiLevel" the board speaks API 2, the default of both the
     * Aurora and the Kilter app.
     */
    fun parseAuroraName(
        name: String,
        advertisesAuroraService: Boolean,
    ): Triple<String, String, Int>? {
        val family = auroraFamilyOrNull(name)
        parseBoardName(name)?.let { parsed ->
            val namesFamily = family != null || AURORA_NAME_PREFIXES.any { it in normalizedName(name) }
            return parsed.takeIf { advertisesAuroraService || namesFamily }
        }
        val boardNamed = family != null &&
            normalizedName(name).startsWith(family.auroraNamePrefix() + "board")
        if (!advertisesAuroraService && !boardNamed) return null
        val displayName = name.substringBefore('@').trim()
        if (displayName.isEmpty()) return null
        return Triple(displayName, "", 2)
    }

    private val AURORA_NAME_PREFIXES =
        listOf("kilter", "tension", "grasshopper", "decoy", "soill", "touchstone")

    private fun BoardBrand.auroraNamePrefix(): String = when (this) {
        BoardBrand.TENSION -> "tension"
        BoardBrand.GRASSHOPPER -> "grasshopper"
        BoardBrand.DECOY -> "decoy"
        BoardBrand.SOILL -> "soill"
        BoardBrand.TOUCHSTONE -> "touchstone"
        else -> "kilter"
    }

    /**
     * Parse Aurora board BLE name.
     * Supports two formats:
     *   - "BoardName#serial@apiLevel" (e.g. "KilterBoard#ABC123@3")
     *   - "BoardName@apiLevel" (e.g. "Kilter Board@3") — serial defaults to ""
     * The '@' suffix determines the API level (default 2 if absent).
     * @return Triple(displayName, serial, apiLevel) or null if unparseable
     */
    fun parseBoardName(name: String): Triple<String, String, Int>? {
        val hashIdx = name.indexOf('#')
        val atIdx = name.lastIndexOf('@')

        return when {
            // Format: "Name#serial@apiLevel"
            hashIdx >= 0 && atIdx > hashIdx -> {
                val displayName = name.substring(0, hashIdx)
                val serial = name.substring(hashIdx + 1, atIdx)
                val apiLevel = name.substring(atIdx + 1).toIntOrNull() ?: 2
                Triple(displayName, serial, apiLevel)
            }
            // Format: "Name#serial" (no apiLevel)
            hashIdx >= 0 -> {
                val displayName = name.substring(0, hashIdx)
                val serial = name.substring(hashIdx + 1)
                Triple(displayName, serial, 2)
            }
            // Format: "Name@apiLevel" (no serial)
            atIdx >= 0 -> {
                val displayName = name.substring(0, atIdx)
                val apiLevel = name.substring(atIdx + 1).toIntOrNull() ?: return null
                Triple(displayName, "", apiLevel)
            }
            else -> null
        }
    }

    fun isBluetoothEnabled(): Boolean = bluetoothAdapter?.isEnabled == true
}
