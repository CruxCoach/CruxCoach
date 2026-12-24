package com.cruxcoach.android.ble

import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.domain.board.BoardPacketEncoder
import io.mockk.every
import io.mockk.mockk
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.robolectric.RuntimeEnvironment

/** A real connection whose GATT writes are fake and acknowledged with [status]. */
internal class FakeBoardLink(val brand: BoardBrand = BoardBrand.KILTER, apiLevel: Int = 3) {
    val connection = BoardBleConnection(RuntimeEnvironment.getApplication())
    val board = DiscoveredBoard(
        "Test board", "123", apiLevel, "00:11:22:33:44:55", -40, brand, advertisesWhileConnected = false,
    )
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
        get<MutableStateFlow<DiscoveredBoard?>>("_connectedBoardDescriptor").value = board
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
