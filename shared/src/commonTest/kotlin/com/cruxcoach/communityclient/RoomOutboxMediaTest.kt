package com.cruxcoach.communityclient

import com.cruxcoach.communityclient.CommunityTestEvents.CHANNEL
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class RoomOutboxMediaTest {
    private val origin = "https://community.example.org/media/"
    private val photo = OutgoingAttachment("p1.jpg", MediaKind.IMAGE, "image/jpeg", 1000, "11".repeat(32), 800, 600, "LEHV6nWB2yk8pyo0adR*.7kCMdnj")
    private val plan = OutgoingAttachment("f1.bin", MediaKind.FILE, "application/pdf", 2000, "22".repeat(32), filename = "plan.pdf")

    private fun blobOf(a: OutgoingAttachment) =
        UploadedBlob(origin + a.sha256 + if (a.kind == MediaKind.IMAGE) ".jpg" else ".pdf", if (a.kind == MediaKind.IMAGE) "image/jpeg" else "application/pdf", a.size)

    /** Uploads from a script: each call takes the next outcome (default: it goes through). */
    private inner class FakeUploader : MediaUploader {
        val calls = mutableListOf<String>()
        val outcomes = ArrayDeque<suspend (OutgoingAttachment, (Float) -> Unit) -> UploadedBlob>()
        val released = mutableListOf<List<OutgoingAttachment>>()
        override suspend fun upload(attachment: OutgoingAttachment, progress: (Float) -> Unit): UploadedBlob {
            calls += attachment.localName
            val next = outcomes.removeFirstOrNull() ?: return blobOf(attachment).also { progress(1f) }
            return next(attachment, progress)
        }

        override fun sent(attachments: List<OutgoingAttachment>) {
            released += attachments
        }
    }

    private class Relay(var answer: Pair<Boolean, String> = true to "") {
        val sent = mutableListOf<CommunityEvent>()
        suspend fun publish(event: CommunityEvent): PublishResult {
            sent += event
            return PublishResult(event, answer.first, answer.second)
        }
    }

    private var now = 2_000L
    private val otherRoom = "5d0c7a2e-1b3f-4c6d-8e9f-0a1b2c3d4e5f"

    private fun TestScope.outbox(signer: FakeSigner, relay: Relay, uploader: MediaUploader?) =
        RoomOutbox(this, signer::sign, relay::publish, { now }, uploader)

    @Test
    fun uploadsEachFileFirst_thenSignsOneEventWithImetaAndLinks() = runTest {
        val uploader = FakeUploader()
        val relay = Relay()
        val signer = FakeSigner()
        val box = outbox(signer, relay, uploader)
        box.send(CHANNEL, "Neuer Boulder", emptyList(), attachments = listOf(photo, plan))
        assertEquals(0, signer.count, "nothing is signed before the uploads")
        runCurrent()
        assertEquals(listOf("p1.jpg", "f1.bin"), uploader.calls)
        val event = relay.sent.single()
        assertEquals("Neuer Boulder\n![image](${origin}${photo.sha256}.jpg)\n[plan.pdf](${origin}${plan.sha256}.pdf)", event.content)
        assertEquals(listOf("h", CHANNEL), event.tags[0])
        assertEquals(
            listOf(
                listOf("imeta", "url ${origin}${photo.sha256}.jpg", "m image/jpeg", "x ${photo.sha256}", "size 1000", "dim 800x600", "blurhash LEHV6nWB2yk8pyo0adR*.7kCMdnj"),
                listOf("imeta", "url ${origin}${plan.sha256}.pdf", "m application/pdf", "x ${plan.sha256}", "size 2000", "filename plan.pdf"),
            ),
            event.tags.filter { it[0] == "imeta" },
        )
        val item = box.items.value.single()
        assertEquals(OutgoingState.SENT, item.state)
        assertNull(item.uploadProgress)
        assertEquals("Neuer Boulder", item.text, "the message shows its text; the links are only in the event")
        // Sent: the prepared files may go.
        assertEquals(listOf(listOf("p1.jpg", "f1.bin")), uploader.released.map { list -> list.map { it.localName } })
    }

    @Test
    fun thePreparedFilesGo_beforeTheMessageCountsAsSent() = runTest {
        lateinit var box: RoomOutbox
        val stateAtRelease = mutableListOf<OutgoingState>()
        val uploader = object : MediaUploader {
            override suspend fun upload(attachment: OutgoingAttachment, progress: (Float) -> Unit) = blobOf(attachment)
            override fun sent(attachments: List<OutgoingAttachment>) {
                stateAtRelease += box.items.value.single().state
            }
        }
        box = outbox(FakeSigner(), Relay(), uploader)
        box.send(CHANNEL, "Neuer Boulder", emptyList(), attachments = listOf(photo))
        runCurrent()
        assertEquals(listOf(OutgoingState.SENDING), stateAtRelease, "whoever sees it sent finds its files gone")
        assertEquals(OutgoingState.SENT, box.items.value.single().state)
    }

    @Test
    fun progress_coversAllFiles_onThePendingMessage() = runTest {
        val uploader = FakeUploader()
        val gate = CompletableDeferred<Unit>()
        uploader.outcomes += { a, progress -> progress(0.5f); gate.await(); progress(1f); blobOf(a) }
        val box = outbox(FakeSigner(), Relay(), uploader)
        box.send(CHANNEL, "", emptyList(), attachments = listOf(photo, plan))
        runCurrent()
        val pending = box.items.value.single()
        assertEquals(OutgoingState.SENDING, pending.state)
        assertEquals(0.25f, pending.uploadProgress)
        gate.complete(Unit)
        runCurrent()
        assertEquals(OutgoingState.SENT, box.items.value.single().state)
        assertNull(box.items.value.single().uploadProgress)
    }

    @Test
    fun aFailedUpload_failsTheMessage_andSendingAgainSkipsTheFileAlreadyUp() = runTest {
        val uploader = FakeUploader()
        uploader.outcomes += { a, _ -> blobOf(a) }
        uploader.outcomes += { _, _ -> throw MediaUploadException("rate-limited: upload") }
        val relay = Relay()
        val signer = FakeSigner()
        val box = outbox(signer, relay, uploader)
        val id = box.send(CHANNEL, "zwei Dateien", emptyList(), attachments = listOf(photo, plan))
        runCurrent()
        val failed = box.items.value.single()
        assertEquals(OutgoingState.FAILED, failed.state)
        assertEquals("rate-limited: upload", failed.error)
        assertEquals("rate-limited", relayReasonPrefix(failed.error!!))
        assertTrue(failed.attachments[0].uploaded != null && failed.attachments[1].uploaded == null)
        assertEquals(0, signer.count)
        assertTrue(relay.sent.isEmpty())

        box.resend(id)
        runCurrent()
        assertEquals(listOf("p1.jpg", "f1.bin", "f1.bin"), uploader.calls, "the photo is not uploaded again")
        assertEquals(OutgoingState.SENT, box.items.value.single().state)
        assertEquals(2, relay.sent.single().tags.count { it[0] == "imeta" })
    }

    @Test
    fun aRefusedUploadToken_showsAsARefusedSignature_andNothingIsPublished() = runTest {
        val uploader = FakeUploader()
        uploader.outcomes += { _, _ -> throw UploadSignException() }
        val relay = Relay()
        val box = outbox(FakeSigner(), relay, uploader)
        box.send(CHANNEL, "Foto", emptyList(), attachments = listOf(photo))
        runCurrent()
        val item = box.items.value.single()
        assertTrue(item.signFailed)
        assertTrue(relay.sent.isEmpty())
    }

    @Test
    fun anUnexpectedFailure_isNotSent_andNotAnUnknownOutcome() = runTest {
        val uploader = FakeUploader()
        uploader.outcomes += { _, _ -> error("socket closed") }
        val box = outbox(FakeSigner(), Relay(), uploader)
        box.send(CHANNEL, "Foto", emptyList(), attachments = listOf(photo))
        runCurrent()
        val item = box.items.value.single()
        assertEquals(OutgoingState.FAILED, item.state)
        assertTrue(item.error!!.startsWith(PUBLISH_NOT_SENT))
        assertTrue(!RoomOutbox.outcomeUnknown(item.error), "an upload that failed cannot have been stored as an event")
        assertTrue(!item.error.contains("socket"), "no exception text reaches the screen")
    }

    @Test
    fun withoutAnUploader_aMessageWithFilesFails_oneWithoutGoesAsBefore() = runTest {
        val relay = Relay()
        val box = outbox(FakeSigner(), relay, null)
        box.send(CHANNEL, "Foto", emptyList(), attachments = listOf(photo))
        box.send(CHANNEL, "Text", emptyList())
        runCurrent()
        assertEquals(listOf(OutgoingState.FAILED, OutgoingState.SENT), box.items.value.map { it.state })
        assertEquals("Text", relay.sent.single().content)
    }

    @Test
    fun aFailedMessage_keepsTextAndFiles_forTheComposer_andGoesWhenTakenBack() = runTest {
        val uploader = FakeUploader()
        uploader.outcomes += { _, _ -> throw MediaUploadException("invalid: upload 415") }
        val box = outbox(FakeSigner(), Relay(), uploader)
        val id = box.send(CHANNEL, "mit Datei", emptyList(), attachments = listOf(plan))
        runCurrent()
        val failed = box.items.value.single()
        assertEquals("mit Datei", failed.text)
        assertEquals(listOf(plan), failed.attachments)
        box.discard(id)
        assertTrue(box.items.value.isEmpty())
        assertTrue(uploader.released.isEmpty(), "taken back: the files stay for the composer")
    }

    @Test
    fun restoredFromSavedState_withOneFileUp_uploadsOnlyTheOther() = runTest {
        val uploader = FakeUploader()
        val relay = Relay()
        val box = outbox(FakeSigner(), relay, uploader)
        val saved = OutgoingMessage(
            "local-1", CHANNEL, "nach dem Neustart", emptyList(), 1_900,
            attachments = listOf(photo.copy(uploaded = blobOf(photo)), plan), uploadProgress = 0.5f,
        )
        box.restore(listOf(saved))
        val back = box.items.value.single()
        assertEquals(OutgoingState.FAILED, back.state)
        assertNull(back.uploadProgress)
        box.resend("local-1")
        runCurrent()
        assertEquals(listOf("f1.bin"), uploader.calls)
        assertEquals(OutgoingState.SENT, box.items.value.single().state)
        assertTrue(relay.sent.single().content.contains("${photo.sha256}.jpg"))
    }

    /** Three photo messages in a row: one upload at a time (Buzz refuses a third at once with 429), all go, in send order. */
    @Test
    fun messagesGoOneAtATime_soAThirdUploadIsNeverRefused() = runTest {
        var running = 0
        var most = 0
        val uploader = object : MediaUploader {
            override suspend fun upload(attachment: OutgoingAttachment, progress: (Float) -> Unit): UploadedBlob {
                // The server's two uploads per key: a third at the same time is "slow down".
                if (running == 2) throw MediaUploadException("rate-limited: upload (429)")
                running++
                most = maxOf(most, running)
                try {
                    delay(5_000)
                } finally {
                    running--
                }
                return blobOf(attachment)
            }
        }
        val relay = Relay()
        val box = outbox(FakeSigner(), relay, uploader)
        val photos = (1..3).map { n -> photo.copy(localName = "p$n.jpg", sha256 = "$n$n".repeat(32)) }
        photos.forEachIndexed { i, p -> box.send(CHANNEL, "Foto ${i + 1}", emptyList(), attachments = listOf(p)) }
        advanceUntilIdle()
        assertEquals(listOf(OutgoingState.SENT, OutgoingState.SENT, OutgoingState.SENT), box.items.value.map { it.state })
        assertEquals(1, most, "one upload at a time")
        assertEquals(listOf("Foto 1", "Foto 2", "Foto 3"), relay.sent.map { it.content.lineSequence().first() })
    }

    /** A text sent while a photo uploads waits behind it (on its way) and goes after it, with a later time. */
    @Test
    fun aTextSentWhileAPhotoUploads_waits_andGetsTheLaterTime() = runTest {
        val uploader = FakeUploader()
        val gate = CompletableDeferred<Unit>()
        uploader.outcomes += { a, _ -> gate.await(); blobOf(a) }
        val relay = Relay()
        val box = outbox(FakeSigner(), relay, uploader)
        box.send(CHANNEL, "", emptyList(), attachments = listOf(photo))
        box.send(CHANNEL, "mein Projekt von heute", emptyList())
        runCurrent()
        assertTrue(relay.sent.isEmpty(), "the text waits for the photo")
        assertEquals(listOf(OutgoingState.SENDING, OutgoingState.SENDING), box.items.value.map { it.state })
        // The upload ends within the same second: the text is still signed after the photo, a second later.
        gate.complete(Unit)
        runCurrent()
        val (photoEvent, text) = relay.sent
        assertTrue(photoEvent.content.startsWith("![image]"), photoEvent.content)
        assertEquals("mein Projekt von heute", text.content)
        assertTrue(text.createdAt > photoEvent.createdAt, "${text.createdAt} after ${photoEvent.createdAt}")
        assertEquals(listOf(OutgoingState.SENT, OutgoingState.SENT), box.items.value.map { it.state })
    }

    /** A text in another room does not wait for a photo message's upload: it goes at once. */
    @Test
    fun aTextInAnotherRoom_goesAtOnce_whileAPhotoUploads() = runTest {
        val uploader = FakeUploader()
        val gate = CompletableDeferred<Unit>()
        uploader.outcomes += { a, _ -> gate.await(); blobOf(a) }
        val relay = Relay()
        val box = outbox(FakeSigner(), relay, uploader)
        box.send(CHANNEL, "", emptyList(), attachments = listOf(photo))
        box.send(otherRoom, "Wer kommt heute?", emptyList())
        runCurrent()
        assertEquals(listOf("Wer kommt heute?"), relay.sent.map { it.content })
        assertEquals(listOf(OutgoingState.SENDING, OutgoingState.SENT), box.items.value.map { it.state })
        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf(OutgoingState.SENT, OutgoingState.SENT), box.items.value.map { it.state })
    }

    /** A thread reply waits only for earlier replies of the same thread; another thread and the room go on. */
    @Test
    fun aThreadReply_waitsOnlyForItsOwnThread() = runTest {
        val uploader = FakeUploader()
        val gate = CompletableDeferred<Unit>()
        uploader.outcomes += { a, _ -> gate.await(); blobOf(a) }
        val relay = Relay()
        val box = outbox(FakeSigner(), relay, uploader)
        val first = CommunityTestEvents.id(21)
        val second = CommunityTestEvents.id(22)
        box.send(CHANNEL, "", emptyList(), replyTo = ThreadRef(first, first), attachments = listOf(photo))
        box.send(CHANNEL, "danach im selben Thread", emptyList(), replyTo = ThreadRef(first, first))
        box.send(CHANNEL, "anderer Thread", emptyList(), replyTo = ThreadRef(second, second))
        box.send(CHANNEL, "im Raum", emptyList())
        runCurrent()
        assertEquals(listOf("anderer Thread", "im Raum"), relay.sent.map { it.content })
        gate.complete(Unit)
        runCurrent()
        val photoReply = relay.sent[2]
        val after = relay.sent[3]
        assertTrue(photoReply.content.startsWith("![image]"), photoReply.content)
        assertEquals("danach im selben Thread", after.content)
        assertTrue(after.createdAt > photoReply.createdAt)
        assertEquals(List(4) { OutgoingState.SENT }, box.items.value.map { it.state })
    }

    /** Photo messages of different conversations go side by side, but their uploads one at a time. */
    @Test
    fun uploadsOfDifferentConversations_neverRunAtTheSameTime() = runTest {
        var running = 0
        var most = 0
        val uploader = object : MediaUploader {
            override suspend fun upload(attachment: OutgoingAttachment, progress: (Float) -> Unit): UploadedBlob {
                // Stricter than the server: any second upload at the same time is refused.
                if (running == 1) throw MediaUploadException("rate-limited: upload (429)")
                running++
                most = maxOf(most, running)
                try {
                    delay(5_000)
                } finally {
                    running--
                }
                return blobOf(attachment)
            }
        }
        val relay = Relay()
        val box = outbox(FakeSigner(), relay, uploader)
        val root = CommunityTestEvents.id(23)
        box.send(CHANNEL, "Raum A", emptyList(), attachments = listOf(photo))
        box.send(otherRoom, "Raum B", emptyList(), attachments = listOf(photo.copy(localName = "p2.jpg", sha256 = "33".repeat(32))))
        box.send(CHANNEL, "Thread", emptyList(), replyTo = ThreadRef(root, root), attachments = listOf(plan))
        advanceUntilIdle()
        assertEquals(List(3) { OutgoingState.SENT }, box.items.value.map { it.state })
        assertEquals(1, most)
        assertEquals(3, relay.sent.size)
    }

    /** The relay's answer was lost after the uploads, then the timeline shows the message: its prepared files go. */
    @Test
    fun aMessageShownAfterALostAnswer_releasesItsFiles() = runTest {
        val uploader = FakeUploader()
        val relay = Relay(false to "timeout: no answer from the relay")
        val box = outbox(FakeSigner(), relay, uploader)
        box.send(CHANNEL, "Hallenplan", emptyList(), attachments = listOf(photo, plan))
        runCurrent()
        assertEquals(OutgoingState.FAILED, box.items.value.single().state)
        assertTrue(uploader.released.isEmpty(), "the answer was lost: the files stay for sending again")
        box.delivered(CHANNEL, setOf(relay.sent.single().id))
        assertTrue(box.items.value.isEmpty())
        assertEquals(listOf(listOf("p1.jpg", "f1.bin")), uploader.released.map { list -> list.map { it.localName } })
    }

    @Test
    fun aForumTopicAndAComment_carryTheirFilesToo() = runTest {
        val relay = Relay()
        val box = outbox(FakeSigner(), relay, FakeUploader())
        box.send(CHANNEL, "Hallenplan", emptyList(), kind = CommunityKinds.FORUM_POST, attachments = listOf(plan))
        val root = CommunityTestEvents.id(7)
        box.send(CHANNEL, "", emptyList(), replyTo = ThreadRef(root, root), kind = CommunityKinds.FORUM_COMMENT, attachments = listOf(photo))
        runCurrent()
        val (topic, comment) = relay.sent
        assertEquals(CommunityKinds.FORUM_POST, topic.kind)
        assertEquals(1, topic.tags.count { it[0] == "imeta" })
        assertEquals(CommunityKinds.FORUM_COMMENT, comment.kind)
        assertEquals("![image](${origin}${photo.sha256}.jpg)", comment.content)
        assertTrue(comment.tags.any { it[0] == "e" && it[1] == root })
    }

    @Test
    fun anUploadTokenAmberNeverAnswered_saysSo() = runTest {
        val uploader = FakeUploader()
        uploader.outcomes += { _, _ -> throw UploadSignException(noAnswer = true) }
        val box = outbox(FakeSigner(), Relay(), uploader)
        box.send(CHANNEL, "Foto", emptyList(), attachments = listOf(photo))
        runCurrent()
        assertEquals(SIGNER_NO_ANSWER, box.items.value.single().error)
    }
}
