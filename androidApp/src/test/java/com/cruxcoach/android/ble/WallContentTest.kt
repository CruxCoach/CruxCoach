package com.cruxcoach.android.ble

import android.app.Application
import com.cruxcoach.android.ui.board.BoardSizeCheckConnection
import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.domain.board.BoardHold
import com.cruxcoach.domain.board.BoardPacketEncoder
import com.cruxcoach.domain.board.WallClimbColor
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What the app may say is on the board, on a real connection with acknowledged fake GATT writes:
 * a climb, a guest's climb, or something that is none, and the climb coming back after the size
 * check and hold cleaning. No radio or controller is claimed.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
class WallContentTest {

    private val ledMap = mapOf(1 to 5, 2 to 8)
    private val holds = listOf(BoardHold(1, 12), BoardHold(2, 14))
    private val colors = mapOf(12 to 0x1C, 14 to 0xE3)
    private val climb = WallClimb(
        uuid = "climb", name = "climb", angle = 40, difficultyAverage = 16.0, brand = BoardBrand.KILTER, layoutId = 1,
        productSizeId = 10, holds = holds, frames = "p1r12p2r14", color = WallClimbColor.CYAN, leds = setOf(5, 8),
    )
    private val climbBytes = bytes(5 to 0x1C, 8 to 0xE3)
    private val checkPoints = listOf(20 to 0xFF, 30 to 0xFF)

    private fun bytes(vararg leds: Pair<Int, Int>) =
        BoardPacketEncoder(3).encodeClimb(leds.toList()).flatMap { it.toList() }.toByteArray()

    private suspend fun FakeBoardLink.lightClimb() {
        assertTrue(connection.sendClimb(holds, ledMap, colors, climbUuid = "climb", shows = listOf(climb)))
        writes.clear()
    }

    private val FakeBoardLink.content get() = connection.wallContent.value

    @Test fun `only a picture, a game, the editor or an LED show is no climb`() = runTest {
        val writers: List<Triple<String, WallContent, suspend BoardBleConnection.() -> Boolean>> = listOf(
            Triple("another climb", WallContent.CLIMB) { sendClimb(holds, ledMap, colors) },
            Triple("relay guest", WallContent.GUEST_CLIMB) { sendRawChunks(BoardPacketEncoder(3).encodeClimb(listOf(9 to 0x1C))) },
            Triple("PaintBox or LED show", WallContent.OTHER_PICTURE) { sendRawLeds(listOf(9 to 0x1C), BoardBrand.KILTER) },
            Triple("editor or game", WallContent.OTHER_PICTURE) { sendClimb(holds, ledMap, colors, content = WallContent.OTHER_PICTURE) },
            // Whoever turns a climb off says so itself.
            Triple("clear", WallContent.CLIMB) { clearBoard() },
        )
        writers.forEach { (name, content, write) ->
            val link = FakeBoardLink()
            link.lightClimb()
            assertTrue(name, link.connection.write())
            assertEquals(name, content, link.content)
        }
    }

    @Test fun `after a picture a colour change does not bring the climb back`() = runTest {
        val link = FakeBoardLink()
        link.lightClimb()
        assertTrue(link.connection.sendRawLeds(listOf(9 to 0x1C), BoardBrand.KILTER))
        link.writes.clear()
        assertFalse(link.connection.resendWithColors(mapOf(12 to 0x03)))
        assertEquals(0, link.writes.size)
    }

    @Test fun `closing the size check lights the climb again`() = runTest {
        val link = FakeBoardLink()
        link.lightClimb()
        val check = BoardSizeCheckConnection(link.connection, now = { 0L })
        assertTrue(check.light(BoardBrand.KILTER, checkPoints))
        // "No", and the next size lights its own points.
        assertTrue(check.light(BoardBrand.KILTER, listOf(21 to 0xFF)))
        assertEquals(emptyList<String>(), link.lit)
        link.writes.clear()

        assertTrue(check.clear(BoardBrand.KILTER))
        assertArrayEquals(climbBytes, link.bytes())
        assertEquals(listOf("climb"), link.lit)
        assertEquals(WallContent.CLIMB, link.content)
    }

    @Test fun `on a confirmed other size the climb comes back on that size's LEDs`() = runTest {
        val link = FakeBoardLink()
        link.lightClimb()
        val check = BoardSizeCheckConnection(link.connection, now = { 0L })
        assertTrue(check.light(BoardBrand.KILTER, checkPoints))
        check.confirmed(ActiveBoardSelection(BoardBrand.KILTER, 1, 7), mapOf(1 to 41, 2 to 42))
        link.writes.clear()

        assertTrue(check.clear(BoardBrand.KILTER))
        assertArrayEquals(bytes(41 to 0x1C, 42 to 0xE3), link.bytes())
        val lit = link.connection.wallClimbs.value.single()
        assertEquals(7L, lit.productSizeId)
        assertEquals(setOf(41, 42), lit.leds)
    }

    @Test fun `the climb comes back again after a second look at the check`() = runTest {
        val link = FakeBoardLink()
        link.lightClimb()
        val check = BoardSizeCheckConnection(link.connection, now = { 0L })
        repeat(2) {
            assertTrue(check.light(BoardBrand.KILTER, checkPoints))
            link.writes.clear()
            assertTrue(check.clear(BoardBrand.KILTER))
            assertArrayEquals(climbBytes, link.bytes())
        }
    }

    @Test fun `without a known climb the check leaves the board dark and says so`() = runTest {
        val link = FakeBoardLink()
        assertTrue(link.connection.sendRawChunks(BoardPacketEncoder(3).encodeClimb(listOf(9 to 0x1C))))
        val check = BoardSizeCheckConnection(link.connection, now = { 0L })
        assertTrue(check.light(BoardBrand.KILTER, checkPoints))
        assertEquals("during the check nothing is decided", WallContent.GUEST_CLIMB, link.content)
        link.writes.clear()
        assertTrue(check.clear(BoardBrand.KILTER))
        assertArrayEquals(BoardPacketEncoder(3).encodeClear().flatMap { it.toList() }.toByteArray(), link.bytes())
        assertEquals(WallContent.OTHER_PICTURE, link.content)
    }

    @Test fun `a climb sent during the check stays`() = runTest {
        val link = FakeBoardLink()
        link.lightClimb()
        val check = BoardSizeCheckConnection(link.connection, now = { 0L })
        assertTrue(check.light(BoardBrand.KILTER, checkPoints))
        val other = climb.copy(uuid = "other")
        assertTrue(link.connection.sendClimb(holds.take(1), ledMap, colors, climbUuid = "other", shows = listOf(other)))
        link.writes.clear()
        check.clear(BoardBrand.KILTER)
        assertEquals(0, link.writes.size)
        assertEquals(listOf("other"), link.lit)
    }

    @Test fun `after hold cleaning the climb counts as lit again`() = runTest {
        val link = FakeBoardLink()
        link.lightClimb()
        link.logToday(5, 8)
        assertTrue(link.connection.startCleaning(link.board.address))
        assertEquals(emptyList<String>(), link.lit)
        link.writes.clear()
        assertTrue(link.connection.finishCleaning(link.board.address, markCleaned = false))
        assertArrayEquals(climbBytes, link.bytes())
        assertEquals(listOf("climb"), link.lit)
    }

    @Test fun `hold cleaning over a guest's climb ends dark, and nothing is said to be lit`() = runTest {
        val link = FakeBoardLink()
        assertTrue(link.connection.sendRawChunks(BoardPacketEncoder(3).encodeClimb(listOf(9 to 0x1C))))
        link.logToday(5, 8)
        assertTrue(link.connection.startCleaning(link.board.address))
        assertTrue(link.connection.finishCleaning(link.board.address, markCleaned = false))
        assertEquals(emptyList<String>(), link.lit)
        assertEquals(WallContent.OTHER_PICTURE, link.content)
    }

    private fun FakeBoardLink.logToday(vararg positions: Int) = connection.updateCleaningLog(
        connection.cleaningTicket(),
        LocalDate.now().toString(),
        listOf(LoggedHolds(LocalDateTime.now().minusMinutes(1), positions.toSet())),
    )
}
