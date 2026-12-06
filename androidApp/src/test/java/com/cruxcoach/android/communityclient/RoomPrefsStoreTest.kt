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

    @Test
    fun scope_isTheKeyTheCommunitySeesOnItsHost() {
        val joined = CommunitySetup(enabled = true, joined = CommunityEndpoint("community.example"), pubkey = me)
        assertEquals("$me@community.example", RoomPrefsStore.scopeOf(joined))
        assertNull(RoomPrefsStore.scopeOf(joined.copy(joined = null)))
        assertNull(RoomPrefsStore.scopeOf(joined.copy(pubkey = null)))
    }
}
