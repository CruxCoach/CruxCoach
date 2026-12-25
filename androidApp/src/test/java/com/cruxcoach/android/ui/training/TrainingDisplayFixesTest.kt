package com.cruxcoach.android.ui.training

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.training.athlete.InjuriesScreen
import com.cruxcoach.android.ui.training.athlete.InjuriesViewModel
import com.cruxcoach.android.ui.training.body.MeasurementDialog
import com.cruxcoach.android.ui.training.body.MeasurementRoundSheet
import com.cruxcoach.android.ui.training.common.WeightSheet
import com.cruxcoach.android.ui.training.exercises.ExerciseDetailScreen
import com.cruxcoach.android.ui.training.exercises.ExerciseDetailViewModel
import com.cruxcoach.android.ui.training.player.PlayerPhase
import com.cruxcoach.android.ui.training.player.WorkoutPlayerViewModel
import com.cruxcoach.android.ui.training.stats.StatsHubViewModel
import com.cruxcoach.android.ui.training.today.TodayScreen
import com.cruxcoach.android.ui.training.today.TodayViewModel
import com.cruxcoach.android.ui.training.workout.WorkoutSummaryScreen
import com.cruxcoach.android.ui.training.workout.WorkoutSummaryViewModel
import com.cruxcoach.athlete.logic.BuiltinRoutines
import com.cruxcoach.athlete.logic.Comeback
import com.cruxcoach.athlete.model.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** What the training pages kept to themselves, cut off or took without a word (#153, "Training" and the font 2.0 points). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w360dp-h800dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TrainingDisplayFixesTest : AthleteScreenTest() {

    private val day get() = service.today().toString()

    @Before
    fun bodyWeight() {
        repo.saveMeasurement(BodyMeasurement(day, BodyMetric.WEIGHT.key, 70.0, "kg", 1))
        repo.updateProfile { it.copy(equipmentConfigured = true, equipment = setOf(
            com.cruxcoach.athlete.catalog.EquipmentV2.NONE, com.cruxcoach.athlete.catalog.EquipmentV2.MAT,
            com.cruxcoach.athlete.catalog.EquipmentV2.PULL_UP_BAR, com.cruxcoach.athlete.catalog.EquipmentV2.HANGBOARD)) }
    }

    private fun until(condition: () -> Boolean) = compose.waitUntil(WAIT_MS) {
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle(); condition()
    }

    // ── What the athlete said ────────────────────────────────────────

    @Test
    fun `the summary shows effort, note and the pain of a comeback session`() {
        val id = service.startWorkout(BuiltinRoutines.byKey(BuiltinRoutines.CORE_CLIMBER), null)
        repo.setsFor(id).take(2).forEach { service.completeSet(it, startRest = false) }
        service.finishWorkout(id, 6, "Left hip felt tight")
        repo.saveWorkout(repo.workout(id)!!.copy(routineId = Comeback.routineId("i", 2, 1)))
        repo.saveInjury(Injury("i", InjuryRegion.FINGER, InjurySide.LEFT, severity = 4, startedOn = day, updatedAt = 1))
        repo.saveComebackEntry(ComebackEntry("i", day, sessions = listOf(
            ComebackSessionLog(ComebackSessionKind.entries.first(), painMax = 3, workoutId = id)), updatedAt = 1))

        val vm = loaded(WorkoutSummaryViewModel(service).also { it.load(id) })
        render { WorkoutSummaryScreen(id, {}, {}, viewModel = vm) }

        scrollTo("summary_list", "summary_said")
        compose.onNodeWithTag("summary_effort", useUnmergedTree = true).assertTextContains("6", substring = true)
        compose.onNodeWithTag("summary_pain", useUnmergedTree = true).assertTextContains("3", substring = true)
        compose.onNodeWithTag("summary_note", useUnmergedTree = true).assertTextContains("Left hip felt tight")
    }

    @Test
    fun `answers given under more stay in sight on a good day`() {
        val vm = loaded(TodayViewModel(service))
        vm.saveCheckin(sleep = 4, energy = 4, skin = 4, fingers = 4, sick = false)
        render { TodayScreen({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, viewModel = vm) }
        scrollTo("today_list", "today_checkin_answers")
        compose.onNodeWithTag("today_checkin_answers", useUnmergedTree = true)
            .assertTextContains(context.getString(R.string.trt_q_sleep) + " 4", substring = true)
    }

    @Test
    fun `the learnt starting value follows the reserve answer`() {
        val id = service.startWorkout(Routine("r", "Pull", items = listOf(
            RoutineItem("pull.weighted_pull_up", sets = 3, repsMin = 5, repsMax = 5, loadKg = 20.0, restS = 120))), null)
        val vm = WorkoutPlayerViewModel(service).tracked()
        until { vm.state.value.phase == PlayerPhase.SET }
        while (vm.state.value.current?.set?.setType == SetType.WARMUP) {
            val warmup = vm.state.value.current!!.set.id
            vm.completeCurrent()
            until { vm.state.value.current?.set?.id != warmup }
        }
        vm.completeCurrent()
        until { vm.state.value.feedback?.raisedCapacity != null }
        val before = vm.state.value.feedback!!.raisedCapacity!!.value
        val done = vm.state.value.lastDone!!.set.id
        vm.setReserve(done, 4)
        until { repo.setsFor(id).first { it.id == done }.rir == 4 }
        until { vm.state.value.feedback?.raisedCapacity?.value != before }
        // "Starting value learned" says what is stored now.
        assertEquals(repo.benchmarks("pull.weighted_pull_up").maxBy { it.measuredAt }.let { b ->
            com.cruxcoach.athlete.logic.BenchmarkMath.capacity(service.catalog["pull.weighted_pull_up"]!!, b, 70.0)!!.value
        }, vm.state.value.feedback!!.raisedCapacity!!.value, 1e-6)
    }

    @Test
    fun `the hub names an entered finger value like the climbing profile`() {
        val id = service.startWorkout(null, null)
        service.addExercise(id, "finger.max_hang")
        repo.setsFor(id).forEach { service.completeSet(it.copy(durationS = 10.0, loadKg = 0.0, edgeMm = 20.0), startRest = false) }
        service.finishWorkout(id, 6, null)
        service.saveBenchmark(Benchmark("b", "finger.max_hang", loadKg = 21.0, durationS = 10.0, edgeMm = 20.0, bodyweightKg = 70.0,
            source = BenchmarkSource.MANUAL, measuredAt = System.currentTimeMillis() + 60_000))
        val state = loaded(StatsHubViewModel(service)).state.value
        val profile = service.climberProfile().finger.last().pctBw
        assertEquals(130.0, profile, 1e-6)
        assertEquals(profile, assertNotNull(state.fingerPct), 1e-6)
        assertEquals(profile, state.strength.getValue("finger.max_hang").last().second, 1e-6)
        assertEquals(profile, assertNotNull(state.exercises.first { it.def.slug == "finger.max_hang" }.lastPct), 1e-6)
    }

    @Test
    fun `an easy hang leaves one finger strength on the hub, the profile and the strength values`() {
        // Device check of 0.2.6: 134 % entered, one set at the same weight with "3+" in reserve, and three places said 126 %.
        val entered = Benchmark("b", "finger.max_hang", loadKg = 15.0, durationS = 10.0, edgeMm = 18.0, bodyweightKg = 70.0,
            source = BenchmarkSource.MANUAL, measuredAt = System.currentTimeMillis() - 3 * 86_400_000L, sets = 3)
        service.saveBenchmark(entered)
        val stands = service.climberProfile().finger.last().pctBw
        val id = service.startWorkout(null, null)
        service.addExercise(id, "finger.max_hang")
        val set = repo.setsFor(id).first { it.setType == SetType.WORK }
        service.completeSet(set.copy(durationS = 10.0, loadKg = 15.0, edgeMm = 18.0, rir = 3), startRest = false)
        service.finishWorkout(id, 6, null)

        val state = loaded(StatsHubViewModel(service)).state.value
        assertEquals(stands, service.climberProfile().finger.last().pctBw, 1e-6)
        assertEquals(stands, assertNotNull(state.fingerPct), 1e-6)
        assertEquals(stands, assertNotNull(state.exercises.first { it.def.slug == "finger.max_hang" }.lastPct), 1e-6)
        val listed = repo.benchmarks("finger.max_hang").maxBy { it.measuredAt }
        val value = com.cruxcoach.android.ui.training.benchmarks.normValue(service.catalog.fallbackFor("finger.max_hang"), listed, 70.0)
        assertEquals(stands, assertNotNull(value).second, 1e-6)
    }

    // ── Rows and fields ──────────────────────────────────────────────

    @Test
    fun `a switch toggles from its label`() {
        // A new injury pauses climbing by default; the switch starts off here.
        repo.saveInjury(Injury("i", InjuryRegion.FINGER, InjurySide.LEFT, severity = 4, climbingPaused = false, startedOn = day, updatedAt = 1))
        val vm = loaded(InjuriesViewModel(service))
        render { InjuriesScreen(onBack = {}, onOpenRoutines = {}, viewModel = vm) }
        waitForTag("injury_i")
        compose.onNodeWithTag("injury_paused_i").performScrollTo()
        compose.onNodeWithText(context.getString(R.string.tra_injury_pause_climbing), useUnmergedTree = true).performTouchInput { click() }
        until { repo.injury("i")!!.climbingPaused }
    }

    @Test
    fun `a body weight nobody has is refused with the range`() {
        render { WeightSheet(UnitSystem.METRIC, 70.0, hideNumbers = false, onDismiss = {}, onSave = {}) }
        waitForTag("weight_input")
        compose.onNodeWithTag("weight_input").performTextReplacement("7217821994")
        waitForTag("weight_invalid")
        compose.onNodeWithTag("weight_save").assertIsNotEnabled()
        compose.onNodeWithTag("weight_input").performTextReplacement("71,5")
        compose.waitForIdle()
        compose.onNodeWithTag("weight_save").assertIsEnabled()
    }

    private val general = "Please enter a plausible value."

    private fun shown(text: String) = compose.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `a refused measurement names its range in the units of the athlete`() {
        var units by mutableStateOf(UnitSystem.METRIC)
        render { MeasurementDialog(null, BodyMetric.WEIGHT, units, service.today(), { _, _, _, _ -> }, onDelete = null, onDismiss = {}) }
        waitForTag("body_entry_value")
        fun type(value: String) { compose.onNodeWithTag("body_entry_value").performTextReplacement(value); compose.waitForIdle() }

        type("700")
        assertTrue(shown("Between 20\u00A0kg and 300\u00A0kg"))
        compose.onNodeWithTag("body_entry_save").assertIsNotEnabled()
        type("70")
        assertFalse(shown("Between 20\u00A0kg and 300\u00A0kg") || shown(general))
        compose.onNodeWithTag("body_entry_save").assertIsEnabled()
        // No number at all: a range would not say what is wrong.
        type("7,0,1")
        assertTrue(shown(general))

        units = UnitSystem.IMPERIAL
        type("700")
        assertTrue(shown("Between 44.1\u00A0lb and 661.4\u00A0lb"))

        click("body_entry_metric")
        click("body_metric_height")
        type("30")
        assertTrue(shown("Between 39.4\u00A0in and 98.4\u00A0in"))
        units = UnitSystem.METRIC
        type("30")
        assertTrue(shown("Between 100\u00A0cm and 250\u00A0cm"))
    }

    @Test
    fun `a measurement the app has no range for keeps the general text`() {
        val own = BodyMeasurement(day, com.cruxcoach.athlete.logic.WaistlineImport.CUSTOM_PREFIX + "grip", 40.0, "cm", 1)
        render { MeasurementDialog(own, BodyMetric.WEIGHT, UnitSystem.METRIC, service.today(), { _, _, _, _ -> }, onDelete = null, onDismiss = {}) }
        waitForTag("body_entry_value")
        compose.onNodeWithTag("body_entry_value").performTextReplacement("0")
        compose.waitForIdle()
        assertTrue(shown(general))
        compose.onNodeWithTag("body_entry_save").assertIsNotEnabled()
    }

    @Test
    fun `each field of a round of measurements names its own range`() {
        render { MeasurementRoundSheet(UnitSystem.METRIC, hideNumbers = false, latest = emptyMap(), today = service.today(), onSave = { _, _ -> }, onDismiss = {}) }
        waitForTag("body_round_waist")
        compose.onNodeWithTag("body_round_weight").performTextReplacement("700")
        compose.onNodeWithTag("body_round_body_fat").performTextReplacement("90")
        compose.onNodeWithTag("body_round_waist").performTextReplacement("500")
        compose.waitForIdle()
        assertTrue(shown("Between 20\u00A0kg and 300\u00A0kg"))
        assertTrue(shown("Between 2\u00A0% and 70\u00A0%"))
        assertTrue(shown("Between 5\u00A0cm and 200\u00A0cm"))
        compose.onNodeWithTag("body_round_save").assertIsNotEnabled()
    }

    @Test
    fun `a load outside the range counts as invalid, a typed one inside does not`() {
        assertTrue(massInvalid("2025", UnitSystem.METRIC, ADDED_LOAD_RANGE_KG))
        assertTrue(massInvalid("abc", UnitSystem.METRIC, LOAD_RANGE_KG))
        assertTrue(massInvalid("-5", UnitSystem.METRIC, LOAD_RANGE_KG))
        assertFalse(massInvalid("-5", UnitSystem.METRIC, ADDED_LOAD_RANGE_KG))
        // 1000 lb are 454 kg.
        assertFalse(massInvalid("1000", UnitSystem.IMPERIAL, LOAD_RANGE_KG))
        // Nothing typed yet is no mistake.
        assertFalse(massInvalid("", UnitSystem.METRIC, LOAD_RANGE_KG))
    }

    // ── Largest font ─────────────────────────────────────────────────

    private fun atLargestFont(content: @androidx.compose.runtime.Composable () -> Unit) = render {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) { content() }
    }

    @Test
    fun `the floating button is only an icon at the largest font and keeps its name`() {
        atLargestFont { Box(Modifier.width(320.dp)) { TrainingFab("Neues Workout", "fab") {} } }
        waitForTag("fab")
        val width = compose.onNodeWithTag("fab").getBoundsInRoot().width
        assertTrue(width <= 80.dp, "$width")
        compose.onNodeWithTag("fab").assertExists().fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.ContentDescription]
            .let { assertEquals(listOf("Neues Workout"), it) }
    }

    @Test
    fun `a long page title shrinks instead of losing its end`() {
        atLargestFont { Box(Modifier.width(360.dp)) { TrainingScaffold(title = "Trainingseinstellungen", onBack = {}) {} } }
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("Trainingseinstellungen").fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
        val text = layouts.single()
        assertEquals(1, text.lineCount)
        assertFalse(text.isLineEllipsized(0), "cut off at ${text.layoutInput.style.fontSize}")
    }

    @Test
    @Config(qualifiers = "de-w360dp-h640dp")
    fun `an exercise name the bar cuts off stands whole on its page`() {
        val slug = "finger.recruitment_pulls"
        val vm = loaded(ExerciseDetailViewModel(service).also { it.load(slug) })
        atLargestFont { ExerciseDetailScreen(slug, {}, {}, {}, viewModel = vm) }
        waitForTag("exercise_detail_name")
        compose.onNodeWithTag("exercise_detail_name").assertTextContains("Aktivierungszüge am Hangboard").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "de-w360dp-h480dp")
    fun `an exercise name that fits the bar is not repeated`() {
        val slug = "finger.max_hang"
        val vm = loaded(ExerciseDetailViewModel(service).also { it.load(slug) })
        render { ExerciseDetailScreen(slug, {}, {}, {}, viewModel = vm) }
        waitForTag("exercise_detail_bodymap")
        compose.onNodeWithTag("exercise_detail_name").assertDoesNotExist()
    }
}
