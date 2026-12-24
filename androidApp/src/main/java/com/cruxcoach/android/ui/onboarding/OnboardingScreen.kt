package com.cruxcoach.android.ui.onboarding

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.automirrored.filled.Login
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.*
import com.cruxcoach.android.ui.aurora.AuroraMigrationViewModel
import com.cruxcoach.android.ui.aurora.MigrationFlowContent
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import com.cruxcoach.android.ui.board.sync.BoardSyncViewModel
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.common.InfoHeading
import com.cruxcoach.android.data.SyncInterval
import com.cruxcoach.android.nostr.SignerMode
import com.cruxcoach.android.ui.board.sync.BoardSyncInlineCard
import com.cruxcoach.android.ui.common.AlertDialog
import com.cruxcoach.android.ui.common.BackupKeyWarningCard
import com.cruxcoach.android.ui.theme.*
import com.cruxcoach.domain.board.BoardBrand

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OnboardingScreen(
    onComplete: () -> Unit,
    onNavigateToKeyImport: () -> Unit = {},
    onNavigateToKeyManagement: () -> Unit = {},
    onNavigateToMoonBoardImport: () -> Unit = {},
    onNavigateToDataImport: () -> Unit = {},
    viewModel: OnboardingViewModel = hiltViewModel(),
    boardSyncViewModel: BoardSyncViewModel = hiltViewModel(),
    bleViewModel: com.cruxcoach.android.ui.board.BleConnectionViewModel = hiltViewModel(),
) {
    val bleModel = bleViewModel
    val ble by bleModel.state.collectAsStateWithLifecycle()
    var showBle by rememberSaveable { mutableStateOf(false) }
    if (showBle) com.cruxcoach.android.ui.board.BleConnectionSheet(
        onDismiss = { showBle = false }, neutralDiscovery = true, viewModel = bleModel,
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    var downloadSelection by rememberSaveable { mutableStateOf<Set<BoardBrand>?>(null) }
    var downloadsConfirmed by rememberSaveable { mutableStateOf(false) }
    var confirmingDownloads by androidx.compose.runtime.remember { mutableStateOf(false) }
    var downloadSelectionFailed by androidx.compose.runtime.remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    // Somebody who got the APK from a friend's hotspot is still on that network. Look for the
    // sender before asking which catalogues to load, so the first screen can show what this
    // sender really has instead of every family as if it were downloadable here.
    val syncState by boardSyncViewModel.state.collectAsStateWithLifecycle()
    // Only while the first step can present an offer; later steps have no place for it.
    LaunchedEffect(state.currentStep) {
        if (state.currentStep == OnboardingStep.BOARD_SETUP) boardSyncViewModel.probeOnboardingShare()
    }
    val shareOffer = syncState.pendingDiscoveredShare?.takeIf { syncState.discoveredShareInline }
    val shareHost = shareOffer?.let { offer ->
        runCatching { android.net.Uri.parse(offer.baseUrl).host }.getOrNull() ?: offer.baseUrl
    }
    val shareChoice = shareOffer?.let { offer ->
        val offered = com.cruxcoach.android.ui.board.sync.offeredCatalogues(offer.manifest)
        // Nothing declared (an older sender still preparing its snapshot): no inline choice.
        if (offered.isEmpty()) null
        // A first run has made no choice yet: everything the sender offers starts ticked.
        else com.cruxcoach.android.ui.board.sync.rememberShareChoice(offer.baseUrl, offered, savedSelection = null)
    }
    LaunchedEffect(shareOffer, shareChoice) {
        // An offer this screen cannot present must not stay claimed by it: hand it back to
        // the ordinary dialog, or nothing would ever ask the receiver and nothing would load.
        if (shareOffer != null && shareChoice == null) boardSyncViewModel.presentDiscoveredShareAsDialog()
    }
    LaunchedEffect(state.currentStep) {
        if (downloadSelection == null || (downloadsConfirmed && state.currentStep == OnboardingStep.BOARD_SETUP)) {
            downloadSelection = boardSyncViewModel.initialDownloadSelection()
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        OnboardingProgressHeader(state.currentStep)

        AnimatedContent(
            targetState = state.currentStep,
            modifier = Modifier.weight(1f),
            label = "onboarding_step",
        ) { step ->
            when (step) {
                OnboardingStep.BOARD_SETUP -> BoardSetupStep(
                    state = state,
                    downloadSelection = downloadSelection,
                    onDownloadSelectionChange = { downloadSelection = it },
                    shareHost = shareHost,
                    shareChoice = shareChoice,
                    onUseInternetInstead = { boardSyncViewModel.dismissDiscoveredShare() },
                    onConnect = { showBle = true },
                    bleSearchOpen = showBle,
                    suggestedBrand = onboardingBoardSuggestion(ble.connectedBoard),
                )
                // Compatibility-only state from an interrupted older
                // onboarding: continue into the new second screen.
                OnboardingStep.PRIVACY -> DataSetupStep(
                    state, viewModel, onNavigateToMoonBoardImport, onNavigateToDataImport, boardSyncViewModel,
                )
                OnboardingStep.KILTER -> DataSetupStep(
                    state = state,
                    viewModel = viewModel,
                    onNavigateToMoonBoardImport = onNavigateToMoonBoardImport,
                    onNavigateToDataImport = onNavigateToDataImport,
                    boardSyncViewModel = boardSyncViewModel,
                )
            }
        }

        // Wrap actions onto full-width rows for large accessibility text.
        FlowRow(
            maxItemsInEachRow = if (androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.3f) 1 else 2,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (state.currentStep != OnboardingStep.BOARD_SETUP) {
                OutlinedButton(
                    onClick = { viewModel.previousStep() },
                    modifier = Modifier.weight(1f).testTag("onboarding_back_button"),
                    enabled = !state.restoreInProgress && !state.isSaving,
                ) {
                    Text(stringResource(R.string.action_back))
                }
            }

            when (state.currentStep) {
                OnboardingStep.BOARD_SETUP -> {
                    val fromShare = shareChoice?.shareBrands.orEmpty()
                    Button(
                        onClick = {
                            if (shareChoice != null && fromShare.isNotEmpty()) {
                                // This tap IS the consent the offer needs: it names the sender,
                                // lists what is taken, and nothing was transferred before it.
                                boardSyncViewModel.confirmDiscoveredShare(fromShare, shareChoice.onlineBrands)
                                downloadsConfirmed = true
                                viewModel.nextStep()
                                return@Button
                            }
                            val selected = if (shareChoice != null) {
                                // Nothing wanted from the sender: an ordinary download of the rest.
                                boardSyncViewModel.dismissDiscoveredShare()
                                shareChoice.onlineBrands
                            } else downloadSelection ?: return@Button
                            confirmingDownloads = true
                            downloadSelectionFailed = false
                            scope.launch {
                                try {
                                    boardSyncViewModel.confirmOnboardingDownloads(selected)
                                    downloadsConfirmed = true
                                    viewModel.nextStep()
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    downloadSelectionFailed = true
                                } finally {
                                    confirmingDownloads = false
                                }
                            }
                        },
                        enabled = downloadSelection != null && !confirmingDownloads,
                        modifier = Modifier.weight(1f).testTag("onboarding_next_button"),
                        colors = ButtonDefaults.buttonColors(containerColor = OrangeAccent),
                    ) {
                        if (confirmingDownloads) {
                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(stringResource(when {
                            fromShare.isNotEmpty() -> R.string.setup_confirm_share
                            shareChoice != null && shareChoice.onlineBrands.isEmpty() -> R.string.action_next
                            shareChoice == null && downloadSelection.isNullOrEmpty() -> R.string.action_next
                            else -> R.string.setup_confirm_downloads
                        }))
                    }
                }
                OnboardingStep.PRIVACY -> {
                    // Gate "Weiter" when the user picked RESTORE and hasn't
                    // taken any terminal action yet. Terminal actions are:
                    //  (a) a successful restore, OR
                    //  (b) the auto-check came back empty after a signed-in
                    //      account — the user has seen "no backup for this
                    //      account" and can knowingly proceed, which will
                    //      create a fresh backup on the next sync.
                    // Without (b) a user who signs in via Amber and has no
                    // pre-existing backup is stuck: nothing to restore, no
                    // import to redo, and Next disabled — they'd have to
                    // switch back to "Neu starten" which is confusing.
                    val restoreIncomplete = state.backupOptIn &&
                        state.backupChoice == BackupChoice.RESTORE &&
                        !state.restoreSucceeded &&
                        !state.noBackupFoundForKey
                    Button(
                        onClick = { viewModel.nextStep() },
                        enabled = !state.isCheckingForBackup &&
                            !state.restoreInProgress &&
                            !restoreIncomplete,
                        modifier = Modifier.weight(1f).testTag("onboarding_next_button"),
                        colors = ButtonDefaults.buttonColors(containerColor = OrangeAccent),
                    ) {
                        Text(stringResource(R.string.action_next))
                    }
                }
                OnboardingStep.KILTER -> {
                    // No separate "Überspringen" here — tapping "Fertig"
                    // without a Kilter connect has the same effect, so the
                    // extra button was just noise. The Info-Card below
                    // explains that skipping is the same as pressing Fertig.
                    Button(
                        onClick = { viewModel.completeOnboarding(onComplete) },
                        enabled = !state.isSaving,
                        modifier = Modifier.weight(1f).testTag("onboarding_finish_button"),
                        colors = ButtonDefaults.buttonColors(containerColor = OrangeAccent),
                    ) {
                        if (state.isSaving) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                color = MaterialTheme.colorScheme.onPrimary,
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Text(stringResource(R.string.onboarding_start_cruxcoach))
                        }
                    }
                }
            }
        }

        if (downloadSelectionFailed) {
            Text(
                stringResource(R.string.onboarding_download_selection_failed),
                color = ErrorRed,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        if (state.error != null) {
            Text(
                text = state.error ?: "",
                color = ErrorRed,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }

    // Pre-restart confirm dialog (RESTORE path only).
    if (state.showRestartConfirm) {
        AlertDialog(
            onDismissRequest = { viewModel.dismissRestartConfirm() },
            title = { Text(stringResource(R.string.account_restore_title)) },
            text = { Text(stringResource(R.string.onboarding_restart_confirm_body)) },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.confirmKeyImportNavigation(onNavigateToKeyImport)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = OrangeAccent),
                ) {
                    Text(stringResource(R.string.action_next))
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissRestartConfirm() }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    // Restore-found dialog overlays everything.
    state.pendingRestore?.let { info ->
        val sizeKb = info.pointer.size / 1024
        AlertDialog(
            onDismissRequest = {
                if (!state.restoreInProgress) viewModel.dismissOnboardingRestore()
            },
            title = { Text(stringResource(R.string.settings_backup_restore_dialog_title)) },
            text = {
                if (state.restoreInProgress) {
                    // Phase-aware progress copy. The restore pipeline
                    // blocks on the board-sync gate during the climbs-
                    // table import; without explicit copy the dialog
                    // looked frozen for the 1–3 minutes the gate took
                    // on a fresh install (Blossom CDN download +
                    // decompression + bulk insert of ~190K climbs).
                    androidx.compose.foundation.layout.Row(
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            strokeWidth = 2.dp,
                        )
                        Text(stringResource(R.string.onboarding_restore_progress_active))
                    }
                } else {
                    Text(
                        stringResource(
                            R.string.onboarding_restore_dialog_body,
                            if (sizeKb < 1024) "$sizeKb KB" else "${sizeKb / 1024} MB",
                        ),
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = { viewModel.confirmOnboardingRestore() },
                    enabled = !state.restoreInProgress,
                ) {
                    Text(stringResource(R.string.settings_backup_restore_confirm))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { viewModel.dismissOnboardingRestore() },
                    enabled = !state.restoreInProgress,
                ) {
                    Text(stringResource(R.string.settings_backup_restore_cancel))
                }
            },
        )
    }
    if (state.restoreFailed) {
        AlertDialog(
            onDismissRequest = { viewModel.consumeRestoreFailure() },
            text = { Text(stringResource(R.string.settings_backup_restore_failed)) },
            confirmButton = {
                TextButton(onClick = { viewModel.consumeRestoreFailure() }) {
                    Text(stringResource(R.string.settings_backup_restore_cancel))
                }
            },
        )
    }
}

@Composable
private fun OnboardingProgressHeader(step: OnboardingStep) {
    val current = if (step == OnboardingStep.BOARD_SETUP) 1 else 2
    Column(Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.onboarding_progress_step, current, 2),
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        LinearProgressIndicator(progress = { current / 2f }, modifier = Modifier.fillMaxWidth().height(3.dp),
            color = OrangeAccent, trackColor = MaterialTheme.colorScheme.surfaceVariant)
    }
}

// ─── Step 1: Board setup (with inline welcome header) ─────────────────────

@Composable
private fun BoardSetupStep(
    state: OnboardingState,
    downloadSelection: Set<BoardBrand>?,
    onDownloadSelectionChange: (Set<BoardBrand>) -> Unit,
    shareHost: String?,
    shareChoice: com.cruxcoach.android.ui.board.sync.ShareChoice?,
    onUseInternetInstead: () -> Unit,
    onConnect: () -> Unit,
    bleSearchOpen: Boolean,
    suggestedBrand: BoardBrand?,
) {
    var showBoardModelDialog by rememberSaveable { mutableStateOf(false) }
    var showGymSearch by rememberSaveable { mutableStateOf(false) }
    var gymSearchNearby by rememberSaveable { mutableStateOf(false) }
    val previousBrand = BoardBrand.fromWire(state.boardBrand)
    var returnFromBluetooth by rememberSaveable { mutableStateOf(false) }
    var bluetoothSearched by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(bleSearchOpen) {
        if (returnFromBluetooth && !bleSearchOpen) {
            returnFromBluetooth = false
            bluetoothSearched = true
            showBoardModelDialog = true
        }
    }
    if (showBoardModelDialog) {
        // FEAT-031: the one shared board picker (same as Settings / Filter /
        // sync card) — identical state + the full board list incl. the Aurora
        // family. The selection persists via the shared VM.
        com.cruxcoach.android.ui.settings.BoardPickerDialog(
            deferDownloads = true,
            // Bluetooth knows best; failing that, a single family being loaded is the obvious
            // candidate for the board that is about to be changed.
            suggestedBrand = suggestedBrand
                ?: (shareChoice?.let { it.shareBrands + it.onlineBrands } ?: downloadSelection.orEmpty())
                    .singleOrNull(),
            bluetoothResult = if (!bluetoothSearched) null else suggestedBrand
                ?.let { com.cruxcoach.android.ui.settings.BluetoothFamilyResult.Detected(it) }
                ?: com.cruxcoach.android.ui.settings.BluetoothFamilyResult.None,
            onFindViaBluetooth = {
                returnFromBluetooth = true
                showBoardModelDialog = false
                onConnect()
            },
            onBoardChosen = {
                if (shareChoice != null) shareChoice.include(it)
                // The previous board's family was ticked as the default; the new board takes
                // its place. Families ticked on purpose stay — replacing the whole selection
                // dropped them.
                else onDownloadSelectionChange((downloadSelection.orEmpty() - previousBrand) + it)
            },
            onDismiss = { showBoardModelDialog = false },
            onSelected = { showBoardModelDialog = false },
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
        )
    }
    if (showGymSearch) {
        com.cruxcoach.android.ui.settings.GymBoardSearchSheet(
            startNearby = gymSearchNearby,
            deferDownloads = true,
            onBoardChosen = {
                if (shareChoice != null) shareChoice.include(it)
                // The previous board's family was ticked as the default; the new board takes
                // its place. Families ticked on purpose stay — replacing the whole selection
                // dropped them.
                else onDownloadSelectionChange((downloadSelection.orEmpty() - previousBrand) + it)
            },
            onClose = { showGymSearch = false },
            onFallbackToDirect = {
                showGymSearch = false
                showBoardModelDialog = true
            },
            onDismiss = { showGymSearch = false },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .testTag("onboarding_board_setup")
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        InfoHeading(stringResource(R.string.setup_board_title), stringResource(R.string.setup_confirm_model))
        // The board decides what the browser opens with. Whoever loads only MoonBoard while this
        // still says Kilter lands on "the catalogue for this board has not been downloaded" —
        // seen in the two-phone share test. The card it concerns says so itself, in one line,
        // and is already the way to change it: no separate notice, no second button. Silent
        // while nothing is ticked, because then there is nothing to contradict.
        val chosenFamilies = shareChoice?.let { it.shareBrands + it.onlineBrands } ?: downloadSelection.orEmpty()
        val boardNotLoaded = chosenFamilies.isNotEmpty() && BoardBrand.fromWire(state.boardBrand) !in chosenFamilies
        OutlinedCard(
            onClick = { showBoardModelDialog = true },
            border = if (boardNotLoaded) androidx.compose.foundation.BorderStroke(1.dp, OrangeAccent)
                else CardDefaults.outlinedCardBorder(),
            modifier = Modifier.fillMaxWidth().testTag("settings_change_active_board"),
        ) {
            Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(com.cruxcoach.android.ui.settings.boardSelectionTitle(
                        brand = BoardBrand.fromWire(state.boardBrand), layoutId = state.boardLayoutId,
                        detail = state.boardProductSizeName,
                    ), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                    if (boardNotLoaded) {
                        Text(
                            stringResource(R.string.setup_board_not_among_downloads),
                            style = MaterialTheme.typography.bodyMedium,
                            color = OrangeAccent,
                            modifier = Modifier.testTag("onboarding_board_not_loaded"),
                        )
                    }
                }
                Icon(Icons.Default.ChevronRight, contentDescription = stringResource(R.string.settings_board_model_change))
            }
        }
        if (shareChoice != null && shareHost != null) {
            // A sender is in reach: one heading says so, the rows show exactly what it has, and
            // the rest is what it is — boards that need the internet. No second question after
            // this screen. (A highlight card above the same heading said the same thing twice.)
            com.cruxcoach.android.ui.board.sync.ShareCatalogueChoice(
                host = shareHost, choice = shareChoice,
                title = stringResource(R.string.setup_share_found_title),
                modifier = Modifier.testTag("onboarding_share_offer"),
            )
            TextButton(
                onClick = onUseInternetInstead,
                modifier = Modifier.fillMaxWidth().testTag("onboarding_share_use_internet"),
            ) { Text(stringResource(R.string.setup_share_use_internet)) }
            return@Column
        }
        val all = BoardBrand.entries.filter { it.isInteractive }.toSet()
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.setup_catalogues_title), modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            TextButton(
                enabled = downloadSelection != null,
                onClick = { onDownloadSelectionChange(if (downloadSelection?.containsAll(all) == true) emptySet() else all) },
                modifier = Modifier.widthIn(max = 140.dp).testTag("setup_toggle_all_catalogues"),
            ) {
                Text(stringResource(if (downloadSelection?.containsAll(all) == true) R.string.setup_deselect_all else R.string.cd_select_all))
            }
            com.cruxcoach.android.ui.common.InfoButton(
                stringResource(R.string.setup_catalogues_title), stringResource(R.string.setup_catalogues_info))
        }
        downloadSelection?.let { selected ->
            com.cruxcoach.android.ui.board.sync.CatalogueSelectionRows(selected) { brand ->
                onDownloadSelectionChange(if (brand in selected) selected - brand else selected + brand)
            }
        }

    }
}

// ─── Step 2: Privacy + backup + inline restore ────────────────────────────

@Composable
private fun PrivacyStep(
    state: OnboardingState,
    viewModel: OnboardingViewModel,
    onNavigateToKeyManagement: () -> Unit = {},
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            stringResource(R.string.onboarding_privacy_title),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
        )
        Text(
            stringResource(R.string.onboarding_privacy_subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        BackupCard(state, viewModel, onNavigateToKeyManagement)

        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = InfoBlue.copy(alpha = 0.1f)),
            shape = RoundedCornerShape(12.dp),
        ) {
            Text(
                stringResource(R.string.onboarding_privacy_hint),
                modifier = Modifier.padding(12.dp),
                style = MaterialTheme.typography.bodySmall,
                color = InfoBlue,
            )
        }
    }
}

@Composable
private fun BackupCard(
    state: OnboardingState,
    viewModel: OnboardingViewModel,
    onNavigateToKeyManagement: () -> Unit = {},
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
        ),
        shape = RoundedCornerShape(16.dp),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(Icons.Default.Lock, null, tint = OrangeAccent, modifier = Modifier.size(32.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.settings_backup_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        stringResource(R.string.settings_backup_description),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = state.backupOptIn,
                    onCheckedChange = { viewModel.setBackupOptIn(it) },
                    modifier = Modifier.testTag("onboarding_backup_switch"),
                    colors = SwitchDefaults.colors(checkedTrackColor = OrangeAccent),
                )
            }

            AnimatedVisibility(visible = state.backupOptIn) {
                Column(
                    modifier = Modifier.padding(top = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    HorizontalDivider()

                    BackupChoiceRow(
                        selected = state.backupChoice == BackupChoice.FRESH,
                        title = stringResource(R.string.onboarding_backup_choice_fresh_title),
                        description = stringResource(R.string.onboarding_backup_choice_fresh_desc),
                        onSelect = { viewModel.setBackupChoice(BackupChoice.FRESH) },
                        testTag = "onboarding_backup_choice_fresh",
                    )

                    BackupChoiceRow(
                        selected = state.backupChoice == BackupChoice.RESTORE,
                        title = stringResource(R.string.onboarding_backup_choice_restore_title),
                        description = stringResource(R.string.onboarding_backup_choice_restore_desc),
                        onSelect = { viewModel.setBackupChoice(BackupChoice.RESTORE) },
                        testTag = "onboarding_backup_choice_restore",
                    )

                    if (state.backupChoice == BackupChoice.RESTORE) {
                        RestoreSubSection(state, viewModel)
                    }

                    HorizontalDivider()

                    // Frequency picker — onboarding lets the user choose
                    // MANUAL / DAILY / WEEKLY right away instead of forcing
                    // a trip through Settings after enabling. Default MANUAL
                    // (set on the OnboardingState) keeps the toggle-on flow
                    // surprise-free; pick a non-MANUAL here only if the user
                    // explicitly opts into a schedule.
                    Text(
                        stringResource(R.string.onboarding_backup_frequency_label),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SyncInterval.entries.forEach { interval ->
                            FilterChip(
                                selected = state.backupFrequency == interval,
                                onClick = { viewModel.setBackupFrequency(interval) },
                                label = { Text(stringResource(interval.labelRes)) },
                            )
                        }
                    }

                    // Backup-key warning — surfaces the single biggest
                    // footgun of the cloud-backup feature ("you lose your
                    // phone without saving the key, your backup is
                    // permanently inaccessible") right at the moment the
                    // user is enabling it. Buttons are intentionally null
                    // here: during onboarding the key may not yet exist
                    // and we don't want to derail the linear flow with
                    // navigation hops; the post-onboarding hint points to
                    // Settings → CruxCoach Account where the key lives.
                    BackupKeyWarningCard(
                        // SignerMode is always LOCAL during fresh-install
                        // onboarding — Amber-pair only happens later in
                        // Settings. RESTORE-via-Amber is a deeper edge
                        // case still represented as LOCAL here.
                        signerMode = SignerMode.LOCAL,
                        onOpenAccount = onNavigateToKeyManagement,
                        // Onboarding ViewModel is NavBackStackEntry-scoped
                        // so its state survives the navigation hop to
                        // KeyManagementScreen — the user lands back on
                        // the privacy step (not skipped to the next
                        // step) when they hit back. Keep the post-
                        // onboarding hint as a follow-up since the user
                        // may also choose to defer the save action.
                        showPostOnboardingHint = true,
                    )
                }
            }
        }
    }
}

@Composable
private fun BackupChoiceRow(
    selected: Boolean,
    title: String,
    description: String,
    onSelect: () -> Unit,
    testTag: String,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, onClick = onSelect)
            .testTag(testTag),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        RadioButton(
            selected = selected,
            onClick = onSelect,
            colors = RadioButtonDefaults.colors(selectedColor = OrangeAccent),
        )
        Column(modifier = Modifier.padding(top = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun RestoreSubSection(state: OnboardingState, viewModel: OnboardingViewModel) {
    Column(
        modifier = Modifier.padding(start = 36.dp),  // align under radio label
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        when {
            state.isCheckingForBackup -> Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                Text(
                    stringResource(R.string.onboarding_backup_restore_checking),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            state.restoreSucceeded -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Default.CheckCircle, null, tint = SuccessGreen, modifier = Modifier.size(18.dp))
                    Text(
                        // Same wording as the Settings restore snackbar so the user
                        // can sanity-check the restored magnitudes here too.
                        stringResource(
                            R.string.settings_backup_restored,
                            state.restoredAscents,
                            state.restoredLists,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = SuccessGreen,
                    )
                }
                if (state.restoreLinksPending) {
                    Text(
                        stringResource(R.string.restore_links_pending),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            // Default path: always offer the key-import action, because
            // "Backup wiederherstellen" means "bring a key from another
            // device". A prior empty check against the *current* key gets
            // surfaced as a small context line above the button, but the
            // button itself stays the primary action — user can always
            // import a different key.
            else -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (state.noBackupFoundForKey) {
                    Text(
                        stringResource(R.string.onboarding_backup_restore_none_for_key),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Button(
                    onClick = { viewModel.requestKeyImport() },
                    modifier = Modifier.testTag("onboarding_backup_import_key"),
                    colors = ButtonDefaults.buttonColors(containerColor = OrangeAccent),
                ) {
                    Text(stringResource(R.string.onboarding_backup_import_key_button))
                }
                Text(
                    stringResource(R.string.onboarding_backup_restore_waiting_for_key),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

// ─── Step 2: public catalogues and optional private logbook ───────────────

private enum class LogbookImportSource { CRUXCOACH, KILTER, MOONBOARD }

@Composable
private fun DataSetupStep(
    state: OnboardingState,
    viewModel: OnboardingViewModel,
    onNavigateToMoonBoardImport: () -> Unit,
    onNavigateToDataImport: () -> Unit,
    boardSyncViewModel: BoardSyncViewModel,
) {
    // Keep the first view deliberately quiet. Import credentials, scraping
    // instructions and migration details only appear after the user chooses
    // their previous app. An in-progress/completed Kilter import is restored
    // directly so rotation or process recreation never hides its result.
    var selectedSource by rememberSaveable {
        mutableStateOf<LogbookImportSource?>(
            if (state.kilterConnected || state.kilterImportResult != null) {
                LogbookImportSource.KILTER
            } else {
                null
            },
        )
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        InfoHeading(stringResource(R.string.setup_database_section), stringResource(R.string.setup_database_info))
        BoardSyncInlineCard(viewModel = boardSyncViewModel, compact = true)
        HorizontalDivider()
        InfoHeading(stringResource(R.string.setup_private_section), stringResource(R.string.setup_private_info),
            modifier = Modifier.testTag("onboarding_import"))
        Text(stringResource(R.string.setup_private_optional), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            LogbookImportSource.entries.forEach { source ->
                ImportSourceChoiceCard(
                    modifier = Modifier.fillMaxWidth(),
                    icon = { Icon(when (source) {
                        LogbookImportSource.CRUXCOACH -> Icons.Default.Lock
                        LogbookImportSource.KILTER -> Icons.AutoMirrored.Filled.Login
                        LogbookImportSource.MOONBOARD -> Icons.Default.History
                    }, null) },
                    label = when (source) {
                        LogbookImportSource.CRUXCOACH -> stringResource(R.string.onboarding_source_cruxcoach)
                        LogbookImportSource.KILTER -> BoardBrand.KILTER.displayName
                        LogbookImportSource.MOONBOARD -> BoardBrand.MOONBOARD.displayName
                    },
                    selected = selectedSource == source,
                    testTag = "onboarding_import_source_${source.name.lowercase(java.util.Locale.ROOT)}",
                    onClick = { selectedSource = if (selectedSource == source) null else source },
                )
                AnimatedVisibility(visible = selectedSource == source) {
                    when (source) {
                        LogbookImportSource.CRUXCOACH -> Column(
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            ImportSourceCard(
                                icon = { Icon(Icons.Default.Lock, null, tint = OrangeAccent) },
                                title = stringResource(R.string.onboarding_cruxcoach_restore_title),
                                description = stringResource(R.string.onboarding_cruxcoach_restore_desc) + "\n\n" + stringResource(R.string.ux_restore_consequence),
                                action = stringResource(R.string.onboarding_cruxcoach_restore_action),
                                onClick = {
                                    // Starting a restore is not a backup consent. The opt-in is set by
                                    // confirmOnboardingRestore() only after a restore actually succeeded.
                                    viewModel.setBackupChoice(BackupChoice.RESTORE)
                                    viewModel.requestKeyImport()
                                },
                                highlighted = true,
                                testTag = "onboarding_cruxcoach_restore",
                            )
                            ImportSourceCard(
                                icon = { Icon(Icons.Default.History, null, tint = OrangeAccent) },
                                title = stringResource(R.string.onboarding_cruxcoach_file_title),
                                description = stringResource(R.string.onboarding_cruxcoach_file_desc),
                                action = stringResource(R.string.onboarding_cruxcoach_file_action),
                                onClick = onNavigateToDataImport,
                                highlighted = false,
                                testTag = "onboarding_cruxcoach_file_import",
                            )
                        }
                        LogbookImportSource.KILTER -> Column(
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                colors = CardDefaults.cardColors(
                                    containerColor = OrangeAccent.copy(alpha = 0.08f),
                                ),
                                shape = RoundedCornerShape(16.dp),
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Row(
                                        modifier = Modifier.padding(start = 16.dp, top = 16.dp, end = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            stringResource(R.string.onboarding_kilter_title),
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.weight(1f),
                                        )
                                        com.cruxcoach.android.ui.common.KilterDataInfoButton()
                                    }

                                    // While the board catalogue is still importing, a Kilter
                                    // import works but its ascents show up nameless/gradeless
                                    // until the catalogue lands — tell the user rather than let
                                    // them hit that state unwarned. Hidden once a result is shown.
                                    val boardSyncing by viewModel.boardCatalogueSyncing.collectAsStateWithLifecycle()
                                    if (boardSyncing && state.kilterImportResult == null) {
                                        Text(
                                            stringResource(R.string.import_catalogue_pending_short),
                                            modifier = Modifier.padding(horizontal = 16.dp),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = OrangeAccent,
                                        )
                                    }

                                    Column(
                                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                                    ) {
                                        if (state.kilterImportResult != null) {
                                            KilterImportDoneContent(state, viewModel)
                                        } else if (state.kilterConnected && state.kilterImportPreview != null) {
                                            KilterPreviewContent(state, viewModel)
                                        } else {
                                            KilterLoginContent(state, viewModel)
                                        }
                                    }
                                }
                            }
                            AuroraOnboardingCard(onClick = { viewModel.setAuroraSheetOpen(true) })
                        }
                        LogbookImportSource.MOONBOARD ->
                            MoonBoardImportCard(onNavigateToMoonBoardImport, highlighted = true)
                    }
                }
            }
        }
    }

    if (state.auroraSheetOpen) {
        AuroraMigrationBottomSheet(
            onDismiss = { viewModel.setAuroraSheetOpen(false) },
        )
    }
}

@Composable
private fun ImportSourceChoiceCard(
    modifier: Modifier,
    icon: @Composable () -> Unit,
    label: String,
    selected: Boolean,
    testTag: String,
    onClick: () -> Unit,
) {
    Card(
        modifier = modifier
            .heightIn(min = 56.dp)
            .semantics {
                role = Role.Button
                this.selected = selected
            }
            .testTag(testTag),
        onClick = onClick,
        border = BorderStroke(
            width = if (selected) 2.dp else 1.dp,
            color = if (selected) OrangeAccent else MaterialTheme.colorScheme.outlineVariant,
        ),
        colors = CardDefaults.cardColors(
            containerColor = if (selected) OrangeAccent.copy(alpha = 0.10f)
            else MaterialTheme.colorScheme.surface,
        ),
        shape = RoundedCornerShape(16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CompositionLocalProvider(LocalContentColor provides OrangeAccent) { icon() }
            Text(
                label,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
            )
            Icon(if (selected) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = null, modifier = Modifier.size(24.dp))
        }
    }
}

@Composable
private fun MoonBoardImportCard(onClick: () -> Unit, highlighted: Boolean) {
    ImportSourceCard(
        icon = { Icon(Icons.Default.History, null, tint = OrangeAccent, modifier = Modifier.size(28.dp)) },
        title = stringResource(R.string.onboarding_moon_import_title),
        description = stringResource(R.string.onboarding_moon_import_desc),
        action = stringResource(R.string.onboarding_moon_import_action),
        onClick = onClick,
        highlighted = highlighted,
        testTag = "onboarding_moon_import",
    )
}

@Composable
internal fun ImportSourceCard(
    icon: @Composable () -> Unit,
    title: String,
    description: String,
    action: String,
    onClick: () -> Unit,
    highlighted: Boolean,
    testTag: String,
) {
    Card(
        modifier = Modifier.fillMaxWidth().testTag(testTag),
        onClick = onClick,
        colors = CardDefaults.cardColors(
            containerColor = if (highlighted) OrangeAccent.copy(alpha = 0.10f)
            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
        ),
        shape = RoundedCornerShape(16.dp),
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            icon()
            Column(modifier = Modifier.weight(1f)) {
                InfoHeading(title, description)
                Text(action, style = MaterialTheme.typography.labelLarge, color = CruxCoachDesign.colors.onBrandAccentContainer)
            }
        }
    }
}

@Composable
private fun AuroraOnboardingCard(onClick: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() },
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
        ),
        shape = RoundedCornerShape(16.dp),
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                Icons.Filled.SwapHoriz,
                contentDescription = null,
                tint = OrangeAccent,
                modifier = Modifier.size(28.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.onboarding_aurora_card_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )

            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AuroraMigrationBottomSheet(
    onDismiss: () -> Unit,
    auroraVm: AuroraMigrationViewModel = hiltViewModel(),
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val auroraState by auroraVm.state.collectAsStateWithLifecycle()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            MigrationFlowContent(
                state = auroraState,
                onPickFile = auroraVm::importFromUri,
                onReset = auroraVm::reset,
            )
        }
    }
}

@Composable
private fun KilterLoginContent(state: OnboardingState, viewModel: OnboardingViewModel) {
    OutlinedTextField(
        value = state.kilterEmail,
        onValueChange = { viewModel.updateKilterEmail(it) },
        label = { Text(stringResource(R.string.kilter_email_label)) },
        modifier = Modifier.fillMaxWidth().testTag("onboarding_kilter_email"),
        singleLine = true,
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Email,
            imeAction = ImeAction.Next,
        ),
        enabled = !state.isKilterLoggingIn,
    )

    OutlinedTextField(
        value = state.kilterPassword,
        onValueChange = { viewModel.updateKilterPassword(it) },
        label = { Text(stringResource(R.string.kilter_password_label)) },
        modifier = Modifier.fillMaxWidth().testTag("onboarding_kilter_password"),
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Password,
            imeAction = ImeAction.Done,
        ),
        // IME "Done" submits — without this the key only closed the keyboard,
        // which read as a login attempt that silently did nothing.
        keyboardActions = KeyboardActions(onDone = {
            if (state.kilterEmail.isNotBlank() && state.kilterPassword.isNotBlank() && !state.isKilterLoggingIn) {
                viewModel.kilterLogin()
            }
        }),
        enabled = !state.isKilterLoggingIn,
    )

    if (state.kilterLoginError != null) {
        Text(
            state.kilterLoginError,
            style = MaterialTheme.typography.bodyMedium,
            color = ErrorRed,
        )
    }

    Button(
        onClick = { viewModel.kilterLogin() },
        enabled = state.kilterEmail.isNotBlank() && state.kilterPassword.isNotBlank() && !state.isKilterLoggingIn,
        modifier = Modifier.fillMaxWidth().testTag("onboarding_kilter_login"),
        colors = ButtonDefaults.buttonColors(containerColor = OrangeAccent),
        shape = RoundedCornerShape(12.dp),
    ) {
        if (state.isKilterLoggingIn) {
            CircularProgressIndicator(
                modifier = Modifier.size(20.dp),
                color = MaterialTheme.colorScheme.onPrimary,
                strokeWidth = 2.dp,
            )
        } else {
            Text(stringResource(R.string.kilter_login_button))
        }
    }

}

@Composable
private fun KilterPreviewContent(state: OnboardingState, viewModel: OnboardingViewModel) {
    val preview = state.kilterImportPreview ?: return

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(Icons.Default.CheckCircle, null, tint = SuccessGreen, modifier = Modifier.size(20.dp))
        Text(
            stringResource(R.string.onboarding_kilter_logged_in, state.kilterUsername),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = SuccessGreen,
        )
    }

    Text(
        stringResource(
            R.string.onboarding_kilter_preview,
            preview.totalLogs,
            preview.newAscents,
            preview.newBids,
            preview.duplicateCount,
        ),
        style = MaterialTheme.typography.bodyMedium,
    )

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedButton(
            onClick = { viewModel.kilterImportOneTime() },
            enabled = !state.isKilterImporting,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
        ) {
            if (state.isKilterImporting) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    color = OrangeAccent,
                    strokeWidth = 2.dp,
                )
            } else {
                Text(
                    stringResource(R.string.onboarding_kilter_import_once),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
        Button(
            onClick = { viewModel.kilterImportPersistent() },
            enabled = !state.isKilterImporting,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = OrangeAccent),
            shape = RoundedCornerShape(12.dp),
        ) {
            if (state.isKilterImporting) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    color = MaterialTheme.colorScheme.onPrimary,
                    strokeWidth = 2.dp,
                )
            } else {
                Text(
                    stringResource(R.string.onboarding_kilter_import_sync),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

@Composable
private fun KilterImportDoneContent(state: OnboardingState, viewModel: OnboardingViewModel) {
    val result = state.kilterImportResult ?: return
    val isError = state.kilterImportError

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                // A check-in-a-circle for an error is misleading (esp. for
                // color-blind users who only read the shape) — use an error
                // glyph when it failed.
                if (isError) Icons.Default.ErrorOutline else Icons.Default.CheckCircle,
                null,
                tint = if (isError) ErrorRed else SuccessGreen,
                modifier = Modifier.size(20.dp),
            )
            // `result` already carries the full localized message (summary or
            // error) — render it directly, no second "Import failed:" wrap.
            // Selectable so an error can be copied into a bug report.
            SelectionContainer(modifier = Modifier.weight(1f)) {
                Text(
                    result,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (isError) ErrorRed else SuccessGreen,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
        // A failed import used to dead-end here (no way back, tokens kept).
        // Offer an explicit retry that returns to the preview/login.
        if (isError) {
            TextButton(
                onClick = { viewModel.clearKilterImportResult() },
                modifier = Modifier.align(Alignment.End),
            ) {
                Text(stringResource(R.string.kilter_import_retry))
            }
        }
    }
}
