package com.cruxcoach.athlete

import com.cruxcoach.athlete.catalog.*
import com.cruxcoach.athlete.logic.*
import com.cruxcoach.athlete.model.*
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlin.math.abs
import kotlin.math.round
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Numbers of the training pages that did not fit each other or the athlete's plates (#153). */
class TrainingDisplayTest {

    private val today = LocalDate.parse("2026-10-05")
    private val dayOf: (Long) -> LocalDate = { ms -> LocalDate(1970, 1, 1).plus(DatePeriod(days = (ms / 86_400_000L).toInt())) }
    private val press = ExerciseDefinition("push.press", ExerciseCategoryV2.PUSH, ExerciseKind.LOAD_REPS, LoadMode.EXTERNAL,
        equipment = listOf(EquipmentV2.DUMBBELL), defaults = Prescription(sets = 3, repsMin = 6, repsMax = 8), i18n = mapOf("en" to ExerciseText("Press")))
    private val catalog = ExerciseCatalog(1, listOf(
        ExerciseDefinition("finger.max_hang", ExerciseCategoryV2.FINGER, ExerciseKind.HANG, LoadMode.BODYWEIGHT_PLUS,
            domains = listOf(LoadDomain.FINGER), i18n = mapOf("en" to ExerciseText("Max hang"))),
        ExerciseDefinition("pull.pull_up", ExerciseCategoryV2.PULL, ExerciseKind.REPS, LoadMode.BODYWEIGHT, i18n = mapOf("en" to ExerciseText("Pull-up"))),
    ))

    private fun pounds(kg: Double) = kg * Units.LB_PER_KG

    private fun session(loadKg: Double, reps: Int = 8, rir: Int = 3) = (0 until 3).map {
        ExerciseSet("s$it", "w", press.slug, 0, it, SetType.WORK, targetReps = 8, reps = reps, loadKg = loadKg, targetLoadKg = loadKg,
            bodyweightKg = 70.0, rir = rir, completedAt = 1_000L + it)
    }

    @Test
    fun aLoadFromKilogramTimesGoesOnPoundPlates() {
        // 5 kg lifted before the switch are 11.02 lb; plus a step the plan said 13.5 lb, which no plate makes.
        for (stepLb in listOf(1.0, 2.5, 5.0)) {
            val step = stepLb / Units.LB_PER_KG
            for (kg in listOf(5.0, 7.5, 20.0)) {
                val next = NextTargets.plan(press, WorkoutPlanner.itemFor(press), null, session(kg), null, 70.0, step, NextTargets.Steps.FULL)
                val tip = ProgressionAdvisor.evaluate(press, session(kg), step)
                for (load in listOf(next.loadKg, tip?.nextLoadKg)) {
                    val plates = pounds(load ?: error("no load for $kg kg, $stepLb lb")) / stepLb
                    assertTrue(abs(plates - round(plates)) < 1e-6, "$kg kg, step $stepLb lb: ${pounds(load)} lb")
                }
            }
        }
    }

    @Test
    fun metricLoadsAndTypedPoundsStayAsTheyAre() {
        for (step in listOf(0.5, 1.0, 1.25, 2.0, 2.5, 5.0)) {
            assertFalse(Units.isPoundStep(step), "$step kg")
            assertEquals(11.3, Units.onPlates(11.3, step))
        }
        // 12.5 lb typed by the athlete, whose own step is 5 lb.
        val typed = 12.5 / Units.LB_PER_KG
        assertEquals(typed, Units.onPlates(typed, 5 / Units.LB_PER_KG))
        // A load written into the workout is the athlete's: the plan repeats it.
        val written = WorkoutPlanner.itemFor(press).copy(loadKg = 5.0)
        assertEquals(5.0, NextTargets.plan(press, written, null, session(5.0), null, 70.0, 2.5 / Units.LB_PER_KG, NextTargets.Steps.FULL).loadKg)
    }

    @Test
    fun theProgressPageReadsTheFingerStrengthOfTheClimbingProfile() {
        // Logged on 15 mm, then a value entered: the hub named the raw load of the last set, the profile this one.
        val hang = ExerciseSet("s1", "w", "finger.max_hang", 0, 0, durationS = 10.0, loadKg = 7.0, edgeMm = 15.0, bodyweightKg = 70.0, completedAt = 1L)
        val entered = Benchmark("b", "finger.max_hang", loadKg = 14.0, durationS = 10.0, edgeMm = 20.0, bodyweightKg = 70.0,
            source = BenchmarkSource.MANUAL, measuredAt = 0L)
        val reps = ExerciseSet("p1", "w", "pull.pull_up", 0, 0, reps = 10, bodyweightKg = 70.0, completedAt = 1L)
        val before = LocalDate(1970, 1, 1).minus(DatePeriod(days = 3))
        val profile = PerformanceProfiles.build(emptyList(), LogbookSummary(), listOf(before to hang, before to reps), listOf(entered),
            catalog, emptyList(), today, dayOf)
        val map = PerformanceProfiles.strengthToWeight(profile)
        assertEquals(profile.finger, map["finger.max_hang"])
        assertEquals(listOf(123.75, 120.0), map.getValue("finger.max_hang").map { it.pctBw })
        // Pull-ups without a load are no weighted pull-up: the profile only estimates from them.
        assertEquals(setOf("finger.max_hang"), map.keys)
    }

    @Test
    fun aDayTrainedDuringAPauseIsNoPausedDay() {
        // "Climbing paused" from Monday on, trained on Tuesday and Thursday: seven paused days stood beside two trainings.
        val monday = LocalDate.parse("2026-09-28")
        val pause = listOf(PausePeriod("p", PauseReason.INJURY, monday.toString()))
        val trained = setOf(monday.plus(DatePeriod(days = 1)), monday.plus(DatePeriod(days = 3)))
        assertEquals(5, ConsistencyStreak.daysOffPaused(trained, pause, monday, today))
        assertEquals(0, ConsistencyStreak.daysOffPaused(trained, emptyList(), monday, today))
        // The running week counts up to today only; the streak itself keeps every paused day.
        assertEquals(2, ConsistencyStreak.daysOffPaused(trained, pause, monday, monday.plus(DatePeriod(days = 2))))
        assertEquals(7, ConsistencyStreak.weeksFrom(trained, pause, monday.plus(DatePeriod(days = 6)), 1).single().pausedDays)
    }
}
