package com.cruxcoach.android.ble

import android.app.Application
import android.bluetooth.BluetoothGatt
import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.domain.board.BoardHold
import com.cruxcoach.domain.board.BoardPacketEncoder
import com.cruxcoach.domain.board.MoonBoardVariant
import com.cruxcoach.domain.board.WallClimbColor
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
 * Which climbs count as lit, on a real connection with acknowledged fake GATT
 * writes: only what this phone sent in full and nobody has replaced since. No
 * radio or controller is claimed.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
class WallClimbConnectionTest {

    private fun climb(
        uuid: String,
        color: WallClimbColor,
        holds: List<BoardHold> = emptyList(),
        frames: String = "",
        brand: BoardBrand = BoardBrand.KILTER,
    ) = WallClimb(
        uuid = uuid, name = uuid, angle = 40, difficultyAverage = 16.0, brand = brand, layoutId = 1,
        productSizeId = 10, holds = holds, frames = frames, color = color, leds = emptySet(),
    )

    private val ledMap = mapOf(1 to 5, 2 to 8, 3 to 11, 4 to 14)
    private val holdsA = listOf(BoardHold(1, 12), BoardHold(2, 14))
    private val holdsB = listOf(BoardHold(3, 12), BoardHold(4, 14))
    private val a = climb("a", WallClimbColor.CYAN, holdsA)
    private val b = climb("b", WallClimbColor.MAGENTA, holdsB)
    private val pairColors = mapOf(1 to 0x1F, 2 to 0x1F, 3 to 0xE3, 4 to 0xE3)
    private val pairBytes = BoardPacketEncoder(3)
        .encodeClimb(listOf(5 to 0x1F, 8 to 0x1F, 11 to 0xE3, 14 to 0xE3))
        .flatMap { it.toList() }.toByteArray()

    private suspend fun FakeBoardLink.lightPair() {
        assertTrue(connection.sendClimb(holdsA, ledMap, shows = listOf(a)))
        assertTrue(
            connection.sendClimb(
                holdsA + holdsB, ledMap, shows = listOf(a, b), onWall = listOf(a), holdColors = pairColors,
            ),
        )
        assertEquals(listOf("a", "b"), lit)
    }

    @Test fun `two climbs go out in one picture, each in its colour`() = runTest {
        val link = FakeBoardLink()
        assertTrue(link.connection.sendClimb(holdsA, ledMap, shows = listOf(a)))
        assertEquals(listOf("a"), link.lit)
        link.writes.clear()
        assertTrue(
            link.connection.sendClimb(
                holdsA + holdsB, ledMap, shows = listOf(a, b), onWall = listOf(a), holdColors = pairColors,
            ),
        )
        assertArrayEquals(pairBytes, link.bytes())
        assertEquals(listOf("a", "b"), link.lit)
    }

    @Test fun `every other writer ends it`() = runTest {
        val packet = BoardPacketEncoder(3).encodeClimb(listOf(9 to 0x1c))
        val writers: List<Pair<String, suspend BoardBleConnection.() -> Boolean>> = listOf(
            "relay guest" to { sendRawChunks(packet) },
            "relay guest turns off" to { sendRawChunks(BoardPacketEncoder(3).encodeClear()) },
            "picture, game or animation" to { sendRawLeds(listOf(9 to 0x1c), BoardBrand.KILTER) },
            "holds that name no climb (editor, game)" to { sendClimb(listOf(BoardHold(1, 12)), ledMap) },
            "clear" to { clearBoard() },
        )
        writers.forEach { (name, write) ->
            val link = FakeBoardLink()
            link.lightPair()
            assertTrue(name, link.connection.write())
            assertEquals(name, emptyList<String>(), link.lit)
        }
    }

    @Test fun `after a failed write nothing counts as lit`() = runTest {
        val writers: List<Pair<String, suspend BoardBleConnection.() -> Boolean>> = listOf(
            "third climb" to { sendClimb(holdsA, ledMap, shows = listOf(a)) },
            "relay guest" to { sendRawChunks(BoardPacketEncoder(3).encodeClimb(listOf(9 to 0x1c))) },
            "clear" to { clearBoard() },
        )
        writers.forEach { (name, write) ->
            val link = FakeBoardLink()
            link.lightPair()
            link.status = BluetoothGatt.GATT_FAILURE
            assertFalse(name, link.connection.write())
            assertEquals(name, emptyList<String>(), link.lit)
        }
    }

    @Test fun `an effect frame keeps the climbs`() = runTest {
        val link = FakeBoardLink()
        link.lightPair()
        val frame = requireNotNull(link.connection.litFrame.value)
        assertEquals(
            FrameSendResult.SENT,
            link.connection.sendAnimationLeds(frame, listOf(5 to 0x01), BoardBrand.KILTER),
        )
        assertEquals(listOf("a", "b"), link.lit)
        link.writes.clear()
        link.connection.restoreStaticBeforeIdleRelease()
        assertArrayEquals("both climbs come back in their colours", pairBytes, link.bytes())
        assertEquals(listOf("a", "b"), link.lit)
    }

    @Test fun `a send built on an older wall is not sent`() = runTest {
        val link = FakeBoardLink()
        link.lightPair()
        assertTrue(link.connection.sendRawChunks(BoardPacketEncoder(3).encodeClimb(listOf(9 to 0x1c))))
        link.writes.clear()
        // Turning b off would light a again, over the guest's climb.
        assertFalse(link.connection.sendClimb(holdsA, ledMap, shows = listOf(a), onWall = listOf(a, b)))
        assertFalse(link.connection.clearBoardWrite(onWall = listOf(a, b)).done)
        assertTrue("the guest's climb stays", link.writes.isEmpty())
        assertEquals(emptyList<String>(), link.lit)
    }

    @Test fun `new colours in the settings leave several climbs as they are`() = runTest {
        val link = FakeBoardLink()
        link.lightPair()
        link.writes.clear()
        assertFalse(link.connection.resendWithColors(mapOf(12 to 0xE0, 14 to 0xFF)))
        assertTrue("they have colours of their own", link.writes.isEmpty())
        assertEquals(listOf("a", "b"), link.lit)
    }

    @Test fun `new colours in the settings light a single climb again as before`() = runTest {
        val link = FakeBoardLink()
        assertTrue(link.connection.sendClimb(holdsA, ledMap, shows = listOf(a)))
        link.writes.clear()
        assertTrue(link.connection.resendWithColors(mapOf(12 to 0xE0, 14 to 0xFF)))
        assertArrayEquals(
            BoardPacketEncoder(3).encodeClimb(listOf(5 to 0xE0, 8 to 0xFF)).flatMap { it.toList() }.toByteArray(),
            link.bytes(),
        )
        assertEquals(listOf("a"), link.lit)
        // Also after a write that failed: the next colour tries again, as it always did.
        link.status = BluetoothGatt.GATT_FAILURE
        assertFalse(link.connection.resendWithColors(mapOf(12 to 0xE0)))
        assertEquals(emptyList<String>(), link.lit)
        link.status = BluetoothGatt.GATT_SUCCESS
        assertTrue(link.connection.resendWithColors(mapOf(12 to 0xE0)))
        assertEquals(listOf("a"), link.lit)
    }

    @Test fun `one of several off leaves its place to the next climb`() = runTest {
        val link = FakeBoardLink()
        link.lightPair()
        assertFalse(link.connection.wallChoice.value.plus)
        assertTrue(link.connection.sendClimb(holdsA, ledMap, shows = listOf(a), onWall = listOf(a, b)))
        assertEquals(WallChoice(plus = true), link.connection.wallChoice.value)
        // The climber can still take the plus away, and the next climb replaces this one.
        link.connection.chooseOnWall(WallChoice())
        assertTrue(link.connection.sendClimb(holdsA, ledMap, shows = listOf(b)))
        assertFalse(link.connection.wallChoice.value.plus)
    }

    @Test fun `the list of all climbs stays when one goes off, a dark wall ends it`() = runTest {
        val link = FakeBoardLink()
        link.lightPair()
        link.connection.chooseOnWall(WallChoice(replaces = "b", fitsOnly = false))
        assertTrue(link.connection.sendClimb(holdsA, ledMap, shows = listOf(a), onWall = listOf(a, b)))
        assertEquals(WallChoice(plus = true, fitsOnly = false), link.connection.wallChoice.value)
        link.connection.clearBoardWrite()
        assertEquals(WallChoice(), link.connection.wallChoice.value)
    }

    @Test fun `another angle holds for every lit climb, the last pick wins`() = runTest {
        val link = FakeBoardLink()
        link.lightPair()
        link.connection.relabelWallClimbs(45, mapOf("a" to 17.0, "b" to 18.0))
        link.connection.relabelWallClimbs(50, mapOf("a" to 19.0, "b" to null))
        assertEquals(listOf(50, 50), link.connection.wallClimbs.value.map { it.angle })
        assertEquals(listOf(19.0, null), link.connection.wallClimbs.value.map { it.difficultyAverage })
        link.connection.relabelWallClimbs(20, mapOf("a" to 10.0))
        assertEquals("b was lit meanwhile", listOf(50, 50), link.connection.wallClimbs.value.map { it.angle })
    }

    @Test fun `new colours in the settings do not bring a climb back`() = runTest {
        val guest = FakeBoardLink()
        guest.lightPair()
        assertTrue(guest.connection.sendRawChunks(BoardPacketEncoder(3).encodeClimb(listOf(9 to 0x1c))))
        guest.writes.clear()
        assertFalse(guest.connection.resendWithColors(mapOf(12 to 0xE0)))
        assertTrue("the guest's climb stays", guest.writes.isEmpty())

        val off = FakeBoardLink()
        off.lightPair()
        assertTrue(off.connection.clearBoard())
        off.writes.clear()
        assertFalse(off.connection.resendWithColors(mapOf(12 to 0xE0)))
        assertTrue("the wall stays dark", off.writes.isEmpty())
    }

    @Test fun `a disconnect ends it`() = runTest {
        val link = FakeBoardLink()
        link.lightPair()
        link.connection.disconnect()
        assertEquals(emptyList<String>(), link.lit)
    }

    @Test fun `a MoonBoard shows two climbs in blue and red, start and top green`() = runTest {
        val link = FakeBoardLink(BoardBrand.MOONBOARD)
        val variant = MoonBoardVariant.MOONBOARD_2016
        val left = climb("left", WallClimbColor.BLUE, frames = "p1r42p12r43p23r44", brand = BoardBrand.MOONBOARD)
        val right = climb("right", WallClimbColor.RED, frames = "p3r42p14r43p25r44", brand = BoardBrand.MOONBOARD)
        assertTrue(link.connection.sendMoonBoardClimb(left.frames, variant, shows = listOf(left)))
        assertEquals("alone in its role colours", "l#S0,P1,E2#", link.bytes().decodeToString())
        link.writes.clear()
        assertTrue(
            link.connection.sendMoonBoardClimb(
                left.frames + right.frames, variant, shows = listOf(left, right), onWall = listOf(left),
            ),
        )
        assertEquals("l#S0,P1,S2,S36,E37,S38#", link.bytes().decodeToString())
        assertEquals(listOf("left", "right"), link.lit)
    }
}
