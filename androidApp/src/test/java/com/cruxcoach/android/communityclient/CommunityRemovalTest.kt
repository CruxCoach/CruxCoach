package com.cruxcoach.android.communityclient

import android.app.Application
import android.content.Context
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

/** "Remove from device" empties the feature's preferences file but for a clipboard clear still due. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CommunityRemovalTest {
    @Test
    fun wipe_removesEverythingOfTheCommunity_butAPendingClipboardClear() {
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences(CommunityClientHolder.PREFS, Context.MODE_PRIVATE)
        val me = "b0".repeat(32)
        val scope = "$me@community.example"
        prefs.edit()
            .putBoolean("enabled", true)
            .putString("host", "community.example")
            .putBoolean("secure", true)
            .putString("joined_pubkey", me)
            .putString("ask_name_pubkey", me)
            .putString("account_mode", "OWN")
            .putString("own_member_pubkey", me)
            .putString("read_state:$scope", """{"client_id":"x"}""")
            .putString("read_state:${"a1".repeat(32)}@other.example", """{"client_id":"y"}""")
            .putStringSet("room_favorites:$scope", setOf("room-1"))
            .putStringSet("room_muted:$scope", setOf("room-2"))
            .putStringSet("hidden_people:$scope", setOf("c2".repeat(32)))
            .putString(PendingClipClear.KEY_LABEL, "made-up-label")
            .putLong(PendingClipClear.KEY_DUE, 1_800_000_000_000L)
            .commit()

        CommunityLocalData.wipe(prefs)

        assertEquals(setOf(PendingClipClear.KEY_LABEL, PendingClipClear.KEY_DUE), prefs.all.keys)
        assertEquals("made-up-label", prefs.getString(PendingClipClear.KEY_LABEL, null))
    }
}
