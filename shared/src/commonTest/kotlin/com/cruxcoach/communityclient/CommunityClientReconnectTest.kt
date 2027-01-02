package com.cruxcoach.communityclient

import com.cruxcoach.communityclient.CommunityTestEvents.BOB
import com.cruxcoach.communityclient.CommunityTestEvents.RELAY
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The community's HTTP while the phone is offline (every request fails), then with the relay's key. */
private class OfflineHttp : CommunityHttp {
    var offline = true
    var infoAsked = 0

    override suspend fun get(url: String, headers: Map<String, String>): HttpResult {
        infoAsked++
        if (offline) throw CommunityException("unreachable")
        return HttpResult(200, """{"self":"$RELAY"}""")
    }

    override suspend fun post(url: String, body: String, headers: Map<String, String>): HttpResult {
        if (offline) throw CommunityException("unreachable")
        return HttpResult(200, "[]")
    }
}

/** The client started without a network: once it is back, the rooms do not wait for the next try of the server's key. */
@OptIn(ExperimentalCoroutinesApi::class)
class CommunityClientReconnectTest {
    @Test
    fun startedOffline_theServersKeyIsAskedAgainAtTheFirstSignIn() = runTest {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val factory = FakeSocketFactory()
        val signer = FakeSigner(BOB)
        val http = OfflineHttp()
        val client = CommunityClient(CommunityEndpoint("community.example"), factory, http, signer, { true }, { 1_800_000_000L }, scope)
        client.start()
        runCurrent()
        // Offline: the key is asked at 0, 1, 3 and 8 s; the next try would come at 18 s.
        advanceTimeBy(9_000)
        runCurrent()
        assertEquals(4, http.infoAsked)
        assertNull(client.relayPubkey.value)

        // The network is back at 9 s: the socket signs in, and the key is asked in the same moment.
        http.offline = false
        factory.last.listener.onOpen()
        factory.last.listener.onMessage("""["AUTH","c"]""")
        runCurrent()
        factory.last.listener.onMessage("""["OK","${signer.signed.last { it.kind == 22242 }.id}",true,""]""")
        runCurrent()
        assertEquals(SessionState.Ready, client.session.state.value)
        assertEquals(RELAY, client.relayPubkey.value, "asked again at the sign-in, not 9 s later")
        assertEquals(5, http.infoAsked)
        client.stop()
        scope.cancel()
    }
}
