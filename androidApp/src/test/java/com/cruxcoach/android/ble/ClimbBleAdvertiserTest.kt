package com.cruxcoach.android.ble

import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertisingSet
import android.bluetooth.le.AdvertisingSetCallback
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.BroadcastReceiver
import android.content.Intent
import com.cruxcoach.android.data.BoardStateManager
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What phones nearby hear, with an Android that answers a start later than it is asked. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [31])
class ClimbBleAdvertiserTest {

    /** One advertising set as Android keeps it, named by its callback. */
    private class OnAir(var data: AdvertiseData, val callback: AdvertisingSetCallback) {
        var stands = false
        val set = mockk<AdvertisingSet>(relaxed = true) {
            every { setAdvertisingData(any()) } answers { data = firstArg() }
        }
    }

    private class Phone(test: TestScope) {
        val sets = mutableListOf<OnAir>()
        /** All starts Android was asked for. */
        var starts = 0
        private val bluetooth = slot<BroadcastReceiver>()
        private val android = mockk<BluetoothLeAdvertiser>(relaxed = true) {
            every { startAdvertisingSet(any(), any(), any(), any(), any(), any<AdvertisingSetCallback>()) } answers {
                starts++
                val callback = arg<AdvertisingSetCallback>(5)
                require(sets.none { it.callback === callback }) { "callback instance already associated with advertising" }
                sets += OnAir(secondArg(), callback)
            }
            every { stopAdvertisingSet(any()) } answers {
                val callback = firstArg<AdvertisingSetCallback>()
                sets.removeAll { it.callback === callback }
            }
        }
        private val context = bluetoothContext(advertiser = android).also {
            every { it.registerReceiver(capture(bluetooth), any()) } returns null
        }
        val advertiser = ClimbBleAdvertiser(context, mockk<BoardStateManager>(relaxed = true), test.backgroundScope)

        /** Android has set up what it was asked for. */
        fun answers() = sets.filterNot { it.stands }.forEach {
            it.stands = true
            it.callback.onAdvertisingSetStarted(it.set, 0, AdvertisingSetCallback.ADVERTISE_SUCCESS)
        }

        fun bluetoothOff() {
            // Android forgets the sets and tells nobody.
            sets.clear()
            bluetooth.captured.onReceive(
                context, Intent().putExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.STATE_OFF),
            )
        }

        fun hears(): List<String> = sets.filter { it.stands }.map { set ->
            when (val said = NearbyClimbProtocol.decode(set.data.manufacturerSpecificData[NearbyClimbProtocol.COMPANY_ID])) {
                is NearbyPayload.ClimbData -> "climb ${said.climbUuid} ${said.angle}"
                is NearbyPayload.LastClimb -> "last ${said.climbUuid}"
                is NearbyPayload.BoardConnected -> "connected"
                is NearbyPayload.DisconnectRequest -> "request"
                is NearbyPayload.DisconnectResponse -> if (said.accepted) "yes" else "no"
                is NearbyPayload.SessionAdvertisement -> "session ${said.participantCount}"
                is NearbyPayload.Gone -> "gone"
                null -> "?"
            }
        }

        fun light(climb: String, angle: Int = 40) = advertiser.advertiseClimb(climb, angle, board = null)
    }

    @Test
    fun `the climb sent while Android still sets up the first is the one on the air`() = runTest {
        val phone = Phone(this)
        phone.advertiser.advertiseConnected()
        phone.light("first")
        phone.light("second")
        phone.answers()
        assertEquals(listOf("climb second 40"), phone.hears())
        assertEquals("one set from start to end", 1, phone.starts)
        assertTrue(phone.advertiser.isAdvertising.value)
    }

    @Test
    fun `a stop while Android still sets up the climb leaves nothing on the air`() = runTest {
        val phone = Phone(this)
        phone.light("first")
        phone.advertiser.stopAdvertising()
        advanceTimeBy(1_000)
        phone.answers()
        assertTrue(phone.hears().isEmpty())
        assertFalse(phone.advertiser.isAdvertising.value)
    }

    @Test
    fun `after a no to the phone that asked for the board the climb is on the air again`() = runTest {
        val phone = Phone(this)
        phone.advertiser.advertiseConnected()
        phone.light("mine")
        phone.answers()

        // The other phone's request is heard ten times a second.
        repeat(4) {
            phone.advertiser.advertiseDisconnectResponse(accepted = false)
            phone.answers()
            assertEquals(listOf("no"), phone.hears())
            advanceTimeBy(100)
        }
        repeat(10) {
            phone.advertiser.advertiseDisconnectResponse(accepted = false)
            phone.answers()
            advanceTimeBy(100)
        }
        assertEquals(listOf("climb mine 40"), phone.hears())
        assertEquals(1, phone.starts)
    }

    @Test
    fun `after a yes the climb left on the board follows the answer`() = runTest {
        val phone = Phone(this)
        phone.advertiser.advertiseConnected()
        phone.light("mine")
        phone.answers()
        phone.advertiser.advertiseDisconnectResponse(accepted = true)
        phone.advertiser.onBoardDisconnected()
        phone.answers()
        assertEquals(listOf("yes"), phone.hears())
        advanceTimeBy(1_000)
        assertEquals(listOf("last mine"), phone.hears())
        advanceTimeBy(30_500)
        assertTrue(phone.hears().isEmpty())
    }

    @Test
    fun `an answered request is taken back, but never what came after it`() = runTest {
        val phone = Phone(this)
        phone.advertiser.advertiseDisconnectRequest()
        phone.answers()
        assertEquals(listOf("request"), phone.hears())
        phone.advertiser.endDisconnectRequest()
        assertEquals(listOf("gone"), phone.hears())
        advanceTimeBy(500)
        assertTrue(phone.hears().isEmpty())

        phone.advertiser.advertiseDisconnectRequest()
        phone.advertiser.advertiseConnected()
        phone.answers()
        phone.advertiser.endDisconnectRequest()
        advanceTimeBy(30_000)
        assertEquals(listOf("connected"), phone.hears())
    }

    @Test
    fun `a session is announced again after Bluetooth was off`() = runTest {
        val phone = Phone(this)
        phone.advertiser.advertiseSession(1, 1, "Host")
        phone.answers()
        phone.bluetoothOff()
        assertEquals("started", phone.advertiser.advertiseSession(1, 2, "Host"))
        phone.answers()
        assertEquals(listOf("session 2"), phone.hears())
    }

    @Test
    fun `a session that a joining phone took off the air is announced again`() = runTest {
        val phone = Phone(this)
        phone.advertiser.advertiseSession(1, 1, "Host")
        phone.answers()
        phone.sets.single().let { it.callback.onAdvertisingEnabled(it.set, false, 0) }
        assertEquals("started", phone.advertiser.advertiseSession(1, 2, "Host"))
        phone.answers()
        assertEquals(listOf("session 2"), phone.hears())
    }

    @Test
    fun `a session started right after another one ended stays on the air`() = runTest {
        val phone = Phone(this)
        phone.advertiser.advertiseSession(1, 1, "Host")
        phone.answers()
        phone.advertiser.stopSessionAdvertising()
        phone.advertiser.advertiseSession(2, 5, "Host")
        advanceTimeBy(1_000)
        phone.answers()
        assertEquals(listOf("session 5"), phone.hears())
    }
}
