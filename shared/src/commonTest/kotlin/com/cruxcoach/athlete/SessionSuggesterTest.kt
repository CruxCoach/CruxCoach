package com.cruxcoach.athlete

import com.cruxcoach.athlete.catalog.*
import com.cruxcoach.athlete.logic.*
import com.cruxcoach.domain.playlist.GeneratorType
import com.cruxcoach.athlete.model.*
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SessionSuggesterTest {

    private fun ex(
        slug: String, category: ExerciseCategoryV2, kind: ExerciseKind, load: LoadMode,
        equipment: List<EquipmentV2> = listOf(EquipmentV2.NONE), domains: List<LoadDomain> = emptyList(),
        tags: List<String> = emptyList(), unilateral: Boolean = false, difficulty: Int = 1,
        contraindications: List<BodyRegion> = emptyList(),
        defaults: Prescription = Prescription(sets = 3, repsMin = 6, repsMax = 10, durationS = 20, restS = 90),
    ) = ExerciseDefinition(slug, category, kind, load, unilateral, equipment, domains, difficulty = difficulty,
        defaults = defaults, contraindications = contraindications, tags = tags, i18n = mapOf("en" to ExerciseText(slug)))

    private val fingerContra = listOf(BodyRegion.FINGER, BodyRegion.PULLEY)
    private val catalog = ExerciseCatalog(1, listOf(
        ex("warmup.arm_circles", ExerciseCategoryV2.WARMUP, ExerciseKind.REPS, LoadMode.BODYWEIGHT, tags = listOf("warmup")),
        ex("warmup.finger_ramp", ExerciseCategoryV2.WARMUP, ExerciseKind.HANG, LoadMode.BODYWEIGHT_PLUS, listOf(EquipmentV2.HANGBOARD),
            listOf(LoadDomain.FINGER), listOf("warmup"), contraindications = fingerContra),
        ex("finger.max_hang", ExerciseCategoryV2.FINGER, ExerciseKind.HANG, LoadMode.BODYWEIGHT_PLUS, listOf(EquipmentV2.HANGBOARD),
            listOf(LoadDomain.FINGER), listOf("strength"), difficulty = 2, contraindications = fingerContra,
            defaults = Prescription(sets = 5, durationS = 10, restS = 180, edgeMm = 20)),
        ex("finger.one_arm_pickup", ExerciseCategoryV2.FINGER, ExerciseKind.HANG, LoadMode.EXTERNAL,
            listOf(EquipmentV2.PICKUP_BLOCK, EquipmentV2.PLATES), listOf(LoadDomain.FINGER, LoadDomain.WRIST), listOf("strength"),
            unilateral = true, difficulty = 2, contraindications = fingerContra,
            defaults = Prescription(sets = 5, durationS = 10, restS = 120, edgeMm = 20)),
        ex("pull.pull_up", ExerciseCategoryV2.PULL, ExerciseKind.REPS, LoadMode.BODYWEIGHT, listOf(EquipmentV2.PULL_UP_BAR),
            listOf(LoadDomain.ELBOW, LoadDomain.SHOULDER), listOf("strength", "finger_free"), difficulty = 2),
        ex("pull.inverted_row", ExerciseCategoryV2.PULL, ExerciseKind.REPS, LoadMode.BODYWEIGHT, listOf(EquipmentV2.RINGS),
            listOf(LoadDomain.ELBOW)),
        ex("pull.dumbbell_row", ExerciseCategoryV2.PULL, ExerciseKind.LOAD_REPS, LoadMode.EXTERNAL, listOf(EquipmentV2.DUMBBELL),
            listOf(LoadDomain.ELBOW), unilateral = true),
        ex("push.push_up", ExerciseCategoryV2.PUSH, ExerciseKind.REPS, LoadMode.BODYWEIGHT, domains = listOf(LoadDomain.SHOULDER)),
        ex("antagonist.band_external_rotation", ExerciseCategoryV2.ANTAGONIST, ExerciseKind.REPS, LoadMode.BODYWEIGHT,
            listOf(EquipmentV2.BANDS), listOf(LoadDomain.SHOULDER)),
        ex("antagonist.face_pull", ExerciseCategoryV2.ANTAGONIST, ExerciseKind.REPS, LoadMode.BODYWEIGHT, listOf(EquipmentV2.BANDS)),
        ex("core.hollow_hold", ExerciseCategoryV2.CORE, ExerciseKind.TIME, LoadMode.BODYWEIGHT, listOf(EquipmentV2.MAT)),
        ex("core.dead_bug", ExerciseCategoryV2.CORE, ExerciseKind.REPS, LoadMode.BODYWEIGHT, listOf(EquipmentV2.MAT)),
        ex("legs.goblet_squat", ExerciseCategoryV2.LEGS, ExerciseKind.LOAD_REPS, LoadMode.EXTERNAL, listOf(EquipmentV2.DUMBBELL),
            listOf(LoadDomain.LOWER_BODY)),
        ex("legs.air_squat", ExerciseCategoryV2.LEGS, ExerciseKind.REPS, LoadMode.BODYWEIGHT, domains = listOf(LoadDomain.LOWER_BODY)),
        ex("legs.reverse_lunge", ExerciseCategoryV2.LEGS, ExerciseKind.REPS, LoadMode.BODYWEIGHT, domains = listOf(LoadDomain.LOWER_BODY)),
        ex("mobility.frog", ExerciseCategoryV2.MOBILITY, ExerciseKind.TIME, LoadMode.NONE, listOf(EquipmentV2.MAT)),
        ex("mobility.pigeon", ExerciseCategoryV2.MOBILITY, ExerciseKind.TIME, LoadMode.NONE, listOf(EquipmentV2.MAT)),
        ex("mobility.open_book", ExerciseCategoryV2.MOBILITY, ExerciseKind.REPS, LoadMode.NONE, listOf(EquipmentV2.MAT)),
        ex("power.limit_bouldering", ExerciseCategoryV2.POWER, ExerciseKind.CLIMB, LoadMode.NONE, listOf(EquipmentV2.WALL),
            listOf(LoadDomain.FINGER, LoadDomain.SKIN)),
    ))

    private val home = setOf(EquipmentV2.NONE, EquipmentV2.MAT, EquipmentV2.HANGBOARD, EquipmentV2.PICKUP_BLOCK, EquipmentV2.PLATES,
        EquipmentV2.PULL_UP_BAR, EquipmentV2.BANDS, EquipmentV2.DUMBBELL)
    private val monday = LocalDate.parse("2026-10-05")
    private val profile = AthleteProfile(equipment = home, equipmentConfigured = true, sessionMinutes = 60)

    private fun input(
        profile: AthleteProfile = this.profile,
        checkin: Checkin? = null,
        injuries: List<Injury> = emptyList(),
        activities: Map<LocalDate, DayActivity> = emptyMap(),
        favorites: Set<String> = emptySet(),
        routines: List<Routine> = emptyList(),
        variant: Int = 0,
    ) = SuggestionInput(catalog, profile, monday, ReadinessEvaluator.evaluate(checkin, injuries), injuries, activities,
        favorites = favorites, routines = routines, variant = variant)

    private fun slugs(s: SessionSuggestion) = s.routine.items.map { it.slug }

    @Test
    fun aRestingExerciseStaysOutWhileSomethingElseFits() {
        // Owner 2026-10-17: what the athlete turned down does not come back at once – but no slot stays empty.
        fun pulls(s: SessionSuggestion) = s.routine.items.filter { !it.warmup && catalog[it.slug]?.category == ExerciseCategoryV2.PULL }.map { it.slug }
        val base = SessionSuggester.suggest(input().copy(wish = SuggestionFocus.PULL_PUSH))
        val first = pulls(base).first()
        val rested = SessionSuggester.suggest(input().copy(wish = SuggestionFocus.PULL_PUSH, resting = setOf(first)))
        assertTrue(pulls(rested).isNotEmpty() && pulls(rested).first() != first, "${pulls(base)} → ${pulls(rested)}")
        // The only push exercise there is stays in: resting never empties a slot.
        val onlyPush = SessionSuggester.suggest(input().copy(wish = SuggestionFocus.PULL_PUSH, resting = setOf("push.push_up")))
        assertTrue("push.push_up" in slugs(onlyPush), "${slugs(onlyPush)}")
    }

    @Test
    fun aTurnedDownExerciseGetsNoNoveltyBonus() {
        // Simulation 2026-10-17: "not trained for long" pushed a rejected exercise straight back after its rest.
        fun pulls(s: SessionSuggestion) = s.routine.items.filter { !it.warmup && catalog[it.slug]?.category == ExerciseCategoryV2.PULL }.map { it.slug }
        val longAgo = monday.minus(DatePeriod(days = 30))
        val recent = monday.minus(DatePeriod(days = 1))
        // The pull-up was not done for a month (full novelty), the row yesterday: the pull-up leads …
        val fresh = input().copy(wish = SuggestionFocus.PULL_PUSH, lastTrained = mapOf("pull.pull_up" to longAgo, "pull.dumbbell_row" to recent))
        assertEquals("pull.pull_up", pulls(SessionSuggester.suggest(fresh)).first())
        // … unless the athlete turned it down: then its old age is no reason to bring it back.
        val disliked = fresh.copy(affinity = mapOf("pull.pull_up" to -1.0))
        assertEquals("pull.dumbbell_row", pulls(SessionSuggester.suggest(disliked)).first())
    }

    @Test
    fun aSessionTakesOneExerciseFromAProgressionChain() {
        // Device test 2026-10-17: weighted pull-ups and, at 90 minutes, negative pull-ups two steps down the same chain.
        val chained = ExerciseCatalog(1, catalog.all.map {
            if (it.slug == "pull.pull_up") it.copy(easier = "pull.negative_pull_up", harder = "pull.weighted_pull_up") else it
        } + listOf(
            ex("pull.negative_pull_up", ExerciseCategoryV2.PULL, ExerciseKind.REPS, LoadMode.BODYWEIGHT, listOf(EquipmentV2.PULL_UP_BAR),
                listOf(LoadDomain.ELBOW), difficulty = 2).copy(harder = "pull.pull_up"),
            ex("pull.weighted_pull_up", ExerciseCategoryV2.PULL, ExerciseKind.LOAD_REPS, LoadMode.BODYWEIGHT_PLUS,
                listOf(EquipmentV2.PULL_UP_BAR, EquipmentV2.PLATES), listOf(LoadDomain.ELBOW), difficulty = 3).copy(easier = "pull.pull_up"),
        ))
        val chain = setOf("pull.negative_pull_up", "pull.pull_up", "pull.weighted_pull_up")
        for (variant in 0..5) {
            val s = SessionSuggester.suggest(input(variant = variant).copy(catalog = chained, wish = SuggestionFocus.PULL_PUSH, minutesToday = 90))
            val picked = s.routine.items.filter { !it.warmup && it.slug in chain }.map { it.slug }
            assertTrue(picked.size <= 1, "variant $variant: $picked")
        }
    }

    // ── The athlete's choice for today (owner 2026-10-15) ──

    @Test
    fun theFirstTrainingIsNoFingerSessionByItself() {
        // Owner 2026-11-22: before the first training the coach knows nothing about the fingers (no logbook yet).
        assertEquals(SuggestionFocus.FINGER_STRENGTH, SessionSuggester.suggest(input()).focus)
        val first = SessionSuggester.suggest(input().copy(firstTraining = true))
        assertTrue(first.focus != SuggestionFocus.FINGER_STRENGTH && SuggestionReason.FINGERS_RESTED !in first.reasons, "${first.focus} ${first.reasons}")
        // Chosen by the athlete it still runs.
        assertEquals(SuggestionFocus.FINGER_STRENGTH, SessionSuggester.suggest(input().copy(firstTraining = true, wish = SuggestionFocus.FINGER_STRENGTH)).focus)
    }

    @Test
    fun aChosenKindWinsOverTheRotation() {
        val fresh = SessionSuggester.suggest(input())
        assertEquals(SuggestionFocus.FINGER_STRENGTH, fresh.focus)
        val pull = SessionSuggester.suggest(input().copy(wish = SuggestionFocus.PULL_PUSH))
        assertEquals(SuggestionFocus.PULL_PUSH, pull.focus)
        assertEquals(SuggestionReason.CHOSEN_TODAY, pull.reasons.first())
        assertTrue(pull.routine.items.none { catalog[it.slug]?.category == ExerciseCategoryV2.FINGER })
        // Device test 2026-10-16: "Beine & Rumpf" got negative pull-ups from the weekly plan's pull deficit.
        val weekly = listOf(AreaProgress(VolumeArea.PULL, 0, 0, AreaTarget(VolumeArea.PULL, 7, 12, 2), 0.0, expectedByNow = 5.0),
            AreaProgress(VolumeArea.LEGS, 0, 0, AreaTarget(VolumeArea.LEGS, 3, 9, 1), 0.0, expectedByNow = 2.0))
        val legs = SessionSuggester.suggest(input().copy(wish = SuggestionFocus.LEGS_CORE, weekly = weekly, weekStart = monday))
        assertEquals(SuggestionFocus.LEGS_CORE, legs.focus)
        assertTrue(legs.routine.items.none { !it.warmup && catalog[it.slug]?.category == ExerciseCategoryV2.PULL }, "${slugs(legs)}")
        // A board day at a place with nothing to climb on: pull and push, and why.
        val board = SessionSuggester.suggest(input().copy(wish = SuggestionFocus.BOARD_DAY))
        assertEquals(SuggestionFocus.PULL_PUSH, board.focus)
        assertEquals(SuggestionReason.NO_WALL_HERE, board.reasons.first(), "${board.reasons}")
        val gym = profile.copy(equipment = home + EquipmentV2.BOARD)
        assertEquals(SuggestionFocus.BOARD_DAY, SessionSuggester.suggest(input(profile = gym).copy(wish = SuggestionFocus.BOARD_DAY)).focus)
        val stretch = SessionSuggester.suggest(input().copy(wish = SuggestionFocus.MOBILITY_RECOVERY))
        assertEquals(SuggestionFocus.MOBILITY_RECOVERY, stretch.focus)
        assertTrue(stretch.routine.items.isNotEmpty() && stretch.routine.items.all { catalog[it.slug]?.category == ExerciseCategoryV2.MOBILITY })
    }

    // ── Weekly maximum (training simulation, issue #59) ──

    private fun area(a: VolumeArea, done: Int, min: Int, max: Int) = AreaProgress(a, done, if (done > 0) 1 else 0, AreaTarget(a, min, max, 1), 0.0)
    private val noFingers = profile.copy(coach = CoachProfile(fingerPreference = FingerPreference.NONE))
    private fun areaSets(s: SessionSuggestion, a: VolumeArea) = s.routine.items.filter { !it.warmup }.sumOf { item ->
        val def = catalog.fallbackFor(item.slug)
        if (WeeklyVolume.areaOf(def) == a) item.sets * (if (def.unilateral && item.sides == SideMode.BOTH) 2 else 1) else 0
    }

    @Test
    fun aSessionNeverPlansMoreOfAnAreaThanTheWeekStillAllows() {
        // Simulation: a 60-minute legs-and-core day filled 16 leg sets against a weekly maximum of 10.
        val friday = monday.plus(DatePeriod(days = 4))
        val weekly = listOf(area(VolumeArea.PULL, 8, 7, 12), area(VolumeArea.PUSH, 5, 4, 8), area(VolumeArea.ANTAGONIST, 6, 5, 10),
            area(VolumeArea.LEGS, 7, 3, 9), area(VolumeArea.CORE, 0, 6, 12))
        val s = SessionSuggester.suggest(input(profile = noFingers).copy(today = friday, weekly = weekly, weekStart = monday))
        assertEquals(SuggestionFocus.LEGS_CORE, s.focus, "${s.reasons}")
        assertTrue(areaSets(s, VolumeArea.LEGS) <= 2, "${s.routine.items}")
        assertTrue(areaSets(s, VolumeArea.CORE) <= 12, "${s.routine.items}")
        assertTrue(SuggestionReason.WEEKLY_TARGET in s.reasons)
    }

    @Test
    fun aWeekWithoutRoomLeftSuggestsMobilityInsteadOfAFewLonelySets() {
        val sunday = monday.plus(DatePeriod(days = 6))
        val full = listOf(area(VolumeArea.PULL, 12, 7, 12), area(VolumeArea.PUSH, 8, 4, 8), area(VolumeArea.ANTAGONIST, 10, 5, 10),
            area(VolumeArea.LEGS, 9, 3, 9), area(VolumeArea.CORE, 12, 6, 12))
        val s = SessionSuggester.suggest(input(profile = noFingers).copy(today = sunday, weekly = full, weekStart = monday))
        assertEquals(SuggestionFocus.MOBILITY_RECOVERY, s.focus, "${s.reasons} ${s.routine.items}")
        assertTrue(s.routine.items.isNotEmpty() && s.routine.items.all { catalog[it.slug]?.category == ExerciseCategoryV2.MOBILITY })
    }

    @Test
    fun theBlockAfterClimbingStaysWithinTheWeek() {
        // Simulation: two antagonist exercises after each of three climbing days made 19 antagonist sets against a maximum of 11.
        val today = monday.plus(DatePeriod(days = 4))
        val climbed = mapOf(today to DayActivity(today.toString(), climbingMinutes = 120, climbIntensity = ClimbIntensity.HARD))
        fun addOn(antagonistDone: Int) = SessionSuggester.suggest(input(activities = climbed).copy(today = today, climbingToday = true,
            weekly = listOf(area(VolumeArea.ANTAGONIST, antagonistDone, 5, 11), area(VolumeArea.CORE, 0, 4, 10)), weekStart = monday))
        val room = addOn(antagonistDone = 4)
        assertTrue(room.addOn, "${room.reasons}")
        assertTrue(areaSets(room, VolumeArea.ANTAGONIST) in 1..7, "${room.routine.items}")
        val full = addOn(antagonistDone = 11)
        assertTrue(full.addOn)
        assertEquals(0, areaSets(full, VolumeArea.ANTAGONIST), "${full.routine.items}")
        assertTrue(full.routine.items.any { !it.warmup }, "the block keeps something to do")
    }

    @Test
    fun climbingPlannedLaterThisWeekKeepsItsShareOfTheRoom() {
        // Simulation: Tuesday's pull training filled the week's room, and Wednesday's and Friday's bouldering went over it.
        val tuesday = monday.plus(DatePeriod(days = 1))
        val weekly = listOf(area(VolumeArea.PULL, 0, 4, 8), area(VolumeArea.PUSH, 0, 4, 8), area(VolumeArea.ANTAGONIST, 0, 5, 10),
            area(VolumeArea.LEGS, 9, 3, 9), area(VolumeArea.CORE, 0, 4, 10))
        fun suggest(p: AthleteProfile, activities: Map<LocalDate, DayActivity> = emptyMap()) =
            SessionSuggester.suggest(input(profile = p, activities = activities).copy(today = tuesday, weekly = weekly, weekStart = monday))
        val free = suggest(noFingers)
        assertEquals(SuggestionFocus.PULL_PUSH, free.focus, "${free.reasons}")
        assertTrue(areaSets(free, VolumeArea.PULL) > 4, "${free.routine.items}")
        // Two hard bouldering days ahead add two pull sets each: four are left for today.
        val held = suggest(noFingers.copy(weekPlan = mapOf(3 to "climb:gym_boulder:hard", 5 to "climb:gym_boulder:hard")))
        assertEquals(SuggestionFocus.PULL_PUSH, held.focus, "${held.reasons}")
        assertTrue(areaSets(held, VolumeArea.PULL) in 2..4, "${held.routine.items}")
        assertTrue(SuggestionReason.WEEK_VOLUME_CLIMBING_AHEAD in held.reasons, "${held.reasons}")
        assertTrue(SuggestionReason.WEEK_VOLUME_FULL !in held.reasons, "${held.reasons}")
        // The usual climbing days: as hard as last logged on that weekday, else volume days (one pull set each).
        val usual = noFingers.copy(coach = noFingers.coach.copy(climbingDays = setOf(3, 5)))
        assertTrue(areaSets(suggest(usual), VolumeArea.PULL) in 2..6, "${suggest(usual).routine.items}")
        val hardLastWeek = listOf(3, 5).associate { d ->
            val day = monday.plus(DatePeriod(days = d - 8))
            day to DayActivity(day.toString(), climbingMinutes = 120, climbIntensity = ClimbIntensity.HARD)
        }
        val learned = suggest(usual, hardLastWeek)
        assertTrue(areaSets(learned, VolumeArea.PULL) in 2..4, "${learned.routine.items}")
    }

    @Test
    fun aBoardDayTodayReplacesKeepsNoRoomForItself() {
        // Review of #98: with the board day skipped for sore skin, the cap still kept 2 pull and 1 core sets free for it,
        // trimmed today's pulling and said "the climbing you still plan this week" next to "board skipped today".
        // Pulling is the only area short of its goal, with room for two more sets: exactly a hard board day's share.
        val tuesday = monday.plus(DatePeriod(days = 1))
        val weekly = listOf(area(VolumeArea.PULL, 2, 4, 4), area(VolumeArea.PUSH, 4, 4, 8), area(VolumeArea.ANTAGONIST, 5, 5, 10),
            area(VolumeArea.LEGS, 9, 3, 9), area(VolumeArea.CORE, 4, 4, 10))
        val sore = Checkin(tuesday.toString(), 0, skin = 1)
        fun suggest(p: AthleteProfile) = SessionSuggester.suggest(input(profile = p, checkin = sore)
            .copy(today = tuesday, weekly = weekly, weekStart = monday))
        val free = suggest(noFingers)
        val skipped = suggest(noFingers.copy(weekPlan = mapOf(2 to PLAN_BOARD)))
        assertTrue(SuggestionReason.BOARD_SKIPPED_TODAY in skipped.reasons, "${skipped.reasons}")
        assertTrue(SuggestionReason.WEEK_VOLUME_CLIMBING_AHEAD !in skipped.reasons, "${skipped.reasons}")
        // The skipped board day keeps no pull room for itself: today pulls as much as on a day without it.
        assertTrue(areaSets(free, VolumeArea.PULL) > 0, "${free.focus} ${free.reasons} ${free.routine.items}")
        assertEquals(free.focus, skipped.focus, "${skipped.reasons}")
        assertEquals(areaSets(free, VolumeArea.PULL), areaSets(skipped, VolumeArea.PULL), "${skipped.routine.items}")
    }

    @Test
    fun climbingThatAnInjuryPausesOrAComebackStageHoldsBackKeepsNoRoom() {
        // Review of #59's fixes: an injury that pauses climbing, or a comeback stage that allows only easy climbing,
        // cancels this week's hard bouldering, so its pull credit must not shorten today's training.
        val tuesday = monday.plus(DatePeriod(days = 1))
        val weekly = listOf(area(VolumeArea.PULL, 0, 4, 8), area(VolumeArea.PUSH, 0, 4, 8), area(VolumeArea.ANTAGONIST, 0, 5, 10),
            area(VolumeArea.LEGS, 9, 3, 9), area(VolumeArea.CORE, 0, 4, 10))
        val climbing = noFingers.copy(weekPlan = mapOf(3 to "climb:gym_boulder:hard", 5 to "climb:gym_boulder:hard"))
        val paused = Injury("i", InjuryRegion.FINGER, InjurySide.LEFT, severity = 5, climbingPaused = true, startedOn = "2026-10-01")
        val easyStage = Injury("s", InjuryRegion.SHOULDER, InjurySide.RIGHT, severity = 3, climbingPaused = false, startedOn = "2026-10-01",
            plan = ComebackPlan(stage = 1, acknowledgedOn = "2026-10-02", startedOn = "2026-10-02"))
        assertEquals(ClimbingLevel.EASY, Comeback.climbingLevel(easyStage))
        for (injury in listOf(paused, easyStage)) {
            fun suggest(p: AthleteProfile) = SessionSuggester.suggest(input(profile = p, injuries = listOf(injury))
                .copy(today = tuesday, weekly = weekly, weekStart = monday))
            val held = suggest(climbing)
            assertTrue(SuggestionReason.WEEK_VOLUME_CLIMBING_AHEAD !in held.reasons, "${injury.region}: ${held.reasons}")
            assertEquals(areaSets(suggest(noFingers), VolumeArea.PULL), areaSets(held, VolumeArea.PULL), "${injury.region}: ${held.routine.items}")
        }
    }

    @Test
    fun aDayWithoutRoomForItsKindTrainsTheOtherKindBeforeMobility() {
        // Simulation: pull and core were full from climbing and the day became mobility, while legs were still at 0.
        val saturday = monday.plus(DatePeriod(days = 5))
        // Push has the most left, but only one push exercise fits the equipment: a few lonely push sets.
        val weekly = listOf(area(VolumeArea.PULL, 9, 5, 9), area(VolumeArea.PUSH, 0, 4, 8), area(VolumeArea.ANTAGONIST, 8, 4, 8),
            area(VolumeArea.LEGS, 1, 3, 6), area(VolumeArea.CORE, 8, 3, 8), area(VolumeArea.MOBILITY, 6, 2, 6))
        val s = SessionSuggester.suggest(input(profile = noFingers).copy(today = saturday, weekly = weekly, weekStart = monday))
        assertEquals(SuggestionFocus.LEGS_CORE, s.focus, "${s.reasons} ${s.routine.items}")
        assertTrue(areaSets(s, VolumeArea.LEGS) in 2..5, "${s.routine.items}")
        assertEquals(SuggestionReason.WEEKLY_TARGET, s.reasons.first(), "${s.reasons}")
        assertTrue(SuggestionReason.WEEK_VOLUME_DONE !in s.reasons && SuggestionReason.PULL_LONGER_AGO !in s.reasons, "${s.reasons}")
        // Legs full too: mobility as before.
        val full = weekly.map { if (it.area == VolumeArea.LEGS) area(VolumeArea.LEGS, 6, 3, 6) else it }
        val rest = SessionSuggester.suggest(input(profile = noFingers).copy(today = saturday, weekly = full, weekStart = monday))
        assertEquals(SuggestionFocus.MOBILITY_RECOVERY, rest.focus, "${rest.reasons} ${rest.routine.items}")
    }

    @Test
    fun usedUpTrainingDaysMeanRecoveryUnlessAKindIsChosen() {
        // Owner 2026-11-06 (#59): once the week's training days are used up, recovery by default, training one tap away.
        val friday = monday.plus(DatePeriod(days = 4))
        val fourDays = (0 until 4).associate { i -> monday.plus(DatePeriod(days = i)).let { it to DayActivity(it.toString(), workoutMinutes = 60) } }
        val fourPerWeek = profile.copy(coach = CoachProfile(trainingDaysPerWeek = 4))
        val rest = SessionSuggester.suggest(input(profile = fourPerWeek, activities = fourDays).copy(today = friday, weekStart = monday))
        assertEquals(SuggestionFocus.MOBILITY_RECOVERY, rest.focus, "${rest.reasons}")
        assertEquals(SuggestionReason.WEEK_DAYS_DONE, rest.reasons.first())
        assertTrue(rest.totalMinutes <= 25, "${rest.totalMinutes} min")
        // A chosen kind still trains.
        val chosen = SessionSuggester.suggest(input(profile = fourPerWeek, activities = fourDays).copy(today = friday, weekStart = monday,
            wish = SuggestionFocus.PULL_PUSH))
        assertEquals(SuggestionFocus.PULL_PUSH, chosen.focus)
        // Days left, or no answer in the setup: training as before.
        val fivePerWeek = profile.copy(coach = CoachProfile(trainingDaysPerWeek = 5))
        assertTrue(SessionSuggester.suggest(input(profile = fivePerWeek, activities = fourDays).copy(today = friday, weekStart = monday))
            .focus != SuggestionFocus.MOBILITY_RECOVERY)
        assertTrue(SessionSuggester.suggest(input(activities = fourDays).copy(today = friday, weekStart = monday)).focus != SuggestionFocus.MOBILITY_RECOVERY)
        // The short daily sessions of a comeback plan are rehab, not training days (found by the simulation).
        val rehab = fourDays.mapValues { (_, a) -> a.copy(workoutMinutes = 8, comebackMinutes = 8) }
        assertTrue(SessionSuggester.suggest(input(profile = fourPerWeek, activities = rehab).copy(today = friday, weekStart = monday))
            .focus != SuggestionFocus.MOBILITY_RECOVERY)
        val both = fourDays.mapValues { (_, a) -> a.copy(workoutMinutes = 68, comebackMinutes = 8) }
        assertEquals(SuggestionFocus.MOBILITY_RECOVERY,
            SessionSuggester.suggest(input(profile = fourPerWeek, activities = both).copy(today = friday, weekStart = monday)).focus)
        // "Train anyway" on the recovery card (owner 2026-11-06): the training without the day limit, nothing else changes.
        val anyway = SessionSuggester.suggest(input(profile = fourPerWeek, activities = fourDays).copy(today = friday, weekStart = monday, beyondWeekDays = true))
        assertTrue(anyway.focus != SuggestionFocus.MOBILITY_RECOVERY && SuggestionReason.WEEK_DAYS_DONE !in anyway.reasons, "${anyway.focus} ${anyway.reasons}")
        val sevenPerWeek = profile.copy(coach = CoachProfile(trainingDaysPerWeek = 7))
        val unlimited = SessionSuggester.suggest(input(profile = sevenPerWeek, activities = fourDays).copy(today = friday, weekStart = monday))
        assertEquals(unlimited.routine.items.map { it.slug }, anyway.routine.items.map { it.slug })
    }

    @Test
    fun aChosenFingerDayStillRespectsTiredFingersAndTheEquipment() {
        val tired = SessionSuggester.suggest(input(checkin = Checkin(monday.toString(), 0, fingers = 1)).copy(wish = SuggestionFocus.FINGER_STRENGTH))
        assertEquals(SuggestionFocus.PULL_PUSH, tired.focus)
        assertTrue(SuggestionReason.FINGERS_TIRED in tired.reasons, "${tired.reasons}")
        // At a place without hangboard or block: no finger day, and the first reason says why.
        val bare = profile.copy(equipment = setOf(EquipmentV2.NONE, EquipmentV2.MAT))
        val noGear = SessionSuggester.suggest(input(profile = bare).copy(wish = SuggestionFocus.FINGER_STRENGTH))
        assertEquals(SuggestionFocus.PULL_PUSH, noGear.focus)
        assertEquals(SuggestionReason.NO_FINGER_EQUIPMENT, noGear.reasons.first(), "${noGear.reasons}")
        assertEquals(SuggestionReason.FINGERS_TIRED, tired.reasons.first(), "${tired.reasons}")
    }

    @Test
    fun whatHurtsTodayIsSparedWithoutBecomingAnInjury() {
        val checkin = Checkin(monday.toString(), 0, sore = setOf(InjuryRegion.SHOULDER))
        val sore = Soreness.injuries(checkin)
        assertEquals(1, sore.size)
        val s = SessionSuggester.suggest(input(checkin = checkin, injuries = sore).copy(wish = SuggestionFocus.PULL_PUSH))
        // Said first: the short list is the spared shoulder, not a whim of the coach.
        assertEquals(SuggestionReason.SPARED_TODAY, s.reasons.first(), "${s.reasons}")
        // Push-ups and the band rotation load the shoulder: left out today.
        assertTrue(s.routine.items.none { catalog[it.slug]?.domains?.contains(LoadDomain.SHOULDER) == true }, "${slugs(s)}")
        // Sore fingers keep the day off the wall and away from finger load.
        val fingers = Checkin(monday.toString(), 0, sore = setOf(InjuryRegion.FINGER))
        val f = SessionSuggester.suggest(input(checkin = fingers, injuries = Soreness.injuries(fingers)))
        assertTrue(f.routine.items.none { catalog[it.slug]?.category == ExerciseCategoryV2.FINGER && it.warmup.not() }, "${slugs(f)}")
    }

    @Test
    fun restWhenSick() {
        val s = SessionSuggester.suggest(input(checkin = Checkin(monday.toString(), 0, sick = true)))
        assertEquals(SuggestionFocus.REST, s.focus)
        assertEquals(SuggestionReason.SICK, s.reasons.first())
        assertTrue(s.estimatedMinutes <= 10, "was ${s.estimatedMinutes}")
        assertTrue(slugs(s).all { catalog[it]!!.category == ExerciseCategoryV2.MOBILITY })
    }

    @Test
    fun aPlannedStarterWorkoutLeavesOutWhatThePlaceLacks() {
        // Phone check 2026-11-21: "Zug & Antagonist" at a home without bands still listed Face Pulls and the band
        // rotation, and ring rows at a home without rings.
        val noBands = profile.copy(equipment = home - EquipmentV2.BANDS,
            weekPlan = mapOf(1 to "builtin:" + BuiltinRoutines.PULL_ANTAGONIST))
        val s = SessionSuggester.suggest(input(profile = noBands))
        assertEquals(SuggestionFocus.PLANNED, s.focus)
        assertTrue(slugs(s).none { catalog.fallbackFor(it).equipment.any { e -> e == EquipmentV2.BANDS || e == EquipmentV2.RINGS } },
            "${slugs(s)}")
        assertTrue("pull.pull_up" in slugs(s) && "push.push_up" in slugs(s), "${slugs(s)}")
        // What has to go is replaced where the same kind of work is there: ring rows by the dumbbell row
        // ([SessionSuggester.fitTemplate]). Nothing without bands does the face pulls' job in this catalogue: they go.
        assertTrue("pull.dumbbell_row" in slugs(s), "${slugs(s)}")
    }

    @Test
    fun anOwnWorkoutKeepsItsExercisesWhateverThePlaceHas() {
        // The athlete's own plan stays as they built it; only the starter templates follow the place.
        val mine = Routine("r1", "Mine", items = listOf(RoutineItem("pull.pull_up"), RoutineItem("antagonist.face_pull")))
        val s = SessionSuggester.suggest(input(profile = profile.copy(equipment = home - EquipmentV2.BANDS,
            weekPlan = mapOf(1 to "r1")), routines = listOf(mine)))
        assertEquals(listOf("pull.pull_up", "antagonist.face_pull"), slugs(s))
    }

    @Test
    fun weekPlanWins() {
        val mine = Routine("r1", "Mine", items = listOf(RoutineItem("legs.air_squat"), RoutineItem("core.dead_bug")))
        val s = SessionSuggester.suggest(input(profile = profile.copy(weekPlan = mapOf(1 to "r1")), routines = listOf(mine)))
        assertEquals(SuggestionFocus.PLANNED, s.focus)
        assertEquals("r1", s.plannedEntry)
        assertEquals(listOf("legs.air_squat", "core.dead_bug"), slugs(s))
        assertEquals(SuggestionReason.WEEK_PLAN, s.reasons.first())
    }

    @Test
    fun plannedBoardDayIsReplacedWhileClimbingIsPaused() {
        val injury = Injury("i", InjuryRegion.FINGER, InjurySide.LEFT, severity = 5, climbingPaused = true, startedOn = "2026-10-01")
        val s = SessionSuggester.suggest(input(profile = profile.copy(weekPlan = mapOf(1 to PLAN_BOARD)), injuries = listOf(injury)))
        assertEquals(SuggestionFocus.INJURY_SAFE, s.focus)
        assertTrue(SuggestionReason.PLAN_REPLACED_FOR_INJURY in s.reasons)
    }

    @Test
    fun injurySafeKeepsOneArmPickupAndPullUpsWithoutWallOrTwoArmFingerWork() {
        val injury = Injury("i", InjuryRegion.FINGER, InjurySide.LEFT, severity = 5, climbingPaused = true, startedOn = "2026-10-01")
        val s = SessionSuggester.suggest(input(injuries = listOf(injury)))
        assertEquals(SuggestionFocus.INJURY_SAFE, s.focus)
        val picked = slugs(s)
        assertTrue("finger.one_arm_pickup" in picked, "$picked")
        assertTrue("pull.pull_up" in picked, "$picked")
        assertTrue("finger.max_hang" !in picked && "warmup.finger_ramp" !in picked && "power.limit_bouldering" !in picked, "$picked")
    }

    @Test
    fun plannedRoutineFollowsTheInjuryRulesWhileClimbingIsPaused() {
        val injury = Injury("i", InjuryRegion.FINGER, InjurySide.LEFT, severity = 3, climbingPaused = true, startedOn = "2026-10-01")
        val mine = Routine("r1", "Mine", items = listOf(RoutineItem("finger.max_hang"), RoutineItem("pull.pull_up"),
            RoutineItem("core.dead_bug"), RoutineItem("legs.air_squat")))
        val s = SessionSuggester.suggest(input(profile = profile.copy(weekPlan = mapOf(1 to "r1")), injuries = listOf(injury),
            routines = listOf(mine)))
        assertEquals(SuggestionFocus.PLANNED, s.focus)
        assertTrue("finger.max_hang" !in slugs(s), "${slugs(s)}")
        assertTrue(SuggestionReason.PLAN_FILTERED_FOR_INJURY in s.reasons)
    }

    @Test
    fun plannedFingerWorkIsDroppedWhenFingersAreTired() {
        val mine = Routine("r1", "Mine", items = listOf(RoutineItem("finger.max_hang"), RoutineItem("pull.pull_up"),
            RoutineItem("core.dead_bug"), RoutineItem("legs.air_squat")))
        val s = SessionSuggester.suggest(input(profile = profile.copy(weekPlan = mapOf(1 to "r1")), routines = listOf(mine),
            checkin = Checkin(monday.toString(), 0, fingers = 1)))
        assertEquals(SuggestionFocus.PLANNED, s.focus)
        assertTrue("finger.max_hang" !in slugs(s), "${slugs(s)}")
        assertTrue(SuggestionReason.FINGERS_TIRED in s.reasons)
    }

    @Test
    fun injurySessionLeavesOutFingerWorkWhenFingersAreTired() {
        val injury = Injury("i", InjuryRegion.FINGER, InjurySide.LEFT, severity = 3, climbingPaused = true, startedOn = "2026-10-01")
        val s = SessionSuggester.suggest(input(injuries = listOf(injury), checkin = Checkin(monday.toString(), 0, fingers = 1)))
        assertEquals(SuggestionFocus.INJURY_SAFE, s.focus)
        assertTrue(s.routine.items.none { !it.warmup && catalog[it.slug]!!.category == ExerciseCategoryV2.FINGER }, "${slugs(s)}")
        assertTrue(SuggestionReason.FINGERS_TIRED in s.reasons)
    }

    @Test
    fun afterABreakTheHangboardIsNotMissing() {
        // The hard hangs stay out for the first weeks; the card said there was no hangboard at hand.
        for ((why, reason) in listOf(ReturnReason.BREAK_LONG to SuggestionReason.RETURN_AFTER_BREAK,
            ReturnReason.FINGER_INJURY_HEALED to SuggestionReason.RETURN_FINGER)) for (wish in listOf(null, SuggestionFocus.FINGER_STRENGTH)) {
            val back = ReturnState(daysOff = 30, week = 1, setsFactor = 0.5, noMaxFinger = true,
                fingerOnly = why == ReturnReason.FINGER_INJURY_HEALED, reason = why)
            val s = SessionSuggester.suggest(input().copy(returnState = back, wish = wish))
            assertEquals(SuggestionFocus.PULL_PUSH, s.focus, "$why, $wish")
            assertTrue(SuggestionReason.NO_FINGER_EQUIPMENT !in s.reasons && reason in s.reasons, "$why, $wish: ${s.reasons}")
        }
    }

    @Test
    fun withoutFingerEquipmentTheReasonSaysSo() {
        val noBoard = profile.copy(equipment = home - EquipmentV2.HANGBOARD - EquipmentV2.PICKUP_BLOCK)
        val s = SessionSuggester.suggest(input(profile = noBoard))
        assertEquals(SuggestionFocus.PULL_PUSH, s.focus)
        assertTrue(SuggestionReason.NO_FINGER_EQUIPMENT in s.reasons && SuggestionReason.FINGERS_RESTED !in s.reasons, "${s.reasons}")
    }

    @Test
    fun fingerFocusAfterTwoFingerFreeDays() {
        val s = SessionSuggester.suggest(input())
        assertEquals(SuggestionFocus.FINGER_STRENGTH, s.focus)
        assertTrue(slugs(s).any { catalog[it]!!.category == ExerciseCategoryV2.FINGER })
        assertTrue(s.routine.items.first().warmup)
    }

    @Test
    fun warmupIsALighterVersionOfWhatFollows() {
        // Owner 2026-10-09: the hangboard ramp only before hangboard work; before block lifts the
        // block itself ramps up (added when the training starts), not a hangboard.
        val onlyHangboard = home - EquipmentV2.PICKUP_BLOCK
        val hang = SessionSuggester.suggest(input(profile = profile.copy(equipment = onlyHangboard)))
        assertEquals(SuggestionFocus.FINGER_STRENGTH, hang.focus)
        assertEquals("warmup.finger_ramp", slugs(hang).first())
        val onlyBlock = home - EquipmentV2.HANGBOARD
        val block = SessionSuggester.suggest(input(profile = profile.copy(equipment = onlyBlock)))
        assertTrue(slugs(block).any { EquipmentV2.PICKUP_BLOCK in catalog[it]!!.equipment }, "${slugs(block)}")
        assertTrue("warmup.finger_ramp" !in slugs(block))
        assertTrue(block.routine.items.first().warmup)
    }

    @Test
    fun noFingerFocusTheDayAfterABoardSession() {
        val yesterday = monday.minus(DatePeriod(days = 1))
        val s = SessionSuggester.suggest(input(activities = mapOf(yesterday to DayActivity(yesterday.toString(), climbingMinutes = 60))))
        assertTrue(s.focus == SuggestionFocus.PULL_PUSH || s.focus == SuggestionFocus.LEGS_CORE, "${s.focus}")
        assertTrue(SuggestionReason.FINGERS_LOADED_RECENTLY in s.reasons)
        assertTrue(slugs(s).none { LoadDomain.FINGER in catalog[it]!!.domains })
    }

    @Test
    fun favouritesArePreferred() {
        repeat(6) { variant ->
            val s = SessionSuggester.suggest(input(favorites = setOf("core.dead_bug"), variant = variant))
            assertTrue("core.dead_bug" in slugs(s), "variant $variant: ${slugs(s)}")
            assertTrue("core.hollow_hold" !in slugs(s))
        }
    }

    @Test
    fun favouritesFollowTheRoutineOrVarietyAnswer() {
        // Owner 2026-10-16: favourites belong in the suggestions — how often depends on routine vs variety.
        val yesterday = monday.minus(DatePeriod(days = 1))
        fun picks(variety: Int?) = (0 until 12).map { variant ->
            SessionSuggester.suggest(input(favorites = setOf("core.dead_bug"), variant = variant).copy(
                coach = profile.coach.copy(variety = variety), lastTrained = mapOf("core.dead_bug" to yesterday)))
        }.map { "core.dead_bug" in slugs(it) }
        assertTrue(picks(0).all { it }, "routine: always")
        assertTrue(picks(null).all { it }, "no answer: still preferred")
        val varied = picks(100)
        assertTrue(varied.any { it } && !varied.all { it }, "variety: regularly, not always – $varied")
    }

    // ── The duration of today's suggestion (owner 2026-10-16) ──

    @Test
    fun aChosenDurationShortensOrFillsTheSession() {
        val usual = SessionSuggester.suggest(input(profile = profile.copy(sessionMinutes = 30)))
        val short = SessionSuggester.suggest(input(profile = profile.copy(sessionMinutes = 30)).copy(minutesToday = 20))
        val long = SessionSuggester.suggest(input(profile = profile.copy(sessionMinutes = 30)).copy(minutesToday = 75))
        assertEquals(SuggestionFocus.FINGER_STRENGTH, long.focus)
        assertTrue(short.estimatedMinutes <= 24, "short was ${short.estimatedMinutes}")
        assertTrue(long.estimatedMinutes > usual.estimatedMinutes + 15, "long ${long.estimatedMinutes} vs ${usual.estimatedMinutes}")
        assertTrue(SuggestionReason.NO_TIME_TODAY in short.reasons, "${short.reasons}")
        assertTrue(SuggestionReason.MORE_TIME_TODAY in long.reasons && SuggestionReason.EXTENDED_TO_TIME in long.reasons, "${long.reasons}")
        assertTrue(Evidence.TimeToday(75, 30) in long.basedOn, "${long.basedOn}")
        // More time is never more finger load: one finger block at its dose.
        val finger = { s: SessionSuggestion -> s.routine.items.filter { !it.warmup && catalog[it.slug]?.category == ExerciseCategoryV2.FINGER } }
        assertEquals(finger(usual).map { it.slug }, finger(long).map { it.slug })
        assertTrue(finger(long).all { it.sets <= (catalog[it.slug]!!.defaults.sets ?: 5) }, "${finger(long)}")
        // A chosen kind stays that kind when it grows.
        val pull = SessionSuggester.suggest(input().copy(wish = SuggestionFocus.PULL_PUSH, minutesToday = 90))
        assertTrue(pull.routine.items.none { catalog[it.slug]?.category in setOf(ExerciseCategoryV2.LEGS, ExerciseCategoryV2.FINGER) }, "${slugs(pull)}")
        // A cool-down stays at the end.
        val main = pull.routine.items.filter { !it.warmup }.map { catalog[it.slug]!!.category }
        assertTrue(main.dropWhile { it != ExerciseCategoryV2.MOBILITY }.all { it == ExerciseCategoryV2.MOBILITY }, "$main")
        assertTrue(long.timeAdjustable)
    }

    @Test
    fun restDaysStayShortAndDeloadWeeksKeepFewerSets() {
        val sick = SessionSuggester.suggest(input(checkin = Checkin(monday.toString(), 0, sick = true)).copy(minutesToday = 90))
        assertEquals(SuggestionFocus.REST, sick.focus)
        assertTrue(!sick.timeAdjustable && sick.estimatedMinutes <= 15, "${sick.estimatedMinutes}")
        val deload = SessionSuggester.suggest(input(profile = profile.copy(sessionMinutes = 30))
            .copy(block = BlockState(BlockPhase.DELOAD, 1, 1, null), minutesToday = 90))
        assertEquals(SuggestionReason.KEPT_SHORT_THIS_WEEK, deload.reasons.first(), "${deload.reasons}")
        // Same exercises as a build week with that time, fewer sets.
        val build = SessionSuggester.suggest(input(profile = profile.copy(sessionMinutes = 30))
            .copy(block = BlockState(BlockPhase.BUILD, 1, 1, null), minutesToday = 90))
        assertEquals(slugs(build), slugs(deload))
        assertTrue(deload.estimatedMinutes < build.estimatedMinutes - 10, "${deload.estimatedMinutes} vs ${build.estimatedMinutes}")
        // Tired but the athlete chose the time: the time stands, the reason stays visible.
        val tired = SessionSuggester.suggest(input(checkin = Checkin(monday.toString(), 0, sleep = 2, energy = 3)))
        val tiredChosen = SessionSuggester.suggest(input(checkin = Checkin(monday.toString(), 0, sleep = 2, energy = 3)).copy(minutesToday = 60))
        assertTrue(tiredChosen.estimatedMinutes > tired.estimatedMinutes, "${tiredChosen.estimatedMinutes} vs ${tired.estimatedMinutes}")
        assertTrue(SuggestionReason.LOW_ENERGY in tiredChosen.reasons)
    }

    @Test
    fun moreTimeThanFittingExercisesSaysWhyFirst() {
        // Device render 2026-10-16: no equipment, 90 minutes chosen, 53 came – without a word why.
        val bare = profile.copy(equipment = setOf(EquipmentV2.NONE, EquipmentV2.MAT), sessionMinutes = 45)
        val s = SessionSuggester.suggest(input(profile = bare).copy(minutesToday = 120))
        assertTrue(s.totalMinutes < 100, "${s.totalMinutes}")
        assertEquals(SuggestionReason.LESS_THAN_CHOSEN, s.reasons.first(), "${s.reasons}")
        // Filling the preferred duration by itself needs no reason.
        val usual = SessionSuggester.suggest(input())
        assertTrue(SuggestionReason.EXTENDED_TO_TIME !in usual.reasons && SuggestionReason.LESS_THAN_CHOSEN !in usual.reasons, "${usual.reasons}")
    }

    @Test
    fun moreTimeAddsSetsNotEndlessExercises() {
        // Render review 2026-10-16: 90 minutes listed 14 exercises ("+ 9 more").
        val many = ExerciseCatalog(1, catalog.all + (1..12).flatMap { i -> listOf(
            ex("push.extra_$i", ExerciseCategoryV2.PUSH, ExerciseKind.REPS, LoadMode.BODYWEIGHT),
            ex("antagonist.extra_$i", ExerciseCategoryV2.ANTAGONIST, ExerciseKind.REPS, LoadMode.BODYWEIGHT),
            ex("core.extra_$i", ExerciseCategoryV2.CORE, ExerciseKind.REPS, LoadMode.BODYWEIGHT),
            ex("mobility.extra_$i", ExerciseCategoryV2.MOBILITY, ExerciseKind.TIME, LoadMode.NONE),
        ) })
        val s = SessionSuggester.suggest(input().copy(catalog = many, wish = SuggestionFocus.PULL_PUSH, minutesToday = 120))
        val main = s.routine.items.filter { !it.warmup }
        assertTrue(main.size <= SessionSuggester.MAX_GROWN_EXERCISES, "${main.size}: ${main.map { it.slug }}")
        // The rest of the time goes into sets.
        assertTrue(main.any { it.sets >= 4 }, "${main.map { it.sets }}")
    }

    // ── Swapping one exercise on the card (UX review 2026-10-16) ──

    @Test
    fun alternativesAreTheSameKindThroughTheSameFilters() {
        val s = SessionSuggester.suggest(input())
        val core = s.routine.items.first { catalog[it.slug]?.category == ExerciseCategoryV2.CORE }
        val alternatives = SessionSuggester.alternatives(input(), s, core.slug)
        assertTrue(alternatives.isNotEmpty())
        assertTrue(alternatives.all { it.def.category == ExerciseCategoryV2.CORE && it.def.slug != core.slug }, "$alternatives")
        assertTrue(alternatives.none { a -> s.routine.items.any { it.slug == a.def.slug } })
        // Pull work at a place without a bar or rings: only what the place has.
        val bare = profile.copy(equipment = setOf(EquipmentV2.NONE, EquipmentV2.MAT, EquipmentV2.DUMBBELL))
        val pull = SessionSuggester.suggest(input(profile = bare).copy(wish = SuggestionFocus.PULL_PUSH))
        val row = pull.routine.items.firstOrNull { catalog[it.slug]?.category == ExerciseCategoryV2.PUSH }
        if (row != null) assertTrue(SessionSuggester.alternatives(input(profile = bare), pull, row.slug)
            .all { a -> a.def.equipment.all { EquipmentV2.satisfied(it, bare.equipment) } })
        // A finger-free slot never gets finger work, and an excluded exercise is never offered.
        val noHang = SessionSuggester.alternatives(input().copy(excluded = setOf("core.dead_bug")), s, core.slug)
        assertTrue(noHang.none { it.def.slug == "core.dead_bug" || LoadDomain.FINGER in it.def.domains })
    }

    @Test
    fun alternativesOfferWhatWasTurnedDownLast() {
        // Comparison review #11: the alternatives use the same knowledge as the card.
        val many = ExerciseCatalog(1, catalog.all + (1..4).map { i -> ex("core.extra_$i", ExerciseCategoryV2.CORE, ExerciseKind.REPS, LoadMode.BODYWEIGHT) })
        val base = input().copy(catalog = many)
        val s = SessionSuggester.suggest(base)
        val core = s.routine.items.first { many[it.slug]?.category == ExerciseCategoryV2.CORE }
        val all = SessionSuggester.alternatives(base, s, core.slug, count = 20)
        assertTrue(all.size >= 2, "$all")
        val first = all.first().def.slug
        val rested = SessionSuggester.alternatives(base.copy(resting = setOf(first)), s, core.slug, count = 20)
        assertEquals(first, rested.last().def.slug)
        assertEquals(all.size, rested.size)
    }

    @Test
    fun theGradeAndTheYearsSetTheLevelBeforeAnyPerformanceValue() {
        // Device test 2026-10-17: a 7a boulderer with 3–5 years got assisted hangs before entering any value.
        val fingers = ExerciseCatalog(1, listOf(
            ex("warmup.arm_circles", ExerciseCategoryV2.WARMUP, ExerciseKind.REPS, LoadMode.BODYWEIGHT, tags = listOf("warmup")),
            ex("finger.assisted_hang", ExerciseCategoryV2.FINGER, ExerciseKind.HANG, LoadMode.BODYWEIGHT_PLUS, listOf(EquipmentV2.HANGBOARD),
                listOf(LoadDomain.FINGER), listOf("strength", "beginner_friendly"), difficulty = 1, contraindications = fingerContra),
            ex("finger.max_hang", ExerciseCategoryV2.FINGER, ExerciseKind.HANG, LoadMode.BODYWEIGHT_PLUS, listOf(EquipmentV2.HANGBOARD),
                listOf(LoadDomain.FINGER), listOf("strength"), difficulty = 3, contraindications = fingerContra,
                defaults = Prescription(sets = 5, durationS = 10, restS = 180, edgeMm = 20)),
            ex("pull.pull_up", ExerciseCategoryV2.PULL, ExerciseKind.REPS, LoadMode.BODYWEIGHT, listOf(EquipmentV2.PULL_UP_BAR), difficulty = 2),
        ))
        fun finger(grade: String?, years: ExperienceBand?) = SessionSuggester.suggest(input(profile = profile.copy(
            coach = profile.coach.copy(currentGrade = grade, experience = years))).copy(catalog = fingers))
            .routine.items.filter { fingers[it.slug]?.category == ExerciseCategoryV2.FINGER }.map { it.slug }
        assertEquals(listOf("finger.assisted_hang"), finger(null, null), "no grade: careful")
        assertEquals(listOf("finger.max_hang"), finger("7a", ExperienceBand.Y3_5), "7a, 3–5 years")
        assertEquals(listOf("finger.assisted_hang"), finger("7a", ExperienceBand.UNDER_1), "7a in the first year: capped")
        assertEquals(listOf("finger.assisted_hang"), finger("6a", ExperienceBand.OVER_5), "6a: level 2")
        assertEquals(3, SessionSuggester.climbingLevel(CoachProfile(currentGrade = "7a", experience = null)))
        // No saved grade: a graded logbook stands in (7a = 22); a saved grade still wins over it.
        assertEquals(3, SessionSuggester.climbingLevel(CoachProfile(experience = ExperienceBand.Y3_5), logbookDifficulty = 22.0))
        assertEquals(2, SessionSuggester.climbingLevel(CoachProfile(currentGrade = "6b", experience = ExperienceBand.Y3_5), logbookDifficulty = 22.0))
        assertEquals(null, SessionSuggester.climbingLevel(CoachProfile(experience = ExperienceBand.Y3_5)))
    }

    @Test
    fun alternativesOfferEasierAndSimilarBeforeHarder() {
        // Device review 2026-10-16: only harder push-ups were offered instead of a diamond push-up.
        val levels = ExerciseCatalog(1, listOf(
            ex("push.diamond", ExerciseCategoryV2.PUSH, ExerciseKind.REPS, LoadMode.BODYWEIGHT, difficulty = 2),
            ex("push.archer", ExerciseCategoryV2.PUSH, ExerciseKind.REPS, LoadMode.BODYWEIGHT, difficulty = 3, tags = listOf("strength")),
            ex("push.pike", ExerciseCategoryV2.PUSH, ExerciseKind.REPS, LoadMode.BODYWEIGHT, difficulty = 3, tags = listOf("strength")),
            ex("push.wide", ExerciseCategoryV2.PUSH, ExerciseKind.REPS, LoadMode.BODYWEIGHT, difficulty = 2),
            ex("push.knee", ExerciseCategoryV2.PUSH, ExerciseKind.REPS, LoadMode.BODYWEIGHT, difficulty = 1),
        ))
        val items = listOf(RoutineItem("push.diamond"))
        val alts = SessionSuggester.alternatives(input().copy(catalog = levels), items, SuggestionFocus.PULL_PUSH, "push.diamond")
        assertEquals(listOf("push.knee", "push.wide"), alts.take(2).map { it.def.slug }, "${alts.map { it.def.slug }}")
        assertTrue(alts[0].easier && !alts[1].easier && !alts[1].harder && alts.drop(2).all { it.harder }, "$alts")
    }

    @Test
    fun alternativesRespectInjuries() {
        val shoulder = Injury("i", InjuryRegion.SHOULDER, severity = 4, climbingPaused = false, startedOn = monday.toString())
        val s = SessionSuggester.suggest(input(injuries = listOf(shoulder)).copy(wish = SuggestionFocus.PULL_PUSH))
        s.routine.items.filter { !it.warmup }.forEach { item ->
            SessionSuggester.alternatives(input(injuries = listOf(shoulder)), s, item.slug).forEach { a ->
                assertTrue(InjuryAdvisor.assess(a.def, listOf(shoulder)).verdict != InjuryVerdict.AVOID, "${a.def.slug} for ${item.slug}")
            }
        }
    }

    @Test
    fun swapsReplaceKeepSetsAndNeverDouble() {
        val s = SessionSuggester.suggest(input())
        val core = s.routine.items.first { catalog[it.slug]?.category == ExerciseCategoryV2.CORE }
        val other = listOf("core.dead_bug", "core.hollow_hold").first { it != core.slug }
        val swapped = SessionSuggester.withSwaps(s, mapOf(core.slug to other), catalog)
        val index = s.routine.items.indexOf(core)
        assertEquals(other, swapped.routine.items[index].slug)
        assertEquals(core.sets, swapped.routine.items[index].sets)
        // "" leaves it out today.
        val dropped = SessionSuggester.withSwaps(s, mapOf(core.slug to ""), catalog)
        assertEquals(s.routine.items.size - 1, dropped.routine.items.size)
        assertTrue(dropped.estimatedMinutes <= s.estimatedMinutes)
        // A pick already in the session leaves the item out instead of doubling it.
        val present = s.routine.items.first { it.slug != core.slug }.slug
        val doubled = SessionSuggester.withSwaps(s, mapOf(core.slug to present), catalog)
        assertEquals(1, doubled.routine.items.count { it.slug == present })
    }

    @Test
    fun aChosenDurationGoesToTheBoardOrTheOwnWorkout() {
        val gym = profile.copy(equipment = home + EquipmentV2.BOARD + EquipmentV2.WALL)
        val board = SessionSuggester.suggest(input(profile = gym).copy(wish = SuggestionFocus.BOARD_DAY, minutesToday = 90))
        assertEquals(SuggestionFocus.BOARD_DAY, board.focus)
        assertTrue(board.totalMinutes in 85..95, "board ${board.boardPlan} + ${board.estimatedMinutes}")
        val shortBoard = SessionSuggester.suggest(input(profile = gym).copy(wish = SuggestionFocus.BOARD_DAY, minutesToday = 30))
        assertTrue(shortBoard.boardPlan!!.minutes < board.boardPlan!!.minutes)
        // An own planned workout keeps its exercises as written; more time adds exercises after them.
        val mine = Routine("r1", "Mine", items = listOf(RoutineItem("pull.pull_up", sets = 3), RoutineItem("push.push_up", sets = 3)))
        val planned = profile.copy(weekPlan = mapOf(1 to "r1"))
        val asWritten = SessionSuggester.suggest(input(profile = planned, routines = listOf(mine)))
        assertEquals(listOf("pull.pull_up" to 3, "push.push_up" to 3), asWritten.routine.items.map { it.slug to it.sets })
        val longer = SessionSuggester.suggest(input(profile = planned, routines = listOf(mine)).copy(minutesToday = 45))
        assertEquals(asWritten.routine.items, longer.routine.items.take(2))
        assertTrue(longer.routine.items.size > 2 && SuggestionReason.EXTENDED_TO_TIME in longer.reasons, "${slugs(longer)}")
    }

    @Test
    fun anotherVariantChangesThePicks() {
        val distinct = (0 until 10).map { slugs(SessionSuggester.suggest(input(variant = it))) }.toSet()
        assertTrue(distinct.size > 1)
    }

    @Test
    fun timeBudgetIsRespected() {
        val yesterday = monday.minus(DatePeriod(days = 1))
        val board = mapOf(yesterday to DayActivity(yesterday.toString(), climbingMinutes = 60))
        val short = SessionSuggester.suggest(input(profile = profile.copy(sessionMinutes = 20), activities = board))
        val long = SessionSuggester.suggest(input(profile = profile.copy(sessionMinutes = 90), activities = board))
        assertTrue(short.estimatedMinutes <= 20, "was ${short.estimatedMinutes}")
        assertTrue(short.routine.items.sumOf { it.sets } < long.routine.items.sumOf { it.sets })
        assertTrue(SuggestionReason.SHORTENED_TO_TIME in short.reasons)
    }

    @Test
    fun equipmentIsRespected() {
        val owned = setOf(EquipmentV2.NONE, EquipmentV2.MAT, EquipmentV2.PULL_UP_BAR)
        val s = SessionSuggester.suggest(input(profile = profile.copy(equipment = owned)))
        assertTrue(s.routine.items.isNotEmpty())
        // No hangboard or block: no finger session is suggested.
        assertEquals(SuggestionFocus.PULL_PUSH, s.focus)
        s.routine.items.forEach { item ->
            assertTrue(catalog[item.slug]!!.equipment.all { EquipmentV2.satisfied(it, owned) }, item.slug)
        }
    }

    @Test
    fun lowEnergyShortensTheSession() {
        val tired = SessionSuggester.suggest(input(checkin = Checkin(monday.toString(), 0, sleep = 2, energy = 3)))
        assertTrue(SuggestionReason.LOW_ENERGY in tired.reasons)
        assertTrue(tired.estimatedMinutes <= 36, "was ${tired.estimatedMinutes}")
    }

    // ── FEAT-071: load model, coach profile, blocks, learning ───────

    private val yesterday get() = monday.minus(DatePeriod(days = 1))
    private val big = profile.copy(sessionMinutes = 120)

    private fun climbed(day: LocalDate, intensity: ClimbIntensity?) =
        mapOf(day to DayActivity(day.toString(), climbingMinutes = 60, climbingEfforts = 30, climbIntensity = intensity))

    private fun mainSets(s: SessionSuggestion) = s.routine.items.filter { !it.warmup }.sumOf { it.sets }

    @Test
    fun aBoardDayWhileTheFingersRecoverIsALightSessionPlannedOrChosen() {
        // Audit W6: the planned board day ran silently as a pyramid, a chosen one was refused.
        val gym = profile.copy(equipment = home + EquipmentV2.BOARD + EquipmentV2.WALL)
        val afterLimit = climbed(yesterday, ClimbIntensity.LIMIT)
        val planned = SessionSuggester.suggest(input(profile = gym.copy(weekPlan = mapOf(1 to PLAN_BOARD)), activities = afterLimit))
        assertEquals(SuggestionFocus.BOARD_DAY, planned.focus)
        assertEquals(GeneratorType.VOLUME, planned.boardPlan?.type)
        assertTrue(SuggestionReason.BOARD_LIGHT in planned.reasons && SuggestionReason.RECOVERY_AFTER_LIMIT in planned.reasons, "${planned.reasons}")
        val chosen = SessionSuggester.suggest(input(profile = gym, activities = afterLimit).copy(wish = SuggestionFocus.BOARD_DAY))
        assertEquals(SuggestionFocus.BOARD_DAY, chosen.focus)
        assertEquals(GeneratorType.VOLUME, chosen.boardPlan?.type)
        assertEquals(SuggestionReason.BOARD_LIGHT, chosen.reasons.first(), "${chosen.reasons}")
        // Fresh: the planned board day is the real thing again.
        val fresh = SessionSuggester.suggest(input(profile = gym.copy(weekPlan = mapOf(1 to PLAN_BOARD))))
        assertTrue(fresh.boardPlan?.type != GeneratorType.VOLUME && SuggestionReason.BOARD_LIGHT !in fresh.reasons, "${fresh.boardPlan}")
        // A volume day yesterday blocks finger work today too (36 h), like the week-plan proposal.
        val afterVolume = SessionSuggester.suggest(input(activities = climbed(yesterday, ClimbIntensity.VOLUME)))
        assertTrue(afterVolume.focus != SuggestionFocus.FINGER_STRENGTH && SuggestionReason.RECOVERY_AFTER_VOLUME in afterVolume.reasons,
            "${afterVolume.focus} ${afterVolume.reasons}")
    }

    @Test
    fun easierAndHarderWorkOnTheOwnPlanAndTheBoardDayToo() {
        // Audit W8: the level only changed generated sessions, while the reason claimed it everywhere.
        val gym = profile.copy(equipment = home + EquipmentV2.BOARD + EquipmentV2.WALL, weekPlan = mapOf(1 to PLAN_BOARD))
        assertEquals(GeneratorType.VOLUME, SessionSuggester.suggest(input(profile = gym).copy(levelShift = -1)).boardPlan?.type)
        val planned = SessionSuggester.suggest(input()).let { base ->
            val own = Routine("own", "Own", items = base.routine.items.filter { !it.warmup }.take(3).map { it.copy(sets = 3) })
            val withPlan = profile.copy(weekPlan = mapOf(1 to "own"))
            Triple(SessionSuggester.suggest(input(profile = withPlan).copy(routines = listOf(own))),
                SessionSuggester.suggest(input(profile = withPlan).copy(routines = listOf(own), levelShift = -1)),
                SessionSuggester.suggest(input(profile = withPlan).copy(routines = listOf(own), levelShift = 1)))
        }
        val (normal, easier, harder) = planned
        assertEquals(SuggestionFocus.PLANNED, normal.focus, "${normal.reasons}")
        assertTrue(mainSets(easier) < mainSets(normal), "${mainSets(easier)} vs ${mainSets(normal)}")
        assertTrue(mainSets(harder) > mainSets(normal), "${mainSets(harder)} vs ${mainSets(normal)}")
    }

    @Test
    fun noFingerFocusTheDayBeforeABoardDayButAChosenOneStillRuns() {
        // Audit P1-5: max hangs the day before the planned board day.
        val fresh = SessionSuggester.suggest(input())
        val beforeBoard = SessionSuggester.suggest(input(profile = profile.copy(weekPlan = mapOf(2 to PLAN_BOARD))))
        if (fresh.focus == SuggestionFocus.FINGER_STRENGTH) {
            assertTrue(beforeBoard.focus != SuggestionFocus.FINGER_STRENGTH, "${beforeBoard.focus}")
            assertTrue(SuggestionReason.HARD_DAY_TOMORROW in beforeBoard.reasons, "${beforeBoard.reasons}")
        }
        val chosen = SessionSuggester.suggest(input(profile = profile.copy(weekPlan = mapOf(2 to PLAN_BOARD))).copy(wish = SuggestionFocus.FINGER_STRENGTH))
        assertEquals(SuggestionFocus.FINGER_STRENGTH, chosen.focus)
        assertTrue(SuggestionReason.HARD_DAY_TOMORROW in chosen.reasons, "${chosen.reasons}")
    }

    @Test
    fun limitSessionYesterdayBlocksMaxFingerWork() {
        val s = SessionSuggester.suggest(input(activities = climbed(yesterday, ClimbIntensity.LIMIT)))
        assertTrue(s.focus == SuggestionFocus.PULL_PUSH || s.focus == SuggestionFocus.LEGS_CORE, "${s.focus}")
        assertTrue(SuggestionReason.RECOVERY_AFTER_LIMIT in s.reasons, "${s.reasons}")
        assertTrue(s.basedOn.any { it is Evidence.Climbing && it.daysAgo == 1 && it.intensity == ClimbIntensity.LIMIT }, "${s.basedOn}")
    }

    @Test
    fun lightClimbingYesterdayKeepsTheFingerDay() {
        val s = SessionSuggester.suggest(input(activities = climbed(yesterday, ClimbIntensity.LIGHT)))
        assertEquals(SuggestionFocus.FINGER_STRENGTH, s.focus, "${s.reasons}")
    }

    @Test
    fun volumeClimbingFollowsTheRecoveryHours() {
        val blocked = ClimbingLoad.recoveryHours(ClimbIntensity.VOLUME, null) > 24
        val s = SessionSuggester.suggest(input(activities = climbed(yesterday, ClimbIntensity.VOLUME)))
        assertEquals(blocked, s.focus != SuggestionFocus.FINGER_STRENGTH, "${s.focus} ${s.reasons}")
        if (blocked) assertTrue(SuggestionReason.RECOVERY_AFTER_VOLUME in s.reasons)
    }

    @Test
    fun mastersGetAnExtraDayAfterFingerSets() {
        val twoDaysAgo = monday.minus(DatePeriod(days = 2))
        val hang = ExerciseSet("x", "w", "finger.max_hang", 0, 0, durationS = 10.0, completedAt = 1)
        val young = SessionSuggester.suggest(input().copy(recentSets = listOf(twoDaysAgo to hang)))
        val masters = SessionSuggester.suggest(input(profile = profile.copy(coach = CoachProfile(ageBand = AgeBand.Y55_PLUS)))
            .copy(recentSets = listOf(twoDaysAgo to hang)))
        assertEquals(SuggestionFocus.FINGER_STRENGTH, young.focus)
        assertTrue(masters.focus != SuggestionFocus.FINGER_STRENGTH, "${masters.focus}")
        assertTrue(SuggestionReason.GUARDRAIL_MASTERS in masters.reasons, "${masters.reasons}")
    }

    @Test
    fun mastersRecoveryFromClimbingFollowsTheLoadModel() {
        val twoDaysAgo = monday.minus(DatePeriod(days = 2))
        val youngBlocked = ClimbingLoad.recoveryHours(ClimbIntensity.LIMIT, null) > 48
        val oldBlocked = ClimbingLoad.recoveryHours(ClimbIntensity.LIMIT, AgeBand.Y55_PLUS) > 48
        val young = SessionSuggester.suggest(input(activities = climbed(twoDaysAgo, ClimbIntensity.LIMIT)))
        val old = SessionSuggester.suggest(input(profile = profile.copy(coach = CoachProfile(ageBand = AgeBand.Y55_PLUS)),
            activities = climbed(twoDaysAgo, ClimbIntensity.LIMIT)))
        assertEquals(youngBlocked, young.focus != SuggestionFocus.FINGER_STRENGTH)
        assertEquals(oldBlocked, old.focus != SuggestionFocus.FINGER_STRENGTH)
        if (oldBlocked && !youngBlocked) assertTrue(SuggestionReason.GUARDRAIL_MASTERS in old.reasons)
    }

    @Test
    fun risingFingerLoadMeansNoMaxFingerWork() {
        val status = LoadStatus(mapOf(LoadStructure.FINGER to StructureLoad(30.0, 15.0, 2.0, LoadTrend.SPIKE)), emptyMap())
        val s = SessionSuggester.suggest(input().copy(loadStatus = status))
        assertTrue(s.focus != SuggestionFocus.FINGER_STRENGTH)
        assertTrue(SuggestionReason.FINGER_LOAD_RISING in s.reasons)
        assertTrue(s.basedOn.contains(Evidence.LoadTrendNote(LoadStructure.FINGER, LoadTrend.SPIKE)))
        assertTrue(slugs(s).none { LoadDomain.FINGER in catalog[it]!!.domains })
    }

    @Test
    fun youngClimbersGetNoMaxHangsOrOneArmWork() {
        val s = SessionSuggester.suggest(input(profile = profile.copy(coach = CoachProfile(ageBand = AgeBand.UNDER_16))))
        assertTrue("finger.max_hang" !in slugs(s) && "finger.one_arm_pickup" !in slugs(s), "${slugs(s)}")
        assertEquals(SuggestionReason.GUARDRAIL_YOUTH, s.reasons.first(), "${s.reasons}")
        assertTrue(s.basedOn.contains(Evidence.Guardrail(GuardrailKind.YOUTH)))
    }

    @Test
    fun secondYearClimbersAreGuardedUntilAValueExists() {
        val coach = CoachProfile(experience = ExperienceBand.Y1_2)
        val guarded = SessionSuggester.suggest(input(profile = profile.copy(coach = coach)))
        assertTrue(SuggestionReason.GUARDRAIL_NOVICE in guarded.reasons)
        assertTrue("finger.max_hang" !in slugs(guarded))
        val known = SessionSuggester.suggest(input(profile = profile.copy(coach = coach)).copy(benchmarkSlugs = setOf("finger.max_hang")))
        assertTrue(SuggestionReason.GUARDRAIL_NOVICE !in known.reasons)
        assertEquals(SuggestionFocus.FINGER_STRENGTH, known.focus)
    }

    @Test
    fun fingerPreferencePicksTheFamily() {
        fun finger(pref: FingerPreference) = SessionSuggester.suggest(input(profile = profile.copy(coach = CoachProfile(fingerPreference = pref))))
        assertTrue("finger.one_arm_pickup" in slugs(finger(FingerPreference.PICKUP)))
        assertTrue("finger.one_arm_pickup" in slugs(finger(FingerPreference.ONE_ARM)))
        assertTrue("finger.max_hang" in slugs(finger(FingerPreference.HANGBOARD)))
        val none = finger(FingerPreference.NONE)
        assertTrue(none.focus != SuggestionFocus.FINGER_STRENGTH)
        assertTrue(SuggestionReason.FINGER_PREFERENCE_NONE in none.reasons)
        assertTrue(none.routine.items.none { !it.warmup && catalog[it.slug]!!.category == ExerciseCategoryV2.FINGER })
    }

    @Test
    fun focusAreasAddTheirSlots() {
        val mobility = SessionSuggester.suggest(input(profile = big.copy(coach = CoachProfile(focus = setOf(FocusArea.MOBILITY)))))
        assertTrue(slugs(mobility).any { catalog[it]!!.category == ExerciseCategoryV2.MOBILITY }, "${slugs(mobility)}")
        assertTrue(SuggestionReason.FOCUS_AREAS in mobility.reasons)
        val prevention = SessionSuggester.suggest(input(profile = big.copy(coach = CoachProfile(focus = setOf(FocusArea.PREVENTION)))))
        assertTrue(slugs(prevention).count { catalog[it]!!.category == ExerciseCategoryV2.ANTAGONIST } >= 2, "${slugs(prevention)}")
    }

    @Test
    fun excludedExercisesAreNeverSuggested() {
        val excluded = setOf("core.dead_bug", "core.hollow_hold")
        repeat(5) { variant ->
            val s = SessionSuggester.suggest(input(profile = profile.copy(excludedExercises = excluded), variant = variant))
            assertTrue(slugs(s).none { it in excluded }, "${slugs(s)}")
        }
    }

    @Test
    fun learnedPreferencesShapeThePicks() {
        repeat(4) { variant ->
            val s = SessionSuggester.suggest(input(variant = variant).copy(affinity = mapOf("core.hollow_hold" to 3.0, "core.dead_bug" to -3.0)))
            assertTrue("core.hollow_hold" in slugs(s) && "core.dead_bug" !in slugs(s), "${slugs(s)}")
            assertTrue(SuggestionReason.PREFERENCES_LEARNED in s.reasons)
        }
    }

    @Test
    fun deloadAndTaperWeeksTrimVolumeNotExercises() {
        fun with(phase: BlockPhase) = SessionSuggester.suggest(input(profile = big).copy(block = BlockState(phase, 1, 1, null)))
        val build = with(BlockPhase.BUILD)
        val deload = with(BlockPhase.DELOAD)
        val taper = with(BlockPhase.TAPER)
        assertTrue(mainSets(deload) < mainSets(build), "${mainSets(deload)} vs ${mainSets(build)}")
        assertTrue(mainSets(taper) < mainSets(build))
        assertEquals(slugs(build), slugs(taper))
        assertTrue(SuggestionReason.BLOCK_DELOAD in deload.reasons && SuggestionReason.BLOCK_TAPER in taper.reasons)
    }

    @Test
    fun eventDayIsForArrivingFresh() {
        val s = SessionSuggester.suggest(input().copy(block = BlockState(BlockPhase.EVENT, 1, 1, 0)))
        assertEquals(SuggestionFocus.MOBILITY_RECOVERY, s.focus)
        assertEquals(SuggestionReason.BLOCK_EVENT, s.reasons.first())
        assertTrue(slugs(s).all { catalog[it]!!.category == ExerciseCategoryV2.MOBILITY })
    }

    @Test
    fun afterClimbingTodayOnlyAShortAddOn() {
        val s = SessionSuggester.suggest(input(profile = profile.copy(coach = CoachProfile(addOnAfterClimbing = true)),
            activities = climbed(monday, ClimbIntensity.HARD)).copy(climbingToday = true))
        assertTrue(s.addOn)
        assertEquals(SuggestionReason.CLIMBING_DAY_ADDON, s.reasons.first())
        assertTrue(s.estimatedMinutes <= 15, "was ${s.estimatedMinutes}")
        assertTrue(slugs(s).all { catalog[it]!!.category in setOf(ExerciseCategoryV2.ANTAGONIST, ExerciseCategoryV2.CORE) }, "${slugs(s)}")
        val declined = SessionSuggester.suggest(input(profile = profile.copy(coach = CoachProfile(addOnAfterClimbing = false)),
            activities = climbed(monday, ClimbIntensity.HARD)).copy(climbingToday = true))
        assertTrue(!declined.addOn)
    }

    @Test
    fun aUsualClimbingDayGetsTheBoardWarmUpAndAPlan() {
        val s = SessionSuggester.suggest(input().copy(climbingToday = true))
        assertEquals(SuggestionFocus.BOARD_DAY, s.focus)
        assertEquals(SuggestionReason.CLIMBING_DAY, s.reasons.first())
        assertEquals(com.cruxcoach.domain.playlist.GeneratorType.LIMIT, s.boardPlan?.type)
    }

    @Test
    fun boardPlanFollowsBlockAndFocus() {
        val boardDay = profile.copy(weekPlan = mapOf(1 to PLAN_BOARD))
        fun plan(p: AthleteProfile, phase: BlockPhase?) =
            SessionSuggester.suggest(input(profile = p).copy(block = phase?.let { BlockState(it, 1, 1, null) })).boardPlan
        assertEquals(com.cruxcoach.domain.playlist.GeneratorType.VOLUME, plan(boardDay, BlockPhase.DELOAD)?.type)
        assertEquals(com.cruxcoach.domain.playlist.GeneratorType.VOLUME, plan(boardDay, BlockPhase.INTRO)?.type)
        assertEquals(40, plan(boardDay, BlockPhase.TAPER)?.minutes)
        assertEquals(com.cruxcoach.domain.playlist.GeneratorType.LIMIT, plan(boardDay, BlockPhase.BUILD)?.type)
        val pe = boardDay.copy(coach = CoachProfile(focus = setOf(FocusArea.POWER_ENDURANCE)))
        assertEquals(com.cruxcoach.domain.playlist.GeneratorType.POWER_ENDURANCE, plan(pe, BlockPhase.BUILD)?.type)
    }

    @Test
    fun confidenceGrowsWithData() {
        assertEquals(Confidence.LOW, SessionSuggester.suggest(input()).confidence)
        val rich = input(profile = profile.copy(coach = CoachProfile(setupState = SetupState.DONE)))
            .copy(logbookSends = 40, benchmarkSlugs = setOf("finger.max_hang", "pull.pull_up"), historyWeeks = 8)
        assertEquals(Confidence.HIGH, SessionSuggester.suggest(rich).confidence)
    }

    @Test
    fun performanceValuesAppearInTheEvidence() {
        val value = Benchmark(id = "b", exerciseSlug = "finger.max_hang", loadKg = 10.0, durationS = 10.0, measuredAt = 1)
        val s = SessionSuggester.suggest(input(profile = profile.copy(coach = CoachProfile(fingerPreference = FingerPreference.HANGBOARD)))
            .copy(benchmarks = listOf(value), benchmarkSlugs = setOf("finger.max_hang")))
        assertTrue(s.basedOn.contains(Evidence.PerformanceValue(value)), "${s.basedOn}")
    }

    @Test
    fun noTimeTodayShortensTheBudget() {
        val s = SessionSuggester.suggest(input(profile = profile.copy(sessionMinutes = 60)).copy(budgetFactor = 0.5))
        assertTrue(SuggestionReason.NO_TIME_TODAY in s.reasons)
        assertTrue(s.estimatedMinutes <= 30, "was ${s.estimatedMinutes}")
    }

    @Test
    fun plannedRoutineFollowsTheBlock() {
        val mine = Routine("r1", "Mine", items = listOf(RoutineItem("pull.pull_up", sets = 5), RoutineItem("core.dead_bug", sets = 4)))
        val p = profile.copy(weekPlan = mapOf(1 to "r1"))
        val build = SessionSuggester.suggest(input(profile = p, routines = listOf(mine)))
        val deload = SessionSuggester.suggest(input(profile = p, routines = listOf(mine)).copy(block = BlockState(BlockPhase.DELOAD, 1, 1, null)))
        assertEquals(SuggestionFocus.PLANNED, deload.focus)
        assertTrue(mainSets(deload) < mainSets(build))
    }

    @Test
    fun withoutEquipmentSetUpOnlyExercisesWithoutGearAreSuggested() {
        // Render test 2026-10-10: a new athlete got a hangboard and dumbbell rows before saying what they own.
        val s = SessionSuggester.suggest(input(profile = AthleteProfile(sessionMinutes = 60)))
        val gear = s.routine.items.flatMap { catalog[it.slug]!!.equipment }.toSet() - EquipmentV2.NONE - EquipmentV2.MAT
        assertTrue(gear.isEmpty(), "${slugs(s)} need $gear")
        assertTrue(s.routine.items.isNotEmpty())
    }

    // ── Planned climbing days and single dates (owner 2026-10-19) ─────────────

    private val tuesday = LocalDate.parse("2026-10-06")
    private fun climb(i: ClimbIntensity, kind: ClimbingDayKind = ClimbingDayKind.GYM_BOULDER) = DayPlans.Climb(kind, i).entry

    @Test
    fun aPlannedClimbingDayIsTheTrainingWithTheWarmUpForIt() {
        val p = profile.copy(datePlan = mapOf(monday.toString() to climb(ClimbIntensity.LIMIT)))
        val s = SessionSuggester.suggest(input(profile = p))
        assertEquals(SuggestionFocus.BOARD_DAY, s.focus)
        assertEquals(SuggestionReason.PLANNED_CLIMB, s.reasons.first(), "${s.reasons}")
        assertEquals(climb(ClimbIntensity.LIMIT), s.plannedEntry)
        assertEquals(null, s.boardPlan, "a gym day has no board session")
        assertTrue(s.routine.items.any { it.warmup }, "${slugs(s)}")
        assertTrue(!s.timeAdjustable, "a chosen time changes nothing on the warm-up card")
        // Climbed already: only the short block after it.
        val done = SessionSuggester.suggest(input(profile = p, activities = mapOf(monday to DayActivity(monday.toString(), climbingMinutes = 90))))
        assertTrue(done.addOn, "${done.reasons}")
    }

    @Test
    fun aHardPlannedDayWhileTheFingersRecoverIsAdviceNotALock() {
        val yesterday = monday.minus(DatePeriod(days = 1))
        val p = profile.copy(datePlan = mapOf(monday.toString() to climb(ClimbIntensity.LIMIT)))
        val s = SessionSuggester.suggest(input(profile = p, activities = mapOf(yesterday to
            DayActivity(yesterday.toString(), climbingMinutes = 90, climbingEfforts = 30, climbIntensity = ClimbIntensity.LIMIT))))
        assertEquals(SuggestionFocus.BOARD_DAY, s.focus, "the climbing day stays")
        assertTrue(SuggestionReason.CLIMB_LIGHTER_ADVISED in s.reasons && SuggestionReason.RECOVERY_AFTER_LIMIT in s.reasons, "${s.reasons}")
    }

    @Test
    fun noTimeTodayMakesThePlannedTrainingARestDay() {
        val p = profile.copy(weekPlan = mapOf(1 to "builtin:" + BuiltinRoutines.FINGER_BASICS))
        assertEquals(SuggestionFocus.PLANNED, SessionSuggester.suggest(input(profile = p)).focus)
        val rest = SessionSuggester.suggest(input(profile = DayPlans.withDay(p, monday, PLAN_REST, monday)))
        assertEquals(SuggestionFocus.REST, rest.focus)
        assertEquals(SuggestionReason.WEEK_PLAN_REST, rest.reasons.first())
    }

    @Test
    fun theDayBeforeALimitDayKeepsFingersAndPullingFresh() {
        val limitTomorrow = profile.copy(datePlan = mapOf(tuesday.toString() to climb(ClimbIntensity.LIMIT)))
        val s = SessionSuggester.suggest(input(profile = limitTomorrow))
        assertTrue(s.focus != SuggestionFocus.FINGER_STRENGTH && s.focus != SuggestionFocus.PULL_PUSH, "${s.focus} ${s.reasons}")
        assertTrue(SuggestionReason.HARD_DAY_TOMORROW in s.reasons, "${s.reasons}")
        // Whatever the rotation picks: never pull and push before the limit day (both variants).
        val other = SessionSuggester.suggest(input(profile = limitTomorrow, variant = 1))
        assertTrue(other.focus != SuggestionFocus.PULL_PUSH && other.focus != SuggestionFocus.FINGER_STRENGTH, "${other.focus}")
        assertTrue(listOf(s, other).any { SuggestionReason.LIMIT_TOMORROW in it.reasons }, "${s.reasons} / ${other.reasons}")
        // An easy day tomorrow is no hard day; a volume day is one.
        val easy = SessionSuggester.suggest(input(profile = profile.copy(datePlan = mapOf(tuesday.toString() to climb(ClimbIntensity.LIGHT)))))
        assertTrue(SuggestionReason.HARD_DAY_TOMORROW !in easy.reasons, "${easy.reasons}")
        val volume = SessionSuggester.suggest(input(profile = profile.copy(datePlan = mapOf(tuesday.toString() to climb(ClimbIntensity.VOLUME)))))
        assertTrue(volume.focus != SuggestionFocus.FINGER_STRENGTH, "${volume.focus}")
        assertTrue(SuggestionReason.LIMIT_TOMORROW !in volume.reasons, "${volume.reasons}")
    }

    @Test
    fun aBoardDayMovedAwayFreesTheFingersAgain() {
        val boardTomorrow = profile.copy(weekPlan = mapOf(2 to PLAN_BOARD))
        val moved = DayPlans.withDay(boardTomorrow, tuesday, PLAN_REST, monday)
        val s = SessionSuggester.suggest(input(profile = moved))
        assertTrue(SuggestionReason.HARD_DAY_TOMORROW !in s.reasons, "${s.reasons}")
    }

    @Test
    fun aHardDayPlannedYesterdayWithoutALogAsksToLogIt() {
        val yesterday = monday.minus(DatePeriod(days = 1))
        val s = SessionSuggester.suggest(input().copy(plannedYesterday = ClimbIntensity.LIMIT))
        assertTrue(SuggestionReason.PLANNED_CLIMB_NOT_LOGGED in s.reasons, "${s.reasons}")
        assertTrue(s.reasons.first() != SuggestionReason.PLANNED_CLIMB_NOT_LOGGED, "a note never decides")
        val logged = SessionSuggester.suggest(input(activities = mapOf(yesterday to DayActivity(yesterday.toString(), climbingMinutes = 60)))
            .copy(plannedYesterday = ClimbIntensity.LIMIT))
        assertTrue(SuggestionReason.PLANNED_CLIMB_NOT_LOGGED !in logged.reasons, "${logged.reasons}")
        val easy = SessionSuggester.suggest(input().copy(plannedYesterday = ClimbIntensity.VOLUME))
        assertTrue(SuggestionReason.PLANNED_CLIMB_NOT_LOGGED !in easy.reasons)
    }

    @Test
    fun fingerTrainingPlannedBeforeAHardDayStaysWithAWarning() {
        val p = profile.copy(weekPlan = mapOf(1 to "builtin:" + BuiltinRoutines.FINGER_BASICS),
            datePlan = mapOf(tuesday.toString() to climb(ClimbIntensity.LIMIT)))
        val s = SessionSuggester.suggest(input(profile = p))
        assertEquals(SuggestionFocus.PLANNED, s.focus, "${s.reasons}")
        assertTrue(s.routine.items.any { !it.warmup && catalog[it.slug]?.category == ExerciseCategoryV2.FINGER }, "${slugs(s)}")
        assertTrue(SuggestionReason.FINGERS_BEFORE_HARD_DAY in s.reasons, "${s.reasons}")
    }

    // ── The usual workout (owner 2026-10-19) ─────────────────────────

    private val pushRoutine = Routine("push", "Push-Tag", items = listOf(RoutineItem("push.push_up", sets = 4, repsMin = 12, repsMax = 12),
        RoutineItem("antagonist.face_pull", sets = 3, repsMin = 15, repsMax = 15)))
    private val weekdayHabit = PreferenceLearning.Habit("push", PreferenceLearning.HabitKind.WEEKDAY, 1, 3)

    @Test
    fun `the usual workout is today's suggestion on a free day, as the athlete does it`() {
        val s = SessionSuggester.suggest(input(routines = listOf(pushRoutine)).copy(habit = weekdayHabit))
        assertEquals(SuggestionFocus.PLANNED, s.focus, "${s.reasons}")
        assertEquals(SuggestionReason.USUAL_ROUTINE_WEEKDAY, s.reasons.first())
        assertEquals("push", s.plannedEntry)
        assertEquals(listOf("push.push_up", "antagonist.face_pull"), slugs(s))
        assertEquals(4, s.routine.items.first().sets)
        val usual = SessionSuggester.suggest(input(routines = listOf(pushRoutine))
            .copy(habit = weekdayHabit.copy(kind = PreferenceLearning.HabitKind.USUAL, isoDay = null)))
        assertEquals(SuggestionReason.USUAL_ROUTINE, usual.reasons.first())
    }

    @Test
    fun `the plan and today's own choice come first, a learned kind does not`() {
        val planned = profile.copy(weekPlan = mapOf(1 to "builtin:" + BuiltinRoutines.FINGER_BASICS))
        val withPlan = SessionSuggester.suggest(input(profile = planned, routines = listOf(pushRoutine)).copy(habit = weekdayHabit))
        assertEquals(SuggestionReason.WEEK_PLAN, withPlan.reasons.first())
        val chosen = SessionSuggester.suggest(input(routines = listOf(pushRoutine)).copy(habit = weekdayHabit, wish = SuggestionFocus.LEGS_CORE))
        assertEquals(SuggestionFocus.LEGS_CORE, chosen.focus)
        val learned = SessionSuggester.suggest(input(routines = listOf(pushRoutine))
            .copy(habit = weekdayHabit, wish = SuggestionFocus.LEGS_CORE, wishLearned = true))
        assertEquals(SuggestionReason.USUAL_ROUTINE_WEEKDAY, learned.reasons.first(), "${learned.reasons}")
        // A climbing day planned today is no free day.
        val climb = profile.copy(datePlan = mapOf(monday.toString() to climb(ClimbIntensity.VOLUME)))
        assertEquals(SuggestionReason.PLANNED_CLIMB,
            SessionSuggester.suggest(input(profile = climb, routines = listOf(pushRoutine)).copy(habit = weekdayHabit)).reasons.first())
    }

    @Test
    fun `variety zero keeps the exercises done lately instead of new ones`() {
        // One core slot: the hollow hold done two days ago, the dead bug never. At variety 0 nothing pulls towards the
        // new any more, so the hollow hold leads whatever the shuffle (with the old half novelty the dead bug could win).
        val fixed = profile.copy(coach = profile.coach.copy(variety = 0))
        repeat(12) { v ->
            val s = SessionSuggester.suggest(input(profile = fixed, variant = v)
                .copy(wish = SuggestionFocus.PULL_PUSH, lastTrained = mapOf("core.hollow_hold" to monday.minus(DatePeriod(days = 2)))))
            assertTrue("core.hollow_hold" in slugs(s) && "core.dead_bug" !in slugs(s), "variant $v: ${slugs(s)}")
        }
    }

    /** Owner 2026-10-20: a running comeback plan shapes climbing and board days and keeps two-hand finger work out. */
    @Test
    fun aComebackStageShapesBoardAndClimbingDays() {
        val gym = profile.copy(equipment = home + EquipmentV2.BOARD + EquipmentV2.WALL, weekPlan = mapOf(1 to PLAN_BOARD))
        fun plan(stage: Int) = com.cruxcoach.athlete.logic.Comeback.start(
            Injury("i", com.cruxcoach.athlete.model.InjuryRegion.FINGER, com.cruxcoach.athlete.model.InjurySide.LEFT, null, 3, startedOn = "2026-09-20"),
            com.cruxcoach.athlete.model.PlanSource.CRUXCOACH, stage, monday, true, false, emptyMap(), 1)
        val easy = SessionSuggester.suggest(input(profile = gym, injuries = listOf(plan(2))))
        assertTrue(SuggestionReason.COMEBACK_NO_BOARD in easy.reasons, "${easy.reasons}")
        assertTrue(SuggestionReason.COMEBACK_PLAN in easy.reasons, "${easy.reasons}")
        assertTrue(easy.focus != SuggestionFocus.BOARD_DAY)
        assertTrue(easy.routine.items.none { it.slug == "finger.max_hang" }, "${slugs(easy)}")
        val hard = SessionSuggester.suggest(input(profile = gym, injuries = listOf(plan(4))))
        assertEquals(SuggestionFocus.BOARD_DAY, hard.focus)
        assertTrue(SuggestionReason.BOARD_LIGHT in hard.reasons && SuggestionReason.COMEBACK_CLIMBING in hard.reasons, "${hard.reasons}")
        val paused = SessionSuggester.suggest(input(profile = gym, injuries = listOf(plan(1))))
        assertTrue(SuggestionReason.PLAN_REPLACED_FOR_INJURY in paused.reasons, "${paused.reasons}")
        // A planned limit day before the last stage: climb as the stage says, lighter.
        val limitDay = profile.copy(datePlan = mapOf(monday.toString() to
            com.cruxcoach.athlete.logic.DayPlans.Climb(com.cruxcoach.athlete.model.ClimbingDayKind.GYM_BOULDER, com.cruxcoach.athlete.model.ClimbIntensity.LIMIT).entry))
        val climb = SessionSuggester.suggest(input(profile = limitDay, injuries = listOf(plan(3))))
        assertTrue(SuggestionReason.COMEBACK_CLIMBING in climb.reasons && SuggestionReason.CLIMB_LIGHTER_ADVISED in climb.reasons, "${climb.reasons}")
        val full = SessionSuggester.suggest(input(profile = limitDay, injuries = listOf(plan(5))))
        assertTrue(SuggestionReason.CLIMB_LIGHTER_ADVISED !in full.reasons, "${full.reasons}")
    }
}
