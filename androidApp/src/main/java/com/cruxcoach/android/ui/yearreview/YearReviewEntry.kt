package com.cruxcoach.android.ui.yearreview

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.theme.CruxCoachDesign
import com.cruxcoach.android.ui.theme.OrangeAccent
import com.cruxcoach.domain.yearreview.YearReview
import kotlinx.coroutines.delay
import kotlinx.datetime.LocalDate

/**
 * The invitation from 1 December to 31 January, at the top of the statistics
 * and on the start screen, with enough data only. Its X hides it for that year;
 * the review stays in the statistics.
 */
@Composable
fun YearReviewEntryCard(onOpen: (Int) -> Unit, modifier: Modifier = Modifier, viewModel: YearReviewEntryViewModel = hiltViewModel()) {
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner, viewModel) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            // Again at midnight while it stays on screen: on 1 January "so far" becomes the finished year.
            while (true) {
                viewModel.checkCard()
                delay(viewModel.millisToNextDay())
            }
        }
    }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val year = state.cardYear ?: return
    YearReviewCard(year, soFar = state.cardSoFar, onOpen = { onOpen(year) }, onHide = { viewModel.hideCard(year) }, modifier = modifier)
}

/**
 * Whether [YearReviewEntryCard] on the same screen knows if it shows. A list below the card waits for this, a few
 * milliseconds, so that its rows are never pushed down by a card that comes after them.
 */
@Composable
internal fun yearReviewCardKnown(viewModel: YearReviewEntryViewModel): Boolean {
    val state by viewModel.state.collectAsStateWithLifecycle()
    return state.cardKnown
}

/** The card itself: "your year so far" in December, the finished year in January. */
@Composable
internal fun YearReviewCard(year: Int, soFar: Boolean, onOpen: () -> Unit, onHide: () -> Unit, modifier: Modifier = Modifier) {
    // It stands above the list: while someone types a search there, the room belongs to what it finds.
    if (com.cruxcoach.android.ui.common.keyboardOpen()) return
    // The same card as "At a glance" in the logbook, with an orange arrow like its
    // "Statistics" link: it invites without competing with the screen's own main action.
    Card(
        onClick = onOpen,
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)),
        shape = RoundedCornerShape(16.dp),
    ) {
        Row(Modifier.padding(start = 16.dp, top = 4.dp, bottom = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(if (soFar) R.string.yr_card_title_so_far else R.string.yr_card_title, year),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f).padding(vertical = 8.dp),
            )
            // The whole card opens the review; the arrow says so without taking the title's room.
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = stringResource(R.string.yr_card_open),
                tint = OrangeAccent,
                modifier = Modifier.size(24.dp),
            )
            IconButton(onClick = onHide) {
                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.yr_card_hide), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/**
 * The review's permanent place in the statistics: a year picker, and while the
 * running year is below the minimum a short "your year so far", below the earlier
 * years' button or alone. Feature builds can pretend another date to try the
 * December and January cards.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun YearReviewStatsEntry(onOpen: (Int) -> Unit, viewModel: YearReviewEntryViewModel = hiltViewModel()) {
    LaunchedEffect(viewModel) { viewModel.startStats() }
    val state by viewModel.state.collectAsStateWithLifecycle()
    YearReviewStatsContent(state, onOpen, onSelect = viewModel::select, onTestDate = viewModel::setTestDate)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun YearReviewStatsContent(
    state: YearReviewEntryViewModel.State,
    onOpen: (Int) -> Unit,
    onSelect: (Int) -> Unit,
    onTestDate: (LocalDate?) -> Unit,
) {
    val selected = state.selectedYear ?: return
    val review = state.selected
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(stringResource(R.string.yr_stats_entry_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        if (review != null && review.hasEnoughData) {
            // Only years with a full review are offered; the chip names the year, the button opens it.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                state.years.forEach { year ->
                    FilterChip(selected = year == selected, onClick = { onSelect(year) }, label = { Text(year.toString()) })
                }
            }
            Button(
                onClick = { onOpen(selected) },
                colors = ButtonDefaults.buttonColors(containerColor = OrangeAccent, contentColor = CruxCoachDesign.colors.onBrandAccent),
                shape = RoundedCornerShape(12.dp),
            ) { Text(stringResource(R.string.yr_card_open), fontWeight = FontWeight.Bold) }
            // The running year counts on below the minimum: how far it got, under the earlier year's button.
            state.current?.let { current ->
                Spacer(Modifier.height(4.dp))
                SoFarBlock(current.year, current)
            }
        } else if (review != null) {
            // No year has a full review yet: how far this one gets, and what opens it.
            SoFarBlock(selected, review)
        }
        if (YearReviewTestDate.available) TestDates(state.today, onTestDate)
    }
}

/** A year below the minimum: its title, what opens the full review, and how far it got. */
@Composable
private fun SoFarBlock(year: Int, review: YearReview) {
    Text(littleTitle(year, review), style = MaterialTheme.typography.bodyMedium)
    if (review.isEmpty()) {
        Text(emptyText(year, review), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    } else {
        Text(minimumLine(review), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        littleRows(review).forEach { row ->
            Row {
                Text(row.label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                Text(row.value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TestDates(today: LocalDate?, onPick: (LocalDate?) -> Unit) {
    if (today == null) return
    // The choices follow the real year, not the pretended one.
    val year = java.time.Year.now().value
    val real = YearReviewTestDate.today == null
    Text(stringResource(R.string.yr_test_date), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        val options = listOf(
            null,
            LocalDate(year, 12, 1),
            LocalDate(year, 12, 24),
            LocalDate(year + 1, 1, 10),
            LocalDate(year + 1, 1, 31),
            LocalDate(year + 1, 2, 1),
        ).distinct()
        options.forEach { day ->
            FilterChip(
                selected = if (day == null) real else YearReviewTestDate.today == day,
                onClick = { onPick(day) },
                label = { Text(day?.toString() ?: stringResource(R.string.yr_test_date_real)) },
            )
        }
    }
}
