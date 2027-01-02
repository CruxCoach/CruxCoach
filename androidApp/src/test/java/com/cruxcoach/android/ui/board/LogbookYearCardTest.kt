package com.cruxcoach.android.ui.board

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.cruxcoach.android.R
import com.cruxcoach.android.data.UserPreferences
import com.cruxcoach.android.ui.yearreview.YearReviewEntryCard
import com.cruxcoach.android.ui.yearreview.YearReviewEntryViewModel
import com.cruxcoach.android.ui.yearreview.YearReviewSource
import com.cruxcoach.data.repository.AscentWithClimb
import com.cruxcoach.domain.yearreview.YearReviewComputer
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.time.Instant

/** The logbook's entries wait until it is known whether the year in review's card stands above them, and never move for it. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "de-w411dp-h891dp")
class LogbookYearCardTest {
    @get:Rule val compose = createComposeRule()

    private val settings = CompletableDeferred<Unit>()
    private val logbook = CompletableDeferred<Unit>()
    private val cardYear = MutableStateFlow<Int?>(null)
    private var climbingDays = 0
    private val source = mockk<YearReviewSource> {
        every { zone } returns TimeZone.UTC
        every { clock } returns { Instant.parse("2026-12-25T10:00:00Z").toEpochMilliseconds() }
        every { today() } returns LocalDate(2026, 12, 25)
        every { writes() } returns 0L
        coEvery { load() } coAnswers { logbook.await(); YearReviewComputer.Input(entries = List(climbingDays) { send(it) }) }
    }
    private val preferences = mockk<UserPreferences> {
        every { yearReviewHiddenYears } returns MutableStateFlow(emptySet())
        every { yearReviewCardYear } returns flow { settings.await(); emitAll(cardYear) }
        coEvery { setYearReviewCardYear(any()) } answers { cardYear.value = firstArg() }
    }
    private val viewModel by lazy { YearReviewEntryViewModel(source, preferences) }

    /** Every place the first entry was drawn at. */
    private val tops = mutableListOf<Float>()

    @After fun tearDown() = endViewModels(listOf(viewModel))

    @Test
    fun theEntriesComeTogetherWithTheCard() {
        climbingDays = 10
        cardYear.value = 2026
        show()
        compose.onNodeWithText(ENTRY).assertDoesNotExist()

        settings.complete(Unit)
        await { tops.isNotEmpty() }
        val title = ApplicationProvider.getApplicationContext<Application>().getString(R.string.yr_card_title_so_far, 2026)
        compose.onNodeWithText(title).assertIsDisplayed()
        assertTrue("below the card: $tops", tops.first() > 0f)

        // The logbook is read, seconds later: the card stays, and so do the entries.
        logbook.complete(Unit)
        await { viewModel.state.value.years.isNotEmpty() }
        compose.onNodeWithText(title).assertIsDisplayed()
        assertEquals(tops.toString(), 1, tops.distinct().size)
    }

    @Test
    fun withoutACardTheEntriesStandAtTheTop() {
        climbingDays = 2
        show()
        compose.onNodeWithText(ENTRY).assertDoesNotExist()

        settings.complete(Unit)
        await { tops.isNotEmpty() }
        logbook.complete(Unit)
        await { viewModel.state.value.today != null }
        assertEquals(listOf(0f), tops.distinct())
    }

    private fun show() = compose.setContent {
        MaterialTheme {
            LogbookBody(isLoading = false, hasData = true, yearCard = viewModel) {
                Column {
                    YearReviewEntryCard(onOpen = {}, viewModel = viewModel)
                    Text(ENTRY, Modifier.onGloballyPositioned { tops += it.positionInRoot().y })
                }
            }
        }
    }

    /** One send on its own climbing day. */
    private fun send(i: Int) = AscentWithClimb(
        uuid = "a$i", climbUuid = "c$i", angle = 40, isMirror = false, bidCount = 1, quality = null, difficulty = null,
        comment = null, climbedAt = "2026-01-${(i + 1).toString().padStart(2, '0')}T18:00:00", climbName = "Problem $i",
        climbFrames = "", difficultyAverage = 20.0, boardBrand = "kilter",
    )

    /** The view model works off the main thread too; [compose] runs what comes back to it. */
    private fun await(condition: () -> Boolean) = compose.waitUntil(5_000) { compose.waitForIdle(); condition() }

    private companion object {
        const val ENTRY = "Floats Your Boat"
    }
}
