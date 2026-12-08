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
