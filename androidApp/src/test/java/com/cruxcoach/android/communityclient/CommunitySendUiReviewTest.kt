package com.cruxcoach.android.communityclient

import android.app.Application
import androidx.compose.foundation.layout.fillMaxSize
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
import com.cruxcoach.communityclient.DeliveredAs
import com.cruxcoach.communityclient.OutgoingMessage
import com.cruxcoach.communityclient.OutgoingState
import com.cruxcoach.communityclient.RoomListItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import org.junit.After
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
 * Design review of sending: the user's last message with its one tick ("on the server") and two
 * reactions of theirs on their way (one more on a chip, one new chip); and a message on its way
 * with the clock, the message before it without a tick. Dark and light, English and German, at
 * 320 dp and font scale 2.0 into `CRUXCOACH_UI_REVIEW_DIR`. Skipped unless that variable is set.
 * Invented names, initials only.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CommunitySendUiReviewTest(private val locale: String, private val dark: Boolean) {
    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}-{1}")
        fun matrix(): List<Array<Any>> = buildList { for (locale in listOf("en", "de")) for (dark in listOf(true, false)) add(arrayOf(locale, dark)) }

        const val ROOM = "6d0f3a52-1c7e-4b9a-9f20-3e5a7c1b2d40"
        val ME = "b0".repeat(32)
        val MIRA = "a1".repeat(32)
        val JONAS = "c2".repeat(32)
        val LENA = "d3".repeat(32)
        val PROFILES = listOf(ME to "Kai Weber", MIRA to "Mira Stein", JONAS to "Jonas Berg", LENA to "Lena Kraft")
            .associate { (key, name) -> key to CommunityProfile(key, name, null, null, 1) }
    }

    private val dir: String? = System.getenv("CRUXCOACH_UI_REVIEW_DIR")
    private val prefix: String = System.getenv("CRUXCOACH_UI_REVIEW_PREFIX") ?: ""
    private val variant = "$locale-${if (dark) "dark" else "light"}-w320-f2"

    private val zone = ZoneId.systemDefault()
    private val today = LocalDate.of(2026, 12, 8)
    private fun at(hour: Int, minute: Int) = today.atTime(hour, minute).atZone(zone).toEpochSecond()
    private fun dayOf(seconds: Long) = java.time.Instant.ofEpochSecond(seconds).atZone(zone).toLocalDate().toEpochDay()

    /** Language, size and font scale, set before the compose rule starts its activity. */
    @get:Rule(order = 0)
    val device = TestRule { base: Statement, _: Description ->
        object : Statement() {
            override fun evaluate() {
                Assume.assumeTrue(dir != null)
                RuntimeEnvironment.setQualifiers("$locale-w320dp-h640dp-${if (dark) "night" else "notnight"}-xhdpi")
                RuntimeEnvironment.setFontScale(2.0f)
                base.evaluate()
            }
        }
    }

    @get:Rule(order = 1)
    val compose = createComposeRule()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @After
    fun end() = scope.cancel()

    /** Renders [content], waits until [waitFor] shows, and saves the screen. */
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
            java.io.File(dir, "${prefix}send-$name-$variant.png").outputStream().use {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
            bitmap.recycle()
        }
    }

    // ── Fixtures ─────────────────────────────────────────────────────────────

    private fun hex(n: Int) = n.toString(16).padStart(64, '0')

    private val boulder = RoomListItem(
        CommunityChannel(
            id = ROOM, name = "boulder-treff", type = ChannelType.STREAM, about = "", topic = null, isPrivate = false, isHidden = false,
            isArchived = false, joinRole = "member", labels = emptyList(), creator = null, createdAt = null, revisionAt = 1,
        ),
        isMember = true, lastActivityAt = null, myRole = "member",
    )
    private val members = listOf(ME, MIRA, JONAS, LENA).map { ChannelMember(it, "member") }

    private fun msg(n: Int, author: String, at: Long, text: String, reactions: Map<String, Set<String>> = emptyMap()) =
        CommunityMessage(hex(n), ROOM, author, at, 9, text, thread = null, isBroadcast = false, mentions = emptyList(), reactions = reactions)

    private val talk = listOf(
        msg(1, MIRA, at(10, 2), "Wer ist heute Abend am Kilterboard?"),
        msg(2, JONAS, at(10, 31), "Neue Probleme im 40°-Bereich sind geschraubt.", reactions = mapOf("👍" to setOf(MIRA, LENA))),
        msg(3, LENA, at(11, 12), "Ich komme gegen 18 Uhr."),
    )

    /** The user's message as the relay shows it back, sent from this phone as local-1. */
    private val mine = msg(900, ME, at(11, 58), "Bin um 19 Uhr da.")

    private fun state(messages: List<CommunityMessage>, outgoing: List<OutgoingMessage> = emptyList()): RoomScreenState {
        val items = buildTimeline(messages, emptyMap(), outgoing, ME, messages.last().createdAt, emptySet(), emptySet(), emptySet(), ::dayOf)
            .ownRows(outgoing, mapOf(mine.id to DeliveredAs("local-1", mine.id)), ME)
        return RoomScreenState(
            channelId = ROOM, room = boulder, header = roomHeader(boulder, members, null, at(12, 0), messages.maxOf { it.createdAt }), items = items, loading = false,
            people = roomPeople(PROFILES, members, shownPeople(messages), ME), me = ME, today = dayOf(at(12, 0)), members = members.map { it.pubkey },
            readUpTo = messages.last().createdAt,
        )
    }

    /** Reactions of the user's that the relay has not answered yet. */
    private fun onTheirWay(vararg reactions: Pair<String, String>) = PendingReactions(scope, react = { _, _ -> awaitCancellation() }, refused = {}).also { pending ->
        reactions.forEach { (id, emoji) -> pending.add(id, emoji) }
    }

    /** The user's last message, stored: its tick; their 👍 on Jonas's message and a new 💪 on Lena's, on their way. */
    @Test
    fun sent() {
        val pending = onTheirWay(talk[1].id to "👍", talk[2].id to "💪")
        shoot("sent", waitFor = "Bin um 19 Uhr da.") {
            CommunityRoomContent(state(talk + mine), remember { RoomActions(reactionsOnTheWay = pending) })
        }
    }

    /** A message on its way: the clock at it, none at the one before (only the last has a mark). */
    @Test
    fun sending() {
        val going = OutgoingMessage(
            "local-2", ROOM, "Hat jemand Chalk übrig?", emptyList(), at(11, 59),
            CommunityEvent(hex(901), ME, at(11, 59), 9, listOf(listOf("h", ROOM)), "x", "5a".repeat(64)), OutgoingState.SENDING,
        )
        shoot("sending", waitFor = "Chalk") { CommunityRoomContent(state(talk + mine, listOf(going)), RoomActions()) }
    }
}
