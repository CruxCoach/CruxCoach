package com.cruxcoach.android.ui.spraywall

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.map.MapVenue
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
import io.mockk.verify
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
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

    private val suggestions = List(123) { SpraySuggestion(0.1f + it * 0.005f, 0.5f, 0.02f, 0.9f) }
    private val state = MutableStateFlow(
        SprayHoldEditorUiState(
            loading = false, first = true, wall = wall, detected = true,
            editor = SprayHoldEditorState(holds = emptyList(), suggestions = suggestions),
        ),
    )
    private val viewModel = mockk<SprayHoldEditorViewModel>(relaxed = true).also {
        every { it.messages } returns MutableSharedFlow()
        every { it.state } returns state
    }

    private fun showHoldEditor() = compose.setContent { MaterialTheme { SprayHoldEditorScreen({}, {}, viewModel = viewModel) } }
    private fun photoHeight() = compose.onNodeWithTag("spray_holds_photo").getUnclippedBoundsInRoot().height

    /**
     * With suggestions the panel took over half the screen: the photo, where the holds are, was a strip. The heights are
     * those of real phones without their system bars (72 dp), which the test has none of; the photo has to be half of the whole.
     */
    @Test
    @Config(qualifiers = "de-w411dp-h659dp")
    fun `with suggestions the photo keeps at least half of a 16 to 9 screen`() = photoKeepsHalfOf(731.dp)

    @Test
    @Config(qualifiers = "de-w360dp-h728dp")
    fun `with suggestions the photo keeps at least half of a narrow screen`() = photoKeepsHalfOf(800.dp)

    private fun photoKeepsHalfOf(screen: Dp) {
        showHoldEditor()

        val photo = photoHeight()
        assertTrue("the photo is $photo high", photo >= screen / 2)
        compose.onNodeWithTag("spray_suggestions_accept").assertIsDisplayed()
        compose.onNodeWithTag("spray_detect_sensitivity").assertIsDisplayed()
        compose.onNodeWithText(RuntimeEnvironment.getApplication().getString(R.string.spray_detect_suggestions, 123)).assertIsDisplayed()
        compose.onNodeWithText("Griffe").assertIsDisplayed()
    }

    @Test
    fun `taking a suggestion shows its size without moving the photo`() {
        showHoldEditor()
        val before = photoHeight()

        state.update { it.copy(editor = it.editor.accept(suggestions.first())) }

        compose.onNodeWithTag("spray_hold_size").assertIsDisplayed()
        compose.onNodeWithTag("spray_hold_delete").assertIsDisplayed()
        compose.onNodeWithTag("spray_suggestions_accept").assertIsDisplayed()
        assertEquals(before, photoHeight())
    }

    @Test
    fun `the better hold model is offered beside suggestions and says what it is before the download`() {
        showHoldEditor()

        compose.onNodeWithTag("spray_model_download").assertIsDisplayed().performClick()
        compose.onNodeWithText(RuntimeEnvironment.getApplication().getString(R.string.spray_model_text)).assertExists()
        verify(exactly = 0) { viewModel.downloadModel() }
        compose.onNodeWithTag("spray_confirm").performClick()

        verify(exactly = 1) { viewModel.downloadModel() }
    }

    /**
     * Above the keyboard of a 16:9 phone the list has 133 dp left: with the home wall first it showed one gym. The list
     * alone, because its dialog, which has a text field, never comes to rest under Robolectric.
     */
    @Test
    fun `searching for a gym puts the matches first, and two fit above the keyboard`() {
        val venues = listOf("Boulderbar", "Boulderhaus", "Boulderwelt").map { MapVenue(it, 48.0, 11.0, it, "Ulm", "DE", emptyList()) }
        var query by mutableStateOf("")
        compose.setContent { MaterialTheme { GymList(query, venues, current = null, onPick = {}) } }
        compose.onNodeWithTag("spray_gym_none").assertIsDisplayed()

        query = "bou"
        compose.waitForIdle()

        val top = compose.onNodeWithTag("spray_gym_list").getUnclippedBoundsInRoot().top
        val two = compose.onNodeWithText("Boulderhaus").getUnclippedBoundsInRoot().bottom - top
        assertTrue("two gyms take $two", two <= 133.dp)
        val last = compose.onNodeWithText("Boulderwelt").getUnclippedBoundsInRoot().bottom
        assertTrue("the home wall comes after the gyms", compose.onNodeWithTag("spray_gym_none").getUnclippedBoundsInRoot().top >= last)
    }

    /** Orange here and red in the board browser for the same climber. */
    @Test
    fun `a 6c has the colour it has in the board browser`() {
        assertEquals(GradeHard, sprayGradeColor(20, IntensityZoneEngine.computeFallbackZones(null)))
    }
}
