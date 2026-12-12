package com.cruxcoach.android.data

import app.cash.sqldelight.ColumnAdapter
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.cruxcoach.data.repository.BoardRepositoryImpl
import com.cruxcoach.data.repository.ClimbTypeFilter
import com.cruxcoach.db.board.BoardDatabase
import com.cruxcoach.db.board.Climbs
import com.cruxcoach.domain.board.FramesBinaryCodec
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The "among uuids" queries behind the board browser's "not climbed for long" order.
 *
 * That order shows the logged climbs of the list apart from the never logged ones, so the query that
 * fetches them must answer exactly the rows of the browse (or search) match set that are in the logbook:
 * a row more and a climb shows that the list's filters exclude, a row less and a logged climb is gone
 * from the list. Every case is therefore also held against the match set itself,
 * [BoardRepositoryImpl.getAllBrowseMatchingUuids] / [BoardRepositoryImpl.getAllSearchMatchingUuids].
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
    )

    @BeforeTest
    fun setUp() {
        val tmp = Files.createTempDirectory("cruxcoach-among-uuids-")
        dbFile = tmp.resolve("board.db").toFile()
        driver = JdbcSqliteDriver("jdbc:sqlite:${dbFile.absolutePath}")
        BoardDatabase.Schema.create(driver)
        db = BoardDatabase(driver, climbsAdapter = Climbs.Adapter(framesAdapter = framesAdapter))
        repo = BoardRepositoryImpl(db)

        climb("popular", ascents = 500L)
        climb("rare", ascents = 2L)
        climb("hard", difficulty = 24.0, setter = "popular-setter")
        climb("ungraded", difficulty = null, ascents = 0L)
        climb("route", framesCount = 3L)
        climb("masked", hsm = 4L)
        climb("other-layout", layout = 7)
        climb("other-angle", statAngle = 25)
        climb("never-logged")
    }

    @AfterTest
    fun tearDown() {
        driver.close()
        dbFile.delete()
        dbFile.parentFile?.delete()
    }

    /** A listed Kilter climb with a stats row at [statAngle]; by default graded 12, 50 sends, a boulder. */
    private fun climb(
        uuid: String,
        difficulty: Double? = 12.0,
        ascents: Long = 50L,
        framesCount: Long = 1L,
        hsm: Long = 0L,
        layout: Int = layoutId,
        statAngle: Int = angle,
        setter: String = "s",
    ) {
        db.boardQueries.insertClimbRow(
            uuid = uuid,
            layout_id = layout.toLong(),
            setter_username = setter,
            name = uuid,
            frames = "p100r12p101r14",
            frames_count = framesCount,
            is_listed = 1L,
            edge_left = null, edge_right = null, edge_bottom = null, edge_top = null,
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

    private data class Filter(
        val minDiff: Double = 0.0,
        val maxDiff: Double = 100.0,
        val minAsc: Int = 0,
        val type: ClimbTypeFilter = ClimbTypeFilter.ALL,
        val hsmExcluded: Long = 0L,
        val showUngraded: Boolean = false,
    )

    private fun among(f: Filter, uuids: Collection<String> = logbook): Set<String> =
        repo.getBrowseMatchesAmongUuids(
            uuids, angle, layoutId, "kilter", f.minDiff, f.maxDiff, f.minAsc, f.type,
            selProductSizeId = 0, hsmExcludedMask = f.hsmExcluded, showUngraded = f.showUngraded,
        ).map { it.uuid }.toSet()

    private fun matchSet(f: Filter): Set<String> = repo.getAllBrowseMatchingUuids(
        angle, layoutId, "kilter", f.minDiff, f.maxDiff, f.minAsc, f.type,
        selProductSizeId = 0, hsmExcludedMask = f.hsmExcluded, showUngraded = f.showUngraded,
    ).toSet()

    private fun assertLoggedPartOfTheList(f: Filter, expected: Set<String>) {
        assertEquals(expected, among(f), "$f")
        assertEquals(matchSet(f) intersect logbook.toSet(), among(f), "$f, held against the match set")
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
    fun `a logbook longer than one uuid list is asked in parts and each row comes once`() {
        val long = (1..1200).map { "unknown-$it" } + logbook + logbook
        val rows = repo.getBrowseMatchesAmongUuids(long, angle, layoutId, "kilter", 0.0, 100.0, 0, ClimbTypeFilter.ALL)
        assertEquals(listOf("hard", "masked", "popular", "rare", "route"), rows.map { it.uuid }.sorted())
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
    ): Set<String> = repo.getSearchMatchesAmongUuids(
        uuids, query, angle, layoutId, "kilter", type, selProductSizeId = 0, hsmExcludedMask = hsmExcluded,
    ).map { it.uuid }.toSet()

    private fun searchSet(
        query: String,
        type: ClimbTypeFilter = ClimbTypeFilter.ALL,
        hsmExcluded: Long = 0L,
    ): Set<String> = repo.getAllSearchMatchingUuids(
        query, angle, layoutId, "kilter", type, selProductSizeId = 0, hsmExcludedMask = hsmExcluded,
    ).toSet()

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
}
