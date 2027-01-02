package com.cruxcoach.android.data

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.cruxcoach.data.repository.PersonalBoardRepositoryImpl
import com.cruxcoach.db.secure.SecureDatabase
import com.cruxcoach.domain.board.IntensityZone
import java.nio.file.Files
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The grade colours stay as they are while someone climbs: a day's logs count from the next day on. */
class IntensityZoneDayTest {
    private lateinit var dbFile: java.io.File
    private lateinit var driver: SqlDriver
    private lateinit var repo: PersonalBoardRepositoryImpl
    private var today = LocalDate.of(2026, 12, 24)

    @Before
    fun setUp() {
        dbFile = Files.createTempDirectory("cruxcoach-zone-day-").resolve("secure.db").toFile()
        driver = JdbcSqliteDriver("jdbc:sqlite:${dbFile.absolutePath}")
        SecureDatabase.Schema.create(driver)
        repo = PersonalBoardRepositoryImpl(SecureDatabase(driver))
        // V3 to V5: with these five V4 is the hardest optimal grade.
        send("a", "2026-12-20T18:00:00", 16.0)
        send("b", "2026-12-20 18:10:00", 17.0)
        attempt("c", "2026-12-22T18:00:00", 18.0)
        send("d", "2026-12-23T23:59:59", 19.0)
        attempt("e", "2026-12-23T18:00:00", 20.0)
    }

    @After
    fun tearDown() {
        driver.close()
        dbFile.delete()
        dbFile.parentFile?.delete()
    }

    private fun send(uuid: String, at: String, difficulty: Double) = repo.insertAscent(
        uuid = uuid, climbUuid = "climb-$uuid", angle = 40, isMirror = false, attemptId = 0,
        bidCount = 1, quality = 3, difficulty = 20, isBenchmark = false, comment = null, climbedAt = at,
        synced = false, climbName = "", difficultyAverage = difficulty, climbFrames = "p1r12", framesCount = 1,
        boardBrand = "tension", layoutId = 9,
    )

    private fun attempt(uuid: String, at: String, difficulty: Double) = repo.insertBid(
        uuid = uuid, climbUuid = "climb-$uuid", angle = 40, isMirror = false, bidCount = 2, comment = null,
        climbedAt = at, synced = false, climbName = "", difficultyAverage = difficulty,
    )

    private suspend fun manager(): IntensityZoneManager {
        val first = Job()
        return IntensityZoneManager(repo, CoroutineScope(first + Dispatchers.IO)) { today }
            .also { first.children.forEach { child -> child.join() } }
    }

    @Test
    fun `one log changes no colour on its day`() = runBlocking {
        val manager = manager()
        val before = manager.zones.value
        assertTrue(before.isPersonalized)
        assertEquals(IntensityZone.LIMIT, before.classify(20.0))

        // With it the optimal zone would reach V5.
        send("today", "2026-12-24T10:00:00", 26.0)
        manager.recompute()
        assertEquals(before, manager.zones.value)

        attempt("later", "2026-12-24 20:00:00", 27.0)
        repo.deleteAscent("today")
        manager.recompute()
        assertEquals(before, manager.zones.value)
    }

    @Test
    fun `it counts when the app is opened on the next day, not in the middle of a night session`() = runBlocking {
        val manager = manager()
        val before = manager.zones.value
        send("today", "2026-12-24T23:50:00", 26.0)

        today = today.plusDays(1)
        send("past midnight", "2026-12-25T00:10:00", 27.0)
        manager.recompute()
        assertEquals(before, manager.zones.value)

        manager.startDay()
        assertEquals(IntensityZone.OPTIMAL, manager.zones.value.classify(20.0))
    }
}
