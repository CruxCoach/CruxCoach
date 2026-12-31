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
import com.cruxcoach.data.repository.ClimbWithStats
import com.cruxcoach.data.repository.GradeRange
import com.cruxcoach.data.repository.SortDirection
import com.cruxcoach.db.board.BoardDatabase
import com.cruxcoach.db.board.Climbs
import com.cruxcoach.domain.board.FramesBinaryCodec
import java.nio.file.Files
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The lists, counts and searches of a large board take different ways through the database than those of a small one.
 * Whatever the way, they have to give what a plain filter and sort over all climbs gives. Real SQLite.
 */
class BrowseListsTest {

    private class Row(
        val uuid: String, val brand: String, val layout: Int, val name: String, val setter: String?, val frames: Int,
        val listed: Boolean, val deleted: Boolean, val hsm: Long, val edges: List<Long>?, val created: String?, val moves: Long,
        val angle: Int, val grade: Double?, val quality: Double?, val sends: Long, val benchmark: Double?,
    )

    private lateinit var dbFile: java.io.File
    private lateinit var driver: Recording
    private lateinit var db: BoardDatabase
    private lateinit var repo: BoardRepositoryImpl
    private val rows = ArrayList<Row>()

    private val framesAdapter = object : ColumnAdapter<String, ByteArray> {
        override fun decode(databaseValue: ByteArray): String = FramesBinaryCodec.decode(databaseValue)
        override fun encode(value: String): ByteArray = FramesBinaryCodec.encode(value)
    }

    @BeforeTest
    fun setUp() {
        dbFile = Files.createTempDirectory("cruxcoach-browse-lists-").resolve("board.db").toFile()
        driver = Recording(JdbcSqliteDriver("jdbc:sqlite:${dbFile.absolutePath}"))
        BoardDatabase.Schema.create(driver)
        db = BoardDatabase(driver, Climbs.Adapter(framesAdapter = framesAdapter))
        repo = BoardRepositoryImpl(db, driver)

        val random = Random(26)
        // The newest 24,000 Kilter climbs have no stats at 40°, so a list by date at 40° has to look far back.
        repeat(44_000) { i -> rows += climb(random, "kilter", i, if (i < 20_000) WIDE else ELSEWHERE) }
        repeat(400) { i -> rows += climb(random, "kilter", 50_000 + i, NARROW) }
        // On Kilter's layout id.
        repeat(300) { i -> rows += climb(random, "grasshopper", i, if (i % 2 == 0) WIDE else NARROW) }
        store()
    }

    @AfterTest
    fun tearDown() {
        driver.close()
        dbFile.parentFile?.deleteRecursively()
    }

    private fun climb(random: Random, brand: String, number: Int, angle: Int): Row {
        fun chance(percent: Int) = random.nextInt(100) < percent
        val left = random.nextLong(0, 60)
        val word = WORDS[random.nextInt(WORDS.size)]
        // A deleted climb is never a listed one.
        val deleted = chance(3)
        return Row(
            uuid = "$brand-$number", brand = brand, layout = 1,
            name = when {
                number % 300 == 0 -> "$word granite $number"
                number % 301 == 0 -> "$word 50% off_$number"
                chance(50) -> "$word $number"
                else -> word
            },
            setter = if (chance(5)) null else "setter ${random.nextInt(40)}",
            frames = if (chance(5)) 3 else 1,
            listed = !chance(3) && !deleted, deleted = deleted,
            hsm = listOf(0L, 1L, 2L, 3L, 8L).random(random),
            edges = if (chance(10)) null else listOf(left, left + 60 + random.nextLong(0, 30), random.nextLong(0, 20), 100 + random.nextLong(0, 60)),
            created = if (chance(5)) null else "20%02d-01-02".format(10 + number * 15 / 50_500),
            moves = random.nextLong(0, 15),
            angle = angle,
            grade = if (chance(8)) null else 10 + random.nextInt(0, 200) / 10.0,
            quality = if (chance(10)) null else random.nextInt(10, 31) / 10.0,
            sends = if (chance(40)) 0 else random.nextLong(0, 3_000),
            benchmark = if (chance(3)) 20.0 else null,
        )
    }

    /** In one transaction: outside of one, the driver opens the file anew for every statement. */
    private fun store() = db.transaction {
        for (row in rows) {
            driver.execute(
                1,
                "INSERT INTO climbs(uuid, board_brand, layout_id, name, setter_username, frames, frames_count, is_listed, " +
                    "is_deleted, hsm, edge_left, edge_right, edge_bottom, edge_top, created_at, move_count) " +
                    "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                16,
            ) {
                bindString(0, row.uuid); bindString(1, row.brand); bindLong(2, row.layout.toLong())
                bindString(3, row.name); bindString(4, row.setter); bindBytes(5, FRAMES); bindLong(6, row.frames.toLong())
                bindLong(7, if (row.listed) 1 else 0); bindLong(8, if (row.deleted) 1 else 0); bindLong(9, row.hsm)
                repeat(4) { bindLong(10 + it, row.edges?.get(it)) }
                bindString(14, row.created); bindLong(15, row.moves)
            }
            driver.execute(
                2,
                "INSERT INTO climb_stats(climb_uuid, angle, layout_id, difficulty_average, quality_average, " +
                    "ascensionist_count, benchmark_difficulty) VALUES (?,?,?,?,?,?,?)",
                7,
            ) {
                bindString(0, row.uuid); bindLong(1, row.angle.toLong()); bindLong(2, row.layout.toLong())
                bindDouble(3, row.grade); bindDouble(4, row.quality); bindLong(5, row.sends); bindDouble(6, row.benchmark)
            }
        }
        run("INSERT INTO product_sizes VALUES ('kilter', 7, 1, 'small', 10, 120, 0, 140, NULL), ('grasshopper', 7, 1, 'any', -9, 999, -9, 999, NULL)")
    }

    private data class Filter(
        val brand: String = "kilter", val angle: Int = WIDE, val min: Double = 0.0, val max: Double = 100.0,
        val ungraded: Boolean = false, val minSends: Int = 0, val type: ClimbTypeFilter = ClimbTypeFilter.ALL,
        val size: Int = 0, val mask: Long = 0, val text: String? = null, val anyGrade: Boolean = text != null,
    ) {
        val grades = if (anyGrade) null else GradeRange(min, max, ungraded)
    }

    private fun matches(f: Filter, benchmark: Boolean = false): List<Row> = rows.filter { row ->
        val size = if (f.brand == "kilter") listOf(10L, 120L, 0L, 140L) else listOf(-9L, 999L, -9L, 999L)
        row.brand == f.brand && row.angle == f.angle && row.listed && !row.deleted &&
            row.frames in f.type.minFrames()..f.type.maxFrames() && (row.hsm and f.mask) == 0L &&
            (f.size == 0 || row.edges == null || row.edges.let { it[0] > size[0] && it[1] < size[1] && it[2] > size[2] && it[3] < size[3] }) &&
            (!benchmark || row.benchmark != null) &&
            (f.text == null || row.name.contains(f.text, ignoreCase = true) || row.setter?.contains(f.text, ignoreCase = true) == true) &&
            row.sends >= f.minSends && (f.anyGrade || row.grade?.let { it in f.min..f.max } ?: f.ungraded)
    }

    private fun page(f: Filter, sort: ClimbSortField, direction: SortDirection, limit: Int, offset: Int): List<ClimbWithStats> =
        if (f.text != null) {
            repo.searchClimbsByName(f.text, f.angle, 1, f.brand, sort, direction, limit, offset, f.type, f.size, f.mask, f.grades, f.minSends)
        } else {
            repo.searchClimbsSorted(
                f.angle, 1, f.brand, f.min, f.max, f.minSends, sort, direction, limit, offset, f.type, f.size, f.mask, f.ungraded,
            )
        }

    private fun count(f: Filter): Long =
        if (f.text != null) repo.countSearchClimbs(f.text, f.angle, 1, f.brand, f.type, f.size, f.mask, f.grades, f.minSends)
        else repo.countFilteredClimbs(f.angle, 1, f.brand, f.min, f.max, f.minSends, f.type, f.size, f.mask, f.ungraded)

    private fun countBenchmarks(f: Filter): Long =
        if (f.text != null) repo.countBenchmarkSearchClimbs(f.text, f.angle, 1, f.brand, f.type, f.size, f.mask, f.grades, f.minSends)
        else repo.countBenchmarkFilteredClimbs(f.angle, 1, f.brand, f.min, f.max, f.minSends, f.type, f.size, f.mask, f.ungraded)

    private fun uuids(f: Filter): List<String> =
        if (f.text != null) repo.getAllSearchMatchingUuids(f.text, f.angle, 1, f.brand, f.type, f.size, f.mask, f.grades, f.minSends)
        else repo.getAllBrowseMatchingUuids(f.angle, 1, f.brand, f.min, f.max, f.minSends, f.type, f.size, f.mask, f.ungraded)

    private val filters: List<Filter> = listOf(WIDE, NARROW).flatMap { angle ->
        listOf(
            Filter(angle = angle),
            Filter(angle = angle, ungraded = true),
            Filter(angle = angle, min = 9999.0, max = -9999.0, ungraded = true),
            Filter(angle = angle, min = 14.0, max = 22.5, minSends = 5, type = ClimbTypeFilter.BOULDER, size = 7, mask = 2),
            Filter(angle = angle, text = "a"),
            Filter(angle = angle, text = "GRANITE"),
            Filter(angle = angle, text = "50% off_", size = 7, mask = 8),
            Filter(angle = angle, text = "no such climb"),
            Filter(angle = angle, text = "a", min = 14.0, max = 22.5, minSends = 5, anyGrade = false),
            Filter(angle = angle, text = "granite", min = 14.0, max = 22.5, anyGrade = false),
            Filter(angle = angle, text = "a", min = 9999.0, max = -9999.0, ungraded = true, anyGrade = false),
            Filter(angle = angle, text = "granite", minSends = 1_500),
        )
    } + Filter(brand = "grasshopper") + Filter(brand = "grasshopper", text = "e", size = 7)

    /** What a sort goes by. Null is an unknown value, which comes last in both directions. */
    private val keys: Map<ClimbSortField, (Row) -> Comparable<*>?> = mapOf(
        ClimbSortField.ASCENSIONISTS to { row -> row.sends },
        ClimbSortField.DIFFICULTY to { row -> row.grade },
        ClimbSortField.QUALITY to { row -> row.quality },
        ClimbSortField.QUALITY_SENDS to { row -> row.sends * (row.quality ?: 0.0) },
        ClimbSortField.NAME to { row -> row.name.lowercase() },
        ClimbSortField.NEWEST to { row -> row.created },
        ClimbSortField.HOLDS to { row -> row.moves },
    )

    @Test
    fun `every order of every filter is that of a plain sort, page after page`() {
        val byUuid = rows.associateBy { it.uuid }
        for (f in filters) {
            val expected = matches(f)
            for ((sort, key) in keys) for (direction in SortDirection.entries) {
                val what = "$sort $direction, $f"
                val wanted = expected.map(key).sortedWith { a, b ->
                    @Suppress("UNCHECKED_CAST")
                    when {
                        a == null || b == null -> compareValues(a == null, b == null)
                        direction == SortDirection.ASC -> (a as Comparable<Any>).compareTo(b)
                        else -> (b as Comparable<Any>).compareTo(a)
                    }
                }
                val pages = (0..2).map { page(f, sort, direction, PAGE, it * PAGE) }
                val listed = pages.flatten().map { byUuid.getValue(it.uuid) }
                assertEquals(wanted.take(3 * PAGE), listed.map(key), what)
                assertEquals(listed.size, listed.distinct().size, "a climb twice: $what")
                assertTrue(expected.containsAll(listed), "a climb that does not match: $what")
            }
        }
    }

    @Test
    fun `counts and whole sets are those of a plain filter`() {
        for (f in filters) {
            val expected = matches(f)
            assertEquals(expected.size.toLong(), count(f), "$f")
            assertEquals(matches(f, benchmark = true).size.toLong(), countBenchmarks(f), "benchmarks, $f")
            val uuids = uuids(f)
            assertEquals(expected.size, uuids.size, "$f")
            assertEquals(expected.map { it.uuid }.toSet(), uuids.toSet(), "$f")
        }
        assertTrue(matches(filters[0]).size > 4_000 && matches(Filter(angle = NARROW)).size in 1..400)
    }

    @Test
    fun `a random page comes from the filter and holds no climb twice`() {
        for (f in filters) {
            val expected = matches(f).map { it.uuid }.toSet()
            val page = page(f, ClimbSortField.RANDOM, SortDirection.DESC, PAGE, 0).map { it.uuid }
            assertEquals(minOf(PAGE, expected.size), page.distinct().size, "$f")
            assertTrue(expected.containsAll(page), "$f")
        }
        // Where the page starts is not for SQLite to draw: before 3.35 it draws anew at every mention, of a WITH too.
        assertTrue(driver.asked.none { "RANDOM()" in it.sql.replace("ORDER BY RANDOM()", "") })
    }

    @Test
    fun `a size the database does not know fits nothing`() {
        val f = Filter(size = 99)
        assertEquals(emptyList(), page(f, ClimbSortField.NAME, SortDirection.ASC, PAGE, 0))
        assertEquals(0L, count(f))
        assertEquals(emptyList(), uuids(f.copy(text = "a")))
    }

    @Test
    fun `the holds of a hold search are those of the climbs in the list`() {
        for (f in filters.filter { it.text == null && !it.ungraded }) {
            val found = ArrayList<String>()
            repo.forEachFramesForHeatmap(f.angle, 1, f.brand, f.min, f.max, f.minSends, f.type, f.size, f.mask) { uuid, frames ->
                assertEquals("p100r12p200r13p300r14", frames)
                found += uuid
            }
            assertEquals(matches(f).map { it.uuid }.sorted(), found.sorted(), "$f")
        }
    }

    /** Android runs a query again from its start for every 2 MB of its result, so a large one is read in parts. */
    @Test
    fun `no query gives the frames of more climbs than fit into one piece`() {
        driver.asked.clear()
        var found = 0
        repo.forEachFramesForHeatmap(WIDE, 1, "kilter", 0.0, 100.0, 0, ClimbTypeFilter.ALL, 0, 0L) { _, _ -> found++ }
        assertEquals(matches(Filter()).size, found)
        val parts = driver.asked.filter { "c.frames" in it.sql }
        assertTrue(parts.size > 4 && parts.all { it.rows <= 8_000 }, parts.joinToString { "${it.rows}" })
        for (part in parts) assertTrue(driver.plan(part).none { "TEMP B-TREE" in it }, driver.plan(part).joinToString("\n"))
    }

    /**
     * Two random reads per climb of an angle are what made these lists slow. So a wide filter may look climbs up by
     * uuid only behind an order that stops at a full page, or else read the board's climbs in the order of the file.
     */
    @Test
    fun `a wide filter never looks up its climbs one by one before it sorts or counts them`() {
        for (statistics in listOf(false, true)) {
            if (statistics) run("ANALYZE")
            // Without a grade there are few.
            for (f in filters.filter { it.angle == WIDE && it.brand == "kilter" && it.min < it.max }) {
                for (sort in keys.keys) for (direction in SortDirection.entries) {
                    checkPlans("$sort $direction, $f, statistics: $statistics") { page(f, sort, direction, PAGE, 0) }
                }
                checkPlans("count, $f, statistics: $statistics") { count(f) }
                checkPlans("set, $f, statistics: $statistics") { uuids(f) }
            }
            checkPlans("holds") { repo.getAllFramesForHeatmap(WIDE, 1, "kilter", 0.0, 100.0, 0, ClimbTypeFilter.ALL) }
        }
    }

    private fun checkPlans(what: String, block: () -> Unit) {
        driver.asked.clear()
        block()
        for (query in driver.asked.toList()) {
            val plan = driver.plan(query)
            val shown = "$what\n${query.sql}\n${plan.joinToString("\n")}\n"
            for (step in plan) {
                // The name of a subquery too, which is read as it comes.
                val climbs = Regex("^(SCAN|SEARCH) (TABLE climbs AS )?c\\b").containsMatchIn(step) &&
                    !(step == "SCAN c" && "CO-ROUTINE c" in plan)
                val stats = Regex("^(SCAN|SEARCH) (TABLE climb_stats AS )?cs\\b").containsMatchIn(step)
                if (climbs) assertTrue("idx_climbs_board_brand" in step || "idx_climbs_brand_deleted_name_nocase" in step || "(uuid=?)" in step, shown)
                if (stats) assertTrue("COVERING INDEX" in step || "(climb_uuid=? AND angle=?" in step, shown)
            }
            // From an angle's stats to its climbs: only as far as a limited stretch goes.
            val stats = plan.indexOfFirst { "COVERING INDEX" in it && Regex("\\bcs\\b").containsMatchIn(it) }
            val climbs = plan.indexOfFirst { "(uuid=?)" in it }
            assertTrue(stats < 0 || climbs < stats || "LIMIT" in query.sql, shown)
            assertTrue(!Regex("^SELECT .* FROM \\(SELECT c.uuid FROM climb_stats cs CROSS JOIN").containsMatchIn(query.sql), shown)
        }
    }

    private fun run(sql: String) { driver.execute(null, sql, 0) }

    /** Passes every query on and keeps what was asked, to ask SQLite afterwards how it runs it. */
    private class Recording(private val real: SqlDriver) : SqlDriver by real {
        class Asked(val sql: String, val parameters: Int, val binders: (SqlPreparedStatement.() -> Unit)?) {
            var rows = 0
        }

        val asked = ArrayList<Asked>()

        fun plan(query: Asked): List<String> = real.executeQuery(null, "EXPLAIN QUERY PLAN ${query.sql}", { cursor ->
            val steps = ArrayList<String>()
            while (cursor.next().value) steps += cursor.getString(3).orEmpty()
            QueryResult.Value(steps)
        }, query.parameters, query.binders).value

        override fun <R> executeQuery(
            identifier: Int?,
            sql: String,
            mapper: (SqlCursor) -> QueryResult<R>,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<R> {
            val query = Asked(sql, parameters, binders).also { asked += it }
            return real.executeQuery(identifier, sql, { cursor -> mapper(Counting(cursor, query)) }, parameters, binders)
        }
    }

    private class Counting(private val real: SqlCursor, private val query: Recording.Asked) : SqlCursor by real {
        override fun next(): QueryResult<Boolean> = real.next().also { if (it.value) query.rows++ }
    }

    private companion object {
        const val WIDE = 40
        const val NARROW = 70
        const val ELSEWHERE = 25
        const val PAGE = 30
        val FRAMES: ByteArray = FramesBinaryCodec.encode("p100r12p200r13p300r14")
        val WORDS = listOf("Crimp", "apex", "Zebra", "zenith", "Moss", "banana", "Blue Line", "ember", "Ohm", "igloo")
    }
}
