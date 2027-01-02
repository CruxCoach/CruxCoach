package com.cruxcoach.android.ui.common

import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.createComposeRule
import com.cruxcoach.android.data.BleShareUiState
import com.cruxcoach.android.data.OnBoardClimbEntry
import com.cruxcoach.android.data.OnBoardSource
import com.cruxcoach.android.ui.theme.CruxCoachTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The bar about the board stands on most pages, often for hours. Its icon pulsed all the time, also with nothing to
 * tell, and kept the phone busy at rest (device check of 0.2.6). It may move for a moment when somebody else's climb is
 * new, and must not wait for another frame after that.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "en-w360dp-h800dp-xhdpi")
class BleStatusChipRestTest {
    /** Those of other tests in the same process; taken before the rule starts its own. */
    private val others = Recomposer.runningRecomposers.value

    @get:Rule val compose = createComposeRule()

    private var onBoard by mutableStateOf<OnBoardClimbEntry?>(null)
    private var nextPage by mutableStateOf(false)

    private fun climb(source: OnBoardSource) = OnBoardClimbEntry(UUID.randomUUID().toString(), 40, "Slab", "6b", source)

    @Composable
    private fun Chip() = BleStatusChip(BleShareUiState(onBoardClimb = onBoard, boardOccupiedCount = 1), onBoard, {}, null)

    private fun show(first: OnBoardClimbEntry?) {
        onBoard = first
        // Compose stops endless animations in tests while the clock runs by itself, and would hide what is tested here.
        compose.mainClock.autoAdvance = false
        // Two places in the code: the second page starts with a chip of its own.
        compose.setContent { CruxCoachTheme { if (nextPage) Chip() else Chip() } }
        after(100)
    }

    private fun after(ms: Long) {
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(ms)
    }

    /** Whether anything on the screen waits for the next frame. */
    private fun moves(): Boolean {
        val own = Recomposer.runningRecomposers.value - others
        assertTrue(own.isNotEmpty())
        return own.any { it.hasPendingWork }
    }

    @Test
    fun `without a climb of somebody else nothing moves`() {
        show(null)
        assertFalse(moves(), "a taken board")
        for (source in OnBoardSource.entries - OnBoardSource.REMOTE_ACTIVE) {
            onBoard = climb(source)
            after(100)
            assertFalse(moves(), source.name)
        }
    }

    @Test
    fun `a new climb of somebody else blinks for a moment and then stands still`() {
        show(climb(OnBoardSource.REMOTE_ACTIVE))
        assertTrue(moves())
        after(4_000)
        assertFalse(moves())

        // A name that arrives later is no new climb.
        onBoard = onBoard!!.copy(name = "Slab direct", rssi = -60)
        after(100)
        assertFalse(moves())

        onBoard = climb(OnBoardSource.REMOTE_ACTIVE)
        after(100)
        assertTrue(moves())
        after(4_000)
        assertFalse(moves())
    }

    @Test
    fun `the same climb does not blink again on the next page`() {
        show(climb(OnBoardSource.REMOTE_ACTIVE))
        after(4_000)
        nextPage = true
        after(100)
        assertFalse(moves())
    }
}
