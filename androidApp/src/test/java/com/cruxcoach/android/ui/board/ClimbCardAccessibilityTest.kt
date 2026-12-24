package com.cruxcoach.android.ui.board

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.cruxcoach.android.R
import com.cruxcoach.data.repository.ClimbWithStats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "de-w320dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ClimbCardAccessibilityTest {
    @get:Rule val compose = createComposeRule()

    @Test fun `large catalogue count stays clear of moves and queue action stays independent`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val climb = ClimbWithStats(
            uuid = "fixture", layoutId = 1, setterUsername = "A setter",
            name = "Moon girl", frames = "", framesCount = 1,
            difficultyAverage = 15.0, qualityAverage = 5.0,
            ascensionistCount = 56569, storedMoveCount = 8,
        )
        var opened = 0
        var queued = 0
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalDensity provides Density(1f, 1.5f)) {
                    Box(Modifier.width(288.dp)) {
                        ClimbCard(climb, onClimbClick = { opened++ }, onAddToBoardPlaylist = { queued++ })
                    }
                }
            }
        }
        val moves = compose.onNodeWithText(app.getString(R.string.board_climb_moves, 8), useUnmergedTree = true)
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val sends = compose.onNodeWithText(app.resources.getQuantityString(R.plurals.board_climb_sends_count, 56569, 56569), useUnmergedTree = true)
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val card = compose.onNodeWithTag("board_climb_card").fetchSemanticsNode().boundsInRoot
        assertTrue("Moves and catalogue sends must not overlap", !moves.overlaps(sends))
        assertTrue("The complete catalogue count must stay within the card", sends.left >= card.left && sends.right <= card.right)
        compose.onNodeWithTag("board_climb_add_to_playlist").performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, queued); assertEquals(0, opened) }
        compose.onNodeWithText(climb.name, useUnmergedTree = true).performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, opened) }
    }

    @Test fun `own log badge sits under the setter line at phone width`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        // The most climbed Kilter problem: a six-digit total next to setter and moves.
        val climb = ClimbWithStats(
            uuid = "fixture", layoutId = 1, setterUsername = "will_avelar",
            name = "Floats Your Boat", frames = "", framesCount = 1,
            difficultyAverage = 15.0, qualityAverage = 3.1,
            ascensionistCount = 106819, storedMoveCount = 7,
        )
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                    Box(Modifier.width(411.dp)) {
                        ClimbCard(climb, onClimbClick = {}, logStatus = ClimbLogStatus.Sent)
                    }
                }
            }
        }
        val badge = compose.onNodeWithContentDescription(
            app.getString(R.string.cd_climb_log_status_sent), useUnmergedTree = true,
        ).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val moves = compose.onNodeWithText(app.getString(R.string.board_climb_moves, 7), useUnmergedTree = true)
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val sends = compose.onNodeWithText(
            app.resources.getQuantityString(R.plurals.board_climb_sends_count, 106819, 106819),
            useUnmergedTree = true,
        ).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        // Leading the setter line, the badge took its width from setter and moves.
        assertTrue("The badge has its own line under setter and moves", badge.top >= moves.bottom)
        assertTrue("The badge starts where the setter line starts", badge.left < moves.left)
        assertTrue("Moves and catalogue sends must not overlap", !moves.overlaps(sends))
    }

    @Test fun `own log badge is read out in words and stays inside a narrow card with a large font`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val climb = ClimbWithStats(
            uuid = "fixture", layoutId = 1, setterUsername = "A setter",
            name = "Moon girl", frames = "", framesCount = 1,
            difficultyAverage = 15.0, qualityAverage = 5.0,
            ascensionistCount = 56569, storedMoveCount = 8,
        )
        // #120: sent only at other angles, more of them than the row shows.
        val status = ClimbLogStatus.SentElsewhere(angles = listOf(20, 35, 45), shown = listOf(35, 45))
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalDensity provides Density(1f, 1.5f)) {
                    Box(Modifier.width(288.dp)) {
                        ClimbCard(climb, onClimbClick = {}, logStatus = status)
                    }
                }
            }
        }
        val description = app.getString(R.string.cd_climb_log_status_sent_elsewhere, "20°, 35°, 45°")
        val badge = compose.onNodeWithContentDescription(description, useUnmergedTree = true)
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val card = compose.onNodeWithTag("board_climb_card").fetchSemanticsNode().boundsInRoot
        assertTrue("The badge must stay within the card", badge.left >= card.left && badge.right <= card.right)
    }

    @Test fun `a climb tried only at other angles reads so and stays inside a narrow card with a large font`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val climb = ClimbWithStats(
            uuid = "fixture", layoutId = 1, setterUsername = "A setter",
            name = "Moon girl", frames = "", framesCount = 1,
            difficultyAverage = 15.0, qualityAverage = 5.0,
            ascensionistCount = 56569, storedMoveCount = 8,
        )
        val status = ClimbLogStatus.TriedElsewhere(angles = listOf(20, 35, 45), shown = listOf(35, 45))
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
                    Box(Modifier.width(288.dp)) {
                        ClimbCard(climb, onClimbClick = {}, logStatus = status)
                    }
                }
            }
        }
        val badge = compose.onNodeWithContentDescription(
            "Versucht bei 20°, 35°, 45°, bei diesem Winkel noch nichts geloggt", useUnmergedTree = true,
        ).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val card = compose.onNodeWithTag("board_climb_card").fetchSemanticsNode().boundsInRoot
        assertTrue("The badge must stay within the card", badge.left >= card.left && badge.right <= card.right)
    }
}
