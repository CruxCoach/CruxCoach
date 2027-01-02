package com.cruxcoach.android.ble

import android.annotation.SuppressLint
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertisingSet
import android.bluetooth.le.AdvertisingSetCallback
import android.bluetooth.le.BluetoothLeAdvertiser
import android.util.Log

/**
 * One advertisement of this phone that is on the air or not, whatever the order in which Android
 * answers. Android starts a set later than it is asked to and names it by its callback, so with one
 * shared callback a second [show] during that time was refused ("callback instance already associated
 * with advertising") and a [stop] did nothing. Here every start has a callback of its own, the newest
 * content is put into the set as soon as it stands, and a set nobody wants any more is stopped.
 *
 * A running set keeps its Bluetooth address when its content changes, so phones nearby see one sender.
 */
internal class AdvertisingSlot(
    private val name: String,
    private val advertiser: () -> BluetoothLeAdvertiser?,
    private val start: BluetoothLeAdvertiser.(AdvertiseData, AdvertiseData?, AdvertisingSetCallback) -> Unit,
    /** Whether the set is on the air, and why not when Android refused it. */
    private val onChanged: (onAir: Boolean, error: String?) -> Unit = { _, _ -> },
) {
    private class Content(val data: AdvertiseData, val scanResponse: AdvertiseData?)

    /** Names the set that starts or runs; null when there is none. */
    private var callback: Callback? = null
    /** The running set; null while it starts, and once it is no longer on the air. */
    private var set: AdvertisingSet? = null
    /** What the set is to show; newer than its start when it is still starting. */
    private var content: Content? = null

    /** A set starts or runs. */
    val isUsed: Boolean @Synchronized get() = callback != null

    /** Puts [data] on the air: "started", or "updated" for a set that runs or is about to. */
    @Synchronized
    fun show(data: AdvertiseData, scanResponse: AdvertiseData? = null): String {
        val next = Content(data, scanResponse)
        val current = callback
        if (current != null && !current.over) {
            content = next
            // Still starting: it takes the newest content when it stands.
            val running = set ?: return "updated"
            if (fill(running, next)) return "updated"
        }
        stop()
        val adv = advertiser() ?: return "no advertiser (BT off?)"
        val fresh = Callback(next)
        callback = fresh
        content = next
        return try {
            adv.start(data, scanResponse, fresh)
            "started"
        } catch (e: Exception) {
            Log.e(TAG, "$name: start failed", e)
            forget()
            onChanged(false, e.message)
            "failed: ${e.message}"
        }
    }

    @Synchronized
    fun stop() {
        val current = callback ?: return
        // First forgotten, then stopped: an answer that is still on its way finds nothing to bring back.
        forget()
        stopSet(current)
        onChanged(false, null)
    }

    /** Bluetooth went off and took the set along, without a word to its callback. */
    @Synchronized
    fun lost() {
        if (callback == null) return
        forget()
        onChanged(false, null)
    }

    private fun forget() {
        callback = null
        set = null
        content = null
    }

    @SuppressLint("MissingPermission")
    private fun stopSet(which: Callback) {
        try {
            advertiser()?.stopAdvertisingSet(which)
        } catch (e: Exception) {
            Log.e(TAG, "$name: stop failed", e)
        }
    }

    @SuppressLint("MissingPermission")
    private fun fill(running: AdvertisingSet, next: Content): Boolean = try {
        running.setAdvertisingData(next.data)
        next.scanResponse?.let(running::setScanResponseData)
        true
    } catch (e: Exception) {
        Log.w(TAG, "$name: update failed, starting again", e)
        false
    }

    private inner class Callback(private val startedWith: Content) : AdvertisingSetCallback() {
        /** The controller ended the set, or refused its content: the next [show] starts another one. */
        var over = false

        override fun onAdvertisingSetStarted(advertisingSet: AdvertisingSet?, txPower: Int, status: Int) =
            synchronized(this@AdvertisingSlot) {
                if (callback !== this) {
                    if (status == ADVERTISE_SUCCESS) stopSet(this)
                    return@synchronized
                }
                if (status != ADVERTISE_SUCCESS || advertisingSet == null) {
                    val reason = when (status) {
                        ADVERTISE_FAILED_DATA_TOO_LARGE -> "data too large"
                        ADVERTISE_FAILED_TOO_MANY_ADVERTISERS -> "too many advertisers"
                        ADVERTISE_FAILED_ALREADY_STARTED -> "already started"
                        ADVERTISE_FAILED_INTERNAL_ERROR -> "internal error"
                        ADVERTISE_FAILED_FEATURE_UNSUPPORTED -> "feature unsupported"
                        else -> "code=$status"
                    }
                    Log.e(TAG, "$name: not started, $reason")
                    forget()
                    onChanged(false, reason)
                    return@synchronized
                }
                Log.d(TAG, "$name: started (txPower=$txPower)")
                set = advertisingSet
                content?.takeIf { it !== startedWith }?.let { fill(advertisingSet, it) }
                onChanged(true, null)
            }

        override fun onAdvertisingDataSet(advertisingSet: AdvertisingSet?, status: Int) =
            synchronized(this@AdvertisingSlot) {
                if (status == ADVERTISE_SUCCESS || callback !== this) return@synchronized
                Log.w(TAG, "$name: content refused, status=$status")
                over = true
            }

        // A phone that connects to a connectable set ends it, on some phones for good.
        override fun onAdvertisingEnabled(advertisingSet: AdvertisingSet?, enable: Boolean, status: Int) =
            synchronized(this@AdvertisingSlot) {
                if (callback !== this) return@synchronized
                if (!enable) Log.d(TAG, "$name: off the air (a phone connected?)")
                over = !enable
            }

        override fun onAdvertisingSetStopped(advertisingSet: AdvertisingSet?) =
            synchronized(this@AdvertisingSlot) {
                if (callback === this) lost()
            }
    }

    private companion object {
        const val TAG = "CruxBLE/Advertiser"
    }
}
