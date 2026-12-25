package com.cruxcoach.android.ble

import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.os.Looper
import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.domain.board.BoardPacketEncoder
import io.mockk.every
import io.mockk.mockk
import java.time.Duration
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/**
 * A real connection whose GATT writes are fake and acknowledged with [status].
 * [properties]: 8 writes with an answer, 12 offers both kinds of write.
 */
internal class FakeBoardLink(
    val brand: BoardBrand = BoardBrand.KILTER,
    apiLevel: Int = 3,
    properties: Int = 8,
    /** Without it nothing timed runs: no idle release, no watchdog, no re-check of the services. */
    keepScope: Boolean = false,
) {
    val connection = BoardBleConnection(RuntimeEnvironment.getApplication())
    val board = DiscoveredBoard(
        "Test board", "123", apiLevel, "00:11:22:33:44:55", -40, brand, advertisesWhileConnected = false,
    )
    val writes = mutableListOf<ByteArray>()
    /** Whether each of [writes] asked for an answer. */
    val asked = mutableListOf<Boolean>()
    var status = BluetoothGatt.GATT_SUCCESS
    /** The answer to a write that asks for one. Android reports the others as done in any case. */
    var answer: Int? = null
    /** A write that asks for an answer gets none. */
    var silent = false
    val gatt = mockk<BluetoothGatt>(relaxed = true)
    private val characteristic = BluetoothGattCharacteristic(UUID.randomUUID(), properties, 16)

    init {
        if (!keepScope) get<CoroutineScope>("scope").cancel()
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
            val asks = characteristic.writeType == BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            asked += asks
            if (!asks || !silent) callback.onCharacteristicWrite(gatt, characteristic, answer?.takeIf { asks } ?: status)
            true
        }
    }

    /** The app's own way to a new link, up to where Android would report it; needs [keepScope]. */
    fun connectAgain() {
        connection.connect(board)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        set("gatt", gatt)
        set("writeCharacteristic", characteristic)
        get<MutableStateFlow<ConnectionState>>("_connectionState").value = ConnectionState.CONNECTED
        writes.clear()
        asked.clear()
    }

    val callback: BluetoothGattCallback get() = get("gattCallback")

    fun set(name: String, value: Any) {
        BoardBleConnection::class.java.getDeclaredField(name).apply { isAccessible = true }.set(connection, value)
    }

    @Suppress("UNCHECKED_CAST")
    fun <T> get(name: String): T =
        BoardBleConnection::class.java.getDeclaredField(name).apply { isAccessible = true }.get(connection) as T

    fun bytes(): ByteArray = writes.flatMap { it.toList() }.toByteArray()

    val lit: List<String> get() = connection.wallClimbs.value.map { it.uuid }
}
