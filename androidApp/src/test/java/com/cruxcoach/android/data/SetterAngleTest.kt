package com.cruxcoach.android.data

import app.cash.sqldelight.ColumnAdapter
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.cruxcoach.data.repository.BoardRepositoryImpl
import com.cruxcoach.data.repository.LocalClimbDraft
import com.cruxcoach.db.board.BoardDatabase
import com.cruxcoach.db.board.Climbs
import com.cruxcoach.domain.board.FramesBinaryCodec
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** A climb made in CruxCoach has the angle its setter gave it last, and no other. */
class SetterAngleTest {
    private val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
    private lateinit var db: BoardDatabase
    private lateinit var repo: BoardRepositoryImpl

    @BeforeTest fun setUp() {
        BoardDatabase.Schema.create(driver)
        val frames = object : ColumnAdapter<String, ByteArray> {
            override fun decode(databaseValue: ByteArray): String = FramesBinaryCodec.decode(databaseValue)
            override fun encode(value: String): ByteArray = FramesBinaryCodec.encode(value)
        }
        db = BoardDatabase(driver, climbsAdapter = Climbs.Adapter(framesAdapter = frames))
        repo = BoardRepositoryImpl(db)
    }

    @AfterTest fun tearDown() = driver.close()

    private fun saveDraft(angle: Long, grade: Int) = repo.insertLocalDraft(
        draft = LocalClimbDraft(
            uuid = "d1", name = "Draft", description = "", framesText = "p1r12p2r13p3r14", framesHash = "hash",
            createdAt = "2026-06-08T10:00:00Z", createdByPubkey = null, moveCount = 1L,
        ),
        layoutId = 1L, angle = angle, setterGradeId = grade, bounds = null, boardBrand = "kilter",
    )

    private fun receive(angle: Long, grade: Double) = repo.upsertCommunityClimb(
        uuid = "c1", layoutId = 1L, setterUsername = null, name = "Theirs", framesText = "p1r12p2r13p3r14", description = "",
        moveCount = 1L, nostrEventId = "event", nostrDTag = "tag", createdByPubkey = "ab", framesHash = "hash",
        createdAt = "2026-06-08T10:00:00Z", angle = angle, difficultyAverage = grade, qualityAverage = null, bounds = null,
        boardBrand = "kilter",
    )

    private fun stat(uuid: String, angle: Long, grade: Double, ascents: Long = 0) = db.boardQueries.upsertClimbStat(
        climb_uuid = uuid, angle = angle, display_difficulty = grade, difficulty_average = grade, quality_average = null,
        ascensionist_count = ascents, benchmark_difficulty = null, fa_username = null, fa_at = null,
        official_kilter_difficulty = null,
    )

    private fun gradeAt(uuid: String, angle: Int) = assertNotNull(repo.getClimbByUuid(uuid, angle)).difficultyAverage

    @Test fun `a draft moved to another angle opens with that one`() {
        saveDraft(angle = 40, grade = 18)
        saveDraft(angle = 45, grade = 20)
        assertEquals(45 to 20, repo.getClimbStatsForUuid("d1"))
        assertEquals(20.0, gradeAt("d1", 45))
        assertNull(gradeAt("d1", 40), "no longer listed at the old angle")

        saveDraft(angle = 30, grade = 16)
        assertEquals(30 to 16, repo.getClimbStatsForUuid("d1"))
        assertNull(gradeAt("d1", 45))
    }

    @Test fun `a draft moved by an older version opens with its last angle`() {
        saveDraft(angle = 40, grade = 18)
        stat("d1", angle = 45, grade = 20.0)
        assertEquals(45 to 20, repo.getClimbStatsForUuid("d1"))
    }

    @Test fun `an angle that was climbed stays`() {
        saveDraft(angle = 40, grade = 18)
        stat("d1", angle = 50, grade = 22.0, ascents = 3)
        saveDraft(angle = 45, grade = 20)
        assertEquals(22.0, gradeAt("d1", 50))
        assertNull(gradeAt("d1", 40))
    }

    @Test fun `a received climb moves with its setter, a catalogue climb keeps its angles`() {
        receive(angle = 40, grade = 18.0)
        receive(angle = 45, grade = 20.0)
        assertEquals(20.0, gradeAt("c1", 45))
        assertNull(gradeAt("c1", 40))

        driver.execute(null, "UPDATE climbs SET origin = 'kilter', source = 'kilter' WHERE uuid = 'c1'", 0)
        stat("c1", angle = 30, grade = 15.0)
        assertEquals(30 to 15, repo.getClimbStatsForUuid("c1"))
        receive(angle = 45, grade = 20.0)
        assertEquals(15.0, gradeAt("c1", 30))
    }
}
