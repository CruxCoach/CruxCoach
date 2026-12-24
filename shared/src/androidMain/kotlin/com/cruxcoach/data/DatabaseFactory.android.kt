package com.cruxcoach.data

import android.content.Context
import android.util.Log
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import com.cruxcoach.data.repository.RelayLookupIndex
import com.cruxcoach.db.community.CommunityDatabase
import com.cruxcoach.db.board.BoardDatabase
import com.cruxcoach.db.secure.SecureDatabase

actual class BoardDriverFactory(private val context: Context) {
    actual fun createDriver(): SqlDriver {
        // Return the driver WITHOUT calling execute() — this keeps the internal
        // lazy database delegate unopened. The actual DB open (and any pending
        // schema migrations) will happen on the first query, which should come
        // from a coroutine on Dispatchers.IO, avoiding main-thread ANR.
        return AndroidSqliteDriver(
            schema = BoardDatabase.Schema,
            context = context,
            name = "cruxcoach.db",
            callback = object : AndroidSqliteDriver.Callback(BoardDatabase.Schema) {
                // Android framework SQLite requires PRAGMAs via query(), not execSQL(). The cursor must be
                // stepped: a closed, never-read cursor only prepares the statement. Setting pragmas such as
                // busy_timeout take effect while preparing, but journal_mode changes only when the statement
                // runs – so the board DB stayed in rollback-journal mode, and while a catalogue import wrote,
                // every browse read waited behind it (device 2026-10-21: a board switch hung for minutes).
                fun SupportSQLiteDatabase.pragma(stmt: String) { query(stmt).use { it.moveToFirst() } }

                override fun onConfigure(db: SupportSQLiteDatabase) {
                    super.onConfigure(db)
                    db.pragma("PRAGMA busy_timeout = 5000")
                }
                override fun onOpen(db: SupportSQLiteDatabase) {
                    super.onOpen(db)
                    // WAL: readers keep reading while the importer's own connection writes.
                    val mode = db.query("PRAGMA journal_mode = WAL").use { if (it.moveToFirst()) it.getString(0) else null }
                    if (!mode.equals("wal", ignoreCase = true)) {
                        Log.w("DatabaseFactory", "Board DB journal mode stays '$mode': another connection holds the file")
                    }
                    // After a big import's checkpoint the WAL file shrinks back to 64 MiB instead of keeping its size.
                    db.pragma("PRAGMA journal_size_limit = 67108864")
                    db.pragma("PRAGMA synchronous = NORMAL")
                    db.pragma("PRAGMA mmap_size = 268435456")
                    db.pragma("PRAGMA cache_size = -8000")
                    db.pragma("PRAGMA temp_store = MEMORY")
                    ensureHotPathIndexes(db)
                    addMissingRelayIndexStatistics(db)
                    vacuumIfNeeded(db)
                }
            }
        )
    }

    /**
     * Self-heal for hot-path indexes that are temporarily dropped during bulk
     * board imports (see BoardDatabaseImporter.withDeferredIndexes). If the
     * process is killed between DROP and CREATE, the indexes would stay gone
     * forever and every browse query would fall back to a full table scan.
     * Running `CREATE INDEX IF NOT EXISTS` on every open is idempotent and
     * cheap (SQLite returns immediately when the index exists).
     *
     * The DDL lives here and in BoardDatabaseImporter — keep both in sync.
     */
    private fun ensureHotPathIndexes(db: SupportSQLiteDatabase) {
        try {
            for (ddl in HOT_PATH_INDEX_DDL) db.execSQL(ddl)
        } catch (e: Exception) {
            // Tables may not exist yet on brand-new installs; schema callback
            // will (re-)create the indexes when the schema runs. Don't block
            // DB open on a self-heal failure.
            Log.w("DatabaseFactory", "ensureHotPathIndexes failed", e)
        }
    }

    /** A phone that shared a board before 0.2.6 may have [RelayLookupIndex] without statistics, and every
     *  list and climb page slow with it. Reads that one index, once. */
    private fun addMissingRelayIndexStatistics(db: SupportSQLiteDatabase) {
        try {
            RelayLookupIndex.addMissingStatistics(
                isTrue = { sql -> db.query(sql).use { it.moveToFirst() && it.getLong(0) == 1L } },
                execute = db::execSQL,
            )
        } catch (e: Exception) {
            Log.w("DatabaseFactory", "Relay index statistics not added", e)
        }
    }

    companion object {
        /** 8 MB, about half a second on an old phone. */
        private const val PAGES_FREED_PER_OPEN = 2_000
        private const val MAX_VACUUM_BYTES = 128L * 1024 * 1024

        /**
         * Hot-path index DDLs — must stay byte-identical to the index list
         * rebuilt in [com.cruxcoach.android.data.BoardDatabaseImporter]'s
         * `withDeferredIndexes`. Drift between the two locations means
         * indexes that were dropped during a bulk import won't get
         * recreated on the next app open and every browse query will fall
         * back to a full-table scan.
         *
         * The HotPathIndexDriftTest in androidUnitTest asserts both lists
         * stay in lock-step.
         */
        @Suppress("MaxLineLength")
        val HOT_PATH_INDEX_DDL: List<String> = listOf(
            "CREATE INDEX IF NOT EXISTS idx_climbs_listed ON climbs(is_listed)",
            "CREATE INDEX IF NOT EXISTS idx_climbs_frames_count ON climbs(is_listed, frames_count, uuid)",
            // FEAT-003 + 0.1.4 community-climb indexes. Mirror the set in
            // BoardDatabaseImporter.CLIMB_INDEXES — both lists are dropped
            // before bulk import and rebuilt afterwards, and are also
            // self-healed on app start if SQLite ever drops them. Without
            // these entries here, a mid-import process kill would leave
            // the device with no community-climb indexes and every
            // origin/source/pubkey-filtered query would full-scan.
            "CREATE INDEX IF NOT EXISTS idx_climbs_source ON climbs(source)",
            "CREATE INDEX IF NOT EXISTS idx_climbs_frames_hash ON climbs(frames_hash)",
            "CREATE INDEX IF NOT EXISTS idx_climbs_pubkey ON climbs(created_by_pubkey)",
            "CREATE INDEX IF NOT EXISTS idx_climbs_origin ON climbs(origin)",
            "CREATE INDEX IF NOT EXISTS idx_climbs_kilter_status ON climbs(kilter_status)",
            "CREATE INDEX IF NOT EXISTS idx_climbs_nostr_via ON climbs(nostr_publish_via)",
            "CREATE INDEX IF NOT EXISTS idx_climb_stats_angle ON climb_stats(angle)",
            "CREATE INDEX IF NOT EXISTS idx_climb_stats_browse ON climb_stats(layout_id, angle, difficulty_average, quality_average, ascensionist_count, benchmark_difficulty, climb_uuid)",
            "CREATE INDEX IF NOT EXISTS idx_climb_stats_by_popularity ON climb_stats(layout_id, angle, ascensionist_count, difficulty_average, climb_uuid)",
            "CREATE INDEX IF NOT EXISTS idx_climb_stats_count_cover ON climb_stats(layout_id, angle, ascensionist_count, difficulty_average, benchmark_difficulty, climb_uuid)",
        )
    }

    internal fun vacuumIfNeeded(db: SupportSQLiteDatabase) {
        try {
            // Skip VACUUM when a post-migration forced full board re-sync
            // is pending. The schema migration leaves a *_force_resync
            // marker; BoardSyncManager then re-downloads + re-imports the
            // whole board DB (BoardDatabaseImporter drops indexes, bulk-
            // rewrites ~190k climbs + ~326k stats, rebuilds indexes).
            // VACUUMing here first is pure wasted work on exactly the slow
            // upgrade path — observed ~146s blocking onOpen on a Nokia 6.1
            // (the first hasAnyClimbs queued behind this lock). After the
            // re-import the freshly-written DB has few free pages so a
            // later normal open won't trigger VACUUM anyway. Skipping
            // VACUUM never affects correctness — it is pure space
            // reclamation.
            val resyncPending = try {
                db.query(
                    "SELECT 1 FROM sync_states WHERE table_name " +
                        "IN ('post_v8_force_resync','homewall_force_resync') LIMIT 1"
                ).use { it.moveToFirst() }
            } catch (e: Exception) {
                // sync_states may not exist yet on a brand-new install
                // (schema callback hasn't run). Nothing to VACUUM there
                // anyway; fall through to the normal cheap freelist
                // check instead of skipping forever.
                false
            }
            if (resyncPending) {
                Log.i(
                    "DatabaseFactory",
                    "Skipping VACUUM: post-migration force-resync pending (re-import rewrites the DB)"
                )
                return
            }

            val cursor = db.query("PRAGMA freelist_count")
            val freePages = if (cursor.moveToFirst()) cursor.getLong(0) else 0L
            cursor.close()
            if (freePages < 1000) return

            // Shrinks the file in place, a little at each start and without a copy.
            val incremental = db.query("PRAGMA auto_vacuum").use { it.moveToFirst() && it.getInt(0) == 2 }
            if (incremental) {
                db.query("PRAGMA incremental_vacuum($PAGES_FREED_PER_OPEN)").use { while (it.moveToNext()) Unit }
                return
            }

            val dbFile = context.getDatabasePath("cruxcoach.db")
            val freeSpace = dbFile.parentFile?.usableSpace ?: 0L
            val dbSize = dbFile.length()
            // Android's SQLite builds the new file of a VACUUM in memory. With several catalogues that is
            // more than a phone gives one app, and it would end the app at every start. The next import
            // uses the free pages again.
            if (dbSize > MAX_VACUUM_BYTES) return
            if (freeSpace > dbSize * 2) {
                db.query("PRAGMA auto_vacuum = INCREMENTAL").close()
                db.query("VACUUM").close()
                Log.i("DatabaseFactory", "VACUUM completed, freed $freePages pages")
            } else {
                Log.w("DatabaseFactory", "Skipping VACUUM: insufficient space (need ${dbSize * 2}, have $freeSpace)")
            }
        } catch (e: Exception) {
            Log.e("DatabaseFactory", "VACUUM failed", e)
        }
    }
}

actual class SecureDriverFactory(
    private val context: Context,
    private val dbKey: ByteArray
) {
    init { require(dbKey.isNotEmpty()) { "Encryption key required" } }

    actual fun createDriver(dbName: String): SqlDriver {
        val factory = net.zetetic.database.sqlcipher.SupportOpenHelperFactory(dbKey)
        val driver = AndroidSqliteDriver(
            schema = SecureDatabase.Schema,
            context = context,
            name = dbName,
            factory = factory
        )
        // SQLCipher requires PRAGMAs to go through query path, not execute
        fun SqlDriver.pragma(stmt: String) {
            executeQuery(null, stmt, { cursor -> cursor.next(); QueryResult.Value(Unit) }, 0)
        }
        driver.pragma("PRAGMA journal_mode = WAL")
        driver.pragma("PRAGMA cache_size = -64000")
        driver.pragma("PRAGMA cipher_memory_security = OFF")
        driver.pragma("PRAGMA busy_timeout = 5000")
        return driver
    }
}

/**
 * The driver for one community cache file (#73), encrypted with a key of its own. A cache: a file of
 * another schema version is emptied and made again instead of migrated, and a file that does not
 * open at all is the caller's to delete; it never touches the other databases. The file opens here,
 * so call it off the main thread.
 */
class CommunityDriverFactory private constructor(
    private val context: Context,
    private val factory: SupportSQLiteOpenHelper.Factory?,
) {
    /**
     * Millis the last [createDriver]'s first statement took, -1 before one ran: the file opens
     * there, and SQLCipher derives the page key from the passphrase there.
     */
    var firstStatementMs: Long = -1
        private set

    /** [dbKey] is the SQLCipher key of this file; the caller wipes it after [createDriver]. */
    constructor(context: Context, dbKey: ByteArray) : this(
        context,
        net.zetetic.database.sqlcipher.SupportOpenHelperFactory(dbKey.also { require(it.isNotEmpty()) { "Encryption key required" } }),
    )

    fun createDriver(dbName: String): SqlDriver {
        val schema = CommunityDatabase.Schema
        val callback = object : AndroidSqliteDriver.Callback(schema) {
            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = recreate(db)
            override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = recreate(db)

            /** Whatever tables an older or newer app made go, then this schema is made. */
            private fun recreate(db: SupportSQLiteDatabase) {
                val tables = db.query("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND name != 'android_metadata'")
                    .use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
                tables.forEach { db.execSQL("DROP TABLE IF EXISTS \"$it\"") }
                onCreate(db)
            }
        }
        val driver = if (factory == null) {
            AndroidSqliteDriver(schema = schema, context = context, name = dbName, callback = callback)
        } else {
            AndroidSqliteDriver(schema = schema, context = context, name = dbName, factory = factory, callback = callback)
        }
        try {
            fun pragma(stmt: String) {
                driver.executeQuery(null, stmt, { cursor -> cursor.next(); QueryResult.Value(Unit) }, 0)
            }
            val began = System.nanoTime()
            pragma("PRAGMA journal_mode = WAL")
            firstStatementMs = (System.nanoTime() - began) / 1_000_000
            if (factory != null) pragma("PRAGMA cipher_memory_security = OFF")
            pragma("PRAGMA busy_timeout = 5000")
        } catch (e: Exception) {
            runCatching { driver.close() }
            throw e
        }
        return driver
    }

    companion object {
        /** Plain SQLite, for JVM tests only: Robolectric has no SQLCipher library. Never in the app. */
        fun unencryptedForTests(context: Context) = CommunityDriverFactory(context, null)
    }
}

actual class AthleteDriverFactory(
    private val context: Context,
    private val dbKey: ByteArray
) {
    init { require(dbKey.isNotEmpty()) { "Encryption key required" } }

    actual fun createDriver(dbName: String): SqlDriver {
        val factory = net.zetetic.database.sqlcipher.SupportOpenHelperFactory(dbKey)
        val driver = AndroidSqliteDriver(
            schema = com.cruxcoach.db.athlete.AthleteDatabase.Schema,
            context = context,
            name = dbName,
            factory = factory
        )
        fun SqlDriver.pragma(stmt: String) {
            executeQuery(null, stmt, { cursor -> cursor.next(); QueryResult.Value(Unit) }, 0)
        }
        driver.pragma("PRAGMA journal_mode = WAL")
        driver.pragma("PRAGMA cipher_memory_security = OFF")
        driver.pragma("PRAGMA busy_timeout = 5000")
        return driver
    }
}
