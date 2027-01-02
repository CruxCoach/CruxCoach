package com.cruxcoach.android.data

import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothGatt
import android.bluetooth.le.AdvertisingSetCallback
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.cruxcoach.android.ble.ClimbBleAdvertiser
import com.cruxcoach.android.ble.FakeBoardLink
import com.cruxcoach.android.ble.GattConnectionEvent
import com.cruxcoach.android.ble.RelayGattServer
import com.cruxcoach.android.ble.RelayInboundClimb
import com.cruxcoach.android.ble.RelayInboundWrite
import com.cruxcoach.android.ble.WallChoice
import com.cruxcoach.android.ble.WallClimb
import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.domain.board.BoardHold
import com.cruxcoach.domain.board.BoardPacketEncoder
import com.cruxcoach.domain.board.MoonBoardVariant
import com.cruxcoach.domain.board.WallClimbColor
import com.cruxcoach.domain.relay.CompleteClimb
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A guest's write replaces what the host lit, however many climbs that was, and
 * nothing the host's phone does later brings them back. Real relay manager and
 * connection, fake GATT writes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
@OptIn(ExperimentalCoroutinesApi::class)
class CruxRelayWallClimbTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun clearRecoveryRecord() {
        context.getSharedPreferences(CruxRelayManager.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
    }

    private val climbs = MutableSharedFlow<RelayInboundClimb>()
    private val writes = MutableSharedFlow<RelayInboundWrite>()

    private suspend fun TestScope.sharing(link: FakeBoardLink) {
        val preferences = mockk<UserPreferences>(relaxed = true)
        every { preferences.relayManualStart } returns flowOf(false)
        every { preferences.relayDisclosureSeen } returns flowOf(true)
        val server = mockk<RelayGattServer>(relaxed = true)
        coEvery { server.start() } returns true
        every { server.climbs } returns climbs
        every { server.writes } returns writes
        every { server.connectionEvents } returns MutableSharedFlow<GattConnectionEvent>()
        val advertiser = mockk<ClimbBleAdvertiser>(relaxed = true)
        every { advertiser.startRelayAdvertising() } returns "started"
        coEvery { advertiser.awaitRelayAdvertisingStart() } returns AdvertisingSetCallback.ADVERTISE_SUCCESS
        var name: String? = "Test phone"
        val adapter = mockk<BluetoothAdapter>(relaxed = true)
        every { adapter.name } answers { name }
        every { adapter.setName(any()) } answers { name = firstArg(); true }
        val manager = CruxRelayManager(
            context = context,
            relayServer = server,
            advertiser = advertiser,
            bleConnection = link.connection,
            projectionCoordinator = mockk<BoardProjectionCoordinator>(relaxed = true),
            userPreferences = preferences,
            scope = backgroundScope,
            adapterProvider = { adapter },
        )
        runCurrent()
        val started = manager.state.first { it.advertising || it.error != null }
        assertTrue("Relay startup failed: $started", started.advertising)
    }

    private fun lit(uuid: String, brand: BoardBrand, layoutId: Long, color: WallClimbColor, frames: String = "", vararg holds: Int) =
        WallClimb(
            uuid = uuid, name = uuid, angle = 40, difficultyAverage = 16.0, brand = brand, layoutId = layoutId,
            productSizeId = 10, holds = holds.map { BoardHold(it, 13) }, frames = frames, color = color, leds = holds.toSet(),
        )

    private fun complete(chunks: List<ByteArray>) =
        CompleteClimb(chunks.flatMap { it.toList() }.toByteArray(), chunks, framesHash = 1, holdCount = 1)

    private val leds = (1..9).associateWith { it }
    private val a = lit("a", BoardBrand.KILTER, 1, WallClimbColor.CYAN, "", 1, 2)
    private val b = lit("b", BoardBrand.KILTER, 1, WallClimbColor.MAGENTA, "", 3, 4)

    private suspend fun FakeBoardLink.lightKilterPair() {
        assertTrue(connection.sendClimb(a.holds + b.holds, leds, shows = listOf(a, b), holdColors = mapOf(1 to 0x1F, 2 to 0x1F, 3 to 0xE3, 4 to 0xE3)))
        connection.chooseOnWall(WallChoice(plus = true))
        writes.clear()
    }

    @Test
    fun `a guest climb ends the host's climbs, the plus and every way back`() = runTest {
        val link = FakeBoardLink()
        sharing(link)
        link.lightKilterPair()
        val packet = BoardPacketEncoder(3).encodeClimb(listOf(9 to 0x1c))

        climbs.emit(RelayInboundClimb("AA:BB:CC:00:00:02", complete(packet)))
        runCurrent()

        assertArrayEquals("forwarded byte for byte", packet.flatMap { it.toList() }.toByteArray(), link.bytes())
        assertEquals(emptyList<String>(), link.lit)
        assertEquals(WallChoice(), link.connection.wallChoice.value)
        link.writes.clear()
        assertFalse("turning one off", link.connection.sendClimb(b.holds, leds, shows = listOf(b), onWall = listOf(a, b)))
        link.connection.resendWithColors(mapOf(13 to 0x1c))
        runCurrent()
        assertEquals("nothing brought the old picture back", 0, link.writes.size)
    }

    @Test
    fun `a guest that turns the board off ends them too`() = runTest {
        val link = FakeBoardLink()
        sharing(link)
        link.lightKilterPair()
        climbs.emit(RelayInboundClimb("AA:BB:CC:00:00:02", complete(BoardPacketEncoder(3).encodeClear())))
        runCurrent()
        assertEquals(emptyList<String>(), link.lit)
    }

    @Test
    fun `after a guest write that failed nothing counts as lit`() = runTest {
        val link = FakeBoardLink()
        sharing(link)
        link.lightKilterPair()
        link.status = BluetoothGatt.GATT_FAILURE
        climbs.emit(RelayInboundClimb("AA:BB:CC:00:00:02", complete(BoardPacketEncoder(3).encodeClimb(listOf(9 to 0x1c)))))
        runCurrent()
        assertEquals(emptyList<String>(), link.lit)
    }

    @Test
    fun `a MoonBoard guest ends the host's climbs`() = runTest {
        val link = FakeBoardLink(BoardBrand.MOONBOARD)
        sharing(link)
        val variant = MoonBoardVariant.MOONBOARD_2016
        val one = lit("a", BoardBrand.MOONBOARD, variant.layoutId, WallClimbColor.BLUE, "p1r42")
        val two = lit("b", BoardBrand.MOONBOARD, variant.layoutId, WallClimbColor.RED, "p50r44")
        assertTrue(link.connection.sendMoonBoardClimb("p1r42p50r44", variant, shows = listOf(one, two)))
        assertEquals(listOf("a", "b"), link.lit)
        link.writes.clear()
        val guest = "l#S5,E16#".toByteArray()
        writes.emit(RelayInboundWrite("AA:BB:CC:00:00:02", guest))
        runCurrent()
        assertArrayEquals(guest, link.bytes())
        assertEquals(emptyList<String>(), link.lit)
    }
}
