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
import com.cruxcoach.android.ble.reservedLayerColors
import com.cruxcoach.android.ble.ClimbBleAdvertiser
import com.cruxcoach.android.ble.PhysicalBoardIdentity
import com.cruxcoach.android.ble.QuantumMarkedRouteRef
import com.cruxcoach.android.ble.WallChoice
import com.cruxcoach.android.ble.WallClimb
import com.cruxcoach.android.ble.WallContent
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
import com.cruxcoach.android.data.SessionVisibility
import com.cruxcoach.android.data.UserPreferences
import com.cruxcoach.domain.board.IntensityZones
import com.cruxcoach.data.repository.AscentWithClimb
import com.cruxcoach.data.repository.ClimbWithStats
import com.cruxcoach.data.repository.ClimbBetaLink
import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.domain.board.MoonBoardVariant
import com.cruxcoach.domain.board.QuantumBoardModel
import com.cruxcoach.domain.board.WallClimbPolicy
import com.cruxcoach.data.repository.brand
import com.cruxcoach.data.repository.BoardPlacement
import com.cruxcoach.data.repository.BoardImage
import com.cruxcoach.data.repository.AngleOption
import com.cruxcoach.data.repository.BoardRepository
import com.cruxcoach.data.repository.BoardSize
import com.cruxcoach.data.repository.Climb_lists
import com.cruxcoach.data.repository.PersonalBoardRepository
import com.cruxcoach.domain.board.BoardClimbParser
import com.cruxcoach.domain.board.BoardHold
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import com.cruxcoach.android.data.RestTimerState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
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
    /** Several climbs are lit, or the plus is on: a frame would replace them all. */
    val climbsLit: Boolean = false,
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
 * `display_name → setter_username → short npub` fallback chain. Only
 * populated for climbs with `origin='cruxcoach'`; Kilter-Original climbs
 * keep the existing setter_username display path (no Kind 0 lookup).
 */
data class SetterProfile(
    /** Resolved display name — display_name from Kind 0, else setter_username,
     *  else the short npub of the pubkey. Always non-blank. */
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
internal fun ClimbDetailState.withLiveDeviceState(live: ClimbDetailState): ClimbDetailState =
    copy(
        boardSendMode = live.boardSendMode,
        ble = live.ble,
        nearby = live.nearby,
        gradeScale = live.gradeScale,
        ledColors = live.ledColors,
        restTimerTotalSeconds = live.restTimerTotalSeconds,
        restTimerAutoStart = live.restTimerAutoStart,
        zones = live.zones,
        currentUserPubkey = live.currentUserPubkey,
        boardLayers = live.boardLayers,
        // What the climber arranged on the wall belongs to the wall, not to a page.
        quantumNewColour = live.quantumNewColour,
        quantumLampSlot = live.quantumLampSlot,
        quantumWaiting = live.quantumWaiting,
        quantumPlaySeconds = live.quantumPlaySeconds,
        playback = playback.copy(canReachBoard = live.playback.canReachBoard, climbsLit = live.playback.climbsLit),
        // A slot choice belongs to the climb variant on which it was made.
        // Cached neighbours must never inherit it and become a replacement.
        selectedBoardLayerSlot = null,
        selectedBoardLayerColor = null,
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
    /** Quantum: the plus is armed, the lamp gives the next climb a colour of its own. */
    val quantumNewColour: Boolean = false,
    /** Quantum: this phone's lit route the lamp replaces next; null is the first one. */
    val quantumLampSlot: Int? = null,
    /** Quantum: the climb that waits for its holds or for a place on the wall. */
    val quantumWaiting: QuantumWaitingClimb? = null,
    /** Quantum: how long the wall plays a route, for the ring around its dot. */
    val quantumPlaySeconds: Int = 31 * 60,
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
    /** The climb that waits for the wall: it belongs to the connection, this page shows and commands it. */
    private val quantumWaitingClimbs: QuantumWaitingClimbs,
    /** The board's group, when there is one. Read for exactly one question:
     *  whether this screen may command the wall at all. */
    private val sessionManager: BoardSessionManager,
    private val zoneManager: IntensityZoneManager,
    private val climbAdvertiser: ClimbBleAdvertiser,
    private val sessionQueueManager: com.cruxcoach.android.data.SessionQueueManager,
    private val cruxRelayManager: com.cruxcoach.android.data.CruxRelayManager,
    private val bleShareManager: BleShareManager,
    private val kilterSyncEngine: com.cruxcoach.android.data.kilter.KilterSyncEngine,
    private val nostrSigner: com.cruxcoach.android.nostr.NostrIdentity,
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
                LedEffectRestart.LIGHT -> {
                    val lit = bleConnection.wallClimbs.value
                    // The effect ran on every lit climb: all of them go out again.
                    if (lit.size > 1) sendController.showOnWall(lit, onWall = lit)
                    else sendController.sendToBoard(automaticLayer = true, userInitiated = true)
                }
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
    /** The climb the user deleted on this page, which closes now. */
    private var deletedHere: String? = null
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
    /** The next page change is a jump (overview), not a swipe: the lit route stays where it is. */
    private var quantumSkipFollowOnce = false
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
            if (!severalOnWall() && sendController.canSendToBoard()) sendController.sendToBoard(automaticLayer = true)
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
        onClimberCommand = quantumWaitingClimbs::yieldToCommand,
        otherSendInFlight = { quantumWaitingClimbs.sending },
        onWallDark = bleShareManager::forgetLastClimb,
    )

    /** Whether a send of this page is on its way: a climb that waits holds back for it. */
    private val quantumPageBusy: () -> Boolean = {
        _state.value.ble.isSending || sendController.sendInFlight
    }

    private val wallBoards = WallClimbBoards(boardRepository, userPreferences, bleConnection, Dispatchers.IO)

    private val _wall = MutableStateFlow<WallClimbPage?>(null)

    /** Boards that show one picture: the climbs of this phone that are lit, and what the lamp
     *  does with this page's climb. Null while none is; the page is then the ordinary one. */
    internal val wall: StateFlow<WallClimbPage?> = _wall.asStateFlow()

    private val _wallMisfit = MutableStateFlow<WallMisfit?>(null)

    /** The lamp was pressed on a climb that does not fit beside the lit ones: said once. */
    internal val wallMisfit: StateFlow<WallMisfit?> = _wallMisfit.asStateFlow()

    /** What of the page decides about the lamp while climbs are lit. */
    private data class WallPageKey(
        val climb: ClimbWithStats,
        val holds: List<BoardHold>,
        val angle: Int,
        val isRoute: Boolean,
    )

    /** The page of the climb on screen for the climbs that are lit; null when none is or this phone does not
     *  command the wall alone. */
    private suspend fun wallPage(key: WallPageKey, lit: List<WallClimb>, choice: WallChoice): WallClimbPage? {
        if (lit.isEmpty() || key.climb.brand == BoardBrand.QUANTUM) return null
        val board = wallBoards.board(key.climb.brand)
        val leds = board.ledsByHold(key.holds, key.climb.frames, key.climb.layoutId)
        val climb = ClimbDetailState(climb = key.climb, holds = key.holds, angle = key.angle)
            .toWallClimb(board.productSizeId, leds.values.flatten().toSet()) ?: return null
        return WallClimbPages.page(
            lit = lit,
            choice = choice,
            candidate = WallCandidate(climb, leds, onePicture = !key.isRoute),
            limits = board.limits(key.climb.layoutId),
        )
    }

    private fun observeWallClimbs() {
        viewModelScope.launch {
            _state.map { it.climb?.brand }.distinctUntilChanged().collect { brand -> brand?.let { wallBoards.prepare(it) } }
        }
        viewModelScope.launch {
            combine(
                _state.map { s ->
                    s.climb?.takeIf { !s.isLoading }?.let { WallPageKey(it, s.holds, s.angle, s.playback.isRoute) }
                }.distinctUntilChanged(),
                bleConnection.wallClimbs,
                bleConnection.wallChoice,
                sessionQueueManager.state.map { it.isActive || it.isConnecting }.distinctUntilChanged(),
                userPreferences.moonBoardLedMode,
            ) { key, lit, choice, session, _ -> WallInput(key, lit.takeUnless { session }.orEmpty(), choice) }
                .collectLatest { (key, lit, choice) ->
                    // A page that is still loading keeps what it shows; the lamp waits for it anyway.
                    if (key == null && lit.isNotEmpty()) return@collectLatest
                    _wall.value = try {
                        key?.let { wallPage(it, lit, choice) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // The catalogue can be replaced under an open page. The lamp then changes nothing.
                        Log.w(TAG, "the lit climbs of this page could not be read", e)
                        null
                    }
                }
        }
    }

    /** The list this page was opened from, for [wallSwipe]; empty where a swipe keeps to its list (a playlist). */
    private data class SwipeList(val climbs: List<String> = emptyList(), val fromBrowser: Boolean = false)

    private val swipeList = MutableStateFlow(SwipeList())

    fun setSwipeList(climbs: List<String>, fromBrowser: Boolean) {
        swipeList.value = SwipeList(climbs, fromBrowser)
    }

    private val _wallSwipe = MutableStateFlow<WallSwipe?>(null)

    /** While several climbs are wanted on the wall: a swipe goes only to those that fit. Null: to all. */
    internal val wallSwipe: StateFlow<WallSwipe?> = _wallSwipe.asStateFlow()

    /** The pages the pager has; kept here because its page number outlives the screen's own memory. */
    internal var swipePages: SwipePages? = null

    private data class SwipeInput(val list: SwipeList, val lit: List<WallClimb>, val choice: WallChoice, val found: List<String>)

    private fun observeWallSwipe() {
        viewModelScope.launch {
            // What the browser's list has found since, in the order found: pages do not change places.
            var more = emptyList<String>()
            combine(
                swipeList,
                bleConnection.wallClimbs,
                bleConnection.wallChoice,
                sessionQueueManager.state.map { it.isActive || it.isConnecting }.distinctUntilChanged(),
                climbNavState.climbsThatFit,
            ) { list, lit, choice, session, found ->
                SwipeInput(list, lit, choice, found.takeIf { list.fromBrowser }.orEmpty()).takeIf {
                    !session && list.climbs.size > 1 && choice.fitsOnly && WallClimbPages.several(lit, choice)
                }
            }.distinctUntilChanged().collectLatest { input ->
                if (input == null) {
                    more = emptyList()
                    _wallSwipe.value = null
                    return@collectLatest
                }
                _wallSwipe.value = try {
                    withContext(Dispatchers.IO) {
                        delay(WALL_SETTLE_MS)
                        more = (more + input.found).distinct() - input.list.climbs.toSet()
                        swipeThrough(input.list.climbs + more, input.lit, input.choice)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "the climbs that fit could not be read", e)
                    null
                }
            }
        }
    }

    private suspend fun swipeThrough(climbs: List<String>, lit: List<WallClimb>, choice: WallChoice): WallSwipe {
        val fit = WallFit(lit, choice, wallBoards.board(lit.first().brand))
        val rows = climbs.chunked(SWIPE_QUERY_SIZE).flatMap { boardRepository.getClimbsByUuidsAnyAngle(it) }
        return WallSwipe(
            climbs = climbs,
            shown = (fit.filter(rows, boardRepository).map { it.uuid } + lit.map { it.uuid }).toSet(),
            angle = fit.angle,
        )
    }

    /** Something that is no climb of this phone took the page's climb off the wall: the page must not go on
     *  saying it was sent. A route's next picture names no climb and leaves the line alone. */
    private fun observeReplacedClimb() {
        viewModelScope.launch {
            bleConnection.wallClimbs.collect { lit ->
                _state.update { s ->
                    val replaced = s.ble.success && s.climb?.brand != BoardBrand.QUANTUM &&
                        lit.none { it.uuid == s.climb?.uuid } && bleConnection.wallContent.value != WallContent.CLIMB
                    if (replaced) s.copy(ble = s.ble.copy(success = false, warning = null)) else s
                }
            }
        }
    }

    private data class WallInput(val key: WallPageKey?, val lit: List<WallClimb>, val choice: WallChoice)

    init {
        PerfLogger.navMilestone("BoardClimbDetailVM.init start")
        observeWallClimbs()
        observeWallSwipe()
        observeReplacedClimb()
        quantumWaitingClimbs.attachPage(quantumPageBusy)
        viewModelScope.launch {
            quantumWaitingClimbs.waiting.collect { waiting ->
                _state.update { it.copy(quantumWaiting = waiting) }
            }
        }
        viewModelScope.launch {
            // A climb that waited has lit: the lamp is on its route now.
            quantumWaitingClimbs.lit.collect { slot ->
                _state.update { it.copy(quantumLampSlot = slot, quantumNewColour = false) }
            }
        }
        viewModelScope.launch {
            // A wait ended without the climb lighting: the page of that climb says why.
            quantumWaitingClimbs.gaveUp.collect { gone ->
                val error = gone.error ?: return@collect
                _state.update { current ->
                    if (current.climb?.uuid != gone.climbUuid) return@update current
                    current.copy(ble = current.ble.copy(error = error, success = false))
                }
            }
        }
        viewModelScope.launch {
            boardLayerManager.state.collect { layers ->
                _state.update { current ->
                    // The controller turned the route off by itself (its play
                    // time is over) or it was removed: the wall no longer shows
                    // what this page sent.
                    val gone = current.ble.success && QuantumLayerUiPolicy.controllerStoppedShowing(
                        before = current.boardLayers,
                        after = layers,
                        climbUuid = current.climb?.uuid ?: currentClimbUuid,
                    )
                    val ownLit = QuantumWallColourPolicy.ownLit(layers)
                    current.copy(
                        boardLayers = layers,
                        ble = if (gone) current.ble.copy(success = false, warning = null) else current.ble,
                        // The lamp's route went off: the lamp falls back to what is lit.
                        quantumLampSlot = current.quantumLampSlot?.takeIf { slot -> ownLit.any { it.slot == slot } },
                        // Nothing of this phone lit any more: the first climb gets a colour anyway.
                        // No room for another route any more: the plus is gone, and so is what it armed.
                        quantumNewColour = current.quantumNewColour && QuantumWallColourPolicy.roomForNewColour(layers),
                        quantumPlaySeconds = bleConnection.quantumPlayMinutes * 60,
                    )
                }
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
                    boardLayerManager.reconcile(controller.players, repaintedUntil = bleConnection::quantumRepaintedUntil)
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
                // The page closes after a deletion: there is nothing left to load.
                if (currentClimbUuid == deletedHere) return@collect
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
                    bleConnection.wallClimbs,
                    bleConnection.wallChoice,
                ) { _, _, _, _ -> sendController.canSendToBoard() to severalOnWall() }
                    .distinctUntilChanged()
                    .collect { (canReach, climbsLit) ->
                        if (climbsLit && _state.value.playback.isPlaying) stopPlayback()
                        _state.update {
                            it.copy(playback = it.playback.copy(canReachBoard = canReach && !climbsLit, climbsLit = climbsLit))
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
                deletedHere = currentClimbUuid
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
                deletedHere = currentClimbUuid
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
    private fun stopWorkForPreviousVariant() {
        playbackController.stopPlayback()
        sendController.cancelSend()
        loadJob?.cancel()
        quantumFollowJob?.cancel()
        lightWhenConnectedJob?.cancel()
    }

    fun switchClimb(uuid: String, angle: Int) {
        if (uuid == currentClimbUuid && (angle == currentAngle || angle == currentAngleFittedFrom)) return
        ascentLogger.finishQuickSequence()
        Log.d(TAG, "switchClimb: $uuid angle=$angle (was: $currentClimbUuid)")
        // Decided from the page being left, before the rack hears of the new one.
        // With the plus armed the climber is on the way to a climb to add:
        // nothing moves on the wall until the lamp is pressed. The same after
        // a jump from the overview ([skipNextQuantumFollow]).
        quantumFollowSlot = if (_state.value.quantumNewColour || quantumSkipFollowOnce) null else {
            QuantumLayerUiPolicy.followSlotAfterLeaving(
                state = boardLayerManager.state.value,
                leavingClimbUuid = currentClimbUuid,
                armedSlot = quantumFollowSlot,
            )
        }
        quantumSkipFollowOnce = false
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
        relabelLitClimbs(currentClimbUuid, angle)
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
                            // A mirrored climb stays mirrored when it is read again (another angle,
                            // an edit): the button, the picture and what the lamp sends are one side.
                            val mirrored = isMirrorable &&
                                (s.isMirrored || fitAngle && isLitMirrored(uuid, allFrames.firstOrNull().orEmpty()))
                            val shownFrames = if (mirrored) allFrames.map(::mirrorHolds) else allFrames
                            s.copy(
                                isLoading = false,
                                error = null,
                                logbookOnly = null,
                                climb = climb,
                                betaLinks = betaLinks,
                                isMirrored = mirrored,
                                holds = shownFrames.firstOrNull() ?: emptyList(),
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
                                    allFrames = shownFrames,
                                    currentFrameIndex = 0,
                                    totalFrames = allFrames.size,
                                    isRoute = isRoute,
                                    speedSec = speedOverride ?: s.playback.speedSec
                                )
                            )
                        }
                        // The cached page is the climb as a swipe opens it, never mirrored.
                        val page = _state.value.let {
                            it.copy(isMirrored = false, holds = holds, playback = it.playback.copy(allFrames = allFrames))
                        }
                        _pageCache.update { it + (uuid to page) }
                        PerfLogger.navMilestone("loadClimb complete ($uuid)")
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
     * `setter_username` from the row, or the short npub if even
     * that is missing.
     */
    private fun seedSetterProfile(climb: ClimbWithStats): SetterProfile? {
        if (climb.origin != "cruxcoach") return null
        val displayName = com.cruxcoach.android.community.setterName(climb.setterUsername, climb.createdByPubkey)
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
     * `display_name → setter_username → short npub` fallback chain and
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
                ?: com.cruxcoach.android.community.setterName(climb.setterUsername, pubkey).orEmpty()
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

    // --- Several climbs on boards that show one picture (WallClimbPages) ---

    /** Only the lamp changes the wall now: the plus is on, or several climbs are lit. */
    private fun severalOnWall(): Boolean =
        bleConnection.wallChoice.value.plus || bleConnection.wallClimbs.value.size > 1

    /**
     * The lamp while climbs of this phone are lit: it does what it showed. False when it
     * is the ordinary send. When the page has not caught up with the wall yet, a press
     * does nothing rather than replace several climbs unasked.
     */
    private fun pressWallLamp(lightOnly: Boolean = false): Boolean {
        val s = _state.value
        val lit = bleConnection.wallClimbs.value
        if (lit.isEmpty() || s.climb?.brand == BoardBrand.QUANTUM) return false
        // A playlist has the wall: the ordinary lamp is on the page, and it says so.
        if (sessionQueueManager.state.value.let { it.isActive || it.isConnecting }) return false
        val page = _wall.value?.takeIf {
            it.lit == lit && it.candidate.uuid == s.climb?.uuid && it.candidate.angle == s.angle &&
                (s.climb?.brand == BoardBrand.MOONBOARD || it.candidate.holds == s.holds)
        } ?: return severalOnWall()
        when (val action = page.action) {
            WallLampAction.Alone -> return false
            is WallLampAction.Off -> if (!lightOnly) sendController.showOnWall(action.rest, onWall = lit)
            is WallLampAction.Light -> sendController.showOnWall(action.target, onWall = lit, added = action.added)
            is WallLampAction.No -> _wallMisfit.value = action.why
        }
        return true
    }

    fun consumeWallMisfit() {
        _wallMisfit.value = null
    }

    /** The plus: the next climb the lamp lights joins the lit ones. */
    fun toggleWallPlus() = bleConnection.chooseOnWall(
        // Who turns it on wants a climb that fits.
        bleConnection.wallChoice.value.let { it.copy(plus = !it.plus, fitsOnly = !it.plus || it.fitsOnly) },
    )

    /** Overview: the lit climb the lamp replaces next. With one lit there is nothing to choose, the plus stays. */
    fun chooseWallClimb(uuid: String) {
        if (bleConnection.wallClimbs.value.size > 1) bleConnection.chooseOnWall(
            bleConnection.wallChoice.value.copy(plus = false, replaces = uuid),
        )
    }

    fun turnOffWallClimb(uuid: String) {
        val lit = bleConnection.wallClimbs.value
        if (lit.any { it.uuid == uuid }) sendController.showOnWall(lit.filterNot { it.uuid == uuid }, onWall = lit)
    }

    fun turnOffWall() = sendController.showOnWall(emptyList(), onWall = bleConnection.wallClimbs.value)

    fun recolourWallClimb(uuid: String, color: Int) {
        val lit = bleConnection.wallClimbs.value
        val changed = lit.map { climb ->
            if (climb.uuid != uuid) climb
            else climb.copy(color = WallClimbPolicy.palette(climb.brand).firstOrNull { it.argb == color } ?: return)
        }
        if (changed != lit) sendController.showOnWall(changed, onWall = lit)
    }

    private var relabelJob: Job? = null

    /** The lit climb on this page was given another angle: the wall has one angle, so it holds for all. */
    private fun relabelLitClimbs(uuid: String, angle: Int) {
        val lit = bleConnection.wallClimbs.value
        if (lit.none { it.uuid == uuid }) return
        relabelJob?.cancel()
        relabelJob = viewModelScope.launch {
            val difficulty = withContext(Dispatchers.IO) {
                lit.associate { climb ->
                    // Without a grade there the angle still holds.
                    climb.uuid to runCatching { boardRepository.getClimbByUuid(climb.uuid, angle)?.difficultyAverage }.getOrNull()
                }
            }
            bleConnection.relabelWallClimbs(angle, difficulty)
            sendController.announceAngle(lit, angle)
        }
    }

    /** Several climbs are lit, this one mirrored: its page opens as the wall shows it. */
    private fun isLitMirrored(uuid: String, holds: List<BoardHold>): Boolean {
        val lit = bleConnection.wallClimbs.value
        if (!severalOnWall()) return false
        val shown = lit.firstOrNull { it.uuid == uuid }?.holds?.toSet() ?: return false
        return shown != holds.toSet() && shown == mirrorHolds(holds).toSet()
    }

    /** The lamp of a climb that this phone has lit on the wall turns it off. */
    fun turnOffLitClimb() {
        if (pressWallLamp()) return
        val slot = (quantumLampPlan() as? QuantumLampPlan.Off)?.slot
            ?: QuantumLayerUiPolicy.litLayerFor(boardLayerManager.state.value, _state.value.climb?.uuid)?.slot
            ?: return
        turnOffQuantumRoute(slot)
    }

    // --- Quantum: colour instead of layers (QuantumWallColourPolicy) ---

    /** One of this phone's lit routes off: from its page's lamp, or from the overview. */
    fun turnOffQuantumRoute(slot: Int) {
        // Off is off: the next swipe must not light the wall again.
        quantumFollowSlot = null
        quantumFollowDue = false
        quantumFollowJob?.cancel()
        sendController.removeBoardLayer(slot)
    }

    /** The plus: the next climb the lamp lights gets a colour of its own, next to the lit ones. */
    fun toggleQuantumNewColour() {
        // A swipe that has not gone to the wall yet would still move the lit route.
        cancelQuantumFollow()
        _state.update { it.copy(quantumNewColour = !it.quantumNewColour) }
    }

    /** The swipe that is about to take the lit route along does not: the climber has decided otherwise. */
    private fun cancelQuantumFollow() {
        quantumFollowDue = false
        quantumFollowJob?.cancel()
    }

    /** Which of this phone's lit routes the lamp replaces next (overview: a tap on its row). */
    fun selectQuantumLampRoute(slot: Int) {
        _state.update { it.copy(quantumLampSlot = slot, quantumNewColour = false) }
    }

    /** The waiting climb is given up; nothing was on the wall for it. A send of it that is on its way is stopped. */
    fun stopQuantumWaiting() {
        quantumWaitingClimbs.stop()
        _state.update { it.copy(quantumWaiting = null) }
    }

    /** The full play time again for one of this phone's lit routes: the same route is sent anew. */
    fun extendQuantumRoute(slot: Int) = sendController.sendBoardLayer(slot)

    /** Another wall colour for one of this phone's lit routes. */
    fun recolourQuantumRoute(slot: Int, color: Int) {
        val layers = boardLayerManager.state.value
        val layer = QuantumWallColourPolicy.ownLit(layers).firstOrNull { it.slot == slot } ?: return
        val holds = layer.confirmedHolds?.takeIf { it.isNotEmpty() } ?: return
        if (color !in BoardLayerManager.LAYER_COLORS || color in layers.reservedLayerColors(slot)) return
        val request = QuantumWaitingClimb(
            climbUuid = layer.confirmedClimbUuid ?: return,
            climbName = layer.confirmedClimbName ?: layer.climbName,
            angle = layer.angle,
            holds = holds,
            newColour = false,
            slot = slot,
        )
        val job = sendController.lightQuantumClimb(request, slot, color) ?: return
        viewModelScope.launch {
            job.join()
            // Refused or interrupted: the row shows the colour the wall still has.
            boardLayerManager.state.value.layers
                .filter { it.slot == slot && it.status != com.cruxcoach.android.ble.BoardLayerStatus.CONFIRMED }
                .forEach { boardLayerManager.revertToWall(it.slot) }
        }
    }

    /** The next page change is a jump to a climb, not a swipe: no route is taken along. */
    fun skipNextQuantumFollow() {
        quantumSkipFollowOnce = true
    }

    private fun quantumPlacements(holds: List<BoardHold>): Set<Int> =
        holds.mapTo(mutableSetOf(), BoardHold::placementId)

    /** What the page's lamp does on a Quantum wall that is read live; null otherwise. */
    private fun quantumLampPlan(): QuantumLampPlan? {
        val current = _state.value
        val climb = current.climb ?: return null
        if (climb.brand != BoardBrand.QUANTUM) return null
        return QuantumWallColourPolicy.lampPlan(
            state = boardLayerManager.state.value,
            climbUuid = climb.uuid,
            placements = quantumPlacements(current.holds),
            newColour = current.quantumNewColour,
            lampSlot = current.quantumLampSlot,
            waiting = current.quantumWaiting,
        )
    }

    /**
     * The Quantum lamp: it does what it showed before the press. False when the
     * wall is not read live; the caller then sends the way it always did.
     */
    private fun pressQuantumLamp(lightOnly: Boolean = false): Boolean {
        val current = _state.value
        val climb = current.climb ?: return false
        val plan = quantumLampPlan() ?: return false
        if (lightOnly && plan !is QuantumLampPlan.Light) return true
        cancelQuantumFollow()
        when (plan) {
            is QuantumLampPlan.Off -> turnOffQuantumRoute(plan.slot)
            is QuantumLampPlan.Theirs, is QuantumLampPlan.NoFit -> Unit
            is QuantumLampPlan.Waiting -> stopQuantumWaiting()
            is QuantumLampPlan.Light -> {
                val request = QuantumWaitingClimb(
                    climbUuid = climb.uuid,
                    climbName = climb.name,
                    angle = current.angle,
                    holds = current.holds,
                    newColour = !plan.move,
                    slot = plan.slot.takeIf { plan.move },
                    color = plan.color,
                    replaces = QuantumWallColourPolicy.replaceKey(boardLayerManager.state.value, plan.slot)
                        .takeIf { plan.move },
                    difficultyAverage = climb.difficultyAverage,
                    boardBrand = climb.boardBrand,
                    layoutId = climb.layoutId,
                )
                if (plan.later) {
                    // It lights later with no page behind it: whether it belongs on this wall is asked now.
                    sendController.whenQuantumClimbFitsWall { waitForQuantum(request) }
                } else {
                    lightQuantum(request, plan)
                }
            }
        }
        return true
    }

    /**
     * The climb waits: it lights by itself once its holds and a place are free,
     * whether a climb page is open by then or not ([QuantumWaitingClimbs]). One
     * climb waits at a time. [refused]: the wall has just said no to it.
     */
    private fun waitForQuantum(request: QuantumWaitingClimb, refused: Boolean = false) {
        // Nothing waits without a connection, or on a wall a session owns.
        if (!quantumWaitingClimbs.wait(request, refused)) return
        _state.update { current ->
            current.copy(
                quantumWaiting = request,
                quantumNewColour = false,
                ble = when {
                    !refused -> current.ble.copy(error = null, success = false)
                    current.ble.error in QUANTUM_WAIT_ERRORS -> current.ble.copy(error = null)
                    else -> current.ble
                },
            )
        }
    }

    /** The lamp lights the page's climb now. */
    private fun lightQuantum(request: QuantumWaitingClimb, plan: QuantumLampPlan.Light) {
        val slot = plan.slot ?: return
        // Another send is on its way and its plan is in the rack: nothing is touched for one that cannot start.
        if (!sendController.canLightQuantumClimb()) return
        // No rack on screen, so nothing may be planned that is not lit: what an
        // earlier send left behind would reserve a colour and holds unseen.
        boardLayerManager.state.value.layers
            .filter {
                it.status == com.cruxcoach.android.ble.BoardLayerStatus.PREVIEW ||
                    it.status == com.cruxcoach.android.ble.BoardLayerStatus.FAILED
            }
            .forEach { boardLayerManager.revertToWall(it.slot) }
        val job = sendController.lightQuantumClimb(request, slot, plan.color) ?: return
        viewModelScope.launch {
            job.join()
            afterQuantumLight(request, cancelled = job.isCancelled)
        }
    }

    private fun afterQuantumLight(request: QuantumWaitingClimb, cancelled: Boolean) {
        val layers = boardLayerManager.state.value
        val lit = QuantumWallColourPolicy.ownLit(layers).firstOrNull {
            it.climbUuid == request.climbUuid && it.confirmedClimbUuid == request.climbUuid &&
                it.status == com.cruxcoach.android.ble.BoardLayerStatus.CONFIRMED
        }
        if (lit != null) {
            _state.update { current ->
                current.copy(
                    quantumLampSlot = lit.slot,
                    quantumNewColour = false,
                    quantumWaiting = current.quantumWaiting?.takeUnless { it.climbUuid == request.climbUuid },
                )
            }
            // It waited and the climber has lit it by hand: nothing is left to wait for.
            quantumWaitingClimbs.stopIfWaiting(request.climbUuid)
            return
        }
        // It did not light. There is no rack on screen in which a left-over plan
        // could be seen or removed: the layer goes back to what the wall shows.
        layers.layers
            .filter { it.climbUuid == request.climbUuid && it.status != com.cruxcoach.android.ble.BoardLayerStatus.SENDING }
            .forEach { boardLayerManager.revertToWall(it.slot) }
        // The page changed under the send: its climb is not what the climber asked for any more.
        if (cancelled) return
        // A send from off the page has no send line: the controller keeps its error.
        val error = sendController.offPageLightError
            ?: _state.value.ble.error.takeIf { _state.value.climb?.uuid == request.climbUuid }
        val outcome = QuantumWallColourPolicy.afterFailure(
            refused = error in QUANTUM_WAIT_ERRORS,
            wasWaiting = false,
            failures = 1,
        )
        // The wall said no (a hold is taken, no place, no colour): the lamp never
        // does. The climb waits, and is tried again once the wall has changed.
        if (outcome == QuantumWallColourPolicy.AfterFailure.WAIT_FOR_WALL) waitForQuantum(request, refused = true)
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
            // On the wall already (another route of this phone, or somebody
            // else's), or one of its holds is taken: the route stays where it
            // is, without a word, and the next swipe still takes it along.
            val plan = QuantumWallColourPolicy.lampPlan(
                state = boardLayerManager.state.value,
                climbUuid = climb.uuid,
                placements = quantumPlacements(_state.value.holds),
                newColour = false,
                lampSlot = slot,
                waiting = null,
            )
            if (plan != null && (plan !is QuantumLampPlan.Light || plan.later || plan.slot != slot)) return@launch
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
            // The press meant "light": a climb that turns out to be on this
            // wall already stays lit.
            deliverClimb(lightOnly = true)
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
    fun deliverClimb(lightOnly: Boolean = false) {
        val climbState = _state.value
        val climb = climbState.climb ?: return
        val decision = deliveryDecision() ?: return
        when (decision.target) {
            // A tap on the lamp is an explicit projection request. Quantum may
            // therefore claim the first genuinely free, conflict-free layer
            // without making the user open the layer rack first.
            BoardDeliveryTarget.DIRECT_BOARD -> if (!pressQuantumLamp(lightOnly) && !pressWallLamp(lightOnly)) sendController.sendToBoard(
                automaticLayer = true,
                userInitiated = true,
            )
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
        _state.update { it.copy(
            isMirrored = newMirrored,
            holds = holds,
            playback = it.playback.copy(allFrames = frames),
            ble = it.ble.copy(isSending = false, success = false, error = null, warning = null),
        ) }
        viewModelScope.launch { sendAutomaticallyIfEnabled() }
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
            // Several colours: once a route of this phone is lit, what a swipe
            // does to the wall is decided in one place ([followLitQuantumRoute]),
            // and it has just decided to leave the wall alone. Automatic sending
            // lights the first climb on a wall where this phone has nothing.
            if (climbState.climb?.brand == BoardBrand.QUANTUM &&
                (climbState.quantumNewColour || QuantumWallColourPolicy.ownLit(boardLayerManager.state.value).isNotEmpty())
            ) return
            // The plus is on: the climber is on the way to a climb to add. Several lit: a swipe
            // does not decide which one goes. Only the lamp changes the wall then.
            if (severalOnWall()) return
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
        // The climb that waits stays: it belongs to the connection, not to these pages.
        quantumWaitingClimbs.detachPage(quantumPageBusy)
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

        /** Climbs read at once for a swipe; some Android SQLite builds take 999 variables. */
        private const val SWIPE_QUERY_SIZE = 500
        /** How long a page has to stay before a swipe sends it to a Quantum board. */
        private const val QUANTUM_FOLLOW_SETTLE_MS = 600L
        /** How long a lamp pressed without a board waits for one: finding and
         *  picking a controller in the sheet takes a while. */
        private const val LIGHT_WHEN_CONNECTED_WAIT_MS = 120_000L
    }
}
