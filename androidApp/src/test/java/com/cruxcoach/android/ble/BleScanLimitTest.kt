package com.cruxcoach.android.ble

import android.app.Application
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanRecord
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Android drops a scan beyond its limit without telling the app, which then believed it was searching. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [31])
class BleScanLimitTest {
    private class Phone(test: TestScope) {
        val android = FakeAndroidScans { test.testScheduler.currentTime }
        private val budget = BleScanBudget { test.testScheduler.currentTime }
        val boards = BoardBleScanner(android.context, budget, test.backgroundScope)
        val nearby = NearbyClimbScanner(android.context, budget, test.backgroundScope) { test.testScheduler.currentTime }
    }

    private fun TestScope.searchesForABoard(phone: Phone, times: Int) = repeat(times) {
        phone.boards.startScan()
        advanceTimeBy(1_000)
        phone.boards.stopScan()
    }

    @Test
    fun `a search for a board beyond the limit begins when Android takes it`() = runTest {
        val phone = Phone(this)
        searchesForABoard(phone, 5)
        phone.boards.startScan()
        assertTrue("the search shows as one", phone.boards.isScanning.value)
        assertTrue(phone.android.running.isEmpty())

        advanceTimeBy(26_000)
        assertEquals(1, phone.android.running.size)
        assertEquals(0, phone.android.dropped)
        assertTrue(phone.boards.isScanning.value)
    }

    @Test
    fun `a search given up while it waits does not begin`() = runTest {
        val phone = Phone(this)
        searchesForABoard(phone, 5)
        phone.boards.startScan()
        phone.boards.stopScan()
        assertFalse(phone.boards.isScanning.value)
        advanceTimeBy(60_000)
        assertTrue(phone.android.running.isEmpty())
    }

    @Test
    fun `phones nearby are looked for again after the connection used up the scans`() = runTest {
        val phone = Phone(this)
        phone.nearby.startScan()
        repeat(5) {
            phone.nearby.stopScan(preserveEntries = true)
            advanceTimeBy(500)
            phone.nearby.startScan(clearExisting = false)
        }
        // One start stays free for somebody who looks for a board now.
        phone.boards.startScan()
        assertEquals(0, phone.android.dropped)
        phone.boards.stopScan()

        advanceTimeBy(60_000)
        assertEquals(0, phone.android.dropped)
        assertEquals(1, phone.android.running.size)
        assertTrue(phone.nearby.isScanning.value)
    }

    @Test
    fun `a nearby scan that Android refuses is tried again`() = runTest {
        val phone = Phone(this)
        phone.nearby.startScan()
        phone.android.running.keys.single().onScanFailed(ScanCallback.SCAN_FAILED_INTERNAL_ERROR)
        assertFalse(phone.nearby.isScanning.value)
        advanceTimeBy(31_000)
        assertTrue(phone.nearby.isScanning.value)
        assertEquals(1, phone.android.running.size)
    }

    @Test
    fun `off screen the search for phones nearby rests, and with a board it takes less`() = runTest {
        val phone = Phone(this)
        phone.nearby.startScan()
        assertEquals(ScanSettings.SCAN_MODE_LOW_LATENCY, phone.android.mode)

        phone.nearby.setUse(NearbyScanUse.LOW)
        assertEquals(ScanSettings.SCAN_MODE_BALANCED, phone.android.mode)

        phone.nearby.setUse(NearbyScanUse.OFF)
        assertTrue(phone.android.running.isEmpty())
        // A reconnect off screen asks for the scan again.
        phone.nearby.startScan(clearExisting = false)
        assertTrue(phone.android.running.isEmpty())

        phone.nearby.setUse(NearbyScanUse.FULL)
        assertEquals(ScanSettings.SCAN_MODE_LOW_LATENCY, phone.android.mode)
    }

    @Test
    fun `back on screen, what was seen long ago is gone and what was seen just now stays`() = runTest {
        val phone = Phone(this)
        phone.nearby.startScan()
        phone.android.running.keys.single().onScanResult(1, sentBy("AA:01", "0123456789abcdef0123456789abcdef"))
        assertEquals(1, phone.nearby.nearbyClimbs.value.size)

        phone.nearby.setUse(NearbyScanUse.OFF)
        advanceTimeBy(10_000)
        phone.nearby.setUse(NearbyScanUse.FULL)
        advanceTimeBy(1_500)
        assertEquals("time to be heard again", false, phone.nearby.nearbyClimbs.value.single().isLastClimb)

        phone.nearby.setUse(NearbyScanUse.OFF)
        advanceTimeBy(3_600_000)
        phone.nearby.setUse(NearbyScanUse.FULL)
        assertTrue(phone.nearby.nearbyClimbs.value.isEmpty())
    }

    @Test
    fun `the look at a connected board takes one scan where devices are around`() = runTest {
        val phone = Phone(this)
        val probe = async { phone.boards.probeAdvertisingWhileConnected("AA:09") }
        runCurrent()
        phone.android.running.keys.single().onScanResult(1, sentBy("AA:01", "0123456789abcdef0123456789abcdef"))
        assertEquals(ConnectedAdvertisingProbeResult.NOT_OBSERVED, probe.await())
        assertEquals(1, phone.android.started)
        assertTrue(phone.android.running.isEmpty())
    }

    @Test
    fun `a look that Android would drop says nothing about the board`() = runTest {
        val phone = Phone(this)
        searchesForABoard(phone, 5)
        assertEquals(ConnectedAdvertisingProbeResult.INCONCLUSIVE, phone.boards.probeAdvertisingWhileConnected("AA:09"))
        assertEquals(0, phone.android.dropped)
        assertNull(phone.android.mode)
    }

    private fun sentBy(address: String, climb: String): ScanResult {
        val record = mockk<ScanRecord> {
            every { getManufacturerSpecificData(NearbyClimbProtocol.COMPANY_ID) } returns
                NearbyClimbProtocol.encodeClimbData(climb, 40)
        }
        return mockk(relaxed = true) {
            every { rssi } returns -50
            every { isConnectable } returns true
            every { scanRecord } returns record
            every { device.address } returns address
        }
    }
}
