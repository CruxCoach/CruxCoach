package com.cruxcoach.android.ui.board

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.height
import androidx.test.core.app.ApplicationProvider
import com.cruxcoach.android.R
import com.cruxcoach.android.data.GradeScale
import com.cruxcoach.data.repository.AscentWithClimb
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

/** The outline keeps the overview's place in the logbook: were it lower, the entries would jump when the overview comes. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "de-w411dp-h891dp")
class LogbookOverviewOutlineTest {
    @get:Rule val compose = createComposeRule()

    /** Newest first: [count] entries, [perDay] a day, every other day. */
    private fun logbook(count: Int, perDay: Int, boards: List<String>) = List(count) { i ->
        AscentWithClimb(
            uuid = "a$i", climbUuid = "c${i % 40}", angle = 40, isMirror = false, bidCount = 1L + i % 3, quality = null,
            difficulty = null, comment = null, climbedAt = "${LocalDate.now().minusDays(i / perDay * 2L)} 18:00:00",
            climbName = "Problem $i", climbFrames = "", difficultyAverage = 14.0 + i % 11, isSend = i % 4 != 3,
            boardBrand = boards[i % boards.size],
        )
    }

    @Test
    fun theOutlineIsAsHighAsTheOverview() {
        val scale = GradeScale.FRENCH
        val logbooks = listOf(
            logbook(400, perDay = 5, listOf("kilter", "moonboard")),
            logbook(400, perDay = 5, listOf("kilter")),
            // The newest page ends within the last days.
            logbook(400, perDay = 20, listOf("kilter", "tension")),
            logbook(30, perDay = 4, listOf("kilter")),
            logbook(3, perDay = 3, listOf("kilter")),
        )
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    logbooks.forEachIndexed { i, all ->
                        val page = all.take(50)
                        Box(Modifier.testTag("outline$i")) {
                            LogbookOverviewCard(
                                StatsHighlightsComputer.outline(page, scale, more = page.size < all.size), emptyList(),
                                page.map { it.boardBrand }.distinct(), zones = null, onOpenStats = {}, outline = true,
                            )
                        }
                        Box(Modifier.testTag("overview$i")) {
                            LogbookOverviewCard(
                                StatsHighlightsComputer.atAGlance(all, scale),
                                StatsHighlightsComputer.milestones(all, scale, BoardStatsComputer.weekStreakOf(all)),
                                all.map { it.boardBrand }.distinct(), zones = null, onOpenStats = {},
                            )
                        }
                    }
                }
            }
        }
        fun height(tag: String) = compose.onNodeWithTag(tag).getUnclippedBoundsInRoot().height
        for (i in logbooks.indices) assertEquals("logbook $i", height("overview$i").value, height("outline$i").value, 1f)
        // The outline is silent and shows no numbers of its own.
        val title = ApplicationProvider.getApplicationContext<Application>().getString(R.string.board_stats_glance_title)
        assertEquals(logbooks.size, compose.onAllNodesWithText(title).fetchSemanticsNodes().size)
    }
}
