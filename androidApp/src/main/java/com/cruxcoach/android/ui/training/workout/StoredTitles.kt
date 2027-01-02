package com.cruxcoach.android.ui.training.workout

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import com.cruxcoach.android.R
import com.cruxcoach.athlete.catalog.ExerciseCatalog
import java.util.Locale

/**
 * A training started from the coach's card, a comeback session or a single exercise keeps its title as text, in the
 * language the app had that day. After a change of language the history mixed both ("Zug & Druck" next to "Gym
 * bouldering", #153). Titles that are the app's own words are shown in the language of today; what the athlete wrote
 * stays as it is. Nothing is rewritten in the data.
 */
internal object StoredTitles {

    private val TITLES = intArrayOf(
        R.string.trsg_focus_planned, R.string.trsg_focus_board, R.string.trsg_focus_climbing, R.string.trsg_focus_finger,
        R.string.trsg_focus_pull_push, R.string.trsg_focus_legs_core, R.string.trsg_focus_mobility, R.string.trsg_focus_injury,
        R.string.trsg_focus_rest, R.string.tre_focus_addon, R.string.trw_workout_default,
    )
    private val CLIMBING_KINDS = intArrayOf(
        R.string.trl_kind_gym_boulder, R.string.trl_kind_gym_rope, R.string.trl_kind_outdoor, R.string.trl_kind_other_board, R.string.trl_kind_other,
    )
    private val INTENSITIES = intArrayOf(
        R.string.trl_intensity_light, R.string.trl_intensity_volume, R.string.trl_intensity_hard, R.string.trl_intensity_limit,
    )
    private val COMEBACK = intArrayOf(
        R.string.cb_session_mobility, R.string.cb_session_tendon, R.string.cb_session_strength, R.string.cb_session_region, R.string.cb_session_climb,
    )
    private val LANGUAGES = listOf(Locale.ENGLISH, Locale.GERMAN)

    fun inAppLanguage(context: Context, title: String, catalog: ExerciseCatalog): String {
        val here = context.resources
        val written = LANGUAGES.map { locale ->
            context.createConfigurationContext(Configuration(here.configuration).apply { setLocale(locale) }).resources
        }
        written.forEach { then ->
            translate(title, TITLES, then, here)?.let { return it }
            // "Halle Bouldern · Limit": both halves have to be the app's words.
            val halves = title.split(SEPARATOR)
            if (halves.size == 2) {
                val kind = translate(halves[0], CLIMBING_KINDS, then, here)
                val intensity = translate(halves[1], INTENSITIES, then, here)
                if (kind != null && intensity != null) return kind + SEPARATOR + intensity
            }
            COMEBACK.firstOrNull { then.getString(R.string.cb_session_name, then.getString(it)) == title }
                ?.let { return here.getString(R.string.cb_session_name, here.getString(it)) }
        }
        // A training begun with one exercise carries that exercise's name.
        val exercise = catalog.all.firstOrNull { def -> !def.custom && def.i18n.values.any { it.name == title } } ?: return title
        val language = here.configuration.locales.get(0)?.language
        return exercise.name(if (language == "de") "de" else "en")
    }

    private fun translate(text: String, ids: IntArray, then: Resources, here: Resources): String? =
        ids.firstOrNull { then.getString(it) == text }?.let { here.getString(it) }

    private const val SEPARATOR = " · "
}
