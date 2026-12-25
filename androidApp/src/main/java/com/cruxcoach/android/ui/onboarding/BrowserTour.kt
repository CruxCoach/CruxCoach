package com.cruxcoach.android.ui.onboarding

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext

internal enum class TourStep { INACTIVE, BOARD, CONNECT, ANGLE, FILTER, OPEN, PROJECT, LOG, LOGBOOK, ENTRY, DONE }

/** Separate from setup completion: upgrades remain untouched and dismissal survives restart. */
internal class BrowserTour(context: Context) {
    private val prefs = context.getSharedPreferences("browser_tour_v1", Context.MODE_PRIVATE)
    private val installation = context.getSharedPreferences("app_cache", Context.MODE_PRIVATE)
    fun step(): TourStep = runCatching { TourStep.valueOf(prefs.getString("step", "INACTIVE")!!) }.getOrDefault(TourStep.INACTIVE)
    fun move(step: TourStep) { prefs.edit().putString("step", step.name).apply() }
    fun loggedEntry(): String? = prefs.getString("entry_uuid", null)
    fun logged(entryUuid: String) {
        prefs.edit().putString("entry_uuid", entryUuid).putString("step", TourStep.LOGBOOK.name).apply()
    }
    fun deferBle() { prefs.edit().putBoolean("defer_ble", true).apply() }
    /** Step after the board picker: setup may have deferred the Bluetooth part. */
    fun afterBoardStep(): TourStep =
        if (prefs.getBoolean("defer_ble", false)) TourStep.ANGLE else TourStep.CONNECT
    fun startForNewUser(alreadyOnboarded: Boolean) {
        // The setup flag is identity-scoped; the installation cache also protects
        // returning users whose account restoration re-enters setup.
        if (alreadyOnboarded || installation.getBoolean("has_user_profile", false)) return
        start()
    }
    fun start(replay: Boolean = false) {
        if (!replay && step() != TourStep.INACTIVE) return
        prefs.edit().remove("entry_uuid").apply()
        if (replay) prefs.edit().putBoolean("defer_ble", false).apply()
        // Always start at the board picker: model and size decide the whole catalogue, and a
        // connection made during setup must not hide where that choice lives.
        move(TourStep.BOARD)
    }
    fun listen(listener: SharedPreferences.OnSharedPreferenceChangeListener) = prefs.registerOnSharedPreferenceChangeListener(listener)
    fun unlisten(listener: SharedPreferences.OnSharedPreferenceChangeListener) = prefs.unregisterOnSharedPreferenceChangeListener(listener)
}

/**
 * Where a tap on the hint leads, or null where the step needs its real tap: opening a climb, logging it and going to the
 * logbook, which the later steps build on.
 */
internal fun BrowserTour.stepAfterHint(step: TourStep): TourStep? = when (step) {
    TourStep.BOARD -> afterBoardStep()
    TourStep.CONNECT -> TourStep.ANGLE
    TourStep.ANGLE -> TourStep.FILTER
    TourStep.FILTER -> TourStep.OPEN
    TourStep.PROJECT -> TourStep.LOG
    TourStep.ENTRY -> TourStep.DONE
    else -> null
}

/**
 * The main menu's swipe and tap-beside gestures. While the tour runs, a swipe from the edge must
 * not pull the menu over a spotlight; an open menu still closes the usual ways. With the gestures
 * off altogether, a menu opened from the logo while no spotlight covered it (a tour left at a
 * climb-page step keeps its step) only closed with Back or an entry.
 */
internal fun menuGesturesEnabled(menuOpen: Boolean, step: TourStep): Boolean =
    menuOpen || step == TourStep.INACTIVE || step == TourStep.DONE

@Composable
internal fun rememberBrowserTour(): Pair<BrowserTour, TourStep> {
    val context = LocalContext.current
    val tour = remember(context) { BrowserTour(context.applicationContext) }
    var step by remember(tour) { mutableStateOf(tour.step()) }
    DisposableEffect(tour) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> step = tour.step() }
        tour.listen(listener)
        step = tour.step()
        onDispose { tour.unlisten(listener) }
    }
    return tour to step
}

/** Advertising names are hints only; unknown Aurora names must not inherit Kilter's transport fallback. */
internal fun onboardingBoardSuggestion(board: com.cruxcoach.android.ble.DiscoveredBoard?): com.cruxcoach.domain.board.BoardBrand? {
    if (board == null || board.isCruxRelay) return null
    val name = board.displayName.lowercase().replace(" ", "").replace("-", "")
    return when {
        name.startsWith("kilter") -> com.cruxcoach.domain.board.BoardBrand.KILTER
        name.startsWith("moonboard") -> com.cruxcoach.domain.board.BoardBrand.MOONBOARD
        name.startsWith("tension") -> com.cruxcoach.domain.board.BoardBrand.TENSION
        name.startsWith("grasshopper") -> com.cruxcoach.domain.board.BoardBrand.GRASSHOPPER
        name.startsWith("decoy") -> com.cruxcoach.domain.board.BoardBrand.DECOY
        name.startsWith("soill") -> com.cruxcoach.domain.board.BoardBrand.SOILL
        name.startsWith("touchstone") -> com.cruxcoach.domain.board.BoardBrand.TOUCHSTONE
        name.startsWith("quantum") -> com.cruxcoach.domain.board.BoardBrand.QUANTUM
        board.boardBrand == com.cruxcoach.domain.board.BoardBrand.SHINYWALL -> com.cruxcoach.domain.board.BoardBrand.SHINYWALL
        else -> null
    }
}
