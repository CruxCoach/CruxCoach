package com.cruxcoach.android.communityclient

import android.app.Application
import android.view.WindowManager
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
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
import com.cruxcoach.communityclient.SystemNotice
import com.cruxcoach.communityclient.ThreadSummary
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
 * Design review of the room screen: the dates of yesterday and today in a read room with a plain
 * "↓", a run of one author, the "New" line with "↓" and the count of unread messages, reactions
 * and "↩ 3", a mention, 30 joins folded and unfolded, the welcome text with a buzz:// and an https
 * link, an own message on its way and one that failed, the header with members, "Read only" and
 * the timer counted from the newest message, and the canvas card. Every
 * screen dark and light, English and German, at 320 and 411 dp and font scale 1.0 and 2.0 into
 * `CRUXCOACH_UI_REVIEW_DIR`. Skipped unless that variable is set. Invented names, initials only.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CommunityRoomUiReviewTest(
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
        const val WELCOME = "0a4c8e21-7b3d-4f6a-8e15-9c2d4b6a8f03"
        const val NEWS = "3e7b1d95-2a4c-4e8f-a3b6-5d9c1e7f2a64"
        val ME = "b0".repeat(32)
        val MIRA = "a1".repeat(32)
        val JONAS = "c2".repeat(32)
        val LENA = "d3".repeat(32)
        val TOBI = "e4".repeat(32)
        val BOT = "f5".repeat(32)
        val PROFILES = listOf(
            ME to "Kai Weber", MIRA to "Mira Stein", JONAS to "Jonas Berg", LENA to "Lena Kraft", TOBI to "Tobi Hahn", BOT to "Welcome Bot",
        ).associate { (key, name) -> key to CommunityProfile(key, name, null, null, 1) }
        val NAMES = mapOf(ROOM to "boulder-treff", WELCOME to "welcome-everyone", NEWS to "ankuendigungen")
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
            java.io.File(dir, "${prefix}room-$name-$variant.png").outputStream().use {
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

    private fun msg(author: String, at: Long, text: String, mentions: List<String> = emptyList(), reactions: Map<String, Set<String>> = emptyMap(), room: String = ROOM) =
        CommunityMessage(hex(++counter), room, author, at, 9, text, thread = null, isBroadcast = false, mentions = mentions, reactions = reactions)

    private fun joined(who: String, at: Long, room: String = ROOM) = CommunityMessage(
        hex(++counter), room, "aa".repeat(32), at, 40099, "{}", thread = null, isBroadcast = false, mentions = emptyList(),
        notice = SystemNotice(SystemNotice.Type.MEMBER_JOINED, who, who, null),
    )

    private fun channel(id: String, joinRole: String = "member", about: String = "", ttlSeconds: Long? = null, ttlDeadline: Long? = null) = CommunityChannel(
        id = id, name = NAMES.getValue(id), type = ChannelType.STREAM, about = about, topic = null, isPrivate = false, isHidden = false,
        isArchived = false, joinRole = joinRole, labels = emptyList(), creator = null, createdAt = null, revisionAt = 1,
        ttlSeconds = ttlSeconds, ttlDeadline = ttlDeadline,
    )

    private fun members(count: Int, extra: List<ChannelMember> = emptyList()) =
        extra + (0 until count - extra.size).map { ChannelMember("%064x".format(5000 + it), "member") }

    private fun state(
        room: RoomListItem,
        messages: List<CommunityMessage>,
        members: List<ChannelMember>,
        readMark: Long? = null,
        /** Read on this screen up to here; by default the read mark. */
        readUpTo: Long? = null,
        outgoing: List<OutgoingMessage> = emptyList(),
        threads: Map<String, ThreadSummary> = emptyMap(),
        expanded: Set<String> = emptySet(),
        canvas: String? = null,
        focus: String? = null,
        infoOpen: Boolean = false,
        now: Long = at(0, 12, 0),
        hidden: Set<String> = emptySet(),
    ): RoomScreenState {
        val items = buildTimeline(messages, threads, outgoing, ME, readMark, quietJoiners(room.channel.name, members, PROFILES), expanded, hidden, ::dayOf)
        return RoomScreenState(
            channelId = room.channel.id, room = room, header = roomHeader(room, members, canvas, now, messages.maxOfOrNull { it.createdAt }), items = items, loading = false,
            people = roomPeople(PROFILES, members, shownPeople(messages), ME), me = ME, today = dayOf(now), roomNames = NAMES, members = members.map { it.pubkey },
            focus = focus?.let { f -> if (f == "last") items.last().key else f }, infoOpen = infoOpen,
            readUpTo = readUpTo ?: readMark ?: 0L,
        )
    }

    private val boulder = RoomListItem(channel(ROOM, about = "Wer klettert wann und wo?"), isMember = true, lastActivityAt = null, myRole = "member")

    /** Yesterday and today; Mira's run; read up to 10:05, so the line sits above Jonas. */
    private val dayMessages by lazy {
        listOf(
            msg(TOBI, at(1, 18, 40), "Halle hat morgen ab 10 Uhr offen."),
            msg(LENA, at(1, 21, 5), "Danke dir!"),
            msg(MIRA, at(0, 10, 2), "Guten Morgen!"),
            msg(MIRA, at(0, 10, 3), "Wer ist heute Abend am **Kilterboard**?"),
            msg(MIRA, at(0, 10, 5), "Ich wäre ab 19 Uhr da."),
            msg(JONAS, at(0, 10, 31), "Bin dabei. Neue Probleme im 40°-Bereich sind geschraubt.", reactions = mapOf("👍" to setOf(MIRA, LENA, TOBI), "🔥" to setOf(MIRA))),
            msg(LENA, at(0, 11, 12), "@Kai Weber kommst du auch mit?", mentions = listOf(ME)),
            msg(TOBI, at(0, 11, 20), "Ich bringe Tape mit."),
        )
    }
    private val readMark get() = at(0, 10, 5)
    private val jonasThread get() = mapOf(dayMessages[5].id to ThreadSummary(dayMessages[5].id, 3, 3, at(0, 11, 0), listOf(MIRA, TOBI)))

    private fun ownOutgoing(): List<OutgoingMessage> {
        fun event(n: Int, at: Long) = CommunityEvent(hex(900 + n), ME, at, 9, listOf(listOf("h", ROOM)), "x", "5a".repeat(64))
        return listOf(
            OutgoingMessage("local-1", ROOM, "Bin um 19 Uhr da.", emptyList(), at(0, 11, 58), event(1, at(0, 11, 58))),
            OutgoingMessage("local-2", ROOM, "Hat jemand Chalk übrig?", emptyList(), at(0, 11, 59), event(2, at(0, 11, 59)), OutgoingState.FAILED, "rate-limited: slow down"),
        )
    }

    @Composable
    private fun Room(state: RoomScreenState) = CommunityRoomContent(state, RoomActions())

    /** The top of a room read to the end: yesterday, today, Mira's run of three, a plain "↓" (nothing unread), members chip. */
    @Test
    fun days() = shoot("days", waitFor = "Halle hat morgen") {
        Room(state(boulder, dayMessages, members(14), readMark = dayMessages.last().createdAt, threads = jonasThread, focus = dayMessages[0].id))
    }

    /** Opened with unread messages: at the "New" line, "↓" with the count of unread messages below. */
    @Test
    fun newLine() = shoot("new", waitFor = "Bin dabei") {
        Room(state(boulder, dayMessages, members(14), readMark = readMark, threads = jonasThread))
    }

    /** The end: reactions and "↩ 3", the mention, an own message on its way and one refused. */
    @Test
    fun end() = shoot("end", waitFor = "Chalk") {
        Room(state(boulder, dayMessages, members(14), readMark = readMark, threads = jonasThread, outgoing = ownOutgoing(), focus = "last"))
    }

    private val joinMessages by lazy {
        listOf(msg(MIRA, at(0, 9, 0), "Willkommen an alle Neuen!")) +
            (0 until 30).map { joined("%064x".format(7000 + it), at(0, 9, 10) + it * 60) } +
            listOf(msg(JONAS, at(0, 10, 0), "Viele neue Gesichter heute."))
    }

    /** 30 joins between two messages, folded into one row. */
    @Test
    fun joins() = shoot("joins", waitFor = "neue Gesichter") {
        Room(state(boulder, joinMessages, members(44), focus = "last"))
    }

    /** The same 30 joins unfolded. */
    @Test
    fun joinsOpen() = shoot("joins-open", waitFor = "Willkommen an alle") {
        // A run is known by its newest join.
        Room(state(boulder, joinMessages, members(44), expanded = setOf(joinMessages[30].id), focus = joinMessages[0].id))
    }

    /** welcome-everyone: the greeter's join shows here, the own join does not; the welcome text with a buzz:// and an https link. */
    @Test
    fun welcome() = shoot("welcome", waitFor = "Community guide") {
        val room = RoomListItem(channel(WELCOME, about = "Say hi, ask a question, or share what brought you here."), isMember = true, lastActivityAt = null, myRole = "member")
        val messages = listOf(
            joined(BOT, at(0, 8, 0), WELCOME),
            msg(MIRA, at(0, 8, 30), "Morning everyone!", room = WELCOME),
            joined(LENA, at(0, 9, 30), WELCOME),
            joined(ME, at(0, 11, 0), WELCOME),
            msg(
                BOT, at(0, 11, 0),
                "Welcome @Kai Weber! Say hi here, then find climbing partners in buzz://channel/$ROOM.\n\n" +
                    "Community guide: https://example.org/community/guide",
                mentions = listOf(ME), room = WELCOME,
            ),
        )
        Room(state(room, messages, members(9, listOf(ChannelMember(BOT, "bot"))), focus = "last"))
    }

    /**
     * An announce room as a guest: members, "Read only" and the cleanup timer in the header; the
     * read-only bar. The stored deadline is behind: the timer counts a day from today's 9:00 message (21 h).
     */
    @Test
    fun readOnly() = shoot("read-only", waitFor = "Saisonstart") {
        val now = at(0, 12, 0)
        val channel = channel(NEWS, joinRole = "guest", about = "Neuigkeiten der Halle", ttlSeconds = 86_400, ttlDeadline = at(2, 10, 0))
        val room = RoomListItem(channel, isMember = true, lastActivityAt = null, myRole = "guest")
        val messages = listOf(
            msg(MIRA, at(1, 17, 0), "Am Samstag ist Saisonstart mit neuen Routen."),
            msg(MIRA, at(0, 9, 0), "Die Halle schließt heute um 21 Uhr."),
        )
        Room(state(room, messages, members(128, listOf(ChannelMember(MIRA, "owner"), ChannelMember(ME, "guest"))), now = now))
    }

    /** The canvas as the info card: Markdown, a buzz:// link with the room's name, an https link, an image that stays a link. */
    @Test
    fun canvas() = shoot("canvas", waitFor = "Dienstags") {
        val canvas = "# Willkommen im Boulder-Treff\n\n" +
            "- Dienstags ab 19 Uhr in der Halle\n" +
            "- Fragen? buzz://channel/$WELCOME\n" +
            "- Regeln: https://example.org/regeln\n\n" +
            "![Hallenplan](https://tracker.example/plan.png)"
        Room(state(boulder, dayMessages, members(14), readMark = readMark, threads = jonasThread, canvas = canvas, infoOpen = true))
    }
}
