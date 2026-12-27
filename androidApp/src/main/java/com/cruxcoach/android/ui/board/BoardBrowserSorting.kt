package com.cruxcoach.android.ui.board

import com.cruxcoach.data.repository.ClimbSortField
import com.cruxcoach.data.repository.ClimbWithStats
import com.cruxcoach.data.repository.SortDirection

/**
 * In-memory sort fallback used by [BoardBrowserViewModel] for
 * post-filter pagination — extracted to a top-level `internal` helper
 * so unit tests can exercise the production logic directly instead of
 * maintaining a duplicate copy that drifts (the previous arrangement
 * silently lost the BENCHMARK_DIFFICULTY case).
 */
internal fun boardBrowserSortInKotlin(
    climbs: List<ClimbWithStats>,
    field: ClimbSortField,
    dir: SortDirection,
): List<ClimbWithStats> {
    // RANDOM short-circuits the comparator path: a stable comparator over
    // a random key would shuffle, but Kotlin's shuffled() is clearer and
    // the asc/desc toggle has no meaning for random anyway.
    if (field == ClimbSortField.RANDOM) return climbs.shuffled()
    val comparator = when (field) {
        ClimbSortField.QUALITY -> compareBy<ClimbWithStats> { it.qualityAverage ?: 0.0 }
        ClimbSortField.DIFFICULTY -> compareBy { it.difficultyAverage ?: 0.0 }
        ClimbSortField.ASCENSIONISTS -> compareBy { it.ascensionistCount ?: 0L }
        ClimbSortField.NAME -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }
        ClimbSortField.BENCHMARK_DIFFICULTY -> compareBy { it.benchmarkDifficulty }
        ClimbSortField.QUALITY_SENDS -> compareBy { (it.ascensionistCount ?: 0L) * (it.qualityAverage ?: 0.0) }
        ClimbSortField.HOLDS -> compareBy { it.storedMoveCount }
        // Lexicographic on the raw TEXT timestamp — date-correct across the two
        // stored shapes (see ClimbSortField.NEWEST); null → "" sorts oldest.
        ClimbSortField.NEWEST -> compareBy { it.createdAt ?: "" }
        else -> compareBy { it.ascensionistCount ?: 0L }
    }
    return if (dir == SortDirection.DESC) climbs.sortedWith(comparator.reversed())
    else climbs.sortedWith(comparator)
}

/** Sort fields a climber reads from the low end: A before Z, the easiest grade first. */
private val ascendingByNature = setOf(ClimbSortField.NAME, ClimbSortField.DIFFICULTY)

/**
 * The direction a newly chosen sort field starts in.
 *
 * Counts and ratings are read from the top (most sends first), a name or a grade
 * from the bottom. Choosing "Name" while the list still runs descending would
 * open it at Z, so the direction follows the field when its nature changes; the
 * direction row stays free to turn it round afterwards.
 */
internal fun sortDirectionAfterFieldChange(
    previous: ClimbSortField,
    next: ClimbSortField,
    current: SortDirection,
): SortDirection = when {
    (next in ascendingByNature) == (previous in ascendingByNature) -> current
    next in ascendingByNature -> SortDirection.ASC
    else -> SortDirection.DESC
}
