package com.cruxcoach.android.ui.board

import com.cruxcoach.android.ui.theme.CruxCoachDesign
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.BluetoothConnected
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Verified
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.cruxcoach.android.ble.ConnectionState
import com.cruxcoach.android.data.SessionQueueState
import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.android.ui.common.LocalSessionQueueManager
import com.cruxcoach.android.ui.common.RestTimerBannerSlot
import com.cruxcoach.android.ui.common.BleStatusArea
import com.cruxcoach.android.ui.common.SyncStatusBannerSlot
import com.cruxcoach.android.ui.board.sync.BoardSyncInlineCard
import com.cruxcoach.android.ui.theme.*
import com.cruxcoach.android.ui.settings.BoardPickerDialog
import com.cruxcoach.android.ui.settings.GymBoardSearchSheet
import com.cruxcoach.android.ui.settings.BoardMismatchFixAction
import com.cruxcoach.android.data.GradeScale
import com.cruxcoach.android.util.GradeDisplayHelper
import com.cruxcoach.util.GradeConverter
import com.cruxcoach.data.repository.ClimbSortField
import com.cruxcoach.data.repository.ClimbTypeFilter
import com.cruxcoach.data.repository.SortDirection
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import com.cruxcoach.android.ui.onboarding.*
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.common.AlertDialog
import com.cruxcoach.android.util.PerfLogger

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BoardBrowserScreen(
    isMenuOpen: Boolean = false,
    onNavigateToClimb: (climbUuid: String, angle: Int) -> Unit,
    onOpenMenu: () -> Unit = {},
    onNavigateToSync: () -> Unit = {},
    onNavigateToLogbook: () -> Unit = {},
    onNavigateToLists: () -> Unit = {},
    onNavigateToSettings: () -> Unit = {},
    onNavigateToFilter: () -> Unit = {},
    onNavigateToClimbCreator: () -> Unit = {},
    onNavigateToSetter: (pubkey: String) -> Unit = {},
    onOpenYearReview: (year: Int) -> Unit = {},
    viewModel: BoardBrowserViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val (tour, tourStep) = rememberBrowserTour()
    val tourTargets = remember { TourTargets() }
    val isSessionActive by viewModel.isSessionActive.collectAsStateWithLifecycle()
    val randomClimbEvent by viewModel.randomClimbEvent.collectAsStateWithLifecycle()
    var showBleSheet by remember { mutableStateOf(false) }
    var showEndSessionDialog by remember { mutableStateOf(false) }
    // Returning from a climb recreates this state while the view model keeps the query: show the field then.
    var searchVisible by remember { mutableStateOf(state.filter.searchQuery.isNotEmpty()) }
    var showMismatchPicker by remember { mutableStateOf(false) }
    var showBoardPicker by remember { mutableStateOf(false) }
    var showGymSearch by remember { mutableStateOf(false) }
    var gymSearchNearby by remember { mutableStateOf(false) }
    val queueManager = LocalSessionQueueManager.current
    val queueState by queueManager.state.collectAsStateWithLifecycle()
    var lastEndedSession by remember { mutableStateOf<com.cruxcoach.data.repository.Board_sessions?>(null) }
    val context = LocalContext.current

    // Safety guard: end orphaned BoardSessionManager if queue is not active.
    // This can happen when a session ends via BLE (host migration, disconnect) and
    // boardSessionManager.endSession() wasn't called on an older build.
    LaunchedEffect(isSessionActive, queueState.isActive) {
        if (isSessionActive && !queueState.isActive && !queueState.isConnecting) {
            android.util.Log.d("CruxBLE/Browser", "GUARD: orphaned session detected, ending")
            viewModel.endSession()
        }
    }

    // Re-check board data when returning from sync or other screens
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                PerfLogger.navEnd("BoardBrowser resumed")
                viewModel.refreshBoardData()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    // Navigate to random climb when picked — single-UUID list (no pager, direct display)
    LaunchedEffect(randomClimbEvent) {
        val event = randomClimbEvent ?: return@LaunchedEffect
        PerfLogger.navStart("BoardBrowser", "ClimbDetail(random:${event.uuid})")
        viewModel.clearRandomClimb()
        viewModel.climbNavState.climbUuids = listOf(event.uuid)
        viewModel.climbNavState.angle = state.filter.angle
        viewModel.climbNavState.source = com.cruxcoach.android.ui.navigation.ClimbNavigationSource.BROWSER
        onNavigateToClimb(event.uuid, state.filter.angle)
    }

    val isBleConnected = state.ble.connectionState == ConnectionState.CONNECTED ||
        state.ble.connectionState == ConnectionState.SENDING

    // Remote disconnect request dialog (received from nearby user)
    val bleConnViewModel: BleConnectionViewModel = hiltViewModel()
    val bleConnState by bleConnViewModel.state.collectAsStateWithLifecycle()
    if (bleConnState.showDisconnectRequestDialog) {
        AlertDialog(
            onDismissRequest = { bleConnViewModel.dismissDisconnectRequest() },
            title = { Text(stringResource(R.string.board_ble_disconnect_request_title), fontWeight = FontWeight.Bold) },
            text = { Text(stringResource(R.string.board_ble_disconnect_request_message)) },
            confirmButton = {
                Button(
                    onClick = { bleConnViewModel.acceptRemoteDisconnect() },
                    colors = ButtonDefaults.buttonColors(containerColor = OrangeAccent),
                    shape = RoundedCornerShape(12.dp)
                ) { Text(stringResource(R.string.board_ble_disconnect_request_confirm), fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { bleConnViewModel.dismissDisconnectRequest() }) {
                    Text(stringResource(R.string.board_ble_disconnect_request_deny))
                }
            }
        )
    }

    // Bluetooth state monitor — prompt user if BT turns off while BLE is in use
    val btEnableLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { /* result doesn't matter — BT state change is detected automatically */ }
    var showBtOffDialog by remember { mutableStateOf(false) }
    val bleInUse = isBleConnected || queueState.isActive || isSessionActive
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                if (intent.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
                val btState = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                if (btState == BluetoothAdapter.STATE_OFF) {
                    showBtOffDialog = true
                } else if (btState == BluetoothAdapter.STATE_ON) {
                    showBtOffDialog = false
                }
            }
        }
        context.registerReceiver(receiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED))
        onDispose { context.unregisterReceiver(receiver) }
    }
    if (showBtOffDialog && bleInUse) {
        AlertDialog(
            onDismissRequest = { showBtOffDialog = false },
            title = { Text(stringResource(R.string.board_bt_off_title), fontWeight = FontWeight.Bold) },
            text = { Text(stringResource(R.string.board_bt_off_message)) },
            confirmButton = {
                Button(
                    onClick = {
                        btEnableLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                        showBtOffDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = OrangeAccent),
                    shape = RoundedCornerShape(12.dp)
                ) { Text(stringResource(R.string.board_bt_off_enable), fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showBtOffDialog = false }) {
                    Text(stringResource(R.string.board_bt_off_ignore))
                }
            }
        )
    }

    if (showBleSheet) {
        BleConnectionSheet(
            onDismiss = { showBleSheet = false; if (tour.step() == TourStep.CONNECT) tour.move(TourStep.ANGLE) },
            offerRememberedSetup = true,
            onNavigateToClimb = { uuid, angle ->
                viewModel.climbNavState.climbUuids = listOf(uuid)
                viewModel.climbNavState.angle = angle
                viewModel.climbNavState.source = com.cruxcoach.android.ui.navigation.ClimbNavigationSource.BROWSER
                onNavigateToClimb(uuid, angle)
            },
        )
    }
    // Same optional Bluetooth family search as in setup: close the picker, run the regular
    // connection sheet, then reopen the picker seeded with the recognised family.
    var pickerReturnFromBluetooth by rememberSaveable { mutableStateOf(false) }
    var pickerBluetoothSearched by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(showBleSheet) {
        if (pickerReturnFromBluetooth && !showBleSheet) {
            pickerReturnFromBluetooth = false
            pickerBluetoothSearched = true
            showBoardPicker = true
        }
    }
    if (showBoardPicker) {
        val bluetoothSuggestion = com.cruxcoach.android.ui.onboarding.onboardingBoardSuggestion(bleConnState.connectedBoard)
        BoardPickerDialog(
            onDismiss = { showBoardPicker = false; pickerBluetoothSearched = false },
            onSelected = { showBoardPicker = false; pickerBluetoothSearched = false },
            suggestedBrand = if (pickerBluetoothSearched) bluetoothSuggestion else null,
            bluetoothResult = if (!pickerBluetoothSearched) null else bluetoothSuggestion
                ?.let { com.cruxcoach.android.ui.settings.BluetoothFamilyResult.Detected(it) }
                ?: com.cruxcoach.android.ui.settings.BluetoothFamilyResult.None,
            onFindViaBluetooth = {
                pickerReturnFromBluetooth = true
                showBoardPicker = false
                showBleSheet = true
            },
            onFindViaGym = {
                showBoardPicker = false
                gymSearchNearby = false
                showGymSearch = true
            },
            onFindNearbyGym = {
                showBoardPicker = false
                gymSearchNearby = true
                showGymSearch = true
            },
        )
    }
    if (showGymSearch) {
        GymBoardSearchSheet(
            startNearby = gymSearchNearby,
            onClose = { showGymSearch = false },
            onFallbackToDirect = {
                showGymSearch = false
                showBoardPicker = true
            },
            onDismiss = { showGymSearch = false },
        )
    }
    if (showMismatchPicker) {
        queueState.boardMismatch?.let { mismatch ->
            BoardPickerDialog(
                onDismiss = { showMismatchPicker = false },
                onSelected = {
                    showMismatchPicker = false
                    queueManager.clearBoardMismatch()
                },
                prefill = mismatch.prefill,
                mismatch = mismatch,
            )
        } ?: run { showMismatchPicker = false }
    }

    // Hold search sheet — pure hold-filter UI now (heatmaps moved to logbook stats)
    if (state.holdSearch.showSheet) {
        HoldSearchSheet(
            selectedHolds = state.holdSearch.selectedHolds,
            matchCount = state.holdSearch.matchCount,
            isSearching = state.holdSearch.isSearching,
            placements = state.placements,
            boardSize = state.boardSize,
            boardImages = state.boardImages,
            zoneSelectMode = state.holdSearch.zoneSelectMode,
            zone = state.holdSearch.zone,
            onToggleZoneMode = { viewModel.toggleZoneSelectMode() },
            onZoneSelected = { viewModel.setZone(it) },
            onClearZone = { viewModel.clearZone() },
            onHoldTapped = { viewModel.toggleHoldSelection(it) },
            onClearSelection = { viewModel.clearHoldSelection() },
            onSearchByHolds = { viewModel.applyHoldFilter() },
            onDismiss = { viewModel.toggleHoldSearchSheet() }
        )
    }

    // End session confirmation
    if (showEndSessionDialog) {
        val dialogSessionState by viewModel.sessionState.collectAsStateWithLifecycle()
        AlertDialog(
            onDismissRequest = { showEndSessionDialog = false },
            title = { Text(stringResource(R.string.board_session_end_title), fontWeight = FontWeight.Bold) },
            text = {
                val s = dialogSessionState
                Text(stringResource(
                    R.string.board_session_end_summary,
                    formatSessionTime(s.elapsedSeconds),
                    formatSessionTime(s.activeSeconds),
                    formatSessionTime(s.pauseSeconds),
                    s.ascentCount,
                    s.bidCount
                ))
            },
            confirmButton = {
                Button(
                    onClick = {
                        lastEndedSession = viewModel.endSharedSession()
                        showEndSessionDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = OrangeAccent),
                    shape = RoundedCornerShape(12.dp)
                ) { Text(stringResource(R.string.board_session_end_confirm), fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showEndSessionDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    // Session summary sheet after ending
    lastEndedSession?.let { session ->
        val sessionSummary by viewModel.lastSessionSummary.collectAsStateWithLifecycle()
        SessionSummarySheet(
            session = session,
            summary = sessionSummary,
            zones = state.zones,
            onDismiss = {
                lastEndedSession = null
                viewModel.clearSessionSummary()
            }
        )
    }

    // A board connected during setup used to skip this step silently, leaving the user without
    // the one place where connecting happens later. The step stays; its text says it is done.
    var showAngleSheet by remember { mutableStateOf(false) }
    if (showAngleSheet) {
        BoardBrowserAngleSheet(
            filter = state.filter,
            onAngle = { viewModel.setAngleExact(it); viewModel.commitFilterChange() },
            onDismiss = { showAngleSheet = false; if (tour.step() == TourStep.ANGLE) tour.move(TourStep.FILTER) },
        )
    }

    // The header decides at layout time whether the logbook is a direct icon or sits in the
    // overflow; the tour text follows that instead of mentioning a menu that may not apply.
    var logbookInOverflow by remember { mutableStateOf(false) }
    val catalogueReady = state.hasBoardData && state.activeBrandHasCatalogue && !state.activeBrandImporting
    // The tour walks through a filled browser. Shown earlier — over the sync card, over an
    // empty list, while a share is still importing — its spotlights pointed at controls whose
    // actions could not happen yet and it read as broken. It waits, with its step kept, until
    // the active board's catalogue is there and listed. Other boards may still be loading:
    // an ordinary background sync must not hold back a tour the climber just asked for. A
    // nearby share does, because its single import transaction blocks the browser's reads.
    val syncState by com.cruxcoach.android.ui.common.LocalBoardSyncManager.current.state.collectAsStateWithLifecycle()
    val browserFilled = catalogueReady && state.climbs.isNotEmpty() && !syncState.localShareInProgress
    val tourTarget = when (tourStep) {
        TourStep.BOARD -> TourTarget.BOARD
        TourStep.LOGBOOK -> TourTarget.MENU
        TourStep.CONNECT -> TourTarget.BLUETOOTH
        TourStep.ANGLE -> if (catalogueReady) TourTarget.ANGLE else TourTarget.BOARD
        TourStep.FILTER -> if (catalogueReady) TourTarget.FILTER else TourTarget.BOARD
        TourStep.OPEN -> if (state.climbs.isNotEmpty()) TourTarget.CLIMB else if (catalogueReady) TourTarget.FILTER else TourTarget.BOARD
        else -> null
    }
    val tourMessage = when (tourTarget) {
        TourTarget.BOARD ->
            if (tourStep == TourStep.BOARD) R.string.tour_spotlight_board_picker
            else R.string.tour_spotlight_catalogue
        TourTarget.BLUETOOTH ->
            if (isBleConnected) R.string.tour_spotlight_connect_done
            else R.string.tour_spotlight_connect
        TourTarget.MENU ->
            if (logbookInOverflow) R.string.tour_spotlight_logbook_overflow
            else R.string.tour_spotlight_logbook_direct
        TourTarget.ANGLE -> R.string.tour_spotlight_angle
        TourTarget.FILTER -> R.string.tour_spotlight_filter
        TourTarget.CLIMB -> R.string.tour_spotlight_open
        else -> R.string.tour_spotlight_catalogue
    }
    TourHost(tourTargets, tourTarget, tourMessage, { tour.move(TourStep.DONE) },
        visible = browserFilled && !isMenuOpen && !showBleSheet && !showAngleSheet && !showBoardPicker && !showGymSearch,
        onNext = tour.stepAfterHint(tourStep)?.let { next -> { tour.move(next) } }) {
    Box(modifier = Modifier.fillMaxSize()) {
    Column(modifier = Modifier.fillMaxSize()) {
        BoardBrowserHeader(
            context = boardBrowserHeaderContext(
                boardBrand = state.filter.boardBrand,
                layoutId = state.filter.layoutId,
                boardSize = state.boardSize,
            ),
            isBleConnected = isBleConnected,
            angle = state.filter.angle,
            onAngle = { showAngleSheet = true },
            onOpenMenu = onOpenMenu,
            onLogbook = { if (tour.step() == TourStep.LOGBOOK) tour.move(TourStep.ENTRY); onNavigateToLogbook() },
            onLists = onNavigateToLists,
            onSettings = onNavigateToSettings,
            logbookTour = tourStep == TourStep.LOGBOOK,
            onLogbookPlacement = { logbookInOverflow = it },
            onBoardPicker = {
                if (tour.step() == TourStep.BOARD) tour.move(tour.afterBoardStep())
                showBoardPicker = true
            },
            onBluetooth = { showBleSheet = true },
            onFilter = { if (tour.step() == TourStep.FILTER) tour.move(TourStep.OPEN); onNavigateToFilter() },
        )
        RestTimerBannerSlot()
        // While the sync card itself is on this screen the banner would only repeat it.
        if (state.hasBoardData) SyncStatusBannerSlot()
        // The year in review's invitation in December and January (#64).
        com.cruxcoach.android.ui.yearreview.YearReviewEntryCard(
            onOpen = onOpenYearReview,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        )
        if (state.isLoading && !state.hasBoardData) {
            // First DB access lazily runs any pending schema migration +
            // the onOpen VACUUM / index rebuild on the ~190k-row board DB.
            // On slower devices (mid-range eMMC) this blocks the first
            // query for 1-2+ minutes. A bare spinner here reads as a
            // freeze and tempts the user to force-kill mid-migration —
            // the migration is atomic + recoverable so that's data-safe,
            // but it wastes their time re-running it. Tell them what's
            // happening instead.
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(horizontal = 32.dp)
                ) {
                    CircularProgressIndicator(color = OrangeAccent)
                    Spacer(modifier = Modifier.height(20.dp))
                    Text(
                        text = stringResource(R.string.board_browser_preparing_db),
                        style = MaterialTheme.typography.titleMedium,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.board_browser_preparing_db_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        } else if (!state.hasBoardData) {
            // Render the same inline sync UI the onboarding flow uses,
            // instead of a static "go to settings" hint. The user can
            // kick off the first Blossom sync, watch the import-step
            // checklist, and resolve network/wifi prompts without
            // leaving the browser. The empty-data state is the only
            // path that ever reaches this branch — once the catalog
            // is populated, the LazyColumn below takes over.
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
            ) {
                BoardSyncInlineCard(modifier = Modifier.fillMaxWidth())
            }
        } else {
            // 2-button action bar (Playlist + Zufall) — only visible when no playlist is running
            if (!isSessionActive && !queueState.isActive && !queueState.isConnecting) {
                SessionTimerBar(
                    // Sorted at random, the list itself is the random pick: the button deals it again.
                    shuffleList = state.filter.sortField == ClimbSortField.RANDOM,
                    onRandomClimb = { viewModel.pickRandomClimb() },
                    onReshuffle = { viewModel.reshuffle() },
                )
            }

            // Universal BLE/playlist status area.
            BleStatusArea(
                onClimbTapped = { uuid, angle ->
                    viewModel.climbNavState.climbUuids = listOf(uuid)
                    viewModel.climbNavState.angle = angle
                    onNavigateToClimb(uuid, angle)
                },
                onRandomToQueue = { viewModel.addRandomClimbToQueue() },
            )

            // The list shows CruxCoach community climbs only (they come through Nostr for every
            // board); the board's catalogue is not loaded. Say so and offer it, without taking
            // the community climbs away. (Without climbs the empty state below offers it.)
            if (!state.activeBrandHasCatalogue && state.climbs.isNotEmpty() && !state.activeBrandImporting) {
                Surface(
                    color = OrangeAccent.copy(alpha = 0.12f),
                    modifier = Modifier.fillMaxWidth().testTag("board_community_only"),
                ) {
                    Row(
                        modifier = Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            stringResource(
                                R.string.board_browser_community_only,
                                BoardBrand.fromWire(state.filter.boardBrand).displayName,
                            ),
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        TextButton(
                            onClick = { viewModel.loadActiveBoardCatalogue() },
                            modifier = Modifier.testTag("board_community_only_load"),
                            colors = ButtonDefaults.textButtonColors(
                                contentColor = CruxCoachDesign.colors.onBrandAccentContainer,
                            ),
                        ) {
                            Text(stringResource(R.string.board_browser_empty_load_catalogue))
                        }
                    }
                }
            }
            queueState.boardMismatch?.let {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            stringResource(R.string.board_mismatch_title),
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        BoardMismatchFixAction(
                            mismatch = it,
                            onOpenPicker = { showMismatchPicker = true },
                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                }
            }

            WrongBoardNotice(bleConnState.wrongBoardLabel().takeIf { queueState.boardMismatch == null }) {
                // Another layout or size: the sheet shows both and switches. Another brand: choose the board.
                if (bleConnState.setupMismatch != null) showBleSheet = true else showBoardPicker = true
            }

            // Connecting indicator while GATT connection is being established
            if (queueState.isConnecting) {
                Surface(
                    color = OrangeAccent.copy(alpha = 0.06f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(
                            color = OrangeAccent,
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            stringResource(R.string.board_session_connecting),
                            color = OrangeAccent,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            // Active hold filter banner (only shown when filter is active)
            if (state.holdSearch.holdFilterActive) {
                HoldSearchActionBar(
                    holdFilterActive = true,
                    heatmapActive = false,
                    selectedCount = state.holdSearch.selectedHolds.size,
                    zoneActive = state.holdSearch.zone != null,
                    matchCount = state.holdSearch.holdFilterUuids.size,
                    onOpenSheet = { viewModel.toggleHoldSearchSheet() },
                    onClearFilter = { viewModel.clearHoldSelection() }
                )
            }


            // Several climbs are wanted on the wall: only those that fit beside the lit ones.
            state.wallFit?.let { fit ->
                androidx.compose.material3.FilterChip(
                    selected = fit.on,
                    onClick = viewModel::toggleWallFit,
                    label = { Text(stringResource(R.string.wall_fits_filter)) },
                    leadingIcon = fit.color?.let { color -> { QuantumColourPip(color, 14.dp) } },
                    modifier = Modifier.padding(horizontal = 16.dp).testTag("board_wall_fit_chip"),
                )
            }

            // Search bar + Holds button — hidden until user taps the FAB overlay
            if (searchVisible) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    OutlinedTextField(
                        value = state.filter.searchQuery,
                        onValueChange = { viewModel.updateSearchQuery(it) },
                        placeholder = { Text(stringResource(R.string.board_browser_search_hint), style = MaterialTheme.typography.bodySmall) },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        trailingIcon = {
                            if (state.filter.searchQuery.isNotEmpty()) {
                                IconButton(onClick = { viewModel.updateSearchQuery("") }) {
                                    Icon(Icons.Default.Clear, contentDescription = stringResource(R.string.cd_clear_search), modifier = Modifier.size(18.dp))
                                }
                            }
                        },
                        textStyle = MaterialTheme.typography.bodySmall,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 40.dp)
                            .testTag("board_search_field"),
                        singleLine = true,
                        shape = RoundedCornerShape(10.dp)
                    )
                    // Hold-search uses the placement-id heatmap machinery, which
                    // only Aurora-protocol boards have. Gate explicitly on the
                    // capability so non-Aurora boards (MoonBoard) don't show an
                    // affordance that would run a meaningless cross-board search.
                    if (BoardBrand.fromWire(state.filter.boardBrand).hasHeatmap) {
                        val holdsTint = if (state.holdSearch.holdFilterActive) OrangeAccent
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        IconButton(
                            onClick = { viewModel.toggleHoldSearchSheet() },
                            modifier = Modifier
                                .size(40.dp)
                                .testTag("board_hold_search")
                        ) {
                            Icon(
                                Icons.Default.GridView,
                                contentDescription = stringResource(R.string.cd_hold_search),
                                tint = holdsTint,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                }
            }

            // Results
            if (state.isLoading && state.climbs.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = OrangeAccent)
                }
            } else if (state.climbs.isEmpty()) {
                // Zero-results empty state — this area used to render a
                // silently blank list. Two causes, two recoveries: the active
                // board's catalogue was never downloaded (board switch without
                // WiFi → the auto-load defers), or the filters simply match
                // nothing.
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 32.dp, vertical = 48.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (state.activeBrandImporting) {
                        // Third case: the active board's catalogue is being
                        // imported right now — neither "no catalogue" nor
                        // "no results" is true yet, so show real progress
                        // instead of a misleading recovery prompt.
                        CircularProgressIndicator(color = OrangeAccent)
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = stringResource(R.string.board_browser_empty_catalogue_loading),
                            style = MaterialTheme.typography.titleMedium,
                            textAlign = TextAlign.Center,
                        )
                    } else if (!state.activeBrandHasCatalogue) {
                        Text(
                            text = stringResource(R.string.board_browser_empty_no_catalogue),
                            style = MaterialTheme.typography.titleMedium,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Button(
                            onClick = { viewModel.loadActiveBoardCatalogue() },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = OrangeAccent,
                                contentColor = CruxCoachDesign.colors.onBrandAccent,
                            ),
                            modifier = Modifier.testTag("board_empty_load_catalogue")
                        ) {
                            Text(stringResource(R.string.board_browser_empty_load_catalogue))
                        }
                        // Somebody who loaded only MoonBoard from a friend lands here with the
                        // app's default Kilter; a 94 MB download is not the only way out.
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = { showBoardPicker = true },
                            modifier = Modifier.testTag("board_empty_change_board"),
                        ) {
                            Text(stringResource(R.string.board_browser_empty_change_board))
                        }
                    } else if (state.wallFit?.on == true) {
                        Text(
                            text = stringResource(R.string.wall_fits_none),
                            style = MaterialTheme.typography.titleMedium,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        OutlinedButton(
                            onClick = viewModel::toggleWallFit,
                            modifier = Modifier.testTag("board_empty_wall_fit_off")
                        ) {
                            Text(stringResource(R.string.wall_fits_show_all))
                        }
                    } else {
                        Text(
                            text = stringResource(R.string.board_browser_empty_no_results),
                            style = MaterialTheme.typography.titleMedium,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = stringResource(R.string.board_browser_empty_no_results_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        // The climb somebody typed the name of may only be hidden by a filter.
                        val narrowed = state.filter.narrowsSearch ||
                            (state.filter.searchQuery.isNotBlank() && state.holdSearch.holdFilterActive)
                        OutlinedButton(
                            onClick = { viewModel.clearAllBrowseFilters(keepText = narrowed) },
                            modifier = Modifier.testTag("board_empty_clear_filters")
                        ) {
                            Text(stringResource(
                                if (narrowed) R.string.board_browser_empty_search_unfiltered
                                else R.string.board_browser_empty_clear_filters
                            ))
                        }
                    }
                }
            } else {
                val listState = rememberLazyListState()

                // Reset scroll to top when the result set actually changes
                // (filter / sort / board change → different first climb).
                // LaunchedEffect also runs on every INITIAL composition, so
                // coming back from a climb detail used to scroll-to-top and
                // lose the position the restored listState had just brought
                // back. Track the last seen top uuid in a rememberSaveable
                // (it survives the back stack alongside listState): on
                // re-entry with an unchanged list the keys match and we skip
                // the jump; a real result-set change still resets to top.
                var lastTopUuid by rememberSaveable { mutableStateOf<String?>(null) }
                LaunchedEffect(state.climbs.firstOrNull()?.uuid) {
                    val topUuid = state.climbs.firstOrNull()?.uuid ?: return@LaunchedEffect
                    if (lastTopUuid != null && lastTopUuid != topUuid) listState.scrollToItem(0)
                    lastTopUuid = topUuid
                }

                LaunchedEffect(tourStep) {
                    if (tourStep == TourStep.OPEN && state.climbs.isNotEmpty()) listState.scrollToItem(0)
                }
                // Trigger loadMore when near bottom
                val shouldLoadMore by remember {
                    derivedStateOf {
                        val lastVisibleItem = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                        lastVisibleItem >= state.climbs.size - 10 && state.canLoadMore && !state.isLoadingMore && !state.isLoading
                    }
                }
                LaunchedEffect(shouldLoadMore) {
                    if (shouldLoadMore) viewModel.loadMore()
                }

                // Pre-compute values outside LazyListScope (non-composable context)
                val gradeScale = state.gradeScale
                val zones = state.zones
                // Stable lambda references — avoid new closures per item per recomposition.
                // Setter-link goes to SetterDetailScreen for cruxcoach rows
                // with a known pubkey (decision lives inside ClimbCard).
                // Foreign Kilter rows render the setter line unclickable.
                val onSetterClickFromCard = remember<(String) -> Unit>(onNavigateToSetter) {
                    { pubkey -> onNavigateToSetter(pubkey) }
                }
                val onClimbClick = remember<(String) -> Unit>(viewModel, onNavigateToClimb) {
                    { uuid ->
                        PerfLogger.navStart("BoardBrowser", "ClimbDetail($uuid)")
                        val s = viewModel.state.value
                        viewModel.climbNavState.climbUuids = s.climbs.map { it.uuid }
                        viewModel.climbNavState.angle = s.filter.angle
                        viewModel.climbNavState.source = com.cruxcoach.android.ui.navigation.ClimbNavigationSource.BROWSER
                        onNavigateToClimb(uuid, s.filter.angle)
                    }
                }
                // Long-press on a row: add to list/playlist (incl. the
                // running playlist) without opening the detail screen.
                var addToListClimbUuid by remember { mutableStateOf<String?>(null) }
                val runningPlaylistCounts = remember(queueState.queue, state.filter.angle) {
                    queueState.queue
                        .filter { it.angle == state.filter.angle }
                        .groupingBy { it.climbUuid.lowercase() }
                        .eachCount()
                }
                val canAppendToRunningPlaylist = queueState.isActive && queueState.isPlaylist
                val logLookup = state.logLookup
                addToListClimbUuid?.let { uuid ->
                    AddToListDialogHost(
                        climbUuid = uuid,
                        angle = state.filter.angle,
                        onDismiss = { addToListClimbUuid = null },
                    )
                }

                Box {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(
                        state.climbs,
                        key = { it.uuid },
                        contentType = { "climb" }
                    ) { climb ->
                        // Own log at the browsed angle (#120): set lookups, once per row and log.
                        val logStatus = remember(climb.uuid, climb.boardBrand, logLookup) {
                            logLookup.statusOf(climb)
                        }
                        Box(if (climb.uuid == state.climbs.firstOrNull()?.uuid) Modifier.tourTarget(TourTarget.CLIMB) else Modifier) {
                        ClimbCard(
                            climb = climb,
                            gradeScale = gradeScale,
                            zones = zones,
                            onNavigateToSetter = onSetterClickFromCard,
                            onClimbClick = onClimbClick,
                            onClimbLongClick = { addToListClimbUuid = it },
                            onAddToBoardPlaylist = if (canAppendToRunningPlaylist) {
                                { queueManager.addClimb(climb.uuid, state.filter.angle) }
                            } else null,
                            boardPlaylistCount =
                                runningPlaylistCounts[climb.uuid.lowercase()] ?: 0,
                            logStatus = logStatus,
                        )
                        }
                    }

                    if (state.isLoadingMore) {
                        item {
                            Box(
                                modifier = Modifier.fillMaxWidth().padding(16.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(
                                    color = OrangeAccent,
                                    modifier = Modifier.size(24.dp),
                                    strokeWidth = 2.dp
                                )
                            }
                        }
                    }
                }
                // The list below is still that of the search before.
                if (state.isUpdating) {
                    LinearProgressIndicator(
                        color = OrangeAccent,
                        modifier = Modifier.fillMaxWidth().align(Alignment.TopCenter).testTag("board_list_updating"),
                    )
                }
                }
            }
        }
    }
        // Floating action stack: Search (bottom) + Create-climb (top).
        if (state.hasBoardData) {
            BrowserButtons(
                searchVisible = searchVisible,
                onCreate = onNavigateToClimbCreator,
                onSearch = {
                    // Closing is labelled "clear search": a hidden field must not keep filtering.
                    if (searchVisible && state.filter.searchQuery.isNotEmpty()) viewModel.updateSearchQuery("")
                    searchVisible = !searchVisible
                },
                modifier = Modifier.align(Alignment.BottomEnd),
            )
        }
    }
    } // TourHost
}

/** The two round buttons over the list. Gone while the keyboard is open: they lay on what a search had found. */
@Composable
internal fun BrowserButtons(searchVisible: Boolean, onCreate: () -> Unit, onSearch: () -> Unit, modifier: Modifier = Modifier) {
    if (com.cruxcoach.android.ui.common.keyboardOpen()) return
    androidx.compose.foundation.layout.Column(
        modifier = modifier.padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.End,
    ) {
        // Climb authoring is supported for every interactive board:
        // Kilter (also mirrors to the user's own Kilter account),
        // MoonBoard, and the Aurora family (Tension / Grasshopper /
        // Decoy / So iLL / Touchstone) — the latter all publish to the
        // CruxCoach community only. The editor resolves the brand from
        // the active board and threads it into the draft-insert +
        // publish paths, so each climb stays on its own board. Only the
        // info-layer brands (aurora, 12climb, map-only) lack authoring,
        // and they never reach the browser, so no extra gate is needed.
        FloatingActionButton(
            onClick = onCreate,
            containerColor = OrangeAccent,
            contentColor = CruxCoachDesign.colors.onBrandAccent,
            modifier = Modifier.testTag("board_create_fab")
        ) {
            Icon(Icons.Default.Add, contentDescription = stringResource(R.string.climb_creator_open))
        }
        FloatingActionButton(
            onClick = onSearch,
            containerColor = OrangeAccent,
            contentColor = CruxCoachDesign.colors.onBrandAccent,
            modifier = Modifier.testTag("board_search_fab")
        ) {
            Icon(
                if (searchVisible) Icons.Default.Clear else Icons.Default.Search,
                contentDescription = stringResource(
                    if (searchVisible) R.string.cd_clear_search else R.string.board_browser_search_hint
                )
            )
        }
    }
}
