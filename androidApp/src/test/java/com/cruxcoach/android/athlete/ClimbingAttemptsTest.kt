package com.cruxcoach.android.athlete

import android.app.Application
import com.cruxcoach.android.ui.training.AthleteScreenTest
import com.cruxcoach.athlete.logic.ClimbingLoad
import com.cruxcoach.athlete.logic.FuelTargets
import com.cruxcoach.data.repository.PersonalBoardRepositoryImpl
import com.cruxcoach.db.secure.SecureDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What makes a climbing day, and how much it counts. A board session without a logged climb is one from 15 minutes on
 * (device test of 0.2.6: a playlist looked at for two minutes was a day in the week).
 *
 * Holistic audit W18 / P2-18 (c): a day's attempts are the tries of its logged climbs, at least one each. A send's
 * try count includes the send, so a flash is one attempt – not a send plus a try.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ClimbingAttemptsTest : AthleteScreenTest() {

    private val board by lazy { PersonalBoardRepositoryImpl(SecureDatabase(secureDriver)) }
    private val today: String get() = service.today().toString()

    private fun send(uuid: String, tries: Long, time: String) = board.insertAscent(
        uuid = uuid, climbUuid = "c-$uuid", angle = 40L, isMirror = false, attemptId = 0L, bidCount = tries,
        quality = 3L, difficulty = 15L, isBenchmark = false, comment = null, climbedAt = "${today}T$time", synced = false,
        gymUuid = null, wallUuid = null, productLayoutUuid = null, climbName = uuid, difficultyAverage = 15.0,
        climbFrames = "p100r12", framesCount = 1L, boardBrand = "kilter", layoutId = 1L, externalId = null,
    )

    private fun attempt(uuid: String, tries: Long, time: String) = board.insertBid(
        uuid = uuid, climbUuid = "c-$uuid", angle = 40L, isMirror = false, bidCount = tries, comment = null,
        climbedAt = "${today}T$time", synced = false, gymUuid = null, wallUuid = null, productLayoutUuid = null,
        climbName = uuid, difficultyAverage = 15.0, boardBrand = "kilter", layoutId = 1L, externalId = null,
    )

    private fun session(seconds: Long, paused: Long = 0, sends: Long = 0, attempts: Long = 0, from: String = "18:00:00", to: String = "18:59:00") =
        board.insertBoardSession("${today}T$from", "${today}T$to", seconds, paused, sends, attempts)

    private fun minutes() = service.activities(days = 1)[today]?.climbingMinutes ?: 0

    private fun climbed() = service.activities(days = 1)[today]?.let { it.climbingMinutes > 0 || it.climbingEfforts > 0 } ?: false

    @Test
    fun `a short look without a logged climb is no climbing day`() {
        for (seconds in listOf(2 * 60L, 14 * 60L, 15 * 60L - 1)) {
            session(seconds)
            assertFalse("$seconds s", climbed())
            assertNull("$seconds s: nor the end of a training", service.lastTrainingEndedAt())
        }
        // Each on its own: together the three took half an hour.
        assertEquals(0, minutes())
    }

    @Test
    fun `from 15 minutes on a session counts without a logged climb`() {
        session(ClimbingLoad.MIN_MINUTES_WITHOUT_LOG * 60L)
        assertEquals(15, minutes())
        assertNotNull(service.lastTrainingEndedAt())
        // A look afterwards adds nothing.
        session(2 * 60L, from = "20:00:00", to = "20:02:00")
        assertEquals(15, minutes())
    }

    @Test
    fun `a break does not make a session longer`() {
        session(20 * 60L, paused = 10 * 60L)
        assertFalse(climbed())
    }

    @Test
    fun `a short session with a logged climb counts as before`() {
        session(2 * 60L, attempts = 1)
        assertEquals("one attempt", 2, minutes())
        session(3 * 60L, sends = 1, from = "20:00:00", to = "20:03:00")
        assertEquals("one send", 5, minutes())
        assertTrue(climbed())
    }

    @Test
    fun `a climb logged elsewhere on that day counts for the session too`() {
        session(10 * 60L)
        assertEquals(0, minutes())
        attempt("other-app", tries = 2, time = "18:05:00")
        assertEquals(10, minutes())
        assertEquals(2, efforts())
    }

    private fun efforts() = service.activities(days = 1)[today]?.climbingEfforts

    @Test
    fun `a flash is one attempt`() {
        send("flash", tries = 1, time = "18:00:00")
        assertEquals(1, efforts())
    }

    @Test
    fun `sends count their tries and failed climbs theirs, at least one each`() {
        send("flash", tries = 1, time = "18:00:00")
        send("third-go", tries = 3, time = "18:10:00")
        // An old row without a try count is still one climb.
        send("legacy", tries = 0, time = "18:20:00")
        attempt("project", tries = 4, time = "18:30:00")
        attempt("one-go", tries = 0, time = "18:40:00")
        // 1 + 3 + 1 + 4 + 1 – sends are not counted on top of their tries.
        assertEquals(10, efforts())
        // Without a timed session the nutrition estimates about four minutes per attempt.
        assertEquals(40, FuelTargets.climbingMinutes(service.activities(days = 1)[today]))
    }
}
