package com.cruxcoach.android.ui.board

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cruxcoach.android.R
import com.cruxcoach.android.ble.BoardClimbLayer
import com.cruxcoach.android.ble.BoardLayerManager
import com.cruxcoach.android.ble.BoardLayerState
import com.cruxcoach.android.ble.BoardLayerStatus
import com.cruxcoach.android.ble.BoardLayerConflictPolicy
import com.cruxcoach.android.ble.ExternalBoardLayer
import com.cruxcoach.android.ble.QuantumControllerSyncStatus
import com.cruxcoach.android.ble.reservedLayerColors
import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.domain.board.BoardHold
import com.cruxcoach.android.ui.theme.ErrorRed
import com.cruxcoach.android.ui.theme.OrangeAccent
import com.cruxcoach.android.ui.theme.SuccessGreen

/** What one of CruxCoach's stable Quantum controller identities means in the UI. */
internal enum class QuantumLayerVisualState {
    FREE,
    PLANNED,
    SENDING,
    ON_BOARD,
    /** Accepted by the controller but not in its route list. */
    SENT,
    REPLACING,
    FAILED,
    UNKNOWN,
    FOREIGN,
}

internal data class QuantumLayerSlotUi(
    val slot: Int,
    val visualState: QuantumLayerVisualState,
    /** Colour chosen for the local plan. */
    val plannedColor: Int?,
    /** Colour still reported by the controller, if any. */
    val confirmedColor: Int?,
    val climbName: String?,
    val confirmedClimbName: String?,
    val currentClimb: Boolean,
    val layer: BoardClimbLayer?,
    val externalLayer: ExternalBoardLayer? = null,
)

/** One route that is lit on the wall, as the climb page names it. */
internal data class QuantumWallRoute(
    /** The climb's name; null when the controller's route is not in the catalogue. */
    val name: String?,
    @androidx.annotation.ColorInt val color: Int,
    /** Lit by this phone (it can turn it off); otherwise another climber's. */
    val own: Boolean,
    /** It is the climb the page shows. */
    val current: Boolean,
    /** This phone's layer, for the off switch; null for another climber's route. */
    val slot: Int? = null,
)

internal enum class QuantumLayerSuggestionBlock {
    NO_HOLDS,
    MULTI_FRAME_UNVERIFIED,
    UNKNOWN_LAYER,
    HOLD_CONFLICT,
    /** Shares a hold with a route another app lit: not removable from here. */
    HOLD_CONFLICT_OTHER_APP,
    BOARD_FULL,
    NO_COLOR,
    NO_SLOT,
}

internal data class QuantumLayerUiSummary(
    val slots: List<QuantumLayerSlotUi>,
    val activeCount: Int,
    val foreignCount: Int,
    val foreignUnknownCount: Int,
    val suggestedSlot: Int?,
    val suggestedColor: Int?,
    val suggestionUsesExistingSlot: Boolean,
    /** The suggestion replaces this phone's own climb on that layer, because the
     *  current climb shares holds with it and with nothing else. */
    val suggestionReplacesOwnLayer: Boolean = false,
    val suggestionBlock: QuantumLayerSuggestionBlock?,
    /** Conservative preflight for every currently staged local layer. */
    val sendAllBlock: QuantumLayerSuggestionBlock?,
    /** Only needed for non-palette colours or a legacy local colour/slot collision. */
    val unplacedExternalLayers: List<ExternalBoardLayer>,
)

/**
 * Presentation-only Quantum rack policy.
 *
 * It keeps controller truth separate from a local plan and derives a stable,
 * non-destructive suggestion: an existing slot for this climb first, then this
 * phone's own on-board climb when the current one shares holds with it and with
 * nothing else, then this phone's one climb on the board when it has no other
 * layer (lighting the next climb replaces the previous one, like eWalls' Play
 * and every single-projection board), otherwise the first genuinely free local
 * identity when capacity, colour and known local hold overlap permit it. A second
 * route of this phone is therefore a deliberate choice of a layer in the rack.
 * Foreign users consume capacity and colour and occupy
 * the matching visual palette slot, but remain read-only because only their
 * originating app owns the controller user UUID.
 */
internal object QuantumLayerUiPolicy {
    fun summarize(
        state: BoardLayerState,
        currentClimbUuid: String?,
        currentPlacements: Set<Int> = emptySet(),
        maxLayers: Int = BoardLayerManager.MAX_LAYER_IDENTITIES,
        /** The climber asked for this climb next to the lit one: a free place, never a replacement. */
        additional: Boolean = false,
    ): QuantumLayerUiSummary {
        val bySlot = state.layers.associateBy { it.slot }
        val externalBySlot = mutableMapOf<Int, ExternalBoardLayer>()
        val unplacedExternal = mutableListOf<ExternalBoardLayer>()
        state.externalLayers.forEach { external ->
            val colorSlot = BoardLayerManager.LAYER_COLORS.indexOf(external.color)
                .takeIf { it >= 0 && it !in bySlot && it !in externalBySlot }
            val displaySlot = colorSlot ?: (0 until maxLayers).firstOrNull {
                it !in bySlot && it !in externalBySlot
            }
            if (displaySlot == null) unplacedExternal += external
            else externalBySlot[displaySlot] = external
        }
        val slots = (0 until maxLayers).map { slot ->
            val layer = bySlot[slot]
            val external = externalBySlot[slot]
            QuantumLayerSlotUi(
                slot = slot,
                visualState = if (layer == null && external != null) {
                    QuantumLayerVisualState.FOREIGN
                } else {
                    visualState(layer)
                },
                plannedColor = layer?.color ?: external?.color,
                confirmedColor = layer?.confirmedColor ?: external?.color,
                climbName = layer?.climbName ?: external?.climbName ?: external?.routeUuid?.take(8),
                confirmedClimbName = layer?.confirmedClimbName,
                currentClimb = currentClimbUuid != null && layer?.climbUuid == currentClimbUuid,
                layer = layer,
                externalLayer = external,
            )
        }
        val existing = slots.firstOrNull { it.currentClimb }?.slot
        val ownReplacement = if (existing == null && !additional) {
            ownReplacementSlot(state, currentPlacements) ?: soleOwnLiveSlot(state)
        } else null
        val freeSlot = slots.firstOrNull { it.layer == null && it.externalLayer == null }?.slot
        val candidateSlot = existing ?: ownReplacement ?: freeSlot
        val hasCapacity = candidateSlot != null &&
            (bySlot[candidateSlot]?.confirmedRouteUuid != null || state.occupiedCount < maxLayers)
        val freeColor = candidateSlot?.let { slot ->
            val existingColor = bySlot[slot]?.color
            existingColor?.takeIf { it !in state.reservedLayerColors(slot) }
                ?: BoardLayerManager.LAYER_COLORS.firstOrNull {
                    it !in state.reservedLayerColors(slot)
                }
        }
        val assessment = candidateSlot?.let { slot ->
            BoardLayerConflictPolicy.assessPlacements(
                candidate = currentPlacements,
                activeLayers = state.layers,
                externalLayers = state.externalLayers,
                replacingSlot = slot,
            )
        }
        val knownSharedHoldCount = candidateSlot?.let { slot ->
            knownSharedHoldCount(
                state = state,
                candidate = currentPlacements,
                replacingSlot = slot,
            )
        } ?: 0
        val block = when {
            currentPlacements.isEmpty() -> QuantumLayerSuggestionBlock.NO_HOLDS
            currentPlacements.size > com.cruxcoach.domain.board.QuantumBoardPacketEncoder.ACTIVATE_CHUNK_LIMIT ->
                QuantumLayerSuggestionBlock.MULTI_FRAME_UNVERIFIED
            candidateSlot == null && state.occupiedCount >= maxLayers ->
                QuantumLayerSuggestionBlock.BOARD_FULL
            candidateSlot == null -> QuantumLayerSuggestionBlock.NO_SLOT
            !hasCapacity -> QuantumLayerSuggestionBlock.BOARD_FULL
            assessment?.unknownLayerCount != 0 -> QuantumLayerSuggestionBlock.UNKNOWN_LAYER
            knownSharedHoldCount != 0 -> holdConflictBlock(assessment)
            freeColor == null -> QuantumLayerSuggestionBlock.NO_COLOR
            else -> null
        }
        return QuantumLayerUiSummary(
            slots = slots,
            activeCount = state.occupiedCount,
            foreignCount = state.externalLayers.size,
            foreignUnknownCount = state.externalLayers.count { it.holds == null },
            suggestedSlot = candidateSlot.takeIf { block == null },
            suggestedColor = freeColor.takeIf { block == null },
            suggestionUsesExistingSlot = existing != null && block == null,
            suggestionReplacesOwnLayer = ownReplacement != null && block == null,
            suggestionBlock = block,
            sendAllBlock = state.layers.takeIf { it.isNotEmpty() }?.let { layers ->
                planBlock(state, layers.map(BoardClimbLayer::slot), maxLayers)
            },
            unplacedExternalLayers = unplacedExternal,
        )
    }

    /**
     * Validate the complete local plan against the latest hydrated controller
     * snapshot without mutating it. The BLE path repeats this after an
     * authoritative refresh; the UI uses it so an obviously unsafe "Light all"
     * action is not presented as ready.
     */
    fun planBlock(
        state: BoardLayerState,
        slots: List<Int>,
        maxLayers: Int = BoardLayerManager.MAX_LAYER_IDENTITIES,
    ): QuantumLayerSuggestionBlock? {
        val targets = slots.distinct().map { slot ->
            state.layers.firstOrNull { it.slot == slot }
                ?: return QuantumLayerSuggestionBlock.NO_SLOT
        }
        val newIdentityCount = targets.count { it.confirmedRouteUuid == null }
        if (state.occupiedCount + newIdentityCount > maxLayers) {
            return QuantumLayerSuggestionBlock.BOARD_FULL
        }

        val plannedPlacements = mutableSetOf<Int>()
        for (target in targets) {
            if (target.holds.isEmpty()) return QuantumLayerSuggestionBlock.NO_HOLDS
            if (target.holds.size >
                com.cruxcoach.domain.board.QuantumBoardPacketEncoder.ACTIVATE_CHUNK_LIMIT
            ) return QuantumLayerSuggestionBlock.MULTI_FRAME_UNVERIFIED

            val placements = target.holds.mapTo(mutableSetOf(), BoardHold::placementId)
            if (placements.any { it in plannedPlacements }) {
                return QuantumLayerSuggestionBlock.HOLD_CONFLICT
            }
            plannedPlacements += placements

            val assessment = BoardLayerConflictPolicy.assess(
                candidate = target.holds,
                activeLayers = state.layers,
                externalLayers = state.externalLayers,
                replacingSlot = target.slot,
            )
            if (assessment.unknownLayerCount > 0) {
                return QuantumLayerSuggestionBlock.UNKNOWN_LAYER
            }
            if (assessment.sharedHoldCount > 0) {
                return holdConflictBlock(assessment)
            }
            if (target.color in state.reservedLayerColors(target.slot)) {
                return QuantumLayerSuggestionBlock.NO_COLOR
            }
        }
        return null
    }

    /**
     * Known diode conflicts for planning UI, including both sides of a staged
     * replacement. [BoardLayerConflictPolicy] intentionally models physical
     * controller occupancy, so an unsent preview is absent from that answer.
     * The rack has a second responsibility: it must not recommend or describe
     * two local plans as compatible when Send All will later reject them.
     */
    fun knownSharedHoldCount(
        state: BoardLayerState,
        candidate: Set<Int>,
        replacingSlot: Int?,
    ): Int {
        val occupied = buildSet {
            state.layers.filterNot { it.slot == replacingSlot }.forEach { layer ->
                layer.holds.mapTo(this, BoardHold::placementId)
                layer.confirmedHolds?.mapTo(this, BoardHold::placementId)
            }
            state.externalLayers.forEach { layer ->
                layer.holds?.mapTo(this, BoardHold::placementId)
            }
        }
        return candidate.count { it in occupied }
    }

    private fun holdConflictBlock(assessment: BoardLayerConflictPolicy.Assessment?) =
        if (assessment?.sharedWithOtherApp == true) {
            QuantumLayerSuggestionBlock.HOLD_CONFLICT_OTHER_APP
        } else {
            QuantumLayerSuggestionBlock.HOLD_CONFLICT
        }

    /**
     * True when the controller stopped showing [climbUuid] between two live
     * rosters: it was a confirmed layer in [before], and [after] neither
     * shows it nor has it on its way to the wall. A Quantum controller plays
     * a route for a set time (31 min unless the gym changed it) and then
     * turns it off by itself, so "sent to board" must not outlive that.
     * A stale roster proves nothing: across a disconnect the layers are kept
     * as last-known state.
     */
    internal fun controllerStoppedShowing(
        before: BoardLayerState,
        after: BoardLayerState,
        climbUuid: String,
    ): Boolean {
        if (after.brand != BoardBrand.QUANTUM) return false
        if (after.quantumSyncStatus != QuantumControllerSyncStatus.LIVE) return false
        fun BoardClimbLayer.shows() =
            confirmedRouteUuid != null && (confirmedClimbUuid ?: this.climbUuid) == climbUuid
        if (before.layers.none { it.shows() }) return false
        return after.layers.none { layer ->
            layer.shows() ||
                (layer.climbUuid == climbUuid && layer.status == BoardLayerStatus.SENDING)
        }
    }

    /**
     * The slot of this installation's one on-board climb that [candidate] shares
     * holds with, when nothing else (another local layer, a staged preview or
     * another app's route) overlaps. A staged plan is never replaced silently.
     */
    internal fun ownReplacementSlot(state: BoardLayerState, candidate: Set<Int>): Int? {
        if (candidate.isEmpty()) return null
        val overlapping = state.layers.filter { layer ->
            layer.holds.any { it.placementId in candidate } ||
                layer.confirmedHolds?.any { it.placementId in candidate } == true
        }
        val own = overlapping.singleOrNull() ?: return null
        if (!own.ownedByThisInstallation || own.status != BoardLayerStatus.CONFIRMED ||
            own.confirmedRouteUuid == null
        ) return null
        return own.slot.takeIf {
            knownSharedHoldCount(state, candidate, replacingSlot = it) == 0
        }
    }

    /**
     * The slot of this installation's one climb on the board, when that is the
     * only layer this phone has: one climber, one route. Lighting another
     * climb takes its place under the same identity and colour. A second
     * layer, or a plan staged in the rack, means the climber is arranging
     * several routes; nothing is replaced silently then.
     */
    internal fun soleOwnLiveSlot(state: BoardLayerState): Int? {
        val own = state.layers.singleOrNull() ?: return null
        if (!own.ownedByThisInstallation || own.confirmedRouteUuid == null) return null
        // CONFIRMED is the lit route itself, FAILED a climb that did not replace it.
        return own.slot.takeIf {
            own.status == BoardLayerStatus.CONFIRMED || own.status == BoardLayerStatus.FAILED
        }
    }

    /**
     * The layer the next page's climb takes when the climber swipes on from
     * [leavingClimbUuid]: the one that shows the climb being left, or the one
     * an earlier swipe was following ([armedSlot]) while its route is still
     * lit — a climb in between could not be lit, or the swipe went on before
     * it was. Null when nothing of this phone is there to follow: a swipe
     * never claims a place on the wall, it only moves a route the climber lit.
     *
     * Only while exactly one route of this phone is lit. With two, the climber
     * is arranging several routes: a swipe that took one of them along would
     * move the wrong one as often as the right one, and the page of the climb
     * to add could never be reached without the wall changing on the way.
     */
    internal fun followSlotAfterLeaving(
        state: BoardLayerState,
        leavingClimbUuid: String?,
        armedSlot: Int?,
    ): Int? {
        if (state.quantumSyncStatus != QuantumControllerSyncStatus.LIVE) return null
        fun BoardClimbLayer.lit() = ownedByThisInstallation && confirmedRouteUuid != null
        if (state.layers.count { it.lit() } != 1) return null
        state.layers.firstOrNull { it.lit() && leavingClimbUuid != null && it.confirmedClimbUuid == leavingClimbUuid }
            ?.let { return it.slot }
        return armedSlot?.takeIf { slot -> state.layers.any { it.slot == slot && it.lit() } }
    }

    /**
     * This phone's layer that shows [climbUuid] on the board right now, with
     * nothing else planned for it. The lamp of that climb's page turns it off.
     * Only a live roster counts: across a disconnect the layers are last-known
     * state, and "off" for a route that has gone by itself would be a lie.
     */
    internal fun litLayerFor(state: BoardLayerState, climbUuid: String?): BoardClimbLayer? {
        if (climbUuid == null || state.quantumSyncStatus != QuantumControllerSyncStatus.LIVE) return null
        return state.layers.firstOrNull { layer ->
            layer.climbUuid == climbUuid && layer.ownedByThisInstallation &&
                visualState(layer).let {
                    it == QuantumLayerVisualState.ON_BOARD || it == QuantumLayerVisualState.SENT
                }
        }
    }

    /**
     * Every route that is lit on the wall: this phone's first, then other
     * climbers'. A plan that was never sent is not on the wall and not here.
     */
    internal fun wallRoutes(state: BoardLayerState, currentClimbUuid: String?): List<QuantumWallRoute> =
        state.layers.filter { it.ownedByThisInstallation && it.confirmedRouteUuid != null }.map { layer ->
            QuantumWallRoute(
                name = layer.confirmedClimbName?.takeIf {
                    layer.confirmedClimbUuid != null || layer.controllerDetailsKnown
                },
                color = layer.confirmedColor ?: layer.color,
                own = true,
                current = currentClimbUuid != null && layer.confirmedClimbUuid == currentClimbUuid,
                slot = layer.slot,
            )
        } + state.externalLayers.map { layer ->
            QuantumWallRoute(
                name = layer.climbName,
                color = layer.color,
                own = false,
                current = false,
            )
        }

    /**
     * What a climb page names of the wall, in a corner of the board picture.
     *
     * Nothing while the wall is dark or shows only the climb on the page: its
     * lamp says that. Otherwise every lit route, so the rings in the picture
     * have names: the climb of an earlier page, a second route of this phone,
     * another climber's.
     */
    internal fun wallRoutesToName(state: BoardLayerState, currentClimbUuid: String?): List<QuantumWallRoute> =
        wallRoutes(state, currentClimbUuid).takeUnless { it.size == 1 && it.single().current }.orEmpty()

    private fun visualState(layer: BoardClimbLayer?): QuantumLayerVisualState = when {
        layer == null -> QuantumLayerVisualState.FREE
        layer.status == BoardLayerStatus.SENDING -> QuantumLayerVisualState.SENDING
        layer.status == BoardLayerStatus.FAILED -> QuantumLayerVisualState.FAILED
        layer.confirmedRouteUuid != null &&
            (!layer.confirmedRouteUuid.equals(layer.routeUuid, ignoreCase = true) ||
                layer.confirmedColor != layer.color) ->
            QuantumLayerVisualState.REPLACING
        layer.confirmedRouteUuid != null && !layer.controllerDetailsKnown ->
            QuantumLayerVisualState.UNKNOWN
        layer.confirmedRouteUuid != null && layer.unlistedUntilElapsedMs != null &&
            layer.status == BoardLayerStatus.CONFIRMED ->
            QuantumLayerVisualState.SENT
        layer.confirmedRouteUuid != null && layer.status == BoardLayerStatus.CONFIRMED ->
            QuantumLayerVisualState.ON_BOARD
        else -> QuantumLayerVisualState.PLANNED
    }
}

/** The refusal text for shared holds: only an own layer can be removed in the rack. */
@StringRes
internal fun BoardLayerConflictPolicy.Assessment.sharedHoldMessage(): Int =
    if (sharedWithOtherApp) R.string.board_layer_error_shared_hold_other_app
    else R.string.board_layer_error_shared_hold_local

@StringRes
internal fun quantumLayerSuggestionBlockResource(block: QuantumLayerSuggestionBlock): Int = when (block) {
    QuantumLayerSuggestionBlock.NO_HOLDS -> R.string.board_send_error_no_led_data
    QuantumLayerSuggestionBlock.MULTI_FRAME_UNVERIFIED ->
        R.string.board_layer_error_multi_frame_unverified
    QuantumLayerSuggestionBlock.UNKNOWN_LAYER -> R.string.board_layer_error_external_unknown
    QuantumLayerSuggestionBlock.HOLD_CONFLICT -> R.string.board_layer_error_shared_hold_local
    QuantumLayerSuggestionBlock.HOLD_CONFLICT_OTHER_APP -> R.string.board_layer_error_shared_hold_other_app
    QuantumLayerSuggestionBlock.BOARD_FULL -> R.string.board_layer_error_board_full
    QuantumLayerSuggestionBlock.NO_COLOR -> R.string.board_layer_error_color_taken
    QuantumLayerSuggestionBlock.NO_SLOT -> R.string.board_layer_error_all_assigned
}

@StringRes
internal fun quantumLayerStatusResource(state: QuantumLayerVisualState): Int = when (state) {
    QuantumLayerVisualState.FREE -> R.string.quantum_layer_status_free
    QuantumLayerVisualState.PLANNED -> R.string.quantum_layer_status_planned
    QuantumLayerVisualState.SENDING -> R.string.quantum_layer_status_sending
    QuantumLayerVisualState.ON_BOARD -> R.string.quantum_layer_status_on_board
    QuantumLayerVisualState.SENT -> R.string.quantum_layer_status_sent
    QuantumLayerVisualState.REPLACING -> R.string.quantum_layer_status_replacing
    QuantumLayerVisualState.FAILED -> R.string.quantum_layer_status_failed
    QuantumLayerVisualState.UNKNOWN -> R.string.quantum_layer_status_unknown
    QuantumLayerVisualState.FOREIGN -> R.string.quantum_layer_status_foreign
}

@StringRes
internal fun quantumLayerShortStatusResource(state: QuantumLayerVisualState): Int = when (state) {
    QuantumLayerVisualState.FREE -> R.string.quantum_layer_status_short_free
    QuantumLayerVisualState.PLANNED -> R.string.quantum_layer_status_short_planned
    QuantumLayerVisualState.SENDING -> R.string.quantum_layer_status_short_sending
    QuantumLayerVisualState.ON_BOARD -> R.string.quantum_layer_status_short_on_board
    QuantumLayerVisualState.SENT -> R.string.quantum_layer_status_short_sent
    QuantumLayerVisualState.REPLACING -> R.string.quantum_layer_status_short_replacing
    QuantumLayerVisualState.FAILED -> R.string.quantum_layer_status_short_failed
    QuantumLayerVisualState.UNKNOWN -> R.string.quantum_layer_status_short_unknown
    QuantumLayerVisualState.FOREIGN -> R.string.quantum_layer_status_short_foreign
}

/**
 * What else is lit on the wall, in one chip: a dot in the colour the route has
 * on the wall and in the picture, and its name; a person when it is another
 * climber's; "+2" when more routes are lit. This phone's routes come first.
 * A tap opens the wall sheet, which lists them all.
 */
@Composable
internal fun QuantumWallChips(
    routes: List<QuantumWallRoute>,
    onOpen: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    // The page's own climb is the lamp's to show: the chip names what else is lit.
    val named = routes.filterNot { it.current }.ifEmpty { routes }
    val first = named.firstOrNull() ?: return
    val unnamed = stringResource(R.string.quantum_wall_route_unnamed)
    val others = stringResource(R.string.cd_quantum_wall_other)
    val description = stringResource(R.string.quantum_wall_title_short) + ": " +
        routes.joinToString(", ") { (it.name ?: unnamed) + if (it.own) "" else " ($others)" }
    val more = named.size - 1
    val content: @Composable () -> Unit = {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Surface(Modifier.size(10.dp), CircleShape, color = Color(first.color)) {}
            Text(
                first.name ?: unnamed,
                modifier = Modifier.weight(1f, fill = false),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!first.own) {
                Icon(
                    Icons.Default.Person,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (more > 0) {
                Text(
                    "+$more",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
    val chip = modifier.clearAndSetSemantics { contentDescription = description }
    val shape = RoundedCornerShape(50)
    val color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f)
    val border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    if (onOpen != null) {
        Surface(onClick = onOpen, modifier = chip, shape = shape, color = color, border = border) { content() }
    } else {
        Surface(modifier = chip, shape = shape, color = color, border = border) { content() }
    }
}

/** Compact rack used above the wall, in the playlist player and in its banner. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun QuantumLayerStatusStrip(
    state: BoardLayerState,
    currentClimbUuid: String? = null,
    currentPlacements: Set<Int> = emptySet(),
    onOpen: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    showHeader: Boolean = true,
    testTag: String = "quantum_layer_status_strip",
) {
    val summary = QuantumLayerUiPolicy.summarize(state, currentClimbUuid, currentPlacements)
    val openLabel = stringResource(R.string.board_layers_open)
    val wallStatus = when (state.quantumSyncStatus) {
        QuantumControllerSyncStatus.LIVE -> stringResource(
            R.string.quantum_wall_occupancy,
            summary.activeCount,
            summary.slots.size,
        )
        QuantumControllerSyncStatus.STALE -> stringResource(
            R.string.quantum_wall_occupancy_stale,
            summary.activeCount,
            summary.slots.size,
        )
        QuantumControllerSyncStatus.UNSYNCED -> stringResource(R.string.quantum_wall_unsynced)
        QuantumControllerSyncStatus.SYNCING -> stringResource(R.string.quantum_wall_syncing)
    }
    val slotDescriptions = summary.slots.map { quantumLayerSlotDescription(it) }
    val rackDescription = buildList {
        add(openLabel)
        add(wallStatus)
        addAll(slotDescriptions)
        addAll(summary.unplacedExternalLayers.map { quantumForeignLayerDescription(it) })
    }.joinToString(". ")
    val content: @Composable () -> Unit = {
        Column(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (showHeader) {
                // Title left, wall state right; at a large font or on a narrow
                // screen each part takes its own line instead of breaking into letters.
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        stringResource(R.string.quantum_wall_title),
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (summary.foreignCount > 0) {
                            Text(
                                if (summary.foreignUnknownCount > 0) {
                                    stringResource(
                                        R.string.quantum_wall_foreign_unknown_short,
                                        summary.foreignCount,
                                        summary.foreignUnknownCount,
                                    )
                                } else {
                                    stringResource(
                                        R.string.quantum_wall_foreign_known_short,
                                        summary.foreignCount,
                                    )
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (state.quantumSyncStatus == QuantumControllerSyncStatus.SYNCING) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(12.dp),
                                    strokeWidth = 1.5.dp,
                                )
                                Spacer(Modifier.width(5.dp))
                            }
                            Text(
                                wallStatus,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            // Four chips side by side leave no room for their status at a large
            // font on a narrow screen: two per row then.
            val chipsPerRow = if (LocalDensity.current.fontScale >= 1.3f &&
                LocalConfiguration.current.screenWidthDp < 400
            ) 2 else summary.slots.size
            summary.slots.chunked(chipsPerRow).forEach { row ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    row.forEach { slot ->
                        QuantumLayerSlotChip(slot, Modifier.weight(1f))
                    }
                }
            }
            if (summary.unplacedExternalLayers.isNotEmpty()) {
                QuantumForeignStatusRow(summary.unplacedExternalLayers)
            }
        }
    }
    if (onOpen != null) {
        Surface(
            onClick = onOpen,
            modifier = modifier
                .fillMaxWidth()
                .testTag(testTag)
                // The rack is one tap target. Give that merged target the wall
                // and per-layer answer explicitly while retaining Surface's
                // click action and unmerged child descriptions.
                .semantics(mergeDescendants = true) { contentDescription = rackDescription },
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f),
        ) { content() }
    } else {
        Surface(
            modifier = modifier.fillMaxWidth().testTag(testTag),
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f),
        ) { content() }
    }
}

@Composable
private fun QuantumLayerSlotChip(slot: QuantumLayerSlotUi, modifier: Modifier) {
    val shortStatusLabel = stringResource(quantumLayerShortStatusResource(slot.visualState))
    val description = quantumLayerSlotDescription(slot)
    val displayColor = when (slot.visualState) {
        QuantumLayerVisualState.ON_BOARD, QuantumLayerVisualState.SENT,
        QuantumLayerVisualState.UNKNOWN, QuantumLayerVisualState.FOREIGN ->
            slot.confirmedColor ?: slot.plannedColor
        else -> slot.plannedColor ?: slot.confirmedColor
    }
    val showLiveColor = slot.confirmedColor != null &&
        slot.layer?.confirmedRouteUuid != null &&
        slot.visualState in setOf(QuantumLayerVisualState.REPLACING, QuantumLayerVisualState.FAILED)
    val borderColor = when (slot.visualState) {
        QuantumLayerVisualState.ON_BOARD, QuantumLayerVisualState.SENT -> SuccessGreen
        QuantumLayerVisualState.PLANNED, QuantumLayerVisualState.REPLACING,
        QuantumLayerVisualState.SENDING -> OrangeAccent
        QuantumLayerVisualState.FAILED -> ErrorRed
        QuantumLayerVisualState.UNKNOWN -> MaterialTheme.colorScheme.outline
        QuantumLayerVisualState.FOREIGN -> if (slot.externalLayer?.holds == null) {
            OrangeAccent
        } else {
            MaterialTheme.colorScheme.outline
        }
        QuantumLayerVisualState.FREE -> MaterialTheme.colorScheme.outlineVariant
    }
    // The grey border tones are too faint for the status text; it takes onSurfaceVariant instead.
    val statusTextColor = when (borderColor) {
        MaterialTheme.colorScheme.outline, MaterialTheme.colorScheme.outlineVariant ->
            MaterialTheme.colorScheme.onSurfaceVariant
        else -> borderColor
    }
    Surface(
        modifier = modifier
            .testTag("quantum_layer_status_${slot.slot + 1}")
            .clearAndSetSemantics { contentDescription = description },
        shape = RoundedCornerShape(7.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(if (slot.currentClimb) 2.dp else 1.dp, borderColor),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Box(
                Modifier.size(14.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (slot.visualState == QuantumLayerVisualState.SENDING) {
                    CircularProgressIndicator(strokeWidth = 1.5.dp, modifier = Modifier.size(11.dp))
                } else {
                    Surface(
                        modifier = Modifier
                            .size(if (showLiveColor) 10.dp else 9.dp)
                            .align(if (showLiveColor) Alignment.TopStart else Alignment.Center),
                        shape = CircleShape,
                        color = displayColor?.let(::Color)
                            ?: MaterialTheme.colorScheme.outlineVariant,
                    ) {}
                    if (showLiveColor) {
                        Surface(
                            modifier = Modifier.size(7.dp).align(Alignment.BottomEnd),
                            shape = CircleShape,
                            color = Color(requireNotNull(slot.confirmedColor)),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.surface),
                        ) {}
                    }
                }
            }
            Spacer(Modifier.width(4.dp))
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    stringResource(R.string.quantum_layer_short, slot.slot + 1),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = when (slot.visualState) {
                        QuantumLayerVisualState.FAILED -> ErrorRed
                        QuantumLayerVisualState.UNKNOWN -> MaterialTheme.colorScheme.onSurfaceVariant
                        QuantumLayerVisualState.FOREIGN -> MaterialTheme.colorScheme.onSurfaceVariant
                        QuantumLayerVisualState.FREE -> MaterialTheme.colorScheme.onSurfaceVariant
                        else -> MaterialTheme.colorScheme.onSurface
                    },
                )
                Text(
                    shortStatusLabel,
                    modifier = Modifier.testTag("quantum_layer_visible_state_${slot.slot + 1}"),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    color = statusTextColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun quantumLayerSlotDescription(slot: QuantumLayerSlotUi): String {
    slot.externalLayer?.let { external ->
        return stringResource(R.string.board_layer_number, slot.slot + 1) + ": " +
            quantumForeignLayerDescription(external)
    }
    val statusLabel = stringResource(quantumLayerStatusResource(slot.visualState))
    val plannedColorLabel = slot.plannedColor?.let { stringResource(boardLayerColorName(it)) }
    val liveColorLabel = slot.confirmedColor?.let { stringResource(boardLayerColorName(it)) }
    return buildString {
        append(stringResource(R.string.board_layer_number, slot.slot + 1))
        append(": ")
        append(statusLabel)
        if (slot.visualState in setOf(QuantumLayerVisualState.REPLACING, QuantumLayerVisualState.FAILED)) {
            plannedColorLabel?.let {
                append(", ")
                append(stringResource(R.string.quantum_layer_planned_color, it))
            }
        } else {
            (liveColorLabel ?: plannedColorLabel)?.let { append(", "); append(it) }
        }
        slot.climbName?.let { append(", "); append(it) }
        if (slot.layer?.confirmedRouteUuid != null &&
            slot.visualState in setOf(QuantumLayerVisualState.REPLACING, QuantumLayerVisualState.FAILED)
        ) {
            slot.confirmedClimbName?.let { name ->
                append(". ")
                append(
                    if (liveColorLabel != null) {
                        stringResource(
                            R.string.quantum_layer_confirmed_previous_with_color,
                            name,
                            liveColorLabel,
                        )
                    } else {
                        stringResource(R.string.quantum_layer_confirmed_previous, name)
                    },
                )
            }
        }
    }
}

@Composable
private fun quantumForeignLayerDescription(layer: ExternalBoardLayer): String {
    val route = layer.climbName ?: layer.routeUuid.take(8)
    val color = stringResource(boardLayerColorName(layer.color))
    return stringResource(
        if (layer.holds == null) R.string.quantum_layer_foreign_unknown
        else R.string.quantum_layer_foreign_known,
        route,
        color,
    )
}

@Composable
private fun QuantumForeignStatusRow(layers: List<ExternalBoardLayer>) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("quantum_layer_foreign_status"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Text(
            stringResource(R.string.quantum_wall_foreign_strip),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        layers.take(BoardLayerManager.MAX_LAYER_IDENTITIES).forEach { layer ->
            val description = quantumForeignLayerDescription(layer)
            Surface(
                modifier = Modifier.clearAndSetSemantics { contentDescription = description },
                shape = RoundedCornerShape(6.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(
                    1.dp,
                    if (layer.holds == null) OrangeAccent else MaterialTheme.colorScheme.outlineVariant,
                ),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Surface(Modifier.size(8.dp), CircleShape, color = Color(layer.color)) {}
                    Text(
                        text = (layer.climbName ?: layer.routeUuid.take(8)) +
                            if (layer.holds == null) " ?" else "",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
