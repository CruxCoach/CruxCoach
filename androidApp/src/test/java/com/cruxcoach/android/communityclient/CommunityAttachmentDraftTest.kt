package com.cruxcoach.android.communityclient

import android.app.Application
import androidx.lifecycle.SavedStateHandle
import com.cruxcoach.communityclient.CommunityClient
import com.cruxcoach.communityclient.CommunityEndpoint
import com.cruxcoach.communityclient.CommunityHttp
import com.cruxcoach.communityclient.HttpResult
import com.cruxcoach.communityclient.MediaKind
import com.cruxcoach.communityclient.MentionCandidate
import com.cruxcoach.communityclient.OutgoingAttachment
import com.cruxcoach.communityclient.OutgoingMessage
import com.cruxcoach.communityclient.OutgoingState
import com.cruxcoach.communityclient.UploadedBlob
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The composer's picks in the view model: prepared off the main thread, kept in the saved state
 * as local names only, rebuilt from it after the app ended, and the files deleted when removed or
 * left behind; a failed message's attachments come back. Plus the unsent drafts with attachments.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CommunityAttachmentDraftTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val files by lazy { OutgoingFiles(File(temp.root, "outgoing")) }
    private val preparer by lazy { MediaPreparer(files) }
    private val pdf = "%PDF-1.7\n".toByteArray() + ByteArray(3_000) { (it % 89).toByte() }

    private fun TestScope.draft(saved: SavedStateHandle = SavedStateHandle()) =
        AttachmentDraft(preparer, files, saved, "picked", this, StandardTestDispatcher(testScheduler))

    private fun facts(name: String = "Hallenplan.pdf", size: Long? = null) = { FileFacts(name, "application/pdf", size) }

    @Test
    fun aPick_isPreparing_thenReady_andSavedAsItsLocalNameOnly() = runTest {
        val saved = SavedStateHandle()
        val d = draft(saved)
        d.addFile({ ByteArrayInputStream(pdf) }, facts())
        assertTrue(d.state.value.preparing)
        advanceUntilIdle()
        val ready = d.state.value.ready.single()
        assertEquals("Hallenplan.pdf", ready.filename)
        assertFalse(d.state.value.preparing)
        val flat = saved.get<ArrayList<String>>("picked")!!
        assertEquals(ready.localName, flat[0])
        assertTrue(flat.none { it.startsWith("content:") || it.startsWith("/") }, "no content address, no path: $flat")

        // The app ended: a new view model gets the same pick back from the saved state.
        val again = draft(saved)
        assertEquals(listOf(ready), again.state.value.ready)
    }

    @Test
    fun aPickWhoseFileIsGone_doesNotComeBack() = runTest {
        val saved = SavedStateHandle()
        val d = draft(saved)
        d.addFile({ ByteArrayInputStream(pdf) }, facts())
        advanceUntilIdle()
        files.dir.listFiles()!!.forEach { it.delete() }
        assertTrue(draft(saved).state.value.items.isEmpty())
    }

    @Test
    fun remove_deletesTheFile_takeLeavesItForTheUpload_putBackBringsItBack() = runTest {
        val d = draft()
        d.addFile({ ByteArrayInputStream(pdf) }, facts("a.pdf"))
        d.addFile({ ByteArrayInputStream(pdf) }, facts("b.pdf"))
        advanceUntilIdle()
        val (a, b) = d.state.value.ready
        d.remove(a.localName)
        assertFalse(files.fileOf(a.localName)!!.exists())
        val taken = d.take()
        assertEquals(listOf(b), taken)
        assertTrue(d.state.value.items.isEmpty())
        assertTrue(files.fileOf(b.localName)!!.exists(), "the upload still needs it")
        val uploaded = b.copy(uploaded = UploadedBlob("https://community.example.org/media/${b.sha256}.pdf", "application/pdf", b.size))
        assertTrue(d.putBack(listOf(uploaded)))
        assertEquals(listOf(uploaded), d.state.value.ready, "with what the server answered: not uploaded again")
        d.discardAll()
        assertFalse(files.fileOf(b.localName)!!.exists())
        assertTrue(d.state.value.items.isEmpty())
    }

    @Test
    fun refusedPicks_showOneLine_andLeaveNoFile() = runTest {
        val d = draft()
        d.addFile({ ByteArrayInputStream("ID3\u0004".toByteArray() + ByteArray(400)) }, facts("lied.mp3"))
        advanceUntilIdle()
        assertEquals(AttachNotice.AUDIO, d.state.value.notice)
        assertTrue(d.state.value.items.isEmpty())
        d.addFile({ error("never opened") }, facts("riesig.zip", size = OutgoingFiles.FILE_MAX_BYTES + 1))
        advanceUntilIdle()
        assertEquals(AttachNotice.TOO_BIG_FILE, d.state.value.notice)
        d.addImages(listOf({ ByteArrayInputStream("kein Bild".toByteArray()) }))
        advanceUntilIdle()
        assertEquals(AttachNotice.UNSUPPORTED, d.state.value.notice)
        d.dismissNotice()
        assertNull(d.state.value.notice)
        d.cameraRefused()
        assertEquals(AttachNotice.CAMERA_REFUSED, d.state.value.notice)
        assertTrue(files.dir.list().isNullOrEmpty())
    }

    @Test
    fun atMostTen_theRestIsLeftOutWithALine() = runTest {
        val d = draft()
        repeat(12) { n -> d.addFile({ ByteArrayInputStream(pdf + byteArrayOf(n.toByte())) }, facts("$n.pdf")) }
        advanceUntilIdle()
        assertEquals(10, d.state.value.ready.size)
        assertEquals(AttachNotice.LIMIT, d.state.value.notice)
        assertEquals(0, d.room)
    }

    private fun TestScope.eightPicks(d: AttachmentDraft) {
        repeat(8) { n -> d.addFile({ ByteArrayInputStream(pdf + byteArrayOf(n.toByte())) }, facts("$n.pdf")) }
        advanceUntilIdle()
        assertEquals(8, d.state.value.ready.size)
    }

    private fun failedFiles(count: Int) = List(count) { n ->
        OutgoingAttachment("${"%020x".format(n + 1)}.bin", MediaKind.FILE, "application/pdf", 42, "%064x".format(n + 1), filename = "alt-$n.pdf")
    }

    /** A client that never goes online: only its outbox is used. */
    private fun TestScope.offlineClient() = CommunityClient(
        endpoint = CommunityEndpoint("community.example.org"),
        socketFactory = { _, _ -> error("no network in tests") },
        http = object : CommunityHttp {
            override suspend fun get(url: String, headers: Map<String, String>): HttpResult = error("no network in tests")
            override suspend fun post(url: String, body: String, headers: Map<String, String>): HttpResult = error("no network in tests")
        },
        signer = JvmTestSigner.fromHex("3a1f5c7e9b2d4f6a8c0e1b3d5f7a9c2e4b6d8f0a1c3e5b7d9f2a4c6e8b0d1f3a"),
        verifier = JvmTestVerifier,
        clock = { 1_000 },
        scope = backgroundScope,
    )

    /** × on a failed message whose attachments do not fit next to the picks: it stays failed, nothing is lost, the line says why. */
    @Test
    fun aFailedMessageThatDoesNotFit_staysInTheOutbox_untilThereIsRoom() = runTest {
        val d = draft()
        eightPicks(d)
        val client = offlineClient()
        client.outbox.restore(listOf(OutgoingMessage("local-1", "raum", "drei Pläne", emptyList(), 990, attachments = failedFiles(3))))
        val mirror = OutboxMirror(client, SavedStateHandle(), "unsent", belongs = { true }, rebuild = { error("not used") })

        assertNull(mirror.takeBackInto(d, "local-1"))
        assertEquals(OutgoingState.FAILED, client.outbox.items.value.single().state, "still there to send again")
        assertEquals(8, d.state.value.items.size)
        assertEquals(AttachNotice.LIMIT, d.state.value.notice)

        // One pick less: now all three fit, and the message leaves the outbox for the composer.
        d.remove(d.state.value.ready.first().localName)
        val back = mirror.takeBackInto(d, "local-1")!!
        assertEquals("drei Pläne", back.text)
        assertTrue(client.outbox.items.value.isEmpty())
        assertEquals(10, d.state.value.items.size)
        assertEquals(failedFiles(3), d.state.value.ready.takeLast(3))
    }

    /**
     * × on a failed message just as it goes again by itself (a new connection, on another
     * thread): it goes, or it comes back into the composer with its attachments, never both.
     */
    @Test
    fun takenBackAsItGoesAgain_isInOnePlaceOnly() = runTest {
        val d = draft()
        val client = offlineClient()
        val mirror = OutboxMirror(client, SavedStateHandle(), "unsent", belongs = { true }, rebuild = { error("not used") })
        client.outbox.restore(listOf(OutgoingMessage("local-1", "raum", "zwei Pläne", emptyList(), 990, attachments = failedFiles(2))))
        // It goes again before it is taken out: it stays in the outbox, and the composer gets nothing.
        assertNull(mirror.takeBack("local-1", fit = { client.outbox.resend("local-1"); d.fits(it) }, putBack = { d.putBack(it) }))
        assertEquals(OutgoingState.SENDING, client.outbox.items.value.single().state)
        assertTrue(d.state.value.items.isEmpty())

        // Taken out first, it does not go when it would go again right after.
        client.outbox.restore(listOf(OutgoingMessage("local-2", "raum", "drei Pläne", emptyList(), 991, attachments = failedFiles(3))))
        val back = mirror.takeBack("local-2", fit = d::fits, putBack = { d.putBack(it); client.outbox.resend("local-2") })
        assertEquals("drei Pläne", back?.text)
        assertTrue(client.outbox.items.value.none { it.localId == "local-2" }, "taken back, it does not go")
        assertEquals(failedFiles(3), d.state.value.ready)
    }

    /** Never more than ten to the outbox: a composer past it (only an old saved state can be) refuses to send, and keeps all. */
    @Test
    fun take_pastTen_refusesWithTheLimitLine_andKeepsThePicks() = runTest {
        val eleven = List(11) { n ->
            val file = files.newFile("bin").apply { writeBytes(pdf) }
            OutgoingAttachment(file.name, MediaKind.FILE, "application/pdf", pdf.size.toLong(), "%064x".format(n + 1), filename = "$n.pdf")
        }
        val saved = SavedStateHandle(mapOf("picked" to OutgoingAttachments.encode(eleven)))
        val d = draft(saved)
        assertEquals(11, d.state.value.ready.size)
        assertNull(d.take())
        assertEquals(AttachNotice.LIMIT, d.state.value.notice)
        assertEquals(eleven, d.state.value.ready)
        assertEquals(eleven, OutgoingAttachments.decode(saved.get<ArrayList<String>>("picked")))
        d.remove(eleven.last().localName)
        assertEquals(eleven.dropLast(1), d.take())
        assertTrue(d.state.value.items.isEmpty())
    }

    @Test
    fun aPickRemovedWhileBeingPrepared_leavesNoFile() = runTest {
        val d = draft()
        d.addFile({ ByteArrayInputStream(pdf) }, facts())
        val id = d.state.value.items.single().id
        d.remove(id)
        advanceUntilIdle()
        assertTrue(d.state.value.items.isEmpty())
        assertTrue(files.dir.list().isNullOrEmpty())
    }

    // ── Unsent drafts with attachments ───────────────────────────────────────

    private val mira = MentionCandidate("a".repeat(64), "Mira")
    private val photo = OutgoingAttachment("0123456789abcdef0123.jpg", MediaKind.IMAGE, "image/jpeg", 48_213, "1f".repeat(32), 1600, 1200, "LEHV6nWB2yk8pyo0adR*.7kCMdnj")
    private val plan = OutgoingAttachment(
        "fedcba9876543210fedc.bin", MediaKind.FILE, "application/pdf", 42, "2e".repeat(32), filename = "plan.pdf",
        uploaded = UploadedBlob("https://community.example.org/media/${"2e".repeat(32)}.pdf", "application/pdf", 42, thumb = null),
    )

    @Test
    fun unsentDrafts_keepTheirAttachments_andOldSavedStatesStillRead() {
        val drafts = listOf(
            UnsentDraft("local-1", "mit Bild", 1_001, listOf(mira), listOf(photo, plan)),
            UnsentDraft("local-2", "ohne", 1_002, emptyList()),
            UnsentDraft("local-3", "", 1_003, emptyList(), listOf(plan)),
        )
        assertEquals(drafts, UnsentDrafts.decode(UnsentDrafts.encode(drafts)))
        // A list written before S10 has no attachments.
        val old = arrayListOf("local-9", "999", "alt", "1", mira.pubkey, mira.label, "local-10", "1000", "auch alt", "0")
        assertEquals(listOf(UnsentDraft("local-9", "alt", 999, listOf(mira)), UnsentDraft("local-10", "auch alt", 1000, emptyList())), UnsentDrafts.decode(old))
        // A damaged attachment ends the list after the whole drafts before it.
        val flat = UnsentDrafts.encode(drafts)
        val broken = ArrayList(flat).apply { this[indexOf(plan.localName)] = "../../evil" }
        assertEquals(emptyList<UnsentDraft>(), UnsentDrafts.decode(broken).filter { it.localId == "local-1" })
        assertEquals(listOf(photo, plan), OutgoingAttachments.decode(OutgoingAttachments.encode(listOf(photo, plan))))
    }
}
