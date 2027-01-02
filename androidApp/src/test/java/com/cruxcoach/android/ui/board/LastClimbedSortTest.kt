package com.cruxcoach.android.ui.board

import com.cruxcoach.android.fakes.TestClimb
import com.cruxcoach.data.repository.ClimbSortField
import com.cruxcoach.data.repository.ClimbWithStats
import com.cruxcoach.data.repository.SortDirection
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * The board browser's "not climbed for long" order: the sort of a whole list, the alias merge of the log
 * dates, and the paging that puts the list together from the logbook and the catalogue.
 */
class LastClimbedSortTest {

    private fun climb(uuid: String, ascensionists: Long?): ClimbWithStats =
        TestClimb.stats(uuid = uuid, ascensionists = ascensionists)

    private fun uuids(climbs: List<ClimbWithStats>): List<String> = climbs.map { it.uuid }

    // ── a whole list ─────────────────────────────────────────────────────────

    // Popularity runs against the log dates on purpose: an order that fell back to sends would show.
    private val lastClimbed = mapOf(
        "sent-long-ago" to "2024-03-01 18:00:00",
        "tried-last-month" to "2026-11-10T19:30:00",
        "sent-yesterday" to "2026-12-11 20:15:00",
    )
    private val list = listOf(
        climb("sent-yesterday", 300),
        climb("rare", 10),
        climb("sent-long-ago", 700),
        climb("popular", 900),
        climb("tried-last-month", 5),
        climb("known", 500),
    )

    @Test
    fun `the never climbed lead by popularity and the longest ago follow`() {
        assertEquals(
            listOf("popular", "known", "rare", "sent-long-ago", "tried-last-month", "sent-yesterday"),
            uuids(sortByLastClimbed(list, SortDirection.ASC, lastClimbed)),
        )
    }

    @Test
    fun `turned round the latest leads and the never climbed close the list`() {
        assertEquals(
            listOf("sent-yesterday", "tried-last-month", "sent-long-ago", "popular", "known", "rare"),
            uuids(sortByLastClimbed(list, SortDirection.DESC, lastClimbed)),
        )
    }

    @Test
    fun `the browser's sort hands this order to the log dates`() {
        for (direction in SortDirection.values()) {
            assertEquals(
                uuids(sortByLastClimbed(list, direction, lastClimbed)),
                uuids(boardBrowserSortInKotlin(list, ClimbSortField.LAST_CLIMBED, direction, lastClimbed)),
            )
        }
    }

    @Test
    fun `without a log the list runs by popularity in either direction`() {
        val byPopularity = listOf("popular", "sent-long-ago", "known", "sent-yesterday", "rare", "tried-last-month")
        for (direction in SortDirection.values()) {
            assertEquals(
                byPopularity,
                uuids(boardBrowserSortInKotlin(list, ClimbSortField.LAST_CLIMBED, direction)),
            )
        }
    }

    @Test
    fun `a climb without a send count is the least popular of the never climbed`() {
        val climbs = listOf(climb("uncounted", null), climb("counted", 1))
        assertEquals(listOf("counted", "uncounted"), uuids(sortByLastClimbed(climbs, SortDirection.ASC, emptyMap())))
    }

    @Test
    fun `the two date shapes of the logbook order by day`() {
        // 'YYYY-MM-DD HH:MM:SS' and ISO-8601 side by side, as the logbook holds them.
        val dates = mapOf("a" to "2026-05-02T08:00:00", "b" to "2026-05-01 23:59:59", "c" to "2026-05-03 00:00:01")
        val climbs = listOf(climb("a", 1), climb("b", 2), climb("c", 3))
        assertEquals(listOf("b", "a", "c"), uuids(sortByLastClimbed(climbs, SortDirection.ASC, dates)))
    }

    // ── the log dates under canonical uuids ──────────────────────────────────

    private val aliases = mapOf("alias-of-a" to "a")
    private val canonicalize: (Collection<String>) -> Set<String> =
        { logged -> logged.mapTo(LinkedHashSet()) { aliases[it] ?: it } }

    @Test
    fun `a legacy alias and its canonical climb fall together and keep the later date`() {
        assertEquals(
            mapOf("a" to "2026-06-01", "b" to "2025-05-05"),
            lastClimbedByCanonicalClimb(
                mapOf("a" to "2026-01-01", "alias-of-a" to "2026-06-01", "b" to "2025-05-05"),
                canonicalize,
            ),
        )
        assertEquals(
            mapOf("a" to "2026-01-01"),
            lastClimbedByCanonicalClimb(mapOf("a" to "2026-01-01", "alias-of-a" to "2025-06-01"), canonicalize),
        )
    }

    @Test
    fun `an alias logged on its own is known under its canonical climb`() {
        assertEquals(
            mapOf("a" to "2026-06-01"),
            lastClimbedByCanonicalClimb(mapOf("alias-of-a" to "2026-06-01"), canonicalize),
        )
    }

    @Test
    fun `an empty log asks the catalogue nothing`() {
        assertEquals(emptyMap<String, String>(), lastClimbedByCanonicalClimb(emptyMap()) { error("not asked") })
    }

    // ── paged out of the catalogue ───────────────────────────────────────────

    private val pageSize = 3
    private var logReads = 0

    /** [size] climbs in the order of their sends, "c0" the most popular: what the catalogue pages. */
    private fun catalogue(size: Int): List<ClimbWithStats> = List(size) { climb("c$it", (1000 - it).toLong()) }

    /** Pages through the list as the browser does, from offset 0 until it is complete: one entry per step. */
    private suspend fun steps(
        catalogue: List<ClimbWithStats>,
        logged: Map<String, String>,
        direction: SortDirection,
        maxScanPages: Int = 10,
        maxScanPagesWhileEmpty: Int = maxScanPages,
        shown: (ClimbWithStats) -> Boolean = { true },
    ): List<List<String>> {
        val steps = ArrayList<List<String>>()
        var offset = 0
        var complete = false
        while (!complete) {
            check(steps.size < 100) { "the list never completed" }
            val (rows, next, exhausted) = lastClimbedBrowsePage(
                dbOffset = offset,
                pageSize = pageSize,
                maxScanPages = maxScanPages,
                maxScanPagesWhileEmpty = maxScanPagesWhileEmpty,
                direction = direction,
                logged = {
                    logReads++
                    sortByLastClimbed(catalogue.filter { it.uuid in logged && shown(it) }, direction, logged)
                },
                scanPage = { from -> catalogue.drop(from).take(pageSize) },
                keepNeverLogged = { page -> page.filter { it.uuid !in logged && shown(it) } },
            )
            check(exhausted || next > offset) { "the catalogue offset did not advance" }
            steps += uuids(rows)
            offset = next
            complete = exhausted
        }
        return steps
    }

    private val logged = mapOf("c1" to "2026-12-01", "c4" to "2025-01-01", "c6" to "2026-06-01")

    @Test
    fun `ascending the never climbed are paged by their sends and the log closes the list`() = runTest {
        assertEquals(
            listOf(listOf("c0", "c2", "c3", "c5"), listOf("c7", "c4", "c6", "c1")),
            steps(catalogue(8), logged, SortDirection.ASC),
        )
        assertEquals(1, logReads)
    }

    @Test
    fun `descending the log opens the list and the never climbed follow`() = runTest {
        assertEquals(
            listOf(listOf("c1", "c6", "c4", "c0", "c2"), listOf("c3", "c5", "c7")),
            steps(catalogue(8), logged, SortDirection.DESC),
        )
        assertEquals(1, logReads)
    }

    @Test
    fun `every climb is shown once and in the order of the whole list`() = runTest {
        // Catalogues that end inside a page, on a full page and empty; every third climb logged.
        for (size in 0..13) {
            val climbs = catalogue(size)
            val log = climbs.filterIndexed { i, _ -> i % 3 == 1 }
                .associate { it.uuid to "2026-01-%02d".format(28 - it.uuid.drop(1).toInt()) }
            for (direction in SortDirection.values()) {
                assertEquals(
                    "$size climbs, $direction",
                    uuids(sortByLastClimbed(climbs, direction, log)),
                    steps(climbs, log, direction).flatten(),
                )
            }
        }
    }

    @Test
    fun `a catalogue that ends on a full page still gets its log`() = runTest {
        assertEquals(
            listOf(listOf("c0", "c1", "c2"), listOf("c3", "c4", "c5")),
            steps(catalogue(6), mapOf("c5" to "2026-01-01"), SortDirection.ASC),
        )
    }

    @Test
    fun `with everything logged the list is the log by date`() = runTest {
        val log = mapOf("c0" to "2026-03-03", "c1" to "2026-01-01", "c2" to "2026-02-02", "c3" to "2026-04-04")
        assertEquals(listOf(listOf("c1", "c2", "c0", "c3")), steps(catalogue(4), log, SortDirection.ASC))
        assertEquals(
            listOf(listOf("c3", "c0", "c2", "c1"), emptyList()),
            steps(catalogue(4), log, SortDirection.DESC),
        )
    }

    @Test
    fun `a long run of logged climbs ends the step without ending the list`() = runTest {
        // Like the status scan: after maxScanPages pages without a full page of rows the step answers what
        // it has, and the browser asks again from the offset it was given.
        val log = (0..8).associate { "c$it" to "2026-01-%02d".format(it + 1) }
        val steps = steps(catalogue(10), log, SortDirection.ASC, maxScanPages = 2)
        assertEquals(emptyList<String>(), steps.first())
        assertEquals(listOf("c9") + (0..8).map { "c$it" }, steps.flatten())
    }

    @Test
    fun `descending a long run of logged climbs ends the step without ending the list`() = runTest {
        val log = (0..8).associate { "c$it" to "2026-01-%02d".format(it + 1) }
        assertEquals(
            listOf((8 downTo 0).map { "c$it" }, emptyList(), listOf("c9", "c10", "c11"), listOf("c12")),
            steps(catalogue(13), log, SortDirection.DESC, maxScanPages = 2),
        )
    }

    @Test
    fun `a step without a row reads on past the limit`() = runTest {
        // The browser shows an empty first step as "no results" with nothing to scroll for more: a climber
        // who logged the whole popular end of a filter must still get a list.
        val log = (0..8).associate { "c$it" to "2026-01-%02d".format(it + 1) }
        assertEquals(
            listOf(listOf("c9", "c10", "c11"), listOf("c12") + (0..8).map { "c$it" }),
            steps(catalogue(13), log, SortDirection.ASC, maxScanPages = 2, maxScanPagesWhileEmpty = 5),
        )
        assertEquals(
            listOf((8 downTo 0).map { "c$it" }, listOf("c9", "c10", "c11"), listOf("c12")),
            steps(catalogue(13), log, SortDirection.DESC, maxScanPages = 2, maxScanPagesWhileEmpty = 5),
        )
    }

    @Test
    fun `reading on for a first row has a limit of its own`() = runTest {
        val log = (0..11).associate { "c$it" to "2026-01-%02d".format(it + 1) }
        val steps = steps(catalogue(13), log, SortDirection.ASC, maxScanPages = 2, maxScanPagesWhileEmpty = 3)
        assertEquals(emptyList<String>(), steps.first())
        assertEquals(listOf("c12") + (0..11).map { "c$it" }, steps.flatten())
    }

    @Test
    fun `the list's other filters apply to the log and to the never climbed alike`() = runTest {
        val hidden = setOf("c2", "c4") // one never climbed, one logged
        for (direction in SortDirection.values()) {
            val shown = steps(catalogue(8), logged, direction, shown = { it.uuid !in hidden }).flatten()
            assertFalse("$direction", shown.any { it in hidden })
            assertEquals("$direction", 6, shown.size)
        }
    }
}
