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
        domains = listOf(LoadDomain.ELBOW), contraindications = listOf(BodyRegion.ELBOW))
    private val oneArmPull = ex("pull.one_arm_negative", ExerciseCategoryV2.PULL, 5, load = LoadMode.BODYWEIGHT_PLUS,
        equipment = listOf(EquipmentV2.PULL_UP_BAR), domains = listOf(LoadDomain.ELBOW), unilateral = true,
        contraindications = listOf(BodyRegion.ELBOW))
    private val catalog = ExerciseCatalog(1, listOf(
        ex("warmup.arm_circles", ExerciseCategoryV2.WARMUP, load = LoadMode.NONE, domains = listOf(LoadDomain.SHOULDER)),
        twoHands, oneArm, offset, pickup, pullUp, oneArmPull,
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
    ) = SessionSuggester.suggest(SuggestionInput(catalog, AthleteProfile(equipment = equipment, equipmentConfigured = true, coach = coach),
        monday, ReadinessEvaluator.evaluate(null, injuries), injuries, wish = wish, known = known))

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
        val hangs = setOf(twoHands.slug, oneArm.slug, offset.slug)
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
    fun anInjuryBringsNoWorkAboveTheAthletesLevel() {
        val elbow = listOf(hurt(InjuryRegion.ELBOW, 5))
        val fingers = suggest(elbow)
        assertFalse(oneArm.slug in slugs(fingers), "${slugs(fingers)}")
        assertTrue(SuggestionReason.NO_FINGERS_INJURY in fingers.reasons, "there is a hangboard: ${fingers.reasons}")
        val pull = suggest(elbow, SuggestionFocus.PULL_PUSH)
        assertFalse(oneArmPull.slug in slugs(pull), "${slugs(pull)}")
        assertTrue(pull.routine.items.any { !it.warmup }, "still a session: ${slugs(pull)}")
    }

    @Test
    fun whoeverCanDoItKeepsTheHealthySide() {
        val elbow = listOf(hurt(InjuryRegion.ELBOW, 5))
        assertTrue(oneArmPull.slug in slugs(suggest(elbow, SuggestionFocus.PULL_PUSH, coach = strong)), "at the athlete's level")
        assertTrue(oneArmPull.slug in slugs(suggest(elbow, SuggestionFocus.PULL_PUSH, known = setOf(oneArmPull.slug))), "known")
        var n = 0
        val block = WorkoutPlanner.plan("w", 0, WorkoutPlanner.itemFor(oneArm), catalog, emptyList(),
            listOf(hurt(InjuryRegion.WRIST, 5)), 70.0) { "id${n++}" }
        assertEquals(setOf<Side?>(Side.LEFT), block.sets.map { it.side }.toSet(), "added by hand: the healthy hand only")
    }
}
