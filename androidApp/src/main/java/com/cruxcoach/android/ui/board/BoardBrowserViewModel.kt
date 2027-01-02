package com.cruxcoach.android.ui.board

import kotlinx.coroutines.flow.collectLatest
import com.cruxcoach.data.repository.brand
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.cruxcoach.android.ble.BoardBleConnection
import com.cruxcoach.android.ble.BoardLayerManager
import com.cruxcoach.android.ble.BoardLayerState
import com.cruxcoach.android.ble.ConnectionState
import com.cruxcoach.android.led.AnimationPauseOwner
import com.cruxcoach.android.led.LedAnimationEngine
import android.util.Log
import com.cruxcoach.android.ble.NearbySession
import com.cruxcoach.android.nostr.NostrIdentity
import com.cruxcoach.android.data.BleShareManager
import com.cruxcoach.android.data.BleShareUiState
import com.cruxcoach.android.data.BoardConstants
import com.cruxcoach.android.data.BoardSessionManager
import com.cruxcoach.android.data.BoardSessionState
import com.cruxcoach.android.data.IntensityZoneManager
import com.cruxcoach.android.data.RestTimerState
import com.cruxcoach.android.data.BoardDatabaseImporter.ImportStep
import com.cruxcoach.android.data.BoardSyncManager
import com.cruxcoach.android.data.GradeScale
import com.cruxcoach.android.data.SessionGattBridge
import com.cruxcoach.android.data.SessionQueueManager
import com.cruxcoach.android.data.SessionRole
import com.cruxcoach.android.data.SessionVisibility
import com.cruxcoach.android.data.UserPreferences
import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.domain.board.IntensityZone
import com.cruxcoach.domain.board.IntensityZoneEngine
import com.cruxcoach.domain.board.IntensityZones
import com.cruxcoach.domain.board.MoonBoardVariant
import com.cruxcoach.domain.board.SessionType
import com.cruxcoach.data.repository.ClimbWithStats
import com.cruxcoach.data.repository.BoardRepository
import com.cruxcoach.data.repository.PersonalBoardRepository
import com.cruxcoach.data.repository.ClimbSortField
import com.cruxcoach.data.repository.ClimbTypeFilter
import com.cruxcoach.data.repository.GradeRange
import com.cruxcoach.data.repository.SortDirection
import com.cruxcoach.android.util.GradeDisplayHelper
import com.cruxcoach.domain.board.BoardClimbParser
import com.cruxcoach.domain.board.BoardZone
import com.cruxcoach.domain.board.BoardZoneFilter
import com.cruxcoach.domain.board.CatalogueHolds
import com.cruxcoach.domain.board.HoldHeatmapComputer
import com.cruxcoach.domain.board.HoldSetMask
import com.cruxcoach.domain.board.HoldRole
import com.cruxcoach.domain.board.MoonBoardHoldSets
import com.cruxcoach.domain.board.QuantumOverlapFilter
import com.cruxcoach.domain.board.QuantumOverlapIndex
import com.cruxcoach.domain.board.KilterGradeMapper
import com.cruxcoach.android.util.PerfLogger
import com.cruxcoach.util.GradeConverter
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.random.Random
import javax.inject.Inject
import com.cruxcoach.android.util.safeLaunch

/** Status of a climb relative to the local user, at the browsed wall angle:
 *  as in the board makers' apps, a send at 40° leaves the climb new at 25°.
 *  The three buckets are DISJOINT — `getUserAttemptedClimbUuidsAtAngle`
 *  `EXCEPT`s climbs sent at that angle, so every climb is in exactly one —
 *  which is what makes the multi-select union both unambiguous and
 *  O(1)-countable.
 *
 *  The browser status filter is a multi-select [Set] of these: an **empty
 *  set means "no status constraint"** (the "Alle" chip). The legacy
 *  single-select preset "Offen" (= unsent) is just {NEW, ATTEMPTED}.
 *  The exclude-sent control edits this same set; it is not a second filter. */
enum class ClimbStatusFilter { NEW, ATTEMPTED, SENT }

internal fun statusFilterExcludesSent(statuses: Set<ClimbStatusFilter>): Boolean =
    statuses.isNotEmpty() && ClimbStatusFilter.SENT !in statuses

/** Change the existing status selection, preserving narrower unsent choices.
 * Empty means all statuses; excluding the only selected SENT bucket therefore
 * selects both unsent buckets instead of accidentally resetting to all. */
internal fun statusFilterWithSentExcluded(
    statuses: Set<ClimbStatusFilter>,
    exclude: Boolean,
): Set<ClimbStatusFilter> {
    val effective = statuses.ifEmpty { ClimbStatusFilter.entries.toSet() }
    return if (exclude) {
        (effective - ClimbStatusFilter.SENT).ifEmpty {
            setOf(ClimbStatusFilter.NEW, ClimbStatusFilter.ATTEMPTED)
        }
    } else {
        (effective + ClimbStatusFilter.SENT).let {
            if (it.size == ClimbStatusFilter.entries.size) emptySet() else it
        }
    }
}

/** Parse the persisted status-filter preference into a [Set]. Accepts the
 *  current comma-joined form ("NEW,SENT"), an empty string ("" = Alle), and
 *  migrates the legacy single-select tokens written by builds ≤ 0.2.0
 *  ("ALL" → {}, "UNSENT" → {NEW, ATTEMPTED}). Unknown tokens are ignored. */
internal fun parseStatusFilter(raw: String): Set<ClimbStatusFilter> {
    if (raw.isBlank()) return emptySet()
    val out = LinkedHashSet<ClimbStatusFilter>()
    for (token in raw.split(',')) {
        when (val t = token.trim()) {
            "", "ALL" -> { /* no constraint */ }
            "UNSENT" -> { out += ClimbStatusFilter.NEW; out += ClimbStatusFilter.ATTEMPTED }
            else -> runCatching { ClimbStatusFilter.valueOf(t) }.getOrNull()?.let { out += it }
        }
    }
    return out
}

/** Serialize the multi-select status filter for persistence. Empty set →
 *  "" (round-trips back to "Alle" via [parseStatusFilter]). */
internal fun serializeStatusFilter(statuses: Set<ClimbStatusFilter>): String =
    statuses.joinToString(",") { it.name }

/** Provenance filter — corresponds to the `origin` column on `climbs`.
 *  BOARDSESH = climbs imported from BoardSesh's public GraphQL (user-
 *  created on BoardSesh, never pushed to Kilter/Aurora); they carry
 *  `origin='boardsesh'` and are a distinct provenance from both the
 *  Kilter catalogue and CruxCoach-community climbs. */
enum class OriginFilter { ALL, CRUXCOACH, KILTER, BOARDSESH }

/** Positive route rules published by eWalls. The bit values deliberately
 * reuse the existing hsm exclusion-mask transport only for Quantum: imported
 * Quantum climbs store a bit when a rule is missing, so the established
 * `(hsm & excludedMask) = 0` predicate applies the rule before COUNT, LIMIT,
 * pagination and RANDOM without changing any other board's query contract. */
enum class QuantumRuleFilter(val bit: Long) {
    CAMPUSING(1L),
    EDGE(2L),
    KICKPLATE(4L),
    MATCHING(8L),
    STANDARD(16L),
}

/** Pure-logic origin-bucketing extracted from [BoardBrowserViewModel] so it
 *  can be unit-tested without spinning up the full Hilt-injected ViewModel.
 *
 *  Local drafts authored via the editor are by definition cruxcoach-side,
 *  even on legacy rows whose `origin` column still reads 'kilter' (the
 *  schema default — newer `insertLocalDraft` writes 'cruxcoach' explicitly,
 *  but rows from earlier builds don't get retroactively rewritten).
 *  Group `source='local'` with the cruxcoach bucket so the user's own
 *  drafts always surface under "Quelle: CruxCoach" and never misclassify
 *  into the Kilter bucket below.
 */
internal object BrowserOriginFilter {
    fun apply(climbs: List<ClimbWithStats>, filter: OriginFilter): List<ClimbWithStats> {
        return when (filter) {
            OriginFilter.ALL -> climbs
            OriginFilter.CRUXCOACH -> climbs.filter { it.origin == "cruxcoach" || it.source == "local" }
            // KILTER is the persisted legacy enum name for the board vendor's
            // official catalogue. Quantum rows use an honest `quantum`
            // provenance on new imports; accepting both keeps old preferences
            // and pre-fix Quantum rows compatible without showing "Kilter" in
            // the Quantum UI.
            OriginFilter.KILTER -> climbs.filter {
                it.origin in setOf("kilter", "quantum") && it.source != "local"
            }
            // BoardSesh-imported climbs are their own provenance — never folded
            // into the cruxcoach or kilter buckets (both filters above exclude
            // origin=='boardsesh' already), so they surface only here and under ALL.
            OriginFilter.BOARDSESH -> climbs.filter { it.origin == "boardsesh" }
        }
    }
}

/** The text search on a list that was loaded whole: climb name or setter, like the SQL search. */
internal fun List<ClimbWithStats>.matchingBrowseText(query: String): List<ClimbWithStats> =
    if (query.isBlank()) this else filter {
        it.name.contains(query, ignoreCase = true) ||
            it.setterUsername?.contains(query, ignoreCase = true) == true
    }

/** Keep one row per Compose/navigation identity, preserving the visible order.
 * OFFSET pages can overlap when catalogue rows change between requests. */
internal fun mergeBrowseClimbs(
    existing: List<ClimbWithStats>,
    incoming: List<ClimbWithStats>,
): List<ClimbWithStats> = (existing + incoming).distinctBy { it.uuid }

/** Whole-set query results must not advertise a continuation after discarding rows. */
internal fun completeBrowseResults(climbs: List<ClimbWithStats>): Triple<List<ClimbWithStats>, Int, Boolean> {
    val unique = climbs.distinctBy { it.uuid }
    return Triple(unique, unique.size, true)
}

/** Count exactly the same filtered identities as browsing, even across empty or overlapping pages. */
internal suspend fun countBrowseMatches(
    fetchPage: suspend (Int) -> Triple<List<ClimbWithStats>, Int, Boolean>,
): Long {
    val uuids = HashSet<String>()
    var offset = 0
    while (true) {
        currentCoroutineContext().ensureActive()
        val (page, nextOffset, exhausted) = fetchPage(offset)
        page.forEach { uuids.add(it.uuid) }
        if (exhausted) return uuids.size.toLong()
        check(nextOffset > offset) { "Browse count source did not advance" }
        offset = nextOffset
    }
}

/** Page-refill loop for the browse list, extracted from
 *  [BoardBrowserViewModel.searchClimbs] so it is plain-JVM testable.
 *
 *  Fetches page 0 and, when [targetSize] asks for more (a same-query refresh
 *  after returning from the climb detail / editor — the list must be refilled
 *  to the depth the user had already scrolled to, or the restored scroll
 *  position gets clamped to page 1), keeps appending pages until the target
 *  depth is reached or the source is exhausted. [fetchPage] takes the current
 *  db offset and returns (page, newDbOffset, exhausted) — the same triple
 *  shape as `fetchFiltered`. targetSize <= PAGE_SIZE degenerates to the
 *  plain single-page fetch. */
internal suspend fun refillBrowsePages(
    targetSize: Int,
    fetchPage: suspend (dbOffset: Int) -> Triple<List<ClimbWithStats>, Int, Boolean>,
): Triple<List<ClimbWithStats>, Int, Boolean> {
    var (results, offset, exhausted) = fetchPage(0)
    results = mergeBrowseClimbs(emptyList(), results)
    while (results.size < targetSize && !exhausted) {
        val (more, nextOffset, nextExhausted) = fetchPage(offset)
        // Even a non-empty duplicate page must advance the source cursor;
        // otherwise deduplication could leave this refill spinning forever.
        if (nextOffset <= offset && !nextExhausted) break
        results = mergeBrowseClimbs(results, more)
        offset = nextOffset
        exhausted = nextExhausted
    }
    return Triple(results, offset, exhausted)
}

@Deprecated("Use EnhancedSessionSummary", replaceWith = ReplaceWith("EnhancedSessionSummary"))
data class SessionZoneSummary(
    val warmupCount: Int = 0,
    val optimalCount: Int = 0,
    val limitCount: Int = 0,
    val sessionType: SessionType = SessionType.PYRAMID_SESSION
) {
    val total: Int get() = warmupCount + optimalCount + limitCount
}

data class BrowserFilterState(
    val angle: Int = 40,
    val layoutId: Int = com.cruxcoach.android.data.BoardConstants.KILTER_ORIGINAL_LAYOUT,
    /** Active board brand — "kilter" | "moonboard" | the Aurora family
     *  (FEAT-027/031). Drives the angle picker: a non-empty [angleChips]
     *  renders discrete chips, an empty list renders the Kilter 0-70° slider. */
    val boardBrand: String = "kilter",
    /** Discrete angle options the active board is actually set up at, sourced
     *  per brand (FEAT-033): MoonBoard → the variant's fixed configs; the
     *  Aurora-family boards → the board's real angle set (incl. negatives like
     *  Grasshopper -5°) from BoardRepository.getSupportedAnglesForLayout —
     *  the same source the detail picker uses, all angles kept (no sparse-
     *  angle suppression). Empty for Kilter, which is dense 0-70 and keeps the
     *  continuous slider. */
    val angleChips: List<Int> = emptyList(),
    val minGradeIndex: Int = DEFAULT_MIN_GRADE_INDEX,
    val maxGradeIndex: Int = DEFAULT_MAX_GRADE_INDEX,
    val minAscensionists: Int = 0,
    val searchQuery: String = "",
    val sortField: ClimbSortField = ClimbSortField.ASCENSIONISTS,
    val sortDirection: SortDirection = SortDirection.DESC,
    /** Multi-select status filter; empty = no constraint ("Alle"). */
    val statusFilter: Set<ClimbStatusFilter> = emptySet(),
    val climbTypeFilter: ClimbTypeFilter = ClimbTypeFilter.BOULDER,
    val benchmarkOnly: Boolean = false,
    val originFilter: OriginFilter = OriginFilter.ALL,
    /** Required positive eWalls rules. Meaningful only for Quantum; ignored
     * and reset on every other board so invisible state cannot leak. */
    val quantumRuleMask: Long = 0L,
    /** Quantum-only filter against controller-confirmed, physically lit layers. */
    val quantumOverlapFilter: QuantumOverlapFilter = QuantumOverlapFilter.OFF,
    /** When true, restrict the browser list to climbs authored by the local
     *  user's Nostr pubkey (drafts + published). Bypasses angle/grade/asc
     *  filters at fetch time so drafts saved at any angle remain visible. */
    val myClimbsOnly: Boolean = false,
    /** "Nur unbewertete (Projekte)" mode (product decision 2026-06-11,
     *  replacing the old untouched-default-range heuristic): when true the
     *  browse list shows ONLY ungraded climbs (difficulty_average NULL) and
     *  the grade slider is inert. When false, ungraded climbs are NEVER part
     *  of a regular browse result — the BoardSesh provenance pull is the one
     *  exception (its imports are inherently ungraded; the origin chip is
     *  the explicit opt-in). */
    val ungradedOnly: Boolean = false,
) {
    /** What decides which climbs match: equal for two filters that differ only in the order of the list. */
    fun withoutOrder() = copy(sortField = ClimbSortField.ASCENSIONISTS, sortDirection = SortDirection.DESC)

    /** Whether the climber chose grades. The range the app starts with ends at 7c, and nobody chose that. */
    val limitsGrades: Boolean
        get() = ungradedOnly || minGradeIndex != DEFAULT_MIN_GRADE_INDEX ||
            (maxGradeIndex != DEFAULT_MAX_GRADE_INDEX && maxGradeIndex < GradeConverter.MAX_INDEX)

    /** The same board without anything that hides climbs. The searched text stays when [keepText]. */
    fun withoutFilters(keepText: Boolean) = withoutOrder().copy(
        minGradeIndex = DEFAULT_MIN_GRADE_INDEX,
        maxGradeIndex = DEFAULT_MAX_GRADE_INDEX,
        minAscensionists = 0,
        searchQuery = if (keepText) searchQuery else "",
        statusFilter = emptySet(),
        climbTypeFilter = ClimbTypeFilter.BOULDER,
        benchmarkOnly = false,
        originFilter = OriginFilter.ALL,
        myClimbsOnly = false,
        ungradedOnly = false,
        quantumRuleMask = 0L,
        quantumOverlapFilter = QuantumOverlapFilter.OFF,
    )

    /** Whether a text search is narrowed by something besides its text. */
    val narrowsSearch: Boolean
        get() = searchQuery.isNotBlank() && (limitsGrades || withoutFilters(keepText = true) !=
            withoutOrder().copy(minGradeIndex = DEFAULT_MIN_GRADE_INDEX, maxGradeIndex = DEFAULT_MAX_GRADE_INDEX))

    companion object {
        /** Default (untouched) grade-slider range — single source of truth
         *  for the property defaults and the filter reset. */
        const val DEFAULT_MIN_GRADE_INDEX = 0
        const val DEFAULT_MAX_GRADE_INDEX = 16
    }
}

/** Pure, testable helpers for the board-specific angle picker (FEAT-033).
 *  The VM does the IO (the DISTINCT-angles query); these functions decide
 *  what the picker shows and keep the active angle valid for the board. */
object BoardAnglePicker {
    /** The discrete angle chips for a board, or empty → Kilter slider.
     *  MoonBoard → the variant's fixed configs; Aurora-family (non-Kilter)
     *  → the supplied board angle set (already from
     *  getSupportedAnglesForLayout, all angles kept); Kilter → empty. */
    fun chipsFor(brand: BoardBrand, layoutId: Int, supportedAngles: List<Int>): List<Int> =
        when {
            brand == BoardBrand.MOONBOARD ->
                MoonBoardVariant.fromLayoutId(layoutId.toLong())?.angles.orEmpty()
            brand.usesCatalogueAngles -> supportedAngles
            else -> emptyList()
        }

    /** Snap [angle] to the nearest chip when it isn't one of [chips], so the
     *  browse query isn't stuck on an angle the board has zero climbs at. No-op
     *  for the slider boards (empty [chips]) and when [angle] is already valid. */
    fun clampAngle(angle: Int, chips: List<Int>): Int =
        if (chips.isEmpty() || angle in chips) angle
        else chips.minBy { kotlin.math.abs(it - angle) }

    /** A catalogue-angle board on screen without chips whose catalogue is now in the database: its angles
     *  were read before the catalogue existed (a switch to a board not downloaded yet, e.g. the opt-in
     *  Shiny Wall), so they must be read again. False once chips are known, so no extra read follows. */
    fun awaitsCatalogueChips(brand: BoardBrand, chips: List<Int>, brandHasCatalogue: Boolean): Boolean =
        brand.usesCatalogueAngles && chips.isEmpty() && brandHasCatalogue

    fun sliderIndex(chips: List<Int>, angle: Int): Int {
        require(chips.isNotEmpty())
        val exact = chips.indexOf(angle)
        return if (exact >= 0) exact else chips.indices.minBy { kotlin.math.abs(chips[it] - angle) }
    }

    fun angleAtSliderIndex(chips: List<Int>, index: Int): Int {
        require(chips.isNotEmpty())
        return chips[index.coerceIn(chips.indices)]
    }
}

/** Board-specific browse policy kept independent from Compose and IO so a
 * stale filter persisted on one board cannot invisibly empty another board. */
internal object BoardBrowsePolicy {
    fun climbType(brand: BoardBrand, requested: ClimbTypeFilter): ClimbTypeFilter =
        if (brand.supportsClimbTypeFilter) requested else ClimbTypeFilter.BOULDER

    fun benchmarkOnly(brand: BoardBrand, requested: Boolean): Boolean =
        brand.supportsBenchmarkFilter && requested

    fun origin(brand: BoardBrand, requested: OriginFilter): OriginFilter =
        if (!brand.supportsBoardSeshOrigin && requested == OriginFilter.BOARDSESH) {
            OriginFilter.ALL
        } else requested

    fun productSizeId(brand: BoardBrand, selectedId: Int): Int =
        if (brand.usesProductSizeEdgeFit) selectedId else 0

    /** Families whose catalogue stores route rules/tags as missing bits in
     *  `hsm` (Quantum rules, Shiny Wall categories); their filter mask rides
     *  the same exclusion predicate as MoonBoard's hold sets. */
    fun usesRouteTagMask(brand: BoardBrand): Boolean =
        brand == BoardBrand.QUANTUM || brand == BoardBrand.SHINYWALL

    fun exclusionMask(brand: BoardBrand, holdSetMask: Long, quantumRuleMask: Long): Long =
        if (usesRouteTagMask(brand)) quantumRuleMask else holdSetMask

    fun overlapFilter(
        brand: BoardBrand,
        requested: QuantumOverlapFilter,
        litPlacements: Set<Int>,
    ): QuantumOverlapFilter = when {
        brand != BoardBrand.QUANTUM -> QuantumOverlapFilter.OFF
        litPlacements.isEmpty() -> QuantumOverlapFilter.OFF
        else -> requested
    }
}

/** Apply Quantum wall-fit filtering to lightweight browser rows. The browse
 * view intentionally omits frames, so [hydratedFrames] is the authoritative
 * geometry fallback. Unknown or malformed geometry fails closed: it cannot be
 * proven safe to illuminate beside the live wall. */
internal fun filterQuantumOverlapClimbs(
    climbs: List<ClimbWithStats>,
    hydratedFrames: Map<String, String>,
    index: QuantumOverlapIndex,
    filter: QuantumOverlapFilter,
): List<ClimbWithStats> = climbs.filter { climb ->
    val frames = climb.frames.takeIf { it.isNotBlank() }
        ?: hydratedFrames[climb.uuid]?.takeIf { it.isNotBlank() }
        ?: return@filter false
    val placements = BoardClimbParser.parseFrames(frames)
        .mapTo(HashSet()) { it.placementId }
    placements.isNotEmpty() && index.matches(placements, filter)
}

/** Rejects pages produced for a browse query that has since been replaced.
 * A slow device can still be resolving an unfiltered `loadMore` page after a
 * filter change. Cancellation does not stop an already-running SQLite query,
 * so the completion needs an explicit generation check before mutating UI
 * state. */
internal class BrowseRequestGate {
    private var generation = 0L

    fun current(): Long = generation
    fun invalidate(): Long = ++generation
    fun accepts(requestGeneration: Long): Boolean = requestGeneration == generation
}

/** The chip of the list while the plus is on. */
data class BrowserWallFit(
    val on: Boolean,
    /** The colour the next climb gets. */
    val color: Int?,
)

data class BrowserBleState(
    val connectionState: ConnectionState = ConnectionState.DISCONNECTED,
    val connectedBoardName: String? = null
)

data class HoldSearchState(
    val selectedHolds: Set<Int> = emptySet(),
    val heatmapMode: HeatmapMode = HeatmapMode.OFF,
    val heatmapData: Map<Int, Float> = emptyMap(),
    val matchCount: Int = 0,
    val isSearching: Boolean = false,
    val holdFilterActive: Boolean = false,
    val holdFilterUuids: Set<String> = emptySet(),
    /** What the active filter was applied with; [selectedHolds] and [zone] may already be edited further. */
    val appliedHolds: Set<Int> = emptySet(),
    val appliedZone: BoardZone? = null,
    val showSheet: Boolean = false,
    /** Drag mode: a one-finger drag on the board frames the zone rectangle. */
    val zoneSelectMode: Boolean = false,
    /** Active zone box — climbs must lie fully inside to match. */
    val zone: BoardZone? = null
)

data class BoardBrowserState(
    val isLoading: Boolean = true,
    val isLoadingMore: Boolean = false,
    /** A search runs while the list still shows what the one before it found. */
    val isUpdating: Boolean = false,
    val climbs: List<ClimbWithStats> = emptyList(),
    val climbCount: Long = 0,
    val filteredCount: Long = -1,
    val hasBoardData: Boolean = false,
    /** Whether the ACTIVE board's catalogue has any imported climbs.
     *  [hasBoardData] is brand-agnostic (any catalogue at all), so after a
     *  board switch it stays true on the Kilter catalogue while the new
     *  board has zero rows — this flag drives the "load catalogue" empty
     *  state for exactly that case. */
    /**
     * The active board has catalogue climbs (not just CruxCoach community climbs from Nostr).
     * False with climbs on screen means the list shows community climbs only — the browser
     * says so and offers the catalogue.
     */
    val activeBrandHasCatalogue: Boolean = true,
    /** True while a board-data sync is running and the ACTIVE brand's
     *  catalogue import hasn't completed yet. Drives the third empty-state
     *  case ("catalogue loading") — without it the browser flashes the
     *  no-catalogue and then the misleading no-results state while the
     *  brand's climbs are still streaming in. */
    val activeBrandImporting: Boolean = false,
    val canLoadMore: Boolean = false,
    val dbOffset: Int = 0,
    val gradeScale: GradeScale = GradeScale.V_SCALE,
    val zones: IntensityZones? = null,
    val error: String? = null,
    val easterAnimationsUnlocked: Boolean = false,
    val placements: Map<Int, com.cruxcoach.data.repository.BoardPlacement> = emptyMap(),
    val boardSize: com.cruxcoach.data.repository.BoardSize? = null,
    val boardImages: List<com.cruxcoach.data.repository.BoardImage> = emptyList(),
    /** Hold-set leg of the always-on "fits my board" filter: bits of the
     *  active layout's hold sets the board does NOT carry (see
     *  HoldSetMask.excludedMask). Which sets those are comes from the
     *  configured [boardSize] on Kilter/Aurora and from the user's own
     *  selection on MoonBoard (FEAT-049), which has no product size.
     *  0 = filter off (full board, complete MoonBoard setup, no size
     *  configured, or a catalogue without hold-set data). Recomputed on
     *  board-config change, never cached across variants. */
    val hsmExcludedMask: Long = 0,
    val filter: BrowserFilterState = BrowserFilterState(),
    /**
     * How many climbs on this board and angle have no grade at all; null until counted.
     *
     * The "without a grade" switch is only worth offering where this is not zero. The Kilter
     * and MoonBoard catalogues grade every climb, so there the switch could only ever produce
     * an empty list — and nothing said why.
     */
    val ungradedAvailable: Long? = null,
    val ble: BrowserBleState = BrowserBleState(),
    val holdSearch: HoldSearchState = HoldSearchState(),
    val quantumLayers: BrowserQuantumLayerState = BrowserQuantumLayerState(),
    /** The plus of the climb page is on: the list can show only climbs that fit beside the lit ones. */
    val wallFit: BrowserWallFit? = null,
    /** The climber's own log for the rows' badges (#120), published together with [climbs] so both describe the
     *  same angle. Loaded whether or not a status filter is set. */
    val logLookup: ClimbLogLookup = ClimbLogLookup.EMPTY,
)

data class BrowserQuantumLayerState(
    val litPlacements: Set<Int> = emptySet(),
    val layerCount: Int = 0,
    val complete: Boolean = true,
    val matchCount: Long = -1,
) {
    val occupied: Boolean get() = layerCount > 0
    val available: Boolean get() = litPlacements.isNotEmpty()
}

internal fun BoardLayerState.toBrowserQuantumLayers(): BrowserQuantumLayerState {
    val lit = HashSet<Int>()
    var complete = true
    layers.filter { it.confirmedRouteUuid != null }.forEach { layer ->
        val holds = layer.confirmedHolds
        if (!layer.controllerDetailsKnown || holds == null) complete = false
        else holds.mapTo(lit) { it.placementId }
    }
    externalLayers.forEach { layer ->
        val holds = layer.holds
        if (holds == null) complete = false else holds.mapTo(lit) { it.placementId }
    }
    return BrowserQuantumLayerState(
        litPlacements = lit,
        layerCount = occupiedCount,
        complete = complete,
    )
}

/**
 * The board switch as ONE state transition: the new brand / layout / angle
 * arrive together with a cleared hold-set mask (FEAT-049 edge case 3).
 *
 * Clearing [BoardBrowserState.hsmExcludedMask] here rather than where the new
 * mask is computed is the whole point. That computation sits behind suspending
 * repository calls, and every read of the filter in between — a search typed in
 * that window, a count, a queue refresh — would see the NEW layout under the
 * OLD board's mask. The bits are positional per layout: bit 3 is *Wooden Holds*
 * on a Masters 2019 and *Original School Holds* on a 2017, so that window hides
 * the wrong set rather than merely too much. Worse, if the refresh is then
 * cancelled (a rapid second switch cancels [refreshJob]) or the repository
 * throws, nothing ever corrects it.
 *
 * 0 is the documented inert value, so the window degrades to "filter off",
 * which is the safe direction for both MoonBoard and Kilter: a climb wrongly
 * shown costs less than one wrongly hidden.
 */
internal fun BoardBrowserState.onBoardSwitch(
    angle: Int,
    layoutId: Int,
    boardBrand: String,
    angleChips: List<Int>,
): BoardBrowserState {
    val brand = BoardBrand.fromWire(boardBrand)
    return copy(
    hsmExcludedMask = 0L,
    filter = filter.copy(
        angle = angle,
        layoutId = layoutId,
        boardBrand = boardBrand,
        angleChips = angleChips,
        climbTypeFilter = BoardBrowsePolicy.climbType(brand, filter.climbTypeFilter),
        benchmarkOnly = BoardBrowsePolicy.benchmarkOnly(brand, filter.benchmarkOnly),
        originFilter = BoardBrowsePolicy.origin(brand, filter.originFilter),
        quantumRuleMask = if (BoardBrowsePolicy.usesRouteTagMask(brand)) filter.quantumRuleMask else 0L,
        quantumOverlapFilter = if (brand == BoardBrand.QUANTUM) filter.quantumOverlapFilter
        else QuantumOverlapFilter.OFF,
    ),
    quantumLayers = if (brand == BoardBrand.QUANTUM) quantumLayers else BrowserQuantumLayerState(),
)
}

/**
 * A board switch shown before the browser's first database read: the new board's name and angle with an empty,
 * loading list. Its climbs, holds, size and catalogue angles follow from the next refresh once the database
 * answers. During a catalogue import that took minutes (device 2026-10-21), and meanwhile the old board stayed
 * on screen as if the switch had failed.
 */
internal fun BoardBrowserState.showPendingBoard(boardBrand: String, layoutId: Int, angle: Int): BoardBrowserState {
    // Catalogue angles need the database; MoonBoard's come from its variant.
    val chips = BoardAnglePicker.chipsFor(BoardBrand.fromWire(boardBrand), layoutId, emptyList())
    return onBoardSwitch(
        angle = BoardAnglePicker.clampAngle(angle, chips),
        layoutId = layoutId,
        boardBrand = boardBrand,
        angleChips = chips,
    ).copy(
        climbs = emptyList(),
        isLoading = true,
        isLoadingMore = false,
        canLoadMore = false,
        placements = emptyMap(),
        boardSize = null,
        boardImages = emptyList(),
        holdSearch = HoldSearchState(),
    )
}

/**
 * The catalogue angles of the board already on screen, read after its catalogue landed. Device 0.2.5: Kilter at
 * 45° → Shiny Wall (not downloaded yet). The switch read no angles, so the angle sheet offered none until a
 * restart; from Kilter at 70° the list stayed empty (Shiny Wall has 0–60°) with no way out. This is no board
 * switch: only the chips and the angle (snapped to the nearest chip) change, every other filter stays. A board
 * that changed meanwhile keeps its own state.
 */
internal fun BoardBrowserState.withCatalogueAngles(
    boardBrand: String,
    layoutId: Int,
    angleChips: List<Int>,
): BoardBrowserState {
    if (filter.boardBrand != boardBrand || filter.layoutId != layoutId) return this
    return copy(
        filter = filter.copy(
            angle = BoardAnglePicker.clampAngle(filter.angle, angleChips),
            angleChips = angleChips,
        ),
    )
}

@HiltViewModel
class BoardBrowserViewModel @Inject constructor(
    private val boardRepository: BoardRepository,
    private val personalBoardRepo: PersonalBoardRepository,
    private val userPreferences: UserPreferences,
    private val bleConnection: BoardBleConnection,
    private val boardLayerManager: BoardLayerManager,
    private val sessionManager: BoardSessionManager,
    private val zoneManager: IntensityZoneManager,
    private val syncManager: BoardSyncManager,
    private val gattBridge: SessionGattBridge,
    private val sessionQueueManager: SessionQueueManager,
    private val bleShareManager: BleShareManager,
    private val nostrSigner: NostrIdentity,
    private val playbackCoordinator:
        com.cruxcoach.android.data.PlaylistPlaybackCoordinator,
    val climbNavState: com.cruxcoach.android.ui.navigation.ClimbNavigationState,
    private val ledAnimationEngine: LedAnimationEngine
) : ViewModel() {

    private val _state = MutableStateFlow(BoardBrowserState())
    val state: StateFlow<BoardBrowserState> = _state.asStateFlow()

    val bleShareUiState: StateFlow<BleShareUiState> = bleShareManager.uiState

    private val _currentQueueClimbName = MutableStateFlow<String?>(null)
    val currentQueueClimbName: StateFlow<String?> = _currentQueueClimbName.asStateFlow()

    val sessionState: StateFlow<BoardSessionState> = sessionManager.state
    val restTimerState: StateFlow<RestTimerState> = sessionManager.restTimer

    /** Derived boolean — only emits on session start/stop, not every 500ms tick. */
    val isSessionActive: StateFlow<Boolean> = sessionManager.state
        .map { it.isActive }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, sessionManager.state.value.isActive)

    /** Every angle each climb was sent at, and every angle it was tried at. */
    private class LogAngles(val sent: Map<String, Set<Int>>, val tried: Map<String, Set<Int>>)

    /** The browser's status buckets at one wall [angle]. [attempted] excludes
     *  [sent] (the query's `EXCEPT`), so the buckets stay disjoint. */
    private class StatusSets(val angle: Int, val sent: Set<String>, val attempted: Set<String>) {
        /** The single disjoint bucket a climb falls into at [angle]. */
        fun statusOf(uuid: String): ClimbStatusFilter = when (uuid) {
            in sent -> ClimbStatusFilter.SENT
            in attempted -> ClimbStatusFilter.ATTEMPTED
            else -> ClimbStatusFilter.NEW
        }
    }

    /** When each climb was last logged at one wall [angle], by canonical uuid: see [ensureLastClimbedLoaded]. */
    private class LastClimbed(val angle: Int, val byClimb: Map<String, String>)

    /** While several climbs are wanted on the wall; see [observeWallFit]. */
    @Volatile
    private var wallFit: WallFit? = null

    private val wallBoards = WallClimbBoards(boardRepository, userPreferences, bleConnection, Dispatchers.IO)

    // Cached user climb status sets of ONE wall angle, reused for client-side
    // filtering. Status is per climb AND angle, like the board makers' apps:
    // browsing another angle loads that angle's sets, and refreshBoardData
    // drops them after a new log.
    @Volatile
    private var statusSets: StatusSets? = null
    // Angles each climb was sent and tried at, canonicalised (aliases merged), for the rows' badge of another
    // angle (#120). Angle-independent; dropped together with statusSets after a new log.
    @Volatile
    private var logAnglesByClimb: LogAngles? = null
    // The rows' own-log lookup built from the two caches above; reused while its angle is browsed.
    @Volatile
    private var logLookup: ClimbLogLookup? = null
    // Counts how often the three caches above were dropped. A read that began before the last drop may miss
    // the new log: its result is used once, but not kept.
    @Volatile
    private var logsVersion = 0
    // When each climb was last logged at ONE wall angle, for the "last climbed" order. Read only while that
    // order is chosen.
    @Volatile
    private var lastClimbedCache: LastClimbed? = null
    // Set where statusSets is dropped: a log may have changed the dates. They are read anew with the first
    // page of the next list, not in the middle of one. The later pages of a list keep the dates it was
    // begun with, or a climb whose log changed in between could show twice or not at all.
    @Volatile
    private var lastClimbedStale = false
    // Ignored climbs ("Quatsch" the user never wants suggested). Loaded once
    // like the status sets and applied as an always-on client-side filter to
    // every fetched page (the ignored UUIDs live in the encrypted SecureDB,
    // the browse rows in the board DB — no cross-DB JOIN, so we filter here).
    private var hiddenUuids: Set<String> = emptySet()
    private var hiddenLoaded = false
    private var filtersLoaded = false
    private var searchJob: Job? = null
    private var countJob: Job? = null
    /** What [countJob] counts or has counted, see [BrowserFilterState.withoutOrder]. Null: the climbs may have changed. */
    private var countedFilter: BrowserFilterState? = null
    private val browseRequestGate = BrowseRequestGate()
    // Latest-wins guard for refreshBoardData. A board switch fans out from
    // several pref/sync collectors and the user can switch rapidly; without
    // this each call launched its own coroutine running the full query set
    // (searchClimbs + placements + productSize + angles + hasClimbsForBrand),
    // and they all serialized on the single SQLite connection — a trivial
    // EXISTS could wait 10s+ behind a cold searchClimbs. Cancelling the prior
    // refresh means only the newest board's queries run to completion.
    private var refreshJob: Job? = null
    /** A board switch is on screen ([showPendingBoard]) but its catalogue angles are not read yet. */
    private var boardSwitchPending = false

    /** The product size id whose rows were last looked up, found or not. */
    @Volatile
    private var boardSizeReadFor: Int? = null
    /** Board + catalogue revision the missing angle chips were last read for, so a board whose catalogue
     *  has no angles for its layout is not asked again on every refresh. */
    private var catalogueAnglesReadFor: String? = null

    // RANDOM sort, browse mode. SQL ORDER BY RANDOM() re-shuffles per page →
    // duplicates and gaps when scrolling. Instead: page 1 is a fast SQL
    // random sample served immediately; the full shuffle of every *other*
    // matching UUID builds in the background and backs pages 2+. Excluding
    // page 1's UUIDs from that shuffle keeps the whole scroll duplicate- and
    // gap-free. Key signature excludes status/benchmark/origin filters —
    // those are applied client-side after pagination, so they don't change
    // the underlying match set and must not force a re-roll. The cache
    // lives only between pages of ONE selection: every explicit sort pick
    // (updateSortField) discards it, so re-tapping RANDOM re-rolls instead
    // of serving the same permutation for the ViewModel's lifetime.
    private var randomKey: String? = null
    private var randomPage1: List<ClimbWithStats>? = null
    private var randomCacheJob: Deferred<List<String>>? = null

    private fun invalidateRandomCache() {
        randomKey = null
        randomPage1 = null
        randomCacheJob?.cancel()
        randomCacheJob = null
    }

    companion object {
        private const val TAG = "BoardBrowserVM"
        private const val PAGE_SIZE = 50
        private const val MAX_STATUS_SCAN_PAGES = 10
        /** Climbs that fit beside the lit ones before the list shows them: more than a screen holds. */
        private const val WALL_FIT_SCREENFUL = 20
        // Dice re-rolls to skip an ignored climb before giving up (see fetchRandomClimb).
        private const val RANDOM_PICK_MAX_ROLLS = 8
        private const val RANDOM_PICK_SAMPLE = 50
        /** Pause in typing before a name search runs. */
        private const val SEARCH_TYPING_DEBOUNCE_MS = 350L

        // Ungraded-only mode rides on the existing SQL grade predicate
        //   ((difficulty_average >= :minDiff AND <= :maxDiff)
        //    OR (:showUngraded = 1 AND difficulty_average IS NULL))
        // by passing an IMPOSSIBLE range (min > max) together with
        // showUngraded=true: the range leg can never match, so only the
        // IS NULL leg does — every browse / count / uuid-enumeration query
        // shares that predicate shape, no SQL change needed.
        private const val UNGRADED_ONLY_MIN_DIFF = 9999.0
        private const val UNGRADED_ONLY_MAX_DIFF = -9999.0
    }

    /** Effective SQL grade-bound parameters derived from the filter state. */
    private data class GradeBounds(val minDiff: Double, val maxDiff: Double, val showUngraded: Boolean)

    /** Normal mode: the slider's real bounds with showUngraded=false —
     *  ungraded (NULL-difficulty) climbs are never shown in browse, whatever
     *  the slider position. Ungraded-only mode: the impossible range +
     *  showUngraded=true, so exactly the NULL-grade rows match (see the
     *  companion constants). */
    private fun gradeBounds(f: BrowserFilterState): GradeBounds {
        if (f.ungradedOnly) return GradeBounds(UNGRADED_ONLY_MIN_DIFF, UNGRADED_ONLY_MAX_DIFF, true)
        val french = _state.value.gradeScale == GradeScale.FRENCH
        return GradeBounds(
            KilterGradeMapper.indexToFilterMin(f.minGradeIndex, french),
            KilterGradeMapper.indexToFilterMax(f.maxGradeIndex, french),
            false,
        )
    }

    /** The grades a text search keeps. Until the climber chooses some these are all of them, and climbs
     *  without a grade are found too: whoever types a name looks for that climb. */
    private fun searchGrades(f: BrowserFilterState): GradeRange? =
        if (!f.limitsGrades) null else gradeBounds(f).run { GradeRange(minDiff, maxDiff, showUngraded) }

    /** Counts the changes to the climbs, so that a climb set or received since is part of the next search. */
    private val climbChanges = MutableStateFlow(0)

    init {
        PerfLogger.milestone("BoardBrowserVM.init START")
        viewModelScope.safeLaunch(TAG) {
            boardLayerManager.state.collect { layers -> refreshQuantumLayers(layers) }
        }
        viewModelScope.safeLaunch(TAG) {
            boardRepository.climbChanges().collect { climbChanges.update { it + 1 } }
        }
        observeWallFit()
        // Reactive creator-change trigger. The browser's nav entry stays
        // RESUMED while the detail/editor sits on top, so the lifecycle
        // ON_RESUME never re-fired on return and an in-place edit (rename,
        // re-grade, un-claim) showed stale until a manual re-open. The VM is
        // retained across that navigation, so collecting the revision counter
        // re-queries the moment anything creator-side changes — regardless of
        // lifecycle. drop(1) skips the replayed initial value.
        viewModelScope.safeLaunch(TAG) {
            climbNavState.creatorRevision.drop(1).collect { refreshBoardData() }
        }
        viewModelScope.safeLaunch(TAG) {
            // Without try/catch a DataStore read failure would leave
            // isLoading=true forever (the spinner never resolves and
            // refreshBoardData is never called). Catch + log + flip
            // isLoading=false so the BoardBrowser at least shows an
            // empty list instead of an indefinite spinner; the user
            // can pull-to-refresh to retry.
            try {
                // Single DataStore read instead of 10 sequential .first() calls
                val snap = PerfLogger.traceSuspend("BoardBrowserVM.prefs (batch)") {
                    userPreferences.getBoardFilterSnapshot()
                }
                val sortField = try { ClimbSortField.valueOf(snap.sortField) } catch (_: Exception) { ClimbSortField.ASCENSIONISTS }
                val sortDir = try { SortDirection.valueOf(snap.sortDirection) } catch (_: Exception) { SortDirection.DESC }
                val statusFilter = parseStatusFilter(snap.statusFilter)
                val climbType = try { ClimbTypeFilter.valueOf(snap.climbType) } catch (_: Exception) { ClimbTypeFilter.BOULDER }
                val originFilter = try { OriginFilter.valueOf(snap.originFilter) } catch (_: Exception) { OriginFilter.ALL }
                PerfLogger.milestone("BoardBrowserVM prefs loaded (batch)")

                // FEAT-033: board-specific angle chips. MoonBoard → variant
                // configs; Aurora-family (non-Kilter) → the board's real angle
                // set (incl. negatives) from the DISTINCT-angles query; Kilter
                // → empty → the 0-70° slider. Snap a stale persisted angle to
                // the nearest chip so the browse query isn't stuck on an angle
                // with zero climbs.
                val snapBrand = BoardBrand.fromWire(snap.boardBrand)
                val supported = if (snapBrand.usesCatalogueAngles) {
                    withContext(Dispatchers.IO) {
                        boardRepository.getSupportedAnglesForLayout(snap.layoutId, snap.boardBrand)
                    }
                } else emptyList()
                val angleChips = BoardAnglePicker.chipsFor(snapBrand, snap.layoutId, supported)
                val snappedAngle = BoardAnglePicker.clampAngle(snap.angle, angleChips)
                _state.update { it.copy(
                    gradeScale = snap.gradeScale,
                    filter = it.filter.copy(
                        angle = snappedAngle, layoutId = snap.layoutId,
                        boardBrand = snap.boardBrand,
                        angleChips = angleChips,
                        minGradeIndex = snap.minGrade, maxGradeIndex = snap.maxGrade,
                        minAscensionists = snap.minAscensionists, sortField = sortField, sortDirection = sortDir,
                        statusFilter = statusFilter,
                        climbTypeFilter = BoardBrowsePolicy.climbType(snapBrand, climbType),
                        benchmarkOnly = BoardBrowsePolicy.benchmarkOnly(snapBrand, snap.benchmarkOnly),
                        originFilter = BoardBrowsePolicy.origin(snapBrand, originFilter),
                        quantumRuleMask = if (BoardBrowsePolicy.usesRouteTagMask(snapBrand)) snap.quantumRuleMask else 0L,
                        quantumOverlapFilter = if (snapBrand == BoardBrand.QUANTUM) {
                            QuantumOverlapFilter.fromWire(snap.quantumOverlapFilter)
                        } else QuantumOverlapFilter.OFF,
                        myClimbsOnly = snap.myClimbsOnly,
                        ungradedOnly = snap.ungradedOnly,
                    )
                ) }
                filtersLoaded = true
                PerfLogger.milestone("BoardBrowserVM filters applied, calling refreshBoardData")
                refreshBoardData()
                // FEAT-031: reload the browse list when the active board
                // changes. The shared board picker persists the new selection
                // from any screen; observe the board prefs directly so the
                // browser reflects it (race-free, unlike a post-confirm callback).
                launch {
                    combine(
                        userPreferences.boardBrand,
                        userPreferences.boardLayoutId,
                        userPreferences.boardProductSizeId,
                        userPreferences.boardAngle,
                    ) { brand, layout, size, angle -> Pair(Triple(brand, layout, size), angle) }
                        .drop(1)
                        .distinctUntilChanged()
                        .collect { (board, prefAngle) ->
                            val (prefBrand, prefLayout, _) = board
                            val shown = _state.value.filter
                            if (shown.boardBrand != prefBrand || shown.layoutId != prefLayout) {
                                // A new board: show it at once, before any database read, and drop the old
                                // board's in-flight searches. Its climbs follow when the database answers.
                                browseRequestGate.invalidate()
                                searchJob?.cancel()
                                countJob?.cancel()
                                catalogueHolds = null
                                boardSwitchPending = true
                                _state.update { it.showPendingBoard(prefBrand, prefLayout, prefAngle) }
                            } else if (_state.value.filter.angle != prefAngle) {
                                // Same board: re-seed the in-memory angle from prefs on an external
                                // write: setMoonBoardSelection pins 40° and a fixed-angle
                                // gym pick seeds the wall's angle. Without this the
                                // browser keeps querying the previous board's angle
                                // (climb_browse matches angle exactly → empty list) and
                                // the next persistFilters writes the stale angle back
                                // over the seed. persistFilters' own write is a no-op
                                // here (the pref already equals the in-memory angle).
                                _state.update { it.copy(filter = it.filter.copy(angle = prefAngle)) }
                            }
                            refreshBoardData(force = true)
                        }
                }
                // Eagerly load status UUIDs (and the rows' own-log lookup built on them) in background (non-blocking)
                launch(Dispatchers.IO) {
                    PerfLogger.traceSuspend("ensureStatusLoaded") { logLookupOrNull(_state.value.filter.angle) }
                }
                // Live updates for grade scale changes
                launch {
                    userPreferences.gradeScale.collect { s ->
                        _state.update { it.copy(gradeScale = s) }
                    }
                }
            } catch (e: Exception) {
                android.util.Log.w("BoardBrowserVM", "init failed; rendering empty list", e)
                _state.update { it.copy(isLoading = false) }
            }
        }
        // Combine peripheral state into a single atomic update.
        // Prevents 4 separate state emissions on init → fewer recompositions.
        viewModelScope.safeLaunch(TAG) {
            combine(
                bleConnection.connectionState,
                bleConnection.connectedBoardName,
                zoneManager.zones,
                userPreferences.easterAnimationsUnlocked
            ) { connState, boardName, zones, easterUnlocked ->
                _state.update { it.copy(
                    ble = BrowserBleState(connectionState = connState, connectedBoardName = boardName),
                    zones = zones,
                    easterAnimationsUnlocked = easterUnlocked
                ) }
            }.collect {}
        }
        // Resolve current queue climb name
        viewModelScope.safeLaunch(TAG) {
            sessionQueueManager.state.collect { queueState ->
                val item = queueState.currentClimb
                if (item != null) {
                    val name = withContext(Dispatchers.IO) {
                        val uuid = item.climbUuid
                        val angle = item.angle
                        (boardRepository.getClimbByUuid(uuid, angle)
                            ?: boardRepository.getClimbByUuid(uuid.lowercase(), angle)
                            ?: boardRepository.getClimbByUuid(uuid.uppercase(), angle))?.name
                    }
                    _currentQueueClimbName.value = name
                } else {
                    _currentQueueClimbName.value = null
                }
            }
        }
        // Auto-refresh board data when a sync completes. Also tracks whether
        // the ACTIVE brand's catalogue is mid-import, so the empty state can
        // show "catalogue loading" instead of the misleading no-results /
        // no-catalogue cases while its climbs are still streaming in. Brand
        // comes from prefs (not filter state) — after a deletion the filter
        // brand is stale until the first successful refresh.
        viewModelScope.safeLaunch(TAG) {
            val catalogueRefreshTracker = CatalogueRefreshTracker(
                initialGeneration = syncManager.state.value.syncGeneration,
                initialCatalogueRevision = syncManager.state.value.catalogueRevision,
            )
            var wasImporting = false
            combine(syncManager.state, userPreferences.boardBrand) { syncState, brandWire ->
                syncState to BoardBrand.fromWire(brandWire)
            }.collect { (syncState, brand) ->
                val step = syncState.boardSteps[brand]
                // Mid-import: the brand's step is non-terminal, or a FULL
                // sync is running (Kilter's importStep is non-null for its
                // whole duration; board-scoped loads clear it) and the
                // still-catalogue-less brand hasn't reached its lane yet —
                // the per-board lanes run sequentially. The importStep guard
                // keeps a board-scoped load of a DIFFERENT board from
                // masking the real no-catalogue recovery state.
                val importing = syncState.isSyncing && (
                    (step != null && step !is ImportStep.Done) ||
                    (step == null && syncState.importStep != null &&
                        !_state.value.activeBrandHasCatalogue)
                )
                if (importing != _state.value.activeBrandImporting) {
                    _state.update { it.copy(activeBrandImporting = importing) }
                }
                // The active brand finished while the rest of the multi-board
                // sync continues — refresh now so its climbs show immediately
                // instead of waiting for the whole sync to end.
                if (wasImporting && !importing && syncState.isSyncing) {
                    refreshBoardData(force = true)
                }
                wasImporting = importing
                // FEAT-049: the catalogue revision moves at the COMMIT, which
                // every lane reaches before it publishes its terminal Done —
                // the importer commits, then emits Done; the manager only
                // raises the revision once the lane has returned Imported
                // (BoardSyncManager.syncMoonBoardCatalogue). The
                // lane-completion refresh above therefore runs one revision too
                // early: it re-asks the gate under the very key whose "no
                // hold-set data" answer it already cached, gets the stale 0
                // back, and nothing after it is left to correct that.
                //
                // Refreshing on the spot when the revision moves is not the
                // answer either — that is a full query set per committed chunk,
                // queued behind the bulk importer's writer lock, for a filter
                // that is merely too LENIENT in the meantime (mask 0 = off, the
                // direction §3 asks us to err in). So a revision seen mid-run
                // is HELD and redeemed the moment the run ends, where one
                // refresh covers every commit the run made. That also does not
                // depend on syncGeneration, which is already the browser's own
                // baseline when it was opened after the slot was claimed.
                //
                // A DELETION changes the catalogue with no run at all: no
                // generation moves, none of the branches above fire, and a gate
                // that has just gone true → false must not keep its mask. That
                // one is refreshed where it is seen.
                if (catalogueRefreshTracker.shouldRefresh(syncState)) {
                    refreshBoardData(force = true)
                }
            }
        }
    }

    /**
     * Apply a board chosen from the browser filter's combined all-16
     * picker. Persists the global selection (same store the settings
     * picker and the always-on "fits my board" filter read), then
     * reloads so the list re-filters to that board immediately.
     */
    fun selectBoard(productSizeId: Int) {
        viewModelScope.safeLaunch(TAG) {
            val ps = BoardConstants.KILTER_KNOWN_SIZES
                .firstOrNull { it.id.toInt() == productSizeId }
            val layoutId = BoardConstants.layoutIdForProduct(
                ps?.productId?.toInt() ?: BoardConstants.KILTER_PRODUCT_ID
            )
            userPreferences.setBoardLayoutId(layoutId)
            userPreferences.setBoardProductSizeId(productSizeId)
            // Reset brand: the user may be switching from MoonBoard back
            // to Kilter via the filter-screen picker.
            userPreferences.setBoardBrand(BoardBrand.KILTER.wireValue)
            refreshBoardData(force = true)
        }
    }

    /** FEAT-027: switch the active board to a MoonBoard variant via the
     *  filter-screen picker — mirrors [selectBoard] for Kilter. The
     *  MoonBoard catalogue is part of the board-data sync, so no extra
     *  download is needed; the next browse fetch flips brand atomically. */
    fun selectMoonBoardVariant(variant: MoonBoardVariant) {
        viewModelScope.safeLaunch(TAG) {
            userPreferences.setMoonBoardSelection(variant.layoutId.toInt())
            refreshBoardData(force = true)
        }
    }

    fun refreshBoardData(force: Boolean = false) {
        if (!filtersLoaded) return
        refreshQuantumLayers(boardLayerManager.state.value)
        val dataChanged = climbNavState.statusDataChanged
        val changedUuids = if (dataChanged) {
            climbNavState.changedClimbUuids.toSet().also {
                climbNavState.statusDataChanged = false
                climbNavState.changedClimbUuids.clear()
            }
        } else emptySet()
        // Pick up creator-side mutations (save / update / publish / delete
        // from the editor + community-delete from the detail screen).
        // Without this, an in-place edit (e.g. rename) leaves the browser
        // showing stale data because the count didn't change. See
        // ClimbNavigationState.creatorDataChanged.
        val creatorDirty = climbNavState.creatorDataChanged.also {
            if (it) climbNavState.creatorDataChanged = false
        }

        // Consume pending setter filter from detail screen
        val setterFilterApplied = climbNavState.pendingSetterFilter != null
        climbNavState.pendingSetterFilter?.let { setter ->
            climbNavState.pendingSetterFilter = null
            _state.update { it.copy(filter = it.filter.copy(searchQuery = setter)) }
        }

        // Immediate UI update: when the active filter excludes sent climbs
        // (a non-empty selection without SENT — e.g. Neu, Versucht, or
        // Neu+Versucht), a just-logged send/bid should drop out of view at
        // once. The subsequent full re-search reconciles the exact set.
        if (changedUuids.isNotEmpty()) {
            val statuses = _state.value.filter.statusFilter
            if (statuses.isNotEmpty() && ClimbStatusFilter.SENT !in statuses) {
                _state.update { it.copy(
                    climbs = it.climbs.filter { climb -> climb.uuid !in changedUuids }
                ) }
            }
        }

        // Invalidate caches so new ascents/bids + ignore-toggles are picked up
        // (the rows' own-log badges read the same logs: #120)
        logsVersion++
        statusSets = null
        logAnglesByClimb = null
        logLookup = null
        lastClimbedStale = true
        hiddenLoaded = false
        // Latest-wins: cancel any in-flight refresh so a rapid board switch
        // doesn't stack multiple full query sets on the single DB connection.
        refreshJob?.cancel()
        refreshJob = viewModelScope.safeLaunch(TAG) {
            val changed = withContext(Dispatchers.IO) {
                // hasAnyClimbs() = O(1) EXISTS probe; getClimbCount() is a
                // full table-scan that blocks tens of seconds on the bulk
                // importer's writer-lock during sync. We only need a
                // boolean here ("can we render the browse list?"), so the
                // EXISTS path is fine. countChanged is then just a
                // hasBoardData transition (false → true after the first
                // chunk lands), not a delta-by-row-count.
                val hasData = PerfLogger.traceQuery("hasAnyClimbs") { boardRepository.hasAnyClimbs() }
                // A newer refresh (board switch) replaced this one while the probe waited: its board wins.
                ensureActive()
                val count = if (hasData) _state.value.climbCount.coerceAtLeast(1) else 0L
                val countChanged = hasData != _state.value.hasBoardData
                val prefSizeId = userPreferences.boardProductSizeId.first()
                val prefLayoutId = userPreferences.boardLayoutId.first()
                val prefBoardBrand = userPreferences.boardBrand.first()
                val prefBrand = BoardBrand.fromWire(prefBoardBrand)
                val prefAngle = userPreferences.boardAngle.first()
                // Same O(1) EXISTS probe, scoped to the active board — feeds
                // the "catalogue not downloaded" empty state after a board
                // switch (hasData above stays true on any other catalogue).
                val brandHasCatalogue = !hasData ||
                    PerfLogger.traceQuery("hasClimbsForBrand") {
                        boardRepository.hasClimbsForBrand(prefBoardBrand)
                    }
                if (brandHasCatalogue != _state.value.activeBrandHasCatalogue) {
                    _state.update { it.copy(activeBrandHasCatalogue = brandHasCatalogue) }
                }
                // FEAT-027: a MoonBoard layout has no Aurora product_size /
                // board_images rows — the Kilter-only lookups below would just
                // return empty. Skip them entirely for a MoonBoard board.
                val isMoonBoard = !BoardBrand.fromWire(prefBoardBrand).usesAuroraPlacements
                // A board can have no size to load (every MoonBoard). That is no reason to load it again on each
                // return: only a catalogue change (force) can bring the missing row.
                val sizeLoaded = boardSizeReadFor == prefSizeId && !(force && _state.value.boardSize == null)
                val needsBoardReload = !sizeLoaded
                    || _state.value.filter.layoutId != prefLayoutId
                    || _state.value.filter.boardBrand != prefBoardBrand
                if (needsBoardReload) {
                    // The hold/zone filter is board-specific: old placement ids
                    // plus a zone rect in the old board's coordinate space would
                    // produce an empty browse list under a stale filter banner.
                    _state.update { it.copy(holdSearch = HoldSearchState()) }
                    catalogueHolds = null
                }
                // Load/reload board data (placements once, boardSize + layoutId on change)
                if (count > 0) {
                    // Keep layout filter + brand in sync with preferences.
                    if (_state.value.filter.layoutId != prefLayoutId
                        || _state.value.filter.boardBrand != prefBoardBrand
                        || boardSwitchPending
                    ) {
                        // FEAT-033: recompute the board's angle chips on a
                        // switch (already on Dispatchers.IO here). Aurora-family
                        // boards read their real angle set; MoonBoard its variant
                        // configs; Kilter stays empty (slider).
                        val supported = if (prefBrand.usesCatalogueAngles) {
                            boardRepository.getSupportedAnglesForLayout(prefLayoutId, prefBoardBrand)
                        } else emptyList()
                        val angleChips = BoardAnglePicker.chipsFor(prefBrand, prefLayoutId, supported)
                        // A board switch must also re-seed the angle from prefs
                        // (MoonBoard pin to 40°, fixed-angle gym wall) — keeping
                        // the previous board's in-memory angle would query at an
                        // angle the new board may not have at all. Then clamp to
                        // the nearest valid chip so we don't query an angle the
                        // board has zero climbs at.
                        val snappedAngle = BoardAnglePicker.clampAngle(prefAngle, angleChips)
                        _state.update { it.onBoardSwitch(
                            angle = snappedAngle,
                            layoutId = prefLayoutId,
                            boardBrand = prefBoardBrand,
                            angleChips = angleChips,
                        ) }
                        boardSwitchPending = false
                    } else if (BoardAnglePicker.awaitsCatalogueChips(
                            prefBrand, _state.value.filter.angleChips, brandHasCatalogue,
                        )
                    ) {
                        // The switch read no angles because the board's catalogue was not
                        // downloaded yet (Shiny Wall is opt-in). Read them once it is here, so the
                        // picker offers them without a restart and an angle the board lacks snaps
                        // to a real one. Persisted like a picked angle, so a later prefs re-seed
                        // and the other screens use it too. Once per board and catalogue revision.
                        val anglesKey = "$prefBoardBrand|$prefLayoutId|${syncManager.state.value.catalogueRevision}"
                        if (anglesKey != catalogueAnglesReadFor) {
                            val supported = boardRepository.getSupportedAnglesForLayout(prefLayoutId, prefBoardBrand)
                            catalogueAnglesReadFor = anglesKey
                            val chips = BoardAnglePicker.chipsFor(prefBrand, prefLayoutId, supported)
                            if (chips.isNotEmpty()) {
                                val angleBefore = _state.value.filter.angle
                                _state.update { it.withCatalogueAngles(prefBoardBrand, prefLayoutId, chips) }
                                if (_state.value.filter.angle != angleBefore) persistFilters()
                            }
                        }
                    }
                    // FEAT-031: placements are namespaced by board_brand; reload
                    // them (with the active brand) on a board change, not just
                    // once — otherwise an Aurora board reuses Kilter placements.
                    if (_state.value.placements.isEmpty() || needsBoardReload) {
                        // Scope to the active layout's sets (FEAT-031) — the
                        // unfiltered set mixes in other layouts/products (e.g.
                        // Tension TB2 holds bleeding onto the TB1 Full Wall).
                        val placements = PerfLogger.traceQuery("getPlacementsForLayout") {
                            boardRepository.getPlacementsForLayout(prefSizeId, prefLayoutId, prefBoardBrand)
                        }.associate { it.placementId.toInt() to it }
                        _state.update { it.copy(placements = placements) }
                        PerfLogger.milestone("BoardBrowserVM placements loaded (${placements.size})")
                    }
                    boardSizeReadFor = prefSizeId
                    if (needsBoardReload && !isMoonBoard) {
                        val boardSize = PerfLogger.traceQuery("getProductSize") {
                            boardRepository.getProductSize(prefSizeId, prefBoardBrand)
                        }
                        val boardImages = boardRepository.getBoardImages(prefSizeId, prefLayoutId, prefBoardBrand)
                        // Hold-set leg of the always-on fit filter: which of the
                        // layout's hold sets the configured size does NOT carry
                        // (e.g. Homewall Mainline lacks the Auxiliary set).
                        // Computed once per board-config change; 0 = filter off
                        // (no size configured / no set data — stay lenient).
                        val hsmMask = if (boardSize == null) 0L else HoldSetMask.excludedMask(
                            layoutSetIds = boardRepository.getHoldSetIdsForLayout(prefLayoutId, prefBoardBrand),
                            sizeSetIds = boardRepository.getHoldSetIdsForLayoutSize(prefLayoutId, prefSizeId, prefBoardBrand),
                        )
                        _state.update { it.copy(boardSize = boardSize, boardImages = boardImages, hsmExcludedMask = hsmMask) }
                    } else if (needsBoardReload) {
                        // MoonBoard: clear any stale Kilter board image/size so
                        // the browse list doesn't carry over Kilter geometry.
                        _state.update { it.copy(boardSize = null, boardImages = emptyList()) }
                    }
                    // A forced refresh follows a catalogue change. Deleting a board's
                    // data removes the product_sizes row the cached size came from;
                    // kept, its id made the fit filter reject every climb left —
                    // community climbs included — and the browser claimed the board
                    // had nothing at all. Without the row there is nothing to fit to.
                    if (force && !needsBoardReload && !isMoonBoard && _state.value.boardSize != null &&
                        boardRepository.getProductSize(prefSizeId, prefBoardBrand) == null
                    ) {
                        _state.update { it.copy(boardSize = null, hsmExcludedMask = 0L) }
                    }
                    if (isMoonBoard) {
                        // FEAT-049: MoonBoard's second axis is the user's OWNED
                        // hold sets, not a product size — there is no
                        // product_size row to derive it from. Recomputed here
                        // rather than cached across variants, so a 2019
                        // selection can never be applied to a 2017.
                        val variant = MoonBoardVariant.fromBoardSelection(prefLayoutId.toLong(), prefBrand)
                        val moonMask = moonBoardHsmMask(variant, syncManager.state.value.catalogueRevision)
                        if (moonMask != _state.value.hsmExcludedMask) {
                            _state.update { it.copy(hsmExcludedMask = moonMask) }
                        }
                    }
                }
                _state.update { it.copy(climbCount = count, hasBoardData = count > 0) }
                if ((countChanged || force || dataChanged || creatorDirty || setterFilterApplied || needsBoardReload) && count > 0) {
                    // dataChanged / creatorDirty re-run the SAME query the
                    // user was scrolled into (back from the climb detail /
                    // editor) — keep the loaded depth so the restored scroll
                    // position isn't clamped to page 1. Every other trigger
                    // changes the result set and resets to a single page.
                    val sameQueryRefresh = (dataChanged || creatorDirty) &&
                        !setterFilterApplied && !needsBoardReload
                    searchClimbs(preserveDepth = sameQueryRefresh)
                } else {
                    _state.update { it.copy(isLoading = false) }
                    if (count > 0 && logsDifferFromList()) searchClimbs(preserveDepth = true)
                }
                countChanged
            }
            if (changed) zoneManager.recompute()
        }
    }

    private fun persistFilters() {
        val f = _state.value.filter
        viewModelScope.safeLaunch(TAG) {
            userPreferences.setBoardFilters(
                angle = f.angle, minGrade = f.minGradeIndex, maxGrade = f.maxGradeIndex,
                minAscensionists = f.minAscensionists, sortField = f.sortField.name,
                sortDirection = f.sortDirection.name, statusFilter = serializeStatusFilter(f.statusFilter),
                climbType = f.climbTypeFilter.name, benchmarkOnly = f.benchmarkOnly,
                originFilter = f.originFilter.name,
                myClimbsOnly = f.myClimbsOnly,
                ungradedOnly = f.ungradedOnly,
                quantumRuleMask = f.quantumRuleMask,
                quantumOverlapFilter = f.quantumOverlapFilter.name,
            )
        }
    }

    // --- Slider state updates (visual feedback only, no DB query) ---

    fun setAngle(angle: Int) {
        val rounded = ((angle + 2) / 5) * 5
        _state.update { it.copy(filter = it.filter.copy(angle = rounded)) }
    }

    /** Set the angle to an exact value (no 5° slider snapping). Used by the
     *  discrete angle chips, whose values come straight from the board's real
     *  angle set and may be negative (e.g. Grasshopper -5°) — the slider's
     *  round-to-nearest-5 truncates toward zero and would mangle those. */
    fun setAngleExact(angle: Int) {
        _state.update { it.copy(filter = it.filter.copy(angle = angle)) }
    }

    fun setGradeRange(minIndex: Int, maxIndex: Int) {
        val min = minIndex.coerceIn(0, GradeConverter.MAX_INDEX)
        val max = maxIndex.coerceIn(0, GradeConverter.MAX_INDEX)
        _state.update { it.copy(filter = it.filter.copy(
            minGradeIndex = min.coerceAtMost(max),
            maxGradeIndex = max.coerceAtLeast(min)
        )) }
    }

    fun setMinAscensionists(count: Int) {
        _state.update { it.copy(filter = it.filter.copy(minAscensionists = count.coerceAtLeast(0))) }
    }

    /** Called when a slider is released — persist + search. */
    fun commitFilterChange() {
        persistFilters()
        searchClimbs()
    }

    fun updateSearchQuery(query: String) {
        _state.update { it.copy(filter = it.filter.copy(searchQuery = query)) }
        // Typing calls this per character. Cancelling the job cannot stop a
        // query SQLite is already running, so each keystroke queued a full
        // name scan behind the last one (Kilter on the Nokia: ~4 s each, the
        // final result after 20+ s). Wait for a short pause in typing first.
        searchClimbs(debounceMs = SEARCH_TYPING_DEBOUNCE_MS)
    }

    /** A new random order of the same matches: the list starts again at its top with other climbs. */
    fun reshuffle() {
        if (_state.value.filter.sortField != ClimbSortField.RANDOM) return
        invalidateRandomCache()
        searchClimbs(orderOnly = true)
    }

    fun updateSortField(field: ClimbSortField) {
        // Unconditional: a fresh RANDOM pick must re-roll even when RANDOM
        // is already selected, and leaving RANDOM frees the dead shuffle.
        invalidateRandomCache()
        _state.update {
            it.copy(
                filter = it.filter.copy(
                    sortField = field,
                    sortDirection = sortDirectionAfterFieldChange(
                        previous = it.filter.sortField,
                        next = field,
                        current = it.filter.sortDirection,
                    ),
                ),
            )
        }
        persistFilters()
        searchClimbs(orderOnly = true)
    }

    fun toggleSortDirection() {
        _state.update { s ->
            val next = if (s.filter.sortDirection == SortDirection.DESC) SortDirection.ASC else SortDirection.DESC
            s.copy(filter = s.filter.copy(sortDirection = next))
        }
        persistFilters()
        searchClimbs(orderOnly = true)
    }

    fun updateStatusFilter(statuses: Set<ClimbStatusFilter>) {
        if (_state.value.filter.statusFilter == statuses) return
        _state.update { it.copy(filter = it.filter.copy(statusFilter = statuses)) }
        persistFilters()
        searchClimbs()
    }

    /** Toggle one status bucket in/out of the multi-select status filter. */
    fun toggleStatusFilter(status: ClimbStatusFilter) {
        val current = _state.value.filter.statusFilter
        updateStatusFilter(if (status in current) current - status else current + status)
    }

    /** Reset every result-hiding browse filter to its default in one tap,
     *  keeping the board identity (brand / layout / angle / size — those
     *  define WHAT board is browsed, not a filter). Used by the zero-results
     *  empty state and the filter screen's "Zurücksetzen" action. Also
     *  resets the sort back to its default (ascensionists, descending). The
     *  hold filter is cleared via [clearHoldSelection], which also re-runs
     *  the search. [keepText] looks for the same text again without the filters. */
    fun clearAllBrowseFilters(keepText: Boolean = false) {
        // Leaving RANDOM sort must free the dead background shuffle, exactly
        // like an explicit sort pick (see updateSortField).
        invalidateRandomCache()
        _state.update { it.copy(filter = it.filter.withoutFilters(keepText)) }
        persistFilters()
        clearHoldSelection()
    }

    /** Manual catalogue load for the active board from the browser's
     *  "catalogue missing" empty state. Explicit user intent — the sync
     *  manager's manual path deliberately bypasses the WiFi auto-load gate. */
    fun loadActiveBoardCatalogue() {
        syncManager.loadBoardCatalogue(BoardBrand.fromWire(_state.value.filter.boardBrand))
    }

    /** Clear the status filter (the "Alle" chip) — empty set = no constraint. */
    fun clearStatusFilter() = updateStatusFilter(emptySet())

    fun updateClimbTypeFilter(filter: ClimbTypeFilter) {
        _state.update { it.copy(filter = it.filter.copy(climbTypeFilter = filter)) }
        persistFilters()
        searchClimbs()
    }

    fun updateBenchmarkFilter(enabled: Boolean) {
        _state.update { it.copy(filter = it.filter.copy(benchmarkOnly = enabled)) }
        persistFilters()
        searchClimbs()
    }

    fun updateOriginFilter(filter: OriginFilter) {
        _state.update { it.copy(filter = it.filter.copy(originFilter = filter)) }
        persistFilters()
        searchClimbs()
    }

    fun toggleQuantumRuleFilter(rule: QuantumRuleFilter) {
        if (BoardBrand.fromWire(_state.value.filter.boardBrand) != BoardBrand.QUANTUM) return
        toggleRouteTagBit(rule.bit)
    }

    fun toggleShinyWallTagFilter(tag: com.cruxcoach.domain.board.ShinyWallTag) {
        if (BoardBrand.fromWire(_state.value.filter.boardBrand) != BoardBrand.SHINYWALL) return
        toggleRouteTagBit(tag.bit)
    }

    private fun toggleRouteTagBit(bit: Long) {
        invalidateRandomCache()
        _state.update { state ->
            val current = state.filter.quantumRuleMask
            state.copy(filter = state.filter.copy(quantumRuleMask = current xor bit))
        }
        persistFilters()
        searchClimbs()
    }

    fun setQuantumOverlapFilter(filter: QuantumOverlapFilter) {
        if (BoardBrand.fromWire(_state.value.filter.boardBrand) != BoardBrand.QUANTUM) return
        if (_state.value.filter.quantumOverlapFilter == filter) return
        invalidateRandomCache()
        _state.update { it.copy(filter = it.filter.copy(quantumOverlapFilter = filter)) }
        persistFilters()
        searchClimbs()
    }

    /** "Eigene Climbs" toggle. Persisted alongside the other filter prefs so
     *  the user lands back on their filtered view across app restarts —
     *  fresh installs default to OFF (full catalog) via the BoardFilterSnapshot
     *  fallback, so a brand-new account never opens to an empty list. */
    fun updateMyClimbsFilter(enabled: Boolean) {
        _state.update { it.copy(filter = it.filter.copy(myClimbsOnly = enabled)) }
        persistFilters()
        searchClimbs()
    }

    /** "Nur unbewertete (Projekte)" toggle — when on, the browse list shows
     *  ONLY ungraded climbs and the grade slider is inert (see
     *  [BrowserFilterState.ungradedOnly]). */
    fun updateUngradedOnlyFilter(enabled: Boolean) {
        _state.update {
            it.copy(
                filter = if (enabled) {
                    // A climb without a grade has no ascents and is no benchmark: left on,
                    // either of these turned the mode into a guaranteed empty list.
                    it.filter.copy(ungradedOnly = true, minAscensionists = 0, benchmarkOnly = false)
                } else it.filter.copy(ungradedOnly = false),
            )
        }
        persistFilters()
        searchClimbs()
    }

    /** Counts the climbs the "without a grade" switch would show — see [BoardBrowserState.ungradedAvailable]. */
    fun refreshUngradedAvailable() {
        val f = _state.value.filter
        viewModelScope.safeLaunch(TAG) {
            val count = withContext(Dispatchers.IO) {
                boardRepository.countFilteredClimbs(
                    f.angle, f.layoutId, f.boardBrand, UNGRADED_ONLY_MIN_DIFF, UNGRADED_ONLY_MAX_DIFF,
                    0, f.climbTypeFilter, selProductSizeId = selSizeId(), hsmExcludedMask = hsmMask(),
                    showUngraded = true,
                )
            }
            val now = _state.value.filter
            if (now.angle == f.angle && now.layoutId == f.layoutId && now.boardBrand == f.boardBrand) {
                _state.update { it.copy(ungradedAvailable = count) }
            }
        }
    }

    /** The status sets at [angle]: cached, and read anew for another angle or
     *  after a log dropped the cache. */
    private suspend fun ensureStatusLoaded(angle: Int): StatusSets {
        statusSets?.takeIf { it.angle == angle }?.let { return it }
        val version = logsVersion
        val sent = PerfLogger.traceQuery("getUserSentClimbUuidsAtAngle") {
            boardRepository.canonicalizeClimbUuids(
                personalBoardRepo.getUserSentClimbUuidsAtAngle(angle.toLong())
            )
        }
        // The query keeps the two sets apart by logged uuid. A climb tried under one of its
        // aliases and sent under another is only the same climb after the mapping: sent wins.
        val attempted = PerfLogger.traceQuery("getUserAttemptedClimbUuidsAtAngle") {
            boardRepository.canonicalizeClimbUuids(
                personalBoardRepo.getUserAttemptedClimbUuidsAtAngle(angle.toLong())
            )
        } - sent
        PerfLogger.milestone("Status UUIDs loaded (angle=$angle, sent=${sent.size}, attempted=${attempted.size})")
        return StatusSets(angle, sent, attempted).also { if (version == logsVersion) statusSets = it }
    }

    /** The rows' own-log lookup at [angle] (#120): the status sets of that angle, shared with the status filter,
     *  plus the angles each climb was sent and tried at. Cached like the sets and dropped with them after a log. */
    private suspend fun ensureLogLookup(angle: Int): ClimbLogLookup {
        logLookup?.takeIf { it.angle == angle }?.let { return it }
        val version = logsVersion
        val status = ensureStatusLoaded(angle)
        val angles = logAnglesByClimb ?: PerfLogger.traceQuery("getUserSentAndTriedClimbAngles") {
            LogAngles(
                sent = logAnglesByCanonicalClimb(
                    personalBoardRepo.getUserSentClimbAngles(), boardRepository::canonicalizeClimbUuids,
                ),
                tried = logAnglesByCanonicalClimb(
                    personalBoardRepo.getUserTriedClimbAngles(), boardRepository::canonicalizeClimbUuids,
                ),
            )
        }.also { if (version == logsVersion) logAnglesByClimb = it }
        return ClimbLogLookup(angle, status.sent, status.attempted, angles.sent, angles.tried).also { if (version == logsVersion) logLookup = it }
    }

    /** [ensureLogLookup], or null when the logbook cannot be read: a row badge must never cost the list. */
    private suspend fun logLookupOrNull(angle: Int): ClimbLogLookup? = try {
        ensureLogLookup(angle)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Own log status unavailable at $angle°", e)
        null
    }

    /** When each climb was last logged at [angle] (a send or an attempt), by canonical uuid. Read anew for
     *  another angle, and for the first page of a list once a log may have changed ([lastClimbedStale]);
     *  the later pages of a list keep the dates its first page was put together with. */
    private suspend fun ensureLastClimbedLoaded(angle: Int, firstPage: Boolean): Map<String, String> {
        val cached = lastClimbedCache?.takeIf { it.angle == angle }
        if (cached != null && !(firstPage && lastClimbedStale)) return cached.byClimb
        // Cleared before the read: a log that lands while it runs marks the dates stale again.
        lastClimbedStale = false
        val byClimb = readLastClimbed(angle)
        PerfLogger.milestone("Last-climbed dates loaded (angle=$angle, climbs=${byClimb.size})")
        return byClimb.also { lastClimbedCache = LastClimbed(angle, it) }
    }

    private suspend fun readLastClimbed(angle: Int): Map<String, String> =
        PerfLogger.traceQuery("getUserLastClimbedAtAngle") {
            lastClimbedByCanonicalClimb(
                personalBoardRepo.getUserLastClimbedAtAngle(angle.toLong()),
                boardRepository::canonicalizeClimbUuids,
            )
        }

    /** Whether the logbook now says something else than the list on screen was put together with. Logging on a
     *  climb page announces itself (`statusDataChanged`). Deleting entries in the logbook or in the settings, and
     *  importing a logbook, do not: the list kept their badges, its status filter and its "last climbed" order. */
    private suspend fun logsDifferFromList(): Boolean {
        // A list still being read shows its logs only once it is there.
        searchJob?.join()
        val shown = _state.value
        val angle = shown.filter.angle
        // The list of another angle is being replaced, and its search reads the logs itself.
        if (shown.logLookup.angle != angle) return false
        val logs = logLookupOrNull(angle) ?: return false
        if (!logs.sameLogs(shown.logLookup)) return true
        if (shown.filter.sortField != ClimbSortField.LAST_CLIMBED) return false
        val sortedBy = lastClimbedCache?.takeIf { it.angle == angle } ?: return false
        return readLastClimbed(angle) != sortedBy.byClimb
    }

    /** The status sets [f] filters by: those of its angle, read only when a
     *  status is selected (without one, every status filter is a no-op). */
    private suspend fun statusSetsFor(f: BrowserFilterState): StatusSets =
        if (f.statusFilter.isEmpty()) StatusSets(f.angle, emptySet(), emptySet())
        else ensureStatusLoaded(f.angle)

    private suspend fun ensureHiddenLoaded() {
        if (!hiddenLoaded) {
            hiddenUuids = PerfLogger.traceQuery("getIgnoredClimbUuids") {
                boardRepository.canonicalizeClimbUuids(
                    personalBoardRepo.getIgnoredClimbUuids()
                )
            }
            hiddenLoaded = true
            PerfLogger.milestone("Ignored UUIDs loaded (hidden=${hiddenUuids.size})")
        }
    }

    /** Always-on ignore filter — drops climbs the user marked "ignored" so
     *  they never get suggested. Applied last in every fetchFiltered branch
     *  and to the random picker. No-op (returns the input) until the ignored
     *  set has loaded or when nothing is ignored. */
    private fun applyHiddenFilter(climbs: List<ClimbWithStats>): List<ClimbWithStats> =
        if (hiddenUuids.isEmpty()) climbs else climbs.filterNot { it.uuid in hiddenUuids }

    /** Client-side multi-select status filter (OR-union over the selected
     *  disjoint buckets) at the angle of [status]. Empty selection = no constraint. */
    private fun applyStatusFilter(
        climbs: List<ClimbWithStats>,
        statuses: Set<ClimbStatusFilter>,
        status: StatusSets,
    ): List<ClimbWithStats> {
        if (statuses.isEmpty()) return climbs
        return climbs.filter { status.statusOf(it.uuid) in statuses }
    }

    /** True when the selection can be served by a direct UUID query — a
     *  non-empty subset of {SENT, ATTEMPTED}. NEW is the unbounded complement
     *  of the logged sets, so any selection containing it must page-scan. */
    private fun isDirectUuidStatus(statuses: Set<ClimbStatusFilter>): Boolean =
        statuses.isNotEmpty() && ClimbStatusFilter.NEW !in statuses

    /** Union of the logged-UUID sets of [status]'s angle for a direct-UUID
     *  selection. The two sets are disjoint, so this is just their concatenation. */
    private fun directStatusUuids(statuses: Set<ClimbStatusFilter>, status: StatusSets): Set<String> {
        val out = HashSet<String>(status.sent.size + status.attempted.size)
        if (ClimbStatusFilter.SENT in statuses) out += status.sent
        if (ClimbStatusFilter.ATTEMPTED in statuses) out += status.attempted
        return out
    }

    private fun applyBenchmarkFilter(climbs: List<ClimbWithStats>, benchmarkOnly: Boolean): List<ClimbWithStats> {
        return if (benchmarkOnly) climbs.filter { it.benchmarkDifficulty > 0.0 } else climbs
    }

    private fun applyOriginFilter(climbs: List<ClimbWithStats>, filter: OriginFilter): List<ClimbWithStats> =
        BrowserOriginFilter.apply(climbs, filter)

    private fun applyQuantumRuleFilter(climbs: List<ClimbWithStats>, f: BrowserFilterState): List<ClimbWithStats> {
        val mask = if (BoardBrowsePolicy.usesRouteTagMask(BoardBrand.fromWire(f.boardBrand))) f.quantumRuleMask else 0L
        return if (mask == 0L) climbs else climbs.filter { (it.hsm and mask) == 0L }
    }

    private fun overlapIndex(f: BrowserFilterState): QuantumOverlapIndex? {
        val layers = _state.value.quantumLayers
        val effective = BoardBrowsePolicy.overlapFilter(
            BoardBrand.fromWire(f.boardBrand),
            f.quantumOverlapFilter,
            layers.litPlacements,
        )
        return if (effective.active) {
            QuantumOverlapIndex(layers.litPlacements, layers.complete)
        } else null
    }

    private val wallFitActive: Boolean get() = wallFit?.choice?.fitsOnly == true

    private fun observeWallFit() {
        viewModelScope.safeLaunch(TAG) {
            // The angle is stored with the filters: not before the stored ones are here.
            _state.first { filtersLoaded }
            combine(
                bleConnection.wallClimbs,
                bleConnection.wallChoice,
                _state.map { it.filter.boardBrand to it.filter.layoutId }.distinctUntilChanged(),
                // Which LEDs a climb takes hangs on both, so a change reads the wall again.
                combine(userPreferences.boardProductSizeId, userPreferences.moonBoardLedMode, ::Pair),
            ) { lit, choice, (brand, layoutId), wall ->
                val first = lit.firstOrNull()
                val here = first != null && WallClimbPages.several(lit, choice) &&
                    first.brand.wireValue == brand && first.layoutId == layoutId.toLong() &&
                    (first.productSizeId == null || first.productSizeId == wall.first.toLong())
                (if (here) lit to choice else null) to wall
            }.distinctUntilChanged().collectLatest { (shown, _) ->
                val before = wallFitActive
                // The wall has one angle, and what is added is climbed at it. The list follows
                // when the wall is tilted; a pick of the climber in the list stays until then.
                val angle = shown?.first?.first()?.angle?.takeIf { it != wallFit?.angle && it != _state.value.filter.angle }
                // The search that found the lit climb would leave the list empty.
                val query = _state.value.filter.searchQuery.trim()
                if (shown != null && wallFit == null && query.isNotEmpty() &&
                    shown.first.any { it.name.contains(query, ignoreCase = true) }
                ) {
                    _state.update { it.copy(filter = it.filter.copy(searchQuery = "")) }
                }
                _state.update {
                    it.copy(
                        wallFit = shown?.let { (lit, choice) ->
                            BrowserWallFit(on = choice.fitsOnly, color = WallClimbPages.nextColor(lit, choice)?.argb)
                        },
                    )
                }
                // A lamp changes the lit climbs and right after that the choice: one search for both.
                if (before && shown?.second?.fitsOnly == true) withContext(Dispatchers.IO) { delay(WALL_SETTLE_MS) }
                wallFit = shown?.let { (lit, choice) -> WallFit(lit, choice, wallBoards.board(lit.first().brand)) }
                showRowsAtOnce(before)
                if (angle != null) {
                    setAngleExact(angle)
                    commitFilterChange()
                } else if (before || wallFitActive) {
                    searchClimbs(preserveDepth = before && wallFitActive)
                }
            }
        }
    }

    /** The list from before the filter, for the moment it is taken away again. */
    private var rowsBeforeWallFit: Pair<BrowserFilterState, List<ClimbWithStats>>? = null

    /** "Fits beside" goes off: the list from before is there at once, the search brings it up to date. */
    private fun showRowsAtOnce(before: Boolean) {
        val s = _state.value
        when {
            before == wallFitActive -> Unit
            wallFitActive -> rowsBeforeWallFit = (s.filter to s.climbs).takeUnless { s.isLoading || s.isUpdating }
            else -> {
                rowsBeforeWallFit?.takeIf { it.first == s.filter }?.let { (_, rows) -> _state.update { it.copy(climbs = rows) } }
                rowsBeforeWallFit = null
            }
        }
    }

    fun toggleWallFit() = bleConnection.chooseOnWall(
        bleConnection.wallChoice.value.let { it.copy(fitsOnly = !it.fitsOnly) },
    )

    /** Only climbs the lamp would light beside the ones that stay, by the lamp's own rule. The plus sets the
     *  list to the wall's angle; if the climber picks another one, the lamp says why nothing fits. */
    private fun applyWallFit(climbs: List<ClimbWithStats>): List<ClimbWithStats> =
        wallFit?.takeIf { it.choice.fitsOnly }?.filter(climbs, boardRepository) ?: climbs

    /** The climb page swipes through what this list found. */
    private fun shareClimbsThatFit() {
        climbNavState.climbsThatFit.value = if (wallFitActive) _state.value.climbs.map { it.uuid } else emptyList()
    }

    private suspend fun applyQuantumOverlapFilter(
        all: List<ClimbWithStats>,
        f: BrowserFilterState,
    ): List<ClimbWithStats> {
        val climbs = applyWallFit(all)
        val index = overlapIndex(f) ?: return climbs
        val missingFrames = climbs.asSequence()
            .filter { it.frames.isBlank() }
            .map { it.uuid }
            .toSet()
        val hydratedFrames = boardRepository.getClimbFramesByUuids(missingFrames)
        return filterQuantumOverlapClimbs(
            climbs = climbs,
            hydratedFrames = hydratedFrames,
            index = index,
            filter = f.quantumOverlapFilter,
        )
    }

    private fun refreshQuantumLayers(layerState: BoardLayerState) {
        if (BoardBrand.fromWire(_state.value.filter.boardBrand) != BoardBrand.QUANTUM) {
            if (_state.value.quantumLayers != BrowserQuantumLayerState()) {
                _state.update { it.copy(quantumLayers = BrowserQuantumLayerState()) }
            }
            return
        }
        val next = layerState.toBrowserQuantumLayers()
        val previous = _state.value.quantumLayers
        if (previous.litPlacements == next.litPlacements &&
            previous.layerCount == next.layerCount &&
            previous.complete == next.complete
        ) return
        _state.update { it.copy(quantumLayers = next) }
        if (_state.value.filter.quantumOverlapFilter.active) searchClimbs()
    }

    private var firstContentReported = false

    /** Re-runs the browse query from page 0. [preserveDepth] is set by the
     *  same-query refresh after returning from the climb detail / editor:
     *  the list is refilled to the depth the user had already scrolled to
     *  (instead of truncating back to one page), so the restored scroll
     *  position survives while the status-dependent rows still update.
     *  [orderOnly]: the same climbs in another order, so their count stays or goes on. */
    fun searchClimbs(preserveDepth: Boolean = false, debounceMs: Long = 0L, orderOnly: Boolean = false) {
        if (!_state.value.hasBoardData) return

        if (!orderOnly || countedFilter != _state.value.filter.withoutOrder()) {
            countJob?.cancel()
            countedFilter = null
        }
        val requestGeneration = browseRequestGate.invalidate()
        val targetSize = if (preserveDepth) _state.value.climbs.size else 0
        searchJob?.cancel()
        searchJob = viewModelScope.safeLaunch(TAG) {
            if (debounceMs > 0) delay(debounceMs)
            val hasExisting = _state.value.climbs.isNotEmpty()
            _state.update { it.copy(
                isLoading = !hasExisting,
                isLoadingMore = hasExisting,
                isUpdating = hasExisting,
                filteredCount = if (countedFilter == null) -1 else it.filteredCount,
                error = null
            ) }
            try {
                // The rows of the search before stay until the new ones are here. None of them may be one
                // that does not fit: it would be tapped.
                if (hasExisting && wallFitActive) {
                    val fitting = withContext(Dispatchers.IO) { applyWallFit(_state.value.climbs) }
                    if (!browseRequestGate.accepts(requestGeneration)) return@safeLaunch
                    _state.update { it.copy(climbs = fitting, isLoading = fitting.isEmpty(), isUpdating = fitting.isNotEmpty()) }
                }
                val filter = _state.value.filter
                val (rowLog, page) = withContext(Dispatchers.IO) {
                    // The rows show the climber's own log at this angle with or without a status
                    // filter (#120); the filter reads the same cached status sets.
                    val lookup = logLookupOrNull(filter.angle)
                    ensureHiddenLoaded()
                    lookup to PerfLogger.traceQuery("searchClimbs.fetchFiltered") {
                        refillBrowsePages(targetSize) { offset -> fetchFiltered(filter, dbOffset = offset) }
                    }
                }
                val (results, newDbOffset, dbExhausted) = page
                if (!browseRequestGate.accepts(requestGeneration)) return@safeLaunch
                // Show results IMMEDIATELY — don't block on count query
                _state.update { it.copy(
                    isLoading = false,
                    isLoadingMore = false,
                    isUpdating = false,
                    climbs = results,
                    dbOffset = newDbOffset,
                    canLoadMore = !dbExhausted,
                    logLookup = rowLog ?: ClimbLogLookup.EMPTY,
                ) }
                shareClimbsThatFit()
                // Signal first meaningful content
                if (!firstContentReported && results.isNotEmpty()) {
                    firstContentReported = true
                    PerfLogger.milestone("FIRST CONTENT: ${results.size} climbs loaded")
                    PerfLogger.logMemory("first-content")
                    PerfLogger.reportStartupTimeline()
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                _state.update { it.copy(isLoading = false, isLoadingMore = false, isUpdating = false, error = e.message) }
            }
        }
    }

    /**
     * Exact totals are useful on the filter screen, but counting a large
     * catalogue can monopolize SQLDelight's Android connection for seconds on
     * slower flash storage.  Keep it off the initial browse path and debounce
     * it while the user is adjusting filters.
     */
    fun requestFilteredCount() {
        val filter = _state.value.filter.withoutOrder()
        if (_state.value.filteredCount >= 0 || _state.value.isLoading || _state.value.isLoadingMore) return
        if (countJob?.isActive == true && countedFilter == filter) return
        countJob?.cancel()
        countedFilter = filter
        countJob = viewModelScope.safeLaunch(TAG) {
            delay(750)
            val snapshot = _state.value
            // How many of a whole catalogue fit beside the lit climbs would take minutes to count.
            if (wallFitActive && snapshot.canLoadMore) return@safeLaunch
            val count = if (!snapshot.canLoadMore) snapshot.climbs.size.toLong() else {
                withContext(Dispatchers.IO) { resolveCount(filter) }
            }
            if (countedFilter == filter && _state.value.filter.withoutOrder() == filter) {
                _state.update { it.copy(
                    filteredCount = count,
                    quantumLayers = if (filter.quantumOverlapFilter.active) {
                        it.quantumLayers.copy(matchCount = count)
                    } else it.quantumLayers,
                ) }
            }
        }
    }

    /** Counts in SQL where the list is what the query finds, less the climbs that are hidden or have
     *  another status. Those are few and known by uuid: paging through a large catalogue to leave
     *  them out took minutes. All other restrictions are counted through the browse pipeline. */
    private suspend fun resolveCount(filter: BrowserFilterState): Long {
        ensureHiddenLoaded()
        val status = statusSetsFor(filter)
        val fromQuery = !isDirectUuidStatus(filter.statusFilter) &&
            filter.originFilter == OriginFilter.ALL && !filter.myClimbsOnly &&
            !_state.value.holdSearch.holdFilterActive &&
            !filter.quantumOverlapFilter.active
        if (fromQuery) {
            val found = applyBenchmarkFilter(
                loggedBrowseMatches(filter, hiddenUuids + status.sent + status.attempted), filter.benchmarkOnly,
            )
            val shown = applyHiddenFilter(applyStatusFilter(found, filter.statusFilter, status))
            return fetchDbCount(filter) - (found.size - shown.size)
        }

        // Counting must not reroll or mutate the random browse cache.
        val ordered = filter.copy(sortField = ClimbSortField.NAME, sortDirection = SortDirection.ASC)
        return countBrowseMatches { offset -> fetchFiltered(ordered, offset, pageSize = 500) }
    }

    fun loadMore() {
        val s = _state.value
        if (!s.hasBoardData || s.isLoading || s.isLoadingMore || !s.canLoadMore) return
        val requestGeneration = browseRequestGate.current()

        _state.update { it.copy(isLoadingMore = true) }
        viewModelScope.safeLaunch(TAG) {
            try {
                val (nextFiltered, newDbOffset, dbExhausted) = withContext(Dispatchers.IO) {
                    fetchFiltered(s.filter, dbOffset = s.dbOffset)
                }
                if (!browseRequestGate.accepts(requestGeneration)) return@safeLaunch
                _state.update { it.copy(
                    isLoadingMore = false,
                    climbs = mergeBrowseClimbs(it.climbs, nextFiltered),
                    dbOffset = newDbOffset,
                    canLoadMore = !dbExhausted
                ) }
                shareClimbsThatFit()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                if (browseRequestGate.accepts(requestGeneration)) {
                    _state.update { it.copy(isLoadingMore = false, error = e.message) }
                }
            }
        }
    }

    /**
     * Fetches DB pages until PAGE_SIZE filtered results are collected, scan limit
     * reached, or DB exhausted. Returns (filteredResults, newDbOffset, dbExhausted).
     *
     * For SENT/ATTEMPTED: queries climb_browse directly by UUID set (small, fast).
     * For ALL/NEW/UNSENT: page-scans (high hit rate, most climbs match).
     */
    private suspend fun fetchFiltered(f: BrowserFilterState, dbOffset: Int, pageSize: Int = PAGE_SIZE): Triple<List<ClimbWithStats>, Int, Boolean> {
        // Status buckets of this filter's angle (status is per climb AND angle).
        val status = statusSetsFor(f)
        // The climber's own log dates, which only the "last climbed" order sorts by.
        val lastClimbed =
            if (f.sortField == ClimbSortField.LAST_CLIMBED) ensureLastClimbedLoaded(f.angle, firstPage = dbOffset == 0)
            else emptyMap()
        // MY-CLIMBS FILTER: short-circuit the paginated browse path. We pull
        // every climb authored by the local pubkey on this layout in one
        // call and apply remaining filters client-side. Drafts (source=
        // 'local') saved at any angle stay visible regardless of the
        // current angle slider. dbExhausted=true on first page so the
        // infinite-scroll trigger doesn't keep firing.
        if (f.myClimbsOnly) {
            if (dbOffset > 0) return Triple(emptyList(), dbOffset, true)
            val pubkey = runCatching { nostrSigner.getPublicKeyHex() }.getOrNull()
            if (pubkey.isNullOrBlank()) return Triple(emptyList(), 0, true)
            val all = boardRepository.getOwnClimbsForBrowse(pubkey, f.layoutId, f.angle, f.boardBrand)
            val searched = applyHoldFilterByFrames(all.matchingBrowseText(f.searchQuery))
            val statusFiltered = applyStatusFilter(searched, f.statusFilter, status)
            val benchFiltered = applyBenchmarkFilter(statusFiltered, f.benchmarkOnly)
            val originFiltered = applyQuantumRuleFilter(applyOriginFilter(benchFiltered, f.originFilter), f)
            val sorted = sortInKotlin(
                applyQuantumOverlapFilter(applyHiddenFilter(originFiltered), f),
                f.sortField, f.sortDirection, lastClimbed,
            )
            return completeBrowseResults(sorted)
        }

        // CRUXCOACH ORIGIN FILTER: short-circuit pagination. The default
        // browse path fetches PAGE_SIZE rows from a 190K-row Kilter
        // catalogue and post-filters down to cruxcoach-side climbs;
        // a community climb without sends (quality_average = NULL)
        // sorts to the end of the unconstrained query and effectively
        // disappears from the visible top pages. Pull the entire
        // cruxcoach-side set in one query (small total — community
        // climbs scale into the low thousands at most), then sort
        // client-side just like the my-climbs branch above.
        if (f.originFilter == OriginFilter.CRUXCOACH) {
            if (dbOffset > 0) return Triple(emptyList(), dbOffset, true)
            val gb = gradeBounds(f)
            val all = boardRepository.getCruxCoachClimbs(
                f.layoutId, f.boardBrand, f.angle, gb.minDiff, gb.maxDiff, f.minAscensionists, f.climbTypeFilter,
                selProductSizeId = selSizeId(), hsmExcludedMask = hsmMask(), showUngraded = gb.showUngraded
            )
            val searched = applyHoldFilterByFrames(all.matchingBrowseText(f.searchQuery))
            val statusFiltered = applyStatusFilter(searched, f.statusFilter, status)
            val benchFiltered = applyBenchmarkFilter(statusFiltered, f.benchmarkOnly)
            val sorted = sortInKotlin(
                applyQuantumOverlapFilter(
                    applyHiddenFilter(applyQuantumRuleFilter(benchFiltered, f)), f,
                ),
                f.sortField, f.sortDirection, lastClimbed,
            )
            return completeBrowseResults(sorted)
        }

        // BOARDSESH ORIGIN FILTER: same short-circuit as CRUXCOACH above.
        // BoardSesh-imported climbs have quality_average=NULL and 0 sends,
        // so the paginated browse path sorts them past the visible pages of
        // the 190K-row catalogue and they vanish. Pull the whole boardsesh
        // set (a couple hundred rows) in one query and sort client-side.
        if (f.originFilter == OriginFilter.BOARDSESH) {
            if (dbOffset > 0) return Triple(emptyList(), dbOffset, true)
            val gb = gradeBounds(f)
            // BoardSesh imports are inherently ungraded — selecting the
            // provenance chip IS the explicit opt-in, so the IS NULL escape
            // stays on unconditionally here (in normal mode: graded imports
            // within the slider range + all ungraded ones; in ungraded-only
            // mode the impossible range leaves exactly the ungraded set).
            val all = boardRepository.getBoardSeshClimbs(
                f.layoutId, f.boardBrand, f.angle, gb.minDiff, gb.maxDiff, f.minAscensionists, f.climbTypeFilter,
                selProductSizeId = selSizeId(), hsmExcludedMask = hsmMask(), showUngraded = true
            )
            val searched = applyHoldFilterByFrames(all.matchingBrowseText(f.searchQuery))
            val statusFiltered = applyStatusFilter(searched, f.statusFilter, status)
            val benchFiltered = applyBenchmarkFilter(statusFiltered, f.benchmarkOnly)
            val sorted = sortInKotlin(
                applyQuantumOverlapFilter(
                    applyHiddenFilter(applyQuantumRuleFilter(benchFiltered, f)), f,
                ),
                f.sortField, f.sortDirection, lastClimbed,
            )
            return completeBrowseResults(sorted)
        }

        // Exact eWalls/Quantum provenance filtering must happen before
        // pagination. This whole-set is small (~5.7k) and prevents future
        // community climbs from inflating the visible official count.
        if (f.originFilter == OriginFilter.KILTER &&
            BoardBrand.fromWire(f.boardBrand) == BoardBrand.QUANTUM
        ) {
            if (dbOffset > 0) return Triple(emptyList(), dbOffset, true)
            val gb = gradeBounds(f)
            val all = boardRepository.getQuantumOfficialClimbs(
                f.layoutId, f.angle, gb.minDiff, gb.maxDiff, f.minAscensionists,
                f.climbTypeFilter, hsmExcludedMask = hsmMask(), showUngraded = gb.showUngraded,
            )
            val nameFiltered = all.matchingBrowseText(f.searchQuery)
            val hs = _state.value.holdSearch
            val holdFiltered = if (hs.holdFilterActive) {
                nameFiltered.filter { it.uuid in hs.holdFilterUuids }
            } else nameFiltered
            val statusFiltered = applyStatusFilter(holdFiltered, f.statusFilter, status)
            val sorted = sortInKotlin(
                applyQuantumOverlapFilter(applyHiddenFilter(statusFiltered), f),
                f.sortField, f.sortDirection, lastClimbed,
            )
            // The query intentionally returned the complete official set; do
            // not truncate it and then advertise a continuation that cannot
            // page the already-consumed Kotlin list.
            return completeBrowseResults(sorted)
        }

        // HOLD FILTER: direct UUID query with hold-matched UUIDs
        val hs = _state.value.holdSearch
        if (hs.holdFilterActive) {
            if (hs.holdFilterUuids.isEmpty()) return Triple(emptyList(), 0, true)
            if (dbOffset > 0) return Triple(emptyList(), dbOffset, true)
            // getClimbsByUuids carries the plain range predicate (no
            // :showUngraded escape): in ungraded-only mode the impossible
            // range yields no rows — logically right, a range-only query
            // can never represent "unknown grade".
            val gb = gradeBounds(f)
            val all = boardRepository.getClimbsByUuids(
                hs.holdFilterUuids, f.angle, f.layoutId, f.boardBrand, gb.minDiff, gb.maxDiff, f.minAscensionists, f.climbTypeFilter
            ).matchingBrowseText(f.searchQuery)
            val filtered = applyQuantumRuleFilter(applyOriginFilter(applyBenchmarkFilter(applyStatusFilter(all, f.statusFilter, status), f.benchmarkOnly), f.originFilter), f)
            val sorted = sortInKotlin(
                applyQuantumOverlapFilter(applyHiddenFilter(filtered), f),
                f.sortField, f.sortDirection, lastClimbed,
            )
            return completeBrowseResults(sorted)
        }

        // DIRECT-UUID statuses (non-empty subset of {SENT, ATTEMPTED}): query
        // the union of the relevant logged-UUID sets directly — no page scan.
        // The sets are disjoint, so the union needs no dedup and the count is
        // exact (sorted.size).
        if (isDirectUuidStatus(f.statusFilter)) {
            val uuids = directStatusUuids(f.statusFilter, status)
            if (uuids.isEmpty()) return Triple(emptyList(), 0, true)
            if (dbOffset > 0) return Triple(emptyList(), dbOffset, true)
            val gb = gradeBounds(f)
            val all = boardRepository.getClimbsByUuids(
                uuids, f.angle, f.layoutId, f.boardBrand, gb.minDiff, gb.maxDiff, f.minAscensionists, f.climbTypeFilter
            ).matchingBrowseText(f.searchQuery)
            val filtered = applyQuantumRuleFilter(applyOriginFilter(applyBenchmarkFilter(all, f.benchmarkOnly), f.originFilter), f)
            val sorted = sortInKotlin(
                applyQuantumOverlapFilter(applyHiddenFilter(filtered), f),
                f.sortField, f.sortDirection, lastClimbed,
            )
            return completeBrowseResults(sorted)
        }

        // LAST CLIMBED: the dates are in the logbook, not in the catalogue, so no query pages in this order.
        // The list is the logged climbs of the match set (a short uuid query) and the never logged ones,
        // paged by their sends. Reached with no status selected or with a selection that includes NEW;
        // the whole-set branches above have sorted theirs already.
        if (f.sortField == ClimbSortField.LAST_CLIMBED) {
            val bySends = f.copy(sortField = ClimbSortField.ASCENSIONISTS, sortDirection = SortDirection.DESC)
            return lastClimbedBrowsePage(
                dbOffset = dbOffset,
                pageSize = pageSize,
                maxScanPages = MAX_STATUS_SCAN_PAGES,
                // The rows this order drops from a scanned page are the logged climbs. Allowing that many
                // rows more keeps a climber who logged the whole popular end of a filter from an empty step.
                maxScanPagesWhileEmpty = MAX_STATUS_SCAN_PAGES + (lastClimbed.size + pageSize - 1) / pageSize,
                direction = f.sortDirection,
                logged = {
                    val rows = loggedBrowseMatches(f, lastClimbed.keys)
                    sortInKotlin(
                        applyClientFilters(applyStatusFilter(rows, f.statusFilter, status), f),
                        f.sortField, f.sortDirection, lastClimbed,
                    )
                },
                scanPage = { offset -> fetchPage(bySends, offset, pageSize) },
                keepNeverLogged = { page -> applyClientFilters(page.filterNot { it.uuid in lastClimbed }, f) },
            )
        }

        // ALLE (empty selection): no client-side status filtering (benchmark/origin only)
        if (f.statusFilter.isEmpty()) {
            val collected = mutableListOf<ClimbWithStats>()
            var offset = dbOffset
            val fitting = wallFitActive
            // Beside lit climbs a page can hold few that fit or none: read on, an empty list loads no
            // more. One large page costs hardly more than a small one; random pages have a fixed size.
            val dbPage = if (fitting && f.sortField != ClimbSortField.RANDOM) pageSize * 2 else pageSize
            repeat(if (fitting) MAX_STATUS_SCAN_PAGES else 1) {
                currentCoroutineContext().ensureActive()
                val rawPage = fetchPage(f, offset, dbPage)
                offset += rawPage.size
                collected += applyQuantumOverlapFilter(
                    applyHiddenFilter(
                        applyQuantumRuleFilter(
                            applyOriginFilter(applyBenchmarkFilter(rawPage, f.benchmarkOnly), f.originFilter), f,
                        ),
                    ),
                    f,
                )
                if (rawPage.size < dbPage) return Triple(collected, offset, true)
                if (collected.size >= WALL_FIT_SCREENFUL) return Triple(collected, offset, false)
            }
            return Triple(collected, offset, false)
        }

        // Selection includes NEW (the unbounded complement of the logged sets):
        // page-scan with client-side filtering (high hit rate — most climbs are new)
        val collected = mutableListOf<ClimbWithStats>()
        var currentOffset = dbOffset
        repeat(MAX_STATUS_SCAN_PAGES) {
            currentCoroutineContext().ensureActive()
            val page = fetchPage(f, currentOffset, pageSize)
            if (page.isEmpty()) return Triple(collected, currentOffset, true)
            currentOffset += page.size
            collected.addAll(
                applyQuantumOverlapFilter(
                    applyHiddenFilter(
                        applyQuantumRuleFilter(
                            applyOriginFilter(
                                applyBenchmarkFilter(
                                    applyStatusFilter(page, f.statusFilter, status), f.benchmarkOnly,
                                ),
                                f.originFilter,
                            ),
                            f,
                        ),
                    ),
                    f,
                ),
            )
            // Return EVERYTHING collected, not collected.take(PAGE_SIZE):
            // currentOffset has already advanced past the source rows of any
            // overflow, so truncating here would drop those climbs forever
            // (loadMore resumes from currentOffset). Callers tolerate
            // >PAGE_SIZE results (searchClimbs assigns, loadMore appends).
            if (collected.size >= pageSize) return Triple(collected, currentOffset, false)
            if (page.size < pageSize) return Triple(collected, currentOffset, true)
        }
        // Scan cap hit mid-DB: a continuation, not exhaustion — deeper pages
        // may still match. dbExhausted=false keeps infinite scroll alive (the
        // near-bottom trigger re-fires loadMore, which resumes the scan at
        // currentOffset); the true end is reported by the in-loop checks.
        return Triple(collected, currentOffset, false)
    }

    /** The client-side filters every paged row passes besides its status — benchmark, origin, Quantum
     *  rules, ignored climbs, Quantum overlap — in the order the paged branches apply them. */
    private suspend fun applyClientFilters(
        climbs: List<ClimbWithStats>,
        f: BrowserFilterState,
    ): List<ClimbWithStats> =
        applyQuantumOverlapFilter(
            applyHiddenFilter(
                applyQuantumRuleFilter(
                    applyOriginFilter(applyBenchmarkFilter(climbs, f.benchmarkOnly), f.originFilter), f,
                ),
            ),
            f,
        )

    /** The rows of [f]'s match set that are among [uuids] — the logged climbs — from the query the list
     *  itself is paged with ([fetchPage]): the name search while a query is typed, the browse filter
     *  otherwise. */
    private fun loggedBrowseMatches(f: BrowserFilterState, uuids: Set<String>): List<ClimbWithStats> {
        if (uuids.isEmpty()) return emptyList()
        return if (f.searchQuery.isNotBlank()) {
            PerfLogger.traceQuery("getSearchMatchesAmongUuids(${uuids.size})") {
                boardRepository.getSearchMatchesAmongUuids(
                    uuids, f.searchQuery, f.angle, f.layoutId, f.boardBrand, f.climbTypeFilter,
                    selProductSizeId = selSizeId(), hsmExcludedMask = hsmMask(),
                    grades = searchGrades(f), minAscensionists = f.minAscensionists,
                )
            }
        } else {
            val gb = gradeBounds(f)
            PerfLogger.traceQuery("getBrowseMatchesAmongUuids(${uuids.size})") {
                boardRepository.getBrowseMatchesAmongUuids(
                    uuids, f.angle, f.layoutId, f.boardBrand, gb.minDiff, gb.maxDiff, f.minAscensionists,
                    f.climbTypeFilter, selProductSizeId = selSizeId(), hsmExcludedMask = hsmMask(),
                    showUngraded = gb.showUngraded,
                )
            }
        }
    }

    private fun sortInKotlin(
        climbs: List<ClimbWithStats>, field: ClimbSortField, dir: SortDirection,
        lastClimbed: Map<String, String> = emptyMap(),
    ): List<ClimbWithStats> = boardBrowserSortInKotlin(climbs, field, dir, lastClimbed)

    // Selected board's product_size_id (0 = none configured → the
    // "fits my board" SQL predicate is inert). Same edge-box rule the
    // map / canRenderClimbOnSize use, so browser ⇄ map stay consistent.
    private fun selSizeId(): Int {
        val brand = BoardBrand.fromWire(_state.value.filter.boardBrand)
        return BoardBrowsePolicy.productSizeId(brand, _state.value.boardSize?.id?.toInt() ?: 0)
    }

    // Hold-set leg of the same always-on filter (hsm bitmask, see
    // HoldSetMask). 0 = inert, exactly like selSizeId()'s 0 sentinel.
    private fun hsmMask(): Long {
        val state = _state.value
        return BoardBrowsePolicy.exclusionMask(
            BoardBrand.fromWire(state.filter.boardBrand),
            state.hsmExcludedMask,
            state.filter.quantumRuleMask,
        )
    }

    // FEAT-049 hold-set mask for the active MoonBoard variant. Memoised — see
    // MoonBoardMaskCache for why that is not an optimisation but a
    // requirement.
    private val moonBoardMaskCache = MoonBoardMaskCache()

    /**
     * The exclusion mask for [variant] given the user's mounted hold sets, or
     * 0 while the catalogue cannot support the filter.
     *
     * Until a chunk with a populated `hsm` arrives, every MoonBoard row still
     * carries 0 and `(0 & mask) = 0` passes everything — the filter would be
     * silently ineffective rather than wrong. The picker is disabled behind
     * the same probe, so the two never disagree.
     */
    private suspend fun moonBoardHsmMask(variant: MoonBoardVariant?, catalogueRevision: Int): Long =
        moonBoardMaskCache.maskFor(
            variant = variant,
            ownedSetIds = variant?.let { userPreferences.getMoonBoardHoldSets(it) }.orEmpty(),
            catalogueRevision = catalogueRevision,
        ) {
            PerfLogger.traceQuery("hasMoonBoardHoldSetMask") {
                boardRepository.hasMoonBoardHoldSetMask()
            }
        }

    private suspend fun fetchPage(f: BrowserFilterState, offset: Int, pageSize: Int = PAGE_SIZE): List<ClimbWithStats> {
        Log.i(
            TAG,
            "browse page query start (brand=${f.boardBrand}, layout=${f.layoutId}, angle=${f.angle}, " +
                "sort=${f.sortField}/${f.sortDirection}, offset=$offset, search=${f.searchQuery.isNotBlank()})",
        )
        if (f.sortField == ClimbSortField.RANDOM) {
            return fetchRandomPage(f, offset)
        }
        return if (f.searchQuery.isNotBlank()) {
            PerfLogger.traceQuery("searchClimbsByName(offset=$offset)") {
                boardRepository.searchClimbsByName(f.searchQuery, f.angle, f.layoutId, f.boardBrand, f.sortField, f.sortDirection, pageSize, offset, f.climbTypeFilter, selProductSizeId = selSizeId(), hsmExcludedMask = hsmMask(), grades = searchGrades(f), minAscensionists = f.minAscensionists)
            }
        } else {
            val gb = gradeBounds(f)
            PerfLogger.traceQuery("searchClimbsSorted(offset=$offset)") {
                boardRepository.searchClimbsSorted(f.angle, f.layoutId, f.boardBrand, gb.minDiff, gb.maxDiff, f.minAscensionists, f.sortField, f.sortDirection, pageSize, offset, f.climbTypeFilter, selProductSizeId = selSizeId(), hsmExcludedMask = hsmMask(), showUngraded = gb.showUngraded)
            }
        }
    }

    // RANDOM browse mode. Page 1: a fast SQL random sample,
    // served immediately so the list never blocks on the full enumeration.
    // Pages 2+: a single Kotlin shuffle of every *other* matching UUID,
    // built in the background (randomCacheJob) and awaited only when the
    // user actually scrolls past page 1. Excluding page 1's UUIDs from the
    // shuffle is what makes the combined scroll duplicate- and gap-free.
    // getClimbsByUuids does not preserve input order, so we re-key by uuid.
    private suspend fun fetchRandomPage(f: BrowserFilterState, offset: Int): List<ClimbWithStats> {
        val gb = gradeBounds(f)
        val minDiff = gb.minDiff
        val maxDiff = gb.maxDiff
        val sel = selSizeId()
        val hm = hsmMask()
        val su = gb.showUngraded
        // boardBrand must be part of the key: layout ids collide across brands
        // (every board's Original layout is id 1) and sel can be 0 on both
        // sides of a board switch (MoonBoard / not-yet-imported catalogue), so
        // an angle|layout|sel-identical switch would otherwise serve the
        // previous brand's cached page-1 + shuffle. hm (hold-set mask) changes
        // the match set the same way sel does, so it is keyed too; ditto su +
        // the bounds, which together also encode the ungraded-only mode (it
        // swaps the result set to exactly the NULL-grade rows, so toggling it
        // must re-roll the shuffle).
        val key = "${f.boardBrand}|${f.angle}|${f.layoutId}|$minDiff|$maxDiff|${f.minAscensionists}|${f.climbTypeFilter}|$sel|$hm|$su|${f.searchQuery}"

        if (key != randomKey) {
            randomKey = key
            randomPage1 = null
            randomCacheJob?.cancel()
            randomCacheJob = null
        }

        if (offset == 0) {
            randomPage1?.let { return it }
            Log.i(TAG, "random page 1 query start")
            val page1 = PerfLogger.traceQuery("randomPage1(sql)") {
                if (f.searchQuery.isNotBlank()) {
                    boardRepository.searchClimbsByName(
                        f.searchQuery, f.angle, f.layoutId, f.boardBrand,
                        ClimbSortField.RANDOM, SortDirection.DESC, PAGE_SIZE, 0,
                        f.climbTypeFilter, selProductSizeId = sel, hsmExcludedMask = hm,
                        grades = searchGrades(f), minAscensionists = f.minAscensionists,
                    )
                } else boardRepository.searchClimbsSorted(
                    f.angle, f.layoutId, f.boardBrand, minDiff, maxDiff, f.minAscensionists,
                    ClimbSortField.RANDOM, SortDirection.DESC, PAGE_SIZE, 0,
                    f.climbTypeFilter, selProductSizeId = sel, hsmExcludedMask = hm, showUngraded = su
                )
            }
            Log.i(TAG, "random page 1 query done (${page1.size} climbs, key=$key)")
            randomPage1 = page1
            // The full-shuffle background load (getAllBrowseMatchingUuids — ~20s
            // over the big Kilter set, the single biggest board-DB hog on cold
            // start) is NOT started here. It only feeds pages 2+, so it is built
            // lazily on the first scroll past page 1 (below); most sessions never
            // scroll that far. Page 1 itself is a fresh SQL ORDER BY RANDOM()
            // sample of the WHOLE filtered set, so it stays fully random either way.
            return page1
        }

        // Pages 2+ index into the background shuffle, which sits "after" page 1.
        // Build that shuffle lazily on the first page-2 request (deferred from
        // page 1) and reuse it thereafter; excluding page 1's uuids keeps pages
        // 2+ duplicate-free. await() blocks only until the bg job finishes.
        if (randomCacheJob == null) {
            val page1Uuids = randomPage1?.mapTo(HashSet()) { it.uuid } ?: emptySet()
            randomCacheJob = viewModelScope.async(Dispatchers.IO) {
                val all = PerfLogger.traceQuery("randomUuids(bg load)") {
                    if (f.searchQuery.isNotBlank()) {
                        boardRepository.getAllSearchMatchingUuids(
                            f.searchQuery, f.angle, f.layoutId, f.boardBrand,
                            f.climbTypeFilter, selProductSizeId = sel, hsmExcludedMask = hm,
                            grades = searchGrades(f), minAscensionists = f.minAscensionists,
                        )
                    } else boardRepository.getAllBrowseMatchingUuids(
                        f.angle, f.layoutId, f.boardBrand, minDiff, maxDiff, f.minAscensionists,
                        f.climbTypeFilter, selProductSizeId = sel, hsmExcludedMask = hm, showUngraded = su
                    )
                }
                val rest = all.distinct().filterNot { it in page1Uuids }.shuffled(Random.Default)
                Log.i("BoardBrowserVM", "random sort: bg shuffle ready (lazy), ${rest.size} climbs after page 1")
                rest
            }
        }
        val cache = randomCacheJob?.await() ?: return emptyList()
        val cacheIdx = offset - (randomPage1?.size ?: 0)
        if (cacheIdx < 0 || cacheIdx >= cache.size) return emptyList()
        val slice = cache.subList(cacheIdx, minOf(cacheIdx + PAGE_SIZE, cache.size))
        val climbs = PerfLogger.traceQuery("randomPage(uuid×${slice.size})") {
            boardRepository.getClimbsByUuids(slice, f.angle)
        }
        val byUuid = climbs.associateBy { it.uuid }
        return slice.mapNotNull { byUuid[it] }
    }

    private fun fetchDbCount(f: BrowserFilterState): Long {
        return PerfLogger.traceQuery("fetchDbCount") {
            if (f.searchQuery.isNotBlank()) {
                if (f.benchmarkOnly) boardRepository.countBenchmarkSearchClimbs(f.searchQuery, f.angle, f.layoutId, f.boardBrand, f.climbTypeFilter, selProductSizeId = selSizeId(), hsmExcludedMask = hsmMask(), grades = searchGrades(f), minAscensionists = f.minAscensionists)
                else boardRepository.countSearchClimbs(f.searchQuery, f.angle, f.layoutId, f.boardBrand, f.climbTypeFilter, selProductSizeId = selSizeId(), hsmExcludedMask = hsmMask(), grades = searchGrades(f), minAscensionists = f.minAscensionists)
            } else {
                val gb = gradeBounds(f)
                if (f.benchmarkOnly) boardRepository.countBenchmarkFilteredClimbs(f.angle, f.layoutId, f.boardBrand, gb.minDiff, gb.maxDiff, f.minAscensionists, f.climbTypeFilter, selProductSizeId = selSizeId(), hsmExcludedMask = hsmMask(), showUngraded = gb.showUngraded)
                else boardRepository.countFilteredClimbs(f.angle, f.layoutId, f.boardBrand, gb.minDiff, gb.maxDiff, f.minAscensionists, f.climbTypeFilter, selProductSizeId = selSizeId(), hsmExcludedMask = hsmMask(), showUngraded = gb.showUngraded)
            }
        }
    }

    // --- Random climb ---

    data class RandomClimbEvent(val uuid: String, val id: Int)

    private val _randomClimbEvent = MutableStateFlow<RandomClimbEvent?>(null)
    val randomClimbEvent: StateFlow<RandomClimbEvent?> = _randomClimbEvent.asStateFlow()
    private var randomEventCounter = 0

    fun clearRandomClimb() { _randomClimbEvent.value = null }

    fun pickRandomClimb() {
        fetchRandomClimb { uuid -> _randomClimbEvent.value = RandomClimbEvent(uuid, ++randomEventCounter) }
    }

    fun addRandomClimbToQueue() {
        fetchRandomClimb { uuid -> sessionQueueManager.addClimb(uuid, _state.value.filter.angle) }
    }

    private fun fetchRandomClimb(onResult: (String) -> Unit) {
        val f = _state.value.filter
        val hs = _state.value.holdSearch
        // "Plain" mode = no client-side narrowing. Only then does filteredCount
        // matches the offset query's row set before ignore filtering, so we can
        // pick uniformly across the WHOLE catalogue match (not just loaded
        // pages); ignored climbs are skipped via the bounded re-roll.
        val plainMode = f.statusFilter.isEmpty() &&
            f.originFilter == OriginFilter.ALL &&
            !f.myClimbsOnly &&
            !f.benchmarkOnly &&
            !f.quantumOverlapFilter.active &&
            !wallFitActive &&
            !hs.holdFilterActive
        if (plainMode) {
            viewModelScope.safeLaunch(TAG) {
                val uuid = withContext(Dispatchers.IO) {
                    ensureHiddenLoaded()
                    val randomized = f.copy(sortField = ClimbSortField.RANDOM)
                    var result: String? = null
                    var fallback: String? = null
                    repeat(RANDOM_PICK_MAX_ROLLS) {
                        if (result == null) {
                            // One climb out of a sampled run, not the run's first: the
                            // sample starts at a random row of a table all boards share,
                            // and whenever that start lies past this board's last match
                            // it wraps to the first — which made "Zufall" open the same
                            // climb nearly every time.
                            val sample = pickSample(randomized, RANDOM_PICK_SAMPLE)
                            if (sample.isNotEmpty()) {
                                fallback = sample.random()
                                result = sample.filterNot { it in hiddenUuids }.randomOrNull()
                            }
                        }
                    }
                    result ?: fallback
                }
                if (uuid != null) onResult(uuid)
            }
            return
        }
        // Every other mode (Neu/Offen/Gesendet/Versucht/Herkunft/Eigene/Benchmark/Hold):
        // The offset query ignores client-side restrictions. Pick from the
        // already-loaded list, which is fully
        // filtered and has ignored climbs removed — no count gate, always
        // respects the active filters.
        _state.value.climbs.randomOrNull()?.uuid?.let(onResult)
    }

    /** Up to [limit] climbs in the current filter's ordering (no client-side
     *  filtering). Caller handles ignore re-rolls. */
    private fun pickSample(f: BrowserFilterState, limit: Int): List<String> {
        val climb = if (f.searchQuery.isNotBlank()) {
            boardRepository.searchClimbsByName(
                f.searchQuery, f.angle, f.layoutId, f.boardBrand, f.sortField, f.sortDirection,
                limit = limit, offset = 0, climbType = f.climbTypeFilter,
                selProductSizeId = selSizeId(), hsmExcludedMask = hsmMask(),
                grades = searchGrades(f), minAscensionists = f.minAscensionists,
            )
        } else {
            val gb = gradeBounds(f)
            boardRepository.searchClimbsSorted(
                f.angle, f.layoutId, f.boardBrand, gb.minDiff, gb.maxDiff, f.minAscensionists,
                f.sortField, f.sortDirection, limit = limit, offset = 0,
                climbType = f.climbTypeFilter, selProductSizeId = selSizeId(), hsmExcludedMask = hsmMask(), showUngraded = gb.showUngraded
            )
        }
        return climb.map { it.uuid }
    }

    // --- Hold search & heatmap ---

    private var holdSearchJob: Job? = null
    private var heatmapJob: Job? = null

    fun toggleHoldSearchSheet() {
        _state.update { it.copy(holdSearch = it.holdSearch.copy(showSheet = !it.holdSearch.showSheet)) }
        // Loaded while the climber still looks for the first hold.
        if (_state.value.holdSearch.showSheet) viewModelScope.safeLaunch(TAG) {
            withContext(Dispatchers.IO) { loadCatalogueHolds() }
        }
    }

    fun toggleHoldSelection(placementId: Int) {
        _state.update { s ->
            val current = s.holdSearch.selectedHolds
            val next = if (placementId in current) current - placementId else current + placementId
            s.copy(holdSearch = s.holdSearch.copy(selectedHolds = next))
        }
        recountHoldMatches()
    }

    fun toggleZoneSelectMode() {
        _state.update { s ->
            s.copy(holdSearch = s.holdSearch.copy(zoneSelectMode = !s.holdSearch.zoneSelectMode))
        }
    }

    /** Commit a zone framed by drag on the board and leave drag mode. */
    fun setZone(zone: BoardZone) {
        _state.update { it.copy(holdSearch = it.holdSearch.copy(zone = zone, zoneSelectMode = false)) }
        recountHoldMatches()
    }

    fun clearZone() {
        _state.update { s ->
            s.copy(holdSearch = s.holdSearch.copy(zone = null, zoneSelectMode = false))
        }
        if (_state.value.holdSearch.holdFilterActive) applyHoldFilter() else recountHoldMatches()
    }

    private fun recountHoldMatches() {
        holdSearchJob?.cancel()
        holdSearchJob = viewModelScope.safeLaunch(TAG) {
            _state.update { it.copy(holdSearch = it.holdSearch.copy(isSearching = true)) }
            val count = withContext(Dispatchers.IO) { countHoldMatches() }
            _state.update { it.copy(holdSearch = it.holdSearch.copy(matchCount = count, isSearching = false)) }
        }
    }

    fun clearHoldSelection() {
        _state.update { s ->
            s.copy(holdSearch = s.holdSearch.copy(
                selectedHolds = emptySet(), matchCount = 0,
                holdFilterActive = false, holdFilterUuids = emptySet(),
                appliedHolds = emptySet(), appliedZone = null,
                zone = null, zoneSelectMode = false
            ))
        }
        searchClimbs()
    }

    fun applyHoldFilter() {
        val hs0 = _state.value.holdSearch
        val selected = hs0.selectedHolds
        val zone = hs0.zone
        if (selected.isEmpty() && zone == null) {
            // Nothing left to filter by (e.g. zone cleared after a zone-only
            // filter) — drop back to the unfiltered list.
            clearHoldSelection()
            return
        }
        viewModelScope.safeLaunch(TAG) {
            _state.update { it.copy(holdSearch = it.holdSearch.copy(isSearching = true)) }
            val uuids = withContext(Dispatchers.IO) { findUuidsMatchingHoldFilter(selected, zone) }
            _state.update { it.copy(holdSearch = it.holdSearch.copy(
                holdFilterActive = true,
                holdFilterUuids = uuids,
                appliedHolds = selected,
                appliedZone = zone,
                isSearching = false,
                showSheet = false
            )) }
            searchClimbs()
        }
    }

    fun setHeatmapMode(mode: HeatmapMode) {
        heatmapJob?.cancel()
        _state.update { it.copy(holdSearch = it.holdSearch.copy(heatmapMode = mode, heatmapData = emptyMap())) }
        if (mode == HeatmapMode.OFF) return
        heatmapJob = viewModelScope.safeLaunch(TAG) {
            val heatmap = withContext(Dispatchers.Default) { computeHeatmap(mode) }
            if (_state.value.holdSearch.heatmapMode == mode) {
                _state.update { it.copy(holdSearch = it.holdSearch.copy(heatmapData = heatmap)) }
            }
        }
    }

    private suspend fun countHoldMatches(): Int {
        val hs = _state.value.holdSearch
        if (hs.selectedHolds.isEmpty() && hs.zone == null) return 0
        return findUuidsMatchingHoldFilter(hs.selectedHolds, hs.zone).size
    }

    private class HoldsOf(val filter: List<Any?>, val holds: CatalogueHolds)

    /** The holds of the climbs the last hold search or heat map was about: a phone reads them for seconds. */
    @Volatile
    private var catalogueHolds: HoldsOf? = null
    private val catalogueHoldsLoad = Mutex()

    private suspend fun loadCatalogueHolds(): CatalogueHolds {
        val f = _state.value.filter
        // Range-only predicate (no :showUngraded escape): in ungraded-only mode the impossible bounds match
        // nothing, consistent with the browse list, whose ungraded rows a range query can never reach.
        val gb = gradeBounds(f)
        val size = selSizeId()
        val mask = hsmMask()
        val filter = listOf(
            f.boardBrand, f.layoutId, f.angle, gb.minDiff, gb.maxDiff, f.minAscensionists, f.climbTypeFilter, size, mask,
            syncManager.state.value.catalogueRevision, climbChanges.value,
        )
        // Hold after hold can be tapped while the first one still loads: one load serves them all.
        return catalogueHoldsLoad.withLock {
            catalogueHolds?.takeIf { it.filter == filter }?.holds ?: run {
                catalogueHolds = null
                val holds = PerfLogger.traceQuery("catalogueHolds") {
                    val builder = CatalogueHolds.Builder()
                    boardRepository.forEachFramesForHeatmap(
                        f.angle, f.layoutId, f.boardBrand, gb.minDiff, gb.maxDiff, f.minAscensionists, f.climbTypeFilter,
                        size, mask, builder::add,
                    )
                    builder.build()
                }
                holds.also { catalogueHolds = HoldsOf(filter, it) }
            }
        }
    }

    /** Whether a climb's frames use every hold in [holds] and stay inside [zone]. No holds
     *  (a zone-only search) passes the holds leg and lets the zone do the narrowing. */
    private fun holdFrameMatcher(holds: Set<Int>, zone: BoardZone?): (String) -> Boolean {
        val patterns = holds.map { HoldHeatmapComputer.holdLikePattern(it) }
        val xyByPlacement = if (zone != null) {
            _state.value.placements.mapValues { it.value.x to it.value.y }
        } else emptyMap()
        return { frames ->
            patterns.all { pattern -> frames.contains(pattern) } &&
                (zone == null || BoardZoneFilter.climbInZone(frames, xyByPlacement, zone))
        }
    }

    /**
     * The active hold filter on a list that was loaded whole (own, CruxCoach and BoardSesh climbs).
     * Those lists are not bound to the wall angle and hold climbs without a grade, which
     * [HoldSearchState.holdFilterUuids] never contains, so each climb is matched by its own frames.
     */
    private fun applyHoldFilterByFrames(climbs: List<ClimbWithStats>): List<ClimbWithStats> {
        val hs = _state.value.holdSearch
        if (!hs.holdFilterActive || climbs.isEmpty()) return climbs
        // The browse rows leave their frames empty.
        val frames = boardRepository.getClimbFramesByUuids(climbs.map { it.uuid })
        val matches = holdFrameMatcher(hs.appliedHolds, hs.appliedZone)
        return climbs.filter { climb -> frames[climb.uuid]?.let(matches) == true }
    }

    private suspend fun findUuidsMatchingHoldFilter(selectedHolds: Set<Int>, zone: BoardZone?): Set<String> {
        if (selectedHolds.isEmpty() && zone == null) return emptySet()
        val placements = _state.value.placements
        return loadCatalogueHolds().matching(
            selectedHolds,
            // A hold this board does not have lies outside.
            inside = zone?.let { area -> { id: Int -> placements[id]?.let { area.contains(it.x, it.y) } == true } },
        )
    }

    private suspend fun computeHeatmap(mode: HeatmapMode): Map<Int, Float> {
        val rawHeatmap = when (mode) {
            HeatmapMode.PERSONAL -> {
                // Scope "my sends" to the active board (brand + layout) like the
                // other modes: an ascent logged on a different board must not
                // tint this board's grid.
                val f = _state.value.filter
                HoldHeatmapComputer.computeGlobalHeatmap(
                    personalBoardRepo.getUserAscentsAll()
                        .filter { it.boardBrand == f.boardBrand && it.layoutId == f.layoutId.toLong() }
                        .map { it.climbFrames }
                )
            }
            HeatmapMode.START -> loadCatalogueHolds().usage(HoldRole.START)
            HeatmapMode.HAND -> loadCatalogueHolds().usage(HoldRole.HAND)
            HeatmapMode.FOOT -> loadCatalogueHolds().usage(HoldRole.FOOT)
            HeatmapMode.FINISH -> loadCatalogueHolds().usage(HoldRole.FINISH)
            else -> loadCatalogueHolds().usage()
        }
        return HoldHeatmapComputer.normalizeHeatmap(rawHeatmap)
    }

    // --- Easter animations ---

    private var animationJob: Job? = null
    private val _isAnimating = MutableStateFlow(false)
    val isAnimating: StateFlow<Boolean> = _isAnimating.asStateFlow()

    private val _animationDebug = MutableStateFlow("")
    val animationDebug: StateFlow<String> = _animationDebug.asStateFlow()

    fun playEasterAnimation(type: EasterAnimation) {
        animationJob?.cancel()
        animationJob = viewModelScope.safeLaunch(TAG) {
            // The LED-grid easter animation is Kilter-only: the frames are
            // built from Kilter's LED grid (getLedGrid defaults to the kilter
            // partition), and the other Aurora boards reuse Kilter-numbered
            // product_size ids — the same grid would light wrong/garbled LEDs
            // on a Tension etc., and a MoonBoard can't parse Aurora packets
            // at all. Gate on the CONNECTED board's brand (not the pref): a
            // stale active-board pref must not push Kilter frames — or the
            // trailing clearBoard() — to a different board still on the link.
            if (bleConnection.connectedBoardBrand.value != BoardBrand.KILTER) return@safeLaunch
            // Whole-board frames on its own 250 ms cadence: the selected LED
            // animation would fight it for the same LEDs.
            ledAnimationEngine.pause(AnimationPauseOwner.EASTER_ANIMATION)
            _isAnimating.value = true
            try {
                val animSizeId = userPreferences.boardProductSizeId.first()
                val grid = withContext(Dispatchers.IO) {
                    boardRepository.getLedGrid(animSizeId)
                }
                _animationDebug.value = "grid=${grid.size}"
                if (grid.isEmpty()) {
                    return@safeLaunch
                }
                val frames = when (type) {
                    EasterAnimation.EGG -> BoardEasterAnimations.easterEgg(grid)
                }
                _animationDebug.value = "grid=${grid.size} frames=${frames.size} leds/f=${frames.firstOrNull()?.leds?.size ?: 0}"
                if (frames.isEmpty() || frames.all { it.leds.isEmpty() }) {
                    return@safeLaunch
                }
                repeat(3) {
                    for (frame in frames) {
                        // sendRawLeds encodes with the CONNECTED board's
                        // encoder (correct apiLevel), not a hardcoded @3 one.
                        if (!bleConnection.sendRawLeds(
                                frame.leds,
                                expectedBrand = BoardBrand.KILTER,
                            )
                        ) return@safeLaunch
                        delay(250)
                    }
                }
                bleConnection.clearBoard(expectedBrand = BoardBrand.KILTER)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // Pre-fix any throw from the BLE-emit loop / SQL read /
                // packet encoder skipped the catch (only had try/finally)
                // and propagated to the parent scope. The finally still
                // ran the animating flag down, but the parent scope was
                // poisoned with the uncaught exception.
                android.util.Log.w("BoardBrowserVM", "easter animation failed", e)
            } finally {
                ledAnimationEngine.resume(AnimationPauseOwner.EASTER_ANIMATION)
                _isAnimating.value = false
            }
        }
    }

    fun stopAnimation() {
        animationJob?.cancel()
        animationJob = null
        _isAnimating.value = false
        viewModelScope.safeLaunch(TAG) {
            runCatching {
                bleConnection.clearBoard(expectedBrand = BoardBrand.KILTER)
            }
                .onFailure { android.util.Log.w("BoardBrowserVM", "stopAnimation clearBoard failed", it) }
        }
    }

    // --- Queue sharing ---

    /**
     * End or leave the queue. Relay, when enabled, remains independent.
     *
     * Goes through the coordinator, which is where the end-vs-leave split
     * lives. This used to be a second copy of it, and the two had drifted:
     * the copy neither carried the current climb over into "last on board"
     * — leaving that banner on the previous climb until the GATT sentinel
     * caught up — nor reset the auto-advance mode, so the next playlist
     * inherited the last one's setting.
     */
    fun endSharedSession(): com.cruxcoach.data.repository.Board_sessions? {
        val session = playbackCoordinator.stop()
        buildSessionSummary(session)
        return session
    }

    fun sendPrev() = gattBridge.sendPrev()
    fun sendNext() = gattBridge.sendNext()

    fun joinNearbySession(session: NearbySession) {
        val device = session.device
        if (device != null) {
            gattBridge.joinSession(device)
        } else {
            Log.w("BoardBrowserVM", "Cannot join session: no BluetoothDevice available")
        }
    }

    // --- Session timer ---

    fun startSession() = sessionManager.startSession()

    fun endSession(): com.cruxcoach.data.repository.Board_sessions? {
        val session = sessionManager.endSession()
        buildSessionSummary(session)
        return session
    }

    /** Shared by both end paths; the summary is the browser's own concern. */
    private fun buildSessionSummary(session: com.cruxcoach.data.repository.Board_sessions?) {
        if (session != null) {
            viewModelScope.safeLaunch(TAG) {
                val gradeScale = userPreferences.gradeScale.first()
                val summary = withContext(Dispatchers.IO) {
                    // True flashes need the FULL history with its attempts — a
                    // first-try repeat of an old project must not count as a flash.
                    SessionSummaryBuilder.forSession(
                        personalBoardRepo, session.startedAt, session.endedAt ?: session.startedAt,
                        zoneManager.zones.value, gradeScale,
                    )
                }
                _lastSessionSummary.value = summary
            }
        }
    }

    private val _lastSessionSummary = MutableStateFlow<EnhancedSessionSummary?>(null)
    val lastSessionSummary: StateFlow<EnhancedSessionSummary?> = _lastSessionSummary.asStateFlow()

    fun clearSessionSummary() {
        _lastSessionSummary.value = null
    }

    fun toggleSessionPause() {
        val s = sessionManager.state.value
        if (s.isPaused) sessionManager.resumeSession()
        else sessionManager.pauseSession()
    }

    // --- Rest timer ---

    fun cancelRestTimer() = sessionManager.cancelRestTimer()
    fun dismissRestTimerFinished() = sessionManager.dismissRestTimerFinished()
}
