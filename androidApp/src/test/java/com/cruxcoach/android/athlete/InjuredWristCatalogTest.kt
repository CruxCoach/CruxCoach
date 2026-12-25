package com.cruxcoach.android.athlete

import com.cruxcoach.athlete.catalog.EquipmentV2
import com.cruxcoach.athlete.catalog.ExerciseCatalog
import com.cruxcoach.athlete.catalog.ExerciseKind
import com.cruxcoach.athlete.catalog.LoadDomain
import com.cruxcoach.athlete.catalog.LoadMode
import com.cruxcoach.athlete.logic.InjuryAdvisor
import com.cruxcoach.athlete.logic.InjuryVerdict
import com.cruxcoach.athlete.logic.ReadinessEvaluator
import com.cruxcoach.athlete.logic.SessionSuggester
import com.cruxcoach.athlete.logic.SuggestionFocus
import com.cruxcoach.athlete.logic.SuggestionInput
import com.cruxcoach.athlete.model.AthleteProfile
import com.cruxcoach.athlete.model.CoachProfile
import com.cruxcoach.athlete.model.ExperienceBand
import com.cruxcoach.athlete.model.Injury
import com.cruxcoach.athlete.model.InjuryRegion
import com.cruxcoach.athlete.model.InjurySide
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDate

/** The rules around a sore arm on the packaged catalogue: found on a phone with 0.2.6, where the test catalogues had no one-arm hang. */
class InjuredWristCatalogTest {

    private val catalog = ExerciseCatalog.parse(File("src/main/assets/${ExerciseCatalogStore.ASSET}").readText())
    private val today = LocalDate.parse("2026-11-23")

    private fun hurt(region: InjuryRegion, severity: Int) =
        Injury("i", region, InjurySide.RIGHT, severity = severity, climbingPaused = false, startedOn = today.toString())

    @Test
    fun `no finger hang is free of advice with a sore wrist`() {
        val hangs = catalog.all.filter { LoadDomain.FINGER in it.domains && (it.kind == ExerciseKind.HANG || it.kind == ExerciseKind.INTERVAL) }
        assertTrue(hangs.size >= 15, "only ${hangs.size} hangs")
        val free = hangs.filter { InjuryAdvisor.assess(it, listOf(hurt(InjuryRegion.WRIST, 5))).verdict == InjuryVerdict.OK }
        assertTrue(free.isEmpty(), "no word about the wrist: ${free.map { it.slug }}")
    }

    @Test
    fun `a sore elbow leaves the hangs and the pulls at body weight out, the light work stays`() {
        val elbow = listOf(hurt(InjuryRegion.ELBOW, 2))
        fun leftOut(slug: String) = InjuryAdvisor.coachLeavesOut(checkNotNull(catalog[slug]) { slug }, elbow)
        val out = listOf("finger.pinch_hang", "finger.max_hang", "finger.repeaters", "finger.one_arm_hang", "warmup.finger_ramp",
            "pull.pull_up", "pull.band_assisted_pull_up", "pull.chin_up", "pull.negative_pull_up", "pull.lock_off_hold", "pull.weighted_pull_up",
            "pull.archer_pull_up", "pull.one_arm_negative", "pull.front_lever", "power.explosive_pullups", "power.campus_ladders")
        assertTrue(out.all { leftOut(it) }, "still picked: ${out.filterNot { leftOut(it) }}")
        val stays = listOf("finger.one_arm_pickup", "pull.table_row", "pull.inverted_row", "pull.dumbbell_row", "pull.lat_pulldown",
            "pull.single_arm_lat_pulldown", "pull.hammer_curl", "push.push_up", "antagonist.reverse_wrist_curl")
        assertTrue(stays.none { leftOut(it) }, "gone: ${stays.filter { leftOut(it) }}")
        // And in whole sessions, with everything a gym has.
        val profile = AthleteProfile(equipment = EquipmentV2.entries.toSet(), equipmentConfigured = true,
            coach = CoachProfile(experience = ExperienceBand.OVER_5, currentGrade = "7c"))
        for (severity in listOf(2, 5)) for (wish in listOf(null, SuggestionFocus.FINGER_STRENGTH, SuggestionFocus.PULL_PUSH)) for (variant in 0..5) {
            val injuries = listOf(hurt(InjuryRegion.ELBOW, severity))
            val s = SessionSuggester.suggest(SuggestionInput(catalog, profile, today, ReadinessEvaluator.evaluate(null, injuries), injuries,
                wish = wish, variant = variant))
            val heavy = s.routine.items.map { catalog.fallbackFor(it.slug) }.filter { InjuryAdvisor.coachLeavesOut(it, injuries) }
            assertTrue(heavy.isEmpty(), "$severity, $wish, variant $variant: ${heavy.map { it.slug }}")
            assertTrue(s.routine.items.any { !it.warmup }, "$severity, $wish, variant $variant: no session")
        }
    }

    @Test
    fun `an injured arm brings no hard one-sided work to someone it is new to`() {
        val profile = AthleteProfile(
            equipment = setOf(EquipmentV2.NONE, EquipmentV2.MAT, EquipmentV2.HANGBOARD, EquipmentV2.PULL_UP_BAR), equipmentConfigured = true,
            coach = CoachProfile(experience = ExperienceBand.Y3_5, currentGrade = "6b"))
        for (region in listOf(InjuryRegion.FINGER, InjuryRegion.WRIST, InjuryRegion.ELBOW, InjuryRegion.SHOULDER))
            for (severity in listOf(2, 5)) for (wish in listOf(null, SuggestionFocus.FINGER_STRENGTH, SuggestionFocus.PULL_PUSH)) for (variant in 0..3) {
                val injuries = listOf(hurt(region, severity))
                val s = SessionSuggester.suggest(SuggestionInput(catalog, profile, today, ReadinessEvaluator.evaluate(null, injuries), injuries,
                    wish = wish, variant = variant))
                val hard = s.routine.items.map { catalog.fallbackFor(it.slug) }.filter { it.unilateral && it.load != LoadMode.EXTERNAL && it.difficulty >= 4 }
                assertTrue(hard.isEmpty(), "$region, $severity, $wish, variant $variant: ${hard.map { it.slug }}")
                assertTrue(s.routine.items.isNotEmpty(), "$region, $severity, $wish, variant $variant: no session")
            }
    }
}
