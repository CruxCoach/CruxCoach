package com.cruxcoach.android.ui.board

import com.cruxcoach.android.fakes.TestClimb
import com.cruxcoach.data.repository.AscentWithClimb
import com.cruxcoach.domain.board.BoardBrand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The climber's own log as browse rows and the climb page show it (#120). */
class ClimbLogStatusTest {

    private val sentAt40 = setOf("sent-here")
    private val triedAt40 = setOf("tried-here")
    private val sentAngles = mapOf(
        "sent-here" to setOf(40, 25),
        "tried-here" to setOf(25),
        "sent-elsewhere" to setOf(25, 50),
    )

    private val triedAngles = mapOf(
        "tried-here" to setOf(40, 30),
        "sent-elsewhere" to setOf(30),
        "tried-elsewhere" to setOf(30, 40, 55),
    )

    private fun status(
        uuid: String,
        angles: Map<String, Set<Int>> = sentAngles,
        tried: Map<String, Set<Int>> = triedAngles,
    ) = resolveClimbLogStatus(
        uuid, angle = 40, sentAtAngle = sentAt40, attemptedAtAngle = triedAt40, sentAngles = angles, triedAngles = tried,
    )

    // ── Status from the sets and the map ─────────────────────────────

    @Test fun `a send at the angle on screen is sent, whatever else was logged`() {
        assertEquals(ClimbLogStatus.Sent, status("sent-here"))
    }

    @Test fun `a try at the angle on screen is tried there even when it was sent at another angle`() {
        assertEquals(ClimbLogStatus.Attempted, status("tried-here"))
    }

    @Test fun `a climb sent only at other angles names them`() {
        assertEquals(ClimbLogStatus.SentElsewhere(angles = listOf(25, 50), shown = listOf(25, 50)), status("sent-elsewhere"))
    }

    @Test fun `a climb tried only at other angles names them, unless one of them was a send`() {
        assertEquals(ClimbLogStatus.TriedElsewhere(angles = listOf(30, 55), shown = listOf(30, 55)), status("tried-elsewhere"))
        assertEquals(ClimbLogStatus.SentElsewhere(angles = listOf(25, 50), shown = listOf(25, 50)), status("sent-elsewhere"))
    }

    @Test fun `tries at other angles follow the same choice of two`() {
        val result = status("many", tried = mapOf("many" to setOf(20, 35, 50, 45, 70))) as ClimbLogStatus.TriedElsewhere
        assertEquals(listOf(20, 35, 45, 50, 70), result.angles)
        assertEquals(listOf(35, 45), result.shown)
        assertEquals(3, result.more)
    }

    @Test fun `nothing logged has no status`() {
        assertNull(status("never-logged"))
        assertNull(status("never-logged", angles = emptyMap()))
    }

    @Test fun `the angle on screen alone in the map is not another angle`() {
        // The map lists 40° but the status sets of 40° do not (e.g. read before a deletion): no badge rather
        // than "sent at 40°" on the 40° list.
        assertNull(status("only-40", angles = mapOf("only-40" to setOf(40))))
    }

    @Test fun `a row shows the two angles nearest the angle on screen, ascending, and counts the rest`() {
        val result = status("many", angles = mapOf("many" to setOf(20, 35, 50, 45, 70)))
        assertEquals(ClimbLogStatus.SentElsewhere(angles = listOf(20, 35, 45, 50, 70), shown = listOf(35, 45)), result)
        assertEquals(3, (result as ClimbLogStatus.SentElsewhere).more)
    }

    @Test fun `a tie in distance takes the lower angle`() {
        val result = status("tie", angles = mapOf("tie" to setOf(30, 50, 60))) as ClimbLogStatus.SentElsewhere
        assertEquals(listOf(30, 50), result.shown)
        assertEquals(1, result.more)
    }

    // ── Aliases ──────────────────────────────────────────────────────

    /** Two logbook keys of one climb: a legacy alias and its canonical uuid. */
    private val canonicalize: (Collection<String>) -> Set<String> = { uuids ->
        uuids.mapTo(LinkedHashSet()) { if (it == "legacy-alias") "canonical" else it }
    }

    @Test fun `aliases of one climb merge into one entry with every angle`() {
        val merged = logAnglesByCanonicalClimb(
            mapOf("legacy-alias" to setOf(25, 30), "canonical" to setOf(30, 45), "other" to setOf(40)),
            canonicalize,
        )
        assertEquals(mapOf("canonical" to setOf(25, 30, 45), "other" to setOf(40)), merged)
    }

    @Test fun `nothing sent merges to nothing without asking the board database`() {
        var asked = 0
        val merged = logAnglesByCanonicalClimb(emptyMap()) { asked++; it.toSet() }
        assertEquals(emptyMap<String, Set<Int>>(), merged)
        assertEquals(0, asked)
    }

    @Test fun `a logbook without aliases asks the board database once`() {
        var asked = 0
        val angles = mapOf("one" to setOf(20, 25, 30), "two" to setOf(35, 40, 45))
        assertEquals(angles, logAnglesByCanonicalClimb(angles) { asked++; it.toSet() })
        assertEquals(1, asked)
    }

    @Test fun `a row of the canonical climb sees the angles logged under its alias`() {
        val merged = logAnglesByCanonicalClimb(mapOf("legacy-alias" to setOf(25)), canonicalize)
        val lookup = ClimbLogLookup(
            angle = 40, sentAtAngle = emptySet(), attemptedAtAngle = emptySet(), sentAngles = merged, triedAngles = emptyMap(),
        )
        assertEquals(
            ClimbLogStatus.SentElsewhere(angles = listOf(25), shown = listOf(25)),
            lookup.statusOf(TestClimb.stats(uuid = "canonical")),
        )
    }

    @Test fun `MoonBoard rows show the angle on screen only`() {
        val lookup = ClimbLogLookup(
            angle = 40,
            sentAtAngle = setOf("moon-sent"),
            attemptedAtAngle = emptySet(),
            sentAngles = mapOf("moon-sent" to setOf(40), "moon-other" to setOf(25)),
            triedAngles = mapOf("moon-tried" to setOf(25)),
        )
        val sent = TestClimb.stats(uuid = "moon-sent").copy(boardBrand = BoardBrand.MOONBOARD.wireValue)
        val other = TestClimb.stats(uuid = "moon-other").copy(boardBrand = BoardBrand.MOONBOARD.wireValue)
        assertEquals(ClimbLogStatus.Sent, lookup.statusOf(sent))
        assertNull(lookup.statusOf(other))
        assertNull(lookup.statusOf(other.copy(uuid = "moon-tried")))
        assertEquals(
            ClimbLogStatus.TriedElsewhere(angles = listOf(25), shown = listOf(25)),
            lookup.statusOf(TestClimb.stats(uuid = "moon-tried")),
        )
    }

    @Test fun `the empty lookup shows nothing`() {
        assertNull(ClimbLogLookup.EMPTY.statusOf(TestClimb.stats(uuid = "any")))
    }

    // ── Climb page: per angle and the line about other angles ─────────

    private fun row(uuid: String, angle: Long, isSend: Boolean) = AscentWithClimb(
        uuid = uuid, climbUuid = "climb", angle = angle, isMirror = false, bidCount = 1, quality = null,
        difficulty = null, comment = null, climbedAt = "2026-11-29 10:00:00", climbName = "Climb", climbFrames = "",
        difficultyAverage = null, isSend = isSend,
    )

    @Test fun `a send at an angle beats tries there`() {
        val history = listOf(
            row("a", 40, isSend = false),
            row("b", 40, isSend = true),
            row("c", 40, isSend = false),
            row("d", 30, isSend = false),
        )
        assertEquals(
            mapOf(40 to OwnAngleLog.SENT, 30 to OwnAngleLog.TRIED),
            ownLogPerAngle(history, BoardBrand.KILTER),
        )
    }

    @Test fun `MoonBoard has no per-angle log`() {
        assertEquals(emptyMap<Int, OwnAngleLog>(), ownLogPerAngle(listOf(row("a", 25, isSend = true)), BoardBrand.MOONBOARD))
    }

    @Test fun `the summary lists sends then tries, each ascending, without the angle on screen`() {
        val byAngle = mapOf(
            45 to OwnAngleLog.SENT,
            35 to OwnAngleLog.SENT,
            40 to OwnAngleLog.SENT,
            30 to OwnAngleLog.TRIED,
            20 to OwnAngleLog.TRIED,
        )
        assertEquals(
            OtherAngleLogSummary(sent = listOf(35, 45), tried = listOf(20, 30)),
            otherAngleLogSummary(byAngle, currentAngle = 40),
        )
    }

    @Test fun `the summary can hold only sends or only tries`() {
        assertEquals(
            OtherAngleLogSummary(sent = listOf(25), tried = emptyList()),
            otherAngleLogSummary(mapOf(25 to OwnAngleLog.SENT, 40 to OwnAngleLog.TRIED), currentAngle = 40),
        )
        assertEquals(
            OtherAngleLogSummary(sent = emptyList(), tried = listOf(50)),
            otherAngleLogSummary(mapOf(50 to OwnAngleLog.TRIED), currentAngle = 40),
        )
    }

    @Test fun `no line without logs at other angles`() {
        assertNull(otherAngleLogSummary(emptyMap(), currentAngle = 40))
        assertNull(otherAngleLogSummary(mapOf(40 to OwnAngleLog.SENT), currentAngle = 40))
    }

    @Test fun `angles read as the app writes them`() {
        assertEquals("40°, 45°", formatLogAngles(listOf(40, 45)))
        assertEquals("", formatLogAngles(emptyList()))
    }
}
