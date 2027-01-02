package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.CommunityEndpoint
import com.cruxcoach.communityclient.CommunityEvent
import com.cruxcoach.communityclient.CommunitySigner
import com.cruxcoach.communityclient.MediaKind
import com.cruxcoach.communityclient.MediaUploadException
import com.cruxcoach.communityclient.OutgoingAttachment
import com.cruxcoach.communityclient.UnixClock
import com.cruxcoach.communityclient.UnsignedEvent
import com.cruxcoach.communityclient.UploadSignException
import com.cruxcoach.communityclient.UploadedBlob
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The upload client against a local server: one `PUT /upload` with its own token and the hash
 * header, nothing else and nowhere else, no redirect followed, the answer's address taken only
 * for the same host and hash, every failure a relay-style reason without the token.
 */
class CommunityMediaUploadTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val server = MockWebServer()
    private val other = MockWebServer()
    private lateinit var endpoint: CommunityEndpoint
    private lateinit var files: OutgoingFiles
    private var now = 1_765_000_000L
    private val waited = mutableListOf<Long>()
    private val signer = JvmTestSigner.fromHex("7f3c1e9a5b2d4c6e8f0a1b3c5d7e9f1a2b4c6d8e0f1a3b5c7d9e1f2a4b6c8d0e")
    private val signed = mutableListOf<UnsignedEvent>()
    private var refuse = false
    private var silent = false
    private val counting = object : CommunitySigner {
        override val pubkey = signer.pubkey
        override suspend fun sign(event: UnsignedEvent): CommunityEvent {
            if (refuse) error("refused in Amber")
            if (silent) throw com.cruxcoach.communityclient.SignerNoAnswerException()
            signed += event
            return signer.sign(event)
        }
    }

    private val bytes = ByteArray(200_000) { (it * 31 % 251).toByte() }
    private val hash = sha256(bytes)

    @Before
    fun setUp() {
        server.start()
        other.start()
        endpoint = CommunityEndpoint("${server.hostName}:${server.port}", secure = false)
        files = OutgoingFiles(temp.newFolder("outgoing"))
    }

    @After
    fun tearDown() {
        server.shutdown()
        other.shutdown()
    }

    private fun sha256(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    private fun prepared(kind: MediaKind = MediaKind.FILE, mime: String = "application/pdf"): OutgoingAttachment {
        val file = files.newFile(if (kind == MediaKind.IMAGE) "jpg" else "bin")
        file.writeBytes(bytes)
        return OutgoingAttachment(file.name, kind, mime, bytes.size.toLong(), hash, filename = "plan.pdf".takeIf { kind == MediaKind.FILE })
    }

    private fun client(at: CommunityEndpoint = endpoint, pause: suspend (Long) -> Unit = { waited += it }) =
        CommunityMediaUpload(at, counting, UnixClock { now }, files, allowInsecure = true, pause = pause)

    private fun descriptor(url: String = "${endpoint.httpOrigin}/media/$hash.pdf", sha: String = hash, size: Long = bytes.size.toLong(), type: String = "application/pdf") =
        """{"url":"$url","sha256":"$sha","size":$size,"type":"$type","uploaded":$now}"""

    private fun ok(body: String) = MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(body)

    @Test
    fun putsTheFileToUpload_withItsOwnTokenAndTheHashHeader() = runBlocking<Unit> {
        server.enqueue(ok(descriptor()))
        val shares = mutableListOf<Float>()
        val blob = client().upload(prepared()) { shares += it }
        assertEquals(UploadedBlob("${endpoint.httpOrigin}/media/$hash.pdf", "application/pdf", bytes.size.toLong()), blob)

        val request = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("PUT", request.method)
        assertEquals("/upload", request.path)
        assertEquals(hash, request.getHeader("X-SHA-256"))
        assertEquals("application/octet-stream", request.getHeader("Content-Type"), "a file goes as plain bytes, as the phone app sends it")
        assertNull(request.getHeader("Cookie"))
        assertContentEquals(bytes, request.body.readByteArray())

        val header = request.getHeader("Authorization")!!
        assertTrue(header.startsWith("Nostr "))
        val token = Json.parseToJsonElement(String(Base64.getDecoder().decode(header.removePrefix("Nostr ")))).jsonObject
        assertEquals(24242, token["kind"]!!.jsonPrimitive.content.toInt())
        val tags = token["tags"]!!.jsonArray.map { t -> t.jsonArray.map { it.jsonPrimitive.content } }
        val createdAt = token["created_at"]!!.jsonPrimitive.content.toLong()
        assertEquals(now - 5, createdAt)
        assertEquals(listOf(listOf("t", "upload"), listOf("x", hash), listOf("expiration", "${createdAt + 60}"), listOf("server", endpoint.host)), tags)
        assertEquals(signer.pubkey, token["pubkey"]!!.jsonPrimitive.content)

        // Progress up to the whole file, in steps.
        assertTrue(shares.size >= 3 && shares.last() == 1f && shares.zipWithNext().all { (a, b) -> b >= a })
        assertEquals(1, server.requestCount)
    }

    @Test
    fun anImage_goesWithItsType_andItsAnswerMustSayTheSame() = runBlocking<Unit> {
        server.enqueue(ok(descriptor(url = "${endpoint.httpOrigin}/media/$hash.jpg", type = "image/jpeg")))
        val blob = client().upload(prepared(MediaKind.IMAGE, "image/jpeg")) {}
        assertEquals("image/jpeg", blob.mime)
        assertEquals("image/jpeg", server.takeRequest(1, TimeUnit.SECONDS)!!.getHeader("Content-Type"))

        server.enqueue(ok(descriptor(url = "${endpoint.httpOrigin}/media/$hash.png", type = "image/png")))
        assertFailsWith<MediaUploadException> { client().upload(prepared(MediaKind.IMAGE, "image/jpeg")) {} }
    }

    @Test
    fun theAnswersAddress_countsOnlyForTheSameHostAndHash() = runBlocking<Unit> {
        val bad = listOf(
            descriptor(url = "${other.url("/media/$hash.pdf")}".trimEnd('/')),
            descriptor(url = "${endpoint.httpOrigin}/media/${"0".repeat(64)}.pdf"),
            descriptor(url = "${endpoint.httpOrigin}/blobs/$hash.pdf"),
            descriptor(url = "${endpoint.httpOrigin}/media/$hash.pdf?download=1"),
            descriptor(sha = "0".repeat(64)),
            descriptor(size = 1),
            """{"url":"${endpoint.httpOrigin}/media/$hash.pdf"}""",
            "not json",
            "[]",
        )
        for (body in bad) {
            server.enqueue(ok(body))
            val e = assertFailsWith<MediaUploadException>(body) { client().upload(prepared()) {} }
            assertEquals("invalid: upload answer", e.reason)
        }
        assertEquals(0, other.requestCount)
    }

    @Test
    fun aRedirect_isNeverFollowed_andTheTokenGoesNowhereElse() = runBlocking<Unit> {
        server.enqueue(MockResponse().setResponseCode(307).setHeader("Location", other.url("/upload").toString()))
        val e = assertFailsWith<MediaUploadException> { client().upload(prepared()) {} }
        assertEquals("invalid: upload redirected (307)", e.reason)
        assertEquals(1, server.requestCount)
        assertEquals(0, other.requestCount)
    }

    @Test
    fun theGuard_letsThroughOnlyTheOwnPutToUpload() = runBlocking<Unit> {
        val upload = client()
        server.enqueue(MockResponse().setResponseCode(204))
        for (request in listOf(
            okhttp3.Request.Builder().url(server.url("/upload")).put(ByteArray(1).toRequestBody()).build(),
            okhttp3.Request.Builder().url(server.url("/media/upload")).put(ByteArray(1).toRequestBody()).tag(UploadTag::class.java, UploadTag).build(),
            okhttp3.Request.Builder().url(server.url("/upload")).get().tag(UploadTag::class.java, UploadTag).build(),
            okhttp3.Request.Builder().url(other.url("/upload")).put(ByteArray(1).toRequestBody()).tag(UploadTag::class.java, UploadTag).build(),
        )) {
            assertFailsWith<UploadBlockedException> { upload.client.newCall(request).execute() }
        }
        assertEquals(0, server.requestCount)
        assertEquals(0, other.requestCount)
    }

    @Test
    fun failures_becomeRelayStyleReasons_withoutTheToken() = runBlocking<Unit> {
        val cases = mapOf(
            401 to "invalid:", 403 to "restricted:", 413 to "invalid:", 415 to "invalid:", 422 to "invalid:",
            429 to "rate-limited:", 503 to "offline: not sent", 500 to "error:",
        )
        for ((code, prefix) in cases) {
            // "Slow down" is tried three times in all (see below), every other answer once.
            repeat(if (code == 429) 3 else 1) {
                server.enqueue(MockResponse().setResponseCode(code).setHeader("Retry-After", "0").setBody("""{"error":"no"}"""))
            }
            val e = assertFailsWith<MediaUploadException> { client().upload(prepared()) {} }
            assertTrue(e.reason.startsWith(prefix), "$code -> ${e.reason}")
            assertFalse(e.reason.contains("Nostr") || e.reason.contains("eyJ"), e.reason)
        }
        assertEquals(cases.size + 2, server.requestCount, "no request repeated but after 429, also not after 503 with Retry-After")

        // The server gone: not sent, so sending again is safe.
        val gone = MockWebServer().apply { start() }
        val closed = CommunityEndpoint("${gone.hostName}:${gone.port}", secure = false)
        gone.shutdown()
        val down = assertFailsWith<MediaUploadException> { client(closed).upload(prepared()) {} }
        assertEquals("offline: not sent: upload", down.reason)
    }

    /**
     * "Slow down" (Buzz: more than two uploads at a time per key, or the per-minute cap) is
     * tried again after a pause, with the same token while it has time left: Amber asks once.
     */
    @Test
    fun slowDown_isTriedAgainAfterAPause_withTheSameTokenWhileItIsGood() = runBlocking<Unit> {
        server.enqueue(MockResponse().setResponseCode(429))
        server.enqueue(ok(descriptor()))
        val blob = client().upload(prepared()) {}
        assertEquals("${endpoint.httpOrigin}/media/$hash.pdf", blob.url)
        assertEquals(listOf(CommunityMediaUpload.RATE_LIMIT_PAUSES_MS[0]), waited)
        assertEquals(1, signed.size, "one token for both tries")
        val (first, second) = List(2) { server.takeRequest(1, TimeUnit.SECONDS)!! }
        assertEquals(first.getHeader("Authorization"), second.getHeader("Authorization"))
        assertContentEquals(bytes, second.body.readByteArray(), "the whole file again")

        // A token near its end is not sent again: the next try signs a new one.
        waited.clear()
        signed.clear()
        server.enqueue(MockResponse().setResponseCode(429))
        server.enqueue(MockResponse().setResponseCode(429))
        server.enqueue(ok(descriptor()))
        client(pause = { waited += it; now += 30 }).upload(prepared()) {}
        assertEquals(CommunityMediaUpload.RATE_LIMIT_PAUSES_MS, waited)
        assertEquals(2, signed.size, "35 s after the first token's time it is still good, 65 s after it is not")
        val tokens = List(3) { server.takeRequest(1, TimeUnit.SECONDS)!!.getHeader("Authorization") }
        assertEquals(tokens[0], tokens[1])
        assertTrue(tokens[2] != tokens[1])
    }

    @Test
    fun aRefusedToken_sendsNothing() = runBlocking<Unit> {
        refuse = true
        assertEquals(false, assertFailsWith<UploadSignException> { client().upload(prepared()) {} }.noAnswer)
        refuse = false
        silent = true
        assertEquals(true, assertFailsWith<UploadSignException> { client().upload(prepared()) {} }.noAnswer)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun aGoneFile_orAPlainHttpServer_sendsNothing() = runBlocking<Unit> {
        val gone = prepared().also { files.fileOf(it.localName)!!.delete() }
        assertEquals("invalid: the prepared file is gone", assertFailsWith<MediaUploadException> { client().upload(gone) {} }.reason)
        val strict = CommunityMediaUpload(endpoint, counting, UnixClock { now }, files)
        assertFailsWith<MediaUploadException> { strict.upload(prepared()) {} }
        assertEquals(0, server.requestCount)
        assertTrue(signed.isEmpty(), "nothing signed for an upload that cannot go")
    }

    @Test
    fun sent_deletesThePreparedFiles() {
        val a = prepared()
        val b = prepared()
        client().sent(listOf(a))
        assertFalse(files.fileOf(a.localName)!!.exists())
        assertTrue(files.fileOf(b.localName)!!.exists())
        assertTrue(client().toString().contains(endpoint.host) && !client().toString().contains("Nostr"))
    }
}
