package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.CommunityEndpoint
import com.cruxcoach.communityclient.CommunityInvite
import com.cruxcoach.communityclient.JoinRedirect
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull

/**
 * `/join` over real HTTP against a local fake server: only a 302 to exactly the host's invite
 * address gives a code, a 503 means paused, and no redirect is ever followed (the server counts
 * the requests). The codes are made up.
 */
class CommunityInviteFetcherTest {
    private lateinit var server: MockWebServer
    private lateinit var endpoint: CommunityEndpoint
    private val fetcher = CommunityInviteFetcher(allowInsecure = true)
    private val code = "v2." + "Qz7_-".repeat(8) + "abc"

    /** The answer to `/join`; any other path (a followed redirect) gets a plain 200 and shows in the count. */
    @Volatile
    private var next: MockResponse = MockResponse().setResponseCode(500)

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (request.path == "/join") next else MockResponse().setResponseCode(200).setBody("followed")
        }
        server.start()
        endpoint = CommunityEndpoint("127.0.0.1:${server.port}", secure = false)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private val origin get() = "http://127.0.0.1:${server.port}"

    private fun answer(status: Int, location: String? = null, vararg more: Pair<String, String>): MockResponse =
        MockResponse().setResponseCode(status).apply {
            location?.let { setHeader("Location", it) }
            more.forEach { (name, value) -> addHeader(name, value) }
        }

    private fun fetch(response: MockResponse): JoinRedirect {
        next = response
        return runBlocking { fetcher.fetch(endpoint) }
    }

    @Test
    fun aRedirectToTheInviteAddress_givesTheCode_withoutFollowingIt() {
        val found = assertIs<JoinRedirect.Invite>(fetch(answer(302, "$origin/invite/$code")))
        assertEquals(CommunityInvite(endpoint, code), found.invite)
        assertEquals(1, server.requestCount, "the redirect was not followed")
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/join", request.path)
        assertNull(request.getHeader("Cookie"))
        assertNull(request.getHeader("Authorization"))
    }

    @Test
    fun anyOtherRedirect_isRefused_andNeverFollowed() {
        val wrong = listOf(
            "https://evil.example/invite/$code",
            "http://evil.example/invite/$code",
            "https://127.0.0.1:${server.port}/invite/$code",
            "http://127.0.0.1:${server.port + 1}/invite/$code",
            "$origin/elsewhere/$code",
            "$origin/invite/$code?ref=x",
            "$origin/invite/$code#x",
            "$origin/invite/v1.${code.drop(3)}",
            "$origin/invite/${code}Z",
            "/invite/$code",
        )
        for (location in wrong) {
            assertEquals(JoinRedirect.Refused(302), fetch(answer(302, location)), location)
        }
        assertEquals(JoinRedirect.Refused(302), fetch(answer(302)), "no Location")
        assertEquals(
            JoinRedirect.Refused(302),
            fetch(MockResponse().setResponseCode(302).addHeader("Location", "$origin/invite/$code").addHeader("Location", "$origin/invite/$code")),
            "two Locations",
        )
        assertEquals(wrong.size + 2, server.requestCount, "one request each, nothing followed")
    }

    @Test
    fun otherStatuses_areRefused_and503IsPaused() {
        val good = "$origin/invite/$code"
        for (status in listOf(200, 301, 303, 307, 308, 404, 429, 500, 502, 504)) {
            assertEquals(JoinRedirect.Refused(status), fetch(answer(status, good)), "HTTP $status")
        }
        assertEquals(JoinRedirect.Paused, fetch(answer(503)))
        assertEquals(11, server.requestCount, "no status was followed")
    }

    @Test
    fun cookiesAreNeitherKeptNorSent() {
        fetch(answer(302, "$origin/invite/$code", "Set-Cookie" to "session=abc; Path=/"))
        fetch(answer(302, "$origin/invite/$code"))
        server.takeRequest()
        assertNull(server.takeRequest().getHeader("Cookie"))
    }

    @Test
    fun plainHttp_isRefusedOutsideTests_withoutARequest() {
        val app = CommunityInviteFetcher()
        assertEquals(JoinRedirect.Refused(0), runBlocking { app.fetch(endpoint) })
        assertEquals(0, server.requestCount)
    }

    @Test
    fun aServerThatDoesNotAnswer_isAnIoError_withoutTheCode() {
        // Reads the request, then hangs up without an answer (the dispatcher cannot refuse at the start).
        next = MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
        val error = assertFailsWith<java.io.IOException> { runBlocking { fetcher.fetch(endpoint) } }
        assertFalse(code in error.toString())
    }

    @Test
    fun theCode_isInNoTextOfTheResult() {
        val found = fetch(answer(302, "$origin/invite/$code"))
        assertFalse(code in found.toString(), found.toString())
        assertFalse(code in (found as JoinRedirect.Invite).invite.toString())
    }
}
