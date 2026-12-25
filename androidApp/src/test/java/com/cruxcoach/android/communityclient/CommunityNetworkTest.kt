package com.cruxcoach.android.communityclient

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.cruxcoach.communityclient.PhoneNetwork
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities

/**
 * Android's network as the community session hears it: the default network, none when it is lost
 * or the app's traffic is blocked (as `cmd connectivity set-package-networking-enabled false`
 * does on Android 15), a callback only while the app is on screen with a client running.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CommunityNetworkTest {
    private val wifi: Network = ShadowNetwork.newInstance(101)
    private val mobile: Network = ShadowNetwork.newInstance(102)

    private fun capabilities(validated: Boolean): NetworkCapabilities = ShadowNetworkCapabilities.newInstance().also {
        shadowOf(it).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        if (validated) shadowOf(it).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    private fun up(network: Network, validated: Boolean = true) = PhoneNetwork.Up(network.networkHandle, validated)

    @Test
    fun theDefaultNetwork_lostOrBlocked_isNone_andBackIsUp() {
        val seen = mutableListOf<PhoneNetwork>()
        val reports = NetworkReports { seen += it }
        reports.start(wifi, capabilities(validated = true))
        assertEquals(up(wifi), seen.last())
        // The app's traffic blocked (a firewall rule for it): the network stays, the app cannot use it.
        reports.callback.onBlockedStatusChanged(wifi, true)
        assertEquals(PhoneNetwork.None, seen.last())
        reports.callback.onBlockedStatusChanged(wifi, false)
        assertEquals(up(wifi), seen.last())
        // Wi-Fi off: lost, nothing else.
        reports.callback.onLost(wifi)
        assertEquals(PhoneNetwork.None, seen.last())
        // Mobile takes over: available, then validated.
        reports.callback.onAvailable(mobile)
        assertEquals(up(mobile, validated = false), seen.last())
        reports.callback.onCapabilitiesChanged(mobile, capabilities(validated = true))
        assertEquals(up(mobile), seen.last())
    }

    @Test
    fun aLateLossOfTheOldNetwork_doesNotHideTheNewOne() {
        val seen = mutableListOf<PhoneNetwork>()
        val reports = NetworkReports { seen += it }
        reports.start(wifi, capabilities(validated = true))
        reports.callback.onAvailable(mobile)
        reports.callback.onCapabilitiesChanged(mobile, capabilities(validated = true))
        reports.callback.onLost(wifi)
        reports.callback.onBlockedStatusChanged(wifi, true)
        reports.callback.onCapabilitiesChanged(wifi, capabilities(validated = false))
        assertEquals(up(mobile), seen.last())
    }

    @Test
    fun noDefaultNetwork_atTheStart_isNone() {
        val seen = mutableListOf<PhoneNetwork>()
        NetworkReports { seen += it }.start(null, null)
        assertEquals(listOf<PhoneNetwork>(PhoneNetwork.None), seen)
    }

    /** The callback is there only while collected; a burst of callbacks counts once it held 250 ms. */
    @Test
    fun theCallback_isRegisteredWhileCollected_andABurstSettles() = runTest {
        val connectivity = RuntimeEnvironment.getApplication().getSystemService(ConnectivityManager::class.java)
        val shadow = shadowOf(connectivity)
        val before = shadow.networkCallbacks.toSet()
        val seen = mutableListOf<PhoneNetwork>()
        val job = launch { phoneNetwork(connectivity).collect { seen += it } }
        runCurrent()
        val callback = (shadow.networkCallbacks - before).single()
        callback.onAvailable(mobile)
        callback.onCapabilitiesChanged(mobile, capabilities(validated = true))
        advanceTimeBy(NETWORK_SETTLE_MS + 1)
        runCurrent()
        assertEquals(up(mobile), seen.last())
        seen.clear()

        // Blocked: Android names the network and its block in one burst; only the block counts.
        callback.onAvailable(wifi)
        callback.onCapabilitiesChanged(wifi, capabilities(validated = true))
        callback.onBlockedStatusChanged(wifi, true)
        runCurrent()
        assertTrue("nothing before it held", seen.isEmpty())
        advanceTimeBy(NETWORK_SETTLE_MS + 1)
        runCurrent()
        assertEquals(listOf<PhoneNetwork>(PhoneNetwork.None), seen)
        // Unblocked, then a loss shorter than the settle time: one report, the network.
        callback.onBlockedStatusChanged(wifi, false)
        callback.onLost(wifi)
        callback.onAvailable(wifi)
        callback.onCapabilitiesChanged(wifi, capabilities(validated = true))
        advanceTimeBy(NETWORK_SETTLE_MS + 1)
        runCurrent()
        assertEquals(listOf(PhoneNetwork.None, up(wifi)), seen)

        job.cancel()
        runCurrent()
        assertEquals("unregistered with the collection", before, shadow.networkCallbacks.toSet())
    }

    /** Reports reach a client only while the app is on screen and the client runs; then it hears Unknown. */
    @Test
    fun reports_reachTheRunningClient_onlyWhileOnScreen() = runTest {
        val running = MutableStateFlow<String?>(null)
        val onScreen = MutableStateFlow(true)
        val network = MutableStateFlow<PhoneNetwork>(PhoneNetwork.None)
        var listening = 0
        val reports = callbackFlow {
            listening++
            val job = launch { network.collect { send(it) } }
            awaitClose { listening--; job.cancel() }
        }
        val told = mutableListOf<Pair<String, PhoneNetwork>>()
        val job = launch { followNetwork(running, onScreen, reports) { client, now -> told += client to now } }
        runCurrent()
        assertEquals("no client: no callback", 0, listening)

        running.value = "a"
        runCurrent()
        assertEquals(1, listening)
        network.value = PhoneNetwork.Up(7, true)
        runCurrent()
        assertEquals(listOf("a" to PhoneNetwork.None, "a" to PhoneNetwork.Up(7, true)), told)

        // The app leaves the screen: the callback goes, the client hears Unknown, and nothing more.
        told.clear()
        onScreen.value = false
        runCurrent()
        assertEquals(0, listening)
        network.value = PhoneNetwork.None
        runCurrent()
        assertEquals(listOf("a" to PhoneNetwork.Unknown), told)

        // Back on screen, then another key's client: the first one hears Unknown, the new one the network.
        told.clear()
        onScreen.value = true
        runCurrent()
        running.value = "b"
        runCurrent()
        assertEquals(listOf("a" to PhoneNetwork.None, "a" to PhoneNetwork.Unknown, "b" to PhoneNetwork.None), told)
        assertEquals(1, listening)
        job.cancel()
        runCurrent()
        assertEquals(0, listening)
    }
}
