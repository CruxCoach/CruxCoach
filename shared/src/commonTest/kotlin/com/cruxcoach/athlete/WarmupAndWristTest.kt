package com.cruxcoach.athlete

import com.cruxcoach.athlete.catalog.*
import com.cruxcoach.athlete.logic.*
import com.cruxcoach.athlete.model.*
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * From the in-depth training check (#153): the hangboard ramp goes with the hangs it prepares, two-hand hangs are a
 * caution with a sore wrist and never the coach's own idea, "the week is full" names the area, and a swap stays with
 * the joint.
 */
class WarmupAndWristTest {

    private fun ex(
        slug: String, category: ExerciseCategoryV2, kind: ExerciseKind = ExerciseKind.REPS, load: LoadMode = LoadMode.BODYWEIGHT,
        equipment: List<EquipmentV2> = listOf(EquipmentV2.NONE), domains: List<LoadDomain> = emptyList(),
        unilateral: Boolean = false, contraindications: List<BodyRegion> = emptyList(),
    ) = ExerciseDefinition(slug, category, kind, load, unilateral, equipment, domains, difficulty = 1,
        defaults = Prescription(sets = 3, repsMin = 6, repsMax = 10, durationS = 10, restS = 90), contraindications = contraindications,
        tags = if (category == ExerciseCategoryV2.WARMUP) listOf("warmup") else listOf("strength"), i18n = mapOf("en" to ExerciseText(slug)))

    private val finger = listOf(BodyRegion.FINGER, BodyRegion.PULLEY)
    private val ramp = ex("warmup.finger_ramp", ExerciseCategoryV2.WARMUP, ExerciseKind.HANG, LoadMode.BODYWEIGHT_PLUS,
        listOf(EquipmentV2.HANGBOARD), listOf(LoadDomain.FINGER), contraindications = finger)
    private val maxHang = ex("finger.max_hang", ExerciseCategoryV2.FINGER, ExerciseKind.HANG, LoadMode.BODYWEIGHT_PLUS,
        listOf(EquipmentV2.HANGBOARD), listOf(LoadDomain.FINGER), contraindications = finger)
    private val sloperHang = ex("finger.sloper_hang", ExerciseCategoryV2.FINGER, ExerciseKind.HANG, LoadMode.BODYWEIGHT_PLUS,
        listOf(EquipmentV2.HANGBOARD), listOf(LoadDomain.FINGER, LoadDomain.WRIST), contraindications = listOf(BodyRegion.FINGER, BodyRegion.WRIST))
    private val pickup = ex("finger.one_arm_pickup", ExerciseCategoryV2.FINGER, ExerciseKind.HANG, LoadMode.EXTERNAL,
        listOf(EquipmentV2.PICKUP_BLOCK), listOf(LoadDomain.FINGER, LoadDomain.WRIST), unilateral = true, contraindications = finger)
    private val rotation = ex("antagonist.external_rotation", ExerciseCategoryV2.ANTAGONIST, domains = listOf(LoadDomain.SHOULDER))
    private val catalog = ExerciseCatalog(1, listOf(
        ex("warmup.arm_circles", ExerciseCategoryV2.WARMUP, load = LoadMode.NONE, domains = listOf(LoadDomain.SHOULDER)),
        ramp, maxHang, pickup,
        ex("pull.row", ExerciseCategoryV2.PULL, domains = listOf(LoadDomain.ELBOW)),
        ex("pull.curl", ExerciseCategoryV2.PULL, domains = listOf(LoadDomain.ELBOW)),
        ex("push.push_up", ExerciseCategoryV2.PUSH, domains = listOf(LoadDomain.SHOULDER)),
        rotation,
        ex("antagonist.face_pull", ExerciseCategoryV2.ANTAGONIST, domains = listOf(LoadDomain.SHOULDER)),
        ex("antagonist.wrist_curl", ExerciseCategoryV2.ANTAGONIST, domains = listOf(LoadDomain.WRIST)),
        ex("core.plank", ExerciseCategoryV2.CORE),
        ex("legs.squat", ExerciseCategoryV2.LEGS, domains = listOf(LoadDomain.LOWER_BODY)),
        ex("mobility.stretch", ExerciseCategoryV2.MOBILITY),
    ))
    private val monday = LocalDate.parse("2026-11-23")
    private val hangboard = setOf(EquipmentV2.NONE, EquipmentV2.MAT, EquipmentV2.HANGBOARD)
    private val coach = CoachProfile(experience = ExperienceBand.OVER_5, currentGrade = "7a", fingerPreference = FingerPreference.HANGBOARD)

    private fun input(equipment: Set<EquipmentV2> = hangboard, injuries: List<Injury> = emptyList(), wish: SuggestionFocus? = null) =
        SuggestionInput(catalog, AthleteProfile(equipment = equipment, equipmentConfigured = true, coach = coach), monday,
            ReadinessEvaluator.evaluate(null, injuries), injuries, wish = wish)

    private fun wrist(severity: Int) =
        Injury("w", InjuryRegion.WRIST, InjurySide.LEFT, severity = severity, climbingPaused = false, startedOn = monday.toString())

    private fun suggestion(vararg items: RoutineItem, focus: SuggestionFocus = SuggestionFocus.FINGER_STRENGTH) =
        SessionSuggestion(focus, Routine("suggestion", "s", items = items.toList()), emptyList(), 30)

    private fun slugs(s: SessionSuggestion) = s.routine.items.map { it.slug }

    // ── The ramp on the hangboard ────────────────────────────────────

    private val fingerDay = suggestion(RoutineItem(ramp.slug, sets = 4, warmup = true), RoutineItem(maxHang.slug, sets = 5), RoutineItem("pull.row", sets = 3))

    @Test
    fun theRampLeavesWithTheHangsTheAthleteTakesOut() {
        val without = SessionSuggester.withSwaps(fingerDay, mapOf(maxHang.slug to ""), catalog)
        assertEquals(listOf("pull.row"), slugs(without))
        val swapped = SessionSuggester.withSwaps(fingerDay, mapOf(maxHang.slug to pickup.slug), catalog)
        assertEquals(listOf(pickup.slug, "pull.row"), slugs(swapped))
        // Another exercise swapped: the hangs are still there, and so is their ramp.
        val other = SessionSuggester.withSwaps(fingerDay, mapOf("pull.row" to "pull.curl"), catalog)
        assertEquals(listOf(ramp.slug, maxHang.slug, "pull.curl"), slugs(other))
    }

    @Test
    fun aGeneralWarmupTakesThePlaceOfTheOnlyOne() {
        val without = SessionSuggester.withSwaps(fingerDay, mapOf(maxHang.slug to ""), catalog, input())
        assertEquals(listOf("warmup.arm_circles", "pull.row"), slugs(without))
        assertTrue(without.routine.items.first().warmup)
        // Left out on the card as well: it stays out.
        val none = SessionSuggester.withSwaps(fingerDay, mapOf(maxHang.slug to "", "warmup.arm_circles" to ""), catalog, input())
        assertEquals(listOf("pull.row"), slugs(none))
    }

    @Test
    fun theWayBackFromABreakTakesTheRampOutWithTheMaxHangs() {
        val back = ReturnState(daysOff = 30, week = 1, setsFactor = 0.5, noMaxFinger = true, fingerOnly = false, reason = ReturnReason.BREAK_LONG)
        // With the ramp as the only warm-up at hand, a day like this without the break starts with it.
        val day = input(wish = SuggestionFocus.FINGER_STRENGTH).copy(excluded = setOf("warmup.arm_circles"))
        val usual = SessionSuggester.suggest(day)
        assertTrue(slugs(usual).containsAll(listOf(ramp.slug, maxHang.slug)), "${usual.routine.items}")
        val s = SessionSuggester.suggest(day.copy(returnState = back))
        assertFalse(maxHang.slug in slugs(s), "${s.routine.items}")
        assertFalse(ramp.slug in slugs(s), "${s.routine.items}")
        // A general warm-up takes its place when there is one.
        val general = SessionSuggester.suggest(input(wish = SuggestionFocus.FINGER_STRENGTH).copy(returnState = back))
        assertTrue(general.routine.items.first().warmup, "still a warm-up: ${general.routine.items}")
    }

    // ── Two-hand hangs with a sore wrist ─────────────────────────────

    @Test
    fun twoHandHangsAreACautionWithAWristInjuryAtAnySeverity() {
        for (severity in 1..10) {
            assertEquals(InjuryVerdict.CAUTION, InjuryAdvisor.assess(maxHang, listOf(wrist(severity))).verdict, "max hang, $severity")
            assertEquals(InjuryVerdict.CAUTION, InjuryAdvisor.assess(ramp, listOf(wrist(severity))).verdict, "ramp, $severity")
        }
        // What bends the wrist itself stays ruled out, one hand stays on the healthy side, an elbow changes nothing.
        assertEquals(InjuryVerdict.AVOID, InjuryAdvisor.assess(sloperHang, listOf(wrist(5))).verdict)
        assertEquals(InjuryVerdict.ONE_SIDE_ONLY, InjuryAdvisor.assess(pickup, listOf(wrist(5))).verdict)
        val healed = wrist(5).copy(resolvedOn = monday.toString())
        assertEquals(InjuryVerdict.OK, InjuryAdvisor.assess(maxHang, listOf(healed)).verdict)
    }

    @Test
    fun theCoachPicksNoTwoHandHangWithASoreWrist() {
        for (severity in listOf(2, 6)) {
            val injured = input(injuries = listOf(wrist(severity)))
            for (day in 0..6) for (wish in listOf(null, SuggestionFocus.FINGER_STRENGTH, SuggestionFocus.PULL_PUSH)) {
                val s = SessionSuggester.suggest(injured.copy(today = monday.plus(DatePeriod(days = day)), wish = wish))
                assertTrue(slugs(s).none { it == maxHang.slug || it == ramp.slug }, "$severity, day $day, $wish: ${slugs(s)}")
            }
            // Nor as a swap, nor in its own starter workout.
            val row = suggestion(RoutineItem("pull.row"), RoutineItem(pickup.slug))
            assertTrue(SessionSuggester.alternatives(injured, row, pickup.slug).none { it.def.slug == maxHang.slug })
            val template = injured.copy(profile = injured.profile.copy(weekPlan = mapOf(1 to "builtin:" + BuiltinRoutines.FINGER_BASICS)))
            assertTrue(slugs(SessionSuggester.suggest(template)).none { it == maxHang.slug || it == ramp.slug })
        }
        assertTrue(maxHang.slug in slugs(SessionSuggester.suggest(input(wish = SuggestionFocus.FINGER_STRENGTH))), "healthy: hangs as before")
    }

    @Test
    fun aHangTheAthletePutIntoTheirOwnWorkoutStays() {
        val own = Routine("own", "Mine", items = listOf(RoutineItem(maxHang.slug, sets = 3), RoutineItem("pull.row", sets = 3)))
        val base = input(injuries = listOf(wrist(6)))
        val s = SessionSuggester.suggest(base.copy(routines = listOf(own), profile = base.profile.copy(weekPlan = mapOf(1 to own.id))))
        assertEquals(listOf(maxHang.slug, "pull.row"), slugs(s))
    }

    @Test
    fun aFingerDayWithoutHangsSaysThatTheInjuryIsWhy() {
        val injured = SessionSuggester.suggest(input(injuries = listOf(wrist(6)), wish = SuggestionFocus.FINGER_STRENGTH))
        assertTrue(SuggestionReason.NO_FINGERS_INJURY in injured.reasons, "${injured.reasons}")
        assertFalse(SuggestionReason.NO_FINGER_EQUIPMENT in injured.reasons, "there is a hangboard: ${injured.reasons}")
        val noBoard = SessionSuggester.suggest(input(equipment = setOf(EquipmentV2.NONE), injuries = listOf(wrist(6)), wish = SuggestionFocus.FINGER_STRENGTH))
        assertTrue(SuggestionReason.NO_FINGER_EQUIPMENT in noBoard.reasons, "${noBoard.reasons}")
    }

    // ── "This week already has most of these sets" ───────────────────

    @Test
    fun aFullWeekNamesTheAreasItMeans() {
        fun area(a: VolumeArea, done: Int, min: Int, max: Int) =
            AreaProgress(a, done, 0, AreaTarget(a, min, max, 2), 0.0, expectedByNow = min.toDouble())
        // Pulling has nothing yet, the balance work is nearly full: the line below the reason said "Pulling 0/4".
        val weekly = listOf(area(VolumeArea.PULL, 0, 4, 12), area(VolumeArea.PUSH, 0, 4, 12), area(VolumeArea.ANTAGONIST, 8, 5, 10),
            area(VolumeArea.CORE, 0, 4, 12), area(VolumeArea.LEGS, 0, 3, 12))
        val s = SessionSuggester.suggest(input(equipment = setOf(EquipmentV2.NONE, EquipmentV2.MAT)).copy(weekly = weekly, weekStart = monday,
            profile = input().profile.copy(equipment = setOf(EquipmentV2.NONE, EquipmentV2.MAT), coach = coach.copy(fingerPreference = FingerPreference.NONE))))
        assertTrue(SuggestionReason.WEEK_VOLUME_FULL in s.reasons, "${s.focus} ${s.reasons} ${s.routine.items}")
        assertEquals(setOf(VolumeArea.ANTAGONIST), s.weekFull)
    }

    // ── Swaps ────────────────────────────────────────────────────────

    @Test
    fun balanceWorkIsSwappedForWorkOnTheSameJoint() {
        val s = suggestion(RoutineItem(rotation.slug), focus = SuggestionFocus.PULL_PUSH)
        assertEquals(listOf("antagonist.face_pull"), SessionSuggester.alternatives(input(), s, rotation.slug).map { it.def.slug })
    }
}
