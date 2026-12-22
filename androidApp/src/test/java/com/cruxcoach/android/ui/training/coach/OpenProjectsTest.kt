package com.cruxcoach.android.ui.training.coach

import com.cruxcoach.data.repository.AscentWithClimb
import org.junit.Assert.assertEquals
import org.junit.Test

/** The coach setup's project suggestions: a climb at one angle, as in the logbook. */
class OpenProjectsTest {
    private var next = 0

    private fun row(climb: String, angle: Long, send: Boolean, tries: Long, at: String) = AscentWithClimb(
        uuid = "e${next++}", climbUuid = climb, angle = angle, isMirror = false, bidCount = tries, quality = null,
        difficulty = null, comment = null, climbedAt = at, climbName = "Problem $climb", climbFrames = "",
        difficultyAverage = 20.0, isSend = send, boardBrand = "kilter",
    )

    @Test fun `a send at a less steep angle leaves the project open`() {
        val projects = openProjects(listOf(
            row("a", 25, send = true, tries = 1, at = "2026-12-01 18:00:00"),
            row("a", 40, send = false, tries = 5, at = "2026-12-02 18:00:00"),
        ))
        assertEquals(listOf("a" to 40), projects.map { it.climbUuid to it.angle })
        assertEquals(5, projects.single().tries)
    }

    @Test fun `a send at the same angle closes it`() {
        assertEquals(emptyList<CoachProject>(), openProjects(listOf(
            row("a", 40, send = false, tries = 5, at = "2026-12-02 18:00:00"),
            row("a", 40, send = true, tries = 1, at = "2026-12-03 18:00:00"),
        )))
    }

    @Test fun `a send at a steeper angle closes it, one between two angles only the less steep`() {
        val projects = openProjects(listOf(
            row("a", 20, send = false, tries = 5, at = "2026-12-02 18:00:00"),
            row("a", 50, send = true, tries = 1, at = "2026-12-01 18:00:00"),
            row("b", 35, send = false, tries = 3, at = "2026-12-03 18:00:00"),
            row("b", 40, send = true, tries = 2, at = "2026-12-04 18:00:00"),
            row("b", 45, send = false, tries = 3, at = "2026-12-05 18:00:00"),
        ))
        assertEquals(listOf("b" to 45), projects.map { it.climbUuid to it.angle })
    }

    @Test fun `tries at two angles are two projects and do not add up`() {
        val projects = openProjects(listOf(
            row("a", 40, send = false, tries = 4, at = "2026-12-02 18:00:00"),
            row("a", 45, send = false, tries = 3, at = "2026-12-03 18:00:00"),
            row("b", 40, send = false, tries = 2, at = "2026-12-04 18:00:00"),
            row("b", 45, send = false, tries = 1, at = "2026-12-05 18:00:00"),
        ))
        assertEquals(listOf(Triple("a", 45, 3), Triple("a", 40, 4)), projects.map { Triple(it.climbUuid, it.angle, it.tries) })
    }
}
