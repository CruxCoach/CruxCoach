package com.cruxcoach.athlete.logic

import com.cruxcoach.athlete.model.Benchmark
import com.cruxcoach.athlete.model.BenchmarkSource
import com.cruxcoach.athlete.model.ExerciseSet
import com.cruxcoach.athlete.model.SetType
import kotlinx.datetime.LocalDate

/**
 * Where a strength value stands, over time: one number for the progress page, the exercise's own page and the climbing
 * profile, and the one the strength values page lists.
 *
 * Every training used to count as a new measurement: an entered 3 × 10 s at +15 kg read as 134 % of the body weight,
 * one easy set at the same weight brought it down to 126 % (device check of 0.2.6). A set done with reserve only says
 * "at least this much": it can raise the number, never lower it.
 *
 * Where a value is stored, it leads: [ValueUpdates] has already decided what a set does to it, and the plan uses it.
 * Without one the trainings speak for themselves, and only a set at the limit lowers what they showed before.
 */
object CurrentStrength {

    enum class Said {
        /** A training whose best set left something in reserve, or did not say: at least this much. */
        AT_LEAST,
        /** A training whose best set was a test, had nothing left or missed its target: this much and no more. */
        LIMIT,
        /** Stored from a training. */
        LEARNED,
        /** Stored on the athlete's word: entered, tested, or a load they chose to lower ([OwnLoads]). */
        STATED,
        /** A quick self-estimate: any training replaces it. */
        ESTIMATE,
    }

    /** [value] in the unit the caller compares in. */
    data class Evidence(
        val exercise: String,
        val day: LocalDate,
        val at: Long,
        val value: Double,
        val said: Said,
        val bodyweightKg: Double? = null,
    )

    data class Level(val day: LocalDate, val value: Double, val said: Said, val bodyweightKg: Double?)

    fun said(b: Benchmark): Said = when {
        b.source == BenchmarkSource.ESTIMATE -> Said.ESTIMATE
        b.source == BenchmarkSource.AUTO && b.sets == null -> Said.LEARNED
        else -> Said.STATED
    }

    private fun atLimit(set: ExerciseSet): Boolean {
        val wantedReps = set.targetReps
        val wantedSeconds = set.targetDurationS
        return set.setType == SetType.TEST || set.rir == 0 ||
            (wantedReps != null && (set.reps ?: wantedReps) < wantedReps) ||
            // As in [NextTargets]: half a second short is held.
            (wantedSeconds != null && (set.durationS ?: wantedSeconds) < wantedSeconds - 0.5)
    }

    /** One training of an exercise; its best set speaks for it. [sets]: with what each one shows. */
    fun ofTraining(exercise: String, day: LocalDate, sets: List<Pair<ExerciseSet, Double>>): Evidence? {
        val (best, value) = sets.maxWithOrNull(compareBy<Pair<ExerciseSet, Double>>({ it.second }, { atLimit(it.first) })) ?: return null
        return Evidence(exercise, day, sets.maxOf { it.first.completedAt ?: 0L }, value,
            if (atLimit(best)) Said.LIMIT else Said.AT_LEAST, best.bodyweightKg)
    }

    /**
     * The level at the end of every day with evidence. Several exercises may measure the same strength (max hangs
     * on a large and on a small edge): the strongest counts, until a measurement says otherwise.
     */
    fun follow(evidence: List<Evidence>): List<Level> {
        val levels = mutableMapOf<String, Evidence>()
        val trusted = mutableSetOf<String>()
        val byDay = LinkedHashMap<LocalDate, Level>()
        evidence.sortedWith(compareBy({ it.day }, { it.at })).forEach { e ->
            val own = levels[e.exercise]
            when (e.said) {
                Said.STATED -> { levels.clear(); levels[e.exercise] = e; trusted += e.exercise }
                Said.LEARNED -> { levels[e.exercise] = e; trusted += e.exercise }
                Said.ESTIMATE -> { levels[e.exercise] = e; trusted -= e.exercise }
                Said.LIMIT -> if (e.exercise !in trusted) { levels.clear(); levels[e.exercise] = e }
                Said.AT_LEAST -> if (e.exercise !in trusted && (own == null || own.said == Said.ESTIMATE || e.value > own.value)) {
                    levels[e.exercise] = e
                }
            }
            levels.values.maxByOrNull { it.value }?.let { byDay[e.day] = Level(e.day, it.value, it.said, it.bodyweightKg) }
        }
        return byDay.values.toList()
    }
}
