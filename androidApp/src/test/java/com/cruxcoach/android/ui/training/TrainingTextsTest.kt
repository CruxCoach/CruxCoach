package com.cruxcoach.android.ui.training

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import androidx.compose.material3.Text
import com.cruxcoach.android.ui.training.athlete.comeback.sessionFrequency
import com.cruxcoach.android.ui.training.today.climbsOnlyOffBoards
import com.cruxcoach.android.ui.training.today.kindLabel
import com.cruxcoach.android.ui.training.workout.StoredTitles
import com.cruxcoach.athlete.logic.ComebackSessionKind
import com.cruxcoach.athlete.logic.SessionSpec
import com.cruxcoach.athlete.logic.SuggestionFocus
import com.cruxcoach.athlete.model.ClimbingContext
import com.cruxcoach.athlete.model.CoachProfile
import com.cruxcoach.athlete.model.InjuryRegion
import com.cruxcoach.athlete.model.InjurySide
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

/** Texts of the training section that were wrong, mixed two languages or said something else (#153). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class TrainingTextsTest : AthleteScreenTest() {

    private fun app(locale: Locale): Context =
        context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(locale) })

    private fun title(stored: String, locale: Locale) = StoredTitles.inAppLanguage(app(locale), stored, service.catalog)

    @Test
    fun `a title the app gave is shown in the language of today`() {
        assertEquals("Training around the injury", title("Training um die Verletzung", Locale.ENGLISH))
        assertEquals("Training um die Verletzung", title("Training around the injury", Locale.GERMAN))
        assertEquals("Pull & push", title("Zug & Druck", Locale.ENGLISH))
        assertEquals("Gym bouldering · Volume", title("Halle Bouldern · Volumen", Locale.ENGLISH))
        assertEquals("Comeback · Sehnen-Einheit", title("Comeback · Tendon session", Locale.GERMAN))
        val hang = service.catalog["finger.max_hang"]!!
        assertEquals(hang.name("en"), title(hang.name("de"), Locale.ENGLISH))
        assertEquals("Zug & Druck", title("Zug & Druck", Locale.GERMAN))
    }

    @Test
    fun `a title of the athlete stays as written`() {
        for (own in listOf("Dienstag kurz", "Fels", "Limit", "Halle Bouldern · mit Anna", "Comeback · Physio-Plan")) {
            assertEquals(own, title(own, Locale.ENGLISH))
            assertEquals(own, title(own, Locale.GERMAN))
        }
    }

    @Test
    fun `once a day has nothing to be apart from`() {
        fun spec(perDay: Int, perWeek: Int, hours: Int) =
            SessionSpec(ComebackSessionKind.REGION, perDay = perDay, perWeek = perWeek, minHoursBetween = hours, minutes = 15, items = emptyList())
        render {
            Text(sessionFrequency(spec(1, 7, 12)))
            Text(sessionFrequency(spec(1, 5, 12)))
            Text(sessionFrequency(spec(2, 14, 6)))
            Text(sessionFrequency(spec(1, 3, 48)))
        }
        waitForText("15\u00A0min · once a day")
        waitForText("15\u00A0min · 5× a week")
        waitForText("15\u00A0min · up to 2× a day, 6\u00A0h apart")
        waitForText("15\u00A0min · 3× a week, 48\u00A0h apart")
    }

    @Test
    fun `region and side of an injury belong together`() {
        render {
            Text(injuryLabel(InjuryRegion.WRIST, InjurySide.LEFT, "A2"))
            Text(injuryLabel(InjuryRegion.ELBOW, null))
        }
        waitForText("Wrist, left · A2")
        waitForText("Elbow")
    }

    @Test
    fun `who climbs in the gym or on rock has climbing days, not board days`() {
        assertTrue(climbsOnlyOffBoards(CoachProfile(contexts = setOf(ClimbingContext.GYM_BOULDER, ClimbingContext.OUTDOOR))))
        assertFalse(climbsOnlyOffBoards(CoachProfile(contexts = setOf(ClimbingContext.GYM_BOULDER, ClimbingContext.HOME_BOARD))))
        assertFalse("not asked yet", climbsOnlyOffBoards(CoachProfile()))
        render {
            Text(kindLabel(SuggestionFocus.BOARD_DAY, offBoards = true))
            Text(kindLabel(SuggestionFocus.BOARD_DAY))
        }
        waitForText("Climbing")
        waitForText("Board")
    }
}
