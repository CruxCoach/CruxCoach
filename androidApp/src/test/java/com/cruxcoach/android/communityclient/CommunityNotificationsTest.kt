package com.cruxcoach.android.communityclient

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.SharedPreferences
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import com.cruxcoach.android.MainActivity
import com.cruxcoach.android.ui.navigation.Routes
import com.cruxcoach.communityclient.CommunityEndpoint
import com.cruxcoach.communityclient.CommunityNotifyCheck
import com.cruxcoach.communityclient.CommunityNotifyPoller
import com.cruxcoach.communityclient.NotifyItem
import com.cruxcoach.communityclient.NotifyReason
import com.cruxcoach.communityclient.NotifyRoom
import com.cruxcoach.communityclient.NotifyState
import com.cruxcoach.communityclient.NotifyStateStore
import com.cruxcoach.communityclient.RoomNotice
import com.cruxcoach.communityclient.SessionState
import com.cruxcoach.communityclient.UnixClock
import com.cruxcoach.communityclient.UnreadRules
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The community's notifications as the phone shows them (slice 11): their channel, the lock-screen
 * version without content, one per room under a summary, the excerpt, where a tap goes, and that
 * "Remove from device" takes them away with the switch and the state. Made-up rooms, names and words.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class CommunityNotificationsTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val endpoint = CommunityEndpoint("community.example")
    private val target = NotifyTarget(endpoint, "b0".repeat(32))
    private val room = NotifyRoom("0b6f3c2e-6a51-4c1e-9d43-5f1a2b3c4d5e", "Boulderhalle Nord")
    private val forum = NotifyRoom("7c0d1e2f-3a4b-4c5d-8e6f-0a1b2c3d4e5f", "Ideen", "forum")
    private val root = "ab".repeat(32)

    @Before
    fun allowNotifications() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun item(n: Int, roomId: String = room.id, content: String = "text", tags: List<List<String>> = emptyList(), rootId: String? = null) =
        NotifyItem("%064x".format(n), roomId, "a1".repeat(32), 1_800_000_000L + n, NotifyReason.MENTION, rootId, content, tags,
            UnreadRules.Item("%064x".format(n), 1_800_000_000L + n, rootId, channelCatchUp = false, inThread = rootId != null))

    private fun Notification.isSummary() = flags and Notification.FLAG_GROUP_SUMMARY != 0
    private fun Notification.text() = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
    private fun Notification.title() = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
    private fun Notification.route() = shadowOf(contentIntent).savedIntent.getStringExtra("navigate_to")

    @Test
    fun aRoomNotification_isSecretOnTheLockScreen_grouped_andShowsTheSenderWithAPlainExcerpt() {
        val sink = CommunityNotifications(context)
        sink.post(target, listOf(RoomNotice(room, 3, item(1, content = "**Hallo** zusammen, [Plan](https://elsewhere.example/p) steht"), "Mira Stein", null)))

        val shown = shadowOf(manager).allNotifications
        val notification = shown.single { !it.isSummary() }
        assertEquals("community", notification.channelId)
        assertEquals("Boulderhalle Nord", notification.title())
        assertEquals("Mira Stein: Hallo zusammen, Plan steht", notification.text())
        assertEquals("3 new messages", notification.extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString())
        assertEquals(NotificationCompat.VISIBILITY_SECRET, notification.visibility, "hidden on a locked phone, whatever its setting")
        val public = assertNotNull(notification.publicVersion)
        assertEquals("New message in the community", public.text())
        assertFalse("Boulderhalle" in public.title().orEmpty() || "Mira" in public.text().orEmpty())
        assertEquals(CommunityNotifications.GROUP, notification.group)
        val summary = shown.single { it.isSummary() }
        assertEquals(CommunityNotifications.GROUP, summary.group)
        assertEquals(NotificationCompat.VISIBILITY_PUBLIC, summary.visibility, "at most this line on a locked phone")
        assertEquals("Community", summary.title())
        assertEquals("New message in the community", summary.text())
        val summaryWords = listOfNotNull(summary.title(), summary.text(), summary.extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()).joinToString(" ")
        assertFalse("Boulderhalle" in summaryWords || "Mira" in summaryWords || "3" in summaryWords, summaryWords)
        assertEquals(0, summary.number)
        assertEquals(Routes.COMMUNITY, summary.route())

        val channel = manager.getNotificationChannel("community")
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, channel.importance)
        assertEquals("Community", channel.name.toString())
        assertEquals("Messages from the community", channel.description)
    }

    @Test
    fun aMessage_cannotTurnTheReadingDirectionOfItsNotification() {
        val sink = CommunityNotifications(context)
        val turned = sink.build(endpoint, RoomNotice(room, 1, item(1, content = "\u202Eetisbew\u202C \u2067ok\u2069"), "Mira\u202E Stein", null))
        assertEquals("Mira Stein: etisbew ok", turned.text())
        val nothing = sink.build(endpoint, RoomNotice(room, 1, item(2, content = "\u202E\u202C"), null, null))
        assertEquals("", nothing.text())
    }

    @Test
    fun anExcerpt_isAtMost100Characters_andNamesAnAttachment() {
        val sink = CommunityNotifications(context)
        val hash = "cd".repeat(32)
        val url = "https://community.example/media/$hash.jpg"
        val picture = sink.build(endpoint, RoomNotice(room, 1, item(1, content = "![image]($url)", tags = listOf(listOf("imeta", "url $url", "m image/jpeg"))), "Mira Stein", null))
        assertEquals("Mira Stein: Picture", picture.text())
        val file = sink.build(endpoint, RoomNotice(room, 1, item(2, content = "Topo\n[topo.pdf]($url)", tags = listOf(listOf("imeta", "url $url", "m application/pdf"))), null, null))
        assertEquals("File · Topo", file.text(), "without a name: the excerpt alone")
        val long = sink.build(endpoint, RoomNotice(room, 1, item(3, content = "x".repeat(300)), null, null))
        assertEquals(100, long.text()!!.length)
        assertNull(long.extras.getCharSequence(Notification.EXTRA_SUB_TEXT), "one message: no count")
    }

    @Test
    fun aTap_opensTheRoomOrTheThread_throughTheAppsOwnActivity_andTheDispatcherTakesIt() {
        val sink = CommunityNotifications(context)
        val inRoom = sink.build(endpoint, RoomNotice(room, 2, item(1), null, null))
        val inThread = sink.build(endpoint, RoomNotice(forum, 1, item(2, roomId = forum.id, rootId = root), null, root))

        for ((notification, route) in listOf(
            inRoom to Routes.communityRoom(room.id, "stream"),
            inThread to Routes.communityThread(forum.id, "forum", root),
        )) {
            val intent = shadowOf(notification.contentIntent).savedIntent
            assertEquals(MainActivity::class.java.name, intent.component?.className, "explicit, to the app's own activity")
            assertNull(intent.data, "no address outside the app")
            assertEquals(route, notification.route())
            // What MainActivity lets through and the navigation's deep-link dispatcher opens.
            assertEquals(route, communityNotificationRoute(route))
            assertTrue(Routes.isCommunityTarget(route))
            assertFalse(Routes.isCommunity(route), "not the plain Community route")
        }
    }

    @Test
    fun aDmNotification_saysDirectMessage_namesNoRoom_andOpensTheDm() {
        val dm = NotifyRoom("4c5d6e7f-8091-4a23-bc4d-5e6f708192a3", "", "dm")
        val sink = CommunityNotifications(context)
        val notification = sink.build(endpoint, RoomNotice(dm, 1, item(1, roomId = dm.id), "Mira Stein", null))
        assertEquals("Direct message", notification.title())
        assertEquals(Routes.communityRoom(dm.id, "dm"), notification.route())
        assertEquals(Notification.VISIBILITY_SECRET, notification.visibility)
        assertEquals(notification.route(), communityNotificationRoute(notification.route()!!))
    }

    @Test
    fun onlyExactRoomAndThreadRoutes_passTheGate() {
        val good = listOf(Routes.communityRoom(room.id, "stream"), Routes.communityThread(room.id, "forum", root), Routes.communityRoom(room.id, "dm"))
        good.forEach { assertEquals(it, communityNotificationRoute(it)) }
        val bad = listOf(
            "community_room/${room.id}/stream?focus=$root",
            "community_room/${room.id}/group",
            "community_room/not-a-room/stream",
            "community_room/${room.id.uppercase()}/stream",
            "community_thread/${room.id}/stream/xyz",
            "community_thread/${room.id}/stream/$root/more",
            "board_sync?localDbUrl=http://10.0.0.1/x",
            "community_room/${room.id}/stream/../../board_sync",
        )
        bad.forEach { assertNull(communityNotificationRoute(it), it) }
    }

    @Test
    fun cancelling_takesARoomAway_andTheSummaryWithTheLast() {
        val sink = CommunityNotifications(context)
        sink.post(target, listOf(RoomNotice(room, 1, item(1), null, null), RoomNotice(forum, 1, item(2, roomId = forum.id), null, null)))
        assertEquals(3, manager.activeNotifications.size)
        sink.cancel(setOf(room.id))
        assertEquals(2, manager.activeNotifications.size, "the forum's and the summary")
        sink.cancel(setOf(forum.id))
        assertTrue(manager.activeNotifications.isEmpty())
    }

    @Test
    fun cancelling_theLastRoom_takesTheSummary_evenBeforeTheSystemHasRemovedTheRoom() {
        CommunityNotifications(context).post(target, listOf(RoomNotice(room, 1, item(1), null, null)))
        // The system removes a cancelled notification a moment after cancel() returns and lists it until then.
        val beforeTheCancel = manager.activeNotifications.toList()
        val sink = CommunityNotifications(context) { beforeTheCancel }
        sink.cancel(setOf(room.id))
        assertTrue(manager.activeNotifications.isEmpty(), "no summary is left without a room")
    }

    @Test
    fun withoutPermission_orWithTheChannelOff_nothingShows() {
        val sink = CommunityNotifications(context)
        assertEquals(NotifyPermission.ALLOWED, sink.permission())
        shadowOf(context).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        assertEquals(NotifyPermission.NOT_ALLOWED, sink.permission())
        sink.post(target, listOf(RoomNotice(room, 1, item(1), null, null)))
        assertTrue(shadowOf(manager).allNotifications.isEmpty())

        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val off = NotificationChannel(CommunityNotifications.CHANNEL_ID, "Community", NotificationManager.IMPORTANCE_NONE)
        // As the system settings do: an app can lower a channel's importance, never raise it again.
        manager.createNotificationChannel(off)
        assertEquals(NotifyPermission.CHANNEL_BLOCKED, sink.permission())
    }

    @Test
    fun removingFromTheDevice_takesTheNotificationsTheStateAndTheSwitch() {
        val prefs = context.getSharedPreferences(CommunityClientHolder.PREFS, Context.MODE_PRIVATE)
        val sink = CommunityNotifications(context)
        val notices = CommunityNotices(prefs, sink, UnixClock { 1_800_000_000L })
        notices.setSwitch(false, target)
        notices.setSwitch(true, target)
        notices.roomsLoaded(target, listOf(room))
        assertEquals(1_800_000_000L, notices.store(target).load().cursor, "switched on: the next check starts from now")
        sink.post(target, listOf(RoomNotice(room, 1, item(1), null, null)))
        notices.setSwitch(false, target)
        assertTrue(manager.activeNotifications.isEmpty(), "off: every community notification goes")
        sink.post(target, listOf(RoomNotice(room, 1, item(1), null, null)))
        assertFalse(notices.switchOn.value)

        // What removeFromDevice (also after a leave) does with the feature's preferences file.
        CommunityLocalData.wipe(prefs)
        notices.wiped()

        assertTrue(notices.switchOn.value, "the switch is back to on")
        assertEquals(NotifyState(), notices.store(target).load(), "the check's state is gone")
        assertTrue(manager.activeNotifications.isEmpty())
        assertTrue(prefs.all.keys.none { it.startsWith("notify") })
    }

    /**
     * The open app's session refused (left or removed): as after a refused check, the room list
     * goes and nothing signs in for notifications. Let in again, the list it has counts again, also
     * when it is the same as before, and also after a check found the key refused meanwhile.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aRefusedSession_forgetsTheRooms_untilItIsLetInAgain_alsoWithTheSameList() = runTest {
        val prefs = context.getSharedPreferences(CommunityClientHolder.PREFS, Context.MODE_PRIVATE)
        val sink = CommunityNotifications(context)
        val notices = CommunityNotices(prefs, sink, UnixClock { 1_800_000_000L })
        val port = object : CommunityNotifyPort {
            override val usesAmber = false
            override fun target() = target
            override fun switchOn() = true
            override fun permission() = NotifyPermission.ALLOWED
            override suspend fun onScreen() = true
            override fun store(target: NotifyTarget) = notices.store(target)
            override fun roomPrefs(target: NotifyTarget): RoomPrefs = error("not used")
            override fun localMarks(target: NotifyTarget): Map<String, Long> = error("not used")
            override fun check(target: NotifyTarget): CommunityNotifyCheck = error("not used")
        }
        val states = MutableStateFlow<SessionState>(SessionState.Connecting)
        val lists = MutableStateFlow(listOf(room))
        val relayKey = MutableStateFlow<String?>(null)
        backgroundScope.launch { notices.followSession(target, states, lists, relayKey) }
        fun session(state: SessionState) {
            states.value = state
            runCurrent()
        }
        session(SessionState.Ready)
        assertEquals(listOf(room), notices.store(target).load().rooms)
        assertTrue(port.maySignIn())
        sink.post(target, listOf(RoomNotice(room, 1, item(1), null, null)))

        // Removed: the relay refuses the key.
        session(SessionState.NotMember("restricted: not a relay member"))
        assertNull(notices.store(target).load().rooms, "no room list: neither a check nor the session signs in")
        assertNull(notices.store(target).load().cursor, "a new membership starts from then")
        assertFalse(port.maySignIn())
        assertTrue(manager.activeNotifications.isEmpty())

        // Added again to the same rooms: signed in as a member, with the very list from before.
        session(SessionState.Authenticating)
        session(SessionState.Ready)
        assertEquals(listOf(room), notices.store(target).load().rooms, "the same list counts again")
        assertTrue(port.maySignIn())

        // Refused once more; a list while refused waits until the session is let in.
        session(SessionState.NotMember("restricted: not a relay member"))
        lists.value = listOf(room, forum)
        runCurrent()
        assertNull(notices.store(target).load().rooms)
        session(SessionState.Ready)
        assertEquals(listOf(room, forum), notices.store(target).load().rooms)

        // A check found the key refused, the session stayed: the next time it is let in, the list counts again.
        CommunityNotifyPoller(notices.store(target), UnixClock { 1_800_000_000L }).refused()
        session(SessionState.Offline("lost", 5))
        session(SessionState.Ready)
        assertEquals(listOf(room, forum), notices.store(target).load().rooms)
    }

    /**
     * A check found the key refused while the open app's session stayed in: the next list the
     * session loads counts again, also when it is the very list from before.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aCheckRefused_whileTheSessionStaysIn_theNextList_countsAgain_alsoTheSameOne() = runTest {
        val prefs = context.getSharedPreferences(CommunityClientHolder.PREFS, Context.MODE_PRIVATE)
        val notices = CommunityNotices(prefs, CommunityNotifications(context), UnixClock { 1_800_000_000L })
        // Like the app's lists: each load emits, also an unchanged one.
        val lists = MutableSharedFlow<List<NotifyRoom>>(replay = 1)
        backgroundScope.launch {
            notices.followSession(target, MutableStateFlow(SessionState.Ready), lists, MutableStateFlow(null))
        }
        lists.emit(listOf(room))
        runCurrent()
        assertEquals(listOf(room), notices.store(target).load().rooms)

        CommunityNotifyPoller(notices.store(target), UnixClock { 1_800_000_000L }).refused()
        assertNull(notices.store(target).load().rooms)

        lists.emit(listOf(room))
        runCurrent()
        assertEquals(listOf(room), notices.store(target).load().rooms, "the same list counts again")
    }

    /**
     * Turned off, the key switched or the community forgotten while the session still runs (its
     * client closes a moment later): a sign-in and a room list it hears after that write nothing
     * back into the removed state.
     */
    @Test
    fun aClearedState_staysGone_whenTheClosingSessionIsLetInOrLoadsAList() = runTest {
        val key = CommunityNotices.KEY_STATE_PREFIX + target.scope
        assertFalse(lateSessionWrites { prefs, notices -> notices.clear(target); assertFalse(prefs.contains(key)) }.contains(key))
    }

    /** As above after "Remove from device": nothing of the community's notifications comes back. */
    @Test
    fun removedFromDevice_nothingComesBack_whenTheClosingSessionIsLetInOrLoadsAList() = runTest {
        val written = lateSessionWrites { prefs, notices ->
            CommunityLocalData.wipe(prefs)
            notices.wiped()
        }
        assertTrue(written.none { it.startsWith(CommunityNotices.KEY_STATE_PREFIX) }, "written back: $written")
    }

    /**
     * A session let in with [room]; [remove] takes the state away; then the session signs in again
     * and loads another list, as one still closing can. The keys in the preferences file after that.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun TestScope.lateSessionWrites(remove: (SharedPreferences, CommunityNotices) -> Unit): Set<String> {
        val prefs = context.getSharedPreferences(CommunityClientHolder.PREFS, Context.MODE_PRIVATE)
        val notices = CommunityNotices(prefs, CommunityNotifications(context), UnixClock { 1_800_000_000L })
        val states = MutableStateFlow<SessionState>(SessionState.Ready)
        val lists = MutableSharedFlow<List<NotifyRoom>>(replay = 1)
        backgroundScope.launch { notices.followSession(target, states, lists, MutableStateFlow("c1".repeat(32))) }
        lists.emit(listOf(room))
        runCurrent()
        assertEquals(listOf(room), notices.store(target).load().rooms)

        remove(prefs, notices)

        states.value = SessionState.Authenticating
        runCurrent()
        states.value = SessionState.Ready
        runCurrent()
        lists.emit(listOf(room, forum))
        runCurrent()
        return prefs.all.keys
    }

    /**
     * What a session's store takes: once its client closed or the state went (cleared or wiped), a
     * message it would notify shows nothing and nothing is written; the next client's session
     * notifies again.
     */
    @Test
    fun aSessionsStore_writesNothing_onceItsClientClosed_orTheStateWent() {
        val prefs = context.getSharedPreferences(CommunityClientHolder.PREFS, Context.MODE_PRIVATE)
        val clock = UnixClock { 1_800_000_000L }
        val notices = CommunityNotices(prefs, CommunityNotifications(context), clock)
        val key = CommunityNotices.KEY_STATE_PREFIX + target.scope
        fun notify(store: NotifyStateStore) = CommunityNotifyPoller(store, clock).live(listOf(item(1)), listOf(room), emptyMap(), emptyMap())

        val first = notices.session(target)
        notices.endSessions()
        assertTrue(notify(first).isEmpty(), "a closed client's session shows nothing")
        notices.roomsLoaded(target, listOf(room), store = first)
        notices.marksMoved(target, mapOf(room.id to 1_800_000_000L), first)
        assertFalse(prefs.contains(key), "and writes nothing")

        val second = notices.session(target)
        notices.roomsLoaded(target, listOf(room), store = second)
        assertEquals(1, notify(second).size, "the next client's session notifies")
        notices.clear(target)
        assertTrue(notify(second).isEmpty())
        notices.roomsLoaded(target, listOf(room, forum), store = second)
        assertFalse(prefs.contains(key), "nothing written back after the state was cleared")

        val third = notices.session(target)
        notices.roomsLoaded(target, listOf(room), store = third)
        CommunityLocalData.wipe(prefs)
        notices.wiped()
        assertTrue(notify(third).isEmpty())
        assertTrue(prefs.all.keys.none { it.startsWith(CommunityNotices.KEY_STATE_PREFIX) }, "nothing written back after the wipe")
    }

    @Test
    fun openingARoom_orReadingPastItsMessages_takesItsNotificationAway() {
        val prefs = context.getSharedPreferences(CommunityClientHolder.PREFS, Context.MODE_PRIVATE)
        val sink = CommunityNotifications(context)
        val notices = CommunityNotices(prefs, sink, UnixClock { 1_800_000_100L })
        val store = notices.store(target)
        notices.roomsLoaded(target, listOf(room, forum))
        store.update {
            it.copy(cursor = 1_800_000_000L, posted = mapOf(
                room.id to listOf(com.cruxcoach.communityclient.NotifyPosted("%064x".format(1), 1_800_000_001L)),
                forum.id to listOf(com.cruxcoach.communityclient.NotifyPosted("%064x".format(2), 1_800_000_002L)),
            ))
        }
        sink.post(target, listOf(RoomNotice(room, 1, item(1), null, null), RoomNotice(forum, 1, item(2, roomId = forum.id), null, null)))

        notices.roomOpened(target, room.id)
        assertEquals(setOf(forum.id), store.load().posted.keys)
        notices.marksMoved(target, mapOf(forum.id to 1_800_000_002L))
        assertTrue(store.load().posted.isEmpty())
        assertTrue(manager.activeNotifications.isEmpty())
    }
}
