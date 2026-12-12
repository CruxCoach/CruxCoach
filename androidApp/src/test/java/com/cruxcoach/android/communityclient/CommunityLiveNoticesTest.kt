package com.cruxcoach.android.communityclient

import android.app.Application
import android.util.Log
import com.cruxcoach.communityclient.CommunityEndpoint
import com.cruxcoach.communityclient.CommunityEvent
import com.cruxcoach.communityclient.CommunityNotifyCheck
import com.cruxcoach.communityclient.EventVerifier
import com.cruxcoach.communityclient.MemoryNotifyStateStore
import com.cruxcoach.communityclient.NotifyRoom
import com.cruxcoach.communityclient.NotifyState
import com.cruxcoach.communityclient.NotifyStateStore
import com.cruxcoach.communityclient.UnixClock
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Notifications while the app is open (3.1b): a message the session gets for a room not on screen
 * shows the same notification the background check would, at once; nothing for the room on screen,
 * the user's own messages, muted rooms, hidden people or quiet threads; nothing with Amber, the
 * switch off or notifications not allowed; and a message notifies once, whichever path sees it
 * first. Made-up keys, rooms, names and words.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class CommunityLiveNoticesTest {
    private val endpoint = CommunityEndpoint("community.example")
    private val me = "b0".repeat(32)
    private val alice = "a1".repeat(32)
    private val carol = "c3".repeat(32)
    private val room = "0b6f3c2e-6a51-4c1e-9d43-5f1a2b3c4d5e"
    private val other = "1c7f4d3f-7b62-4d2f-8e54-6a2b3c4d5e6f"
    private val dm = "2d8a5e4a-8c73-4e3a-9f65-7b3c4d5e6f7a"
    private val rooms = listOf(NotifyRoom(room, "Boulderhalle Nord"), NotifyRoom(other, "Training"), NotifyRoom(dm, "", "dm"))
    private val t0 = 1_800_000_000L
    private var now = t0 + 100
    private val clock = UnixClock { now }
    private val target = NotifyTarget(endpoint, me)

    private inner class FakePort(val relay: NotifyTestRelay = NotifyTestRelay()) : CommunityNotifyPort {
        override var usesAmber = false
        var switch = true
        var allowed = NotifyPermission.ALLOWED
        var prefs = RoomPrefs()
        var targetNow: NotifyTarget? = this@CommunityLiveNoticesTest.target
        val state = MemoryNotifyStateStore(NotifyState(cursor = t0, seeded = true, rooms = rooms))
        override fun target() = targetNow
        override fun switchOn() = switch
        override fun permission() = allowed
        override suspend fun onScreen() = false
        override fun store(target: NotifyTarget): NotifyStateStore = state
        override fun roomPrefs(target: NotifyTarget) = prefs
        override fun localMarks(target: NotifyTarget) = emptyMap<String, Long>()
        override fun check(target: NotifyTarget) = CommunityNotifyCheck(endpoint, relay, CountingSigner(me), EventVerifier { true }, clock)
    }

    private inner class FakeSource(override val messages: Flow<CommunityEvent> = flowOf()) : LiveNoticeSource {
        override val me: String = this@CommunityLiveNoticesTest.me
        var threads = emptySet<String>()
        val asked = mutableListOf<Set<String>>()

        /** What happens while the session waits for the names. */
        var meanwhile: () -> Unit = {}
        override fun ownThreads() = threads
        override fun marks() = emptyMap<String, Long>()
        override fun rooms() = rooms
        override suspend fun names(pubkeys: Set<String>): Map<String, String> {
            asked += pubkeys
            meanwhile()
            return mapOf(alice to "Mira Stein").filterKeys { it in pubkeys }
        }
    }

    private fun msg(n: Int, channel: String = room, by: String = alice, tags: List<List<String>> = emptyList(), at: Long = now - 1) =
        CommunityEvent("%064x".format(1_000 + n), by, at, 9, listOf(listOf("h", channel)) + tags, "Treffen am Fels um acht", "5a".repeat(64))

    private val namesMe = listOf("p", me)
    private fun replyTo(root: CommunityEvent) = listOf("e", root.id, "", "reply")

    private var shown = emptySet<String>()
    private fun live(port: FakePort, sink: ListSink) = CommunityLiveNotices(target, port, sink, clock) { shown }

    @Before
    fun logs() {
        ShadowLog.clear()
        ShadowLog.stream = null
    }

    @Test
    fun aMentionInAnotherRoom_notifiesAtOnce_withTheNotificationTheCheckWouldShow() = runTest {
        val port = FakePort()
        val sink = ListSink()
        val source = FakeSource()
        shown = setOf(other)

        assertEquals(1, live(port, sink).onMessage(source, msg(1, tags = listOf(namesMe))))

        val notice = sink.posted.single()
        assertEquals("Boulderhalle Nord", notice.room.name)
        assertEquals("Mira Stein", notice.senderName)
        assertEquals(1, notice.count)
        assertEquals(listOf(setOf(alice)), source.asked, "the name only of the sender whose message notifies")
        assertTrue(msg(1).id in port.state.load().notified)
        assertEquals(t0, port.state.load().cursor, "the next check still asks from where the last one ended")
    }

    @Test
    fun theRoomOnScreen_getsNone_andOnceItIsLeft_itsNextMessageNotifies() = runTest {
        val port = FakePort()
        val sink = ListSink()
        val source = FakeSource()
        val notices = live(port, sink)

        // The room, or one of its threads or topics, shows: the user sees the message there.
        shown = setOf(room)
        assertEquals(0, notices.onMessage(source, msg(1, tags = listOf(namesMe))))
        assertTrue(sink.posted.isEmpty())
        assertTrue(port.state.load().notified.isEmpty(), "not counted as notified: unread, a later check may still notify it")
        assertTrue(source.asked.isEmpty(), "no name asked for")

        // A direct message in another room still notifies meanwhile.
        assertEquals(1, notices.onMessage(source, msg(2, channel = dm)))

        shown = emptySet()
        assertEquals(1, notices.onMessage(source, msg(3, tags = listOf(namesMe))))
        assertEquals(listOf(dm, room), sink.posted.map { it.room.id })
    }

    @Test
    fun ownMessages_plainMessages_mutedRooms_hiddenPeople_andQuietThreads_notifyNothing() = runTest {
        val mine = msg(1, by = me)
        val port = FakePort()
        port.prefs = RoomPrefs(muted = setOf(other), hidden = setOf(carol), quietThreads = setOf(mine.id))
        val sink = ListSink()
        val source = FakeSource().apply { threads = setOf(mine.id) }
        val notices = live(port, sink)

        val quiet = listOf(
            msg(2, by = me, tags = listOf(namesMe)),
            msg(3),
            msg(4, channel = other),
            msg(5, by = carol, tags = listOf(namesMe)),
            msg(6, tags = listOf(replyTo(mine), namesMe)),
        )
        for (event in quiet) assertEquals(0, notices.onMessage(source, event), event.id)
        assertTrue(sink.posted.isEmpty())

        // What gets through: a mention in the muted room, and every message of a room set to "all".
        assertEquals(1, notices.onMessage(source, msg(7, channel = other, tags = listOf(namesMe))))
        port.prefs = port.prefs.copy(muted = emptySet(), loud = setOf(other))
        assertEquals(1, notices.onMessage(source, msg(8, channel = other)))
        assertEquals(2, sink.posted.last().count)
    }

    @Test
    fun aThreadTheUserFollows_orWroteIn_notifiesItsReplies() = runTest {
        val theirs = msg(1, by = carol, at = t0 - 5_000)
        val mine = msg(2, by = me, at = t0 - 4_000)
        val port = FakePort()
        val sink = ListSink()
        val source = FakeSource()
        val notices = live(port, sink)

        assertEquals(0, notices.onMessage(source, msg(3, tags = listOf(replyTo(theirs)))))
        port.prefs = RoomPrefs(followed = setOf(theirs.id))
        assertEquals(1, notices.onMessage(source, msg(4, tags = listOf(replyTo(theirs)))))
        source.threads = setOf(mine.id)
        assertEquals(1, notices.onMessage(source, msg(5, tags = listOf(replyTo(mine)))))
    }

    @Test
    fun amber_theSwitchOff_orNotificationsNotAllowed_showNothing_andChangeNothing() = runTest {
        val cases = listOf<(FakePort) -> Unit>(
            { it.usesAmber = true },
            { it.switch = false },
            { it.allowed = NotifyPermission.NOT_ALLOWED },
            { it.allowed = NotifyPermission.CHANNEL_BLOCKED },
        )
        for (set in cases) {
            val port = FakePort().also(set)
            val sink = ListSink()
            val before = port.state.load()
            assertEquals(0, live(port, sink).onMessage(FakeSource(), msg(1, tags = listOf(namesMe))))
            assertTrue(sink.posted.isEmpty() && sink.cancelled.isEmpty() && sink.cancelledAll == 0)
            assertEquals(before, port.state.load())
        }
    }

    @Test
    fun turnedOff_notAllowed_orAnotherKey_whileTheNameIsAskedFor_showsNothing_andWritesNothing() = runTest {
        val changes = listOf<(FakePort) -> Unit>(
            { it.switch = false },
            { it.allowed = NotifyPermission.CHANNEL_BLOCKED },
            { it.usesAmber = true },
            { it.targetNow = null },
            { it.targetNow = NotifyTarget(endpoint, carol) },
        )
        for (change in changes) {
            val port = FakePort()
            val sink = ListSink()
            val before = port.state.load()
            val source = FakeSource().apply { meanwhile = { change(port) } }
            assertEquals(0, live(port, sink).onMessage(source, msg(1, tags = listOf(namesMe))))
            assertEquals(1, source.asked.size, "it got as far as the name")
            assertTrue(sink.posted.isEmpty())
            assertEquals(before, port.state.load(), "a state turned off or cleared meanwhile stays so")
        }
    }

    @Test
    fun aMessageNotifiesOnce_whetherTheSessionOrTheCheckSeesItFirst() = runTest {
        val mention = msg(1, tags = listOf(namesMe), at = t0 + 10)

        // The session first; the check after the app left finds it and stays quiet.
        val port = FakePort(NotifyTestRelay(listOf(mention)))
        val sink = ListSink()
        assertEquals(1, live(port, sink).onMessage(FakeSource(), mention))
        now += 900
        assertEquals(NotifyRun.CHECKED, CommunityNotifier(port, sink, clock).runGated())
        assertEquals(1, sink.posted.size)

        // The check first; the session stays quiet.
        val recent = msg(2, tags = listOf(namesMe))
        val second = FakePort(NotifyTestRelay(listOf(recent)))
        val secondSink = ListSink()
        assertEquals(NotifyRun.CHECKED, CommunityNotifier(second, secondSink, clock).runGated())
        assertEquals(1, secondSink.posted.size)
        assertEquals(0, live(second, secondSink).onMessage(FakeSource(), recent))
        assertEquals(1, secondSink.posted.size)
    }

    @Test
    fun follow_takesEachMessageAsItComes() = runTest {
        val port = FakePort()
        val sink = ListSink()
        live(port, sink).follow(FakeSource(flowOf(msg(1, tags = listOf(namesMe)), msg(2, by = me), msg(3, channel = dm))))
        assertEquals(listOf(room, dm), sink.posted.map { it.room.id })
    }

    @Test
    fun theAgeLine_isSilentUnlessSwitchedOnOnThePhone() = runTest {
        val sink = ListSink()
        assertEquals(1, live(FakePort(), sink).onMessage(FakeSource(), msg(1, tags = listOf(namesMe))))
        assertEquals(1, sink.posted.size)
        assertEquals(emptyList(), ShadowLog.getLogsForTag(CommunityPerf.TAG).map { it.msg })
    }

    @Test
    fun switchedOn_eachNotificationLogsItsAgeAndTheLiveSource_andNoContent() = runTest {
        // As `adb shell setprop log.tag.CommunityPerf DEBUG` does on a phone.
        ShadowLog.setLoggable(CommunityPerf.TAG, Log.DEBUG)
        try {
            val sink = ListSink()
            val notices = live(FakePort(), sink)
            assertEquals(1, notices.onMessage(FakeSource(), msg(1, tags = listOf(namesMe), at = now - 3)))
            // A message that notifies nothing logs nothing.
            assertEquals(0, notices.onMessage(FakeSource(), msg(2)))
            assertEquals(1, sink.posted.size)
            val lines = ShadowLog.getLogsForTag(CommunityPerf.TAG).map { it.msg }
            assertEquals(listOf("event=community_notify_age age_s=3 source=live reason=mention count=1"), lines)
            for (secret in listOf("Treffen", "Fels", "Mira", "Stein", "Boulderhalle", room, alice, me)) {
                assertTrue(lines.none { secret in it }, "the line names $secret: $lines")
            }
        } finally {
            ShadowLog.setLoggable(CommunityPerf.TAG, Log.INFO)
        }
    }

    @Test
    fun theLog_namesNoMessageNoPersonAndNoRoom() = runTest {
        live(FakePort(), ListSink()).onMessage(FakeSource(), msg(1, tags = listOf(namesMe)))
        val logs = ShadowLog.getLogs().filter { it.type >= Log.DEBUG }.joinToString("\n") { it.msg }
        assertTrue("event=community_notify_live posted=1" in logs, logs)
        for (secret in listOf("Treffen", "Fels", "Mira", "Stein", "Boulderhalle", room, alice)) {
            assertTrue(secret !in logs, "the log names $secret: $logs")
        }
    }
}
