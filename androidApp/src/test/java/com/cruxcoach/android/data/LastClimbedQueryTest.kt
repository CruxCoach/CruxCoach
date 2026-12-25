package com.cruxcoach.android.data

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.cruxcoach.data.repository.PersonalBoardRepositoryImpl
import com.cruxcoach.db.secure.SecureDatabase
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The log dates behind the board browser's "not climbed for long" order, read from the real logbook tables. */
class LastClimbedQueryTest {
    private lateinit var dbFile: java.io.File
    private lateinit var driver: SqlDriver
    private lateinit var repo: PersonalBoardRepositoryImpl
    private var rows = 0

    @BeforeTest fun setUp() {
        dbFile = Files.createTempDirectory("cruxcoach-last-climbed-").resolve("secure.db").toFile()
        driver = JdbcSqliteDriver("jdbc:sqlite:${dbFile.absolutePath}")
        SecureDatabase.Schema.create(driver)
        repo = PersonalBoardRepositoryImpl(SecureDatabase(driver))
    }

    @AfterTest fun tearDown() {
        driver.close()
        dbFile.delete()
        dbFile.parentFile?.delete()
    }

    private fun send(climb: String, at: String, angle: Long = 40) = repo.insertAscent(
        uuid = "send-${rows++}", climbUuid = climb, angle = angle, isMirror = false, attemptId = 0,
        bidCount = 1, quality = 3, difficulty = 20, isBenchmark = false, comment = null, climbedAt = at,
        synced = false, climbName = "", difficultyAverage = null, climbFrames = "p1r12", framesCount = 1,
        boardBrand = "kilter", layoutId = 9,
    )

    private fun attempt(climb: String, at: String, angle: Long = 40) = repo.insertBid(
        uuid = "try-${rows++}", climbUuid = climb, angle = angle, isMirror = false, bidCount = 2, comment = null,
        climbedAt = at, synced = false, climbName = "", difficultyAverage = null,
    )

    private fun aLogbook() {
        send("sent-twice", "2025-03-01 18:00:00")
        send("sent-twice", "2026-02-02 18:00:00")
        send("sent-then-tried", "2025-05-05T10:00:00")
        attempt("sent-then-tried", "2026-10-10T10:00:00")
        attempt("tried-then-sent", "2025-01-01 09:00:00")
        send("tried-then-sent", "2025-01-02 09:00:00")
        attempt("only-tried", "2024-12-24 12:00:00")
        attempt("only-tried", "2024-12-23 12:00:00")
        send("other-angle", "2026-11-11 11:11:11", angle = 25)
    }

    @Test fun `the latest log of each climb at the angle, a send or an attempt`() {
        aLogbook()

        assertEquals(
            mapOf(
                "sent-twice" to "2026-02-02T18:00:00",
                "sent-then-tried" to "2026-10-10T10:00:00",
                "tried-then-sent" to "2025-01-02T09:00:00",
                "only-tried" to "2024-12-24T12:00:00",
            ),
            repo.getUserLastClimbedAtAngle(40),
        )
        assertEquals(mapOf("other-angle" to "2026-11-11T11:11:11"), repo.getUserLastClimbedAtAngle(25))
        assertEquals(emptyMap(), repo.getUserLastClimbedAtAngle(0))
    }

    @Test fun `two logs of one day order by their clock time whatever their separator`() {
        // As text a space sorts before every "T": left as written, the morning's log would be the later one.
        send("send-and-attempt", "2026-12-11 20:15:00")
        attempt("send-and-attempt", "2026-12-11T09:00:00Z")
        send("two-sends", "2026-12-11 20:15:00")
        send("two-sends", "2026-12-11T09:00:00Z")
        attempt("two-attempts", "2026-12-11T09:00:00Z")
        attempt("two-attempts", "2026-12-11 20:15:00")

        assertEquals(
            mapOf(
                "send-and-attempt" to "2026-12-11T20:15:00",
                "two-sends" to "2026-12-11T20:15:00",
                "two-attempts" to "2026-12-11T20:15:00",
            ),
            repo.getUserLastClimbedAtAngle(40),
        )
    }

    @Test fun `the climbs with a date are the sent and the tried climbs of the angle`() {
        // The browser takes a climb for "never climbed" when it has no date, and for "new" when it is in
        // neither status set: the two must name the same climbs.
        aLogbook()

        for (angle in listOf(40L, 25L, 0L)) {
            assertEquals(
                repo.getUserSentClimbUuidsAtAngle(angle) + repo.getUserAttemptedClimbUuidsAtAngle(angle),
                repo.getUserLastClimbedAtAngle(angle).keys,
                "$angle°",
            )
        }
    }
}
