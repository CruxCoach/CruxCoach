package com.cruxcoach.android.ui.training

import android.app.Application
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.training.player.PlayerPhase
import com.cruxcoach.android.ui.training.player.WorkoutPlayerScreen
import com.cruxcoach.android.ui.training.player.WorkoutPlayerViewModel
import com.cruxcoach.android.ui.training.workouts.RoutineEditorScreen
import com.cruxcoach.android.ui.training.workouts.RoutineEditorViewModel
import com.cruxcoach.athlete.catalog.EquipmentV2
import com.cruxcoach.athlete.logic.InjuryAdvisor
import com.cruxcoach.athlete.logic.InjuryVerdict
import com.cruxcoach.athlete.model.BodyMeasurement
import com.cruxcoach.athlete.model.BodyMetric
import com.cruxcoach.athlete.model.Injury
import com.cruxcoach.athlete.model.InjuryRegion
import com.cruxcoach.athlete.model.InjurySide
import com.cruxcoach.athlete.model.Routine
import com.cruxcoach.athlete.model.RoutineItem
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

/**
 * An exercise the athlete keeps in an own workout although an injury asks for care (device check of 0.2.6): only the
 * library and the exercise's page said so, not the workout nor the running training, where the load is on screen.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class InjuryHintTest : AthleteScreenTest() {

    private val hang = RoutineItem("finger.max_hang", sets = 2, durationS = 10, restS = 180)
    private val deadBug = RoutineItem("core.dead_bug", sets = 2, repsMin = 8, repsMax = 8, restS = 60)
    private val pullUp = RoutineItem("pull.pull_up", sets = 2, repsMin = 5, repsMax = 5, restS = 60)
    private val hint get() = context.getString(R.string.trx_injury_caution, context.getString(R.string.tr_region_side_right, "elbow"))

    @Before
    fun soreElbow() {
        repo.saveMeasurement(BodyMeasurement(service.today().toString(), BodyMetric.WEIGHT.key, 70.0, "kg", 1))
        repo.updateProfile { it.copy(equipmentConfigured = true, equipment = setOf(EquipmentV2.NONE, EquipmentV2.MAT,
            EquipmentV2.HANGBOARD, EquipmentV2.PULL_UP_BAR)) }
        repo.saveInjury(Injury("e", InjuryRegion.ELBOW, InjurySide.RIGHT, severity = 2, climbingPaused = false,
            startedOn = service.today().toString(), updatedAt = 1))
        fun verdict(slug: String) = InjuryAdvisor.assess(service.catalog[slug]!!, repo.activeInjuries()).verdict
        assertEquals(listOf(InjuryVerdict.CAUTION, InjuryVerdict.CAUTION, InjuryVerdict.OK),
            listOf(hang.slug, pullUp.slug, deadBug.slug).map(::verdict))
    }

    private fun until(condition: () -> Boolean) = compose.waitUntil(WAIT_MS) {
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        condition()
    }

    private fun player(vararg items: RoutineItem): WorkoutPlayerViewModel {
        service.startWorkout(Routine("own", "Mine", items = items.toList()), null)
        val vm = WorkoutPlayerViewModel(service).tracked()
        until { vm.state.value.phase == PlayerPhase.SET && vm.state.value.injuries.isNotEmpty() }
        render { WorkoutPlayerScreen({}, {}, {}, {}, viewModel = vm, learningBadge = { _, _ -> }) }
        return vm
    }

    @Test
    fun `the own workout says which exercise asks for care`() {
        repo.saveRoutine(Routine("own", "Mine", items = listOf(hang, deadBug), createdAt = 1, updatedAt = 1))
        val vm = RoutineEditorViewModel(service).tracked()
        render { RoutineEditorScreen(routineId = "own", from = null, onBack = {}, onSaved = {}, viewModel = vm) }
        scrollTo("routine_editor_list", "routine_item_injury_${hang.slug}")
        waitForText(hint)
        scrollTo("routine_editor_list", "routine_item_${vm.state.value.items.last().key}")
        compose.onNodeWithTag("routine_item_injury_${deadBug.slug}", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `the running training says it on the page of that exercise only`() {
        val vm = player(hang, deadBug)
        waitForTag("player_injury")
        waitForText(hint)
        vm.showPage(vm.state.value.pages.indexOfFirst { p -> p.sets.any { it.exerciseSlug == deadBug.slug } })
        until { compose.onAllNodesWithTag("player_injury", useUnmergedTree = true).fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun `a circuit names the exercise it is about`() {
        player(pullUp.copy(circuit = 1), deadBug.copy(circuit = 1))
        waitForTag("player_injury")
        waitForText(service.catalog[pullUp.slug]!!.name("en") + ": " + hint)
    }
}
