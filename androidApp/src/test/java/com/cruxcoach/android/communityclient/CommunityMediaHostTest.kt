package com.cruxcoach.android.communityclient

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.net.Uri
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import com.cruxcoach.android.R
import com.cruxcoach.communityclient.CommunityEndpoint
import com.cruxcoach.communityclient.CommunityMediaUrls
import com.cruxcoach.communityclient.MediaAttachment
import com.cruxcoach.communityclient.MediaKind
import com.cruxcoach.communityclient.MediaReadTokens
import com.cruxcoach.communityclient.UnixClock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowActivity
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.shadows.ShadowToast
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Duration
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The media host on a screen: "Save" downloads and checks before the system's save dialog opens
 * (a failed download opens none, so no empty document is left), "Retry" stays when the retry
 * fails as fast as the first try, audio focus pauses playback when it goes, and a voice note or
 * video that gets ready while the app is in the background waits there for a tap.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "en")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CommunityMediaHostTest {
    @get:Rule(order = 0)
    val temp = TemporaryFolder()

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val context get() = ApplicationProvider.getApplicationContext<Application>()
    private val endpoint = CommunityEndpoint("community.cruxcoach.org")
    private val clock = UnixClock { System.currentTimeMillis() / 1000 }
    private val downloads get() = File(temp.root, "media/downloads")

    private fun store(network: FakeMediaNetwork) = CommunityMediaStore(
        context, endpoint, MediaReadTokens(endpoint.host, JvmTestSigner(), clock) { false }, network,
        MediaDiskCache(File(temp.root, "media")), CoroutineScope(Job()), allowHardware = false,
    )

    private fun ref(hash: String, ext: String) = requireNotNull(CommunityMediaUrls.parse("https://community.cruxcoach.org/media/$hash.$ext", endpoint))

    private fun show(store: CommunityMediaStore, attachments: List<MediaAttachment>) {
        compose.setContent {
            MaterialTheme {
                CommunityMediaHost(store, privateRoom = false) {
                    MessageAttachments(attachments, requireNotNull(LocalCommunityMedia.current))
                }
            }
        }
        compose.waitForIdle()
    }

    /** Work posted to the main thread from other threads (Coil, the save) runs only when the paused main looper is let run. */
    private fun await(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "condition not met in 10 s" }
            shadowOf(Looper.getMainLooper()).idle()
            compose.waitForIdle()
            Thread.sleep(5)
        }
    }

    private fun shows(tag: String) = compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private val plan = "%PDF-1.4 Hallenplan Winter".encodeToByteArray()

    private fun pdf(hash: String) = MediaAttachment(ref(hash, "pdf"), MediaKind.FILE, "application/pdf", size = plan.size.toLong(), filename = "Hallenplan.pdf")

    private fun tapSave() {
        compose.onNodeWithTag("community_media_file").performClick()
        compose.onNodeWithTag("community_media_file_save").performClick()
    }

    @Test
    fun retry_staysWhenTheRetryFailsAgain() {
        val network = FakeMediaNetwork()
        // Not on the server: every try fails at once, as offline.
        val missing = MediaFixtures.sha256(MediaFixtures.wall)
        show(store(network), listOf(MediaAttachment(ref(missing, "png"), MediaKind.IMAGE, "image/png", width = 600, height = 450)))
        await { shows("community_media_action") }
        repeat(2) { round ->
            compose.onNodeWithTag("community_media_action").performClick()
            await { network.requests >= round + 2 }
            await { shows("community_media_action") }
        }
        assertEquals(3, network.requests)
    }

    @Test
    fun save_downloadsAndChecksFirst_thenTheDialog_thenWritesTheCheckedBytes() {
        val network = FakeMediaNetwork()
        val hash = network.add(plan)
        show(store(network), listOf(pdf(hash)))
        tapSave()
        val activity = shadowOf(compose.activity)
        var started: ShadowActivity.IntentForResult? = null
        await { started = activity.nextStartedActivityForResult; started != null }
        // The dialog opens only after the download was there and checked.
        assertEquals(1, network.requests)
        val intent = requireNotNull(started).intent
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
        assertEquals("Hallenplan.pdf", intent.getStringExtra(Intent.EXTRA_TITLE))
        val uri = Uri.parse("content://com.example.documents/document/7")
        val out = ByteArrayOutputStream()
        shadowOf(context.contentResolver).registerOutputStream(uri, out)
        activity.receiveResult(intent, Activity.RESULT_OK, Intent().setData(uri))
        await { ShadowToast.getTextOfLatestToast() != null }
        assertEquals(context.getString(R.string.community_media_saved), ShadowToast.getTextOfLatestToast())
        assertContentEquals(plan, out.toByteArray())
        // Written from the checked download, which is gone afterwards; nothing was fetched again.
        assertEquals(1, network.requests)
        assertTrue(downloads.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun save_aDamagedDownload_opensNoDialog() {
        val network = FakeMediaNetwork()
        val hash = network.add(plan)
        network.corrupt += hash
        val store = store(network)
        show(store, listOf(pdf(hash)))
        tapSave()
        await { ShadowToast.getTextOfLatestToast() != null }
        assertEquals(context.getString(R.string.community_media_corrupt), ShadowToast.getTextOfLatestToast())
        assertNull(shadowOf(compose.activity).nextStartedActivityForResult)
        assertNull(store.saving.value)
        assertTrue(downloads.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun save_cancelledInTheDialog_dropsTheDownload() {
        val network = FakeMediaNetwork()
        val hash = network.add(plan)
        val store = store(network)
        show(store, listOf(pdf(hash)))
        tapSave()
        val activity = shadowOf(compose.activity)
        var started: ShadowActivity.IntentForResult? = null
        await { started = activity.nextStartedActivityForResult; started != null }
        assertEquals(1, downloads.listFiles().orEmpty().size)
        activity.receiveResult(requireNotNull(started).intent, Activity.RESULT_CANCELED, null)
        compose.waitForIdle()
        assertTrue(downloads.listFiles().orEmpty().isEmpty())
        assertNull(store.takePendingSave())
    }

    @Test
    fun focus_isAskedForBeforePlaying_andItsLossPauses() {
        var lost = 0
        val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        val focus = MediaFocus(context, attributes, speech = true) { lost++ }
        val audio = shadowOf(context.getSystemService(AudioManager::class.java))
        assertTrue(focus.request())
        val asked = assertNotNull(audio.lastAudioFocusRequest)
        assertEquals(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT, asked.durationHint)
        asked.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        asked.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertEquals(2, lost)
        focus.abandon()
        assertNotNull(audio.lastAbandonedAudioFocusRequest)
        // During a call the phone keeps the sound: nothing starts.
        audio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        assertFalse(focus.request())
    }

    /** Runs the paused main looper (the download's return, the player's "prepared") until [condition] holds. */
    private fun onMainUntil(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "condition not met in 10 s" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }

    @Test
    fun voice_pausedWhileItLoads_staysPausedWhenReady_andTheNextTapPlaysIt() {
        val players = mutableListOf<ShadowMediaPlayer>()
        ShadowMediaPlayer.setMediaInfoProvider { ShadowMediaPlayer.MediaInfo(4_000, 0) }
        ShadowMediaPlayer.setCreateListener { _, shadow -> players += shadow }
        val network = FakeMediaNetwork().apply { gate = CompletableDeferred() }
        val note = MediaAttachment(ref(network.add("voice note".encodeToByteArray()), "mp4"), MediaKind.VOICE, "audio/mp4", durationSeconds = 4.0)
        val audio = CommunityAudio(store(network), context)
        val sound = shadowOf(context.getSystemService(AudioManager::class.java))
        try {
            audio.toggle(note, privateRoom = true)
            assertTrue(audio.state.value.loading)
            // The app goes to the background while the note still downloads.
            audio.pause()
            requireNotNull(network.gate).complete(Unit)
            onMainUntil { audio.state.value.prepared || audio.state.value.problem != null }
            assertNull(audio.state.value.problem)
            assertFalse(audio.state.value.playing)
            assertFalse(players.single().isReallyPlaying)
            assertNull(sound.lastAudioFocusRequest)
            // Back in the app, the next tap plays it.
            audio.toggle(note, privateRoom = true)
            assertTrue(audio.state.value.playing)
            assertTrue(players.single().isReallyPlaying)
            assertNotNull(sound.lastAudioFocusRequest)
        } finally {
            audio.stop()
            ShadowMediaPlayer.resetStaticState()
        }
    }

    @Test
    fun video_readyWhileTheAppIsInTheBackground_waitsForATap() {
        val players = mutableListOf<ShadowMediaPlayer>()
        // Preparing takes a minute, so the app goes to the background before the video is ready.
        ShadowMediaPlayer.setMediaInfoProvider { ShadowMediaPlayer.MediaInfo(10_000, 60_000) }
        ShadowMediaPlayer.setCreateListener { _, shadow -> players += shadow }
        val network = FakeMediaNetwork()
        val clip = MediaAttachment(ref(network.add("video clip".encodeToByteArray()), "mp4"), MediaKind.VIDEO, "video/mp4", durationSeconds = 10.0)
        val sound = shadowOf(context.getSystemService(AudioManager::class.java))
        try {
            show(store(network), listOf(clip))
            compose.onNodeWithTag("community_media_video").performClick()
            await { players.isNotEmpty() }
            compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(61))
            assertFalse(players.single().isReallyPlaying)
            assertNull(sound.lastAudioFocusRequest)
            // Back in the app, a tap plays it.
            compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            compose.onNodeWithTag("community_media_video_toggle").performClick()
            assertTrue(players.single().isReallyPlaying)
            assertNotNull(sound.lastAudioFocusRequest)
        } finally {
            ShadowMediaPlayer.resetStaticState()
        }
    }
}
