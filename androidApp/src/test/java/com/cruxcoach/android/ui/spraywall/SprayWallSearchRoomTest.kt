package com.cruxcoach.android.ui.spraywall

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import com.cruxcoach.android.ui.common.announceKeyboard
import com.cruxcoach.android.ui.common.effectsOnTestThread
import com.cruxcoach.android.ui.common.windowView
import com.cruxcoach.domain.spraywall.SprayClimb
import com.cruxcoach.domain.spraywall.SprayClimbFilter
import com.cruxcoach.domain.spraywall.SprayHold
import com.cruxcoach.domain.spraywall.SprayHoldRole
import com.cruxcoach.domain.spraywall.SprayVersionKind
import com.cruxcoach.domain.spraywall.SprayWall
import com.cruxcoach.domain.spraywall.SprayWallVersion
import com.cruxcoach.domain.spraywall.SprayWallVisibility
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Searching the climbs of a spray wall on a 1080x1920 phone with the keyboard open. The search stands below the wall's
 * photo, so the keyboard covered every climb it found, at every font size.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w360dp-h640dp-xxhdpi")
class SprayWallSearchRoomTest {
    @get:Rule val compose = createComposeRule(effectsOnTestThread())

    private val wall = SprayWall(
        id = "wall-1", name = "Garage", angle = 40, visibility = SprayWallVisibility.PRIVATE, gym = null, ownerPubkey = null,
        current = SprayWallVersion("wall-1", 1, SprayVersionKind.CREATED, null, "photo.jpg", 3000, 2000, null, null, 1, 0L),
        publishedVersion = null, createdAt = 0L, updatedAt = 0L,
    )
    private val climbs = (List(12) { "Climb $it" } + "Needle").mapIndexed { i, name ->
        SprayClimb("c$i", wall.id, 1, name, "", 18, mapOf(1L to SprayHoldRole.START), createdAt = i.toLong(), updatedAt = i.toLong())
    }
    private val state = MutableStateFlow(
        SprayWallUiState(loading = false, wall = wall, versions = listOf(wall.current), climbs = climbs,
            holds = listOf(SprayHold(wall.id, 1, 1L, 0.5f, 0.5f, 0.02f))),
    )
    private val viewModel = mockk<SprayWallViewModel>(relaxed = true).also { vm ->
        every { vm.state } returns state
        every { vm.setQuery(any()) } answers { state.update { it.copy(query = firstArg()) } }
    }

    private fun keyboard(open: Boolean) {
        compose.waitForIdle()
        announceKeyboard(compose.onNodeWithTag("spray_search").windowView(), open, KEYBOARD)
        compose.waitForIdle()
    }

    /** Taps the search, which brings the keyboard, and types the name of one climb. */
    private fun search(font: Float = 1f) {
        // The app's navigation keeps every page above the keyboard.
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, font)) {
                MaterialTheme {
                    Box(Modifier.fillMaxSize().imePadding()) { SprayWallScreen({}, {}, {}, {}, {}, {}, {}, viewModel = viewModel) }
                }
            }
        }
        compose.onNodeWithTag("spray_search").performSemanticsAction(SemanticsActions.RequestFocus)
        keyboard(open = true)
        compose.onNodeWithTag("spray_search").performTextReplacement("Needle")
        compose.waitForIdle()
    }

    /** Climbs that lie whole between the search field and the keyboard. */
    private fun climbsInSight(): Int {
        val top = compose.onNodeWithTag("spray_search").fetchSemanticsNode().let { it.positionInRoot.y + it.size.height }
        return compose.onAllNodes(hasTestTag("spray_climb_row")).fetchSemanticsNodes().count { node ->
            node.positionInRoot.y >= top && node.positionInRoot.y + node.size.height <= SCREEN - KEYBOARD
        }
    }

    @Test
    fun `the climb a search finds shows above the keyboard`() {
        search()
        assertEquals(1, climbsInSight())
        // Sorting is one more line the phone has room for.
        compose.onNodeWithTag("spray_sort").assertExists()
    }

    @Test
    fun `at the largest font the sorting makes room too, a set filter does not`() {
        search(font = 2f)
        assertEquals(1, climbsInSight())
        compose.onNodeWithTag("spray_sort").assertDoesNotExist()

        state.update { it.copy(filter = SprayClimbFilter.INTACT) }
        compose.waitForIdle()
        compose.onNodeWithTag("spray_sort").assertExists()

        state.update { it.copy(filter = SprayClimbFilter.ALL) }
        keyboard(open = false)
        compose.onNodeWithTag("spray_sort").assertExists()
    }

    private companion object {
        const val SCREEN = 1920
        /** Its height on the phone of the device check, in pixels. */
        const val KEYBOARD = 898
    }
}
