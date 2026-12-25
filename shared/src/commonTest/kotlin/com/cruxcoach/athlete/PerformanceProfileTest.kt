package com.cruxcoach.athlete

import com.cruxcoach.athlete.catalog.*
import com.cruxcoach.athlete.logic.*
import com.cruxcoach.athlete.model.*
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PerformanceProfileTest {

    private val today = LocalDate.parse("2026-10-05")
    private val catalog = ExerciseCatalog(1, listOf(
        ExerciseDefinition("finger.max_hang", ExerciseCategoryV2.FINGER, ExerciseKind.HANG, LoadMode.BODYWEIGHT_PLUS,
            domains = listOf(LoadDomain.FINGER), i18n = mapOf("en" to ExerciseText("Max hang"))),
        ExerciseDefinition("pull.weighted_pull_up", ExerciseCategoryV2.PULL, ExerciseKind.LOAD_REPS, LoadMode.BODYWEIGHT_PLUS,
            i18n = mapOf("en" to ExerciseText("Weighted pull-up"))),
        ExerciseDefinition("pull.pull_up", ExerciseCategoryV2.PULL, ExerciseKind.REPS, LoadMode.BODYWEIGHT,
            i18n = mapOf("en" to ExerciseText("Pull-up"))),
        ExerciseDefinition("finger.one_arm_pickup", ExerciseCategoryV2.FINGER, ExerciseKind.HANG, LoadMode.EXTERNAL,
            unilateral = true, domains = listOf(LoadDomain.FINGER), i18n = mapOf("en" to ExerciseText("Pick-up"))),
    ))
    private val dayOf: (Long) -> LocalDate = { ms -> LocalDate(1970, 1, 1).plus(DatePeriod(days = (ms / 86_400_000L).toInt())) }

    private fun send(day: LocalDate, climb: String, difficulty: Double) =
        ClimbRow(day.toString(), climb, difficulty, 2, sent = true, flash = false, angle = 40, brand = "kilter",
            climbedAt = day.toString() + "T18:00:00")

    @Test
    fun weeklyTimelineFollowsTheHardestSends() {
        // Twelve weeks: six different climbs a week, one grade harder after week six.
        val rows = (0 until 12).flatMap { w ->
            val day = today.minus(DatePeriod(days = (11 - w) * 7))
            val base = if (w < 6) 20.0 else 22.0
            (0 until 6).map { i -> send(day, "w$w-c$i", base - (i % 3)) }
        }
        val timeline = PerformanceProfiles.weeklyAnchors(rows, today, flashOnly = false)
        assertTrue(timeline.isNotEmpty())
        assertTrue(timeline.last().difficulty > timeline.first().difficulty, "$timeline")
        assertTrue(timeline.zipWithNext().all { (a, b) -> b.weekStart > a.weekStart })
    }

    @Test
    fun fingerStrengthIsInPercentOfBodyWeightAndNormalisedTo20mm() {
        val hang = ExerciseSet("s1", "w", "finger.max_hang", 0, 0, durationS = 10.0, loadKg = 21.0, edgeMm = 20.0,
            bodyweightKg = 70.0, completedAt = 1L)
        // Nothing left in reserve: a set at the limit is a measurement, also when it is lower.
        val small = hang.copy(id = "s2", edgeMm = 15.0, loadKg = 7.0, rir = 0)
        val profile = PerformanceProfiles.build(emptyList(), LogbookSummary(workingDifficulty = 22.0), listOf(
            today.minus(DatePeriod(days = 10)) to hang, today to small,
        ), emptyList(), catalog, emptyList(), today, dayOf)
        assertEquals(2, profile.finger.size)
        assertEquals(130.0, profile.finger.first().pctBw, 1e-6)
        // 77 kg on 15 mm ≈ 86.6 kg on 20 mm → 123.75 %.
        assertEquals(123.75, profile.finger.last().pctBw, 1e-6)
        // 123.75 % sits in the lower half of everyone's 7a band (≈ 117–147 %).
        val position = assertNotNull(profile.fingerPosition)
        assertEquals(GradeStrengthNorms.NormSex.COMBINED, position.sex)
        assertEquals(GradeStrengthNorms.Position.WITHIN, position.position)
        assertEquals(116.68, assertNotNull(position.band).low, 1e-6)
        val range = assertNotNull(position.typicalRange)
        assertTrue(22.0 in range.lowDifficulty..range.highDifficulty, "$range")
    }

    @Test
    fun pullFallsBackToBodyweightRepsAndEstimatesAreMarked() {
        val reps = ExerciseSet("p1", "w", "pull.pull_up", 0, 0, reps = 10, bodyweightKg = 70.0, completedAt = 1L)
        val estimate = Benchmark("b1", "finger.one_arm_pickup", side = Side.RIGHT, loadKg = 30.0, durationS = 10.0,
            bodyweightKg = 70.0, source = BenchmarkSource.ESTIMATE, measuredAt = 0L)
        val profile = PerformanceProfiles.build(emptyList(), LogbookSummary(), listOf(today to reps), listOf(estimate),
            catalog, listOf(today to 70.0), today, dayOf)
        assertEquals(100.0 * (1 + 10 / 30.0), profile.pull.single().pctBw, 1e-6)
        assertTrue(profile.pickupLeft.isEmpty())
        assertEquals(StrengthSource.ESTIMATE, profile.pickupRight.single().source)
    }

    /** The finger strength over the days, from sets (each with how many days ago it was) and stored values. */
    private fun finger(sets: List<Pair<Int, ExerciseSet>>, stored: List<Benchmark> = emptyList()): List<StrengthPoint> =
        PerformanceProfiles.build(emptyList(), LogbookSummary(), sets.mapIndexed { i, (daysAgo, set) ->
            val day = today.minus(DatePeriod(days = daysAgo))
            day to set.copy(id = "s$i", workoutId = "w$daysAgo", completedAt = noon(daysAgo) + i)
        }, stored, catalog, emptyList(), today, dayOf).finger

    private fun noon(daysAgo: Int) = (today.toEpochDays().toLong() - daysAgo) * 86_400_000L + 43_200_000L

    private val hang = ExerciseSet("s", "w", "finger.max_hang", 0, 0, durationS = 10.0, loadKg = 15.0, edgeMm = 20.0, bodyweightKg = 72.0)

    private fun entered(daysAgo: Int, loadKg: Double, sets: Int? = 3, source: BenchmarkSource = BenchmarkSource.MANUAL) = Benchmark("b$daysAgo",
        "finger.max_hang", loadKg = loadKg, durationS = 10.0, edgeMm = 20.0, bodyweightKg = 72.0, source = source, measuredAt = noon(daysAgo), sets = sets)

    @Test
    fun anEasySetNeverLowersTheStrength() {
        // Device check of 0.2.6: 3 × 10 s at +15 kg entered, then one set at the same weight with "3+" in reserve.
        val points = finger(listOf(0 to hang.copy(rir = 3)), listOf(entered(3, 15.0)))
        assertEquals(87.0 / 0.9 / 72.0 * 100.0, points.first().pctBw, 1e-6)
        assertEquals(points.first().pctBw, points.last().pctBw, 1e-6)
        assertEquals(listOf(today.minus(DatePeriod(days = 3)), today), points.map { it.day })
        // The same without an entered value: what a training showed stands until a set at the limit says otherwise.
        val shown = 87.0 / 72.0 * 100.0
        fun after(set: ExerciseSet) = finger(listOf(7 to hang.copy(rir = 0), 0 to set)).last().pctBw
        val light = hang.copy(loadKg = 5.0)
        assertEquals(shown, after(light.copy(rir = 1)), 1e-6)
        assertEquals(shown, after(light), 1e-6, "no answer is no limit")
        assertEquals(77.0 / 72.0 * 100.0, after(light.copy(rir = 0)), 1e-6)
        assertEquals(77.0 / 1.07 / 72.0 * 100.0, after(light.copy(durationS = 5.0, targetDurationS = 10.0, rir = null)), 1e-6)
        assertTrue(after(hang.copy(loadKg = 20.0, rir = 2)) > shown, "a better set raises it")
    }

    @Test
    fun theBestSetOfATrainingSpeaksForIt() {
        // The last set of the day at its limit is tiredness: the first one had already shown more.
        val day = listOf(7 to hang.copy(rir = 0), 0 to hang.copy(loadKg = 12.0, rir = 1), 0 to hang.copy(loadKg = 5.0, rir = 0))
        assertEquals(87.0 / 72.0 * 100.0, finger(day).last().pctBw, 1e-6)
    }

    @Test
    fun theStoredValueLeads() {
        val stored = entered(3, 15.0)
        // Entered lower: the athlete's word.
        assertEquals(82.0 / 0.9 / 72.0 * 100.0, finger(emptyList(), listOf(stored, entered(0, 10.0))).last().pctBw, 1e-6)
        // A set that proves more has raised the stored value by its cap at most; the chart does not run ahead of it.
        val raised = entered(0, 25.0, sets = null, source = BenchmarkSource.AUTO)
        assertEquals(97.0 / 72.0 * 100.0, finger(listOf(0 to hang.copy(loadKg = 60.0, rir = 0)), listOf(stored, raised)).last().pctBw, 1e-6)
        // A self-estimate gives way to the first training.
        val guess = entered(3, 30.0, sets = null, source = BenchmarkSource.ESTIMATE)
        assertEquals(listOf(StrengthSource.ESTIMATE, StrengthSource.LOG), finger(listOf(0 to hang.copy(rir = 1)), listOf(guess)).map { it.source })
    }

    @Test
    fun trainingOnlyTheWeakerHandDoesNotLowerThePickUp() {
        val pickup = ExerciseSet("p", "w", "finger.one_arm_pickup", 0, 0, side = Side.RIGHT, durationS = 10.0, loadKg = 42.0,
            bodyweightKg = 70.0, rir = 0, completedAt = 1L)
        val profile = PerformanceProfiles.build(emptyList(), LogbookSummary(), listOf(
            today.minus(DatePeriod(days = 2)) to pickup, today to pickup.copy(id = "q", workoutId = "x", side = Side.LEFT, loadKg = 35.0),
        ), emptyList(), catalog, emptyList(), today, dayOf)
        val points = PerformanceProfiles.strengthToWeight(profile).getValue("finger.one_arm_pickup")
        assertEquals(2, points.size)
        points.forEach { assertEquals(60.0, it.pctBw, 1e-6) }
    }

    @Test
    fun correlationNeedsSixPairedWeeks() {
        val grades = (0 until 8).map { GradePoint(PerformanceProfiles.weekStart(today.minus(DatePeriod(days = (7 - it) * 7))), 18.0 + it) }
        // Four measured weeks pair with five grade weeks (a value also counts for the week after).
        val finger = grades.take(4).map { StrengthPoint(it.weekStart.plusDays(6), 100.0 + 5 * it.difficulty, StrengthSource.LOG) }
        val few = PerformanceProfiles.correlation(grades, finger)
        assertNull(few.r)
        assertEquals(1, few.missingWeeks)
        val all = grades.map { StrengthPoint(it.weekStart.plusDays(6), 100.0 + 5 * it.difficulty, StrengthSource.LOG) }
        val r = PerformanceProfiles.correlation(grades, all)
        assertEquals(1.0, r.r!!, 1e-9)
        assertEquals(0, r.missingWeeks)
        // Estimates never count as measurements.
        assertNull(PerformanceProfiles.correlation(grades, all.map { it.copy(source = StrengthSource.ESTIMATE) }).r)
    }

    @Test
    fun bottlenecksPutTheWeakestAreaFirst() {
        val hang = ExerciseSet("s1", "w", "finger.max_hang", 0, 0, durationS = 10.0, loadKg = 0.0, edgeMm = 20.0,
            bodyweightKg = 70.0, completedAt = 1L)
        val pull = ExerciseSet("p1", "w", "pull.weighted_pull_up", 1, 0, reps = 3, loadKg = 40.0, bodyweightKg = 70.0, completedAt = 1L)
        // 7b (24) climber hanging only body weight: fingers far below typical, pulling above.
        val profile = PerformanceProfiles.build(emptyList(), LogbookSummary(workingDifficulty = 24.0, flashDifficulty = 21.0),
            listOf(today to hang, today to pull), emptyList(), catalog, emptyList(), today, dayOf)
        assertEquals(BottleneckArea.FINGER, profile.bottlenecks.first().area)
        assertEquals(BottleneckReason.BELOW_TYPICAL, profile.bottlenecks.first().reason)
        assertTrue(profile.bottlenecks.last().score == null)
    }

    @Test
    fun normsPlaceValuesAndFlagImplausibleEstimates() {
        val hang = GradeStrengthNorms.Metric.FINGER_MAX_HANG_20MM
        val everyone = GradeStrengthNorms.NormSex.COMBINED
        assertEquals(GradeStrengthNorms.Position.WITHIN, GradeStrengthNorms.position(hang, 22.0, 138.0, everyone))
        assertEquals(GradeStrengthNorms.Position.BELOW, GradeStrengthNorms.position(hang, 22.0, 110.0, everyone))
        assertEquals(GradeStrengthNorms.Plausibility.UNUSUALLY_HIGH, GradeStrengthNorms.plausibility(hang, 18.0, 200.0, everyone))
    }

    @Test
    fun theProfilesSexPicksTheComparisonGroup() {
        // 7a (V6) climber with a pull-up 1RM of 1.50 × body weight: in the men's band (131–161 %), above the women's (118–144 %).
        val pull = ExerciseSet("p1", "w", "pull.weighted_pull_up", 0, 0, reps = 1, loadKg = 35.0, bodyweightKg = 70.0, completedAt = 1L)
        fun profile(sex: Sex?) = PerformanceProfiles.build(emptyList(), LogbookSummary(workingDifficulty = 22.0, flashDifficulty = 19.0),
            listOf(today to pull), emptyList(), catalog, emptyList(), today, dayOf, sex)
        val man = profile(Sex.MALE)
        assertEquals(150.0, man.pull.single().pctBw, 1e-6)
        assertEquals(GradeStrengthNorms.NormSex.MALE, man.pullPosition!!.sex)
        assertEquals(GradeStrengthNorms.Position.WITHIN, man.pullPosition!!.position)
        assertEquals(BottleneckReason.WITHIN_TYPICAL, man.bottlenecks.single { it.area == BottleneckArea.PULL }.reason)
        val woman = profile(Sex.FEMALE)
        assertEquals(Sex.FEMALE, woman.sex)
        assertEquals(GradeStrengthNorms.Position.ABOVE, woman.pullPosition!!.position)
        assertEquals(BottleneckReason.ABOVE_TYPICAL, woman.bottlenecks.single { it.area == BottleneckArea.PULL }.reason)
        // No sex or "other": everyone.
        listOf(null, Sex.OTHER).forEach { sex ->
            val p = profile(sex)
            assertEquals(GradeStrengthNorms.NormSex.COMBINED, p.pullPosition!!.sex)
            assertEquals(GradeStrengthNorms.band(GradeStrengthNorms.Metric.PULL_UP_1RM, 22.0, GradeStrengthNorms.NormSex.COMBINED), p.pullPosition!!.band)
        }
        // Without a grade there is no band, only the range of grades the value is common at.
        val noGrade = PerformanceProfiles.build(emptyList(), LogbookSummary(), listOf(today to pull), emptyList(), catalog, emptyList(),
            today, dayOf, Sex.MALE).pullPosition!!
        assertNull(noGrade.band)
        assertNull(noGrade.position)
        assertNotNull(noGrade.typicalRange)
    }

    private fun LocalDate.plusDays(n: Int): LocalDate = plus(DatePeriod(days = n))
}
