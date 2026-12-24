package com.cruxcoach.android.ble

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanSettings
import android.content.Context
import io.mockk.every
import io.mockk.mockk

/** An app context whose Bluetooth adapter hands out [scanner] and [advertiser], with every permission granted. */
internal fun bluetoothContext(
    scanner: BluetoothLeScanner? = null,
    advertiser: BluetoothLeAdvertiser? = null,
): Context {
    val adapter = mockk<BluetoothAdapter>(relaxed = true) {
        every { isEnabled } returns true
        every { bluetoothLeScanner } returns scanner
        every { bluetoothLeAdvertiser } returns advertiser
    }
    val manager = mockk<BluetoothManager> { every { this@mockk.adapter } returns adapter }
    return mockk(relaxed = true) { every { getSystemService(Context.BLUETOOTH_SERVICE) } returns manager }
}

/**
 * Android's side of scanning, with the limit it keeps in silence (AppScanStats): a start is dropped
 * while five scans have ended and the first of these began less than 30 seconds ago.
 */
internal class FakeAndroidScans(private val now: () -> Long) {
    val running = linkedMapOf<ScanCallback, ScanSettings>()
    var started = 0
    var dropped = 0
    private val began = mutableMapOf<ScanCallback, Long>()
    private val ended = ArrayDeque<Long>()

    private val scanner = mockk<BluetoothLeScanner>(relaxed = true) {
        every { startScan(any<List<ScanFilter>>(), any<ScanSettings>(), any<ScanCallback>()) } answers {
            val callback = thirdArg<ScanCallback>()
            if (ended.size == 5 && now() - ended.first() < 30_000L) {
                dropped++
            } else {
                started++
                running[callback] = secondArg()
                began[callback] = now()
            }
        }
        every { stopScan(any<ScanCallback>()) } answers {
            val callback = firstArg<ScanCallback>()
            running.remove(callback)
            began.remove(callback)?.let {
                ended.addLast(it)
                if (ended.size > 5) ended.removeFirst()
            }
        }
    }
    val context: Context = bluetoothContext(scanner = scanner)
    val mode: Int? get() = running.values.singleOrNull()?.scanMode
}
