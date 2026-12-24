package com.cruxcoach.android.ui.spraywall

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.theme.GradeHard
import com.cruxcoach.domain.board.IntensityZoneEngine
import com.cruxcoach.domain.spraywall.SprayHoldEditorState
import com.cruxcoach.domain.spraywall.SpraySuggestion
import com.cruxcoach.domain.spraywall.SprayVersionKind
import com.cruxcoach.domain.spraywall.SprayWall
import com.cruxcoach.domain.spraywall.SprayWallVersion
import com.cruxcoach.domain.spraywall.SprayWallVisibility
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "de-w360dp-h800dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SprayScreenLooksTest {
    @get:Rule val compose = createComposeRule()

    private val wall = SprayWall(
        id = "wall-1", name = "Garage", angle = 40, visibility = SprayWallVisibility.PRIVATE, gym = null, ownerPubkey = null,
        current = SprayWallVersion("wall-1", 1, SprayVersionKind.CREATED, null, "photo.jpg", 3000, 2000, null, null, 0, 0L),
        publishedVersion = null, createdAt = 0L, updatedAt = 0L,
    )

    /** With suggestions the panel took over half the screen: the photo, where the holds are, was a strip. */
    @Test
    fun `with suggestions the photo keeps at least half the screen, and its title is whole`() {
        val suggestions = List(123) { SpraySuggestion(0.1f + it * 0.005f, 0.5f, 0.02f, 0.9f) }
        val viewModel = mockk<SprayHoldEditorViewModel>(relaxed = true)
        every { viewModel.messages } returns MutableSharedFlow()
        every { viewModel.state } returns MutableStateFlow(
            SprayHoldEditorUiState(loading = false, wall = wall, editor = SprayHoldEditorState(holds = emptyList(), suggestions = suggestions), detected = true),
        )
        compose.setContent { MaterialTheme { SprayHoldEditorScreen({}, {}, viewModel = viewModel) } }

        val photo = compose.onNodeWithTag("spray_holds_photo").getUnclippedBoundsInRoot().height
        assertTrue("the photo is $photo high", photo >= 400.dp)
        compose.onNodeWithTag("spray_suggestions_accept").assertIsDisplayed()
        compose.onNodeWithTag("spray_model_download").assertIsDisplayed()
        compose.onNodeWithText(RuntimeEnvironment.getApplication().getString(R.string.spray_detect_suggestions, 123)).assertIsDisplayed()
        compose.onNodeWithText("Griffe").assertIsDisplayed()
    }

    /** Orange here and red in the board browser for the same climber. */
    @Test
    fun `a 6c has the colour it has in the board browser`() {
        assertEquals(GradeHard, sprayGradeColor(20, IntensityZoneEngine.computeFallbackZones(null)))
    }
}
