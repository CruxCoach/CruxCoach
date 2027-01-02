package com.cruxcoach.android.util

import android.database.sqlite.SQLiteDatabase
import java.io.File

/**
 * Rewrites a scrubbed board-DB copy into a file that holds nothing but its tables.
 *
 * This took a `VACUUM` before. Android's SQLite keeps temporary databases in memory, and `VACUUM`
 * builds the whole new file in one: with eight catalogues (748 MB) it asked for 1.2 GB, and Android
 * ended the app in the middle of the share. Here every table goes straight into the new file, so
 * memory stays at the page cache whatever the size. Like a `VACUUM` it leaves nothing of a deleted
 * row behind, because only live rows are ever written.
 *
 * Secondary indexes are left out: they serve the sender's own lists. A receiver of any version reads
 * the tables in full, by rowid range or by primary key, and the smaller file is quicker to send.
 */
internal object LocalShareSnapshotCompactor {

    private const val CACHE_KIB = 16_384

    /** Drops what [compact] would not copy anyway, so that the scrub does not maintain it row by row. */
    fun dropSecondaryIndexes(db: SQLiteDatabase) {
        names(db, "SELECT name FROM sqlite_master WHERE type = 'index' AND sql IS NOT NULL")
            .forEach { db.execSQL("DROP INDEX ${quoted(it)}") }
    }

    fun useOwnPageCache(db: SQLiteDatabase) = pragma(db, "cache_size = -$CACHE_KIB")

    /** Writes [source] into [target], replacing whatever is there. [target] is gone if this fails. */
    fun compact(source: File, target: File) {
        target.delete()
        try {
            // Without localized collators Android adds no table of its own: the file starts empty,
            // and the source's android_metadata is copied like the rest.
            SQLiteDatabase.openDatabase(
                target.absolutePath, null,
                SQLiteDatabase.CREATE_IF_NECESSARY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
            ).use { db ->
                // A throwaway file, written once: no journal, no fsync, no page map for shrinking it.
                pragma(db, "synchronous = OFF")
                pragma(db, "journal_mode = OFF")
                pragma(db, "auto_vacuum = NONE")
                useOwnPageCache(db)
                db.execSQL("ATTACH DATABASE ? AS src", arrayOf(source.absolutePath))
                pragma(db, "src.cache_size = -$CACHE_KIB")
                copyTables(db)
                names(
                    db,
                    "SELECT sql FROM src.sqlite_master WHERE type IN ('view', 'trigger') AND sql IS NOT NULL ORDER BY rowid",
                ).forEach(db::execSQL)
                val version = db.rawQuery("PRAGMA src.user_version", null).use { if (it.moveToFirst()) it.getInt(0) else 0 }
                pragma(db, "user_version = $version")
                db.execSQL("DETACH DATABASE src")
            }
        } catch (e: Throwable) {
            target.delete()
            throw e
        }
    }

    private fun copyTables(db: SQLiteDatabase) {
        val tables = db.rawQuery(
            // sqlite_% holds counters and statistics of the sender; SQLite makes its own.
            "SELECT name, sql FROM src.sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' ORDER BY rowid",
            null,
        ).use { c -> buildList { while (c.moveToNext()) add(c.getString(0) to c.getString(1)) } }
        for ((name, sql) in tables) {
            // The stored statement names no database, so the table is made in the new file.
            db.execSQL(sql)
            db.execSQL("INSERT INTO main.${quoted(name)} SELECT * FROM src.${quoted(name)}")
        }
    }

    private fun names(db: SQLiteDatabase, sql: String): List<String> =
        db.rawQuery(sql, null).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }

    private fun quoted(name: String) = "\"" + name.replace("\"", "\"\"") + "\""

    /** A pragma answers with a row on Android, which `execSQL` refuses. */
    private fun pragma(db: SQLiteDatabase, statement: String) {
        db.rawQuery("PRAGMA $statement", null).use { it.moveToFirst() }
    }
}
