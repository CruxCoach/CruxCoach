package com.cruxcoach.android.ui.board

import com.cruxcoach.data.repository.ClimbSortField
import com.cruxcoach.data.repository.ClimbWithStats
import com.cruxcoach.data.repository.SortDirection
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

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
    lastClimbed: Map<String, String> = emptyMap(),
): List<ClimbWithStats> {
    // RANDOM short-circuits the comparator path: a stable comparator over
    // a random key would shuffle, but Kotlin's shuffled() is clearer and
    // the asc/desc toggle has no meaning for random anyway.
    if (field == ClimbSortField.RANDOM) return climbs.shuffled()
    // The one order whose key is not on the row: the climber's own log, handed in by the caller.
    if (field == ClimbSortField.LAST_CLIMBED) return sortByLastClimbed(climbs, dir, lastClimbed)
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

/** Sort fields a climber reads from the low end: A before Z, the easiest grade first, the longest ago first. */
private val ascendingByNature = setOf(ClimbSortField.NAME, ClimbSortField.DIFFICULTY, ClimbSortField.LAST_CLIMBED)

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
    // "Not climbed for long" opens on the never climbed and the longest ago whatever came before: a name
    // list turned to Z must not open this one on yesterday's sends.
    next == ClimbSortField.LAST_CLIMBED && previous != next -> SortDirection.ASC
    // Leaving it is a change of nature as well. Its "last climbed" end is no Z and no hardest grade, so
    // the field chosen next starts from its own end.
    previous == ClimbSortField.LAST_CLIMBED && previous != next ->
        if (next in ascendingByNature) SortDirection.ASC else SortDirection.DESC
    (next in ascendingByNature) == (previous in ascendingByNature) -> current
    next in ascendingByNature -> SortDirection.ASC
    else -> SortDirection.DESC
}

/**
 * The "last climbed" order of a whole list. Ascending, the climbs the climber never logged at the browsed
 * angle lead, the most popular first, and the logged ones follow from the longest ago to the latest.
 * Descending, the latest logged climb leads and the never logged ones close the list — among themselves
 * still the most popular first, there being no date to turn round.
 *
 * [lastClimbed] names the logged climbs by their canonical uuid with the logbook's date text, which orders
 * by date as text (`PersonalBoardRepository.getUserLastClimbedAtAngle`).
 */
internal fun sortByLastClimbed(
    climbs: List<ClimbWithStats>,
    dir: SortDirection,
    lastClimbed: Map<String, String>,
): List<ClimbWithStats> {
    val (logged, neverLogged) = climbs.partition { it.uuid in lastClimbed }
    val byPopularity = neverLogged.sortedByDescending { it.ascensionistCount ?: 0L }
    return if (dir == SortDirection.DESC) {
        logged.sortedByDescending { lastClimbed.getValue(it.uuid) } + byPopularity
    } else {
        byPopularity + logged.sortedBy { lastClimbed.getValue(it.uuid) }
    }
}

/**
 * [lastClimbed] under the climbs' canonical uuids. The logbook names a climb as it was logged, so a MoonBoard
 * legacy alias and its canonical uuid are two keys; [canonicalize] maps a set of logbook uuids to their
 * canonical uuids (as `BoardRepository.canonicalizeClimbUuids` does). Keys that fall together keep the later
 * date.
 */
internal fun lastClimbedByCanonicalClimb(
    lastClimbed: Map<String, String>,
    canonicalize: (Collection<String>) -> Set<String>,
): Map<String, String> {
    if (lastClimbed.isEmpty()) return emptyMap()
    // canonicalize answers a set, not a mapping. A uuid it left standing is its own canonical uuid; only
    // the few it replaced, the aliases, are asked one by one.
    val canonical = canonicalize(lastClimbed.keys)
    val out = HashMap<String, String>(lastClimbed.size)
    fun note(uuid: String, at: String) {
        val known = out[uuid]
        if (known == null || at > known) out[uuid] = at
    }
    lastClimbed.forEach { (uuid, at) ->
        if (uuid in canonical) note(uuid, at) else canonicalize(listOf(uuid)).forEach { note(it, at) }
    }
    return out
}

/**
 * One step of the browse list in the "last climbed" order, for the lists that are paged out of the catalogue.
 *
 * The dates are in the encrypted logbook and the catalogue is in the board DB, so no query can order by
 * them. The list is put together from two parts instead: [logged], the logged climbs of the match set,
 * filtered and in date order already (a logbook, not a catalogue: short), and the never logged ones, read
 * page by page in the order of their sends with [scanPage] and passed through [keepNeverLogged], which
 * drops the logged climbs and applies the list's other filters.
 *
 * Ascending, the never logged climbs come first and [logged] closes the list once the catalogue is through;
 * descending, [logged] opens it. Answers the rows, the catalogue offset to go on from and whether the list
 * is complete: the triple `fetchFiltered` answers with. Like the status scan it gives up after
 * [maxScanPages] pages without a full page of rows and says so by not being complete. A step that has
 * not found a single row reads on, up to [maxScanPagesWhileEmpty] pages: the browser shows an empty first
 * step as "no results" and then has nothing to scroll for more.
 */
internal suspend fun lastClimbedBrowsePage(
    dbOffset: Int,
    pageSize: Int,
    maxScanPages: Int,
    direction: SortDirection,
    logged: suspend () -> List<ClimbWithStats>,
    scanPage: suspend (offset: Int) -> List<ClimbWithStats>,
    keepNeverLogged: suspend (List<ClimbWithStats>) -> List<ClimbWithStats>,
    maxScanPagesWhileEmpty: Int = maxScanPages,
): Triple<List<ClimbWithStats>, Int, Boolean> {
    val collected = ArrayList<ClimbWithStats>()
    if (direction == SortDirection.DESC && dbOffset == 0) collected += logged()
    var offset = dbOffset
    var scanned = 0
    while (true) {
        currentCoroutineContext().ensureActive()
        val page = scanPage(offset)
        offset += page.size
        scanned++
        collected += keepNeverLogged(page)
        if (page.size < pageSize) {
            if (direction == SortDirection.ASC) collected += logged()
            return Triple(collected, offset, true)
        }
        if (collected.size >= pageSize) return Triple(collected, offset, false)
        val limit = if (collected.isEmpty()) maxOf(maxScanPages, maxScanPagesWhileEmpty) else maxScanPages
        if (scanned >= limit) return Triple(collected, offset, false)
    }
}
