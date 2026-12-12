package com.cruxcoach.android.communityclient

import android.app.Application
import android.content.Context
import android.util.Log
import androidx.work.ListenableWorker
import com.cruxcoach.android.notification.withCommunityLeg
import com.cruxcoach.communityclient.AskGap
import com.cruxcoach.communityclient.CommunityEndpoint
import com.cruxcoach.communityclient.CommunityEvent
import com.cruxcoach.communityclient.CommunityNotifyCheck
import com.cruxcoach.communityclient.CommunityNotifyPoller
import com.cruxcoach.communityclient.NotifyOutcome
import com.cruxcoach.communityclient.CommunitySigner
import com.cruxcoach.communityclient.CommunitySocket
import com.cruxcoach.communityclient.CommunitySocketFactory
import com.cruxcoach.communityclient.CommunitySocketListener
import com.cruxcoach.communityclient.EventVerifier
import com.cruxcoach.communityclient.MemoryNotifyStateStore
import com.cruxcoach.communityclient.NotifyRoom
import com.cruxcoach.communityclient.NotifyState
import com.cruxcoach.communityclient.NotifyStateStore
import com.cruxcoach.communityclient.RoomNotice
import com.cruxcoach.communityclient.UnixClock
import com.cruxcoach.communityclient.UnsignedEvent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Signs with a made-up key and counts: a gate that holds signs nothing. */
internal class CountingSigner(override val pubkey: String) : CommunitySigner {
    var count = 0
    override suspend fun sign(event: UnsignedEvent): CommunityEvent {
        count++
        return CommunityEvent("%064x".format(count), pubkey, event.createdAt, event.kind, event.tags, event.content, "5a".repeat(64))
    }
}

/**
 * A relay that lets every key in and answers each REQ from [events] by kinds, authors, `#` tags,
 * since and limit, then EOSE. [silent]: the connection never opens. [refuse]: the key is no member.
 */
internal class NotifyTestRelay(
    var events: List<CommunityEvent> = emptyList(),
    private val silent: Boolean = false,
    var refuse: Boolean = false,
) : CommunitySocketFactory {
    var opened = 0
    val sockets = mutableListOf<Socket>()

    override fun open(url: String, listener: CommunitySocketListener): CommunitySocket {
        opened++
        return Socket(listener).also {
            sockets += it
            if (!silent) {
                listener.onOpen()
                listener.onMessage("""["AUTH","challenge-1"]""")
            }
        }
    }

    inner class Socket(private val listener: CommunitySocketListener) : CommunitySocket {
        var closed = false

        override fun send(text: String): Boolean {
            if (closed) return false
            val frame = Json.parseToJsonElement(text).jsonArray
            when (frame[0].jsonPrimitive.content) {
                "AUTH" -> {
                    val id = frame[1].jsonObject.getValue("id").jsonPrimitive.content
                    listener.onMessage(if (refuse) """["OK","$id",false,"restricted: not a relay member"]""" else """["OK","$id",true,""]""")
                }
                "REQ" -> {
                    val sub = frame[1].jsonPrimitive.content
                    frame.drop(2).flatMap { matching(it.jsonObject) }.distinctBy { it.id }
                        .forEach { listener.onMessage("""["EVENT","$sub",${it.toJson()}]""") }
                    listener.onMessage("""["EOSE","$sub"]""")
                }
            }
            return true
        }

        override fun close() {
            closed = true
        }
    }

    private fun matching(filter: JsonObject): List<CommunityEvent> {
        fun values(key: String) = (filter[key] as? JsonArray)?.map { it.jsonPrimitive.content }
        val kinds = (filter["kinds"] as? JsonArray)?.map { it.jsonPrimitive.int }
        val since = filter["since"]?.jsonPrimitive?.long
        val limit = filter["limit"]?.jsonPrimitive?.int
        val tags = filter.keys.filter { it.startsWith("#") }.associate { it.drop(1) to values(it).orEmpty() }
        return events.filter { e ->
            (kinds == null || e.kind in kinds) && (values("authors")?.contains(e.pubkey) ?: true) &&
                (since == null || e.createdAt >= since) &&
                tags.all { (name, wanted) -> e.tags.any { it.size >= 2 && it[0] == name && it[1] in wanted } }
        }.sortedByDescending { it.createdAt }.let { if (limit != null) it.take(limit) else it }
    }
}

/** Notices in a list instead of the notification shade. */
internal class ListSink : CommunityNoticeSink {
    val posted = mutableListOf<RoomNotice>()
    val cancelled = mutableListOf<String>()
    var cancelledAll = 0
    override fun post(target: NotifyTarget, notices: List<RoomNotice>) {
        posted += notices
    }
    override fun cancel(rooms: Set<String>) {
        cancelled += rooms
    }
    override fun cancelAll() {
        cancelledAll++
    }
}

/**
 * The community leg of the notification worker (slice 11): which gates keep it from connecting and
 * signing, that it notifies a mention once, ends in time against a relay that never answers, never
 * changes the worker's result and logs no content. Made-up keys, rooms, names and words.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class CommunityNotifierTest {
    private val endpoint = CommunityEndpoint("community.example")
    private val me = "b0".repeat(32)
    private val alice = "a1".repeat(32)
    private val room = "0b6f3c2e-6a51-4c1e-9d43-5f1a2b3c4d5e"
    private val t0 = 1_800_000_000L
    private var now = t0 + 100
    private val clock = UnixClock { now }

    private inner class FakePort(val relay: NotifyTestRelay) : CommunityNotifyPort {
        var target: NotifyTarget? = NotifyTarget(endpoint, me)
        override var usesAmber = false
        var switch = true
        var allowed = NotifyPermission.ALLOWED
        var screen = false
        val signer = CountingSigner(me)
        val state = MemoryNotifyStateStore(NotifyState(cursor = t0, rooms = listOf(NotifyRoom(room, "Boulderhalle Nord"))))
        override fun target() = target
        override fun switchOn() = switch
        override fun permission() = allowed
        override suspend fun onScreen() = screen
        override fun store(target: NotifyTarget): NotifyStateStore = state
        override fun roomPrefs(target: NotifyTarget) = RoomPrefs()
        override fun localMarks(target: NotifyTarget) = emptyMap<String, Long>()
        override fun check(target: NotifyTarget) = CommunityNotifyCheck(endpoint, relay, signer, EventVerifier { true }, clock)
    }

    private fun mention(n: Int, at: Long, content: String = "Treffen am Fels um acht") = CommunityEvent(
        "%064x".format(1_000 + n), alice, at, 9, listOf(listOf("h", room), listOf("p", me)), content, "5a".repeat(64),
    )

    private val profile = CommunityEvent("%064x".format(900), alice, t0, 0, emptyList(), """{"display_name":"Mira Stein"}""", "5a".repeat(64))

    @Before
    fun logs() {
        ShadowLog.clear()
        ShadowLog.stream = null
    }

    @Test
    fun aGateThatHolds_connectsToNothing_andSignsNothing() = runTest {
        val cases = listOf<Pair<NotifyRun, (FakePort) -> Unit>>(
            NotifyRun.OFF to { it.target = null },
            NotifyRun.AMBER to { it.usesAmber = true },
            NotifyRun.SWITCH_OFF to { it.switch = false },
            NotifyRun.NOT_ALLOWED to { it.allowed = NotifyPermission.NOT_ALLOWED },
            NotifyRun.NOT_ALLOWED to { it.allowed = NotifyPermission.CHANNEL_BLOCKED },
            NotifyRun.ON_SCREEN to { it.screen = true },
        )
        for ((expected, set) in cases) {
            val relay = NotifyTestRelay(listOf(mention(1, t0 + 10)))
            val port = FakePort(relay).also(set)
            val sink = ListSink()

            assertEquals(expected, CommunityNotifier(port, sink, clock).runGated())

            assertEquals(0, relay.opened, "$expected: no connection")
            assertEquals(0, port.signer.count, "$expected: no signature")
            assertTrue(sink.posted.isEmpty(), "$expected")
            when (expected) {
                NotifyRun.OFF -> assertEquals(t0, port.state.load().cursor)
                NotifyRun.ON_SCREEN -> assertEquals(t0, port.state.load().cursor, "unread from now on still notifies later")
                else -> {
                    assertNull(port.state.load().cursor, "$expected: the next run that may ask starts from then")
                    assertEquals(1, sink.cancelledAll, "$expected: nothing stays on show")
                }
            }
        }
    }

    @Test
    fun aPhoneThatNeverJoined_buildsNoHolder_andCreatesNoKeyStore() = runTest {
        val app = RuntimeEnvironment.getApplication()
        var built = 0
        val notifier = CommunityNotifier(CommunityPresence(app)::joined, {
            built++
            CommunityNotifier.NotifierParts(FakePort(NotifyTestRelay()), ListSink(), clock)
        })
        repeat(2) { assertEquals(NotifyRun.OFF, notifier.runGated()) }
        assertEquals(0, built, "no holder: it would open the community key store and read the app key")
        assertFalse(EncryptedCommunityKeyVault.exists(app))
        assertTrue(app.getSharedPreferences(CommunityClientHolder.PREFS, Context.MODE_PRIVATE).all.isEmpty(), "nothing written")
    }

    @Test
    fun aJoinedPhone_buildsWhatTheCheckNeedsOnce_andChecks() = runTest {
        val relay = NotifyTestRelay(listOf(mention(1, t0 + 10), profile))
        val sink = ListSink()
        var built = 0
        val notifier = CommunityNotifier({ true }, { built++; CommunityNotifier.NotifierParts(FakePort(relay), sink, clock) })
        assertEquals(NotifyRun.CHECKED, notifier.runGated())
        now += 900
        assertEquals(NotifyRun.CHECKED, notifier.runGated())
        assertEquals(1, built)
        assertEquals(1, sink.posted.size)
    }

    @Test
    fun aMention_notifiesOnce_andASecondRunSoonAfter_asksNothing() = runTest {
        val relay = NotifyTestRelay(listOf(mention(1, t0 + 10), profile))
        val port = FakePort(relay)
        val sink = ListSink()
        val notifier = CommunityNotifier(port, sink, clock)

        assertEquals(NotifyRun.CHECKED, notifier.runGated())
        val notice = sink.posted.single()
        assertEquals("Boulderhalle Nord", notice.room.name)
        assertEquals("Mira Stein", notice.senderName)
        assertEquals(1, relay.opened)
        assertEquals(1, port.signer.count, "one signature: the sign-in")

        // A retry of the worker a few minutes later connects to nothing.
        now += 120
        assertEquals(NotifyRun.TOO_SOON, notifier.runGated())
        assertEquals(1, relay.opened)

        // The next regular run sees the mention again and does not notify it twice.
        now += 900
        assertEquals(NotifyRun.CHECKED, notifier.runGated())
        assertEquals(1, sink.posted.size)
        assertEquals(2, relay.opened)
    }

    @Test
    fun aKeyTheRelayRefuses_clearsWhatShows_andLaterRunsConnectToNothing() = runTest {
        val relay = NotifyTestRelay(listOf(mention(1, t0 + 10), profile))
        val port = FakePort(relay)
        val sink = ListSink()
        val notifier = CommunityNotifier(port, sink, clock)
        assertEquals(NotifyRun.CHECKED, notifier.runGated())
        assertEquals(1, sink.posted.size)

        // Left in another app, or removed: the relay refuses the key at sign-in.
        relay.refuse = true
        now += 900
        notifier.run()
        assertTrue(ShadowLog.getLogsForTag("CommunityNotify").any { "outcome=NOT_MEMBER" in it.msg })
        assertEquals(1, sink.cancelledAll, "nothing of that membership stays on show")
        assertEquals(2, relay.opened)
        assertEquals(2, port.signer.count)

        // Every later run stops before connecting, until the app loads the room list again.
        repeat(3) {
            now += 900
            assertEquals(NotifyRun.NO_ROOMS, notifier.runGated())
        }
        assertEquals(2, relay.opened, "no connection")
        assertEquals(2, port.signer.count, "no signature")
    }

    @Test
    fun aRelayThatNeverAnswers_endsWithinTheTimeout_andTheWorkerResultStays() = runTest {
        val relay = NotifyTestRelay(silent = true)
        val port = FakePort(relay)
        val notifier = CommunityNotifier(port, ListSink(), clock)
        val started = currentTime

        val result = withCommunityLeg({ ListenableWorker.Result.success() }) { notifier.run() }

        assertEquals(ListenableWorker.Result.success(), result)
        assertTrue(currentTime - started <= CommunityNotifier.LEG_TIMEOUT_MS, "ended after ${currentTime - started} ms")
        assertTrue(relay.sockets.all { it.closed }, "the connection is closed")
        assertEquals(0, port.signer.count)
        assertTrue(ShadowLog.getLogsForTag("CommunityNotify").any { "outcome=NO_ANSWER" in it.msg })
    }

    @Test
    fun aFailingLeg_neverFailsOrRetriesTheWorker() = runTest {
        val retry = ListenableWorker.Result.retry()
        assertEquals(retry, withCommunityLeg({ retry }) { error("made-up failure") })
        assertEquals(ListenableWorker.Result.success(), withCommunityLeg({ ListenableWorker.Result.success() }) { error("made-up failure") })
        // The notifier catches what its port throws; the run ends as FAILED.
        val port = object : CommunityNotifyPort by FakePort(NotifyTestRelay()) {
            override fun permission(): NotifyPermission = error("made-up failure")
        }
        CommunityNotifier(port, ListSink(), clock).run()
        assertTrue(ShadowLog.getLogsForTag("CommunityNotify").any { "outcome=FAILED" in it.msg })
    }

    @Test
    fun onlyAFollowUp_asksWithinTheTenMinutes_andNotWithinAMinute() = runTest {
        val relay = NotifyTestRelay(listOf(mention(1, t0 + 10), profile))
        val port = FakePort(relay)
        val notifier = CommunityNotifier(port, ListSink(), clock)
        assertEquals(NotifyRun.CHECKED, notifier.runGated())

        now += 30
        assertEquals(NotifyRun.TOO_SOON, notifier.runGated(followUp = true), "not within a minute of a check")
        now += 30
        assertEquals(NotifyRun.CHECKED, notifier.runGated(followUp = true))
        now += 120
        assertEquals(NotifyRun.TOO_SOON, notifier.runGated(), "every other run keeps the 10 minutes")
        assertEquals(NotifyRun.CHECKED, notifier.runGated(followUp = true))
        assertEquals(3, relay.opened)

        // Back on screen before it ran: it asks nothing.
        port.screen = true
        now += 120
        assertEquals(NotifyRun.ON_SCREEN, notifier.runGated(followUp = true))
        port.screen = false
        port.usesAmber = true
        assertEquals(NotifyRun.AMBER, notifier.runGated(followUp = true))
        assertEquals(3, relay.opened)

        port.usesAmber = false
        notifier.run(followUp = true)
        assertTrue(ShadowLog.getLogsForTag("CommunityNotify").any { "outcome=" in it.msg && "follow_up=true" in it.msg })
    }

    @Test
    fun theFollowUps_neverHoldBackTheRegularCheck_andNoTwoChecksComeWithinAMinute() = runTest {
        val relay = NotifyTestRelay(listOf(mention(1, t0 + 10), profile))
        val notifier = CommunityNotifier(FakePort(relay), ListSink(), clock)
        assertEquals(NotifyRun.CHECKED, notifier.runGated())

        // The app is left 15 minutes later: follow-ups at 1, 3 and 8 minutes, the worker at 2 and 17.
        val left = now + 900
        now = left + 60
        assertEquals(NotifyRun.CHECKED, notifier.runGated(followUp = true))
        now = left + 90
        assertEquals(NotifyRun.TOO_SOON, notifier.runGated(), "not within a minute of a follow-up")
        now = left + 120
        assertEquals(NotifyRun.CHECKED, notifier.runGated(), "a follow-up does not hold the regular check back")
        now = left + 180
        assertEquals(NotifyRun.CHECKED, notifier.runGated(followUp = true))
        now = left + 480
        assertEquals(NotifyRun.CHECKED, notifier.runGated(followUp = true))
        now = left + 1_020
        assertEquals(NotifyRun.CHECKED, notifier.runGated(), "15 minutes after the last regular check, 9 after the last follow-up")
        assertEquals(6, relay.opened)
    }

    @Test
    fun twoRunsThatPassedTheGateTogether_connectOnce() = runTest {
        val relay = NotifyTestRelay(listOf(mention(1, t0 + 10), profile))
        val port = FakePort(relay)
        val target = port.target()!!
        val gap = AskGap(CommunityNotifier.FOLLOW_UP_GAP_SECONDS, CommunityNotifier.FOLLOW_UP_GAP_SECONDS, followUp = true)
        // Follow-ups released at once (the network back, a battery-saving window), with the worker.
        val first = CommunityNotifyPoller(port.state, clock)
        val second = CommunityNotifyPoller(port.state, clock)
        assertTrue(first.mayAsk(gap) && second.mayAsk(gap), "both passed the gate")

        assertEquals(NotifyOutcome.CHECKED, first.poll(port.check(target), emptySet(), emptySet(), emptyMap(), gap = gap).outcome)
        assertEquals(NotifyOutcome.TOO_SOON, second.poll(port.check(target), emptySet(), emptySet(), emptyMap(), gap = gap).outcome)
        assertEquals(1, relay.opened, "one connection, one sign-in")
    }

    @Test
    fun theLog_namesNoMessageNoPersonAndNoRoom() = runTest {
        val relay = NotifyTestRelay(listOf(mention(1, t0 + 10), profile))
        CommunityNotifier(FakePort(relay), ListSink(), clock).run()
        val logs = ShadowLog.getLogs().filter { it.type >= Log.DEBUG }.joinToString("\n") { it.msg }
        assertTrue("outcome=CHECKED" in logs, logs)
        for (secret in listOf("Treffen", "Fels", "Mira", "Stein", "Boulderhalle", room, alice)) {
            assertTrue(secret !in logs, "the log names $secret: $logs")
        }
    }

    @Test
    fun theAgeLine_isSilentUnlessSwitchedOnOnThePhone() = runTest {
        val sink = ListSink()
        CommunityNotifier(FakePort(NotifyTestRelay(listOf(mention(1, t0 + 10), profile))), sink, clock).run()
        assertEquals(1, sink.posted.size)
        assertEquals(emptyList(), ShadowLog.getLogsForTag(CommunityPerf.TAG).map { it.msg })
    }

    @Test
    fun switchedOn_eachNotificationLogsItsAgeAndSource_andNoContent() = runTest {
        // As `adb shell setprop log.tag.CommunityPerf DEBUG` does on a phone.
        ShadowLog.setLoggable(CommunityPerf.TAG, Log.DEBUG)
        try {
            val sink = ListSink()
            CommunityNotifier(FakePort(NotifyTestRelay(listOf(mention(1, t0 + 10), profile))), sink, clock).run()
            assertEquals(1, sink.posted.size)
            val lines = ShadowLog.getLogsForTag(CommunityPerf.TAG).map { it.msg }
            assertEquals(listOf("event=community_notify_age age_s=90 source=poll reason=mention count=1"), lines)
            for (secret in listOf("Treffen", "Fels", "Mira", "Stein", "Boulderhalle", room, alice, me)) {
                assertTrue(lines.none { secret in it }, "the line names $secret: $lines")
            }
        } finally {
            ShadowLog.setLoggable(CommunityPerf.TAG, Log.INFO)
        }
    }
}
