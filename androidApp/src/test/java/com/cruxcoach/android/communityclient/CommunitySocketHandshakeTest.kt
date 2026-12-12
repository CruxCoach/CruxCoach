package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.CommunityEndpoint
import com.cruxcoach.communityclient.CommunitySession
import com.cruxcoach.communityclient.CommunitySocketListener
import com.cruxcoach.communityclient.SessionState
import com.cruxcoach.communityclient.UnixClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Test
import java.io.InterruptedIOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The community socket against a local server that stalls: a relay that takes the TCP connection
 * but never answers the handshake fails the socket within the handshake timeout, and the session
 * goes offline with a retry planned; an open socket stays open however long the relay is silent.
 *
 * These tests run against OkHttp 4.12, which the unit-test classpath forces, where the call timeout
 * ends in Exchange.newWebSocketStreams. The app ships 5.3.2, where it ends on another path
 * (CallServerInterceptor -> Exchange.upgradeToSocket -> RealCall.upgradeToSocket -> timeoutEarlyExit),
 * checked once in its bytecode: whoever bumps OkHttp checks that path again, or every open community
 * socket is cut when its handshake timeout runs out.
 */
class CommunitySocketHandshakeTest {
    private val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    private val accepted = CopyOnWriteArrayList<Socket>()

    // The app's base client has a read timeout too; neither the handshake nor the open socket keeps it.
    private val base = OkHttpClient.Builder().readTimeout(100, TimeUnit.MILLISECONDS).build()
    private val sockets = OkHttpCommunitySocketFactory(base, handshakeTimeoutMs = HANDSHAKE_MS)
    private val clock = UnixClock { System.currentTimeMillis() / 1000 }

    @After
    fun tearDown() {
        server.close()
        accepted.forEach { runCatching { it.close() } }
    }

    @Test
    fun `a relay that never answers the upgrade fails the socket within the handshake timeout`() {
        serve()
        val events = Events()
        sockets.open("ws://127.0.0.1:${server.localPort}", events)

        val closed = assertNotNull(events.closed.poll(HANDSHAKE_MS + MARGIN_MS, TimeUnit.MILLISECONDS), "the socket failed")
        // The call timeout's own exception: not a read timeout (its subclass), not a refusal.
        assertEquals(InterruptedIOException::class, closed.error?.let { it::class })
        assertEquals(0, events.opens.get())
    }

    @Test
    fun `a relay that never answers the TLS handshake fails the socket within the handshake timeout`() {
        serve()
        val events = Events()
        sockets.open("wss://127.0.0.1:${server.localPort}", events)

        val closed = assertNotNull(events.closed.poll(HANDSHAKE_MS + MARGIN_MS, TimeUnit.MILLISECONDS), "the socket failed")
        assertEquals(InterruptedIOException::class, closed.error?.let { it::class })
        assertEquals(0, events.opens.get())
    }

    @Test
    fun `the session goes offline with a retry planned when the handshake never ends`() = runBlocking {
        serve()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val session = CommunitySession(
                endpoint = CommunityEndpoint("127.0.0.1:${server.localPort}", secure = false),
                socketFactory = sockets,
                signer = JvmTestSigner(),
                verifier = JvmTestVerifier,
                clock = clock,
                scope = scope,
                // No second try within the test.
                retryDelaysSeconds = listOf(60),
            )
            session.start()

            val offline = withTimeout(HANDSHAKE_MS + MARGIN_MS) { session.state.first { it is SessionState.Offline } }
            assertIs<SessionState.Offline>(offline)
            assertEquals("timeout", offline.reason)
            assertEquals(60, offline.retryInSeconds)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `an open socket stays open while the relay is silent longer than the handshake timeout`() {
        serve(::acceptUpgrade)
        // More time for the upgrade than the stalling tests give, so a pause on a busy machine does not fail it.
        val roomy = OkHttpCommunitySocketFactory(base, handshakeTimeoutMs = OPEN_HANDSHAKE_MS)
        val events = Events()
        val socket = roomy.open("ws://127.0.0.1:${server.localPort}", events)
        assertTrue(events.opened.await(MARGIN_MS, TimeUnit.MILLISECONDS), "the upgrade went through")

        // Silent for twice its handshake timeout, and twenty times the base client's read timeout.
        assertNull(events.closed.poll(SILENCE_MS, TimeUnit.MILLISECONDS), "the open socket has no limit")
        assertTrue(socket.send("[\"CLOSE\",\"x\"]"), "the socket still takes frames")
        socket.close()
    }

    @Test
    fun `closing a socket that is still connecting ends its call at once`() {
        val asked = CountDownLatch(1)
        val gone = CountDownLatch(1)
        // Takes the upgrade request without an answer, then waits for the client to go.
        serve { socket ->
            val input = socket.getInputStream()
            input.read()
            asked.countDown()
            input.readBytes()
            gone.countDown()
        }
        val patient = OkHttpCommunitySocketFactory(base, handshakeTimeoutMs = 60_000)
        val events = Events()
        val socket = patient.open("ws://127.0.0.1:${server.localPort}", events)
        assertTrue(asked.await(MARGIN_MS, TimeUnit.MILLISECONDS), "the upgrade request arrived")
        socket.close()

        assertTrue(gone.await(MARGIN_MS, TimeUnit.MILLISECONDS), "the connection is gone long before the handshake timeout")
        assertNotNull(events.closed.poll(MARGIN_MS, TimeUnit.MILLISECONDS), "the listener heard the end")
        assertEquals(0, events.opens.get())
    }

    /** Takes every connection; [answer] runs on each, by default answering nothing. */
    private fun serve(answer: (Socket) -> Unit = {}) {
        thread(isDaemon = true, name = "stalling-relay") {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                accepted += socket
                runCatching { answer(socket) }
            }
        }
    }

    /** Answers the WebSocket upgrade (RFC 6455), then stays silent. */
    private fun acceptUpgrade(socket: Socket) {
        val input = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        val headers = generateSequence { input.readLine() }.takeWhile { it.isNotEmpty() }.toList()
        val key = headers.first { it.startsWith("Sec-WebSocket-Key:", ignoreCase = true) }.substringAfter(':').trim()
        val accept = Base64.getEncoder().encodeToString(
            MessageDigest.getInstance("SHA-1").digest((key + WEBSOCKET_GUID).toByteArray(Charsets.ISO_8859_1)),
        )
        val response = "HTTP/1.1 101 Switching Protocols\r\n" +
            "Upgrade: websocket\r\n" +
            "Connection: Upgrade\r\n" +
            "Sec-WebSocket-Accept: $accept\r\n\r\n"
        socket.getOutputStream().apply {
            write(response.toByteArray(Charsets.ISO_8859_1))
            flush()
        }
    }

    private data class Closed(val error: Throwable?)

    private class Events : CommunitySocketListener {
        val opened = CountDownLatch(1)
        val opens = AtomicInteger()
        val closed = LinkedBlockingQueue<Closed>()

        override fun onOpen() {
            opens.incrementAndGet()
            opened.countDown()
        }

        override fun onMessage(text: String) = Unit

        override fun onClosed(error: Throwable?) {
            closed += Closed(error)
        }
    }

    private companion object {
        const val HANDSHAKE_MS = 300L
        const val MARGIN_MS = 5_000L
        const val OPEN_HANDSHAKE_MS = 1_000L
        const val SILENCE_MS = 2_000L
        const val WEBSOCKET_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
    }
}
