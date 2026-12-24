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
import kotlin.test.assertTrue

/**
 * Brand-scoping regression for the heatmap + hold-search query
 * (getAllFramesForFilter) and the angle picker (getSupportedAnglesForLayout).
 * Aurora-family boards reuse Kilter's low layout-ids —
 * every board's Original layout is id 1 — so a layout-only query leaked Kilter
 * climbs into an Aurora board's heatmap and hold-search counts. Proves the
 * board_brand predicate isolates each board on the shared layout_id=1.
 *
 * Real in-memory SQLite (JdbcSqliteDriver), same harness as BoardLedMapTest.
 */
class HeatmapBrandScopeTest {

    private lateinit var dbFile: java.io.File
    private lateinit var driver: SqlDriver
    private lateinit var db: BoardDatabase
    private lateinit var repo: BoardRepositoryImpl

    private val framesAdapter = object : ColumnAdapter<String, ByteArray> {
        override fun decode(databaseValue: ByteArray): String = FramesBinaryCodec.decode(databaseValue)
        override fun encode(value: String): ByteArray = FramesBinaryCodec.encode(value)
    }

    @BeforeTest
    fun setUp() {
        val tmp = Files.createTempDirectory("cruxcoach-heatmap-scope-")
        dbFile = tmp.resolve("board.db").toFile()
        driver = JdbcSqliteDriver("jdbc:sqlite:${dbFile.absolutePath}")
        BoardDatabase.Schema.create(driver)
        db = BoardDatabase(driver, climbsAdapter = Climbs.Adapter(framesAdapter = framesAdapter))
        repo = BoardRepositoryImpl(db, driver)
    }

    @AfterTest
    fun tearDown() {
        driver.close()
        dbFile.delete()
        dbFile.parentFile?.delete()
    }

    /** A listed climb on (brand, layout 1) + a stats row at [angle] (layout_id is
     *  derived from the climb by upsertClimbStat). */
    private fun climb(uuid: String, brand: String, frames: String, angle: Long = 40L) {
        db.boardQueries.insertLocalDraft(
            uuid = uuid, layout_id = 1L, setter_username = "s", name = uuid,
            frames = frames, edge_left = 0L, edge_right = 144L, edge_bottom = 0L, edge_top = 156L,
            created_at = "2026-06-08T10:00:00Z", description = "", move_count = 1L,
            // FEAT-049: MoonBoard rows derive hsm on insert; a Kilter fixture has none.
            hsm = 0L,
            created_by_pubkey = "pk", frames_hash = "h-$uuid", board_brand = brand,
        )
        db.boardQueries.upsertClimbStat(
            climb_uuid = uuid, angle = angle,
            display_difficulty = 15.0, difficulty_average = 15.0,
            quality_average = null, ascensionist_count = 50L,
            benchmark_difficulty = null, fa_username = null, fa_at = null,
            official_kilter_difficulty = null,
        )
    }

    @Test
    fun heatmapFrames_areScopedToBoardBrand_onSharedLayout1() {
        climb("k1", "kilter", "p100r12p101r13")        // Kilter Original (layout 1)
        climb("g1", "grasshopper", "p300r12p301r13")   // Grasshopper (also layout 1)

        val gh = repo.getAllFramesForHeatmap(40, 1, "grasshopper", 0.0, 100.0, 0, ClimbTypeFilter.ALL)
        assertEquals(listOf("p300r12p301r13"), gh.map { it.frames }, "grasshopper heatmap must exclude Kilter climbs")

        val kil = repo.getAllFramesForHeatmap(40, 1, "kilter", 0.0, 100.0, 0, ClimbTypeFilter.ALL)
        assertEquals(listOf("p100r12p101r13"), kil.map { it.frames }, "kilter heatmap must exclude Grasshopper climbs")
    }

    @Test
    fun browseGeometryHydration_returnsOnlyRequestedFrames() {
        climb("q1", "quantum", "p100r12p101r13")
        climb("q2", "quantum", "p200r12p201r13")

        assertEquals(
            mapOf("q2" to "p200r12p201r13"),
            repo.getClimbFramesByUuids(listOf("q2", "missing")),
        )
    }

    @Test
    fun holdSearch_isScopedToBoardBrand_onSharedLayout1() {
        climb("k1", "kilter", "p100r12p101r13")
        climb("g1", "grasshopper", "p300r12p301r13")

        // Kilter's hold 100 must NOT leak into a Grasshopper hold-search, and v.v.
        assertEquals(
            setOf("g1"),
            repo.searchClimbUuidsByAllHolds(listOf("p300r"), 40, 1, "grasshopper", 0.0, 100.0, 0, ClimbTypeFilter.ALL),
        )
        assertTrue(
            repo.searchClimbUuidsByAllHolds(listOf("p100r"), 40, 1, "grasshopper", 0.0, 100.0, 0, ClimbTypeFilter.ALL).isEmpty(),
            "Kilter's hold must not match under the grasshopper brand",
        )
        assertEquals(
            setOf("k1"),
            repo.searchClimbUuidsByAllHolds(listOf("p100r"), 40, 1, "kilter", 0.0, 100.0, 0, ClimbTypeFilter.ALL),
        )
    }

    @Test
    fun allAnglesHeatmapFrames_dedupeAcrossAngles_andScopeToBrand() {
        // k1 has stats at TWO angles — the any-angle stats-sheet query must
        // return its frames ONCE (a JOIN would double-weight it) and must not
        // leak the same-layout Grasshopper climb.
        climb("k1", "kilter", "p100r12p101r13", angle = 25L)
        db.boardQueries.upsertClimbStat(
            climb_uuid = "k1", angle = 45L,
            display_difficulty = 16.0, difficulty_average = 16.0,
            quality_average = null, ascensionist_count = 3L,
            benchmark_difficulty = null, fa_username = null, fa_at = null,
            official_kilter_difficulty = null,
        )
        climb("g1", "grasshopper", "p300r12p301r13", angle = 40L)

        val kil = repo.getAllFramesForHeatmapAllAngles(1, "kilter", 0.0, 100.0, 0, ClimbTypeFilter.ALL)
        assertEquals(listOf("k1"), kil.map { it.uuid }, "one row per climb, no Grasshopper leak")

        val gh = repo.getAllFramesForHeatmapAllAngles(1, "grasshopper", 0.0, 100.0, 0, ClimbTypeFilter.ALL)
        assertEquals(listOf("g1"), gh.map { it.uuid })

        // The streamed read for the logbook heatmap hands over the same decoded frames, row by row.
        val streamed = mutableListOf<String>()
        repo.forEachFramesForHeatmapAllAngles(1, "kilter", 0.0, 100.0, 0, ClimbTypeFilter.ALL) { streamed += it }
        assertEquals(kil.map { it.frames }, streamed)
        assertEquals(listOf("p100r12p101r13"), streamed)
    }

    @Test
    fun supportedAngles_areScopedToBoardBrand_onSharedLayout1() {
        climb("k1", "kilter", "p100r12p101r13", angle = 25L)
        climb("k2", "kilter", "p102r12p103r13", angle = 70L)
        climb("g1", "grasshopper", "p300r12p301r13", angle = 40L)

        assertEquals(
            listOf(40),
            repo.getSupportedAnglesForLayout(1, "grasshopper"),
            "grasshopper angle picker must not union Kilter's angles on shared layout 1",
        )
        assertEquals(listOf(25, 70), repo.getSupportedAnglesForLayout(1, "kilter"))
    }
}
