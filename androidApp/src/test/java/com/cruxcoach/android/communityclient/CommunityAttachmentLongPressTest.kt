package com.cruxcoach.android.communityclient

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import com.cruxcoach.android.data.DarkModeSetting
import com.cruxcoach.android.ui.theme.CruxCoachTheme
import com.cruxcoach.communityclient.CommunityEndpoint
import com.cruxcoach.communityclient.CommunityMessage
import com.cruxcoach.communityclient.MediaAttachment
import com.cruxcoach.communityclient.MediaReadTokens
import com.cruxcoach.communityclient.UnixClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals

/**
 * A long press on an attachment opens the message's menu, as on its text: a message that is only
 * a picture has nothing else to press for reply, report or delete. A tap still opens the attachment.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "en-w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CommunityAttachmentLongPressTest {
    @get:Rule(order = 0) val temp = TemporaryFolder()
    @get:Rule(order = 1) val compose = createComposeRule()

    private val events = mutableListOf<String>()

    private object Silent : AudioControl {
        override val state = MutableStateFlow(AudioState())
        override fun toggle(attachment: MediaAttachment, privateRoom: Boolean) = Unit
        override fun pause() = Unit
        override fun stop() = Unit
    }

    private fun env(): MediaEnv {
        val endpoint = CommunityEndpoint("community.cruxcoach.org")
        val tokens = MediaReadTokens(endpoint.host, JvmTestSigner(), UnixClock { 1_000 }) { false }
        val store = CommunityMediaStore(
            ApplicationProvider.getApplicationContext(), endpoint, tokens, FakeMediaNetwork(), MediaDiskCache(temp.root), CoroutineScope(Job()),
            allowHardware = false,
        )
        return MediaEnv(store, privateRoom = false, Silent, openImages = { _, n -> events += "image $n" }, playVideo = { events += "video" }, save = {})
    }

    /** A message of nothing but attachments, each an `imeta` tag of [type] and extension [ext]. */
    private fun show(type: String, ext: String, count: Int = 1, vararg more: String) {
        val urls = (1..count).map { "https://community.cruxcoach.org/media/${it.toString().padStart(64, 'a')}.$ext" }
        val message = CommunityMessage(
            "1".padStart(64, '0'), "room", "d3".repeat(32), 1_000, 9, urls.joinToString("\n") { "![image]($it)" }, thread = null, isBroadcast = false,
            mentions = emptyList(), carriedTags = urls.map { listOf("imeta", "url $it", "m $type") + more },
        )
        val env = env()
        compose.setContent {
            CruxCoachTheme(DarkModeSetting.LIGHT) {
                CompositionLocalProvider(LocalCommunityMedia provides env) {
                    MessageRow(message, RoomPeople(), me = "b0".repeat(32), thread = null, onOpenThread = { events += "thread" }, onMenu = { events += "menu" })
                }
            }
        }
        compose.waitForIdle()
    }

    private val picture = hasContentDescription("Beta", substring = true) and hasClickAction()

    @Test
    fun aPicture() {
        show("image/png", "png", 1, "dim 600x450", "alt Beta")
        compose.onNode(picture).performTouchInput { longClick() }
        assertEquals(listOf("menu"), events)
        compose.onNode(picture).performClick()
        assertEquals(listOf("menu", "image 0"), events)
    }

    @Test
    fun onePictureOfSeveral() {
        show("image/png", "png", 3, "dim 600x450", "alt Beta")
        compose.onAllNodes(picture)[1].performTouchInput { longClick() }
        assertEquals(listOf("menu"), events)
        compose.onAllNodes(picture)[1].performClick()
        assertEquals(listOf("menu", "image 1"), events)
    }

    @Test
    fun aVideo() {
        show("video/mp4", "mp4", 1, "dim 1280x720", "duration 42.3")
        compose.onNode(hasTestTag("community_media_video")).performTouchInput { longClick() }
        assertEquals(listOf("menu"), events)
        compose.onNode(hasTestTag("community_media_video")).performClick()
        assertEquals(listOf("menu", "video"), events)
    }

    @Test
    fun aFile() {
        show("application/pdf", "pdf", 1, "filename Hallenplan.pdf", "size 1240000")
        compose.onNode(hasTestTag("community_media_file")).performTouchInput { longClick() }
        assertEquals(listOf("menu"), events)
        compose.onNode(hasTestTag("community_media_file_save")).assertDoesNotExist()
        compose.onNode(hasTestTag("community_media_file")).performClick()
        compose.onNode(hasTestTag("community_media_file_save")).assertExists()
        assertEquals(listOf("menu"), events)
    }
}
