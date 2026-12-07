package com.cruxcoach.android.communityclient

import android.app.Application
import android.graphics.Bitmap
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import coil.memory.MemoryCache
import coil.request.SuccessResult
import com.cruxcoach.communityclient.CommunityEndpoint
import com.cruxcoach.communityclient.CommunityMediaUrls
import com.cruxcoach.communityclient.MediaAttachment
import com.cruxcoach.communityclient.MediaKind
import com.cruxcoach.communityclient.MediaReadTokens
import com.cruxcoach.communityclient.UnixClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The community's media on the phone: private rooms in memory only, a wipe that leaves nothing, checked images only. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CommunityMediaStoreTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val endpoint = CommunityEndpoint("community.cruxcoach.org")
    private val clock = UnixClock { System.currentTimeMillis() / 1000 }
    private val signer = JvmTestSigner()
    private val dir by lazy { File(temp.root, "community-media/community.cruxcoach.org") }

    private fun tokens(amber: Boolean = false) = MediaReadTokens(endpoint.host, signer, clock) { amber }

    private fun store(network: MediaNetwork, tokens: MediaReadTokens = tokens()) =
        CommunityMediaStore(context, endpoint, tokens, network, MediaDiskCache(dir), CoroutineScope(Job()), allowHardware = false)

    private fun attachment(hash: String, ext: String, kind: MediaKind, mime: String?) = MediaAttachment(
        requireNotNull(CommunityMediaUrls.parse("https://community.cruxcoach.org/media/$hash.$ext", endpoint)), kind, mime,
    )

    private fun files() = if (dir.exists()) dir.walkTopDown().filter { it.isFile }.toList() else emptyList()

    @Test
    fun privateRoomMedia_neverReachTheDisk() = runBlocking<Unit> {
        val network = FakeMediaNetwork()
        val hash = network.add(MediaFixtures.wall)
        val pdf = network.add("%PDF-1.4 plan".encodeToByteArray())
        val store = store(network)
        val image = attachment(hash, "png", MediaKind.IMAGE, "image/png")
        assertContentEquals(MediaFixtures.wall, store.imageBytes(image.ref, "image/png", privateRoom = true).first)
        // Again (the viewer): from memory, not from the server.
        assertContentEquals(MediaFixtures.wall, store.imageBytes(image.ref, "image/png", privateRoom = true).first)
        assertEquals(1, network.requests)
        val body = store.download(attachment(pdf, "pdf", MediaKind.FILE, "application/pdf"), privateRoom = true)
        assertIs<MediaBody.InMemory>(body)
        assertTrue(files().isEmpty(), "nothing on disk: ${files()}")
    }

    @Test
    fun openRoomImages_areKeptOnDisk_andServedWithoutTheServer() = runBlocking<Unit> {
        val network = FakeMediaNetwork()
        val hash = network.add(MediaFixtures.board)
        val ref = attachment(hash, "png", MediaKind.IMAGE, "image/png").ref
        store(network).imageBytes(ref, "image/png", privateRoom = false)
        assertTrue(File(dir, "blobs/$hash").isFile)
        val offline = FakeMediaNetwork()
        val (bytes, _) = store(offline).imageBytes(ref, "image/png", privateRoom = false)
        assertContentEquals(MediaFixtures.board, bytes)
        assertEquals(0, offline.requests)
    }

    @Test
    fun downloads_goToTheCommunityFolder_andAreDeletedAfterUse() = runBlocking<Unit> {
        val network = FakeMediaNetwork()
        val video = network.add(ByteArray(3000) { (it % 251).toByte() })
        val store = store(network)
        val body = assertIs<MediaBody.OnDisk>(store.download(attachment(video, "mp4", MediaKind.VIDEO, "video/mp4"), privateRoom = false))
        assertEquals(File(dir, "downloads"), body.file.parentFile)
        store.release(body)
        assertFalse(body.file.exists())
        // A failed download leaves nothing behind.
        network.corrupt += video
        assertFailsWith<MediaLoadException.Corrupt> { store.download(attachment(video, "mp4", MediaKind.VIDEO, "video/mp4"), privateRoom = false) }
        assertTrue(File(dir, "downloads").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun wipe_removesFiles_memoryAndToken() = runBlocking<Unit> {
        val network = FakeMediaNetwork()
        val open = network.add(MediaFixtures.wall)
        val private = network.add(MediaFixtures.chalk)
        val tokens = tokens()
        val store = store(network, tokens)
        store.imageBytes(attachment(open, "png", MediaKind.IMAGE, "image/png").ref, "image/png", privateRoom = false)
        store.imageBytes(attachment(private, "png", MediaKind.IMAGE, "image/png").ref, "image/png", privateRoom = true)
        val memory = assertNotNull(store.imageLoader.memoryCache)
        memory[MemoryCache.Key("community-media:$open")] = MemoryCache.Value(Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888))
        assertNotNull(tokens.header())
        assertTrue(files().isNotEmpty())

        store.wipe()
        assertFalse(dir.exists())
        assertEquals(0, memory.size)
        assertNull(tokens.currentHeader())
        // The private image is gone from memory too: it has to come from the server again.
        val before = network.requests
        store.imageBytes(attachment(private, "png", MediaKind.IMAGE, "image/png").ref, "image/png", privateRoom = true)
        assertEquals(before + 1, network.requests)
    }

    @Test
    fun aBodyThatIsNoImageOfItsType_isNeverDecoded() = runBlocking<Unit> {
        val network = FakeMediaNetwork()
        val svg = network.add("<svg xmlns=\"http://www.w3.org/2000/svg\"/>".encodeToByteArray())
        val store = store(network)
        assertFailsWith<MediaLoadException.Corrupt> { store.imageBytes(attachment(svg, "png", MediaKind.IMAGE, "image/png").ref, "image/png", false) }
        assertFalse(File(dir, "blobs/$svg").exists())
        // A JPEG named PNG by its imeta: refused as well.
        val jpeg = network.add(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3))
        assertFailsWith<MediaLoadException.Corrupt> { store.imageBytes(attachment(jpeg, "png", MediaKind.IMAGE, "image/png").ref, "image/png", false) }
    }

    /** Coil resumes on the main thread: enqueue, then let the paused main looper run until the request ends. */
    private fun load(store: CommunityMediaStore, request: coil.request.ImageRequest): coil.request.ImageResult {
        val job = store.imageLoader.enqueue(request).job
        val deadline = System.currentTimeMillis() + 10_000
        while (!job.isCompleted && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        assertTrue(job.isCompleted, "the image request ended")
        return runBlocking { job.await() }
    }

    @Test
    fun theImageLoader_drawsThroughTheStore() {
        val network = FakeMediaNetwork()
        val hash = network.add(MediaFixtures.volumes)
        val store = store(network)
        val ref = attachment(hash, "png", MediaKind.IMAGE, "image/png").ref
        assertIs<SuccessResult>(load(store, store.imageRequest(ref, "image/png", false, 120, 120, "1")))
        assertEquals(1, network.requests)
        network.corrupt += hash
        File(dir, "blobs/$hash").delete()
        store.imageLoader.memoryCache?.clear()
        val failed = assertIs<coil.request.ErrorResult>(load(store, store.imageRequest(ref, "image/png", false, 120, 120, "2")))
        assertEquals(MediaProblem.CORRUPT, problemOf(failed.throwable))
    }

    @Test
    fun aTapOnAVideo_asksAmberOnce_thenLoads() = runBlocking<Unit> {
        var signatures = 0
        val counting = object : com.cruxcoach.communityclient.CommunitySigner {
            override val pubkey = signer.pubkey
            override suspend fun sign(event: com.cruxcoach.communityclient.UnsignedEvent) = signer.sign(event).also { signatures++ }
        }
        val tokens = MediaReadTokens(endpoint.host, counting, clock) { true }
        val network = FakeMediaNetwork(tokens)
        val video = network.add(ByteArray(500) { 7 })
        val image = network.add(MediaFixtures.chalk)
        val store = store(network, tokens)
        // An image alone never asks.
        assertFailsWith<MediaLoadException.NeedsApproval> { store.imageBytes(attachment(image, "png", MediaKind.IMAGE, "image/png").ref, "image/png", false) }
        assertEquals(0, signatures)
        val body = store.downloadApproving(attachment(video, "mp4", MediaKind.VIDEO, "video/mp4"), privateRoom = true)
        assertIs<MediaBody.InMemory>(body)
        assertEquals(1, signatures)
        store.imageBytes(attachment(image, "png", MediaKind.IMAGE, "image/png").ref, "image/png", false)
        assertEquals(1, signatures)
    }

    @Test
    fun closingTheClient_keepsTheDiskCache_dropsDownloads() = runBlocking<Unit> {
        val network = FakeMediaNetwork()
        val hash = network.add(MediaFixtures.poster)
        val file = network.add(ByteArray(100) { 1 })
        val store = store(network)
        store.imageBytes(attachment(hash, "png", MediaKind.IMAGE, "image/png").ref, "image/png", false)
        val body = assertIs<MediaBody.OnDisk>(store.download(attachment(file, "bin", MediaKind.FILE, null), false))
        store.close()
        assertTrue(File(dir, "blobs/$hash").isFile)
        assertFalse(body.file.exists())
        // And a forgotten community's folder goes even without an open store.
        CommunityMediaStore.wipeDisk(context, endpoint)
        assertFalse(CommunityMediaStore.dirFor(context, endpoint).exists())
    }
}
