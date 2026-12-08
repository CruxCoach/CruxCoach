package com.cruxcoach.android.communityclient

import android.app.Application
import android.graphics.BitmapFactory
import android.view.WindowManager
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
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
import com.cruxcoach.communityclient.MediaAttachment
import com.cruxcoach.communityclient.MediaReadTokens
import com.cruxcoach.communityclient.RoomListItem
import com.cruxcoach.communityclient.ThreadRef
import com.cruxcoach.communityclient.UnixClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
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
 * Design review of media in the room: one image, three images as a grid and five with "+1", an
 * image still loading (its blurhash), Amber's "Load images", video cards (with and without
 * poster), voice notes paused, playing and unplayable, file chips (a PDF, an APK with its
 * warning), a file being saved, a damaged and a failed image, the viewer with "Save", and a thread with an image
 * reply. Every screen dark and light, English and German, at 320 and 411 dp and font scale 1.0
 * and 2.0 into `CRUXCOACH_UI_REVIEW_DIR`. Skipped unless that variable is set. Drawn pictures
 * without people, invented names; nothing comes from a network.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CommunityMediaUiReviewTest(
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
        val ME = "b0".repeat(32)
        val MIRA = "a1".repeat(32)
        val JONAS = "c2".repeat(32)
        val LENA = "d3".repeat(32)
        val TOBI = "e4".repeat(32)
        val PROFILES = listOf(ME to "Kai Weber", MIRA to "Mira Stein", JONAS to "Jonas Berg", LENA to "Lena Kraft", TOBI to "Tobi Hahn")
            .associate { (key, name) -> key to CommunityProfile(key, name, null, null, 1) }
        val NAMES = mapOf(ROOM to "boulder-treff")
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
                base.evaluate()
            }
        }
    }

    @get:Rule(order = 1)
    val compose = createComposeRule()

    /** Renders [content], waits until [ready] (images load in the background), and saves the screen with its dialogs. */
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
            File(dir, "${prefix}media-$name-$variant.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun windows(): List<android.view.View> = runCatching {
        val global = Class.forName("android.view.WindowManagerGlobal")
        val instance = global.getMethod("getInstance").invoke(null)
        (global.getDeclaredField("mViews").apply { isAccessible = true }.get(instance) as List<android.view.View>).toList()
    }.getOrDefault(emptyList())

    private fun loaded(count: Int): () -> Boolean = {
        compose.onAllNodes(hasTestTag("community_media_image_loaded"), useUnmergedTree = true).fetchSemanticsNodes().size >= count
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
    private fun url(hash: String, ext: String) = "https://community.cruxcoach.org/media/$hash.$ext"

    private class FakeAudio(state: AudioState) : AudioControl {
        override val state = MutableStateFlow(state)
        override fun toggle(attachment: MediaAttachment, privateRoom: Boolean) = Unit
        override fun pause() = Unit
        override fun stop() = Unit
    }

    /** The community's media for a fixture: the drawn pictures as blobs of a fake server; [setup] marks some hanging or damaged. */
    private fun media(amber: Boolean = false, audio: AudioState = AudioState(), setup: FakeMediaNetwork.() -> Unit = {}): MediaEnv {
        val tokens = MediaReadTokens(endpoint.host, JvmTestSigner(), UnixClock { now }) { amber }
        val network = FakeMediaNetwork(tokens).apply {
            listOf(MediaFixtures.wall, MediaFixtures.volumes, MediaFixtures.board, MediaFixtures.chalk, MediaFixtures.poster).forEach { add(it) }
            setup()
        }
        val cache = MediaDiskCache(File(context.cacheDir, "media-review-${System.nanoTime()}"))
        val store = CommunityMediaStore(context, endpoint, tokens, network, cache, CoroutineScope(Job()), allowHardware = false)
        return MediaEnv(store, privateRoom = false, audio = FakeAudio(audio), openImages = { _, _ -> }, playVideo = {}, save = {})
    }

    private fun imageTag(png: ByteArray, alt: String? = null): List<String> {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeByteArray(png, 0, png.size, it) }
        val hash = MediaFixtures.sha256(png)
        return listOfNotNull(
            "imeta", "url ${url(hash, "png")}", "m image/png", "x $hash", "dim ${bounds.outWidth}x${bounds.outHeight}",
            "blurhash ${MediaFixtures.blurhashOf(png)}", "size ${png.size}", alt?.let { "alt $it" },
        )
    }

    private fun link(tag: List<String>) = "![image](${tag[1].removePrefix("url ")})"

    private fun msg(author: String, at: Long, text: String, tags: List<List<String>> = emptyList(), root: String? = null) = CommunityMessage(
        hex(++counter), ROOM, author, at, 9, text, thread = root?.let { ThreadRef(it, it) }, isBroadcast = false, mentions = emptyList(), carriedTags = tags,
    )

    /** A message with pictures, written as the Buzz apps do: the text, then one Markdown image per attachment. */
    private fun withImages(author: String, at: Long, text: String, vararg tags: List<String>) =
        msg(author, at, (listOf(text) + tags.map(::link)).filter { it.isNotEmpty() }.joinToString("\n\n"), tags.toList())

    private val boulder = RoomListItem(
        CommunityChannel(
            id = ROOM, name = "boulder-treff", type = ChannelType.STREAM, about = "", topic = null, isPrivate = false, isHidden = false,
            isArchived = false, joinRole = "member", labels = emptyList(), creator = null, createdAt = null, revisionAt = 1,
        ),
        isMember = true, lastActivityAt = null, myRole = "member",
    )
    private val members = listOf(MIRA, JONAS, LENA, TOBI, ME).map { ChannelMember(it, "member") }

    private fun state(items: List<TimelineItem>, messages: List<CommunityMessage>) = RoomScreenState(
        channelId = ROOM, room = boulder, header = RoomHeader(name = "boulder-treff"), items = items, loading = false,
        people = roomPeople(PROFILES, members, shownPeople(messages), ME), me = ME, today = dayOf(now), readUpTo = now,
        roomNames = NAMES, members = members.map { it.pubkey },
    )

    @Composable
    private fun Room(env: MediaEnv, vararg messages: CommunityMessage) {
        val list = messages.toList()
        val items = buildTimeline(list, emptyMap(), emptyList(), ME, null, emptySet(), emptySet(), dayOf = ::dayOf)
        CompositionLocalProvider(LocalCommunityMedia provides env) { CommunityRoomContent(state(items, list), RoomActions()) }
    }

    private val opener by lazy { msg(JONAS, at(0, 10, 2), "Neuer Boulder im Überhang, Grad 6b. Wer probiert?") }

    /** Mira's photo of the new boulder at its own size, below Jonas' question; Lena answers. */
    @Test
    fun single() {
        val env = media()
        shoot("single", loaded(1)) {
            Room(
                env, opener,
                withImages(MIRA, at(0, 10, 5), "So sieht er aus:", imageTag(MediaFixtures.wall, "Neuer Boulder mit orangen Griffen")),
                msg(LENA, at(0, 10, 9), "Sieht gut aus! Ich komme heute Abend."),
            )
        }
    }

    /** Three pictures in one row. */
    @Test
    fun grid() {
        val env = media()
        shoot("grid", loaded(3)) {
            Room(
                env, opener,
                withImages(TOBI, at(0, 10, 20), "Die neuen Volumen, das Board und ein Griff:", imageTag(MediaFixtures.volumes), imageTag(MediaFixtures.board), imageTag(MediaFixtures.chalk)),
            )
        }
    }

    /** Five pictures: 2 × 2, "+1" on the last tile. */
    @Test
    fun gridMore() {
        val env = media()
        shoot("grid5", loaded(4)) {
            Room(
                env, opener,
                withImages(
                    MIRA, at(0, 11, 0), "Fotos vom Umbau",
                    imageTag(MediaFixtures.wall), imageTag(MediaFixtures.volumes), imageTag(MediaFixtures.board), imageTag(MediaFixtures.chalk), imageTag(MediaFixtures.poster),
                ),
            )
        }
    }

    /** The user's photo still on its way: its blurhash in its place. */
    @Test
    fun loading() {
        val env = media { hanging += MediaFixtures.sha256(MediaFixtures.wall) }
        shoot("loading", shows("Projekt")) {
            Room(env, opener, withImages(ME, at(0, 11, 30), "Mein Projekt für heute", imageTag(MediaFixtures.wall)))
        }
    }

    /** Amber: images wait for one signature; "Load images" under each message's pictures. */
    @Test
    fun approve() {
        val env = media(amber = true)
        shoot("approve", shows(t("Bilder laden", "Load images"))) {
            Room(
                env, opener,
                withImages(MIRA, at(0, 10, 5), "So sieht er aus:", imageTag(MediaFixtures.wall)),
                withImages(TOBI, at(0, 10, 20), "", imageTag(MediaFixtures.volumes), imageTag(MediaFixtures.board)),
            )
        }
    }

    /** Two videos: one with its poster, length and size; one without poster (blurhash only). Nothing of them loads. */
    @Test
    fun video() {
        val env = media()
        val posterHash = MediaFixtures.sha256(MediaFixtures.poster)
        val first = MediaFixtures.sha256("video-1".encodeToByteArray())
        val second = MediaFixtures.sha256("video-2".encodeToByteArray())
        val withPoster = listOf("imeta", "url ${url(first, "mp4")}", "m video/mp4", "x $first", "dim 1280x720", "image ${url(posterHash, "png")}", "duration 42.3", "size 8400000")
        val bare = listOf("imeta", "url ${url(second, "mp4")}", "m video/mp4", "dim 720x1280", "blurhash ${MediaFixtures.blurhashOf(MediaFixtures.board)}", "duration 754", "size 61200000")
        shoot("video", loaded(1)) {
            Room(
                env,
                msg(JONAS, at(0, 9, 40), "Endlich geschafft!\n\n[video](${url(first, "mp4")})", listOf(withPoster)),
                msg(LENA, at(0, 9, 52), "Meine Beta dazu", listOf(bare)),
            )
        }
    }

    private fun voice(n: Int, seconds: Double): List<String> {
        val hash = MediaFixtures.sha256("voice-$n".encodeToByteArray())
        return listOf("imeta", "url ${url(hash, "mp4")}", "m video/mp4", "x $hash", "filename voice-note-176500000$n.mp4", "duration $seconds")
    }

    /** Voice notes: Lena's paused, the user's playing at 0:04 of 0:23. */
    @Test
    fun voice() {
        val lena = voice(1, 12.0)
        val mine = voice(2, 23.4)
        val env = media(audio = AudioState(url = mine[1].removePrefix("url "), playing = true, positionMs = 4_200, durationMs = 23_400))
        shoot("voice", shows("Treffpunkt")) {
            Room(
                env,
                msg(MIRA, at(0, 9, 30), "Treffpunkt morgen?"),
                msg(LENA, at(0, 9, 31), "[voice-note-1765000001.mp4](${lena[1].removePrefix("url ")})", listOf(lena)),
                msg(ME, at(0, 9, 33), "", listOf(mine)),
            )
        }
    }

    /** A voice note this phone cannot play: one line and "Save". */
    @Test
    fun voiceUnplayable() {
        val note = voice(3, 8.0)
        val env = media(audio = AudioState(url = note[1].removePrefix("url "), problem = MediaProblem.UNPLAYABLE))
        shoot("voice-unplayable", shows(t("abspielen", "played"))) {
            Room(env, msg(MIRA, at(0, 9, 30), "Treffpunkt morgen?"), msg(LENA, at(0, 9, 31), "", listOf(note)))
        }
    }

    /** Files: the winter plan as a PDF; the beta app as an APK, with its warning. */
    @Test
    fun files() {
        val pdf = MediaFixtures.sha256("plan".encodeToByteArray())
        val apk = MediaFixtures.sha256("apk".encodeToByteArray())
        val env = media()
        shoot("files", shows("Beta")) {
            Room(
                env,
                msg(
                    TOBI, at(0, 8, 15), "Hallenplan und die Beta-App zum Testen:",
                    listOf(
                        listOf("imeta", "url ${url(pdf, "pdf")}", "m application/pdf", "filename Hallenplan-Winter-2026.pdf", "size 1240000"),
                        listOf("imeta", "url ${url(apk, "apk")}", "m application/vnd.android.package-archive", "filename CruxCoach-0.2.7-beta.apk", "size 38500000"),
                    ),
                ),
            )
        }
    }

    /** "Save" on the plan: downloaded and checked before the save dialog opens, a spinner in place of the save symbol meanwhile. */
    @Test
    fun saving() {
        val pdf = MediaFixtures.sha256("plan".encodeToByteArray())
        val env = media { hanging += pdf }
        val message = msg(
            TOBI, at(0, 8, 15), "Hallenplan für den Winter:",
            listOf(listOf("imeta", "url ${url(pdf, "pdf")}", "m application/pdf", "filename Hallenplan-Winter-2026.pdf", "size 1240000")),
        )
        val attachment = env.store.media(message.content, message.carriedTags).attachments.single()
        val job = CoroutineScope(Dispatchers.IO).launch { runCatching { env.store.prepareSave(attachment, privateRoom = false) } }
        try {
            shoot("saving", { compose.onAllNodes(hasTestTag("community_media_saving"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }) {
                Room(env, message)
            }
        } finally {
            job.cancel()
        }
    }

    /** A damaged picture ("File damaged") and one the server did not give ("Not loaded" with "Retry"). */
    @Test
    fun corrupt() {
        val env = media {
            corrupt += MediaFixtures.sha256(MediaFixtures.wall)
            blobs.remove(MediaFixtures.sha256(MediaFixtures.chalk))
        }
        shoot("corrupt", shows(t("Nicht geladen", "Not loaded"))) {
            Room(
                env, opener,
                withImages(MIRA, at(0, 10, 5), "So sieht er aus:", imageTag(MediaFixtures.wall)),
                withImages(LENA, at(0, 10, 7), "Und von der Seite", imageTag(MediaFixtures.chalk)),
            )
        }
    }

    /** The viewer over the room: the photo full screen, close and "Save". */
    @Test
    fun viewer() {
        val env = media()
        val message = withImages(
            MIRA, at(0, 10, 5), "So sieht er aus:",
            imageTag(MediaFixtures.wall, "Neuer Boulder mit orangen Griffen"), imageTag(MediaFixtures.chalk),
        )
        shoot("viewer", loaded(3)) {
            Room(env, opener, message)
            ImageViewer(env.store.media(message.content, message.carriedTags).attachments, 0, env, onClose = {})
        }
    }

    /** A thread whose reply is a photo of the hold asked about. */
    @Test
    fun thread() {
        val env = media()
        val head = msg(MIRA, at(1, 18, 40), "Wer kennt diesen Griff? Liegt seit gestern an der Theke.")
        val replies = listOf(
            withImages(JONAS, at(1, 19, 2), "Der hier? Gehört zum roten Boulder.", imageTag(MediaFixtures.chalk)).copy(thread = ThreadRef(head.id, head.id)),
            msg(LENA, at(1, 19, 5), "Ja, der ist von der Kilterwand.", root = head.id),
        )
        val items = buildThreadTimeline(head, replies, emptyList(), ME, replies.last().createdAt, emptySet(), ::dayOf)
        val all = listOf(head) + replies
        shoot("thread", loaded(1)) {
            CompositionLocalProvider(LocalCommunityMedia provides env) {
                CommunityThreadContent(ThreadScreenState(state(items, all), head.id, isTopic = false), RoomActions())
            }
        }
    }
}
