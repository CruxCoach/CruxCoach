package com.cruxcoach.android.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Share
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Policy
import androidx.compose.material.icons.outlined.Gavel
import androidx.compose.material.icons.outlined.Checklist
import com.cruxcoach.android.BuildConfig
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.cruxcoach.android.nostr.backup.BackupErrorReason
import com.cruxcoach.android.nostr.backup.DeleteRemoteNote
import com.cruxcoach.android.ui.board.BleConnectionSheet
import com.cruxcoach.android.ui.board.sync.BoardSyncInlineCard
import com.cruxcoach.android.ui.common.RestTimerBannerSlot
import com.cruxcoach.android.ui.common.SyncStatusBannerSlot
import com.cruxcoach.android.ui.common.BleStatusArea
import com.cruxcoach.android.ui.common.openUriOrToast
import com.cruxcoach.android.ui.devcontact.COMMUNITY_JOIN_URL
import com.cruxcoach.android.ui.devcontact.CommunityJoinSection
import com.cruxcoach.android.ui.devcontact.DevContactSection
import androidx.compose.ui.res.stringResource
import com.cruxcoach.android.R
import com.cruxcoach.android.spraywall.HoldModelStore
import com.cruxcoach.android.data.BoardConstants
import com.cruxcoach.domain.board.BoardBrand

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsScreen(
    onNavigateBack: () -> Unit,
    startPage: SettingsPage? = null,
    onNavigateToProfile: () -> Unit,
    onNavigateToAppShare: () -> Unit,
    onNavigateToLicenses: () -> Unit = {},
    onNavigateToHoldTypeReview: () -> Unit = {},
    onNavigateToHoldTypeCheck: () -> Unit = {},
    onNavigateToPaintBox: () -> Unit = {},
    onNavigateToImport: () -> Unit = {},
    onNavigateToExport: () -> Unit = {},
    onNavigateToAuroraMigration: () -> Unit = {},
    onNavigateToMoonBoardCsvImport: () -> Unit = {},
    onNavigateToChat: () -> Unit = {},
    onNavigateToAnnouncements: () -> Unit = {},
    onNavigateToBugReports: () -> Unit = {},
    onReportKilterUpload: (description: String) -> Unit = {},
    onNavigateToFeatureRequests: () -> Unit = {},
    onNavigateToCrashReports: () -> Unit = {},
    onNavigateToKeyManagement: () -> Unit = {},
    onNavigateToNostrProfile: () -> Unit = {},
    onDonateClick: () -> Unit = {},
    /** The training area's settings; null hides the row. */
    onNavigateToTrainingSettings: (() -> Unit)? = null,
    viewModel: SettingsViewModel = hiltViewModel(),
    backupViewModel: BackupSettingsViewModel = hiltViewModel(),
    // Created on their own pages only: opening the settings must not open the
    // training database or the food files (a board-only user never needs them).
    unitsViewModel: UnitsSettingsViewModel? = null,
    foodDataViewModel: FoodDataStorageViewModel? = null,
    sprayModelViewModel: SprayModelStorageViewModel? = null,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val backupState by backupViewModel.state.collectAsStateWithLifecycle()

    var showBoardModelDialog by rememberSaveable { mutableStateOf(false) }
    var showGymSearch by rememberSaveable { mutableStateOf(false) }
    var showBoardConnection by rememberSaveable { mutableStateOf(false) }
    var gymSearchNearby by rememberSaveable { mutableStateOf(false) }
    var settingsBoardWire by rememberSaveable { mutableStateOf<String?>(null) }
    // The global active-board picker must not inherit the card being inspected.
    var boardPickerWire by rememberSaveable { mutableStateOf<String?>(null) }
    val updaterVm: UpdaterSettingsViewModel = hiltViewModel()
    val updaterDialogRequested by updaterVm.downloadDialogRequested.collectAsStateWithLifecycle()
    LaunchedEffect(state.isLoading, state.boardBrand) {
        if (!state.isLoading) {
            if (settingsBoardWire == null) settingsBoardWire = state.boardBrand
            viewModel.loadProductSizes()
        }
    }

    if (showBoardModelDialog) {
        // FEAT-031: the one shared board picker — identical state + options
        // (Kilter / MoonBoard / Aurora family) across every call site. The
        // selection persists via the shared VM; this screen's board section
        // updates reactively from the prefs.
        BoardPickerDialog(
            onDismiss = { showBoardModelDialog = false },
            onSelected = {
                showBoardModelDialog = false
                settingsBoardWire = null
            },
            onFindViaGym = {
                showBoardModelDialog = false
                gymSearchNearby = false
                showGymSearch = true
            },
            onFindNearbyGym = {
                showBoardModelDialog = false
                gymSearchNearby = true
                showGymSearch = true
            },
            prefill = boardPickerWire
                ?.let(BoardBrand::fromWire)
                ?.takeIf { it.wireValue != state.boardBrand }
                ?.let {
                    BoardPickerPrefill(
                        brand = it,
                        source = BoardPickerPrefillSource.CLIMB,
                    )
                },
        )
    }
    if (showBoardConnection) {
        BleConnectionSheet(onDismiss = { showBoardConnection = false })
    }
    if (showGymSearch) {
        GymBoardSearchSheet(
            startNearby = gymSearchNearby,
            onClose = { showGymSearch = false },
            onFallbackToDirect = {
                showGymSearch = false
                showBoardModelDialog = true
            },
            onDismiss = { showGymSearch = false },
        )
    }


    SettingsLayout(
        startPage = startPage,
        isLoading = state.isLoading,
        openUpdates = updaterDialogRequested,
        onNavigateBack = onNavigateBack,
        onNavigateToAppShare = onNavigateToAppShare,
        onNavigateToPaintBox = onNavigateToPaintBox,
        banners = {
            RestTimerBannerSlot()
            SyncStatusBannerSlot()
            BleStatusArea()
        },
        externalPages = listOfNotNull(onNavigateToTrainingSettings?.let { SettingsPage.TRAINING to it }).toMap(),
    ) { page ->
        when (page) {
            // Opens the training area's settings screen; never a page here.
            SettingsPage.TRAINING -> Unit
            SettingsPage.DISPLAY -> {
                SettingsSectionCard {
                    LanguageSection()
                }
                SettingsSectionCard {
                    UnitsSection(unitsViewModel ?: hiltViewModel())
                }
                SettingsSectionCard {
                    DisplaySection(
                        gradeScale = state.gradeScale,
                        darkMode = state.darkMode,
                        keepScreenOn = state.keepScreenOn,
                        onGradeScaleChange = { viewModel.updateGradeScale(it) },
                        onDarkModeChange = { viewModel.updateDarkMode(it) },
                        onKeepScreenOnChange = { viewModel.updateKeepScreenOn(it) },
                    )
                }
            }
            SettingsPage.BOARD -> {
                val activeBoardBrand = BoardBrand.fromWire(state.boardBrand)
                val settingsCards = boardSettingsCards(activeBoardBrand)
                val settingsBoardBrand = (settingsBoardWire?.let(BoardBrand::fromWire) ?: activeBoardBrand)
                    .takeIf { brand -> settingsCards.any { it.brand == brand } }
                    ?: settingsCards.first().brand
                SettingsSectionCard {
                    BoardModelSection(
                        titleRes = R.string.settings_active_board_title,
                        descriptionRes = R.string.settings_active_board_desc,
                        boardModelName = run {
                            val brand = activeBoardBrand
                            val detail = when {
                                brand == BoardBrand.MOONBOARD ->
                                    state.moonBoardVariant?.displayName ?: ""
                                brand.usesAuroraProtocol && brand != BoardBrand.KILTER -> {
                                    val boardName = BoardConstants
                                        .auroraVariant(brand, state.boardLayoutId)?.displayName
                                        ?: brand.displayName
                                    if (state.boardProductSizeName.isNotBlank())
                                        "$boardName · ${state.boardProductSizeName}" else boardName
                                }
                                else -> state.boardProductSizeName
                            }
                            boardSelectionTitle(brand, state.boardLayoutId, detail)
                        },
                        onChangeModel = {
                            boardPickerWire = null
                            showBoardModelDialog = true
                        },
                    )
                }
                SettingsSectionCard {
                    SettingsGroupHeader(stringResource(R.string.settings_group_all_boards))
                    BoardSendModeSection(
                        singleConnectionMode = state.singleConnectionBoardSendMode,
                        multiConnectionMode = state.multiConnectionBoardSendMode,
                        onSingleConnectionModeChange =
                            viewModel::updateSingleConnectionBoardSendMode,
                        onMultiConnectionModeChange =
                            viewModel::updateMultiConnectionBoardSendMode,
                    )
                    HorizontalDivider()
                    BleAutoDisconnectSection(
                        bleAutoDisconnectSeconds = state.bleAutoDisconnectSeconds,
                        onAutoDisconnectChange = { viewModel.updateBleAutoDisconnect(it) },
                    )
                }
                // Board-wide by design: LedEffectSupport says which boards show
                // effects, so the card stays put when more boards join.
                SettingsSectionCard {
                    LedEffectsSection(
                        state = state.ledEffects,
                        onSelect = viewModel::setLedAnimation,
                        onKeepRunningChange = viewModel::setLedEffectsInBackground,
                        onStrobeNoticeSeen = viewModel::confirmLedStrobeNotice,
                        onConnect = { showBoardConnection = true },
                    )
                }
                SettingsSectionCard {
                    SettingsInfoHeading(
                        title = stringResource(R.string.settings_group_selected_board),
                        description = stringResource(R.string.settings_board_hub_desc),
                    )
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        settingsCards.forEach { card ->
                            BoardHubCard(
                                card = card,
                                selectedForSettings = settingsBoardBrand == card.brand,
                                onSelect = { settingsBoardWire = card.brand.wireValue },
                            )
                        }
                    }
                    Text(
                        stringResource(R.string.settings_board_viewing, settingsBoardBrand.displayName),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    if (settingsBoardBrand == BoardBrand.MOONBOARD) {
                        MoonBoardLedPositionSection(
                            ledMode = state.moonBoardLedMode,
                            onModeChange = viewModel::updateMoonBoardLedMode,
                        )
                    }
                    if (showsKilterLedColors(settingsBoardBrand)) {
                        HorizontalDivider()
                        LedColorSection(
                            ledColors = state.ledColors,
                            onColorChange = { roleId, colorByte -> viewModel.updateLedColor(roleId, colorByte) },
                            onResetColors = { viewModel.resetLedColors() },
                            onKilterColors = { viewModel.setKilterColors() }
                        )
                    }
                }
                SettingsSectionCard {
                    DualBoulderSettingsSection(
                        allowOverlap = state.dualBoulderAllowOverlap,
                        customColorsEnabled = state.dualBoulderCustomColorsEnabled,
                        customLedColors = state.dualBoulderLedColors,
                        onAllowOverlapChange = viewModel::updateDualBoulderAllowOverlap,
                        onCustomColorsEnabledChange = viewModel::updateDualBoulderCustomColorsEnabled,
                        onColorChange = viewModel::updateDualBoulderLedColor,
                        onResetColors = viewModel::resetDualBoulderLedColors,
                    )
                }
            }
            SettingsPage.TIMERS -> {
                SettingsSectionCard {
                    RestTimerSection(
                        restTimer = state.restTimer,
                        onDurationChange = { viewModel.updateRestTimerDuration(it) },
                        onAutoStartChange = { viewModel.updateRestTimerAutoStart(it) }
                    )
                }
                SettingsSectionCard {
                    RoutePlaybackSection(
                        routePlayback = state.routePlayback,
                        onFrameSpeedChange = { viewModel.updateRouteFrameSpeed(it) },
                        onUseSetterSpeedChange = { viewModel.updateRouteUseSetterSpeed(it) },
                        onCountdownChange = { viewModel.updateRouteCountdown(it) },
                        onCountdownSecondsChange = { viewModel.updateRouteCountdownSeconds(it) },
                        onAutoLoopChange = { viewModel.updateRouteAutoLoop(it) }
                    )
                }
            }
            SettingsPage.SHARING -> {
                SettingsSectionCard {
                    ClimbSharingSection(
                        climbSharing = state.climbSharing,
                        onSharingChange = { viewModel.updateNearbyClimbSharing(it) },
                        relayManualStart = state.relayManualStart,
                        onRelayManualStartChange = { viewModel.updateRelayManualStart(it) },
                        relayDisclosureSeen = state.relayDisclosureSeen,
                    )
                    // Phones that cannot advertise never share, so never get renamed.
                    if (state.climbSharing.advertisingSupported != false) {
                        RelayBluetoothNameSection()
                    }
                }
            }
            SettingsPage.ACCOUNT -> {
                SettingsSectionCard {
                    AccountKeysSection(
                        onNavigateToKeyManagement = onNavigateToKeyManagement,
                        onNavigateToNostrProfile = onNavigateToNostrProfile,
                    )
                }
            }
            SettingsPage.IMPORTS -> {
                LaunchedEffect(state.kilterAccount.isConnected) {
                    if (state.kilterAccount.isConnected) viewModel.loadKilterPublishQueueStats()
                }
                SettingsSectionCard {
                    KilterAccountSection(
                        state = state.kilterAccount,
                        onShowLogin = { viewModel.showKilterLogin() },
                        onDismissLogin = { viewModel.dismissKilterLogin() },
                        onEmailChanged = { viewModel.updateKilterEmail(it) },
                        onPasswordChanged = { viewModel.updateKilterPassword(it) },
                        onLogin = { viewModel.kilterLogin() },
                        onImportOneTime = { viewModel.kilterImportOneTime() },
                        onImportPersistent = { viewModel.kilterImportPersistent() },
                        onDismissPreview = { viewModel.dismissKilterPreview() },
                        onSyncNow = { viewModel.kilterSyncNow() },
                        onPushEnabledChanged = { viewModel.setKilterPushEnabled(it) },
                        onClimbPublishEnabledChanged = { viewModel.setKilterClimbPublishEnabled(it) },
                        onDisconnect = { viewModel.kilterDisconnect() },
                        onShowDisconnectConfirm = { viewModel.showKilterDisconnectConfirm() },
                        onDismissDisconnectConfirm = { viewModel.dismissKilterDisconnectConfirm() },
                        onDismissResult = { viewModel.dismissKilterResult() },
                        onRetryPublishQueueNow = { viewModel.retryKilterPublishQueueNow() },
                        onRetryUpload = { viewModel.retryKilterUpload() },
                        onReportUpload = onReportKilterUpload,
                        onUploadImported = { viewModel.uploadImportedKilterLogs() },
                        onLoadNotUploaded = { viewModel.loadKilterNotUploaded() },
                    )
                }
                SettingsSectionCard {
                    ShinyWallAccountSection()
                }
                SettingsSectionCard {
                    BoardLogbookImportSection(
                        onNavigateToAuroraMigration = onNavigateToAuroraMigration,
                        onNavigateToMoonBoardCsvImport = onNavigateToMoonBoardCsvImport,
                    )
                }
            }
            SettingsPage.CATALOGUES -> {
                BoardSyncInlineCard()
                SettingsSectionCard {
                    BoardSyncSection(
                        syncInterval = state.syncInterval,
                        onSyncIntervalChange = { viewModel.updateSyncInterval(it) },
                    )
                }
            }
            SettingsPage.BACKUP -> {
                SettingsSectionCard {
                    BackupSettingsSection(
                        state = backupState,
                        onSetBackupEnabled = { backupViewModel.setBackupEnabled(it) },
                        onSetInterval = { backupViewModel.setInterval(it) },
                        onRunBackupNow = { backupViewModel.runBackupNow() },
                        onTriggerRestore = { backupViewModel.triggerManualRestore() },
                        onRequestDeleteRemote = { backupViewModel.requestDeleteRemoteBackups() },
                        onNavigateToKeyManagement = onNavigateToKeyManagement,
                    )
                }
                SettingsSectionCard {
                    AppDataTransferSection(
                        deleteSuccess = state.deleteSuccess,
                        onNavigateToImport = onNavigateToImport,
                        onNavigateToExport = onNavigateToExport,
                        onDismissDeleteSuccess = { viewModel.dismissDeleteSuccess() },
                    )
                }
            }
            SettingsPage.DELETE -> {
                SettingsSectionCard {
                    FoodDataStorageSection(foodDataViewModel ?: hiltViewModel())
                }
                val sprayModels = sprayModelViewModel ?: hiltViewModel<SprayModelStorageViewModel>()
                val sprayModel by sprayModels.model.collectAsStateWithLifecycle()
                if (sprayModel == HoldModelStore.State.Ready) {
                    SettingsSectionCard {
                        SprayModelStorageSection(onRemove = sprayModels::remove)
                    }
                }
                SettingsSectionCard {
                    DataDeletionSection(
                        showDeleteBoardDataDialog = state.showDeleteBoardDataDialog,
                        showDeleteUserDataDialog = state.showDeleteUserDataDialog,
                        isDeletingBoardData = state.isDeletingBoardData,
                        selectedBrands = state.deleteDialogSelection,
                        onShowDeleteBoardDataDialog = { viewModel.showDeleteBoardDataDialog() },
                        onShowDeleteUserDataDialog = { viewModel.showDeleteUserDataDialog() },
                        onToggleBrand = { viewModel.toggleDeleteDialogBrand(it) },
                        onToggleSelectAll = { viewModel.toggleDeleteDialogSelectAll() },
                        onDismissDeleteDialog = { viewModel.dismissDeleteDialog() },
                        onDeleteBoardData = { viewModel.deleteBoardData() },
                        onDeleteUserBoardData = { viewModel.deleteUserBoardData() },
                    )
                    DataResultMessage(
                        message = state.deleteSuccess,
                        onDismiss = viewModel::dismissDeleteSuccess,
                    )
                }
            }
            SettingsPage.UPDATES -> {
                SettingsSectionCard {
                    UpdaterSettingsSection(viewModel = updaterVm)
                }
            }
            SettingsPage.SUPPORT -> {
                // Also runs on return from a thread, which may have cleared a badge.
                LaunchedEffect(Unit) { viewModel.refreshUnreadMessages() }
                SettingsSectionCard {
                    DevContactSection(
                        unreadChat = state.unreadChat,
                        unreadBugs = state.unreadBugs,
                        unreadFeatures = state.unreadFeatures,
                        unreadCrashes = state.unreadCrashes,
                        unreadAnnouncements = state.unreadAnnouncements,
                        crashReportOptIn = state.crashReportOptIn,
                        announcementsEnabled = state.announcementsEnabled,
                        categoryRelease = state.announcementCatRelease,
                        categoryIssue = state.announcementCatIssue,
                        categoryTip = state.announcementCatTip,
                        categoryGeneral = state.announcementCatGeneral,
                        queuedCount = state.queuedCount,
                        onNavigateToChat = onNavigateToChat,
                        onNavigateToAnnouncements = onNavigateToAnnouncements,
                        onNavigateToBugReports = onNavigateToBugReports,
                        onNavigateToFeatureRequests = onNavigateToFeatureRequests,
                        onNavigateToCrashReports = onNavigateToCrashReports,
                        onDonateClick = onDonateClick,
                        onCrashReportOptInChange = { viewModel.updateCrashReportOptIn(it) },
                        onAnnouncementsEnabledChange = { viewModel.updateAnnouncementsEnabled(it) },
                        onCategoryChange = { cat, enabled -> viewModel.updateAnnouncementCategory(cat, enabled) },
                        onDrainQueue = { viewModel.drainQueue() }
                    )
                }
            }
            SettingsPage.COMMUNITY -> {
                val uriHandler = LocalUriHandler.current
                val context = LocalContext.current
                SettingsSectionCard {
                    CommunityJoinSection(onJoin = { uriHandler.openUriOrToast(context, COMMUNITY_JOIN_URL) })
                }
            }
            SettingsPage.ABOUT -> {
                SettingsSectionCard {
                    AppInfoSection(
                        easterAnimationsUnlocked = state.easterAnimationsUnlocked,
                        isAnimating = state.isAnimating,
                        isBleConnected = viewModel.isBleConnected(),
                        onUnlockEasterAnimations = { viewModel.unlockEasterAnimations() },
                        onPlayEasterAnimation = { viewModel.playEasterAnimation() },
                        onStopAnimation = { viewModel.stopAnimation() }
                    )
                }
                SettingsDestinationRow(
                    title = stringResource(R.string.settings_share_title),
                    summary = stringResource(R.string.settings_share_desc),
                    icon = Icons.Outlined.Share,
                    onClick = onNavigateToAppShare,
                )
                val uriHandler = LocalUriHandler.current
                val context = LocalContext.current
                SettingsDestinationRow(
                    title = stringResource(R.string.settings_licenses_title),
                    summary = stringResource(R.string.settings_licenses_desc),
                    icon = Icons.Outlined.Gavel,
                    onClick = onNavigateToLicenses,
                )
                // #63: the hold-type review and label check are test-build tooling; release builds never show them.
                if (BuildConfig.DEBUG) {
                    SettingsDestinationRow(
                        title = stringResource(R.string.settings_hold_review_title),
                        summary = stringResource(R.string.settings_hold_review_desc),
                        icon = Icons.Outlined.Checklist,
                        onClick = onNavigateToHoldTypeReview,
                    )
                    SettingsDestinationRow(
                        title = stringResource(R.string.settings_hold_check_title),
                        summary = stringResource(R.string.settings_hold_check_desc),
                        icon = Icons.Outlined.Checklist,
                        onClick = onNavigateToHoldTypeCheck,
                    )
                }
                SettingsDestinationRow(
                    title = stringResource(R.string.settings_privacy_title),
                    summary = stringResource(R.string.settings_privacy_desc),
                    icon = Icons.Outlined.Policy,
                    onClick = { uriHandler.openUriOrToast(context, PRIVACY_NOTICE_URL) },
                )
                SettingsDestinationRow(
                    title = stringResource(R.string.settings_source_title),
                    summary = stringResource(R.string.settings_source_desc),
                    icon = Icons.Outlined.Code,
                    onClick = { uriHandler.openUriOrToast(context, SOURCE_CODE_URL) },
                )
            }
        }
    }

    // FEAT-002: Restore confirmation + negative-outcome dialogs rendered
    // outside the Scaffold content so they overlay the full screen.
    backupState.pendingRestore?.let { info ->
        BackupRestoreDialog(
            info = info,
            catalogueLoading = backupState.catalogueLoading,
            onConfirm = { backupViewModel.confirmRestore() },
            onDismiss = { backupViewModel.dismissRestoreDialog() },
        )
    }
    if (backupState.showDeleteRemoteConfirm) {
        DeleteRemoteBackupsDialog(
            onConfirm = { backupViewModel.confirmDeleteRemoteBackups() },
            onDismiss = { backupViewModel.dismissDeleteRemoteConfirm() },
        )
    }
    backupState.snackbar?.let { snackbar ->
        val message: String = when (snackbar) {
            BackupSettingsState.Snackbar.NoBackupFound ->
                stringResource(R.string.settings_backup_no_backup_found)
            BackupSettingsState.Snackbar.CheckDecryptFailed ->
                stringResource(R.string.settings_backup_check_decrypt_failed)
            BackupSettingsState.Snackbar.BlobUnreachable ->
                stringResource(R.string.settings_backup_blob_unreachable)
            is BackupSettingsState.Snackbar.CheckError ->
                stringResource(R.string.settings_backup_check_error, snackbar.detail)
            BackupSettingsState.Snackbar.RestoreFailed ->
                stringResource(R.string.settings_backup_restore_failed)
            is BackupSettingsState.Snackbar.RestoreSucceeded ->
                stringResource(
                    R.string.settings_backup_restored,
                    snackbar.logbookEntries,
                    snackbar.lists,
                ) + (if (snackbar.linksPending) " " + stringResource(R.string.restore_links_pending) else "") +
                    if (snackbar.trainingFailed) " " + stringResource(R.string.import_training_part_failed) else ""
            BackupSettingsState.Snackbar.BackupSucceeded ->
                stringResource(R.string.settings_backup_succeeded)
            is BackupSettingsState.Snackbar.BackupFailed ->
                snackbar.reason?.let { localizedBackupErrorReason(it) }
                    ?: stringResource(R.string.settings_backup_failed)
            is BackupSettingsState.Snackbar.RemoteBackupsDeleted -> {
                // Compose a multi-line report: how many relays /
                // Blossom servers ack'd the deletion, plus the honest
                // Nostr-deletion caveat that third-party mirrors may
                // still retain copies.
                val ok = snackbar.notes.isEmpty() &&
                    snackbar.relaysAttempted > 0 &&
                    snackbar.relaysAccepted == snackbar.relaysAttempted &&
                    (snackbar.blossomAttempted == 0 ||
                        snackbar.blossomAccepted == snackbar.blossomAttempted)
                val header = stringResource(
                    if (ok) R.string.settings_backup_delete_remote_done_header
                    else R.string.settings_backup_delete_remote_partial_header,
                )
                val relayLine = stringResource(
                    R.string.settings_backup_delete_remote_relays_line,
                    snackbar.relaysAccepted,
                    snackbar.relaysAttempted,
                )
                val blossomLine = if (snackbar.blossomAttempted == 0) {
                    stringResource(R.string.settings_backup_delete_remote_no_blob)
                } else {
                    stringResource(
                        R.string.settings_backup_delete_remote_blossom_line,
                        snackbar.blossomAccepted,
                        snackbar.blossomAttempted,
                    )
                }
                val caveat = stringResource(R.string.settings_backup_delete_remote_caveat)
                // Resolve each note's localized text BEFORE joinToString —
                // joinToString's transform lambda is not a @Composable
                // scope, so stringResource(...) calls inside it would fail
                // to compile.
                val localizedNotes = snackbar.notes.map { localizedDeleteRemoteNote(it) }
                val notesBlock = if (localizedNotes.isEmpty()) "" else
                    "\n\n" + localizedNotes.joinToString("\n") { "• $it" }
                "$header\n\n$relayLine\n$blossomLine\n\n$caveat$notesBlock"
            }
        }
        AlertDialog(
            onDismissRequest = { backupViewModel.consumeSnackbar() },
            confirmButton = {
                TextButton(onClick = { backupViewModel.consumeSnackbar() }) {
                    Text(stringResource(R.string.action_close))
                }
            },
            text = { Text(message) },
        )
    }

    // FEAT-027: MoonBoard catalogue-sync result, surfaced after the user
    // selects a MoonBoard variant in the board picker.
    state.moonBoardSyncMessage?.let { syncMessage ->
        AlertDialog(
            onDismissRequest = { viewModel.dismissMoonBoardSyncMessage() },
            confirmButton = {
                TextButton(onClick = { viewModel.dismissMoonBoardSyncMessage() }) {
                    Text(stringResource(R.string.action_close))
                }
            },
            text = { Text(syncMessage) },
        )
    }
}

@Composable
internal fun BoardHubCard(
    card: BoardSettingsCard,
    selectedForSettings: Boolean,
    onSelect: () -> Unit,
) {
    val activeLabel = stringResource(R.string.settings_board_active_badge)
    OutlinedCard(
        modifier = Modifier
            .widthIn(min = 112.dp, max = 176.dp)
            .heightIn(min = 48.dp)
            .testTag("settings_board_card_${card.brand.wireValue}")
            .selectable(
                selected = selectedForSettings,
                onClick = onSelect,
                role = Role.RadioButton,
            )
            .semantics {
                selected = selectedForSettings
                if (card.isActive) stateDescription = activeLabel
            },
        colors = CardDefaults.outlinedCardColors(
            containerColor = if (selectedForSettings) {
                MaterialTheme.colorScheme.secondaryContainer
            } else MaterialTheme.colorScheme.surface
        ),
        border = CardDefaults.outlinedCardBorder().copy(
            width = if (selectedForSettings) 2.dp else 1.dp,
        ),
    ) {
        Column(
            Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(card.brand.displayName, fontWeight = FontWeight.Bold)
            if (card.isActive) {
                Text(
                    activeLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

internal fun showsKilterLedColors(boardBrand: BoardBrand): Boolean =
    boardBrand == BoardBrand.KILTER

/**
 * Map a [BackupErrorReason] to its locale-aware user-facing string.
 * The dev-facing English form is in `BackupException.message` (logcat /
 * crash reports); this composable owns the user-visible text.
 */
@Composable
private fun localizedBackupErrorReason(reason: BackupErrorReason): String = when (reason) {
    is BackupErrorReason.BlobUploadFailed -> if (reason.authDetail.isNullOrBlank()) {
        stringResource(R.string.backup_error_blob_upload_failed, reason.total)
    } else {
        stringResource(
            R.string.backup_error_blob_upload_failed_with_detail,
            reason.total,
            reason.authDetail,
        )
    }
    BackupErrorReason.AmberNeedsAutoApprove ->
        stringResource(R.string.backup_error_amber_needs_auto_approve)
    is BackupErrorReason.BlobNotVisibleAfterUpload ->
        stringResource(R.string.backup_error_blob_not_visible, reason.total)
    is BackupErrorReason.PointerEventNotDurable ->
        stringResource(R.string.backup_error_pointer_not_durable, reason.attempted)
    is BackupErrorReason.KeyEventNotDurable ->
        stringResource(R.string.backup_error_key_event_not_durable, reason.attempted)
    BackupErrorReason.DataKeyUnwrapFailed ->
        stringResource(R.string.backup_error_data_key_unwrap_failed)
    BackupErrorReason.PointerListsNoUsableServers ->
        stringResource(R.string.backup_error_pointer_lists_no_servers)
    is BackupErrorReason.PlaintextSizeCap ->
        stringResource(R.string.backup_error_plaintext_size_cap)
    BackupErrorReason.KeyFetchAmbiguous ->
        stringResource(R.string.backup_error_key_fetch_ambiguous)
    // Fall-through `Other` carries an unstructured string that is dev-
    // facing only; route it through the existing generic-detail string
    // so the user sees a localized prefix instead of just the raw text.
    is BackupErrorReason.Other ->
        stringResource(R.string.settings_backup_failed_detail, reason.message)
}

/** Map a [DeleteRemoteNote] to its locale-aware bullet text in the opt-out report dialog. */
@Composable
private fun localizedDeleteRemoteNote(note: DeleteRemoteNote): String = when (note) {
    DeleteRemoteNote.DTagDerivationFailed ->
        stringResource(R.string.delete_remote_note_dtag_derivation_failed)
    DeleteRemoteNote.NoWriteRelays ->
        stringResource(R.string.delete_remote_note_no_write_relays)
    DeleteRemoteNote.NoRelayAcceptedDeletion ->
        stringResource(R.string.delete_remote_note_no_relay_accepted)
    is DeleteRemoteNote.PartialRelayAccept ->
        stringResource(R.string.delete_remote_note_partial_relay_accept, note.accepted, note.attempted)
    DeleteRemoteNote.RelayPublishThrew ->
        stringResource(R.string.delete_remote_note_relay_publish_threw)
    DeleteRemoteNote.BlossomAuthFailed ->
        stringResource(R.string.delete_remote_note_blossom_auth_failed)
    DeleteRemoteNote.BlossomFullyRejected ->
        stringResource(R.string.delete_remote_note_blossom_fully_rejected)
    is DeleteRemoteNote.BlossomPartial ->
        stringResource(R.string.delete_remote_note_blossom_partial, note.accepted, note.attempted)
    is DeleteRemoteNote.TombstonePublishFailed ->
        stringResource(
            R.string.delete_remote_note_tombstone_publish_failed,
            note.backupAccepted,
            note.keyAccepted,
            note.attempted,
        )
    is DeleteRemoteNote.UnexpectedError ->
        stringResource(R.string.delete_remote_note_unexpected_error, note.type)
}

/** Public privacy notice for the site and the app (README "Privacy notice"). */
private const val PRIVACY_NOTICE_URL = "https://cruxcoach.org/privacy.html"

/** Primary repository (README: GitHub primary, Codeberg mirror). */
private const val SOURCE_CODE_URL = "https://github.com/CruxCoach/CruxCoach"
