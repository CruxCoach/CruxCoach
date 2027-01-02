package com.cruxcoach.android.communityclient

import android.app.Application
import android.content.Context
import com.cruxcoach.communityclient.CommunityEndpoint
import com.cruxcoach.communityclient.CommunityMediaUrls
import com.cruxcoach.communityclient.MediaAttachment
import com.cruxcoach.communityclient.MediaKind
import com.cruxcoach.communityclient.MediaReadTokens
import com.cruxcoach.communityclient.UnixClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * "Remove from device" empties the feature's preferences file but for the identity choice and a
 * clipboard clear still due, and leaves no media of any community.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CommunityRemovalTest {
    @Test
    fun wipe_removesEverythingOfTheCommunity_butTheIdentityChoice_andAPendingClipboardClear() {
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences(CommunityClientHolder.PREFS, Context.MODE_PRIVATE)
        val me = "b0".repeat(32)
        val scope = "$me@community.example"
        prefs.edit()
            .putBoolean("enabled", true)
            .putString("host", "community.example")
            .putBoolean("secure", true)
            .putString("joined_pubkey", me)
            .putString("ask_name_pubkey", me)
            .putString(PrefsAccountModeStore.KEY_MODE, "APP_IDENTITY")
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

        assertEquals(setOf(PrefsAccountModeStore.KEY_MODE, PendingClipClear.KEY_LABEL, PendingClipClear.KEY_DUE), prefs.all.keys)
        assertEquals("made-up-label", prefs.getString(PendingClipClear.KEY_LABEL, null))
        // The next join signs with the CruxCoach identity again, not with a new own key (a second account).
        assertEquals("APP_IDENTITY", prefs.getString(PrefsAccountModeStore.KEY_MODE, null))
    }

    @Test
    fun aReadMarkStillOnItsWay_doesNotComeBackAfterTheWipe() {
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences(CommunityClientHolder.PREFS, Context.MODE_PRIVATE)
        val key = "read_state:${"b0".repeat(32)}@community.example"
        val store = PrefsReadStateStore(prefs, key)
        val state = store.load()
        assertTrue(prefs.contains(key))

        store.end()
        CommunityLocalData.wipe(prefs)
        store.save(state.copy(contexts = mapOf("room" to 1_800_000_000L), unpublished = true))

        assertFalse(prefs.contains(key))
    }

    @Test
    fun wipeMedia_leavesNoMediaOfAnyCommunity() = runBlocking<Unit> {
        val context = RuntimeEnvironment.getApplication()
        val endpoint = CommunityEndpoint("community.example")
        val tokens = MediaReadTokens(endpoint.host, JvmTestSigner(), UnixClock { System.currentTimeMillis() / 1000 }) { false }
        val network = FakeMediaNetwork()
        // Only the PNG signature is checked before a picture is kept; nothing here is decoded.
        val signature = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val open = network.add(signature + ByteArray(120) { it.toByte() })
        val private = network.add(signature + ByteArray(80) { 7 })
        val file = network.add(ByteArray(300) { 9 })
        val store = CommunityMediaStore(
            context, endpoint, tokens, network, MediaDiskCache(CommunityMediaStore.dirFor(context, endpoint)), CoroutineScope(Job()), allowHardware = false,
        )
        fun attachment(hash: String, ext: String, kind: MediaKind, mime: String) =
            MediaAttachment(requireNotNull(CommunityMediaUrls.parse("https://community.example/media/$hash.$ext", endpoint)), kind, mime)
        store.imageBytes(attachment(open, "png", MediaKind.IMAGE, "image/png").ref, "image/png", privateRoom = false)
        store.imageBytes(attachment(private, "png", MediaKind.IMAGE, "image/png").ref, "image/png", privateRoom = true)
        // A save waiting for its dialog, and the folder an earlier community left.
        val pdf = attachment(file, "pdf", MediaKind.FILE, "application/pdf")
        val waiting = store.prepareSave(pdf, privateRoom = false)
        store.holdForSave(pdf, waiting)
        val earlier = CommunityMediaStore.dirFor(context, CommunityEndpoint("old.example")).also { File(it, "blobs").mkdirs() }
        assertNotNull(tokens.header())
        val root = File(context.cacheDir, "community-media")
        assertTrue(root.walkTopDown().count { it.isFile } >= 2)

        CommunityLocalData.wipeMedia(context, store)

        assertFalse(root.exists())
        assertFalse(earlier.exists())
        assertNull(tokens.currentHeader())
        assertNull(store.takePendingSave())
        // The private image is gone from memory as well: it would come from the server again.
        val before = network.requests
        store.imageBytes(attachment(private, "png", MediaKind.IMAGE, "image/png").ref, "image/png", privateRoom = true)
        assertEquals(before + 1, network.requests)
    }
}
