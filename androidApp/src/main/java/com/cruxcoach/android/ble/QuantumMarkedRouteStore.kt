package com.cruxcoach.android.ble

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * This phone's Quantum route that shows start/finish hold types on the wall.
 *
 * Kept on disk, not only in memory: the board plays a route for half an hour
 * while Android may stop the app in a pocket. Without the record the app found
 * its route again after a restart but no longer knew it was marked, so a second
 * route left the first one's white start and red finish standing.
 *
 * A record that is out of date is harmless: the next route list that does not
 * name the route forgets it without a write.
 */
internal class QuantumMarkedRouteStore(context: Context) {
    private val preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val route = MutableStateFlow(quantumMarkedRouteFromStoredText(preferences.getString(KEY_ROUTE, null)))
    private val reference = MutableStateFlow(route.value?.ref())

    /** For the board picture; follows [value]. */
    val ref: StateFlow<QuantumMarkedRouteRef?> = reference.asStateFlow()

    var value: QuantumMarkedRoute?
        get() = route.value
        set(marked) {
            if (marked == route.value) return
            route.value = marked
            reference.value = marked?.ref()
            preferences.edit().apply {
                if (marked == null) remove(KEY_ROUTE) else putString(KEY_ROUTE, marked.toStoredText())
            }.apply()
        }

    private companion object {
        const val PREFS = "quantum_marked_route"
        const val KEY_ROUTE = "route"
    }
}
