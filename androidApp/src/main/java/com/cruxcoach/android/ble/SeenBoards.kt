package com.cruxcoach.android.ble

import kotlin.math.roundToInt

/** One physical board in a list: by its serial, else by its address. Another phone's relay is an entry of its own. */
val DiscoveredBoard.listKey: String
    get() = PhysicalBoardIdentity.resolve(this).value + if (isCruxRelay) " relay" else ""

/**
 * What a search has seen, one entry per physical board, in the order they showed up.
 *
 * A controller can change its Bluetooth address or answer from two of them. Listed by address, one
 * board of a gym stood in the list several times with the same serial.
 */
internal class SeenBoards(private val now: () -> Long) {
    private class Entry(val board: DiscoveredBoard, val seenAt: Long)

    private val entries = LinkedHashMap<String, Entry>()

    @Synchronized
    fun add(board: DiscoveredBoard): List<DiscoveredBoard> {
        val key = board.listKey
        // One address is one radio: under a new name or serial it replaces what it was listed as.
        entries.entries.removeAll { (other, entry) -> other != key && entry.board.address.equals(board.address, ignoreCase = true) }
        val known = entries[key]
        val sameAddress = known?.board?.address.equals(board.address, ignoreCase = true)
        val time = now()
        // Two live addresses would take turns with every advertisement. The first one stays while it
        // answers; once it is silent, only the new one can still be connected to.
        if (known == null || sameAddress || time - known.seenAt >= ADDRESS_KEPT_MS) {
            val rssi = if (known != null && sameAddress) steadied(known.board.rssi, board.rssi) else board.rssi
            entries[key] = Entry(board.copy(rssi = rssi), time)
        }
        return entries.values.map { it.board }
    }

    @Synchronized
    fun clear() = entries.clear()

    /** Single readings jump by 10 dB while nobody moves, and the bars would jump with them. */
    private fun steadied(before: Int, reading: Int): Int = ((before * 3 + reading) / 4.0).roundToInt()

    companion object {
        const val ADDRESS_KEPT_MS = 3_000L
    }
}
