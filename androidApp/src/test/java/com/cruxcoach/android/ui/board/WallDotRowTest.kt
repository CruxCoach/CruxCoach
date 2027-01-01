package com.cruxcoach.android.ui.board

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.width
import com.cruxcoach.android.ui.theme.CruxCoachTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The row with what is lit and the plus, above the climb page's three buttons. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "de-w411dp-h891dp-xhdpi")
class WallDotRowTest {

    @get:Rule val compose = createComposeRule()

    private val colors = listOf(0xFF00FFFF.toInt(), 0xFFFF00FF.toInt(), 0xFFFFFF00.toInt(), 0xFF00FF00.toInt())
    private var opened = 0
    private var toggled = 0
    private var row by mutableStateOf<WallRow?>(null)

    private fun row(lit: Int, plus: Boolean, armed: Boolean = false) = WallRow(
        dots = List(lit) {
            QuantumWallDot(
                color = colors[it], own = true, slot = it, name = "Climb $it", climbUuid = "climb-$it",
                remainingSeconds = null, onPage = it == 0, lampTarget = false, blocking = false,
            )
        },
        onOpen = { opened++ },
        plus = if (plus) WallPlus(armed, colors[lit]) { toggled++ } else null,
    )

    private fun show() = compose.setContent {
        CruxCoachTheme {
            Column(Modifier.fillMaxWidth().testTag("dock")) {
                row?.let { WallDotRow(it, plusEnabled = true) }
                BoardDetailActionDock(
                    loggingEnabled = true,
                    counts = ClimbLogCounts(triesAtAngle = 0, topsAtAngle = 0, tries = 11, tops = 1),
                    lamp = BoardDetailLampMode.LIGHT,
                    lightEnabled = true,
                    lightInProgress = false,
                    onAttempt = {},
                    onLight = {},
                    onConnectBoard = {},
                    onSend = {},
                    quantum = QuantumDockLamp(QuantumLampPlan.Off(0, colors[0]), onStopWaiting = {}),
                )
            }
        }
    }

    private fun bounds(tag: String): DpRect = compose.onNodeWithTag(tag).getUnclippedBoundsInRoot()
    private val DpRect.middle: Float get() = (left.value + right.value) / 2

    @Test fun `the three buttons keep their places and widths, whatever is lit`() {
        show()
        val tags = listOf("boarddetail_quick_attempt", "boarddetail_turn_off_climb_button", "boarddetail_quick_send")
        fun widths() = tags.map { bounds(it).run { left to right } }
        val alone = widths()
        listOf(row(1, plus = true), row(1, plus = true, armed = true), row(2, plus = true), row(4, plus = false)).forEach { next ->
            row = next
            compose.waitForIdle()
            assertEquals(alone, widths())
        }
        assertEquals("the lamp is in the middle", bounds("dock").middle, bounds(tags[1]).middle, 0.5f)
        assertEquals(bounds(tags[0]).width.value, bounds(tags[2]).width.value, 0.5f)
    }

    @Test fun `dots and plus stand in the middle above the lamp`() {
        show()
        for (lit in 1..3) {
            row = row(lit, plus = true)
            compose.waitForIdle()
            val middle = (bounds("board_wall_dots").left.value + bounds("boarddetail_new_colour_toggle").right.value) / 2
            assertEquals("$lit lit", bounds("dock").middle, middle, 0.5f)
        }
        row = row(4, plus = false)
        compose.waitForIdle()
        assertEquals("full", bounds("dock").middle, bounds("board_wall_dots").middle, 0.5f)
    }

    @Test fun `the plus and the dots are two tap targets`() {
        row = row(2, plus = true)
        show()
        compose.onNodeWithTag("boarddetail_new_colour_toggle").performClick()
        assertEquals(1 to 0, toggled to opened)
        compose.onNodeWithTag("board_wall_dots").performClick()
        assertEquals(1 to 1, toggled to opened)
    }

    @Test
    @Config(qualifiers = "de-w320dp-h640dp-xhdpi")
    fun `four routes fit a narrow phone`() {
        row = row(4, plus = false)
        show()
        val dots = bounds("board_wall_dots")
        assertTrue("$dots", dots.left.value >= 0f && dots.right <= bounds("dock").right)
    }
}
