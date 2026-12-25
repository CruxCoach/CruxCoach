package com.cruxcoach.android.communityclient

import android.app.Application
import android.os.Looper
import android.util.Log
import com.cruxcoach.android.communityclient.CommunityView.Surface
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The real switch of the timing marks ([CommunityPerf]): with `log.tag.CommunityPerf` unset, as on
 * every phone not set up for measuring, moves through the community write no line and ask for no
 * frame callback; set to DEBUG, the same moves log once the next frame comes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CommunityPerfSwitchTest {
    private val main = shadowOf(Looper.getMainLooper())

    @Before
    fun logs() {
        ShadowLog.clear()
        ShadowLog.stream = null
    }

    @After
    fun off() {
        ShadowLog.setLoggable(CommunityPerf.TAG, Log.INFO)
        // The marks are one for the process: nothing stays pending for other tests.
        CommunityPerf.nav.inPlace(CommunityView.OUTSIDE, CommunityView.OUTSIDE)
    }

    private fun lines() = ShadowLog.getLogsForTag(CommunityPerf.TAG).map { it.msg }

    /** From the list into a room that stands alone with its rows, as the navigation and the room report it. */
    private fun intoARoom() {
        val nav = CommunityPerf.nav
        nav.destination(CommunityView.LIST, "list-entry")
        nav.visible(listOf("list-entry"))
        nav.destination(CommunityView.ROOM, "room-entry")
        nav.visible(listOf("room-entry"))
        // As CommunityShownMark does: only while a measured navigation waits.
        if (nav.awaits(Surface.ROOM)) nav.composedWithContent(Surface.ROOM)
    }

    @Test
    fun unset_noLineIsWritten_andNoFrameCallbackIsAskedFor() {
        main.idle()
        val queued = main.nextScheduledTaskTime
        intoARoom()
        assertFalse(Surface.entries.any { CommunityPerf.nav.awaits(it) }, "a mark would add a SideEffect")
        CommunityPerf.nav.composedWithContent(Surface.ROOM)
        CommunityPerf.nav.inPlace(CommunityView.LIST, CommunityView.ACCOUNT)
        CommunityPerf.nav.composedWithContent(Surface.ACCOUNT)
        assertEquals(queued, main.nextScheduledTaskTime, "a frame callback was asked for")
        main.idleFor(Duration.ofSeconds(1))
        assertEquals(emptyList(), lines())
    }

    @Test
    fun setToDebug_theSameMovesLogOnceTheNextFrameComes() {
        // As `adb shell setprop log.tag.CommunityPerf DEBUG` does on a phone.
        ShadowLog.setLoggable(CommunityPerf.TAG, Log.DEBUG)
        main.idle()
        intoARoom()
        assertEquals(emptyList(), lines(), "only once the frame is drawn")
        main.idleFor(Duration.ofSeconds(1))
        val lines = lines()
        assertEquals(2, lines.size, lines.toString())
        assertTrue(Regex("""event=community_nav n=\d+ from=list to=room shown_ms=\d+""").matches(lines[0]), lines[0])
        assertTrue(Regex("""event=community_nav_settled n=\d+ from=list to=room ms=\d+""").matches(lines[1]), lines[1])
        assertTrue(ShadowLog.getLogsForTag(CommunityPerf.TAG).all { it.type == Log.INFO })
    }
}
