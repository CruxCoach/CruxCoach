package com.cruxcoach.android.ui.board.creator

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.cruxcoach.android.ble.BoardBleConnection
import com.cruxcoach.android.ble.WallContent
import com.cruxcoach.android.community.ClimbCreatorRepository
import com.cruxcoach.android.community.EditorAutosave
import com.cruxcoach.android.community.nothingSet
import com.cruxcoach.android.community.sameClimbAs
import com.cruxcoach.android.data.LedHoldColors
import com.cruxcoach.android.data.UserPreferences
import com.cruxcoach.data.repository.BoardImage
import com.cruxcoach.data.repository.BoardPlacement
import com.cruxcoach.data.repository.BoardRepository
import com.cruxcoach.data.repository.BoardSize
import com.cruxcoach.data.repository.CommunityClimbRow
import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.domain.board.BoardHold
import com.cruxcoach.domain.board.HoldRole
import com.cruxcoach.domain.board.MoonBoardVariant
import com.cruxcoach.domain.community.ClimbEditorState
import com.cruxcoach.domain.community.ClimbValidation
import com.cruxcoach.domain.community.brand
import com.cruxcoach.domain.community.encodeFrames
import com.cruxcoach.domain.community.paintWithBrush
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

private const val TAG = "ClimbEditor"

/** Under which [SavedEditor] is kept. */
private const val SAVED_EDITOR = "unsaved_editor"

/**
 * Pure UI state — board topology + editor draft + transient flags.
 * `boardSize` and `placements` are loaded once on init; `editor` is
 * mutated as the user taps holds + edits metadata.
 */
data class ClimbEditorUiState(
    val isLoading: Boolean = true,
    /** Active board layout the editor targets (from prefs). Drives both
     *  the brand split (`editor.boardBrand`) and the MoonBoard renderer's
     *  variant lookup (`rememberMoonBoardAsset(layoutId)`). */
    val layoutId: Long = 1L,
    /** With [layoutId] and the editor's brand: the wall this editor opened on. Saving and publishing use these,
     *  never the active board, which can be another one by then. */
    val productSizeId: Int? = null,
    /** Selectable publish angles for the active board, resolved data-driven in
     *  [loadBoardData]: MoonBoard → the variant's fixed configs; every other
     *  brand → the board's real angle set (DISTINCT climb_stats.angle, incl.
     *  negatives like Grasshopper -5°) via getSupportedAnglesForLayout, with a
     *  generic 20–70° fallback only when no climb exists yet. The dropdown
     *  reads this instead of a hardcoded list so a published setter angle can
     *  never land outside the board's real set and pollute the shared,
     *  per-board browse angle chips (which read the same DISTINCT query). */
    val angleOptions: List<Int> = listOf(20, 25, 30, 35, 40, 45, 50, 55, 60, 65, 70),
    val boardSize: BoardSize? = null,
    val placements: Map<Int, BoardPlacement> = emptyMap(),
    val boardImages: List<BoardImage> = emptyList(),
    val placementToLed: Map<Int, Int> = emptyMap(),
    /** The board's own LED colours by role; empty when its catalogue brings none. */
    val boardRoleColors: Map<Int, Int> = emptyMap(),
    val editor: ClimbEditorState = ClimbEditorState(),
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val validationIssues: List<ClimbValidation.Issue> = emptyList(),
    val duplicateOf: CommunityClimbRow? = null,    // populated when frames_hash matches existing
    val duplicateIsOwn: Boolean = false,           // duplicateOf is the user's own climb → offer to update it
    val pendingPublishConfirm: Boolean = false,    // dup-warn dialog gate
    val isPublishing: Boolean = false,
    /** A draft save is in flight. It can wait minutes for a catalogue import, so the buttons stay off until it is through. */
    val isSavingDraft: Boolean = false,
    val publishedUuid: String? = null,             // success terminal — UI navigates back
    /** Set true after a successful publish that didn't reach Kilter
     *  because the user has no connection. The screen reads it once,
     *  shows a "verbinde Kilter"-Snackbar with a [Verbinden]-Action,
     *  and clears it via [clearKilterConnectNudge]. */
    val showKilterConnectNudge: Boolean = false,
    /** Editor-visible Kilter-side publish outcome. Distinct from
     *  [showKilterConnectNudge] (which fires only when the user has no
     *  Kilter login at all): this carries the actual outcome — synced /
     *  diverged / failed / skipped — when Kilter publishing was
     *  attempted. The screen reads it as a follow-up Snackbar variant
     *  after the success terminal, then clears via
     *  [clearKilterPublishOutcome]. Pre-fix every non-Skipped(no-login)
     *  outcome was silent and the user navigated away thinking both
     *  destinations succeeded. */
    val kilterPublishOutcome: com.cruxcoach.android.data.kilter.KilterClimbPublisher.Outcome? = null,
    /** Optional Kind-1 auto-note outcome. Null = user didn't opt into
     *  auto-note; true = ≥ 1 relay accepted; false = 0 relays accepted
     *  (the climb is up but the announcement didn't go through). The
     *  screen renders a distinct snackbar when this is `false` so a
     *  silent-published outcome no longer hides relay reach loss. */
    val autoNotePublished: Boolean? = null,
    val errorMessage: String? = null,
    /** Non-error informational snackbar (e.g. "Sync läuft, Veröffentlichung
     *  startet danach"). Distinct from errorMessage so the screen can
     *  render it with a different colour and the user doesn't read it
     *  as a failure. Cleared by the screen after rendering. */
    val infoMessage: String? = null,
    /** Loaded-draft uuid — re-saving updates this row in place. */
    val loadedDraftUuid: String? = null,
    /** Heatmap intensities (placementId → 0..1) for "popular co-occurring holds". */
    val heatmap: Map<Int, Float> = emptyMap(),
    /** User-toggled visibility of the heatmap overlay. */
    val heatmapEnabled: Boolean = false,
    /** Drafts the user has saved locally; null = not yet loaded. */
    val drafts: List<CommunityClimbRow>? = null,
    val draftsSheetOpen: Boolean = false,
    /** User-configured LED colors — drives both the board rendering and
     *  the brush-chip tints so they always match what the LEDs show. */
    val ledColors: LedHoldColors = LedHoldColors(),
    /** True when publish is paused awaiting the "set up profile?" hint
     *  decision. UI shows a dialog → either navigates to the profile
     *  screen (`profileSetupRequested`) or dismisses (continues publish).
     *  Mutually exclusive with [pendingPublishConfirm] in practice — dup
     *  check runs first, profile hint second. */
    val pendingProfileHint: Boolean = false,
    /** One-shot flag: UI navigates to the profile editor and clears it
     *  via [acknowledgeProfileSetupNavigated]. */
    val profileSetupRequested: Boolean = false,
    /** Per-publish "also post a public Kind-1 note" toggle. Initialised
     *  from the global [UserPreferences.autoNoteEnabled] when the editor
     *  opens; the user can flip it for a single publish without
     *  affecting the global default. */
    val alsoPostNote: Boolean = false,
    /** User-editable Kind-1 note text. null = field hasn't been
     *  initialised yet (the editor's auto-note toggle hasn't been
     *  flipped to ON in this session, OR the screen hasn't seeded the
     *  default template into it yet). When non-null this string is
     *  what gets sent verbatim to publishKind1Note's template renderer
     *  — placeholders like `{name}`, `{naddr}`, `{npub_cruxcoach}`,
     *  `{cruxcoach_url}` are still substituted, so the user can keep
     *  the dynamic parts and only tweak the static prose around them. */
    val autoNoteText: String? = null,
    /** True when the editor is editing an already-published climb (came
     *  in via `editUuid`). In that case "Save as draft" is hidden — a
     *  published climb is not a draft, and re-saving it as one would
     *  create UX ambiguity ("did my edits go live?"). False for an own
     *  draft opened the same way, and in fork mode, because forking
     *  creates a fresh climb that *can* be parked as a draft. */
    val isEditingExisting: Boolean = false,
    /** What is set here also goes into the autosave, which brings it back the
     *  next time. False for a climb opened with "Edit climb": the board's one
     *  slot may hold another, unfinished climb. Leaving asks there instead. */
    val autosaved: Boolean = true,
    /** The climb as it is without this editor: the stored one (also while its
     *  save still runs), or what a remix starts from. Null for a new climb. */
    val original: ClimbEditorState? = null,
    /** Asked before unsaved changes are dropped or replaced. */
    val question: EditorQuestion? = null,
    /** [EditorQuestion.Leave] is answered: the screen goes back. */
    val leave: Boolean = false,
) {
    /** Something here is not stored. A new climb counts from its first hold. */
    val unsaved: Boolean
        get() = if (original == null) editor.selectedHolds.isNotEmpty() else !editor.sameClimbAs(original)

    val asksBeforeLeaving: Boolean get() = !autosaved && unsaved

    /** Changing the board closes the editor: not before the edited climb is saved or given up. */
    val holdsBoard: Boolean get() = !autosaved && (unsaved || isSavingDraft || isPublishing)
}

/** What the user wants to do while the editor holds unsaved changes. */
sealed interface EditorQuestion {
    data object Leave : EditorQuestion

    /** Another board was connected and could become the active one, see [ClimbEditorUiState.holdsBoard]. */
    data object ChangeBoard : EditorQuestion

    /** Another climb takes the editor: a draft from the list, or a remix of [climb]. */
    data class Open(val climb: CommunityClimbRow, val remix: Boolean) : EditorQuestion
}

/** Pure, testable resolution of the creator's selectable publish angles
 *  (FEAT-033). The VM does the IO (the brand-scoped DISTINCT climb_stats.angle
 *  query); these functions decide what the dropdown offers and keep the seeded
 *  angle a valid member. Mirrors BoardAnglePicker on the browse side, but the
 *  creator never falls back to a slider: Kilter also gets its real 0–70° set,
 *  and an empty query (brand-new board) falls back to a generic 5°-step list
 *  so the dropdown is never empty. */
object CreatorAnglePicker {
    /** Generic fallback for a board that has no published climb yet, so the
     *  DISTINCT-angles query is empty. */
    private val GENERIC = listOf(20, 25, 30, 35, 40, 45, 50, 55, 60, 65, 70)

    /** The selectable angles for a board. MoonBoard → the variant's fixed
     *  configs (2016/Mini/2024 = 40°, Masters = 25°/40°); every other brand →
     *  [supportedAngles] (the board's real set) when non-empty, else [GENERIC].
     *  Never empty. */
    fun optionsFor(brand: BoardBrand, layoutId: Long, supportedAngles: List<Int>): List<Int> =
        when (brand) {
            BoardBrand.MOONBOARD ->
                MoonBoardVariant.fromLayoutId(layoutId)?.angles ?: listOf(40)
            // Every Shiny Wall variant is set from 0 to 60 degrees.
            BoardBrand.SHINYWALL -> com.cruxcoach.domain.board.ShinyWallVariant.ANGLES
            else -> supportedAngles.ifEmpty { GENERIC }
        }

    /** Snap [angle] to the nearest available option so the editor never opens
     *  with an angle the dropdown doesn't offer (e.g. a 30° pref carried onto a
     *  35°/40°-only Touchstone). [options] is always non-empty here. */
    fun snapAngle(angle: Int, options: List<Int>): Int =
        if (angle in options) angle else options.minBy { kotlin.math.abs(it - angle) }
}

@HiltViewModel
class ClimbEditorViewModel @Inject constructor(
    @dagger.hilt.android.qualifiers.ApplicationContext private val appContext: android.content.Context,
    private val repository: ClimbCreatorRepository,
    private val boardRepository: BoardRepository,
    private val userPreferences: UserPreferences,
    private val bleConnection: BoardBleConnection,
    private val autosave: EditorAutosave,
    private val saves: com.cruxcoach.android.community.EditorSaves,
    private val savedStateHandle: androidx.lifecycle.SavedStateHandle,
    private val nostrSigner: com.cruxcoach.android.nostr.NostrIdentity,
    private val nostrProfileManager: com.cruxcoach.android.payment.NostrProfileManager,
    private val climbNavState: com.cruxcoach.android.ui.navigation.ClimbNavigationState,
    /** Read-only access to surface a "publish waits for sync" snackbar
     *  the moment the user taps Veröffentlichen during an in-flight
     *  board sync — without it the editor just looks frozen for tens
     *  of seconds while ClimbCreatorRepository.awaitBoardSyncQuiescent
     *  blocks waiting for the importer's writer-lock to release. */
    private val boardSyncManager: com.cruxcoach.android.data.BoardSyncManager,
) : ViewModel() {

    private val _state = MutableStateFlow(ClimbEditorUiState())
    val state: StateFlow<ClimbEditorUiState> = _state.asStateFlow()

    private val undoStack = ArrayDeque<ClimbEditorState>()
    private val redoStack = ArrayDeque<ClimbEditorState>()

    /** Debounced autosave job — restarted on every editor mutation. */
    private var autosaveJob: kotlinx.coroutines.Job? = null
    /** Newer than the autosave; written in [onCleared] if the debounce did not get to it. */
    private var autosavePending: ClimbEditorState? = null
    /** Counts the climbs this editor held: a save that ends after "Clear" or after another draft was loaded
     *  must not attach its draft to the new one, or the next save would replace the first climb. */
    private var climbSession = 0
    /** Exact-board key (brand_layout_size) the autosave reads/writes/clears
     *  under, so each board keeps its own in-flight draft. Set in loadBoardData. */
    private var autosaveBoardKey: String = ""
    /** Under which [saves] keeps track of a write: the slot this climb is autosaved in. An edited climb is in none,
     *  and must not be taken for the unfinished one that is. */
    private val writeKey: String get() = if (_state.value.autosaved) autosaveBoardKey else "${autosaveBoardKey}_edit"
    /** The board's angle when the editor opened, before an autosaved climb brought its own. */
    private var openingAngle: Int? = null
    /** What this editor held when Android ended the app in the background; null once it is back on screen. */
    private var resumable: SavedEditor? = SavedEditor.from(savedStateHandle[SAVED_EDITOR])
    /** The save or publish under way: what is stored until it is done. */
    private var write: Write? = null

    private class Write(val session: Int, val before: ClimbEditorState?, val climb: ClimbEditorState)
    /** Session-scoped counter of consecutive autosave write failures.
     *  Drives a future user-visible "autosave is broken — save manually"
     *  Snackbar; for now it lives in the log line for triage. */
    private var autosaveFailures: Int = 0

    /** Debounced heatmap-recompute job — restarted on holds change. */
    private var heatmapJob: kotlinx.coroutines.Job? = null

    init {
        savedStateHandle.setSavedStateProvider(SAVED_EDITOR) { toSave()?.toBundle() ?: android.os.Bundle() }
        viewModelScope.launch {
            // Without try/catch here a SQLite/DataStore read failure would
            // leave isLoading=true forever and the screen would show an
            // indefinite spinner. Flip isLoading=false + surface a generic
            // error so the user sees a Snackbar and can retry by reopening
            // the editor instead of being stuck.
            try {
                loadBoardData()
                handleNavigationArgs()
                resumable = null
            } catch (e: Exception) {
                Log.w(TAG, "ClimbEditor init load failed", e)
                _state.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = appContext.getString(com.cruxcoach.android.R.string.climb_creator_load_failed),
                    )
                }
            }
        }
        viewModelScope.launch {
            userPreferences.ledHoldColors.collect { colors ->
                _state.update { it.copy(ledColors = colors) }
            }
        }
        // Seed the per-publish auto-note toggle from the global default
        // once on init. Subsequent global flips don't fight the user's
        // per-session override; they only matter the next time the
        // editor opens.
        viewModelScope.launch {
            runCatching { userPreferences.autoNoteEnabled.first() }
                .onFailure { Log.w(TAG, "autoNoteEnabled read failed; default=false", it) }
                .getOrNull()?.let { initial ->
                    _state.update { it.copy(alsoPostNote = initial) }
                }
        }
    }

    /**
     * Read SavedStateHandle for `forkUuid` (Remix from existing climb) /
     * `editUuid` (edit your own published climb), and surface any
     * recovered autosave to the user. Drafts navigate via the drawer
     * instead so they're not handled here.
     */
    private suspend fun handleNavigationArgs() {
        // Defensive guard: any caller that accidentally passes the raw
        // route template constant (e.g. `Routes.CLIMB_CREATOR` instead of
        // `Routes.climbCreator()`) lands here with the literal placeholder
        // string `"{editUuid}"` / `"{forkUuid}"` — Compose Navigation
        // treats unsubstituted query placeholders as their literal
        // values. Coerce to null so the editor opens fresh in
        // creator mode (with autosave-restore) instead of running
        // a doomed source-lookup. Pairs with the FAB-routing fix in
        // NavGraph.kt that closed the only known producer of this
        // sentinel; this guard catches any future regression.
        fun normalize(s: String?): String? =
            if (s == null || s == "{editUuid}" || s == "{forkUuid}") null else s
        val editUuid: String? = normalize(savedStateHandle["editUuid"])
        val forkUuid: String? = normalize(savedStateHandle["forkUuid"])
        Log.i(TAG, "handleNavigationArgs: editUuid=$editUuid forkUuid=$forkUuid")
        openingAngle = _state.value.editor.angle
        // getMyClimbs filters on `created_by_pubkey = :pubkey`. Pre-fix
        // we passed the literal sentinel "__none__" — `getMyClimbs` then
        // matched zero rows and we silently fell through to
        // getCommunityClimbs (`source='nostr'` only). Own-published
        // climbs stay at `source='local'` until the live-sub echo
        // upserts them, but the E5 self-filter blocks that upsert by
        // design — so the editor opened EMPTY whenever the user tapped
        // ⋮ → Edit on a climb they had just published. Resolve the
        // active pubkey lazily; null only happens during a signer-init
        // race + then both queries no-op cleanly.
        val ownPubkey = runCatching { nostrSigner.getPublicKeyHex() }.getOrNull()
        if (editUuid != null) _state.update { it.copy(autosaved = false) }
        if (resume()) return
        if (editUuid != null) {
            // Kilter-immutability gate: a climb that was successfully
            // mirrored to Kilter ('synced') OR whose update Kilter
            // refused ('diverged') is frozen on the Kilter side. Local
            // edits would diverge from Kilter (cron pulls Kilter →
            // Blossom-bundle is stale w.r.t. our latest Nostr
            // replaceable). Refuse to load the editor and surface a
            // localized "use Remix instead" hint. The detail-screen
            // already greys the Edit menu item; this is a defensive
            // backstop for direct deep-links / older nav state.
            val kilterState = withContext(Dispatchers.IO) {
                runCatching { boardRepository.getKilterPublishState(editUuid) }.getOrNull()
            }
            if (kilterState?.status == "synced" || kilterState?.status == "diverged") {
                Log.w(TAG, "edit refused for $editUuid — kilter_status=${kilterState.status}")
                _state.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = appContext.getString(
                            com.cruxcoach.android.R.string.climb_editor_load_failed_kilter_locked
                        ),
                    )
                }
                return
            }
            Log.i(TAG, "edit gate ok kilter_status=${kilterState?.status} → proceeding to seedFromEdit")
            val source = withContext(Dispatchers.IO) {
                (ownPubkey?.let {
                    boardRepository.getMyClimbs(it)
                        .firstOrNull { row -> row.uuid.equals(editUuid, ignoreCase = true) }
                })
                    ?: boardRepository.getCommunityClimbs()
                        .firstOrNull { it.uuid.equals(editUuid, ignoreCase = true) }
            }
            Log.i(TAG, "edit-source lookup for $editUuid → found=${source != null} (uuid=${source?.uuid}, name=${source?.name})")
            if (source != null) seedFromEdit(source)
            else Log.w(TAG, "edit-source NOT FOUND for editUuid=$editUuid — editor will open empty + publish would create a new climb")
        } else if (forkUuid != null) {
            val source = withContext(Dispatchers.IO) {
                (ownPubkey?.let {
                    boardRepository.getMyClimbs(it)
                        .firstOrNull { row -> row.uuid.equals(forkUuid, ignoreCase = true) }
                })
                    ?: boardRepository.getCommunityClimbs()
                        .firstOrNull { it.uuid.equals(forkUuid, ignoreCase = true) }
                    // Final fallback: a raw climb (Kilter source) by uuid via the existing browse query.
                    ?: boardRepository.getClimbByUuid(forkUuid, angle = 40)?.let { c ->
                        CommunityClimbRow(
                            uuid = c.uuid, name = c.name + " Remix", setterUsername = c.setterUsername,
                            description = c.description, framesText = c.frames, source = "kilter",
                            syncStatus = "synced", createdByPubkey = null, nostrEventId = null,
                            nostrDTag = null, framesHash = null, createdAt = null, moveCount = c.storedMoveCount,
                            kilterSyncedAt = null, layoutId = c.layoutId, boardBrand = c.boardBrand,
                        )
                    }
            }
            if (source != null) {
                // The remix would take the place of an unfinished climb: show that one and ask.
                restoreAutosave()
                open(EditorQuestion.Open(source, remix = true))
            }
        }
        // Auto-restore the last autosave — only when the editor opens
        // *fresh* (no fork/edit seed). Pre-fix the only guard was
        // `selectedHolds.isEmpty()`, which silently fell back to the
        // autosave whenever seedFromEdit/seedFromFork failed (frames-
        // parse error, missing stats row, source-resolve miss). Result:
        // user tapped ⋮ → Edit on a published climb but got
        // *yesterday's draft* instead. Hard-gate the restore on "no
        // navigation args present" — if the user navigated here
        // explicitly to edit/remix something, the autosave never wins.
        // The drafts-drawer load path uses [loadDraft] directly which
        // doesn't go through this method, so it's also unaffected.
        if (editUuid == null && forkUuid == null) restoreAutosave()
        // Seed validationIssues against whatever final state we landed
        // on (empty editor, fork, edit, or restored autosave). Without
        // this, the publish-ready banner shows the "Valid" checkmark on
        // a fresh editor open even though the climb is empty — and the
        // Save / Publish buttons would be enabled. The state only
        // refreshed after the first user-driven applyEditor call.
        val current = _state.value.editor
        _state.update {
            it.copy(
                validationIssues = ClimbValidation.validate(
                    current.selectedHolds, current.name, current.description, current.angle,
                    current.setterGradeId,
                    brand = BoardBrand.fromWire(current.boardBrand),
                ),
            )
        }
    }

    private suspend fun restoreAutosave() {
        // The autosave slot is keyed to the EXACT active board
        // (autosaveBoardKey, set in loadBoardData), so a loaded snapshot
        // already belongs to this board — no brand guard needed. Merge only
        // the draft CONTENT into the current editor; never replace it
        // wholesale, or the brand/topology loadBoardData set would be
        // clobbered (the snapshot carries no brand → would default to Kilter
        // and pour the wrong hold-id space into a Tension/MoonBoard editor).
        val snapshot = withContext(Dispatchers.IO) { autosave.load(autosaveBoardKey) }
        if (snapshot != null && _state.value.editor.selectedHolds.isEmpty()) {
            applyEditor(
                _state.value.editor.copy(
                    selectedHolds = snapshot.state.selectedHolds,
                    name = snapshot.state.name,
                    description = snapshot.state.description,
                    setterGradeId = snapshot.state.setterGradeId,
                    angle = snapshot.state.angle ?: _state.value.editor.angle,
                )
            )
            // Saved, then closed while the save still waits for a catalogue: go on with that same climb.
            saves.uuidOfWaiting(snapshot.state, autosaveBoardKey)?.let { uuid ->
                _state.update { it.copy(loadedDraftUuid = uuid, original = it.editor) }
            }
        }
    }

    // ── Ended in the background ─────────────────────────────────

    /** Asked for whenever the app goes to the background. Null when nothing would be lost. */
    private fun toSave(): SavedEditor? {
        resumable?.let { return it } // Ended again before it was back on screen.
        val s = _state.value
        val running = write?.takeIf { it.session == climbSession }
        // The autosave brings a new climb back, but not which draft it is.
        val draftInSlot = s.autosaved && s.loadedDraftUuid != null
        if (s.leave || s.publishedUuid != null || !(s.unsaved || running != null || draftInSlot)) return null
        return SavedEditor(
            climb = s.editor,
            original = if (running != null) running.before else s.original,
            writing = running?.climb,
            uuid = s.loadedDraftUuid,
            newUuid = running?.let { saves.uuidOfWaiting(it.climb, writeKey) },
            published = s.isEditingExisting,
            brand = s.editor.boardBrand,
            layoutId = s.layoutId.toInt(),
            sizeId = s.productSizeId ?: return null,
        )
    }

    /** Goes on where Android ended the app. False when there is nothing left to go on with. */
    private suspend fun resume(): Boolean {
        val saved = resumable ?: return false
        val brand = _state.value.editor.boardBrand
        fun ClimbEditorState.onThisBoard() = copy(boardBrand = brand, activeBrush = defaultBrushFor(brand))
        val climb = saved.climb.onThisBoard()
        if (_state.value.autosaved) {
            // The slot was written after this was kept. Empty, the climb was saved since; or it holds another one.
            val slot = withContext(Dispatchers.IO) { autosave.load(autosaveBoardKey) }
            if (slot?.state?.sameClimbAs(climb) != true) return false
        }
        // Only the screen was ended, not the app: the save still runs and gets to its end.
        saves.uuidOfWaiting(climb, writeKey)?.let { uuid ->
            replaceEditor(climb, uuid, saved.published)
            return true
        }
        val stored = (saved.uuid ?: saved.newUuid)?.let { storedClimb(it) }
        if (stored != null && stored.climb.sameClimbAs(climb)) {
            // The save got through after all. An edited climb opens as it always does.
            if (!_state.value.autosaved) return false
            autosave.clear(autosaveBoardKey)
            replaceEditor(stored.climb, stored.uuid, stored.published)
            return true
        }
        if (stored == null && saved.uuid == null) {
            replaceEditor(climb, uuid = null, original = saved.original?.onThisBoard()) // Never saved.
        } else if (
            stored != null && !stored.closed &&
            listOfNotNull(saved.original, saved.writing).any { it.sameClimbAs(stored.climb) }
        ) {
            replaceEditor(climb, stored.uuid, stored.published, original = stored.climb)
        } else {
            // Changed, deleted or closed for edits meanwhile: that climb stays as it is, this one goes on as a new one.
            replaceEditor(climb, uuid = null, original = null)
            _state.update {
                it.copy(infoMessage = appContext.getString(com.cruxcoach.android.R.string.climb_creator_resumed_as_new))
            }
        }
        return true
    }

    /** A climb in the database. [closed]: its copy at Kilter takes no more changes, see [handleNavigationArgs]. */
    private class Stored(val climb: ClimbEditorState, val uuid: String, val published: Boolean, val closed: Boolean)

    /** The climb as it is in the database now, null when it is gone. */
    private suspend fun storedClimb(uuid: String): Stored? = withContext(Dispatchers.IO) {
        val row = boardRepository.getClimbByUuid(uuid, openingAngle ?: 0)?.takeIf { it.syncStatus != "deleted" }
            ?: return@withContext null
        val stats = boardRepository.getClimbStatsForUuid(uuid)
        val brand = _state.value.editor.boardBrand
        Stored(
            climb = ClimbEditorState(
                selectedHolds = parseHoldsForBrand(row.frames, brand),
                boardBrand = brand,
                activeBrush = defaultBrushFor(brand),
                name = row.name,
                description = row.description,
                angle = stats?.first ?: openingAngle,
                setterGradeId = stats?.second ?: com.cruxcoach.domain.board.KilterGradeMapper.DEFAULT_SETTER_GRADE_ID,
            ),
            uuid = row.uuid,
            published = !isDraft(row.syncStatus, row.nostrEventId),
            closed = boardRepository.getKilterPublishState(uuid)?.status.let { it == "synced" || it == "diverged" },
        )
    }

    /** Only a climb that never went out, and is not waiting to be sent again, can be saved as a draft. */
    private fun isDraft(syncStatus: String?, nostrEventId: String?) = syncStatus == "draft" && nostrEventId == null

    private fun seedFromFork(source: CommunityClimbRow) {
        // Brand is fixed by the active board (set in loadBoardData, which
        // runs before nav-arg handling). Remix/Edit entry points only
        // surface for the active board's own climbs, so source == active.
        val brand = _state.value.editor.boardBrand
        val holds = parseHoldsForBrand(source.framesText, brand)
        val seeded = ClimbEditorState(
            selectedHolds = holds,
            boardBrand = brand,
            activeBrush = defaultBrushFor(brand),
            name = source.name + if (!source.name.endsWith("Remix")) " Remix" else "",
            description = source.description,
            // Carry the angle loadBoardData already seeded from prefs —
            // building the state from scratch dropped it, so every Remix
            // opened with an "angle missing" validation error the user
            // had to re-resolve by hand.
            angle = openingAngle,
        )
        // Untouched, it is not autosaved: a look at a remix leaves nothing behind.
        replaceEditor(seeded, uuid = null)
    }

    /** Puts another climb into the editor. Only what differs from [original] counts as unsaved: changes from here on,
     *  unless something else is given. */
    private fun replaceEditor(
        climb: ClimbEditorState,
        uuid: String?,
        published: Boolean = false,
        original: ClimbEditorState? = climb,
    ) {
        undoStack.clear(); redoStack.clear()
        climbSession++
        // Recompute validation against the loaded snapshot. Without
        // this, the publish-ready banner (and Save / Publish enable
        // gates) keep whatever issues the editor had BEFORE the
        // load — e.g. "name missing" stays even though the loaded
        // draft has a name, until the next user edit triggers
        // applyEditor.
        val issues = ClimbValidation.validate(
            climb.selectedHolds, climb.name, climb.description, climb.angle,
            climb.setterGradeId,
            brand = BoardBrand.fromWire(climb.boardBrand),
        )
        _state.update {
            it.copy(
                editor = climb,
                original = original,
                loadedDraftUuid = uuid,
                isEditingExisting = published,
                draftsSheetOpen = false,
                canUndo = false,
                canRedo = false,
                validationIssues = issues,
            )
        }
        viewModelScope.launch { syncLeds() }
    }

    /** Parse frames into the editor's id→role map in the brand's editor
     *  palette — see [com.cruxcoach.domain.community.parseHoldsForEditor].
     *  MoonBoard keeps route roles (42/43/44); every other brand is folded
     *  into the Kilter boulder palette (12-15) so Aurora catalogue roles
     *  (1-4/5-8) from a remix match the brushes, chips and validation. */
    private fun parseHoldsForBrand(frames: String, brand: String): Map<Int, Int> =
        com.cruxcoach.domain.community.parseHoldsForEditor(frames, BoardBrand.fromWire(brand))

    /** Default paint brush per brand: green Start in each board's native
     *  role numbering. */
    private fun defaultBrushFor(brand: String): Int =
        if (BoardBrand.fromWire(brand) == BoardBrand.MOONBOARD) HoldRole.ROUTE_START else HoldRole.START

    /**
     * Edit-in-place: same uuid, no "Remix" suffix. Re-publish via
     * [doPublish] re-uses [ClimbEditorUiState.loadedDraftUuid] which
     * keeps the Nostr d-tag stable so the relay replaces the original
     * Kind-30078 event instead of duplicating it.
     */
    private suspend fun seedFromEdit(source: CommunityClimbRow) {
        val brand = _state.value.editor.boardBrand
        val holds = parseHoldsForBrand(source.framesText, brand)
        val stats = withContext(Dispatchers.IO) { boardRepository.getClimbStatsForUuid(source.uuid) }
        val currentAngle = _state.value.editor.angle
        val seeded = ClimbEditorState(
            selectedHolds = holds,
            boardBrand = brand,
            activeBrush = defaultBrushFor(brand),
            name = source.name,
            description = source.description,
            angle = stats?.first ?: currentAngle,
            // Default-fallback for legacy/imported drafts whose stats
            // row never had a setter_grade — without this they'd
            // hit publish-time `require(...)` instead of just
            // pre-seeding the publishable default.
            setterGradeId = stats?.second
                ?: com.cruxcoach.domain.board.KilterGradeMapper.DEFAULT_SETTER_GRADE_ID,
        )
        replaceEditor(seeded, uuid = source.uuid, published = !isDraft(source.syncStatus, source.nostrEventId))
    }

    private suspend fun loadBoardData() {
        // A climb brought back goes on with the board it is set on, whichever is active by now.
        val sizeId = resumable?.sizeId ?: userPreferences.boardProductSizeId.first()
        val layoutId = resumable?.layoutId ?: userPreferences.boardLayoutId.first()
        val layoutIdLong = layoutId.toLong()
        val defaultAngle = userPreferences.boardAngle.first()
        // Derive the brand from the stored board_brand, NOT fromLayoutId:
        // Aurora boards share layout ids with Kilter (Tension is layout 9
        // etc.), so fromLayoutId mis-resolves every Aurora board to Kilter
        // and the editor would load Kilter geometry for a Tension board.
        val brand = BoardBrand.fromWire(resumable?.brand ?: userPreferences.boardBrand.first())
        // Per-exact-board autosave slot (brand_layout_size). Set here, before
        // handleNavigationArgs runs the restore (init calls loadBoardData first),
        // so an in-flight draft only ever restores onto the board it started on.
        autosaveBoardKey = "${brand.wireValue}_${layoutIdLong}_${sizeId}"

        if (brand == BoardBrand.MOONBOARD) {
            // MoonBoard authoring: no Aurora placement/LED/image rows exist
            // (the board renders from the bundled image + measured holdXy
            // map, resolved screen-side via rememberMoonBoardAsset). Skip the
            // Kilter board-data load entirely; the editor stores brand-native
            // route roles (42/43/44) so the default brush is the green Start.
            _state.update {
                // Fixed-angle hardware: clamp the seed to the variant's
                // official configs (2016/Mini/2024 = 40°, Masters = 25°/40°).
                // The generic boardAngle pref can carry any 5°-step value
                // from a previous Kilter/Aurora board — seeding e.g. 30°
                // would publish a climb at an angle no other device's
                // browse picker offers.
                val allowed = CreatorAnglePicker.optionsFor(
                    brand = BoardBrand.MOONBOARD,
                    layoutId = layoutIdLong,
                    supportedAngles = emptyList(),
                )
                val candidate = it.editor.angle ?: defaultAngle
                val seedAngle = CreatorAnglePicker.snapAngle(candidate, allowed)
                it.copy(
                    isLoading = false,
                    layoutId = layoutIdLong,
                    productSizeId = sizeId,
                    angleOptions = allowed,
                    editor = it.editor.copy(
                        angle = seedAngle,
                        boardBrand = BoardBrand.MOONBOARD.wireValue,
                        activeBrush = HoldRole.ROUTE_START,
                    ),
                )
            }
            return
        }

        val brandWire = brand.wireValue
        val (size, placements, images, ledMap, supportedAngles, roleColors) = withContext(Dispatchers.IO) {
            val size = boardRepository.getProductSize(sizeId, brandWire)
            // Filter to set_ids actually rendered for this (brand, layout) —
            // see BoardRepository.getPlacementsForLayout for the why. Without
            // this the editor's tap-detection snaps to placements that
            // belong to other sets and aren't visible in the photo.
            val placements = boardRepository.getPlacementsForLayout(sizeId, layoutId, brandWire)
                .associateBy { it.placementId.toInt() }
            val images = boardRepository.getBoardImages(sizeId, layoutId, brandWire)
            val led = boardRepository.getPlacementLedMap(sizeId, brandWire)
            // The board's REAL angle set (DISTINCT climb_stats.angle, brand-
            // scoped, incl. negatives) — the same source the browse angle
            // chips read. Empty only for a brand-new board with no climbs yet.
            val angles = boardRepository.getSupportedAnglesForLayout(layoutId, brandWire)
            BoardLoad(size, placements, images, led, angles, boardRepository.getRoleColorMapForBrand(brandWire))
        }
        _state.update {
            val options = CreatorAnglePicker.optionsFor(brand, layoutIdLong, supportedAngles)
            val seedAngle = CreatorAnglePicker.snapAngle(it.editor.angle ?: defaultAngle, options)
            it.copy(
                isLoading = false,
                layoutId = layoutIdLong,
                productSizeId = sizeId,
                angleOptions = options,
                boardSize = size,
                placements = placements,
                boardImages = images,
                placementToLed = ledMap,
                boardRoleColors = roleColors,
                editor = it.editor.copy(angle = seedAngle, boardBrand = brand.wireValue),
            )
        }
    }

    private data class BoardLoad(
        val size: BoardSize?,
        val placements: Map<Int, BoardPlacement>,
        val images: List<BoardImage>,
        val ledMap: Map<Int, Int>,
        val supportedAngles: List<Int>,
        val roleColors: Map<Int, Int>,
    )

    /**
     * Short tap on a hold:
     * - **Active brush** → paint the brush role (or toggle off if already that role)
     * - **No active brush** → remove the hold (no-op on empty holds). Drag-
     *   and-drop continues to work via `moveHold`; long-press starts a drag
     *   regardless of brush state.
     */
    fun toggleHold(placementId: Int) {
        val cur = _state.value.editor
        val current = cur.selectedHolds[placementId]
        val brush = cur.activeBrush
        val next = if (brush != null) paintWithBrush(current, brush) else null
        val newHolds = if (next == null) {
            cur.selectedHolds - placementId
        } else {
            cur.selectedHolds + (placementId to next)
        }
        push(cur.copy(selectedHolds = newHolds))
        viewModelScope.launch { syncLeds() }
    }

    /**
     * Set the active brush from a chip-toolbar tap. Tapping the same
     * chip again deactivates the brush — taps then delete on hit.
     */
    fun toggleBrush(role: Int) {
        val cur = _state.value.editor
        val nextBrush = if (cur.activeBrush == role) null else role
        // Brush change isn't an undoable edit — just a UI cursor flip.
        _state.update { it.copy(editor = cur.copy(activeBrush = nextBrush)) }
        // Heatmap is brush-aware: switching brush changes which role's
        // placements are highlighted. Recompute against the cached parse,
        // so this is essentially free.
        recomputeHeatmap()
    }

    /**
     * Long-press + drag → MOVE the role from one placement to another.
     * Source loses its role; target gets it. If target already had a
     * role, it's overwritten by the source's role (the moving hold
     * "wins"). Drop on the same hold is a no-op.
     */
    fun moveHold(fromPlacementId: Int, toPlacementId: Int) {
        if (fromPlacementId == toPlacementId) return
        val cur = _state.value.editor
        val role = cur.selectedHolds[fromPlacementId] ?: return
        val newHolds = (cur.selectedHolds - fromPlacementId) + (toPlacementId to role)
        push(cur.copy(selectedHolds = newHolds))
        viewModelScope.launch { syncLeds() }
    }

    fun setName(name: String) = mutate { copy(name = name) }
    fun setDescription(desc: String) = mutate { copy(description = desc) }
    fun setSetterGradeId(gradeId: Int?) = mutate { copy(setterGradeId = gradeId) }
    fun setAngle(angle: Int?) = mutate { copy(angle = angle) }
    fun setAlsoPostNote(value: Boolean, defaultTemplate: String) {
        _state.update {
            // Seed the editor's auto-note text on first opt-in so the user
            // sees the default template immediately and can tweak it
            // before publishing. Don't overwrite an already-edited value
            // — toggling off+on must preserve the user's prose.
            val seeded = if (value && it.autoNoteText.isNullOrBlank()) defaultTemplate else it.autoNoteText
            it.copy(alsoPostNote = value, autoNoteText = seeded)
        }
    }

    fun setAutoNoteText(text: String) {
        _state.update { it.copy(autoNoteText = text) }
    }

    fun undo() {
        val previous = undoStack.removeLastOrNull() ?: return
        redoStack.addLast(_state.value.editor)
        applyEditor(previous)
        viewModelScope.launch { syncLeds() }
    }

    fun redo() {
        val nextState = redoStack.removeLastOrNull() ?: return
        undoStack.addLast(_state.value.editor)
        applyEditor(nextState)
        viewModelScope.launch { syncLeds() }
    }

    /** Save as draft — always succeeds locally, no Nostr roundtrip.
     *  False when no save was started: something is missing, or another one runs. */
    fun saveAsDraft(onSaved: (String) -> Unit): Boolean {
        val current = _state.value.editor
        val issues = ClimbValidation.validate(
            current.selectedHolds, current.name, current.description, current.angle,
            current.setterGradeId,
            brand = BoardBrand.fromWire(current.boardBrand),
        )
        if (issues.isNotEmpty()) {
            _state.update { it.copy(validationIssues = issues) }
            return false
        }
        // loadedDraftUuid is only set once the save is through, so a second tap
        // while the first still waits would write the same climb twice.
        if (!_state.claimDraftSave()) {
            Log.d(TAG, "saveAsDraft ignored — a save or publish is in flight")
            return false
        }
        if (boardSyncManager.state.value.isSyncing) {
            _state.update {
                it.copy(infoMessage = appContext.getString(
                    com.cruxcoach.android.R.string.climb_creator_draft_waiting_for_sync
                ))
            }
        }
        val session = climbSession
        val existing = _state.value.loadedDraftUuid
        val layoutId = _state.value.layoutId
        // From here on the save runs to its end, also without the editor.
        val before = _state.value.original
        val running = Write(session, before, current).also { write = it }
        _state.update { it.copy(original = current) }
        viewModelScope.launch {
            try {
                val uuid = saves.saveDraft(current, layoutId, existing, writeKey)
                // Edits made while the save was waiting are not in the draft; their autosave stays.
                if (_state.value.autosaved && _state.value.editor == current) dropAutosave()
                // Refresh the drafts list so the drawer shows the new
                // entry immediately (was stale if the drawer was already
                // open, and required close+reopen to repopulate). Plus
                // pin loadedDraftUuid so a follow-up "Save" updates this
                // row in place instead of creating a duplicate.
                val pubkey = runCatching { nostrSigner.getPublicKeyHex() }.getOrNull()
                val brand = _state.value.editor.boardBrand
                val drafts = withContext(Dispatchers.IO) {
                    boardRepository.getDraftClimbs(pubkey, brand)
                }
                _state.update { s ->
                    s.copy(drafts = drafts, loadedDraftUuid = if (session == climbSession) uuid else s.loadedDraftUuid)
                }
                onSaved(uuid)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e // The editor was closed; the save goes on without it.
            } catch (e: Exception) {
                Log.w(TAG, "saveDraft failed", e)
                _state.update {
                    it.copy(
                        original = if (session == climbSession) before else it.original,
                        errorMessage = appContext.getString(com.cruxcoach.android.R.string.climb_creator_save_failed),
                    )
                }
            } finally {
                if (write === running) write = null
                _state.update { it.copy(isSavingDraft = false) }
            }
        }
        return true
    }

    /** For a climb that is stored now, or deleted. */
    private suspend fun dropAutosave() {
        // Cancel pending debounce before clearing — see [clearEditor].
        autosaveJob?.cancel()
        autosavePending = null
        autosave.clear(autosaveBoardKey)
    }

    // ── Unsaved changes ─────────────────────────────────────────

    /** Back, by key, gesture or arrow, while [ClimbEditorUiState.asksBeforeLeaving]. */
    fun askToLeave() = _state.update { it.copy(question = EditorQuestion.Leave) }

    /** The board picker waits for the answer. */
    fun askToChangeBoard() {
        if (_state.value.asksBeforeLeaving) _state.update { it.copy(question = EditorQuestion.ChangeBoard) }
    }

    private suspend fun open(target: EditorQuestion.Open) {
        if (_state.value.unsaved) _state.update { it.copy(question = target, draftsSheetOpen = false) } else goOn(target)
    }

    fun cancelQuestion() = _state.update { it.copy(question = null) }

    /** Answered with "Save as draft": first the save, then what was asked for. */
    fun saveAndGoOn() {
        val question = _state.value.question ?: return
        val session = climbSession
        val started = saveAsDraft {
            // The save can wait minutes for a catalogue: what was changed meanwhile is not in it, and the user may
            // have gone on to another climb.
            if (session == climbSession && !_state.value.unsaved) {
                if (question is EditorQuestion.Open) {
                    _state.update { it.copy(infoMessage = appContext.getString(com.cruxcoach.android.R.string.climb_creator_draft_saved)) }
                }
                viewModelScope.launch { goOn(question) }
            }
        }
        if (started) cancelQuestion()
    }

    fun discardAndGoOn() {
        val question = _state.value.question ?: return
        cancelQuestion()
        viewModelScope.launch { goOn(question) }
    }

    private suspend fun goOn(question: EditorQuestion) {
        when (question) {
            EditorQuestion.Leave -> _state.update { it.copy(leave = true) }
            // Saved, or back to what is stored: the editor no longer holds the board.
            EditorQuestion.ChangeBoard -> if (_state.value.unsaved) {
                val s = _state.value
                val stored = s.original ?: s.editor.copy(selectedHolds = emptyMap(), name = "", description = "")
                replaceEditor(stored, uuid = s.loadedDraftUuid, published = s.isEditingExisting)
            }
            is EditorQuestion.Open -> {
                if (_state.value.autosaved) {
                    // Stored or given up: it must not come back. Only while its save still waits for a catalogue,
                    // the autosave is all that an app killed meanwhile would have of it.
                    val waiting = saves.uuidOfWaiting(_state.value.editor, autosaveBoardKey) != null
                    autosaveJob?.cancel()
                    autosavePending = null
                    if (!waiting) autosave.clear(autosaveBoardKey)
                }
                if (question.remix) seedFromFork(question.climb) else seedFromDraft(question.climb)
            }
        }
    }

    /**
     * Publish — first runs duplicate detection. If a duplicate is found,
     * surface the dialog and pause; the actual publish call is gated on
     * [confirmPublishWithDuplicate]. If no duplicate, proceeds straight
     * to save + Nostr push.
     */
    fun publish(sizeLabel: String, autoNoteTemplate: String? = null) {
        val current = _state.value.editor
        val issues = ClimbValidation.validate(
            current.selectedHolds, current.name, current.description, current.angle,
            current.setterGradeId,
            brand = BoardBrand.fromWire(current.boardBrand),
        )
        if (issues.isNotEmpty()) {
            _state.update { it.copy(validationIssues = issues) }
            return
        }
        // Atomic claim: a second tap arriving while the first publish's
        // findDuplicate / shouldShowProfileHint coroutine is in flight
        // would otherwise enter publish() again before doPublish flipped
        // isPublishing — launching a parallel saveAndPublish (duplicate
        // Nostr events, duplicate Kilter API calls, race on
        // loadedDraftUuid). StateFlow.update is the CAS primitive: if
        // current.isPublishing is true the second caller leaves it as-is
        // and we bail; the first caller flips it before launching.
        var claimed = false
        _state.update { s ->
            if (s.isPublishing || s.isSavingDraft) {
                claimed = false; s
            } else {
                claimed = true
                s.copy(isPublishing = true, errorMessage = null)
            }
        }
        if (!claimed) {
            Log.d(TAG, "publish ignored — a publish or draft save is in flight")
            return
        }
        viewModelScope.launch {
            // findDuplicate hits SQLDelight (frames-hash index lookup);
            // shouldShowProfileHint hits DataStore + maybe a relay.
            // Either can throw under DB lock contention / mid-migration
            // / corrupted prefs. Pre-fix the throw escaped the coroutine
            // silently — the publish button stayed in `isPublishing=true`
            // forever (CAS-claimed, never released), the UI showed an
            // indefinite spinner, no Snackbar, and the user could only
            // recover by killing the app. Catch + release the claim +
            // surface the existing localized publish-failed Snackbar.
            try {
                val dup = withContext(Dispatchers.IO) { repository.findDuplicate(current, _state.value.layoutId) }
                // Skip the dialog if the duplicate IS the draft we're updating.
                val ownLoaded = _state.value.loadedDraftUuid
                val isSelfReplace = dup != null && dup.uuid == ownLoaded
                if (dup != null && !isSelfReplace) {
                    val ownPubkey = runCatching { nostrSigner.getPublicKeyHex() }.getOrNull()
                    val isOwn = ownPubkey != null && dup.createdByPubkey == ownPubkey && dup.source != "kilter"
                    _state.update { it.copy(duplicateOf = dup, duplicateIsOwn = isOwn, pendingPublishConfirm = true) }
                    return@launch
                }
                // Profile-Hint: only on first publish without a Kind 0
                // profile and with hint not yet dismissed for this identity.
                if (shouldShowProfileHint()) {
                    _state.update { it.copy(pendingProfileHint = true) }
                    return@launch
                }
                doPublish(sizeLabel, autoNoteTemplate)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "publish pre-flight failed", e)
                _state.update {
                    it.copy(
                        isPublishing = false,
                        errorMessage = appContext.getString(com.cruxcoach.android.R.string.climb_creator_publish_failed),
                    )
                }
            }
        }
    }

    /** True when the user has no Kind 0 profile yet and hasn't dismissed
     *  the hint. Cheap check (cache-only) — never blocks the publish path
     *  on a relay round-trip. */
    private suspend fun shouldShowProfileHint(): Boolean {
        if (userPreferences.profileHintDismissed.first()) return false
        val pubkey = runCatching { nostrSigner.getPublicKeyHex() }.getOrNull() ?: return false
        // getProfile reads the local cache first; a missing profile only
        // triggers a relay fetch, which we tolerate (~few hundred ms,
        // happens at most once per identity-lifetime). If it fails, we
        // err on the side of not interrupting the publish.
        val profile = runCatching { nostrProfileManager.getProfile(pubkey) }.getOrNull()
        return profile?.displayName.isNullOrBlank()
    }

    /** User chose "set up profile" — navigate flag for the screen, no
     *  publish. Editor state is preserved; user comes back, taps publish
     *  again, and the hint won't fire (profile now set). Releases the
     *  isPublishing claim so the user can re-tap publish later.
     *
     *  setProfileHintDismissed is a DataStore write; pre-fix a write
     *  failure escaped the coroutine silently and the dialog stayed open
     *  with no path forward (the navigate flag never flipped). Catch +
     *  log + still update UI state so the user isn't trapped — worst case
     *  the hint will fire again next time, which is a recoverable UX
     *  glitch instead of a stuck dialog.
     */
    fun acceptProfileHint() {
        viewModelScope.launch {
            runCatching { userPreferences.setProfileHintDismissed(true) }
                .onFailure { Log.w(TAG, "setProfileHintDismissed failed", it) }
            _state.update {
                it.copy(
                    pendingProfileHint = false,
                    profileSetupRequested = true,
                    isPublishing = false,
                )
            }
        }
    }

    /** User chose "skip" — record dismissal so the hint doesn't fire
     *  again for this identity, then proceed with publish. Same
     *  guarantee as [acceptProfileHint]: a DataStore write failure
     *  doesn't strand the user on the dialog. */
    fun dismissProfileHintAndPublish(sizeLabel: String, autoNoteTemplate: String? = null) {
        // "Skip" and a tap outside the dialog both land here; only the first
        // of them may publish (see [confirmPublishWithDuplicate]).
        val taken = _state.consumePending({ it.pendingProfileHint }) { it.copy(pendingProfileHint = false) }
        if (!taken) return
        viewModelScope.launch {
            runCatching { userPreferences.setProfileHintDismissed(true) }
                .onFailure { Log.w(TAG, "setProfileHintDismissed failed", it) }
            doPublish(sizeLabel, autoNoteTemplate)
        }
    }

    /** Screen calls this after navigating to the profile editor so the
     *  one-shot flag clears. */
    fun acknowledgeProfileSetupNavigated() {
        _state.update { it.copy(profileSetupRequested = false) }
    }

    /** User accepted the duplicate-warning dialog → continue publish.
     *  Only the tap that closes the dialog publishes: a second tap before
     *  the dialog left the screen started a second publish, and without a
     *  draft uuid each created its own climb, a second apart. */
    fun confirmPublishWithDuplicate(sizeLabel: String, autoNoteTemplate: String? = null) {
        val taken = _state.consumePending({ it.pendingPublishConfirm }) {
            it.copy(duplicateOf = null, duplicateIsOwn = false, pendingPublishConfirm = false)
        }
        if (!taken) return
        doPublish(sizeLabel, autoNoteTemplate)
    }

    /** The duplicate is the user's own climb: publish the editor as an edit of
     *  it. Same uuid, so relays replace the original event; re-creating a
     *  climb to fix its name used to publish a second one with the same holds.
     *  The editor's name, grade and description replace the old ones. */
    fun updateExistingOnDuplicate(sizeLabel: String, autoNoteTemplate: String? = null) {
        val own = _state.value.duplicateOf?.takeIf { _state.value.duplicateIsOwn } ?: return
        val taken = _state.consumePending({ it.pendingPublishConfirm }) {
            it.copy(
                duplicateOf = null,
                duplicateIsOwn = false,
                pendingPublishConfirm = false,
                loadedDraftUuid = own.uuid,
                isEditingExisting = true,
            )
        }
        if (!taken) return
        doPublish(sizeLabel, autoNoteTemplate)
    }

    /** User declined the duplicate-warning dialog → stay in editor.
     *  Releases the isPublishing claim taken by publish(). */
    fun cancelPublishOnDuplicate() {
        _state.update {
            it.copy(duplicateOf = null, duplicateIsOwn = false, pendingPublishConfirm = false, isPublishing = false)
        }
    }

    private fun doPublish(sizeLabel: String, autoNoteTemplate: String? = null) {
        _state.update { it.copy(isPublishing = true, errorMessage = null) }
        // If the bulk board importer holds the writer-lock right now, the
        // saveDraft inside saveAndPublish will sit on awaitBoardSyncQuiescent
        // until isSyncing flips false. Flag that to the user immediately
        // via an info-snackbar so the spinner-while-waiting doesn't read
        // as a hang. The snackbar dismisses itself after ~4s; the publish
        // continues regardless.
        if (boardSyncManager.state.value.isSyncing) {
            _state.update {
                it.copy(infoMessage = appContext.getString(
                    com.cruxcoach.android.R.string.climb_creator_publish_waiting_for_sync
                ))
            }
        }
        val current = _state.value.editor
        val existingUuid = _state.value.loadedDraftUuid
        val layoutId = _state.value.layoutId
        val productSizeId = _state.value.productSizeId
        // It is stored before it is sent, and sent again later when no relay takes it now.
        val session = climbSession
        val before = _state.value.original
        val running = Write(session, before, current).also { write = it }
        _state.update { it.copy(original = current) }
        // Resolve the auto-note spec once at the publish-edge so the
        // repository + publisher don't need to know about ViewModel
        // state. Empty/null template + disabled toggle both collapse to
        // null (= skip Kind-1).
        val noteSpec = if (_state.value.alsoPostNote && !autoNoteTemplate.isNullOrBlank()) {
            com.cruxcoach.android.community.CommunityClimbPublisher.AutoNoteSpec(autoNoteTemplate)
        } else null
        viewModelScope.launch {
            val outcome = try {
                saves.publish(current, layoutId, productSizeId, sizeLabel, existingUuid, noteSpec, writeKey)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e // The editor was closed; the publish goes on without it.
            } catch (e: Exception) {
                Log.w(TAG, "publish failed", e)
                val stored = e !is ClimbCreatorRepository.NotStoredException
                _state.update {
                    it.copy(
                        isPublishing = false,
                        original = if (stored || session != climbSession) it.original else before,
                        errorMessage = appContext.getString(
                            if (stored) com.cruxcoach.android.R.string.climb_creator_publish_failed_will_retry
                            else com.cruxcoach.android.R.string.climb_creator_save_failed
                        ),
                    )
                }
                return@launch
            } finally {
                if (write === running) write = null
            }
            // An edited climb never wrote the slot; what is in there is another, unfinished one.
            if (_state.value.autosaved) dropAutosave()
            _state.update {
                it.copy(
                    isPublishing = false,
                    publishedUuid = outcome.uuid,
                    showKilterConnectNudge = outcome.nudgeToConnectKilter,
                    kilterPublishOutcome = outcome.kilterOutcome,
                    autoNotePublished = outcome.autoNotePublished,
                )
            }
        }
    }

    fun clearKilterConnectNudge() {
        _state.update { it.copy(showKilterConnectNudge = false) }
    }

    /** Screen calls this after rendering the kilter-side outcome
     *  Snackbar so it doesn't fire again on rotation/recomposition. */
    /** Screen calls this after rendering the info-snackbar so it
     *  doesn't re-fire on rotation/recomposition. */
    fun clearInfoMessage() {
        _state.update { it.copy(infoMessage = null) }
    }

    fun clearKilterPublishOutcome() {
        _state.update { it.copy(kilterPublishOutcome = null) }
    }

    /** Screen calls this after rendering the auto-note outcome snackbar
     *  so it doesn't re-fire on rotation/recomposition. */
    fun clearAutoNoteOutcome() {
        _state.update { it.copy(autoNotePublished = null) }
    }

    // ── Editor reset (toolbar trash icon) ────────────────────────

    /**
     * Wipe the editor's working state — selectedHolds, name, description,
     * setterGradeId, angle, brush — so the user can start over without
     * tapping each hold off. Also drops `loadedDraftUuid` (next save
     * creates a fresh draft instead of overwriting the previously-loaded
     * one) and clears the autosave slot (so the next editor open doesn't
     * auto-restore the just-cleared state). A draft opened with "Edit climb"
     * stays that draft, and the slot stays another climb's.
     *
     * The undo stack is preserved so a single Undo brings the wiped
     * state back if the tap was a misclick — the cleared autosave slot
     * is the price of that, but the working state is recoverable until
     * the next mutation.
     */
    fun clearEditor() {
        // Cancel the in-flight 500ms debounce synchronously so it
        // doesn't write the still-current state back to DataStore
        // right after we clear it.
        autosaveJob?.cancel()
        climbSession++
        if (_state.value.autosaved) viewModelScope.launch { autosave.clear(autosaveBoardKey) }
        // Clear the climb, not the board it is set on. A bare ClimbEditorState()
        // is a Kilter one: on a MoonBoard the editor turned into a Kilter wall
        // with foot holds, Kilter colours and no angle.
        // Through the undo stack: the button asks nothing, so an accidental
        // tap wiped every hold with no way back.
        val current = _state.value.editor
        push(
            ClimbEditorState(
                boardBrand = current.boardBrand,
                activeBrush = defaultBrushFor(current.boardBrand),
                angle = current.angle,
            )
        )
        _state.update {
            when {
                it.autosaved -> it.copy(loadedDraftUuid = null, original = null, isEditingExisting = false)
                it.isEditingExisting -> it.copy(loadedDraftUuid = null)
                else -> it
            }
        }
    }

    // ── Drafts drawer ───────────────────────────────────────────

    fun openDraftsSheet() {
        viewModelScope.launch {
            try {
                val pubkey = runCatching { nostrSigner.getPublicKeyHex() }.getOrNull()
                val brand = _state.value.editor.boardBrand
                val drafts = withContext(Dispatchers.IO) { boardRepository.getDraftClimbs(pubkey, brand) }
                _state.update { it.copy(drafts = drafts, draftsSheetOpen = true) }
            } catch (e: Exception) {
                Log.w(TAG, "openDraftsSheet failed", e)
                _state.update {
                    it.copy(errorMessage = appContext.getString(com.cruxcoach.android.R.string.climb_creator_drafts_load_failed))
                }
            }
        }
    }

    fun closeDraftsSheet() {
        _state.update { it.copy(draftsSheetOpen = false) }
    }

    /**
     * Load a draft into the editor. The hold map + metadata replace the
     * current editor state; the loaded uuid is tracked so re-saving
     * updates the same row in place. Doesn't touch any other drafts.
     * Asks first when the editor holds unsaved changes.
     *
     * `angle` and `setterGradeId` are pulled from `climb_stats` (a
     * separate row from `climbs`); without them the restored draft would
     * arrive with `angle=null`, the bottom-bar would falsely report
     * "ready to publish", and the next save would crash through the
     * IllegalArgumentException path with an English message.
     */
    fun loadDraft(draft: CommunityClimbRow) {
        viewModelScope.launch { open(EditorQuestion.Open(draft, remix = false)) }
    }

    private suspend fun seedFromDraft(picked: CommunityClimbRow) {
        // Picked while it was open with changes: the row from the list is older than what was saved just now.
        val draft = _state.value.drafts?.firstOrNull { it.uuid == picked.uuid } ?: picked
        try {
            // Brand comes from the live editor (set by loadBoardData,
            // same rule as seedFromEdit/seedFromFork): the drafts drawer
            // only lists the active board's drafts. Omitting it here let
            // the ClimbEditorState defaults reset a MoonBoard/Aurora
            // draft to boardBrand='kilter' — re-filing the row onto the
            // Kilter board on the next save and publishing it as a
            // Kilter climb on the legacy namespace.
            val brand = _state.value.editor.boardBrand
            val holds = parseHoldsForBrand(draft.framesText, brand)
            val stats = withContext(Dispatchers.IO) { boardRepository.getClimbStatsForUuid(draft.uuid) }
            val currentAngle = _state.value.editor.angle
            val seeded = ClimbEditorState(
                selectedHolds = holds,
                boardBrand = brand,
                activeBrush = defaultBrushFor(brand),
                name = draft.name,
                description = draft.description,
                angle = stats?.first ?: currentAngle,
                // Default-fallback for legacy drafts without a stats
                // row — see seedFromFork above for the same pattern.
                setterGradeId = stats?.second
                    ?: com.cruxcoach.domain.board.KilterGradeMapper.DEFAULT_SETTER_GRADE_ID,
            )
            replaceEditor(seeded, uuid = draft.uuid)
        } catch (e: Exception) {
            Log.w(TAG, "loadDraft failed for uuid=${draft.uuid}", e)
            _state.update {
                it.copy(errorMessage = appContext.getString(com.cruxcoach.android.R.string.climb_creator_drafts_load_failed))
            }
        }
    }

    fun deleteDraft(uuid: String) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val wasLoaded = _state.value.loadedDraftUuid == uuid
                boardRepository.deleteLocalClimb(uuid)
                // If the deleted row was the currently-loaded draft, also
                // wipe the autosave snapshot. Without this the editor's
                // next open would offer a "Restore previous session?" for
                // the deleted draft (single-slot autosave isn't tied to
                // any particular draft uuid), and accepting would
                // re-materialise the row the user just discarded.
                if (wasLoaded && _state.value.autosaved) dropAutosave()
                // Refresh the drawer's list.
                val pubkey = runCatching { nostrSigner.getPublicKeyHex() }.getOrNull()
                val brand = _state.value.editor.boardBrand
                val drafts = boardRepository.getDraftClimbs(pubkey, brand)
                _state.update { s ->
                    s.copy(drafts = drafts, loadedDraftUuid = if (wasLoaded) null else s.loadedDraftUuid)
                }
                // Browser must drop the deleted row on its next refresh.
                // Count typically drops too, but the explicit flag avoids
                // the race-prone "did the count query land before
                // ON_RESUME?" question. See ClimbNavigationState.
                climbNavState.creatorDataChanged = true
            } catch (e: Exception) {
                Log.w(TAG, "deleteDraft failed for uuid=$uuid", e)
                _state.update {
                    it.copy(errorMessage = appContext.getString(com.cruxcoach.android.R.string.climb_creator_drafts_delete_failed))
                }
            }
        }
    }

    // ── Heatmap overlay ──────────────────────────────────────────

    fun toggleHeatmap() {
        val nowEnabled = !_state.value.heatmapEnabled
        _state.update { it.copy(heatmapEnabled = nowEnabled) }
        if (nowEnabled) recomputeHeatmap()
    }

    private fun recomputeHeatmap() {
        if (!_state.value.heatmapEnabled) return
        // The co-occurrence heatmap is keyed on Aurora placement ids and is
        // overlaid by KilterBoardVisualization only — the MoonBoard renderer
        // has no heatmap layer, and MoonBoard hold-ids aren't placement ids.
        // Skip the compute entirely for MoonBoard drafts.
        if (!_state.value.editor.brand.hasHeatmap) return
        heatmapJob?.cancel()
        heatmapJob = viewModelScope.launch {
            kotlinx.coroutines.delay(HEATMAP_DEBOUNCE_MS)
            val angle = _state.value.editor.angle ?: return@launch
            try {
                val layoutId = _state.value.layoutId
                val seed = _state.value.editor.selectedHolds.keys
                // Brush-aware: when the user has a brush picked, the heatmap
                // suggests popular placements *for that role* among matching
                // climbs. With no brush (eraser/review), fall back to a
                // role-agnostic popularity view so the heatmap still gives
                // useful "where does this layout live" cues.
                val targetRole = _state.value.editor.activeBrush
                // Default dispatcher — the cold path does a single SQL read
                // (cached SQLDelight prepared stmt) followed by a CPU-bound
                // parse/aggregate over the cached IntArray[]. Hot path is pure
                // CPU. Default's pool fits better than IO here.
                val map = withContext(Dispatchers.Default) {
                    boardRepository.computeEditorHeatmap(layoutId, angle.toLong(), seed, targetRole)
                }
                _state.update { it.copy(heatmap = map) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // Heatmap is a non-essential overlay — a SQL throw or
                // parser error during recompute shouldn't crash the
                // editor or fail the publish. Pre-fix the throw escaped
                // the coroutine silently and the overlay just stayed
                // stale until the next hold-change. Log for triage,
                // leave the previous heatmap visible.
                Log.w(TAG, "heatmap recompute failed", e)
            }
        }
    }

    fun checkForDuplicate() {
        viewModelScope.launch {
            val dup = withContext(Dispatchers.IO) { repository.findDuplicate(_state.value.editor, _state.value.layoutId) }
            _state.update { it.copy(duplicateOf = dup) }
        }
    }

    fun dismissError() = _state.update { it.copy(errorMessage = null) }

    override fun onCleared() {
        autosavePending?.let { saves.autosaveOnClose(it, autosaveBoardKey) }
    }

    /** Mutate the editor state via a copy lambda + push to undo stack. */
    private fun mutate(transform: ClimbEditorState.() -> ClimbEditorState) {
        val cur = _state.value.editor
        push(cur.transform())
    }

    private fun push(next: ClimbEditorState) {
        if (next == _state.value.editor) return
        undoStack.addLast(_state.value.editor)
        if (undoStack.size > UNDO_DEPTH) undoStack.removeFirst()
        redoStack.clear()
        applyEditor(next)
    }

    private fun applyEditor(next: ClimbEditorState) {
        val previous = _state.value.editor
        // Live validation — the publish-ready banner stays accurate as the
        // user types/taps instead of only updating on the publish click.
        val issues = ClimbValidation.validate(
            holds = next.selectedHolds,
            name = next.name,
            description = next.description,
            angle = next.angle,
            setterGradeId = next.setterGradeId,
            brand = BoardBrand.fromWire(next.boardBrand),
        )
        _state.update {
            it.copy(
                editor = next,
                canUndo = undoStack.isNotEmpty(),
                canRedo = redoStack.isNotEmpty(),
                validationIssues = issues,
            )
        }
        // Only an editor that held a climb may empty the slot. Another angle in an empty one says nothing about the
        // climb in there, which may not even be read yet.
        if (!next.nothingSet() || !previous.nothingSet()) scheduleAutosave(next)
        if (next.selectedHolds.keys != previous.selectedHolds.keys) recomputeHeatmap()
    }

    /** Debounced write to DataStore; latest call wins.
     *
     *  Pre-fix the autosave write was un-guarded — a DataStore failure
     *  (disk-full, file corruption, permission revoked) would crash the
     *  coroutine silently. The user kept editing, no autosave was being
     *  written, and the next reopen offered no restore even though they
     *  were typing actively. Now we catch + log + bump a session-scoped
     *  failure counter; the recover UI doesn't yet surface the warning
     *  (deferred — needs UX), but the log line is enough to triage from
     *  a bug report.
     */
    private fun scheduleAutosave(next: ClimbEditorState) {
        // Edit-mode never writes to the shared creator-mode autosave —
        // the original climb still lives on Nostr + locally, so crash
        // recovery for in-flight edits is redundant. Without this guard,
        // backing out of a partial edit leaks edit-mode holds into the
        // next "Neuer Climb" via autosave-restore.
        if (!_state.value.autosaved) return
        autosaveJob?.cancel()
        autosavePending = next
        autosaveJob = viewModelScope.launch {
            kotlinx.coroutines.delay(AUTOSAVE_DEBOUNCE_MS)
            try {
                withContext(Dispatchers.IO) { autosave.save(autosaveBoardKey, next) }
                autosavePending = null
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                autosaveFailures++
                Log.w(TAG, "autosave write failed (session-failures=$autosaveFailures)", e)
            }
        }
    }

    /**
     * One-shot push of the current hold map. Used by the Editor screen
     * the moment a board connects so the user sees their in-progress
     * climb without having to tap a new hold first. Subsequent edits
     * are mirrored automatically by [syncLeds] which fires after every
     * [applyEditor].
     *
     * Suspending so the LaunchedEffect(bleConnected) in the editor
     * screen can await the actual BLE write completion — a fire-and-
     * forget launch would let the idle-disconnect timer tear down GATT
     * before sendClimb even started writing.
     */
    suspend fun pushCurrentHoldsToBoard() {
        syncLeds()
    }

    /**
     * Push the current hold map to the connected board's LEDs (best-effort —
     * if disconnected, the call is a no-op). Re-uses the existing
     * [BoardBleConnection.sendClimb] path; the editor exits SENDING back
     * to CONNECTED automatically and Quick-Send's auto-disconnect rule
     * is route-exempt so the connection is preserved across taps.
     */
    private suspend fun syncLeds() {
        val cur = _state.value
        if (cur.editor.brand == BoardBrand.QUANTUM) {
            // Quantum projections are controller-owned layers. The generic
            // editor mirror has no explicit rack slot/route identity and must
            // not fall back to the shared all-zero protocol user. Users can
            // stage the saved climb from detail once it has a real route UUID.
            Log.d(TAG, "syncLeds(quantum): suppressed until a scoped layer is assigned")
            return
        }
        if (cur.editor.brand == BoardBrand.MOONBOARD) {
            // MoonBoard preview: the board lights its own LEDs from the
            // climb frame (no per-hold LED address map like Kilter). Re-use
            // the same transport BoardSendController uses for sending a
            // catalogue MoonBoard climb. encodeFrames emits p{id}r42… which
            // MoonBoardFrameEncoder.encode (inside sendMoonBoardClimb) reads.
            val variant = MoonBoardVariant.fromLayoutId(cur.layoutId) ?: return
            val frames = cur.editor.encodeFrames()
            val result = runCatching {
                bleConnection.sendMoonBoardClimb(
                    frames,
                    variant,
                    userPreferences.moonBoardLedMode.first(),
                    content = WallContent.OTHER_PICTURE,
                )
            }
            result.fold(
                onSuccess = { Log.i(TAG, "syncLeds(moonboard): sendMoonBoardClimb ok=$it holds=${cur.editor.selectedHolds.size}") },
                onFailure = { Log.w(TAG, "syncLeds(moonboard): sendMoonBoardClimb threw", it) },
            )
            return
        }
        if (cur.editor.brand == BoardBrand.SHINYWALL) {
            // Shiny Wall: only the holds that changed since the last update
            // go out (no dark flash per tap); the editor's placement ids
            // carry the variant. An empty selection turns the wall dark.
            val variant = com.cruxcoach.domain.board.ShinyWallVariant.fromLayoutId(cur.layoutId) ?: return
            val holds = cur.editor.selectedHolds.map { (pid, role) -> BoardHold(pid, role) }
            runCatching { bleConnection.updateShinyWallHolds(holds, variant) }.fold(
                onSuccess = { Log.i(TAG, "syncLeds(shinywall): ok=$it holds=${holds.size}") },
                onFailure = { Log.w(TAG, "syncLeds(shinywall) threw", it) },
            )
            return
        }
        val ledMap = cur.placementToLed
        if (ledMap.isEmpty()) {
            Log.w(TAG, "syncLeds: placementToLed empty — board cannot light up; check loadBoardData ran")
            return
        }
        val holds = cur.editor.selectedHolds.map { (pid, role) -> BoardHold(pid, role) }
        if (holds.isEmpty()) {
            Log.d(TAG, "syncLeds: no holds selected — sending empty frame to clear board")
        }
        // The colours the saved climb will light in. Without them sendClimb
        // falls back to BoardPacketEncoder.roleToColor's Kilter defaults.
        val roleColors = cur.wallColors()
        val result = runCatching {
            bleConnection.sendClimb(
                holds,
                ledMap,
                roleColors,
                expectedBrand = cur.editor.brand,
                content = WallContent.OTHER_PICTURE,
            )
        }
        result.fold(
            onSuccess = { Log.i(TAG, "syncLeds: sendClimb returned ok=$it holds=${holds.size}") },
            onFailure = { Log.w(TAG, "syncLeds: sendClimb threw holds=${holds.size}", it) },
        )
    }

    companion object {
        private const val UNDO_DEPTH = 50
        private const val AUTOSAVE_DEBOUNCE_MS = 500L
        private const val HEATMAP_DEBOUNCE_MS = 500L
    }
}

/**
 * Clears a pending one-shot dialog flag and reports whether this caller was
 * the one that cleared it, atomically. Two taps on the same dialog button can
 * both arrive before recomposition removes the dialog.
 */
internal fun <T> MutableStateFlow<T>.consumePending(isPending: (T) -> Boolean, clear: (T) -> T): Boolean {
    var taken = false
    update { s ->
        if (isPending(s)) {
            taken = true
            clear(s)
        } else {
            taken = false
            s
        }
    }
    return taken
}

/** Claims the one draft save that may run at a time; false while a save or a publish is in flight. */
internal fun MutableStateFlow<ClimbEditorUiState>.claimDraftSave(): Boolean =
    consumePending({ !it.isSavingDraft && !it.isPublishing }) { it.copy(isSavingDraft = true, errorMessage = null) }

/** Colours the editor draws, the same as the climb's page: a colour means the same role on both screens.
 *  Only Kilter has a palette of the user's own; every other board has its standard one. */
internal fun ClimbEditorUiState.displayColors(): LedHoldColors =
    when (val brand = BoardBrand.fromWire(editor.boardBrand)) {
        BoardBrand.KILTER -> ledColors
        else -> LedHoldColors.standardFor(brand)
    }

/** Colours the live preview lights, by role, the same as sending the saved climb from its page. */
internal fun ClimbEditorUiState.wallColors(): Map<Int, Int> =
    if (BoardBrand.fromWire(editor.boardBrand) == BoardBrand.KILTER) ledColors.toRoleColorMap()
    else boardRoleColors.ifEmpty { displayColors().toRoleColorMap() }
