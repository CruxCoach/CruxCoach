package com.cruxcoach.android.ble

import android.app.Application
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.domain.board.BoardHold
import com.cruxcoach.domain.board.BoardPacketEncoder
import com.cruxcoach.domain.board.MoonBoardVariant
import com.cruxcoach.domain.board.WallClimbColor
import io.mockk.every
import io.mockk.mockk
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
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

    private class Link(val brand: BoardBrand = BoardBrand.KILTER, apiLevel: Int = 3) {
        val connection = BoardBleConnection(RuntimeEnvironment.getApplication())
        val board = DiscoveredBoard("Test board", "123", apiLevel, "00:11:22:33:44:55", -40, brand)
        val writes = mutableListOf<ByteArray>()
        var status = BluetoothGatt.GATT_SUCCESS
        private val gatt = mockk<BluetoothGatt>(relaxed = true)
        private val characteristic = BluetoothGattCharacteristic(UUID.randomUUID(), 8, 16)

        init {
            get<CoroutineScope>("scope").cancel()
            set("currentBoard", board)
            set("gatt", gatt)
            set("writeCharacteristic", characteristic)
            get<MutableStateFlow<ConnectionState>>("_connectionState").value = ConnectionState.CONNECTED
            get<MutableStateFlow<BoardBrand?>>("_connectedBoardBrand").value = brand
            set("encoder", BoardPacketEncoder(apiLevel, BoardPacketEncoder.ledsPerHoldFor(brand)))
            get<BoardCleaningSession>("cleaning").attach(BoardCleaningStorage.key(board))
            val callback = get<BluetoothGattCallback>("gattCallback")
            every { gatt.writeCharacteristic(any()) } answers {
                writes += characteristic.value.copyOf()
                callback.onCharacteristicWrite(gatt, characteristic, status)
                true
            }
        }

        private fun set(name: String, value: Any) {
            BoardBleConnection::class.java.getDeclaredField(name).apply { isAccessible = true }.set(connection, value)
        }

        @Suppress("UNCHECKED_CAST")
        private fun <T> get(name: String): T =
            BoardBleConnection::class.java.getDeclaredField(name).apply { isAccessible = true }.get(connection) as T

        fun bytes(): ByteArray = writes.flatMap { it.toList() }.toByteArray()

        val lit: List<String> get() = connection.wallClimbs.value.map { it.uuid }
    }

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

    private suspend fun Link.lightPair() {
        assertTrue(connection.sendClimb(holdsA, ledMap, shows = listOf(a)))
        assertTrue(
            connection.sendClimb(
                holdsA + holdsB, ledMap, shows = listOf(a, b), onWall = listOf(a), holdColors = pairColors,
            ),
        )
        assertEquals(listOf("a", "b"), lit)
    }

    @Test fun `two climbs go out in one picture, each in its colour`() = runTest {
        val link = Link()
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
            "a climb that names none (editor, playlist)" to { sendClimb(listOf(BoardHold(1, 12)), ledMap) },
            "clear" to { clearBoard() },
        )
        writers.forEach { (name, write) ->
            val link = Link()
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
            val link = Link()
            link.lightPair()
            link.status = BluetoothGatt.GATT_FAILURE
            assertFalse(name, link.connection.write())
            assertEquals(name, emptyList<String>(), link.lit)
        }
    }

    @Test fun `an effect frame keeps the climbs`() = runTest {
        val link = Link()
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
        val link = Link()
        link.lightPair()
        assertTrue(link.connection.sendRawChunks(BoardPacketEncoder(3).encodeClimb(listOf(9 to 0x1c))))
        link.writes.clear()
        // Turning b off would light a again, over the guest's climb.
        assertFalse(link.connection.sendClimb(holdsA, ledMap, shows = listOf(a), onWall = listOf(a, b)))
        assertFalse(link.connection.clearBoardWrite(onWall = listOf(a, b)).done)
        assertTrue("the guest's climb stays", link.writes.isEmpty())
        assertEquals(emptyList<String>(), link.lit)
    }

    @Test fun `new colours in the settings keep both climbs`() = runTest {
        val link = Link()
        link.lightPair()
        link.writes.clear()
        assertTrue(link.connection.resendWithColors(mapOf(12 to 0xE0, 14 to 0xFF)))
        assertArrayEquals(pairBytes, link.bytes())
        assertEquals(listOf("a", "b"), link.lit)
    }

    @Test fun `new colours in the settings do not bring a climb back`() = runTest {
        val guest = Link()
        guest.lightPair()
        assertTrue(guest.connection.sendRawChunks(BoardPacketEncoder(3).encodeClimb(listOf(9 to 0x1c))))
        guest.writes.clear()
        assertFalse(guest.connection.resendWithColors(mapOf(12 to 0xE0)))
        assertTrue("the guest's climb stays", guest.writes.isEmpty())

        val off = Link()
        off.lightPair()
        assertTrue(off.connection.clearBoard())
        off.writes.clear()
        assertFalse(off.connection.resendWithColors(mapOf(12 to 0xE0)))
        assertTrue("the wall stays dark", off.writes.isEmpty())
    }

    @Test fun `a disconnect ends it`() = runTest {
        val link = Link()
        link.lightPair()
        link.connection.disconnect()
        assertEquals(emptyList<String>(), link.lit)
    }

    @Test fun `a MoonBoard shows two climbs in blue and red`() = runTest {
        val link = Link(BoardBrand.MOONBOARD)
        val variant = MoonBoardVariant.MOONBOARD_2016
        val left = climb("left", WallClimbColor.BLUE, frames = "p1r42p12r44", brand = BoardBrand.MOONBOARD)
        val right = climb("right", WallClimbColor.RED, frames = "p3r42p14r44", brand = BoardBrand.MOONBOARD)
        assertTrue(link.connection.sendMoonBoardClimb(left.frames, variant, shows = listOf(left)))
        assertEquals("alone in its role colours", "l#S0,E1#", link.bytes().decodeToString())
        link.writes.clear()
        assertTrue(
            link.connection.sendMoonBoardClimb(
                left.frames + right.frames, variant, shows = listOf(left, right), onWall = listOf(left),
            ),
        )
        assertEquals("l#P0,P1,E36,E37#", link.bytes().decodeToString())
        assertEquals(listOf("left", "right"), link.lit)
    }
}
