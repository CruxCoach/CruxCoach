package com.cruxcoach.android.communityclient

import android.app.Application
import android.graphics.BitmapFactory
import android.view.WindowManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.cruxcoach.android.data.DarkModeSetting
import com.cruxcoach.android.ui.theme.CruxCoachTheme
import com.cruxcoach.communityclient.ChannelMember
import com.cruxcoach.communityclient.ChannelType
import com.cruxcoach.communityclient.CommunityChannel
import com.cruxcoach.communityclient.CommunityEndpoint
import com.cruxcoach.communityclient.CommunityMessage
import com.cruxcoach.communityclient.CommunityProfile
import com.cruxcoach.communityclient.ForumView
import com.cruxcoach.communityclient.MediaAttachment
import com.cruxcoach.communityclient.MediaKind
import com.cruxcoach.communityclient.MediaReadTokens
import com.cruxcoach.communityclient.OutgoingAttachment
import com.cruxcoach.communityclient.OutgoingMessage
import com.cruxcoach.communityclient.OutgoingState
import com.cruxcoach.communityclient.RoomListItem
import com.cruxcoach.communityclient.UnixClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/**
 * Design review of sending pictures and files: the "+" sheet, the composer with three pictures
 * and a file, the camera's controls (a drawn preview), the line after the camera was refused, a
 * message uploading with its share, a failed upload with "Retry" and ×, the line for a picture too
 * big, and the new-topic sheet with a picture. Every screen dark and light, English and German, at
 * 320 and 411 dp and font scale 1.0 and 2.0 into `CRUXCOACH_UI_REVIEW_DIR`. Skipped unless that
 * variable is set. Drawn pictures without people, invented names; nothing comes from a network.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CommunitySendMediaUiReviewTest(
    private val locale: String,
    private val dark: Boolean,
    private val width: Int,
    private val fontScale: Float,
) {
    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}-{1}-w{2}-f{3}")
        fun matrix(): List<Array<Any>> = buildList {
            for (locale in listOf("en", "de")) for (dark in listOf(true, false))
                for (width in listOf(320, 411)) for (scale in listOf(1.0f, 2.0f)) add(arrayOf(locale, dark, width, scale))
        }

        const val ROOM = "6d0f3a52-1c7e-4b9a-9f20-3e5a7c1b2d40"
        const val FORUM = "8a41c2d7-5e3b-4f90-a1c6-2b7d9e0f4a15"
        val ME = "b0".repeat(32)
        val MIRA = "a1".repeat(32)
        val JONAS = "c2".repeat(32)
        val LENA = "d3".repeat(32)
        val PROFILES = listOf(ME to "Kai Weber", MIRA to "Mira Stein", JONAS to "Jonas Berg", LENA to "Lena Kraft")
            .associate { (key, name) -> key to CommunityProfile(key, name, null, null, 1) }
        val NAMES = mapOf(ROOM to "boulder-treff", FORUM to "fragen")
    }

    private val dir: String? = System.getenv("CRUXCOACH_UI_REVIEW_DIR")
    private val prefix: String = System.getenv("CRUXCOACH_UI_REVIEW_PREFIX") ?: ""
    private val variant = "$locale-${if (dark) "dark" else "light"}-w$width-f${if (fontScale > 1f) "2" else "1"}"

    private val zone = ZoneId.systemDefault()
    private val today = LocalDate.of(2026, 12, 6)
    private fun at(daysAgo: Long, hour: Int, minute: Int) = today.minusDays(daysAgo).atTime(hour, minute).atZone(zone).toEpochSecond()
    private fun dayOf(seconds: Long) = java.time.Instant.ofEpochSecond(seconds).atZone(zone).toLocalDate().toEpochDay()
    private val now get() = at(0, 12, 0)

    @get:Rule(order = 0)
    val device = TestRule { base: Statement, _: Description ->
        object : Statement() {
            override fun evaluate() {
                Assume.assumeTrue(dir != null)
                val height = if (width == 320) 640 else 891
                RuntimeEnvironment.setQualifiers("$locale-w${width}dp-h${height}dp-${if (dark) "night" else "notnight"}-xhdpi")
                RuntimeEnvironment.setFontScale(fontScale)
                warmUpDecoder()
                base.evaluate()
            }
        }
    }

    @get:Rule(order = 1)
    val compose = createComposeRule()

    /**
     * Decodes one small file on the test thread first: Robolectric's native graphics set up their
     * class references on the first file decode and abort the JVM when two background threads race
     * there (the thumbnails decode off the main thread).
     */
    private fun warmUpDecoder() {
        val file = File.createTempFile("warm-up", ".png").apply { writeBytes(MediaFixtures.chalk) }
        try { BitmapFactory.decodeFile(file.path)?.recycle() } finally { file.delete() }
    }

    /** Renders [content], waits until [ready], and saves the screen with its dialogs and sheets. */
    private fun shoot(name: String, ready: () -> Boolean, content: @Composable () -> Unit) {
        var view: android.view.View? = null
        compose.setContent {
            view = LocalView.current
            CruxCoachTheme(if (dark) DarkModeSetting.DARK else DarkModeSetting.LIGHT) {
                Surface(Modifier.fillMaxSize()) { content() }
            }
        }
        compose.waitForIdle()
        compose.waitUntil(15_000) { ready() }
        compose.waitForIdle()
        compose.runOnIdle {
            val root = requireNotNull(view)
            val bitmap = android.graphics.Bitmap.createBitmap(root.width, root.height, android.graphics.Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bitmap)
            root.draw(canvas)
            windows().filter { it !== root.rootView && it.width > 0 }.forEach { w ->
                val panel = (w.layoutParams as? WindowManager.LayoutParams)?.type == WindowManager.LayoutParams.TYPE_APPLICATION_PANEL
                if (!panel) canvas.drawColor(android.graphics.Color.argb(0x52, 0, 0, 0))
                val at = IntArray(2).also { w.getLocationOnScreen(it) }
                canvas.save(); canvas.translate(at[0].toFloat(), at[1].toFloat()); w.draw(canvas); canvas.restore()
            }
            File(dir!!).mkdirs()
            File(dir, "${prefix}send-media-$name-$variant.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun windows(): List<android.view.View> = runCatching {
        val global = Class.forName("android.view.WindowManagerGlobal")
        val instance = global.getMethod("getInstance").invoke(null)
        (global.getDeclaredField("mViews").apply { isAccessible = true }.get(instance) as List<android.view.View>).toList()
    }.getOrDefault(emptyList())

    private fun thumbs(count: Int): () -> Boolean = {
        compose.onAllNodes(hasTestTag("community_attach_thumb_loaded"), useUnmergedTree = true).fetchSemanticsNodes().size >= count
    }

    private fun tagged(tag: String): () -> Boolean = {
        compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }

    private fun shows(text: String): () -> Boolean = {
        compose.onAllNodes(hasText(text, substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }

    private fun t(de: String, en: String) = if (locale == "de") de else en

    // ── Fixtures ─────────────────────────────────────────────────────────────

    private val context get() = ApplicationProvider.getApplicationContext<Application>()
    private val endpoint = CommunityEndpoint("community.cruxcoach.org")
    private var counter = 0
    private fun hex(n: Int) = n.toString(16).padStart(64, '0')

    /** The outgoing folder of this shot: the drawn pictures as prepared files. */
    private val outgoing by lazy { OutgoingFiles(File(context.cacheDir, "send-review-${System.nanoTime()}/outgoing")) }

    private fun picture(png: ByteArray): OutgoingAttachment {
        val file = outgoing.newFile("png").apply { writeBytes(png) }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeByteArray(png, 0, png.size, it) }
        return OutgoingAttachment(file.name, MediaKind.IMAGE, "image/png", png.size.toLong(), MediaFixtures.sha256(png), bounds.outWidth, bounds.outHeight)
    }

    private fun file(name: String, type: String, size: Long, n: Int): OutgoingAttachment =
        OutgoingAttachment(outgoing.newFile("bin").name, MediaKind.FILE, type, size, hex(900 + n), filename = name)

    private val wall by lazy { picture(MediaFixtures.wall) }
    private val volumes by lazy { picture(MediaFixtures.volumes) }
    private val board by lazy { picture(MediaFixtures.board) }
    private val plan by lazy { file("Hallenplan-Winter-2026.pdf", "application/pdf", 1_240_000, 1) }

    private fun attach(items: List<OutgoingAttachment>, notice: AttachNotice? = null, preparing: Int = 0) = AttachUi(
        state = AttachState(items.map { PickedItem(it.localName, it, it.kind == MediaKind.IMAGE) } + List(preparing) { PickedItem("pick-$it") }, notice),
        files = outgoing::fileOf,
        onAdd = {}, onRemove = {}, onDismissNotice = {}, onSettings = {},
    )

    private class FakeAudio : AudioControl {
        override val state = MutableStateFlow(AudioState())
        override fun toggle(attachment: MediaAttachment, privateRoom: Boolean) = Unit
        override fun pause() = Unit
        override fun stop() = Unit
    }

    /** The community's media with this shot's outgoing folder; nothing is loaded from anywhere. */
    private fun media(): MediaEnv {
        val tokens = MediaReadTokens(endpoint.host, JvmTestSigner(), UnixClock { now }) { false }
        val cache = MediaDiskCache(File(context.cacheDir, "media-review-${System.nanoTime()}"))
        val store = CommunityMediaStore(context, endpoint, tokens, FakeMediaNetwork(tokens), cache, CoroutineScope(Job()), allowHardware = false, outgoingDir = outgoing.dir)
        return MediaEnv(store, privateRoom = false, audio = FakeAudio(), openImages = { _, _ -> }, playVideo = {}, save = {})
    }

    private fun msg(author: String, at: Long, text: String) = CommunityMessage(
        hex(++counter), ROOM, author, at, 9, text, thread = null, isBroadcast = false, mentions = emptyList(), carriedTags = emptyList(),
    )

    private fun channel(id: String, name: String, type: ChannelType) = CommunityChannel(
        id = id, name = name, type = type, about = "", topic = null, isPrivate = false, isHidden = false,
        isArchived = false, joinRole = "member", labels = emptyList(), creator = null, createdAt = null, revisionAt = 1,
    )

    private val boulder = RoomListItem(channel(ROOM, "boulder-treff", ChannelType.STREAM), isMember = true, lastActivityAt = null, myRole = "member")
    private val forumRoom = RoomListItem(channel(FORUM, "fragen", ChannelType.FORUM), isMember = true, lastActivityAt = null, myRole = "member")
    private val members = listOf(MIRA, JONAS, LENA, ME).map { ChannelMember(it, "member") }

    private val talk by lazy {
        listOf(
            msg(JONAS, at(0, 10, 2), "Neue Griffe an der Kilterwand, wer hat Fotos?"),
            msg(LENA, at(0, 10, 9), "Ich war gestern da, schicke gleich welche."),
        )
    }

    private fun state(messages: List<CommunityMessage>, outgoing: List<OutgoingMessage> = emptyList()): RoomScreenState {
        val items = buildTimeline(messages, emptyMap(), outgoing, ME, null, emptySet(), emptySet(), dayOf = ::dayOf)
        return RoomScreenState(
            channelId = ROOM, room = boulder, header = RoomHeader(name = "boulder-treff"), items = items, loading = false,
            people = roomPeople(PROFILES, members, shownPeople(messages), ME), me = ME, today = dayOf(now), readUpTo = now,
            roomNames = NAMES, members = members.map { it.pubkey },
        )
    }

    @Composable
    private fun Room(state: RoomScreenState, attach: AttachUi?, env: MediaEnv? = null) {
        if (env == null) CommunityRoomContent(state, RoomActions(), attach = attach)
        else CompositionLocalProvider(LocalCommunityMedia provides env) { CommunityRoomContent(state, RoomActions(), attach = attach) }
    }

    /** "+" tapped: the sheet with photo, camera and file over the room. */
    @Test
    fun sheet() = shoot("sheet", shows(t("Kamera", "Camera"))) {
        Room(state(talk), attach(emptyList()))
        AttachSheet(onPhoto = {}, onCamera = {}, onFile = {}, onDismiss = {})
    }

    /** Three pictures in a row and the winter plan on its own line above the composer, each with ×. */
    @Test
    fun picked() = shoot("picked", thumbs(3)) {
        Room(state(talk), attach(listOf(wall, volumes, board, plan)))
    }

    /** The in-app camera: × at the top, the shutter at the bottom, over a drawn preview. */
    @Test
    fun camera() {
        val preview = BitmapFactory.decodeByteArray(MediaFixtures.wall, 0, MediaFixtures.wall.size).asImageBitmap()
        shoot("camera", tagged("community_camera_shutter")) {
            CameraControls(
                preview = { Image(preview, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) },
                busy = false, failed = false, onShutter = {}, onClose = {},
            )
        }
    }

    /** The camera was refused: one line above the composer, "Settings" next to it, and ×. */
    @Test
    fun cameraRefused() = shoot("camera-refused", tagged("community_attach_settings")) {
        Room(state(talk), attach(emptyList(), AttachNotice.CAMERA_REFUSED))
    }

    /** The user's message on its way: its pictures and file small, and the upload's share under them. */
    @Test
    fun uploading() {
        val env = media()
        val sending = OutgoingMessage(
            "local-1", ROOM, "Hier die neuen Griffe und der Plan:", emptyList(), at(0, 11, 58), null, OutgoingState.SENDING,
            attachments = listOf(wall, volumes, plan), uploadProgress = 0.42f,
        )
        shoot("uploading", thumbs(2)) {
            Room(state(talk, listOf(sending)), attach(emptyList()), env)
        }
    }

    /** The upload failed: the reason in one line with "Retry" and ×; the message keeps its pictures. */
    @Test
    fun failed() {
        val env = media()
        val failed = OutgoingMessage(
            "local-2", ROOM, "Die Kilterwand von links", emptyList(), at(0, 11, 59), null, OutgoingState.FAILED, "offline: not sent: upload",
            attachments = listOf(board, wall),
        )
        shoot("failed", { thumbs(2)() && tagged("community_outgoing_retry")() }) {
            Room(state(talk, listOf(failed)), attach(emptyList()), env)
        }
    }

    /** A picture over 40 MB was picked: one line above the picks; the picture before it stays. */
    @Test
    fun tooBig() = shoot("too-big", thumbs(1)) {
        Room(state(talk), attach(listOf(wall), AttachNotice.TOO_BIG_IMAGE))
    }

    /** The new-topic sheet with a title, a body, and a picture and the winter plan under it. */
    @Test
    fun topic() = shoot("topic", { thumbs(1)() && shows("Griffbrett")() }) {
        val draft = remember { TopicDraft(open = true, title = "Griffbrett für zu Hause", body = "Welches nehmt ihr? So sieht meins aus.") }
        val forum = RoomScreenState(
            channelId = FORUM, room = forumRoom, isForum = true, header = RoomHeader(name = "fragen"), loading = false,
            forum = ForumView(loading = false), people = roomPeople(PROFILES, members, emptySet(), ME), me = ME, today = dayOf(now),
            roomNames = NAMES, members = members.map { it.pubkey },
        )
        CommunityRoomContent(forum, RoomActions(), topicDraft = draft, attach = attach(listOf(board, plan)))
    }
}
