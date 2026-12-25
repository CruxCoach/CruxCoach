package com.cruxcoach.android.ui.spraywall

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.window.Dialog
import com.cruxcoach.android.ui.common.AlertDialog
import com.cruxcoach.android.ui.map.MapVenue
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit
import androidx.compose.material3.AlertDialog as MaterialAlertDialog

/** Temporary: which part keeps a dialog with a list from coming to rest under Robolectric, and by what. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "de-w360dp-h800dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DialogRestTest {
    @get:Rule val compose = createComposeRule()

    private val venues = listOf("Boulderbar", "Boulderhaus", "Boulderwelt").map { MapVenue(it, 48.0, 11.0, it, "Ulm", "DE", emptyList()) }

    private fun timeout(seconds: Long) {
        Class.forName("androidx.test.espresso.IdlingPolicies")
            .getMethod("setMasterPolicyTimeout", Long::class.javaPrimitiveType, TimeUnit::class.java).invoke(null, seconds, TimeUnit.SECONDS)
    }

    @Before fun shortTimeout() = timeout(8)
    @After fun usualTimeout() = timeout(60)

    /** Fails with IllegalStateException for frames without end, with UnsupportedOperationException for layout without end. */
    private fun assertRests(content: @Composable () -> Unit) {
        try {
            compose.setContent { MaterialTheme { content() } }
            compose.waitForIdle()
        } catch (e: Exception) {
            if (e.javaClass.simpleName != "AppNotIdleException") throw e
            compose.mainClock.autoAdvance = false
            val onlyFrames = runCatching { compose.waitForIdle() }.isSuccess
            if (onlyFrames) throw IllegalStateException("frames", e) else throw UnsupportedOperationException("layout", e)
        }
    }

    @Composable private fun Rows() = LazyColumn { items(3) { Text("Row $it") } }

    @Test fun `1 list in no dialog`() = assertRests { Rows() }

    @Test fun `2 list in a bare dialog`() = assertRests { Dialog({}) { Rows() } }

    @Test fun `3 list in the Material dialog`() = assertRests { MaterialAlertDialog({}, {}, text = { Rows() }) }

    @Test fun `4 list in the shared dialog`() = assertRests { AlertDialog({}, {}, text = { Rows() }, textScrolls = false) }

    @Test fun `5 text field in the shared dialog without a list`() =
        assertRests { AlertDialog({}, {}, text = { OutlinedTextField("", {}) }, textScrolls = false) }

    @Test fun `6 text field and list in the shared dialog`() =
        assertRests { AlertDialog({}, {}, text = { Column { OutlinedTextField("", {}); Rows() } }, textScrolls = false) }

    @Test fun `7 the gym picker`() = assertRests { SprayGymPickerDialog(venues, current = null, onPick = {}, onDismiss = {}) }

    @Test
    @GraphicsMode(GraphicsMode.Mode.LEGACY)
    fun `8 the gym picker without native graphics`() = assertRests { SprayGymPickerDialog(venues, current = null, onPick = {}, onDismiss = {}) }

    private fun frames(count: Int) = repeat(count) {
        compose.mainClock.advanceTimeByFrame()
        ShadowLooper.idleMainLooper()
    }

    @Test
    fun `9 the gym picker searched on a stopped clock`() {
        compose.mainClock.autoAdvance = false
        compose.setContent { MaterialTheme { SprayGymPickerDialog(venues, current = null, onPick = {}, onDismiss = {}) } }
        frames(10)
        compose.onNodeWithTag("spray_gym_none").assertIsDisplayed()
        compose.onNodeWithTag("spray_gym_search").performTextInput("bou")
        frames(10)
        val last = compose.onNodeWithText("Boulderwelt").getUnclippedBoundsInRoot().bottom
        assertTrue(compose.onNodeWithTag("spray_gym_none").getUnclippedBoundsInRoot().top >= last)
    }
}
