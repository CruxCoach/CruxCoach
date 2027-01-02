package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.CommunityEndpoint
import com.cruxcoach.communityclient.CommunityMediaUrls
import com.cruxcoach.communityclient.MediaReadTokens
import com.cruxcoach.communityclient.MediaRef
import com.cruxcoach.communityclient.UnixClock
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The community's media client against a local server: the token only on media addresses of
 * the community, no redirect or repeat ever followed, every body checked, the token in no text.
 */
class CommunityMediaHttpTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val server = MockWebServer()
    private lateinit var endpoint: CommunityEndpoint
    private val clock = UnixClock { System.currentTimeMillis() / 1000 }
    private val signer = JvmTestSigner()
    private var signatures = 0
    private val counting = object : com.cruxcoach.communityclient.CommunitySigner {
        override val pubkey = signer.pubkey
        override suspend fun sign(event: com.cruxcoach.communityclient.UnsignedEvent) = signer.sign(event).also { signatures++ }
    }
    private var amber = false
    private lateinit var tokens: MediaReadTokens
    private lateinit var http: CommunityMediaHttp

    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + ByteArray(200) { it.toByte() }
    private val pngHash = sha256(png)

    @Before
    fun setUp() {
        server.start()
        endpoint = CommunityEndpoint("${server.hostName}:${server.port}", secure = false)
        tokens = MediaReadTokens(endpoint.host, counting, clock) { amber }
        http = CommunityMediaHttp(endpoint, tokens, allowInsecure = true)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    private fun ref(hash: String = pngHash, ext: String = "png") =
        requireNotNull(CommunityMediaUrls.parse("${endpoint.httpOrigin}/media/$hash.$ext", endpoint, allowInsecure = true))
    private fun ok(body: ByteArray, type: String = "image/png") = MockResponse().setResponseCode(200).setHeader("Content-Type", type).setBody(Buffer().write(body))

    @Test
    fun loadsAndChecksABlob_withTheReadTokenOnlyThere() = runBlocking<Unit> {
        server.enqueue(ok(png))
        assertContentEquals(png, http.bytes(ref(), "image/png", 1_000_000))
        val request = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("/media/$pngHash.png", request.path)
        assertEquals("GET", request.method)
        assertTrue(request.getHeader("Authorization")!!.startsWith("Nostr "))
        assertNull(request.getHeader("Cookie"))
        assertEquals(1, signatures)
    }

    @Test
    fun theAuthInterceptor_addsTheTokenOnlyToMediaAddresses() = runBlocking<Unit> {
        val header = tokens.header()!!
        val client = OkHttpClient.Builder().addInterceptor(MediaAuthInterceptor(http::isMediaUrl, tokens::currentHeader)).build()
        repeat(4) { server.enqueue(MockResponse().setResponseCode(204)) }
        for (path in listOf("/upload", "/media/$pngHash.png?x=1", "/api/invites")) {
            client.newCall(Request.Builder().url(server.url(path)).header("Authorization", "Nostr smuggled").build()).execute().close()
            val seen = server.takeRequest(1, TimeUnit.SECONDS)!!
            assertNull(seen.getHeader("Authorization"), path)
        }
        client.newCall(Request.Builder().url(server.url("/media/$pngHash.png")).build()).execute().close()
        assertEquals(header, server.takeRequest(1, TimeUnit.SECONDS)!!.getHeader("Authorization"))
    }

    @Test
    fun theMediaClient_refusesAnyOtherRequest_beforeItLeaves() {
        // Coil's own URL fetcher, or any code handed this client, gets nowhere: no tag, other path, other method.
        val requests = listOf(
            Request.Builder().url(server.url("/media/$pngHash.png")).build(),
            Request.Builder().url(server.url("/upload")).tag(MediaFetchTag::class.java, MediaFetchTag).build(),
            Request.Builder().url(server.url("/media/$pngHash.png")).head().tag(MediaFetchTag::class.java, MediaFetchTag).build(),
        )
        for (request in requests) assertFailsWith<MediaLoadException.NotAllowed> { http.client.newCall(request).execute() }
        assertEquals(0, server.requestCount)
        assertFailsWith<MediaLoadException.NotAllowed> {
            runBlocking { http.bytes(MediaRef("https://elsewhere.example/media/$pngHash.png", pngHash, "png"), "image/png", 1000) }
        }
        assertEquals(0, server.requestCount)
        assertEquals(0, signatures)
    }

    @Test
    fun neverFollowsARedirect_orRepeatsARequest() = runBlocking<Unit> {
        val other = sha256(byteArrayOf(1, 2, 3))
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/media/$other.png"))
        val redirect = assertFailsWith<MediaLoadException.Refused> { http.bytes(ref(), "image/png", 1000) }
        assertEquals(302, redirect.code)
        assertEquals(1, server.requestCount)
        server.enqueue(MockResponse().setResponseCode(307).setHeader("Location", "https://elsewhere.example/x"))
        assertFailsWith<MediaLoadException.Refused> { http.bytes(ref(), "image/png", 1000) }
        assertEquals(2, server.requestCount)
        // OkHttp repeats a 503 with "Retry-After: 0" by itself; this client does not.
        server.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After", "0"))
        server.enqueue(ok(png))
        assertEquals(503, assertFailsWith<MediaLoadException.Refused> { http.bytes(ref(), "image/png", 1000) }.code)
        assertEquals(3, server.requestCount)
        // The 200 queued behind it is still there for the next load: nothing repeated the request.
        assertContentEquals(png, http.bytes(ref(), "image/png", 1000))
        assertEquals(4, server.requestCount)
        // A partial answer is no blob either.
        server.enqueue(MockResponse().setResponseCode(206).setHeader("Content-Type", "image/png").setBody(Buffer().write(png)))
        assertFailsWith<MediaLoadException.Refused> { http.bytes(ref(), "image/png", 1000) }
    }

    @Test
    fun aBodyThatDoesNotMatchItsHash_isRefused_andLeavesNoFile() = runBlocking<Unit> {
        val tampered = png.copyOf().also { it[100] = 0x7F }
        server.enqueue(ok(tampered))
        assertFailsWith<MediaLoadException.Corrupt> { http.bytes(ref(), "image/png", 1_000_000) }
        server.enqueue(ok(tampered, "video/mp4"))
        val target = temp.newFile("download.mp4")
        assertFailsWith<MediaLoadException.Corrupt> { http.toFile(ref(ext = "mp4"), "video/mp4", 1_000_000, target) }
        assertFalse(target.exists())
    }

    @Test
    fun aTypeOtherThanAnnounced_isRefused() = runBlocking<Unit> {
        server.enqueue(ok(png, "image/svg+xml"))
        assertFailsWith<MediaLoadException.Corrupt> { http.bytes(ref(), "image/png", 1_000_000) }
        server.enqueue(ok(png, "text/html"))
        assertFailsWith<MediaLoadException.Corrupt> { http.bytes(ref(), "image/png", 1_000_000) }
        // A file is never decoded: its type need not match, its hash must.
        server.enqueue(ok(png, "application/octet-stream"))
        assertContentEquals(png, http.bytes(ref(ext = "bin"), null, 1_000_000))
    }

    @Test
    fun tooLarge_isRefusedWhileReading() = runBlocking<Unit> {
        server.enqueue(ok(png))
        assertFailsWith<MediaLoadException.TooLarge> { http.bytes(ref(), "image/png", 100) }
        server.enqueue(ok(png).setChunkedBody(Buffer().write(png), 16))
        assertFailsWith<MediaLoadException.TooLarge> { http.bytes(ref(), "image/png", 100) }
    }

    @Test
    fun aRefusedToken_isSignedAgainForTheNextLoad() = runBlocking<Unit> {
        server.enqueue(MockResponse().setResponseCode(401))
        assertEquals(401, assertFailsWith<MediaLoadException.Refused> { http.bytes(ref(), "image/png", 1000) }.code)
        server.enqueue(ok(png))
        assertContentEquals(png, http.bytes(ref(), "image/png", 1000))
        assertEquals(2, signatures)
        val first = server.takeRequest()!!.getHeader("Authorization")
        val second = server.takeRequest()!!.getHeader("Authorization")
        assertTrue(first != second)
    }

    @Test
    fun amber_imagesWaitForTheTap_noRequestNoSignature() = runBlocking<Unit> {
        amber = true
        assertFailsWith<MediaLoadException.NeedsApproval> { http.bytes(ref(), "image/png", 1000) }
        assertEquals(0, server.requestCount)
        assertEquals(0, signatures)
        assertTrue(tokens.approve())
        server.enqueue(ok(png))
        assertContentEquals(png, http.bytes(ref(), "image/png", 1000))
        assertEquals(1, signatures)
    }

    @Test
    fun theTokenAppearsInNoTextOrException() = runBlocking<Unit> {
        val failures = mutableListOf<Throwable>()
        server.enqueue(ok(png))
        http.bytes(ref(), "image/png", 1000)
        val token = server.takeRequest()!!.getHeader("Authorization")!!.removePrefix("Nostr ")
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/media/x"))
        server.enqueue(ok(png.copyOf().also { it[9] = 0x55 }))
        server.enqueue(ok(png, "text/html"))
        server.enqueue(ok(png))
        repeat(4) { n -> runCatching { http.bytes(ref(), "image/png", if (n == 3) 10 else 1000) }.exceptionOrNull()?.let(failures::add) }
        runCatching { http.client.newCall(Request.Builder().url(server.url("/upload")).build()).execute() }.exceptionOrNull()?.let(failures::add)
        assertEquals(5, failures.size)
        val texts = failures.flatMap { listOf(it.message.orEmpty(), it.toString(), it.stackTraceToString()) } + listOf(tokens.toString(), http.toString())
        for (text in texts) {
            assertFalse(text.contains(token), text)
            assertFalse(text.contains("Nostr "), text)
        }
    }

    @Test
    fun diskCache_keepsCheckedBlobs_dropsTheOldest_andWipes() {
        val dir = File(temp.root, "community-media/community.example")
        val cache = MediaDiskCache(dir, maxBytes = 1_000)
        val a = ByteArray(400) { 1 }
        val b = ByteArray(400) { 2 }
        val c = ByteArray(400) { 3 }
        cache.put(sha256(a), a)
        File(dir, "blobs/${sha256(a)}").setLastModified(1_000)
        cache.put(sha256(b), b)
        File(dir, "blobs/${sha256(b)}").setLastModified(2_000)
        assertContentEquals(a, cache.get(sha256(a)))
        // a was just read: b is now the oldest and goes when c comes.
        cache.put(sha256(c), c)
        assertNull(cache.get(sha256(b)))
        assertContentEquals(a, cache.get(sha256(a)))
        assertContentEquals(c, cache.get(sha256(c)))
        // A blob changed on disk is never handed out.
        File(dir, "blobs/${sha256(c)}").writeBytes(b)
        assertNull(cache.get(sha256(c)))
        assertFalse(File(dir, "blobs/${sha256(c)}").exists())
        // Names that are not hashes are never read or written.
        cache.put("../evil", a)
        assertNull(cache.get("../evil"))
        assertFalse(File(dir, "evil").exists())
        cache.newDownload("mp4").writeBytes(a)
        cache.wipe()
        assertFalse(dir.exists())
    }

    @Test
    fun inMemory_aKnownLengthIsReadIntoOneArray_andMustBeExact() {
        val body = ByteArray(700_000) { (it % 253).toByte() }
        val (bytes, hash) = readHashed(body.inputStream(), body.size.toLong(), 1_000_000)
        assertContentEquals(body, bytes)
        assertEquals(sha256(body), hash)
        // Shorter or longer than announced: refused, never padded or cut.
        assertFailsWith<MediaLoadException.Corrupt> { readHashed(body.inputStream(), body.size + 10L, 1_000_000) }
        assertFailsWith<MediaLoadException.Corrupt> { readHashed(body.inputStream(), body.size - 10L, 1_000_000) }
        // Without a length: read in pieces, joined once; the cap still holds.
        val (pieces, piecesHash) = readHashed(body.inputStream(), -1, 1_000_000)
        assertContentEquals(body, pieces)
        assertEquals(sha256(body), piecesHash)
        assertFailsWith<MediaLoadException.TooLarge> { readHashed(body.inputStream(), -1, 600_000) }
        assertContentEquals(ByteArray(0), readHashed(ByteArray(0).inputStream(), -1, 10).first)
    }

    @Test
    fun inMemory_aBodyWithoutLength_isCheckedLikeAnyOther() = runBlocking<Unit> {
        // Chunked: no Content-Length.
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "image/png").setChunkedBody(Buffer().write(png), 64))
        assertContentEquals(png, http.bytes(ref(), "image/png", 1000))
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "image/png").setChunkedBody(Buffer().write(png), 64))
        assertFailsWith<MediaLoadException.TooLarge> { http.bytes(ref(), "image/png", 100) }
    }
}
