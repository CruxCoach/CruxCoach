package com.cruxcoach.athlete

import com.cruxcoach.athlete.catalog.*
import com.cruxcoach.athlete.logic.*
import com.cruxcoach.athlete.model.*
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * With one side hurt the coach does not turn to the hardest work there is (device check of 0.2.6): a sore right wrist
 * brought one-arm hangs at full body weight for both hands, to someone who had never hung on two.
 */
class InjuredSideTest {

    private fun ex(
        slug: String, category: ExerciseCategoryV2, difficulty: Int = 1, kind: ExerciseKind = ExerciseKind.REPS,
        load: LoadMode = LoadMode.BODYWEIGHT, equipment: List<EquipmentV2> = listOf(EquipmentV2.NONE),
        domains: List<LoadDomain> = emptyList(), unilateral: Boolean = false, contraindications: List<BodyRegion> = emptyList(),
        bothSides: List<BodyRegion> = emptyList(),
    ) = ExerciseDefinition(slug, category, kind, load, unilateral, equipment, domains, difficulty = difficulty,
        defaults = Prescription(sets = 3, repsMin = 6, repsMax = 10, durationS = 10, restS = 90), contraindications = contraindications,
        bothSides = bothSides, tags = if (category == ExerciseCategoryV2.WARMUP) listOf("warmup") else listOf("strength"),
        i18n = mapOf("en" to ExerciseText(slug)))

    private val arm = listOf(BodyRegion.FINGER, BodyRegion.PULLEY, BodyRegion.ELBOW)
    private val armDomains = listOf(LoadDomain.FINGER, LoadDomain.ELBOW)
    private val twoHands = ex("finger.bodyweight_hang", ExerciseCategoryV2.FINGER, 2, ExerciseKind.HANG,
        equipment = listOf(EquipmentV2.HANGBOARD), domains = armDomains, contraindications = arm)
    private val oneArm = ex("finger.one_arm_hang", ExerciseCategoryV2.FINGER, 5, ExerciseKind.HANG, LoadMode.BODYWEIGHT_PLUS,
        listOf(EquipmentV2.HANGBOARD), armDomains, unilateral = true, contraindications = arm)
    private val offset = ex("finger.offset_hang", ExerciseCategoryV2.FINGER, 4, ExerciseKind.HANG, LoadMode.BODYWEIGHT_PLUS,
        listOf(EquipmentV2.HANGBOARD), armDomains, unilateral = true, contraindications = arm, bothSides = arm)
    private val pickup = ex("finger.one_arm_pickup", ExerciseCategoryV2.FINGER, 2, ExerciseKind.HANG, LoadMode.EXTERNAL,
        listOf(EquipmentV2.PICKUP_BLOCK), listOf(LoadDomain.FINGER, LoadDomain.WRIST), unilateral = true, contraindications = arm)
    private val pullUp = ex("pull.pull_up", ExerciseCategoryV2.PULL, 2, equipment = listOf(EquipmentV2.PULL_UP_BAR),
        domains = listOf(LoadDomain.ELBOW, LoadDomain.SHOULDER), contraindications = listOf(BodyRegion.ELBOW, BodyRegion.SHOULDER))
    private val oneArmPull = ex("pull.one_arm_negative", ExerciseCategoryV2.PULL, 5, load = LoadMode.BODYWEIGHT_PLUS,
        equipment = listOf(EquipmentV2.PULL_UP_BAR), domains = listOf(LoadDomain.ELBOW, LoadDomain.SHOULDER), unilateral = true,
        contraindications = listOf(BodyRegion.ELBOW, BodyRegion.SHOULDER))
    /** Like the packaged one: the catalogue lists the fingers and the wrist, not the elbow. */
    private val pinch = ex("finger.pinch_hang", ExerciseCategoryV2.FINGER, 2, ExerciseKind.HANG, LoadMode.BODYWEIGHT_PLUS,
        listOf(EquipmentV2.HANGBOARD), listOf(LoadDomain.FINGER, LoadDomain.WRIST),
        contraindications = listOf(BodyRegion.FINGER, BodyRegion.PULLEY, BodyRegion.WRIST))
    private val floorRow = ex("pull.table_row", ExerciseCategoryV2.PULL, domains = listOf(LoadDomain.SHOULDER, LoadDomain.ELBOW),
        contraindications = listOf(BodyRegion.ELBOW))
    private val dumbbellRow = ex("pull.dumbbell_row", ExerciseCategoryV2.PULL, kind = ExerciseKind.LOAD_REPS, load = LoadMode.EXTERNAL,
        equipment = listOf(EquipmentV2.DUMBBELL), domains = listOf(LoadDomain.SHOULDER, LoadDomain.ELBOW), unilateral = true)
    private val catalog = ExerciseCatalog(1, listOf(
        ex("warmup.arm_circles", ExerciseCategoryV2.WARMUP, load = LoadMode.NONE, domains = listOf(LoadDomain.SHOULDER)),
        twoHands, oneArm, offset, pinch, pickup, pullUp, oneArmPull, floorRow, dumbbellRow,
        ex("push.push_up", ExerciseCategoryV2.PUSH, domains = listOf(LoadDomain.SHOULDER)),
        ex("antagonist.face_pull", ExerciseCategoryV2.ANTAGONIST, domains = listOf(LoadDomain.SHOULDER)),
        ex("core.plank", ExerciseCategoryV2.CORE),
        ex("legs.squat", ExerciseCategoryV2.LEGS, domains = listOf(LoadDomain.LOWER_BODY)),
        ex("mobility.stretch", ExerciseCategoryV2.MOBILITY),
    ))
    private val monday = LocalDate.parse("2026-11-23")
    private val hangboard = setOf(EquipmentV2.NONE, EquipmentV2.MAT, EquipmentV2.HANGBOARD, EquipmentV2.PULL_UP_BAR)
    private val strong = CoachProfile(experience = ExperienceBand.OVER_5, currentGrade = "8a")

    private fun hurt(region: InjuryRegion, severity: Int, side: InjurySide? = InjurySide.RIGHT) =
        Injury("i", region, side, severity = severity, climbingPaused = false, startedOn = monday.toString())

    private fun suggest(
        injuries: List<Injury>, wish: SuggestionFocus = SuggestionFocus.FINGER_STRENGTH, equipment: Set<EquipmentV2> = hangboard,
        coach: CoachProfile = CoachProfile(experience = ExperienceBand.Y3_5, currentGrade = "6b"), known: Set<String> = emptySet(),
        change: (SuggestionInput) -> SuggestionInput = { it },
    ) = SessionSuggester.suggest(change(SuggestionInput(catalog, AthleteProfile(equipment = equipment, equipmentConfigured = true, coach = coach),
        monday, ReadinessEvaluator.evaluate(null, injuries), injuries, wish = wish, known = known)))

    private fun slugs(s: SessionSuggestion) = s.routine.items.map { it.slug }

    @Test
    fun aHangOnOneHandLoadsThatWrist() {
        for (def in listOf(oneArm, offset)) for (severity in listOf(2, 5)) {
            val advice = InjuryAdvisor.assess(def, listOf(hurt(InjuryRegion.WRIST, severity)))
            assertEquals(InjuryVerdict.ONE_SIDE_ONLY, advice.verdict, "${def.slug}, $severity")
            assertEquals(Side.LEFT, advice.allowedSide, "${def.slug}, $severity")
        }
        // No side given, or both: a caution up to the limit, then not at all.
        for (side in listOf(null, InjurySide.BOTH)) {
            assertEquals(InjuryVerdict.CAUTION, InjuryAdvisor.assess(oneArm, listOf(hurt(InjuryRegion.WRIST, 2, side))).verdict)
            assertEquals(InjuryVerdict.AVOID, InjuryAdvisor.assess(oneArm, listOf(hurt(InjuryRegion.WRIST, 5, side))).verdict)
        }
        // Two hands stay the caution they are, and a knee has nothing to do with it.
        assertEquals(InjuryVerdict.CAUTION, InjuryAdvisor.assess(twoHands, listOf(hurt(InjuryRegion.WRIST, 5))).verdict)
        assertEquals(InjuryVerdict.OK, InjuryAdvisor.assess(oneArm, listOf(hurt(InjuryRegion.KNEE, 5))).verdict)
    }

    @Test
    fun theCoachPicksNoHangWithASoreWrist() {
        val hangs = setOf(twoHands.slug, oneArm.slug, offset.slug, pinch.slug)
        for (coach in listOf(strong, CoachProfile(experience = ExperienceBand.Y3_5, currentGrade = "6b")))
            for (side in listOf(InjurySide.RIGHT, InjurySide.BOTH, null)) for (severity in listOf(2, 5)) {
                val s = suggest(listOf(hurt(InjuryRegion.WRIST, severity, side)), coach = coach)
                assertTrue(slugs(s).none { it in hangs }, "$side, $severity: ${slugs(s)}")
                assertTrue(SuggestionReason.NO_FINGERS_INJURY in s.reasons, "$side, $severity: ${s.reasons}")
            }
        // The healthy hand keeps the lifts from the floor.
        val block = suggest(listOf(hurt(InjuryRegion.WRIST, 5)), equipment = hangboard + EquipmentV2.PICKUP_BLOCK)
        assertTrue(pickup.slug in slugs(block), "${slugs(block)}")
    }

    @Test
    fun theCoachPicksNoHangAndNoPullAtBodyWeightWithASoreElbow() {
        // The same rule as for the wrist: at any pain, also on the healthy arm, and also a hang the catalogue lists without the elbow.
        val leftOut = setOf(twoHands.slug, oneArm.slug, offset.slug, pinch.slug, pullUp.slug, oneArmPull.slug)
        val gear = hangboard + EquipmentV2.PICKUP_BLOCK + EquipmentV2.DUMBBELL
        for (coach in listOf(strong, CoachProfile(experience = ExperienceBand.Y3_5, currentGrade = "6b")))
            for (side in listOf(InjurySide.RIGHT, InjurySide.BOTH, null)) for (severity in listOf(2, 5))
                for (wish in listOf(SuggestionFocus.FINGER_STRENGTH, SuggestionFocus.PULL_PUSH)) for (equipment in listOf(hangboard, gear)) {
                    val s = suggest(listOf(hurt(InjuryRegion.ELBOW, severity, side)), wish, equipment, coach, known = leftOut)
                    assertTrue(slugs(s).none { it in leftOut }, "$side, $severity, $wish: ${slugs(s)}")
                    assertTrue(s.routine.items.any { !it.warmup }, "$side, $severity, $wish: still a session")
                }
        val healthy = suggest(emptyList()) to suggest(emptyList(), SuggestionFocus.PULL_PUSH, coach = strong)
        assertTrue(slugs(healthy.first).any { it in leftOut } && slugs(healthy.second).any { it in leftOut }, "as before without an injury")
    }

    @Test
    fun whatLoadsASoreElbowLittleStays() {
        fun picks(def: ExerciseDefinition, severity: Int) = !InjuryAdvisor.coachLeavesOut(def, listOf(hurt(InjuryRegion.ELBOW, severity)))
        for (severity in listOf(2, 5)) for (def in listOf(pickup, floorRow, dumbbellRow)) assertTrue(picks(def, severity), "${def.slug}, $severity")
        fun verdict(def: ExerciseDefinition, severity: Int) = InjuryAdvisor.assess(def, listOf(hurt(InjuryRegion.ELBOW, severity))).verdict
        // Rows with the feet on the floor: with a word of caution, from pain 4 on not at all. The healthy arm keeps the weights.
        assertEquals(InjuryVerdict.CAUTION, verdict(floorRow, 3))
        assertEquals(InjuryVerdict.AVOID, verdict(floorRow, 4))
        assertEquals(InjuryVerdict.ONE_SIDE_ONLY, verdict(dumbbellRow, 5))
        // What the athlete adds by hand follows the advice on the exercise, as before; a hang is never without a word.
        assertEquals(InjuryVerdict.CAUTION, verdict(pinch, 5))
        assertEquals(InjuryVerdict.CAUTION, verdict(pullUp, 3))
        val own = Routine("own", "Mine", items = listOf(RoutineItem(pinch.slug, sets = 3), RoutineItem("push.push_up", sets = 3)))
        val s = suggest(listOf(hurt(InjuryRegion.ELBOW, 5))) { it.copy(wish = null, routines = listOf(own), profile = it.profile.copy(weekPlan = mapOf(1 to own.id))) }
        assertEquals(listOf(pinch.slug, "push.push_up"), slugs(s))
        // A comeback plan far enough along gives them back.
        fun comeback(stage: Int) = hurt(InjuryRegion.ELBOW, 2).copy(plan = ComebackPlan(stage = stage, acknowledgedOn = monday.toString(), startedOn = monday.toString()))
        assertTrue(InjuryAdvisor.coachLeavesOut(pullUp, listOf(comeback(1))))
        assertFalse(InjuryAdvisor.coachLeavesOut(pullUp, listOf(comeback(InjuryAdvisor.REGION_OPEN_STAGE))))
    }

    @Test
    fun theCardSaysFirstWhyThereAreNoFingersToday() {
        // Finger training and 45 minutes chosen in a lighter week (device check of 0.2.6): the card only said that the week is lighter.
        val gentle = BlockState(BlockPhase.DELOAD, 1, 1, null)
        for (region in listOf(InjuryRegion.WRIST, InjuryRegion.ELBOW)) for ((minutes, usual) in listOf(90 to 45, 90 to 90)) {
            val s = suggest(listOf(hurt(region, 5))) { it.copy(minutesToday = minutes, block = gentle, profile = it.profile.copy(sessionMinutes = usual)) }
            assertEquals(listOf(SuggestionReason.NO_FINGERS_INJURY, SuggestionReason.KEPT_SHORT_THIS_WEEK), s.reasons.take(2), "${s.reasons}")
            // Nothing beside it says the opposite.
            assertFalse(SuggestionReason.EXTENDED_TO_TIME in s.reasons, "${s.reasons}")
            assertEquals(s.totalMinutes > usual, SuggestionReason.MORE_TIME_TODAY in s.reasons, "${s.totalMinutes} min: ${s.reasons}")
        }
        // Without an injury the lighter week stays the first word.
        val pull = suggest(emptyList(), SuggestionFocus.PULL_PUSH) { it.copy(minutesToday = 90, block = gentle) }
        assertEquals(SuggestionReason.KEPT_SHORT_THIS_WEEK, pull.reasons.first(), "${pull.reasons}")
        assertFalse(SuggestionReason.EXTENDED_TO_TIME in pull.reasons, "${pull.reasons}")
        // Only the time chosen: today still counts as planned, whatever the card says about it.
        val time = suggest(emptyList()) { it.copy(wish = null, minutesToday = 90, block = gentle) }
        assertTrue(PlannedTraining.summaryOf(time, monday).minutes > 0, "${time.reasons}")
    }

    @Test
    fun anInjuryBringsNoWorkAboveTheAthletesLevel() {
        val elbow = listOf(hurt(InjuryRegion.ELBOW, 5))
        val fingers = suggest(elbow)
        assertFalse(oneArm.slug in slugs(fingers), "${slugs(fingers)}")
        assertTrue(SuggestionReason.NO_FINGERS_INJURY in fingers.reasons, "there is a hangboard: ${fingers.reasons}")
        // A sore elbow leaves out every pull at body weight; with a shoulder the level decides.
        val pull = suggest(listOf(hurt(InjuryRegion.SHOULDER, 5)), SuggestionFocus.PULL_PUSH)
        assertFalse(oneArmPull.slug in slugs(pull), "${slugs(pull)}")
        assertTrue(pull.routine.items.any { !it.warmup }, "still a session: ${slugs(pull)}")
    }

    @Test
    fun whoeverCanDoItKeepsTheHealthySide() {
        val shoulder = listOf(hurt(InjuryRegion.SHOULDER, 5))
        assertTrue(oneArmPull.slug in slugs(suggest(shoulder, SuggestionFocus.PULL_PUSH, coach = strong)), "at the athlete's level")
        assertTrue(oneArmPull.slug in slugs(suggest(shoulder, SuggestionFocus.PULL_PUSH, known = setOf(oneArmPull.slug))), "known")
        var n = 0
        val block = WorkoutPlanner.plan("w", 0, WorkoutPlanner.itemFor(oneArm), catalog, emptyList(),
            listOf(hurt(InjuryRegion.WRIST, 5)), 70.0) { "id${n++}" }
        assertEquals(setOf<Side?>(Side.LEFT), block.sets.map { it.side }.toSet(), "added by hand: the healthy hand only")
    }
}
