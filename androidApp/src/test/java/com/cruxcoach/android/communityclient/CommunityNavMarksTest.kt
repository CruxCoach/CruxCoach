package com.cruxcoach.android.communityclient

import com.cruxcoach.android.communityclient.CommunityView.Surface
import com.cruxcoach.android.ui.navigation.Routes
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The navigation timing marks: silent and idle unless switched on; switched on, one line for the
 * first frame that shows the target alone with its content and one when its transition ends (never
 * before the first frame with content), with kinds of screens and milliseconds only.
 */
class CommunityNavMarksTest {
    private var on = true
    private var clock = 10_000L
    private val lines = mutableListOf<String>()
    private val afterFrame = mutableListOf<() -> Unit>()
    private val marks = CommunityNavMarks({ on }, { lines += it }, { clock }, { afterFrame += it })

    // Back stack entry ids as the navigation makes them (random); they must never show in a line.
    private val listEntry = "5d0c1a52-2f7e-4a7b-9a51-3b1f7c0e9d21"
    private val roomEntry = "8f2b6c11-0d4e-4c38-8e7a-6a9d2b5f1c03"
    private val threadEntry = "c3a9e7f0-71b2-4d6e-b0c4-2e8f5a1d9b47"
    private val settingsEntry = "1e4d7b90-5c2a-4f81-a3e6-9b0c8d2f7a15"
    private val searchEntry = "7a3f0d68-94b1-4e2c-8d57-c1e9b4a60f32"

    /** The main thread finishes the frame it draws now, at [ms]. */
    private fun frameDrawn(ms: Long) {
        clock = ms
        afterFrame.toList().also { afterFrame.clear() }.forEach { it() }
    }

    private fun intoTheList() {
        marks.destination(CommunityView.OUTSIDE, settingsEntry)
        marks.destination(CommunityView.LIST, listEntry)
        marks.visible(listOf(listEntry))
        marks.composedWithContent(Surface.LIST)
        frameDrawn(clock)
        assertTrue(afterFrame.isEmpty())
        lines.clear()
    }

    @Test
    fun aTappedRoom_isShownOnlyOnceItStandsAloneWithItsRows() {
        intoTheList()
        clock = 20_000
        marks.destination(CommunityView.ROOM, roomEntry)
        assertTrue(marks.awaits(Surface.ROOM))
        assertFalse(marks.awaits(Surface.LIST))

        // The list under the room reports nothing. The room's rows come while it still fades in over
        // the list, their Markdown in the next frame: neither shows it fully yet (the old mark took it as shown at 187).
        marks.composedWithContent(Surface.LIST)
        assertTrue(afterFrame.isEmpty())
        marks.composedWithContent(Surface.ROOM, markdown = true)
        assertFalse(marks.awaits(Surface.ROOM))
        frameDrawn(20_187)
        marks.visible(listOf(listEntry, roomEntry))
        marks.composedWithContent(Surface.ROOM, markdown = true)
        frameDrawn(20_200)
        assertTrue(lines.isEmpty(), "not while the list still shows: $lines")

        // The transition ends with the room alone: settled then, shown with the next frame, once.
        clock = 20_356
        marks.visible(listOf(roomEntry))
        marks.visible(listOf(roomEntry))
        assertEquals(listOf("event=community_nav_settled n=2 from=list to=room ms=356"), lines)
        frameDrawn(20_372)
        frameDrawn(20_390)
        assertEquals(
            listOf(
                "event=community_nav_settled n=2 from=list to=room ms=356",
                "event=community_nav n=2 from=list to=room shown_ms=372",
            ),
            lines,
        )
    }

    @Test
    fun withoutATransition_neitherLineComesBeforeTheFrameThatShowsTheRowsMarkdown() {
        intoTheList()
        clock = 20_000
        marks.destination(CommunityView.ROOM, roomEntry)
        // Nothing to run: the room stands alone at once, empty with its spinner (the old mark settled here, at 103).
        clock = 20_103
        marks.visible(listOf(roomEntry))
        frameDrawn(20_120)
        assertTrue(lines.isEmpty(), lines.toString())

        // Its rows, placed, in the frame drawn at 543, those with Markdown still empty (the old mark
        // showed it here); their Markdown in the frame drawn at 561: shown and settled with that frame.
        clock = 20_540
        marks.composedWithContent(Surface.ROOM, markdown = true)
        assertTrue(lines.isEmpty(), "only once the frame is drawn")
        frameDrawn(20_543)
        assertTrue(lines.isEmpty(), "not while rows with Markdown are empty: $lines")
        frameDrawn(20_561)
        assertEquals(
            listOf(
                "event=community_nav n=2 from=list to=room shown_ms=561",
                "event=community_nav_settled n=2 from=list to=room ms=561",
            ),
            lines,
        )
    }

    @Test
    fun aTransitionThatEndsBetweenTheRowsAndTheirMarkdown_isShownAndSettledWithTheMarkdown() {
        intoTheList()
        clock = 20_000
        marks.destination(CommunityView.ROOM, roomEntry)
        marks.visible(listOf(listEntry, roomEntry))
        marks.composedWithContent(Surface.ROOM, markdown = true)
        frameDrawn(20_140)
        clock = 20_150
        marks.visible(listOf(roomEntry))
        assertTrue(lines.isEmpty(), "the rows with Markdown are still empty: $lines")
        frameDrawn(20_158)
        assertEquals(
            listOf(
                "event=community_nav n=2 from=list to=room shown_ms=158",
                "event=community_nav_settled n=2 from=list to=room ms=158",
            ),
            lines,
        )
    }

    @Test
    fun back_whoseTransitionEndsFirst_isSettledWithItsFirstFrameWithContent() {
        intoTheList()
        marks.destination(CommunityView.ROOM, roomEntry)
        marks.visible(listOf(listEntry, roomEntry))
        marks.visible(listOf(roomEntry))
        marks.destination(CommunityView.THREAD, threadEntry)
        marks.visible(listOf(roomEntry, threadEntry))
        marks.visible(listOf(threadEntry))
        clock = 30_000
        marks.destination(CommunityView.ROOM, roomEntry)
        clock = 30_120
        marks.visible(listOf(roomEntry))
        marks.composedWithContent(Surface.ROOM)
        frameDrawn(30_301)
        assertEquals(
            listOf(
                "event=community_nav n=4 from=thread to=room shown_ms=301",
                "event=community_nav_settled n=4 from=thread to=room ms=301",
            ),
            lines,
        )
    }

    @Test
    fun aNotification_thatOpensTheListItsRoomAndTheThreadAtOnce_isOneMoveFromTheScreenTheAppShowed() {
        marks.destination(CommunityView.OUTSIDE, settingsEntry)
        marks.visible(listOf(settingsEntry))
        // In one go, as openCommunityTarget does: only the thread comes on screen, over the app's screen.
        clock = 70_000
        marks.destination(CommunityView.LIST, listEntry)
        clock = 70_004
        marks.destination(CommunityView.ROOM, roomEntry)
        clock = 70_009
        marks.destination(CommunityView.THREAD, threadEntry)
        assertFalse(marks.awaits(Surface.LIST) || marks.awaits(Surface.ROOM))
        assertTrue(marks.awaits(Surface.THREAD))
        marks.visible(listOf(settingsEntry, threadEntry))
        marks.composedWithContent(Surface.THREAD, markdown = true)
        frameDrawn(70_200)
        frameDrawn(70_220)
        clock = 70_240
        marks.visible(listOf(threadEntry))
        frameDrawn(70_256)
        assertEquals(
            listOf(
                "event=community_nav_settled n=1 from=app to=thread ms=240",
                "event=community_nav n=1 from=app to=thread shown_ms=256",
            ),
            lines,
        )

        // Back is a move of its own again: to the room the notification put below the thread.
        lines.clear()
        clock = 71_000
        marks.destination(CommunityView.ROOM, roomEntry)
        marks.visible(listOf(roomEntry, threadEntry))
        marks.composedWithContent(Surface.ROOM, markdown = true)
        frameDrawn(71_100)
        frameDrawn(71_120)
        clock = 71_150
        marks.visible(listOf(roomEntry))
        frameDrawn(71_166)
        assertEquals(
            listOf(
                "event=community_nav_settled n=2 from=thread to=room ms=150",
                "event=community_nav n=2 from=thread to=room shown_ms=166",
            ),
            lines,
        )
    }

    @Test
    fun theAccount_inPlace_isShownAndSettledWithItsFirstFrame() {
        intoTheList()
        clock = 40_000
        marks.inPlace(CommunityView.LIST, CommunityView.ACCOUNT)
        marks.composedWithContent(Surface.ACCOUNT)
        frameDrawn(40_095)
        clock = 41_000
        marks.inPlace(CommunityView.ACCOUNT, CommunityView.LIST)
        marks.composedWithContent(Surface.LIST)
        frameDrawn(41_080)
        assertEquals(
            listOf(
                "event=community_nav n=2 from=list to=account shown_ms=95",
                "event=community_nav_settled n=2 from=list to=account ms=95",
                "event=community_nav n=3 from=account to=list shown_ms=80",
                "event=community_nav_settled n=3 from=account to=list ms=80",
            ),
            lines,
        )
    }

    @Test
    fun leavingTheCommunity_isTimedToTheEndOfItsTransition() {
        intoTheList()
        clock = 50_000
        marks.destination(CommunityView.OUTSIDE, settingsEntry)
        assertFalse(Surface.entries.any { marks.awaits(it) })
        clock = 50_210
        marks.visible(listOf(settingsEntry))
        assertEquals(listOf("event=community_nav_settled n=2 from=list to=app ms=210"), lines)
    }

    @Test
    fun theSearch_isTimedToTheEndOfItsTransition() {
        intoTheList()
        clock = 60_000
        marks.destination(CommunityView.SEARCH, searchEntry)
        assertFalse(Surface.entries.any { marks.awaits(it) })
        clock = 60_160
        marks.visible(listOf(listEntry, searchEntry))
        assertTrue(lines.isEmpty())
        clock = 60_175
        marks.visible(listOf(searchEntry))
        assertEquals(listOf("event=community_nav_settled n=2 from=list to=search ms=175"), lines)
    }

    @Test
    fun movesOutsideTheCommunity_areNotTimed() {
        marks.destination(CommunityView.OUTSIDE, settingsEntry)
        marks.destination(CommunityView.OUTSIDE, listEntry)
        marks.visible(listOf(listEntry))
        assertFalse(Surface.entries.any { marks.awaits(it) })
        // Into the community and out again in one go, before any of it showed.
        marks.destination(CommunityView.LIST, listEntry)
        marks.destination(CommunityView.OUTSIDE, settingsEntry)
        marks.visible(listOf(settingsEntry))
        assertFalse(Surface.entries.any { marks.awaits(it) })
        assertTrue(lines.isEmpty())
    }

    @Test
    fun switchedOff_nothingIsKeptTimedOrLogged() {
        on = false
        marks.destination(CommunityView.OUTSIDE, settingsEntry)
        marks.destination(CommunityView.LIST, listEntry)
        assertFalse(marks.awaits(Surface.LIST))
        marks.composedWithContent(Surface.LIST)
        marks.inPlace(CommunityView.LIST, CommunityView.ACCOUNT)
        marks.composedWithContent(Surface.ACCOUNT)
        marks.inPlace(CommunityView.ACCOUNT, CommunityView.LIST)
        marks.visible(listOf(listEntry))
        assertTrue(afterFrame.isEmpty())
        assertTrue(lines.isEmpty())

        // The switch counts from the next move on, without a restart.
        on = true
        marks.destination(CommunityView.ROOM, roomEntry)
        marks.visible(listOf(roomEntry))
        marks.composedWithContent(Surface.ROOM)
        frameDrawn(clock + 150)
        assertEquals(
            listOf("event=community_nav n=1 from=list to=room shown_ms=150", "event=community_nav_settled n=1 from=list to=room ms=150"),
            lines,
        )
    }

    @Test
    fun contentThatComesMuchLater_isNoNavigationTime() {
        intoTheList()
        clock = 60_000
        marks.destination(CommunityView.ROOM, roomEntry)
        marks.composedWithContent(Surface.ROOM)
        frameDrawn(60_000 + CommunityNavMarks.MAX_MS + 1)
        marks.visible(listOf(roomEntry))
        frameDrawn(clock + 16)
        assertTrue(lines.isEmpty(), lines.toString())
    }

    @Test
    fun theLines_nameKindsOfScreensAndNumbersOnly() {
        intoTheList()
        marks.destination(CommunityView.FORUM, roomEntry)
        marks.visible(listOf(roomEntry))
        marks.composedWithContent(Surface.ROOM)
        frameDrawn(clock + 90)
        marks.destination(CommunityView.TOPIC, threadEntry)
        marks.visible(listOf(threadEntry))
        marks.composedWithContent(Surface.THREAD)
        frameDrawn(clock + 70)
        assertEquals(4, lines.size, lines.toString())
        for (line in lines) {
            assertTrue(Regex("""event=community_nav(_settled)? n=\d+ from=[a-z]+ to=[a-z]+ (shown_ms|ms)=\d+""").matches(line), line)
            for (id in listOf(listEntry, roomEntry, threadEntry, settingsEntry)) assertFalse(id in line, line)
        }
        assertTrue(lines.any { "from=list to=forum" in it } && lines.any { "from=forum to=topic" in it }, lines.toString())
    }

    @Test
    fun aScreensKind_comesFromTheRoutePatternAndItsType() {
        assertEquals(CommunityView.LIST, CommunityView.of(Routes.COMMUNITY, null))
        assertEquals(CommunityView.SEARCH, CommunityView.of(Routes.COMMUNITY_SEARCH, null))
        assertEquals(CommunityView.ROOM, CommunityView.of(Routes.COMMUNITY_ROOM, "stream"))
        assertEquals(CommunityView.FORUM, CommunityView.of(Routes.COMMUNITY_ROOM, "forum"))
        assertEquals(CommunityView.DM, CommunityView.of(Routes.COMMUNITY_ROOM, "dm"))
        assertEquals(CommunityView.THREAD, CommunityView.of(Routes.COMMUNITY_THREAD, "stream"))
        assertEquals(CommunityView.THREAD, CommunityView.of(Routes.COMMUNITY_THREAD, "dm"))
        assertEquals(CommunityView.TOPIC, CommunityView.of(Routes.COMMUNITY_THREAD, "forum"))
        assertEquals(CommunityView.OUTSIDE, CommunityView.of(Routes.SETTINGS, null))
        assertEquals(CommunityView.OUTSIDE, CommunityView.of(null, null))
        // A filled route (with the room's id) is no pattern: the marks never see one.
        assertEquals(CommunityView.OUTSIDE, CommunityView.of(Routes.communityRoom("0b6f3c2e-6a51-4c1e-9d43-5f1a2b3c4d5e", "stream"), "stream"))
    }
}
