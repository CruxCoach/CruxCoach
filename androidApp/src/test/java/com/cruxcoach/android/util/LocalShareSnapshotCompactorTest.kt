package com.cruxcoach.android.util

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.cruxcoach.db.board.BoardDatabase
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * With eight catalogues *Share offline* ended the app: the copy that is handed out was rewritten in memory
 * (1.2 GB asked for on a phone with 3 GB). Now it goes table by table into a second file, and a phone whose
 * storage is too full says so.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class LocalShareSnapshotCompactorTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val live get() = context.getDatabasePath("compactor_live.db")
    private val dir = File(context.cacheDir, "compactor-${System.nanoTime()}")
    private var server: LocalApkServer? = null

    @Before fun seed() {
        dir.mkdirs()
        live.parentFile?.mkdirs()
        val driver = app.cash.sqldelight.driver.android.AndroidSqliteDriver(BoardDatabase.Schema, context, "compactor_live.db")
        driver.execute(null, "DELETE FROM climbs", 0)
        driver.close()
        SQLiteDatabase.openDatabase(live.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.beginTransaction()
            repeat(300) { n ->
                db.execSQL("INSERT INTO climbs(uuid, layout_id, name, frames, board_brand) VALUES ('climb-$n', 1, 'Climb $n', x'0102', 'kilter')")
                db.execSQL("INSERT INTO climb_stats(climb_uuid, angle, layout_id) VALUES ('climb-$n', 40, 1)")
            }
            db.execSQL("INSERT INTO climbs(uuid, layout_id, name, frames, source) VALUES ('draft', 1, 'My-secret-draft', x'0102', 'local')")
            db.setTransactionSuccessful()
            db.endTransaction()
        }
    }

    @After fun cleanUp() {
        server?.stop()
        context.deleteDatabase("compactor_live.db")
        dir.deleteRecursively()
    }

    @Test
    fun `the copy keeps every shareable row and only the tables`() {
        val snapshot = live.copyTo(File(dir, "snapshot.db"))
        val before = snapshot.length()

        scrubAndCompactBoardDbSnapshot(snapshot)

        SQLiteDatabase.openDatabase(snapshot.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            assertEquals(300, db.number("SELECT COUNT(*) FROM climbs"))
            assertEquals(300, db.number("SELECT COUNT(*) FROM climb_stats s JOIN climbs c ON c.uuid = s.climb_uuid"))
            assertEquals(0, db.number("SELECT COUNT(*) FROM sqlite_master WHERE type = 'index' AND sql IS NOT NULL"))
            assertEquals(1, db.number("SELECT COUNT(*) FROM sqlite_master WHERE type = 'view' AND name = 'climb_browse'"))
            assertEquals(0, db.number("PRAGMA freelist_count"))
            assertEquals(BoardDatabase.Schema.version.toInt(), db.number("PRAGMA user_version"))
            assertEquals("ok", db.rawQuery("PRAGMA integrity_check", null).use { it.moveToFirst(); it.getString(0) })
        }
        assertTrue(snapshot.length() < before, "${snapshot.length()} of $before bytes")
        assertFalse("My-secret-draft" in snapshot.readText(Charsets.ISO_8859_1), "a deleted draft is still in the file")
        assertEquals(listOf("snapshot.db"), dir.list()?.toList())
    }

    @Test
    fun `a copy that cannot be written leaves nothing behind`() {
        val source = File(dir, "broken.db").apply { writeText("not a database, whatever its name says") }
        val target = File(dir, "target.db")
        assertNotNull(runCatching { LocalShareSnapshotCompactor.compact(source, target) }.exceptionOrNull())
        assertFalse(target.exists())
    }

    @Test
    fun `a phone without room for the copy says so and tries again`() {
        val apk = File(dir, "app.apk").apply { writeText("apk") }
        var free = 10L * 1024 * 1024
        val told = CopyOnWriteArrayList<Long?>()
        val sharing = LocalApkServer(apkFile = apk, boardDbFile = live, snapshotDir = dir, usableSpace = { free })
        server = sharing
        sharing.onMissingSpace = { told += it }
        val origin = "http://127.0.0.1:${sharing.start(port = 0, hostIp = "127.0.0.1")}"
        assertEquals("preparing", manifest(origin).boardStatus)

        requestBoard(origin)
        waitFor { told.isNotEmpty() }
        // 64 MB stay free in any case, and the copy itself is a few hundred kilobytes.
        val missing = assertNotNull(told.single())
        assertTrue(missing in 54L * 1024 * 1024..60L * 1024 * 1024, "$missing")
        waitFor { manifest(origin).boardStatus == "unavailable" }
        assertEquals(listOf("app.apk"), dir.list()?.toList(), "nothing of the copy stays")

        free = Long.MAX_VALUE / 4
        requestBoard(origin)
        waitFor { manifest(origin).boardStatus == "ready" }
        assertEquals(2, told.size)
        assertNull(told.last())
    }

    private fun requestBoard(origin: String) {
        val connection = URL(origin + LocalShareProtocol.V2_BOARD_PATH).openConnection() as HttpURLConnection
        assertEquals(HttpURLConnection.HTTP_UNAVAILABLE, connection.responseCode)
        connection.disconnect()
    }

    private fun manifest(origin: String): LocalShareProtocol.Manifest =
        LocalShareProtocol.parseManifest(URL(origin + LocalShareProtocol.V2_MANIFEST_PATH).readText())

    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 20_000_000_000L
        while (!condition()) {
            check(System.nanoTime() < deadline) { "timed out" }
            Thread.sleep(20)
        }
    }

    private fun SQLiteDatabase.number(sql: String): Int = rawQuery(sql, null).use { it.moveToFirst(); it.getInt(0) }
}
