package com.cruxcoach.android.ui.board

import com.cruxcoach.android.ui.theme.CruxCoachDesign
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.annotation.ColorInt
import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Straighten
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.CallSplit
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.BluetoothConnected
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.cruxcoach.data.repository.ClimbBetaLink
import com.cruxcoach.data.repository.ClimbWithStats
import com.cruxcoach.android.ui.settings.BoardPickerDialog
import com.cruxcoach.android.ui.settings.BoardMismatchFixAction
import com.cruxcoach.android.ble.BoardProjectionPolicy
import com.cruxcoach.android.ble.ConnectionState
import com.cruxcoach.android.ble.BoardLayerManager
import com.cruxcoach.android.ble.BoardClimbLayer
import com.cruxcoach.android.ble.BoardLayerStatus
import com.cruxcoach.android.ble.BoardLayerConflictPolicy
import com.cruxcoach.android.ble.reservedLayerColors
import com.cruxcoach.android.ble.routeOn
import com.cruxcoach.android.data.GradeScale
import com.cruxcoach.android.data.LedHoldColors
import com.cruxcoach.android.data.SessionVisibility
import com.cruxcoach.android.ui.common.BleStatusArea
import com.cruxcoach.android.ui.common.LocalSessionQueueManager
import com.cruxcoach.android.ui.common.RestTimerBannerSlot
import com.cruxcoach.android.ui.common.SyncStatusBannerSlot
import com.cruxcoach.android.ui.theme.*
import com.cruxcoach.android.util.GradeDisplayHelper
import com.cruxcoach.data.repository.AngleOption
import com.cruxcoach.data.repository.brand
import com.cruxcoach.domain.board.WallClimbColor
import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.domain.board.IntensityZones
import com.cruxcoach.domain.board.MoonBoardVariant
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.cruxcoach.android.ui.onboarding.*
import androidx.compose.runtime.DisposableEffect
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.common.AlertDialog
import com.cruxcoach.android.util.ClimbShareLink
import com.cruxcoach.android.util.PerfLogger
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BoardClimbDetailScreen(
    onNavigateBack: () -> Unit,
    onNavigateToBoardBrowser: () -> Unit,
    onNavigateToClimb: ((climbUuid: String, angle: Int) -> Unit)? = null,
    onNavigateToBugReport: (title: String, description: String) -> Unit = { _, _ -> },
    onNavigateToFork: (climbUuid: String) -> Unit = {},
    onNavigateToEdit: (climbUuid: String) -> Unit = {},
    onNavigateToSetter: (pubkey: String) -> Unit = {},
    onNavigateToGames: (climbUuid: String, angle: Int) -> Unit = { _, _ -> },
    viewModel: BoardClimbDetailViewModel = hiltViewModel()
) {
    PerfLogger.navMilestone("BoardClimbDetailScreen composing")
    val resources = LocalResources.current
    // collectAsState (NOT ...WithLifecycle): the detail's nav entry can stay
    // in a non-STARTED state behind the editor and not re-deliver on return,
    // leaving the climb stale after an edit even though the VM reloaded it.
    // The setter list (which refreshes correctly) uses plain collectAsState too.
    val state by viewModel.state.collectAsState()
    val (tour, tourStep) = rememberBrowserTour()
    val tourTargets = remember { TourTargets() }
    val isRestTimerRunning by viewModel.isRestTimerRunning.collectAsStateWithLifecycle()
    val ledEffects by viewModel.ledEffects.collectAsStateWithLifecycle(
        initialValue = com.cruxcoach.android.led.LedEffectsState(),
    )
    val ledEffectRestart by viewModel.ledEffectRestart.collectAsStateWithLifecycle(
        initialValue = LedEffectRestart.NONE,
    )
    var showLedEffects by remember { mutableStateOf(false) }
    // Help for "the board lights other holds": the usual cause is a wrong board size.
    val sizeCheckViewModel: BoardSizeCheckViewModel = hiltViewModel()
    // Looked up with the climb, not when the menu opens: on the phone the entry then appeared a
    // moment late and pushed the items below it down.
    val sizeCheckBoard by sizeCheckViewModel.savedBoard.collectAsStateWithLifecycle()
    var sizeCheck by remember { mutableStateOf<SavedBoardForCheck?>(null) }
    val isSharingEnabled by viewModel.isSharingEnabled.collectAsStateWithLifecycle()
    val pageCache by viewModel.pageCache.collectAsStateWithLifecycle()
    val addToListViewModel: AddToListViewModel = hiltViewModel()
    var showBleSheet by remember { mutableStateOf(false) }
    // The lamp opened the sheet, which closes by itself once a board is there.
    var lightAfterConnect by remember { mutableStateOf(false) }
    // The rack of a board with several layers: opened from its strip, from the
    // one-route line on the picture, or from the menu when neither is shown.
    var showLayers by remember { mutableStateOf(false) }
    var showRestTimerDialog by remember { mutableStateOf(false) }
    var showMismatchPicker by remember { mutableStateOf(false) }

    // BLE sheet lives here (once), not inside per-page content
    val detailQueueManager = com.cruxcoach.android.ui.common.LocalSessionQueueManager.current
    val detailQueueState by detailQueueManager.state.collectAsStateWithLifecycle()
    val layerControlsAllowed = localQuantumLayerManagementAllowed(detailQueueState)

    // Swipe navigation: only use queue items when the user navigated FROM the queue sheet.
    // When navigating from the browser, always use the full browser climb list —
    // regardless of whether a session queue is active.
    val navigatedFromQueue = viewModel.climbNavState.source == com.cruxcoach.android.ui.navigation.ClimbNavigationSource.QUEUE
    val rawNavUuids = if (navigatedFromQueue && detailQueueState.isActive && detailQueueState.queue.isNotEmpty()) {
        detailQueueState.queue.map { it.climbUuid }
    } else {
        remember { viewModel.climbNavState.climbUuids }
    }
    // Defense against stale climbNavState. Some navigation paths
    // (SetterDetailScreen, push notifications, deep-links) navigate
    // straight to boardClimbDetail without first refreshing
    // climbNavState.climbUuids — leaving it pointing at the previous
    // browser/logbook session. Without this guard the pager would
    // open at index 0 of that stale list, which means tapping a
    // climb in the new screen lands the user on a *completely
    // different* climb (the first entry of whatever they were
    // browsing before). When the route's UUID isn't in the cached
    // list, drop to a single-page render of just that UUID — the
    // user loses left/right swipe-paging for this screen instance,
    // but at least sees the climb they actually tapped.
    val navUuids = remember(rawNavUuids, viewModel.initialClimbUuid) {
        // distinct(): the pager keys pages by uuid, and queue-sourced lists
        // may repeat climbs (playlist attempt structure) — a duplicate key
        // crashes the pager. Writers dedup too; this is the backstop.
        val unique = rawNavUuids.distinct()
        if (viewModel.initialClimbUuid in unique) unique
        else listOf(viewModel.initialClimbUuid)
    }
    val fallbackNavAngle = remember { viewModel.climbNavState.angle }
    // Per-climb angles of the source list (logbook entries); empty for sources with one angle.
    val navClimbAngles = remember { viewModel.climbNavState.climbAngles }
    val navAngleFor: (String) -> Int = { uuid ->
        if (navigatedFromQueue && detailQueueState.isActive) {
            if (uuid == viewModel.initialClimbUuid) fallbackNavAngle
            else detailQueueState.queue.firstOrNull { it.climbUuid == uuid }?.angle ?: fallbackNavAngle
        } else navClimbAngles[uuid] ?: fallbackNavAngle
    }
    val initialIndex = remember(navUuids) {
        val idx = navUuids.indexOf(viewModel.initialClimbUuid)
        if (idx >= 0) idx else 0
    }
    val hasPager = navUuids.size > 1
    // A board with several colours: everything this page shows of the wall
    // (dots, lamp, plus, rings) is decided in one place.
    val quantumWall = if (state.climb?.brand?.supportsIndependentClimbLayers == true) {
        remember(
            state.boardLayers, state.climb?.uuid, state.holds,
            state.quantumNewColour, state.quantumLampSlot, state.quantumWaiting,
        ) {
            QuantumWallColourPolicy.page(
                state = state.boardLayers,
                climbUuid = state.climb?.uuid,
                placements = state.holds.mapTo(mutableSetOf()) { it.placementId },
                newColour = state.quantumNewColour,
                lampSlot = state.quantumLampSlot,
                waiting = state.quantumWaiting,
            )
        }
    } else null
    // The other boards show one picture: the climbs of this phone that are in it.
    val wall by viewModel.wall.collectAsStateWithLifecycle()
    val wallMisfit by viewModel.wallMisfit.collectAsStateWithLifecycle()
    // A jump from the wall overview to a climb of this list; the pager carries it out.
    var jumpToClimb by remember { mutableStateOf<String?>(null) }

    // Navigation perf: mark when first meaningful content is visible
    LaunchedEffect(state.isLoading) {
        if (!state.isLoading && state.climb != null) {
            PerfLogger.navEnd("BoardClimbDetail(${state.climb?.uuid})")
        }
    }

    if (showLayers && quantumWall != null) {
        var focusSlot by remember { mutableStateOf<Int?>(null) }
        val waiting = state.quantumWaiting
        val openClimb: (String, Int) -> Unit = { uuid, angle ->
            showLayers = false
            if (uuid in navUuids) jumpToClimb = uuid else onNavigateToClimb?.invoke(uuid, angle)
        }
        ModalBottomSheet(onDismissRequest = { showLayers = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
            ) {
                QuantumWallOverview(
                    asOfElapsedMs = quantumWall.asOfElapsedMs,
                    dots = quantumWall.dots,
                    waiting = waiting?.let {
                        QuantumWaitingRow(
                            name = it.climbName,
                            color = quantumWall.ghostColor,
                            etaSeconds = quantumWall.waitingEtaSeconds,
                            onPage = it.climbUuid == state.climb?.uuid,
                        )
                    },
                    focusSlot = focusSlot,
                    freeColors = quantumWall.freeColors,
                    enabled = layerControlsAllowed && !state.ble.isSending &&
                        state.ble.connectionState == ConnectionState.CONNECTED,
                    onOpenClimb = { uuid -> openClimb(uuid, state.angle) },
                    onFocus = { slot ->
                        focusSlot = if (focusSlot == slot) null else slot
                        viewModel.selectQuantumLampRoute(slot)
                    },
                    onColor = viewModel::recolourQuantumRoute,
                    onExtend = viewModel::extendQuantumRoute,
                    onOff = { slot ->
                        focusSlot = null
                        viewModel.turnOffQuantumRoute(slot)
                    },
                    onOpenWaiting = { waiting?.let { openClimb(it.climbUuid, it.angle) } },
                    onStopWaiting = viewModel::stopQuantumWaiting,
                    onClearWall = {
                        showLayers = false
                        viewModel.clearBoardWall()
                    },
                )
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    if (showLayers && quantumWall == null) {
        wall?.let { shown ->
            var focus by remember { mutableStateOf(shown.dots.firstOrNull { it.lampTarget || it.onPage }?.climbUuid) }
            ModalBottomSheet(
                onDismissRequest = { showLayers = false },
                // Half open, four climbs hide the button that turns all off.
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp),
                ) {
                    QuantumWallOverview(
                        dots = shown.dots.zip(shown.lit) { dot, climb ->
                            dot.copy(
                                detail = climb.difficultyAverage?.takeIf { it > 0 }
                                    ?.let { GradeDisplayHelper.formatDifficulty(it, state.gradeScale) },
                            )
                        },
                        waiting = null,
                        // With one climb there is nothing to choose: its switch is there at once.
                        focusSlot = shown.lit.indexOfFirst { it.uuid == focus }.takeIf { it >= 0 }
                            ?: 0.takeIf { shown.lit.size == 1 },
                        freeColors = shown.freeColors,
                        enabled = !state.ble.isSending && bleConnectedForWall(state),
                        onOpenClimb = { uuid ->
                            showLayers = false
                            val angle = shown.lit.first { it.uuid == uuid }.angle
                            if (uuid in navUuids) jumpToClimb = uuid else onNavigateToClimb?.invoke(uuid, angle)
                        },
                        onFocus = { slot ->
                            val uuid = shown.lit[slot].uuid
                            focus = if (focus == uuid) null else uuid
                            viewModel.chooseWallClimb(uuid)
                        },
                        onColor = { slot, color -> viewModel.recolourWallClimb(shown.lit[slot].uuid, color) },
                        onExtend = null,
                        onOff = { slot -> viewModel.turnOffWallClimb(shown.lit[slot].uuid) },
                        onOpenWaiting = {},
                        onStopWaiting = {},
                        onClearWall = {},
                        onAllOff = viewModel::turnOffWall,
                    )
                    Spacer(Modifier.height(24.dp))
                }
            }
        }
    }
    // The last climb went off, or somebody else has the wall now: the sheet has nothing to say.
    LaunchedEffect(wall == null) { if (wall == null && quantumWall == null) showLayers = false }

    if (showBleSheet) {
        BleConnectionSheet(
            onDismiss = {
                showBleSheet = false
                // Closed without a board: the lamp's wish to light ends here.
                if (lightAfterConnect && state.ble.connectionState == ConnectionState.DISCONNECTED) {
                    viewModel.cancelLightWhenConnected()
                }
                lightAfterConnect = false
                if (tour.step() == TourStep.PROJECT) tour.move(TourStep.LOG)
            },
            onBoardMismatchExit = onNavigateToBoardBrowser,
            offerRememberedSetup = true,
        )
    }
    if (showMismatchPicker) {
        state.ble.mismatch?.let { mismatch ->
            BoardPickerDialog(
                onDismiss = {
                    showMismatchPicker = false
                    viewModel.clearBoardMismatch()
                    onNavigateToBoardBrowser()
                },
                onSelected = {
                    showMismatchPicker = false
                    viewModel.clearBoardMismatch()
                    onNavigateToBoardBrowser()
                },
                prefill = mismatch.prefill,
                mismatch = mismatch,
            )
        } ?: run { showMismatchPicker = false }
    }

    // Dialogs — driven by active-page state, only need one instance
    if (state.ascent.showDialog) {
        AscentLoggingDialog(
            isEditing = state.ascent.editingUuid != null,
            isSend = state.ascent.isSend,
            bidCount = state.ascent.bidCount,
            quality = state.ascent.quality,
            comment = state.ascent.comment,
            isBenchmark = state.ascent.isBenchmark,
            onIsBenchmarkChanged = { viewModel.updateAscentIsBenchmark(it) },
            onIsSendChanged = { viewModel.updateAscentIsSend(it) },
            onBidCountChanged = { viewModel.updateAscentBidCount(it) },
            onQualityChanged = { viewModel.updateAscentQuality(it) },
            onCommentChanged = { viewModel.updateAscentComment(it) },
            onSave = { viewModel.saveAscent() },
            onDismiss = { viewModel.dismissAscentDialog() }
        )
    }

    state.ascent.deleteConfirmUuid?.let {
        AlertDialog(
            onDismissRequest = { viewModel.dismissDeleteConfirm() },
            title = { Text(stringResource(R.string.board_detail_delete_ascent_title), fontWeight = FontWeight.Bold) },
            text = { Text(stringResource(R.string.board_detail_delete_ascent_message)) },
            confirmButton = {
                Button(
                    onClick = { viewModel.confirmDeleteAscent() },
                    colors = ButtonDefaults.buttonColors(containerColor = ErrorRed),
                    shape = RoundedCornerShape(12.dp)
                ) { Text(stringResource(R.string.action_delete), fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissDeleteConfirm() }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    // Community-publication delete confirmation. The text differs based
    // on whether the climb was also pushed to Kilter — Kilter has no
    // delete API so the user has to clean up there manually.
    // Draft (local-only) delete confirmation. Reuses the
    // climb_creator_drafts_delete_* strings so the wording matches
    // the editor's drafts-drawer flow — same action, different entry
    // point.
    state.draftDeleteDialog?.let { dialog ->
        AlertDialog(
            onDismissRequest = {
                if (!dialog.isInProgress) viewModel.dismissDraftDeleteDialog()
            },
            title = {
                Text(
                    stringResource(R.string.climb_creator_drafts_delete_title),
                    fontWeight = FontWeight.Bold,
                )
            },
            text = {
                Text(stringResource(R.string.climb_creator_drafts_delete_message, dialog.name))
            },
            confirmButton = {
                Button(
                    onClick = { viewModel.confirmDraftDelete(onDeleted = onNavigateBack) },
                    enabled = !dialog.isInProgress,
                    colors = ButtonDefaults.buttonColors(containerColor = ErrorRed),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.testTag("boarddetail_delete_draft_confirm"),
                ) {
                    Text(
                        stringResource(R.string.climb_creator_drafts_delete_confirm),
                        fontWeight = FontWeight.Bold,
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { viewModel.dismissDraftDeleteDialog() },
                    enabled = !dialog.isInProgress,
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    state.communityDeleteDialog?.let { dialog ->
        val bodyRes = if (dialog.kilterAlsoPublished) {
            R.string.community_climb_delete_confirm_kilter_warning
        } else {
            R.string.community_climb_delete_confirm_nostr_only
        }
        AlertDialog(
            onDismissRequest = {
                if (!dialog.isInProgress) viewModel.dismissCommunityDeleteDialog()
            },
            title = {
                Text(
                    stringResource(R.string.community_climb_delete_confirm_title),
                    fontWeight = FontWeight.Bold,
                )
            },
            text = { Text(stringResource(bodyRes)) },
            confirmButton = {
                Button(
                    onClick = { viewModel.confirmCommunityDelete(onDeleted = onNavigateBack) },
                    enabled = !dialog.isInProgress,
                    colors = ButtonDefaults.buttonColors(containerColor = ErrorRed),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.testTag("boarddetail_delete_publication_confirm"),
                ) {
                    Text(
                        stringResource(R.string.community_climb_delete_confirm_button),
                        fontWeight = FontWeight.Bold,
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { viewModel.dismissCommunityDeleteDialog() },
                    enabled = !dialog.isInProgress,
                ) {
                    Text(stringResource(R.string.community_climb_delete_cancel_button))
                }
            },
        )
    }

    if (state.listDialog.show) {
        // Self-contained host (same as the browser long-press): includes
        // the "add to running playlist" shortcut and playlist-aware adds.
        state.climb?.let { climb ->
            AddToListDialogHost(
                climbUuid = climb.uuid,
                angle = state.angle,
                onDismiss = { viewModel.dismissAddToListDialog() },
                viewModel = addToListViewModel,
            )
        }
    }

    sizeCheck?.let { saved ->
        BoardSizeCheckSheet(
            brand = saved.brand,
            sizeId = saved.sizeId,
            layoutId = saved.layoutId,
            applyOnConfirm = true,
            onDismiss = { sizeCheck = null },
            viewModel = sizeCheckViewModel,
        )
    }

    if (showLedEffects) {
        com.cruxcoach.android.ui.settings.LedEffectQuickSheet(
            state = ledEffects,
            onSelect = viewModel::selectLedEffect,
            onStrobeNoticeSeen = viewModel::confirmLedStrobeNotice,
            onConnect = {
                showLedEffects = false
                showBleSheet = true
            },
            // Only on the climb whose effect ended, and only where it sends that
            // climb again (a shared session resends its current climb).
            onSendAgain = viewModel::restartLedEffect.takeIf { ledEffectRestart != LedEffectRestart.NONE },
            onDismiss = { showLedEffects = false },
        )
    }

    // Per-use custom rest-timer duration (settings value stays the
    // default + the post-logging auto-start).
    if (showRestTimerDialog) {
        RestTimerStartDialog(
            initialSeconds = state.restTimerTotalSeconds,
            onStart = {
                viewModel.startRestTimer(it)
                showRestTimerDialog = false
            },
            onDismiss = { showRestTimerDialog = false },
        )
    }

    // Remote disconnect request dialog (single instance)
    val bleConnViewModel: BleConnectionViewModel = hiltViewModel()
    val bleConnState by bleConnViewModel.state.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    // Share-link: clipboard + a coroutine scope to surface the "copied"
    // snackbar from the (non-composable) menu onClick.
    val clipboardManager = LocalClipboardManager.current
    val shareScope = rememberCoroutineScope()
    val linkCopiedMessage = stringResource(R.string.board_detail_link_copied)

    // Surface community-delete outcomes — the deleter returns success
    // even when no relay accepted (local-row tombstoned regardless),
    // so the snackbar text mentions the relay-accept count.
    LaunchedEffect(state.communityDeleteFeedback) {
        val feedback = state.communityDeleteFeedback ?: return@LaunchedEffect
        val msg = when (feedback) {
            is CommunityDeleteFeedback.Done -> {
                val template = if (feedback.kilterAlsoPublished) {
                    R.string.community_climb_delete_done_with_kilter
                } else {
                    R.string.community_climb_delete_done_nostr_only
                }
                resources.getString(template, feedback.accepted, feedback.attempted)
            }
            is CommunityDeleteFeedback.LocalTombstoneFailed ->
                resources.getString(
                    R.string.community_climb_delete_local_failed,
                    feedback.accepted, feedback.attempted,
                )
            CommunityDeleteFeedback.NotOwner -> resources.getString(R.string.community_climb_delete_not_owner)
            // Defensive: NotOurClimb / NotFound shouldn't reach the user
            // because the menu item is gated on origin=cruxcoach + owner.
            // If they ever do, fall back to the generic failure message.
            CommunityDeleteFeedback.NotOurClimb,
            CommunityDeleteFeedback.NotFound,
            CommunityDeleteFeedback.Failed -> resources.getString(R.string.community_climb_delete_failed)
        }
        snackbarHostState.showSnackbar(msg)
        viewModel.consumeCommunityDeleteFeedback()
    }

    // Surface own-Kilter-climb publish outcomes (same snackbar pattern as
    // the editor's publish result handling).
    LaunchedEffect(state.ownPublishFeedback) {
        val feedback = state.ownPublishFeedback ?: return@LaunchedEffect
        val msg = when (feedback) {
            OwnPublishFeedback.Published -> resources.getString(R.string.own_climb_publish_done)
            OwnPublishFeedback.NoNostrIdentity -> resources.getString(R.string.own_climb_publish_no_nostr)
            OwnPublishFeedback.NotAuthor -> resources.getString(R.string.own_climb_publish_not_author)
            OwnPublishFeedback.AlreadyPublished -> resources.getString(R.string.own_climb_publish_already)
            OwnPublishFeedback.Failed -> resources.getString(R.string.climb_creator_publish_failed)
        }
        snackbarHostState.showSnackbar(msg)
        viewModel.consumeOwnPublishFeedback()
    }

    LaunchedEffect(state.quickLogFeedback?.eventId) {
        val feedback = state.quickLogFeedback ?: return@LaunchedEffect
        if (tour.step() == TourStep.LOG) {
            tour.logged(feedback.entryUuid)
            viewModel.consumeQuickLogFeedback()
            return@LaunchedEffect
        }
        val result = snackbarHostState.showSnackbar(
            resources.getString(
                if (feedback.isSend) R.string.board_detail_quick_send_logged
                else R.string.board_detail_quick_attempt_logged,
            ),
            actionLabel = resources.getString(R.string.climb_creator_undo),
            withDismissAction = false,
            duration = SnackbarDuration.Short,
        )
        if (result == SnackbarResult.ActionPerformed) viewModel.undoQuickLog()
        else viewModel.consumeQuickLogFeedback()
    }

    LaunchedEffect(state.quickLogFailed) {
        if (!state.quickLogFailed) return@LaunchedEffect
        snackbarHostState.showSnackbar(resources.getString(R.string.board_detail_quick_log_failed))
        viewModel.consumeQuickLogFailure()
    }

    LaunchedEffect(wallMisfit) {
        val why = wallMisfit ?: return@LaunchedEffect
        snackbarHostState.currentSnackbarData?.dismiss()
        shareScope.launch {
            snackbarHostState.showSnackbar(why.message(resources, wall), duration = SnackbarDuration.Short)
        }
        viewModel.consumeWallMisfit()
    }

    LaunchedEffect(state.personalNoteSaveStatus, state.climb?.uuid) {
        if (state.personalNoteSaveStatus != PersonalNoteSaveStatus.FAILED) return@LaunchedEffect
        val result = snackbarHostState.showSnackbar(
            resources.getString(R.string.board_detail_note_save_failed),
            actionLabel = resources.getString(R.string.action_retry),
            withDismissAction = true,
        )
        if (result == SnackbarResult.ActionPerformed) {
            viewModel.savePersonalNote(state.personalNoteDraft)
        }
    }

    // Single Scaffold — shared across all pager pages
    val bleConnected = state.ble.connectionState.let {
        it == ConnectionState.CONNECTED || it == ConnectionState.SENDING
    }

    // One delivery decision for the whole screen, taken by the one thing
    // allowed to take it. The dock renders it; it does not re-derive it from
    // a connection flag, which is how a lamp ends up on a board a group is
    // already using.
    val hasDirectPayload = state.climb?.let { climb ->
        BoardProjectionPolicy.hasSendablePayload(
            brand = climb.brand,
            holdCount = state.holds.size,
            frames = climb.frames,
        )
    } == true
    val deliveryDecision = BoardDeliveryPolicy.resolve(
        sendMode = state.boardSendMode,
        boardBrand = state.climb?.brand,
        sessionRole = detailQueueState.role,
        sessionConnecting = detailQueueState.isConnecting,
        localPlaylist = detailQueueState.isPlaylist &&
            detailQueueState.visibility == SessionVisibility.LOCAL_ONLY,
        boardConnected = state.ble.connectionState == ConnectionState.CONNECTED ||
            state.ble.connectionState == ConnectionState.SENDING,
        hasDirectPayload = hasDirectPayload,
        connectedViaRelay = state.ble.connectedViaRelay,
    )
    // A lamp that is not there is only diagnosable from the inputs — the
    // decision itself says nothing about WHY it came out NONE.
    LaunchedEffect(deliveryDecision, state.playback.countdownSeconds) {
        Log.d(
            "CruxBLE/Delivery",
            "target=${deliveryDecision.target} show=${deliveryDecision.showAction} " +
                "auto=${deliveryDecision.dispatchAutomatically} mode=${state.boardSendMode} " +
                "role=${detailQueueState.role} connecting=${detailQueueState.isConnecting} " +
                "conn=${state.ble.connectionState} " +
                "holds=${state.holds.size} brand=${state.climb?.brand} " +
                "relay=${state.ble.connectedViaRelay}/${state.ble.hostedRelayClientCount} " +
                "countdown=${state.playback.countdownSeconds}"
        )
    }
    LaunchedEffect(state.climb?.uuid, tourStep) {
        if (state.climb != null && tourStep == TourStep.OPEN) tour.move(TourStep.PROJECT)
    }
    val tourLamp = BoardDeliveryPolicy.lampMode(
        decision = deliveryDecision, hasDirectPayload = hasDirectPayload,
        boardConnected = state.ble.connectionState == ConnectionState.CONNECTED || state.ble.connectionState == ConnectionState.SENDING,
        boardOwnedByOthers = detailQueueState.isConnecting, countdownRunning = state.playback.countdownSeconds > 0)
    val detailTourTarget = when (tourStep) {
        TourStep.PROJECT -> if (tourLamp == BoardDetailLampMode.HIDDEN) TourTarget.QUICK_ATTEMPT else TourTarget.PROJECT
        TourStep.LOG -> TourTarget.QUICK_ATTEMPT
        TourStep.LOGBOOK -> TourTarget.BACK
        else -> null
    }
    TourHost(tourTargets, detailTourTarget,
        if (detailTourTarget == TourTarget.QUICK_ATTEMPT) R.string.tour_spotlight_quicklog
        else if (detailTourTarget == TourTarget.BACK) R.string.tour_spotlight_logbook_back
        else if (tourLamp == BoardDetailLampMode.CONNECT) R.string.tour_spotlight_detail_connect
        else if (tourLamp == BoardDetailLampMode.SHARED_QUEUE) R.string.tour_spotlight_queue
        else R.string.tour_spotlight_project,
        { tour.move(TourStep.DONE) },
        secondaryTarget = if (detailTourTarget == TourTarget.QUICK_ATTEMPT) TourTarget.QUICK_SEND else null,
        visible = !showBleSheet && !showMismatchPicker && !state.ascent.showDialog && state.climb != null && state.error == null,
        onNext = tour.stepAfterHint(tourStep)?.let { next -> { tour.move(next) } }) {
    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            // Same gate as the page body below: over an error card or a
            // logbook-only stub there is no climb to act on, and a dock
            // offering to light one would be offering nothing.
            if (state.climb != null && state.error == null && state.logbookOnly == null) {
                Column {
                BoardDetailBottomActions(
                    state = state,
                    decision = deliveryDecision,
                    hasDirectPayload = hasDirectPayload,
                    boardOwnedByOthers = detailQueueState.isConnecting,
                    onAttempt = { if (tour.step() == TourStep.PROJECT) tour.move(TourStep.LOG); viewModel.quickLogAscent(isSend = false) },
                    onLight = { viewModel.deliverClimb(); if (tour.step() == TourStep.PROJECT) tour.move(TourStep.LOG) },
                    onTurnOff = {
                        // The tour says "light the holds": they are lit already, and stay lit.
                        if (wall != null && tour.step() == TourStep.PROJECT) tour.move(TourStep.LOG)
                        else viewModel.turnOffLitClimb()
                    },
                    onConnectBoard = {
                        // The tap meant "light this climb": it does, once a board is connected.
                        lightAfterConnect = true
                        viewModel.lightWhenConnected()
                        showBleSheet = true
                    },
                    onSend = { if (tour.step() == TourStep.PROJECT) tour.move(TourStep.LOG); viewModel.quickLogAscent(isSend = true) },
                    quantum = quantumWall?.let { wall ->
                        wall.plan?.let { plan ->
                            QuantumDockLamp(
                                asOfElapsedMs = wall.asOfElapsedMs,
                                plan = plan,
                                plusOffered = wall.plusOffered,
                                plusArmed = state.quantumNewColour,
                                plusColor = wall.plusColor,
                                onPlus = viewModel::toggleQuantumNewColour,
                                onStopWaiting = viewModel::stopQuantumWaiting,
                            )
                        }
                    } ?: wall?.let { shown ->
                        QuantumDockLamp(
                            plan = shown.lamp,
                            plusOffered = shown.plusOffered,
                            plusArmed = shown.plusArmed,
                            plusColor = shown.plusColor,
                            onPlus = viewModel::toggleWallPlus,
                            onStopWaiting = {},
                            swapsFor = shown.leaving?.name,
                        )
                    },
                )
                }
            }
        },
        topBar = {
            Column {
                TopAppBar(
                    // What else is lit on a board with several layers: a dot in
                    // the route's colour and its name. Up here it covers no hold
                    // of any board picture, and the page below does not move
                    // when it comes and goes while a swipe is on its way.
                    title = {
                        quantumWall?.let { wall ->
                            QuantumWallDotStrip(
                                asOfElapsedMs = wall.asOfElapsedMs,
                                dots = wall.dots,
                                playSeconds = state.quantumPlaySeconds,
                                ghost = if (wall.ghostShown) QuantumWallGhost(wall.ghostColor, wall.ghostWaiting) else null,
                                live = wall.live,
                                waitingOnPage = wall.waitingOnPage,
                                onOpen = { showLayers = true },
                                modifier = Modifier.testTag("board_wall_dots"),
                            )
                        } ?: wall?.let { shown ->
                            QuantumWallDotStrip(
                                dots = shown.dots,
                                playSeconds = 1,
                                ghost = shown.ghostColor?.let { QuantumWallGhost(it, waiting = false) },
                                live = true,
                                waitingOnPage = false,
                                onOpen = { showLayers = true },
                                modifier = Modifier.testTag("board_wall_dots"),
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(
                            onClick = onNavigateBack,
                            modifier = Modifier.testTag("boarddetail_back_button").tourTarget(TourTarget.BACK)
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = { viewModel.toggleFavorite() },
                            modifier = Modifier.testTag("boarddetail_favorite_button")
                        ) {
                            Icon(
                                if (state.isFavorited) Icons.Default.Star else Icons.Outlined.Star,
                                contentDescription = stringResource(if (state.isFavorited) R.string.cd_remove_favorite else R.string.cd_add_favorite),
                                tint = if (state.isFavorited) WarningYellow else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        // Personal lists, always. Putting the climb on the
                        // board's shared list is the pair of buttons under the
                        // board render — this icon used to be hijacked for it,
                        // which left the user's own lists unreachable exactly
                        // when a group was on the board.
                        IconButton(
                            onClick = { viewModel.showAddToListDialog() },
                            modifier = Modifier.testTag("boarddetail_add_to_list_button")
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.PlaylistAdd,
                                contentDescription = stringResource(R.string.cd_add_to_list),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(
                            onClick = { showBleSheet = true },
                            modifier = Modifier.testTag("boarddetail_ble_connect_button"),
                        ) {
                            Icon(
                                if (bleConnected) Icons.Default.BluetoothConnected else Icons.Default.Bluetooth,
                                contentDescription = stringResource(
                                    if (bleConnected) R.string.cd_board_connected else R.string.cd_board_connect,
                                ),
                                tint = if (bleConnected) SuccessGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(
                            onClick = { showRestTimerDialog = true },
                            modifier = Modifier.testTag("boarddetail_rest_timer_button")
                        ) {
                            Icon(
                                Icons.Default.Timer,
                                contentDescription = stringResource(R.string.cd_rest_timer),
                                tint = if (isRestTimerRunning) OrangeAccent
                                       else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        // Owner gate for Edit/Delete inside the overflow.
                        // origin must be 'cruxcoach' (we can re-publish those
                        // via Replaceable Kind 30078) AND the climb's
                        // created_by_pubkey must match our local key.
                        val canEdit = state.climb?.origin == "cruxcoach" &&
                            state.climb?.createdByPubkey != null &&
                            state.climb?.createdByPubkey == state.currentUserPubkey
                        // Kilter's API treats published climbs as immutable
                        // (no PATCH, no DELETE — see KilterApiClient docstrings).
                        // For climbs we already mirrored to Kilter the editor
                        // would create divergent state — local + Nostr would
                        // hold the new version, Kilter the old, and the cron
                        // pipeline would see two truths for the same uuid.
                        // Hiding Edit (Delete still works, with warning) is
                        // the simplest invariant: "synced and diverged are
                        // frozen on Kilter, period."
                        val kilterImmutable = state.climb?.kilterStatus == "synced" ||
                            state.climb?.kilterStatus == "diverged"
                        var moreExpanded by remember { mutableStateOf(false) }
                        DisposableEffect(moreExpanded) {
                            tourTargets.menuOpen = moreExpanded
                            onDispose { tourTargets.menuOpen = false }
                        }
                        Box {
                            IconButton(
                                onClick = { moreExpanded = true },
                                modifier = Modifier.testTag("boarddetail_more_button").tourTarget(TourTarget.LOG),
                            ) {
                                Icon(
                                    Icons.Default.MoreVert,
                                    contentDescription = stringResource(R.string.action_more_options),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            DropdownMenu(
                                expanded = moreExpanded,
                                onDismissRequest = { moreExpanded = false },
                            ) {
                                // The dock logs the two answers somebody has
                                // while standing under the wall. Quality, a
                                // grade opinion, a benchmark flag and a comment
                                // are a different, slower act — but they are
                                // still the same log, so they stay one tap away
                                // instead of only being reachable by logging
                                // first and then editing what you just logged.
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.board_detail_log_ascent_detailed)) },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Default.EditNote,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    },
                                    // AscentLogger.save() returns on a null
                                    // climb: the dialog would take the form and
                                    // then eat Save without closing.
                                    enabled = state.climb != null,
                                    onClick = {
                                        moreExpanded = false
                                        viewModel.showAscentDialog()
                                    },
                                    modifier = Modifier.testTag("boarddetail_log_button").tourMenuTarget(TourTarget.LOG),
                                )
                                if (tourTargets.active != null) {
                                    FilledTonalButton(onClick = { moreExpanded = false; tour.move(TourStep.DONE) },
                                        modifier = Modifier.padding(8.dp).fillMaxWidth().heightIn(min = 48.dp)) {
                                        Icon(Icons.Default.Close, null, Modifier.size(20.dp))
                                        Spacer(Modifier.width(8.dp))
                                        Text(stringResource(R.string.tour_skip))
                                    }
                                }
                                HorizontalDivider()
                                // One climber with one route sees no rack on the
                                // page; the four places stay one tap away here.
                                if (state.climb?.brand?.supportsIndependentClimbLayers == true) {
                                    DropdownMenuItem(
                                        enabled = tourTargets.active == null,
                                        text = { Text(stringResource(R.string.board_layers_menu)) },
                                        leadingIcon = {
                                            Icon(
                                                Icons.Default.Layers,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        },
                                        onClick = {
                                            moreExpanded = false
                                            showLayers = true
                                        },
                                        modifier = Modifier.testTag("boarddetail_board_layers"),
                                    )
                                }
                                // Wall games play this climb (endurance,
                                // traverse) on the active board. Quantum
                                // shares its lights, so it has no games.
                                // Not offered at all while the games are
                                // switched off (WallGamesFeature).
                                val gameClimb = state.climb
                                if (com.cruxcoach.android.ui.board.games.WallGamesFeature.enabled &&
                                    gameClimb != null && gameClimb.brand != BoardBrand.QUANTUM
                                ) {
                                    DropdownMenuItem(
                                        enabled = tourTargets.active == null,
                                        text = { Text(stringResource(R.string.wall_games_play_climb)) },
                                        leadingIcon = {
                                            Icon(
                                                Icons.Default.SportsEsports,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        },
                                        onClick = {
                                            moreExpanded = false
                                            onNavigateToGames(gameClimb.uuid, state.angle)
                                        },
                                        modifier = Modifier.testTag("boarddetail_wall_games"),
                                    )
                                }
                                // LED effects quick pick: change or turn off the
                                // effect right where the climb is lit.
                                if (ledEffects.boardShowsEffects) {
                                    val effectLabel = stringResource(
                                        com.cruxcoach.android.led.LedAnimationRegistry
                                            .byId(ledEffects.effectId).labelResId,
                                    )
                                    DropdownMenuItem(
                                        enabled = tourTargets.active == null,
                                        text = { Text(stringResource(R.string.led_effect_menu, effectLabel)) },
                                        leadingIcon = {
                                            Icon(
                                                Icons.Outlined.AutoAwesome,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        },
                                        onClick = {
                                            moreExpanded = false
                                            showLedEffects = true
                                        },
                                        modifier = Modifier.testTag("boarddetail_led_effect"),
                                    )
                                }
                                // Wrong holds lit: the board-size check, for the
                                // saved board when this climb is on it.
                                val sizeCheckOffer = sizeCheckBoard
                                if (sizeCheckOffer != null && sizeCheckOffer.offered &&
                                    sizeCheckOffer.brand == state.climb?.brand
                                ) {
                                    DropdownMenuItem(
                                        enabled = tourTargets.active == null,
                                        text = { Text(stringResource(R.string.board_size_check_menu)) },
                                        leadingIcon = {
                                            Icon(
                                                Icons.Outlined.Straighten,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        },
                                        onClick = {
                                            moreExpanded = false
                                            sizeCheck = sizeCheckOffer
                                        },
                                        modifier = Modifier.testTag("boarddetail_size_check"),
                                    )
                                }
                                // Mirror toggle — a display-only left/right flip
                                // of the climb. Only shown for layouts that are
                                // actually mirrorable (Aurora `is_mirrored`):
                                // Tension TB1 / TB2 Mirror, Grasshopper, Decoy,
                                // So iLL. Hidden for non-mirrorable layouts
                                // (Tension TB2 Spray, Touchstone, Kilter,
                                // MoonBoard) where a flip is meaningless or would
                                // light unpaired holds. Sits at the top of the
                                // overflow, above the owner-gated Edit/Delete.
                                if (state.isMirrorable) {
                                    DropdownMenuItem(
                                        enabled = tourTargets.active == null,
                                        text = {
                                            Text(
                                                stringResource(
                                                    if (state.isMirrored) R.string.cd_mirror_off
                                                    else R.string.cd_mirror_on
                                                )
                                            )
                                        },
                                        leadingIcon = {
                                            Icon(
                                                Icons.Default.SwapHoriz,
                                                contentDescription = null,
                                                tint = if (state.isMirrored) OrangeAccent
                                                       else MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        },
                                        onClick = {
                                            moreExpanded = false
                                            viewModel.toggleMirror()
                                        },
                                        modifier = Modifier.testTag("boarddetail_mirror_toggle"),
                                    )
                                }
                                // Ignore / un-ignore: keep "Quatsch" climbs (e.g.
                                // the Weihnachtsbaum) out of every browse
                                // suggestion. Applies to any climb, so it sits
                                // with the mirror toggle above the owner-gated
                                // Edit/Delete actions.
                                DropdownMenuItem(
                                    enabled = tourTargets.active == null,
                                    text = {
                                        Text(
                                            stringResource(
                                                if (state.isIgnored) R.string.cd_unignore_climb
                                                else R.string.cd_ignore_climb
                                            )
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            if (state.isIgnored) Icons.Default.Visibility
                                            else Icons.Default.VisibilityOff,
                                            contentDescription = null,
                                            tint = if (state.isIgnored) OrangeAccent
                                                   else MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    },
                                    onClick = {
                                        moreExpanded = false
                                        viewModel.toggleIgnored()
                                    },
                                    modifier = Modifier.testTag("boarddetail_ignore_toggle"),
                                )
                                // Share: copy the cruxcoach.org/c/… App-Link.
                                // Community climbs get the naddr form (the same
                                // link the climb-creator Kind-1 note uses),
                                // catalogue climbs the raw-uuid form — both are
                                // parsed by MainActivity's App-Link handler.
                                val shareClimb = state.climb
                                val sharePubkey = shareClimb?.createdByPubkey
                                val shareUuid = shareClimb?.uuid
                                if (shareUuid != null) {
                                    DropdownMenuItem(
                                        enabled = tourTargets.active == null,
                                        text = { Text(stringResource(R.string.board_detail_share_link)) },
                                        leadingIcon = {
                                            Icon(
                                                Icons.Default.Share,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        },
                                        onClick = {
                                            moreExpanded = false
                                            val link = ClimbShareLink.build(sharePubkey, shareUuid)
                                            clipboardManager.setText(AnnotatedString(link))
                                            shareScope.launch { snackbarHostState.showSnackbar(linkCopiedMessage) }
                                        },
                                        modifier = Modifier.testTag("boarddetail_share_link"),
                                    )
                                }
                                // Publish OWN Kilter climb to the CruxCoach
                                // community. Authorship-gated (canPublishAsMine:
                                // connected Kilter account == recorded climb
                                // author, identity match) and hidden once
                                // published. The publisher re-checks the gate,
                                // so this visibility flag is UX, not security.
                                if (state.canPublishAsMine) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.own_climb_publish_action)) },
                                        leadingIcon = {
                                            Icon(
                                                Icons.Default.Groups,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        },
                                        enabled = tourTargets.active == null && !state.isOwnPublishInProgress,
                                        onClick = {
                                            moreExpanded = false
                                            viewModel.publishOwnClimb()
                                        },
                                        modifier = Modifier.testTag("boarddetail_publish_own_climb"),
                                    )
                                }
                                HorizontalDivider()
                                // Remix forks into the climb editor, which is
                                // now brand-aware (Kilter + MoonBoard). The
                                // editor opens in the active board's mode; the
                                // always-on board-fit filter means the climb on
                                // screen always matches the active board, so a
                                // MoonBoard climb is only ever remixed on a
                                // MoonBoard board.
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.climb_creator_remix_action)) },
                                    leadingIcon = {
                                        Icon(
                                            Icons.AutoMirrored.Filled.CallSplit,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    },
                                    enabled = tourTargets.active == null && state.climb != null,
                                    onClick = {
                                        moreExpanded = false
                                        state.climb?.uuid?.let(onNavigateToFork)
                                    },
                                    modifier = Modifier.testTag("boarddetail_fork_button"),
                                )
                                if (canEdit) {
                                    if (!kilterImmutable) {
                                        DropdownMenuItem(
                                            enabled = tourTargets.active == null,
                                            text = { Text(stringResource(R.string.climb_creator_edit_action)) },
                                            leadingIcon = {
                                                Icon(
                                                    Icons.Default.Edit,
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            },
                                            onClick = {
                                                moreExpanded = false
                                                state.climb?.uuid?.let(onNavigateToEdit)
                                            },
                                            modifier = Modifier.testTag("boarddetail_edit_button"),
                                        )
                                    } else {
                                        // Greyed-out Edit row + tooltip-style sub-text
                                        // so the user understands WHY Edit isn't here
                                        // (instead of just silently missing it).
                                        DropdownMenuItem(
                                            text = {
                                                Column {
                                                    Text(
                                                        stringResource(R.string.climb_creator_edit_action),
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                                                    )
                                                    Text(
                                                        stringResource(R.string.climb_detail_edit_locked_kilter),
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                                                    )
                                                }
                                            },
                                            leadingIcon = {
                                                Icon(
                                                    Icons.Default.Edit,
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                                                )
                                            },
                                            enabled = false,
                                            onClick = {},
                                            modifier = Modifier.testTag("boarddetail_edit_button_locked"),
                                        )
                                    }
                                    HorizontalDivider()
                                    // Discriminate "own published" from "own
                                    // never-published draft" by `source`, NOT
                                    // by `nostr_event_id`.
                                    //
                                    // An own published climb is ADDRESSABLE: its
                                    // Kind-30078 d-tag is deterministically
                                    // `communityClimbDTag(ourPubkey, uuid)`, so
                                    // the deleter can NIP-09 tombstone it by
                                    // address ("a"-tag) even when this device
                                    // never stored a `nostr_event_id`. On a
                                    // FRESH INSTALL the community-synced chunk
                                    // for the user's own climb carries no
                                    // nostr_event_id, so the old
                                    // `nostrEventId.isNullOrBlank()` test
                                    // mis-classified it as a draft and routed it
                                    // to the local-only delete — which leaves
                                    // the event live on relays forever. Such a
                                    // synced row has `source='nostr'`, so it is
                                    // correctly treated as published here.
                                    //
                                    // The local-only draft path is reserved for
                                    // climbs the user never published — a local
                                    // creation that never reached a relay:
                                    // `source='local'` AND no event id. This
                                    // mirrors the deleteLocalClimb SQL gate
                                    // (`source='local' AND nostr_event_id IS
                                    // NULL`) exactly, so the UI label and the
                                    // server-side guard never disagree.
                                    val isUnpublishedDraft = state.climb?.let {
                                        it.source == "local" && it.nostrEventId.isNullOrBlank()
                                    } ?: false
                                    if (isUnpublishedDraft) {
                                        DropdownMenuItem(
                                            enabled = tourTargets.active == null,
                                            text = { Text(stringResource(R.string.climb_creator_drafts_delete_action)) },
                                            leadingIcon = {
                                                Icon(
                                                    Icons.Default.Delete,
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.error,
                                                )
                                            },
                                            onClick = {
                                                moreExpanded = false
                                                viewModel.requestDraftDelete()
                                            },
                                            modifier = Modifier.testTag("boarddetail_delete_draft"),
                                        )
                                    } else {
                                        DropdownMenuItem(
                                            enabled = tourTargets.active == null,
                                            text = { Text(stringResource(R.string.community_climb_delete_action)) },
                                            leadingIcon = {
                                                Icon(
                                                    Icons.Default.Delete,
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.error,
                                                )
                                            },
                                            onClick = {
                                                moreExpanded = false
                                                viewModel.requestCommunityDelete()
                                            },
                                            modifier = Modifier.testTag("boarddetail_delete_publication"),
                                        )
                                    }
                                }
                            }
                        }
                    }
                )
                // Another brand has its own way out where the climb is sent.
                WrongBoardNotice(bleConnState.wrongBoardLabel().takeIf { bleConnState.setupMismatch != null }) { showBleSheet = true }
                RestTimerBannerSlot()
                SyncStatusBannerSlot()
                run {
                    val qm = LocalSessionQueueManager.current
                    BleStatusArea(
                        currentClimbUuid = state.climb?.uuid,
                        onClimbTapped = { uuid, angle -> viewModel.switchClimb(uuid, angle) },
                        onAddToQueue = if (state.climb != null) {
                            { qm.addClimb(state.climb!!.uuid, state.angle) }
                        } else null
                    )
                }
            }
        }
    ) { padding ->
        if (hasPager) {
            val pagerState = rememberPagerState(
                initialPage = initialIndex,
                pageCount = { navUuids.size }
            )

            // The wall overview opens a climb of this list: a jump, not a swipe,
            // so no lit route is taken along.
            LaunchedEffect(jumpToClimb) {
                val uuid = jumpToClimb ?: return@LaunchedEffect
                val index = navUuids.indexOf(uuid)
                if (index >= 0 && index != pagerState.settledPage) {
                    viewModel.skipNextQuantumFollow()
                    pagerState.scrollToPage(index)
                }
                jumpToClimb = null
            }

            // Switch active climb when user settles on a new page
            LaunchedEffect(pagerState, detailQueueState.queue, fallbackNavAngle) {
                snapshotFlow { pagerState.settledPage }.collect { page ->
                    val uuid = navUuids.getOrNull(page) ?: return@collect
                    viewModel.switchClimb(uuid, navAngleFor(uuid))
                }
            }

            // Preload adjacent pages for smooth swiping (wait until current page is loaded)
            LaunchedEffect(
                pagerState.settledPage,
                state.isLoading,
                detailQueueState.queue,
                fallbackNavAngle,
            ) {
                if (state.isLoading) return@LaunchedEffect
                val settled = pagerState.settledPage
                listOf(settled - 1, settled + 1)
                    .filter { it in navUuids.indices }
                    .forEach { index ->
                        val uuid = navUuids[index]
                        viewModel.preloadClimb(uuid, navAngleFor(uuid))
                    }
            }

            HorizontalPager(
                state = pagerState,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                beyondViewportPageCount = 1,
                key = { navUuids[it] }
            ) { pageIndex ->
                val pageUuid = navUuids[pageIndex]
                val isActivePage = pagerState.settledPage == pageIndex
                val pageState = if (isActivePage) {
                    state
                } else {
                    // Same rollback as in switchClimb: a cached page carries a
                    // frozen copy of the connection and send mode, which is
                    // visible on the half-swiped neighbour.
                    pageCache[pageUuid]?.withLiveDeviceState(state)
                        ?: ClimbDetailState(isLoading = true)
                }

                ClimbDetailPageContent(
                    state = pageState,
                    isSharingEnabled = isSharingEnabled,
                    viewModel = viewModel,
                    onNavigateBack = onNavigateBack,
                    onNavigateToBugReport = onNavigateToBugReport,
                    onNavigateToSetter = onNavigateToSetter,
                    layerControlsAllowed = layerControlsAllowed,
                    // The wall overview is one sheet of the screen, not of a page.
                    showLayers = false,
                    onShowLayers = { showLayers = it },
                    quantumBlocked = if (isActivePage) quantumWall?.blocked.orEmpty() else emptyMap(),
                    // By the page's own board: a list can mix boards, and the neighbour is half on screen.
                    wallPicture = remember(wall, pageState.climb, pageState.holds) {
                        wall?.picture(pageState.climb, pageState.holds, UnlitWallHold)
                    },
                    wallSaysSent = wall?.oneColour == true,
                    quantumColourModel = pageState.climb?.brand?.supportsIndependentClimbLayers == true &&
                        state.boardLayers.quantumSyncStatus ==
                        com.cruxcoach.android.ble.QuantumControllerSyncStatus.LIVE,
                    onFixBoardMismatch = { showMismatchPicker = true },
                    onBetaOpenFailed = {
                        shareScope.launch {
                            snackbarHostState.showSnackbar(resources.getString(R.string.beta_video_open_failed))
                        }
                    },
                )
            }
        } else {
            ClimbDetailPageContent(
                state = state,
                isSharingEnabled = isSharingEnabled,
                viewModel = viewModel,
                onNavigateBack = onNavigateBack,
                onNavigateToBugReport = onNavigateToBugReport,
                onNavigateToSetter = onNavigateToSetter,
                layerControlsAllowed = layerControlsAllowed,
                showLayers = false,
                onShowLayers = { showLayers = it },
                quantumBlocked = quantumWall?.blocked.orEmpty(),
                quantumColourModel = quantumWall?.live == true,
                wallPicture = remember(wall, state.climb, state.holds) { wall?.picture(state.climb, state.holds, UnlitWallHold) },
                wallSaysSent = wall?.oneColour == true,
                onFixBoardMismatch = { showMismatchPicker = true },
                onBetaOpenFailed = {
                    shareScope.launch {
                        snackbarHostState.showSnackbar(resources.getString(R.string.beta_video_open_failed))
                    }
                },
                modifier = Modifier.padding(padding)
            )
        }
    }
    } // TourHost
}

/**
 * The controller palette, named.
 *
 * Layer numbers are the redundant cue everywhere else on this screen, but
 * inside the colour picker itself there are no numbers — only four circles.
 * These are what a screen reader has to work with, and they are also why the
 * palette is exactly four: the six eWalls swatches collapse to four protocol
 * colours, so two of them would otherwise be unnameable duplicates.
 */
@StringRes
internal fun boardLayerColorName(@ColorInt color: Int): Int = when (color) {
    BoardLayerManager.LAYER_COLORS[0] -> R.string.board_layer_color_green
    BoardLayerManager.LAYER_COLORS[1] -> R.string.board_layer_color_cyan
    BoardLayerManager.LAYER_COLORS[2] -> R.string.board_layer_color_magenta
    BoardLayerManager.LAYER_COLORS[3] -> R.string.board_layer_color_yellow
    WallClimbColor.BLUE.argb -> R.string.board_layer_color_blue
    WallClimbColor.RED.argb -> R.string.board_layer_color_red
    WallClimbPages.ALONE -> R.string.wall_climb_role_colors
    else -> R.string.board_layer_custom_color
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BoardLayerSheet(
    state: ClimbDetailState,
    onDismiss: () -> Unit,
    onSelectSlot: (Int) -> Unit,
    onSelectColor: (Int) -> Unit,
    onSelectSuggestion: (Int, Int) -> Unit,
    onAssignCurrent: () -> Unit,
    onSendSlot: (Int) -> Unit,
    onSendAll: () -> Unit,
    onCancelReplacement: (Int) -> Unit,
    onRemove: (Int) -> Unit,
    onTurnOffRoute: (Int) -> Unit,
    onAddCurrent: () -> Unit,
    onTurnOffOwn: () -> Unit,
    onClearWall: () -> Unit,
    controlsAllowed: Boolean,
) {
    // The four numbered layers with colours and staged plans are for arranging
    // several routes by hand. Most climbers never need them: closed by default.
    var planLayers by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            BoardWallList(
                state = state,
                onTurnOffRoute = onTurnOffRoute,
                onAddCurrent = onAddCurrent,
                onTurnOffOwn = onTurnOffOwn,
                onClearWall = onClearWall,
                controlsAllowed = controlsAllowed,
            )
            TextButton(
                onClick = { planLayers = !planLayers },
                // The rare way: it must not look like the next thing to tap.
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
                modifier = Modifier.testTag("quantum_wall_plan_layers"),
            ) {
                Text(stringResource(R.string.quantum_wall_plan_layers))
                Icon(
                    if (planLayers) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                )
            }
            if (planLayers) BoardLayerRack(
                state = state,
                onSelectSlot = onSelectSlot,
                onSelectColor = onSelectColor,
                onSelectSuggestion = onSelectSuggestion,
                onAssignCurrent = onAssignCurrent,
                onSendSlot = onSendSlot,
                onSendAll = onSendAll,
                onCancelReplacement = onCancelReplacement,
                onRemove = onRemove,
                controlsAllowed = controlsAllowed,
            )
            Spacer(Modifier.height(24.dp))
        }
    }
}

/**
 * The four controller colours, as a choice somebody can actually make.
 *
 * A swatch is a colour and nothing else: without semantics it reaches a screen
 * reader as four identical unlabelled buttons, and the layer numbers that carry
 * the redundancy everywhere else on this screen are not in here. So each one
 * carries its name, whether it is the current choice, and — when it is already
 * on the wall under somebody else's layer — why it cannot be picked, rather
 * than just going quiet on tap.
 */
@Composable
internal fun BoardLayerColorPicker(
    selectedColor: Int?,
    unavailableColors: Set<Int>,
    onSelectColor: (Int) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().testTag("board_layer_color_picker"),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        BoardLayerManager.LAYER_COLORS.forEachIndexed { index, color ->
            val available = color !in unavailableColors
            val name = stringResource(boardLayerColorName(color))
            val takenName = stringResource(R.string.board_layer_color_unavailable, name)
            Surface(
                onClick = { if (available) onSelectColor(color) },
                enabled = available,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("board_layer_color_$index")
                    .semantics {
                        role = Role.RadioButton
                        selected = selectedColor == color
                        contentDescription = if (available) name else takenName
                    },
                shape = CircleShape,
                color = Color(color).copy(alpha = if (available) 1f else 0.22f),
                border = if (selectedColor == color) {
                    androidx.compose.foundation.BorderStroke(3.dp, MaterialTheme.colorScheme.onSurface)
                } else null,
            ) {}
        }
    }
}

@Composable
private fun BoardLayerRack(
    state: ClimbDetailState,
    /** Shared/joinable sessions own wall mutations. A private local playlist
     * may use these controls because it never exposes a joinable queue. */
    onSelectSlot: (Int) -> Unit,
    onSelectColor: (Int) -> Unit,
    onSelectSuggestion: (Int, Int) -> Unit,
    onAssignCurrent: () -> Unit,
    onSendSlot: (Int) -> Unit,
    onSendAll: () -> Unit,
    onCancelReplacement: (Int) -> Unit,
    onRemove: (Int) -> Unit,
    controlsAllowed: Boolean,
) {
    val maxLayers = BoardBrand.QUANTUM.maxSimultaneousClimbs
    val ownBySlot = state.boardLayers.layers.associateBy { it.slot }
    val summary = QuantumLayerUiPolicy.summarize(
        state = state.boardLayers,
        currentClimbUuid = state.climb?.uuid,
        currentPlacements = state.holds.mapTo(HashSet()) { it.placementId },
        maxLayers = maxLayers,
    )
    val uiBySlot = summary.slots.associateBy { it.slot }
    val currentLayer = state.climb?.uuid?.let { uuid ->
        state.boardLayers.layers.firstOrNull { it.climbUuid == uuid }
    }
    val explicitSlot = state.selectedBoardLayerSlot?.takeIf { it in 0 until maxLayers }
    val selectedSlot = explicitSlot
        ?: currentLayer?.slot
    val selectedLayer = selectedSlot?.let(ownBySlot::get)
    val currentClimbAlreadyOnAnotherLayer = currentLayer != null &&
        selectedSlot != null && currentLayer.slot != selectedSlot
    val selectedColor = state.selectedBoardLayerColor
        ?: selectedLayer?.color
        ?: selectedSlot?.let { BoardLayerManager.LAYER_COLORS[it] }
    val layerAssessment = BoardLayerConflictPolicy.assess(
        candidate = state.holds,
        activeLayers = state.boardLayers.layers,
        externalLayers = state.boardLayers.externalLayers,
        replacingSlot = selectedSlot,
    )
    val sharedHoldCount = QuantumLayerUiPolicy.knownSharedHoldCount(
        state = state.boardLayers,
        candidate = state.holds.mapTo(HashSet()) { it.placementId },
        replacingSlot = selectedSlot,
    )
    val colorsOnOtherLayers = state.boardLayers.reservedLayerColors(selectedSlot)
    val selectedColorConflict = selectedColor != null && selectedColor in colorsOnOtherLayers
    val connected = state.ble.connectionState == ConnectionState.CONNECTED
    val sendAllBlock = summary.sendAllBlock

    Card(
        modifier = Modifier.fillMaxWidth().testTag("board_layer_rack"),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        ),
        shape = RoundedCornerShape(16.dp),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(
                        stringResource(R.string.board_layers_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        stringResource(
                            R.string.board_layers_occupied,
                            state.boardLayers.occupiedCount,
                            maxLayers,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (state.boardLayers.externalLayers.isNotEmpty()) {
                    AssistChip(
                        onClick = {},
                        enabled = false,
                        label = {
                            Text(stringResource(
                                R.string.board_layers_external,
                                state.boardLayers.externalLayers.size,
                            ))
                        },
                    )
                }
            }

            if (!controlsAllowed) {
                Text(
                    stringResource(R.string.board_layer_group_owns_board),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("board_layer_controls_blocked"),
                )
            }

            val suggestedSlot = summary.suggestedSlot
            val suggestedColor = summary.suggestedColor
            if (suggestedSlot != null && suggestedColor != null) {
                val colorName = stringResource(boardLayerColorName(suggestedColor))
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = SuccessGreen.copy(alpha = 0.12f),
                    border = androidx.compose.foundation.BorderStroke(
                        1.dp, SuccessGreen.copy(alpha = 0.55f),
                    ),
                    modifier = Modifier.fillMaxWidth().testTag("quantum_layer_suggestion"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                stringResource(
                                    R.string.quantum_layer_suggestion,
                                    suggestedSlot + 1,
                                    colorName,
                                ),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                stringResource(
                                    if (summary.suggestionUsesExistingSlot) {
                                        R.string.quantum_layer_suggestion_existing_reason
                                    } else if (summary.suggestionReplacesOwnLayer) {
                                        R.string.quantum_layer_suggestion_replace_reason
                                    } else {
                                        R.string.quantum_layer_suggestion_reason
                                    },
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (selectedSlot != suggestedSlot || selectedColor != suggestedColor) {
                            TextButton(
                                onClick = { onSelectSuggestion(suggestedSlot, suggestedColor) },
                                enabled = controlsAllowed && !state.ble.isSending,
                                modifier = Modifier.testTag("quantum_layer_select_suggestion"),
                                colors = ButtonDefaults.textButtonColors(
                                    contentColor = CruxCoachDesign.colors.onPositiveContainer,
                                ),
                            ) {
                                Text(stringResource(R.string.quantum_layer_select_suggestion))
                            }
                        }
                    }
                }
            }
            summary.suggestionBlock?.let { block ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = WarningYellow.copy(alpha = 0.12f),
                    border = androidx.compose.foundation.BorderStroke(
                        1.dp, WarningYellow.copy(alpha = 0.55f),
                    ),
                    modifier = Modifier.fillMaxWidth().testTag("quantum_layer_suggestion_blocked"),
                ) {
                    Text(
                        stringResource(quantumLayerSuggestionBlockResource(block)),
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (summary.unplacedExternalLayers.isNotEmpty()) {
                Text(
                    stringResource(R.string.quantum_layer_foreign_title),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    stringResource(R.string.board_layers_external_explanation),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                summary.unplacedExternalLayers.forEachIndexed { index, external ->
                    val colorName = stringResource(boardLayerColorName(external.color))
                    val routeLabel = external.climbName ?: external.routeUuid.take(8)
                    val foreignDescription = if (external.holds != null) {
                        stringResource(
                            R.string.quantum_layer_foreign_known,
                            routeLabel,
                            colorName,
                        )
                    } else {
                        stringResource(
                            R.string.quantum_layer_foreign_unknown,
                            routeLabel,
                            colorName,
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(10.dp))
                            .padding(horizontal = 10.dp, vertical = 7.dp)
                            .clearAndSetSemantics { contentDescription = foreignDescription },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(Modifier.size(16.dp).background(Color(external.color), CircleShape))
                        Text(
                            stringResource(R.string.board_layer_external_player, index + 1),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            if (external.holds != null) routeLabel else stringResource(
                                R.string.quantum_layer_unknown_route,
                                routeLabel,
                            ),
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // A layer with two 48dp actions cannot share half a compact
                // phone row without collapsing its climb/status text. Four
                // full-width rows remain compact vertically and readable down
                // to the narrowest supported width.
                for (slot in 0 until maxLayers) {
                            val layer = ownBySlot[slot]
                            val slotUi = requireNotNull(uiBySlot[slot])
                            val external = slotUi.externalLayer
                            val selected = slot == selectedSlot
                            val statusLabel = stringResource(
                                quantumLayerStatusResource(slotUi.visualState),
                            )
                            val plannedColorName = layer?.color?.let {
                                stringResource(boardLayerColorName(it))
                            }
                            val liveColorName = layer?.confirmedColor?.let {
                                stringResource(boardLayerColorName(it))
                            }
                            val externalColorName = external?.color?.let {
                                stringResource(boardLayerColorName(it))
                            }
                            val slotDescription = buildString {
                                append(stringResource(R.string.board_layer_number, slot + 1))
                                append(": ")
                                append(statusLabel)
                                if (slotUi.visualState in setOf(
                                        QuantumLayerVisualState.REPLACING,
                                        QuantumLayerVisualState.FAILED,
                                    )
                                ) {
                                    plannedColorName?.let {
                                        append(", ")
                                        append(stringResource(R.string.quantum_layer_planned_color, it))
                                    }
                                } else {
                                    (liveColorName ?: plannedColorName)?.let {
                                        append(", ")
                                        append(it)
                                    }
                                }
                                (layer?.climbName ?: external?.climbName ?: external?.routeUuid?.take(8))
                                    ?.let { append(", "); append(it) }
                                externalColorName?.let { append(", "); append(it) }
                                if (layer?.confirmedRouteUuid != null &&
                                    slotUi.visualState in setOf(
                                        QuantumLayerVisualState.REPLACING,
                                        QuantumLayerVisualState.FAILED,
                                    )
                                ) {
                                    append(". ")
                                    val confirmedName = layer.confirmedClimbName
                                        ?: layer.confirmedRouteUuid.take(8)
                                    append(
                                        if (liveColorName != null) {
                                            stringResource(
                                                R.string.quantum_layer_confirmed_previous_with_color,
                                                confirmedName,
                                                liveColorName,
                                            )
                                        } else {
                                            stringResource(
                                                R.string.quantum_layer_confirmed_previous,
                                                confirmedName,
                                            )
                                        },
                                    )
                                }
                            }
                            Surface(
                                onClick = { onSelectSlot(slot) },
                                enabled = controlsAllowed && external == null,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("board_layer_slot_${slot + 1}")
                                    .semantics {
                                        role = Role.RadioButton
                                        this.selected = selected
                                        contentDescription = slotDescription
                                    },
                                shape = RoundedCornerShape(12.dp),
                                // Opaque, so the coloured status line keeps its contrast when selected.
                                color = if (selected) {
                                    CruxCoachDesign.colors.brandAccentContainer
                                } else MaterialTheme.colorScheme.surface,
                                border = androidx.compose.foundation.BorderStroke(
                                    if (selected) 2.dp else 1.dp,
                                    if (selected) OrangeAccent else MaterialTheme.colorScheme.outlineVariant,
                                ),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
                                        val showLiveColor = layer?.confirmedColor != null &&
                                            slotUi.visualState in setOf(
                                                QuantumLayerVisualState.REPLACING,
                                                QuantumLayerVisualState.FAILED,
                                            )
                                        Box(
                                            Modifier
                                                .size(if (showLiveColor) 13.dp else 16.dp)
                                                .align(if (showLiveColor) Alignment.TopStart else Alignment.Center)
                                                .background(
                                                    color = (layer?.color ?: external?.color)?.let(::Color)
                                                        ?: MaterialTheme.colorScheme.outlineVariant,
                                                    shape = CircleShape,
                                                ),
                                        )
                                        if (showLiveColor) {
                                            Box(
                                                Modifier
                                                    .size(9.dp)
                                                    .align(Alignment.BottomEnd)
                                                    .background(
                                                        Color(requireNotNull(layer?.confirmedColor)),
                                                        CircleShape,
                                                    ),
                                            )
                                        }
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            stringResource(R.string.board_layer_number, slot + 1),
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold,
                                        )
                                        Text(
                                            layer?.climbName ?: external?.climbName
                                                ?: external?.routeUuid?.take(8)
                                                ?: stringResource(R.string.board_layer_empty),
                                            style = MaterialTheme.typography.labelSmall,
                                            maxLines = 1,
                                        )
                                        if (layer != null || external != null) {
                                            Text(
                                                statusLabel,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = when (slotUi.visualState) {
                                                    QuantumLayerVisualState.ON_BOARD,
                                                    QuantumLayerVisualState.SENT -> SuccessGreen
                                                    QuantumLayerVisualState.FAILED -> ErrorRed
                                                    QuantumLayerVisualState.UNKNOWN -> WarningYellow
                                                    else -> if (selected) {
                                                        CruxCoachDesign.colors.onBrandAccentContainer
                                                    } else OrangeAccent
                                                },
                                            )
                                            if (layer != null && layer.confirmedRouteUuid != null &&
                                                slotUi.visualState in setOf(
                                                    QuantumLayerVisualState.REPLACING,
                                                    QuantumLayerVisualState.FAILED,
                                                )
                                            ) {
                                                plannedColorName?.let {
                                                    Text(
                                                        stringResource(
                                                            R.string.quantum_layer_planned_color,
                                                            it,
                                                        ),
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        maxLines = 1,
                                                    )
                                                }
                                                Text(
                                                    if (liveColorName != null) {
                                                        stringResource(
                                                            R.string.quantum_layer_confirmed_previous_with_color,
                                                            layer.confirmedClimbName
                                                                ?: layer.confirmedRouteUuid.take(8),
                                                            liveColorName,
                                                        )
                                                    } else {
                                                        stringResource(
                                                            R.string.quantum_layer_confirmed_previous,
                                                            layer.confirmedClimbName
                                                                ?: layer.confirmedRouteUuid.take(8),
                                                        )
                                                    },
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                )
                                            }
                                        }
                                    }
                                    if (layer != null) {
                                        IconButton(
                                            onClick = { onSendSlot(slot) },
                                            enabled = controlsAllowed && connected && !state.ble.isSending &&
                                                (layer.confirmedRouteUuid != null ||
                                                    state.boardLayers.occupiedCount < maxLayers),
                                            modifier = Modifier
                                                .size(48.dp)
                                                .testTag("board_layer_send_${slot + 1}"),
                                        ) {
                                            Icon(
                                                Icons.Default.Lightbulb,
                                                contentDescription = stringResource(
                                                    R.string.board_layer_send_one,
                                                    slot + 1,
                                                ),
                                                tint = if (layer.status == BoardLayerStatus.CONFIRMED) {
                                                    SuccessGreen
                                                } else OrangeAccent,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                        IconButton(
                                            onClick = { onRemove(slot) },
                                            // Dropping a preview is local.
                                            // Dropping a live layer is a
                                            // TURN_OFF_USER on the wall.
                                            enabled = controlsAllowed && !state.ble.isSending,
                                            modifier = Modifier
                                                .size(48.dp)
                                                .testTag("board_layer_remove_${slot + 1}"),
                                        ) {
                                            Icon(
                                                Icons.Default.Delete,
                                                contentDescription = stringResource(
                                                    if (layer.confirmedRouteUuid != null) {
                                                        R.string.quantum_layer_remove_live_one
                                                    } else {
                                                        R.string.quantum_layer_remove_plan_one
                                                    },
                                                    slot + 1,
                                                ),
                                                modifier = Modifier.size(17.dp),
                                            )
                                        }
                                    }
                                }
                            }
                }
            }

            if (selectedSlot == null) {
                Text(
                    stringResource(R.string.board_layer_select_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            selectedSlot?.let { slot ->
                Text(
                    stringResource(R.string.board_layer_color),
                    style = MaterialTheme.typography.labelMedium,
                )
                BoardLayerColorPicker(
                    selectedColor = selectedColor,
                    unavailableColors = state.boardLayers.reservedLayerColors(selectedSlot),
                    onSelectColor = onSelectColor,
                )
                OutlinedButton(
                    onClick = onAssignCurrent,
                    enabled = controlsAllowed && !state.ble.isSending && !selectedColorConflict &&
                        !currentClimbAlreadyOnAnotherLayer,
                    modifier = Modifier.fillMaxWidth().testTag("board_layer_assign_current"),
                ) {
                    Icon(Icons.Default.Check, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        stringResource(
                            if (selectedLayer?.climbUuid == state.climb?.uuid) {
                                R.string.board_layer_update_current
                            } else if (selectedLayer != null) {
                                R.string.board_layer_replace_current
                            } else {
                                R.string.board_layer_add_current
                            },
                            slot + 1,
                        ),
                    )
                }
                if (currentClimbAlreadyOnAnotherLayer) {
                    Text(
                        stringResource(
                            R.string.quantum_layer_already_assigned,
                            requireNotNull(currentLayer).slot + 1,
                        ),
                        color = WarningYellow,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag("quantum_layer_already_assigned"),
                    )
                }
                val hasSelectedReplacementPlan = selectedLayer?.confirmedRouteUuid != null &&
                    (!selectedLayer.confirmedRouteUuid.equals(selectedLayer.routeUuid, ignoreCase = true) ||
                        selectedLayer.confirmedColor != selectedLayer.color)
                if (hasSelectedReplacementPlan) {
                    OutlinedButton(
                        onClick = { onCancelReplacement(slot) },
                        enabled = controlsAllowed && !state.ble.isSending,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("board_layer_cancel_replacement_${slot + 1}"),
                    ) {
                        Icon(Icons.Default.Close, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.quantum_layer_cancel_replacement, slot + 1))
                    }
                }
                if (sharedHoldCount > 0) {
                    Text(
                        stringResource(R.string.board_layer_preview_overlap_warning, sharedHoldCount),
                        color = WarningYellow,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (selectedColorConflict) {
                    Text(
                        stringResource(R.string.board_layer_error_color_taken),
                        color = ErrorRed,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (layerAssessment.unknownLayerCount > 0) {
                    Text(
                        stringResource(R.string.board_layer_error_external_unknown),
                        color = WarningYellow,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }

            Button(
                onClick = onSendAll,
                enabled = controlsAllowed && connected && !state.ble.isSending &&
                    state.boardLayers.layers.isNotEmpty() && sendAllBlock == null,
                modifier = Modifier.fillMaxWidth().testTag("board_layer_send_all"),
            ) {
                Icon(Icons.Default.Lightbulb, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.board_layer_send_all))
            }
            if (sendAllBlock != null) {
                Text(
                    stringResource(quantumLayerSuggestionBlockResource(sendAllBlock)),
                    color = ErrorRed,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("board_layer_send_all_blocked"),
                )
            }
        }
    }
}

/** Refusals another climber's route causes; clearing the wall removes their reason. */
private val foreignRouteBlockErrors = setOf(
    R.string.board_layer_error_shared_hold_other_app,
    R.string.board_layer_error_external_unknown,
    R.string.board_layer_error_board_full,
)

/**
 * What is lit on the wall, as a list: a dot in the route's colour, its name,
 * and for this phone's routes an off switch. Under it the three things a
 * climber does to the wall as a whole: light the climb on the page next to
 * the lit one, turn off all own routes, clear the wall. Clearing is the one
 * action that turns off other climbers' routes; the caller asks before it runs.
 */
@Composable
private fun BoardWallList(
    state: ClimbDetailState,
    onTurnOffRoute: (Int) -> Unit,
    onAddCurrent: () -> Unit,
    onTurnOffOwn: () -> Unit,
    onClearWall: () -> Unit,
    controlsAllowed: Boolean,
) {
    val routes = QuantumLayerUiPolicy.wallRoutes(state.boardLayers, state.climb?.uuid)
    val enabled = controlsAllowed && !state.ble.isSending &&
        state.ble.connectionState == ConnectionState.CONNECTED
    val unnamed = stringResource(R.string.quantum_wall_route_unnamed)
    val ownLit = routes.count { it.own }
    val others = routes.size - ownLit
    Column(
        modifier = Modifier.fillMaxWidth().testTag("quantum_wall_list"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            stringResource(R.string.quantum_wall_title_short),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
        )
        if (routes.isEmpty()) {
            Text(
                stringResource(R.string.quantum_wall_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        routes.forEach { route ->
            val name = route.name ?: unnamed
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(14.dp).background(Color(route.color), CircleShape))
                Spacer(Modifier.width(12.dp))
                Text(
                    name,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (route.current) FontWeight.Bold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val slot = route.slot
                if (route.own && slot != null) {
                    IconButton(
                        onClick = { onTurnOffRoute(slot) },
                        enabled = enabled,
                        modifier = Modifier.testTag("quantum_wall_route_off_${slot + 1}"),
                    ) {
                        Icon(
                            Icons.Default.PowerSettingsNew,
                            contentDescription = stringResource(R.string.cd_quantum_wall_route_off, name),
                        )
                    }
                } else {
                    Icon(
                        Icons.Default.Person,
                        contentDescription = stringResource(R.string.cd_quantum_wall_other),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 12.dp).size(24.dp),
                    )
                }
            }
        }
        // A second route of this phone next to the lit one; the lamp alone replaces it.
        if (ownLit in 1 until BoardLayerManager.MAX_LAYER_IDENTITIES && routes.none { it.current } &&
            state.holds.isNotEmpty()
        ) {
            OutlinedButton(
                onClick = onAddCurrent,
                enabled = enabled,
                modifier = Modifier.fillMaxWidth().testTag("quantum_wall_add_current"),
            ) {
                Icon(Icons.Default.Add, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.quantum_wall_add_current))
            }
        }
        if (ownLit >= 2 || others > 0) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (ownLit >= 2) {
                    OutlinedButton(
                        onClick = onTurnOffOwn,
                        enabled = enabled,
                        modifier = Modifier.weight(1f).testTag("quantum_wall_turn_off_own"),
                    ) { Text(stringResource(R.string.quantum_wall_turn_off_own)) }
                }
                if (others > 0) {
                    TextButton(
                        onClick = onClearWall,
                        enabled = enabled,
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.weight(1f).testTag("quantum_wall_clear"),
                    ) { Text(stringResource(R.string.quantum_wall_clear)) }
                }
            }
        }
    }
}

/** Lightweight per-page content — no Scaffold, no TopAppBar, no banners, no BleVM. */
@Composable
private fun ClimbDetailPageContent(
    state: ClimbDetailState,
    isSharingEnabled: Boolean,
    /** A group is on this board, so its shared list owns the wall. */
    viewModel: BoardClimbDetailViewModel,
    onNavigateBack: () -> Unit,
    onNavigateToBugReport: (title: String, description: String) -> Unit = { _, _ -> },
    onNavigateToSetter: (pubkey: String) -> Unit = {},
    layerControlsAllowed: Boolean,
    /** The rack sheet is open for this page; the screen owns it so its menu can open it too. */
    showLayers: Boolean,
    onShowLayers: (Boolean) -> Unit,
    onFixBoardMismatch: () -> Unit,
    onBetaOpenFailed: () -> Unit,
    /** Holds of this climb that another lit route holds, with that route's colour. */
    quantumBlocked: Map<Int, Int> = emptyMap(),
    /** The wall's routes are read live: colour in the picture means "lit". */
    quantumColourModel: Boolean = false,
    /** Several climbs are lit, or the plus is on: this climb and the others, each in one colour. */
    wallPicture: WallPicture? = null,
    /** The lamp and the dots say what is lit; the line "sent" would only move the picture. */
    wallSaysSent: Boolean = false,
    modifier: Modifier = Modifier
) {
    val climbBugReportTitle = stringResource(R.string.error_bug_report_climb_title)
    val bleBugReportTitle = stringResource(R.string.error_bug_report_ble_title)
    var showDetails by remember { mutableStateOf(false) }
    var confirmClearWall by remember { mutableStateOf(false) }
    var betaVideosExpanded by remember(state.climb?.uuid) { mutableStateOf(false) }
    var pendingLiveLayerRemoval by remember { mutableStateOf<BoardClimbLayer?>(null) }
    val quantumMarkedRoute by viewModel.quantumMarkedRoute.collectAsStateWithLifecycle()
    LaunchedEffect(state.personalNoteDraft, showDetails, state.climb?.uuid) {
        if (showDetails && state.personalNoteDraft.trim() != state.personalNote) {
            delay(700)
            viewModel.savePersonalNote(state.personalNoteDraft)
        }
    }
    val closeDetails = {
        if (state.personalNoteDraft.trim() != state.personalNote) {
            viewModel.savePersonalNote(state.personalNoteDraft)
        }
        showDetails = false
    }
    state.climb?.takeIf { showDetails }?.let {
        ClimbDetailInfoSheet(
            state = state,
            isSharingEnabled = isSharingEnabled,
            onDismiss = closeDetails,
            onAngleSelected = {
                closeDetails()
                viewModel.onAngleSelected(it)
            },
            onEditAscent = {
                closeDetails()
                viewModel.editAscent(it)
            },
            onDeleteAscent = {
                closeDetails()
                viewModel.requestDeleteAscent(it.uuid)
            },
            noteDraft = state.personalNoteDraft,
            onNoteChanged = viewModel::updatePersonalNoteDraft,
            onRetryNote = { viewModel.savePersonalNote(state.personalNoteDraft) },
        )
    }
    pendingLiveLayerRemoval?.let { layer ->
        AlertDialog(
            onDismissRequest = { pendingLiveLayerRemoval = null },
            title = { Text(stringResource(R.string.quantum_layer_remove_live_title)) },
            text = {
                Text(stringResource(R.string.quantum_layer_remove_live_body, layer.slot + 1))
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingLiveLayerRemoval = null
                        viewModel.removeBoardLayer(layer.slot)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("quantum_layer_remove_live_confirm"),
                ) { Text(stringResource(R.string.quantum_layer_remove_live_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingLiveLayerRemoval = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
    // A board that holds four climbs at once needs four climbs' worth of
    // controls, and the screen's whole point is that the wall gets the space.
    // So the rack is a sheet, like the other two board surfaces on this screen.
    if (confirmClearWall) {
        val others = state.boardLayers.externalLayers.size
        AlertDialog(
            onDismissRequest = { confirmClearWall = false },
            title = { Text(stringResource(R.string.quantum_wall_clear_title)) },
            text = {
                Text(
                    if (others > 0) pluralStringResource(R.plurals.quantum_wall_clear_body, others, others)
                    else stringResource(R.string.quantum_wall_clear_body_own),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmClearWall = false
                        onShowLayers(false)
                        viewModel.clearBoardWall()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("quantum_wall_clear_confirm"),
                ) { Text(stringResource(R.string.quantum_wall_clear_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearWall = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
    if (showLayers && state.climb?.brand?.supportsIndependentClimbLayers == true) {
        BoardLayerSheet(
            state = state,
            onDismiss = { onShowLayers(false) },
            onSelectSlot = viewModel::selectBoardLayer,
            onSelectColor = viewModel::selectBoardLayerColor,
            onSelectSuggestion = viewModel::selectSuggestedBoardLayer,
            onAssignCurrent = viewModel::assignCurrentToBoardLayer,
            onSendSlot = viewModel::sendBoardLayer,
            onSendAll = viewModel::sendAllBoardLayers,
            onCancelReplacement = viewModel::cancelBoardLayerReplacement,
            onRemove = { slot ->
                val layer = state.boardLayers.layers.firstOrNull { it.slot == slot }
                if (layer?.confirmedRouteUuid != null) pendingLiveLayerRemoval = layer
                else viewModel.removeBoardLayer(slot)
            },
            onTurnOffRoute = viewModel::removeBoardLayer,
            onAddCurrent = {
                onShowLayers(false)
                viewModel.lightAsExtraRoute()
            },
            onTurnOffOwn = viewModel::turnOffOwnBoardLayers,
            onClearWall = { confirmClearWall = true },
            controlsAllowed = layerControlsAllowed,
        )
    }
    when {
        state.isLoading -> {
            Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = OrangeAccent)
            }
        }
        state.logbookOnly != null -> {
            LogbookOnlyClimbContent(
                logbookOnly = state.logbookOnly!!,
                gradeScale = state.gradeScale,
                modifier = modifier
            )
        }
        state.error != null -> {
            Box(modifier = modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
                com.cruxcoach.android.ui.common.ErrorCard(
                    error = state.error ?: stringResource(R.string.board_detail_error),
                    onDismiss = { viewModel.clearError() },
                    onReportBug = {
                        onNavigateToBugReport(
                            climbBugReportTitle,
                            state.error ?: ""
                        )
                        viewModel.clearError()
                    }
                )
            }
        }
        state.climb != null -> {
            val climb = state.climb!!
            Column(
                modifier = modifier
                    .fillMaxSize()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CompactClimbOverview(
                    state = state,
                    onShowDetails = { showDetails = true },
                    onShowBetaVideos = { betaVideosExpanded = true },
                    onAngleSelected = viewModel::onAngleSelected,
                    onNavigateToSetter = onNavigateToSetter,
                    isSharingEnabled = isSharingEnabled,
                )

                if (state.betaLinks.isNotEmpty()) {
                    BetaVideoSheet(
                        links = state.betaLinks,
                        selectedAngle = state.angle,
                        climbName = climb.name,
                        expanded = betaVideosExpanded,
                        onToggle = { betaVideosExpanded = !betaVideosExpanded },
                        onOpenFailed = onBetaOpenFailed,
                    )
                }

                // Board visualization (Climbdex-style) with countdown overlay.
                // FEAT-027: MoonBoard climbs render the climb's `frames` over
                // the real board image when one is bundled for the variant,
                // falling back to a procedural 11x18 grid otherwise; Kilter
                // climbs keep the photo-backed Aurora renderer.
                Box(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    if (climb.brand == BoardBrand.MOONBOARD) {
                        MoonBoardVisualization(
                            frames = climb.frames,
                            assetState = rememberMoonBoardAsset(climb.layoutId),
                            variant = MoonBoardVariant.fromLayoutId(climb.layoutId),
                            wall = wallPicture,
                            modifier = Modifier
                                .testTag("boarddetail_visualization")
                        )
                    } else {
                        KilterBoardVisualization(
                            holds = state.holds,
                            placements = state.placements,
                            boardSize = state.boardSize,
                            boardImages = state.boardImages,
                            // FEAT-031: Aurora boards draw their own per-board
                            // colours; Kilter keeps the user's configured palette.
                            ledColors = if (climb.brand == BoardBrand.KILTER) state.ledColors
                                        else LedHoldColors.standardFor(climb.brand),
                            previewMode = state.playback.showPreview,
                            currentFrameHolds = if (state.playback.showPreview && state.playback.isRoute) {
                                state.playback.allFrames.getOrElse(state.playback.currentFrameIndex) { emptyList() }
                            } else null,
                            projectionLayers = if (climb.brand == BoardBrand.QUANTUM) {
                                state.boardLayers.layers
                            } else emptyList(),
                            // Other apps' routes are part of what the wall shows too.
                            externalProjectionLayers = if (climb.brand == BoardBrand.QUANTUM) {
                                state.boardLayers.externalLayers
                            } else emptyList(),
                            // Start white and finish red while the wall shows them so.
                            markedProjectionRouteUuid = if (climb.brand == BoardBrand.QUANTUM) {
                                quantumMarkedRoute.routeOn(state.boardLayers.board)
                            } else null,
                            // The wall shows a route in one colour once a second
                            // one is lit; the picture still says where it starts and tops.
                            holdLabels = if (climb.brand == BoardBrand.QUANTUM || wallPicture != null) {
                                startFinishHoldLabels(state.holds)
                            } else emptyMap(),
                            blockedPlacements = wallPicture?.blocked ?: quantumBlocked,
                            unlitHoldColor = wallPicture?.ownColor ?: UnlitWallHold.takeIf { quantumColourModel },
                            litHolds = wallPicture?.otherHolds.orEmpty(),
                            litFeet = wallPicture?.otherFeet.orEmpty(),
                            modifier = Modifier
                                .testTag("boarddetail_visualization")
                        )
                    }
                    // Countdown overlay
                    if (state.playback.countdownSeconds > 0) {
                        Box(
                            modifier = Modifier
                                .matchParentSize()
                                .background(Color.Black.copy(alpha = 0.6f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                "${state.playback.countdownSeconds}",
                                style = MaterialTheme.typography.displayLarge,
                                fontWeight = FontWeight.Bold,
                                color = OrangeAccent
                            )
                        }
                    }
                }

                // Route playback controls
                if (state.playback.isRoute) {
                    RoutePlaybackControls(state = state, viewModel = viewModel)
                }

                // Compact BLE send status. On a board with several layers the
                // lamp itself says "sending" and "lit" (it turns into the off
                // switch in the route's colour), so only a refusal gets a line
                // there: a line that came and went with every swipe made the
                // wall jump.
                val lampShowsSendState = climb.brand.supportsIndependentClimbLayers || wallSaysSent
                if (state.ble.error != null ||
                    (!lampShowsSendState && (state.ble.isSending || state.ble.success))
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        when {
                            state.ble.isSending -> {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    color = OrangeAccent,
                                    strokeWidth = 2.dp
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.board_detail_sending), style = MaterialTheme.typography.bodySmall, color = OrangeAccent)
                            }
                            state.ble.success -> {
                                Icon(Icons.Default.BluetoothConnected, contentDescription = null, modifier = Modifier.size(14.dp), tint = SuccessGreen)
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(stringResource(R.string.board_detail_sent), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold, color = SuccessGreen)
                                // Non-blocking warning: send went through, but some
                                // holds had no LED on the configured board size.
                                state.ble.warning?.let { warningRes ->
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        stringResource(warningRes),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = WarningYellow
                                    )
                                }
                            }
                            state.ble.error != null -> {
                                val bleErrorText = stringResource(state.ble.error)
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            bleErrorText,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = ErrorRed,
                                            modifier = Modifier.weight(1f).clickable {
                                                onNavigateToBugReport(
                                                    bleBugReportTitle,
                                                    bleErrorText
                                                )
                                            }
                                        )
                                        // Another climber's route is in the way. It may
                                        // have been left behind; then the wall can be cleared.
                                        if (layerControlsAllowed && state.boardLayers.externalLayers.isNotEmpty() &&
                                            state.ble.error in foreignRouteBlockErrors
                                        ) {
                                            TextButton(
                                                onClick = { confirmClearWall = true },
                                                modifier = Modifier.testTag("boarddetail_clear_wall"),
                                            ) { Text(stringResource(R.string.quantum_wall_clear)) }
                                        }
                                    }
                                    state.ble.mismatch?.let { mismatch ->
                                        BoardMismatchFixAction(
                                            mismatch = mismatch,
                                            onOpenPicker = { onFixBoardMismatch() },
                                            compact = true,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

            }
        }
    }
}

internal fun openBetaLink(
    context: android.content.Context,
    link: ClimbBetaLink,
): Boolean {
    return betaLinkIntents(link).any { intent ->
        try {
            context.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }
}

internal fun betaLinkIntents(link: ClimbBetaLink): List<Intent> {
    val uri = betaVideoUri(link.url) ?: return emptyList()
    val fallback = Intent(Intent.ACTION_VIEW, uri)
    return if (betaVideoProviderLabel(link) == "Instagram") {
        listOf(Intent(Intent.ACTION_VIEW, uri).setPackage("com.instagram.android"), fallback)
    } else listOf(fallback)
}

/**
 * The whole bottom of a climb page, in the order somebody needs it.
 *
 * Two rows at most: the group's list first when there is one, then the three
 * things this climber does with the climb in front of them. They are stacked
 * rather than merged because they answer different questions — "put this in
 * front of everybody" and "that burn just happened" — and a row that
 * sometimes means one and sometimes the other is a row nobody can use fast.
 */
@Composable
private fun BoardDetailBottomActions(
    state: ClimbDetailState,
    decision: BoardDeliveryDecision,
    hasDirectPayload: Boolean,
    /** A board group, or a shared session mid-join, owns delivery. */
    boardOwnedByOthers: Boolean,
    onAttempt: () -> Unit,
    onLight: () -> Unit,
    onTurnOff: () -> Unit,
    onConnectBoard: () -> Unit,
    onSend: () -> Unit,
    /** A board with several colours: what its lamp shows and does. */
    quantum: QuantumDockLamp? = null,
) {
    val climb = state.climb ?: return
    // This phone's route on the wall is the climb on the page: its lamp turns it off.
    val litLayer = if (climb.brand.supportsIndependentClimbLayers) {
        QuantumLayerUiPolicy.litLayerFor(state.boardLayers, climb.uuid)
    } else null
    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 8.dp,
        shadowElevation = 12.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            BoardDetailActionDock(
                loggingEnabled = !state.isLoading && !state.isQuickLogging,
                counts = remember(state.userAscents, state.angle) { climbLogCounts(state.userAscents, state.angle) },
                lamp = BoardDeliveryPolicy.lampMode(
                    decision = decision,
                    hasDirectPayload = hasDirectPayload,
                    boardConnected = state.ble.connectionState == ConnectionState.CONNECTED ||
                        state.ble.connectionState == ConnectionState.SENDING,
                    boardOwnedByOthers = boardOwnedByOthers,
                    countdownRunning = state.playback.countdownSeconds > 0,
                ),
                lightEnabled = !state.isLoading,
                lightInProgress = state.ble.isSending,
                litColor = litLayer?.let { it.confirmedColor ?: it.color },
                onAttempt = onAttempt,
                onLight = onLight,
                onTurnOff = onTurnOff,
                onConnectBoard = onConnectBoard,
                onSend = onSend,
                quantum = quantum,
            )
        }
    }
}

/**
 * One dock button's contents: the icon, and under it the word for what it does.
 *
 * The icons alone were a red cross, a lamp and a green tick, which is legible
 * once somebody has been told and ambiguous until then — a cross reads as
 * "cancel" at least as readily as "attempt". The label is the cheapest way to
 * say it, and it keeps all three buttons the same height whichever state the
 * middle one is in.
 */
@Composable
private fun DockButtonContent(
    icon: ImageVector,
    contentDescription: String,
    label: String,
    iconTint: Color = LocalContentColor.current,
    /** How often this button's log exists for the climb at the angle on screen. */
    countAtAngle: Int = 0,
    /** How often it exists at every angle. Shown after the word as "Top (3)" when both agree, as "Top (0 · 3)",
     *  this angle first, when they do not; nothing at zero. */
    count: Int = 0,
) {
    // Longest first. A narrow phone with a large font takes the next form that fits, never a cut one: both
    // numbers, then the one for this angle, then the word alone.
    val forms = when {
        count <= 0 -> listOf(label)
        countAtAngle == count -> listOf(stringResource(R.string.board_dock_label_count, label, count), label)
        else -> listOf(
            stringResource(R.string.board_dock_label_count_angle_total, label, countAtAngle, count),
            stringResource(R.string.board_dock_label_count, label, countAtAngle),
            label,
        )
    }
    // Two different numbers are read out in words, also when a shorter form hides the total.
    val countDescription = if (count > 0 && countAtAngle != count) {
        stringResource(R.string.cd_board_dock_count_angle_total, label, countAtAngle, count)
    } else null
    var formIndex by remember(forms) { mutableIntStateOf(0) }
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, contentDescription = contentDescription, tint = iconTint, modifier = Modifier.size(27.dp))
        Spacer(Modifier.height(1.dp))
        Text(
            forms[formIndex.coerceAtMost(forms.lastIndex)],
            modifier = if (countDescription != null) {
                Modifier.semantics { this.contentDescription = countDescription }
            } else Modifier,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false,
            onTextLayout = { if (it.hasVisualOverflow && formIndex < forms.lastIndex) formIndex++ },
        )
    }
}

private fun bleConnectedForWall(state: ClimbDetailState): Boolean =
    state.ble.connectionState == ConnectionState.CONNECTED || state.ble.connectionState == ConnectionState.SENDING

/** A hold of a climb that is not lit, on a wall where colour means "lit": light and colourless. */
private val UnlitWallHold = Color(0xFFE9ECF2)

@Composable
internal fun BoardDetailActionDock(
    loggingEnabled: Boolean,
    /** This climber's logged tries and tops of the climb, at the angle on screen and at every angle, in brackets
     *  on the two logging buttons. */
    counts: ClimbLogCounts,
    lamp: BoardDetailLampMode,
    lightEnabled: Boolean,
    lightInProgress: Boolean,
    /** The colour this climb is lit in on a board with several layers, when it
     *  is this phone's route there: the lamp then turns it off. */
    @ColorInt litColor: Int? = null,
    onAttempt: () -> Unit,
    onLight: () -> Unit,
    onTurnOff: () -> Unit = {},
    onConnectBoard: () -> Unit,
    onSend: () -> Unit,
    quantum: QuantumDockLamp? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        // The plus takes its room from the gaps, not from the two logging buttons.
        horizontalArrangement = Arrangement.spacedBy(if (quantum?.plusOffered == true) 8.dp else 12.dp),
    ) {
        Surface(
            onClick = onAttempt,
            enabled = loggingEnabled,
            modifier = Modifier
                .weight(1f)
                .height(64.dp)
                .testTag("boarddetail_quick_attempt").tourTarget(TourTarget.QUICK_ATTEMPT),
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
            border = androidx.compose.foundation.BorderStroke(1.dp, ErrorRed.copy(alpha = 0.42f)),
        ) {
            DockButtonContent(
                icon = Icons.Default.Close,
                contentDescription = stringResource(R.string.board_ascent_attempt),
                label = stringResource(R.string.board_dock_attempt),
                iconTint = ErrorRed,
                countAtAngle = counts.triesAtAngle,
                count = counts.tries,
            )
        }
        when (lamp) {
            BoardDetailLampMode.HIDDEN -> Unit
            BoardDetailLampMode.CONNECT -> Surface(
                onClick = onConnectBoard,
                enabled = lightEnabled,
                modifier = Modifier
                    .weight(1.12f)
                    .height(64.dp)
                    .testTag("boarddetail_connect_board_button").tourTarget(TourTarget.PROJECT),
                shape = RoundedCornerShape(18.dp),
                // Same treatment as the lamp: this is the primary action of
                // the dock whenever there is no board yet, and a grey control
                // between a red and an orange one read as the disabled one.
                // The icon carries the difference.
                color = OrangeAccent,
                contentColor = CruxCoachDesign.colors.onBrandAccent,
                shadowElevation = 4.dp,
            ) {
                DockButtonContent(
                    icon = Icons.Default.Bluetooth,
                    contentDescription = stringResource(R.string.cd_board_connect),
                    label = stringResource(R.string.board_dock_connect),
                )
            }
            BoardDetailLampMode.LIGHT,
            BoardDetailLampMode.SHARED_QUEUE -> if (quantum != null && lamp == BoardDetailLampMode.LIGHT) {
                QuantumDockLampSeat(
                    lamp = quantum,
                    enabled = lightEnabled,
                    inProgress = lightInProgress,
                    onLight = onLight,
                    onTurnOff = onTurnOff,
                    lampModifier = Modifier.tourTarget(TourTarget.PROJECT),
                )
            } else {
                val sharedQueue = lamp == BoardDetailLampMode.SHARED_QUEUE
                // Lit by this phone: the same seat turns it off again, in the
                // colour the route has on the wall. One tap on, one tap off.
                val lit = litColor != null && !sharedQueue
                val litContent = Color(0xFF10131A)
                Surface(
                    onClick = if (lit) onTurnOff else onLight,
                    enabled = lightEnabled && !lightInProgress,
                    modifier = Modifier
                        .weight(1.12f)
                        .height(64.dp)
                        .tourTarget(TourTarget.PROJECT)
                        .testTag(
                            when {
                                sharedQueue -> "boarddetail_add_to_shared_queue_button"
                                lit -> "boarddetail_turn_off_climb_button"
                                else -> "boarddetail_light_climb_button"
                            },
                        ),
                    shape = RoundedCornerShape(18.dp),
                    color = if (lit) Color(requireNotNull(litColor)) else OrangeAccent,
                    // The four layer colours are all bright: dark content reads on each.
                    contentColor = if (lit) litContent else CruxCoachDesign.colors.onBrandAccent,
                    shadowElevation = 4.dp,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        if (lightInProgress) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(25.dp),
                                strokeWidth = 2.5.dp,
                                color = if (lit) litContent else CruxCoachDesign.colors.onBrandAccent,
                            )
                        } else {
                            DockButtonContent(
                                icon = when {
                                    sharedQueue -> Icons.AutoMirrored.Filled.PlaylistAdd
                                    else -> Icons.Default.Lightbulb
                                },
                                contentDescription = stringResource(
                                    when {
                                        sharedQueue -> R.string.cd_add_climb_to_shared_queue
                                        lit -> R.string.cd_turn_off_climb_on_board
                                        else -> R.string.cd_light_climb_on_board
                                    },
                                ),
                                label = stringResource(
                                    when {
                                        sharedQueue -> R.string.board_dock_queue
                                        lit -> R.string.board_dock_turn_off
                                        else -> R.string.board_dock_light
                                    },
                                ),
                            )
                        }
                    }
                }
            }
        }
        Surface(
            onClick = onSend,
            enabled = loggingEnabled,
            modifier = Modifier
                .weight(1f)
                .height(64.dp)
                .testTag("boarddetail_quick_send").tourTarget(TourTarget.QUICK_SEND),
            shape = RoundedCornerShape(18.dp),
            color = CruxCoachDesign.colors.positiveContainer,
            contentColor = CruxCoachDesign.colors.onPositiveContainer,
            border = androidx.compose.foundation.BorderStroke(1.dp, SuccessGreen.copy(alpha = 0.46f)),
        ) {
            DockButtonContent(
                icon = Icons.Default.Check,
                contentDescription = stringResource(R.string.board_ascent_send),
                label = stringResource(R.string.board_dock_top),
                iconTint = SuccessGreen,
                countAtAngle = counts.topsAtAngle,
                count = counts.tops,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CompactClimbOverview(
    state: ClimbDetailState,
    onShowDetails: () -> Unit,
    onShowBetaVideos: () -> Unit,
    onAngleSelected: (Int) -> Unit,
    onNavigateToSetter: (String) -> Unit,
    isSharingEnabled: Boolean,
) {
    val climb = state.climb ?: return
    val setter = state.setterProfile?.displayName
        ?: com.cruxcoach.android.community.setterName(climb.setterUsername, climb.createdByPubkey)
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("boarddetail_compact_overview")
            .clickable(onClick = onShowDetails),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f),
        ),
        shape = RoundedCornerShape(14.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = climb.name,
                            modifier = Modifier.weight(1f, fill = false),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        setter?.takeIf { it.isNotBlank() }?.let {
                            val pubkey = climb.createdByPubkey?.takeIf(String::isNotBlank)
                            Spacer(Modifier.width(7.dp))
                            Text(
                                text = it,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .widthIn(max = 112.dp)
                                    .then(
                                        if (climb.origin == "cruxcoach" && pubkey != null) {
                                            Modifier.clickable { onNavigateToSetter(pubkey) }
                                        }
                                        else Modifier,
                                    ),
                            )
                        }
                    }
                }
                // Wraps when it does not fit: at a large font the ascent count sat beyond the edge, with no hint to scroll.
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    shownGrade(climb, state.angle, state.availableAngles)?.let { (difficulty, gradeAngle) ->
                        val french = GradeDisplayHelper.formatDifficulty(difficulty, GradeScale.FRENCH)
                        val vScale = GradeDisplayHelper.formatDifficulty(difficulty, GradeScale.V_SCALE)
                        Surface(
                            color = zoneColorForDifficulty(difficulty, state.zones),
                            shape = RoundedCornerShape(8.dp),
                        ) {
                            Text(
                                "$french / $vScale" + gradeAngle?.let { " · $it°" }.orEmpty(),
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.ExtraBold,
                                color = DarkBackground,
                            )
                        }
                    }
                    CompactAngleMenu(
                        currentAngle = state.angle,
                        availableAngles = state.availableAngles,
                        ownLog = state.ownLogByAngle,
                        onAngleSelected = onAngleSelected,
                    )
                    Text(
                        text = if (state.playback.isRoute) "${state.playback.totalFrames}F" else "${climb.moveCount}M",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "${climb.qualityAverage?.let { "%.1f".format(it) } ?: "–"}★",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (climb.benchmarkDifficulty > 0.0) {
                        Icon(
                            Icons.Default.Verified,
                            contentDescription = stringResource(R.string.board_detail_benchmark),
                            tint = OrangeAccent,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                    if (climb.isMatchStateKnown) {
                        MatchIcon(
                            crossed = climb.isNomatch,
                            tint = if (climb.isNomatch) ErrorRed else SuccessGreen,
                            size = 15,
                        )
                    }
                    // "This climb is going out over nearby-sharing right now" is
                    // ambient state somebody needs to be able to see without
                    // opening anything, so it sits with the other status icons.
                    val advertisingLive = isSharingEnabled && state.nearby.isAdvertising &&
                        state.ble.connectionState.let {
                            it == ConnectionState.CONNECTED || it == ConnectionState.SENDING
                        }
                    if (advertisingLive) {
                        Icon(
                            Icons.Default.CellTower,
                            contentDescription = stringResource(R.string.board_detail_climb_shared),
                            tint = OrangeAccent,
                            modifier = Modifier
                                .size(15.dp)
                                .testTag("boarddetail_climb_shared_icon"),
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Icon(
                            Icons.Default.Groups,
                            contentDescription = stringResource(R.string.board_sends),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(15.dp),
                        )
                        Text(
                            // With a large font thousands are enough, so the row wraps less often.
                            text = (climb.ascensionistCount ?: 0).let { count ->
                                if (count >= 10_000 && androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.3f) {
                                    stringResource(R.string.board_detail_count_thousands, count / 1000)
                                } else "$count"
                            },
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                OtherAngleLogLine(ownLog = state.ownLogByAngle, currentAngle = state.angle)
            }
            if (state.betaLinks.isNotEmpty()) {
                Spacer(Modifier.width(6.dp))
                BetaVideoAction(count = state.betaLinks.size, onClick = onShowBetaVideos)
            }
        }
    }
}

/**
 * One short line under the climb header when the climber logged this climb at other angles than the one on
 * screen (#120): "Sent at 40°, 45° · tried at 30°". The angle on screen is left out: the Try and Top buttons
 * count it. Nothing at all when there are no such logs.
 */
@Composable
private fun OtherAngleLogLine(ownLog: Map<Int, OwnAngleLog>, currentAngle: Int) {
    val summary = remember(ownLog, currentAngle) { otherAngleLogSummary(ownLog, currentAngle) } ?: return
    val sent = formatLogAngles(summary.sent)
    val tried = formatLogAngles(summary.tried)
    val text = when {
        summary.sent.isNotEmpty() && summary.tried.isNotEmpty() ->
            stringResource(R.string.board_detail_other_angles_both, sent, tried)
        summary.sent.isNotEmpty() -> stringResource(R.string.board_detail_other_angles_sent, sent)
        else -> stringResource(R.string.board_detail_other_angles_tried, tried)
    }
    Text(
        text = text,
        modifier = Modifier.testTag("boarddetail_other_angles"),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

/** The climber's own log at one angle in an angle picker (#120): a check where they sent the climb, a dot where
 *  they only tried it, each with its word for screen readers. Nothing where they have not logged it. */
@Composable
private fun OwnAngleLogMark(log: OwnAngleLog) {
    when (log) {
        OwnAngleLog.SENT -> Icon(
            Icons.Default.CheckCircle,
            contentDescription = stringResource(R.string.climb_log_status_sent),
            tint = SuccessGreen,
            modifier = Modifier.size(16.dp),
        )
        OwnAngleLog.TRIED -> Icon(
            Icons.Default.FiberManualRecord,
            contentDescription = stringResource(R.string.climb_log_status_tried),
            tint = OrangeAccent,
            modifier = Modifier.size(12.dp),
        )
    }
}

@Composable
private fun CompactAngleMenu(
    currentAngle: Int,
    availableAngles: List<AngleOption>,
    ownLog: Map<Int, OwnAngleLog>,
    onAngleSelected: (Int) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        Row(
            modifier = Modifier.clickable(enabled = availableAngles.size > 1) { expanded = true },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "$currentAngle°",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = OrangeAccent,
            )
            if (availableAngles.size > 1) {
                Icon(
                    Icons.Default.ArrowDropDown,
                    contentDescription = stringResource(R.string.cd_change_angle),
                    tint = OrangeAccent,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            availableAngles.forEach { option ->
                val mark = ownLog[option.angle]
                DropdownMenuItem(
                    text = { Text("${option.angle}°") },
                    trailingIcon = if (mark != null) {
                        { OwnAngleLogMark(mark) }
                    } else null,
                    onClick = {
                        expanded = false
                        onAngleSelected(option.angle)
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ClimbDetailInfoSheet(
    state: ClimbDetailState,
    isSharingEnabled: Boolean,
    onDismiss: () -> Unit,
    onAngleSelected: (Int) -> Unit,
    onEditAscent: (com.cruxcoach.data.repository.AscentWithClimb) -> Unit,
    onDeleteAscent: (com.cruxcoach.data.repository.AscentWithClimb) -> Unit,
    noteDraft: String,
    onNoteChanged: (String) -> Unit,
    onRetryNote: () -> Unit,
) {
    val climb = state.climb ?: return
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(climb.name, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text(
                stringResource(
                    R.string.board_detail_by_setter,
                    state.setterProfile?.displayName
                        ?: com.cruxcoach.android.community.setterName(climb.setterUsername, climb.createdByPubkey).orEmpty(),
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                AngleDropdownStatItem(
                    currentAngle = state.angle,
                    availableAngles = state.availableAngles,
                    ownLog = state.ownLogByAngle,
                    gradeScale = state.gradeScale,
                    zones = state.zones,
                    onAngleSelected = onAngleSelected,
                )
                StatItem(
                    stringResource(if (state.playback.isRoute) R.string.board_detail_frames else R.string.board_moves),
                    "${if (state.playback.isRoute) state.playback.totalFrames else climb.moveCount}",
                )
                StatItem(
                    stringResource(R.string.board_quality),
                    climb.qualityAverage?.let { "%.1f".format(it) } ?: "–",
                )
                StatItem(stringResource(R.string.board_sends), "${climb.ascensionistCount ?: 0}")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (climb.isMatchStateKnown) MatchBadge(climb.isNomatch)
                climb.method?.let { MethodBadge(it) }
                if (climb.benchmarkDifficulty > 0.0) BenchmarkBadge()
            }
            if (climb.brand == BoardBrand.SHINYWALL) {
                // Categories and foot rules of a Shiny Wall catalogue route.
                val tags = com.cruxcoach.domain.board.ShinyWallTag.presentTags(climb.hsm)
                if (tags.isNotEmpty()) {
                    Text(
                        tags.sortedBy { it.ordinal }.map { stringResource(shinyWallTagLabel(it)) }.joinToString(" · "),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = OrangeAccent,
                    )
                }
            }
            climb.faUsername?.let { username ->
                val date = climb.faAt?.let(::formatAscentDate)
                Text(
                    "FA: $username" + if (date != null) " ($date)" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            climb.description.takeIf(String::isNotBlank)?.let {
                HorizontalDivider()
                Text(it, style = MaterialTheme.typography.bodyMedium)
            }
            if (state.userAscents.isNotEmpty()) {
                HorizontalDivider()
                UserAscentHistory(
                    ascents = state.userAscents,
                    gradeScale = state.gradeScale,
                    onEdit = onEditAscent,
                    onDelete = onDeleteAscent,
                )
            }
            HorizontalDivider()
            Text(
                stringResource(R.string.board_detail_personal_note),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
            )
            OutlinedTextField(
                value = noteDraft,
                onValueChange = onNoteChanged,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("boarddetail_note_field"),
                placeholder = { Text(stringResource(R.string.board_detail_personal_note_hint)) },
                minLines = 2,
                maxLines = 5,
                supportingText = {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("${noteDraft.length}/1000")
                        val noteStatus = when {
                            state.personalNoteSaveStatus == PersonalNoteSaveStatus.FAILED ->
                                R.string.board_detail_note_not_saved
                            noteDraft.trim() != state.personalNote ||
                                state.personalNoteSaveStatus == PersonalNoteSaveStatus.SAVING ->
                                R.string.board_detail_note_saving
                            else -> R.string.board_detail_note_saved
                        }
                        Text(
                            stringResource(noteStatus),
                            color = if (state.personalNoteSaveStatus == PersonalNoteSaveStatus.FAILED) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                },
            )
            if (state.personalNoteSaveStatus == PersonalNoteSaveStatus.FAILED) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(
                        onClick = onRetryNote,
                        modifier = Modifier.testTag("boarddetail_note_retry"),
                    ) {
                        Text(stringResource(R.string.action_retry))
                    }
                }
            }
            // Nearby-sharing diagnostics. Only while a board is connected,
            // which is the only situation they describe, and down here rather
            // than on the climb page, which now belongs to the climb.
            if (state.ble.connectionState.let {
                    it == ConnectionState.CONNECTED || it == ConnectionState.SENDING
                }
            ) {
                HorizontalDivider()
                Text(
                    buildString {
                        append("S:")
                        append(if (isSharingEnabled) "ON" else "OFF")
                        append(" A:")
                        append(if (state.nearby.isAdvertising) "ON" else "OFF")
                        if (state.nearby.debugInfo.isNotEmpty()) {
                            append(" | ")
                            append(state.nearby.debugInfo)
                        }
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("boarddetail_sharing_debug"),
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun AngleDropdownStatItem(
    currentAngle: Int,
    availableAngles: List<AngleOption>,
    ownLog: Map<Int, OwnAngleLog>,
    gradeScale: GradeScale,
    zones: IntensityZones?,
    onAngleSelected: (Int) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val hasMultipleAngles = availableAngles.size > 1

    Box {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .then(
                    if (hasMultipleAngles) Modifier.clickable { expanded = true }
                    else Modifier
                )
                .padding(vertical = 4.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "${currentAngle}°",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                if (hasMultipleAngles) {
                    Icon(
                        imageVector = Icons.Default.ArrowDropDown,
                        contentDescription = stringResource(R.string.cd_change_angle),
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            Text(
                text = stringResource(R.string.board_angle),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.widthIn(min = 220.dp)
        ) {
            availableAngles.forEach { option ->
                val isSelected = option.angle == currentAngle
                val gradeText = option.difficultyAverage?.let { diff ->
                    GradeDisplayHelper.formatDifficulty(diff, gradeScale)
                } ?: "–"
                val zoneColor = option.difficultyAverage?.let { diff ->
                    zoneColorForDifficulty(diff, zones)
                }

                DropdownMenuItem(
                    text = {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${option.angle}°",
                                modifier = Modifier.width(40.dp),
                                fontWeight = if (isSelected) FontWeight.Bold
                                    else FontWeight.Normal,
                                color = if (isSelected) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurface
                            )
                            if (zoneColor != null) {
                                Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .background(zoneColor, CircleShape)
                                )
                            }
                            Text(
                                text = gradeText,
                                modifier = Modifier.weight(1f),
                                fontWeight = if (isSelected) FontWeight.Bold
                                    else FontWeight.Normal
                            )
                            // The angle the setter created the climb at, kept
                            // visible as info while every board angle stays
                            // pickable.
                            if (option.isSetterAngle) {
                                Text(
                                    text = stringResource(R.string.board_angle_setter_tag),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            Text(
                                text = "${option.ascensionistCount ?: 0}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            // The climber's own log at this angle (#120); a fixed slot keeps the columns aligned.
                            if (ownLog.isNotEmpty()) {
                                Box(Modifier.size(16.dp), contentAlignment = Alignment.Center) {
                                    ownLog[option.angle]?.let { OwnAngleLogMark(it) }
                                }
                            }
                        }
                    },
                    onClick = {
                        expanded = false
                        onAngleSelected(option.angle)
                    }
                )
            }
        }
    }
}

@Composable
private fun StatItem(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * MoonBoard problem method. NULL — the overwhelming majority — means "feet
 * follow hands" and gets no badge: a marker on the normal case is noise.
 */
@Composable
private fun MethodBadge(method: String) {
    val label = when (method) {
        "method_footless" -> R.string.board_detail_method_footless
        "method_footless_kickboard" -> R.string.board_detail_method_footless_kickboard
        "method_no_kickboard" -> R.string.board_detail_method_no_kickboard
        else -> return  // unknown token from a newer catalogue: say nothing
    }
    Surface(
        color = CruxCoachDesign.colors.brandAccentContainer,
        shape = RoundedCornerShape(6.dp)
    ) {
        Text(
            stringResource(label),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = CruxCoachDesign.colors.onBrandAccentContainer,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

/** Match / No-match badge with Handshake icon (crossed out when no-match). */
@Composable
private fun MatchBadge(isNomatch: Boolean) {
    val color = if (isNomatch) ErrorRed else SuccessGreen
    val containerColor = if (isNomatch) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        CruxCoachDesign.colors.positiveContainer
    }
    val labelColor = if (isNomatch) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        CruxCoachDesign.colors.onPositiveContainer
    }
    val label = stringResource(if (isNomatch) R.string.board_detail_no_matching else R.string.board_detail_matching)
    Surface(
        color = containerColor,
        shape = RoundedCornerShape(6.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            MatchIcon(crossed = isNomatch, tint = color, size = 16)
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = labelColor
            )
        }
    }
}

@Composable
private fun BenchmarkBadge() {
    Surface(
        color = CruxCoachDesign.colors.brandAccentContainer,
        shape = RoundedCornerShape(6.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                Icons.Default.Verified,
                contentDescription = stringResource(R.string.board_detail_benchmark),
                tint = OrangeAccent,
                modifier = Modifier.size(16.dp)
            )
            Text(
                stringResource(R.string.board_detail_benchmark),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = CruxCoachDesign.colors.onBrandAccentContainer
            )
        }
    }
}

/** Raised-hand icon with optional diagonal strike-through for no-match. */
@Composable
private fun MatchIcon(crossed: Boolean, tint: Color, size: Int = 16) {
    Box(modifier = Modifier.size(size.dp)) {
        Icon(
            Icons.Default.PanTool,
            contentDescription = stringResource(
                if (crossed) R.string.board_detail_no_matching
                else R.string.board_detail_matching,
            ),
            tint = tint,
            modifier = Modifier.size(size.dp)
        )
        if (crossed) {
            Canvas(modifier = Modifier.matchParentSize()) {
                val stroke = 2.dp.toPx()
                drawLine(
                    color = tint,
                    start = Offset(0f, this.size.height),
                    end = Offset(this.size.width, 0f),
                    strokeWidth = stroke
                )
            }
        }
    }
}

/** The grade the page shows, and its angle when it is that of another one: a climb that is listed at every angle
 *  has a grade in the list too, so its page may not leave it out. */
internal fun shownGrade(climb: ClimbWithStats, angle: Int, angles: List<AngleOption>): Pair<Double, Int?>? {
    climb.difficultyAverage?.let { return it to null }
    if (!climb.isListedAtEveryAngle) return null
    val nearest = angles.filter { it.difficultyAverage != null }.minByOrNull { abs(it.angle - angle) } ?: return null
    return nearest.difficultyAverage!! to nearest.angle
}
