package com.cruxcoach.android.ui.board

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import com.cruxcoach.android.data.BoardSizeCheckPoint
import com.cruxcoach.android.data.DarkModeSetting
import com.cruxcoach.android.ui.theme.CruxCoachTheme
import com.cruxcoach.data.repository.BoardSize
import com.cruxcoach.domain.board.BoardBrand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The size check on a 1080x1920 phone with a button navigation bar: the board picture gives way until every
 * button is on the screen. Real text heights need native graphics.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "de-w411dp-h731dp-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BoardSizeCheckFitTest {
    @get:Rule val compose = createComposeRule()

    private val s10 = BoardSize(10, 1, "12 x 12 with kickboard", 0, 144, 0, 156, null)
    private val points = listOf(BoardSizeCheckPoint(1, 4, 4, 33), BoardSizeCheckPoint(2, 136, 152, 476))
    private val lit = BoardSizeCheckState(
        brand = BoardBrand.KILTER, currentSizeId = 10, sizes = listOf(s10),
        plans = mapOf(10 to BoardSizeCheckSizePlan(s10, 1, points, emptySet())),
        size = s10, layoutId = 1, points = points, step = BoardSizeCheckStep.ASK, lit = true,
    )

    private data class Shown(val state: BoardSizeCheckState, val connected: Boolean = true, val otherBoard: Boolean = false)

    private var shown by mutableStateOf(Shown(lit))

    /** The sheet's content in [height]: what is left between the drag handle and the navigation bar. */
    private fun show(height: Dp) = compose.setContent {
        CruxCoachTheme(DarkModeSetting.DARK) {
            Box(Modifier.fillMaxWidth().height(height).testTag("sheet")) {
                BoardSizeCheckContent(
                    state = shown.state, brand = BoardBrand.KILTER, connected = shown.connected,
                    ready = shown.connected && !shown.otherBoard, otherBoardConnected = shown.otherBoard,
                    applyOnConfirm = true,
                    onConnect = {}, onLight = {}, onYes = {}, onNo = {}, onTest = {}, onClose = {},
                )
            }
        }
    }

    /** Where it is laid out, also outside the visible part: clipped bounds would hide a cut. */
    private fun bounds(tag: String): Rect {
        val node = compose.onNodeWithTag(tag).fetchSemanticsNode()
        return Rect(node.positionInRoot, node.size.toSize())
    }

    private fun assertWhole(vararg tags: String) {
        val sheet = bounds("sheet")
        tags.forEach { tag ->
            val at = bounds(tag)
            assertTrue("$tag $at in $sheet, shown: $shown", at.height > 0 && at.top >= sheet.top - 1f && at.bottom <= sheet.bottom + 1f)
        }
    }

    private fun dp(px: Float) = px / compose.density.density

    @Test fun `every button is on the screen without scrolling`() {
        show(SHEET_ON_1080X1920)
        assertWhole("board_size_check_image", "board_size_check_yes", "board_size_check_no", "board_size_check_relight", "board_size_check_close")
        // It gives way only as far as it has to.
        assertTrue("${bounds("board_size_check_image")}", dp(bounds("board_size_check_image").height) >= 220f)
        val picture = bounds("board_size_check_image")
        compose.runOnIdle { shown = Shown(lit.copy(busy = true)) }
        assertEquals("lighting them again leaves the picture where it is", picture, bounds("board_size_check_image"))
    }

    @Test fun `before the holds are lit every button is on the screen too`() {
        show(SHEET_ON_1080X1920)
        val dark = lit.copy(lit = false)
        listOf(
            Shown(dark) to "board_size_check_relight",
            Shown(dark.copy(replaced = true)) to "board_size_check_relight",
            Shown(dark.copy(sendFailed = true)) to "board_size_check_relight",
            Shown(dark.copy(away = true), connected = false) to "board_size_check_relight",
            Shown(dark, connected = false) to "board_size_check_connect",
            Shown(dark, otherBoard = true) to "board_size_check_connect",
        ).forEach { (next, button) ->
            compose.runOnIdle { shown = next }
            assertWhole(button, "board_size_check_close")
        }
    }

    @Test
    @Config(qualifiers = "de-w320dp-h640dp-xhdpi")
    fun `a small phone shows every button too`() {
        show(SHEET_ON_320X640)
        assertWhole("board_size_check_yes", "board_size_check_no", "board_size_check_relight", "board_size_check_close")
    }

    @Test fun `at the largest font the picture stays readable and the sheet scrolls to its last button`() {
        RuntimeEnvironment.setFontScale(2f)
        show(SHEET_ON_1080X1920)
        assertTrue("${bounds("board_size_check_image")}", dp(bounds("board_size_check_image").height) >= 300f)
        listOf("board_size_check_yes", "board_size_check_no", "board_size_check_relight", "board_size_check_close").forEach {
            compose.onNodeWithTag(it).performScrollTo()
            assertWhole(it)
        }
    }

    @Test
    @Config(qualifiers = "de-w411dp-h891dp-420dpi")
    fun `with enough room the picture is as large as before`() {
        show(767.dp)
        val picture = bounds("board_size_check_image")
        assertEquals(picture.width * 156f / 144f, picture.height, 2f)
        assertWhole("board_size_check_close")
    }

    private companion object {
        /** 731 dp less the status bar (28), the drag handle (48) and the navigation bar (48). */
        val SHEET_ON_1080X1920 = 607.dp
        val SHEET_ON_320X640 = 516.dp
    }
}
