package com.cruxcoach.android.communityclient

import android.app.Application
import android.view.WindowManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.cruxcoach.android.data.DarkModeSetting
import com.cruxcoach.android.ui.theme.CruxCoachTheme
import com.cruxcoach.communityclient.ChannelMember
import com.cruxcoach.communityclient.ChannelType
import com.cruxcoach.communityclient.CommunityChannel
import com.cruxcoach.communityclient.CommunityMessage
import com.cruxcoach.communityclient.CommunityProfile
import com.cruxcoach.communityclient.ForumView
import com.cruxcoach.communityclient.RoomListItem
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
 * Design review of people and the action sheet (slice 6b): the sheet on an own message and on
 * someone else's as an admin, the honest delete confirmation, who reacted, two members with one
 * name (rows and the mention picker), names in messages and the suggestions for them, the member
 * list and a person's sheet, role and agent chips with the agent line, a hidden person's
 * placeholder, and the list of hidden people. Every screen dark and light, English and
 * German, at 320 and 411 dp and font scale 1.0 and 2.0 into `CRUXCOACH_UI_REVIEW_DIR`. Skipped
 * unless that variable is set. Invented names, initials only.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CommunityPeopleUiReviewTest(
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
        val BOT = "f5".repeat(32)
        // Two people with one name: the Buzz fixtures' keys, whose npubs end in "rcaj" and "04hu".
        val TOM_A = "a".repeat(64)
        val TOM_B = "b".repeat(64)
        val HELPER = "c".repeat(64)
        // A member without a name, and one who took that member's short key as a name ("…hyj388").
        val NAMELESS = "7".repeat(64)
        val COPYCAT = "8".repeat(64)
        val PROFILES = listOf(
            ME to "Kai Weber", MIRA to "Mira Stein", JONAS to "Jonas Berg", LENA to "Lena Kraft", TOBI to "Tobi Hahn",
            BOT to "Welcome Bot", TOM_A to "Tom Berger", TOM_B to "Tom Berger", COPYCAT to shortNpubOf(NAMELESS),
        ).associate { (key, name) -> key to CommunityProfile(key, name, null, null, 1) } +
            // An agent of Lena's (NIP-OA `auth` tag).
            (HELPER to CommunityProfile(HELPER, "Routenhelfer", null, null, 1, isAgent = true, owner = LENA))
    }

    private val dir: String? = System.getenv("CRUXCOACH_UI_REVIEW_DIR")
    private val prefix: String = System.getenv("CRUXCOACH_UI_REVIEW_PREFIX") ?: ""
    private val variant = "$locale-${if (dark) "dark" else "light"}-w$width-f${if (fontScale > 1f) "2" else "1"}"
    private fun t(de: String, en: String) = if (locale == "de") de else en

    private val zone = ZoneId.systemDefault()
    private val today = LocalDate.of(2026, 12, 6)
    private fun at(hour: Int, minute: Int) = today.atTime(hour, minute).atZone(zone).toEpochSecond()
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

    /**
     * Renders [content], runs [before] (a tap, typing), waits until [waitFor] shows, and saves the
     * screen with its dialogs, sheets and popups drawn on top.
     */
    private fun shoot(name: String, waitFor: String, before: () -> Unit = {}, content: @Composable () -> Unit) {
        var view: android.view.View? = null
        compose.setContent {
            view = LocalView.current
            CruxCoachTheme(if (dark) DarkModeSetting.DARK else DarkModeSetting.LIGHT) {
                Surface(Modifier.fillMaxSize()) { content() }
            }
        }
        compose.waitForIdle()
        before()
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(waitFor, substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        compose.runOnIdle {
            val root = requireNotNull(view)
            val bitmap = android.graphics.Bitmap.createBitmap(root.width, root.height, android.graphics.Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bitmap)
            root.draw(canvas)
            windows().filter { it !== root.rootView && it.width > 0 }.forEach { w ->
                // Dialogs and sheets dim what is below, as on the phone; a popup (the agent line) does not.
                val panel = (w.layoutParams as? WindowManager.LayoutParams)?.type == WindowManager.LayoutParams.TYPE_APPLICATION_PANEL ||
                    w.javaClass.name.contains("Popup")
                if (!panel) canvas.drawColor(android.graphics.Color.argb(0x52, 0, 0, 0))
                val at = IntArray(2).also { w.getLocationOnScreen(it) }
                canvas.save(); canvas.translate(at[0].toFloat(), at[1].toFloat()); w.draw(canvas); canvas.restore()
            }
            java.io.File(dir!!).mkdirs()
            java.io.File(dir, "${prefix}people-$name-$variant.png").outputStream().use {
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

    private fun msg(author: String, at: Long, text: String, reactions: Map<String, Set<String>> = emptyMap()) =
        CommunityMessage(hex(++counter), ROOM, author, at, 9, text, thread = null, isBroadcast = false, mentions = emptyList(), reactions = reactions)

    private fun room(myRole: String = "member") = RoomListItem(
        CommunityChannel(
            id = ROOM, name = "boulder-treff", type = ChannelType.STREAM, about = "", topic = null, isPrivate = false, isHidden = false,
            isArchived = false, joinRole = "member", labels = emptyList(), creator = null, createdAt = null, revisionAt = 1, ttlDeadline = null,
        ),
        isMember = true, lastActivityAt = null, myRole = myRole,
    )

    private val members = listOf(
        ChannelMember(MIRA, "owner"), ChannelMember(LENA, "admin"), ChannelMember(ME, "member"), ChannelMember(JONAS, "member"),
        ChannelMember(TOBI, "member"), ChannelMember(TOM_A, "member"), ChannelMember(TOM_B, "member"), ChannelMember(HELPER, "member"),
        ChannelMember(BOT, "bot"),
    )

    private fun state(
        messages: List<CommunityMessage>,
        wording: PeopleWording,
        myRole: String = "member",
        hidden: Set<String> = emptySet(),
        focus: String? = null,
        threads: Map<String, ThreadSummary> = emptyMap(),
    ): RoomScreenState {
        val room = room(myRole)
        val items = buildTimeline(messages, threads, emptyList(), ME, null, emptySet(), emptySet(), hidden, ::dayOf)
        return RoomScreenState(
            channelId = ROOM, room = room, header = roomHeader(room, members, null, at(12, 0)), items = items, loading = false,
            people = roomPeople(PROFILES, members, shownPeople(messages), ME, wording), hidden = hidden, me = ME, today = dayOf(at(12, 0)),
            roomNames = mapOf(ROOM to "boulder-treff"), members = members.map { it.pubkey }, focus = focus ?: items.lastOrNull()?.key,
        )
    }

    @Composable
    private fun Room(
        messages: List<CommunityMessage>,
        myRole: String = "member",
        hidden: Set<String> = emptySet(),
        focus: String? = null,
        threads: Map<String, ThreadSummary> = emptyMap(),
    ) = CommunityRoomContent(state(messages, rememberPeopleWording(), myRole, hidden, focus, threads), RoomActions())

    private val evening by lazy {
        listOf(
            msg(MIRA, at(18, 2), "Wer kommt heute Abend zum Bouldern?", reactions = mapOf("👍" to setOf(LENA, TOM_A, TOM_B, ME, JONAS), "🔥" to setOf(JONAS))),
            msg(TOM_A, at(18, 10), "Ich bin ab 19 Uhr da."),
            msg(TOM_B, at(18, 12), "Ich auch, bringe Tape mit."),
            msg(ME, at(18, 20), "Super, bis später!"),
        )
    }

    /** Long press on an own message: six reactions (one given), reply, copy, edit, delete. */
    @Test
    fun actionsOwn() = shoot("actions-own", waitFor = "👀") {
        Room(evening)
        MessageActionSheet(
            actions = messageActions(evening[3], ME, myRole = "member", canReply = true),
            reacted = setOf("👍"), onReact = {}, onAction = {}, onDismiss = {},
        )
    }

    /** Long press on someone else's message as an admin: reply, copy, report, hide the person, remove. */
    @Test
    fun actionsAdmin() = shoot("actions-admin", waitFor = "👀") {
        Room(evening, myRole = "admin")
        MessageActionSheet(
            actions = messageActions(evening[1], ME, myRole = "admin", canReply = true),
            reacted = emptySet(), onReact = {}, onAction = {}, onDismiss = {},
        )
    }

    /** Delete: what really happens at the relay, in one line. */
    @Test
    fun delete() = shoot("delete", waitFor = t("Anhänge", "attachments")) {
        Room(evening)
        DeleteDialog(remove = false, onConfirm = {}, onDismiss = {})
    }

    /** Long press on "👍 5": the user first, then by name; the two Toms with their short keys. */
    @Test
    fun reactors() = shoot("reactors", waitFor = "rcaj") {
        Room(evening)
        WhoReactedSheet(evening[0], "👍", roomPeople(PROFILES, members, shownPeople(evening), ME, rememberPeopleWording()), ME, onDismiss = {})
    }

    /** Two members called Tom Berger: "Tom Berger · rcaj" in the rows and in the mention picker. */
    @Test
    fun sameName() = shoot("same-name", waitFor = "04hu", before = { compose.onNodeWithTag("community_composer").performTextInput("@Tom") }) {
        Room(evening)
    }

    /** Names in messages: on a line of plain words, in Markdown next to a link, and of the user. */
    @Test
    fun mentions() = shoot("mentions", waitFor = "example.org") {
        fun to(author: String, minute: Int, text: String, vararg keys: String) = msg(author, at(18, minute), text).copy(mentions = keys.toList())
        Room(
            listOf(
                to(MIRA, 2, t("@Jonas Berg bringst du die Bürsten mit?", "@Jonas Berg will you bring the brushes?"), JONAS),
                to(JONAS, 5, t("Klar. **Treffpunkt** mit @Lena Kraft und @Tobi: https://example.org/halle", "Sure. **Meet** @Lena Kraft and @Tobi: https://example.org/gym"), LENA, TOBI),
                to(LENA, 9, t("@Kai Weber kommst du auch?", "@Kai Weber are you coming too?"), ME),
                to(ME, 12, t("Ja, mit @Mira Stein", "Yes, with @Mira Stein"), MIRA),
            ),
        )
    }

    /** "@" above the keyboard (half the height): a few people, the list scrolls, the field keeps its height. */
    @Test
    fun suggestions() = shoot("suggestions", waitFor = "Jonas Berg", before = { compose.onNodeWithTag("community_composer").performTextInput("Hi @Lena Kraft @") }) {
        Box(Modifier.fillMaxWidth().fillMaxHeight(0.55f)) { Room(evening) }
    }

    /** The member chip: everyone by name or short npub, roles first, bots last. */
    @Test
    fun members() = shoot("members", waitFor = "Jonas Berg") {
        val all = members + ChannelMember(NAMELESS, "member")
        Room(evening)
        MembersSheet(all.map { it.pubkey }, roomPeople(PROFILES, all, emptyList(), ME, rememberPeopleWording()), ME, onOpen = {}, onDismiss = {})
    }

    /** A person, from the list or a name in a message. */
    @Test
    fun person() = shoot("person", waitFor = "npub") {
        Room(evening)
        PersonSheet(MIRA, roomPeople(PROFILES, members, emptyList(), ME, rememberPeopleWording()), ME, hidden = false, onMessage = {}, onSetHidden = {}, onDismiss = {})
    }

    private val roles by lazy {
        listOf(
            msg(MIRA, at(17, 0), "Neue Routen im Überhang sind geschraubt."),
            msg(LENA, at(17, 30), "Bitte nach dem Training die Griffe bürsten."),
            msg(HELPER, at(17, 31), "Heute neu: 6 Probleme im 40°-Bereich, 6A bis 7B."),
            msg(BOT, at(17, 40), "Willkommen, Tobi! Stell dich gern kurz vor."),
            msg(TOBI, at(17, 45), "Hallo zusammen!"),
        )
    }

    /** Owner, admin, agent and bot chips; a tap on "Agent" shows the line about the external AI service. */
    @Test
    fun chips() = shoot("chips", waitFor = t("KI-Agent", "AI agent"), before = { compose.onAllNodesWithTag("community_chip_agent", useUnmergedTree = true)[0].performClick() }) {
        // Opened at Lena's message, so the agent's row is on screen at every size.
        Room(roles, focus = roles[1].id)
    }

    /** Tobi is hidden: one quiet line per run of his messages, with "Show". */
    @Test
    fun hidden() = shoot("hidden", waitFor = "Tape") {
        val messages = listOf(
            msg(TOBI, at(18, 0), "Kennt jemand die neue Route am Pfeiler?"),
            msg(TOBI, at(18, 1), "Die gelbe meine ich."),
            msg(MIRA, at(18, 2), "Wer kommt heute Abend zum Bouldern?"),
            msg(TOBI, at(18, 5), "Ich vielleicht."),
            msg(TOM_B, at(18, 12), "Ich auch, bringe Tape mit."),
        )
        Room(messages, hidden = setOf(TOBI))
    }

    /** The account's list of hidden people, each with the short npub (no room to tell two Toms apart) and "Show". */
    @Test
    fun hiddenList() = shoot("hidden-list", waitFor = "Tobi Hahn") {
        Room(evening)
        HiddenPeopleDialog(listOf(TOBI, TOM_B), PROFILES, onShow = {}, onDismiss = {})
    }

    /** Tobi is hidden, but his question has replies: the quiet line keeps "↩ 3", which opens the thread. */
    @Test
    fun hiddenThread() {
        val question = msg(TOBI, at(18, 0), "Kennt jemand die neue Route am Pfeiler?")
        val messages = listOf(
            question,
            msg(TOBI, at(18, 1), "Die gelbe meine ich."),
            msg(MIRA, at(18, 2), "Wer kommt heute Abend zum Bouldern?"),
            msg(TOM_B, at(18, 12), "Ich auch, bringe Tape mit."),
        )
        val threads = mapOf(question.id to ThreadSummary(question.id, 3, 3, at(18, 30), listOf(MIRA, ME)))
        shoot("hidden-thread", waitFor = "Tape") { Room(messages, hidden = setOf(TOBI), threads = threads) }
    }

    /** A forum room: Tobi's topic shows no title and no name, only the eye, "Hidden" (not at a large font), "Show" and its comments. */
    @Test
    fun forumHidden() {
        val posts = listOf(
            msg(LENA, at(17, 0), "Hallenregeln für den Winter"),
            msg(TOBI, at(16, 0), "Verkaufe Kletterschuhe, Größe 42"),
            msg(MIRA, at(15, 0), "Neue Routen im Überhang"),
        )
        val forum = ForumView(posts = posts, commentCounts = mapOf(posts[0].id to 4, posts[1].id to 2), loading = false)
        shoot("forum-hidden", waitFor = t("Zeigen", "Show")) {
            val topics = forumCards(forum, ForumSort.ACTIVE, ME, setOf(TOBI), emptyMap(), openMark = null)
            CommunityRoomContent(state(emptyList(), rememberPeopleWording(), hidden = setOf(TOBI)).copy(isForum = true, forum = forum, topics = topics), RoomActions())
        }
    }

    /** A member without a name and one who took that member's short key as a name: both show the key's end. */
    @Test
    fun nameless() {
        val messages = listOf(
            msg(NAMELESS, at(18, 0), "Ist die Halle morgen offen?"),
            msg(COPYCAT, at(18, 4), "Ja, ab 10 Uhr."),
            msg(MIRA, at(18, 6), "Bis morgen!"),
        )
        shoot("nameless", waitFor = "j388") { Room(messages) }
    }
}
