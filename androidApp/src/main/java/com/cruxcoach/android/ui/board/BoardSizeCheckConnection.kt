package com.cruxcoach.android.ui.board

import android.os.SystemClock
import com.cruxcoach.android.ble.ActiveBoardSelection
import com.cruxcoach.android.ble.BoardBleConnection
import com.cruxcoach.android.ble.BoardConnectionOwner
import com.cruxcoach.android.ble.BoardWrite
import com.cruxcoach.android.ble.ConnectionState
import com.cruxcoach.android.ble.DiscoveredBoard
import com.cruxcoach.android.ble.SentPicture
import com.cruxcoach.domain.board.BoardBrand
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The board-size check's use of the board link.
 *
 * While the sheet is open the link stays up ([hold]): the user walks to the board and back, and
 * an idle disconnect in between would leave the marked holds lit with no way to clear them. An
 * Aurora controller keeps its last frame after the link drops, so [clear] reconnects once to each
 * board the check lit when the link is gone, and disconnects again afterwards. The climb that was
 * lit before the check comes back. A board that was
 * sent something else since is left alone: it shows someone else's frame now. So is a board whose
 * link has been gone for longer than [goneLimitMs]: another phone may have used it meanwhile.
 */
internal class BoardSizeCheckConnection(
    private val connection: BoardBleConnection,
    private val reconnectTimeoutMs: Long = RECONNECT_TIMEOUT_MS,
    private val goneLimitMs: Long = GONE_LIMIT_MS,
    private val now: () -> Long = SystemClock::elapsedRealtime,
    /** An LED effect the user keeps running in other apps needs the link in the background. */
    private val effectKeepsBoard: () -> Boolean = { false },
) {
    /**
     * A board the check's points went to, the [BoardBleConnection.boardWrites] count of the
     * check's last write to it, since when its link is gone, and the climb the points replaced.
     */
    private class Lit(val board: DiscoveredBoard, var write: Long, val before: SentPicture?, var goneAt: Long? = null)

    /** The climb that was put back on [address] by the write [write]: a light right after it replaces it again. */
    private class PutBack(val address: String, val write: Long, val picture: SentPicture, val at: Long)

    private var putBack: PutBack? = null

    /** The size the user confirmed on the board and its LEDs, for the climb that is put back. */
    private var confirmedSize: Pair<Int, Map<Int, Int>>? = null

    /** Boards that may still show the check's points, by address, until they are cleared or sent over. */
    private val litBoards = linkedMapOf<String, Lit>()

    /** [BoardBleConnection.boardWrites] count of the check's last write to any board: its points or a clear. */
    private var ownWrite: Long? = null

    /** The board [pause] disconnected, to connect again on [resume] or the user's tap ([connectPaused]). */
    private var pausedBoard: DiscoveredBoard? = null

    /** When [pause] let the board go; null once the check lit it again. */
    private var awaySince: Long? = null

    fun hold() = connection.acquireKeepAlive(BoardConnectionOwner.SIZE_CHECK)

    fun release() {
        pausedBoard = null
        awaySince = null
        connection.releaseKeepAlive(BoardConnectionOwner.SIZE_CHECK)
    }

    /**
     * The user confirmed [selection] on the connected board. Saving it keeps the link also after
     * the check has closed, as the board picker does ([com.cruxcoach.android.ble.BoardSwitchLinkPolicy]).
     */
    fun confirmed(selection: ActiveBoardSelection, placementToLed: Map<Int, Int>) {
        connection.noteSizeConfirmed(selection)
        if (placementToLed.isNotEmpty()) confirmedSize = selection.productSizeId to placementToLed
    }

    /** The connected board of [brand]; not another phone's relay, which is not remembered. */
    fun board(brand: BoardBrand): DiscoveredBoard? =
        connection.connectedBoardDescriptor.value?.takeIf { it.boardBrand == brand && !it.isCruxRelay }

    /**
     * The app went to the background: the link is let go, and the check's board is disconnected
     * so another phone can connect to it. It stays connected when a session, the relay or an LED
     * effect running in other apps needs it, and when it is not a board of [brand]: the check did
     * not connect it. [resume] connects again.
     */
    fun pause(brand: BoardBrand) {
        // A board let go on an earlier trip and not lit since stays let go, from then on.
        connection.releaseKeepAlive(BoardConnectionOwner.SIZE_CHECK)
        if (connection.hasOtherKeepAliveOwners(BoardConnectionOwner.SIZE_CHECK) || effectKeepsBoard()) return
        if (connection.connectionState.value == ConnectionState.DISCONNECTED) return
        if (connection.connectedBoardBrand.value != brand) return
        val board = connection.connectedBoardDescriptor.value ?: return
        pausedBoard = board
        awaySince = awaySince ?: now()
        connection.disconnect()
    }

    /**
     * Back in the app: holds the link again and connects to the board [pause] let go, but only
     * within [goneLimitMs]: a phone left locked on the mat must not take the board the moment it
     * is free, nor try after the user has left. Later the board waits for the user's tap
     * ([connectPaused]); returns false then.
     */
    fun resume(): Boolean {
        hold()
        val board = pausedBoard ?: return true
        // Connected meanwhile (a session, the relay): that link stays.
        if (connection.connectionState.value != ConnectionState.DISCONNECTED) {
            pausedBoard = null
            return true
        }
        if (!mayRelight()) return false
        pausedBoard = null
        connection.connect(board)
        return true
    }

    /** The user asked to light the board [pause] let go: connects to it. False when there is none to connect. */
    fun connectPaused(): Boolean {
        val board = pausedBoard ?: return false
        if (connection.connectionState.value != ConnectionState.DISCONNECTED) return false
        connection.connect(board)
        return true
    }

    /**
     * Whether the board still shows what the check left on it, as far as the check can know: not
     * once [pause] let it go for longer than [goneLimitMs], as another phone may have used it, and
     * our write count cannot see that. Asked when the check would light again on its own.
     */
    fun mayRelight(): Boolean = awaySince.let { it == null || now() - it <= goneLimitMs }

    /** Connected to a board of [brand] and free to send. */
    fun ready(brand: BoardBrand): Boolean =
        connection.connectionState.value == ConnectionState.CONNECTED && connection.connectedBoardBrand.value == brand

    suspend fun light(brand: BoardBrand, leds: List<Pair<Int, Int>>): Boolean {
        noteWrites()
        val board = connection.connectedBoardDescriptor.value
        val before = board?.address?.let { litBoards[it]?.before ?: stillPutBack(it) }
        val sent = connection.sendRawFrame(leds, expectedBrand = brand)
        // A send that failed half way may have left part of its frame: that is the check's to clear too.
        sent.write?.let { write ->
            // Lit again: what the board shows is the check's own now.
            pausedBoard = null
            awaySince = null
            ownWrite = write
            putBack = null
            board?.let { litBoards[it.address] = Lit(it, write, sent.replaced ?: before) }
        }
        return sent.done
    }

    /** The climb the check put back on [address], as long as nobody can have changed it since. */
    private fun stillPutBack(address: String): SentPicture? = putBack?.takeIf {
        it.address == address && it.write == connection.boardWrites.value && now() - it.at <= goneLimitMs
    }?.picture

    /** Nothing was written to any board since the check's last write. */
    fun showsCheckFrame(): Boolean = ownWrite != null && ownWrite == connection.boardWrites.value

    /** Something was written to a board after the check's last write; false before the check wrote anything. */
    fun sentOverSince(): Boolean = ownWrite.let { it != null && it != connection.boardWrites.value }

    /**
     * Accounts for the writes since the last call; call it on every [BoardBleConnection.boardWrites]
     * change. A write to a lit board while it is connected was another sender's frame (a session,
     * the relay, a climb): the check's points are gone from it, and clearing it would wipe that
     * frame. A write while another board is connected leaves the lit board as it was.
     */
    fun noteWrites() {
        val count = connection.boardWrites.value
        val connected = connection.connectedBoardDescriptor.value?.address
        for (lit in litBoards.values.toList()) {
            if (lit.write == count) continue
            if (lit.board.address == connected) litBoards.remove(connected) else lit.write = count
        }
    }

    /**
     * Accounts for the link; call it on every [BoardBleConnection.connectionState] change. Our
     * write count cannot see other phones: once a lit board's link has been gone for longer than
     * [goneLimitMs], another climber may have connected, sent a climb and left, so the board is
     * no longer the check's to clear, also when it comes back.
     */
    fun noteLink() {
        val time = now()
        val connected = connection.connectedBoardDescriptor.value?.address?.takeIf {
            connection.connectionState.value.let { it == ConnectionState.CONNECTED || it == ConnectionState.SENDING }
        }
        for (lit in litBoards.values.toList()) {
            val goneAt = lit.goneAt
            when {
                goneAt != null && time - goneAt > goneLimitMs -> litBoards.remove(lit.board.address)
                lit.board.address == connected -> lit.goneAt = null
                goneAt == null -> lit.goneAt = time
            }
        }
    }

    /**
     * Takes the check's frames off the boards they were sent to and nothing was sent to since,
     * once each: a board whose clear failed is not tried again by a later close. The climb that
     * was lit before comes back, with the LEDs of the size the user confirmed. Another board
     * connected meanwhile is left alone: clearing it would wipe what that board shows, and leaving
     * it to reach an earlier board would drop a link the user made. Returns whether nothing is
     * left to clear.
     */
    suspend fun clear(brand: BoardBrand): Boolean {
        noteWrites()
        noteLink()
        connection.connectedBoardDescriptor.value?.let { connected ->
            val lit = litBoards[connected.address] ?: return@let
            clearConnected(lit, brand)?.let { settle(lit, it) }
        }
        for (lit in litBoards.values.toList()) {
            if (connection.connectionState.value != ConnectionState.DISCONNECTED) break
            // The clear of the board before was a write too, made while this one was away, and
            // it may have taken this one past the limit.
            noteWrites()
            noteLink()
            if (lit.board.address !in litBoards) continue
            settle(lit, clearAfterReconnect(lit, brand))
        }
        return litBoards.isEmpty()
    }

    /** A clear is the check's write too, also one that failed half way: a frame after it is someone else's. */
    private fun settle(lit: Lit, cleared: BoardWrite) {
        cleared.write?.let { write ->
            ownWrite = write
            if (cleared.done && lit.before != null) putBack = PutBack(lit.board.address, write, lit.before, now())
        }
        litBoards.remove(lit.board.address)
    }

    /**
     * Only if nothing went to the board since, checked under the write lock: a session or the
     * relay may send the moment the link is up.
     */
    private suspend fun endOn(lit: Lit, brand: BoardBrand): BoardWrite {
        lit.before?.let { picture ->
            val size = confirmedSize
            val shown = connection.showAgain(
                if (size == null) picture else picture.onSize(size.first, size.second),
                size?.second ?: picture.placementToLed,
                ifLastWrite = lit.write,
                expectedBrand = brand,
            )
            if (shown.write != null) return shown
        }
        return connection.clearBoardWrite(expectedBrand = brand, ifLastWrite = lit.write, endsClimb = true)
    }

    /**
     * The link is up or on its way to the board: a connect the user started is waited for, not
     * undone. Null when no clear was tried: the link is still on its way, or gone again, so the
     * reconnect may try.
     */
    private suspend fun clearConnected(lit: Lit, brand: BoardBrand): BoardWrite? {
        if (connection.connectionState.value == ConnectionState.CONNECTING) {
            val state = withTimeoutOrNull(reconnectTimeoutMs) {
                connection.connectionState.first { it != ConnectionState.CONNECTING }
            }
            if (state != ConnectionState.CONNECTED || connection.connectedBoardDescriptor.value?.address != lit.board.address) {
                return null
            }
        }
        if (!stillLit(lit)) return null
        return endOn(lit, brand)
    }

    /** Still the check's to clear at the moment of the clear: waiting for the link counts against the limit. */
    private fun stillLit(lit: Lit): Boolean {
        noteLink()
        return litBoards[lit.board.address] === lit
    }

    private suspend fun clearAfterReconnect(lit: Lit, brand: BoardBrand): BoardWrite {
        // One quiet attempt: the user has closed the sheet and is not waiting for it.
        connection.connect(lit.board, maxAttempts = 1)
        val state = withTimeoutOrNull(reconnectTimeoutMs) {
            connection.connectionState.first { it != ConnectionState.CONNECTING }
        }
        if (state != ConnectionState.CONNECTED || connection.connectedBoardDescriptor.value?.address != lit.board.address) {
            // Still trying: stop, the user did not ask for a connection.
            if (state == null) connection.disconnect()
            return BoardWrite.NONE
        }
        val cleared = if (stillLit(lit)) endOn(lit, brand) else BoardWrite.NONE
        // Back to how the user left it: disconnected, unless a session or the relay wants the board now.
        if (!connection.hasOtherKeepAliveOwners(BoardConnectionOwner.SIZE_CHECK)) connection.disconnect()
        return cleared
    }

    /** The climbs name the size and the LEDs they are lit with: the next one beside them is compared with those. */
    private fun SentPicture.onSize(sizeId: Int, placementToLed: Map<Int, Int>) = SentPicture(
        holds, placementToLed, roleColors, holdColors, climbUuid,
        shows.map { climb ->
            climb.copy(
                productSizeId = sizeId.toLong(),
                leds = climb.holds.mapNotNullTo(mutableSetOf()) { placementToLed[it.placementId] },
            )
        },
    )

    companion object {
        /** One connect attempt takes about 10 s; this leaves room for service discovery. */
        const val RECONNECT_TIMEOUT_MS = 15_000L

        /** How long after the link went a board is still taken to show the check's points. */
        const val GONE_LIMIT_MS = 30_000L
    }
}
