package com.cruxcoach.android.ble

import android.annotation.SuppressLint
import android.bluetooth.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.cruxcoach.android.R
import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.domain.board.BoardPacketEncoder
import com.cruxcoach.domain.board.BoardHold
import com.cruxcoach.domain.board.HoldRole
import com.cruxcoach.domain.board.MoonBoardFrameEncoder
import com.cruxcoach.domain.board.ShinyWallFrameEncoder
import com.cruxcoach.domain.board.ShinyWallVariant
import com.cruxcoach.domain.board.MoonBoardLedMode
import com.cruxcoach.domain.board.QuantumBoardPacketEncoder
import com.cruxcoach.domain.board.QuantumBoardModel
import com.cruxcoach.domain.board.QuantumBoardBroadcastParser
import com.cruxcoach.domain.board.QuantumBroadcast
import com.cruxcoach.domain.board.QuantumActivePlayer
import com.cruxcoach.domain.board.QuantumCommand
import kotlinx.coroutines.CancellationException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class ConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    SENDING
}

enum class QuantumCommandFailure {
    ROUTE_IN_USE, SPOT_UNAVAILABLE, COLOR_TAKEN, USER_ID_IN_USE,
    BOARD_FULL, ROUTESETTER_MODE, DIODE_MISSING, ACK_TIMEOUT, REFUSED,
}

/** Whether the cached Quantum roster can be presented as current board truth. */
enum class QuantumControllerSyncStatus {
    UNSYNCED,
    SYNCING,
    LIVE,
    STALE,
}

data class QuantumControllerState(
    val players: List<QuantumActivePlayer> = emptyList(),
    val revision: Long = 0,
    /** Revision of the last complete controller snapshot. Delta acknowledgements
     * increment [revision] but must not satisfy a fresh-read precondition. */
    val authoritativeRevision: Long = 0,
    /** Revision of the last explicit REQUEST_USER_ROUTE_LIST response. fff4
     * reads and activation broadcasts can be complete snapshots, but cannot
     * confirm the freshness of a mutation precondition. */
    val routeListRevision: Long = 0,
    val lastFailure: QuantumCommandFailure? = null,
    /** Command the controller refused with [lastFailure], when it named one. */
    val lastFailedCommand: QuantumCommand? = null,
    /** True only after a controller broadcast supplied real state. */
    val authoritative: Boolean = false,
    val syncStatus: QuantumControllerSyncStatus = QuantumControllerSyncStatus.UNSYNCED,
    /** Monotonic time of the last complete snapshot or trustworthy live delta. */
    val lastAuthoritativeAtElapsedMs: Long? = null,
)

internal fun quantumForegroundRefreshRequired(
    state: QuantumControllerState,
    nowElapsedMs: Long,
    maxAgeMs: Long,
): Boolean = state.syncStatus != QuantumControllerSyncStatus.LIVE ||
    state.lastAuthoritativeAtElapsedMs == null ||
    nowElapsedMs - state.lastAuthoritativeAtElapsedMs >= maxAgeMs

private data class QuantumGattRead(
    val status: Int,
    val value: ByteArray?,
)

private data class PendingGattWrite(
    val gatt: BluetoothGatt,
    val characteristic: BluetoothGattCharacteristic,
    val result: CompletableDeferred<Int>,
)

internal enum class QuantumControllerEvidence {
    AUTHORITATIVE,
    DELTA,
    FAILURE,
    INFORMATIONAL,
    UNSUPPORTED,
}

internal fun classifyQuantumControllerEvidence(
    broadcast: QuantumBroadcast?,
): QuantumControllerEvidence = when (broadcast) {
    is QuantumBroadcast.RouteList, QuantumBroadcast.BoardCleared ->
        QuantumControllerEvidence.AUTHORITATIVE
    is QuantumBroadcast.UserTurnedOff -> QuantumControllerEvidence.DELTA
    is QuantumBroadcast.Exception -> QuantumControllerEvidence.FAILURE
    is QuantumBroadcast.BoardLit -> QuantumControllerEvidence.INFORMATIONAL
    null -> QuantumControllerEvidence.UNSUPPORTED
}

internal fun hasFreshQuantumSnapshot(
    before: QuantumControllerState,
    after: QuantumControllerState,
): Boolean = after.lastFailure == null &&
    after.authoritative &&
    after.authoritativeRevision > before.authoritativeRevision

internal fun hasFreshExplicitQuantumRouteList(
    before: QuantumControllerState,
    after: QuantumControllerState,
): Boolean = after.lastFailure == null && after.authoritative &&
    after.routeListRevision > before.routeListRevision

internal fun quantumReadRequiresRouteListFallback(
    evidence: QuantumControllerEvidence,
): Boolean = evidence != QuantumControllerEvidence.AUTHORITATIVE

internal fun quantumNotificationSetupConfirmed(
    localNotificationsEnabled: Boolean,
    descriptorStatus: Int?,
): Boolean = localNotificationsEnabled && descriptorStatus == BluetoothGatt.GATT_SUCCESS

/** Quantum commands are framed messages, not a byte stream. A controller
 * validates a command (including its CRC) per characteristic write, so the
 * complete frame must fit in one ATT write payload. */
internal fun quantumAttPayloadBytes(mtu: Int): Int = (mtu - 3).coerceAtLeast(0)

internal fun quantumFrameFitsMtu(frameSize: Int, mtu: Int): Boolean =
    frameSize > 0 && frameSize <= quantumAttPayloadBytes(mtu)

internal fun quantumGattWrites(frame: ByteArray, mtu: Int): List<ByteArray>? =
    if (quantumFrameFitsMtu(frame.size, mtu)) listOf(frame) else null

/** One service-discovery completion may advance a GATT attempt. Some Android
 * stacks deliver the callback after our populated-services fallback has fired;
 * others deliver the callback first and leave the fallback runnable queued. */
internal fun serviceDiscoveryCompletionAllowed(
    connecting: Boolean,
    currentGattMatches: Boolean,
    gattClosed: Boolean,
    alreadyHandled: Boolean,
): Boolean = connecting && currentGattMatches && !gattClosed && !alreadyHandled

/** Vendor GATT implementations may throw instead of returning false when a
 * permission changes or their operation queue is broken. Setup has already
 * retired the overall connect timeout, so every such exception must become a
 * normal setup failure rather than strand CONNECTING forever. */
internal suspend fun quantumGattSetupSucceeded(
    block: suspend () -> Boolean,
): Boolean = quantumGattOperationSucceeded(block)

/** Runtime refreshes use the same exception boundary as setup. Android vendor
 * stacks can throw after a permission change instead of reporting a callback
 * failure; cancellation remains structured and is never converted to false. */
internal suspend fun quantumGattOperationSucceeded(
    block: suspend () -> Boolean,
): Boolean = try {
    block()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    false
}

internal enum class GattConnectionCallbackRole { CURRENT, RETIRING_DISCONNECT, STALE }

internal enum class GattDisconnectRequestRole { RETIRE_ACTIVE, PRESERVE_RETIRING, NO_GATT }

internal fun classifyGattDisconnectRequest(
    activeGattPresent: Boolean,
    retiringGattPresent: Boolean,
): GattDisconnectRequestRole = when {
    activeGattPresent -> GattDisconnectRequestRole.RETIRE_ACTIVE
    retiringGattPresent -> GattDisconnectRequestRole.PRESERVE_RETIRING
    else -> GattDisconnectRequestRole.NO_GATT
}

internal fun classifyGattConnectionCallback(
    currentGattMatches: Boolean,
    retiringGattMatches: Boolean,
    newState: Int,
): GattConnectionCallbackRole = when {
    currentGattMatches -> GattConnectionCallbackRole.CURRENT
    retiringGattMatches && newState == BluetoothProfile.STATE_DISCONNECTED ->
        GattConnectionCallbackRole.RETIRING_DISCONNECT
    else -> GattConnectionCallbackRole.STALE
}

internal data class QuantumControllerMetadata(
    val model: QuantumBoardModel,
    val columns: Int,
    val rows: Int,
    /** Seconds after which the controller turns a played route off; 0 = none named. */
    val autoOffSeconds: Int = 0,
) {
    /** Whether the reported grid is the one this app knows for [model]. The
     * sizes come from product data and only the XL's was seen on a board, so
     * a difference is logged, never a reason to refuse the link: the type
     * byte names the model. */
    val sizeMatchesModel: Boolean get() = columns == model.columns && rows == model.rows

    /** Minutes a route played on this controller stays lit. */
    val playMinutes: Int get() = QuantumBoardPacketEncoder.playMinutes(autoOffSeconds)
}

/** Decoder for the controller's 41-byte fff5 record. The type byte must name
 * a known model before it can fence model-scoped writes; an unknown type
 * deliberately leaves the link non-writable. */
internal fun parseQuantumControllerMetadata(bytes: ByteArray): QuantumControllerMetadata? {
    if (bytes.size != 41) return null
    val model = when (bytes[34].toInt() and 0xff) {
        0 -> QuantumBoardModel.XL
        1 -> QuantumBoardModel.M
        2 -> QuantumBoardModel.S
        3 -> QuantumBoardModel.BELAY
        4 -> QuantumBoardModel.L
        else -> return null
    }
    fun u16(offset: Int) = ((bytes[offset].toInt() and 0xff) shl 8) or (bytes[offset + 1].toInt() and 0xff)
    return QuantumControllerMetadata(model, columns = u16(35), rows = u16(37), autoOffSeconds = u16(39))
}

internal fun isScopedQuantumUserId(
    userId: String,
    isOwnedByInstallation: (String) -> Boolean,
): Boolean = !userId.equals(QuantumBoardPacketEncoder.ZERO_UUID, ignoreCase = true) &&
    isOwnedByInstallation(userId)

internal const val QUANTUM_NOTIFICATION_NEED_MORE = 0
internal const val QUANTUM_NOTIFICATION_INVALID = -1

/** Distinguish an incomplete supported broadcast from a prefix which can never
 * become one. Quantum broadcasts have no CRC or delimiter, so invalid input is
 * discarded a byte at a time until the next 0x01 frame marker. */
internal fun quantumNotificationFrameSize(bytes: ByteArray): Int {
    if (bytes.isEmpty()) return QUANTUM_NOTIFICATION_NEED_MORE
    if ((bytes[0].toInt() and 0xff) != 1) return QUANTUM_NOTIFICATION_INVALID
    if (bytes.size < 2) return QUANTUM_NOTIFICATION_NEED_MORE
    val command = bytes[1].toInt() and 0xff
    if (command and 0x80 != 0) return 3
    return when (command) {
        0x41, 0x44, 0x47 -> {
            if (bytes.size < 4) QUANTUM_NOTIFICATION_NEED_MORE
            else {
                val players = bytes[2].toInt() and 0xff
                if (players > QuantumBoardBroadcastParser.MAX_PLAYERS || bytes[3].toInt() != 0) {
                    QUANTUM_NOTIFICATION_INVALID
                }
                else 4 + players * QuantumBoardBroadcastParser.PLAYER_BYTES
            }
        }
        0x43 -> 21
        0x45 -> 6
        0x64 -> 3
        else -> QUANTUM_NOTIFICATION_INVALID
    }
}

internal data class RecoveredQuantumNotification(
    val bytes: ByteArray,
    /** True when the frame used bytes from more than one callback. With no
     * delimiter or CRC this is authoritative only inside a freshly reset,
     * explicit route-list request generation. */
    val crossedCallbackBoundary: Boolean,
)

/** Stateful fff1 decoder with an explicit generation reset. A pending prefix
 * can never make later callback bytes authoritative by itself: every frame
 * recovered from that callback is marked cross-boundary, including leftovers
 * after a fabricated first length. */
internal class QuantumNotificationAccumulator {
    private val buffer = mutableListOf<Byte>()

    fun reset() = synchronized(buffer) { buffer.clear() }

    fun consume(bytes: ByteArray): List<RecoveredQuantumNotification> = synchronized(buffer) {
        val crossedBoundary = buffer.isNotEmpty()
        if (!crossedBoundary) {
            // One notification is one answer. A complete one may carry bytes
            // past the frame (a CRC, padding): they belong to it, not to the
            // next frame.
            val size = QuantumBoardBroadcastParser.expectedFrameSize(bytes)
            if (size != null && bytes.size >= size) {
                return@synchronized listOf(RecoveredQuantumNotification(bytes.copyOf(), crossedCallbackBoundary = false))
            }
        }
        buffer += bytes.toList()
        buildList {
            while (buffer.isNotEmpty()) {
                if ((buffer.first().toInt() and 0xff) != 1) {
                    buffer.removeAt(0)
                    continue
                }
                val candidate = buffer.toByteArray()
                val expected = quantumNotificationFrameSize(candidate)
                if (expected == QUANTUM_NOTIFICATION_NEED_MORE) break
                if (expected == QUANTUM_NOTIFICATION_INVALID) {
                    buffer.removeAt(0)
                    continue
                }
                if (candidate.size < expected) break
                add(
                    RecoveredQuantumNotification(
                        bytes = candidate.copyOf(expected),
                        crossedCallbackBoundary = crossedBoundary,
                    ),
                )
                repeat(expected) { buffer.removeAt(0) }
            }
        }
    }
}

internal fun quantumCommandFailure(code: Int): QuantumCommandFailure = when (code) {
    5 -> QuantumCommandFailure.ROUTE_IN_USE
    6 -> QuantumCommandFailure.SPOT_UNAVAILABLE
    7 -> QuantumCommandFailure.COLOR_TAKEN
    8 -> QuantumCommandFailure.USER_ID_IN_USE
    9 -> QuantumCommandFailure.BOARD_FULL
    10 -> QuantumCommandFailure.ROUTESETTER_MODE
    11 -> QuantumCommandFailure.DIODE_MISSING
    254 -> QuantumCommandFailure.ACK_TIMEOUT
    else -> QuantumCommandFailure.REFUSED
}

/** The refusal in the controller's answer to [command], or null. fff4 keeps
 * the last answer, so another command's refusal is no answer to this one. */
internal fun quantumAnswerFailure(
    answer: QuantumBroadcast?,
    command: QuantumCommand,
): QuantumCommandFailure? =
    (answer as? QuantumBroadcast.Exception)
        ?.takeIf { it.failedCommand == command }
        ?.let { quantumCommandFailure(it.code) }

internal fun quantumPlayersMatch(
    expected: List<QuantumActivePlayer>,
    actual: List<QuantumActivePlayer>,
): Boolean = expected.map {
    // remainingSeconds naturally ticks between the two reads and is not an
    // occupancy/conflict dimension. Route, owner and colour are the mutation
    // guard.
    listOf(it.routeId.lowercase(), it.userId.lowercase(), (it.color and 0xffffff).toString())
}.sortedBy { it.joinToString("|") } == actual.map {
    listOf(it.routeId.lowercase(), it.userId.lowercase(), (it.color and 0xffffff).toString())
}.sortedBy { it.joinToString("|") }

internal fun hasCompleteQuantumLedMapping(
    holds: List<BoardHold>,
    placementToLed: Map<Int, Int>,
): Boolean = holds.isNotEmpty() && holds.all { hold ->
    placementToLed[hold.placementId]?.let { it in 0..0xffff } == true
}

internal fun hasConfirmableQuantumDiodeCount(holds: List<BoardHold>): Boolean =
    holds.size <= QuantumBoardPacketEncoder.ACTIVATE_CHUNK_LIMIT

internal fun boardScopedCommandAllowed(
    connectedBrand: BoardBrand?,
    expectedBrand: BoardBrand?,
): Boolean = expectedBrand == null || connectedBrand == expectedBrand

internal fun quantumBoardWriteFenceMatches(
    connectedBoard: DiscoveredBoard?,
    connectedModel: QuantumBoardModel?,
    expectedBoard: BoardLayerBoardIdentity?,
): Boolean {
    if (connectedBoard?.boardBrand != BoardBrand.QUANTUM || expectedBoard == null) return false
    val expectedModel = QuantumBoardModel.fromProductSizeId(expectedBoard.productSizeId)
        ?: return false
    if (connectedModel != expectedModel) return false
    val physical = runCatching { PhysicalBoardIdentity.resolve(connectedBoard) }.getOrNull()
        ?: return false
    return physical.value == expectedBoard.physicalBoardId
}

/** fff4 can expose the controller's cached last event. A complete route list
 * is usable as an observational snapshot, but a cached TURN_OFF_ALL event is
 * not proof that the shared wall is currently empty. */
internal fun classifyQuantumFff4Evidence(
    broadcast: QuantumBroadcast?,
): QuantumControllerEvidence = when (broadcast) {
    QuantumBroadcast.BoardCleared -> QuantumControllerEvidence.INFORMATIONAL
    else -> classifyQuantumControllerEvidence(broadcast)
}

internal fun quantumFff4PublishesSnapshot(broadcast: QuantumBroadcast?): Boolean =
    broadcast is QuantumBroadcast.RouteList

/** A read from fff4 immediately following our serialized route-list request is
 * the controller's response on deployed Quantum XL firmware. Keep the command
 * check: a cached ACTIVATE_WALL/BOARD_SWIPE snapshot is useful observation but
 * must not confirm the explicit mutation fence. */
internal fun quantumFff4ConfirmsExplicitRouteList(broadcast: QuantumBroadcast?): Boolean =
    broadcast is QuantumBroadcast.RouteList &&
        broadcast.command == com.cruxcoach.domain.board.QuantumCommand.REQUEST_USER_ROUTE_LIST

internal fun genericBoardClearAllowed(connectedBrand: BoardBrand?): Boolean =
    connectedBrand != BoardBrand.QUANTUM

internal fun moonBoardCommandAllowed(connectedBrand: BoardBrand?): Boolean =
    connectedBrand == BoardBrand.MOONBOARD

internal fun shinyWallCommandAllowed(connectedBrand: BoardBrand?): Boolean =
    connectedBrand == BoardBrand.SHINYWALL

/** Aurora packets (climbs, raw chunks, animations) only go to links that can
 *  take them. A Shiny Wall would read them as garbage text. */
internal fun auroraPacketsAllowed(connectedBrand: BoardBrand?): Boolean =
    connectedBrand != BoardBrand.QUANTUM && connectedBrand != BoardBrand.SHINYWALL

/** First characteristic with [uuid] in any of [services] (Shiny Wall has no fixed service). */
internal fun findCharacteristicInServices(
    services: List<BluetoothGattService>,
    uuid: java.util.UUID,
): BluetoothGattCharacteristic? = services.firstNotNullOfOrNull { it.getCharacteristic(uuid) }

/** Pause before a Shiny Wall write that starts a message (clear, route), and
 *  between the chunks of one message: the controller's own app waits 100 ms
 *  before a message's first chunk and 50 ms between chunks, always writing
 *  with response. */
internal const val SHINY_WALL_MESSAGE_GAP_MS = 100L
internal const val SHINY_WALL_CHUNK_GAP_MS = 50L

internal fun shinyWallGapBeforeMs(chunk: ByteArray): Long =
    if (ShinyWallFrameEncoder.startsMessage(chunk)) SHINY_WALL_MESSAGE_GAP_MS else SHINY_WALL_CHUNK_GAP_MS

internal fun quantumRefreshFailureRequiresDisconnect(
    currentGattMatches: Boolean,
    connectedBrand: BoardBrand?,
): Boolean = currentGattMatches && connectedBrand == BoardBrand.QUANTUM

/**
 * Whether the last chunk of a frame asks for an answer although the link writes without one.
 *
 * Without an answer Android only knows that it handed the bytes over, so a board whose service
 * is gone from a live link (a relay phone that stopped sharing, a closed simulator) took every
 * climb as "sent". A characteristic that offers both kinds of write has to answer, and one
 * answer per frame is enough: the chunks before it travel in order.
 */
internal fun lastChunkAsksForAnswer(writeType: Int, characteristicProperties: Int): Boolean =
    writeType == BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE &&
        (characteristicProperties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0

/** ATT "Invalid Handle" and "Attribute Not Found": what was written to does not exist any more. */
internal fun meansServiceIsGone(status: Int): Boolean = status == 0x01 || status == 0x0A

/** Gap the Kilter app leaves between chunks to a write-only LED box. */
internal const val AURORA_WRITE_ONLY_CHUNK_DELAY_MS = 100L

/**
 * Pause between Aurora chunks, decided by the controller's RX characteristic
 * and its advertised identity.
 *
 * The Kilter-built LED box (since mid-2025, advertised as a bare "Kilter
 * Board") accepts write-with-response only, and the Kilter app writes it in
 * 20-byte chunks 100 ms apart. A write ack says the radio got the chunk, not
 * that the box's parser has consumed it (the MoonBoard UART bridge drops
 * fragments that arrive too fast, see MOONBOARD_UART_INTER_CHUNK_DELAY_MS).
 * A box that advertises no serial gets the same treatment even if its RX
 * offers write-without-response: the property bit of these boxes is known
 * only from field telemetry, and the official app paces every box.
 * Boxes with a serial that offer write-without-response keep the fast path.
 */
internal fun auroraWritePacingMs(
    connectedBrand: BoardBrand?,
    characteristicProperties: Int,
    advertisesSerial: Boolean = true,
): Long =
    if (connectedBrand != null &&
        connectedBrand != BoardBrand.QUANTUM &&
        connectedBrand != BoardBrand.MOONBOARD &&
        connectedBrand != BoardBrand.SHINYWALL &&
        ((characteristicProperties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) == 0 ||
            !advertisesSerial)
    ) {
        AURORA_WRITE_ONLY_CHUNK_DELAY_MS
    } else {
        0L
    }

/**
 * Outcome of one attempt to push a frame nobody asked for — an LED animation
 * frame, see [BoardBleConnection.sendAnimationLeds].
 *
 * The distinction that matters is between a link that is *busy* and a link that
 * is *gone*. Background traffic has to give way to a deliberate send without
 * concluding that the board went away, so a caller needs to be able to tell a
 * retry-later from an error.
 */
enum class FrameSendResult {
    /** Written. */
    SENT,

    /**
     * Not written and nothing is wrong: someone else is mid-send, the link is not
     * up, hold cleaning owns the wall, the wall no longer shows the climb the frame
     * was made from, or an API-2 box would show the frame dark.
     */
    DEFERRED,

    /** The write itself failed. */
    FAILED,
}

/**
 * The outcome of one write to the board: whether it went through, and the [BoardBleConnection.boardWrites]
 * count of its last attempt, or null when nothing was written. A failed write may still have changed
 * what the board shows. [replaced] is the climb that was lit until then, where the write tells.
 */
data class BoardWrite(val done: Boolean, val write: Long?, val replaced: SentPicture? = null) {
    companion object {
        val NONE = BoardWrite(false, null)
    }
}

/**
 * Manages GATT connection to an Aurora Climbing board and sends hold/clear packets.
 *
 * Write flow control: waits for onCharacteristicWrite callback before sending
 * the next chunk, preventing BLE write queue overflow on Android 9.
 *
 * GATT lifecycle on Android <12 (research-backed):
 *  1. connectGatt() MUST be called from Main-Thread (callback delivery depends on caller's Looper)
 *  2. disconnect() → wait for STATE_DISCONNECTED callback → delay 300ms → refresh() → close() → null
 *  3. Wait 1000ms before next connectGatt() (GATT slot release is async on Android 9-11)
 *  4. Stop BLE scanners 500ms before connectGatt() (shared radio contention)
 *  5. Always use TRANSPORT_LE, never TRANSPORT_AUTO
 */
class BoardBleConnection(
    private val context: Context,
    private val ownsQuantumUserId: (String) -> Boolean = { false },
) {

    private companion object {
        const val TAG = "BoardBleConnection"
        const val WRITE_TIMEOUT_MS = 5000L
        /** In place of a GATT status: nothing came within [WRITE_TIMEOUT_MS]. */
        const val NO_ANSWER = -1
        const val QUANTUM_CONFIRM_TIMEOUT_MS = 3000L
        const val QUANTUM_REFRESH_INTERVAL_MS = 10_000L
        const val CLOSE_SAFETY_TIMEOUT_MS = 5000L
        /** Long enough to ride out a brief stack hiccup, short enough to notice a dead link. */
        const val LINK_WATCHDOG_INTERVAL_MS = 8_000L

        // Per-attempt connect budget × silent retries. Legacy stacks (9-11)
        // routinely fail a first direct connect with a transient status 133;
        // retrying quietly beats surfacing every radio hiccup as a silent
        // drop the user must re-tap through. Worst case ≈ 3 × (10 s + 0.6 s),
        // close to the old single 30 s window — but a transient failure now
        // recovers unattended in seconds.
        const val CONNECT_ATTEMPT_TIMEOUT_MS = 10_000L
        const val MAX_CONNECT_ATTEMPTS = 3
        const val CONNECT_RETRY_DELAY_MS = 600L

        // Timing delays for Android <12 BLE stack quirks
        const val DELAY_CLOSE_AFTER_DISCONNECT_MS = 300L
        const val DELAY_RECONNECT_LEGACY_MS = 1000L
        const val DELAY_RECONNECT_MODERN_MS = 200L
        const val DELAY_SCAN_SETTLE_MS = 500L
        const val DELAY_PRE_DISCOVERY_LEGACY_MS = 300L
        const val QUANTUM_MTU_TIMEOUT_MS = 3_000L
        /** Pause between fff4 reads while a Quantum command waits for its answer. */
        const val QUANTUM_ANSWER_SETTLE_MS = 250L
        /** How long a Quantum command waits for its answer; silence is no refusal. */
        const val QUANTUM_ANSWER_TIMEOUT_MS = 1_000L
        /** Pause between fff4 reads while a route list request waits for its answer. */
        const val QUANTUM_ROUTE_LIST_READ_INTERVAL_MS = 250L
        const val DEFAULT_ATT_MTU = 23
        const val SERVICE_DISCOVERY_CALLBACK_FALLBACK_MS = 3_500L
        /**
         * MoonBoard's NUS characteristic acknowledges an ATT write before the
         * controller's UART parser has necessarily consumed it.  In particular
         * Android 15 can deliver three successful callbacks for a normal climb
         * in under 10 ms; the physical controller then sees an incomplete
         * command.  Keep the complete `l#...#` command ordered, but give the
         * UART bridge one short connection interval between fragments.
         */
        const val MOONBOARD_UART_INTER_CHUNK_DELAY_MS = 100L
        /** How long an idle release may wait to put the static colours back. */
        const val IDLE_RESTORE_TIMEOUT_MS = 3_000L
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    private val _connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _connectedBoardName = MutableStateFlow<String?>(null)
    val connectedBoardName: StateFlow<String?> = _connectedBoardName.asStateFlow()

    // Brand of the board this GATT actually belongs to (from the
    // DiscoveredBoard passed to connect()). Send paths must guard against
    // THIS, not the active-board pref: switching the active board in
    // Settings never disconnects, so the pref can diverge from the board
    // that is still on the other end of the link. Null while disconnected.
    private val _connectedBoardBrand = MutableStateFlow<BoardBrand?>(null)
    val connectedBoardBrand: StateFlow<BoardBrand?> = _connectedBoardBrand.asStateFlow()

    /** Model proven by the connected controller's fff5 metadata. Null means
     * model-scoped Quantum writes must remain fenced off. */
    private val _connectedQuantumModel = MutableStateFlow<QuantumBoardModel?>(null)
    val connectedQuantumModel: StateFlow<QuantumBoardModel?> =
        _connectedQuantumModel.asStateFlow()

    /** The last route played on Quantum, and whether the route list read
     * right after it named it. */
    private data class QuantumPlay(val routeId: String, val userId: String, val color: Int, val listed: Boolean)

    @Volatile
    private var lastQuantumPlay: QuantumPlay? = null

    /** Routes of this phone that were painted again (their play time starts
     * anew on the wall) and until when this phone's clock has them lit. */
    private val quantumRepaintedUntil = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private val quantumMarkStore = QuantumMarkedRouteStore(context)

    /** This phone's route the wall shows with start/finish hold types, for the board picture. */
    val quantumMarkedRouteRef: StateFlow<QuantumMarkedRouteRef?> get() = quantumMarkStore.ref

    /** This phone's route that may carry start/finish hold types (see
     * QuantumHoldTypes.kt), so it can be repainted before the board stops
     * being this one route. Kept across an app restart; written under
     * [writeMutex]. */
    private var quantumMarkedRoute: QuantumMarkedRoute?
        get() = quantumMarkStore.value
        set(value) { quantumMarkStore.value = value }

    /** Last value read from fff4, to tell a new answer from the one before. */
    private var lastQuantumFff4: ByteArray? = null

    /** Minutes a route played on the connected Quantum controller stays lit,
     * from its fff5 auto-off time. */
    @Volatile
    var quantumPlayMinutes: Int = QuantumBoardPacketEncoder.DEFAULT_PLAY_MINUTES
        private set

    // Localized reason (string-res id) why the last connect attempt was torn
    // down at service discovery — currently only the unsupported RedBear-UART
    // MoonBoard LED-kit generation. Survives the disconnect (so the sheet can
    // show it on the scan list the user lands back on) and is cleared on the
    // next connect attempt. Null = no known failure reason.
    private val _connectFailureReason = MutableStateFlow<Int?>(null)
    val connectFailureReason: StateFlow<Int?> = _connectFailureReason.asStateFlow()

    private var gatt: BluetoothGatt? = null
    private var serviceDiscoveryGatt: BluetoothGatt? = null
    private var serviceDiscoveryHandledGatt: BluetoothGatt? = null
    private var mtuRequestGatt: BluetoothGatt? = null
    /** The GATT object whose radio link came up; an attempt called off before that has no end to wait for. */
    private var linkUpGatt: BluetoothGatt? = null
    private var negotiatedMtu: Int = DEFAULT_ATT_MTU
    /** What this link last put on a Shiny Wall (variant + state vector), so
     *  editor and game updates can send only the holds that change. Null
     *  whenever the wall's state is unknown: new link, clear, cleaning, or a
     *  failed write. */
    @Volatile private var shinyWallShown: Pair<ShinyWallVariant, IntArray>? = null
    private var writeCharacteristic: BluetoothGattCharacteristic? = null
    /** Default gap between chunks for this link; see [auroraWritePacingMs]. */
    private var writePacingMs = 0L
    /** The board offers writes with an answer but refuses them, or never gave one; see [writeLastChunk]. */
    private var refusesAnswers = false
    /** By address: whether a board that offers writes with an answer ever gave one, or stayed silent when first asked. */
    private val answersWrites = ConcurrentHashMap<String, Boolean>()
    /** Completed [writeChunks] calls; with [animationFrameWrite] it tells whether
     *  the wall shows an LED-animation frame. Written under [writeMutex]. */
    private var writeCount = 0L
    /** [writeCount] right after the last animation frame went out. */
    private var animationFrameWrite = -1L
    private val _boardWrites = MutableStateFlow(0L)
    /** Started [writeChunks] calls, failed ones included: once it moves on, the board may show
     *  something other than the frame written at an earlier count. Written under [writeMutex]. */
    val boardWrites: StateFlow<Long> = _boardWrites.asStateFlow()
    private var encoder: BoardPacketEncoder = BoardPacketEncoder(3)

    private val cleaningStorage = BoardCleaningStorage(context)
    private val cleaning = BoardCleaningSession(cleaningStorage.load(), cleaningStorage::save)
    val cleaningState: StateFlow<BoardCleaningState> = cleaning.state
    /** Fences a logbook read for hold cleaning to the connection it started on. */
    fun cleaningTicket(): Long = cleaning.ticket()
    /** Today's logged holds for the board that was attached at [ticket]. */
    fun updateCleaningLog(ticket: Long, date: String, entries: List<LoggedHolds>) =
        cleaning.logged(ticket, date, entries)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var linkWatchdogJob: Job? = null

    /** The GATT whose services are being re-read after onServiceChanged, if any. */
    @Volatile private var serviceRecheckGatt: BluetoothGatt? = null

    /** Completed with the status of that re-read. */
    private var serviceRecheckResult: CompletableDeferred<Int>? = null

    private fun dropAfterServiceLoss(detail: String) {
        Log.w(TAG, "Board service gone from a live link ($detail) — disconnecting")
        disconnect()
        onRestartScannersAfterConnect?.invoke()
    }

    // Some stacks never deliver STATE_DISCONNECTED when the adapter is switched off. The link
    // then stayed "connected" on every screen and sends failed silently; retire it ourselves.
    private val adapterStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
            val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
            if (state == BluetoothAdapter.STATE_OFF &&
                _connectionState.value != ConnectionState.DISCONNECTED
            ) {
                Log.w(TAG, "Bluetooth adapter turned off while connected; disconnecting")
                disconnect()
            }
        }
    }

    init {
        runCatching {
            context.registerReceiver(adapterStateReceiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED))
        }
        // Every path that reaches CONNECTED gets the watchdog — sends, resends and the relay
        // guest path each set the state themselves, and tying it to one of them missed the rest.
        // Not CONNECTING: the stack lists a board only once it answered, so the watchdog ended
        // every slow attempt after 16 s, in the middle of a retry and without a reason.
        scope.launch {
            _connectionState.collect { state ->
                if (state != ConnectionState.CONNECTED && state != ConnectionState.SENDING) {
                    linkWatchdogJob?.cancel()
                    linkWatchdogJob = null
                } else {
                    currentBoard?.address?.let { address ->
                        if (linkWatchdogJob?.isActive != true) startLinkWatchdog(address)
                    }
                }
            }
        }
    }

    /**
     * Periodic reality check while we believe we are connected. A board that is switched off or
     * taken over by another phone does not always produce a STATE_DISCONNECTED callback on every
     * stack, and the app then kept claiming a link that no longer carries sends.
     */

    @SuppressLint("MissingPermission")
    private fun startLinkWatchdog(address: String) {
        linkWatchdogJob?.cancel()
        linkWatchdogJob = scope.launch {
            // Two strikes: a single miss can be a momentary stack inconsistency, and dropping a
            // healthy link would be worse than showing a stale one for another 8 seconds.
            var misses = 0
            while (true) {
                delay(LINK_WATCHDOG_INTERVAL_MS)
                if (_connectionState.value == ConnectionState.DISCONNECTED) return@launch
                if (currentBoard?.address != address) return@launch
                val stackConnected = runCatching {
                    val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
                    // Two independent signals: a relay operator that simply disappears leaves one
                    // of them stale on some stacks, so a link counts as alive only if both agree.
                    val listed = manager.getConnectedDevices(BluetoothProfile.GATT)
                        .any { it.address == address }
                    val reported = manager.adapter?.getRemoteDevice(address)?.let { device ->
                        manager.getConnectionState(device, BluetoothProfile.GATT) ==
                            BluetoothProfile.STATE_CONNECTED
                    } ?: false
                    listed && reported
                }.getOrElse { return@launch }
                misses = if (stackConnected) 0 else misses + 1
                if (misses >= 2) {
                    Log.w(TAG, "Link watchdog: $address gone from the stack twice; dropping stale state")
                    disconnect()
                    return@launch
                }
            }
        }
    }
    private var disconnectJob: Job? = null
    private var connectionTimeoutJob: Job? = null
    private var closeSafetyJob: Job? = null
    private var connectJob: Job? = null
    private var quantumSetupJob: Job? = null
    private var quantumRefreshJob: Job? = null

    // Silent-retry bookkeeping for the in-flight connect: the board being
    // connected and which attempt (1-based) is currently running. State stays
    // CONNECTING across quiet retries so the UI shows one continuous attempt.
    private var currentBoard: DiscoveredBoard? = null
    /** Full scan descriptor for features that must preserve the controller API level. */
    val connectedBoard: DiscoveredBoard?
        get() = _connectedBoardDescriptor.value
    private val _connectedBoardDescriptor = MutableStateFlow<DiscoveredBoard?>(null)
    val connectedBoardDescriptor: StateFlow<DiscoveredBoard?> =
        _connectedBoardDescriptor.asStateFlow()
    private var connectAttempt = 0
    /** Retry budget of the in-flight connect; see [connect]. */
    private var attemptBudget = MAX_CONNECT_ATTEMPTS

    var autoDisconnectSeconds: Int = 0
        set(value) {
            field = value
            // Settings can change while GATT is already idle. Re-evaluate the
            // live timer immediately instead of waiting for the next write or
            // connection-state callback.
            resetIdleTimer()
        }
    // FEAT-044 coexistence: several features (a shared session, the CruxRelay)
    // can independently keep the board link parked. The idle timer is suppressed
    // while ANY owner holds it; auto-disconnect fires only once ALL have
    // released. Set semantics = idempotent per owner, so a feature may acquire
    // more than once (e.g. startQueue + promoteToHost) and release once.
    private val keepAliveOwners = mutableSetOf<String>()
    private val keepAliveLock = Any()
    private val automaticProjectionPauseOwners = mutableSetOf<String>()

    private val _automaticProjectionPaused = MutableStateFlow(false)

    /** A manual editor may be visible above a still-alive climb-detail ViewModel. */
    val automaticProjectionPaused: Boolean
        get() = synchronized(keepAliveLock) { automaticProjectionPauseOwners.isNotEmpty() }

    /** [automaticProjectionPaused], for whoever has to act the moment an editor opens. */
    val automaticProjectionPausedFlow: StateFlow<Boolean> = _automaticProjectionPaused.asStateFlow()

    fun pauseAutomaticProjection(owner: String) {
        _automaticProjectionPaused.value = synchronized(keepAliveLock) {
            automaticProjectionPauseOwners.add(owner)
            true
        }
    }

    fun resumeAutomaticProjection(owner: String) {
        _automaticProjectionPaused.value = synchronized(keepAliveLock) {
            automaticProjectionPauseOwners.remove(owner)
            automaticProjectionPauseOwners.isNotEmpty()
        }
    }
    private val _keepAliveActive = MutableStateFlow(false)
    /** True while a session or the relay owns the physical board connection. */
    val keepAliveActive: StateFlow<Boolean> = _keepAliveActive.asStateFlow()
    /** Diagnostic truth: whether the current idle countdown can disconnect GATT. */
    val idleDisconnectArmed: Boolean get() = disconnectJob?.isActive == true

    fun acquireKeepAlive(owner: String) {
        val owners = synchronized(keepAliveLock) {
            keepAliveOwners.add(owner)
            _keepAliveActive.value = keepAliveOwners.isNotEmpty()
            keepAliveOwners.toList()
        }
        Log.d(TAG, "keepAlive acquired by $owner — holders=$owners")
        // A timer armed BEFORE the acquire keeps running otherwise: sharing
        // started 3 s before a 60 s idle timer expired dropped the board out
        // from under the relay. Suppression has to cancel what is pending,
        // not just skip the next arming.
        resetIdleTimer()
    }

    fun releaseKeepAlive(owner: String) {
        val owners = synchronized(keepAliveLock) {
            keepAliveOwners.remove(owner)
            _keepAliveActive.value = keepAliveOwners.isNotEmpty()
            keepAliveOwners.toList()
        }
        Log.d(TAG, "keepAlive released by $owner — holders=$owners")
        if (owners.isEmpty()) resetIdleTimer() // last owner let go → allow idle-disconnect again
    }

    /** True when disconnecting for [owner] would interrupt another feature. */
    fun hasOtherKeepAliveOwners(owner: String): Boolean =
        synchronized(keepAliveLock) { keepAliveOwners.any { it != owner } }

    /**
     * As [hasOtherKeepAliveOwners] for a session that takes the wall over: a
     * climb that waits for its holds gives way and does not keep the
     * controller from the session's host.
     */
    fun hasOwnersASessionMustNotInterrupt(): Boolean =
        synchronized(keepAliveLock) {
            keepAliveOwners.any { it != BoardConnectionOwner.SESSION && it != BoardConnectionOwner.WAITING_CLIMB }
        }

    fun isKeptAliveBy(owner: String): Boolean =
        synchronized(keepAliveLock) { owner in keepAliveOwners }

    private fun isKeepAliveHeld(): Boolean =
        synchronized(keepAliveLock) { keepAliveOwners.isNotEmpty() }

    /**
     * The board, layout and size the board-size check confirmed on this link: the user saw the
     * connected board light that size's holds. [BoardSwitchLinkPolicy] keeps the link when it is
     * saved, also after the check has closed: the board picker saves it on its own Confirm. Only
     * for this link: every disconnect and every new connection attempt drops it.
     */
    internal val sizeConfirmedOnBoard: ActiveBoardSelection?
        get() {
            val noted = sizeConfirmation ?: return null
            return noted.selection.takeIf { isLinkUp() && noted.address == currentBoard?.address }
        }

    private class LinkNote(val address: String?, val selection: ActiveBoardSelection)

    @Volatile
    private var sizeConfirmation: LinkNote? = null

    internal fun noteSizeConfirmed(selection: ActiveBoardSelection) {
        // A link that dropped meanwhile must not hand it to the next one.
        sizeConfirmation = if (isLinkUp()) LinkNote(currentBoard?.address, selection) else null
    }

    /**
     * The layout and size the climber accepted for the connected board ("Switch" in the connection
     * sheet): used on it before, or named by Kilter's gym list. Applying them corrects the selection toward
     * this board, so [BoardSwitchLinkPolicy] keeps the link. Only for this link, like
     * [sizeConfirmedOnBoard].
     */
    internal val setupAcceptedForBoard: ActiveBoardSelection?
        get() {
            val noted = acceptedSetup ?: return null
            return noted.selection.takeIf { isLinkUp() && noted.address == currentBoard?.address }
        }

    @Volatile
    private var acceptedSetup: LinkNote? = null

    internal fun noteSetupAccepted(selection: ActiveBoardSelection) {
        acceptedSetup = if (isLinkUp()) LinkNote(currentBoard?.address, selection) else null
    }

    private fun isLinkUp(): Boolean =
        _connectionState.value.let { it == ConnectionState.CONNECTED || it == ConnectionState.SENDING }

    /**
     * Records what a completed advertising probe saw while we hold GATT.
     *
     * [advertises] true means the controller was seen advertising connectably
     * — a peripheral is reachable exactly while it advertises, so that settles
     * it. False is only ever passed for a scan that ran to the end and saw
     * nothing, which is the one thing that can correct a stale "accepts
     * several"; an inconclusive scan does not call this at all.
     *
     * Both directions land on the live descriptor, not just in storage. The
     * downgrade used to be written to preferences only, so for the rest of
     * that connection the app still treated a controller it had just proven
     * exclusive as shared: the "share this board" control stayed hidden,
     * idle release stayed suppressed, and the correction took effect only on
     * the next connect.
     */
    fun recordAdvertisingWhileConnected(address: String, advertises: Boolean = true) {
        if (_connectionState.value != ConnectionState.CONNECTED &&
            _connectionState.value != ConnectionState.SENDING
        ) return
        val board = currentBoard?.takeIf { it.address.equals(address, ignoreCase = true) } ?: return
        if (board.advertisesWhileConnected == advertises) return
        val updated = board.copy(advertisesWhileConnected = advertises)
        currentBoard = updated
        _connectedBoardDescriptor.value = updated
        Log.i(
            TAG,
            if (advertises) "Controller advertises while connected — accepts more clients"
            else "Controller did not advertise on a completed scan — exclusive",
        )
        // Capacity just changed; idle release only applies to an exclusive board.
        resetIdleTimer()
    }

    // Write flow control: signaled by onCharacteristicWrite callback.
    // @Volatile: callback may arrive on a GATT-stack Binder thread on some
    // Android versions, so writer/reader visibility must be guaranteed.
    @Volatile
    private var pendingWrite: PendingGattWrite? = null
    @Volatile
    private var descriptorDeferred: CompletableDeferred<Int>? = null
    @Volatile
    private var quantumReadDeferred: CompletableDeferred<QuantumGattRead>? = null
    @Volatile
    private var quantumMetadataReadDeferred: CompletableDeferred<QuantumGattRead>? = null
    /** Some deployed Quantum controllers expose fff4 in their GATT table but
     * never answer reads. Once that is observed for the current GATT, skip the
     * optional characteristic and use the explicit route-list command. This
     * also prevents a late, tokenless read callback from being mistaken for a
     * later fff4 read without throwing away an otherwise writable link. */
    @Volatile
    private var quantumStateReadUsable = true
    private val writeMutex = Mutex()

    private val _quantumControllerState = MutableStateFlow(QuantumControllerState())
    val quantumControllerState: StateFlow<QuantumControllerState> =
        _quantumControllerState.asStateFlow()
    private val quantumNotificationAccumulator = QuantumNotificationAccumulator()
    @Volatile
    private var quantumRouteListRequestActive = false

    // Track whether disconnect() was called by us (vs. remote disconnect).
    @Volatile
    private var userDisconnecting = false

    // Identity-scoped close fence. A delayed callback for an older retry must
    // never consume the close flag belonging to a newer GATT attempt.
    @Volatile
    private var closedGatt: BluetoothGatt? = null

    // disconnect() clears [gatt] immediately so callers see DISCONNECTED, but
    // the old object still needs its eventual callback/close without being
    // mistaken for a later retry attempt.
    @Volatile
    private var userDisconnectGatt: BluetoothGatt? = null

    private fun isGattClosed(candidate: BluetoothGatt): Boolean = closedGatt === candidate

    // Signals when GATT close() completes. On Android <12, the BLE stack releases
    // client slots asynchronously — reconnecting before close() finishes causes
    // slot exhaustion and permanent connection failure.
    private var pendingClose: CompletableDeferred<Unit>? = null

    // Callback to stop external scanners before GATT connect.
    // Set by the caller (e.g. BleConnectionViewModel) to pause NearbyClimbScanner.
    var onStopScannersForConnect: (() -> Unit)? = null
    var onRestartScannersAfterConnect: (() -> Unit)? = null

    // Remember last sent climb for live color preview
    private var lastHolds: List<BoardHold>? = null
    private var lastPlacementToLed: Map<Int, Int>? = null
    private var lastClimbUuid: String? = null
    private var lastSendBoardAddress: String? = null
    private var lastSendBoardBrand: BoardBrand? = null

    private fun cancelQuantumGattOperations() {
        quantumSetupJob?.cancel()
        quantumSetupJob = null
        quantumRefreshJob?.cancel()
        quantumRefreshJob = null
        descriptorDeferred?.complete(BluetoothGatt.GATT_FAILURE)
        descriptorDeferred = null
        quantumReadDeferred?.complete(QuantumGattRead(BluetoothGatt.GATT_FAILURE, null))
        quantumReadDeferred = null
        quantumMetadataReadDeferred?.complete(QuantumGattRead(BluetoothGatt.GATT_FAILURE, null))
        quantumMetadataReadDeferred = null
        quantumRouteListRequestActive = false
        quantumNotificationAccumulator.reset()
        lastQuantumFff4 = null
    }

    private val _litFrame = MutableStateFlow<LitFrame?>(null)
    /** Numbers [LitFrame.sendId]; written under [writeMutex]. */
    private var litFrameSends = 0L

    /**
     * What is lit on the wall right now, resolved to (LED, role, colour) —
     * updated by every successful [sendClimb], and nulled by a failed one, by
     * [clearBoard], by disconnect and by every send whose content the LED
     * animations do not know (relayed or easter frames, MoonBoard, Shiny Wall).
     *
     * [lastHolds] exists to re-send a climb with new colours; this exists so the
     * LED animations can derive frames without re-resolving role colours, and so
     * an animation loop ends by itself when the wall goes dark. Set on
     * *success* only: after a failed write the wall's state is unknown and
     * animating on top of it would compound the error.
     */
    val litFrame: StateFlow<LitFrame?> = _litFrame.asStateFlow()

    private val _wallClimbs = MutableStateFlow<List<WallClimb>>(emptyList())

    /**
     * The climbs this phone lit and that nothing has replaced since, on boards that
     * show one picture (Quantum keeps its own layers in [BoardLayerManager]).
     *
     * [writeChunks] is the only place that sets it, under [writeMutex]: a send that
     * names its climbs sets them once every byte is out, and every other write
     * (a relay guest, the editor, a game, a clear) empties it, as do a
     * failed write and the end of the connection. So a climb in here is one the
     * wall shows as far as this phone can know.
     */
    val wallClimbs: StateFlow<List<WallClimb>> = _wallClimbs.asStateFlow()

    private val _wallContent = MutableStateFlow(WallContent.CLIMB)

    /** What kind of picture this phone's last finished write put up; an LED effect and a clear leave it as it is. */
    val wallContent: StateFlow<WallContent> = _wallContent.asStateFlow()

    private val _wallChoice = MutableStateFlow(WallChoice())

    /** The plus and the climb the lamp replaces next. Kept here and not on a page: the
     *  climber goes to the list and to another climb with the plus on. */
    val wallChoice: StateFlow<WallChoice> = _wallChoice.asStateFlow()

    fun chooseOnWall(choice: WallChoice) {
        _wallChoice.value = if (_wallClimbs.value.isEmpty()) WallChoice() else choice
    }

    /** The wall was tilted: the lit climbs are the same holds at another angle, each with
     *  its grade there. Nothing is written. Dropped when another climb is lit by now. */
    suspend fun relabelWallClimbs(angle: Int, difficulty: Map<String, Double?>) = writeMutex.withLock {
        fun List<WallClimb>.at() = map { it.copy(angle = angle, difficultyAverage = difficulty[it.uuid]) }
        if (_wallClimbs.value.all { it.uuid in difficulty }) _wallClimbs.value = _wallClimbs.value.at()
        if (lastWallClimbs.all { it.uuid in difficulty }) lastWallClimbs = lastWallClimbs.at()
    }

    private fun wallShows(climbs: List<WallClimb>) {
        val before = _wallClimbs.value
        _wallClimbs.value = climbs
        when {
            climbs.isEmpty() -> _wallChoice.value = WallChoice()
            // One of several went off: its place is free for the next one. Without the plus
            // the next climb would take the place of somebody else's, by itself even.
            climbs.size < before.size && before.containsAll(climbs) ->
                _wallChoice.value = _wallChoice.value.copy(plus = true, replaces = null)
        }
    }

    /** The climbs [lastHolds] belong to, for [resendWithColors]. */
    private var lastWallClimbs: List<WallClimb> = emptyList()
    private var lastRoleColors: Map<Int, Int>? = null
    private var lastHoldColors: Map<Int, Int>? = null

    /** The climb that is lit now, to put it back later; null when something else is, or nobody knows. */
    private fun litPicture(): SentPicture? {
        val frame = _litFrame.value ?: return null
        val holds = lastHolds ?: return null
        val leds = lastPlacementToLed ?: return null
        if (frame.climbUuid != lastClimbUuid || _connectedBoardBrand.value?.usesAuroraProtocol != true) return null
        return SentPicture(holds, leds, lastRoleColors, lastHoldColors, lastClimbUuid, lastWallClimbs)
    }

    /** Nothing sent before may come back by itself: another writer has the wall. */
    private fun forgetLastSend() {
        lastHolds = null
        lastPlacementToLed = null
        lastClimbUuid = null
        lastWallClimbs = emptyList()
        lastRoleColors = null
        lastHoldColors = null
    }

    private fun resetIdleTimer() {
        disconnectJob?.cancel()
        val seconds = autoDisconnectSeconds
        // Only arm the timer while the connection is truly idle. SENDING
        // is "writes in flight" — the send path re-arms us from its
        // finally block once it flips state back to CONNECTED. Without
        // this guard, a small autoDisconnectSeconds (e.g. 1 s, used as
        // a replacement for the old Quick-Send macro) could fire mid-
        // send on long climbs.
        val profile = BoardControllerProfiles.forBoard(currentBoard)
        val suppressed = isKeepAliveHeld() || cleaningState.value.active
        val arm = BoardProjectionPolicy.shouldArmIdleDisconnect(
            seconds = seconds,
            connectionState = _connectionState.value,
            explicitlySuppressed = suppressed,
            connectionCapacity = profile.connectionCapacity,
            projectionSurvivesDisconnect =
                profile.projectionLifetime == BoardProjectionLifetime.RETAINED_AFTER_DISCONNECT,
        )
        // All five inputs, because a wrong auto-disconnect is otherwise
        // indistinguishable from a link the board dropped on its own.
        Log.d(
            TAG,
            "idleTimer arm=$arm seconds=$seconds state=${_connectionState.value} " +
                "suppressed=$suppressed capacity=${profile.connectionCapacity} " +
                "projectionSurvives=${profile.projectionLifetime}"
        )
        if (arm) {
            disconnectJob = scope.launch {
                delay(seconds * 1_000L)
                restoreStaticBeforeIdleRelease()
                disconnect()
            }
        }
    }

    /**
     * An Aurora controller keeps showing the last frame after the link drops. When
     * that frame is an LED-animation frame (dimmed, or in shifted colours), put the
     * climb's own colours back first, so the next climber does not find a wall
     * frozen mid-effect. A send that comes in meanwhile cancels the idle release
     * as usual.
     */
    internal suspend fun restoreStaticBeforeIdleRelease() {
        withTimeoutOrNull(IDLE_RESTORE_TIMEOUT_MS) {
            writeMutex.withLock {
                val frame = _litFrame.value ?: return@withLock
                if (animationFrameWrite != writeCount ||
                    _connectionState.value != ConnectionState.CONNECTED ||
                    cleaningState.value.active
                ) return@withLock
                withContext(NonCancellable) {
                    writeChunks(encoder.encodeClimb(frame.staticFrame()), keepsWallClimbs = true)
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startServiceDiscovery(currentGatt: BluetoothGatt) {
        if (_connectionState.value != ConnectionState.CONNECTING ||
            gatt !== currentGatt || isGattClosed(currentGatt) || serviceDiscoveryGatt === currentGatt
        ) return
        serviceDiscoveryGatt = currentGatt
        val queued = currentGatt.discoverServices()
        Log.d(TAG, "discoverServices queued=$queued")
        if (!queued) {
            serviceDiscoveryGatt = null
            return
        }
        // Some vendor stacks populate BluetoothGatt.services but omit the app
        // callback. Use the already-discovered required characteristic as a
        // conservative completion signal; never accept a partial service list.
        mainHandler.postDelayed({
            if (!serviceDiscoveryCompletionAllowed(
                    connecting = _connectionState.value == ConnectionState.CONNECTING,
                    currentGattMatches = gatt === currentGatt,
                    gattClosed = isGattClosed(currentGatt),
                    alreadyHandled = serviceDiscoveryHandledGatt === currentGatt,
                )
            ) return@postDelayed
            if (boardWriteCharacteristic(currentGatt) != null) {
                Log.w(TAG, "service discovery callback missing; completing from populated GATT services")
                gattCallback.onServicesDiscovered(currentGatt, BluetoothGatt.GATT_SUCCESS)
            }
        }, SERVICE_DISCOVERY_CALLBACK_FALLBACK_MS)
    }

    /** The characteristic climbs are written to on the connected kind of board; null without its service. */
    private fun boardWriteCharacteristic(gatt: BluetoothGatt): BluetoothGattCharacteristic? =
        when (_connectedBoardBrand.value) {
            BoardBrand.QUANTUM ->
                (gatt.getService(BoardBleUuids.QUANTUM_SERVICE) ?: gatt.getService(BoardBleUuids.QUANTUM_SERVICE_OLD))
                    ?.getCharacteristic(BoardBleUuids.QUANTUM_WRITE_CHAR)
            BoardBrand.SHINYWALL -> findCharacteristicInServices(gatt.services, BoardBleUuids.SHINY_WALL_WRITE_CHAR)
            else -> gatt.getService(BoardBleUuids.DATA_TRANSFER_SERVICE)?.getCharacteristic(BoardBleUuids.DATA_TRANSFER_CHAR)
        }

    /**
     * Reads the services of a live link again after the peer announced a change, and leaves the
     * link when the board's own is gone. Under [writeMutex]: while the services are read Android
     * has none, and the answer to a write under way would get lost.
     */
    @SuppressLint("MissingPermission")
    private suspend fun recheckBoardServiceLocked(changed: BluetoothGatt) {
        if (gatt !== changed || isGattClosed(changed) || _connectionState.value != ConnectionState.CONNECTED) return
        val result = CompletableDeferred<Int>()
        serviceRecheckResult = result
        serviceRecheckGatt = changed
        val queued = try {
            changed.discoverServices()
        } catch (e: SecurityException) {
            false
        }
        val status = if (queued) withTimeoutOrNull(WRITE_TIMEOUT_MS) { result.await() } else null
        if (serviceRecheckGatt === changed) serviceRecheckGatt = null
        if (serviceRecheckResult === result) serviceRecheckResult = null
        if (gatt !== changed || isGattClosed(changed)) return
        val found = if (status == BluetoothGatt.GATT_SUCCESS) boardWriteCharacteristic(changed) else null
        if (found == null) {
            dropAfterServiceLoss(if (queued) "status=$status" else "rediscovery could not be queued")
            return
        }
        Log.i(TAG, "Service change re-check: board service still present")
        // Rediscovery made new characteristic objects; answers to writes come for those.
        writeCharacteristic?.let { found.writeType = it.writeType }
        writeCharacteristic = found
    }

    @SuppressLint("MissingPermission")
    private fun finishGattSetup(currentGatt: BluetoothGatt) {
        if (_connectionState.value != ConnectionState.CONNECTING ||
            gatt !== currentGatt || isGattClosed(currentGatt) || writeCharacteristic == null
        ) return
        mtuRequestGatt = null
        if (_connectedBoardBrand.value != BoardBrand.QUANTUM) {
            markGattReady(currentGatt)
            return
        }
        // MTU negotiation has completed (or reached its guarded timeout).
        // Notification setup below owns its own bounded descriptor wait.
        connectionTimeoutJob?.cancel()
        connectionTimeoutJob = null

        // Android GATT permits one outstanding operation. Enabling the local
        // notification route and queueing its CCCD write is not completion:
        // writing fff2 before onDescriptorWrite is a race which loses either
        // the subscription or the first route-list request on real stacks.
        quantumSetupJob?.cancel()
        quantumSetupJob = scope.launch {
            val ready = quantumGattSetupSucceeded {
                // Android GATT permits one outstanding operation. Read and
                // verify the model before queueing the CCCD write, then expose
                // the link as writable only after both operations complete.
                val metadata = readQuantumMetadata(currentGatt) ?: return@quantumGattSetupSucceeded false
                if (gatt !== currentGatt || isGattClosed(currentGatt)) {
                    return@quantumGattSetupSucceeded false
                }
                if (!metadata.sizeMatchesModel) {
                    Log.w(
                        TAG,
                        "Quantum fff5 reports ${metadata.columns}x${metadata.rows} for ${metadata.model}, " +
                            "expected ${metadata.model.columns}x${metadata.model.rows}; using the type byte",
                    )
                }
                Log.i(TAG, "Quantum ${metadata.model}: auto-off ${metadata.autoOffSeconds} s, play ${metadata.playMinutes} min")
                quantumPlayMinutes = metadata.playMinutes
                _connectedQuantumModel.value = metadata.model
                val notificationsReady = enableQuantumNotifications(currentGatt)
                notificationsReady && gatt === currentGatt && !isGattClosed(currentGatt)
            }
            if (!ready) {
                Log.w(TAG, "Quantum fff5/notification setup failed; refusing writable connection")
                if (_connectFailureReason.value == null) {
                    _connectFailureReason.value = R.string.board_ble_connect_failed_hint
                }
                disconnect()
                onRestartScannersAfterConnect?.invoke()
                return@launch
            }
            markGattReady(currentGatt)
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun readQuantumMetadata(currentGatt: BluetoothGatt): QuantumControllerMetadata? {
        val quantumService = currentGatt.getService(BoardBleUuids.QUANTUM_SERVICE)
            ?: currentGatt.getService(BoardBleUuids.QUANTUM_SERVICE_OLD)
            ?: return null
        val metadataCharacteristic =
            quantumService.getCharacteristic(BoardBleUuids.QUANTUM_METADATA_CHAR) ?: return null
        val deferred = CompletableDeferred<QuantumGattRead>()
        quantumMetadataReadDeferred = deferred
        val queued = currentGatt.readCharacteristic(metadataCharacteristic)
        if (!queued) {
            quantumMetadataReadDeferred = null
            return null
        }
        val result = withTimeoutOrNull(WRITE_TIMEOUT_MS) { deferred.await() }
        if (quantumMetadataReadDeferred === deferred) quantumMetadataReadDeferred = null
        if (result == null) {
            // No operation token is attached to read callbacks. Retire this
            // GATT in the setup caller so a late fff5 callback cannot satisfy
            // a future attempt.
            return null
        }
        if (result.status != BluetoothGatt.GATT_SUCCESS) return null
        return result.value?.let(::parseQuantumControllerMetadata)
    }

    @SuppressLint("MissingPermission")
    private suspend fun enableQuantumNotifications(currentGatt: BluetoothGatt): Boolean {
        val quantumService = currentGatt.getService(BoardBleUuids.QUANTUM_SERVICE)
            ?: currentGatt.getService(BoardBleUuids.QUANTUM_SERVICE_OLD)
            ?: return false
        val notify = quantumService.getCharacteristic(BoardBleUuids.QUANTUM_NOTIFY_CHAR)
            ?: return false
        val localNotificationsEnabled = currentGatt.setCharacteristicNotification(notify, true)
        if (!localNotificationsEnabled) return false
        val descriptor = notify.getDescriptor(BoardBleUuids.CLIENT_CHARACTERISTIC_CONFIG)
            ?: return false
        descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        val deferred = CompletableDeferred<Int>()
        descriptorDeferred = deferred
        val queued = currentGatt.writeDescriptor(descriptor)
        if (!queued) {
            descriptorDeferred = null
            return false
        }
        val status = withTimeoutOrNull(WRITE_TIMEOUT_MS) { deferred.await() }
        if (descriptorDeferred === deferred) descriptorDeferred = null
        return quantumNotificationSetupConfirmed(localNotificationsEnabled, status)
    }

    private fun markGattReady(currentGatt: BluetoothGatt) {
        if (_connectionState.value != ConnectionState.CONNECTING ||
            gatt !== currentGatt || isGattClosed(currentGatt) || writeCharacteristic == null
        ) return
        connectionTimeoutJob?.cancel()
        connectionTimeoutJob = null
        Log.i(TAG, "GATT ready, state→CONNECTED (writes can start)")
        _connectionState.value = ConnectionState.CONNECTED
        resetIdleTimer()
        onRestartScannersAfterConnect?.invoke()
        if (_connectedBoardBrand.value == BoardBrand.QUANTUM) {
            _quantumControllerState.value = _quantumControllerState.value.copy(
                authoritative = false,
                syncStatus = QuantumControllerSyncStatus.SYNCING,
            )
            quantumRefreshJob?.cancel()
            quantumRefreshJob = scope.launch {
                // fff4 is the eWalls current-state read characteristic. A
                // structurally valid complete snapshot avoids an unnecessary
                // controller command; unsupported/delta evidence falls back to
                // REQUEST_USER_ROUTE_LIST.
                if (!refreshQuantumState()) return@launch
                while (gatt === currentGatt &&
                    _connectedBoardBrand.value == BoardBrand.QUANTUM
                ) {
                    delay(QUANTUM_REFRESH_INTERVAL_MS)
                    if (!refreshQuantumState()) return@launch
                }
            }
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            Log.d(TAG, "onConnectionStateChange status=0x${status.toString(16)} newState=$newState userDisc=$userDisconnecting SDK=${Build.VERSION.SDK_INT}")

            when (classifyGattConnectionCallback(
                currentGattMatches = this@BoardBleConnection.gatt === gatt,
                retiringGattMatches = userDisconnectGatt === gatt,
                newState = newState,
            )) {
                GattConnectionCallbackRole.CURRENT -> Unit
                // A normal disconnect deliberately clears the active field
                // before its callback. Allow that exact retiring object to
                // finish closing, but never let it cancel/retry a newer GATT.
                GattConnectionCallbackRole.RETIRING_DISCONNECT -> {
                    val finishRetiredClose = {
                        if (userDisconnectGatt === gatt) userDisconnectGatt = null
                        closeGatt(gatt)
                        closeSafetyJob?.cancel()
                        closeSafetyJob = null
                        userDisconnecting = false
                    }
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                        mainHandler.postDelayed(finishRetiredClose, DELAY_CLOSE_AFTER_DISCONNECT_MS)
                    } else {
                        finishRetiredClose()
                    }
                    return
                }
                GattConnectionCallbackRole.STALE -> {
                    Log.w(TAG, "Ignoring stale connection-state callback from an older GATT attempt")
                    return
                }
            }

            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    // Check for connection error BEFORE touching the success path
                    if (status != BluetoothGatt.GATT_SUCCESS) {
                        Log.w(TAG, "Connection error status=0x${status.toString(16)}, cleaning up")
                        connectionTimeoutJob?.cancel()
                        connectionTimeoutJob = null
                        closeGatt(gatt)
                        retryOrFinalize(status)
                        return
                    }
                    if (userDisconnecting) {
                        Log.w(TAG, "Ignoring STATE_CONNECTED during user disconnect")
                        return
                    }
                    linkUpGatt = gatt
                    // Don't set CONNECTED yet — wait for onServicesDiscovered to find
                    // the write characteristic. Otherwise auto-send races with service
                    // discovery and fails because writeCharacteristic is still null.
                    // Keep connectionTimeoutJob running to cover service discovery too.
                    Log.d(TAG, "GATT connected, discovering services...")
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                        // Give legacy stacks a beat after STATE_CONNECTED.
                        // The attempt timeout keeps covering this window.
                        mainHandler.postDelayed({
                            if (_connectionState.value == ConnectionState.CONNECTING &&
                                this@BoardBleConnection.gatt === gatt && !isGattClosed(gatt)
                            ) {
                                startServiceDiscovery(gatt)
                            }
                        }, DELAY_PRE_DISCOVERY_LEGACY_MS)
                    } else {
                        startServiceDiscovery(gatt)
                    }
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    connectionTimeoutJob?.cancel()
                    connectionTimeoutJob = null
                    cancelQuantumGattOperations()
                    // Snapshot-before-null so a concurrent writer that just
                    // installed a new deferred doesn't get its completion lost.
                    val pending = pendingWrite?.takeIf { it.gatt === gatt }
                    if (pendingWrite === pending) pendingWrite = null
                    pending?.result?.complete(BluetoothGatt.GATT_FAILURE)

                    // On Android <12, delay before close() — the BLE stack needs time
                    // after STATE_DISCONNECTED to fully release internal resources.
                    // retryOrFinalize: a failure while still CONNECTING (the classic
                    // transient status-133 on legacy stacks) retries quietly;
                    // established-link drops and user disconnects finalize as before.
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                        mainHandler.postDelayed({
                            closeGatt(gatt)
                            retryOrFinalize(status)
                        }, DELAY_CLOSE_AFTER_DISCONNECT_MS)
                    } else {
                        closeGatt(gatt)
                        retryOrFinalize(status)
                    }
                }
            }
        }

        /**
         * The remote GATT table changed under a live link.
         *
         * A real board never does this; a CruxRelay phone does exactly this when its owner
         * stops sharing. The relay closes its GATT server, but the radio link between the two
         * phones survives — cancelConnection() from the server side does not drop a link the
         * other phone opened — so no disconnect ever arrives and the link watchdog, which
         * looks at the link, sees nothing wrong. The guest stayed "connected" to a service
         * that no longer existed. Look again, and leave if the board service is gone. A send
         * that is under way finishes first.
         */
        override fun onServiceChanged(gatt: BluetoothGatt) {
            if (this@BoardBleConnection.gatt !== gatt || isGattClosed(gatt) || !isLinkUp()) return
            Log.i(TAG, "onServiceChanged — re-checking the board service")
            scope.launch { writeMutex.withLock { recheckBoardServiceLocked(gatt) } }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (serviceRecheckGatt === gatt) {
                serviceRecheckGatt = null
                serviceRecheckResult?.complete(status)
                return
            }
            if (!serviceDiscoveryCompletionAllowed(
                    connecting = _connectionState.value == ConnectionState.CONNECTING,
                    currentGattMatches = this@BoardBleConnection.gatt === gatt,
                    gattClosed = isGattClosed(gatt),
                    alreadyHandled = serviceDiscoveryHandledGatt === gatt,
                )
            ) return
            // Claim this attempt before MTU/CCCD work. A delayed duplicate
            // callback or the populated-services fallback must not replay it.
            serviceDiscoveryHandledGatt = gatt
            // Log.i so the R8 Log.d/v stripping rule doesn't erase the diagnostic marker.
            Log.i(TAG, "onServicesDiscovered status=$status services=${gatt.services.size}")
            if (status == BluetoothGatt.GATT_SUCCESS) {
                writeCharacteristic = boardWriteCharacteristic(gatt)?.also {
                    if (_connectedBoardBrand.value == BoardBrand.QUANTUM) {
                        // eWalls 2.0.14 treats Quantum as a framed binary
                        // protocol: every complete command is a single GATT
                        // write-with-response. WRITE_NO_RESPONSE plus 15-byte
                        // fragments is transport-successful but the controller
                        // discards those partial protocol frames.
                        it.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                    } else if (_connectedBoardBrand.value == BoardBrand.SHINYWALL) {
                        // Always with response, like the controller's own app.
                        it.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                        Log.i(TAG, "Shiny Wall write characteristic in ${it.service?.uuid} properties=${it.properties}")
                    }
                }
                writePacingMs = writeCharacteristic?.let {
                    auroraWritePacingMs(
                        _connectedBoardBrand.value,
                        it.properties,
                        // A CruxRelay phone advertises "Name@api" without a
                        // serial but is no Kilter-built box; it keeps the fast path.
                        advertisesSerial = currentBoard?.let { it.serial.isNotBlank() || it.isCruxRelay } == true,
                    )
                } ?: 0L
                if (writePacingMs > 0L) {
                    // Paced links write with response, like the Kilter app,
                    // whenever the characteristic allows it.
                    writeCharacteristic?.takeIf {
                        (it.properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0
                    }?.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                    Log.i(TAG, "Pacing chunks by ${writePacingMs}ms with response (properties=${writeCharacteristic?.properties}, serial=${currentBoard?.serial?.isNotBlank() == true})")
                }
                if (writeCharacteristic != null) {
                    // Shiny Wall negotiates a larger MTU too, so a state vector
                    // goes out in a few writes instead of dozens.
                    if ((_connectedBoardBrand.value == BoardBrand.QUANTUM ||
                            _connectedBoardBrand.value == BoardBrand.SHINYWALL) &&
                        Build.VERSION.SDK_INT >= 21
                    ) {
                        // Match eWalls 2.0.14: finish service retrieval first,
                        // then negotiate MTU, then register notifications. The
                        // previous concurrent discoverServices/requestMtu pair
                        // made Nokia Android 10 populate services internally
                        // without delivering onServicesDiscovered.
                        mtuRequestGatt = gatt
                        val queued = gatt.requestMtu(512)
                        Log.d(TAG, "requestMtu after services queued=$queued")
                        if (queued) {
                            mainHandler.postDelayed({
                                if (mtuRequestGatt === gatt) {
                                    Log.w(TAG, "MTU callback timeout; continuing with negotiated/default MTU")
                                    finishGattSetup(gatt)
                                }
                            }, QUANTUM_MTU_TIMEOUT_MS)
                        } else {
                            finishGattSetup(gatt)
                        }
                    } else {
                        finishGattSetup(gatt)
                    }
                } else {
                    Log.w(TAG, "Write characteristic not found (brand=${_connectedBoardBrand.value})")
                    // Pre-2017 MoonBoard LED kits speak the RedBear UART
                    // service instead of the Nordic UART we implement. Flag
                    // it so the UI can show an honest "this MoonBoard
                    // generation is not supported yet" instead of leaving
                    // the user in a silent connect/disconnect loop.
                    if (_connectedBoardBrand.value == BoardBrand.MOONBOARD &&
                        gatt.getService(BoardBleUuids.REDBEAR_UART_SERVICE) != null
                    ) {
                        Log.w(TAG, "RedBear UART service present — unsupported MoonBoard LED-kit generation")
                        _connectFailureReason.value = R.string.board_ble_moonboard_generation_unsupported
                    } else if (_connectFailureReason.value == null) {
                        // Unknown service layout — retrying won't change it,
                        // but the user must not get a silent drop-back either.
                        _connectFailureReason.value = R.string.board_ble_connect_failed_hint
                    }
                    // Tear the link down properly. Only flipping the state
                    // would leak a live GATT: the board stops advertising
                    // while connected, so it vanishes from scans until a
                    // Bluetooth toggle. disconnect() runs the full teardown
                    // (gatt.disconnect → close, pendingClose, safety timer).
                    disconnect()
                    onRestartScannersAfterConnect?.invoke()
                }
            } else {
                Log.w(TAG, "onServicesDiscovered failed: status=$status")
                if (canRetryConnect()) {
                    // Transient discovery failure (129/133 on legacy stacks):
                    // quiet teardown + retry instead of a silent full drop.
                    scheduleRetry("discovery status=$status")
                } else {
                    if (_connectFailureReason.value == null) {
                        _connectFailureReason.value = R.string.board_ble_connect_failed_hint
                    }
                    // Same teardown as the missing-characteristic arm above.
                    disconnect()
                    onRestartScannersAfterConnect?.invoke()
                }
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            Log.d(TAG, "onMtuChanged mtu=$mtu status=$status")
            if (mtuRequestGatt === gatt) {
                negotiatedMtu = if (status == BluetoothGatt.GATT_SUCCESS) mtu else DEFAULT_ATT_MTU
                finishGattSetup(gatt)
            }
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                Log.w(TAG, "onCharacteristicWrite failed: status=0x${status.toString(16)}")
            }
            pendingWrite?.takeIf {
                this@BoardBleConnection.gatt === gatt &&
                    it.gatt === gatt && it.characteristic === characteristic
            }?.result?.complete(status)
        }

        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int,
        ) {
            if (this@BoardBleConnection.gatt === gatt &&
                descriptor.uuid == BoardBleUuids.CLIENT_CHARACTERISTIC_CONFIG
            ) {
                descriptorDeferred?.complete(status)
            }
        }

        @Deprecated("Deprecated in Android 13")
        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            completeQuantumRead(gatt, characteristic, characteristic.value, status)
        }

        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int,
        ) {
            completeQuantumRead(gatt, characteristic, value, status)
        }

        @Deprecated("Deprecated in Android 13")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
        ) {
            if (this@BoardBleConnection.gatt === gatt &&
                characteristic.uuid == BoardBleUuids.QUANTUM_NOTIFY_CHAR
            ) {
                consumeQuantumNotification(characteristic.value ?: return)
            }
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            if (this@BoardBleConnection.gatt === gatt &&
                characteristic.uuid == BoardBleUuids.QUANTUM_NOTIFY_CHAR
            ) {
                consumeQuantumNotification(value)
            }
        }

    }

    private fun completeQuantumRead(
        callbackGatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        value: ByteArray?,
        status: Int,
    ) {
        if (gatt !== callbackGatt) return
        val result = QuantumGattRead(status, value?.copyOf())
        when (characteristic.uuid) {
            BoardBleUuids.QUANTUM_STATE_CHAR -> quantumReadDeferred?.complete(result)
            BoardBleUuids.QUANTUM_METADATA_CHAR -> quantumMetadataReadDeferred?.complete(result)
        }
    }

    private fun consumeQuantumNotification(bytes: ByteArray) {
        quantumNotificationAccumulator.consume(bytes).forEach { recovered ->
            if (recovered.crossedCallbackBoundary && !quantumRouteListRequestActive) {
                // A truncated callback followed by another fragmented event can
                // otherwise splice into a structurally plausible player list.
                // Keep observing complete callback-local events, but wait for
                // the next reset explicit request before trusting a recovered
                // cross-callback frame.
                Log.w(TAG, "Ignoring uncorrelated fragmented Quantum notification")
                return@forEach
            }
            applyQuantumBroadcast(
                QuantumBoardBroadcastParser.parse(recovered.bytes),
                explicitRouteListResponse = quantumRouteListRequestActive,
            )
        }
    }

    /** Apply only evidence represented by the recovered eWalls broadcast
     * contract. Complete route lists/all-off acknowledgements advance
     * [QuantumControllerState.authoritativeRevision]; deltas never do. */
    private fun applyQuantumBroadcast(
        broadcast: QuantumBroadcast?,
        explicitRouteListResponse: Boolean = false,
    ): QuantumControllerEvidence {
        val evidence = classifyQuantumControllerEvidence(broadcast)
        val current = _quantumControllerState.value
        val revision = current.revision + 1
        val now = SystemClock.elapsedRealtime()
        when (broadcast) {
            is QuantumBroadcast.RouteList -> _quantumControllerState.value =
                QuantumControllerState(
                    players = broadcast.players,
                    revision = revision,
                    authoritativeRevision = revision,
                    routeListRevision = if (
                        explicitRouteListResponse &&
                        broadcast.command == com.cruxcoach.domain.board.QuantumCommand.REQUEST_USER_ROUTE_LIST
                    ) revision else current.routeListRevision,
                    authoritative = true,
                    syncStatus = QuantumControllerSyncStatus.LIVE,
                    lastAuthoritativeAtElapsedMs = now,
                )
            is QuantumBroadcast.UserTurnedOff -> _quantumControllerState.value =
                current.copy(
                    players = current.players.filterNot {
                        it.userId.equals(broadcast.userId, ignoreCase = true)
                    },
                    revision = revision,
                    lastFailure = null,
                    syncStatus = if (current.authoritative) {
                        QuantumControllerSyncStatus.LIVE
                    } else {
                        current.syncStatus
                    },
                    lastAuthoritativeAtElapsedMs = now.takeIf { current.authoritative }
                        ?: current.lastAuthoritativeAtElapsedMs,
                )
            QuantumBroadcast.BoardCleared -> _quantumControllerState.value =
                QuantumControllerState(
                    revision = revision,
                    authoritativeRevision = revision,
                    routeListRevision = current.routeListRevision,
                    authoritative = true,
                    syncStatus = QuantumControllerSyncStatus.LIVE,
                    lastAuthoritativeAtElapsedMs = now,
                )
            is QuantumBroadcast.Exception -> _quantumControllerState.value =
                current.copy(
                    revision = revision,
                    lastFailure = quantumFailure(broadcast.code),
                    lastFailedCommand = broadcast.failedCommand,
                )
            is QuantumBroadcast.BoardLit, null -> Unit
        }
        return evidence
    }

    private fun quantumFailure(code: Int): QuantumCommandFailure = quantumCommandFailure(code)

    /** Finalize state after disconnect callback (or error). */
    private fun finalizeDisconnect(status: Int) {
        // Nothing is lit any more, whatever kind of disconnect this was: an
        // animation still holding the old frame would keep pushing colours at a
        // board that is gone (and, on reconnect, at the wrong board).
        wallShows(emptyList())
        _litFrame.value = null
        val wasQuantum = _connectedBoardBrand.value == BoardBrand.QUANTUM
        cancelQuantumGattOperations()
        shinyWallShown = null
        if (userDisconnecting) {
            closeSafetyJob?.cancel()
            closeSafetyJob = null
            userDisconnecting = false
            Log.d(TAG, "User disconnect complete, GATT closed in callback")
            return
        }
        // Remote disconnect or error
        Log.d(TAG, "Remote/error disconnect (status=0x${status.toString(16)})")
        if (wasQuantum) markQuantumStateStale()
        _connectionState.value = ConnectionState.DISCONNECTED
        sizeConfirmation = null
        acceptedSetup = null
        _connectedBoardName.value = null
        _connectedBoardBrand.value = null
        _connectedQuantumModel.value = null
        currentBoard = null
        cleaning.attach(null)
        _connectedBoardDescriptor.value = null
        gatt = null
        writeCharacteristic = null
        writePacingMs = 0L
    }

    /**
     * Close a GATT object: refresh() → close() → null.
     * Guards against double-close by GATT object identity.
     */
    @SuppressLint("MissingPermission")
    private fun closeGatt(g: BluetoothGatt) {
        if (isGattClosed(g)) {
            Log.d(TAG, "closeGatt: already closed, skipping")
            pendingClose?.complete(Unit)
            return
        }
        closedGatt = g

        // refresh() clears cached GATT handles. Call BEFORE close(), AFTER disconnect.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            try {
                val refreshMethod = BluetoothGatt::class.java.getMethod("refresh")
                val refreshed = refreshMethod.invoke(g) as? Boolean ?: false
                Log.d(TAG, "GATT refresh() = $refreshed")
            } catch (e: Exception) {
                Log.d(TAG, "GATT refresh() not available: ${e.message}")
            }
        }

        try {
            g.close()
            Log.d(TAG, "GATT close() completed")
        } catch (e: Exception) {
            Log.w(TAG, "GATT close() error (non-fatal)", e)
        }

        pendingClose?.complete(Unit)
    }

    /**
     * Connect to a board. On Android <12, uses Main-Thread handler and settling delays.
     *
     * Key fixes from Nordic BLE Library research:
     * - connectGatt() on Main-Thread with explicit Handler (callback Looper issue on API 28-30)
     * - Wait for pending GATT close before connecting (slot exhaustion prevention)
     * - Stop scanners before connect (shared radio contention on single-radio controllers)
     * - Always TRANSPORT_LE, never TRANSPORT_AUTO
     */
    /**
     * @param maxAttempts how often a radio-level failure may be retried
     *   quietly. The default absorbs the transient status-133 failures legacy
     *   stacks produce. A speculative connect — "is the remembered board even
     *   here?" — passes 1 instead: three attempts take ~32 s, and a flow that
     *   falls back to asking for a permission cannot make the user wait that
     *   long to find out the board is absent.
     */
    @SuppressLint("MissingPermission")
    fun connect(board: DiscoveredBoard, maxAttempts: Int = MAX_CONNECT_ATTEMPTS) {
        if (_connectionState.value != ConnectionState.DISCONNECTED) return

        cancelQuantumGattOperations()
        quantumStateReadUsable = true
        _connectedQuantumModel.value = null
        shinyWallShown = null
        attemptBudget = maxAttempts.coerceIn(1, MAX_CONNECT_ATTEMPTS)
        userDisconnecting = false
        _connectionState.value = ConnectionState.CONNECTING
        sizeConfirmation = null
        acceptedSetup = null
        if (board.boardBrand == BoardBrand.QUANTUM) {
            quantumNotificationAccumulator.reset()
            quantumRepaintedUntil.clear()
            val previousQuantumState = _quantumControllerState.value
            _quantumControllerState.value = QuantumControllerState(
                revision = previousQuantumState.revision + 1,
                authoritative = false,
                lastAuthoritativeAtElapsedMs = previousQuantumState.lastAuthoritativeAtElapsedMs,
            )
        }
        _connectedBoardName.value = board.displayName
        _connectedBoardBrand.value = board.boardBrand
        // Fresh attempt — drop any failure reason from the previous one.
        _connectFailureReason.value = null
        currentBoard = board
        attachCleaning(board)
        _connectedBoardDescriptor.value = board
        connectAttempt = 1
        // FEAT-031: ledsPerHold (Kilter = 2, other Aurora boards = 1) feeds the
        // @2 LED power-budget scaling; harmless on @3 (where it is unused).
        encoder = BoardPacketEncoder(board.apiLevel, BoardPacketEncoder.ledsPerHoldFor(board.boardBrand))

        // Stop external scanners before GATT connect (radio contention on Android <12)
        onStopScannersForConnect?.invoke()

        connectJob = scope.launch {
            // Wait for any pending GATT close from a previous session.
            pendingClose?.let { deferred ->
                Log.d(TAG, "Waiting for pending GATT close before connecting")
                withTimeoutOrNull(CLOSE_SAFETY_TIMEOUT_MS + 1000) { deferred.await() }
                pendingClose = null
                Log.d(TAG, "Pending close resolved")
            }

            // Scanner settle delay — BLE radio needs time after scan stop
            if (onStopScannersForConnect != null) {
                delay(DELAY_SCAN_SETTLE_MS)
            }

            // On Android <12, extra delay for GATT slot release
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                delay(DELAY_RECONNECT_LEGACY_MS)
            } else {
                delay(DELAY_RECONNECT_MODERN_MS)
            }

            startGattAttempt(board)
        }
    }

    /** True while the in-flight connect may quietly retry: still CONNECTING,
     *  not user-cancelled, attempts left. */
    private fun canRetryConnect(): Boolean =
        _connectionState.value == ConnectionState.CONNECTING &&
            !userDisconnecting &&
            connectAttempt < attemptBudget &&
            currentBoard != null

    /** Route a failed radio-level attempt: quiet retry while attempts remain,
     *  else surface the generic failure hint and finalize the disconnect. */
    private fun retryOrFinalize(status: Int) {
        if (canRetryConnect()) {
            scheduleRetry("status=0x${status.toString(16)}")
        } else {
            if (_connectionState.value == ConnectionState.CONNECTING &&
                !userDisconnecting && _connectFailureReason.value == null
            ) {
                _connectFailureReason.value = R.string.board_ble_connect_failed_hint
            }
            finalizeDisconnect(status)
        }
    }

    /** Tear the current attempt's GATT down WITHOUT leaving CONNECTING and
     *  schedule the next attempt after a short backoff. Safe against a
     *  callback-side closeGatt that already ran (double-close guarded). */
    @SuppressLint("MissingPermission")
    private fun scheduleRetry(trigger: String) {
        connectAttempt += 1
        Log.i(TAG, "Connect attempt failed ($trigger) — retrying quietly (attempt $connectAttempt/$attemptBudget)")
        connectionTimeoutJob?.cancel()
        connectionTimeoutJob = null
        cancelQuantumGattOperations()
        _connectedQuantumModel.value = null
        gatt?.let { g ->
            runCatching { g.disconnect() }
            closeGatt(g)
        }
        gatt = null
        writeCharacteristic = null
        writePacingMs = 0L
        val board = currentBoard ?: run { finalizeDisconnect(BluetoothGatt.GATT_FAILURE); return }
        connectJob = scope.launch {
            delay(CONNECT_RETRY_DELAY_MS)
            if (_connectionState.value != ConnectionState.CONNECTING) return@launch
            startGattAttempt(board)
        }
    }

    /** One radio-level connect attempt: fresh connectGatt + per-attempt
     *  timeout. Called from connect()'s prelude and again by scheduleRetry(). */
    @SuppressLint("MissingPermission")
    private fun startGattAttempt(board: DiscoveredBoard) {
        _connectedQuantumModel.value = null
        negotiatedMtu = DEFAULT_ATT_MTU

        // Abort if state changed during the wait
        if (_connectionState.value != ConnectionState.CONNECTING) {
            _connectedBoardName.value = null
            _connectedBoardBrand.value = null
            _connectedQuantumModel.value = null
            currentBoard = null
            cleaning.attach(null)
            _connectedBoardDescriptor.value = null
            return
        }

        // Safety: close stale GATT if still open (Nordic MCP pattern)
        gatt?.let { oldGatt ->
            Log.w(TAG, "Closing stale GATT before reconnect")
            try { oldGatt.close() } catch (e: Exception) { Log.w(TAG, "Failed to close old GATT", e) }
            gatt = null
        }

        val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        val device = bluetoothManager.adapter.getRemoteDevice(board.address)

        // CRITICAL: connectGatt() on Main-Thread with explicit callback Handler.
        // On Android 9, the BT stack dispatches callbacks via the calling thread's Looper.
        // If called from a coroutine dispatcher without a Looper, callbacks are silently dropped.
        // The Handler overload (API 26+) forces callbacks onto the Main Looper.
        // Log.i so this start-of-connect marker survives R8's Log.d-stripping rule.
        Log.i(TAG, "connectGatt() for ${board.address} (SDK=${Build.VERSION.SDK_INT}, attempt=$connectAttempt/$attemptBudget)")
        val newGatt = device.connectGatt(
            context,
            false,
            gattCallback,
            BluetoothDevice.TRANSPORT_LE,
            BluetoothDevice.PHY_LE_1M_MASK,
            mainHandler
        )

        if (newGatt == null) {
            Log.e(TAG, "connectGatt returned null — GATT client slot exhausted?")
            if (canRetryConnect()) {
                // Slot exhaustion is usually transient while a previous close
                // settles — exactly what the backoff retry is for.
                scheduleRetry("connectGatt=null")
            } else {
                if (_connectFailureReason.value == null) {
                    _connectFailureReason.value = R.string.board_ble_connect_failed_hint
                }
                _connectionState.value = ConnectionState.DISCONNECTED
                sizeConfirmation = null
                acceptedSetup = null
                _connectedBoardName.value = null
                _connectedBoardBrand.value = null
                _connectedQuantumModel.value = null
                currentBoard = null
                cleaning.attach(null)
                _connectedBoardDescriptor.value = null
                onRestartScannersAfterConnect?.invoke()
            }
            return
        }

        gatt = newGatt
        linkUpGatt = null
        refusesAnswers = answersWrites[board.address] == false
        serviceDiscoveryGatt = null
        serviceDiscoveryHandledGatt = null
        mtuRequestGatt = null

        // Per-attempt timeout: a hung CONNECTING is torn down and retried
        // quietly; only the final attempt surfaces the failure.
        connectionTimeoutJob = scope.launch {
            delay(CONNECT_ATTEMPT_TIMEOUT_MS)
            if (_connectionState.value == ConnectionState.CONNECTING) {
                Log.w(TAG, "Connect attempt timed out after ${CONNECT_ATTEMPT_TIMEOUT_MS}ms")
                if (canRetryConnect()) {
                    scheduleRetry("timeout")
                } else {
                    if (_connectFailureReason.value == null) {
                        _connectFailureReason.value = R.string.board_ble_connect_failed_hint
                    }
                    disconnect()
                }
            }
        }
    }

    private suspend fun writeChunk(
        currentGatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        chunk: ByteArray
    ): Boolean = writeChunkForStatus(currentGatt, characteristic, chunk) == BluetoothGatt.GATT_SUCCESS

    /**
     * Write a single BLE chunk with flow control.
     * Waits for onCharacteristicWrite callback before returning its status;
     * [NO_ANSWER] when none came in time, which ends the link, and null when
     * the chunk never went out or its link is gone.
     */
    @SuppressLint("MissingPermission")
    private suspend fun writeChunkForStatus(
        currentGatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        chunk: ByteArray
    ): Int? {
        // A long cleaning frame may span a disconnect/reconnect. Never write
        // remaining chunks to a retired link or let its timeout retire a new one.
        if (gatt !== currentGatt || writeCharacteristic !== characteristic) return null
        val deferred = CompletableDeferred<Int>()
        val pending = PendingGattWrite(currentGatt, characteristic, deferred)
        pendingWrite = pending

        characteristic.value = chunk
        val queued = currentGatt.writeCharacteristic(characteristic)
        if (!queued) {
            Log.w(TAG, "writeCharacteristic returned false (not queued)")
            if (pendingWrite === pending) pendingWrite = null
            delay(100)
            return null
        }

        val status = withTimeoutOrNull(WRITE_TIMEOUT_MS) { deferred.await() }
        if (pendingWrite === pending) pendingWrite = null

        if (status == null) {
            Log.w(TAG, "Write timed out after ${WRITE_TIMEOUT_MS}ms")
            // Android does not give write callbacks an operation token. Retire
            // this GATT so a late callback cannot acknowledge a later write on
            // the same characteristic.
            if (gatt !== currentGatt) return null
            disconnect()
            return NO_ANSWER
        }
        if (gatt !== currentGatt) return null
        // Nothing sent over this link can reach a board any more. Staying "connected" would let
        // the next climb count as sent.
        if (meansServiceIsGone(status)) dropAfterServiceLoss("write status=$status")
        return status
    }

    /**
     * The last chunk of a frame, with an answer where the board offers one ([lastChunkAsksForAnswer]).
     * A board that offers it and then refuses gets the chunk the way it takes the others.
     *
     * One that says nothing at all costs the link, because a late answer could pass for the next
     * write's. If it has never answered, that is how it is built: from the next link on it is
     * written without asking, or no climb would ever count as sent. One that has answered before
     * is out of reach or gone, and is asked again.
     */
    private suspend fun writeLastChunk(
        currentGatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        chunk: ByteArray,
    ): Boolean {
        if (refusesAnswers || !lastChunkAsksForAnswer(characteristic.writeType, characteristic.properties)) {
            return writeChunk(currentGatt, characteristic, chunk)
        }
        val address = currentBoard?.address
        val status = try {
            characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            writeChunkForStatus(currentGatt, characteristic, chunk)
        } finally {
            characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        } ?: return false
        if (status == NO_ANSWER) {
            if (address != null && answersWrites[address] != true) {
                Log.w(TAG, "The board has never answered a write; it is not asked from the next link on")
                answersWrites[address] = false
            }
            return false
        }
        if (address != null) answersWrites[address] = true
        if (status == BluetoothGatt.GATT_SUCCESS) return true
        if (gatt !== currentGatt) return false
        Log.w(TAG, "The board refuses writes with an answer (status=$status); going on without")
        refusesAnswers = true
        return writeChunk(currentGatt, characteristic, chunk)
    }

    /**
     * Write multiple BLE chunks with flow control.
     * Each chunk waits for the previous write to complete. A Shiny Wall link
     * paces its writes like the controller's own app ([shinyWallGapBeforeMs])
     * instead of [interChunkDelayMs].
     */
    private suspend fun writeChunks(
        chunks: List<ByteArray>,
        interChunkDelayMs: Long = writePacingMs,
        /** The climbs the wall shows once this is written; none for a picture that is no climb of this phone. */
        shows: List<WallClimb> = emptyList(),
        /** The write only changes how the lit climbs look (an LED effect). */
        keepsWallClimbs: Boolean = false,
        /** What is up once this is written, for [wallContent]; null when that stays as it is. */
        content: WallContent? = null,
    ): Boolean {
        var written = false
        try {
            // An animation frame claims nothing and comes many times a second.
            written = writeChunksToLink(chunks, interChunkDelayMs, askForAnswer = !keepsWallClimbs)
            return written
        } finally {
            // First, so whoever sees a climb go knows what took its place.
            if (written && content != null) _wallContent.value = content
            // Cancelled or failed half way, the wall shows nobody knows what.
            if (!written) wallShows(emptyList())
            else if (!keepsWallClimbs) wallShows(shows)
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun writeChunksToLink(
        chunks: List<ByteArray>,
        interChunkDelayMs: Long,
        askForAnswer: Boolean,
    ): Boolean {
        val characteristic = writeCharacteristic ?: return false
        val currentGatt = gatt ?: return false
        _boardWrites.value++
        if (_connectedBoardBrand.value == BoardBrand.SHINYWALL) {
            for ((i, chunk) in chunks.withIndex()) {
                delay(shinyWallGapBeforeMs(chunk))
                if (!writeChunk(currentGatt, characteristic, chunk)) {
                    Log.w(TAG, "Shiny Wall write failed at chunk $i/${chunks.size}")
                    return false
                }
            }
            writeCount++
            return true
        }

        for ((i, chunk) in chunks.withIndex()) {
            val success = if (askForAnswer && i == chunks.lastIndex) {
                writeLastChunk(currentGatt, characteristic, chunk)
            } else {
                writeChunk(currentGatt, characteristic, chunk)
            }
            if (!success) {
                Log.w(TAG, "Write failed at chunk $i/${chunks.size}")
                return false
            }
            if (interChunkDelayMs > 0L && i < chunks.lastIndex) {
                delay(interChunkDelayMs)
            }
        }
        writeCount++
        return true
    }

    /**
     * Send a climb's holds to the connected board, lighting up the LEDs.
     * Uses mutex to prevent concurrent sends and callback-based flow control.
     * [climbUuid] names the climb in [litFrame]; senders that light no single
     * climb leave it out.
     *
     * [quantumHoldTypes]: the caller's rack knows of nothing else lit on the
     * board (see [quantumHoldTypesAllowed]). The climb's start and finish
     * holds then light white and red when the route list after the play also
     * names this route alone, as in eWalls 2.6.5's single mode.
     *
     * [shows]: the climbs of this picture, for [wallClimbs]. [onWall]: what the
     * caller built it on; when another writer was faster, nothing is sent.
     * [holdColors]: the colour byte per placement, for a picture of several climbs.
     * [content]: what the holds are, when they are no climb.
     */
    suspend fun sendClimb(
        holds: List<BoardHold>,
        placementToLed: Map<Int, Int>,
        roleColors: Map<Int, Int>? = null,
        routeId: String? = null,
        quantumUserId: String = QuantumBoardPacketEncoder.ZERO_UUID,
        quantumColor: Int = 0x00ffff,
        expectedQuantumPlayers: List<QuantumActivePlayer>? = null,
        expectedQuantumBoard: BoardLayerBoardIdentity? = null,
        expectedBrand: BoardBrand? = null,
        climbUuid: String? = null,
        quantumHoldTypes: Boolean = false,
        shows: List<WallClimb> = emptyList(),
        onWall: List<WallClimb>? = null,
        holdColors: Map<Int, Int>? = null,
        content: WallContent = WallContent.CLIMB,
    ): Boolean = writeMutex.withLock {
        sendClimbLocked(
            holds, placementToLed, roleColors, routeId, quantumUserId, quantumColor, expectedQuantumPlayers,
            expectedQuantumBoard, expectedBrand, climbUuid, quantumHoldTypes, shows, onWall, holdColors, content,
        )
    }

    /**
     * [picture] again after something else was lit for a moment, with [placementToLed] of the
     * size the board has. Only while [ifLastWrite] is still the last of [boardWrites]: a frame
     * written since is someone else's and stays.
     */
    suspend fun showAgain(
        picture: SentPicture,
        placementToLed: Map<Int, Int>,
        ifLastWrite: Long,
        expectedBrand: BoardBrand,
    ): BoardWrite = writeMutex.withLock {
        if (_boardWrites.value != ifLastWrite) return BoardWrite.NONE
        val done = sendClimbLocked(
            picture.holds, placementToLed, picture.roleColors, expectedBrand = expectedBrand,
            climbUuid = picture.climbUuid, shows = picture.shows, holdColors = picture.holdColors,
        )
        BoardWrite(done, _boardWrites.value.takeIf { it != ifLastWrite })
    }

    private suspend fun sendClimbLocked(
        holds: List<BoardHold>,
        placementToLed: Map<Int, Int>,
        roleColors: Map<Int, Int>?,
        routeId: String? = null,
        quantumUserId: String = QuantumBoardPacketEncoder.ZERO_UUID,
        quantumColor: Int = 0x00ffff,
        expectedQuantumPlayers: List<QuantumActivePlayer>? = null,
        expectedQuantumBoard: BoardLayerBoardIdentity? = null,
        expectedBrand: BoardBrand? = null,
        climbUuid: String? = null,
        quantumHoldTypes: Boolean = false,
        shows: List<WallClimb> = emptyList(),
        onWall: List<WallClimb>? = null,
        holdColors: Map<Int, Int>? = null,
        content: WallContent = WallContent.CLIMB,
    ): Boolean {
        if (cleaningState.value.active) return false
        if (!wallStillShows(onWall)) return false
        val cleaningTicket = cleaning.ticket()
        if (_connectionState.value != ConnectionState.CONNECTED) return false
        if (!boardScopedCommandAllowed(_connectedBoardBrand.value, expectedBrand)) {
            Log.w(TAG, "Refusing projection for $expectedBrand on ${_connectedBoardBrand.value}")
            return false
        }
        if (_connectedBoardBrand.value == BoardBrand.SHINYWALL) {
            // Shiny Wall climbs go through sendShinyWallClimb; Aurora LED packets
            // would reach its text parser as garbage.
            Log.w(TAG, "Refusing an LED-map projection on a Shiny Wall")
            return false
        }
        val quantumPlayersBefore = if (_connectedBoardBrand.value == BoardBrand.QUANTUM) {
            expectedQuantumPlayers ?: return false
        } else {
            emptyList()
        }

        if (_connectedBoardBrand.value == BoardBrand.QUANTUM &&
            !quantumBoardWriteFenceMatches(
                currentBoard,
                _connectedQuantumModel.value,
                expectedQuantumBoard,
            )
        ) {
            Log.w(TAG, "Refusing Quantum projection after board/model fence changed")
            return false
        }
        if (_connectedBoardBrand.value == BoardBrand.QUANTUM &&
            !isScopedQuantumUserId(quantumUserId, ownsQuantumUserId)
        ) {
            // Reject before changing connection state or the generic resend
            // cache. Editor/settings callers do not own the anonymous
            // sentinel and must not perturb a later scoped Quantum resend.
            Log.w(TAG, "Refusing Quantum projection with anonymous user identity")
            return false
        }
        if (_connectedBoardBrand.value == BoardBrand.QUANTUM) {
            // The controller list is shared mutable state. Re-read under the
            // same mutex as TURN_OFF_USER and reject any occupancy change since
            // the caller's conflict/capacity preflight.
            if (!requestQuantumRouteListLocked(expectedQuantumBoard) ||
                !quantumPlayersMatch(quantumPlayersBefore, _quantumControllerState.value.players)
            ) return false
        }
        if (_connectedBoardBrand.value == BoardBrand.QUANTUM &&
            !hasCompleteQuantumLedMapping(holds, placementToLed)
        ) {
            // Route-list readback confirms only route/user/color. It cannot
            // prove which diodes were accepted, so a partial Quantum mapping
            // must be rejected before any controller mutation.
            Log.w(TAG, "Refusing partial Quantum projection: incomplete LED mapping")
            return false
        }
        if (_connectedBoardBrand.value == BoardBrand.QUANTUM &&
            !hasConfirmableQuantumDiodeCount(holds)
        ) {
            // One play frame holds 92 diodes. Whether a second frame for the
            // same route adds to the first or replaces it is not known from a
            // real board, so larger routes are refused.
            Log.w(TAG, "Refusing unverified multi-frame Quantum activation")
            return false
        }

        lastHolds = holds
        lastPlacementToLed = placementToLed
        lastClimbUuid = climbUuid
        lastWallClimbs = shows
        lastRoleColors = roleColors
        lastHoldColors = holdColors
        lastSendBoardAddress = currentBoard?.address
        lastSendBoardBrand = _connectedBoardBrand.value

        _connectionState.value = ConnectionState.SENDING
        // Park any pending idle-disconnect so it can't fire mid-send.
        // Re-armed from the finally below once we flip back to CONNECTED.
        disconnectJob?.cancel()
        try {
            // Holds without an LED mapping (outside the configured product
            // size, e.g. kickboard rows on a no-kickboard board) are skipped
            // by both encode branches below — the wall then shows a partial
            // climb. Log it so a "sent ok but holds missing" report is
            // triageable; the detail-screen send path surfaces a UI warning.
            val unmapped = holds.count { placementToLed[it.placementId] == null }
            if (unmapped > 0) {
                Log.w(TAG, "sendClimb: $unmapped/${holds.size} holds have no LED mapping — board will light a partial climb")
            }
            if (_connectedBoardBrand.value == BoardBrand.QUANTUM) {
                val mapped = holds.mapNotNull { placementToLed[it.placementId] }
                // Leaving single mode: a route of another identity must not
                // join this phone's route while that one shows start/finish
                // hold types. Repaint it first in its own colour, as eWalls
                // does with its own route.
                when (QuantumHoldTypePolicy.beforePlay(
                    quantumMarkedRoute,
                    expectedQuantumBoard,
                    quantumUserId,
                    _quantumControllerState.value.players,
                )) {
                    QuantumHoldTypeStep.KEEP -> Unit
                    QuantumHoldTypeStep.FORGET -> quantumMarkedRoute = null
                    QuantumHoldTypeStep.REPAINT -> {
                        val marked = quantumMarkedRoute ?: return false
                        if (!repaintQuantumMarkedRouteLocked(marked)) return false
                        quantumMarkedRoute = null
                        // The repaint is a write of its own: fence the new
                        // route against a fresh list again.
                        if (!requestQuantumRouteListLocked(expectedQuantumBoard, answering = QuantumCommand.BOARD_SWIPE) ||
                            quantumRefusalOf(QuantumCommand.BOARD_SWIPE) != null ||
                            !quantumPlayersMatch(quantumPlayersBefore, _quantumControllerState.value.players)
                        ) return false
                    }
                }
                // A player's route is one BOARD_SWIPE in one colour that stays
                // lit for the controller's own auto-off time. It needs no
                // TURN_OFF_USER first: a new route for the same user takes the
                // old one's place, and other users keep theirs. ACTIVATE_WALL
                // with an open-ended duration is the route-building path; the
                // real XL left such routes out of its route list.
                val frame = QuantumBoardPacketEncoder.play(
                    routeId = routeId ?: QuantumBoardPacketEncoder.ZERO_UUID,
                    userId = quantumUserId,
                    diodes = mapped,
                    color = quantumColor and 0xffffff,
                    minutes = quantumPlayMinutes,
                )
                _quantumControllerState.value = _quantumControllerState.value.copy(lastFailure = null)
                // A stale partial notification must not swallow a notified refusal.
                quantumNotificationAccumulator.reset()
                if (!writeQuantumFrames(listOf(frame), expectedQuantumBoard)) return false
                // The board's answer comes before anything else is sent, so a
                // refusal (colour or hold taken, board full) reaches the user.
                if (readQuantumAnswerLocked(QuantumCommand.BOARD_SWIPE) != null) return false
                // The same identity's new route took the marked route's place,
                // and with it (simulator model) its hold types.
                quantumMarkedRoute?.let { marked ->
                    if (marked.board == expectedQuantumBoard && marked.userId.equals(quantumUserId, ignoreCase = true)) {
                        quantumMarkedRoute = null
                    }
                }
                // Acknowledged and not refused: the route is sent. The route
                // list only adds whether the controller names it.
                val listAnswered = requestQuantumRouteListLocked(expectedQuantumBoard, answering = QuantumCommand.BOARD_SWIPE)
                // A refusal that came late, in fff4 or fff1 while the list was read, still counts.
                if (quantumRefusalOf(QuantumCommand.BOARD_SWIPE) != null) return false
                val play = QuantumPlay(
                    routeId = routeId ?: QuantumBoardPacketEncoder.ZERO_UUID,
                    userId = quantumUserId,
                    color = quantumColor and 0xffffff,
                    listed = false,
                )
                lastQuantumPlay = play.copy(
                    listed = listAnswered && _quantumControllerState.value.players.any { play.matches(it) },
                )
                if (quantumHoldTypes && listAnswered && expectedQuantumBoard != null &&
                    QuantumHoldTypePolicy.isSingleMode(
                        _quantumControllerState.value.players, play.routeId, play.userId, play.color,
                    )
                ) {
                    sendQuantumHoldTypesLocked(
                        QuantumMarkedRoute(expectedQuantumBoard, play.routeId, play.userId, play.color, mapped),
                        QuantumHoldTypePolicy.diodes(holds, placementToLed),
                    )
                }
                _wallContent.value = content
                return true
            }
            // Resolve each hold's colour by canonical role CLASS, not raw
            // code. A climb authored on an Aurora board carries the editor's
            // Kilter-style codes (12-15) while the board's colour map is keyed by
            // its native codes (1-4), so a raw-id lookup would miss and fall back
            // to the wrong palette. roleClass folds 1-4 / 12-15 / 42-44 onto the
            // same role, so authored and catalogue climbs light identically in
            // the board's own colours.
            //
            // The resolution happens once and feeds both the packet and
            // [_litFrame], so what the LED animations move is exactly what the
            // board was sent — per-board catalogue colours included.
            val byClass = roleColors?.entries?.associate { HoldRole.roleClass(it.key) to it.value }
            val litLeds = holds.mapNotNull { hold ->
                val led = placementToLed[hold.placementId] ?: return@mapNotNull null
                val roleClass = HoldRole.roleClass(hold.roleId)
                LitLed(
                    position = led,
                    roleClass = roleClass,
                    baseColor = holdColors?.get(hold.placementId)
                        ?: byClass?.get(roleClass)
                        ?: BoardPacketEncoder.roleToColor(hold.roleId),
                )
            }
            val holdPairs = litLeds.map { it.position to it.baseColor }
            if (encoder.litNothing(holdPairs)) {
                Log.w(TAG, "Refusing an API-2 frame of ${holdPairs.size} holds: the 18 W budget would light none of them")
                return false
            }
            val chunks = encoder.encodeClimb(holdPairs)

            val success = writeChunks(chunks, shows = shows, content = content)
            // After a failed write the wall's state is unknown; animating the
            // previous climb on top of it would only add to the confusion.
            _litFrame.value = if (success) litLeds.ifEmpty { null }?.let { LitFrame(it, ++litFrameSends, climbUuid) } else null
            if (success) cleaning.projected(cleaningTicket, chunks)
            return success
        } finally {
            if (_connectionState.value == ConnectionState.SENDING) {
                _connectionState.value = ConnectionState.CONNECTED
            }
            // Arm the idle-disconnect timer with the post-send state.
            resetIdleTimer()
        }
    }

    private suspend fun writeQuantumFrames(
        frames: List<ByteArray>,
        expectedQuantumBoard: BoardLayerBoardIdentity? = null,
    ): Boolean {
        for ((index, frame) in frames.withIndex()) {
            if (expectedQuantumBoard != null &&
                !quantumBoardWriteFenceMatches(
                    currentBoard,
                    _connectedQuantumModel.value,
                    expectedQuantumBoard,
                )
            ) return false
            val writes = quantumGattWrites(frame, negotiatedMtu)
            if (writes == null) {
                Log.w(
                    TAG,
                    "Quantum frame does not fit negotiated ATT payload: " +
                        "frame=${frame.size} mtu=$negotiatedMtu",
                )
                return false
            }
            // The CRC terminates one protocol frame and the controller parses
            // one such frame per fff2 characteristic write. Do not fragment a
            // frame into otherwise successful but semantically invalid writes.
            // A started write waits for its own callback even if the caller
            // leaves, so a late callback cannot acknowledge the next command.
            if (!withContext(NonCancellable) { writeChunks(writes) }) return false
            if (index != frames.lastIndex) delay(100)
        }
        return true
    }

    /**
     * eWalls 2.6.5's single mode, after [route] was played and the route list
     * names it alone: SET_START_HOLDS in white (eWalls: green), then
     * SET_FINISH_HOLDS in red.
     * The board sends no known answer to them, so none is awaited. The route
     * is sent already; a failed hold-type write does not change that.
     */
    private suspend fun sendQuantumHoldTypesLocked(
        route: QuantumMarkedRoute,
        holdTypes: QuantumHoldTypeDiodes,
    ) {
        if (holdTypes.isEmpty) return
        // Marked before the write: hold types the board took although the
        // write was not acknowledged still need the repaint later.
        quantumMarkedRoute = route
        if (!writeQuantumFrames(holdTypes.frames(), route.board)) {
            Log.w(TAG, "Quantum hold-type write failed")
        }
    }

    /**
     * Paint [marked] again with its own play frame: same route, identity,
     * colour and diodes, which also restarts its play time. Per BoardSimulator's
     * model (an assumption, no hardware evidence) a fresh paint of a route
     * takes its diodes back from the hold types, as eWalls' solid repaint
     * relies on. True when acknowledged and not refused.
     */
    private suspend fun repaintQuantumMarkedRouteLocked(marked: QuantumMarkedRoute): Boolean {
        if (!quantumBoardWriteFenceMatches(currentBoard, _connectedQuantumModel.value, marked.board) ||
            !isScopedQuantumUserId(marked.userId, ownsQuantumUserId) ||
            marked.diodes.isEmpty() ||
            marked.diodes.size > QuantumBoardPacketEncoder.ACTIVATE_CHUNK_LIMIT
        ) return false
        val frame = QuantumBoardPacketEncoder.play(
            routeId = marked.routeId,
            userId = marked.userId,
            diodes = marked.diodes,
            color = marked.color,
            minutes = quantumPlayMinutes,
        )
        _quantumControllerState.value = _quantumControllerState.value.copy(lastFailure = null)
        quantumNotificationAccumulator.reset()
        if (!writeQuantumFrames(listOf(frame), marked.board)) return false
        val accepted = readQuantumAnswerLocked(QuantumCommand.BOARD_SWIPE) == null
        if (accepted) {
            quantumLitUntil()?.let { quantumRepaintedUntil[quantumPlayKey(marked.routeId, marked.userId)] = it }
        }
        return accepted
    }

    /**
     * After an authoritative route list: when it newly shows another player
     * next to this phone's marked route, repaint that route once, as eWalls
     * 2.6.5 does when its roster shows another user. A marked route the list
     * no longer names is forgotten without a write. False only when the list
     * after a repaint did not come.
     */
    private suspend fun leaveQuantumSingleModeLocked(): Boolean {
        val marked = quantumMarkedRoute ?: return true
        val step = QuantumHoldTypePolicy.afterRoster(
            marked,
            _quantumControllerState.value.players,
            connectedToMarkedBoard = quantumBoardWriteFenceMatches(
                currentBoard,
                _connectedQuantumModel.value,
                marked.board,
            ),
        )
        when (step) {
            QuantumHoldTypeStep.KEEP -> return true
            QuantumHoldTypeStep.FORGET -> {
                quantumMarkedRoute = null
                return true
            }
            QuantumHoldTypeStep.REPAINT -> Unit
        }
        // Cleaning owns the wall; the next list after it decides again.
        if (cleaningState.value.active) return true
        // Once: whatever its outcome, a later list does not repeat it.
        quantumMarkedRoute = null
        if (!repaintQuantumMarkedRouteLocked(marked)) {
            Log.w(TAG, "Quantum repaint after another player appeared was not accepted")
        }
        // A write like any other: the rack reads the list after it, which
        // also leaves no stale refusal of the repaint in the state.
        return requestQuantumRouteListLocked(marked.board)
    }

    /** One fff4 read, or null when fff4 is unusable on this link. A read
     * that times out or fails retires fff4 for the rest of the link. */
    @SuppressLint("MissingPermission")
    private suspend fun readQuantumFff4Locked(): ByteArray? {
        if (!quantumStateReadUsable) return null
        val currentGatt = gatt ?: return null
        val service = currentGatt.getService(BoardBleUuids.QUANTUM_SERVICE)
            ?: currentGatt.getService(BoardBleUuids.QUANTUM_SERVICE_OLD)
            ?: return null
        val stateCharacteristic = service.getCharacteristic(BoardBleUuids.QUANTUM_STATE_CHAR)
            ?: return null
        val deferred = CompletableDeferred<QuantumGattRead>()
        quantumReadDeferred = deferred
        val queued = currentGatt.readCharacteristic(stateCharacteristic)
        if (!queued) {
            quantumReadDeferred = null
            quantumStateReadUsable = false
            return null
        }
        val result = withTimeoutOrNull(WRITE_TIMEOUT_MS) { deferred.await() }
        if (quantumReadDeferred === deferred) quantumReadDeferred = null
        if (result == null) {
            // Android does not attach an operation token to read callbacks.
            // Never issue another fff4 read on this GATT; a late callback is
            // then harmless. The explicit route-list notification path is a
            // separate callback and remains safe to use on the current link.
            quantumStateReadUsable = false
            Log.w(TAG, "Quantum fff4 read timed out; using explicit route-list requests")
            return null
        }
        if (result.status != BluetoothGatt.GATT_SUCCESS) {
            quantumStateReadUsable = false
            Log.w(TAG, "Quantum fff4 read failed with status=${result.status}; using explicit route-list requests")
            return null
        }
        result.value?.let { lastQuantumFff4 = it.copyOf() }
        return result.value
    }

    /** [refusalOf]: the command written just before this read's route list
     * request; a refusal of it found in fff4 still counts as its answer. */
    private suspend fun readQuantumStateLocked(
        explicitRouteListResponse: Boolean = false,
        refusalOf: QuantumCommand? = null,
    ): QuantumControllerEvidence {
        val value = readQuantumFff4Locked() ?: return QuantumControllerEvidence.UNSUPPORTED
        val broadcast = QuantumBoardBroadcastParser.parse(value)
        if (refusalOf != null) recordQuantumRefusal(refusalOf, broadcast)
        val evidence = classifyQuantumFff4Evidence(broadcast)
        if (quantumFff4PublishesSnapshot(broadcast)) {
            // An fff4 route list may be used for periodic observation, but it
            // never advances routeListRevision: only the notification received
            // inside an explicit REQUEST_USER_ROUTE_LIST generation can
            // confirm a mutation precondition or postcondition.
            applyQuantumBroadcast(
                broadcast,
                explicitRouteListResponse = explicitRouteListResponse &&
                    quantumFff4ConfirmsExplicitRouteList(broadcast),
            )
        }
        return evidence
    }

    /**
     * The controller's answer to the [command] just written, read before
     * anything else is sent: the real XL leaves it in fff4, so fff4 is read
     * until it changes, for up to [QUANTUM_ANSWER_TIMEOUT_MS]; other firmware
     * may notify it on fff1. Returns the refusal it reports, which also stays
     * in [QuantumControllerState.lastFailure], or null. Silence is no refusal.
     */
    private suspend fun readQuantumAnswerLocked(command: QuantumCommand): QuantumCommandFailure? {
        val before = lastQuantumFff4
        var waitedMs = 0L
        while (waitedMs < QUANTUM_ANSWER_TIMEOUT_MS) {
            delay(QUANTUM_ANSWER_SETTLE_MS)
            waitedMs += QUANTUM_ANSWER_SETTLE_MS
            quantumRefusalOf(command)?.let { return it }
            val value = readQuantumFff4Locked() ?: continue
            if (before != null && value.contentEquals(before)) continue
            return recordQuantumRefusal(command, QuantumBoardBroadcastParser.parse(value))
        }
        return null
    }

    private fun recordQuantumRefusal(command: QuantumCommand, answer: QuantumBroadcast?): QuantumCommandFailure? {
        val failure = quantumAnswerFailure(answer, command) ?: return null
        _quantumControllerState.value = _quantumControllerState.value.copy(
            lastFailure = failure,
            lastFailedCommand = command,
        )
        Log.w(TAG, "Quantum controller refused ${command.name}: $failure")
        return failure
    }

    /** A refusal of [command] the controller notified on fff1. */
    private fun quantumRefusalOf(command: QuantumCommand): QuantumCommandFailure? =
        _quantumControllerState.value.takeIf { it.lastFailedCommand == command }?.lastFailure

    /**
     * Ask for the controller's route list and wait for the answer, read from
     * fff4 every [QUANTUM_ROUTE_LIST_READ_INTERVAL_MS] or notified on fff1,
     * for up to [QUANTUM_CONFIRM_TIMEOUT_MS]. Without an answer the link is
     * retired, so a late one cannot confirm a later request. [answering]: the
     * command written just before, whose refusal may still reach fff4 while the
     * list is read; never set for a precondition list, where an old refusal
     * would block the next send.
     */
    private suspend fun requestQuantumRouteListLocked(
        expectedQuantumBoard: BoardLayerBoardIdentity? = null,
        answering: QuantumCommand? = null,
    ): Boolean {
        if (expectedQuantumBoard != null &&
            !quantumBoardWriteFenceMatches(
                currentBoard,
                _connectedQuantumModel.value,
                expectedQuantumBoard,
            )
        ) return false
        val before = _quantumControllerState.value
        _quantumControllerState.value = before.copy(lastFailure = null)
        quantumNotificationAccumulator.reset()
        quantumRouteListRequestActive = true
        try {
            if (!writeQuantumFrames(
                    listOf(QuantumBoardPacketEncoder.requestRouteList()),
                    expectedQuantumBoard,
                )
            ) return false
            // Real Quantum XL controllers acknowledge the write transport but
            // do not emit an fff1 notification for REQUEST_USER_ROUTE_LIST.
            // They publish the requested complete 0x47 snapshot through fff4
            // instead, a moment later: read it again until it is the list,
            // under the same GATT/write mutex and generation. Notification-only
            // controllers answer through fff1 in the meantime.
            var waitedMs = 0L
            while (waitedMs < QUANTUM_CONFIRM_TIMEOUT_MS) {
                delay(QUANTUM_ROUTE_LIST_READ_INTERVAL_MS)
                waitedMs += QUANTUM_ROUTE_LIST_READ_INTERVAL_MS
                if (hasFreshExplicitQuantumRouteList(before, _quantumControllerState.value)) return true
                // Stop on a refusal of the list itself, or of [answering]: that
                // send has failed and needs no list. Any other refusal (a late
                // TURN_OFF_USER answer) must not cost the list a removal decides by.
                val state = _quantumControllerState.value
                if (state.lastFailure != null && (state.lastFailedCommand == null ||
                        state.lastFailedCommand == QuantumCommand.REQUEST_USER_ROUTE_LIST ||
                        state.lastFailedCommand == answering)
                ) return false
                readQuantumStateLocked(explicitRouteListResponse = true, refusalOf = answering)
                if (hasFreshExplicitQuantumRouteList(before, _quantumControllerState.value)) return true
            }
            // Neither fff4 nor fff1 produced the requested 0x47 snapshot.
            disconnect()
            return false
        } finally {
            quantumRouteListRequestActive = false
            quantumNotificationAccumulator.reset()
        }
    }

    /** Ask the controller to publish current truth through fff4/fff1. */
    private suspend fun refreshQuantumStateLocked(): Boolean {
        // fff4 is a cached last response on deployed XL firmware. Reading it
        // every ten seconds can therefore keep returning an old empty list
        // after eWalls (or another client) changed the wall. Always trigger a
        // fresh controller query; requestQuantumRouteListLocked still supports
        // both the fff4 response path and fff1 notification fallback.
        return requestQuantumRouteListLocked()
    }

    /** Pull the controller's authoritative active-player list. When it shows
     * another player next to this phone's route with start/finish hold types,
     * that route is repainted once ([leaveQuantumSingleModeLocked]). */
    suspend fun refreshQuantumState(): Boolean {
        val operationGatt = gatt
        val refreshed = quantumGattOperationSucceeded {
            writeMutex.withLock {
                if (_connectionState.value != ConnectionState.CONNECTED ||
                    _connectedBoardBrand.value != BoardBrand.QUANTUM
                ) return@withLock false
                refreshQuantumStateLocked() && leaveQuantumSingleModeLocked()
            }
        }
        if (!refreshed && quantumRefreshFailureRequiresDisconnect(
                currentGattMatches = operationGatt != null && gatt === operationGatt,
                connectedBrand = _connectedBoardBrand.value,
            )
        ) {
            Log.w(TAG, "Quantum authoritative refresh failed; retiring GATT")
            disconnect()
        }
        return refreshed
    }

    /**
     * For a route the controller just accepted: null when the route list read
     * right after it named it, else until when it is taken to be lit without
     * being listed (now + [quantumPlayMinutes]). See [BoardClimbLayer.unlistedUntilElapsedMs].
     */
    fun quantumUnlistedUntil(
        routeId: String,
        userId: String,
        color: Int,
        nowElapsedMs: Long = SystemClock.elapsedRealtime(),
    ): Long? {
        val play = lastQuantumPlay
        val listed = play != null && play.listed &&
            play.matches(QuantumActivePlayer(routeId, userId, 0, color and 0xffffff))
        return if (listed) null else nowElapsedMs + quantumPlayMinutes * 60_000L
    }

    /** When a route the controller accepts now goes out by itself: this phone's
     * own clock for it, see [BoardClimbLayer.litUntilElapsedMs]. */
    fun quantumLitUntil(nowElapsedMs: Long = SystemClock.elapsedRealtime()): Long? =
        quantumPlayMinutes.takeIf { it > 0 }?.let { nowElapsedMs + it * 60_000L }

    /** Until when a route this phone painted again is lit by this phone's
     * clock; null when it was not. See [BoardLayerManager.reconcile]. */
    fun quantumRepaintedUntil(routeId: String, userId: String): Long? =
        quantumRepaintedUntil[quantumPlayKey(routeId, userId)]

    private fun quantumPlayKey(routeId: String, userId: String) = "${routeId.lowercase()}|${userId.lowercase()}"

    private fun QuantumPlay.matches(player: QuantumActivePlayer): Boolean =
        player.userId.equals(userId, ignoreCase = true) &&
            player.routeId.equals(routeId, ignoreCase = true) &&
            (player.color and 0xffffff) == color

    /** Refresh immediately when a connected app returns after its snapshot aged out. */
    fun refreshQuantumStateOnForeground(
        nowElapsedMs: Long = SystemClock.elapsedRealtime(),
    ) {
        if (_connectionState.value != ConnectionState.CONNECTED ||
            _connectedBoardBrand.value != BoardBrand.QUANTUM ||
            !quantumForegroundRefreshRequired(
                _quantumControllerState.value,
                nowElapsedMs,
                QUANTUM_REFRESH_INTERVAL_MS,
            )
        ) return
        _quantumControllerState.value = _quantumControllerState.value.copy(
            syncStatus = QuantumControllerSyncStatus.SYNCING,
        )
        scope.launch { refreshQuantumState() }
    }

    /**
     * Turn off exactly one installation-owned Quantum identity, never all
     * users. TURN_OFF_USER always goes out, also when the route list does not
     * name the identity: a played route can be lit without being listed.
     * Done when the route list read afterwards does not name the identity,
     * even if the controller refused: an identity without a route (a picture
     * past its play time) has nothing to turn off. Without a list, done when
     * acknowledged and not refused.
     */
    suspend fun removeQuantumLayer(
        userId: String,
        expectedQuantumBoard: BoardLayerBoardIdentity? = null,
    ): Boolean = writeMutex.withLock {
        if (_connectionState.value != ConnectionState.CONNECTED ||
            _connectedBoardBrand.value != BoardBrand.QUANTUM
        ) return false
        if (!quantumBoardWriteFenceMatches(
                currentBoard,
                _connectedQuantumModel.value,
                expectedQuantumBoard,
            )
        ) return false
        // Never allow the protocol's anonymous sentinel to become a deletion
        // target. Installation layer identities are stable, non-zero UUIDs.
        if (!isScopedQuantumUserId(userId, ownsQuantumUserId)) return false
        _connectionState.value = ConnectionState.SENDING
        disconnectJob?.cancel()
        try {
            _quantumControllerState.value = _quantumControllerState.value.copy(lastFailure = null)
            quantumNotificationAccumulator.reset()
            if (!writeQuantumFrames(
                    listOf(QuantumBoardPacketEncoder.turnOffUser(userId)),
                    expectedQuantumBoard,
                )
            ) return false
            val refused = readQuantumAnswerLocked(QuantumCommand.TURN_OFF_BY_USER)
            // The list decides, so a refusal still in fff4 while it is read (the
            // XL publishes the list a moment later) is no reason to stop reading.
            val listAnswered = requestQuantumRouteListLocked(expectedQuantumBoard)
            val refusal = refused ?: quantumRefusalOf(QuantumCommand.TURN_OFF_BY_USER)
            val off = if (listAnswered) {
                _quantumControllerState.value.players.none { it.userId.equals(userId, ignoreCase = true) }
            } else {
                refusal == null
            }
            if (!off && refusal != null) {
                // The list request cleared it; the user should see the board's reason.
                _quantumControllerState.value = _quantumControllerState.value.copy(
                    lastFailure = refusal,
                    lastFailedCommand = QuantumCommand.TURN_OFF_BY_USER,
                )
            }
            // A route with start/finish hold types needs nothing beyond this
            // TURN_OFF_USER. eWalls 2.6.5 turns its own marked route off the
            // same way (0x43, or 0x44 in black) and sends nothing for the hold
            // types; in the simulator the board was empty afterwards, and its
            // model clears them with the route. That is an assumption: no real
            // board has shown how it clears them.
            quantumMarkedRoute?.let { marked ->
                if (off && marked.board == expectedQuantumBoard && marked.userId.equals(userId, ignoreCase = true)) {
                    quantumMarkedRoute = null
                }
            }
            return off
        } finally {
            if (_connectionState.value == ConnectionState.SENDING) {
                _connectionState.value = ConnectionState.CONNECTED
            }
            resetIdleTimer()
        }
    }

    /** Cleaning for [board], with as many holds per section as its controller takes at once. */
    internal fun attachCleaning(board: DiscoveredBoard) {
        if (board.boardBrand == BoardBrand.MOONBOARD) {
            // One cleaning frame carries one LED per hold; sections fill it up to the box's limit.
            cleaning.attach(BoardCleaningStorage.key(board), MoonBoardFrameEncoder.MAX_FRAME_LEDS) {
                MoonBoardFrameEncoder.fitsController(MoonBoardFrameEncoder.encodeCleaning(it))
            }
        } else cleaning.attach(
            BoardCleaningStorage.key(board),
            if (board.boardBrand.usesAuroraProtocol)
                BoardPacketEncoder.cleaningHoldLimit(board.apiLevel, BoardPacketEncoder.ledsPerHoldFor(board.boardBrand))
            else Int.MAX_VALUE,
        )
    }

    /** Cleaning owns the projection until explicitly finished. Both operations
     * share the ordinary send mutex and are fenced to the UI's physical board.
     * They never enter projection history; the holds come from today's logbook
     * ([updateCleaningLog]), not from what was sent. */
    suspend fun startCleaning(expectedAddress: String): Boolean = writeMutex.withLock {
        if (_connectionState.value != ConnectionState.CONNECTED ||
            currentBoard?.address != expectedAddress || !cleaningState.value.available) return false
        shinyWallShown = null
        disconnectJob?.cancel()
        if (!cleaningState.value.active) climbsBeforeCleaning = _wallClimbs.value
        try {
            cleaning.start(
                encode = { positions ->
                    if (_connectedBoardBrand.value == BoardBrand.MOONBOARD) {
                        MoonBoardFrameEncoder.encodeCleaning(positions).toList()
                            .chunked(BoardPacketEncoder.BLE_MTU).map { it.toByteArray() }
                    } else if (_connectedBoardBrand.value == BoardBrand.SHINYWALL) {
                        // Shiny Wall cleaning positions are placement ids, which
                        // carry the variant; the holds light in the hand colour.
                        ShinyWallFrameEncoder.highlightWrites(positions, negotiatedMtu).orEmpty()
                    } else {
                        encoder.encodeClimb(positions.sorted().map { it to BoardPacketEncoder.COLOR_CLEANING })
                    }
                },
                write = { writeCleaningChunks(it) },
            )
        } finally {
            resetIdleTimer()
        }
    }

    suspend fun finishCleaning(expectedAddress: String, markCleaned: Boolean): Boolean = writeMutex.withLock {
        if (_connectionState.value != ConnectionState.CONNECTED || currentBoard?.address != expectedAddress) return false
        shinyWallShown = null
        var turnsDark = false
        try {
            val done = cleaning.finish(
                markCleaned = markCleaned,
                clear = {
                    turnsDark = true
                    when (_connectedBoardBrand.value) {
                        BoardBrand.MOONBOARD -> listOf("l##".encodeToByteArray())
                        BoardBrand.SHINYWALL -> ShinyWallFrameEncoder.clearWrites(negotiatedMtu)
                        else -> encoder.encodeClear()
                    }
                },
                write = { writeCleaningChunks(it) },
            )
            if (done && !cleaningState.value.active) {
                // What was lit before is lit again, or the wall is dark.
                if (turnsDark) _wallContent.value = WallContent.OTHER_PICTURE else wallShows(climbsBeforeCleaning)
                climbsBeforeCleaning = emptyList()
            }
            done
        } finally {
            resetIdleTimer()
        }
    }

    /** The lit climbs that hold cleaning took over from; its end puts them back. */
    private var climbsBeforeCleaning: List<WallClimb> = emptyList()

    // Aurora keeps the link's pacing: a cleaning frame is the longest write a
    // write-only Kilter-built box gets.
    private suspend fun writeCleaningChunks(chunks: List<ByteArray>): Boolean {
        if (_connectedBoardBrand.value == BoardBrand.MOONBOARD &&
            moonBoardFrameRefused(chunks.fold(ByteArray(0)) { frame, chunk -> frame + chunk })
        ) return false
        return writeChunks(
            chunks,
            interChunkDelayMs = when (_connectedBoardBrand.value) {
                BoardBrand.MOONBOARD -> MOONBOARD_UART_INTER_CHUNK_DELAY_MS
                else -> writePacingMs
            },
        )
    }

    /** The one check before every MoonBoard frame this phone builds: a frame the box
     *  can't take whole is not sent ([MoonBoardFrameEncoder.fitsController]). */
    private fun moonBoardFrameRefused(frame: ByteArray): Boolean {
        if (MoonBoardFrameEncoder.fitsController(frame)) return false
        Log.w(TAG, "Refusing a MoonBoard frame of ${MoonBoardFrameEncoder.ledCount(frame)} LEDs and ${frame.size} bytes")
        return true
    }

    /** Whether the wall still shows the climbs a send was built on; called under [writeMutex]. */
    private fun wallStillShows(onWall: List<WallClimb>?): Boolean {
        if (onWall == null || onWall == _wallClimbs.value) return true
        Log.i(TAG, "Not sent: the wall changed since the climbs were combined")
        return false
    }

    /**
     * The last climb again in new role colours. Under the lock: a guest who wrote
     * meanwhile has made this phone forget it. Several climbs have colours of
     * their own, so nothing changes for them.
     */
    suspend fun resendWithColors(roleColors: Map<Int, Int>): Boolean = writeMutex.withLock {
        val holds = lastHolds ?: return false
        val ledMap = lastPlacementToLed ?: return false
        if (lastWallClimbs.size > 1 || lastSendBoardBrand != _connectedBoardBrand.value ||
            lastSendBoardAddress?.equals(currentBoard?.address, ignoreCase = true) != true
        ) return false
        return sendClimbLocked(holds, ledMap, roleColors, climbUuid = lastClimbUuid, shows = lastWallClimbs)
    }

    suspend fun sendRawChunks(
        chunks: List<ByteArray>,
        expectedBrand: BoardBrand? = null,
    ): Boolean = writeMutex.withLock {
        if (cleaningState.value.active) return false
        val ticket = cleaning.ticket()
        if (_connectionState.value != ConnectionState.CONNECTED ||
            !auroraPacketsAllowed(_connectedBoardBrand.value) ||
            !boardScopedCommandAllowed(_connectedBoardBrand.value, expectedBrand)
        ) return false
        val success = writeChunks(chunks, content = WallContent.GUEST_CLIMB)
        // Relayed bytes are not a climb the LED animation knows, and a colour change
        // in the settings must not put this phone's last climb over the guest's.
        _litFrame.value = null
        forgetLastSend()
        if (success) cleaning.forgetProjection(ticket)
        return success
    }

    /**
     * Encode [leds] ((position, colourByte) pairs) with the CONNECTED board's
     * encoder — the apiLevel/ledsPerHold configured in [connect] — and write
     * them. Used by the easter animation so an @2 legacy board gets v2
     * packets instead of frames from a hardcoded API-3 encoder, and by PaintBox.
     *
     * @param maxPowerW a lower @2 power budget for this frame (headroom), or
     *   null for the board's full budget.
     */
    suspend fun sendRawLeds(
        leds: List<Pair<Int, Int>>,
        expectedBrand: BoardBrand? = null,
        maxPowerW: Double? = null,
    ): Boolean = sendRawFrame(leds, expectedBrand, maxPowerW, userSend = true).done

    /**
     * [sendRawLeds] that also tells which [boardWrites] count its write had.
     *
     * @param userSend a send the user sees (PaintBox, the easter animation): the link shows
     *   [ConnectionState.SENDING] meanwhile and the idle timer starts again. The board-size
     *   check leaves both alone: its sheet lights again whenever the link turns ready, and it
     *   puts the climb back that it took the place of ([BoardWrite.replaced], [showAgain]).
     */
    suspend fun sendRawFrame(
        leds: List<Pair<Int, Int>>,
        expectedBrand: BoardBrand? = null,
        maxPowerW: Double? = null,
        userSend: Boolean = false,
    ): BoardWrite = writeMutex.withLock {
        if (cleaningState.value.active) return BoardWrite.NONE
        val ticket = cleaning.ticket()
        if (_connectionState.value != ConnectionState.CONNECTED ||
            !auroraPacketsAllowed(_connectedBoardBrand.value) ||
            !boardScopedCommandAllowed(_connectedBoardBrand.value, expectedBrand)
        ) return BoardWrite.NONE
        val frameEncoder = maxPowerW?.let(encoder::withMaxPower) ?: encoder
        if (frameEncoder.litNothing(leds)) {
            Log.w(TAG, "Refusing an API-2 frame of ${leds.size} LEDs: the power budget would light none of them")
            return BoardWrite.NONE
        }
        if (userSend) {
            _connectionState.value = ConnectionState.SENDING
            disconnectJob?.cancel()
        }
        try {
            val chunks = frameEncoder.encodeClimb(leds)
            val before = _boardWrites.value
            val replaced = litPicture()
            // A frame that has started is finished even if the caller leaves: a
            // torn Aurora packet would garble the next send (see sendAnimationLeds).
            val success = withContext(NonCancellable) {
                writeChunks(chunks, content = WallContent.OTHER_PICTURE.takeIf { userSend })
            }
            // The easter frames replace whatever climb was lit.
            _litFrame.value = null
            if (success) cleaning.projected(ticket, chunks)
            // No climb any more, so a colour change in the settings must not bring the last one back.
            forgetLastSend()
            // Read under the lock: the next writer's count must not pass for this one.
            return BoardWrite(success, _boardWrites.value.takeIf { it != before }, replaced)
        } finally {
            if (userSend && _connectionState.value == ConnectionState.SENDING) {
                _connectionState.value = ConnectionState.CONNECTED
                resetIdleTimer()
            }
        }
    }

    /**
     * Push one LED-animation frame made from [basedOn], the lit frame the caller
     * read. Background traffic, so it gives way instead of fighting:
     *
     * - [FrameSendResult.DEFERRED] instead of a write when the link is busy with a
     *   user send ([ConnectionState.SENDING]), when hold cleaning owns the wall,
     *   when the connected board is not [expectedBrand] or speaks no Aurora
     *   packets, when [basedOn] is no longer what the wall shows (a climb sent or
     *   the wall cleared while this frame waited for [writeMutex] — writing it
     *   would repaint a climb the user has moved on from), or when an API-2 box
     *   would show the frame dark under its 18 W budget.
     * - The idle-disconnect timer is left alone: an animation frame is not a
     *   climb, so the board is still released on schedule after the last real
     *   send. [restoreStaticBeforeIdleRelease] puts the climb's own colours back
     *   before it goes.
     * - A frame that has started is finished even if the caller is cancelled: a
     *   torn Aurora packet, or a write callback arriving after its waiter left,
     *   would garble the next send.
     *
     * The connection state is left alone: an animation frame is not a
     * user-visible send.
     */
    suspend fun sendAnimationLeds(
        basedOn: LitFrame,
        leds: List<Pair<Int, Int>>,
        expectedBrand: BoardBrand? = null,
    ): FrameSendResult {
        if (!animationFrameAllowed(basedOn, expectedBrand)) return FrameSendResult.DEFERRED
        return writeMutex.withLock {
            if (!animationFrameAllowed(basedOn, expectedBrand)) return@withLock FrameSendResult.DEFERRED
            if (encoder.litNothing(leds)) return@withLock FrameSendResult.DEFERRED
            val written = withContext(NonCancellable) {
                writeChunks(encoder.encodeClimb(leds), keepsWallClimbs = true)
            }
            if (written) {
                animationFrameWrite = writeCount
                FrameSendResult.SENT
            } else {
                FrameSendResult.FAILED
            }
        }
    }

    private fun animationFrameAllowed(basedOn: LitFrame, expectedBrand: BoardBrand?): Boolean {
        val brand = _connectedBoardBrand.value
        return _connectionState.value == ConnectionState.CONNECTED &&
            !cleaningState.value.active &&
            _litFrame.value === basedOn &&
            brand?.usesAuroraProtocol == true &&
            boardScopedCommandAllowed(brand, expectedBrand)
    }

    /**
     * Send a MoonBoard climb to the connected board (FEAT-027).
     *
     * MoonBoard speaks the Nordic UART Service — the same GATT service
     * Aurora boards use — so [connect] and the [writeChunks] transport
     * are reused unchanged. Only the payload differs: an ASCII
     * `l#<token><pos>,…#` frame ([MoonBoardFrameEncoder]) instead of
     * Aurora's binary packets, split into BLE-MTU-sized writes.
     *
     * @param frames the climb's `p{holdId}r{roleCode}` frames string.
     * @param variant the MoonBoard variant of the active board; drives the
     *   per-column-height serpentine arithmetic in the encoder (18 for the
     *   standard 11×18 boards, 12 for Mini 2020).
     * @param ledMode selects the known strip position below, above, or on both
     *   sides of each hold. Finish holds always fall back to below.
     */
    suspend fun sendMoonBoardClimb(
        frames: String,
        variant: com.cruxcoach.domain.board.MoonBoardVariant,
        ledMode: MoonBoardLedMode = MoonBoardLedMode.BELOW,
        shows: List<WallClimb> = emptyList(),
        onWall: List<WallClimb>? = null,
        content: WallContent = WallContent.CLIMB,
    ): Boolean = writeMutex.withLock {
        if (cleaningState.value.active) return false
        if (!wallStillShows(onWall)) return false
        val cleaningTicket = cleaning.ticket()
        if (_connectionState.value != ConnectionState.CONNECTED ||
            !moonBoardCommandAllowed(_connectedBoardBrand.value)
        ) return false
        // Alone a climb has its role colours, from two on each has one colour.
        val payload = if (shows.size > 1) {
            MoonBoardFrameEncoder.encodeClimbs(shows.map { it.frames to it.color }, variant, ledMode) ?: return false
        } else MoonBoardFrameEncoder.encode(frames, variant, ledMode)
        if (moonBoardFrameRefused(payload)) return false

        _connectionState.value = ConnectionState.SENDING
        // Park any pending idle-disconnect so it can't fire mid-send.
        // Re-armed from the finally below once we flip back to CONNECTED.
        disconnectJob?.cancel()
        try {
            val chunks = payload.toList()
                .chunked(BoardPacketEncoder.BLE_MTU)
                .map { it.toByteArray() }
            // A full wall takes seconds over the UART pacing. Leaving meanwhile must
            // not cut the `l#…#` frame short: the box would read the next send into it.
            val success = withContext(NonCancellable) {
                writeChunks(
                    chunks,
                    interChunkDelayMs = MOONBOARD_UART_INTER_CHUNK_DELAY_MS,
                    shows = shows,
                    content = content,
                )
            }
            _litFrame.value = null
            if (success) cleaning.projected(cleaningTicket, chunks)
            return success
        } finally {
            if (_connectionState.value == ConnectionState.SENDING) {
                _connectionState.value = ConnectionState.CONNECTED
            }
            // Arm the idle-disconnect timer with the post-send state —
            // resetIdleTimer() only arms while CONNECTED, so it must run
            // AFTER the state flip above (mirrors clearBoard / sendClimb).
            resetIdleTimer()
        }
    }

    /**
     * Shows a climb on the connected Shiny Wall: the clear, then one state
     * vector with a code for every physical hold of [variant], as the
     * controller's own app sends it. Refuses holds that do not belong to
     * [variant] instead of lighting a shifted or partial route.
     *
     * @param holds the climb's holds; placement ids carry the variant
     *   ([ShinyWallVariant.placementId]).
     */
    suspend fun sendShinyWallClimb(
        holds: List<BoardHold>,
        variant: ShinyWallVariant,
        shows: List<WallClimb> = emptyList(),
        onWall: List<WallClimb>? = null,
    ): Boolean = writeMutex.withLock {
        if (!wallStillShows(onWall)) return false
        writeShinyWallLocked(holds, variant, incremental = false, shows = shows)
    }

    /**
     * Updates the connected Shiny Wall to show [holds], sending only the holds
     * that differ from what this link last showed (`*<role><hold>/….`), so the
     * wall does not go dark in between — for the editor's live preview and
     * the wall games. Falls back to the full route when the wall's state is
     * unknown or many holds change.
     */
    suspend fun updateShinyWallHolds(
        holds: List<BoardHold>,
        variant: ShinyWallVariant,
    ): Boolean = writeMutex.withLock { writeShinyWallLocked(holds, variant, incremental = true) }

    private suspend fun writeShinyWallLocked(
        holds: List<BoardHold>,
        variant: ShinyWallVariant,
        incremental: Boolean,
        shows: List<WallClimb> = emptyList(),
    ): Boolean {
        if (cleaningState.value.active) return false
        val cleaningTicket = cleaning.ticket()
        if (_connectionState.value != ConnectionState.CONNECTED ||
            !shinyWallCommandAllowed(_connectedBoardBrand.value)
        ) return false
        val target = ShinyWallFrameEncoder.stateVector(holds, variant)
        val fullWrites = ShinyWallFrameEncoder.routeWrites(holds, variant, negotiatedMtu)
        if (target == null || fullWrites == null) {
            Log.w(TAG, "Refusing Shiny Wall route: ${holds.size} holds do not all belong to ${variant.code}")
            return false
        }
        val shown = shinyWallShown?.takeIf { incremental && it.first == variant }?.second
        val writes = if (shown != null) {
            val changed = target.indices.count { shown[it] != target[it] }
            if (changed == 0) return true
            if (changed <= ShinyWallFrameEncoder.MAX_CHANGES_PER_MESSAGE) {
                ShinyWallFrameEncoder.chunks(ShinyWallFrameEncoder.encodeChanges(shown, target)!!, negotiatedMtu)
            } else fullWrites
        } else fullWrites

        _connectionState.value = ConnectionState.SENDING
        // Park any pending idle-disconnect so it can't fire mid-send.
        // Re-armed from the finally below once we flip back to CONNECTED.
        disconnectJob?.cancel()
        try {
            val content = if (incremental) WallContent.OTHER_PICTURE else WallContent.CLIMB
            val success = writeChunks(writes, shows = shows, content = content)
            Log.i(TAG, "Shiny Wall ${if (writes === fullWrites) "route" else "changes"} ${variant.code}: ${holds.size} holds, ${writes.size} writes, mtu=$negotiatedMtu ok=$success")
            shinyWallShown = if (success) variant to target else null
            _litFrame.value = null
            // Restoring after hold cleaning always replays the complete route.
            if (success) cleaning.projected(cleaningTicket, fullWrites)
            return success
        } finally {
            if (_connectionState.value == ConnectionState.SENDING) {
                _connectionState.value = ConnectionState.CONNECTED
            }
            resetIdleTimer()
        }
    }

    /** Generic single-projection clear. Quantum is intentionally excluded:
     * its global command removes every eWalls user, so only the distinctly
     * named explicit API below may authorize it. [expectedBrand] fences
     * long-running producers such as Kilter animations across board swaps. */
    suspend fun clearBoard(expectedBrand: BoardBrand? = null): Boolean = clearBoardWrite(expectedBrand).done

    /**
     * [clearBoard] that also tells which [boardWrites] count its last write had. With [ifLastWrite]
     * it clears only while that is still the last count, checked under the write lock: a frame
     * written since is someone else's and stays. [endsClimb]: what is cleared had taken the place
     * of a climb that does not come back.
     */
    suspend fun clearBoardWrite(
        expectedBrand: BoardBrand? = null,
        ifLastWrite: Long? = null,
        onWall: List<WallClimb>? = null,
        endsClimb: Boolean = false,
    ): BoardWrite = writeMutex.withLock {
        if (ifLastWrite != null && _boardWrites.value != ifLastWrite) return BoardWrite.NONE
        if (!wallStillShows(onWall)) return BoardWrite.NONE
        if (cleaningState.value.active) return BoardWrite.NONE
        val connectedBrand = _connectedBoardBrand.value
        if (_connectionState.value != ConnectionState.CONNECTED ||
            !boardScopedCommandAllowed(connectedBrand, expectedBrand) ||
            !genericBoardClearAllowed(connectedBrand)
        ) return BoardWrite.NONE

        val before = _boardWrites.value
        val cleared = clearConnectedBoardLocked(
            allowQuantumGlobalClear = false,
            expectedQuantumBoard = null,
            content = WallContent.OTHER_PICTURE.takeIf { endsClimb },
        )
        // Read under the lock: the next writer's count must not pass for this one.
        return BoardWrite(cleared, _boardWrites.value.takeIf { it != before })
    }

    /** Deliberate global Quantum clear. Callers must put this behind an
     * explicit user action that describes its effect on every wall user. The
     * expected physical controller and model are mandatory because this is the
     * protocol's only operation allowed to remove foreign users. */
    suspend fun clearQuantumBoardExplicitly(
        expectedQuantumBoard: BoardLayerBoardIdentity,
    ): Boolean = writeMutex.withLock {
        if (_connectionState.value != ConnectionState.CONNECTED ||
            _connectedBoardBrand.value != BoardBrand.QUANTUM ||
            !quantumBoardWriteFenceMatches(
                currentBoard,
                _connectedQuantumModel.value,
                expectedQuantumBoard,
            )
        ) return false
        return clearConnectedBoardLocked(
            allowQuantumGlobalClear = true,
            expectedQuantumBoard = expectedQuantumBoard,
        )
    }

    private suspend fun clearConnectedBoardLocked(
        allowQuantumGlobalClear: Boolean,
        expectedQuantumBoard: BoardLayerBoardIdentity?,
        content: WallContent? = null,
    ): Boolean {
        shinyWallShown = null
        _connectionState.value = ConnectionState.SENDING
        // Park any pending idle-disconnect so it can't fire mid-send.
        // Re-armed from the finally below once we flip back to CONNECTED.
        disconnectJob?.cancel()
        try {
            if (_connectedBoardBrand.value == BoardBrand.QUANTUM) {
                if (!allowQuantumGlobalClear || expectedQuantumBoard == null) return false
                // TURN_OFF_ALL is reserved for this explicit clear action. The
                // ordinary rack paths use TURN_OFF_USER only. Fresh explicit
                // route-list responses fence both sides of this destructive
                // shared-controller operation; cached fff4 state is never a
                // precondition or confirmation.
                if (!requestQuantumRouteListLocked(expectedQuantumBoard)) return false
                if (!writeQuantumFrames(
                        listOf(QuantumBoardPacketEncoder.turnOffAll()),
                        expectedQuantumBoard,
                    )
                ) {
                    return false
                }
                // TURN_OFF_ALL clears the hold types too (eWalls 2.6.5: turn off all).
                if (quantumMarkedRoute?.board == expectedQuantumBoard) quantumMarkedRoute = null
                if (!requestQuantumRouteListLocked(expectedQuantumBoard)) return false
                return _quantumControllerState.value.players.isEmpty()
            }
            val ticket = cleaning.ticket()
            val chunks = when (_connectedBoardBrand.value) {
                BoardBrand.MOONBOARD -> listOf(MoonBoardFrameEncoder.encodeCleaning(emptySet()))
                BoardBrand.SHINYWALL -> ShinyWallFrameEncoder.clearWrites(negotiatedMtu)
                else -> encoder.encodeClear()
            }
            val success = writeChunks(chunks, content = content)
            if (success) {
                cleaning.projected(ticket, chunks)
                // Nothing is lit any more — an LED animation watching this must
                // stop rather than re-light the last climb, and so must a colour change.
                _litFrame.value = null
                forgetLastSend()
            }
            return success
        } finally {
            if (_connectionState.value == ConnectionState.SENDING) {
                _connectionState.value = ConnectionState.CONNECTED
            }
            // Arm the idle-disconnect timer with the post-send state.
            resetIdleTimer()
        }
    }

    /**
     * Disconnect from the board and release GATT resources.
     *
     * Flow: disconnect() → BLE stack processes → STATE_DISCONNECTED callback →
     *       delay (Android <12) → refresh() → close() → pendingClose completes.
     */
    @SuppressLint("MissingPermission")
    fun disconnect() {
        Log.d(TAG, "disconnect() called (SDK=${Build.VERSION.SDK_INT})")
        val wasQuantum = _connectedBoardBrand.value == BoardBrand.QUANTUM
        linkWatchdogJob?.cancel()
        linkWatchdogJob = null
        connectJob?.cancel()
        connectJob = null
        connectionTimeoutJob?.cancel()
        connectionTimeoutJob = null
        disconnectJob?.cancel()
        disconnectJob = null
        // A repeated disconnect while the previous GATT is already retiring
        // must not cancel its only remaining force-close path.
        val activeGatt = gatt
        when (classifyGattDisconnectRequest(
            activeGattPresent = activeGatt != null,
            retiringGattPresent = userDisconnectGatt != null,
        )) {
            GattDisconnectRequestRole.PRESERVE_RETIRING -> Unit
            GattDisconnectRequestRole.RETIRE_ACTIVE,
            GattDisconnectRequestRole.NO_GATT -> {
                closeSafetyJob?.cancel()
                closeSafetyJob = null
            }
        }
        cancelQuantumGattOperations()
        if (wasQuantum) markQuantumStateStale()

        run {
            val pending = pendingWrite
            pendingWrite = null
            pending?.result?.complete(BluetoothGatt.GATT_FAILURE)
        }

        gatt = null
        if (activeGatt != null) userDisconnectGatt = activeGatt
        writeCharacteristic = null
        writePacingMs = 0L
        currentBoard = null
        cleaning.attach(null)
        _connectedBoardDescriptor.value = null
        _connectionState.value = ConnectionState.DISCONNECTED
        sizeConfirmation = null
        acceptedSetup = null
        _connectedBoardName.value = null
        _connectedBoardBrand.value = null
        // Cleared here rather than only in the disconnect callback: with no GATT
        // object left there is no callback to wait for, and an animation loop must
        // stop seeing a lit board the moment the user pulls the plug.
        wallShows(emptyList())
        _litFrame.value = null
        _connectedQuantumModel.value = null
        serviceDiscoveryGatt = null
        serviceDiscoveryHandledGatt = null
        mtuRequestGatt = null
        negotiatedMtu = DEFAULT_ATT_MTU

        if (activeGatt != null) {
            userDisconnecting = true
            pendingClose = CompletableDeferred()
            // An attempt whose link never came up ends without a callback. Waiting for one held
            // up the next search by the whole safety timeout; a retry closes it at once too.
            val endWillBeReported = runCatching {
                activeGatt.disconnect()
                linkUpGatt === activeGatt
            }.getOrElse { error ->
                Log.w(TAG, "GATT disconnect() threw; force-closing", error)
                false
            }
            if (!endWillBeReported) {
                if (userDisconnectGatt === activeGatt) userDisconnectGatt = null
                closeGatt(activeGatt)
                userDisconnecting = false
                return
            }
            Log.d(TAG, "GATT disconnect() called, waiting for callback")

            // Safety timeout: if STATE_DISCONNECTED callback doesn't fire,
            // force-close the GATT to prevent leaked client slots.
            closeSafetyJob = scope.launch {
                delay(CLOSE_SAFETY_TIMEOUT_MS)
                if (userDisconnectGatt === activeGatt) userDisconnectGatt = null
                if (!isGattClosed(activeGatt)) {
                    Log.w(TAG, "STATE_DISCONNECTED callback didn't fire, force-closing GATT")
                    // Clear the retiring identity before closeGatt completes
                    // pendingClose and allows a new connection to begin. A late
                    // callback from this object is stale and cannot cancel a
                    // later connection's safety job.
                    closeGatt(activeGatt)
                }
                userDisconnecting = false
            }
        }
    }

    fun isConnected(): Boolean = _connectionState.value == ConnectionState.CONNECTED

    private fun markQuantumStateStale() {
        val current = _quantumControllerState.value
        _quantumControllerState.value = current.copy(
            authoritative = false,
            syncStatus = if (current.lastAuthoritativeAtElapsedMs == null) {
                QuantumControllerSyncStatus.UNSYNCED
            } else {
                QuantumControllerSyncStatus.STALE
            },
        )
    }

    /**
     * Suspends until any pending GATT close operation completes, with a safety timeout.
     *
     * Android suppresses connectable scan results for devices whose GATT handle is still
     * open (pending close). Callers that need to scan for a recently-disconnected board
     * should await this before starting a BLE scan.
     *
     * On Android 9, if the STATE_DISCONNECTED callback is never delivered (e.g. because
     * R8 obfuscated the callback class), the safety timeout in disconnect() should fire
     * after 5s. We add an additional safety timeout here to prevent hanging forever.
     */
    suspend fun awaitGattClosed() {
        val deferred = pendingClose ?: return
        val result = withTimeoutOrNull(CLOSE_SAFETY_TIMEOUT_MS + 2000) { deferred.await() }
        if (result == null) {
            Log.w(TAG, "awaitGattClosed timed out — forcing pendingClose completion")
            deferred.complete(Unit)
        }
    }
}
