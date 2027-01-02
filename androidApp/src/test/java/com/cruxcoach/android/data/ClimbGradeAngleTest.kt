package com.cruxcoach.android.data

import app.cash.sqldelight.ColumnAdapter
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.cruxcoach.android.ui.board.shownGrade
import com.cruxcoach.data.repository.BoardRepositoryImpl
import com.cruxcoach.data.repository.ClimbTypeFilter
import com.cruxcoach.data.repository.ClimbWithStats
import com.cruxcoach.db.board.BoardDatabase
import com.cruxcoach.db.board.Climbs
import com.cruxcoach.domain.board.FramesBinaryCodec
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Own and community climbs are listed at every angle, with the grade of the angle they have one at. The list and the
 * climb's page both say which angle that is; the page showed no grade at all.
 */
class ClimbGradeAngleTest {

    private lateinit var driver: SqlDriver
    private lateinit var repo: BoardRepositoryImpl

    private val framesAdapter = object : ColumnAdapter<String, ByteArray> {
        override fun decode(databaseValue: ByteArray): String = FramesBinaryCodec.decode(databaseValue)
        override fun encode(value: String): ByteArray = FramesBinaryCodec.encode(value)
    }

    @BeforeTest
    fun setUp() {
        driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        BoardDatabase.Schema.create(driver)
        repo = BoardRepositoryImpl(BoardDatabase(driver, Climbs.Adapter(framesAdapter = framesAdapter)), driver)
        climb("one angle", 40 to 18.0)
        climb("three angles", 20 to 14.0, 35 to 16.0, 50 to 20.0)
        climb("no grade here", 45 to null, 40 to 17.0)
        climb("no grade", 40 to null)
    }

    @AfterTest
    fun tearDown() = driver.close()

    private fun climb(uuid: String, vararg stats: Pair<Int, Double?>) {
        driver.execute(
            null,
            "INSERT INTO climbs(uuid, layout_id, name, frames, board_brand, origin, source, created_by_pubkey) " +
                "VALUES ('$uuid', 1, '$uuid', x'00', 'kilter', 'cruxcoach', 'nostr', 'me')",
            0,
        )
        for ((angle, grade) in stats) driver.execute(
            null, "INSERT INTO climb_stats(climb_uuid, angle, layout_id, difficulty_average) VALUES ('$uuid', $angle, 1, $grade)", 0,
        )
    }

    private fun community(angle: Int) =
        repo.getCruxCoachClimbs(1, "kilter", angle, 0.0, 100.0, 0, ClimbTypeFilter.ALL, 0, 0L, showUngraded = true)

    private fun List<ClimbWithStats>.grades() = associate { it.uuid to (it.difficultyAverage to it.statsAngle) }

    @Test
    fun `the lists name the angle of a grade that is not the one asked for`() {
        val at45 = mapOf(
            "one angle" to (18.0 to 40),
            "three angles" to (20.0 to 50),
            "no grade here" to (17.0 to 40),
            "no grade" to (null to null),
        )
        assertEquals(at45, community(45).grades())
        assertEquals(at45, repo.getOwnClimbsForBrowse("me", 1, 45, "kilter").grades())
        assertEquals(18.0 to null, community(40).grades().getValue("one angle"))
        assertEquals(16.0 to 35, community(30).grades().getValue("three angles"))
    }

    @Test
    fun `the page shows the grade of the list`() {
        for (angle in 0..70 step 5) for (listed in community(angle)) {
            val page = checkNotNull(repo.getClimbByUuid(listed.uuid, angle))
            val shown = shownGrade(page, angle, repo.getAnglesForClimb(listed.uuid))
            assertEquals(listed.difficultyAverage?.let { it to listed.statsAngle }, shown, "${listed.uuid} at $angle")
        }
        val catalogue = checkNotNull(repo.getClimbByUuid("one angle", 45)).copy(origin = "kilter", source = "kilter")
        assertEquals(null, shownGrade(catalogue, 45, repo.getAnglesForClimb("one angle")))
    }
}
