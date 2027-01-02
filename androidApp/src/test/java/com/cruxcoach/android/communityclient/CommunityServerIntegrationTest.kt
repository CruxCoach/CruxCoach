package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.ChannelType
import com.cruxcoach.communityclient.ClaimResult
import com.cruxcoach.communityclient.CommunityApi
import com.cruxcoach.communityclient.CommunityClient
import com.cruxcoach.communityclient.CommunityEndpoint
import com.cruxcoach.communityclient.CommunityEventTemplates
import com.cruxcoach.communityclient.CommunityException
import com.cruxcoach.communityclient.CommunityInvite
import com.cruxcoach.communityclient.CommunityJoin
import com.cruxcoach.communityclient.LeaveOutcome
import com.cruxcoach.communityclient.CommunityKinds
import com.cruxcoach.communityclient.DirectMessages
import com.cruxcoach.communityclient.MediaKind
import com.cruxcoach.communityclient.MediaReadTokens
import com.cruxcoach.communityclient.MediaUploader
import com.cruxcoach.communityclient.BlurhashEncoder
import com.cruxcoach.communityclient.OutgoingAttachment
import com.cruxcoach.communityclient.OutgoingState
import com.cruxcoach.communityclient.MessageMedia
import com.cruxcoach.communityclient.MentionCandidate
import com.cruxcoach.communityclient.ReadStateBlob
import com.cruxcoach.communityclient.Mentions
import com.cruxcoach.communityclient.ReportTarget
import com.cruxcoach.communityclient.ReportType
import com.cruxcoach.communityclient.SearchFilters
import com.cruxcoach.communityclient.SearchTerm
import com.cruxcoach.communityclient.SessionState
import com.cruxcoach.communityclient.ThreadRef
import com.cruxcoach.communityclient.ThreadView
import com.cruxcoach.communityclient.UnixClock
import com.cruxcoach.communityclient.leaveCommunity
import com.cruxcoach.communityclient.relayRole
import com.cruxcoach.communityclient.UnsignedEvent
import com.cruxcoach.communityclient.sha256Hex
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import java.util.zip.Deflater
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * End to end against a real Buzz relay at the pinned version, started by the
 * `community-integration` workflow from Buzz's `deploy/compose`. Skipped unless
 * these are set:
 *
 * - `COMMUNITY_IT_RELAY`: the relay's WebSocket URL, e.g. `ws://localhost:3000`
 * - `COMMUNITY_IT_OWNER_SECRET`: hex secret key of the relay owner (`RELAY_OWNER_PUBKEY`),
 *   a throwaway key made for the CI run
 *
 * The owner creates a stream room and a forum, and mints a one-use invite. A
 * fresh key reads and accepts the rules, claims the invite, lists the rooms,
 * joins, posts, replies, and sees the owner's messages arrive live. The owner
 * uploads a picture and posts it; the joiner's media client loads it with a
 * read token, and a request without one is refused. The joiner sends a picture
 * (written without its metadata) and a text file through the outbox, which
 * uploads both before it signs; the owner's media client loads the same bytes.
 * The joiner finds the owner's message by a word in it (NIP-50), everywhere and in the room,
 * but not one in a private room it is not in; the owner finds the joiner by name.
 * Then the joiner leaves the community again.
 *
 * It runs the app's OkHttp transport and the shared protocol core. Signing uses
 * [JvmTestSigner]: the app's Quartz signer cannot load in the Java 17 test runtime.
 */
class CommunityServerIntegrationTest {
    private val relay = System.getenv("COMMUNITY_IT_RELAY")
    private val ownerSecret = System.getenv("COMMUNITY_IT_OWNER_SECRET")
    private val clock = UnixClock { System.currentTimeMillis() / 1000 }
    private val http = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()

    @Test
    fun joinListPostReplyAndReceiveLive() = runBlocking {
        assumeTrue("COMMUNITY_IT_RELAY not set", !relay.isNullOrBlank() && !ownerSecret.isNullOrBlank())
        val endpoint = assertNotNull(CommunityEndpoint.parse(relay!!))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val ownerSigner = JvmTestSigner.fromHex(ownerSecret!!)
            val owner = clientFor(endpoint, ownerSigner, scope)
            val joinerSigner = JvmTestSigner()

            // The owner sets up the rooms.
            owner.start()
            withTimeout(30_000) { owner.session.state.first { it == SessionState.Ready } }
            val streamId = UUID.randomUUID().toString()
            val forumId = UUID.randomUUID().toString()
            assertAccepted(owner.session.publish(createChannel(streamId, "it-stream-${streamId.take(6)}", "stream")))
            assertAccepted(owner.session.publish(createChannel(forumId, "it-forum-${forumId.take(6)}", "forum")))
            val inviteUrl = mintInvite(endpoint, ownerSigner)
            val invite = assertNotNull(CommunityInvite.parse(inviteUrl, allowInsecure = true), inviteUrl)
            assertEquals(endpoint.host, invite.endpoint.host)

            // A new key reads the rules, accepts them and claims the invite.
            val joinApi = CommunityApi(endpoint, OkHttpCommunityHttp(http), joinerSigner, JvmTestVerifier, clock)
            val join = CommunityJoin(joinApi)
            val rules = assertNotNull(join.rules(), "the CI relay is configured with community rules")
            assertTrue(rules.termsMarkdown!!.isNotBlank())
            assertIs<ClaimResult.Joined>(join.join(invite, rules, ageConfirmed = true))

            // It lists the rooms, including the forum, and joins both.
            val outgoing = OutgoingFiles(Files.createTempDirectory("community-it-outgoing").toFile())
            val joiner = clientFor(endpoint, joinerSigner, scope, CommunityMediaUpload(endpoint, joinerSigner, clock, outgoing, allowInsecure = true))
            joiner.start()
            val rooms = withTimeout(30_000) {
                joiner.rooms.first { s -> s.rooms.any { it.channel.id == streamId } && s.rooms.any { it.channel.id == forumId } }
            }
            println("community-it: first room list after ${rooms.firstListAfterSeconds} s, ${rooms.rooms.size} rooms")
            assertEquals(ChannelType.FORUM, rooms.rooms.first { it.channel.id == forumId }.channel.type)
            assertAccepted(joiner.joinRoom(streamId))
            assertAccepted(joiner.joinRoom(forumId))
            withTimeout(20_000) { joiner.rooms.first { s -> s.rooms.count { it.isMember && it.channel.id in setOf(streamId, forumId) } == 2 } }

            // The joiner sets the name people see; the owner's client shows it.
            assertAccepted(joiner.setDisplayName("CI joiner"))
            owner.requestProfiles(listOf(joinerSigner.pubkey))
            withTimeout(30_000) { owner.profiles.first { it[joinerSigner.pubkey]?.label == "CI joiner" } }

            // Live: the owner's message reaches the joiner's open timeline.
            val timeline = joiner.streamTimeline(streamId)
            val firstState = withTimeout(30_000) { timeline.first { !it.loading } }
            assertTrue(firstState.error == null, firstState.error)
            val ownerMessage = owner.sendMessage(streamId, "hello from the owner").also { assertAccepted(it) }.event
            val withOwner = withTimeout(30_000) { joiner.streamTimeline(streamId).first { s -> s.messages.any { it.id == ownerMessage.id } } }
            assertEquals("hello from the owner", withOwner.messages.first { it.id == ownerMessage.id }.content)

            // Media: the owner's picture reaches the joiner as an attachment; its media client loads the same bytes.
            checkMedia(endpoint, owner, ownerSigner, joiner, joinerSigner, streamId)

            // Sending media (S10): the joiner's outbox uploads a prepared photo and a text file, then posts both.
            checkSendMedia(endpoint, owner, ownerSigner, joiner, outgoing, streamId)

            // The joiner posts and replies in the owner's thread; the thread shows the reply.
            assertAccepted(joiner.sendMessage(streamId, "hello from CruxCoach"))
            val reply = joiner.sendMessage(streamId, "a reply", ThreadRef(ownerMessage.id, ownerMessage.id)).also { assertAccepted(it) }.event
            val thread = withTimeout(30_000) { joiner.thread(streamId, ownerMessage.id).first { t -> !t.loading && t.replies.any { it.id == reply.id } } }
            assertEquals(ownerMessage.id, thread.root?.id)
            val counted = withTimeout(30_000) { joiner.streamTimeline(streamId).first { s -> (s.threads[ownerMessage.id]?.replyCount ?: 0) >= 1 } }
            assertTrue(counted.messages.none { it.id == reply.id }, "replies stay out of the channel timeline")

            // A reaction tags only the reply: the open thread shows it live, a thread opened later finds it too.
            fun ThreadView.reacted() = replies.firstOrNull { it.id == reply.id }?.reactions?.containsKey("🧗") == true
            val replyShown = CompletableDeferred<Unit>()
            val liveReaction = async {
                withTimeout(30_000) {
                    joiner.thread(streamId, ownerMessage.id).first { t ->
                        if (t.replies.any { it.id == reply.id }) replyShown.complete(Unit)
                        t.reacted()
                    }
                }
            }
            withTimeout(30_000) { replyShown.await() }
            assertAccepted(owner.session.publish(UnsignedEvent(clock.nowSeconds(), CommunityKinds.REACTION, listOf(listOf("e", reply.id)), "🧗")))
            liveReaction.await()
            withTimeout(30_000) { joiner.thread(streamId, ownerMessage.id).first { it.reacted() } }

            // Earlier replies of a long thread: two per page, paged back to the first reply. The
            // owner's replies come within a second or two, so pages end inside one second.
            val more = (1..4).map { n -> owner.sendMessage(streamId, "reply $n", ThreadRef(ownerMessage.id, ownerMessage.id)).also { assertAccepted(it) }.event }
            val olderReplies = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
            val fullThread = withTimeout(60_000) {
                joiner.thread(streamId, ownerMessage.id, older = olderReplies, pageSize = 2, olderPageSize = 2)
                    .onEach { t -> if (!t.loading && t.hasOlder && !t.loadingOlder) olderReplies.tryEmit(Unit) }
                    .first { t -> !t.loading && !t.hasOlder && !t.loadingOlder }
            }
            val replyIds = fullThread.replies.map { it.id }
            assertEquals(replyIds.toSet().size, replyIds.size, "no reply twice")
            assertTrue(replyIds.containsAll(more.map { it.id } + reply.id), "paging reached the first reply: ${replyIds.size} replies")

            // Reactions: the joiner adds one to the owner's message and takes it back.
            val thumbs = joiner.react(ownerMessage.id, "👍").also { assertAccepted(it) }.event
            withTimeout(30_000) {
                joiner.streamTimeline(streamId).first { s -> s.messages.firstOrNull { it.id == ownerMessage.id }?.reactionId("👍", joiner.me) == thumbs.id }
            }
            assertAccepted(joiner.removeReaction(thumbs.id))
            withTimeout(30_000) {
                joiner.streamTimeline(streamId).first { s -> s.messages.firstOrNull { it.id == ownerMessage.id }?.reactions?.isEmpty() == true }
            }

            // Mentions: the owner names the joiner, a room member, and the message tags them.
            val members = owner.roomMembers(streamId).map { it.pubkey }.toSet()
            assertTrue(joiner.me in members, "the joiner is in the room's member list")
            val greeting = "@CI joiner welcome"
            val recipients = Mentions.recipients(greeting, listOf(MentionCandidate(joiner.me, "CI joiner")), members)
            val mentioned = owner.sendMessage(streamId, greeting, mentions = recipients).also { assertAccepted(it) }.event
            withTimeout(30_000) {
                joiner.streamTimeline(streamId).first { s -> s.messages.firstOrNull { it.id == mentioned.id }?.mentions == listOf(joiner.me) }
            }

            // Edit and delete your own message; the room owner removes someone else's; a report is taken.
            val draft = joiner.sendMessage(streamId, "typo hre").also { assertAccepted(it) }.event
            assertAccepted(joiner.editMessage(streamId, draft.id, "typo here"))
            withTimeout(30_000) {
                joiner.streamTimeline(streamId).first { s -> s.messages.firstOrNull { it.id == draft.id }?.displayContent == "typo here" }
            }
            // The open room shows both rows first, then marks them deleted live; a room opened later leaves them out.
            val mistake = joiner.sendMessage(streamId, "delete me").also { assertAccepted(it) }.event
            val offTopic = joiner.sendMessage(streamId, "remove me").also { assertAccepted(it) }.event
            val gone = setOf(mistake.id, offTopic.id)
            val bothShown = CompletableDeferred<Unit>()
            val liveDeletion = async {
                withTimeout(30_000) {
                    joiner.streamTimeline(streamId).first { s ->
                        val rows = s.messages.filter { it.id in gone }
                        if (!s.loading && rows.size == 2 && rows.none { it.isDeleted }) bothShown.complete(Unit)
                        bothShown.isCompleted && rows.size == 2 && rows.all { it.isDeleted }
                    }
                }
            }
            withTimeout(30_000) { bothShown.await() }
            assertAccepted(joiner.deleteMessage(streamId, mistake.id))
            assertAccepted(owner.removeMessage(streamId, offTopic.id))
            liveDeletion.await()
            withTimeout(30_000) {
                joiner.streamTimeline(streamId).first { s ->
                    !s.loading && s.messages.any { it.id == draft.id } && s.messages.none { it.id in gone && !it.isDeleted }
                }
            }
            assertAccepted(joiner.report(ReportTarget.Message(ownerMessage.id, owner.me), ReportType.SPAM, "integration test"))

            // Older pages: three messages per window page, paged back until the relay says there are no more.
            val olderRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
            val everything = withTimeout(60_000) {
                joiner.streamTimeline(streamId, pageSize = 3, older = olderRequests)
                    .onEach { s -> if (!s.loading && s.hasMore && !s.loadingOlder) olderRequests.tryEmit(Unit) }
                    .first { s -> !s.loading && !s.hasMore && !s.loadingOlder }
            }
            assertTrue(everything.messages.size > 3, "more than one page was loaded")
            assertTrue(everything.messages.any { it.id == ownerMessage.id }, "paging reached the room's first messages")

            // Unread: top-level messages by others since the read time; marking read clears it, and a recount stays at zero.
            val latest = owner.sendMessage(streamId, "anything new?").also { assertAccepted(it) }.event
            withTimeout(30_000) { joiner.rooms.first { s -> s.rooms.any { it.channel.id == streamId && it.isMember } } }
            // The counts are a flow derived on the client's scope: wait for them, do not read them at once.
            joiner.refreshUnread()
            withTimeout(10_000) { joiner.unread.first { (it[streamId] ?: 0) >= 1 } }
            joiner.markRead(streamId, latest.createdAt)
            withTimeout(10_000) { joiner.unread.first { it[streamId] == 0L } }
            // The room mark only; never the legacy catch-up mark (Buzz frontier-only profile).
            withTimeout(10_000) { joiner.readState.readAt.first { (it[streamId] ?: 0) >= latest.createdAt } }
            assertEquals(null, joiner.readState.readAt.value[ReadStateBlob.legacyActivityKey(streamId)])
            joiner.refreshUnread()
            delay(500)
            assertEquals(0L, joiner.unread.value[streamId], "nothing newer than the read time")
            // A reply in someone else's thread counts only when it names you, as in the Buzz phone app.
            while (clock.nowSeconds() <= latest.createdAt) delay(100)
            assertAccepted(owner.sendMessage(streamId, "just us", ThreadRef(latest.id, latest.id)))
            assertAccepted(owner.sendMessage(streamId, "@CI joiner look", ThreadRef(latest.id, latest.id), mentions = listOf(joiner.me)))
            joiner.refreshUnread()
            delay(500)
            assertEquals(1L, joiner.unread.value[streamId], "only the reply that names the joiner: ${joiner.unread.value}")
            // A new message counts live, without a recount (the live filter has limit 0: no stored events, only new ones).
            assertAccepted(owner.sendMessage(streamId, "live one"))
            withTimeout(10_000) { joiner.unread.first { it[streamId] == 2L } }

            // Forum: a topic from the joiner, a comment from the owner, seen live.
            val post = joiner.createForumPost(forumId, "Topic from the app\n\nDetails.").also { assertAccepted(it) }.event
            assertAccepted(owner.commentOnForumPost(forumId, post.id, "a comment"))
            val forum = withTimeout(30_000) { joiner.forum(forumId).first { f -> (f.commentCounts[post.id] ?: 0) == 1 } }
            assertTrue(forum.posts.any { it.id == post.id })

            // Older topics: two per page, paged back to the first topic, which brings its comment.
            val topics = listOf(post) + (1..3).map { n -> joiner.createForumPost(forumId, "Topic $n").also { assertAccepted(it) }.event }
            val olderTopics = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
            val allTopics = withTimeout(60_000) {
                joiner.forum(forumId, pageSize = 2, older = olderTopics)
                    .onEach { f -> if (!f.loading && f.hasMore && !f.loadingOlder) olderTopics.tryEmit(Unit) }
                    .first { f -> !f.loading && !f.hasMore && !f.loadingOlder }
            }
            val topicIds = allTopics.posts.map { it.id }
            assertEquals(topicIds.toSet().size, topicIds.size, "no topic twice")
            assertTrue(topicIds.containsAll(topics.map { it.id }), "paging reached the first topic: ${topicIds.size} topics")
            assertEquals(1, allTopics.commentCounts[post.id], "the first topic's comment is counted")

            // Notifications (S11): the joiner's background check reports a mention and a reply in its thread.
            checkNotify(endpoint, owner, joiner, joinerSigner, streamId, clock, http)

            // Direct messages (S14): open, write both ways, hide, back on a new message, notified once.
            checkDms(endpoint, owner, joiner, joinerSigner, clock, http)

            // Print only (S14b): what a member outside that DM reads of who opened and hid it.
            val dmId = withTimeout(30_000) { joiner.rooms.first { s -> s.rooms.any { it.channel.type == ChannelType.DM } } }
                .rooms.first { it.channel.type == ChannelType.DM }.channel.id
            checkDmRequestsOutside(endpoint, mintInvite(endpoint, ownerSigner), dmId, listOf(owner.me, joiner.me), clock, http) { clientFor(endpoint, it, scope) }

            // Search (S15): messages by a word, everywhere, in one room and in the DM, never from a private room the joiner is not in; people by name.
            checkSearch(endpoint, ownerSigner, scope, owner, joiner, streamId)

            // Roles from the relay's member list; the owner cannot leave the community.
            assertEquals("owner", owner.relayRole())
            assertEquals("member", joiner.relayRole())
            assertEquals(LeaveOutcome.OWNER, owner.leaveCommunity(clock.nowSeconds()))
            // The joiner leaves the community (NIP-43): the relay ends its session and refuses the next sign-in.
            assertEquals(LeaveOutcome.LEFT, joiner.leaveCommunity(clock.nowSeconds()))
            withTimeout(30_000) { joiner.session.state.first { it is SessionState.NotMember } }
            println("community-it: the joiner left the community")
        } finally {
            scope.cancel()
        }
    }

    private fun clientFor(endpoint: CommunityEndpoint, signer: JvmTestSigner, scope: CoroutineScope, uploader: MediaUploader? = null) = CommunityClient(
        endpoint = endpoint,
        socketFactory = OkHttpCommunitySocketFactory(http),
        http = OkHttpCommunityHttp(http),
        signer = signer,
        verifier = JvmTestVerifier,
        clock = clock,
        scope = scope,
        elapsedMillis = { System.nanoTime() / 1_000_000 },
        uploader = uploader,
    )

    /** NIP-29 group creation as the Buzz apps write it. */
    private fun createChannel(id: String, name: String, type: String, visibility: String = "open") = UnsignedEvent(
        createdAt = clock.nowSeconds(),
        kind = 9007,
        tags = listOf(listOf("h", id), listOf("name", name), listOf("visibility", visibility), listOf("channel_type", type)),
        content = "",
    )

    /** `POST /api/invites` as the owner: a one-use invite, returned as its share URL. */
    private suspend fun mintInvite(endpoint: CommunityEndpoint, owner: JvmTestSigner): String {
        val url = endpoint.httpUrl("/api/invites")
        val body = """{"max_uses":1,"ttl_secs":600}"""
        val auth = owner.sign(CommunityEventTemplates.httpAuth(url, "POST", clock.nowSeconds(), sha256Hex(body.encodeToByteArray())))
        val header = "Nostr " + Base64.getEncoder().encodeToString(auth.toJson().toByteArray())
        val result = OkHttpCommunityHttp(http).post(url, body, mapOf("Content-Type" to "application/json", "Authorization" to header))
        assertEquals(200, result.status, result.body)
        return Json.parseToJsonElement(result.body).jsonObject["url"]!!.jsonPrimitive.content
    }

    /**
     * The owner uploads a PNG (`PUT /upload`, a kind:24242 `t=upload` token, `X-SHA-256`) and posts
     * it with its `imeta`; the joiner's timeline shows it as one image, the slice's media client
     * loads it with a read token and gets the same bytes, and a request without a token is refused.
     */
    private suspend fun checkMedia(
        endpoint: CommunityEndpoint,
        owner: CommunityClient,
        ownerSigner: JvmTestSigner,
        joiner: CommunityClient,
        joinerSigner: JvmTestSigner,
        streamId: String,
    ) {
        val png = tinyPng()
        val hash = sha256Hex(png)
        val now = clock.nowSeconds()
        val uploadToken = ownerSigner.sign(
            UnsignedEvent(
                now, 24242,
                listOf(listOf("t", "upload"), listOf("x", hash), listOf("expiration", (now + 60).toString()), listOf("server", endpoint.host)),
                "Upload a test picture",
            ),
        )
        val upload = Request.Builder().url(endpoint.httpUrl("/upload"))
            .put(png.toRequestBody("image/png".toMediaType()))
            .header("Authorization", "Nostr " + Base64.getEncoder().encodeToString(uploadToken.toJson().toByteArray()))
            .header("X-SHA-256", hash)
            .build()
        val descriptor = withContext(Dispatchers.IO) {
            http.newCall(upload).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) println("community-it: upload refused ${response.code}: $body")
                assertTrue(response.isSuccessful, "upload: ${response.code} $body")
                Json.parseToJsonElement(body).jsonObject
            }
        }
        val url = descriptor["url"]!!.jsonPrimitive.content
        assertEquals(hash, descriptor["sha256"]!!.jsonPrimitive.content, "the relay keeps the bytes as uploaded")
        val imeta = listOf("imeta", "url $url", "m image/png", "x $hash", "dim 8x8", "size ${png.size}")
        val posted = owner.session.publish(UnsignedEvent(clock.nowSeconds(), CommunityKinds.STREAM_MESSAGE, listOf(listOf("h", streamId), imeta), "![image]($url)"))
        assertAccepted(posted)
        val message = withTimeout(30_000) { joiner.streamTimeline(streamId).first { s -> s.messages.any { it.id == posted.event.id } } }
            .messages.first { it.id == posted.event.id }
        val media = MessageMedia.of(message.displayContent, message.carriedTags, endpoint, allowInsecure = true)
        val image = media.attachments.single()
        assertEquals(MediaKind.IMAGE, image.kind)
        assertEquals("", media.text, "the Markdown image leaves the text")

        val tokens = MediaReadTokens(endpoint.host, joinerSigner, clock) { false }
        val loaded = CommunityMediaHttp(endpoint, tokens, allowInsecure = true).bytes(image.ref, "image/png", CommunityMediaStore.IMAGE_MAX_BYTES)
        assertContentEquals(png, loaded)
        val bare = withContext(Dispatchers.IO) { http.newCall(Request.Builder().url(url).build()).execute().use { it.code } }
        println("community-it: media loaded with a read token, ${loaded.size} bytes; without one: $bare")
        assertTrue(bare == 401 || bare == 403, "a request without a read token is refused: $bare")
    }

    /**
     * The joiner sends "photo and notes" with a picture and a text file as the composer does: the
     * picture with EXIF, XMP and a comment as a phone may hold it, written without them by the
     * app's own scrubber (this test runs without Android's image codecs, so it is a PNG built
     * here; decoding, turning, scaling and the JPEG path are the unit tests'), the file as picked.
     * The outbox uploads each (`PUT /upload`, one token per file, the server's answer checked)
     * and then signs one message with both `imeta`; the owner sees both attachments and its media
     * client loads the same bytes. The prepared files are gone once it is sent.
     */
    private suspend fun checkSendMedia(
        endpoint: CommunityEndpoint,
        owner: CommunityClient,
        ownerSigner: JvmTestSigner,
        joiner: CommunityClient,
        outgoing: OutgoingFiles,
        streamId: String,
    ) {
        val seed = (System.nanoTime() and 0x3F).toInt()
        // TIFF, big-endian, one IFD entry: orientation (0x0112) = 1.
        val tiff = byteArrayOf(0x4D, 0x4D, 0, 0x2A, 0, 0, 0, 8, 0, 1, 0x01, 0x12, 0, 3, 0, 0, 0, 1, 0, 1, 0, 0, 0, 0, 0, 0)
        val camera = tinyPng(
            seed,
            listOf(
                "eXIf" to tiff,
                "tEXt" to "Comment\u0000Kamera 12 MP".encodeToByteArray(),
                "iTXt" to "XML:com.adobe.xmp\u0000\u0000\u0000\u0000\u0000<x:xmpmeta xmlns:x=\"adobe:ns:meta/\"/>".encodeToByteArray(),
            ),
        )
        val png = assertNotNull(MediaBytes.scrubPng(camera), "the picture is written without its metadata")
        assertTrue(MediaBytes.pngMetadataFree(png) && !MediaBytes.pngMetadataFree(camera), "no EXIF, XMP or comment")
        assertContentEquals(tinyPng(seed), png)
        val photoFile = outgoing.newFile("png").apply { writeBytes(png) }
        val photo = OutgoingAttachment(
            photoFile.name, MediaKind.IMAGE, "image/png", png.size.toLong(), sha256Hex(png), 8, 8, BlurhashEncoder.encode(tinyPixels(seed), 8, 8),
        )
        val notes = "Hallenzeiten im Winter: Mo-Fr 10-23 Uhr, Sa-So 9-22 Uhr ${UUID.randomUUID()}\n".repeat(12).encodeToByteArray()
        val notesFile = outgoing.newFile("bin").apply { writeBytes(notes) }
        val textFile = OutgoingAttachment(notesFile.name, MediaKind.FILE, "text/plain", notes.size.toLong(), sha256Hex(notes), filename = "hallenzeiten.txt")

        val localId = joiner.outbox.send(streamId, "photo and notes", emptyList(), attachments = listOf(photo, textFile))
        val done = withTimeout(90_000) {
            joiner.outbox.items.first { items -> items.firstOrNull { it.localId == localId }?.state.let { it == OutgoingState.SENT || it == OutgoingState.FAILED } }
        }.first { it.localId == localId }
        if (done.state != OutgoingState.SENT) println("community-it: message with media not sent: ${done.error}")
        assertEquals(OutgoingState.SENT, done.state, "message with media: ${done.error}")
        val event = assertNotNull(done.event)
        val imetas = event.tags.filter { it[0] == "imeta" }
        assertEquals(2, imetas.size, "one imeta per attachment: ${event.tags}")
        assertTrue(imetas[1].contains("filename hallenzeiten.txt"), "the file keeps its name: ${imetas[1]}")
        assertTrue(outgoing.fileOf(photo.localName)?.exists() != true && outgoing.fileOf(textFile.localName)?.exists() != true, "sent: the prepared files are gone")
        println("community-it: sent a picture (${png.size} bytes) and a file (${notes.size} bytes) with ${imetas.size} imeta")

        val message = withTimeout(30_000) { owner.streamTimeline(streamId).first { s -> s.messages.any { it.id == event.id } } }
            .messages.first { it.id == event.id }
        val media = MessageMedia.of(message.displayContent, message.carriedTags, endpoint, allowInsecure = true)
        assertEquals("photo and notes", media.text, "the links leave the text")
        val image = media.attachments.single { it.kind == MediaKind.IMAGE }
        val file = media.attachments.single { it.kind == MediaKind.FILE }
        assertEquals("hallenzeiten.txt", file.filename)
        val http = CommunityMediaHttp(endpoint, MediaReadTokens(endpoint.host, ownerSigner, clock) { false }, allowInsecure = true)
        assertContentEquals(png, http.bytes(image.ref, "image/png", CommunityMediaStore.IMAGE_MAX_BYTES))
        assertContentEquals(notes, http.bytes(file.ref, null, OutgoingFiles.FILE_MAX_BYTES))
        outgoing.dir.deleteRecursively()
    }

    /**
     * An 8 × 8 RGB PNG with only IHDR, IDAT and IEND: the relay refuses pictures with metadata
     * chunks. [extra] chunks go after IHDR (metadata as a phone may write it).
     */
    private fun tinyPng(seed: Int = (System.nanoTime() and 0x3F).toInt(), extra: List<Pair<String, ByteArray>> = emptyList()): ByteArray {
        val size = 8
        val raw = ByteArrayOutputStream()
        for (y in 0 until size) {
            raw.write(0)
            for (x in 0 until size) {
                raw.write(30 * x)
                raw.write(200 - 20 * y)
                raw.write(seed + 60)
            }
        }
        val deflater = Deflater().apply { setInput(raw.toByteArray()); finish() }
        val idat = ByteArrayOutputStream()
        val buffer = ByteArray(1024)
        while (!deflater.finished()) idat.write(buffer, 0, deflater.deflate(buffer))
        deflater.end()
        fun chunk(type: String, data: ByteArray): ByteArray {
            val crc = CRC32().apply { update(type.toByteArray()); update(data) }.value
            return ByteBuffer.allocate(12 + data.size).putInt(data.size).put(type.toByteArray()).put(data).putInt(crc.toInt()).array()
        }
        val header = ByteBuffer.allocate(13).putInt(size).putInt(size).put(8).put(2).put(0).put(0).put(0).array()
        val signature = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val metadata = extra.fold(ByteArray(0)) { all, (type, data) -> all + chunk(type, data) }
        return signature + chunk("IHDR", header) + metadata + chunk("IDAT", idat.toByteArray()) + chunk("IEND", ByteArray(0))
    }

    /** [tinyPng]'s pixels as ARGB, for its blurhash. */
    private fun tinyPixels(seed: Int) = IntArray(64) { i ->
        val x = i % 8
        val y = i / 8
        (0xFF shl 24) or ((30 * x) shl 16) or ((200 - 20 * y) shl 8) or (seed + 60)
    }

    /**
     * Search (S15) as the app runs it: `POST /query` with NIP-50, `search_sort` and `search_mode`
     * ([SearchFilters]), then the phone's filters. The relay's index is a generated column, so a
     * message is found once its insert commits; the poll covers a read replica and the relay's
     * 10 s cache of the rooms a key may read. Prints the counts, never the texts.
     */
    private suspend fun checkSearch(
        endpoint: CommunityEndpoint,
        ownerSigner: JvmTestSigner,
        scope: CoroutineScope,
        owner: CommunityClient,
        joiner: CommunityClient,
        streamId: String,
    ) {
        // One token of letters and digits: Postgres' `simple` parser keeps it whole.
        val word = "zq" + UUID.randomUUID().toString().replace("-", "").take(12)
        val term = assertNotNull(SearchTerm.of(word))
        val shown = owner.sendMessage(streamId, "search check $word").also { assertAccepted(it) }.event
        val privateId = UUID.randomUUID().toString()
        assertAccepted(owner.session.publish(createChannel(privateId, "it-private-${privateId.take(6)}", "stream", visibility = "private")))
        val secret = owner.sendMessage(privateId, "private $word").also { assertAccepted(it) }.event

        // The owner, a member of both rooms, gets both from the relay: the private one is in the index.
        withTimeout(30_000) {
            while (owner.api.query(listOf(SearchFilters.messages(term))).map { it.id }.containsAll(listOf(shown.id, secret.id)).not()) delay(1_000)
        }
        val everywhere = withTimeout(30_000) {
            var page = joiner.search.messages(term, null, null)
            while (page.messages.none { it.id == shown.id }) {
                delay(1_000)
                page = joiner.search.messages(term, null, null)
            }
            page
        }
        assertTrue(secret.id !in everywhere.ids, "the relay does not send the private room's message to a non-member")
        val inRoom = joiner.search.messages(term, streamId, null)
        assertEquals(listOf(shown.id), inRoom.messages.map { it.id })
        val inPrivate = joiner.search.messages(term, privateId, null)
        assertTrue(inPrivate.ids.isEmpty(), "naming the private room finds nothing")
        println("community-it: search found ${everywhere.messages.size} everywhere, ${inRoom.messages.size} in the room, ${inPrivate.ids.size} in a private room not joined")

        // The DM the DM step left (shown again for the joiner): a member finds its message, in the DM and everywhere.
        val dmId = assertNotNull(DirectMessages.find(joiner.rooms.value.rooms, setOf(owner.me, joiner.me)), "the DM step's DM is in the joiner's list")
        val direct = owner.sendMessage(dmId, "direct $word").also { assertAccepted(it) }.event
        val inDm = withTimeout(30_000) {
            var page = joiner.search.messages(term, dmId, null)
            while (page.messages.none { it.id == direct.id }) {
                delay(1_000)
                page = joiner.search.messages(term, dmId, null)
            }
            page
        }
        assertEquals(listOf(direct.id), inDm.messages.map { it.id }, "only the DM's message, in the DM")
        assertTrue(joiner.search.messages(term, null, null).messages.any { it.id == direct.id }, "and everywhere")
        println("community-it: search found the DM's message for a member of the DM")

        // A third key, let in as the S14b step lets one in, is a member outside the DM: the message,
        // already found above, comes to it neither everywhere nor when it names the DM (or the relay
        // refuses). Its search must work first: it polls, as the joiner's do, until it finds the open
        // room's message with the same word, so an empty answer cannot pass for a denial.
        val outsiderSigner = JvmTestSigner()
        val outsiderJoin = CommunityJoin(CommunityApi(endpoint, OkHttpCommunityHttp(http), outsiderSigner, JvmTestVerifier, clock))
        val invite = assertNotNull(CommunityInvite.parse(mintInvite(endpoint, ownerSigner), allowInsecure = true))
        assertIs<ClaimResult.Joined>(outsiderJoin.join(invite, assertNotNull(outsiderJoin.rules()), ageConfirmed = true))
        val outsider = clientFor(endpoint, outsiderSigner, scope)
        outsider.start()
        try {
            withTimeout(30_000) { outsider.session.state.first { it == SessionState.Ready } }
            val outside = withTimeout(30_000) {
                var page = outsider.search.messages(term, null, null).ids
                while (shown.id !in page) {
                    delay(1_000)
                    page = outsider.search.messages(term, null, null).ids
                }
                page
            }
            assertTrue(direct.id !in outside, "the relay does not send a DM's message to a member outside it")
            val named: Set<String> = try {
                outsider.search.messages(term, dmId, null).ids
            } catch (e: CommunityException) {
                // Only the relay's refusal counts as nothing; a server error, a rate limit or an
                // unreadable answer proves nothing and fails the check.
                val reason = e.message.orEmpty().take(80)
                if (!e.message.orEmpty().startsWith("query: HTTP 403 ")) {
                    println("community-it: naming the DM, the relay failed instead of refusing: $reason")
                    throw AssertionError("naming the DM: not a refusal: $reason", e)
                }
                println("community-it: naming the DM, the relay refused: $reason")
                emptySet()
            }
            assertTrue(direct.id !in named, "naming the DM finds nothing for a member outside it")
            println("community-it: a member outside the DM found ${outside.size} everywhere, ${named.size} naming the DM")
        } finally {
            outsider.stop()
        }

        // People: `POST /profiles/search` by the display name the joiner set.
        val people = owner.search.people(assertNotNull(SearchTerm.of("CI joiner")), online = true)
        assertTrue(people.any { it.pubkey == joiner.me && it.label == "CI joiner" }, "the joiner is found by name")
        assertTrue(people.none { it.pubkey == owner.me }, "the searcher is left out")
        println("community-it: people search found ${people.size}")
    }

    private fun assertAccepted(result: com.cruxcoach.communityclient.PublishResult) {
        // Printed too: the workflow shows only `community-it:` lines of the test output.
        if (!result.accepted) println("community-it: relay refused kind ${result.event.kind}: ${result.message}")
        assertTrue(result.accepted, "relay refused kind ${result.event.kind}: ${result.message}")
    }
}
