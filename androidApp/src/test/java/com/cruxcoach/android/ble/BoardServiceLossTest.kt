package com.cruxcoach.android.ble

import android.app.Application
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothProfile
import android.os.Looper
import com.cruxcoach.domain.board.BoardHold
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A link can outlive the board behind it: a relay phone that stopped sharing, a closed simulator.
 * Nothing sent into that may count as sent. And a link that never came up leaves nothing to wait for.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class BoardServiceLossTest {
    /** Enough holds for several chunks. */
    private val holds = (1..20).map { BoardHold(it, 13) }
    private val ledMap = holds.associate { it.placementId to it.placementId }

    private fun FakeBoardLink.send() = runBlocking { connection.sendClimb(holds, ledMap) }
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Test
    fun `a climb sent to a board whose service is gone is not sent, and the link ends`() {
        val link = FakeBoardLink(properties = 12)
        link.answer = 0x01 // Invalid Handle
        assertFalse(link.send())
        assertEquals(ConnectionState.DISCONNECTED, link.connection.connectionState.value)
        assertTrue(link.lit.isEmpty())
    }

    @Test
    fun `only the last chunk of a climb asks for an answer, and the bytes stay the same`() {
        val both = FakeBoardLink(properties = 12)
        assertTrue(both.send())
        assertTrue("several chunks", both.writes.size > 1)
        assertEquals(List(both.writes.size - 1) { false } + true, both.asked)

        val answeringOnly = FakeBoardLink(properties = 8)
        assertTrue(answeringOnly.send())
        assertTrue(answeringOnly.bytes().contentEquals(both.bytes()))
    }

    @Test
    fun `a board that refuses writes with an answer still gets its climb, and is not asked again`() {
        val link = FakeBoardLink(properties = 12)
        link.answer = 0x03 // Write Not Permitted
        assertTrue(link.send())
        assertEquals(ConnectionState.CONNECTED, link.connection.connectionState.value)
        assertTrue(link.writes.last().contentEquals(link.writes[link.writes.size - 2]))

        link.asked.clear()
        assertTrue(link.send())
        assertTrue(link.asked.none { it })
    }

    @Test
    fun `a board that never answers loses the first link and is written as before from the next on`() = runTest {
        val link = FakeBoardLink(properties = 12, keepScope = true)
        link.silent = true
        assertFalse(link.connection.sendClimb(holds, ledMap))
        assertEquals(ConnectionState.DISCONNECTED, link.connection.connectionState.value)

        link.connectAgain()
        assertTrue(link.connection.sendClimb(holds, ledMap))
        assertEquals(ConnectionState.CONNECTED, link.connection.connectionState.value)
        assertTrue(link.asked.isNotEmpty() && link.asked.none { it })
        link.connection.disconnect()
    }

    @Test
    fun `a board that answered before it fell silent is asked again`() = runTest {
        val link = FakeBoardLink(properties = 12, keepScope = true)
        assertTrue(link.connection.sendClimb(holds, ledMap))
        link.silent = true
        assertFalse(link.connection.sendClimb(holds, ledMap))

        link.connectAgain()
        // No answer on this link either: nobody is there, and it still does not count as sent.
        assertFalse(link.connection.sendClimb(holds, ledMap))
        assertTrue(link.asked.last())
        link.silent = false
        link.connectAgain()
        assertTrue(link.connection.sendClimb(holds, ledMap))
        assertTrue(link.asked.last())
        link.connection.disconnect()
    }

    @Test
    fun `a board without writes with an answer is written as before`() {
        val link = FakeBoardLink(properties = 4)
        assertTrue(link.send())
        assertTrue(link.asked.none { it })
    }

    @Test
    fun `a change of services during a send is looked at when the send is over`() {
        val link = FakeBoardLink(properties = 12, keepScope = true)
        every { link.gatt.discoverServices() } returns true
        val lock = link.get<Mutex>("writeMutex")
        assertTrue(lock.tryLock())
        link.get<MutableStateFlow<ConnectionState>>("_connectionState").value = ConnectionState.SENDING
        link.callback.onServiceChanged(link.gatt)
        idle()
        // Reading the services now would lose the answer to the write under way.
        verify(exactly = 0) { link.gatt.discoverServices() }

        link.get<MutableStateFlow<ConnectionState>>("_connectionState").value = ConnectionState.CONNECTED
        lock.unlock()
        idle()
        verify(exactly = 1) { link.gatt.discoverServices() }
        every { link.gatt.getService(any()) } returns null
        link.callback.onServicesDiscovered(link.gatt, BluetoothGatt.GATT_SUCCESS)
        idle()
        assertEquals(ConnectionState.DISCONNECTED, link.connection.connectionState.value)
    }

    @Test
    fun `a change of services that leaves the board's own keeps the link`() {
        val link = FakeBoardLink(properties = 12, keepScope = true)
        every { link.gatt.discoverServices() } returns true
        val again = BluetoothGattCharacteristic(UUID.randomUUID(), 12, 16)
        val service = mockk<BluetoothGattService> { every { getCharacteristic(BoardBleUuids.DATA_TRANSFER_CHAR) } returns again }
        every { link.gatt.getService(BoardBleUuids.DATA_TRANSFER_SERVICE) } returns service
        link.callback.onServiceChanged(link.gatt)
        idle()
        link.callback.onServicesDiscovered(link.gatt, BluetoothGatt.GATT_SUCCESS)
        idle()
        assertEquals(ConnectionState.CONNECTED, link.connection.connectionState.value)
        assertTrue(link.get<BluetoothGattCharacteristic>("writeCharacteristic") === again)
        link.connection.disconnect()
    }

    @Test
    fun `an attempt called off before the link came up is closed at once`() {
        val link = FakeBoardLink(keepScope = true)
        link.connection.disconnect()
        verify(exactly = 1) { link.gatt.close() }
        assertTrue(link.get<CompletableDeferred<Unit>>("pendingClose").isCompleted)
    }

    @Test
    fun `a link that was up is closed when Android reports its end`() {
        val link = FakeBoardLink(keepScope = true)
        link.set("linkUpGatt", link.gatt)
        link.connection.disconnect()
        verify(exactly = 0) { link.gatt.close() }
        link.callback.onConnectionStateChange(link.gatt, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_DISCONNECTED)
        idle()
        verify(exactly = 1) { link.gatt.close() }
        assertTrue(link.get<CompletableDeferred<Unit>>("pendingClose").isCompleted)
    }
}
