package com.cruxcoach.android.communityclient

import android.app.Application
import android.view.WindowManager
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import com.cruxcoach.android.R
import com.cruxcoach.android.communityclient.DmFixtures.JONAS
import com.cruxcoach.android.communityclient.DmFixtures.LENA
import com.cruxcoach.android.communityclient.DmFixtures.ME
import com.cruxcoach.android.communityclient.DmFixtures.MIRA
import com.cruxcoach.android.communityclient.DmFixtures.MIRA_DM
import com.cruxcoach.android.communityclient.DmFixtures.PAUL
import com.cruxcoach.android.communityclient.DmFixtures.PAUL_DM
import com.cruxcoach.android.communityclient.DmFixtures.PROFILES
import com.cruxcoach.android.communityclient.DmFixtures.ROOMS
import com.cruxcoach.android.communityclient.DmFixtures.SANNE
import com.cruxcoach.android.communityclient.DmFixtures.TEAM_DM
import com.cruxcoach.android.communityclient.DmFixtures.TOBI
import com.cruxcoach.android.communityclient.DmFixtures.UNREAD
import com.cruxcoach.android.data.DarkModeSetting
import com.cruxcoach.android.ui.theme.CruxCoachTheme
import com.cruxcoach.communityclient.ChannelMember
import com.cruxcoach.communityclient.CommunityMessage
import com.cruxcoach.communityclient.RoomListItem
import com.cruxcoach.communityclient.SessionState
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
 * Design review of direct messages: the list with "Direct" (a 1:1 DM, a group DM, a new
 * stranger's DM with unread), the people picker with two picks, a 1:1 DM with "Server can read",
 * that chip's sheet, a group DM with its menu, the stranger line, "+" in the composer with the
 * attachment line, and a reply thread in a DM with the chip. Every screen dark and light, English and German, at 320 and 411 dp and
 * font scale 1.0 and 2.0 into `CRUXCOACH_UI_REVIEW_DIR`. Skipped unless that variable is set.
 * Invented names only, initials instead of pictures.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CommunityDmUiReviewTest(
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
    }

    private val dir: String? = System.getenv("CRUXCOACH_UI_REVIEW_DIR")
    private val prefix: String = System.getenv("CRUXCOACH_UI_REVIEW_PREFIX") ?: ""
    private val variant = "$locale-${if (dark) "dark" else "light"}-w$width-f${if (fontScale > 1f) "2" else "1"}"

    private val zone = ZoneId.systemDefault()
    private val today = LocalDate.of(2026, 12, 7)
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

    /** Renders [content], waits for [waitFor] where given (Markdown is parsed in the background), runs [ready], and saves the screen with its sheets and menus. */
    private fun shoot(name: String, waitFor: String? = null, ready: () -> Unit = {}, content: @Composable () -> Unit) {
        var view: android.view.View? = null
        compose.setContent {
            view = LocalView.current
            CruxCoachTheme(if (dark) DarkModeSetting.DARK else DarkModeSetting.LIGHT) {
                Surface(Modifier.fillMaxSize()) { content() }
            }
        }
        compose.waitForIdle()
        waitFor?.let { text ->
            compose.waitUntil(10_000) { compose.onAllNodes(hasText(text, substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        }
        ready()
        compose.waitForIdle()
        compose.runOnIdle {
            val root = requireNotNull(view)
            val bitmap = android.graphics.Bitmap.createBitmap(root.width, root.height, android.graphics.Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bitmap)
            root.draw(canvas)
            // Sheets, dialogs and menus live in windows of their own: draw them on top, dimmed as on the phone.
            windows().filter { it !== root.rootView && it.width > 0 }.forEach { w ->
                val panel = (w.layoutParams as? WindowManager.LayoutParams)?.type == WindowManager.LayoutParams.TYPE_APPLICATION_PANEL
                if (!panel) canvas.drawColor(android.graphics.Color.argb(0x52, 0, 0, 0))
                val at = IntArray(2).also { w.getLocationOnScreen(it) }
                canvas.save(); canvas.translate(at[0].toFloat(), at[1].toFloat()); w.draw(canvas); canvas.restore()
            }
            java.io.File(dir!!).mkdirs()
            java.io.File(dir, "${prefix}dm-$name-$variant.png").outputStream().use {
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

    /** The DMs' names in the variant's language. */
    @Composable
    private fun looks() = DmFixtures.looks(wording = rememberPeopleWording())
    private var counter = 0

    private fun msg(room: String, author: String, at: Long, text: String) =
        CommunityMessage("%064x".format(++counter), room, author, at, 9, text, thread = null, isBroadcast = false, mentions = emptyList())

    @Composable
    private fun dmState(room: RoomListItem, messages: List<CommunityMessage>, choices: DmChoices = DmChoices()): RoomScreenState {
        val looks = looks()
        val members = room.channel.participants.map { ChannelMember(it, "member") }
        val pickable = if (choices.picker == null) emptyList() else pickablePeople(ROOMS.people, PROFILES, ME, emptySet(), exclude = room.channel.participants.toSet())
        val now = at(12, 0)
        return RoomScreenState(
            channelId = room.channel.id, room = room, header = roomHeader(room, members, null, now, messages.maxOfOrNull { it.createdAt }),
            items = buildTimeline(messages, emptyMap(), emptyList(), ME, messages.last().createdAt, emptySet(), emptySet(), emptySet(), ::dayOf),
            loading = false, people = roomPeople(PROFILES, members, shownPeople(messages), ME), me = ME, today = dayOf(now),
            readUpTo = messages.last().createdAt, dm = buildDmInfo(room, looks[room.channel.id], choices, pickable),
        )
    }

    private val miraTalk by lazy {
        listOf(
            msg(MIRA_DM, MIRA, at(9, 12), "Hast du heute Abend Zeit fürs Kilterboard?"),
            msg(MIRA_DM, ME, at(9, 20), "Ja, ab 19 Uhr."),
            msg(MIRA_DM, MIRA, at(9, 21), "Super, ich bringe den Plan für die Projekte mit."),
        )
    }
    private val teamTalk by lazy {
        listOf(
            msg(TEAM_DM, JONAS, at(10, 2), "Wer schraubt am Samstag mit?"),
            msg(TEAM_DM, LENA, at(10, 5), "Ich, ab 9 Uhr."),
            msg(TEAM_DM, TOBI, at(10, 9), "Bin dabei, ich hole die Griffe."),
            msg(TEAM_DM, SANNE, at(10, 30), "Ich komme später dazu."),
        )
    }
    private val paulTalk by lazy { listOf(msg(PAUL_DM, PAUL, at(11, 40), "Hallo! Ich habe dein Video vom Moonboard gesehen. Hast du Tipps für das Problem?")) }

    @Composable
    private fun Room(state: RoomScreenState) = CommunityRoomContent(state, RoomActions())

    /** "Direct" after the forums: a group DM with a mention, a 1:1 DM, and a stranger's DM marked "New". */
    @Test
    fun list() = shoot("list", ready = {
        compose.onNodeWithTag("community_room_list").performScrollToNode(hasTestTag("community_room_$PAUL_DM"))
    }) {
        CommunityListScreen(buildListState(ROOMS, UNREAD, RoomPrefs(), SessionState.Ready, dmLooks = looks()), CommunityListActions(), onNavigateBack = {})
    }

    /** "+" at "Direct": two people picked, the search, everyone else. */
    @Test
    fun picker() = shoot("picker") {
        val picker = buildPicker(pickablePeople(ROOMS.people, PROFILES, ME, emptySet()), PickerChoices(picked = listOf(MIRA, PAUL)))
        CommunityListScreen(buildListState(ROOMS, UNREAD, RoomPrefs(), SessionState.Ready, dmLooks = looks()).copy(picker = picker), CommunityListActions(), onNavigateBack = {})
    }

    /** A 1:1 DM: named after Mira, "Server can read" always on top. */
    @Test
    fun one() = shoot("one", waitFor = "Kilterboard") { Room(dmState(DmFixtures.miraDm, miraTalk)) }

    /** A tap on "Server can read": what it means, in three lines. */
    @Test
    fun honesty() = shoot("honesty", waitFor = "Kilterboard") { Room(dmState(DmFixtures.miraDm, miraTalk, DmChoices(honestyOpen = true))) }

    /** A group DM of five with its menu open: Hide, Add person. */
    @Test
    fun group() = shoot("group", waitFor = "Samstag") { Room(dmState(DmFixtures.teamDm, teamTalk, DmChoices(menuOpen = true))) }

    /** Paul wrote first and the user never answered: his name on top with "Hide" and "Hide person". */
    @Test
    fun stranger() = shoot("stranger", waitFor = "Moonboard") { Room(dmState(DmFixtures.paulDm, paulTalk)) }

    /** A reply thread in Mira's DM: "Server can read" under the bar, as on the DM itself. */
    @Test
    fun thread() = shoot("thread", waitFor = "Projekte") {
        val head = miraTalk.first()
        val replies = miraTalk.drop(1).map { it.copy(thread = ThreadRef(head.id, head.id)) }
        val items = buildThreadTimeline(head, replies, emptyList(), ME, replies.last().createdAt, emptySet(), ::dayOf)
        CommunityThreadContent(ThreadScreenState(dmState(DmFixtures.miraDm, miraTalk).copy(items = items), head.id, isTopic = false), RoomActions())
    }

    /** "+" in a DM's composer: the line about attachments above the three options. */
    @Test
    fun attach() = shoot("attach", waitFor = "Kilterboard") {
        Room(dmState(DmFixtures.miraDm, miraTalk))
        AttachSheet(onPhoto = {}, onCamera = {}, onFile = {}, onDismiss = {}, note = stringResource(R.string.community_dm_attach_note))
    }
}
