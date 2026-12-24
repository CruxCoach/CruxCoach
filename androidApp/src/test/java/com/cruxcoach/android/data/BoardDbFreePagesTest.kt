package com.cruxcoach.android.data

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import com.cruxcoach.data.BoardDriverFactory
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Opening the board DB gives free pages back in steps, and never with a `VACUUM`: that builds the new file in memory
 * on Android, so with several catalogues it would end the app, and again at the next start.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class BoardDbFreePagesTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val file get() = context.getDatabasePath("cruxcoach.db")
    private var driver: SqlDriver? = null

    @After fun close() {
        driver?.close()
        context.deleteDatabase("cruxcoach.db")
    }

    /** A file with [free] free pages before the app opens it; [autoVacuum] as SQLite numbers it. */
    private fun leaveFreePages(autoVacuum: Int, free: Int) {
        file.parentFile?.mkdirs()
        SQLiteDatabase.openDatabase(
            file.path, null, SQLiteDatabase.CREATE_IF_NECESSARY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
        ).use { db ->
            db.rawQuery("PRAGMA auto_vacuum = $autoVacuum", null).use { it.moveToFirst() }
            db.execSQL("CREATE TABLE gone(x BLOB)")
            db.execSQL("WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < $free) INSERT INTO gone SELECT zeroblob(4000) FROM n")
            db.execSQL("DROP TABLE gone")
        }
    }

    private fun openedByTheApp(sql: String): Long {
        val opened = driver ?: BoardDriverFactory(context).createDriver().also { driver = it }
        return opened.executeQuery(null, sql, { c -> QueryResult.Value(if (c.next().value) c.getLong(0)!! else -1L) }, 0).value
    }

    @Test
    fun `a file that shrinks in steps gives back a limited number of pages at each start`() {
        leaveFreePages(autoVacuum = 2, free = 5_000)
        assertEquals(0L, openedByTheApp("SELECT COUNT(*) FROM climbs"))
        val left = openedByTheApp("PRAGMA freelist_count")
        assertTrue(left in 2_500L..3_100L, "$left pages left")
        assertEquals(2L, openedByTheApp("PRAGMA auto_vacuum"))
    }

    @Test
    fun `a file that cannot shrink in steps is left alone`() {
        leaveFreePages(autoVacuum = 0, free = 2_000)
        assertTrue(openedByTheApp("PRAGMA freelist_count") > 1_500)
        assertEquals(0L, openedByTheApp("PRAGMA auto_vacuum"))
    }
}
