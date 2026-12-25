package com.cruxcoach.android.ui.onboarding

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.theme.CruxCoachTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What a tap reaches while the tour points at a control. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "de-w411dp-h891dp")
class TourSpotlightTapTest {
    /** What "remove animations" in the phone's settings sets to 0. */
    private var durationScale = 1f

    @get:Rule val compose = createComposeRule(object : MotionDurationScale {
        override val scaleFactor get() = durationScale
    })

    private var taps = 0
    private var next = 0
    private var running by mutableStateOf(false)

    private fun show(onNext: (() -> Unit)?) {
        compose.setContent {
            CruxCoachTheme {
                TourHost(remember { TourTargets() }, TourTarget.FILTER, R.string.tour_spotlight_filter, {}, visible = running, onNext = onNext) {
                    Column {
                        Button({}, Modifier.tourTarget(TourTarget.FILTER)) { Text("Filter") }
                        Spacer(Modifier.height(500.dp))
                        Button({ taps++ }, Modifier.testTag("climb")) { Text("Climb") }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun tap(tag: String) {
        compose.onNodeWithTag(tag).performTouchInput { click() }
        compose.waitForIdle()
    }

    @Test fun `a tap on its way as the tour comes up opens the climb, later the tour holds it back`() = tapsAsItComesUp()

    @Test fun `it does so with animations switched off too`() {
        durationScale = 0f
        tapsAsItComesUp()
    }

    private fun tapsAsItComesUp() {
        show(onNext = {})
        compose.mainClock.autoAdvance = false
        running = true
        // With the clock held, the change composes only frame by frame; a tap before that would meet no tour at all.
        repeat(5) {
            compose.waitForIdle()
            compose.mainClock.advanceTimeByFrame()
        }
        compose.onNodeWithTag("tour_hint").assertExists()
        compose.onNodeWithTag("climb").performTouchInput { click() }
        compose.mainClock.advanceTimeBy(100)
        assertEquals(1, taps)
        compose.mainClock.advanceTimeBy(TOUR_FADE_MS.toLong())
        compose.mainClock.autoAdvance = true
        tap("climb")
        assertEquals(1, taps)
    }

    @Test fun `tapping the hint goes on where the step allows it`() {
        show(onNext = { next++ })
        running = true
        compose.onNodeWithTag("tour_hint").assertHasClickAction()
        tap("tour_hint")
        assertEquals(1, next)
    }

    @Test fun `a step that needs the real tap offers no other way on`() {
        show(onNext = null)
        running = true
        compose.onNodeWithTag("tour_hint").assertHasNoClickAction()
    }

    @Test fun `the hint skips only steps that explain, not those the later ones build on`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        context.getSharedPreferences("browser_tour_v1", 0).edit().clear().commit()
        val tour = BrowserTour(context)
        assertEquals(TourStep.CONNECT, tour.stepAfterHint(TourStep.BOARD))
        assertEquals(TourStep.OPEN, tour.stepAfterHint(TourStep.FILTER))
        assertEquals(TourStep.LOG, tour.stepAfterHint(TourStep.PROJECT))
        listOf(TourStep.OPEN, TourStep.LOG, TourStep.LOGBOOK, TourStep.DONE, TourStep.INACTIVE).forEach {
            assertEquals("$it", null, tour.stepAfterHint(it))
        }
        tour.deferBle()
        assertEquals(TourStep.ANGLE, tour.stepAfterHint(TourStep.BOARD))
    }
}
