package com.cruxcoach.android.communityclient

import android.app.Application
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import com.cruxcoach.android.data.DarkModeSetting
import com.cruxcoach.android.ui.theme.CruxCoachTheme
import com.cruxcoach.communityclient.ChannelType
import com.cruxcoach.communityclient.CommunityChannel
import com.cruxcoach.communityclient.CommunityKinds
import com.cruxcoach.communityclient.CommunityMessage
import com.cruxcoach.communityclient.CommunityProfile
import com.cruxcoach.communityclient.CommunitySearch
import com.cruxcoach.communityclient.RoomListItem
import com.cruxcoach.communityclient.SearchResults
import com.cruxcoach.communityclient.SearchScope
import com.cruxcoach.communityclient.SearchTerm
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

/**
 * Design review of the search (S15): the empty screen with its one line, messages with the match
 * in bold (one in a DM, by the DM's name), rooms, people, a search in one room and one in a DM,
 * results from the offline cache, the failed line, and a search whose pages so far had nothing to
 * show, paging on.
 * Dark and light, English and German, at 320 and 411 dp and font scale 1.0 and 2.0 into
 * `CRUXCOACH_UI_REVIEW_DIR`. Skipped unless that variable is set. Invented names, no people.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CommunitySearchUiReviewTest(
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
        val NOAH = "e4".repeat(32)
        val PROFILES = listOf(ME to "Kai Weber", MIRA to "Mira Stein", JONAS to "Jonas Berg", LENA to "Lena Kraft")
            .associate { (key, name) -> key to CommunityProfile(key, name, null, null, 1) }
        const val NOW = 1_800_000_000L

        private fun channel(
            id: String,
            name: String,
            type: ChannelType = ChannelType.STREAM,
            private: Boolean = false,
            topic: String? = null,
            participants: List<String> = emptyList(),
        ) = CommunityChannel(
            id = id, name = name, type = type, about = "", topic = topic, isPrivate = private, isHidden = false,
            isArchived = false, joinRole = "member", labels = emptyList(), creator = null, createdAt = null, revisionAt = 1,
            participants = participants,
        )

        val ROOMS = listOf(
            RoomListItem(channel(ROOM, "boulder-treff", topic = "Wer klettert wann und wo?"), isMember = true, lastActivityAt = null),
            RoomListItem(channel("kilter", "Kilterboard", topic = "Neue Probleme am Kilterboard"), isMember = true, lastActivityAt = null),
            RoomListItem(channel("qa", "Fragen & Antworten", ChannelType.FORUM, topic = "Technik, Training, Material"), isMember = true, lastActivityAt = null),
            RoomListItem(channel("setters", "Routensetzer", private = true), isMember = true, lastActivityAt = null),
            RoomListItem(channel("kb-west", "Kilterboard West", topic = "Halle West, Kilterboard 12×12"), isMember = false, lastActivityAt = null),
            RoomListItem(channel("dm-mira", "", ChannelType.DM, private = true, participants = listOf(ME, MIRA)), isMember = true, lastActivityAt = null),
            RoomListItem(
                channel("dm-group", "Group DM (5)", ChannelType.DM, private = true, participants = listOf(ME, MIRA, JONAS, LENA, NOAH)),
                isMember = true,
                lastActivityAt = null,
            ),
        )
    }

    private val dir: String? = System.getenv("CRUXCOACH_UI_REVIEW_DIR")
    private val prefix: String = System.getenv("CRUXCOACH_UI_REVIEW_PREFIX") ?: ""
    private val variant = "$locale-${if (dark) "dark" else "light"}-w$width-f${if (fontScale > 1f) "2" else "1"}"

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

    private fun shoot(name: String, waitForTag: String, content: @Composable () -> Unit) {
        var view: android.view.View? = null
        compose.setContent {
            view = LocalView.current
            CruxCoachTheme(if (dark) DarkModeSetting.DARK else DarkModeSetting.LIGHT) {
                Surface(Modifier.fillMaxSize()) { content() }
            }
        }
        compose.waitForIdle()
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag(waitForTag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        compose.runOnIdle {
            val root = requireNotNull(view)
            val bitmap = android.graphics.Bitmap.createBitmap(root.width, root.height, android.graphics.Bitmap.Config.ARGB_8888)
            root.draw(android.graphics.Canvas(bitmap))
            java.io.File(dir!!).mkdirs()
            java.io.File(dir, "${prefix}search-$name-$variant.png").outputStream().use {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
            bitmap.recycle()
        }
    }

    private var counter = 0
    private fun hex(n: Int) = n.toString(16).padStart(64, '0')
    private fun msg(author: String, ago: Long, text: String, room: String = ROOM, thread: Boolean = false, kind: Int = CommunityKinds.STREAM_MESSAGE) =
        CommunityMessage(hex(++counter), room, author, NOW - ago, kind, text, thread = if (thread) ThreadRef(hex(900), hex(900)) else null, isBroadcast = false, mentions = emptyList())

    /** The state as the view model builds it from what a search found. */
    private fun state(
        input: String,
        scope: SearchScope = SearchScope.MESSAGES,
        messages: List<CommunityMessage> = emptyList(),
        people: List<CommunityProfile> = emptyList(),
        room: String? = null,
        online: Boolean = true,
        offline: Boolean = false,
        failed: Boolean = false,
        hasMore: Boolean = false,
    ): SearchScreenState {
        val term = SearchTerm.of(input)
        val found = SearchResults(
            term = term, scope = scope, room = room, failed = failed, offline = offline, messages = messages, hasMore = hasMore,
            rooms = if (scope == SearchScope.ROOMS && term != null) CommunitySearch.matchRooms(ROOMS, term) else emptyList(), people = people,
        )
        val words = PeopleWording(you = if (locale == "de") "Du" else "You", moreOf = if (locale == "de") "+%1\$d weitere" else "+%1\$d more")
        return buildSearchState(found, scope, room, null, online, ROOMS, PROFILES, emptySet(), ME, words, NOW).copy(input = input)
    }

    private val kilterMessages
        get() = listOf(
            msg(MIRA, 4 * 60, "Wer ist heute Abend am **Kilterboard**? Ich wäre ab 19 Uhr da."),
            msg(MIRA, 30 * 60, "Bringst du die Kilter-Bürste mit?", room = "dm-mira"),
            msg(JONAS, 3 * 3_600, "Am Kilterboard sind neue Probleme im 40°-Bereich geschraubt, vor allem Leisten und ein paar Sloper.", room = "kilter"),
            msg(LENA, 26 * 3_600, "Kilter ist heute zu.", thread = true),
            msg(JONAS, 2 * 86_400, "Samstag Kilter, wer kommt mit?", room = "dm-group"),
            msg(ME, 9 * 86_400, "Weiß jemand, wie man am Kilterboard die Neigung verstellt?", room = "qa", kind = CommunityKinds.FORUM_POST),
        )

    @Test
    fun empty() = shoot("empty", "community_search_where") { CommunitySearchContent(state(""), SearchActions()) }

    @Test
    fun messages() = shoot("messages", "community_search_message") { CommunitySearchContent(state("kilter", messages = kilterMessages), SearchActions()) }

    @Test
    fun rooms() = shoot("rooms", "community_search_room") { CommunitySearchContent(state("kilter", SearchScope.ROOMS), SearchActions()) }

    @Test
    fun people() = shoot("people", "community_search_person") {
        val found = listOf(
            CommunityProfile(MIRA, "Mira Stein", null, null, 1),
            CommunityProfile(LENA, "Mirabel Kraft", null, null, 2),
            CommunityProfile(NOAH, null, "mira_boulders", null, 3),
        )
        CommunitySearchContent(state("mira", SearchScope.PEOPLE, people = found), SearchActions())
    }

    @Test
    fun inRoom() = shoot("in-room", "community_search_message") {
        CommunitySearchContent(state("tape", messages = listOf(msg(JONAS, 50 * 60, "Ich bringe Tape mit."), msg(MIRA, 2 * 86_400, "Hat jemand noch Tape übrig?")), room = ROOM), SearchActions())
    }

    @Test
    fun inDm() = shoot("in-dm", "community_search_message") {
        CommunitySearchContent(state("tape", messages = listOf(msg(MIRA, 20 * 60, "Hast du noch Tape?", room = "dm-mira"), msg(ME, 19 * 60, "Ja, Tape bringe ich mit.", room = "dm-mira")), room = "dm-mira"), SearchActions())
    }

    @Test
    fun offline() = shoot("offline", "community_search_offline") {
        CommunitySearchContent(state("kilter", messages = kilterMessages.take(2), online = false, offline = true), SearchActions())
    }

    @Test
    fun paging() = shoot("paging", "community_search_more") { CommunitySearchContent(state("release", hasMore = true), SearchActions()) }

    @Test
    fun failed() = shoot("failed", "community_search_failed") { CommunitySearchContent(state("kilter", failed = true), SearchActions()) }
}
