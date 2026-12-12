package com.cruxcoach.android.communityclient

import android.app.Application
import android.view.WindowManager
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import com.cruxcoach.android.data.DarkModeSetting
import com.cruxcoach.android.ui.theme.CruxCoachTheme
import com.cruxcoach.communityclient.ChannelMember
import com.cruxcoach.communityclient.ChannelType
import com.cruxcoach.communityclient.CommunityChannel
import com.cruxcoach.communityclient.CommunityEvent
import com.cruxcoach.communityclient.CommunityMessage
import com.cruxcoach.communityclient.CommunityProfile
import com.cruxcoach.communityclient.OutgoingMessage
import com.cruxcoach.communityclient.OutgoingState
import com.cruxcoach.communityclient.RoomListItem
import com.cruxcoach.communityclient.ForumComment
import com.cruxcoach.communityclient.ForumView
import com.cruxcoach.communityclient.ThreadRef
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
import java.time.LocalDate
import java.time.ZoneId

/**
 * Design review of threads and forums: a thread opened at its "New" line with "↓" and the
 * unread count, a long thread opened at its end (runs, reactions, a mention, a hidden run), a
 * failed and a pending own reply, a broadcast reply with "also in room", the forum's topics by
 * activity and by age with unread dots (a hidden person's topic, a failed own topic), an empty
 * forum, the new-topic sheet, and a forum topic with its comments; a thread offline (from the cache,
 * and with no replies yet) and connecting, with the room's connection line. Every screen dark and light,
 * English and German, at 320 and 411 dp and font scale 1.0 and 2.0 into `CRUXCOACH_UI_REVIEW_DIR`.
 * Skipped unless that variable is set. Invented names, initials only.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CommunityThreadUiReviewTest(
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
        const val FORUM = "1f2e3d4c-0000-4000-8000-000000000001"
        val ME = "b0".repeat(32)
        val MIRA = "a1".repeat(32)
        val JONAS = "c2".repeat(32)
        val LENA = "d3".repeat(32)
        val TOBI = "e4".repeat(32)
        val BOT = "f5".repeat(32)
        val PROFILES = listOf(
            ME to "Kai Weber", MIRA to "Mira Stein", JONAS to "Jonas Berg", LENA to "Lena Kraft", TOBI to "Tobi Hahn", BOT to "Welcome Bot",
        ).associate { (key, name) -> key to CommunityProfile(key, name, null, null, 1) }
        val NAMES = mapOf(ROOM to "boulder-treff", FORUM to "hallen-forum")
    }

    private val dir: String? = System.getenv("CRUXCOACH_UI_REVIEW_DIR")
    private val prefix: String = System.getenv("CRUXCOACH_UI_REVIEW_PREFIX") ?: ""
    private val variant = "$locale-${if (dark) "dark" else "light"}-w$width-f${if (fontScale > 1f) "2" else "1"}"

    private val zone = ZoneId.systemDefault()
    private val today = LocalDate.of(2026, 12, 6)
    private fun at(daysAgo: Long, hour: Int, minute: Int) = today.minusDays(daysAgo).atTime(hour, minute).atZone(zone).toEpochSecond()
    private fun dayOf(seconds: Long) = java.time.Instant.ofEpochSecond(seconds).atZone(zone).toLocalDate().toEpochDay()

    /** Sets language, size and font scale before the compose rule starts its activity. */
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

    /** Renders [content], waits until [waitFor] shows (Markdown is parsed in the background), and saves the screen. */
    private fun shoot(name: String, waitFor: String, content: @Composable () -> Unit) {
        var view: android.view.View? = null
        compose.setContent {
            view = LocalView.current
            CruxCoachTheme(if (dark) DarkModeSetting.DARK else DarkModeSetting.LIGHT) {
                Surface(Modifier.fillMaxSize()) { content() }
            }
        }
        compose.waitForIdle()
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(waitFor, substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        compose.runOnIdle {
            val root = requireNotNull(view)
            val bitmap = android.graphics.Bitmap.createBitmap(root.width, root.height, android.graphics.Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bitmap)
            root.draw(canvas)
            // Dialogs live in windows of their own: draw them on top, dimmed as on the phone.
            windows().filter { it !== root.rootView && it.width > 0 }.forEach { w ->
                val panel = (w.layoutParams as? WindowManager.LayoutParams)?.type == WindowManager.LayoutParams.TYPE_APPLICATION_PANEL
                if (!panel) canvas.drawColor(android.graphics.Color.argb(0x52, 0, 0, 0))
                val at = IntArray(2).also { w.getLocationOnScreen(it) }
                canvas.save(); canvas.translate(at[0].toFloat(), at[1].toFloat()); w.draw(canvas); canvas.restore()
            }
            java.io.File(dir!!).mkdirs()
            java.io.File(dir, "${prefix}thread-$name-$variant.png").outputStream().use {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
            bitmap.recycle()
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun windows(): List<android.view.View> = runCatching {
        val global = Class.forName("android.view.WindowManagerGlobal")
        val instance = global.getMethod("getInstance").invoke(null)
        (global.getDeclaredField("mViews").apply { isAccessible = true }.get(instance) as List<android.view.View>).toList()
    }.getOrDefault(emptyList())

    // ── Fixtures ─────────────────────────────────────────────────────────────

    private var counter = 0
    private fun hex(n: Int) = n.toString(16).padStart(64, '0')
    private val now get() = at(0, 12, 0)

    private fun msg(
        author: String, at: Long, text: String, room: String = ROOM, kind: Int = 9, root: String? = null,
        mentions: List<String> = emptyList(), reactions: Map<String, Set<String>> = emptyMap(), broadcast: Boolean = false,
    ) = CommunityMessage(
        hex(++counter), room, author, at, kind, text, thread = root?.let { ThreadRef(it, it) }, isBroadcast = broadcast,
        mentions = mentions, reactions = reactions,
    )

    private fun channel(id: String, type: ChannelType) = CommunityChannel(
        id = id, name = NAMES.getValue(id), type = type, about = "", topic = null, isPrivate = false, isHidden = false,
        isArchived = false, joinRole = "member", labels = emptyList(), creator = null, createdAt = null, revisionAt = 1,
    )

    private val boulder = RoomListItem(channel(ROOM, ChannelType.STREAM), isMember = true, lastActivityAt = null, myRole = "member")
    private val forumRoom = RoomListItem(channel(FORUM, ChannelType.FORUM), isMember = true, lastActivityAt = null, myRole = "member")
    private val members = listOf(MIRA, JONAS, LENA, TOBI, ME).map { ChannelMember(it, "member") }

    private fun timeline(room: RoomListItem, items: List<TimelineItem>, messages: List<CommunityMessage>, readUpTo: Long, hidden: Set<String>) = RoomScreenState(
        channelId = room.channel.id, room = room, isForum = room.channel.type == ChannelType.FORUM, header = RoomHeader(name = room.channel.name),
        items = items, loading = false, people = roomPeople(PROFILES, members, shownPeople(messages), ME), hidden = hidden, me = ME,
        today = dayOf(now), readUpTo = readUpTo, roomNames = NAMES, members = members.map { it.pubkey },
    )

    private fun thread(
        root: CommunityMessage,
        replies: List<CommunityMessage>,
        readMark: Long,
        room: RoomListItem = boulder,
        outgoing: List<OutgoingMessage> = emptyList(),
        hidden: Set<String> = emptySet(),
    ): ThreadScreenState {
        val items = buildThreadTimeline(root, replies, outgoing, ME, readMark, hidden, ::dayOf)
        return ThreadScreenState(timeline(room, items, listOf(root) + replies, readMark, hidden), root.id, isTopic = room === forumRoom)
    }

    /** Mira asks yesterday evening; Jonas and Lena answer; this morning Tobi, a run by Jonas, a mention of the user, Mira with reactions. */
    private val head by lazy { msg(MIRA, at(1, 18, 40), "Wer hat Lust auf eine **Kilter-Session** am Samstag?") }
    private val replies by lazy {
        val root = head.id
        listOf(
            msg(JONAS, at(1, 19, 2), "Ich, ab 14 Uhr.", root = root),
            msg(LENA, at(1, 19, 5), "Bin dabei, bringe meine Tochter mit.", root = root),
            msg(TOBI, at(0, 9, 10), "Samstag passt mir auch.", root = root),
            msg(JONAS, at(0, 9, 12), "Sollen wir einen Tisch im Café reservieren?", root = root),
            msg(JONAS, at(0, 9, 14), "Danach meine ich.", root = root),
            msg(LENA, at(0, 10, 30), "@Kai Weber kommst du auch?", root = root, mentions = listOf(ME)),
            msg(MIRA, at(0, 11, 0), "Super, dann um 14 Uhr an der Kilterwand!", root = root, reactions = mapOf("👍" to setOf(JONAS, LENA, ME), "🎉" to setOf(TOBI))),
        )
    }

    /** A long thread: twelve more replies yesterday evening before the ones above. */
    private val longReplies by lazy {
        val root = head.id
        val older = (0 until 12).map { n ->
            val who = listOf(JONAS, LENA, TOBI, MIRA)[n % 4]
            msg(who, at(1, 19, 10) + n * 420L, listOf("Wie lange?", "Bis 18 Uhr.", "Ich komme später.", "Kein Problem.")[n % 4] + " (${n + 1})", root = root)
        }
        older + replies.drop(2)
    }

    private fun event(n: Int, at: Long) = CommunityEvent(hex(900 + n), ME, at, 9, listOf(listOf("h", ROOM)), "x", "5a".repeat(64))

    @Composable
    private fun Thread(state: ThreadScreenState) = CommunityThreadContent(state, RoomActions())

    /** Opened with unread replies: the head with its room chip, the "New" line above Tobi, "↓" with the count. */
    @Test
    fun threadNew() = shoot("new", waitFor = "Samstag passt") {
        Thread(thread(head, replies, readMark = at(1, 19, 5)))
    }

    /** A long thread read to its end, opened there: runs, reactions, the mention, Tobi hidden as one quiet line. */
    @Test
    fun threadLong() = shoot("long", waitFor = "Kilterwand") {
        Thread(thread(head, longReplies, readMark = replies.last().createdAt, hidden = setOf(TOBI)))
    }

    /** The user's replies: one on its way (a clock), one refused with "Retry" and "×". */
    @Test
    fun threadFailed() = shoot("failed", waitFor = "Chalk") {
        val root = head.id
        val outgoing = listOf(
            OutgoingMessage("local-1", ROOM, "Ich komme um 15 Uhr.", emptyList(), at(0, 11, 58), event(1, at(0, 11, 58)), replyTo = ThreadRef(root, root)),
            OutgoingMessage("local-2", ROOM, "Hat jemand Chalk übrig?", emptyList(), at(0, 11, 59), event(2, at(0, 11, 59)), OutgoingState.FAILED, "rate-limited: slow down", replyTo = ThreadRef(root, root)),
        )
        Thread(thread(head, replies, readMark = replies.last().createdAt, outgoing = outgoing))
    }

    /** A reply Jonas also showed in the room: "also in room" under it. */
    @Test
    fun threadBroadcast() = shoot("broadcast", waitFor = "Treffpunkt") {
        val root = head.id
        val broadcast = msg(JONAS, at(0, 11, 30), "Treffpunkt ist der Eingang, bitte alle pünktlich!", root = root, broadcast = true)
        Thread(thread(head, replies + broadcast, readMark = broadcast.createdAt))
    }

    /** Earlier replies did not load: one line with "Retry" at the top; nothing loads by itself until then. */
    @Test
    fun threadOlderFailed() = shoot("older-failed", waitFor = t("Nicht geladen", "Not loaded")) {
        val state = thread(head, replies.take(3), readMark = replies[2].createdAt)
        Thread(state.copy(timeline = state.timeline.copy(hasMore = true, olderError = "closed: error: database error")))
    }

    /** Offline, the replies from the offline cache: the room's line under the app bar, "Offline" with "Retry". */
    @Test
    fun threadOffline() = shoot("offline", waitFor = "Kilterwand") {
        val state = thread(head, replies, readMark = replies.last().createdAt)
        Thread(state.copy(timeline = state.timeline.copy(loading = true, connection = ConnectionProblem.OFFLINE)))
    }

    /** Opened offline without a cache: no replies yet; the line with "Retry" instead of a spinner alone. */
    @Test
    fun threadOfflineEmpty() = shoot("offline-empty", waitFor = "Offline") {
        Thread(ThreadScreenState(RoomScreenState(channelId = ROOM, me = ME, connection = ConnectionProblem.OFFLINE), head.id))
    }

    /** Connecting again: the line with its spinner and no button, the replies stay. */
    @Test
    fun threadConnecting() = shoot("connecting", waitFor = "Kilterwand") {
        val state = thread(head, replies, readMark = replies.last().createdAt)
        Thread(state.copy(timeline = state.timeline.copy(connection = ConnectionProblem.CONNECTING)))
    }

    // ── Forum ────────────────────────────────────────────────────────────────

    private val forumMark get() = at(1, 20, 0)

    private val topics by lazy {
        listOf(
            msg(LENA, at(3, 9, 0), "Hallenregeln für den Winter\n\nAb Dezember gelten neue Öffnungszeiten.", room = FORUM, kind = 45001),
            msg(JONAS, at(0, 8, 30), "Suche Kletterpartner für Fontainebleau im Frühjahr", room = FORUM, kind = 45001),
            msg(ME, at(2, 17, 0), "Wer hat Erfahrung mit dem Kilter 12x12?", room = FORUM, kind = 45001),
            msg(TOBI, at(2, 12, 0), "Verkaufe Kletterschuhe, Größe 42", room = FORUM, kind = 45001),
            msg(MIRA, at(5, 18, 0), "Neue Routen im Überhang: Feedback, Wünsche und Ideen für die nächste Schraubrunde", room = FORUM, kind = 45001),
        )
    }

    private fun comments(topic: Int, vararg at: Pair<String, Long>) = topics[topic].id to at.mapIndexed { n, (who, time) -> ForumComment(hex(5000 + topic * 100 + n), who, time) }

    private val forumView by lazy {
        ForumView(
            posts = topics,
            comments = mapOf(
                comments(0, MIRA to at(2, 10, 0), JONAS to at(1, 9, 0), ME to at(1, 12, 0), MIRA to at(0, 10, 15)),
                comments(2, LENA to at(1, 8, 0), TOBI to at(1, 19, 0)),
                comments(3, JONAS to at(2, 13, 0), MIRA to at(2, 14, 0)),
                comments(4, *(0 until 7).map { listOf(LENA, JONAS, TOBI)[it % 3] to at(4, 9 + it, 0) }.toTypedArray()),
            ),
            loading = false,
        )
    }

    private fun forum(sort: ForumSort, view: ForumView = forumView, pending: List<OutgoingMessage> = emptyList()): RoomScreenState {
        val hidden = setOf(TOBI)
        return RoomScreenState(
            channelId = FORUM, room = forumRoom, isForum = true, header = roomHeader(forumRoom, members, null, now, view.newestAt), loading = false,
            forum = view, topics = forumCards(view, sort, ME, hidden, emptyMap(), forumMark), sort = sort, pendingTopics = pending,
            people = roomPeople(PROFILES, members, shownPeople(view.posts), ME), hidden = hidden, me = ME, today = dayOf(now),
            roomNames = NAMES, members = members.map { it.pubkey },
        )
    }

    /** By activity (the default): unread dots on Lena's topic (a new comment) and Jonas' new topic; Tobi's topic quiet; a refused own topic first. */
    @Test
    fun forumActive() = shoot("forum-active", waitFor = "Hallenregeln") {
        val failed = OutgoingMessage(
            "local-3", FORUM, "Tausche Crashpad gegen Seil\n\nGut erhalten.", emptyList(), at(0, 11, 50), null, OutgoingState.FAILED, "rate-limited: slow down",
            kind = 45001,
        )
        CommunityRoomContent(forum(ForumSort.ACTIVE, pending = listOf(failed)), RoomActions())
    }

    /** At the end of the topics an older page did not load: one line with "Retry", above "+"; nothing loads by itself until then. */
    @Test
    fun forumOlderFailed() = shoot("forum-older-failed", waitFor = t("Nicht geladen", "Not loaded")) {
        val state = forum(ForumSort.NEW).copy(hasMore = true, olderError = "closed: error: database error")
        CommunityRoomContent(state, RoomActions(), forumState = rememberLazyListState(initialFirstVisibleItemIndex = state.topics.size))
    }

    /** By age: Jonas' topic of today first, then the user's, Lena's, Tobi's and Mira's. */
    @Test
    fun forumNew() = shoot("forum-new", waitFor = "Fontainebleau") {
        CommunityRoomContent(forum(ForumSort.NEW), RoomActions())
    }

    /** No topics yet: the symbol, one line and "New topic". */
    @Test
    fun forumEmpty() = shoot("forum-empty", waitFor = t("Noch keine Themen", "No topics yet")) {
        CommunityRoomContent(forum(ForumSort.ACTIVE, ForumView(loading = false)), RoomActions())
    }

    /** "+" opened the sheet: the title line and a body with a mention. */
    @Test
    fun topicSheet() = shoot("forum-sheet", waitFor = "Sammelbestellung") {
        val draft = remember { TopicDraft(open = true, title = "Sammelbestellung Chalk", body = "Wer macht mit? @Mira Stein hatte gefragt.") }
        CommunityRoomContent(forum(ForumSort.ACTIVE), RoomActions(), topicDraft = draft)
    }

    /** Lena's topic as the head (the forum as its chip), the comments, the "New" line above Mira's new comment. */
    @Test
    fun forumTopic() = shoot("forum-topic", waitFor = "Silvester") {
        val root = topics[0].id
        val all = listOf(
            msg(MIRA, at(2, 10, 0), "Gilt das auch an Feiertagen?", room = FORUM, kind = 45003, root = root),
            msg(JONAS, at(1, 9, 0), "Steht am Aushang: ja.", room = FORUM, kind = 45003, root = root),
            msg(ME, at(1, 12, 0), "Danke für die Info!", room = FORUM, kind = 45003, root = root),
            msg(MIRA, at(0, 10, 15), "Und Silvester ist ab 16 Uhr zu.", room = FORUM, kind = 45003, root = root, reactions = mapOf("👍" to setOf(LENA))),
        )
        Thread(thread(topics[0], all, readMark = forumMark, room = forumRoom))
    }

    private fun t(de: String, en: String) = if (locale == "de") de else en
}
