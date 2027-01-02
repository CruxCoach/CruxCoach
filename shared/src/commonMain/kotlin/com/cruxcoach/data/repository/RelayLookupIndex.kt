package com.cruxcoach.data.repository

/**
 * The index that finds a climb by its frames while a board is shared (FEAT-044). It is created when
 * sharing first starts, not by the schema.
 *
 * It begins with the brand, so SQLite weighs it for every query that names a brand. Without statistics it
 * takes a brand to have about ten climbs and starts there: from the first share until the next catalogue
 * import ran `ANALYZE`, a climb page and most lists walked the brand's whole catalogue (30 s on a phone for
 * a Tension climb). So this index gets its statistics as soon as the others have theirs.
 */
object RelayLookupIndex {

    const val CREATE_SQL =
        "CREATE INDEX IF NOT EXISTS idx_climbs_relay_lookup ON climbs(board_brand, layout_id, length(frames))"

    private const val ANALYZE_SQL = "ANALYZE idx_climbs_relay_lookup"

    private const val HAS_ANY_STATISTICS_SQL =
        "SELECT EXISTS(SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'sqlite_stat1')"

    /** Where the other brand index has none either, SQLite guesses for both and chooses well: statistics for
     *  this one alone would send the queries to the other. */
    private const val LACKS_STATISTICS_SQL =
        "SELECT EXISTS(SELECT 1 FROM sqlite_master WHERE type = 'index' AND name = 'idx_climbs_relay_lookup') " +
            "AND EXISTS(SELECT 1 FROM sqlite_stat1 WHERE idx = 'idx_climbs_board_brand') " +
            "AND NOT EXISTS(SELECT 1 FROM sqlite_stat1 WHERE idx = 'idx_climbs_relay_lookup')"

    /** Reads the index once if it is the only one without statistics; otherwise two cheap questions.
     *  [isTrue] answers a query of one number, [execute] runs a statement. */
    fun addMissingStatistics(isTrue: (sql: String) -> Boolean, execute: (sql: String) -> Unit) {
        if (isTrue(HAS_ANY_STATISTICS_SQL) && isTrue(LACKS_STATISTICS_SQL)) execute(ANALYZE_SQL)
    }
}
