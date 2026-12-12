package com.cruxcoach.android.communityclient

import android.app.Application
import android.content.Context
import com.cruxcoach.communityclient.CommunityEndpoint
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class RoomPrefsStoreTest {
    private val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("community_client_test", Context.MODE_PRIVATE)
    private val me = "b0".repeat(32)
    private val other = "a1".repeat(32)

    @Before
    fun clean() {
        prefs.edit().clear().commit()
    }

    @Test
    fun favouritesAndMute_areKeptPerKeyAndCommunity() {
        val store = RoomPrefsStore(prefs)
        val mine = "$me@community.example"
        store.setFavorite(mine, "room-1", true)
        store.setMuted(mine, "room-2", true)
        store.setFavorite(mine, "room-3", true)
        store.setFavorite(mine, "room-3", false)
        assertEquals(RoomPrefs(favorites = setOf("room-1"), muted = setOf("room-2")), store.load(mine))
        // Another key, or the same key on another community, starts empty.
        assertEquals(RoomPrefs(), store.load("$other@community.example"))
        assertEquals(RoomPrefs(), store.load("$me@other.example"))
        // Kept on disk: a new store (after a restart) reads the same.
        assertEquals(RoomPrefs(setOf("room-1"), setOf("room-2")), RoomPrefsStore(prefs).load(mine))
    }

    @Test
    fun changes_goUpOnlyWhenSomethingChanged() {
        val store = RoomPrefsStore(prefs)
        val scope = "$me@community.example"
        val before = store.changes.value
        store.setMuted(scope, "room-9", true)
        store.setMuted(scope, "room-9", true)
        assertEquals(before + 1, store.changes.value)
        store.setMuted(scope, "room-9", false)
        assertEquals(before + 2, store.changes.value)
    }

    /** Leaving a room clears its favourite and mute, so a rejoin starts plain; other rooms keep theirs. */
    @Test
    fun forgetRoom_clearsFavouriteAndMuteOfThatRoomOnly() {
        val store = RoomPrefsStore(prefs)
        val scope = "$me@community.example"
        store.setFavorite(scope, "room-1", true)
        store.setMuted(scope, "room-1", true)
        store.setMuted(scope, "room-2", true)
        store.setFavorite("$other@community.example", "room-1", true)
        val before = store.changes.value
        store.forgetRoom(scope, "room-1")
        assertEquals(RoomPrefs(favorites = emptySet(), muted = setOf("room-2")), store.load(scope))
        assertEquals(RoomPrefs(favorites = setOf("room-1")), store.load("$other@community.example"))
        assertEquals(before + 1, store.changes.value)
        // Nothing to clear: no change.
        store.forgetRoom(scope, "room-1")
        assertEquals(before + 1, store.changes.value)
    }

    /** Forgetting the community removes the prefs of that key and host, and only those. */
    /** "Hide person" holds for every room of the key and community, survives a restart and leaving a room, and goes with the community. */
    @Test
    fun hiddenPeople_perKeyAndCommunity_untilShownAgain() {
        val store = RoomPrefsStore(prefs)
        val scope = "$me@community.example"
        store.setHidden(scope, other, true)
        store.setFavorite(scope, "room-1", true)
        assertEquals(RoomPrefs(favorites = setOf("room-1"), hidden = setOf(other)), store.load(scope))
        assertEquals(RoomPrefs(), store.load("$me@other.example"))
        store.forgetRoom(scope, "room-1")
        assertEquals(setOf(other), RoomPrefsStore(prefs).load(scope).hidden)
        store.setHidden(scope, other, false)
        assertEquals(emptySet<String>(), store.load(scope).hidden)
        store.setHidden(scope, other, true)
        store.clear(scope)
        assertEquals(RoomPrefs(), store.load(scope))
        assertTrue(prefs.all.keys.none { it.endsWith(scope) }, "nothing of the scope stays in the file")
    }

    /** One level per room: all, the default, or muted; the old mute switch is the third. */
    @Test
    fun notifyLevel_isOnePerRoom() {
        val store = RoomPrefsStore(prefs)
        val scope = "$me@community.example"
        assertEquals(RoomNotifyLevel.MENTIONS, store.load(scope).levelOf("room-1"))
        store.setLevel(scope, "room-1", RoomNotifyLevel.ALL)
        assertEquals(RoomPrefs(loud = setOf("room-1")), store.load(scope))
        assertEquals(RoomNotifyLevel.ALL, RoomPrefsStore(prefs).load(scope).levelOf("room-1"), "kept on disk")
        store.setMuted(scope, "room-1", true)
        assertEquals(RoomPrefs(muted = setOf("room-1")), store.load(scope))
        assertEquals(RoomNotifyLevel.MUTED, store.load(scope).levelOf("room-1"))
        store.setLevel(scope, "room-1", RoomNotifyLevel.ALL)
        assertEquals(RoomPrefs(loud = setOf("room-1")), store.load(scope), "all takes the mute away")
        val before = store.changes.value
        store.setLevel(scope, "room-1", RoomNotifyLevel.ALL)
        assertEquals(before, store.changes.value, "the same level again changes nothing")
        store.setMuted(scope, "room-1", false)
        assertEquals(before, store.changes.value, "unmuting a room that is not muted leaves its level")
        store.setLevel(scope, "room-1", RoomNotifyLevel.MENTIONS)
        assertEquals(RoomPrefs(), store.load(scope))
        assertTrue(prefs.all.keys.none { it.endsWith(scope) }, "the default level keeps nothing in the file")
        // Leaving a room takes its level with it.
        store.setLevel(scope, "room-2", RoomNotifyLevel.ALL)
        store.forgetRoom(scope, "room-2")
        assertEquals(RoomPrefs(), store.load(scope))
    }

    /**
     * A thread of others is followed by hand and stopping takes that back; a thread the user wrote
     * in is followed without a choice, stopping keeps it quiet, and following again lifts that.
     */
    @Test
    fun threads_areFollowedOrKeptQuiet() {
        val store = RoomPrefsStore(prefs)
        val scope = "$me@community.example"
        val theirs = "c1".repeat(32)
        val mine = "d2".repeat(32)
        assertFalse(store.load(scope).follows(theirs, mine = false))
        assertTrue(store.load(scope).follows(mine, mine = true))

        store.setThreadFollowed(scope, theirs, follow = true, mine = false)
        assertEquals(RoomPrefs(followed = setOf(theirs)), store.load(scope))
        assertTrue(RoomPrefsStore(prefs).load(scope).follows(theirs, mine = false), "kept on disk")
        store.setThreadFollowed(scope, theirs, follow = false, mine = false)
        assertEquals(RoomPrefs(), store.load(scope), "no quiet mark: a later reply of the user's follows it again")

        store.setThreadFollowed(scope, mine, follow = false, mine = true)
        assertEquals(RoomPrefs(quietThreads = setOf(mine)), store.load(scope))
        assertFalse(store.load(scope).follows(mine, mine = true))
        val before = store.changes.value
        store.setThreadFollowed(scope, mine, follow = false, mine = true)
        assertEquals(before, store.changes.value, "the same choice again changes nothing")
        store.setThreadFollowed(scope, mine, follow = true, mine = true)
        assertEquals(RoomPrefs(), store.load(scope))

        // Followed by hand, then the user wrote there, then stopped: quiet, and no longer "followed".
        store.setThreadFollowed(scope, theirs, follow = true, mine = false)
        store.setThreadFollowed(scope, theirs, follow = false, mine = true)
        assertEquals(RoomPrefs(quietThreads = setOf(theirs)), store.load(scope))
        assertEquals(RoomPrefs(), store.load("$other@community.example"), "another key starts empty")
        store.clear(scope)
        assertTrue(prefs.all.keys.none { it.endsWith(scope) }, "nothing of the scope stays in the file")
    }

    /** Only the newest choices are kept; an older one falls back to the default. */
    @Test
    fun threads_keepTheNewestChoices() {
        var now = 1_800_000_000L
        val store = RoomPrefsStore(prefs) { now }
        val scope = "$me@community.example"
        val ids = (0..RoomPrefsStore.MAX_THREADS).map { "%064x".format(it + 1) }
        for (id in ids) {
            now++
            store.setThreadFollowed(scope, id, follow = true, mine = false)
        }
        val followed = store.load(scope).followed
        assertEquals(RoomPrefsStore.MAX_THREADS, followed.size)
        assertFalse(ids.first() in followed, "the oldest went")
        assertTrue(ids.last() in followed)
        assertEquals(store.load(scope).notifyChoices.followed, followed)
    }

    @Test
    fun clear_removesTheScopeOnly() {
        val store = RoomPrefsStore(prefs)
        val scope = "$me@community.example"
        store.setFavorite(scope, "room-1", true)
        store.setMuted(scope, "room-2", true)
        store.setMuted("$me@other.example", "room-3", true)
        val before = store.changes.value
        store.clear(scope)
        assertEquals(RoomPrefs(), store.load(scope))
        assertEquals(RoomPrefs(muted = setOf("room-3")), store.load("$me@other.example"))
        assertEquals(before + 1, store.changes.value)
        assertTrue(prefs.all.keys.none { it.endsWith(scope) }, "nothing of the scope stays in the file")
        store.clear(scope)
        assertEquals(before + 1, store.changes.value)
    }

    @Test
    fun scope_isTheKeyTheCommunitySeesOnItsHost() {
        val joined = CommunitySetup(enabled = true, joined = CommunityEndpoint("community.example"), pubkey = me)
        assertEquals("$me@community.example", RoomPrefsStore.scopeOf(joined))
        assertNull(RoomPrefsStore.scopeOf(joined.copy(joined = null)))
        assertNull(RoomPrefsStore.scopeOf(joined.copy(pubkey = null)))
    }
}
