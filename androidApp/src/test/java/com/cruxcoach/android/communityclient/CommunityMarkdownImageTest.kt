package com.cruxcoach.android.communityclient

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.test.core.app.ApplicationProvider
import coil.Coil
import coil.ImageLoader
import coil.intercept.Interceptor
import coil.request.ErrorResult
import coil.request.ImageResult
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import com.halilibo.richtext.markdown.Markdown
import com.halilibo.richtext.ui.material3.RichText
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A message with an image from a foreign host renders no image, so nothing is fetched: the
 * renderer draws a remote image (and asks for it) only for an image node, which shows up as a
 * node with the image's title, and asks the app's image loader for it. The same text through the
 * plain renderer does show the image, so the check can see one. The image loader here answers
 * every request with an error and records it: nothing goes to the network in either case.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "en")
class CommunityMarkdownImageTest {
    @get:Rule
    val compose = createComposeRule()

    private val requests = java.util.concurrent.CopyOnWriteArrayList<Any>()

    @Before
    fun recordingLoader() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        Coil.setImageLoader(
            ImageLoader.Builder(context).components {
                add(object : Interceptor {
                    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
                        requests += chain.request.data
                        return ErrorResult(null, chain.request, IllegalStateException("no network in tests"))
                    }
                })
            }.build(),
        )
    }

    @After
    fun resetLoader() = Coil.reset()

    private val text = "Look: ![pixel](https://tracker.example/p.png \"tracker-image\") end-of-message"

    @Test
    fun communityMarkdown_rendersTheImageAsALink() {
        compose.setContent { Column { RichText { CommunityMarkdown(text) } } }
        // The library parses in the background: wait for the words first.
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("end-of-message", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        val images = compose.onAllNodes(imageNode).fetchSemanticsNodes()
        check(images.isEmpty()) { "an image node was rendered: ${images.size}" }
        val link = compose.onAllNodes(hasText("pixel", substring = true)).fetchSemanticsNodes()
        check(link.isNotEmpty()) { "the image's words should stay as a link" }
        compose.waitForIdle()
        check(requests.isEmpty()) { "image requests: $requests" }
    }

    @Test
    fun plainMarkdown_wouldRenderIt_soTheCheckSeesImages() {
        compose.setContent { Column { RichText { Markdown(text) } } }
        compose.waitUntil(10_000) { compose.onAllNodes(imageNode).fetchSemanticsNodes().isNotEmpty() }
    }

    /** The renderer names a remote image by its title (or, in other versions, its words). */
    private val imageNode = hasContentDescription("tracker-image") or hasContentDescription("pixel")
}
