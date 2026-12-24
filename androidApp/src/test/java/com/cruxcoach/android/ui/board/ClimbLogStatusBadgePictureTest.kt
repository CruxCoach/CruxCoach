package com.cruxcoach.android.ui.board

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.cruxcoach.android.ui.theme.CruxCoachTheme
import com.cruxcoach.android.ui.theme.DarkModeSetting
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.abs

/** Sent and tried at another angle as they are drawn (#120): both outlined, told apart by colour and without it. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "de-w411dp-h800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ClimbLogStatusBadgePictureTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun `light`() = check(DarkModeSetting.LIGHT, fontScale = 1f)
    @Test fun `dark`() = check(DarkModeSetting.DARK, fontScale = 1f)
    @Test fun `light with a large font`() = check(DarkModeSetting.LIGHT, fontScale = 2f)

    private fun check(mode: DarkModeSetting, fontScale: Float) {
        val angles = listOf(30, 45)
        compose.setContent {
            CruxCoachTheme(mode) {
                CompositionLocalProvider(LocalDensity provides Density(2f, fontScale)) {
                    Surface {
                        Column(Modifier.padding(16.dp)) {
                            ClimbLogStatusBadge(ClimbLogStatus.Sent, Modifier.padding(4.dp))
                            ClimbLogStatusBadge(ClimbLogStatus.Attempted, Modifier.padding(4.dp))
                            Column(Modifier.testTag("sent")) {
                                ClimbLogStatusBadge(ClimbLogStatus.SentElsewhere(angles, angles))
                            }
                            Column(Modifier.padding(top = 8.dp).testTag("tried")) {
                                ClimbLogStatusBadge(ClimbLogStatus.TriedElsewhere(angles, angles))
                            }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        val sentAt = compose.onNodeWithTag("sent").fetchSemanticsNode().boundsInRoot
        val triedAt = compose.onNodeWithTag("tried").fetchSemanticsNode().boundsInRoot
        val picture = compose.runOnUiThread {
            val view = compose.activity.findViewById<android.view.View>(android.R.id.content)
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(android.graphics.Canvas(it)) }
        }
        File("build/reports/badges").apply { mkdirs() }.resolve("log-status-${mode.name.lowercase()}-$fontScale.png")
            .outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }

        assertTrue("the dot is orange", picture.orangePixels(triedAt) > 40)
        assertTrue("the check is not", picture.orangePixels(sentAt) == 0)
        // Without colour: the dot fills the middle of the icon, the check leaves a ring with paper in it.
        val sentInk = picture.inkOfIcon(sentAt)
        val triedInk = picture.inkOfIcon(triedAt)
        assertTrue("dot $triedInk, check $sentInk", triedInk > sentInk + 0.25)
    }

    private fun Bitmap.orangePixels(at: Rect): Int = pixels(at).count { p ->
        Color.red(p) > 150 && Color.red(p) - Color.blue(p) > 110 && Color.red(p) - Color.green(p) > 70
    }

    /** The share of the icon's middle that is drawn on, by brightness alone. */
    private fun Bitmap.inkOfIcon(at: Rect): Double {
        val size = 13 * 2f
        val left = at.left + 5 * 2f
        val top = (at.top + at.bottom - size) / 2
        val middle = Rect(left + size * 0.25f, top + size * 0.25f, left + size * 0.7f, top + size * 0.75f)
        val paper = grey(getPixel((at.left + 4).toInt(), ((at.top + at.bottom) / 2).toInt()))
        val points = pixels(middle)
        return points.count { abs(grey(it) - paper) > 40 }.toDouble() / points.size
    }

    private fun Bitmap.pixels(at: Rect): List<Int> =
        (at.top.toInt() until at.bottom.toInt()).flatMap { y -> (at.left.toInt() until at.right.toInt()).map { x -> getPixel(x, y) } }

    private fun grey(p: Int): Int = (Color.red(p) * 299 + Color.green(p) * 587 + Color.blue(p) * 114) / 1000
}
