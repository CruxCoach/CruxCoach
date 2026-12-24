package com.cruxcoach.android.ui.board

import android.util.Log
import com.cruxcoach.android.R
import com.cruxcoach.android.ble.BoardBleConnection
import com.cruxcoach.android.ble.BoardClimbLayer
import com.cruxcoach.android.ble.BoardLayerBoardIdentity
import com.cruxcoach.android.ble.BoardLayerControllerRouteKey
import com.cruxcoach.android.ble.BoardLayerManager
import com.cruxcoach.android.ble.BoardLayerPlanKey
import com.cruxcoach.android.ble.BoardLayerRouteDetails
import com.cruxcoach.android.ble.BoardLayerStatus
import com.cruxcoach.android.ble.BoardLayerConflictPolicy
import com.cruxcoach.android.ble.QuantumCommandFailure
import com.cruxcoach.android.ble.BoardProjectionPolicy
import com.cruxcoach.android.ble.ClimbBleAdvertiser
import com.cruxcoach.android.ble.ConnectionState
import com.cruxcoach.android.ble.PhysicalBoardIdentity
import com.cruxcoach.android.ble.WallChoice
import com.cruxcoach.android.ble.WallClimb
import com.cruxcoach.android.ble.reservedLayerColors
import com.cruxcoach.android.ble.hasCompleteQuantumLedMapping
import com.cruxcoach.android.ble.hasConfirmableQuantumDiodeCount
import com.cruxcoach.android.ble.matchesQuantumPlayers
import com.cruxcoach.android.ble.quantumHoldTypesAllowed
import com.cruxcoach.android.ble.planKey
import com.cruxcoach.android.ble.removePaintBoxLayers
import com.cruxcoach.android.ble.turnOffOwnQuantumClimbs
import com.cruxcoach.android.data.LedHoldColors
import com.cruxcoach.android.data.ProjectedBoard
import com.cruxcoach.android.data.SessionQueueState
import com.cruxcoach.android.data.SessionQueueManager
import com.cruxcoach.android.data.SessionRole
import com.cruxcoach.android.data.SessionVisibility
import com.cruxcoach.android.data.UserPreferences
import com.cruxcoach.android.ui.settings.BoardConfigurationMismatch
import com.cruxcoach.android.ui.settings.BoardMismatchKind
import com.cruxcoach.android.ui.settings.BoardSendIdentity
import com.cruxcoach.android.ui.settings.boardSizeMismatch
import com.cruxcoach.android.ui.settings.resolveBoardConfigurationMismatch
import com.cruxcoach.util.DateTimeUtil
import com.cruxcoach.data.repository.BoardRepository
import com.cruxcoach.data.repository.ClimbWithStats
import com.cruxcoach.data.repository.PersonalBoardRepository
import com.cruxcoach.data.repository.brand
import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.domain.board.BoardHold
import com.cruxcoach.domain.board.QuantumBoardPacketEncoder
import com.cruxcoach.domain.board.BoardClimbParser
import com.cruxcoach.domain.board.ShinyWallVariant
import com.cruxcoach.domain.board.WallClimbPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Detail-layer controls may coexist with the playlist only while the playlist
 * is wholly local. Once a session is advertised, requested to be advertised,
 * joined, or still connecting, its queue exclusively owns board mutations.
 */
internal fun localQuantumLayerManagementAllowed(session: SessionQueueState): Boolean =
    !session.isConnecting && (
        !session.isActive ||
            (session.isPlaylist &&
                session.role == SessionRole.HOST &&
                session.visibility == SessionVisibility.LOCAL_ONLY &&
                session.visibilityRequested == SessionVisibility.LOCAL_ONLY)
        )

/** A private playlist is local transport state, not a shared-session owner.
 * Its explicit detail lamp may temporarily override a single-projection wall;
 * automatic detail sends must still leave playlist pacing in control. */
internal fun privatePlaylistDetailLightAllowed(session: SessionQueueState): Boolean =
    session.isActive &&
        !session.isConnecting &&
        session.isPlaylist &&
        session.role == SessionRole.HOST &&
        session.visibility == SessionVisibility.LOCAL_ONLY &&
        session.visibilityRequested == SessionVisibility.LOCAL_ONLY

/**
 * Handles BLE send/clear operations and nearby climb advertising.
 *
 * Plain Kotlin class (not a ViewModel). Receives a [CoroutineScope] from the
 * parent ViewModel for launching async work.
 */
internal class BoardSendController(
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<ClimbDetailState>,
    private val boardRepository: BoardRepository,
    private val personalBoardRepo: PersonalBoardRepository,
    private val bleConnection: BoardBleConnection,
    private val userPreferences: UserPreferences,
    private val climbAdvertiser: ClimbBleAdvertiser,
    private val sessionQueueManager: SessionQueueManager,
    private val isSharingEnabled: () -> Boolean,
    private val boardLayerManager: BoardLayerManager,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /** A command of the climber starts: a climb that waits and is just being sent gives way. */
    private val onClimberCommand: () -> Unit = {},
    /** Whether somebody else sends a climb for this phone right now (a climb that waited). */
    private val otherSendInFlight: () -> Boolean = { false },
    /** The wall went dark by this phone: no climb is "still visible" on it. */
    private val onWallDark: suspend () -> Unit = {},
) {

    private var sendJob: Job? = null
    /** A climb that is not on the page going to the wall; a page change does not cancel it. */
    private var offPageJob: Job? = null

    /** The send whose error [offPageLightError] keeps; null while the last one was of the page's climb. */
    private var offPageFence: Long? = null

    /**
     * Why the last climb [lightQuantumClimb] sent from off the page did not
     * light: such a send has no send line to say it on. Null when it lit, and
     * after a send of the page's own climb.
     */
    @Volatile
    var offPageLightError: Int? = null
        private set

    /** Whether [lightQuantumClimb] could start now: no send of the page or of a waiting climb is on its way. */
    fun canLightQuantumClimb(): Boolean =
        localQuantumLayerManagementAllowed(sessionQueueManager.state.value) &&
            state.value.ble.connectionState == ConnectionState.CONNECTED &&
            sendJob?.isActive != true && offPageJob?.isActive != true && !otherSendInFlight()

    /** Whether a send of this controller is on its way. */
    val sendInFlight: Boolean
        get() = sendJob?.isActive == true || offPageJob?.isActive == true

    /** A command of the climber goes first: it ends a waiting climb's send like the page's own. */
    private fun cancelSendsForCommand() {
        sendJob?.cancel()
        offPageJob?.cancel()
        onClimberCommand()
    }

    /** Cancel any in-flight send (used when switching climbs). */
    fun cancelSend() {
        sendJob?.cancel()
    }

    /**
     * Which climb variant a send belongs to.
     *
     * A send outlives the screen state it started from: the job suspends on
     * preference reads, an LED-map query and the BLE write itself, and an
     * angle change in between replaces the climb underneath it. Cancelling
     * covers the suspended case — a cancelled coroutine never resumes past its
     * suspension point. It does not cover the rest of the window, where the
     * job is already past its last suspension and would report the previous
     * variant's result as the new one's: "sent", a layer selection, a history
     * entry, all for a climb the user has already navigated away from.
     */
    private data class SendVariant(
        val climbUuid: String?,
        val angle: Int,
        /**
         * The holds actually being sent, not a flag that stands in for them.
         *
         * Mirroring is one way the hold set changes under a running send;
         * stepping a route frame is another, and neither touches the climb or
         * the angle. Identifying the variant by what goes on the wall covers
         * every way it can change, including ones nobody has added yet.
         */
        val holds: List<BoardHold>,
    )

    private fun ClimbDetailState.variant() = SendVariant(climb?.uuid, angle, holds)

    private suspend fun sendIdentity(snapshot: ClimbDetailState): BoardSendIdentity? {
        val climb = snapshot.climb ?: return null
        val activeBrand = preferenceEvidence { userPreferences.boardBrand.first() }
            ?.let(BoardBrand::fromWire)
        return BoardSendIdentity(
            climbBrand = climb.brand,
            climbLayoutId = climb.layoutId,
            activeBrand = activeBrand,
            activeLayoutId = preferenceEvidence { userPreferences.boardLayoutId.first().toLong() },
            activeProductSizeId = preferenceEvidence { userPreferences.boardProductSizeId.first() },
            connectedBrand = runCatching { bleConnection.connectedBoardBrand.value }.getOrNull(),
            connectedQuantumModel = runCatching { bleConnection.connectedQuantumModel.value }.getOrNull(),
        )
    }

    private suspend fun <T> preferenceEvidence(read: suspend () -> T): T? = try {
        read()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    private fun mismatchError(mismatch: BoardConfigurationMismatch): Int = when (mismatch.kind) {
        BoardMismatchKind.CONNECTED_BRAND,
        BoardMismatchKind.CONNECTED_MODEL -> R.string.board_send_error_connected_board_mismatch
        BoardMismatchKind.ACTIVE_SIZE -> R.string.board_send_error_climb_off_board
        BoardMismatchKind.ACTIVE_BRAND,
        BoardMismatchKind.ACTIVE_LAYOUT -> R.string.board_send_error_brand_mismatch
    }

    private fun updateMismatch(fence: SendFence, mismatch: BoardConfigurationMismatch) {
        updateForVariant(fence) {
            it.copy(
                ble = it.ble.copy(
                    isSending = false,
                    error = mismatchError(mismatch),
                    mismatch = mismatch,
                ),
                nearby = it.nearby.copy(debugInfo = "board configuration mismatch: ${mismatch.kind}"),
            )
        }
    }

    /** One send, and the variant it was started for. */
    private data class SendFence(val id: Long, val variant: SendVariant)

    private var sendSequence = 0L

    private fun beginSendFence(snapshot: ClimbDetailState = state.value): SendFence {
        sendSequence += 1
        return SendFence(sendSequence, snapshot.variant())
    }

    /**
     * A state write from a send that may already have been superseded.
     *
     * Two questions, deliberately answered apart:
     *
     *  - the **claim** — "sent", an error, a layer selection, a history entry —
     *    belongs to the variant it was made for, and is dropped once the screen
     *    has moved on. That is the whole point of the fence.
     *  - the **spinner** belongs to this controller, not to any variant. If a
     *    dropped claim also dropped the `isSending = false` that came with it,
     *    the screen would sit busy forever with nothing behind it. So it is
     *    cleared whenever this is still the newest send; when a newer one has
     *    already started, that one owns the spinner and this write leaves it be.
     */
    private fun updateForVariant(
        fence: SendFence,
        transform: (ClimbDetailState) -> ClimbDetailState,
    ) {
        if (fence.id == offPageFence) {
            // No page shows this send: the error it would have written is kept for whoever started it.
            val probe = state.value
            offPageLightError = transform(probe.copy(ble = probe.ble.copy(error = offPageLightError))).ble.error
        }
        state.update { current ->
            when {
                current.variant() == fence.variant -> transform(current)
                fence.id == sendSequence -> current.copy(ble = current.ble.copy(isSending = false))
                else -> current
            }
        }
    }

    /** FEAT-031 colours, in priority order:
     *  1. the board's OWN catalogue colours (placement_roles.led_color),
     *     keyed by the real frame role-id — once the board's chunk ships
     *     placement_roles this is exact + per-board;
     *  2. else the conventional per-brand defaults — Kilter stays
     *     user-configurable, the Aurora family uses its standard scheme
     *     (MoonBoard uses its own send path). */
    private suspend fun roleColors(brand: BoardBrand): Map<Int, Int> = withContext(ioDispatcher) {
        boardRepository.getRoleColorMapForBrand(brand.wireValue)
    }.ifEmpty {
        val fallback = if (brand == BoardBrand.KILTER) {
            userPreferences.ledHoldColors.first()
        } else {
            LedHoldColors.standardFor(brand)
        }
        fallback.toRoleColorMap()
    }

    /**
     * The page's climb as the one that is lit from now on. None where this phone could
     * not say so for long: on another phone's relay the host writes without telling it,
     * and a route goes on to its next picture.
     */
    private fun aloneOnWall(s: ClimbDetailState, productSizeId: Long?, leds: Set<Int>): List<WallClimb> =
        if (s.ble.connectedViaRelay || s.playback.isRoute) emptyList()
        else listOfNotNull(s.toWallClimb(productSizeId, leds))

    /** Record a successful board-send into the local "Verlauf" history.
     *
     * The Verlauf is "climbs you SENT to the board" — the engagement event the
     * user asked for (sent, not just clicked) — so it fires on every
     * successful push (Aurora/Kilter AND MoonBoard), independent of whether an
     * ascent is later logged. Deduped by (climb, angle) at the DB layer
     * (INSERT OR REPLACE), so re-sending the same climb just bumps its entry to
     * most-recent rather than flooding the list. Best-effort: a history write
     * must never fail the send. */
    private suspend fun recordSentToHistory(s: ClimbDetailState) {
        val climb = s.climb ?: return
        val now = DateTimeUtil.nowIso()
        runCatching {
            personalBoardRepo.recordClimbHistory(
                climbUuid = climb.uuid,
                climbName = climb.name,
                angle = s.angle.toLong(),
                difficultyAverage = climb.difficultyAverage,
                boardBrand = climb.boardBrand,
                layoutId = climb.layoutId,
                climbedAt = now,
                recordedAt = now,
            )
        }.onFailure { Log.w(TAG, "recordClimbHistory(send) failed", it) }
    }

    fun sendToBoard(
        automaticLayer: Boolean = false,
        userInitiated: Boolean = false,
        /** Quantum: the layer whose lit route this climb takes the place of, when
         *  the climber swiped on from it. Ignored once that layer is dark. */
        quantumFollowSlot: Int? = null,
        /** Quantum: light this climb next to this phone's lit route, on a free
         *  place, instead of in its place. */
        quantumAdditional: Boolean = false,
    ) {
        // When a session queue is active, the queue controls what's on the board.
        // The sole exception is Quantum's private local playlist: its stable
        // layer rack is the playlist's own direct-controller state. Do not
        // relax this for other brands or for any joinable session.
        val localQuantumLayer = state.value.climb?.brand == BoardBrand.QUANTUM &&
            localQuantumLayerManagementAllowed(sessionQueueManager.state.value)
        val privatePlaylistOverride = userInitiated &&
            privatePlaylistDetailLightAllowed(sessionQueueManager.state.value)
        if (isBoardOwnedBySession() && !localQuantumLayer && !privatePlaylistOverride) {
            Log.d(TAG, "sendToBoard: suppressed (session queue active)")
            return
        }
        // FEAT-027: a MoonBoard climb sends an ASCII `frames` payload — it has
        // no Aurora `holds` list and no LED map. Gate on a non-blank frames
        // string and route through the dedicated MoonBoard transport.
        if (state.value.climb?.brand == BoardBrand.MOONBOARD) {
            sendMoonBoardToBoard(privatePlaylistOverride)
            return
        }
        if (state.value.climb?.brand == BoardBrand.SHINYWALL) {
            sendShinyWallToBoard(privatePlaylistOverride)
            return
        }
        if (state.value.climb?.brand == BoardBrand.QUANTUM) {
            // Quantum never claims a place by page selection. The detail lamp
            // is an explicit request: assign the current climb to a layer,
            // then transmit exactly that identity. Swiping on only moves a
            // route this phone has lit already ([quantumFollowSlot]).
            sendCurrentQuantumClimb(automaticLayer, quantumFollowSlot, quantumAdditional)
            return
        }
        val s = state.value
        if (s.holds.isEmpty() || s.ble.connectionState != ConnectionState.CONNECTED) {
            state.update { it.copy(nearby = it.nearby.copy(
                debugInfo = "skip: holds=${s.holds.size} conn=${s.ble.connectionState}"
            )) }
            return
        }
        if (s.ble.isSending) {
            state.update { it.copy(nearby = it.nearby.copy(debugInfo = "skip: already sending")) }
            return
        }

        state.update { it.copy(
            ble = it.ble.copy(
                isSending = true,
                success = false,
                error = null,
                warning = null,
                mismatch = null,
            ),
            nearby = it.nearby.copy(debugInfo = "sending...")
        ) }
        Log.i(TAG, "sendToBoard: start frames=${s.holds.size}")
        val variant = beginSendFence(s)
        sendJob = scope.launch {
            try {
                // Board-match guard, part 1: the CONNECTED board's brand wins.
                // Switching the active board in Settings never disconnects, so
                // the pref can diverge from the board still on the link — the
                // pref-only check below would happily send a Tension climb to
                // a still-connected Kilter board, lighting the wrong holds.
                val identity = sendIdentity(s) ?: return@launch
                resolveBoardConfigurationMismatch(identity)?.let {
                    updateMismatch(variant, it)
                    return@launch
                }
                // Board-match guard, part 2: you can only send a climb to a
                // board of the same family as the ACTIVE board. A climb opened
                // from a mixed list or deep link can differ from the active
                // board; sending it would light the wrong holds. (This Kilter
                // branch is only reached for non-MoonBoard climbs, so the
                // check catches the "active board is a MoonBoard" mismatch.)
                val activeBrand = identity.activeBrand?.wireValue
                    ?: userPreferences.boardBrand.first()
                updateForVariant(variant) { it.copy(nearby = it.nearby.copy(debugInfo = "loading LED map...")) }
                val productSizeId = userPreferences.boardProductSizeId.first()
                val placementToLed = withContext(ioDispatcher) {
                    // FEAT-031: scope the LED map to the active board's brand so an
                    // Aurora board (Tension etc.) lights its OWN holds, not Kilter's
                    // same-numbered product_size rows. activeBrand == climb.brand here
                    // (guarded above), so it is the connected board's brand.
                    boardRepository.getPlacementLedMap(productSizeId, activeBrand)
                }
                if (placementToLed.isEmpty()) {
                    updateForVariant(variant) { it.copy(
                        ble = it.ble.copy(isSending = false, error = R.string.board_send_error_no_led_data),
                        nearby = it.nearby.copy(debugInfo = "no LED data")
                    ) }
                    return@launch
                }
                updateForVariant(variant) { it.copy(nearby = it.nearby.copy(debugInfo = "BLE sending...")) }
                // brand == climb.brand == active board (guarded above).
                val brand = BoardBrand.fromWire(activeBrand)
                val roleColorMap = roleColors(brand)
                // Holds outside the configured board size (e.g. the detail
                // screen's larger "effective board" render, or kickboard rows
                // on a no-kickboard size) have no LED mapping and are skipped
                // by the encoder — the wall shows a partial climb. Surface a
                // non-blocking warning instead of a plain "sent ok".
                val unmappedHolds = s.holds.count { it.placementId !in placementToLed }
                // FEAT-023: if NONE of the climb's holds map to the active
                // board's LED grid it's a wrong-board climb the brand guard
                // can't catch (e.g. a Kilter Homewall climb opened from a list
                // while an Original size is configured — both are 'kilter').
                // Refuse with a clear message instead of firing an empty frame
                // + a vague "some holds not lit" warning.
                if (unmappedHolds == s.holds.size) {
                    updateMismatch(variant, boardSizeMismatch(identity))
                    return@launch
                }
                val success = bleConnection.sendClimb(
                    s.holds,
                    placementToLed,
                    roleColorMap,
                    climbUuid = s.climb?.uuid,
                    expectedBrand = brand,
                    shows = aloneOnWall(
                        s, productSizeId.toLong(), s.holds.mapNotNullTo(mutableSetOf()) { placementToLed[it.placementId] },
                    ),
                )
                Log.i(TAG, "sendToBoard: writes done success=$success unmapped=$unmappedHolds")
                updateForVariant(variant) { it.copy(
                    ble = it.ble.copy(
                        isSending = false,
                        success = success,
                        error = if (!success) R.string.board_send_error_send_failed else null,
                        warning = if (success && unmappedHolds > 0) R.string.board_send_warning_holds_not_lit else null,
                    ),
                    nearby = it.nearby.copy(debugInfo = "sent ok=$success unmapped=$unmappedHolds")
                ) }
                if (success) {
                    recordSentToHistory(s)
                    if (privatePlaylistOverride) {
                        sessionQueueManager.markExternalBoardWrite(s.climb?.uuid, s.angle)
                    }
                }
                // Advertise climb to nearby devices if sharing is enabled
                val sharingEnabled = isSharingEnabled()
                val climb = state.value.climb
                val debugMsg = when {
                    !success -> "send failed"
                    climb == null -> "climb null"
                    else -> {
                        val result = climbAdvertiser.advertiseClimb(
                            climb.uuid,
                            state.value.angle,
                            sharingEnabled,
                            board = ProjectedBoard(climb.brand, climb.layoutId),
                        )
                        "adv: $result"
                    }
                }
                updateForVariant(variant) { it.copy(nearby = it.nearby.copy(debugInfo = debugMsg)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "sendToBoard failed", e)
                updateForVariant(variant) { it.copy(
                    ble = it.ble.copy(isSending = false, error = R.string.board_send_error_generic),
                    nearby = it.nearby.copy(debugInfo = "exception: ${e.message?.take(50)}")
                ) }
            }
        }
    }

    /** Store the current Quantum climb in the selected local slot. No BLE
     * command is sent; PREVIEW is intentionally a useful offline state. */
    fun assignCurrentToBoardLayer() {
        if (!localQuantumLayerManagementAllowed(sessionQueueManager.state.value)) return
        val snapshot = state.value
        if (snapshot.climb?.brand != BoardBrand.QUANTUM || snapshot.holds.isEmpty()) return
        val slot = selectedSlotFor(snapshot) ?: return
        val slotBefore = boardLayerManager.state.value.layers.firstOrNull { it.slot == slot }
        val expectedCurrent = slotBefore?.planKey()
        val variant = beginSendFence(snapshot)
        scope.launch {
            val layer = buildQuantumLayer(snapshot, slot, slotBefore) ?: return@launch
            if (!boardLayerManager.assignPreviewIfCurrent(layer, expectedCurrent)) {
                updateForVariant(variant) { current -> current.copy(
                    ble = current.ble.copy(error = R.string.board_layer_error_state_unavailable),
                ) }
                return@launch
            }
            updateForVariant(variant) {
                it.copy(
                    selectedBoardLayerSlot = slot,
                    selectedBoardLayerColor = layer.color,
                    ble = it.ble.copy(success = false, error = null, warning = null),
                )
            }
        }
    }

    /** Send one already assigned layer. The displayed detail climb may be a
     * different page; the layer owns the immutable route/hold snapshot. */
    fun sendBoardLayer(slot: Int) = launchQuantumLayerSend(listOf(slot))

    /**
     * The rack is staged for the board that is on the link right now.
     *
     * The binding in [BoardClimbDetailViewModel] clears the rack when the board
     * changes, so this is the window it cannot cover: a swap that lands between
     * the tap and the write. A layer is a diode plan for one controller, and
     * sending it to another one lights holds nobody chose.
     */
    private suspend fun layersBelongToConnectedBoard(): Boolean {
        val board = bleConnection.connectedBoardDescriptor.value ?: return false
        if (board.boardBrand != BoardBrand.QUANTUM) return false
        val physical = runCatching { PhysicalBoardIdentity.resolve(board) }.getOrNull() ?: return false
        val model = bleConnection.connectedQuantumModel.value ?: return false
        return boardLayerManager.isBoundTo(
            BoardLayerBoardIdentity(physical.value, model.productSizeId)
        )
    }

    /** Send all four local assignments sequentially. A full capacity
     * preflight prevents a half-applied rack when foreign users leave fewer
     * physical controller places than the local preview needs. */
    fun sendAllBoardLayers() {
        val slots = boardLayerManager.state.value.layers.sortedBy { it.slot }.map { it.slot }
        if (slots.isEmpty()) return
        // Capacity shown in the rack can already be stale because another app
        // may have joined or left. The send path refreshes authoritatively and
        // performs an all-plan preflight before its first mutation.
        launchQuantumLayerSend(slots)
    }

    private fun sendCurrentQuantumClimb(
        automaticLayer: Boolean,
        followSlot: Int? = null,
        additional: Boolean = false,
    ) {
        if (!localQuantumLayerManagementAllowed(sessionQueueManager.state.value)) return
        val snapshot = state.value
        if (snapshot.holds.isEmpty() || snapshot.ble.connectionState != ConnectionState.CONNECTED) return
        val existingSlot = snapshot.climb?.uuid
            ?.let(boardLayerManager::layerForClimb)
            ?.slot
        val explicitlySelectedSlot = snapshot.selectedBoardLayerSlot
        if (!automaticLayer && existingSlot != null && explicitlySelectedSlot != null &&
            explicitlySelectedSlot != existingSlot
        ) {
            state.update {
                it.copy(ble = it.ble.copy(error = R.string.quantum_layer_already_assigned_error))
            }
            return
        }
        // Following keeps the identity and colour of the route being left, also
        // next to a second layer of this phone, where the automatic answer would
        // be a free place.
        val litFollowSlot = followSlot?.takeIf { slot ->
            boardLayerManager.state.value.layers.any {
                it.slot == slot && it.ownedByThisInstallation && it.confirmedRouteUuid != null
            }
        }
        val resolvedSlot = existingSlot
            ?: litFollowSlot
            ?: if (automaticLayer) automaticQuantumSlot(snapshot, additional) else explicitlySelectedSlot
        if (resolvedSlot == null) {
            if (!automaticLayer) {
                state.update { it.copy(ble = it.ble.copy(error = R.string.board_layer_error_all_assigned)) }
            }
            return
        }
        val slot: Int = resolvedSlot
        val slotBefore = boardLayerManager.state.value.layers.firstOrNull { it.slot == slot }
        val expectedCurrent = slotBefore?.planKey()
        cancelSendsForCommand()
        val variant = beginSendFence(snapshot)
        sendJob = scope.launch {
            val identity = sendIdentity(snapshot) ?: return@launch
            resolveBoardConfigurationMismatch(identity)?.let {
                updateMismatch(variant, it)
                return@launch
            }
            val connectedBrand = bleConnection.connectedBoardBrand.value
            if (connectedBrand != null && connectedBrand != BoardBrand.QUANTUM) {
                updateForVariant(variant) { it.copy(
                    ble = it.ble.copy(error = R.string.board_send_error_connected_board_mismatch),
                ) }
                return@launch
            }
            if (BoardBrand.fromWire(userPreferences.boardBrand.first()) != BoardBrand.QUANTUM) {
                updateForVariant(variant) { it.copy(
                    ble = it.ble.copy(error = R.string.board_send_error_brand_mismatch),
                ) }
                return@launch
            }
            val layer = buildQuantumLayer(snapshot, slot, slotBefore) ?: return@launch
            if (!boardLayerManager.assignPreviewIfCurrent(layer, expectedCurrent)) {
                updateForVariant(variant) { current -> current.copy(
                    ble = current.ble.copy(error = R.string.board_layer_error_state_unavailable),
                ) }
                return@launch
            }
            updateForVariant(variant) {
                it.copy(
                    selectedBoardLayerSlot = slot,
                    selectedBoardLayerColor = layer.color,
                )
            }
            sendQuantumLayers(listOf(layer.planKey()), variant)
        }
    }

    /**
     * Resolve a slot for the detail screen's primary "light" action.
     *
     * Automatic allocation is deliberately conservative: previews reserve a
     * local slot, controller occupancy must leave room for a new identity, and
     * every physically active route must be resolved well enough to prove
     * there is no hold conflict. This is the same one-answer policy rendered
     * by the rack, so the lamp and its visible recommendation cannot diverge.
     */
    private fun automaticQuantumSlot(snapshot: ClimbDetailState, additional: Boolean = false): Int? {
        val suggestion = QuantumLayerUiPolicy.summarize(
            state = boardLayerManager.state.value,
            currentClimbUuid = snapshot.climb?.uuid,
            currentPlacements = snapshot.holds.mapTo(mutableSetOf(), BoardHold::placementId),
            additional = additional,
        )
        val slot = suggestion.suggestedSlot
        val color = suggestion.suggestedColor
        if (slot == null || color == null) {
            val error = when (suggestion.suggestionBlock) {
                QuantumLayerSuggestionBlock.NO_HOLDS -> R.string.board_send_error_no_led_data
                QuantumLayerSuggestionBlock.MULTI_FRAME_UNVERIFIED ->
                    R.string.board_layer_error_multi_frame_unverified
                QuantumLayerSuggestionBlock.UNKNOWN_LAYER -> R.string.board_layer_error_external_unknown
                QuantumLayerSuggestionBlock.HOLD_CONFLICT -> R.string.board_layer_error_shared_hold_local
                QuantumLayerSuggestionBlock.HOLD_CONFLICT_OTHER_APP ->
                    R.string.board_layer_error_shared_hold_other_app
                QuantumLayerSuggestionBlock.BOARD_FULL -> R.string.board_layer_error_board_full
                QuantumLayerSuggestionBlock.NO_COLOR -> R.string.board_layer_error_color_taken
                QuantumLayerSuggestionBlock.NO_SLOT, null -> R.string.board_layer_error_all_assigned
            }
            state.update { it.copy(ble = it.ble.copy(error = error)) }
            return null
        }
        state.update {
            it.copy(
                selectedBoardLayerSlot = slot,
                selectedBoardLayerColor = color,
            )
        }
        return slot
    }

    private fun selectedSlotFor(snapshot: ClimbDetailState): Int? {
        val existing = snapshot.climb?.uuid?.let(boardLayerManager::layerForClimb)
        val selected = snapshot.selectedBoardLayerSlot
        if (existing != null && selected != null && selected != existing.slot) {
            // A controller route cannot safely jump to another stable user UUID:
            // when it is live that would require an explicit scoped removal, and
            // even a local duplicate would make the rack label disagree with the
            // identity actually updated. Keep the old layer until the user
            // removes it deliberately.
            state.update {
                it.copy(
                    ble = it.ble.copy(error = R.string.quantum_layer_already_assigned_error),
                )
            }
            return null
        }
        return selected ?: existing?.slot ?: run {
            state.update {
                it.copy(ble = it.ble.copy(error = R.string.board_layer_error_all_assigned))
            }
            null
        }
    }

    private suspend fun buildQuantumLayer(
        snapshot: ClimbDetailState,
        slot: Int,
        existing: BoardClimbLayer?,
    ): BoardClimbLayer? {
        val climb = snapshot.climb ?: return null
        return buildQuantumLayer(
            climbUuid = climb.uuid,
            climbName = climb.name,
            angle = snapshot.angle,
            holds = snapshot.holds,
            slot = slot,
            existing = existing,
            requestedColor = snapshot.selectedBoardLayerColor,
        )
    }

    private suspend fun buildQuantumLayer(
        climbUuid: String,
        climbName: String,
        angle: Int,
        holds: List<BoardHold>,
        slot: Int,
        existing: BoardClimbLayer?,
        requestedColor: Int?,
    ): BoardClimbLayer? {
        val colorsUsedElsewhere = boardLayerManager.state.value.reservedLayerColors(slot)
        val requested = requestedColor
            ?: existing?.color
            ?: boardLayerManager.defaultColor(slot)
        val color = requested.takeIf {
            it in BoardLayerManager.LAYER_COLORS && it !in colorsUsedElsewhere
        }
            ?: BoardLayerManager.LAYER_COLORS.firstOrNull { it !in colorsUsedElsewhere }
            ?: run {
                state.update { it.copy(ble = it.ble.copy(error = R.string.board_layer_error_color_taken)) }
                return null
            }
        // A catalogue climb plays under the vendor's route id; a climb made in the
        // app under its own id, spelled the way the board reports it back.
        val routeUuid = withContext(ioDispatcher) {
            boardRepository.getQuantumExternalRouteUuid(climbUuid)
        } ?: QuantumBoardPacketEncoder.canonicalUuid(climbUuid)
        return BoardClimbLayer(
            slot = slot,
            climbUuid = climbUuid,
            routeUuid = routeUuid,
            climbName = climbName,
            angle = angle,
            userUuid = boardLayerManager.identityForSlot(slot),
            color = color,
            holds = holds,
            status = BoardLayerStatus.PREVIEW,
        )
    }

    /**
     * The question a send asks first, for a climb that is left to wait instead:
     * does the page's climb belong on the wall that is connected? A climb that
     * waits lights later with no page behind it, so it is asked at the press. A
     * mismatch is reported on the page the way a send reports it; [fits] runs
     * when there is none.
     */
    fun whenQuantumClimbFitsWall(fits: () -> Unit) {
        val snapshot = state.value
        scope.launch {
            val mismatch = sendIdentity(snapshot)?.let { resolveBoardConfigurationMismatch(it) }
            // The page has moved on: the press was for another climb.
            if (state.value.variant() != snapshot.variant()) return@launch
            if (mismatch == null) {
                fits()
            } else {
                state.update {
                    it.copy(
                        ble = it.ble.copy(error = mismatchError(mismatch), mismatch = mismatch),
                        nearby = it.nearby.copy(debugInfo = "board configuration mismatch: ${mismatch.kind}"),
                    )
                }
            }
        }
    }

    /**
     * Light [request] on [slot] in [color]: the lamp of the colour model, where
     * the page has decided before the press what it does (see
     * [QuantumWallColourPolicy]). The climb is the one on the page, or one that
     * waited for its holds while the climber moved on; only the page's own
     * climb reports on the page's send line, and a page change cancels only
     * that one. Whether it lit is in the layer state once the returned job ends.
     * Null when nothing was started.
     */
    fun lightQuantumClimb(
        request: QuantumWaitingClimb,
        slot: Int,
        @androidx.annotation.ColorInt color: Int?,
    ): Job? {
        if (!localQuantumLayerManagementAllowed(sessionQueueManager.state.value)) return null
        val snapshot = state.value
        if (request.holds.isEmpty() || snapshot.ble.connectionState != ConnectionState.CONNECTED) return null
        if (sendJob?.isActive == true || offPageJob?.isActive == true || otherSendInFlight()) return null
        val onPage = snapshot.climb?.uuid == request.climbUuid && snapshot.angle == request.angle &&
            snapshot.holds == request.holds
        val slotBefore = boardLayerManager.state.value.layers.firstOrNull { it.slot == slot }
        val expectedCurrent = slotBefore?.planKey()
        sendSequence += 1
        val variant = SendFence(
            sendSequence,
            if (onPage) snapshot.variant() else SendVariant("off-page:${request.climbUuid}", request.angle, request.holds),
        )
        offPageLightError = null
        offPageFence = variant.id.takeUnless { onPage }
        val job = scope.launch {
            if (onPage) {
                val identity = sendIdentity(snapshot) ?: return@launch
                resolveBoardConfigurationMismatch(identity)?.let {
                    updateMismatch(variant, it)
                    return@launch
                }
            }
            val connectedBrand = bleConnection.connectedBoardBrand.value
            if (connectedBrand != null && connectedBrand != BoardBrand.QUANTUM) {
                updateForVariant(variant) { it.copy(
                    ble = it.ble.copy(error = R.string.board_send_error_connected_board_mismatch),
                ) }
                return@launch
            }
            if (BoardBrand.fromWire(userPreferences.boardBrand.first()) != BoardBrand.QUANTUM) {
                updateForVariant(variant) { it.copy(
                    ble = it.ble.copy(error = R.string.board_send_error_brand_mismatch),
                ) }
                return@launch
            }
            val layer = buildQuantumLayer(
                climbUuid = request.climbUuid,
                climbName = request.climbName,
                angle = request.angle,
                holds = request.holds,
                slot = slot,
                existing = slotBefore,
                requestedColor = color,
            ) ?: return@launch
            if (!boardLayerManager.assignPreviewIfCurrent(layer, expectedCurrent)) {
                updateForVariant(variant) { current -> current.copy(
                    ble = current.ble.copy(error = R.string.board_layer_error_state_unavailable),
                ) }
                return@launch
            }
            sendQuantumLayers(listOf(layer.planKey()), variant)
        }
        if (onPage) sendJob = job else offPageJob = job
        return job
    }

    private fun launchQuantumLayerSend(slots: List<Int>) {
        if (!localQuantumLayerManagementAllowed(sessionQueueManager.state.value) ||
            state.value.ble.isSending
        ) return
        if (bleConnection.connectionState.value != ConnectionState.CONNECTED) return
        val connectedBrand = bleConnection.connectedBoardBrand.value
        if (connectedBrand != null && connectedBrand != BoardBrand.QUANTUM) {
            state.update { it.copy(
                ble = it.ble.copy(error = R.string.board_send_error_connected_board_mismatch),
            ) }
            return
        }
        val requestedPlans = slots.map { slot ->
            boardLayerManager.state.value.layers.firstOrNull { it.slot == slot }?.planKey()
                ?: return
        }
        cancelSendsForCommand()
        val variant = beginSendFence()
        sendJob = scope.launch { sendQuantumLayers(requestedPlans, variant) }
    }

    private suspend fun sendQuantumLayers(
        requestedPlans: List<BoardLayerPlanKey>,
        variant: SendFence,
    ) {
        val slots = requestedPlans.map(BoardLayerPlanKey::slot)
        try {
        val expectedBoard = boardLayerManager.state.value.board
        if (expectedBoard == null || !layersBelongToConnectedBoard()) {
            updateForVariant(variant) { it.copy(
                ble = it.ble.copy(
                    isSending = false,
                    error = R.string.board_layer_error_other_board,
                ),
            ) }
            return
        }
        if (BoardBrand.fromWire(userPreferences.boardBrand.first()) != BoardBrand.QUANTUM) {
            updateForVariant(variant) { it.copy(
                ble = it.ble.copy(error = R.string.board_send_error_brand_mismatch),
            ) }
            return
        }
        // Revalidate immediately before allocating controller capacity. A
        // second eWalls client can change the four-player snapshot while this
        // detail page is open; the snapshot from connection time is not a safe
        // send precondition. Unknown foreign routes remain occupied and block
        // projection because their holds cannot be proven non-overlapping.
        if (!refreshAndHydrateQuantumState()) {
            updateForVariant(variant) { it.copy(
                ble = it.ble.copy(
                    isSending = false,
                    error = R.string.board_layer_error_state_unavailable,
                ),
            ) }
            return
        }
        quantumLayerPreflight(slots)?.let { error ->
            requestedPlans.forEach(boardLayerManager::failProjection)
            updateForVariant(variant) { it.copy(
                ble = it.ble.copy(isSending = false, error = error),
            ) }
            return
        }
        // Only a climb that will be sent takes the picture down: the preflight
        // above never counts this phone's PaintBox layers. A climb that cannot
        // map to LEDs leaves it on and fails in sendQuantumLayer as before.
        if (quantumLayersMappable(requestedPlans, expectedBoard) && !replacePaintBoxPicture(expectedBoard)) {
            updateForVariant(variant) { it.copy(
                ble = it.ble.copy(
                    isSending = false,
                    error = R.string.board_layer_error_state_unavailable,
                ),
            ) }
            return
        }
        updateForVariant(variant) {
            it.copy(
                ble = it.ble.copy(isSending = true, success = false, error = null, warning = null),
                nearby = it.nearby.copy(debugInfo = "sending Quantum layers ${slots.map { slot -> slot + 1 }}"),
            )
        }
        var success = true
        for ((index, expectedPlan) in requestedPlans.withIndex()) {
            val slot = expectedPlan.slot
            // Sequential projection cannot be made transactional by the
            // controller protocol. Close the coexistence race as far as it
            // permits: immediately before every mutation, obtain fresh
            // authoritative truth and validate every remaining plan against
            // it. A foreign write between slots therefore stops us before the
            // next command rather than being overwritten or guessed around.
            if (!refreshAndHydrateQuantumState()) {
                updateForVariant(variant) { it.copy(
                    ble = it.ble.copy(error = R.string.board_layer_error_state_unavailable),
                ) }
                success = false
                break
            }
            val remainingPlans = requestedPlans.drop(index)
            val remainingSlots = remainingPlans.map(BoardLayerPlanKey::slot)
            val currentError = quantumLayerPreflight(remainingSlots)
            if (currentError != null) {
                remainingPlans.forEach(boardLayerManager::failProjection)
                updateForVariant(variant) { it.copy(ble = it.ble.copy(error = currentError)) }
                success = false
                break
            }
            val layer = boardLayerManager.state.value.layers.firstOrNull {
                it.planKey() == expectedPlan
            }
            // Start/finish hold types only for one lamp: in a send-all the
            // next layer would at once have to repaint them away again.
            val holdTypes = requestedPlans.size == 1
            if (layer == null || !sendQuantumLayer(layer, expectedPlan, variant, expectedBoard, holdTypes)) {
                success = false
                break
            }
        }
        val failure = runCatching {
            bleConnection.quantumControllerState.value.lastFailure
        }.getOrNull()
        updateForVariant(variant) {
            it.copy(
                ble = it.ble.copy(
                    isSending = false,
                    success = success,
                    error = when {
                        success -> null
                        failure != null -> quantumFailureResource(failure)
                        else -> it.ble.error ?: R.string.board_send_error_send_failed
                    },
                ),
                nearby = it.nearby.copy(debugInfo = "Quantum layers sent=$success"),
            )
        }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.e(TAG, "Quantum layer send failed", error)
            updateForVariant(variant) { current ->
                current.copy(
                    ble = current.ble.copy(
                        isSending = false,
                        success = false,
                        error = R.string.board_send_error_generic,
                    ),
                )
            }
        } finally {
            finishQuantumJob(variant, requestedPlans)
        }
    }

    /** No repository/parser/encoder exception may strand a rack row or spinner. */
    private fun finishQuantumJob(variant: SendFence, plans: List<BoardLayerPlanKey>) {
        plans.forEach { plan ->
            if (boardLayerManager.state.value.layers.firstOrNull { it.planKey() == plan }?.status ==
                BoardLayerStatus.SENDING
            ) boardLayerManager.failProjection(plan)
        }
        // Do not let an older cancelled job lower a newer send's spinner when
        // both sends happen to belong to the same climb/angle/hold variant.
        if (variant.id == sendSequence) {
            state.update { current -> current.copy(ble = current.ble.copy(isSending = false)) }
        }
    }

    private suspend fun sendQuantumLayer(
        layer: BoardClimbLayer,
        expectedPlan: BoardLayerPlanKey,
        variant: SendFence,
        expectedBoard: BoardLayerBoardIdentity,
        holdTypes: Boolean = false,
    ): Boolean {
        val expectedPlayers = bleConnection.quantumControllerState.value.players
        if (!boardLayerManager.state.value.matchesQuantumPlayers(expectedPlayers)) {
            boardLayerManager.failProjection(expectedPlan)
            updateForVariant(variant) { it.copy(
                ble = it.ble.copy(error = R.string.board_layer_error_state_unavailable),
            ) }
            return false
        }
        if (!boardLayerManager.hasControllerCapacityFor(layer.slot)) {
            boardLayerManager.failProjection(expectedPlan)
            updateForVariant(variant) { it.copy(ble = it.ble.copy(error = R.string.board_layer_error_board_full)) }
            return false
        }
        if (!hasConfirmableQuantumDiodeCount(layer.holds)) {
            boardLayerManager.failProjection(expectedPlan)
            updateForVariant(variant) { it.copy(
                ble = it.ble.copy(error = R.string.board_layer_error_multi_frame_unverified),
            ) }
            return false
        }
        val controllerState = boardLayerManager.state.value
        val assessment = BoardLayerConflictPolicy.assess(
            candidate = layer.holds,
            activeLayers = controllerState.layers,
            externalLayers = controllerState.externalLayers,
            replacingSlot = layer.slot,
        )
        if (assessment.unknownLayerCount > 0) {
            boardLayerManager.failProjection(expectedPlan)
            updateForVariant(variant) { it.copy(
                ble = it.ble.copy(error = R.string.board_layer_error_external_unknown),
            ) }
            return false
        }
        if (assessment.sharedHoldCount > 0) {
            boardLayerManager.failProjection(expectedPlan)
            updateForVariant(variant) { it.copy(ble = it.ble.copy(error = assessment.sharedHoldMessage())) }
            return false
        }
        val occupiedColors = controllerState.reservedLayerColors(layer.slot)
        if (layer.color in occupiedColors) {
            boardLayerManager.failProjection(expectedPlan)
            updateForVariant(variant) { it.copy(ble = it.ble.copy(error = R.string.board_layer_error_color_taken)) }
            return false
        }
        val productSizeId = expectedBoard.productSizeId.toInt()
        val placementToLed = withContext(ioDispatcher) {
            boardRepository.getPlacementLedMap(productSizeId, BoardBrand.QUANTUM.wireValue)
        }
        if (!boardLayerManager.isBoundTo(expectedBoard) ||
            !hasCompleteQuantumLedMapping(layer.holds, placementToLed)
        ) {
            boardLayerManager.failProjection(expectedPlan)
            updateForVariant(variant) { it.copy(ble = it.ble.copy(error = R.string.board_send_error_no_led_data)) }
            return false
        }
        if (!boardLayerManager.beginProjection(expectedPlan)) {
            updateForVariant(variant) { it.copy(
                ble = it.ble.copy(error = R.string.board_layer_error_state_unavailable),
            ) }
            return false
        }
        val written = bleConnection.sendClimb(
            holds = layer.holds,
            placementToLed = placementToLed,
            roleColors = emptyMap(),
            routeId = layer.routeUuid,
            quantumUserId = layer.userUuid,
            quantumColor = layer.color,
            expectedQuantumPlayers = expectedPlayers,
            expectedQuantumBoard = expectedBoard,
            expectedBrand = BoardBrand.QUANTUM,
            quantumHoldTypes = holdTypes && boardLayerManager.state.value.quantumHoldTypesAllowed(layer.slot),
        )
        if (written) {
            boardLayerManager.confirmProjection(
                expectedPlan,
                bleConnection.quantumUnlistedUntil(layer.routeUuid, layer.userUuid, layer.color),
                bleConnection.quantumLitUntil(),
            )
        } else {
            boardLayerManager.failProjection(expectedPlan)
        }
        val onScreen = state.value
        if (written &&
            onScreen.climb?.uuid == layer.climbUuid &&
            onScreen.angle == layer.angle
        ) {
            recordSentToHistory(onScreen)
        }
        return written
    }

    /** Validate a multi-layer plan before its first BLE mutation. Individual
     * sends are checked again at the write boundary, but that alone can leave
     * a send-all half applied when a later plan conflicts with controller
     * truth or another new plan. */
    @androidx.annotation.StringRes
    private fun quantumLayerPreflight(slots: List<Int>): Int? =
        QuantumLayerUiPolicy.planBlock(boardLayerManager.state.value, slots)
            ?.let(::quantumLayerSuggestionBlockResource)

    /** Whether every requested layer can light on [board] (diode count and LED map). */
    private suspend fun quantumLayersMappable(
        plans: List<BoardLayerPlanKey>,
        board: BoardLayerBoardIdentity,
    ): Boolean {
        val ledMap = withContext(ioDispatcher) {
            boardRepository.getPlacementLedMap(board.productSizeId.toInt(), BoardBrand.QUANTUM.wireValue)
        }
        return plans.all { plan ->
            val layer = boardLayerManager.state.value.layers.firstOrNull { it.planKey() == plan }
            layer != null && hasConfirmableQuantumDiodeCount(layer.holds) &&
                hasCompleteQuantumLedMapping(layer.holds, ledMap)
        }
    }

    /** A climb replaces this phone's PaintBox picture, as on every other board. */
    private suspend fun replacePaintBoxPicture(board: BoardLayerBoardIdentity): Boolean {
        val removed = bleConnection.removePaintBoxLayers(boardLayerManager, board) ?: return false
        return removed == 0 || refreshAndHydrateQuantumState()
    }

    /** Pull controller truth and resolve every reported vendor route against
     * the active model's local catalogue. No lookup result ever changes board
     * ownership: it only enriches the already-authoritative player snapshot. */
    private suspend fun refreshAndHydrateQuantumState(): Boolean {
        if (!bleConnection.refreshQuantumState()) return false
        return hydrateQuantumControllerState()
    }

    /** Enrich the latest notification/read snapshot for the layer UI. */
    suspend fun hydrateQuantumControllerState(): Boolean {
        val controller = bleConnection.quantumControllerState.value
        if (!controller.authoritative) return false
        val descriptor = bleConnection.connectedBoardDescriptor.value ?: return false
        if (descriptor.boardBrand != BoardBrand.QUANTUM) return false
        val physicalBoard = runCatching { PhysicalBoardIdentity.resolve(descriptor) }.getOrNull()
            ?: return false
        val verifiedModel = bleConnection.connectedQuantumModel.value ?: return false
        val productSizeId = verifiedModel.productSizeId
        val model = verifiedModel.wireValue
        val boardIdentity = BoardLayerBoardIdentity(physicalBoard.value, productSizeId)
        if (!boardLayerManager.isBoundTo(boardIdentity)) return false
        boardLayerManager.reconcile(controller.players, repaintedUntil = bleConnection::quantumRepaintedUntil)
        val resolved = withContext(ioDispatcher) {
            val ledMap = boardRepository.getPlacementLedMap(
                productSizeId.toInt(), BoardBrand.QUANTUM.wireValue,
            )
            controller.players.mapNotNull { player ->
                val climb = boardRepository.getQuantumClimbByExternalRoute(
                    routeUuid = player.routeId,
                    model = model,
                    allowDirectUuidFallback = boardLayerManager.ownsIdentity(player.userId),
                ) ?: run {
                    Log.d(TAG, "Quantum route absent: ${player.routeId} model=$model")
                    return@mapNotNull null
                }
                val holds = BoardClimbParser.parseSingleFrameStrict(climb.frames) ?: run {
                    Log.w(TAG, "Quantum route has invalid frames: ${player.routeId} app=${climb.uuid}")
                    return@mapNotNull null
                }
                if (!hasCompleteQuantumLedMapping(holds, ledMap)) {
                    val missing = holds.map(BoardHold::placementId).filterNot(ledMap::containsKey)
                    Log.w(
                        TAG,
                        "Quantum route has incomplete LED mapping: ${player.routeId} " +
                            "map=${ledMap.size} missing=$missing",
                    )
                    return@mapNotNull null
                }
                BoardLayerControllerRouteKey(player.routeId, player.userId) to
                    BoardLayerRouteDetails(
                        climbUuid = climb.uuid,
                        climbName = climb.name,
                        holds = holds,
                    )
            }.toMap()
        }
        val latestDescriptor = bleConnection.connectedBoardDescriptor.value
        val latestPhysical = latestDescriptor?.let {
            runCatching { PhysicalBoardIdentity.resolve(it) }.getOrNull()
        }
        // The manager enriches only a currently present exact route/user key.
        // A concurrently refreshed roster is therefore safe and must not make
        // a valid catalogue lookup disappear from the UI.
        if (latestPhysical != physicalBoard || bleConnection.connectedQuantumModel.value != verifiedModel ||
            !boardLayerManager.isBoundTo(boardIdentity)
        ) return false
        Log.d(
            TAG,
            "Quantum catalogue hydration: model=$model " +
                "players=${controller.players.size} resolved=${resolved.size}",
        )
        boardLayerManager.hydrateControllerRoutes(resolved)
        return true
    }

    /**
     * MoonBoard branch of [sendToBoard] (FEAT-027). Gates on a non-blank
     * `frames` string instead of an Aurora `holds` list, skips the LED-map
     * load entirely, and pushes the climb via [BoardBleConnection.sendMoonBoardClimb].
     * Drives the same [BoardSendState] connect/send UI state machine so the
     * detail screen's send-status row behaves identically across brands.
     */
    private fun sendMoonBoardToBoard(privatePlaylistOverride: Boolean = false) =
        sendFramesToBoard("moonboard", privatePlaylistOverride, refusal = { climb, frames ->
            // The box takes a frame of so many LEDs; a bigger climb is refused, with this reason.
            val variant = com.cruxcoach.domain.board.MoonBoardVariant.fromLayoutId(climb.layoutId)
                ?: com.cruxcoach.domain.board.MoonBoardVariant.MOONBOARD_2016
            if (com.cruxcoach.domain.board.MoonBoardFrameEncoder.fits(frames, variant, userPreferences.moonBoardLedMode.first())) null
            else R.string.board_send_error_moonboard_too_big
        }) { state, climb, frames ->
            // Resolve the MoonBoard variant from the CLIMB being sent,
            // not the active-board pref — the encoder's per-column-height
            // serpentine differs (18 for standard 11×18 boards, 12 for
            // Mini 2020), and a list / deep-link can surface a climb of a
            // different variant than the one currently configured. Using
            // the climb's own layout_id guarantees the wire frame matches
            // the holds we're rendering. A stale/corrupt layout id falls
            // back to MOONBOARD_2016 in the variant lookup below.
            val variant = com.cruxcoach.domain.board.MoonBoardVariant
                .fromLayoutId(climb.layoutId)
                ?: com.cruxcoach.domain.board.MoonBoardVariant.MOONBOARD_2016
            val ledMode = userPreferences.moonBoardLedMode.first()
            val leds = com.cruxcoach.domain.board.MoonBoardFrameEncoder.ledsByHold(frames, variant, ledMode)
            bleConnection.sendMoonBoardClimb(
                frames, variant, ledMode,
                shows = aloneOnWall(state, productSizeId = null, leds.values.flatten().toSet()),
            ).also {
                Log.i(TAG, "sendMoonBoardToBoard: variant=$variant")
            }
        }

    /**
     * Shiny Wall branch of [sendToBoard]: the climb's own layout names its
     * variant (never the active-board pref, which a list or deep link can
     * contradict), and the holds go out as one state vector for that variant.
     * An unknown layout fails the send instead of guessing a variant.
     */
    private fun sendShinyWallToBoard(privatePlaylistOverride: Boolean = false) =
        sendFramesToBoard("shinywall", privatePlaylistOverride) { state, climb, frames ->
            val variant = ShinyWallVariant.fromLayoutId(climb.layoutId) ?: return@sendFramesToBoard false
            val holds = BoardClimbParser.parseFrames(frames)
            bleConnection.sendShinyWallClimb(
                holds, variant,
                shows = aloneOnWall(state, productSizeId = null, holds.mapTo(mutableSetOf()) { it.placementId }),
            )
        }

    /**
     * Shared send flow for boards whose climbs go out as their `frames`
     * string (MoonBoard, Shiny Wall): gates on non-blank frames instead of an
     * Aurora `holds` list, skips the LED-map load, and drives the same
     * [BoardSendState] UI state machine as the Aurora path.
     */
    private fun sendFramesToBoard(
        kind: String,
        privatePlaylistOverride: Boolean,
        /** Why the board can't show this climb at all, before anything is written; null to send. */
        refusal: suspend (climb: ClimbWithStats, frames: String) -> Int? = { _, _ -> null },
        transmit: suspend (state: ClimbDetailState, climb: ClimbWithStats, frames: String) -> Boolean,
    ) {
        val s = state.value
        val climb = s.climb ?: return
        val frames = climb.frames
        if (frames.isBlank() || s.ble.connectionState != ConnectionState.CONNECTED) {
            state.update { it.copy(nearby = it.nearby.copy(
                debugInfo = "skip: frames=${frames.length} conn=${s.ble.connectionState}"
            )) }
            return
        }
        if (s.ble.isSending) {
            state.update { it.copy(nearby = it.nearby.copy(debugInfo = "skip: already sending")) }
            return
        }

        state.update { it.copy(
            ble = it.ble.copy(
                isSending = true,
                success = false,
                error = null,
                warning = null,
                mismatch = null,
            ),
            nearby = it.nearby.copy(debugInfo = "sending ($kind)...")
        ) }
        Log.i(TAG, "send $kind: start frames=${frames.length}")
        val sendVariant = beginSendFence(s)
        sendJob = scope.launch {
            try {
                // Board-match guard, part 1: the CONNECTED board must be of
                // the climb's brand. Switching the active board in Settings
                // never disconnects, so the pref check below alone would let an
                // ASCII frame go to a still-connected Aurora board.
                val identity = sendIdentity(s) ?: return@launch
                // Board-match guard, part 2: the climb can only go to a
                // connected board of the same variant. A cross-board list
                // / deep link can surface it while another board (or variant)
                // is configured; sending it would light wrong/garbled holds.
                // Refuse with a clear message.
                resolveBoardConfigurationMismatch(identity)?.let {
                    updateMismatch(sendVariant, it)
                    return@launch
                }
                refusal(climb, frames)?.let { reason ->
                    Log.i(TAG, "send $kind: refused before writing")
                    updateForVariant(sendVariant) { it.copy(ble = it.ble.copy(isSending = false, success = false, error = reason)) }
                    return@launch
                }
                val success = transmit(s, climb, frames)
                Log.i(TAG, "send $kind: writes done success=$success")
                updateForVariant(sendVariant) { it.copy(
                    ble = it.ble.copy(
                        isSending = false,
                        success = success,
                        error = if (!success) R.string.board_send_error_send_failed else null,
                    ),
                    nearby = it.nearby.copy(debugInfo = "sent ok=$success")
                ) }
                if (success) {
                    recordSentToHistory(s)
                    if (privatePlaylistOverride) {
                        sessionQueueManager.markExternalBoardWrite(climb.uuid, s.angle)
                    }
                    val result = climbAdvertiser.advertiseClimb(
                        climbUuid = climb.uuid,
                        angle = s.angle,
                        sharingEnabled = isSharingEnabled(),
                        projectionSurvivesDisconnect =
                            BoardProjectionPolicy.projectionSurvivesDisconnect(climb.brand),
                        board = ProjectedBoard(climb.brand, climb.layoutId),
                    )
                    updateForVariant(sendVariant) { it.copy(
                        nearby = it.nearby.copy(debugInfo = "adv: $result")
                    ) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "send $kind failed", e)
                updateForVariant(sendVariant) { it.copy(
                    ble = it.ble.copy(isSending = false, error = R.string.board_send_error_generic),
                    nearby = it.nearby.copy(debugInfo = "exception: ${e.message?.take(50)}")
                ) }
            }
        }
    }

    /** The climbs that are lit at once going to the wall; a page change does not stop it. */
    private var wallJob: Job? = null

    /**
     * Puts [target] on the wall as one picture, on a board without layers of its own: a
     * climb joins the lit ones ([added], the climb on the page), one goes off, one gets
     * another colour. Empty clears the wall. [onWall] is the wall this was decided on;
     * if another writer was faster nothing is sent.
     */
    fun showOnWall(target: List<WallClimb>, onWall: List<WallClimb>, added: WallClimb? = null) {
        if (isBoardOwnedBySession() || !isConnected() || state.value.ble.isSending || wallJob?.isActive == true) return
        if (onWall.isEmpty() || bleConnection.wallClimbs.value != onWall) return
        val s = state.value
        state.update { it.copy(
            ble = it.ble.copy(isSending = true, success = false, error = null, warning = null, mismatch = null),
        ) }
        val fence = beginSendFence(s)
        wallJob = scope.launch {
            try {
                if (added != null) {
                    val identity = sendIdentity(s) ?: return@launch
                    resolveBoardConfigurationMismatch(identity)?.let {
                        updateMismatch(fence, it)
                        return@launch
                    }
                }
                // Half a picture is a wall nobody knows: once begun, leaving the page does not stop it.
                withContext(NonCancellable) {
                    val done = writeWall(target, onWall, added)
                    Log.i(TAG, "showOnWall: ${onWall.size} -> ${target.size} climbs done=$done")
                    if (done) afterWallWrite(target, added, s)
                    updateForVariant(fence) { it.copy(
                        ble = it.ble.copy(
                            isSending = false,
                            success = done && added != null,
                            error = if (done) null else R.string.board_send_error_send_failed,
                        ),
                    ) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "showOnWall failed", e)
                updateForVariant(fence) { it.copy(
                    ble = it.ble.copy(isSending = false, error = R.string.board_send_error_generic),
                ) }
            } finally {
                if (fence.id == sendSequence) state.update { it.copy(ble = it.ble.copy(isSending = false)) }
            }
        }
    }

    private suspend fun writeWall(target: List<WallClimb>, onWall: List<WallClimb>, added: WallClimb?): Boolean {
        val brand = onWall.first().brand
        if (target.isEmpty()) return bleConnection.clearBoardWrite(expectedBrand = brand, onWall = onWall).done
        val first = target.first()
        return when {
            brand == BoardBrand.MOONBOARD -> bleConnection.sendMoonBoardClimb(
                target.joinToString("") { it.frames },
                WallClimbBoard.moonBoardVariant(first.layoutId),
                userPreferences.moonBoardLedMode.first(),
                shows = target, onWall = onWall,
            )
            brand == BoardBrand.SHINYWALL -> {
                val variant = ShinyWallVariant.fromLayoutId(first.layoutId) ?: return false
                val holds = if (target.size == 1) first.holds else target.flatMap {
                    WallClimbPolicy.shinyWallHolds(it.holds, it.color) ?: return false
                }
                bleConnection.sendShinyWallClimb(holds, variant, shows = target, onWall = onWall)
            }
            else -> {
                val sizeId = first.productSizeId?.toInt() ?: return false
                val apiLevel = bleConnection.connectedBoard?.apiLevel ?: return false
                val leds = withContext(ioDispatcher) { boardRepository.getPlacementLedMap(sizeId, brand.wireValue) }
                if (leds.isEmpty()) return false
                bleConnection.sendClimb(
                    target.flatMap { it.holds },
                    leds,
                    roleColors(brand),
                    climbUuid = (added ?: target.last()).uuid,
                    expectedBrand = brand,
                    shows = target,
                    onWall = onWall,
                    // Alone again it has its role colours, like every climb that is lit alone.
                    holdColors = if (target.size > 1) WallClimbBoard.holdColors(target, apiLevel) else null,
                )
            }
        }
    }

    /** History, nearby climbs and the lamp's next target follow what the wall shows now. */
    private suspend fun afterWallWrite(target: List<WallClimb>, added: WallClimb?, page: ClimbDetailState) {
        if (added != null) {
            // The plus has done its work; the next lamp replaces the climb this climber just lit.
            bleConnection.chooseOnWall(WallChoice(replaces = added.uuid))
            recordSentToHistory(page)
        }
        // One climb is named nearby: the one just lit, or what is left after it went off.
        val named = added ?: target.firstOrNull { it.uuid == climbAdvertiser.getActiveClimb()?.first } ?: target.lastOrNull()
        when {
            named != null -> climbAdvertiser.advertiseClimb(
                climbUuid = named.uuid,
                angle = named.angle,
                sharingEnabled = isSharingEnabled(),
                projectionSurvivesDisconnect = BoardProjectionPolicy.projectionSurvivesDisconnect(named.brand),
                board = ProjectedBoard(named.brand, named.layoutId),
            )
            isSharingEnabled() -> climbAdvertiser.clearClimb()
            else -> climbAdvertiser.clearActiveClimb()
        }
        if (named == null) onWallDark()
    }

    /** The lit climbs were given another angle, without a send: the phones around read the new one too. */
    suspend fun announceAngle(lit: List<WallClimb>, angle: Int) {
        if (isBoardOwnedBySession()) return
        val (uuid, announced) = climbAdvertiser.getActiveClimb() ?: return
        val climb = lit.firstOrNull { it.uuid == uuid } ?: return
        if (announced == angle) return
        climbAdvertiser.advertiseClimb(
            climbUuid = uuid,
            angle = angle,
            sharingEnabled = isSharingEnabled(),
            projectionSurvivesDisconnect = BoardProjectionPolicy.projectionSurvivesDisconnect(climb.brand),
            board = ProjectedBoard(climb.brand, climb.layoutId),
        )
    }

    /** Whether the BLE board is currently connected. */
    fun isConnected(): Boolean =
        bleConnection.connectionState.value == ConnectionState.CONNECTED

    /**
     * Whether a send from this screen would actually reach the wall.
     *
     * [sendToBoard] drops a request while a session queue owns the board, and
     * a caller that only checked [isConnected] got a silent no-op: route
     * playback ran its whole animation, frame counter and all, while every
     * frame was discarded. Surfaces that offer a send ask this, not the
     * connection alone.
     *
     * A BoardCell group is the same answer for a worse reason. A per-frame
     * send does not "not arrive" there — it arrives as a whole-climb
     * [BoardProjection], because the mesh wire model has no frame index. The
     * controller then re-resolves the climb and lights frame 1 again for every
     * frame this device animates through: the counter runs, the wall does not
     * move, and the group's own list is overwritten at animation rate. Until
     * that protocol carries a frame, playback stays on this screen.
     */
    fun canSendToBoard(): Boolean =
        isConnected() && (
            !isBoardOwnedBySession() ||
                (state.value.climb?.brand == BoardBrand.QUANTUM &&
                    localQuantumLayerManagementAllowed(sessionQueueManager.state.value))
            )

    fun removeBoardLayer(slot: Int) {
        if (!localQuantumLayerManagementAllowed(sessionQueueManager.state.value)) return
        val layer = boardLayerManager.state.value.layers.firstOrNull { it.slot == slot } ?: return
        val expectedPlan = layer.planKey()
        if (layer.confirmedRouteUuid == null) {
            // Purely local: dropping an unsent preview is not a board command.
            boardLayerManager.removePreview(slot)
            return
        }
        if (bleConnection.connectedBoardBrand.value != BoardBrand.QUANTUM) return
        cancelSendsForCommand()
        val variant = beginSendFence()
        state.update { it.copy(ble = it.ble.copy(isSending = true, success = false, error = null)) }
        sendJob = scope.launch {
            try {
            val expectedBoard = boardLayerManager.state.value.board
            if (expectedBoard == null || !layersBelongToConnectedBoard() ||
                !refreshAndHydrateQuantumState() || !boardLayerManager.isBoundTo(expectedBoard)
            ) {
                updateForVariant(variant) { current -> current.copy(
                    ble = current.ble.copy(
                        isSending = false,
                        error = R.string.board_layer_error_state_unavailable,
                    ),
                ) }
                return@launch
            }
            val currentSlotLayer = boardLayerManager.state.value.layers.firstOrNull { it.slot == slot }
            if (currentSlotLayer != null && currentSlotLayer.planKey() != expectedPlan) {
                updateForVariant(variant) { current -> current.copy(
                    ble = current.ble.copy(
                        isSending = false,
                        error = R.string.board_layer_error_state_unavailable,
                    ),
                ) }
                return@launch
            }
            val refreshed = currentSlotLayer
            if (refreshed?.confirmedRouteUuid == null) {
                boardLayerManager.removeOwned(expectedPlan)
                updateForVariant(variant) { current -> current.copy(
                    ble = current.ble.copy(isSending = false, success = true, error = null),
                ) }
                return@launch
            }
            // The identity is ours alone, so TURN_OFF_USER turns off what it
            // lights now, whichever route the controller names for it.
            if (refreshed.userUuid != layer.userUuid) {
                updateForVariant(variant) { current -> current.copy(
                    ble = current.ble.copy(
                        isSending = false,
                        error = R.string.board_layer_error_state_unavailable,
                    ),
                ) }
                return@launch
            }
            val success = runCatching {
                bleConnection.removeQuantumLayer(
                    refreshed.userUuid,
                    expectedQuantumBoard = expectedBoard,
                )
            }.getOrDefault(false)
            if (success) boardLayerManager.removeOwned(expectedPlan)
            else boardLayerManager.failProjection(expectedPlan)
            val failure = runCatching {
                bleConnection.quantumControllerState.value.lastFailure
            }.getOrNull()
            updateForVariant(variant) { current -> current.copy(
                ble = current.ble.copy(
                    isSending = false,
                    // A removed route is off the wall: there is nothing "sent" to report.
                    success = false,
                    error = if (success) null else quantumFailureResource(failure),
                ),
            ) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.e(TAG, "Quantum layer removal failed", error)
                boardLayerManager.failProjection(expectedPlan)
                updateForVariant(variant) { current ->
                    current.copy(
                        ble = current.ble.copy(
                            isSending = false,
                            success = false,
                            error = R.string.board_send_error_generic,
                        ),
                    )
                }
            } finally {
                finishQuantumJob(variant, listOf(expectedPlan))
            }
        }
    }

    /** Turn off every climb of this phone on the wall. Other climbers' routes stay. */
    fun turnOffOwnLayers() = launchWallJob {
        bleConnection.turnOffOwnQuantumClimbs(boardLayerManager)
        boardLayerManager.state.value.layers.none {
            it.ownedByThisInstallation && it.confirmedRouteUuid != null
        }
    }

    /**
     * Turn the whole wall off, other climbers' routes included: the one action
     * that may. It is for a route somebody left behind, which otherwise blocks
     * its holds until the controller's play time is over; the screen asks first.
     */
    fun clearWall() = launchWallJob { board ->
        bleConnection.clearQuantumBoardExplicitly(board).also { cleared ->
            if (cleared) boardLayerManager.wallCleared()
        }
    }

    private fun launchWallJob(action: suspend (BoardLayerBoardIdentity) -> Boolean) {
        if (!localQuantumLayerManagementAllowed(sessionQueueManager.state.value)) return
        if (bleConnection.connectedBoardBrand.value != BoardBrand.QUANTUM) return
        cancelSendsForCommand()
        val variant = beginSendFence()
        state.update { it.copy(ble = it.ble.copy(isSending = true, success = false, error = null)) }
        sendJob = scope.launch {
            try {
                val board = boardLayerManager.state.value.board
                val done = board != null && layersBelongToConnectedBoard() && action(board)
                // Whatever came of it, the rack follows what the controller lists now.
                refreshAndHydrateQuantumState()
                val failure = runCatching {
                    bleConnection.quantumControllerState.value.lastFailure
                }.getOrNull()
                updateForVariant(variant) { current -> current.copy(
                    ble = current.ble.copy(
                        isSending = false,
                        success = false,
                        error = when {
                            done -> null
                            failure != null -> quantumFailureResource(failure)
                            else -> R.string.board_layer_error_state_unavailable
                        },
                    ),
                ) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.e(TAG, "Quantum wall action failed", error)
                updateForVariant(variant) { current -> current.copy(
                    ble = current.ble.copy(
                        isSending = false,
                        success = false,
                        error = R.string.board_send_error_generic,
                    ),
                ) }
            } finally {
                if (variant.id == sendSequence) {
                    state.update { current -> current.copy(ble = current.ble.copy(isSending = false)) }
                }
            }
        }
    }

    /** Cancel only the local replacement plan; the confirmed route remains lit. */
    fun cancelBoardLayerReplacement(slot: Int) {
        if (!localQuantumLayerManagementAllowed(sessionQueueManager.state.value) ||
            state.value.ble.isSending
        ) return
        boardLayerManager.cancelReplacement(slot)
    }

    private fun isBoardOwnedBySession(): Boolean =
        sessionQueueManager.state.value.isActive ||
            sessionQueueManager.state.value.isConnecting

    @androidx.annotation.StringRes
    private fun quantumFailureResource(failure: QuantumCommandFailure?): Int = when (failure) {
        QuantumCommandFailure.ROUTE_IN_USE -> R.string.board_layer_error_route_in_use
        QuantumCommandFailure.SPOT_UNAVAILABLE -> R.string.board_layer_error_shared_hold
        QuantumCommandFailure.COLOR_TAKEN -> R.string.board_layer_error_color_taken
        QuantumCommandFailure.USER_ID_IN_USE -> R.string.board_layer_error_user_in_use
        QuantumCommandFailure.BOARD_FULL -> R.string.board_layer_error_board_full
        QuantumCommandFailure.ROUTESETTER_MODE -> R.string.board_layer_error_routesetter
        QuantumCommandFailure.DIODE_MISSING -> R.string.board_layer_error_diode_missing
        QuantumCommandFailure.ACK_TIMEOUT -> R.string.board_layer_error_timeout
        QuantumCommandFailure.REFUSED, null -> R.string.board_send_error_send_failed
    }

    private companion object {
        const val TAG = "BoardSendController"
    }
}

/** The climb of this page as it goes on the wall, in the colour a single climb has ready for
 *  when another joins it. Null before the climb is loaded. */
internal fun ClimbDetailState.toWallClimb(productSizeId: Long?, leds: Set<Int>): WallClimb? {
    return (climb ?: return null).toWallClimb(angle, holds, productSizeId, leds)
}

internal fun ClimbWithStats.toWallClimb(angle: Int, holds: List<BoardHold>, productSizeId: Long?, leds: Set<Int>): WallClimb? =
    WallClimb(
        uuid = uuid,
        name = name,
        angle = angle,
        difficultyAverage = difficultyAverage,
        brand = brand,
        layoutId = layoutId ?: return null,
        productSizeId = productSizeId,
        holds = if (brand == BoardBrand.MOONBOARD) emptyList() else holds,
        frames = frames,
        color = WallClimbPolicy.palette(brand).firstOrNull() ?: return null,
        leds = leds,
    )
