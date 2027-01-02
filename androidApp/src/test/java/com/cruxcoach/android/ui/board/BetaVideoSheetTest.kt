package com.cruxcoach.android.ui.board

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.inspector.WindowInspector
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import com.cruxcoach.android.R
import com.cruxcoach.android.data.DarkModeSetting
import com.cruxcoach.android.ui.theme.CruxCoachTheme
import com.cruxcoach.data.repository.ClimbBetaLink
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Beta videos are a list of links, without pictures.
 * With `CRUXCOACH_UI_REVIEW_DIR` set, every state is also saved as a picture.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "en-w360dp-h800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BetaVideoSheetTest {
    @get:Rule val compose = createComposeRule()
    private var dark by mutableStateOf(false)
    private val app get() = RuntimeEnvironment.getApplication()

    private val links = listOf(
        ClimbBetaLink("kilter", "climb", "https://www.instagram.com/reel/a/", "instagram", foreignUsername = "lena.climbs", angle = 40),
        ClimbBetaLink("kilter", "climb", "https://youtu.be/b", "youtube", foreignUsername = "bouldering_with_friends.muc", angle = 45),
        ClimbBetaLink("kilter", "climb", "https://videos.example.com/c", "unknown"),
    )

    @After fun resetFont() = RuntimeEnvironment.setFontScale(1f)

    private fun show() {
        compose.setContent {
            CruxCoachTheme(if (dark) DarkModeSetting.DARK else DarkModeSetting.LIGHT) {
                BetaVideoSheet(links, selectedAngle = 40, climbName = "Drop Flop", expanded = true, onToggle = {}, onOpenFailed = {})
            }
        }
        compose.waitForIdle()
    }

    private fun capture(name: String) {
        val directory = System.getenv("CRUXCOACH_UI_REVIEW_DIR") ?: return
        for (theme in listOf("light", "dark")) {
            dark = theme == "dark"
            compose.waitForIdle()
            compose.runOnIdle {
                val root = WindowInspector.getGlobalWindowViews().last()
                val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
                root.draw(Canvas(bitmap))
                File(directory).mkdirs()
                File(directory, "$name-$theme.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bitmap.recycle()
            }
        }
        dark = false
    }

    private fun assertWhole(text: String) {
        val node = compose.onNodeWithText(text, useUnmergedTree = true).assertIsDisplayed()
        val results = mutableListOf<TextLayoutResult>()
        node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
        // Not hasVisualOverflow: for a text narrower than its column that is always true, because
        // the result is laid out again at the width of the column.
        val layout = results.single()
        assertFalse("'$text' is cut in height", layout.didOverflowHeight)
        for (line in 0 until layout.lineCount) {
            assertFalse("'$text' ends in …", layout.isLineEllipsized(line))
            val right = layout.getLineRight(line)
            assertTrue("'$text' needs $right px, has ${layout.size.width}", right <= layout.size.width + 1)
        }
    }

    /** Scrolls to each row and checks name, provider and angle. */
    private fun assertEveryRowIsWhole() {
        val rows = listOf(
            listOf("lena.climbs", "Instagram", app.getString(R.string.beta_video_current_angle, 40)),
            listOf("bouldering_with_friends.muc", "YouTube", app.getString(R.string.beta_video_other_angle, 45)),
            listOf(app.getString(R.string.beta_video_number, 3), "videos.example.com"),
        )
        rows.forEachIndexed { index, texts ->
            compose.onNode(hasScrollToIndexAction()).performScrollToIndex(index)
            texts.forEach(::assertWhole)
            compose.onNodeWithContentDescription(app.getString(R.string.beta_video_open, index + 1), useUnmergedTree = true)
                .assertIsDisplayed()
        }
    }

    @Test fun `each link is a low row with name, provider and angle`() {
        show()
        assertEveryRowIsWhole()
        for (index in links.indices) {
            val height = compose.onNodeWithTag("beta_video_$index").getUnclippedBoundsInRoot().height
            assertTrue("row $index is $height high", height in 48.dp..88.dp)
        }
        capture("beta-videos-en-360")
    }

    @Test fun `a tap opens the link`() {
        show()
        compose.onNodeWithTag("beta_video_1").performClick()
        compose.waitForIdle()
        val opened: Intent = shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, opened.action)
        assertEquals("https://youtu.be/b", opened.dataString)
    }

    @Test @Config(qualifiers = "de-w320dp-h640dp-xhdpi")
    fun `large text is not cut on a narrow phone`() {
        RuntimeEnvironment.setFontScale(2f)
        show()
        capture("beta-videos-de-320-large")
        assertEveryRowIsWhole()
    }
}
