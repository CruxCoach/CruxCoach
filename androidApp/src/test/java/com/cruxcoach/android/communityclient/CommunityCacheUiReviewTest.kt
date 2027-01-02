package com.cruxcoach.android.communityclient

import android.app.Application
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
import com.cruxcoach.communityclient.CommunityMessage
import com.cruxcoach.communityclient.CommunityProfile
import com.cruxcoach.communityclient.RoomListItem
import com.cruxcoach.communityclient.RoomsState
import com.cruxcoach.communityclient.SessionState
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
 * Design review of the offline cache (#73): the room list and a room as the cache shows them
 * while offline, before the relay answered: the rooms and messages seen last, the "Offline" chip
 * with "Retry" and nothing else; no unread counts and no "New" line (those come from the relay).
 * Dark and light, English and German, at 320 and 411 dp and font scale 1.0 and 2.0 into
 * `CRUXCOACH_UI_REVIEW_DIR`. Skipped unless that variable is set. Invented names, no people.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CommunityCacheUiReviewTest(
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
        val PROFILES = listOf(ME to "Kai Weber", MIRA to "Mira Stein", JONAS to "Jonas Berg", LENA to "Lena Kraft")
            .associate { (key, name) -> key to CommunityProfile(key, name, null, null, 1) }

        private fun channel(id: String, name: String, type: ChannelType = ChannelType.STREAM, private: Boolean = false, about: String = "") = CommunityChannel(
            id = id, name = name, type = type, about = about, topic = null, isPrivate = private, isHidden = false,
            isArchived = false, joinRole = "member", labels = emptyList(), creator = null, createdAt = null, revisionAt = 1,
        )

        private fun room(id: String, name: String, member: Boolean = true, type: ChannelType = ChannelType.STREAM, private: Boolean = false) =
            RoomListItem(channel(id, name, type, private), isMember = member, lastActivityAt = null, myRole = if (member) "member" else null)

        /** The room list as the cache keeps it: the relay's list has not come yet. */
        val CACHED_ROOMS = RoomsState(
            rooms = listOf(
                room("training", "Training"),
                room(ROOM, "boulder-treff"),
                room("kilter", "Kilterboard"),
                room("setters", "Routensetzer", private = true),
                room("qa", "Fragen & Antworten", type = ChannelType.FORUM),
                room("spray", "Spraywall", member = false),
            ),
            loading = true,
            error = null,
            firstListAfterSeconds = null,
        )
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

    /** Renders [content], waits until [waitFor] shows (Markdown is laid out in the background), and saves the screen. */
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
            root.draw(android.graphics.Canvas(bitmap))
            java.io.File(dir!!).mkdirs()
            java.io.File(dir, "${prefix}cache-$name-$variant.png").outputStream().use {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
            bitmap.recycle()
        }
    }

    private var counter = 0
    private fun hex(n: Int) = n.toString(16).padStart(64, '0')
    private fun msg(author: String, at: Long, text: String) =
        CommunityMessage(hex(++counter), ROOM, author, at, 9, text, thread = null, isBroadcast = false, mentions = emptyList())

    /** The room list from the cache while offline: favourite, private room, forum, "More rooms"; the chip on top. */
    @Test
    fun listOffline() = shoot("list-offline", waitFor = "Kilterboard") {
        val state = buildListState(
            CACHED_ROOMS, unread = emptyMap(), prefs = RoomPrefs(favorites = setOf("training")),
            session = SessionState.Offline("network down", 30), choices = RoomListChoices(moreOpen = true),
        )
        CommunityListScreen(state, CommunityListActions(), onNavigateBack = {})
    }

    /** A room from the cache while offline: the messages seen last at the bottom, the chip under the room's chips, no "New" line. */
    @Test
    fun roomOffline() = shoot("room-offline", waitFor = "Tape") {
        val messages = listOf(
            msg(LENA, at(1, 21, 5), "Danke dir!"),
            msg(MIRA, at(0, 10, 2), "Guten Morgen!"),
            msg(MIRA, at(0, 10, 3), "Wer ist heute Abend am **Kilterboard**?"),
            msg(JONAS, at(0, 10, 31), "Bin dabei. Neue Probleme im 40°-Bereich sind geschraubt."),
            msg(LENA, at(0, 11, 12), "Ich komme um 19 Uhr."),
            msg(JONAS, at(0, 11, 20), "Ich bringe Tape mit."),
        )
        val members = listOf(ChannelMember(MIRA, "owner"), ChannelMember(ME, "member"), ChannelMember(JONAS, "member"), ChannelMember(LENA, "member"))
        val room = RoomListItem(channel(ROOM, "boulder-treff", about = "Wer klettert wann und wo?"), isMember = true, lastActivityAt = null, myRole = "member")
        val now = at(0, 12, 0)
        val state = RoomScreenState(
            channelId = ROOM, room = room,
            header = roomHeader(room, members, null, now, messages.maxOf { it.createdAt }),
            items = buildTimeline(messages, emptyMap(), emptyList(), ME, null, quietJoiners(room.channel.name, members, PROFILES), emptySet(), emptySet(), ::dayOf),
            // Only the cache so far: still loading, so nothing counts as read and no "New" line shows.
            loading = true,
            people = roomPeople(PROFILES, members, shownPeople(messages), ME), me = ME, today = dayOf(now),
            roomNames = mapOf(ROOM to "boulder-treff"), members = members.map { it.pubkey },
            connection = ConnectionProblem.OFFLINE,
        )
        CommunityRoomContent(state, RoomActions())
    }
}
