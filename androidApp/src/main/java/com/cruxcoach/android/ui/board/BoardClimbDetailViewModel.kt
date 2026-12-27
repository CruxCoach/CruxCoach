package com.cruxcoach.android.ui.board

import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.cruxcoach.android.ble.BoardBleConnection
import com.cruxcoach.android.ble.BoardConnectionCapacity
import com.cruxcoach.android.ble.BoardConnectionOwner
import com.cruxcoach.android.ble.BoardControllerProfiles
import com.cruxcoach.android.ble.BoardProjectionPolicy
import com.cruxcoach.android.ble.BoardLayerBoardIdentity
import com.cruxcoach.android.ble.BoardLayerManager
import com.cruxcoach.android.ble.BoardLayerState
import com.cruxcoach.android.ble.ClimbBleAdvertiser
import com.cruxcoach.android.ble.PhysicalBoardIdentity
import com.cruxcoach.android.ble.QuantumMarkedRouteRef
import com.cruxcoach.android.ble.ConnectionState
import com.cruxcoach.android.led.AnimationPauseOwner
import com.cruxcoach.android.data.BleShareManager
import com.cruxcoach.android.data.BleShareUiState
import com.cruxcoach.android.data.BoardConstants
import com.cruxcoach.android.data.BoardSendMode
import com.cruxcoach.android.data.BoardSessionManager
import com.cruxcoach.android.data.GradeScale
import com.cruxcoach.android.data.IntensityZoneManager
import com.cruxcoach.android.data.LedHoldColors
import com.cruxcoach.android.data.OnBoardSource
import com.cruxcoach.android.data.SessionVisibility
import com.cruxcoach.android.data.UserPreferences
import com.cruxcoach.android.ui.navigation.ActiveDualReference
import com.cruxcoach.domain.board.IntensityZones
import com.cruxcoach.data.repository.AscentWithClimb
import com.cruxcoach.data.repository.ClimbWithStats
import com.cruxcoach.data.repository.ClimbBetaLink
import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.domain.board.MoonBoardVariant
import com.cruxcoach.domain.board.QuantumBoardModel
import com.cruxcoach.data.repository.brand
import com.cruxcoach.data.repository.BoardPlacement
import com.cruxcoach.data.repository.BoardImage
import com.cruxcoach.data.repository.AngleOption
import com.cruxcoach.data.repository.BoardRepository
import com.cruxcoach.data.repository.BoardSize
import com.cruxcoach.data.repository.ClimbSortField
import com.cruxcoach.data.repository.ClimbTypeFilter
import com.cruxcoach.data.repository.Climb_lists
import com.cruxcoach.data.repository.PersonalBoardRepository
import com.cruxcoach.data.repository.SortDirection
import com.cruxcoach.domain.board.BoardClimbParser
import com.cruxcoach.domain.board.BoardHold
import com.cruxcoach.domain.board.BoulderSide
import com.cruxcoach.domain.board.DualBoulderConflictReason
import com.cruxcoach.domain.board.DualBoulderPolicy
import com.cruxcoach.domain.board.HorizontalSpan
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import com.cruxcoach.android.data.RestTimerState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import com.cruxcoach.android.R
import dagger.hilt.android.qualifiers.ApplicationContext
import android.content.Context
import com.cruxcoach.android.util.PerfLogger
import com.cruxcoach.data.repository.getClimbByUuidAnySpelling
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject

enum class RoutePlaybackMode { MANUAL, AUTO }

/** Ascent logging dialog form state. */
data class AscentFormState(
    val showDialog: Boolean = false,
    val isSend: Boolean = true,
    val bidCount: Int = 1,
    val quality: Int = 0,
    val comment: String = "",
    val isBenchmark: Boolean = false,
    val editingUuid: String? = null,
    val deleteConfirmUuid: String? = null
)

/** One-shot confirmation for an icon-dock quick log. */
data class QuickLogFeedback(
    val eventId: String,
    val entryUuid: String,
    val isSend: Boolean,
)

enum class PersonalNoteSaveStatus { IDLE, SAVING, SAVED, FAILED }

/** Route/multi-frame playback state. */
data class PlaybackState(
    val allFrames: List<List<BoardHold>> = emptyList(),
    val currentFrameIndex: Int = 0,
    val totalFrames: Int = 1,
    val isRoute: Boolean = false,
    val mode: RoutePlaybackMode = RoutePlaybackMode.MANUAL,
    val isPlaying: Boolean = false,
    val isLooping: Boolean = false,
    val speedSec: Float = 5f,
    val showPreview: Boolean = false,
    val countdownSeconds: Int = 0,
    /**
     * False while something else owns the wall — today a running playlist.
     * Playback would still animate on screen and reach nothing.
     */
    val canReachBoard: Boolean = true,
)

/** BLE send-to-board state. */
data class BoardSendState(
    val connectionState: ConnectionState = ConnectionState.DISCONNECTED,
    val connectedViaRelay: Boolean = false,
    val hostedRelayClientCount: Int = 0,
    val isSending: Boolean = false,
    val success: Boolean = false,
    /** Localized error as a string-resource id (resolved at the UI layer),
     *  not raw text — keeps BLE send errors out of hardcoded German and
     *  prevents raw exception messages leaking into the climber-facing send
     *  status. Null = no error. */
    @androidx.annotation.StringRes val error: Int? = null,
    /** Non-blocking post-send warning (string-resource id), e.g. holds
     *  without an LED mapping on the configured board size — the send
     *  succeeded but the wall shows a partial climb. Null = no warning. */
    @androidx.annotation.StringRes val warning: Int? = null,
    /** Present only for identity/configuration failures that the shared board
     * picker can correct. Generic transport errors intentionally have no CTA. */
    val mismatch: com.cruxcoach.android.ui.settings.BoardConfigurationMismatch? = null,
)

/** Climb list / favorites dialog state. */
data class ListDialogState(
    val show: Boolean = false,
    val lists: List<Climb_lists> = emptyList(),
    val climbInListIds: Set<Long> = emptySet(),
    val newListName: String = ""
)

/** Nearby climb sharing debug state (send controller writes debug info here). */
data class NearbySharingState(
    val isAdvertising: Boolean = false,
    val debugInfo: String = ""
)

/**
 * Display data for the climb's setter, resolved through the
 * `display_name → setter_username → npub:short` fallback chain. Only
 * populated for climbs with `origin='cruxcoach'`; Kilter-Original climbs
 * keep the existing setter_username display path (no Kind 0 lookup).
 */
data class SetterProfile(
    /** Resolved display name — display_name from Kind 0, else setter_username,
     *  else `npub:<short>` derived from pubkey. Always non-blank. */
    val displayName: String,
    /** Optional avatar URL from Kind 0 `picture` field. */
    val pictureUrl: String?,
    /** True for `origin='cruxcoach'` climbs — UI shows the "CruxCoach" badge. */
    val isCommunity: Boolean,
)

/**
 * Minimal "known only from the logbook" fallback. Populated when a climb
 * the user has a local Kilter ascent for is absent from the curated board
 * DB (it lives only in Kilter's new PowerSync world — dashed-lowercase
 * uuid, never mirrored into our board DB nor present in BoardSesh). Rather
 * than dead-ending on [ClimbDetailState.error], the detail screen renders
 * what the ascent rows already carry. The diagnostic uuid/angle string is
 * NOT surfaced here — only in the truly-unknown (no-history) error path.
 */
data class LogbookOnlyState(
    val uuid: String,
    val ascents: List<AscentWithClimb>,
)

/**
 * Overlays everything that belongs to the DEVICE, not the climb, onto a cached
 * page.
 *
 * [BoardClimbDetailViewModel.preloadClimb] snapshots the WHOLE state, so a
 * cached page also carries the send mode, the board connection and the palette
 * as they were at preload time. Restoring it verbatim rolled those back — a
 * page preloaded before the send mode resolved came back as AUTOMATIC and the
 * explicit-send button stayed gone until the preference changed again (its
 * collector only emits on change).
 */
/** Second boulder displayed simultaneously beside the active climb. */
data class PairedBoulderState(
    val climb: ClimbWithStats,
    val holds: List<BoardHold>,
    val frames: String,
    /** Which side of the board this paired boulder sits on relative to the active climb,
     *  or null when horizontal overlap is allowed and the two boulders overlap horizontally. */
    val side: BoulderSide?,
    /** Placement X coordinate (or MoonBoard fractional column) midway between the two boulders,
     *  or null when the two boulders overlap horizontally. */
    val dividerX: Float?,
)

/** One compatible candidate in the dual-boulder picker sheet. */
data class DualBoulderCandidate(
    val climb: ClimbWithStats,
    val side: BoulderSide?,
)

/** State of the modal sheet for selecting a compatible 2nd boulder. */
data class DualBoulderPickerState(
    val show: Boolean = false,
    val isLoading: Boolean = false,
    val query: String = "",
    val candidates: List<DualBoulderCandidate> = emptyList(),
    val totalCompatible: Int = 0,
)

internal fun ClimbDetailState.withLiveDeviceState(live: ClimbDetailState): ClimbDetailState =
    copy(
        boardSendMode = live.boardSendMode,
        ble = live.ble,
        nearby = live.nearby,
        gradeScale = live.gradeScale,
        ledColors = live.ledColors,
        dualBoulderAllowOverlap = live.dualBoulderAllowOverlap,
        dualBoulderCustomColorsEnabled = live.dualBoulderCustomColorsEnabled,
        dualBoulderLedColors = live.dualBoulderLedColors,
        restTimerTotalSeconds = live.restTimerTotalSeconds,
        restTimerAutoStart = live.restTimerAutoStart,
        zones = live.zones,
        currentUserPubkey = live.currentUserPubkey,
        boardLayers = live.boardLayers,
        // A slot choice or paired boulder belongs to the climb variant on which it was made.
        // Cached neighbours must never inherit it.
        selectedBoardLayerSlot = null,
        selectedBoardLayerColor = null,
        pairedBoulder = null,
        dualBoulderPicker = DualBoulderPickerState(),
        showDeliveryModeChoice = false,
    )

data class ClimbDetailState(
    val isLoading: Boolean = true,
    val climb: ClimbWithStats? = null,
    val betaLinks: List<ClimbBetaLink> = emptyList(),
    /** Non-null when the climb is absent from the board DB but the user has
     *  local logbook history for it — drives the friendly logbook-only
     *  fallback instead of [error]. */
    val logbookOnly: LogbookOnlyState? = null,
    val holds: List<BoardHold> = emptyList(),
    val placements: Map<Int, BoardPlacement> = emptyMap(),
    val boardSize: BoardSize? = null,
    val boardImages: List<BoardImage> = emptyList(),
    val userAscents: List<AscentWithClimb> = emptyList(),
    val angle: Int = 40,
    val ledColors: LedHoldColors = LedHoldColors(),
    val gradeScale: GradeScale = GradeScale.V_SCALE,
    val isMirrored: Boolean = false,
    /** Whether the active climb's layout is left-right symmetric (Aurora
     *  `layouts.is_mirrored`). Gates the mirror toggle so it never appears on a
     *  non-mirrorable layout (Tension TB2 Spray, Kilter, MoonBoard, …). Resolved
     *  per climb via [BoardConstants.isLayoutMirrorable]. */
    val isMirrorable: Boolean = false,
    val isFavorited: Boolean = false,
    /** Whether this climb is on the user's built-in "Ignored" list — drives
     *  the overflow menu's ignore/un-ignore action. */
    val isIgnored: Boolean = false,
    /** Private note stored in the encrypted per-user database. */
    val personalNote: String = "",
    /** Unsaved editor content; retained across sheet dismissal and save failures. */
    val personalNoteDraft: String = "",
    val personalNoteSaveStatus: PersonalNoteSaveStatus = PersonalNoteSaveStatus.IDLE,
    val restTimerTotalSeconds: Int = 180,
    val restTimerAutoStart: Boolean = false,
    val zones: IntensityZones? = null,
    val availableAngles: List<AngleOption> = emptyList(),
    val error: String? = null,
    val ascent: AscentFormState = AscentFormState(),
    val isQuickLogging: Boolean = false,
    val quickLogFeedback: QuickLogFeedback? = null,
    val quickLogFailed: Boolean = false,
    val playback: PlaybackState = PlaybackState(),
    val ble: BoardSendState = BoardSendState(),
    val boardSendMode: BoardSendMode = BoardSendMode.AUTOMATIC,
    /** Live physical-board layers. Quantum currently supplies four; other
     * boards remain a single projection through the same capability model. */
    val boardLayers: BoardLayerState = BoardLayerState(),
    val selectedBoardLayerSlot: Int? = null,
    val selectedBoardLayerColor: Int? = null,
    val pairedBoulder: PairedBoulderState? = null,
    val dualBoulderPicker: DualBoulderPickerState = DualBoulderPickerState(),
    val dualBoulderAllowOverlap: Boolean = false,
    val dualBoulderCustomColorsEnabled: Boolean = false,
    val dualBoulderLedColors: LedHoldColors = LedHoldColors.dualBoulderDefault(),
    /** Another boulder currently on the physical board (remote user or local active/pinned). */
    val activeBoardReference: ActiveDualReference? = null,
    val activeBoardReferenceIsRemote: Boolean = false,
    val activeBoardReferenceConflict: DualBoulderConflictReason? = null,
    /** True when the user tapped the Lamp while another boulder is active, asking Replace vs Show together. */
    val showDeliveryModeChoice: Boolean = false,
    val listDialog: ListDialogState = ListDialogState(),
    val nearby: NearbySharingState = NearbySharingState(),
    /** Hex pubkey of the local NostrSigner. Used by the UI to gate
     *  edit-this-climb actions to the original setter only. */
    val currentUserPubkey: String? = null,
    /** Setter display info — null for non-CruxCoach climbs. Populated
     *  asynchronously after [climb] loads (Kind 0 lookup via
     *  NostrProfileManager). Composables must not block on this — fall
     *  back to the climb's `setterUsername` while loading. */
    val setterProfile: SetterProfile? = null,
    /** Confirm-delete dialog visibility + the Kilter publish state at
     *  the moment the user opened it (drives the variant text:
     *  "manual cleanup on Kilter required" when true). */
    val communityDeleteDialog: CommunityDeleteDialogState? = null,
    /** Confirm-delete dialog for the *draft* path — local-only removal
     *  with no Nostr / Blossom round-trip. Routed to instead of
     *  [communityDeleteDialog] when the climb has never been published
     *  (sync_status='draft'/'failed'/NULL); avoids the
     *  "Veröffentlichung löschen" menu calling
     *  CommunityClimbDeleter for a row with no d-tag, which used to
     *  surface as a confusing "Löschen fehlgeschlagen" snackbar. */
    val draftDeleteDialog: DraftDeleteDialogState? = null,
    /** One-shot feedback from the most recent delete attempt. UI
     *  consumes via [BoardClimbDetailViewModel.consumeCommunityDeleteFeedback]. */
    val communityDeleteFeedback: CommunityDeleteFeedback? = null,
    /** Authorship-gated own-Kilter-climb publish: true only when the
     *  CONNECTED Kilter account authored this climb (kilter_author_uuid
     *  identity match, never display name) AND it has not been published
     *  to the CruxCoach community yet. Drives the overflow action. */
    val canPublishAsMine: Boolean = false,
    /** In-flight flag for the own-climb publish (disables the action). */
    val isOwnPublishInProgress: Boolean = false,
    /** One-shot feedback from the most recent own-climb publish attempt.
     *  UI consumes via [BoardClimbDetailViewModel.consumeOwnPublishFeedback]. */
    val ownPublishFeedback: OwnPublishFeedback? = null,
) {
    val activeBoardReferenceCompatible: Boolean
        get() = activeBoardReference != null && activeBoardReferenceConflict == null
    /** The climber's own log of this climb per angle (#120): sent there, or only tried. Derived from
     *  [userAscents] (merged over the climb's aliases) once per state, so every path that updates the history
     *  updates it too; marks the angle picker and feeds the line about other angles. Empty on MoonBoard. */
    val ownLogByAngle: Map<Int, OwnAngleLog> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        ownLogPerAngle(userAscents, BoardBrand.fromWire(climb?.boardBrand))
    }
}

/** Snackbar-mapped outcomes of the own-Kilter-climb community publish. */
sealed interface OwnPublishFeedback {
    data object Published : OwnPublishFeedback
    /** No Nostr identity yet — nudge the user to set up their key. */
    data object NoNostrIdentity : OwnPublishFeedback
    /** Authorship gate refused (backstop — the action is hidden then). */
    data object NotAuthor : OwnPublishFeedback
    data object AlreadyPublished : OwnPublishFeedback
    data object Failed : OwnPublishFeedback
}

data class CommunityDeleteDialogState(
    val uuid: String,
    val kilterAlsoPublished: Boolean,
    val isInProgress: Boolean = false,
)

data class DraftDeleteDialogState(
    val uuid: String,
    val name: String,
    val isInProgress: Boolean = false,
)

sealed interface CommunityDeleteFeedback {
    data class Done(
        val attempted: Int,
        val accepted: Int,
        val kilterAlsoPublished: Boolean,
    ) : CommunityDeleteFeedback
    object NotOwner : CommunityDeleteFeedback
    object NotOurClimb : CommunityDeleteFeedback
    object NotFound : CommunityDeleteFeedback
    object Failed : CommunityDeleteFeedback
    /** Relay delete went out but local SQLite write threw — UI should
     *  warn the user to clear local state manually (relay-permanent +
     *  local-still-visible asymmetry). */
    data class LocalTombstoneFailed(
        val attempted: Int,
        val accepted: Int,
        val kilterAlsoPublished: Boolean,
    ) : CommunityDeleteFeedback
}

@HiltViewModel
class BoardClimbDetailViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val boardRepository: BoardRepository,
    private val personalBoardRepo: PersonalBoardRepository,
    private val userPreferences: UserPreferences,
    private val bleConnection: BoardBleConnection,
    private val boardLayerManager: BoardLayerManager,
    /** The board's group, when there is one. Read for exactly one question:
     *  whether this screen may command the wall at all. */
    private val sessionManager: BoardSessionManager,
    private val zoneManager: IntensityZoneManager,
    private val climbAdvertiser: ClimbBleAdvertiser,
    private val sessionQueueManager: com.cruxcoach.android.data.SessionQueueManager,
    private val cruxRelayManager: com.cruxcoach.android.data.CruxRelayManager,
    private val bleShareManager: BleShareManager,
    private val kilterSyncEngine: com.cruxcoach.android.data.kilter.KilterSyncEngine,
    private val nostrSigner: com.cruxcoach.android.nostr.NostrSigner,
    private val nostrProfileManager: com.cruxcoach.android.payment.NostrProfileManager,
    private val communityClimbDeleter: com.cruxcoach.android.community.CommunityClimbDeleter,
    private val ownClimbPublisher: com.cruxcoach.android.community.OwnKilterClimbPublisher,
    val climbNavState: com.cruxcoach.android.ui.navigation.ClimbNavigationState,
    private val ledAnimationEngine: com.cruxcoach.android.led.LedAnimationEngine,
    private val ledEffectsController: com.cruxcoach.android.led.LedEffectsController,
    private val playbackCoordinator: com.cruxcoach.android.data.PlaylistPlaybackCoordinator,
    @param:ApplicationContext private val context: Context
) : ViewModel() {

    /** The LED effects quick pick in the climb menu; collected by the screen. */
    val ledEffects: kotlinx.coroutines.flow.Flow<com.cruxcoach.android.led.LedEffectsState>
        get() = ledEffectsController.state

    fun selectLedEffect(id: String) {
        viewModelScope.launch { ledEffectsController.select(id) }
    }

    fun confirmLedStrobeNotice() {
        viewModelScope.launch { ledEffectsController.strobeNoticeSeen() }
    }

    /** What the quick pick's Restart does on this climb, if it is offered at all. */
    internal val ledEffectRestart: kotlinx.coroutines.flow.Flow<LedEffectRestart> by lazy {
        combine(ledEffectsController.state, _state, sessionQueueManager.state) { led, _, _ ->
            ledEffectRestartFor(led)
        }.distinctUntilChanged()
    }

    private fun ledEffectRestartFor(led: com.cruxcoach.android.led.LedEffectsState) =
        LedEffectRestartPolicy.resolve(
            status = led.status,
            litClimbUuid = led.litClimbUuid,
            detailClimbUuid = _state.value.climb?.uuid,
            deliveryTarget = deliveryDecision()?.target ?: BoardDeliveryTarget.NONE,
            sessionHost = sessionQueueManager.state.value.role == com.cruxcoach.android.data.SessionRole.HOST,
            sessionClimbUuid = sessionQueueManager.state.value.currentClimb?.climbUuid,
        )

    /**
     * Restart an LED effect that ended on this climb by sending it again: like
     * the lamp, or, in a shared session, by putting its current climb back on the
     * wall. Decided again at the tap, so a stale sheet sends nothing else.
     */
    fun restartLedEffect() {
        viewModelScope.launch {
            when (ledEffectRestartFor(ledEffectsController.state.first())) {
                // The lamp's direct send, never its shared-queue branch.
                LedEffectRestart.LIGHT -> sendController.sendToBoard(
                    automaticLayer = true,
                    userInitiated = true,
                )
                LedEffectRestart.SESSION_RESEND -> playbackCoordinator.resendCurrentClimb()
                LedEffectRestart.NONE -> Unit
            }
        }
    }

    /** Exposed for the pager to compute its initial page synchronously (before async load). */
    val initialClimbUuid: String = savedStateHandle["climbUuid"] ?: ""
    private val requiredLinkAuthor: String? = savedStateHandle["author"]
    private fun matchesLinkAuthor(uuid: String, author: String?): Boolean =
        !uuid.replace("-", "").equals(initialClimbUuid.replace("-", ""), ignoreCase = true) ||
            requiredLinkAuthor == null || author.equals(requiredLinkAuthor, ignoreCase = true)

    private var currentClimbUuid: String = initialClimbUuid
    private var currentAngle: Int = savedStateHandle.get<String>("angle")?.toIntOrNull() ?: 40
    /** The angle navigation asked for when [loadClimb] opened the current climb at another one
     *  ([ClimbAngleFit]). The pager asks for it again whenever it resettles; that is still this climb. */
    private var currentAngleFittedFrom: Int? = null

    private val _state = MutableStateFlow(ClimbDetailState(angle = currentAngle))
    val state: StateFlow<ClimbDetailState> = _state.asStateFlow()

    /** Single source of truth for BLE sharing UI (banner, nearby climbs). Collect in UI with collectAsStateWithLifecycle(). */
    val bleShareUiState: StateFlow<BleShareUiState> = bleShareManager.uiState

    val restTimerState: StateFlow<RestTimerState> = sessionManager.restTimer

    /** Derived boolean — only emits when rest timer starts/stops, not every 500ms tick. */
    val isRestTimerRunning: StateFlow<Boolean> = sessionManager.restTimer
        .map { it.isRunning }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, sessionManager.restTimer.value.isRunning)

    /** Derived boolean — only emits when sharing toggle changes. */
    val isSharingEnabled: StateFlow<Boolean> = bleShareManager.uiState
        .map { it.sharingEnabled }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, bleShareManager.uiState.value.sharingEnabled)

    // Per-page state cache for smooth pager swiping
    private val _pageCache = MutableStateFlow<Map<String, ClimbDetailState>>(emptyMap())
    val pageCache: StateFlow<Map<String, ClimbDetailState>> = _pageCache.asStateFlow()

    private var loadJob: Job? = null
    /** Quantum: the layer whose lit route the next page takes over when the
     *  climber swipes on; see [QuantumLayerUiPolicy.followSlotAfterLeaving]. */
    private var quantumFollowSlot: Int? = null
    /** A swipe changed the page and its climb has not gone to the wall yet. */
    private var quantumFollowDue = false
    private var quantumFollowJob: Job? = null
    /** The lamp was pressed before a board was connected; see [lightWhenConnected]. */
    private var lightWhenConnectedJob: Job? = null
    private val personalNoteSaveJobs = ConcurrentHashMap<String, Job>()
    private val personalNoteDrafts = ConcurrentHashMap<String, String>()
    private val personalNoteSaveStatuses = ConcurrentHashMap<String, PersonalNoteSaveStatus>()
    private var mirrorPlacementMap: Map<Int, Int> = emptyMap()
    private var originalAllFrames: List<List<BoardHold>> = emptyList()
    /** Per brand: the pager can move between boards' climbs (cross-board
     *  lists), and one shared map drew a Tension climb on Kilter positions.
     *  Empty results are not kept, so seeded geometry shows up on the next
     *  climb. */
    private val cachedPlacementMaps = java.util.concurrent.ConcurrentHashMap<String, Map<Int, BoardPlacement>>()

    private fun placementMapFor(brand: String): Map<Int, BoardPlacement> =
        cachedPlacementMaps[brand]
            ?: boardRepository.getAllPlacements(brand).associateBy { it.placementId.toInt() }
                .also { if (it.isNotEmpty()) cachedPlacementMaps[brand] = it }
    private val supportedAnglesCache = ConcurrentHashMap<Pair<Int, String>, Set<Int>>()

    /** This phone's Quantum route the wall shows with start/finish hold types, for the
     *  board picture. Read by the screen only. */
    val quantumMarkedRoute: StateFlow<QuantumMarkedRouteRef?> get() = bleConnection.quantumMarkedRouteRef

    // --- Delegated controllers ---

    private val ascentLogger = AscentLogger(
        scope = viewModelScope,
        state = _state,
        personalBoardRepo = personalBoardRepo,
        sessionManager = sessionManager,
        zoneManager = zoneManager,
        climbNavState = climbNavState,
        // A legacy MoonBoard alias may be the navigation key. Once the
        // catalogue resolves it, new ascents belong to the canonical UUID;
        // existing secure rows remain untouched and are read as equivalents.
        currentClimbUuid = { _state.value.climb?.uuid ?: currentClimbUuid },
        climbHistory = { uuid ->
            mergedClimbHistory(boardRepository.equivalentClimbUuids(uuid), personalBoardRepo::getUserHistoryForClimb)
        },
        onAscentSaved = { isSend ->
            if (_state.value.restTimerAutoStart) startRestTimer()
            kilterSyncEngine.uploadNewAscentIfEnabled()
        },
        onQuickLogSaved = {
            if (_state.value.restTimerAutoStart) startRestTimer()
        },
    )

    private val playbackController = RoutePlaybackController(
        scope = viewModelScope,
        state = _state,
        userPreferences = userPreferences,
        onFrameChanged = {
            // Frame navigation/playback is already an explicit user command.
            // Once started, every frame must reach the board regardless of the
            // saved climb-selection send mode — but only when a send can get
            // there at all. Asking isConnected() alone let the animation run
            // through while a session queue swallowed every single frame.
            if (sendController.canSendToBoard()) sendController.sendToBoard(automaticLayer = true)
        },
        onBoardOwnershipChanged = { owned ->
            if (owned) ledAnimationEngine.pause(AnimationPauseOwner.ROUTE_PLAYBACK)
            else ledAnimationEngine.resume(AnimationPauseOwner.ROUTE_PLAYBACK)
        }
    )

    private val sendController = BoardSendController(
        scope = viewModelScope,
        state = _state,
        boardRepository = boardRepository,
        personalBoardRepo = personalBoardRepo,
        bleConnection = bleConnection,
        userPreferences = userPreferences,
        climbAdvertiser = climbAdvertiser,
        sessionQueueManager = sessionQueueManager,
        isSharingEnabled = { bleShareManager.uiState.value.sharingEnabled },
        boardLayerManager = boardLayerManager,
        onSingleClimbProjected = { climb, angle, holds, mirrored ->
            runCatching {
                climbNavState.setLocalDisplayedClimb(
                    ActiveDualReference(
                        climbUuid = climb.uuid,
                        climbName = climb.name,
                        angle = angle,
                        boardBrand = climb.boardBrand,
                        layoutId = climb.layoutId,
                        frames = climb.frames,
                        holds = holds,
                        isMirrored = mirrored,
                        difficultyAverage = climb.difficultyAverage,
                        setterUsername = climb.setterUsername,
                    )
                )
            }
        },
    )

    private var sessionAutoPairRef: ActiveDualReference? = null
    private var activeBoardRefJob: Job? = null

    init {
        PerfLogger.navMilestone("BoardClimbDetailVM.init start")
        sessionAutoPairRef = runCatching {
            climbNavState.pendingAutoPairRef.also { climbNavState.pendingAutoPairRef = null }
        }.getOrNull()
        viewModelScope.launch {
            boardLayerManager.state.collect { layers ->
                _state.update { current ->
                    // The controller turned the route off by itself (its play
                    // time is over) or it was removed: the wall no longer shows
                    // what the green "sent" line claims.
                    val gone = current.ble.success && QuantumLayerUiPolicy.controllerStoppedShowing(
                        before = current.boardLayers,
                        after = layers,
                        climbUuid = current.climb?.uuid ?: currentClimbUuid,
                    )
                    current.copy(
                        boardLayers = layers,
                        ble = if (gone) current.ble.copy(success = false, warning = null) else current.ble,
                    )
                }
            }
        }
        viewModelScope.launch {
            try {
                bleShareManager.uiState
                    .map { it.onBoardClimb }
                    .distinctUntilChanged()
                    .collect { refreshActiveBoardReference() }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "onBoardClimb collect terminated", e)
            }
        }
        viewModelScope.launch {
            val flow = runCatching { climbNavState.localDisplayedClimb }.getOrNull()
                ?: return@launch
            try {
                flow.collect { refreshActiveBoardReference() }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "localDisplayedClimb collect terminated", e)
            }
        }
        // Attach the rack to the board it is for, before anything reconciles
        // into it. The rack survives a disconnect on purpose — the controller
        // keeps its projections and a reconnect must be able to recognise its
        // own slots again — but that is only true of the same board. Carried
        // to a different controller the previews are a plan for holds that are
        // not there, and on the same model they would send.
        viewModelScope.launch {
            kotlinx.coroutines.flow.combine(
                bleConnection.connectedBoardDescriptor,
                bleConnection.connectedQuantumModel,
            ) { board, model -> connectedLayerBoard(board, model) }
                .distinctUntilChanged()
                .collect(boardLayerManager::bindBoard)
        }
        viewModelScope.launch {
            bleConnection.quantumControllerState.collect { controller ->
                if (controller.authoritative) {
                    boardLayerManager.reconcile(controller.players)
                    sendController.hydrateQuantumControllerState()
                }
            }
        }
        // Re-load the displayed climb whenever a creator-side mutation happens
        // (e.g. an edit/publish from the editor opened on top of this screen).
        // The nav entry can stay RESUMED behind the editor, so a lifecycle
        // trigger wouldn't re-fire — collect the reactive revision instead.
        // drop(1) skips the replayed initial value.
        viewModelScope.launch {
            climbNavState.creatorRevision.drop(1).collect {
                loadClimb(currentClimbUuid, currentAngle)
            }
        }
        // A board size saved while this screen is open (the size check in the
        // ⋯ menu) redraws the wall at once instead of on the next open. Only
        // the picture changes: no reload, so nothing is sent to the board.
        viewModelScope.launch {
            combine(userPreferences.boardLayoutId, userPreferences.boardProductSizeId) { layout, size -> layout to size }
                .distinctUntilChanged()
                .drop(1)
                .collect { redrawForSavedBoard() }
        }
        // Each init-coroutine is wrapped in try/catch so a DataStore
        // read failure or a flow-collection throw on one stream doesn't
        // silently kill the entire VM init and leave subsequent flow
        // updates lost.
        viewModelScope.launch(Dispatchers.IO) {
            try {
                PerfLogger.traceSuspend("VM.init prefs") {
                    val speed = userPreferences.routeFrameSpeed.first()
                    val loop = userPreferences.routeAutoLoop.first()
                    val restDuration = userPreferences.restTimerDurationSeconds.first()
                    val restAutoStart = userPreferences.restTimerAutoStart.first()
                    val pubkey = runCatching { nostrSigner.getPublicKeyHex() }.getOrNull()
                    _state.update { it.copy(
                        playback = it.playback.copy(speedSec = speed, isLooping = loop),
                        restTimerTotalSeconds = restDuration,
                        restTimerAutoStart = restAutoStart,
                        currentUserPubkey = pubkey,
                    ) }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "init prefs read failed; sticking with defaults", e)
            }
        }
        viewModelScope.launch {
            cruxRelayManager.state.collect { relayState ->
                _state.update {
                    it.copy(
                        ble = it.ble.copy(hostedRelayClientCount = relayState.clientCount),
                    )
                }
            }
        }
        viewModelScope.launch {
            try {
                userPreferences.gradeScale.collect { scale ->
                    _state.update { it.copy(gradeScale = scale) }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "gradeScale collect terminated", e)
            }
        }
        viewModelScope.launch {
            try {
                userPreferences.ledHoldColors.collect { colors ->
                    _state.update { it.copy(ledColors = colors) }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "ledHoldColors collect terminated", e)
            }
        }
        viewModelScope.launch {
            try {
                combine(
                    userPreferences.dualBoulderAllowOverlap,
                    userPreferences.dualBoulderCustomColorsEnabled,
                    userPreferences.dualBoulderLedColors,
                ) { allowOverlap, customColorsEnabled, customColors ->
                    Triple(allowOverlap, customColorsEnabled, customColors)
                }.collect { (allowOverlap, customColorsEnabled, customColors) ->
                    dualBoulderCacheKey = null
                    _state.update { current ->
                        val revalidated = current.pairedBoulder?.let { paired ->
                            revalidatePairedBoulder(
                                primaryBrand = current.climb?.brand,
                                primaryLayoutId = current.climb?.layoutId ?: 0L,
                                primaryHolds = current.holds,
                                primaryFrames = current.climb?.frames.orEmpty(),
                                placements = current.placements,
                                paired = paired,
                                allowOverlap = allowOverlap,
                            )
                        }
                        current.copy(
                            dualBoulderAllowOverlap = allowOverlap,
                            dualBoulderCustomColorsEnabled = customColorsEnabled,
                            dualBoulderLedColors = customColors,
                            pairedBoulder = revalidated,
                        )
                    }
                    refreshActiveBoardReference()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "dualBoulder preferences collect terminated", e)
            }
        }
        viewModelScope.launch {
            try {
                var previousCapacity = BoardControllerProfiles
                    .forBoard(bleConnection.connectedBoard)
                    .connectionCapacity
                var previousResolvedMode = _state.value.boardSendMode
                combine(
                    userPreferences.singleConnectionBoardSendMode,
                    userPreferences.multiConnectionBoardSendMode,
                    bleConnection.connectedBoardDescriptor,
                    cruxRelayManager.state,
                ) { singleMode, multiMode, board, relayState ->
                    val capacity = BoardControllerProfiles.forBoard(board).connectionCapacity
                    BoardSendModePolicy.resolve(
                        connectionCapacity = capacity,
                        singleConnectionMode = singleMode,
                        multiConnectionMode = multiMode,
                        hostingForOthers = relayState.clientCount > 0,
                    ) to capacity
                }.distinctUntilChanged().collect { (mode, capacity) ->
                    val shouldAutoSend = BoardSendModePolicy
                        .shouldAutoSendAfterCapacityResolution(
                            previousCapacity = previousCapacity,
                            currentCapacity = capacity,
                            previousResolvedMode = previousResolvedMode,
                            resolvedMode = mode,
                        )
                    previousCapacity = capacity
                    previousResolvedMode = mode
                    _state.update { it.copy(boardSendMode = mode) }
                    if (shouldAutoSend &&
                        bleConnection.connectionState.value == ConnectionState.CONNECTED
                    ) {
                        sendAutomaticallyIfEnabled()
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "capacity-specific board send mode collect terminated", e)
            }
        }
        // Keep the playback controls honest about whether a frame can land.
        // Three inputs matter: the link can drop, a legacy session queue can
        // take the wall over while this screen is open, and a group can form
        // on the board — and a group is the case where a frame does not fail
        // loudly, it arrives as a whole-climb projection and leaves the wall
        // on frame 1.
        viewModelScope.launch {
            try {
                kotlinx.coroutines.flow.combine(
                    bleConnection.connectionState,
                    sessionQueueManager.state,
                ) { _, _ -> sendController.canSendToBoard() }
                    .distinctUntilChanged()
                    .collect { canReach ->
                        _state.update {
                            it.copy(playback = it.playback.copy(canReachBoard = canReach))
                        }
                    }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "canReachBoard collect terminated", e)
            }
        }
        viewModelScope.launch {
            try {
                // Track previous state to only auto-send on genuine first-connect,
                // not on SENDING->CONNECTED transitions (which caused a send loop on Android 9).
                var prevConnState = bleConnection.connectionState.value
                bleConnection.connectionState.collect { connState ->
                    val wasDisconnectedOrConnecting = prevConnState == ConnectionState.DISCONNECTED
                        || prevConnState == ConnectionState.CONNECTING
                    val justFinishedSending = prevConnState == ConnectionState.SENDING
                        && connState == ConnectionState.CONNECTED
                    prevConnState = connState

                    _state.update {
                        it.copy(
                            ble = it.ble.copy(
                                connectionState = connState,
                                connectedViaRelay = connState != ConnectionState.DISCONNECTED &&
                                    bleConnection.connectedBoard?.isCruxRelay == true,
                            ),
                        )
                    }

                    val climbState = _state.value
                    if (connState == ConnectionState.CONNECTED &&
                        wasDisconnectedOrConnecting &&
                        // The size check connected to light its own holds: the climb would replace them.
                        !bleConnection.isKeptAliveBy(BoardConnectionOwner.SIZE_CHECK) &&
                        BoardProjectionPolicy.hasSendablePayload(
                            brand = climbState.climb?.brand,
                            holdCount = climbState.holds.size,
                            frames = climbState.climb?.frames,
                        )
                    ) {
                        sendAutomaticallyIfEnabled()
                    }

                    // Auto-disconnect after a send is now driven entirely by
                    // BoardBleConnection's idle timer (Settings → BLE auto-
                    // disconnect). The send path re-arms it from its finally
                    // block so the timer never fires mid-send.
                    // Don't call clearClimb() here -- BleConnectionViewModel.onBoardDisconnected()
                    // handles the transition to LAST_CLIMB advertising.
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "BLE connectionState collect terminated", e)
            }
        }
        viewModelScope.launch {
            try {
                zoneManager.zones.collect { zones ->
                    _state.update { it.copy(zones = zones) }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "zones collect terminated", e)
            }
        }
        loadClimb(currentClimbUuid, currentAngle, fitAngle = true)
    }

    fun clearError() {
        _state.update { it.copy(error = null) }
    }

    /** Open the confirm-delete dialog for the currently-displayed climb.
     *  No-op when the climb isn't an own published cruxcoach climb —
     *  the UI already gates the action button on the same predicate, but
     *  we re-check here so an out-of-band caller can't bypass it. */
    fun requestCommunityDelete() {
        val climb = _state.value.climb ?: return
        val signer = _state.value.currentUserPubkey ?: return
        if (climb.origin != "cruxcoach") return
        if (climb.createdByPubkey != signer) return
        _state.update {
            it.copy(
                communityDeleteDialog = CommunityDeleteDialogState(
                    uuid = climb.uuid,
                    kilterAlsoPublished = climb.kilterStatus == "synced",
                ),
            )
        }
    }

    fun dismissCommunityDeleteDialog() {
        _state.update { it.copy(communityDeleteDialog = null) }
    }

    /**
     * Open the local-only delete confirm for a draft climb (sync_status
     * 'draft' / 'failed' / NULL — never made it to a relay). The
     * actual deletion is gated at the SQL layer too via
     * [com.cruxcoach.data.repository.BoardRepository.deleteLocalClimb]
     * (`source='local' AND nostr_event_id IS NULL`), so even a UI bug
     * that opens this for a published row would silently no-op
     * server-side.
     */
    fun requestDraftDelete() {
        val climb = _state.value.climb ?: return
        val signer = _state.value.currentUserPubkey ?: return
        if (climb.origin != "cruxcoach") return
        if (climb.createdByPubkey != signer) return
        _state.update {
            it.copy(
                draftDeleteDialog = DraftDeleteDialogState(
                    uuid = climb.uuid,
                    name = climb.name,
                ),
            )
        }
    }

    fun dismissDraftDeleteDialog() {
        _state.update { it.copy(draftDeleteDialog = null) }
    }

    /** Run a draft (local-only) deletion. The repository call is
     *  idempotent and gated by `source='local' AND nostr_event_id IS
     *  NULL` so it's safe even on a sync race. [onDeleted] is invoked
     *  on success so the screen can pop back. */
    fun confirmDraftDelete(onDeleted: () -> Unit) {
        val dialog = _state.value.draftDeleteDialog ?: return
        if (dialog.isInProgress) return
        _state.update { it.copy(draftDeleteDialog = dialog.copy(isInProgress = true)) }
        viewModelScope.launch {
            val ok = runCatching {
                withContext(Dispatchers.IO) {
                    boardRepository.deleteLocalClimb(dialog.uuid)
                }
                true
            }.getOrElse { e ->
                Log.w(TAG, "draft delete failed uuid=${dialog.uuid}", e)
                false
            }
            _state.update { it.copy(draftDeleteDialog = null) }
            if (ok) {
                // Browser cache stale — the deleted draft must drop
                // on its next refresh. Same flag the editor uses for
                // save/delete so back-nav from either screen lands
                // on a consistent list.
                climbNavState.creatorDataChanged = true
                onDeleted()
            }
        }
    }

    /**
     * Run the actual deletion. Best-effort across the relay pool — even
     * with `accepted == 0` the local row is tombstoned so the user sees
     * an immediate UI effect; any future re-import via Live-Sub is
     * absorbed by the L3 is_deleted=1 guard. [onDeleted] is invoked
     * on a successful Done outcome so the screen can navigate back.
     */
    fun confirmCommunityDelete(onDeleted: () -> Unit) {
        val dialog = _state.value.communityDeleteDialog ?: return
        if (dialog.isInProgress) return
        _state.update { it.copy(communityDeleteDialog = dialog.copy(isInProgress = true)) }
        viewModelScope.launch {
            val outcome = runCatching { communityClimbDeleter.delete(dialog.uuid) }
                .onFailure { Log.w(TAG, "community delete threw uuid=${dialog.uuid}", it) }
                .getOrNull()
            val feedback: CommunityDeleteFeedback = when (outcome) {
                is com.cruxcoach.android.community.CommunityClimbDeleter.Outcome.Done ->
                    CommunityDeleteFeedback.Done(
                        attempted = outcome.attempted,
                        accepted = outcome.accepted,
                        kilterAlsoPublished = outcome.kilterWasPublished,
                    )
                is com.cruxcoach.android.community.CommunityClimbDeleter.Outcome.LocalTombstoneFailed ->
                    CommunityDeleteFeedback.LocalTombstoneFailed(
                        attempted = outcome.attempted,
                        accepted = outcome.accepted,
                        kilterAlsoPublished = outcome.kilterWasPublished,
                    )
                com.cruxcoach.android.community.CommunityClimbDeleter.Outcome.NotOwner ->
                    CommunityDeleteFeedback.NotOwner
                com.cruxcoach.android.community.CommunityClimbDeleter.Outcome.NotOurClimb ->
                    CommunityDeleteFeedback.NotOurClimb
                com.cruxcoach.android.community.CommunityClimbDeleter.Outcome.NotFound ->
                    CommunityDeleteFeedback.NotFound
                null -> CommunityDeleteFeedback.Failed
            }
            _state.update {
                it.copy(
                    communityDeleteDialog = null,
                    communityDeleteFeedback = feedback,
                )
            }
            if (feedback is CommunityDeleteFeedback.Done) {
                // Browser cache is stale: the deleted publication must
                // drop on its next refresh. Same flag the editor uses
                // for save/delete so back-nav from either screen lands
                // on a consistent list.
                climbNavState.creatorDataChanged = true
                onDeleted()
            }
        }
    }

    fun consumeCommunityDeleteFeedback() {
        _state.update { it.copy(communityDeleteFeedback = null) }
    }

    /**
     * Publish the currently-displayed OWN Kilter climb to the CruxCoach
     * community. The UI gates the action on [ClimbDetailState.canPublishAsMine];
     * [com.cruxcoach.android.community.OwnKilterClimbPublisher] re-checks the
     * authorship gate (connected-account userUuid identity) so an
     * out-of-band caller can never publish someone else's work.
     */
    fun publishOwnClimb() {
        val climb = _state.value.climb ?: return
        if (_state.value.isOwnPublishInProgress) return
        _state.update { it.copy(isOwnPublishInProgress = true) }
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching { ownClimbPublisher.publish(climb.uuid) }
                    .onFailure { Log.w(TAG, "publishOwnClimb threw uuid=${climb.uuid}", it) }
                    .getOrNull()
            }
            val feedback = when (outcome) {
                is com.cruxcoach.android.community.OwnKilterClimbPublisher.Outcome.Published ->
                    OwnPublishFeedback.Published
                com.cruxcoach.android.community.OwnKilterClimbPublisher.Outcome.NotAuthor ->
                    OwnPublishFeedback.NotAuthor
                com.cruxcoach.android.community.OwnKilterClimbPublisher.Outcome.NoNostrIdentity ->
                    OwnPublishFeedback.NoNostrIdentity
                com.cruxcoach.android.community.OwnKilterClimbPublisher.Outcome.AlreadyPublished ->
                    OwnPublishFeedback.AlreadyPublished
                is com.cruxcoach.android.community.OwnKilterClimbPublisher.Outcome.Failed,
                null -> OwnPublishFeedback.Failed
            }
            _state.update {
                it.copy(isOwnPublishInProgress = false, ownPublishFeedback = feedback)
            }
            if (feedback == OwnPublishFeedback.Published) {
                // Provenance changed in place (origin→cruxcoach, owner set,
                // published) — reload so the detail header, setter profile
                // and owner-gated actions reflect the community state, and
                // drop the stale cached page. The browser cache is stale
                // too (community badge / origin filters).
                _pageCache.update { it - climb.uuid }
                climbNavState.creatorDataChanged = true
                loadClimb(currentClimbUuid, currentAngle)
            }
        }
    }

    fun consumeOwnPublishFeedback() {
        _state.update { it.copy(ownPublishFeedback = null) }
    }

    /**
     * Which board the layer rack is currently staged for, or null when there is
     * nothing connected to stage against.
     *
     * Only Quantum has more than one layer, so only Quantum can strand a
     * preview on the wrong controller; every other board reports null here and
     * leaves the rack untouched.
     */
    private fun connectedLayerBoard(
        board: com.cruxcoach.android.ble.DiscoveredBoard?,
        model: QuantumBoardModel?,
    ): BoardLayerBoardIdentity? {
        if (board == null || board.boardBrand != BoardBrand.QUANTUM || model == null) return null
        val physical = runCatching { PhysicalBoardIdentity.resolve(board) }.getOrNull() ?: return null
        return BoardLayerBoardIdentity(physical.value, model.productSizeId)
    }

    /**
     * Everything in flight that belonged to the variant being left behind.
     *
     * Climb and angle are the same kind of change as far as the board is
     * concerned — both replace the holds — so both have to tear down the same
     * things. Keeping that in one place rather than two is the point: the two
     * paths had already drifted apart once, and the half that forgot to cancel
     * let a finished send mark the newly shown variant as lit.
     */
    private var dualBoulderJob: Job? = null
    private var dualBoulderCacheKey: String? = null
    private var dualBoulderCompatibleEntries: Map<String, Pair<BoulderSide?, String>> = emptyMap()

    private fun stopWorkForPreviousVariant() {
        playbackController.stopPlayback()
        sendController.cancelSend()
        loadJob?.cancel()
        dualBoulderJob?.cancel()
        quantumFollowJob?.cancel()
        lightWhenConnectedJob?.cancel()
    }

    fun switchClimb(uuid: String, angle: Int) {
        if (uuid == currentClimbUuid && (angle == currentAngle || angle == currentAngleFittedFrom)) return
        ascentLogger.finishQuickSequence()
        Log.d(TAG, "switchClimb: $uuid angle=$angle (was: $currentClimbUuid)")
        // Decided from the page being left, before the rack hears of the new one.
        quantumFollowSlot = QuantumLayerUiPolicy.followSlotAfterLeaving(
            state = boardLayerManager.state.value,
            leavingClimbUuid = currentClimbUuid,
            armedSlot = quantumFollowSlot,
        )
        quantumFollowDue = quantumFollowSlot != null
        currentClimbUuid = uuid
        currentAngle = angle
        currentAngleFittedFrom = null
        stopWorkForPreviousVariant()
        // Reset BLE send state so a stale isSending=true from the previous climb
        // doesn't block auto-send for the new climb.
        val currentConn = bleConnection.connectionState.value
        // Use cached page state if available to avoid loading flash during pager swipe
        val cached = _pageCache.value[uuid]?.takeIf { matchesLinkAuthor(uuid, it.climb?.createdByPubkey) }
        if (cached != null) {
            _state.update { current -> cached.withLiveDeviceState(current).copy(
                ascent = AscentFormState(),
                listDialog = ListDialogState(),
                selectedBoardLayerSlot = null,
                selectedBoardLayerColor = null,
                ble = current.ble.copy(
                    connectionState = currentConn,
                    isSending = false,
                    success = false,
                    error = null,
                    warning = null,
                ),
            ) }
        } else {
            _state.update { it.copy(
                isLoading = true,
                error = null,
                isMirrored = false,
                ble = it.ble.copy(
                    connectionState = currentConn,
                    isSending = false,
                    success = false,
                    error = null,
                    warning = null,
                ),
                playback = it.playback.copy(showPreview = false),
                ascent = AscentFormState(),
                listDialog = it.listDialog.copy(show = false),
                selectedBoardLayerSlot = null,
                selectedBoardLayerColor = null,
                pairedBoulder = null,
                dualBoulderPicker = DualBoulderPickerState(),
                showDeliveryModeChoice = false,
            ) }
        }
        loadClimb(uuid, angle, fitAngle = true)
    }

    fun onAngleSelected(angle: Int) {
        if (angle == currentAngle) return
        ascentLogger.finishQuickSequence()
        // Only clearing isSending in the state below used to leave the send
        // itself running: it came back past its last suspension point and
        // marked the angle now on screen as lit, with the other angle's holds
        // on the wall. The send controller fences the residual window after
        // the last suspension; this closes the one that was open for the
        // whole job.
        stopWorkForPreviousVariant()
        currentAngle = angle
        currentAngleFittedFrom = null
        _state.update { current ->
            current.copy(
                isLoading = true,
                error = null,
                angle = angle,
                ble = current.ble.copy(isSending = false, success = false, error = null),
                selectedBoardLayerSlot = null,
                selectedBoardLayerColor = null,
            )
        }
        loadClimb(currentClimbUuid, angle)
    }

    /**
     * Build the angle picker for [climb]. A climb can be climbed at every
     * angle its board physically supports, not just the angles it already has
     * community stats for. The statted angles (which carry the community
     * grade/quality) are merged with the board's supported angles; any extra
     * angle becomes a pickable option with no grade. The setter's own angle
     * (a community climb is created at a single angle) is flagged so it stays
     * visible as info while the climb opens up to the full range.
     *
     * The supported set is board-specific so no nonsensical angle is offered:
     *  - Aurora-protocol boards adjust continuously → every angle that board's
     *    catalogue is actually used at (data-driven from climb_stats).
     *  - MoonBoard is fixed-config → only the handful of angles the specific
     *    variant is built for (e.g. Masters 2017 = 25°/40°, 2016 = 40°).
     */
    private fun buildAngleOptions(climb: ClimbWithStats, statted: List<AngleOption>): List<AngleOption> {
        // A community climb has one stats row = the angle the setter chose;
        // imported climbs are angle-agnostic, so there's no single setter angle.
        val setterAngle = setterAngleOf(climb, statted)
        val supported = supportedAnglesFor(climb)
        val byAngle = statted.associateBy { it.angle }
        val allAngles = (byAngle.keys + supported).toSortedSet()
        // Defensive: if nothing resolved, fall back to the statted angles so
        // the picker is never emptier than before.
        val source = allAngles.ifEmpty { byAngle.keys.toSortedSet() }
        return source.map { a ->
            (byAngle[a] ?: AngleOption(a, null, null, null, 0.0))
                .copy(isSetterAngle = a == setterAngle)
        }
    }

    private fun setterAngleOf(climb: ClimbWithStats, statted: List<AngleOption>): Int? =
        if (climb.origin == "cruxcoach") statted.firstOrNull()?.angle else null

    /** The angles [climb]'s board is set up at, as [buildAngleOptions] offers them; empty when unknown. */
    private fun supportedAnglesFor(climb: ClimbWithStats): Set<Int> {
        val brand = BoardBrand.fromWire(climb.boardBrand)
        return when {
            brand.usesAuroraProtocol -> {
                // Pass the climb's own brand: layout ids collide across brands
                // (layout 1 = Kilter Original AND Grasshopper/So iLL/Touchstone),
                // so an unscoped lookup would union other brands' angle ranges.
                val cacheKey = climb.layoutId.toInt() to climb.boardBrand
                supportedAnglesCache[cacheKey] ?: PerfLogger.trace("loadClimb.supportedAngles") {
                    boardRepository
                        .getSupportedAnglesForLayout(climb.layoutId.toInt(), climb.boardBrand)
                        .toSet()
                }.also { loaded ->
                    // Do not retain an empty result: the first detail can race a
                    // just-started catalogue import, and the completed import
                    // must be allowed to populate the picker later.
                    if (loaded.isNotEmpty()) supportedAnglesCache.putIfAbsent(cacheKey, loaded)
                }
            }
            brand == BoardBrand.MOONBOARD ->
                MoonBoardVariant.fromLayoutId(climb.layoutId)?.angles?.toSet() ?: emptySet()
            else -> emptySet()
        }
    }

    /** A climb as navigation opens it: at [angle], or with [fitAngle] at the angle [ClimbAngleFit] picks
     *  when the climb or its board does not have [angle]. Null when the climb is not in the board DB. */
    private class OpenedClimb(val climb: ClimbWithStats, val angle: Int, val statted: List<AngleOption>)

    private fun openClimb(uuid: String, angle: Int, fitAngle: Boolean): OpenedClimb? {
        val climb = boardRepository.getClimbByUuidAnySpelling(uuid, angle)
            ?.takeIf { matchesLinkAuthor(uuid, it.createdByPubkey) } ?: return null
        val statted = boardRepository.getAnglesForClimb(uuid)
        if (!fitAngle) return OpenedClimb(climb, angle, statted)
        val fitted = ClimbAngleFit.fit(
            requested = angle,
            brand = climb.brand,
            climbAngles = statted.map { it.angle },
            boardAngles = supportedAnglesFor(climb),
            setterAngle = setterAngleOf(climb, statted),
        )
        if (fitted == angle) return OpenedClimb(climb, angle, statted)
        // The row carries the grade and stats of one angle, so read it again at the fitted one.
        val atFitted = boardRepository.getClimbByUuidAnySpelling(uuid, fitted)
            ?.takeIf { matchesLinkAuthor(uuid, it.createdByPubkey) }
            ?: return OpenedClimb(climb, angle, statted)
        Log.d(TAG, "openClimb: $uuid has no $angle°, opened at $fitted°")
        return OpenedClimb(atFitted, fitted, statted)
    }

    private fun loadClimb(uuid: String, angle: Int, fitAngle: Boolean = false) {
        // A cached/preloaded page must never display media from its neighbour.
        _state.update { it.copy(betaLinks = emptyList()) }
        loadJob = viewModelScope.launch {
            try {
                PerfLogger.navMilestone("loadClimb start ($uuid)")
                var shownAngle = angle
                withContext(Dispatchers.IO) {
                    // Indexed spellings first, normalized scan only on a miss.
                    val opened = PerfLogger.trace("loadClimb.getClimbByUuid") {
                        openClimb(uuid, angle, fitAngle)
                    }
                    val climb = opened?.climb
                    if (opened != null) shownAngle = opened.angle
                    if (climb != null) {
                        // FEAT-027: a MoonBoard climb has no Aurora
                        // product_size / board_images / placement-LED rows —
                        // its visualization is procedural from `frames`.
                        // Skip every Kilter-only board-geometry lookup.
                        val isMoonBoard = !climb.brand.usesAuroraPlacements
                        val allFrames = BoardClimbParser.parseMultiFrames(climb.frames)
                        val isRoute = allFrames.size > 1
                        val holds = allFrames.firstOrNull() ?: emptyList()
                        // FEAT-031: fetch geometry for the CLIMB's own board
                        // brand (Aurora layout/size/placement ids are namespaced
                        // by board_brand; defaulting to "kilter" renders the
                        // wrong board for Tension/Grasshopper/etc.).
                        val brand = climb.brand.wireValue
                        val placementMap = if (isMoonBoard) emptyMap() else
                            PerfLogger.trace("loadClimb.placements") { placementMapFor(brand) }
                        val prefSizeId = userPreferences.boardProductSizeId.first()
                        val prefLayoutId = userPreferences.boardLayoutId.first()
                        val effectiveBoard = if (isMoonBoard) null else pickEffectiveBoardForClimb(
                            // The CANONICAL uuid: canRenderClimbOnSize and
                            // getProductSizeForClimbRender match climbs.uuid
                            // exactly, so the spelling the caller navigated
                            // with would miss and drop the pick through to
                            // the user's own board.
                            climbUuid = climb.uuid,
                            climbLayoutId = climb.layoutId.toInt(),
                            preferredSizeId = prefSizeId,
                            preferredLayoutId = prefLayoutId,
                            boardBrand = brand,
                        )
                        val boardSize = effectiveBoard?.let { (sizeId, _) ->
                            boardRepository.getProductSize(sizeId, brand)
                        }
                        val boardImages = effectiveBoard?.let { (sizeId, layoutId) ->
                            boardRepository.getBoardImages(sizeId, layoutId, brand)
                        } ?: emptyList()
                        val identityUuids = boardRepository.equivalentClimbUuids(climb.uuid)
                        val userAscents = PerfLogger.trace("loadClimb.userHistory") {
                            mergedClimbHistory(identityUuids, personalBoardRepo::getUserHistoryForClimb)
                        }
                        val isFavorited = identityUuids.any(personalBoardRepo::isClimbFavorited)
                        val isIgnored = identityUuids.any(personalBoardRepo::isClimbIgnored)
                        val personalNote = identityUuids.asSequence()
                            .mapNotNull(personalBoardRepo::getClimbNote).firstOrNull().orEmpty()
                        val personalNoteDraft = personalNoteDrafts[climb.uuid] ?: personalNote
                        val personalNoteStatus = personalNoteSaveStatuses[climb.uuid]
                            ?: PersonalNoteSaveStatus.IDLE
                        val betaLinks = boardRepository.getClimbBetaLinks(
                            climb.brand.wireValue,
                            climb.uuid,
                            shownAngle,
                        )
                        val angles = buildAngleOptions(climb, opened?.statted.orEmpty())
                        val isMirrorable = BoardConstants.isLayoutMirrorable(
                            climb.brand, climb.layoutId.toInt()
                        )
                        // Authorship-gated publish action (own Kilter climbs).
                        // Cheap (two indexed lookups); never throws — a read
                        // failure just hides the action.
                        val canPublishAsMine =
                            ownClimbPublisher.isPublishableAsMine(climb.uuid)

                        mirrorPlacementMap = if (effectiveBoard == null) emptyMap() else
                            PerfLogger.trace("loadClimb.mirrorMap") {
                                // Derive the mirror map geometrically (pure
                                // horizontal reflection of placements). The DB
                                // getMirrorPlacementMap path reads the `holes`
                                // table, which is never populated for any board,
                                // so it always returned empty and fell through to
                                // this fallback anyway — and it was brand-blind
                                // (defaulted to Kilter). Call the geometric path
                                // directly: correct for every mirrorable board.
                                computeMirrorMapFromPlacements(placementMap, boardSize)
                            }
                        originalAllFrames = allFrames

                        val useSetterSpeed = userPreferences.routeUseSetterSpeed.first()
                        val speedOverride = if (useSetterSpeed && isRoute && climb.framesPace > 0) {
                            climb.framesPace.toFloat() / 1000f
                        } else null

                        _state.update { s ->
                            s.copy(
                                isLoading = false,
                                error = null,
                                logbookOnly = null,
                                climb = climb,
                                betaLinks = betaLinks,
                                holds = holds,
                                placements = placementMap,
                                boardSize = boardSize,
                                boardImages = boardImages,
                                userAscents = userAscents,
                                angle = shownAngle,
                                isFavorited = isFavorited,
                                isIgnored = isIgnored,
                                personalNote = personalNote,
                                personalNoteDraft = personalNoteDraft,
                                personalNoteSaveStatus = personalNoteStatus,
                                availableAngles = angles,
                                isMirrorable = isMirrorable,
                                canPublishAsMine = canPublishAsMine,
                                // Seed setter profile synchronously with the
                                // local fallback (`setter_username` from the
                                // blob, or the npub-short stub). Async Kind 0
                                // lookup overwrites it below if richer data
                                // is available on relays.
                                setterProfile = seedSetterProfile(climb),
                                playback = s.playback.copy(
                                    allFrames = allFrames,
                                    currentFrameIndex = 0,
                                    totalFrames = allFrames.size,
                                    isRoute = isRoute,
                                    speedSec = speedOverride ?: s.playback.speedSec
                                )
                            )
                        }
                        _pageCache.update { it + (uuid to _state.value) }
                        PerfLogger.navMilestone("loadClimb complete ($uuid)")
                        // If navigated from the browser's compatibility filter,
                        // automatically pair the loaded climb with the active boulder.
                        val autoPairRef = sessionAutoPairRef
                        if (autoPairRef != null &&
                            !isRoute &&
                            autoPairRef.climbUuid != climb.uuid &&
                            autoPairRef.boardBrand == climb.boardBrand &&
                            autoPairRef.layoutId == climb.layoutId &&
                            DualBoulderPolicy.isEligibleBoardBrand(climb.brand)
                        ) {
                            val currentState = _state.value
                            val autoPaired = buildPairedBoulderFromReference(
                                primary = climb,
                                primaryHolds = currentState.holds,
                                placements = currentState.placements,
                                reference = autoPairRef,
                                allowOverlap = currentState.dualBoulderAllowOverlap,
                            )
                            if (autoPaired != null) {
                                _state.update { it.copy(pairedBoulder = autoPaired) }
                            }
                        }
                        refreshActiveBoardReference()
                        if (!followLitQuantumRoute()) sendAutomaticallyIfEnabled()
                        // Fire-and-forget Kind 0 lookup. Doesn't block UI;
                        // updates state when the relay responds (or skips
                        // silently if not). Only relevant for community
                        // climbs — Kilter-Original climbs already have
                        // setter_username populated from the API.
                        loadSetterProfileFromNostr(climb)
                    } else {
                        // Climb absent from the board DB even after the
                        // normalized fallback. Before dead-ending on the raw
                        // diagnostic error, check whether the user has local
                        // logbook history for this uuid (e.g. a Kilter ascent
                        // imported via FEAT-030 for a new-PowerSync-world climb
                        // we never mirrored). If so, render the friendly
                        // logbook-only state from what the ascent rows carry,
                        // and keep the uuid/angle diagnostic out of the UI.
                        val history = PerfLogger.trace("loadClimb.notFound.userHistory") {
                            personalBoardRepo.getUserHistoryForClimb(uuid)
                        }
                        if (history.isNotEmpty()) {
                            _state.update {
                                it.copy(
                                    isLoading = false,
                                    error = null,
                                    climb = null,
                                    userAscents = history,
                                    logbookOnly = LogbookOnlyState(uuid = uuid, ascents = history),
                                )
                            }
                        } else {
                            _state.update {
                                it.copy(
                                    isLoading = false,
                                    logbookOnly = null,
                                    error = context.getString(R.string.error_climb_not_found, uuid, angle),
                                )
                            }
                        }
                    }
                }
                // Back on the main thread, where switchClimb and onAngleSelected change the climb:
                // keep the angle the climb opened at, unless the user has moved on meanwhile.
                if (shownAngle != angle && currentClimbUuid == uuid && currentAngle == angle) {
                    currentAngle = shownAngle
                    currentAngleFittedFrom = angle
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(isLoading = false, error = e.message) }
            }
        }
    }

    /**
     * Build a [SetterProfile] using only the locally-known data. For
     * Kilter-Original climbs this returns null (existing setter_username
     * display path is enough). For CruxCoach climbs this falls back to
     * `setter_username` from the row, or the `npub:<short>` stub if even
     * that is missing.
     */
    private fun seedSetterProfile(climb: ClimbWithStats): SetterProfile? {
        if (climb.origin != "cruxcoach") return null
        val setterUsername = climb.setterUsername?.takeIf { it.isNotBlank() }
        val pubkey = climb.createdByPubkey
        val displayName = setterUsername
            ?: pubkey?.let { "npub:${it.take(16)}" }
            ?: "Unbekannt"
        return SetterProfile(
            displayName = displayName,
            pictureUrl = null,
            isCommunity = true,
        )
    }

    /**
     * Async Kind-0 lookup for the climb's setter, lazy-loaded into the
     * detail screen. No-op for non-community climbs and for climbs
     * without a [createdByPubkey] (Kilter-imported rows). When the
     * profile resolves, [SetterProfile.displayName] is rebuilt with the
     * `display_name → setter_username → npub:short` fallback chain and
     * `pictureUrl` populated if the setter has set a `picture` field
     * in their Kind 0 metadata.
     */
    private fun loadSetterProfileFromNostr(climb: ClimbWithStats) {
        val pubkey = climb.createdByPubkey?.takeIf { it.isNotBlank() } ?: return
        if (climb.origin != "cruxcoach") return
        viewModelScope.launch {
            val profile = runCatching { nostrProfileManager.getProfile(pubkey) }.getOrNull()
                ?: return@launch
            // Only update if we got something more specific than what's
            // already shown — avoids triggering a stutter when the cache
            // returns the same data we seeded with.
            val newDisplayName = profile.displayName?.takeIf { it.isNotBlank() }
                ?: climb.setterUsername?.takeIf { it.isNotBlank() }
                ?: "npub:${pubkey.take(16)}"
            _state.update { s ->
                if (s.climb?.uuid != climb.uuid) return@update s   // user navigated away
                s.copy(setterProfile = SetterProfile(
                    displayName = newDisplayName,
                    pictureUrl = profile.pictureUrl?.takeIf { it.isNotBlank() },
                    isCommunity = true,
                ))
            }
        }
    }

    /** Preloads a climb's visual data into the page cache for smooth pager swiping. */
    fun preloadClimb(uuid: String, angle: Int) {
        if (_pageCache.value.containsKey(uuid)) return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val opened = openClimb(uuid, angle, fitAngle = true) ?: return@withContext
                    val climb = opened.climb
                    // FEAT-027: skip Kilter-only board geometry for MoonBoard climbs.
                    val isMoonBoard = !climb.brand.usesAuroraPlacements
                    val allFrames = BoardClimbParser.parseMultiFrames(climb.frames)
                    val isRoute = allFrames.size > 1
                    val holds = allFrames.firstOrNull() ?: emptyList()
                    val brand = climb.brand.wireValue
                    val placementMap = if (isMoonBoard) emptyMap() else placementMapFor(brand)
                    val prefSizeId = userPreferences.boardProductSizeId.first()
                    val prefLayoutId = userPreferences.boardLayoutId.first()
                    val effectiveBoard = if (isMoonBoard) null else pickEffectiveBoardForClimb(
                        climbUuid = climb.uuid,
                        climbLayoutId = climb.layoutId.toInt(),
                        preferredSizeId = prefSizeId,
                        preferredLayoutId = prefLayoutId,
                        boardBrand = brand,
                    )
                    val boardSize = effectiveBoard?.let { (sizeId, _) ->
                        boardRepository.getProductSize(sizeId, brand)
                    }
                    val boardImages = effectiveBoard?.let { (sizeId, layoutId) ->
                        boardRepository.getBoardImages(sizeId, layoutId, brand)
                    } ?: emptyList()
                    val identityUuids = boardRepository.equivalentClimbUuids(climb.uuid)
                    val userAscents = mergedClimbHistory(identityUuids, personalBoardRepo::getUserHistoryForClimb)
                    val isFavorited = identityUuids.any(personalBoardRepo::isClimbFavorited)
                    val isIgnored = identityUuids.any(personalBoardRepo::isClimbIgnored)
                    val personalNote = identityUuids.asSequence()
                        .mapNotNull(personalBoardRepo::getClimbNote).firstOrNull().orEmpty()
                    val angles = buildAngleOptions(climb, opened.statted)
                    val isMirrorable = BoardConstants.isLayoutMirrorable(
                        climb.brand, climb.layoutId.toInt()
                    )
                    val betaLinks = boardRepository.getClimbBetaLinks(
                        climb.brand.wireValue,
                        climb.uuid,
                        opened.angle,
                    )

                    val pageState = _state.value.copy(
                        isLoading = false,
                        climb = climb,
                        betaLinks = betaLinks,
                        holds = holds,
                        placements = placementMap,
                        boardSize = boardSize,
                        boardImages = boardImages,
                        userAscents = userAscents,
                        angle = opened.angle,
                        isFavorited = isFavorited,
                        isIgnored = isIgnored,
                        personalNote = personalNote,
                        availableAngles = angles,
                        isMirrored = false,
                        isMirrorable = isMirrorable,
                        canPublishAsMine = ownClimbPublisher.isPublishableAsMine(climb.uuid),
                        error = null,
                        ascent = AscentFormState(),
                        listDialog = ListDialogState(),
                        playback = _state.value.playback.copy(
                            allFrames = allFrames,
                            currentFrameIndex = 0,
                            totalFrames = allFrames.size,
                            isRoute = isRoute,
                            showPreview = false,
                            isPlaying = false
                        )
                    )
                    _pageCache.update { it + (uuid to pageState) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "preloadClimb failed for $uuid", e)
            }
        }
    }

    // --- Ascent delegation ---

    fun showAscentDialog() = ascentLogger.showDialog()
    fun quickLogAscent(isSend: Boolean) = ascentLogger.quickLog(isSend)
    fun consumeQuickLogFeedback() = ascentLogger.consumeQuickLogFeedback()
    fun undoQuickLog() = ascentLogger.undoQuickLog()
    fun consumeQuickLogFailure() = _state.update { it.copy(quickLogFailed = false) }
    fun dismissAscentDialog() = ascentLogger.dismissDialog()
    fun updateAscentIsSend(isSend: Boolean) = ascentLogger.updateIsSend(isSend)
    fun updateAscentBidCount(count: Int) = ascentLogger.updateBidCount(count)
    fun updateAscentQuality(quality: Int) = ascentLogger.updateQuality(quality)
    fun updateAscentComment(comment: String) = ascentLogger.updateComment(comment)
    fun updateAscentIsBenchmark(value: Boolean) {
        _state.update { it.copy(ascent = it.ascent.copy(isBenchmark = value)) }
    }
    fun saveAscent() = ascentLogger.save()
    fun editAscent(ascent: AscentWithClimb) = ascentLogger.edit(ascent)
    fun requestDeleteAscent(uuid: String) = ascentLogger.requestDelete(uuid)
    fun dismissDeleteConfirm() = ascentLogger.dismissDeleteConfirm()
    fun confirmDeleteAscent() = ascentLogger.confirmDelete()

    // --- Playback delegation ---

    fun goToFrame(index: Int) = playbackController.goToFrame(index)
    fun nextFrame() = playbackController.nextFrame()
    fun previousFrame() = playbackController.previousFrame()
    fun startPlayback() = playbackController.startPlayback()
    fun stopPlayback() = playbackController.stopPlayback()
    fun toggleLoop() = playbackController.toggleLoop()
    fun togglePreview() = playbackController.togglePreview()
    fun updatePlaybackSpeed(seconds: Float) = playbackController.updateSpeed(seconds)

    // --- BLE send delegation ---

    fun sendToBoard() = sendController.sendToBoard()

    fun clearBoardMismatch() {
        _state.update { it.copy(ble = it.ble.copy(error = null, mismatch = null)) }
    }

    fun selectBoardLayer(slot: Int) {
        val existing = _state.value.boardLayers.layers.firstOrNull { it.slot == slot }
        _state.update {
            it.copy(
                selectedBoardLayerSlot = slot,
                selectedBoardLayerColor = existing?.color ?: boardLayerManager.defaultColor(slot),
            )
        }
    }

    fun selectBoardLayerColor(color: Int) {
        _state.update { it.copy(selectedBoardLayerColor = color) }
    }

    /** Apply the policy's one safe answer atomically. This remains a local
     * selection; assigning or lighting is a separate explicit action. */
    fun selectSuggestedBoardLayer(slot: Int, color: Int) {
        if (slot !in 0 until BoardLayerManager.MAX_LAYER_IDENTITIES ||
            color !in BoardLayerManager.LAYER_COLORS
        ) return
        _state.update {
            it.copy(selectedBoardLayerSlot = slot, selectedBoardLayerColor = color)
        }
    }

    fun assignCurrentToBoardLayer() = sendController.assignCurrentToBoardLayer()
    fun sendBoardLayer(slot: Int) = sendController.sendBoardLayer(slot)
    fun sendAllBoardLayers() = sendController.sendAllBoardLayers()
    fun cancelBoardLayerReplacement(slot: Int) = sendController.cancelBoardLayerReplacement(slot)
    fun removeBoardLayer(slot: Int) = sendController.removeBoardLayer(slot)

    /** The lamp of a climb that this phone has lit on the wall turns it off. */
    fun turnOffLitClimb() {
        val layer = QuantumLayerUiPolicy.litLayerFor(
            boardLayerManager.state.value, _state.value.climb?.uuid,
        ) ?: return
        // Off is off: the next swipe must not light the wall again.
        quantumFollowSlot = null
        quantumFollowDue = false
        quantumFollowJob?.cancel()
        sendController.removeBoardLayer(layer.slot)
    }

    /** The climb on the page next to the route that is already lit: a second
     *  route of this phone, on a free place. The lamp alone would replace the first. */
    fun lightAsExtraRoute() = sendController.sendToBoard(
        automaticLayer = true,
        userInitiated = true,
        quantumAdditional = true,
    )

    /** Every climb of this phone off the wall; other climbers' routes stay. */
    fun turnOffOwnBoardLayers() {
        quantumFollowSlot = null
        quantumFollowDue = false
        quantumFollowJob?.cancel()
        sendController.turnOffOwnLayers()
    }

    /** The whole wall off, other climbers' routes included. The screen asks first. */
    fun clearBoardWall() {
        quantumFollowSlot = null
        quantumFollowDue = false
        quantumFollowJob?.cancel()
        sendController.clearWall()
    }

    /**
     * Swiping on while this phone's route is lit puts the climb now on the page
     * in its place, like the next route in eWalls. It never claims a place: a
     * dark wall, or a route the climber turned off, stays as it is. Returns
     * whether this page load was such a swipe.
     */
    private fun followLitQuantumRoute(): Boolean {
        if (!quantumFollowDue) return false
        quantumFollowDue = false
        val slot = quantumFollowSlot ?: return false
        val climb = _state.value.climb ?: return false
        if (climb.brand != BoardBrand.QUANTUM) return false
        quantumFollowJob?.cancel()
        quantumFollowJob = viewModelScope.launch {
            // Swiping through several climbs settles on each for a moment;
            // only the one the climber stops at goes to the wall.
            delay(QUANTUM_FOLLOW_SETTLE_MS)
            if (bleConnection.automaticProjectionPaused) return@launch
            if (_state.value.climb?.uuid != climb.uuid) return@launch
            if (deliveryDecision()?.target != BoardDeliveryTarget.DIRECT_BOARD) return@launch
            // Swiped back to the climb that is still lit: nothing to send.
            val lit = QuantumLayerUiPolicy.litLayerFor(boardLayerManager.state.value, climb.uuid)
            if (lit?.slot == slot) return@launch
            sendController.sendToBoard(automaticLayer = true, quantumFollowSlot = slot)
        }
        return true
    }

    /**
     * The lamp was pressed with no board connected. The connection sheet opens,
     * and once a board is there this climb goes on it without a second tap. The
     * intent belongs to this climb: it ends when the page changes, when the
     * sheet is closed without a board ([cancelLightWhenConnected]) or when the
     * wait is over.
     */
    fun lightWhenConnected() {
        val uuid = _state.value.climb?.uuid ?: return
        lightWhenConnectedJob?.cancel()
        lightWhenConnectedJob = viewModelScope.launch {
            withTimeoutOrNull(LIGHT_WHEN_CONNECTED_WAIT_MS) {
                combine(
                    bleConnection.connectionState,
                    bleConnection.connectedBoardBrand,
                    boardLayerManager.state,
                ) { connection, brand, layers ->
                    connection == ConnectionState.CONNECTED && (
                        // A Quantum rack is usable once it is bound to this
                        // controller and has read its first route list.
                        brand != BoardBrand.QUANTUM || (
                            layers.board != null &&
                                layers.quantumSyncStatus ==
                                com.cruxcoach.android.ble.QuantumControllerSyncStatus.LIVE
                            )
                        )
                }.first { it }
            } ?: return@launch
            if (_state.value.climb?.uuid != uuid) return@launch
            // The first route list is in, but another app's route in it may not
            // be looked up in the catalogue yet; unknown, it would refuse the lamp.
            if (bleConnection.connectedBoardBrand.value == BoardBrand.QUANTUM) {
                sendController.hydrateQuantumControllerState()
            }
            val decision = deliveryDecision() ?: return@launch
            // With automatic sending the connection itself lights the climb.
            if (decision.target != BoardDeliveryTarget.DIRECT_BOARD || decision.dispatchAutomatically) return@launch
            if (_state.value.ble.isSending) return@launch
            deliverClimb()
        }
    }

    fun cancelLightWhenConnected() {
        lightWhenConnectedJob?.cancel()
        lightWhenConnectedJob = null
    }

    /**
     * Primary detail action. A shared session owns board delivery, so the
     * same surface that lights a directly connected board adds to the shared
     * queue when this device is a host or participant.
     */
    fun deliverClimb() {
        val climbState = _state.value
        val climb = climbState.climb ?: return
        val decision = deliveryDecision() ?: return
        when (decision.target) {
            // A tap on the lamp is an explicit projection request. Quantum may
            // therefore claim the first genuinely free, conflict-free layer
            // without making the user open the layer rack first.
            BoardDeliveryTarget.DIRECT_BOARD -> {
                if (climbState.pairedBoulder == null &&
                    !climbState.playback.isRoute &&
                    DualBoulderPolicy.isEligibleBoardBrand(climb.brand) &&
                    climbState.activeBoardReference != null &&
                    climbState.activeBoardReference.climbUuid != climb.uuid
                ) {
                    _state.update { it.copy(showDeliveryModeChoice = true) }
                    return
                }
                sendController.sendToBoard(
                    automaticLayer = true,
                    userInitiated = true,
                )
            }
            BoardDeliveryTarget.SHARED_QUEUE ->
                sessionQueueManager.addClimb(climb.uuid, climbState.angle)
            BoardDeliveryTarget.NONE -> Unit
        }
    }

    /** Where the lamp's send goes for this climb right now; null before it loaded. */
    private fun deliveryDecision(): BoardDeliveryDecision? {
        val climbState = _state.value
        val climb = climbState.climb ?: return null
        val queueState = sessionQueueManager.state.value
        return BoardDeliveryPolicy.resolve(
            sendMode = climbState.boardSendMode,
            boardBrand = climb.brand,
            sessionRole = queueState.role,
            sessionConnecting = queueState.isConnecting,
            localPlaylist = queueState.isPlaylist &&
                queueState.visibility == SessionVisibility.LOCAL_ONLY,
            boardConnected = sendController.isConnected(),
            hasDirectPayload = BoardProjectionPolicy.hasSendablePayload(
                brand = climb.brand,
                holdCount = climbState.holds.size,
                frames = climb.frames,
            ),
            connectedViaRelay = climbState.ble.connectedViaRelay,
        )
    }

    // --- Favorites & lists ---

    fun toggleFavorite() {
        viewModelScope.launch {
            try {
                val newState = withContext(Dispatchers.IO) {
                    val identities = boardRepository.equivalentClimbUuids(currentClimbUuid)
                    val existing = identities.filter(personalBoardRepo::isClimbFavorited)
                    if (existing.isEmpty()) {
                        personalBoardRepo.toggleFavorite(identities.first())
                        true
                    } else {
                        existing.forEach(personalBoardRepo::toggleFavorite)
                        false
                    }
                }
                _state.update { it.copy(isFavorited = newState) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // SQLite lock contention with the import worker / mid-
                // migration / disk-full would otherwise leave the heart
                // icon in the wrong state and silently kill the
                // coroutine. Log + leave the previous favorite-state
                // visible (no UI flip).
                Log.w(TAG, "toggleFavorite failed", e)
            }
        }
    }

    fun savePersonalNote(note: String) {
        val climbUuid = _state.value.climb?.uuid ?: currentClimbUuid
        val normalized = note.trim().take(1000)
        if (
            _state.value.climb?.uuid == climbUuid &&
            _state.value.personalNote == normalized &&
            _state.value.personalNoteSaveStatus != PersonalNoteSaveStatus.FAILED
        ) return
        personalNoteDrafts[climbUuid] = note.take(1000)
        personalNoteSaveStatuses[climbUuid] = PersonalNoteSaveStatus.SAVING
        personalNoteSaveJobs.remove(climbUuid)?.cancel()
        _state.update { current ->
            if (current.climb?.uuid == climbUuid) {
                current.copy(
                    personalNoteDraft = note.take(1000),
                    personalNoteSaveStatus = PersonalNoteSaveStatus.SAVING,
                )
            } else current
        }
        personalNoteSaveJobs[climbUuid] = viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    // Mirror an explicit edit across the exact identities.
                    // This keeps a later downgrade usable too: released apps
                    // still address the legacy UUID directly.
                    boardRepository.equivalentClimbUuids(climbUuid).forEach { identity ->
                        personalBoardRepo.saveClimbNote(identity, normalized)
                    }
                }
                personalNoteDrafts.remove(climbUuid)
                personalNoteSaveStatuses[climbUuid] = PersonalNoteSaveStatus.SAVED
                _state.update { current ->
                    if (current.climb?.uuid == climbUuid) current.copy(
                        personalNote = normalized,
                        personalNoteDraft = normalized,
                        personalNoteSaveStatus = PersonalNoteSaveStatus.SAVED,
                    )
                    else current
                }
                _pageCache.update { cache ->
                    cache.mapValues { (_, cached) ->
                        if (cached.climb?.uuid == climbUuid) cached.copy(
                            personalNote = normalized,
                            personalNoteDraft = normalized,
                            personalNoteSaveStatus = PersonalNoteSaveStatus.SAVED,
                        )
                        else cached
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "savePersonalNote failed", e)
                personalNoteSaveStatuses[climbUuid] = PersonalNoteSaveStatus.FAILED
                _state.update { current ->
                    if (current.climb?.uuid == climbUuid) {
                        current.copy(personalNoteSaveStatus = PersonalNoteSaveStatus.FAILED)
                    } else current
                }
            }
        }
    }

    fun updatePersonalNoteDraft(note: String) {
        val climbUuid = _state.value.climb?.uuid ?: return
        val bounded = note.take(1000)
        personalNoteDrafts[climbUuid] = bounded
        personalNoteSaveStatuses[climbUuid] = PersonalNoteSaveStatus.IDLE
        _state.update { current ->
            if (current.climb?.uuid == climbUuid) current.copy(
                personalNoteDraft = bounded,
                personalNoteSaveStatus = PersonalNoteSaveStatus.IDLE,
            ) else current
        }
        _pageCache.update { cache ->
            cache.mapValues { (_, cached) ->
                if (cached.climb?.uuid == climbUuid) cached.copy(
                    personalNoteDraft = bounded,
                    personalNoteSaveStatus = PersonalNoteSaveStatus.IDLE,
                ) else cached
            }
        }
    }

    /** Toggle the climb on/off the built-in "Ignored" list. Ignored climbs
     *  are excluded from every browse suggestion. Flags the browser dirty
     *  (creatorDataChanged) so it re-reads its ignore set on return and the
     *  climb drops out of — or comes back into — the list. */
    fun toggleIgnored() {
        viewModelScope.launch {
            try {
                val newState = withContext(Dispatchers.IO) {
                    val identities = boardRepository.equivalentClimbUuids(currentClimbUuid)
                    val existing = identities.filter(personalBoardRepo::isClimbIgnored)
                    if (existing.isEmpty()) {
                        personalBoardRepo.toggleIgnored(identities.first())
                        true
                    } else {
                        existing.forEach(personalBoardRepo::toggleIgnored)
                        false
                    }
                }
                _state.update { it.copy(isIgnored = newState) }
                climbNavState.creatorDataChanged = true
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "toggleIgnored failed", e)
            }
        }
    }

    fun toggleMirror() {
        ascentLogger.finishQuickSequence()
        // A mirror flip replaces every hold that would go to the wall, which
        // makes it the same kind of change as a climb or an angle: whatever is
        // in flight was computed for the other side of the board. Tearing it
        // down here is also what lets the send controller identify a variant by
        // its holds at all — a dropped result is only safe once nothing is
        // still running that could have produced it.
        stopWorkForPreviousVariant()
        val s = _state.value
        val newMirrored = !s.isMirrored
        val frames = if (newMirrored) {
            originalAllFrames.map { frame -> mirrorHolds(frame) }
        } else {
            originalAllFrames
        }
        val holds = if (s.playback.showPreview) {
            frames.flatten()
        } else {
            frames.getOrElse(s.playback.currentFrameIndex) { emptyList() }
        }
        val revalidatedPaired = s.pairedBoulder?.let { paired ->
            revalidatePairedBoulder(
                primaryBrand = s.climb?.brand,
                primaryLayoutId = s.climb?.layoutId ?: 0L,
                primaryHolds = holds,
                primaryFrames = s.climb?.frames.orEmpty(),
                placements = s.placements,
                paired = paired,
                allowOverlap = s.dualBoulderAllowOverlap,
            )
        }
        _state.update { it.copy(
            isMirrored = newMirrored,
            holds = holds,
            pairedBoulder = revalidatedPaired,
            playback = it.playback.copy(allFrames = frames),
            ble = it.ble.copy(isSending = false, success = false, error = null, warning = null),
        ) }
        refreshActiveBoardReference()
        viewModelScope.launch { sendAutomaticallyIfEnabled() }
    }

    // ── Dual-boulder simultaneous display ─────────────────────────────────

    fun openDualBoulderPicker() {
        val s = _state.value
        val climb = s.climb ?: return
        if (!DualBoulderPolicy.isEligibleBoardBrand(climb.brand) || s.playback.isRoute) return
        _state.update {
            it.copy(
                dualBoulderPicker = DualBoulderPickerState(
                    show = true,
                    isLoading = true,
                    query = "",
                )
            )
        }
        refreshDualBoulderCandidates(query = "")
    }

    fun dismissDualBoulderPicker() {
        dualBoulderJob?.cancel()
        _state.update {
            it.copy(dualBoulderPicker = it.dualBoulderPicker.copy(show = false, isLoading = false))
        }
    }

    fun updateDualBoulderSearchQuery(query: String) {
        _state.update {
            it.copy(dualBoulderPicker = it.dualBoulderPicker.copy(query = query, isLoading = true))
        }
        refreshDualBoulderCandidates(query = query)
    }

    fun selectPairedBoulder(candidate: ClimbWithStats) {
        val s = _state.value
        val primary = s.climb ?: return
        if (candidate.uuid == primary.uuid) return
        if (candidate.brand != primary.brand || candidate.layoutId != primary.layoutId) return
        val hydratedCandidate = if (candidate.frames.isNotBlank()) {
            candidate
        } else {
            val cachedFrames = dualBoulderCompatibleEntries[candidate.uuid]?.second.orEmpty()
            if (cachedFrames.isBlank()) return
            candidate.copy(frames = cachedFrames)
        }
        val paired = buildPairedBoulderState(
            primary = primary,
            primaryHolds = s.holds,
            placements = s.placements,
            candidate = hydratedCandidate,
            allowOverlap = s.dualBoulderAllowOverlap,
        ) ?: return

        ascentLogger.finishQuickSequence()
        sendController.cancelSend()
        dualBoulderJob?.cancel()
        _state.update {
            it.copy(
                pairedBoulder = paired,
                dualBoulderPicker = it.dualBoulderPicker.copy(show = false, isLoading = false),
                ble = it.ble.copy(isSending = false, success = false, error = null, warning = null),
            )
        }
        viewModelScope.launch { sendAutomaticallyIfEnabled() }
    }

    fun clearPairedBoulder() {
        sessionAutoPairRef = null
        if (_state.value.pairedBoulder == null) return
        ascentLogger.finishQuickSequence()
        sendController.cancelSend()
        _state.update {
            it.copy(
                pairedBoulder = null,
                ble = it.ble.copy(isSending = false, success = false, error = null, warning = null),
            )
        }
        refreshActiveBoardReference()
        viewModelScope.launch { sendAutomaticallyIfEnabled() }
    }

    fun dismissDeliveryModeChoice() {
        _state.update { it.copy(showDeliveryModeChoice = false) }
    }

    fun combineWithActiveBoardReference() {
        val s = _state.value
        val primary = s.climb ?: return
        val ref = s.activeBoardReference ?: return
        if (ref.climbUuid == primary.uuid) return
        val paired = buildPairedBoulderFromReference(
            primary = primary,
            primaryHolds = s.holds,
            placements = s.placements,
            reference = ref,
            allowOverlap = s.dualBoulderAllowOverlap,
        ) ?: run {
            _state.update { it.copy(showDeliveryModeChoice = false) }
            return
        }
        ascentLogger.finishQuickSequence()
        sendController.cancelSend()
        _state.update {
            it.copy(
                pairedBoulder = paired,
                showDeliveryModeChoice = false,
                ble = it.ble.copy(isSending = false, success = false, error = null, warning = null),
            )
        }
        if (sendController.isConnected()) {
            sendController.sendToBoard(automaticLayer = false, userInitiated = true)
        }
    }

    fun replaceActiveBoardReference() {
        val s = _state.value
        val primary = s.climb ?: return
        sessionAutoPairRef = null
        ascentLogger.finishQuickSequence()
        sendController.cancelSend()
        runCatching {
            climbNavState.setLocalDisplayedClimb(currentClimbAsDualReference(s, primary))
        }
        _state.update {
            it.copy(
                pairedBoulder = null,
                showDeliveryModeChoice = false,
                activeBoardReference = null,
                activeBoardReferenceIsRemote = false,
                activeBoardReferenceConflict = null,
                ble = it.ble.copy(isSending = false, success = false, error = null, warning = null),
            )
        }
        if (sendController.isConnected()) {
            sendController.sendToBoard(automaticLayer = false, userInitiated = true)
        }
    }

    fun pinCurrentAsActiveBoulder() {
        val s = _state.value
        val climb = s.climb ?: return
        if (!DualBoulderPolicy.isEligibleBoardBrand(climb.brand) || s.playback.isRoute) return
        runCatching {
            climbNavState.setLocalDisplayedClimb(currentClimbAsDualReference(s, climb))
        }
    }

    fun clearActiveBoulder() {
        sessionAutoPairRef = null
        runCatching { climbNavState.setLocalDisplayedClimb(null) }
        refreshActiveBoardReference()
    }

    val localDisplayedClimb: StateFlow<ActiveDualReference?>
        get() = runCatching { climbNavState.localDisplayedClimb }.getOrNull() ?: emptyLocalDisplayedFlow

    private val emptyLocalDisplayedFlow = MutableStateFlow<ActiveDualReference?>(null)

    private fun currentClimbAsDualReference(
        s: ClimbDetailState,
        climb: ClimbWithStats,
    ) = ActiveDualReference(
        climbUuid = climb.uuid,
        climbName = climb.name,
        angle = s.angle,
        boardBrand = climb.boardBrand,
        layoutId = climb.layoutId,
        frames = climb.frames,
        holds = s.holds,
        isMirrored = s.isMirrored,
        difficultyAverage = climb.difficultyAverage,
        setterUsername = climb.setterUsername,
    )

    private fun refreshActiveBoardReference() {
        activeBoardRefJob?.cancel()
        activeBoardRefJob = viewModelScope.launch {
            val s = _state.value
            val currentClimb = s.climb
            if (currentClimb == null ||
                s.playback.isRoute ||
                !DualBoulderPolicy.isEligibleBoardBrand(currentClimb.brand)
            ) {
                _state.update {
                    it.copy(
                        activeBoardReference = null,
                        activeBoardReferenceIsRemote = false,
                        activeBoardReferenceConflict = null,
                    )
                }
                return@launch
            }

            val onBoard = runCatching { bleShareManager.uiState.value.onBoardClimb }.getOrNull()
            val localDisplayed = runCatching { climbNavState.localDisplayedClimb.value }.getOrNull()
                ?.takeIf {
                    it.climbUuid != currentClimb.uuid &&
                        it.boardBrand == currentClimb.boardBrand &&
                        it.layoutId == currentClimb.layoutId
                }
            val remoteCandidate = onBoard?.takeIf {
                it.climbUuid != currentClimb.uuid && (
                    it.source == OnBoardSource.REMOTE_ACTIVE ||
                        it.source == OnBoardSource.SESSION_REMOTE ||
                        (it.source == OnBoardSource.REMOTE_LAST && it.isStillProjected && localDisplayed == null)
                    )
            }
            val localLastCandidate = onBoard?.takeIf {
                it.climbUuid != currentClimb.uuid &&
                    (it.source == OnBoardSource.LOCAL_ACTIVE || it.source == OnBoardSource.LOCAL_MANAGER) &&
                    it.isStillProjected
            }

            val resolved: Pair<ActiveDualReference, Boolean>? = withContext(Dispatchers.IO) {
                if (remoteCandidate != null) {
                    val climb = boardRepository.getClimbByUuidAnySpelling(
                        remoteCandidate.climbUuid,
                        remoteCandidate.angle,
                    )
                    if (climb != null &&
                        climb.framesCount <= 1L &&
                        climb.boardBrand == currentClimb.boardBrand &&
                        climb.layoutId == currentClimb.layoutId
                    ) {
                        return@withContext ActiveDualReference(
                            climbUuid = climb.uuid,
                            climbName = climb.name,
                            angle = remoteCandidate.angle,
                            boardBrand = climb.boardBrand,
                            layoutId = climb.layoutId,
                            frames = climb.frames,
                            difficultyAverage = climb.difficultyAverage,
                            setterUsername = climb.setterUsername,
                        ) to true
                    }
                }
                if (localDisplayed != null) {
                    return@withContext localDisplayed to false
                }
                if (localLastCandidate != null) {
                    val climb = boardRepository.getClimbByUuidAnySpelling(
                        localLastCandidate.climbUuid,
                        localLastCandidate.angle,
                    )
                    if (climb != null &&
                        climb.framesCount <= 1L &&
                        climb.boardBrand == currentClimb.boardBrand &&
                        climb.layoutId == currentClimb.layoutId
                    ) {
                        return@withContext ActiveDualReference(
                            climbUuid = climb.uuid,
                            climbName = climb.name,
                            angle = localLastCandidate.angle,
                            boardBrand = climb.boardBrand,
                            layoutId = climb.layoutId,
                            frames = climb.frames,
                            difficultyAverage = climb.difficultyAverage,
                            setterUsername = climb.setterUsername,
                        ) to false
                    }
                }
                null
            }

            val latest = _state.value
            val latestClimb = latest.climb ?: return@launch
            if (latestClimb.uuid != currentClimb.uuid) return@launch
            if (resolved == null) {
                _state.update {
                    it.copy(
                        activeBoardReference = null,
                        activeBoardReferenceIsRemote = false,
                        activeBoardReferenceConflict = null,
                    )
                }
                return@launch
            }

            val (ref, isRemote) = resolved
            val conflict = computeConflictReason(
                primary = latestClimb,
                primaryHolds = latest.holds,
                placements = latest.placements,
                reference = ref,
                allowOverlap = latest.dualBoulderAllowOverlap,
            )
            _state.update {
                it.copy(
                    activeBoardReference = ref,
                    activeBoardReferenceIsRemote = isRemote,
                    activeBoardReferenceConflict = conflict,
                )
            }
        }
    }

    private fun refreshDualBoulderCandidates(query: String) {
        val snapshot = _state.value
        val climb = snapshot.climb ?: return
        if (!DualBoulderPolicy.isEligibleBoardBrand(climb.brand)) return

        dualBoulderJob?.cancel()
        dualBoulderJob = viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                val brand = climb.brand
                val layoutId = climb.layoutId.toInt()
                val angle = snapshot.angle
                val allowOverlap = snapshot.dualBoulderAllowOverlap
                val cacheKey = "${climb.uuid}|$angle|${snapshot.isMirrored}|${brand.wireValue}|$layoutId|$allowOverlap"

                val compatibleEntries: Map<String, Pair<BoulderSide?, String>> =
                    if (dualBoulderCacheKey == cacheKey) {
                        dualBoulderCompatibleEntries
                    } else {
                        val computed = computeCompatibleDualBoulders(snapshot, climb, allowOverlap)
                        dualBoulderCacheKey = cacheKey
                        dualBoulderCompatibleEntries = computed
                        computed
                    }

                if (compatibleEntries.isEmpty()) {
                    return@withContext emptyList<DualBoulderCandidate>() to 0
                }

                val productSizeId = if (brand.usesProductSizeEdgeFit) {
                    userPreferences.boardProductSizeId.first()
                } else 0

                val trimmedQuery = query.trim()
                val matchedClimbs: List<ClimbWithStats> = if (trimmedQuery.isNotEmpty()) {
                    boardRepository.searchClimbsByName(
                        query = trimmedQuery,
                        angle = angle,
                        layoutId = layoutId,
                        boardBrand = brand.wireValue,
                        sortField = ClimbSortField.ASCENSIONISTS,
                        sortDirection = SortDirection.DESC,
                        limit = 200,
                        climbType = ClimbTypeFilter.BOULDER,
                        selProductSizeId = productSizeId,
                    ).filter { it.uuid in compatibleEntries }
                } else {
                    val popular = boardRepository.searchClimbsSorted(
                        angle = angle,
                        layoutId = layoutId,
                        boardBrand = brand.wireValue,
                        minDifficulty = 0.0,
                        maxDifficulty = 40.0,
                        minAscensionists = 0,
                        sortField = ClimbSortField.ASCENSIONISTS,
                        sortDirection = SortDirection.DESC,
                        limit = 400,
                        offset = 0,
                        climbType = ClimbTypeFilter.BOULDER,
                        selProductSizeId = productSizeId,
                    ).filter { it.uuid in compatibleEntries }

                    if (popular.size >= 40 || compatibleEntries.size <= popular.size) {
                        popular
                    } else {
                        val seen = popular.mapTo(HashSet(popular.size)) { it.uuid }
                        val extraUuids = compatibleEntries.keys.asSequence()
                            .filter { it !in seen }
                            .take(100)
                            .toList()
                        val extra = if (extraUuids.isNotEmpty()) {
                            boardRepository.getClimbsByUuids(extraUuids, angle)
                                .filter { it.layoutId == climb.layoutId && it.boardBrand == climb.boardBrand }
                        } else emptyList()
                        popular + extra
                    }
                }

                val candidates = matchedClimbs
                    .distinctBy { it.uuid }
                    .take(80)
                    .mapNotNull { candidate ->
                        val (side, frames) = compatibleEntries[candidate.uuid] ?: return@mapNotNull null
                        val hydrated = if (candidate.frames.isBlank()) candidate.copy(frames = frames) else candidate
                        DualBoulderCandidate(climb = hydrated, side = side)
                    }
                candidates to compatibleEntries.size
            }

            _state.update { current ->
                if (!current.dualBoulderPicker.show) current
                else current.copy(
                    dualBoulderPicker = current.dualBoulderPicker.copy(
                        isLoading = false,
                        candidates = result.first,
                        totalCompatible = result.second,
                    )
                )
            }
        }
    }

    private fun computeCompatibleDualBoulders(
        snapshot: ClimbDetailState,
        climb: ClimbWithStats,
        allowOverlap: Boolean,
    ): Map<String, Pair<BoulderSide?, String>> {
        val brand = climb.brand
        val layoutId = climb.layoutId.toInt()
        val angle = snapshot.angle

        val primarySpan: HorizontalSpan?
        val primaryIds: Set<Int>
        val xByPlacement: Map<Int, Long>
        val moonGridRows: Int
        if (brand == BoardBrand.MOONBOARD) {
            moonGridRows = MoonBoardVariant.fromLayoutId(climb.layoutId)?.gridRows
                ?: MoonBoardVariant.GRID_ROWS
            primaryIds = DualBoulderPolicy.moonBoardHoldIds(climb.frames, moonGridRows)
                ?: return emptyMap()
            primarySpan = DualBoulderPolicy.moonBoardHorizontalSpan(climb.frames, moonGridRows)
            if (!allowOverlap && primarySpan == null) return emptyMap()
            xByPlacement = emptyMap()
        } else {
            moonGridRows = MoonBoardVariant.GRID_ROWS
            xByPlacement = snapshot.placements.mapValues { it.value.x }
            primaryIds = snapshot.holds.mapTo(HashSet()) { it.placementId }
            if (primaryIds.isEmpty()) return emptyMap()
            primarySpan = DualBoulderPolicy.horizontalSpan(snapshot.holds, xByPlacement)
            if (!allowOverlap && primarySpan == null) return emptyMap()
        }

        val allRows = boardRepository.getAllFramesForHeatmap(
            angle = angle,
            layoutId = layoutId,
            boardBrand = brand.wireValue,
            minDifficulty = 0.0,
            maxDifficulty = 40.0,
            minAscensionists = 0,
            climbType = ClimbTypeFilter.BOULDER,
            hsmExcludedMask = 0L,
        )

        val result = LinkedHashMap<String, Pair<BoulderSide?, String>>()
        for (row in allRows) {
            if (row.uuid == climb.uuid) continue
            val candidateIds = if (brand == BoardBrand.MOONBOARD) {
                DualBoulderPolicy.moonBoardHoldIds(row.frames, moonGridRows)
            } else {
                DualBoulderPolicy.placementIdsFromFrames(row.frames)
            } ?: continue
            val candidateSpan = if (brand == BoardBrand.MOONBOARD) {
                DualBoulderPolicy.moonBoardHorizontalSpan(row.frames, moonGridRows)
            } else {
                DualBoulderPolicy.horizontalSpanFromFrames(row.frames, xByPlacement)
            }
            val match = DualBoulderPolicy.match(
                primarySpan = primarySpan,
                primaryIds = primaryIds,
                candidateSpan = candidateSpan,
                candidateIds = candidateIds,
                allowOverlap = allowOverlap,
            ) ?: continue
            result[row.uuid] = match.side to row.frames
        }
        return result
    }

    private fun buildPairedBoulderState(
        primary: ClimbWithStats,
        primaryHolds: List<BoardHold>,
        placements: Map<Int, BoardPlacement>,
        candidate: ClimbWithStats,
        allowOverlap: Boolean,
    ): PairedBoulderState? {
        val brand = primary.brand
        return if (brand == BoardBrand.MOONBOARD) {
            val gridRows = MoonBoardVariant.fromLayoutId(primary.layoutId)?.gridRows
                ?: MoonBoardVariant.GRID_ROWS
            val primaryIds = DualBoulderPolicy.moonBoardHoldIds(primary.frames, gridRows)
                ?: return null
            val candidateIds = DualBoulderPolicy.moonBoardHoldIds(candidate.frames, gridRows)
                ?: return null
            val primarySpan = DualBoulderPolicy.moonBoardHorizontalSpan(primary.frames, gridRows)
            val candidateSpan = DualBoulderPolicy.moonBoardHorizontalSpan(candidate.frames, gridRows)
            val match = DualBoulderPolicy.match(
                primarySpan = primarySpan,
                primaryIds = primaryIds,
                candidateSpan = candidateSpan,
                candidateIds = candidateIds,
                allowOverlap = allowOverlap,
            ) ?: return null
            PairedBoulderState(
                climb = candidate,
                holds = emptyList(),
                frames = candidate.frames,
                side = match.side,
                dividerX = match.dividerX,
            )
        } else {
            val xByPlacement = placements.mapValues { it.value.x }
            val candidateHolds = BoardClimbParser.parseMultiFrames(candidate.frames).firstOrNull()
                ?: return null
            val primaryIds = primaryHolds.mapTo(HashSet()) { it.placementId }
            val candidateIds = candidateHolds.mapTo(HashSet()) { it.placementId }
            val primarySpan = DualBoulderPolicy.horizontalSpan(primaryHolds, xByPlacement)
            val candidateSpan = DualBoulderPolicy.horizontalSpan(candidateHolds, xByPlacement)
            val match = DualBoulderPolicy.match(
                primarySpan = primarySpan,
                primaryIds = primaryIds,
                candidateSpan = candidateSpan,
                candidateIds = candidateIds,
                allowOverlap = allowOverlap,
            ) ?: return null
            PairedBoulderState(
                climb = candidate,
                holds = candidateHolds,
                frames = candidate.frames,
                side = match.side,
                dividerX = match.dividerX,
            )
        }
    }

    private fun buildPairedBoulderFromReference(
        primary: ClimbWithStats,
        primaryHolds: List<BoardHold>,
        placements: Map<Int, BoardPlacement>,
        reference: ActiveDualReference,
        allowOverlap: Boolean,
    ): PairedBoulderState? {
        val candidate = ClimbWithStats(
            uuid = reference.climbUuid,
            layoutId = reference.layoutId,
            setterUsername = reference.setterUsername,
            name = reference.climbName,
            frames = reference.frames,
            framesCount = 1L,
            difficultyAverage = reference.difficultyAverage,
            qualityAverage = null,
            ascensionistCount = null,
            boardBrand = reference.boardBrand,
        )
        val brand = primary.brand
        if (brand == BoardBrand.MOONBOARD) {
            return buildPairedBoulderState(primary, primaryHolds, placements, candidate, allowOverlap)
        }
        val xByPlacement = placements.mapValues { it.value.x }
        val refHolds = reference.holds.ifEmpty {
            BoardClimbParser.parseMultiFrames(reference.frames).firstOrNull().orEmpty()
        }
        if (refHolds.isEmpty()) return null
        val primaryIds = primaryHolds.mapTo(HashSet()) { it.placementId }
        val refIds = refHolds.mapTo(HashSet()) { it.placementId }
        val primarySpan = DualBoulderPolicy.horizontalSpan(primaryHolds, xByPlacement)
        val refSpan = DualBoulderPolicy.horizontalSpan(refHolds, xByPlacement)
        val match = DualBoulderPolicy.match(
            primarySpan = primarySpan,
            primaryIds = primaryIds,
            candidateSpan = refSpan,
            candidateIds = refIds,
            allowOverlap = allowOverlap,
        ) ?: return null
        return PairedBoulderState(
            climb = candidate,
            holds = refHolds,
            frames = reference.frames,
            side = match.side,
            dividerX = match.dividerX,
        )
    }

    private fun computeConflictReason(
        primary: ClimbWithStats,
        primaryHolds: List<BoardHold>,
        placements: Map<Int, BoardPlacement>,
        reference: ActiveDualReference,
        allowOverlap: Boolean,
    ): DualBoulderConflictReason? {
        return if (primary.brand == BoardBrand.MOONBOARD) {
            val gridRows = MoonBoardVariant.fromLayoutId(primary.layoutId)?.gridRows
                ?: MoonBoardVariant.GRID_ROWS
            DualBoulderPolicy.conflictReason(
                primarySpan = DualBoulderPolicy.moonBoardHorizontalSpan(primary.frames, gridRows),
                primaryIds = DualBoulderPolicy.moonBoardHoldIds(primary.frames, gridRows),
                candidateSpan = DualBoulderPolicy.moonBoardHorizontalSpan(reference.frames, gridRows),
                candidateIds = DualBoulderPolicy.moonBoardHoldIds(reference.frames, gridRows),
                allowOverlap = allowOverlap,
            )
        } else {
            val xByPlacement = placements.mapValues { it.value.x }
            val refHolds = reference.holds.ifEmpty {
                BoardClimbParser.parseMultiFrames(reference.frames).firstOrNull().orEmpty()
            }
            DualBoulderPolicy.conflictReason(
                primarySpan = DualBoulderPolicy.horizontalSpan(primaryHolds, xByPlacement),
                primaryIds = primaryHolds.mapTo(HashSet()) { it.placementId },
                candidateSpan = DualBoulderPolicy.horizontalSpan(refHolds, xByPlacement),
                candidateIds = refHolds.mapTo(HashSet()) { it.placementId },
                allowOverlap = allowOverlap,
            )
        }
    }

    private fun revalidatePairedBoulder(
        primaryBrand: BoardBrand?,
        primaryLayoutId: Long,
        primaryHolds: List<BoardHold>,
        primaryFrames: String,
        placements: Map<Int, BoardPlacement>,
        paired: PairedBoulderState,
        allowOverlap: Boolean,
    ): PairedBoulderState? {
        val brand = primaryBrand ?: return null
        return if (brand == BoardBrand.MOONBOARD) {
            val gridRows = MoonBoardVariant.fromLayoutId(primaryLayoutId)?.gridRows
                ?: MoonBoardVariant.GRID_ROWS
            val primaryIds = DualBoulderPolicy.moonBoardHoldIds(primaryFrames, gridRows)
                ?: return null
            val pairedIds = DualBoulderPolicy.moonBoardHoldIds(paired.frames, gridRows)
                ?: return null
            val primarySpan = DualBoulderPolicy.moonBoardHorizontalSpan(primaryFrames, gridRows)
            val pairedSpan = DualBoulderPolicy.moonBoardHorizontalSpan(paired.frames, gridRows)
            val match = DualBoulderPolicy.match(
                primarySpan = primarySpan,
                primaryIds = primaryIds,
                candidateSpan = pairedSpan,
                candidateIds = pairedIds,
                allowOverlap = allowOverlap,
            ) ?: return null
            paired.copy(side = match.side, dividerX = match.dividerX)
        } else {
            val xByPlacement = placements.mapValues { it.value.x }
            val primaryIds = primaryHolds.mapTo(HashSet()) { it.placementId }
            val pairedIds = paired.holds.mapTo(HashSet()) { it.placementId }
            val primarySpan = DualBoulderPolicy.horizontalSpan(primaryHolds, xByPlacement)
            val pairedSpan = DualBoulderPolicy.horizontalSpan(paired.holds, xByPlacement)
            val match = DualBoulderPolicy.match(
                primarySpan = primarySpan,
                primaryIds = primaryIds,
                candidateSpan = pairedSpan,
                candidateIds = pairedIds,
                allowOverlap = allowOverlap,
            ) ?: return null
            paired.copy(side = match.side, dividerX = match.dividerX)
        }
    }

    private suspend fun sendAutomaticallyIfEnabled() {
        if (bleConnection.automaticProjectionPaused) return
        val mode = try {
            combine(
                userPreferences.singleConnectionBoardSendMode,
                userPreferences.multiConnectionBoardSendMode,
            ) { singleMode, multiMode ->
                BoardSendModePolicy.resolve(
                    connectionCapacity = BoardControllerProfiles
                        .forBoard(bleConnection.connectedBoard)
                        .connectionCapacity,
                    singleConnectionMode = singleMode,
                    multiConnectionMode = multiMode,
                    hostingForOthers = _state.value.ble.hostedRelayClientCount > 0,
                )
            }.first()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "capacity-specific board send mode read failed; using UI state", e)
            _state.value.boardSendMode
        }
        val climbState = _state.value
        val activeClimb = climbState.climb
        if (activeClimb != null &&
            climbState.pairedBoulder == null &&
            DualBoulderPolicy.isEligibleBoardBrand(activeClimb.brand)
        ) {
            val onBoard = runCatching { bleShareManager.uiState.value.onBoardClimb }.getOrNull()
            val remoteActiveDifferent = onBoard != null &&
                onBoard.climbUuid != activeClimb.uuid &&
                (onBoard.source == OnBoardSource.REMOTE_ACTIVE || onBoard.source == OnBoardSource.SESSION_REMOTE)
            if (remoteActiveDifferent) {
                // Do not silently overwrite another climber's live boulder on page open.
                return
            }
        }
        val queueState = sessionQueueManager.state.value
        val decision = BoardDeliveryPolicy.resolve(
            sendMode = mode,
            boardBrand = climbState.climb?.brand,
            sessionRole = queueState.role,
            sessionConnecting = queueState.isConnecting,
            localPlaylist = queueState.isPlaylist &&
                queueState.visibility == SessionVisibility.LOCAL_ONLY,
            boardConnected = sendController.isConnected(),
            hasDirectPayload = BoardProjectionPolicy.hasSendablePayload(
                brand = climbState.climb?.brand,
                holdCount = climbState.holds.size,
                frames = climbState.climb?.frames,
            ),
            connectedViaRelay = climbState.ble.connectedViaRelay,
        )
        if (decision.dispatchAutomatically && !bleConnection.automaticProjectionPaused) {
            sendController.sendToBoard(automaticLayer = true)
        }
    }

    private fun mirrorHolds(holds: List<BoardHold>): List<BoardHold> =
        MirrorMapDeriver.mirror(holds, mirrorPlacementMap)

    /**
     * Resolve which (productSize, layout) pair to render this specific
     * climb under. Aurora-imported and cross-board community climbs
     * carry a layout_id that may differ from the user's currently-
     * configured board (e.g. user has Original 12×12 set but the climb
     * was set on Homewall). Pre-fix the detail screen blindly used the
     * user's preferred (size, layout) pair, which had two visible
     * effects:
     *  - the wrong image tiles loaded behind the holds (Original
     *    background under Homewall placements, etc.), and
     *  - the BoardSize edges drove a coordinate transformation tuned
     *    for the wrong physical board, so holds shifted off their hole
     *    centers.
     *
     * Resolution rules, in priority order:
     *  1. **User's currently-configured board** (Settings → Board)
     *     when it can host the climb — same layout, has images, and
     *     its extent contains the climb's bbox. This is the default
     *     because the BoardBrowser → Detail flow filters by the
     *     user's board, so the user expects to see "this climb on MY
     *     board". A climb from a smaller-or-equal physical board
     *     renders here at the user's bigger board's size, with the
     *     climb's holds positioned correctly inside the larger frame.
     *  2. **Per-climb containment fallback** — only when the user's
     *     board can't host the climb (Aurora-imported climb from a
     *     different layout, or a climb whose bbox extends past the
     *     user's smaller board). Picks the smallest size whose
     *     extent contains the climb's bbox, so cropped sub-routes
     *     stay rendered on the right Kilter SKU.
     *  3. Prefer the user's size for the climb's layout (most users
     *     have one physical size and bundles ship multiple layouts).
     *  4. Any size that has images for the climb's layout.
     *  5. Last-resort fall back to the user's preferred pair so the
     *     screen never goes blank for an unrecognised layout.
     */
    private suspend fun pickEffectiveBoardForClimb(
        climbUuid: String,
        climbLayoutId: Int,
        preferredSizeId: Int,
        preferredLayoutId: Int,
        boardBrand: String,
    ): Pair<Int, Int> {
        if (boardRepository.canRenderClimbOnSize(climbUuid, preferredSizeId, boardBrand)) {
            // Use the climb's layout (not preferredLayoutId) so a
            // multi-layout size still renders the right image set —
            // canRenderClimbOnSize already verified images exist for
            // (preferredSizeId, climb.layoutId). For the typical case
            // where the user's preferred layout already matches the
            // climb, this collapses to the user's full settings pair.
            return preferredSizeId to climbLayoutId
        }
        boardRepository.getProductSizeForClimbRender(climbUuid, boardBrand)?.let { containing ->
            return containing to climbLayoutId
        }
        val candidateSizes = boardRepository.getProductSizesForLayout(climbLayoutId, boardBrand)
        return when {
            preferredSizeId in candidateSizes -> preferredSizeId to climbLayoutId
            candidateSizes.isNotEmpty() -> candidateSizes.first() to climbLayoutId
            else -> preferredSizeId to preferredLayoutId
        }
    }

    /** The wall [climb] is drawn on for the saved board; null for MoonBoard (procedural). */
    private suspend fun savedBoardWall(climb: ClimbWithStats): Pair<BoardSize?, List<BoardImage>>? {
        if (!climb.brand.usesAuroraPlacements) return null
        val brand = climb.brand.wireValue
        val (sizeId, layoutId) = pickEffectiveBoardForClimb(
            climbUuid = climb.uuid,
            climbLayoutId = climb.layoutId.toInt(),
            preferredSizeId = userPreferences.boardProductSizeId.first(),
            preferredLayoutId = userPreferences.boardLayoutId.first(),
            boardBrand = brand,
        )
        return boardRepository.getProductSize(sizeId, brand) to boardRepository.getBoardImages(sizeId, layoutId, brand)
    }

    /** Swaps the wall picture of the shown climb and the cached pages for the saved board. */
    private suspend fun redrawForSavedBoard() {
        try {
            withContext(Dispatchers.IO) {
                val pages = _pageCache.value.mapNotNull { (uuid, page) ->
                    page.climb?.let { climb -> savedBoardWall(climb)?.let { uuid to it } }
                }.toMap()
                _pageCache.update { cache ->
                    cache.mapValues { (uuid, page) ->
                        pages[uuid]?.let { (size, images) -> page.copy(boardSize = size, boardImages = images) } ?: page
                    }
                }
                val climb = _state.value.climb ?: return@withContext
                val (boardSize, boardImages) = savedBoardWall(climb) ?: return@withContext
                mirrorPlacementMap = computeMirrorMapFromPlacements(placementMapFor(climb.brand.wireValue), boardSize)
                _state.update { s ->
                    if (s.climb?.uuid != climb.uuid) return@update s
                    if (!s.isMirrored) return@update s.copy(boardSize = boardSize, boardImages = boardImages)
                    // The mirror runs around the board's middle, which moves with the size.
                    val frames = originalAllFrames.map { frame -> mirrorHolds(frame) }
                    s.copy(
                        boardSize = boardSize,
                        boardImages = boardImages,
                        holds = if (s.playback.showPreview) frames.flatten()
                        else frames.getOrElse(s.playback.currentFrameIndex) { emptyList() },
                        playback = s.playback.copy(allFrames = frames),
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "redraw for the saved board failed", e)
        }
    }

    private fun computeMirrorMapFromPlacements(
        placements: Map<Int, BoardPlacement>,
        boardSize: BoardSize?
    ): Map<Int, Int> = MirrorMapDeriver.forBoard(placements.values, boardSize)

    fun showAddToListDialog() {
        // Content is loaded by AddToListDialogHost's own ViewModel — the
        // detail VM only tracks visibility.
        _state.update { it.copy(listDialog = ListDialogState(show = true)) }
    }

    fun dismissAddToListDialog() {
        _state.update { it.copy(listDialog = it.listDialog.copy(show = false)) }
        viewModelScope.launch {
            try {
                val isFav = withContext(Dispatchers.IO) {
                    boardRepository.equivalentClimbUuids(currentClimbUuid)
                        .any(personalBoardRepo::isClimbFavorited)
                }
                _state.update { it.copy(isFavorited = isFav) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "dismissAddToListDialog favorite-refresh failed", e)
            }
        }
    }

    override fun onCleared() {
        // The Snackbar belongs to the screen, but persistence finalization
        // must not disappear when Back removes that screen immediately.
        ascentLogger.finishQuickSequence()
        super.onCleared()
        // Don't touch the advertiser here. BleConnectionViewModel fully manages
        // the advertising lifecycle (connected -> climb -> lastClimb -> gone).
    }

    // --- Rest timer (delegates to singleton BoardSessionManager) ---

    /** Auto-start after logging + the settings default duration. */
    fun startRestTimer() {
        sessionManager.startRestTimer(_state.value.restTimerTotalSeconds)
    }

    /** Manual start from the detail screen with a per-use custom
     *  duration. Does not touch the settings default (which stays the
     *  pre-fill + the post-logging auto-start value). */
    fun startRestTimer(durationSeconds: Int) {
        sessionManager.startRestTimer(durationSeconds)
    }

    fun cancelRestTimer() {
        sessionManager.cancelRestTimer()
    }

    fun dismissRestTimerFinished() {
        sessionManager.dismissRestTimerFinished()
    }

    /** @deprecated The setter-link click no longer applies a browse filter
     *  — it navigates to [SetterDetailScreen] instead. The browser still
     *  honours `pendingSetterFilter` if some future code wants to set it,
     *  but the climb-detail-by-setter row stopped using it as of Plan 8.
     *  Left in place for binary compat with the existing nav-state field. */
    @Deprecated("Use SetterDetailScreen via onNavigateToSetter instead.")
    fun requestSetterFilter(setter: String) {
        climbNavState.pendingSetterFilter = setter
    }

    companion object {
        private const val TAG = "BoardClimbDetailVM"
        /** How long a page has to stay before a swipe sends it to a Quantum board. */
        private const val QUANTUM_FOLLOW_SETTLE_MS = 600L
        /** How long a lamp pressed without a board waits for one: finding and
         *  picking a controller in the sheet takes a while. */
        private const val LIGHT_WHEN_CONNECTED_WAIT_MS = 120_000L
    }
}
