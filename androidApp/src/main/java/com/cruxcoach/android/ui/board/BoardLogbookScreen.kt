package com.cruxcoach.android.ui.board

import com.cruxcoach.android.ui.onboarding.*

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.cruxcoach.android.ui.common.RestTimerBannerSlot
import com.cruxcoach.android.ui.common.SyncStatusBannerSlot
import com.cruxcoach.android.ui.common.BleStatusArea
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.common.AlertDialog
import com.cruxcoach.android.ui.common.InfoHeading
import com.cruxcoach.android.ui.theme.*
import com.cruxcoach.android.ui.yearreview.YearReviewEntryViewModel
import com.cruxcoach.android.ui.yearreview.yearReviewCardKnown
import com.cruxcoach.domain.board.BoardBrand

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun BoardLogbookScreen(
    onNavigateToClimb: (climbUuid: String, angle: Int) -> Unit,
    onNavigateToSync: () -> Unit,
    onNavigateBack: () -> Unit,
    onOpenYearReview: (year: Int) -> Unit = {},
    viewModel: BoardLogbookViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            // The view model decides whether this is the initial resume: this effect restarts
            // whenever the screen re-enters composition, the view model survives the back stack.
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) viewModel.onScreenResumed()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val (tour, tourStep) = rememberBrowserTour()
    val tourTargets = remember { TourTargets() }
    val tourEntry = tour.loggedEntry()
    LaunchedEffect(tourStep, state.isLoading, state.ascents, state.canLoadMore) {
        if (tourStep == TourStep.ENTRY && !state.isLoading && state.ascents.none { it.uuid == tourEntry }) {
            if (state.canLoadMore) viewModel.loadMore() else tour.move(TourStep.DONE)
        }
    }
    val hasSelection = state.selectedUuids.isNotEmpty()
    val resources = LocalResources.current
    val snackbarHostState = remember { SnackbarHostState() }
    var showFilters by rememberSaveable { mutableStateOf(false) }
    var showMenu by remember { mutableStateOf(false) }
    var showCleaning by rememberSaveable { mutableStateOf(false) }
    if (showCleaning) BoardCleaningSheet(onDismiss = { showCleaning = false })

    // Own-Kilter-climb publish feedback (same outcome mapping as the
    // climb-detail surface).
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

    // Edit dialog
    if (state.showEditDialog) {
        AscentLoggingDialog(
            isEditing = true,
            isSend = state.editingIsSend,
            bidCount = state.editBidCount,
            quality = state.editQuality,
            comment = state.editComment,
            onIsSendChanged = {},
            onBidCountChanged = { viewModel.updateEditBidCount(it) },
            onQualityChanged = { viewModel.updateEditQuality(it) },
            onCommentChanged = { viewModel.updateEditComment(it) },
            onSave = { viewModel.saveEdit() },
            onDismiss = { viewModel.dismissEditDialog() },
            onDelete = { viewModel.requestDeleteFromEdit() },
        )
    }

    state.showDeleteConfirm?.let {
        AlertDialog(onDismissRequest = viewModel::dismissDeleteConfirm,
            title = { Text(stringResource(R.string.board_logbook_delete_entry_title)) },
            text = { Text(stringResource(R.string.board_logbook_delete_entry_message)) },
            confirmButton = { TextButton(onClick = viewModel::confirmDeleteAscent) {
                Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error)
            } },
            dismissButton = { TextButton(onClick = viewModel::dismissDeleteConfirm) { Text(stringResource(R.string.action_cancel)) } })
    }

    // Batch delete confirm
    if (state.showBatchDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { viewModel.dismissBatchDeleteConfirm() },
            title = { Text(pluralStringResource(R.plurals.board_logbook_delete_title, state.selectedUuids.size, state.selectedUuids.size), fontWeight = FontWeight.Bold) },
            text = { Text(stringResource(R.string.board_logbook_delete_message)) },
            confirmButton = {
                Button(
                    onClick = { viewModel.confirmBatchDelete() },
                    colors = ButtonDefaults.buttonColors(containerColor = ErrorRed),
                    shape = RoundedCornerShape(12.dp)
                ) { Text(stringResource(R.string.action_delete), fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissBatchDeleteConfirm() }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    // Stats bottom sheet
    if (state.showStatsSheet) {
        BoardStatsSheet(onDismiss = { viewModel.toggleStatsSheet() }) { modifier ->
            BoardStatsSheetContent(
                stats = state.stats,
                statsInterval = state.statsInterval,
                gradeScale = state.gradeScale,
                zones = state.zones,
                customDateFrom = state.customDateFrom,
                customDateTo = state.customDateTo,
                heatmapMode = state.heatmapMode,
                heatmapData = state.heatmapData,
                heatmapLoading = state.heatmapLoading,
                placements = state.placements,
                boardSize = state.boardSize,
                boardImages = state.boardImages,
                boardFilter = state.boardFilter,
                availableBoardBrands = state.availableBoardBrands,
                boardComparison = state.boardComparison,
                crossBoard = state.crossBoard,
                crossBoardView = state.crossBoardView,
                onCrossBoardViewSelect = { viewModel.setCrossBoardView(it) },
                holdTypes = state.holdTypes,
                progressionByBoard = state.progressionByBoard,
                activityView = state.activityView,
                onActivityViewSelect = { viewModel.setActivityView(it) },
                gradesView = state.gradesView,
                onGradesViewSelect = { viewModel.setGradesView(it) },
                heatmapBoardOptions = state.heatmapBoardOptions,
                heatmapBoardSelection = state.heatmapBoardSelection,
                onHeatmapBoardSelect = { viewModel.setHeatmapBoardSelection(it) },
                onBoardFilterSelect = { viewModel.setBoardFilter(it) },
                onIntervalSelect = { viewModel.setStatsInterval(it) },
                onCustomDateRange = { from, to -> viewModel.setCustomDateRange(from, to) },
                onHeatmapModeSelect = { viewModel.setHeatmapMode(it) },
                yearReview = {
                    com.cruxcoach.android.ui.yearreview.YearReviewStatsEntry(onOpen = {
                        viewModel.toggleStatsSheet()
                        onOpenYearReview(it)
                    })
                },
                loading = !state.statsReady,
                modifier = modifier,
            )
        }
    }

    state.sessionRecap?.let { recap ->
        SessionRecapSheet(recap = recap, zones = state.zones, onDismiss = { viewModel.closeSessionRecap() })
    }

    if (showFilters) {
        LogbookFilterSheet(
            state = state,
            onIntervalSelect = viewModel::setLogbookInterval,
            onOutcomeSelect = viewModel::setLogbookOutcomeFilter,
            onBoardSelect = viewModel::setLogbookBoardFilter,
            onAngleSelect = viewModel::setLogbookAngleFilter,
            onDismiss = { showFilters = false },
        )
    }

    TourHost(tourTargets, if (tourStep == TourStep.ENTRY) TourTarget.EDIT else null,
        R.string.tour_spotlight_entry, { tour.move(TourStep.DONE) },
        visible = !state.showEditDialog && state.showDeleteConfirm == null,
        onNext = tour.stepAfterHint(tourStep)?.let { next -> { tour.move(next) } }) {
    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            Column {
                TopAppBar(
                    title = {
                        Text(stringResource(R.string.board_logbook_title))
                    },
                    navigationIcon = {
                        IconButton(
                            onClick = onNavigateBack,
                            modifier = Modifier.testTag("logbook_back_button")
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                        }
                    },
                    actions = {
                        if (state.offersFiltersAndStats) {
                            IconButton(onClick = { showFilters = true }) {
                                Icon(
                                    Icons.Default.FilterList,
                                    contentDescription = stringResource(R.string.board_logbook_filters),
                                    tint = if (
                                        state.logbookInterval != StatsTimeInterval.ALL ||
                                        state.logbookOutcomeFilter != LogbookOutcomeFilter.ALL ||
                                        state.logbookBoardFilter != null || state.logbookAngleFilter != null
                                    ) OrangeAccent else MaterialTheme.colorScheme.onSurface,
                                )
                            }
                            IconButton(
                                onClick = { viewModel.toggleStatsSheet() },
                                modifier = Modifier.testTag("logbook_stats_button")
                            ) {
                                Icon(
                                    Icons.Default.BarChart,
                                    contentDescription = stringResource(R.string.board_stats_title),
                                    tint = OrangeAccent
                                )
                            }
                        }
                        Box {
                            IconButton(onClick = { showMenu = true }, modifier = Modifier.testTag("logbook_menu")) {
                                Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.board_cleaning_logbook_options))
                            }
                            DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.board_cleaning_title)) },
                                    leadingIcon = { Icon(Icons.Default.CleaningServices, contentDescription = null) },
                                    onClick = { showMenu = false; showCleaning = true },
                                    modifier = Modifier.testTag("logbook_clean_holds"),
                                )
                                if (state.hasData) {
                                    val allSelected = state.ascents.isNotEmpty() && state.selectedUuids.size == state.ascents.size
                                    DropdownMenuItem(
                                        text = { Text(stringResource(if (allSelected) R.string.cd_deselect_all else R.string.cd_select_all)) },
                                        leadingIcon = { Icon(Icons.Default.SelectAll, contentDescription = null) },
                                        onClick = { showMenu = false; viewModel.selectAll() },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.cd_delete_selected)) },
                                        leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null) },
                                        enabled = hasSelection,
                                        onClick = { showMenu = false; viewModel.requestBatchDelete() },
                                    )
                                }
                            }
                        }
                    }
                )
                RestTimerBannerSlot()
                SyncStatusBannerSlot()
                BleStatusArea()
            }
        }
    ) { padding ->
        LogbookBody(state.isLoading, state.hasData, Modifier.padding(padding)) {
            val listState = rememberLazyListState()

            val shouldLoadMore by remember {
                derivedStateOf {
                    val lastVisibleItem = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                    val totalItems = state.ascents.size + 5 // account for header items
                    lastVisibleItem >= totalItems - 5 && state.canLoadMore && !state.isLoadingMore
                }
            }
            LaunchedEffect(shouldLoadMore) {
                if (shouldLoadMore) viewModel.loadMore()
            }

            val grouped = remember(state.ascents) {
                state.ascents.groupBy { it.climbedAt.take(10) }
            }
            // One layout for every entry of the list (the cards span the width less the list's padding).
            val entryLayout = logbookEntryLayout(
                state.ascents, state.flashUuids, LocalConfiguration.current.screenWidthDp.dp - 32.dp,
            )

            LaunchedEffect(tourStep, grouped) {
                if (tourStep == TourStep.ENTRY) {
                    var index = 1 // the overview
                    for (entries in grouped.values) {
                        index++ // date heading
                        val entryIndex = entries.indexOfFirst { it.uuid == tourEntry }
                        if (entryIndex >= 0) { listState.scrollToItem(index + entryIndex); break }
                        index += entries.size
                    }
                }
            }
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxSize().padding(padding)
            ) {
                // Records, the last 30 days and the milestones; tapping
                // it opens the statistics. Not tied to the list filters.
                item(key = "overview") {
                    // The overview is computed after the list loads. Until then its outline holds its
                    // place, so that the entries do not move under a finger; a small rest grows in.
                    Column(Modifier.fillMaxWidth().animateContentSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        // The year in review's invitation in December and January (#64).
                        com.cruxcoach.android.ui.yearreview.YearReviewEntryCard(onOpen = onOpenYearReview)
                        val outline = state.overviewOutline
                        LogbookOverviewCard(
                            glance = outline ?: state.atAGlance,
                            milestones = state.milestones,
                            boards = if (outline == null) state.availableBoardBrands else state.ascents.map { it.boardBrand }.distinct(),
                            zones = state.zones,
                            onOpenStats = { viewModel.toggleStatsSheet() },
                            outline = outline != null,
                        )
                    }
                }

                if (state.ascents.isEmpty()) {
                    item(key = "no_filter_matches") {
                        Text(
                            stringResource(R.string.board_logbook_no_filter_matches),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp),
                        )
                    }
                }

                // Ascent cards grouped by day
                grouped.forEach { (dateKey, dayAscents) ->
                    item(key = "day_$dateKey") {
                        DayHeader(dateKey, dayAscents.size, onRecap = { viewModel.openSessionRecap(dateKey) })
                    }
                    items(dayAscents, key = { it.uuid }) { ascent ->
                        val isSelected = ascent.uuid in state.selectedUuids
                        AscentCard(
                            ascent = ascent,
                            gradeScale = state.gradeScale,
                            zones = state.zones,
                            isTrueFlash = ascent.uuid in state.flashUuids,
                            isSelected = isSelected,
                            showDate = false,
                            layout = entryLayout,
                            onClick = {
                                viewModel.climbNavState.setClimbsWithAngles(
                                    entries = state.ascents.map { it.climbUuid to it.angle.toInt() },
                                    openedUuid = ascent.climbUuid,
                                    openedAngle = ascent.angle.toInt(),
                                )
                                viewModel.climbNavState.source = com.cruxcoach.android.ui.navigation.ClimbNavigationSource.LOGBOOK
                                onNavigateToClimb(ascent.climbUuid, ascent.angle.toInt())
                            },
                            onToggleSelect = { viewModel.toggleSelection(ascent.uuid) },
                            highlightEdit = tourStep == TourStep.ENTRY && ascent.uuid == tourEntry,
                            onEdit = {
                                viewModel.editAscent(ascent)
                                if (tourStep == TourStep.ENTRY && ascent.uuid == tourEntry) tour.move(TourStep.DONE)
                            }
                        )
                        // Own-Kilter-climb publish action, authorship-gated:
                        // shown ONLY for entries whose climb the connected
                        // Kilter account authored (and that isn't community-
                        // published yet). Logged-but-foreign climbs never
                        // get this row. Sits under the card so the WIP
                        // AscentCard composable stays untouched.
                        val normalizedUuid =
                            com.cruxcoach.android.community.normalizeClimbUuid(ascent.climbUuid)
                        if (normalizedUuid in state.ownPublishableClimbUuids) {
                            OwnClimbPublishRow(
                                enabled = state.ownPublishInProgressUuid == null,
                                inProgress = state.ownPublishInProgressUuid == ascent.climbUuid,
                                onPublish = { viewModel.publishOwnClimb(ascent.climbUuid) },
                            )
                        }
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
        }
    }
    } // TourHost
}

/**
 * The logbook below its bars: [entries] once they are loaded and it is known whether the year in review's card
 * stands above them. That is read from the settings beside the entries, so it adds no wait of its own.
 */
@Composable
internal fun LogbookBody(
    isLoading: Boolean,
    hasData: Boolean,
    modifier: Modifier = Modifier,
    yearCard: YearReviewEntryViewModel = hiltViewModel(),
    entries: @Composable () -> Unit,
) {
    // Asked for while the entries still load, not only after them.
    val yearCardKnown = yearReviewCardKnown(yearCard)
    when {
        isLoading || !yearCardKnown -> Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = OrangeAccent)
        }
        !hasData -> Box(modifier.fillMaxSize()) { EmptyLogbookMessage() }
        else -> entries()
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun LogbookFilterSheet(
    state: BoardLogbookState,
    onIntervalSelect: (StatsTimeInterval) -> Unit,
    onOutcomeSelect: (LogbookOutcomeFilter) -> Unit,
    onBoardSelect: (String?) -> Unit,
    onAngleSelect: (Int?) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        LogbookFilterContent(state, onIntervalSelect, onOutcomeSelect, onBoardSelect, onAngleSelect, onDone = onDismiss)
    }
}

/** The logbook filters: period, outcome, board and angle. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LogbookFilterContent(
    state: BoardLogbookState,
    onIntervalSelect: (StatsTimeInterval) -> Unit,
    onOutcomeSelect: (LogbookOutcomeFilter) -> Unit,
    onBoardSelect: (String?) -> Unit,
    onAngleSelect: (Int?) -> Unit,
    onDone: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        InfoHeading(stringResource(R.string.board_logbook_filters), stringResource(R.string.ux_logbook_help))
        Text(stringResource(R.string.board_logbook_filter_period), style = MaterialTheme.typography.titleSmall)
        // Same chips as the other filters here, not the orange ones of the statistics.
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatsTimeInterval.entries.forEach { interval ->
                FilterChip(
                    selected = state.logbookInterval == interval,
                    onClick = { onIntervalSelect(interval) },
                    label = { Text(statsTimeIntervalLabel(interval)) },
                )
            }
        }
        Text(stringResource(R.string.board_logbook_filter_outcome), style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LogbookOutcomeFilter.entries.forEach { filter ->
                val label = when (filter) {
                    LogbookOutcomeFilter.ALL -> stringResource(R.string.map_filter_show_all)
                    LogbookOutcomeFilter.SENDS -> stringResource(R.string.board_sends)
                    LogbookOutcomeFilter.ATTEMPTS -> stringResource(R.string.ux_logbook_unsent_attempts)
                }
                FilterChip(
                    selected = state.logbookOutcomeFilter == filter,
                    onClick = { onOutcomeSelect(filter) },
                    label = { Text(label) },
                )
            }
        }
        if (state.availableBoardBrands.size > 1) {
            Text(stringResource(R.string.board_logbook_filter_board), style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = state.logbookBoardFilter == null,
                    onClick = { onBoardSelect(null) },
                    label = { Text(stringResource(R.string.map_filter_show_all)) },
                )
                state.availableBoardBrands.forEach { brand ->
                    FilterChip(
                        selected = state.logbookBoardFilter == brand,
                        onClick = { onBoardSelect(brand) },
                        label = { Text(BoardBrand.fromWire(brand).displayName) },
                    )
                }
            }
        }
        if (state.availableLogbookAngles.isNotEmpty()) {
            Text(stringResource(R.string.board_logbook_filter_angle), style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = state.logbookAngleFilter == null,
                    onClick = { onAngleSelect(null) },
                    label = { Text(stringResource(R.string.map_filter_show_all)) },
                )
                state.availableLogbookAngles.forEach { angle ->
                    FilterChip(
                        selected = state.logbookAngleFilter == angle,
                        onClick = { onAngleSelect(angle) },
                        label = { Text("$angle°") },
                    )
                }
            }
        }
        Button(onClick = onDone, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.action_done))
        }
    }
}

/**
 * Publish affordance under a logbook entry whose climb the connected
 * Kilter account AUTHORED (authorship gate lives in the ViewModel's
 * [BoardLogbookState.ownPublishableClimbUuids] set — identity match on
 * kilter_author_uuid, never display name). Kept here (not in the shared
 * AscentCard) so the card composable stays untouched.
 */
@Composable
private fun OwnClimbPublishRow(
    enabled: Boolean,
    inProgress: Boolean,
    onPublish: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 8.dp, top = 2.dp)
            .testTag("logbook_publish_own_climb"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = onPublish, enabled = enabled && !inProgress) {
            if (inProgress) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    strokeWidth = 2.dp,
                    color = OrangeAccent,
                )
            } else {
                Icon(
                    Icons.Default.Groups,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = OrangeAccent,
                )
            }
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                stringResource(R.string.own_climb_publish_action),
                style = MaterialTheme.typography.labelMedium,
                color = OrangeAccent,
            )
        }
    }
}
