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
import com.cruxcoach.data.repository.RelayLookupIndex
import com.cruxcoach.data.repository.SortDirection
import com.cruxcoach.db.board.BoardDatabase
import com.cruxcoach.db.board.Climbs
import com.cruxcoach.domain.board.FramesBinaryCodec
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Queries that name a brand must not walk its whole catalogue.
 *
 * An index that begins with the brand and has no statistics looks to SQLite like ten climbs per brand. The
 * relay lookup index was such a one from the first shared board on: a Tension climb page took 30 s to open.
 * Real SQLite with two large brands and the small ones that share Kilter's layout id.
 */
class BrandQueryPlanTest {

    private lateinit var dbFile: java.io.File
    private lateinit var driver: Recording
    private lateinit var repo: BoardRepositoryImpl

    private val framesAdapter = object : ColumnAdapter<String, ByteArray> {
        override fun decode(databaseValue: ByteArray): String = FramesBinaryCodec.decode(databaseValue)
        override fun encode(value: String): ByteArray = FramesBinaryCodec.encode(value)
    }

    @BeforeTest
    fun setUp() {
        dbFile = Files.createTempDirectory("cruxcoach-brand-plan-").resolve("board.db").toFile()
        driver = Recording(JdbcSqliteDriver("jdbc:sqlite:${dbFile.absolutePath}"))
        BoardDatabase.Schema.create(driver)
        repo = BoardRepositoryImpl(BoardDatabase(driver, Climbs.Adapter(framesAdapter = framesAdapter)), driver)

        climbs("kilter", layout = 1, count = 25_000, angles = listOf(0, 20, 40, 70))
        climbs("kilter", layout = 8, count = 5_100, angles = listOf(20, 45))
        climbs("tension", layout = 9, count = 25_000, angles = listOf(20, 40))
        climbs("tension", layout = 10, count = 5_100, angles = listOf(30, 40, 65))
        // On Kilter's layout id: with an angle of its own, with some of Kilter's, with one single angle.
        climbs("grasshopper", layout = 1, count = 300, angles = listOf(-5, 20, 40))
        climbs("touchstone", layout = 1, count = 40, angles = listOf(35, 40))
        climbs("decoy", layout = 1, count = 3, angles = listOf(45))
        climbs("decoy", layout = 2, count = 50, angles = listOf(0, 65))
        // Stats that name another layout than their climb, stats without a climb, a climb without stats.
        run("UPDATE climb_stats SET layout_id = 0 WHERE climb_uuid = 'kilter-1-7'")
        run("INSERT INTO climb_stats(climb_uuid, angle, layout_id) VALUES ('nobody', 55, 1), ('nobody else', 55, 10)")
        run("INSERT INTO climbs(uuid, layout_id, name, frames, board_brand) VALUES ('bare', 3, 'bare', x'00', 'soill')")
    }

    @AfterTest
    fun tearDown() {
        driver.close()
        dbFile.parentFile?.deleteRecursively()
    }

    @Test
    fun `the angles of every brand and layout are those of the former query`() {
        val brands = listOf("kilter", "tension", "grasshopper", "touchstone", "decoy", "soill", "moonboard")
        val answers = brands.flatMap { brand ->
            listOf(0, 1, 2, 3, 8, 9, 10, 99).map { layout ->
                val angles = repo.getSupportedAnglesForLayout(layout, brand)
                assertEquals(formerAngles(layout, brand), angles, "$brand on layout $layout")
                angles
            }
        }
        assertEquals(9, answers.count { it.isNotEmpty() })
        assertEquals(listOf(30, 40, 65), repo.getSupportedAnglesForLayout(10, "tension"))
        assertEquals(listOf(-5, 20, 40), repo.getSupportedAnglesForLayout(1, "grasshopper"))
        assertEquals(listOf(45), repo.getSupportedAnglesForLayout(1, "decoy"))
    }

    @Test
    fun `the angles never cost a walk through the climbs, whatever the statistics say`() {
        val states = listOf<Pair<String, () -> Unit>>(
            "no statistics" to {},
            "relay index without any statistics" to { run(RelayLookupIndex.CREATE_SQL) },
            "all statistics" to { run("ANALYZE") },
            "no statistics of the relay index" to { forgetStatistics("idx_climbs_relay_lookup") },
            "no statistics of any brand index" to {
                forgetStatistics("idx_climbs_board_brand")
                forgetStatistics("idx_climbs_brand_deleted_name_nocase")
            },
            "statistics from when there was one brand" to {
                run("ANALYZE")
                run("UPDATE sqlite_stat1 SET stat = '30100 30100' WHERE idx = 'idx_climbs_board_brand'")
                run("UPDATE sqlite_stat1 SET stat = '30100 30100 30100 1' WHERE idx = 'idx_climbs_brand_deleted_name_nocase'")
                run("UPDATE sqlite_stat1 SET stat = '30100 30100 30100 100' WHERE idx = 'idx_climbs_relay_lookup'")
            },
        )
        for ((state, enter) in states) {
            enter()
            for ((brand, layout) in listOf("tension" to 10, "kilter" to 1, "touchstone" to 1, "grasshopper" to 1)) {
                val plan = planOf { repo.getSupportedAnglesForLayout(layout, brand) }
                val walks = plan.filter { step ->
                    val readsClimbs = Regex("^(SCAN|SEARCH) (climbs|c|b)\\b").containsMatchIn(step)
                    val byIdOnly = "(uuid=?)" in step || "(rowid=?)" in step || "COVERING INDEX" in step
                    val readsAllStats = Regex("^SCAN (climb_stats|cs)\\b").containsMatchIn(step)
                    (readsClimbs && !byIdOnly) || readsAllStats
                }
                assertEquals(emptyList(), walks, "$state, $brand, in the plan\n${plan.joinToString("\n")}\n")
            }
        }
    }

    @Test
    fun `sharing a board leaves the lists on their own index`() {
        run("ANALYZE")
        val before = listPlan()
        val byBrand = Regex("^SEARCH (climbs|c)\\b.*\\(board_brand=\\?")
        assertFalse(before.any { byBrand.containsMatchIn(it) }, "starts at the brand: $before")
        assertTrue(repo.ensureRelayLookupIndex())
        assertEquals(before, listPlan())
        assertTrue(hasStatistics("idx_climbs_relay_lookup"))
        assertTrue(hasStatistics("idx_climb_stats_browse"), "the other statistics stay")
    }

    @Test
    fun `an index that was left without statistics gets them once`() {
        run("ANALYZE")
        val before = listPlan()
        run(RelayLookupIndex.CREATE_SQL)
        assertTrue(listPlan().any { "idx_climbs_relay_lookup (board_brand=?" in it }, "the fault this is about")

        val ran = ArrayList<String>()
        val heal = { RelayLookupIndex.addMissingStatistics(::isTrue) { ran += it; run(it) } }
        heal()
        assertEquals(before, listPlan())
        heal()
        assertEquals(1, ran.size)
    }

    @Test
    fun `without any statistics the relay index gets none either`() {
        val before = listPlan()
        assertTrue(repo.ensureRelayLookupIndex())
        assertEquals(before, listPlan())

        // Statistics of other tables only: still nothing to go by for the brands.
        run("ANALYZE placements")
        assertTrue(repo.ensureRelayLookupIndex())
        assertFalse(hasStatistics("idx_climbs_relay_lookup"))
    }

    /** A list sorted by grade, which has no index of its own to hold on to. */
    private fun listPlan(): List<String> = planOf {
        repo.searchClimbsSorted(
            angle = 40, layoutId = 10, boardBrand = "tension", minDifficulty = 0.0, maxDifficulty = 100.0,
            minAscensionists = 0, sortField = ClimbSortField.DIFFICULTY, sortDirection = SortDirection.DESC,
            limit = 50, offset = 0, climbType = ClimbTypeFilter.ALL, selProductSizeId = 0, hsmExcludedMask = 0L,
            showUngraded = true,
        )
    }

    /** [count] climbs of [brand], each with stats at one of [angles] in turn. */
    private fun climbs(brand: String, layout: Int, count: Int, angles: List<Int>) {
        val angle = angles.withIndex().joinToString(" ", "CASE n % ${angles.size} ", " END") { (i, a) -> "WHEN $i THEN $a" }
        val numbers = "WITH RECURSIVE numbers(n) AS (SELECT 1 UNION ALL SELECT n + 1 FROM numbers WHERE n < $count) "
        run(
            "INSERT INTO climbs(uuid, layout_id, name, frames, board_brand) $numbers" +
                "SELECT '$brand-$layout-' || n, $layout, 'climb ' || n, x'00', '$brand' FROM numbers",
        )
        run(
            "INSERT INTO climb_stats(climb_uuid, angle, difficulty_average, ascensionist_count, layout_id) $numbers" +
                "SELECT '$brand-$layout-' || n, $angle, 10 + n % 15, n % 400, $layout FROM numbers",
        )
    }

    /** The query up to 0.2.5. */
    private fun formerAngles(layout: Int, brand: String): List<Int> = ask(
        """WITH layout_angles AS (SELECT DISTINCT angle FROM climb_stats WHERE layout_id = $layout)
           SELECT la.angle FROM layout_angles la
           WHERE EXISTS (
               SELECT 1 FROM climbs c INNER JOIN climb_stats cs ON cs.climb_uuid = c.uuid
               WHERE c.board_brand = '$brand' AND cs.layout_id = $layout AND cs.angle = la.angle LIMIT 1
           )
           ORDER BY la.angle""",
    ).map { it.toInt() }

    private fun run(sql: String) {
        driver.execute(null, sql, 0).value
    }

    private fun ask(sql: String): List<Long> = driver.executeQuery(null, sql, { cursor ->
        val out = ArrayList<Long>()
        while (cursor.next().value) out += cursor.getLong(0)!!
        QueryResult.Value(out)
    }, 0).value

    private fun isTrue(sql: String): Boolean = ask(sql).single() == 1L

    private fun hasStatistics(index: String): Boolean =
        isTrue("SELECT EXISTS(SELECT 1 FROM sqlite_master WHERE name = 'sqlite_stat1')") &&
            isTrue("SELECT EXISTS(SELECT 1 FROM sqlite_stat1 WHERE idx = '$index')")

    private fun forgetStatistics(index: String) = run("DELETE FROM sqlite_stat1 WHERE idx = '$index'")

    /** How SQLite runs the queries [block] asks. */
    private fun planOf(block: () -> Unit): List<String> {
        driver.asked.clear()
        block()
        return driver.asked.toList().flatMap { query ->
            driver.executeQuery(null, "EXPLAIN QUERY PLAN ${query.sql}", { cursor ->
                val steps = ArrayList<String>()
                while (cursor.next().value) steps += cursor.getString(3).orEmpty()
                QueryResult.Value(steps)
            }, query.parameters, query.binders).value
        }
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
