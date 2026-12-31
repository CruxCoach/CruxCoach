package com.cruxcoach.android.ble

import com.cruxcoach.domain.board.BoardBrand
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A gym with several Kilter boards: the list showed one of them several times with the same serial. */
class SeenBoardsTest {
    private var now = 0L
    private val seen = SeenBoards { now }

    private fun kilter(serial: String, address: String, rssi: Int = -60) =
        DiscoveredBoard("Kilter Board", serial, 3, address, rssi, BoardBrand.KILTER)

    @Test
    fun `one serial under several addresses is one entry`() {
        seen.add(kilter("75778", "AA:01"))
        seen.add(kilter("751594", "BB:01"))
        now = 60_000
        seen.add(kilter("75778", "AA:02"))
        now = 120_000
        val list = seen.add(kilter("75778", "AA:03"))
        // In place: a row must not jump away under the finger.
        assertEquals(listOf("75778" to "AA:03", "751594" to "BB:01"), list.map { it.serial to it.address })
        assertEquals(list.size, list.map { it.listKey }.toSet().size)
    }

    @Test
    fun `an address that still answers stays, a silent one is replaced`() {
        seen.add(kilter("75778", "AA:01"))
        for (step in 1..20) {
            now += 200
            seen.add(kilter("75778", "AA:02"))
            now += 200
            assertEquals(listOf("AA:01"), seen.add(kilter("75778", "AA:01")).map { it.address })
        }
        // The old one falls silent: only the new one can be connected to.
        now += SeenBoards.ADDRESS_KEPT_MS - 1
        assertEquals(listOf("AA:01"), seen.add(kilter("75778", "AA:02")).map { it.address })
        now += 1
        assertEquals(listOf("AA:02"), seen.add(kilter("75778", "AA:02")).map { it.address })
    }

    @Test
    fun `boards that are not proven to be one stay apart`() {
        seen.add(kilter("75778", "AA:01"))
        seen.add(kilter("751594", "AA:02"))
        // Without a serial the address is all there is.
        seen.add(kilter("", "CC:01"))
        seen.add(kilter("", "CC:02"))
        seen.add(DiscoveredBoard("Tension Board", "75778", 3, "DD:01", -60, BoardBrand.TENSION))
        // Another phone sharing the board is a second way to it.
        val list = seen.add(kilter("75778", "EE:01").copy(isCruxRelay = true))
        assertEquals(6, list.size)
        assertEquals(6, list.map { it.listKey }.toSet().size)
    }

    @Test
    fun `an address that reports something else is not listed twice`() {
        seen.add(kilter("", "AA:01"))
        assertEquals(listOf("75778"), seen.add(kilter("75778", "aa:01")).map { it.serial })
        val moon = DiscoveredBoard("MoonBoard A", "", 0, "AA:01", -60, BoardBrand.MOONBOARD)
        assertEquals(listOf(BoardBrand.MOONBOARD), seen.add(moon).map { it.boardBrand })
    }

    @Test
    fun `one outlier does not move the signal, walking closer does`() {
        seen.add(kilter("75778", "AA:01", rssi = -58))
        assertTrue(seen.add(kilter("75778", "AA:01", rssi = -66)).single().rssi >= -60)
        repeat(20) { seen.add(kilter("75778", "AA:01", rssi = -80)) }
        assertTrue(seen.add(kilter("75778", "AA:01", rssi = -80)).single().rssi < -75)
        repeat(20) { seen.add(kilter("75778", "AA:01", rssi = -50)) }
        assertTrue(seen.add(kilter("75778", "AA:01", rssi = -50)).single().rssi >= -60)
    }

    @Test
    fun `a new search starts empty`() {
        seen.add(kilter("75778", "AA:01"))
        seen.clear()
        assertEquals(listOf("751594"), seen.add(kilter("751594", "BB:01")).map { it.serial })
    }
}
