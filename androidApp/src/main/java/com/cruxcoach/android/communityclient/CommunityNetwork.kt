package com.cruxcoach.android.communityclient

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.cruxcoach.communityclient.CommunityClient
import com.cruxcoach.communityclient.PhoneNetwork
import com.cruxcoach.communityclient.SessionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * While the app is on screen and [running] has a client, Android's network reaches its session
 * ([com.cruxcoach.communityclient.CommunitySession.network]): offline at once when the network goes,
 * signed in again moments after it is back. Each report and each change of the connection is
 * logged (no content), so the time from a network's return to the sign-in can be measured.
 */
internal fun CoroutineScope.followPhoneNetwork(context: Context, running: Flow<CommunityClient?>) {
    val onScreen = ProcessLifecycleOwner.get().lifecycle.currentStateFlow.map { it.isAtLeast(Lifecycle.State.STARTED) }
    val connectivity = context.getSystemService(ConnectivityManager::class.java)
    launch { followNetwork(running, onScreen, phoneNetwork(connectivity)) { client, now -> client.session.network(now) } }
    launch { running.collectLatest { client -> client?.session?.state?.collect { Log.i(TAG, "event=session state=${it.logName()}") } } }
}

/**
 * What Android's default-network callback says, as one [PhoneNetwork]: the default network, or
 * [PhoneNetwork.None] when there is none or the app's traffic is blocked (`onBlockedStatusChanged`,
 * Android 10+: data saver, a firewall rule for the app). A late loss of a network that is no longer
 * the default does not hide the new one.
 */
internal class NetworkReports(private val report: (PhoneNetwork) -> Unit) {
    private val lock = Any()
    private var current: Network? = null
    private var validated = false
    private var blocked = false

    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = update {
            if (network != current) {
                current = network
                validated = false
                blocked = false
            }
        }

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = update {
            if (network == current) validated = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }

        override fun onBlockedStatusChanged(network: Network, blocked: Boolean) = update {
            if (network == current) this@NetworkReports.blocked = blocked
        }

        override fun onLost(network: Network) = update {
            if (network == current) current = null
        }
    }

    /**
     * Registers [callback] and reports the default network Android names now, both under the lock:
     * no callback falls between the two, and none is overwritten by the snapshot. False when Android
     * refuses the callback (too many in the app): no reports then.
     */
    fun register(connectivity: ConnectivityManager): Boolean = synchronized(lock) {
        try {
            connectivity.registerDefaultNetworkCallback(callback)
        } catch (e: RuntimeException) {
            Log.w(TAG, "event=network report=unavailable")
            return false
        }
        val active = connectivity.activeNetwork
        start(active, active?.let(connectivity::getNetworkCapabilities))
        true
    }

    /** Before any callback: the default network Android names now (null while there is none, or while the app is blocked). */
    fun start(active: Network?, capabilities: NetworkCapabilities?) = update {
        if (current == null && active != null) {
            current = active
            validated = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        }
    }

    private fun update(change: () -> Unit) = synchronized(lock) {
        change()
        val network = current
        report(if (network == null || blocked) PhoneNetwork.None else PhoneNetwork.Up(network.networkHandle, validated))
    }
}

/**
 * The phone's network for the app while collected: a default-network callback, registered when the
 * collection starts and unregistered when it ends. A report counts once it held [settleMs] (Android
 * names a new network in a burst of callbacks). Without a connectivity service, or when Android
 * refuses the callback, nothing is reported and the session keeps to its own waits.
 */
@OptIn(FlowPreview::class)
internal fun phoneNetwork(connectivity: ConnectivityManager?, settleMs: Long = NETWORK_SETTLE_MS): Flow<PhoneNetwork> = callbackFlow {
    val reports = NetworkReports { trySend(it) }
    val registered = connectivity?.takeIf(reports::register)
    awaitClose { registered?.unregisterNetworkCallback(reports.callback) }
}.distinctUntilChanged().debounce(settleMs).distinctUntilChanged()

/**
 * While the app is [onScreen] and a client runs: the phone's network goes to that client ([tell]),
 * from [reports] collected only then. When the app leaves the screen or the client ends, the
 * reports stop (the callback goes) and the client hears [PhoneNetwork.Unknown]: in the background
 * it keeps to its own waits, as before.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun <C : Any> followNetwork(
    running: Flow<C?>,
    onScreen: Flow<Boolean>,
    reports: Flow<PhoneNetwork>,
    tell: (C, PhoneNetwork) -> Unit,
) {
    combine(running, onScreen) { client, shown -> client.takeIf { shown } }
        .distinctUntilChanged()
        .collectLatest { client ->
            if (client == null) return@collectLatest
            try {
                reports.collect { now ->
                    Log.i(TAG, "event=network report=${now.logName()}")
                    tell(client, now)
                }
            } finally {
                tell(client, PhoneNetwork.Unknown)
            }
        }
}

private fun PhoneNetwork.logName(): String = when (this) {
    PhoneNetwork.Unknown -> "unknown"
    PhoneNetwork.None -> "none"
    is PhoneNetwork.Up -> if (validated) "up" else "up_unvalidated"
}

private fun SessionState.logName(): String = when (this) {
    SessionState.Idle -> "idle"
    SessionState.Connecting -> "connecting"
    SessionState.Authenticating -> "authenticating"
    SessionState.Ready -> "ready"
    is SessionState.NotMember -> "not_member"
    is SessionState.Offline -> if (retryInSeconds == null) "offline" else "offline_retry"
}

/** How long a network report has to hold before the session hears it. */
internal const val NETWORK_SETTLE_MS = 250L

private const val TAG = "CommunityClient"
