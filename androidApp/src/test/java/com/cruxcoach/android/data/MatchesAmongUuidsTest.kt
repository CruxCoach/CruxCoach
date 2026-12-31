package com.cruxcoach.android.data

import app.cash.sqldelight.ColumnAdapter
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.cruxcoach.data.repository.BoardRepositoryImpl
import com.cruxcoach.data.repository.ClimbSortField
import com.cruxcoach.data.repository.ClimbTypeFilter
import com.cruxcoach.data.repository.GradeRange
import com.cruxcoach.data.repository.SortDirection
import com.cruxcoach.db.board.BoardDatabase
import com.cruxcoach.db.board.Climbs
import com.cruxcoach.domain.board.FramesBinaryCodec
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The "among uuids" queries behind the board browser's "not climbed for long" order.
 *
 * That order shows the logged climbs of the list apart from the never logged ones, so the query that
 * fetches them must answer exactly the rows of the browse (or search) match set that are in the logbook:
 * a row more and a climb shows that the list's filters exclude, a row less and a logged climb is gone
 * from the list. Every case is therefore also held against the match set itself,
 * [BoardRepositoryImpl.getAllBrowseMatchingUuids] / [BoardRepositoryImpl.getAllSearchMatchingUuids], and
 * against the list as the browser pages it for this order, by sends: the listings share the wording of the
 * new queries, the page queries are written on their own.
 *
 * Real SQLite (JdbcSqliteDriver), the harness of NewestSortBrowseTest.
 */
class MatchesAmongUuidsTest {

    private lateinit var dbFile: java.io.File
    private lateinit var driver: SqlDriver
    private lateinit var db: BoardDatabase
    private lateinit var repo: BoardRepositoryImpl

    private val framesAdapter = object : ColumnAdapter<String, ByteArray> {
        override fun decode(databaseValue: ByteArray): String = FramesBinaryCodec.decode(databaseValue)
        override fun encode(value: String): ByteArray = FramesBinaryCodec.encode(value)
    }

    private val layoutId = 9
    private val angle = 40

    /** What the climber logged: every kind of row below except "never-logged", and one uuid the
     *  catalogue does not know. */
    private val logbook = listOf(
        "popular", "rare", "hard", "ungraded", "route", "masked", "other-layout", "other-angle", "gone",
        "unlisted", "other-brand",
    )

    @BeforeTest
    fun setUp() {
        val tmp = Files.createTempDirectory("cruxcoach-among-uuids-")
        dbFile = tmp.resolve("board.db").toFile()
        driver = JdbcSqliteDriver("jdbc:sqlite:${dbFile.absolutePath}")
        BoardDatabase.Schema.create(driver)
        db = BoardDatabase(driver, climbsAdapter = Climbs.Adapter(framesAdapter = framesAdapter))
        repo = BoardRepositoryImpl(db, driver)

        climb("popular", ascents = 500L)
        climb("rare", ascents = 2L)
        climb("hard", difficulty = 24.0, setter = "popular-setter")
        climb("ungraded", difficulty = null, ascents = 0L)
        climb("route", framesCount = 3L)
        climb("masked", hsm = 4L)
        climb("other-layout", layout = 7)
        climb("other-angle", statAngle = 25)
        climb("never-logged")
        climb("unlisted", listed = 0L)
        climbOfBrand("other-brand", brand = "tension")
    }

    @AfterTest
    fun tearDown() {
        driver.close()
        dbFile.delete()
        dbFile.parentFile?.delete()
    }

    /** A Kilter climb with a stats row at [statAngle]; by default listed, graded 12, 50 sends, a boulder and
     *  without a bounding box ([edges]: left, right, bottom, top). */
    private fun climb(
        uuid: String,
        difficulty: Double? = 12.0,
        ascents: Long = 50L,
        framesCount: Long = 1L,
        hsm: Long = 0L,
        layout: Int = layoutId,
        statAngle: Int = angle,
        setter: String = "s",
        listed: Long = 1L,
        edges: List<Long>? = null,
    ) {
        db.boardQueries.insertClimbRow(
            uuid = uuid,
            layout_id = layout.toLong(),
            setter_username = setter,
            name = uuid,
            frames = "p100r12p101r14",
            frames_count = framesCount,
            is_listed = listed,
            edge_left = edges?.get(0), edge_right = edges?.get(1), edge_bottom = edges?.get(2), edge_top = edges?.get(3),
            created_at = null,
            description = "",
            is_nomatch = 0L,
            frames_pace = 0L,
            hsm = hsm,
            move_count = 1L,
        )
        db.boardQueries.upsertClimbStat(
            climb_uuid = uuid, angle = statAngle.toLong(),
            display_difficulty = difficulty, difficulty_average = difficulty,
            quality_average = 2.0, ascensionist_count = ascents,
            benchmark_difficulty = null, fa_username = null, fa_at = null,
            official_kilter_difficulty = null,
        )
    }

    /** A climb of another board [brand] on the same layout and angle. Only the draft insert takes a brand. */
    private fun climbOfBrand(uuid: String, brand: String) {
        db.boardQueries.insertLocalDraft(
            uuid = uuid, layout_id = layoutId.toLong(), setter_username = "s", name = uuid,
            frames = "p100r12p101r14",
            edge_left = null, edge_right = null, edge_bottom = null, edge_top = null,
            created_at = "2026-06-01T00:00:00Z", description = "", move_count = 1L,
            hsm = 0L,
            created_by_pubkey = "pk", frames_hash = "h-$uuid", board_brand = brand,
        )
        db.boardQueries.upsertClimbStat(
            climb_uuid = uuid, angle = angle.toLong(),
            display_difficulty = 12.0, difficulty_average = 12.0,
            quality_average = 2.0, ascensionist_count = 50L,
            benchmark_difficulty = null, fa_username = null, fa_at = null,
            official_kilter_difficulty = null,
        )
    }

    private data class Filter(
        val minDiff: Double = 0.0,
        val maxDiff: Double = 100.0,
        val minAsc: Int = 0,
        val type: ClimbTypeFilter = ClimbTypeFilter.ALL,
        val hsmExcluded: Long = 0L,
        val showUngraded: Boolean = false,
    )

    private fun among(f: Filter, uuids: Collection<String> = logbook, size: Int = 0): Set<String> =
        repo.getBrowseMatchesAmongUuids(
            uuids, angle, layoutId, "kilter", f.minDiff, f.maxDiff, f.minAsc, f.type,
            selProductSizeId = size, hsmExcludedMask = f.hsmExcluded, showUngraded = f.showUngraded,
        ).map { it.uuid }.toSet()

    private fun matchSet(f: Filter): Set<String> = repo.getAllBrowseMatchingUuids(
        angle, layoutId, "kilter", f.minDiff, f.maxDiff, f.minAsc, f.type,
        selProductSizeId = 0, hsmExcludedMask = f.hsmExcluded, showUngraded = f.showUngraded,
    ).toSet()

    /** The list as the browser pages it for this order: the page query by sends, not the uuid listing. */
    private fun pagedList(f: Filter, size: Int = 0): Set<String> = repo.searchClimbsSorted(
        angle, layoutId, "kilter", f.minDiff, f.maxDiff, f.minAsc,
        sortField = ClimbSortField.ASCENSIONISTS, sortDirection = SortDirection.DESC, limit = 500,
        climbType = f.type, selProductSizeId = size, hsmExcludedMask = f.hsmExcluded,
        showUngraded = f.showUngraded,
    ).map { it.uuid }.toSet()

    private fun assertLoggedPartOfTheList(f: Filter, expected: Set<String>) {
        assertEquals(expected, among(f), "$f")
        assertEquals(matchSet(f) intersect logbook.toSet(), among(f), "$f, held against the match set")
        assertEquals(pagedList(f) intersect logbook.toSet(), among(f), "$f, held against the paged list")
    }

    @Test
    fun `the logged rows of the plain list`() =
        assertLoggedPartOfTheList(Filter(), setOf("popular", "rare", "hard", "route", "masked"))

    @Test
    fun `a grade range leaves the logged climbs outside it out`() =
        assertLoggedPartOfTheList(Filter(minDiff = 10.0, maxDiff = 15.0), setOf("popular", "rare", "route", "masked"))

    @Test
    fun `ungraded climbs come with the list's own switch`() = assertLoggedPartOfTheList(
        Filter(showUngraded = true),
        setOf("popular", "rare", "hard", "ungraded", "route", "masked"),
    )

    @Test
    fun `the minimum of sends applies`() =
        assertLoggedPartOfTheList(Filter(minAsc = 10), setOf("popular", "hard", "route", "masked"))

    @Test
    fun `boulders and routes are told apart`() {
        assertLoggedPartOfTheList(Filter(type = ClimbTypeFilter.BOULDER), setOf("popular", "rare", "hard", "masked"))
        assertLoggedPartOfTheList(Filter(type = ClimbTypeFilter.ROUTE), setOf("route"))
    }

    @Test
    fun `a hold set the wall lacks hides its logged climbs too`() =
        assertLoggedPartOfTheList(Filter(hsmExcluded = 4L), setOf("popular", "rare", "hard", "route"))

    @Test
    fun `an empty grade range with the ungraded switch leaves only the ungraded`() =
        assertLoggedPartOfTheList(Filter(minDiff = 1.0, maxDiff = 0.0, showUngraded = true), setOf("ungraded"))

    @Test
    fun `an unlisted climb and a climb of another brand on the layout stay out`() {
        // Both are in the logbook, on the layout and at the angle, graded and with sends: every list above
        // would show them if a query forgot the listing or the brand. The other brand's row is a real one,
        // its own brand finds it.
        val ofItsBrand = repo.getBrowseMatchesAmongUuids(
            logbook, angle, layoutId, "tension", 0.0, 100.0, 0, ClimbTypeFilter.ALL,
        )
        assertEquals(listOf("other-brand"), ofItsBrand.map { it.uuid })
        assertEquals(emptySet<String>(), searchAmong("other-brand"))
        assertEquals(emptySet<String>(), searchAmong("unlisted"))
    }

    @Test
    fun `the wall size of the list leaves out the logged climbs that reach past it`() {
        repo.upsertProductSize(
            id = 5L, productId = 1L, name = "narrow",
            edgeLeft = -60L, edgeRight = 60L, edgeBottom = 0L, edgeTop = 120L,
            imageFilename = null, boardBrand = "kilter",
        )
        climb("fits", edges = listOf(-40L, 40L, 4L, 116L))
        climb("too-wide", edges = listOf(-80L, 80L, 4L, 116L))
        val log = logbook + listOf("fits", "too-wide")
        // The climbs of the plain list have no bounding box: they pass every size.
        val plain = setOf("popular", "rare", "hard", "route", "masked")

        assertEquals(plain + "fits" + "too-wide", among(Filter(), log))
        assertEquals(plain + "fits", among(Filter(), log, size = 5))
        assertEquals(pagedList(Filter(), size = 5) intersect log.toSet(), among(Filter(), log, size = 5))
        assertEquals(setOf("too-wide"), searchAmong("too-wide", uuids = log))
        assertEquals(emptySet<String>(), searchAmong("too-wide", uuids = log, size = 5))
        assertEquals(setOf("fits"), searchAmong("fits", uuids = log, size = 5))
        assertEquals(searchPaged("fits", size = 5) intersect log.toSet(), searchAmong("fits", uuids = log, size = 5))
    }

    @Test
    fun `a logbook longer than one uuid list is asked in parts and each row comes once`() {
        val long = (1..1200).map { "unknown-$it" } + logbook + logbook
        val rows = repo.getBrowseMatchesAmongUuids(long, angle, layoutId, "kilter", 0.0, 100.0, 0, ClimbTypeFilter.ALL)
        assertEquals(listOf("hard", "masked", "popular", "rare", "route"), rows.map { it.uuid }.sorted())
    }

    @Test
    fun `the uuid list drives both queries on a database without statistics`() {
        // Asked as plain `uuid IN` on the view, SQLite walked every listed climb once per uuid list; with
        // the list in front but the layout and the angle left to it, the stats of a whole (layout, angle)
        // slice: seconds on a large catalogue. Whatever the planner does with the rest, the climbs and
        // their stats must be looked up by uuid.
        val recording = Recording(driver)
        val recorded = BoardRepositoryImpl(
            BoardDatabase(recording, climbsAdapter = Climbs.Adapter(framesAdapter = framesAdapter)),
        )
        val uuids = (1..500).map { "unknown-$it" }
        recorded.getBrowseMatchesAmongUuids(uuids, angle, layoutId, "kilter", 0.0, 100.0, 0, ClimbTypeFilter.ALL)
        recorded.getSearchMatchesAmongUuids(uuids, "x", angle, layoutId, "kilter", ClimbTypeFilter.ALL)

        val asked = recording.asked.filter { "picked" in it.sql }
        assertEquals(2, asked.size)
        for (query in asked) {
            val plan = driver.executeQuery(
                null,
                "EXPLAIN QUERY PLAN ${query.sql}",
                { cursor ->
                    val steps = ArrayList<String>()
                    while (cursor.next().value) steps += cursor.getString(3).orEmpty()
                    QueryResult.Value(steps)
                },
                query.parameters,
                query.binders,
            ).value
            val walks = plan.filter { step ->
                val byUuid = "(uuid=?)" in step || "(climb_uuid=?" in step
                (step.startsWith("SCAN ") && !step.startsWith("SCAN picked")) ||
                    (step.startsWith("SEARCH ") && !byUuid && !step.startsWith("SEARCH ps "))
            }
            assertEquals(emptyList<String>(), walks, "not by uuid, in the plan\n${plan.joinToString("\n")}\n")
            assertTrue(plan.any { it.startsWith("SEARCH ") && "(uuid=?)" in it }, "no lookup by uuid in $plan")
        }
    }

    @Test
    fun `a name search keeps the grades and the sends it is limited to`() {
        // The letter is in the names of all climbs below, and not in "masked".
        fun among(grades: GradeRange?, sends: Int = 0) = repo.getSearchMatchesAmongUuids(
            logbook, "r", angle, layoutId, "kilter", ClimbTypeFilter.ALL, grades = grades, minAscensionists = sends,
        ).map { it.uuid }.toSet()
        fun all(grades: GradeRange?, sends: Int = 0) = repo.getAllSearchMatchingUuids(
            "r", angle, layoutId, "kilter", ClimbTypeFilter.ALL, grades = grades, minAscensionists = sends,
        ).toSet() intersect logbook.toSet()

        val expected = mapOf(
            (null to 0) to setOf("popular", "rare", "hard", "ungraded", "route"),
            (GradeRange(10.0, 15.0) to 0) to setOf("popular", "rare", "route"),
            (GradeRange(10.0, 15.0, withUngraded = true) to 0) to setOf("popular", "rare", "route", "ungraded"),
            (GradeRange(9999.0, -9999.0, withUngraded = true) to 0) to setOf("ungraded"),
            (null to 10) to setOf("popular", "hard", "route"),
            (GradeRange(10.0, 15.0) to 10) to setOf("popular", "route"),
        )
        for ((limits, uuids) in expected) {
            assertEquals(uuids, among(limits.first, limits.second), "$limits")
            assertEquals(uuids, all(limits.first, limits.second), "$limits, held against the match set")
        }
    }

    @Test
    fun `an empty logbook answers nothing`() {
        assertEquals(emptySet<String>(), among(Filter(), emptyList()))
        assertEquals(emptySet<String>(), searchAmong("popular", uuids = emptyList()))
    }

    // ── name search ──────────────────────────────────────────────────────────

    private fun searchAmong(
        query: String,
        type: ClimbTypeFilter = ClimbTypeFilter.ALL,
        hsmExcluded: Long = 0L,
        uuids: Collection<String> = logbook,
        size: Int = 0,
    ): Set<String> = repo.getSearchMatchesAmongUuids(
        uuids, query, angle, layoutId, "kilter", type, selProductSizeId = size, hsmExcludedMask = hsmExcluded,
    ).map { it.uuid }.toSet()

    private fun searchSet(
        query: String,
        type: ClimbTypeFilter = ClimbTypeFilter.ALL,
        hsmExcluded: Long = 0L,
    ): Set<String> = repo.getAllSearchMatchingUuids(
        query, angle, layoutId, "kilter", type, selProductSizeId = 0, hsmExcludedMask = hsmExcluded,
    ).toSet()

    /** The search list as the browser pages it for this order: the page query by sends. */
    private fun searchPaged(
        query: String,
        type: ClimbTypeFilter = ClimbTypeFilter.ALL,
        hsmExcluded: Long = 0L,
        size: Int = 0,
    ): Set<String> = repo.searchClimbsByName(
        query, angle, layoutId, "kilter",
        sortField = ClimbSortField.ASCENSIONISTS, sortDirection = SortDirection.DESC, limit = 500,
        climbType = type, selProductSizeId = size, hsmExcludedMask = hsmExcluded,
    ).map { it.uuid }.toSet()

    private fun assertLoggedPartOfTheSearch(
        query: String,
        expected: Set<String>,
        type: ClimbTypeFilter = ClimbTypeFilter.ALL,
        hsmExcluded: Long = 0L,
    ) {
        assertEquals(expected, searchAmong(query, type, hsmExcluded), query)
        assertEquals(
            searchSet(query, type, hsmExcluded) intersect logbook.toSet(),
            searchAmong(query, type, hsmExcluded),
            "$query, held against the match set",
        )
        assertEquals(
            searchPaged(query, type, hsmExcluded) intersect logbook.toSet(),
            searchAmong(query, type, hsmExcluded),
            "$query, held against the paged list",
        )
    }

    @Test
    fun `a name search finds logged climbs by name and by setter`() {
        // "popular" by its name, "hard" by its setter "popular-setter".
        assertLoggedPartOfTheSearch("popular", setOf("popular", "hard"))
    }

    @Test
    fun `a name search finds a logged climb without a grade as the search list does`() {
        assertLoggedPartOfTheSearch("ungraded", setOf("ungraded"))
    }

    @Test
    fun `a name search keeps the type and the hold sets of the list`() {
        assertLoggedPartOfTheSearch("route", emptySet(), type = ClimbTypeFilter.BOULDER)
        assertLoggedPartOfTheSearch("route", setOf("route"), type = ClimbTypeFilter.ROUTE)
        assertLoggedPartOfTheSearch("masked", emptySet(), hsmExcluded = 4L)
        assertLoggedPartOfTheSearch("masked", setOf("masked"))
    }

    @Test
    fun `a name search stays on its layout and angle and in the logbook`() {
        assertLoggedPartOfTheSearch("other", emptySet())
        assertEquals(setOf("never-logged"), searchSet("never-logged"))
        assertLoggedPartOfTheSearch("never-logged", emptySet())
    }

    /** Passes every query on and keeps what was asked, to ask SQLite afterwards how it runs it. */
    private class Recording(private val real: SqlDriver) : SqlDriver by real {
        class Asked(val sql: String, val parameters: Int, val binders: (SqlPreparedStatement.() -> Unit)?)

        val asked = ArrayList<Asked>()

        override fun <R> executeQuery(
            identifier: Int?,
            sql: String,
            mapper: (SqlCursor) -> QueryResult<R>,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<R> {
            asked += Asked(sql, parameters, binders)
            return real.executeQuery(identifier, sql, mapper, parameters, binders)
        }
    }
}
