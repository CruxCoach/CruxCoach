package com.cruxcoach.data.repository

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import com.cruxcoach.domain.board.FramesBinaryCodec
import kotlin.random.Random

/** The climbs a list or a count is about. All of them are listed climbs of one board layout with stats at [angle]. */
internal class BrowseScope(
    val angle: Int,
    val layoutId: Int,
    val boardBrand: String,
    val climbType: ClimbTypeFilter,
    val hsmExcludedMask: Long,
    /** The product size every climb has to fit on, null for any size. */
    val size: BoardSize?,
    /** Null for any grade and none: a text search while no grades are chosen. */
    val grades: GradeRange?,
    val minAscensionists: Int = 0,
    val benchmarkOnly: Boolean = false,
    /** Part of the climb's name or of its setter's. */
    val text: String? = null,
)

/**
 * The board browser's lists, counts and random order.
 *
 * What a list may show stands in two tables: grade, sends and quality in `climb_stats`, name, setter, date, moves and
 * size in `climbs`. Going from one to the other costs two random reads per climb. Over a whole catalogue (120,000
 * climbs at one Kilter angle) that is most of the time a phone needs, 5 to 20 s, so no query here does it for more
 * climbs than it must:
 *
 * - Where few climbs have stats in the wanted range, their climbs are looked up one by one.
 * - Else a list first walks an index in its order and looks up climbs until the page is full, for a limited stretch.
 * - A page that stays short (a rare word, a small board), a count and an order by date or moves read the board's climbs
 *   once in the order they lie in the file, and check them against the angle's stats, which an index holds completely.
 *
 * All of them give the same rows. Raw SQL, because the parts combine to more variants than can be written out.
 */
internal class BrowseLists(private val driver: SqlDriver) {

    fun <T> page(
        scope: BrowseScope, sort: ClimbSortField, direction: SortDirection, limit: Int, offset: Int, map: (SqlCursor) -> T,
    ): List<T> {
        val sql = Sql(scope)
        val order = sql.order(sort, desc = direction == SortDirection.DESC)
        val paging = "LIMIT $limit OFFSET $offset"
        if (!isWide(sql)) {
            return rows(sql, "SELECT c.uuid FROM ${sql.climbsOfStats} ORDER BY $order $paging", order, map)
        }
        /** The climbs in [order] as far as [candidates], then those of them with stats in the wanted range. */
        fun sorted(candidates: Int) = "SELECT c.uuid FROM (SELECT c.uuid FROM ${sql.climbsInFileOrder} ORDER BY $order LIMIT $candidates) c " +
            "CROSS JOIN climb_stats cs ON cs.climb_uuid = c.uuid WHERE ${sql.stats} $paging"
        val stretch = STRETCH + 4 * offset
        val inStats = sort != ClimbSortField.NAME && sort != ClimbSortField.NEWEST && sort != ClimbSortField.HOLDS
        val first = when {
            inStats -> "SELECT c.uuid FROM (SELECT cs.climb_uuid FROM climb_stats cs WHERE ${sql.stats} ORDER BY $order LIMIT $stretch) s " +
                "CROSS JOIN climbs c ON c.uuid = s.climb_uuid WHERE ${sql.climbs} $paging"
            sort == ClimbSortField.NAME -> "SELECT c.uuid FROM (SELECT * FROM climbs c INDEXED BY idx_climbs_brand_deleted_name_nocase " +
                "WHERE c.board_brand = ?1 AND c.is_deleted = 0 ORDER BY $order LIMIT $stretch) c " +
                "CROSS JOIN climb_stats cs ON cs.climb_uuid = c.uuid WHERE ${sql.climbs} AND ${sql.stats} $paging"
            else -> sorted(SORTED_CLIMBS + offset)
        }
        val page = rows(sql, first, order, map)
        if (page.size == limit) return page
        val whole = if (inStats) {
            "SELECT cs.climb_uuid AS uuid FROM climb_stats cs WHERE ${sql.stats} " +
                "AND +cs.climb_uuid IN (SELECT c.uuid FROM ${sql.climbsInFileOrder}) ORDER BY $order $paging"
        } else {
            sorted(-1)
        }
        return rows(sql, whole, order, map)
    }

    fun <T> random(scope: BrowseScope, limit: Int, map: (SqlCursor) -> T): List<T> {
        val sql = Sql(scope)
        val matches = matches(sql)
        val uuids = if (scope.text != null || matches != sql.climbsWithStatsInSet) {
            "SELECT c.uuid FROM $matches ORDER BY RANDOM() LIMIT $limit"
        } else {
            // To shuffle so many takes as long as to count them. So the climbs from some row on, and then from the top.
            // The row is drawn here: SQLite before 3.35 (Android 13 and older) would draw one for each half, and climbs
            // between the two would come twice or never.
            val start = Random.nextLong(number(sql, "SELECT IFNULL(MAX(rowid), 0) FROM climb_stats") + 1)
            fun half(side: String) = "SELECT c.uuid FROM climb_stats cs NOT INDEXED CROSS JOIN climbs c ON c.uuid = cs.climb_uuid " +
                "WHERE cs.rowid $side $start AND ${sql.stats} AND ${sql.climbs}"
            "${half(">=")} UNION ALL ${half("<")} LIMIT $limit"
        }
        return rows(sql, uuids, "RANDOM()", map)
    }

    fun count(scope: BrowseScope): Long = Sql(scope).let { sql -> number(sql, "SELECT COUNT(*) FROM ${matches(sql)}") }

    fun uuids(scope: BrowseScope): List<String> = buildList { forEachMatch(scope, "") { add(it.getString(1)!!) } }

    fun forEachFrames(scope: BrowseScope, onClimb: (uuid: String, frames: String) -> Unit) =
        forEachMatch(scope, ", c.frames") { onClimb(it.getString(1)!!, FramesBinaryCodec.decode(it.getBytes(2)!!)) }

    /**
     * Every climb of the scope once, in parts. Android hands a result over in pieces of 2 MB and runs the query from its
     * start again for each of them: one query for the frames of a whole board ran a dozen times, 25 s in all.
     */
    private fun forEachMatch(scope: BrowseScope, columns: String, onClimb: (SqlCursor) -> Unit) {
        val sql = Sql(scope)
        if (!isWide(sql)) {
            query(sql, "SELECT c.rowid, c.uuid$columns FROM ${sql.climbsOfStats}", onClimb)
            return
        }
        // Checked here and not in SQL, which would put the set together again for every part.
        val withStats = if (!hasManyClimbs(sql)) null else {
            query(sql, "SELECT cs.climb_uuid FROM climb_stats cs WHERE ${sql.stats}") { it.getString(0)!! }.toHashSet()
        }
        val climbs = if (withStats != null) sql.climbsInFileOrder else sql.climbsWithStatsLookedUp
        var last = 0L
        do {
            var read = 0
            query(sql, "SELECT c.rowid, c.uuid$columns FROM $climbs AND c.rowid > $last ORDER BY c.rowid LIMIT $PART") { row ->
                read++
                last = row.getLong(0)!!
                if (withStats == null || row.getString(1)!! in withStats) onClimb(row)
            }
        } while (read == PART)
    }

    /** Whether so many stats are in the wanted range that reading the board's climbs in one go is cheaper. */
    private fun isWide(sql: Sql): Boolean = atLeast(sql, WIDE, "climb_stats cs WHERE ${sql.stats}")

    private fun hasManyClimbs(sql: Sql): Boolean = atLeast(sql, WIDE, sql.climbsInFileOrder)

    /** Every climb of the scope once, in no order. */
    private fun matches(sql: Sql): String = when {
        !isWide(sql) -> sql.climbsOfStats
        hasManyClimbs(sql) -> sql.climbsWithStatsInSet
        else -> sql.climbsWithStatsLookedUp
    }

    private fun atLeast(sql: Sql, count: Int, from: String): Boolean =
        number(sql, "SELECT COUNT(*) FROM (SELECT 1 FROM $from LIMIT $count)") >= count

    private fun <T> rows(sql: Sql, uuids: String, order: String, map: (SqlCursor) -> T): List<T> = query(
        sql,
        "SELECT $COLUMNS FROM ($uuids) page CROSS JOIN climbs c ON c.uuid = page.uuid " +
            "CROSS JOIN climb_stats cs ON cs.climb_uuid = c.uuid AND cs.angle = ${sql.angle} ORDER BY $order",
        map,
    )

    private fun number(sql: Sql, statement: String): Long = query(sql, statement) { it.getLong(0)!! }.single()

    private fun <T> query(sql: Sql, statement: String, map: (SqlCursor) -> T): List<T> {
        val parameters = if ("?2" in statement) 2 else if ("?1" in statement) 1 else 0
        return driver.executeQuery(
            identifier = null,
            sql = statement,
            mapper = { cursor ->
                val rows = ArrayList<T>()
                while (cursor.next().value) rows += map(cursor)
                QueryResult.Value(rows)
            },
            parameters = parameters,
        ) {
            if (parameters > 0) bindString(0, sql.brand)
            if (parameters > 1) bindString(1, sql.pattern)
        }.value
    }

    /** The conditions of a scope. Numbers stand in the text, `?1` is the board and `?2` the search pattern. */
    private class Sql(scope: BrowseScope) {
        val angle = scope.angle
        val brand = scope.boardBrand
        val pattern: String? = scope.text?.let { likePattern(it) }
        private val ungradedToo = scope.grades?.withUngraded ?: true

        /** On `climb_stats cs`. An index holds every column used here, so no row of the table is read. */
        val stats = buildString {
            append("cs.layout_id = ${scope.layoutId} AND cs.angle = ${scope.angle}")
            scope.grades?.let { grades ->
                val range = "cs.difficulty_average >= ${grades.min} AND cs.difficulty_average <= ${grades.max}"
                when {
                    !grades.withUngraded -> append(" AND $range")
                    grades.min > grades.max -> append(" AND cs.difficulty_average IS NULL")
                    // The plus: a search per branch would lose the order of the index.
                    else -> append(" AND (${range.replace("cs.", "+cs.")} OR +cs.difficulty_average IS NULL)")
                }
            }
            if (scope.minAscensionists > 0) {
                // The plus, in a search of all grades: SQLite would take an index for the sends that lacks the quality.
                val sends = if (scope.grades == null) "+cs.ascensionist_count" else "cs.ascensionist_count"
                append(" AND $sends >= ${scope.minAscensionists}")
            }
            if (scope.benchmarkOnly) append(" AND cs.benchmark_difficulty > 0")
        }

        /** On `climbs c`. */
        val climbs = buildString {
            append("c.board_brand = ?1 AND c.is_deleted = 0 AND c.is_listed = 1")
            append(" AND c.frames_count >= ${scope.climbType.minFrames()} AND c.frames_count <= ${scope.climbType.maxFrames()}")
            // hsm 0 is unknown and passes, see HoldSetMask.
            if (scope.hsmExcludedMask != 0L) append(" AND (c.hsm & ${scope.hsmExcludedMask}) = 0")
            // Strictly inside: the frame of a size lies about one grid unit beyond its outermost mounted holes, so
            // a climb that reaches the frame uses a hole this size does not have. No box known passes.
            scope.size?.let { size ->
                append(" AND (c.edge_left IS NULL OR (c.edge_left > ${size.edgeLeft} AND c.edge_right < ${size.edgeRight}")
                append(" AND c.edge_bottom > ${size.edgeBottom} AND c.edge_top < ${size.edgeTop}))")
            }
            if (scope.text != null) append(" AND (c.name LIKE ?2 ESCAPE '\\' OR c.setter_username LIKE ?2 ESCAPE '\\')")
        }

        /** The index lists a board's climbs in the order of the file: one pass, no jumping. */
        val climbsInFileOrder = "climbs c INDEXED BY idx_climbs_board_brand WHERE $climbs"

        val climbsWithStatsInSet =
            "$climbsInFileOrder AND +c.uuid IN (SELECT cs.climb_uuid FROM climb_stats cs WHERE $stats)"

        /** For few climbs, those with a rare word: their stats are looked up, not those of the whole angle. */
        val climbsWithStatsLookedUp =
            "$climbsInFileOrder AND EXISTS (SELECT 1 FROM climb_stats cs WHERE cs.climb_uuid = c.uuid AND $stats)"

        val climbsOfStats = "climb_stats cs CROSS JOIN climbs c ON c.uuid = cs.climb_uuid WHERE $stats AND $climbs"

        /** Unknown values trail in both directions. Equal ones of a `climbs` column keep their order from page to page. */
        fun order(sort: ClimbSortField, desc: Boolean): String {
            val direction = if (desc) "DESC" else "ASC"
            fun nullable(column: String) = if (desc) "$column DESC" else "$column IS NULL, $column ASC"
            return when (sort) {
                ClimbSortField.QUALITY -> nullable("cs.quality_average")
                ClimbSortField.DIFFICULTY ->
                    if (ungradedToo) nullable("cs.difficulty_average") else "cs.difficulty_average $direction"
                ClimbSortField.QUALITY_SENDS -> "(cs.ascensionist_count * COALESCE(cs.quality_average, 0)) $direction"
                ClimbSortField.NAME -> "c.name COLLATE NOCASE $direction, c.rowid $direction"
                ClimbSortField.NEWEST -> nullable("c.created_at") + ", c.rowid"
                ClimbSortField.HOLDS -> "c.move_count $direction, c.rowid"
                else -> "cs.ascensionist_count $direction"
            }
        }
    }

    companion object {
        private const val WIDE = 4_000

        /** How many climbs a list looks up in its order for the first page before it reads all climbs instead. */
        private const val STRETCH = 1_000

        /** How many climbs an order by date or moves keeps for the first page: sorting all of a brand takes twice as long. */
        private const val SORTED_CLIMBS = 20_000

        /** So many climbs with their frames take 0.7 to 1.6 MB, less than the 2 MB of one cursor window on Android. */
        private const val PART = 8_000

        /** The LIKE pattern for climbs that have [text] somewhere; `\` escapes what LIKE would read as a wildcard. */
        fun likePattern(text: String): String =
            "%" + text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"

        /** What [BoardRepositoryImpl] reads of a row, in its order: the columns of the `climb_browse` view. */
        private const val COLUMNS = "c.uuid, cs.layout_id, c.setter_username, c.name, c.frames_count, " +
            "cs.difficulty_average, cs.quality_average, cs.ascensionist_count, COALESCE(c.description, ''), c.is_nomatch, " +
            "c.frames_pace, c.hsm, cs.benchmark_difficulty, c.move_count, c.origin, c.kilter_status, c.created_by_pubkey, " +
            "c.source, c.sync_status, c.nostr_event_id, c.board_brand, c.created_at, c.method"
    }
}
