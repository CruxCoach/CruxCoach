package com.cruxcoach.android.ui.board

import android.bluetooth.BluetoothAdapter
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.app.ActivityCompat
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.BluetoothConnected
import androidx.compose.material.icons.filled.BluetoothDisabled
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.LocationOff
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.cruxcoach.android.ble.BlePermissionHelper
import com.cruxcoach.android.ble.ConnectionState
import com.cruxcoach.android.ble.DiscoveredBoard
import com.cruxcoach.android.ble.BoardConnectFlow
import com.cruxcoach.android.ble.BoardConnectFlowPolicy
import com.cruxcoach.android.ble.BoardConnectionCapacity
import com.cruxcoach.android.ble.BoardControllerProfiles
import com.cruxcoach.android.ble.NearbySession
import com.cruxcoach.android.ble.listKey
import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.android.ui.common.LocalBleShareManager
import com.cruxcoach.android.ui.common.gradeAndAngle
import com.cruxcoach.android.data.BoardSetup
import com.cruxcoach.android.data.RememberedBoardController
import com.cruxcoach.android.data.SessionRole
import com.cruxcoach.android.data.isBoard
import com.cruxcoach.android.data.recordOf
import com.cruxcoach.android.data.setup
import com.cruxcoach.android.data.toRemembered
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.theme.*
import com.cruxcoach.android.ui.settings.BoardPickerDialog
import com.cruxcoach.android.ui.settings.boardSetupLabel
import com.cruxcoach.android.ui.settings.connectedBoardConfigurationMismatch
import com.cruxcoach.android.ui.settings.shinyWallVariantHint
import com.cruxcoach.android.ui.settings.withRememberedSetup

private enum class PendingScanStart {
    MANUAL,
    AUTO_CONNECT,
}

/** How long a scan may run empty before the sheet explains what usually helps. */
internal const val NO_BOARD_HINT_DELAY_MS = 15_000L

/**
 * After a refusal Android asks again only while it still wants a rationale.
 * Once that is false it answers every request at once, without a dialog, so
 * "Allow board search" did nothing and the climber had no way forward.
 */
internal fun permissionPermanentlyDenied(
    results: Map<String, Boolean>,
    shouldShowRationale: (String) -> Boolean,
): Boolean {
    val denied = results.filterValues { granted -> !granted }.keys
    return denied.isNotEmpty() && denied.none(shouldShowRationale)
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BleConnectionSheet(
    onDismiss: () -> Unit,
    onNavigateToClimb: ((uuid: String, angle: Int) -> Unit)? = null,
    /** A mismatch picker changes which catalogue is meaningful. Hosts outside
     * the browser use this to discard a now-invalid detail/editor surface. */
    onBoardMismatchExit: () -> Unit = {},
    /** The host has work that goes away with the active board: no picker while this is true, the host asks first. */
    holdsBoard: Boolean = false,
    onBoardChangeHeld: () -> Unit = {},
    neutralDiscovery: Boolean = false,
    /** The sheet always warns when the app is set to another board than the
     * connected one. This adds "Switch", only where nothing is being edited or
     * played. It leaves through [onBoardMismatchExit], as correcting a mismatch
     * does. */
    offerRememberedSetup: Boolean = false,
    /** False for the size check: whoever opens it is about to find out what the board is. */
    warnAboutSetup: Boolean = true,
    viewModel: BleConnectionViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val connectedRecord = state.rememberedBoards.recordOf(state.connectedBoard)
    val connectionMismatch = if (neutralDiscovery) null else connectedBoardConfigurationMismatch(
        activeBrand = state.activeBoardBrand,
        connectedBrand = state.connectedBoardBrand,
        connectedQuantumModel = state.connectedQuantumModel,
        connectedShinyVariantHint = shinyWallVariantHint(state.connectedBoardBrand, state.connectedBoardName),
    )?.withRememberedSetup(state.connectedBoard?.let(state::setupOf))
    val setupMismatch = state.setupMismatch?.takeIf {
        warnAboutSetup && !neutralDiscovery && connectionMismatch == null && boardSetupLabel(it.setup) != null
    }
    val rememberedBoards = if (neutralDiscovery) emptyList() else state.rememberedBoardsOfActiveBrand
    val rememberedBoard = rememberedBoards.firstOrNull()
    var editedBoard by remember { mutableStateOf<RememberedBoardController?>(null) }
    var discoveryRequested by remember(state.activeBoardBrand) { mutableStateOf(false) }
    val sheetContext = LocalContext.current
    var permissionBlocked by remember { mutableStateOf(false) }
    val onPermissionResult: (Map<String, Boolean>) -> Boolean = { results ->
        val granted = results.values.all { it }
        val activity = sheetContext.findActivity()
        permissionBlocked = !granted && activity != null && permissionPermanentlyDenied(results) {
            ActivityCompat.shouldShowRequestPermissionRationale(activity, it)
        }
        granted
    }
    var pendingScanStart by remember(state.activeBoardBrand) {
        mutableStateOf<PendingScanStart?>(null)
    }

    // Where scanning is free (Android 12+, BLUETOOTH_SCAN/neverForLocation)
    // discovery is simply the flow: every board in range gets listed and an
    // unambiguous one connects itself. Where scanning means location access,
    // the remembered controller is tried first and discovery takes over only
    // once that failed — or the user asked for it.
    val connectFlow = BoardConnectFlowPolicy.initialFlow(rememberedBoard != null)
    val discoveryFlowActive = state.rememberedBoardControllersLoaded &&
        (discoveryRequested || connectFlow == BoardConnectFlow.DISCOVER ||
            state.directReconnectFailed)

    // BleConnectionViewModel is scoped per nav-backstack entry, so the board
    // browser and the detail screen hold separate instances — a permission
    // grant in one leaves the other's cached hasPermissions stale at false.
    // Android has no permission-change broadcast (nor a location-toggle one),
    // so re-check the live OS permission + Bluetooth + location state on every
    // sheet open AND on every resume: registering the observer replays
    // ON_RESUME for an already-resumed owner, and returning from the system
    // location settings (LocationDisabledContent's button) re-fires it — the
    // only feedback path for that toggle.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.checkState()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.onConnectionSheetDismissed()
        }
    }

    // Location services gate the *discovery scan* on API ≤ 30 only — never a
    // direct GATT connect, and nothing at all on API 31+ (BLUETOOTH_SCAN is
    // declared neverForLocation). Computed once here and used both to pick the
    // prompt branch below and to hold back the auto-scan: the prompt must only
    // ever show while the flow it blocks genuinely cannot proceed.
    val locationPromptNeeded = BlePermissionHelper.isLocationRequired(
        apiLevel = Build.VERSION.SDK_INT,
        flowNeedsScan = discoveryFlowActive,
        locationEnabled = state.isLocationEnabled
    )

    // Auto-close once the connect succeeds — the top-bar BLE icon flips
    // to green (BluetoothConnected) so the sheet has no further purpose.
    // Only on the transition into CONNECTED, not when the sheet was
    // opened while already connected (user then wants the Disconnect UI).
    // Brief delay so the user catches a glimpse of the "Verbunden" state.
    val initialConnectionState = remember { state.connectionState }
    // A slow look-up must not lose the question: the sheet waits for it, but not for long.
    val setupPending = warnAboutSetup && !neutralDiscovery && state.listLookupPending
    LaunchedEffect(state.connectionState, connectionMismatch, setupMismatch, editedBoard, setupPending) {
        if (state.connectionState == ConnectionState.CONNECTED &&
            initialConnectionState != ConnectionState.CONNECTED &&
            connectionMismatch == null && setupMismatch == null && editedBoard == null
        ) {
            kotlinx.coroutines.delay(if (setupPending) 2_000L else 400L)
            onDismiss()
        }
    }

    // Opening the sheet means "get me on a board". On Android 12+ that starts
    // a scan every time — the list of what is actually in range is the honest
    // answer, and a single board in it needs no picking. On older versions the
    // same tap first reaches for the remembered controller directly, because
    // scanning there would mean asking for location access before we even know
    // whether the board is present.
    //
    // Only for a sheet that OPENED disconnected, and only once. The effect
    // re-runs on every connection-state change, so without both guards
    // tapping Disconnect would be answered by an immediate scan and a
    // reconnect to the very board just released — the one thing the user
    // unambiguously did not ask for. A failed direct reconnect is the single
    // case that earns a second start, which is why it re-keys the flag.
    val openedDisconnected = remember { state.connectionState == ConnectionState.DISCONNECTED }
    var pickedBoard by remember { mutableStateOf<RememberedBoardController?>(null) }
    var autoStarted by remember(state.activeBoardBrand, state.directReconnectFailed) {
        mutableStateOf(false)
    }
    LaunchedEffect(
        state.rememberedBoardControllersLoaded,
        rememberedBoard?.address,
        connectFlow,
        state.connectionState,
        state.directReconnectFailed,
        autoStarted,
    ) {
        if (autoStarted || !openedDisconnected) return@LaunchedEffect
        if (!state.rememberedBoardControllersLoaded) return@LaunchedEffect
        if (state.connectionState != ConnectionState.DISCONNECTED) return@LaunchedEffect
        when {
            connectFlow == BoardConnectFlow.DIRECT_THEN_DISCOVER &&
                !discoveryRequested && !state.directReconnectFailed -> {
                autoStarted = true
                viewModel.tryRememberedControllerFirst()
            }

            connectFlow == BoardConnectFlow.DISCOVER || state.directReconnectFailed -> {
                autoStarted = true
                pendingScanStart =
                    if (BoardConnectFlowPolicy.mayConnectUnasked(pickedBoard != null, rememberedBoards.size)) {
                        PendingScanStart.AUTO_CONNECT
                    } else {
                        PendingScanStart.MANUAL
                    }
            }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        if (onPermissionResult(permissions)) {
            viewModel.onPermissionsGranted()
        }
    }

    val connectionPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        if (onPermissionResult(permissions)) {
            viewModel.tryRememberedControllerFirst(pickedBoard)
        }
    }

    // Every "use the remembered board" affordance must perform the direct
    // GATT connect itself. In particular, after an automatic reconnect has
    // failed, merely leaving discovery is not enough: directReconnectFailed
    // keeps the legacy location gate active and the button otherwise appears
    // to do nothing. Resetting that state is part of
    // tryRememberedControllerFirst(), so the retry works with location off on
    // Android 8-11 as intended.
    val reconnectBoard: (RememberedBoardController?) -> Unit = { board ->
        pickedBoard = board
        pendingScanStart = null
        discoveryRequested = false
        val needed = BlePermissionHelper.getReconnectPermissions()
        if (state.hasConnectionPermission || needed.isEmpty()) {
            viewModel.tryRememberedControllerFirst(board)
        } else {
            connectionPermissionLauncher.launch(needed)
        }
    }
    val reconnectRememberedBoard: () -> Unit = { reconnectBoard(null) }

    // A scan requested before permission or before the legacy location toggle
    // was enabled resumes exactly once when that prerequisite becomes true.
    LaunchedEffect(
        pendingScanStart,
        discoveryFlowActive,
        state.hasPermissions,
        state.isBluetoothEnabled,
        locationPromptNeeded,
        state.connectionState,
    ) {
        val requestedStart = pendingScanStart ?: return@LaunchedEffect
        if (discoveryFlowActive && state.hasPermissions && state.isBluetoothEnabled &&
            !locationPromptNeeded && state.connectionState == ConnectionState.DISCONNECTED
        ) {
            pendingScanStart = null
            when (requestedStart) {
                PendingScanStart.MANUAL -> viewModel.startScan()
                PendingScanStart.AUTO_CONNECT -> viewModel.startScanWithAutoConnect(preferSelectedBrand = !neutralDiscovery)
            }
        }
    }

    // System dialog that asks the user to turn Bluetooth on. The
    // BoardBleScanner's broadcast-receiver picks up the resulting
    // ACTION_STATE_CHANGED → bluetoothEnabled flips → the
    // BluetoothDisabled branch unmounts and the sheet drops into the
    // scan flow. No further action needed on the result callback.
    // Both the permission result below and the effect keyed on that permission
    // reach for the enable dialog after a grant; unguarded, Android stacked two
    // and the climber had to allow Bluetooth twice.
    var enableDialogOpen by remember { mutableStateOf(false) }
    val bluetoothEnableLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { enableDialogOpen = false /* the result itself is observed via the state flow above */ }
    val launchEnableDialog: () -> Unit = {
        if (!enableDialogOpen) {
            enableDialogOpen = true
            // runCatching as a backstop: OEM ROMs have been known to refuse
            // this activity even with the permission held, and a refused
            // system dialog must not take the whole app down.
            runCatching { bluetoothEnableLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
                .onFailure { enableDialogOpen = false }
        }
    }

    // Fires the enable dialog, acquiring its prerequisite first if needed.
    // Kept separate from connectionPermissionLauncher, whose success path
    // reconnects a remembered board — here the only goal is the enable dialog.
    val enableBluetoothPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        if (onPermissionResult(permissions)) launchEnableDialog()
    }
    val openAppSettings: () -> Unit = {
        runCatching {
            sheetContext.startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", sheetContext.packageName, null),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
    val requestBluetoothEnable: () -> Unit = {
        if (BlePermissionHelper.canRequestBluetoothEnable(state.hasConnectionPermission)) {
            launchEnableDialog()
        } else {
            // The full set, not just the connect permission this dialog needs.
            // Asking narrowly here bought nothing: the scan that follows the
            // moment Bluetooth comes on asks for the rest, so the user answered
            // two permission dialogs a few seconds apart. Android puts them in
            // one dialog when they are requested together.
            enableBluetoothPermissionLauncher.launch(
                BlePermissionHelper.getRequiredPermissions()
            )
        }
    }

    if (state.connectionState == ConnectionState.CONNECTED &&
        connectionMismatch != null &&
        !state.connectionMismatchPromptDismissed
    ) {
        if (holdsBoard) LaunchedEffect(Unit) { onBoardChangeHeld() }
        else BoardPickerDialog(
            prefill = connectionMismatch.prefill,
            mismatch = connectionMismatch,
            onSelected = {
                onDismiss()
                onBoardMismatchExit()
            },
            onDismiss = {
                viewModel.dismissConnectionMismatchPrompt()
                onDismiss()
                onBoardMismatchExit()
            },
        )
    }

    editedBoard?.let { board ->
        BoardNameDialog(
            board = board,
            setup = state.setupOf(board),
            onSave = { name, setup -> viewModel.editBoard(board, name, setup) },
            // Forgetting the board on the link would only last until the next connect.
            onForget = if (state.connectedBoard?.let { board.isBoard(it.boardBrand, it.serial, it.address) } == true) null else {
                { viewModel.forgetBoard(board) }
            },
            onDismiss = { editedBoard = null },
        )
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        // Half open, the scan button of a list with two boards lay under the navigation bar.
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        modifier = Modifier.testTag("ble_connection_sheet")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                stringResource(R.string.board_ble_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )

            if (state.connectionState == ConnectionState.DISCONNECTED) {
                state.connectFailureReason?.let { ConnectionFailureMessage(it) }
            }

            when {
                // Connected. Deliberately ranked above every discovery gate:
                // a live GATT connection never needs location services,
                // so an existing connection (session auto-connect, or one made
                // before the user toggled location off) must show as connected
                // instead of hiding behind an "enable location" prompt it
                // plainly contradicts.
                state.connectionState == ConnectionState.CONNECTED ||
                state.connectionState == ConnectionState.SENDING -> {
                    ConnectedContent(
                        boardName = state.connectedBoardShownName ?: "Board",
                        board = state.connectedBoard,
                        onEditName = state.connectedBoard?.takeUnless { it.isCruxRelay }?.let { board ->
                            { editedBoard = connectedRecord ?: board.toRemembered() }
                        },
                        isSending = state.connectionState == ConnectionState.SENDING,
                        ownClimbsLit = state.ownQuantumClimbsLit,
                        turningOff = state.turningOffBeforeDisconnect,
                        onDisconnect = { viewModel.disconnect() }
                    )
                    if (setupMismatch != null) {
                        state.activeSetup?.let { active ->
                            RememberedSetupCard(
                                here = setupMismatch.setup,
                                source = setupMismatch.source,
                                active = active,
                                onSwitch = if (!offerRememberedSetup || state.setupToOffer == null) null else {
                                    {
                                        viewModel.useOfferedSetup()
                                        onDismiss()
                                        onBoardMismatchExit()
                                    }
                                },
                                // A Quantum board knows its own model: nothing to insist on.
                                onKeep = if (setupMismatch.setup.brand == BoardBrand.QUANTUM) null else viewModel::keepActiveSetup,
                                onClose = onDismiss,
                            )
                        }
                    }
                    // FEAT-044 §12: "share this board" (party mode) — only
                    // offered while actually holding a real board.
                    RelaySharingSection(
                        board = state.connectedBoard,
                        ownName = state.connectedBoardShownName,
                    )
                }

                // Connecting is also a direct-GATT state and must not disappear
                // behind a permission or location prompt.
                state.connectionState == ConnectionState.CONNECTING -> {
                    ConnectingContent(
                        boardName = state.connectedBoardShownName,
                        onSearchInstead = if (state.directReconnectInFlight) {
                            {
                                viewModel.abandonDirectReconnect()
                                discoveryRequested = true
                                pendingScanStart = PendingScanStart.AUTO_CONNECT
                            }
                        } else null,
                    )
                }

                // Session participant: board is controlled by host,
                // this device runs no discovery scan of its own here.
                state.sessionRole == SessionRole.PARTICIPANT -> {
                    SessionParticipantContent()
                }

                // Bluetooth is needed by both reconnect and discovery. Auto-fire
                // the platform enable dialog, with an explicit retry button.
                !state.isBluetoothEnabled -> {
                    // Keyed on the permission, not Unit: when the user grants
                    // BLUETOOTH_CONNECT the effect re-runs and now gets as far
                    // as the enable dialog. A denial leaves the key unchanged,
                    // so this cannot spin.
                    LaunchedEffect(state.hasConnectionPermission) {
                        requestBluetoothEnable()
                    }
                    if (permissionBlocked && !state.hasConnectionPermission) {
                        // Android answers the request without showing anything, so a button that only
                        // asks again would do nothing. After the grant this turns Bluetooth on.
                        PermissionContent(
                            isLegacyAndroid = false,
                            blocked = true,
                            onRequestPermissions = requestBluetoothEnable,
                            onOpenAppSettings = openAppSettings,
                            onUseRememberedBoard = null,
                        )
                    } else {
                        BluetoothDisabledContent(
                            onRequestEnable = requestBluetoothEnable
                        )
                    }
                }

                !state.rememberedBoardControllersLoaded -> {
                    LoadingConnectionOptionsContent()
                }

                // Default for a known controller: let the user choose direct
                // reuse or a fresh scan before asking for either permission set.
                // Legacy fallback surface: the direct attempt is what normally
                // runs here (see the effect above), so this shows when it has
                // not started yet or the user came back to it. A reconnect asks
                // for nothing but the connect permission — and on these
                // versions not even that.
                !discoveryFlowActive && rememberedBoard != null -> {
                    RememberedBoardContent(
                        boards = rememberedBoards,
                        onReconnect = reconnectBoard,
                        onEdit = { editedBoard = it },
                        setupOf = state::setupOf,
                        matchOf = state::matchOf,
                        onSearchOtherBoards = {
                            viewModel.stopScan()
                            discoveryRequested = true
                            pendingScanStart = PendingScanStart.MANUAL
                        },
                    )
                }

                // Discovery permissions are requested only after discovery was
                // selected. On Android 8-11 this is the sole location-permission
                // branch; direct reconnect never reaches it.
                !state.hasPermissions -> {
                    PermissionContent(
                        isLegacyAndroid = Build.VERSION.SDK_INT < Build.VERSION_CODES.S,
                        blocked = permissionBlocked,
                        onRequestPermissions = {
                            permissionLauncher.launch(BlePermissionHelper.getRequiredPermissions())
                        },
                        onOpenAppSettings = openAppSettings,
                        onUseRememberedBoard = rememberedBoard?.let {
                            reconnectRememberedBoard
                        },
                    )
                }

                // Location services gate the discovery scan on API 23-30 only.
                locationPromptNeeded -> {
                    LocationDisabledContent(
                        onUseRememberedBoard = rememberedBoard?.let {
                            reconnectRememberedBoard
                        },
                    )
                }

                // Discovery scan / board list.
                else -> {
                    val bleShareState by LocalBleShareManager.current.uiState.collectAsStateWithLifecycle()
                    ScanContent(
                        isScanning = state.isScanning || pendingScanStart != null,
                        boards = state.discoveredBoards,
                        rememberedBoards = rememberedBoards,
                        allRememberedBoards = state.rememberedBoards,
                        setupOf = state::setupOf,
                        rememberedSetupOf = state::setupOf,
                        // Before a first board is chosen there is nothing to compare with.
                        matchOf = { if (neutralDiscovery) SetupMatch.UNKNOWN else state.matchOf(it) },
                        rememberedMatchOf = state::matchOf,
                        nearbySessions = state.nearbySessions,
                        lastUsedBoardAddresses = state.lastUsedBoardAddresses,
                        bleShareState = bleShareState,
                        isRequestingDisconnect = state.isRequestingDisconnect,
                        climbSharingEnabled = state.climbSharingEnabled,
                        onStartScan = {
                            pendingScanStart = PendingScanStart.MANUAL
                        },
                        onStopScan = { viewModel.stopScan() },
                        onConnectBoard = { viewModel.connectToBoard(it) },
                        onReconnectRemembered = {
                            viewModel.stopScan()
                            reconnectBoard(it)
                        },
                        onEditBoard = { editedBoard = it },
                        onSessionTapped = {
                            viewModel.joinNearbySession(it)
                            onDismiss()
                        },
                        onRequestDisconnect = { viewModel.requestDisconnect() },
                        onClimbTapped = if (onNavigateToClimb != null) {
                            { uuid, angle -> onDismiss(); onNavigateToClimb(uuid, angle) }
                        } else null
                    )
                }
            }
        }
    }
}

@Composable
private fun ConnectionFailureMessage(@androidx.annotation.StringRes reasonRes: Int) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            Icons.Default.Warning,
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = WarningYellow,
        )
        Text(
            stringResource(reasonRes),
            style = MaterialTheme.typography.bodyMedium,
            color = WarningYellow,
        )
    }
}

@Composable
private fun LoadingConnectionOptionsContent() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(24.dp),
            color = OrangeAccent,
            strokeWidth = 2.dp,
        )
        Text(
            stringResource(R.string.board_ble_loading_connection_options),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
internal fun RememberedBoardContent(
    boards: List<RememberedBoardController>,
    /** Null = the one used last. */
    onReconnect: (RememberedBoardController?) -> Unit,
    onEdit: (RememberedBoardController) -> Unit,
    onSearchOtherBoards: () -> Unit,
    setupOf: (RememberedBoardController) -> BoardSetup? = { it.setup },
    matchOf: (RememberedBoardController) -> SetupMatch = { SetupMatch.UNKNOWN },
) {
    val texts = boards.associateWith { boardRowText(it, setupOf(it)) }
    val twins = texts.values.toList().twins()
    // The card carries the board's identity, so tapping it is the gesture
    // people try first — the button below stays as the explicit affordance
    // rather than the only way in.
    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.heightIn(max = 300.dp),
    ) {
        itemsIndexed(boards, key = { _, board -> board.address }) { index, board ->
            RememberedBoardRow(
                board = board,
                isLastUsed = index == 0,
                onConnect = { onReconnect(board) },
                onEdit = { onEdit(board) },
                setup = setupOf(board),
                text = texts.getValue(board).toldApart(twins, board.serial),
                match = matchOf(board),
            )
        }
    }

    Text(
        stringResource(R.string.board_ble_direct_reconnect_privacy_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    Button(
        onClick = { onReconnect(null) },
        modifier = Modifier
            .fillMaxWidth()
            .testTag("ble_reconnect_button"),
        colors = ButtonDefaults.buttonColors(containerColor = OrangeAccent),
        shape = RoundedCornerShape(12.dp),
    ) {
        Icon(
            Icons.Default.BluetoothConnected,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(stringResource(R.string.board_ble_reconnect), fontWeight = FontWeight.Bold)
    }

    OutlinedButton(
        onClick = onSearchOtherBoards,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("ble_search_other_boards_button"),
        shape = RoundedCornerShape(12.dp),
    ) {
        Icon(
            Icons.Default.Search,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(stringResource(R.string.board_ble_search_other_boards))
    }
}

@Composable
private fun PermissionContent(
    isLegacyAndroid: Boolean,
    blocked: Boolean,
    onRequestPermissions: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onUseRememberedBoard: (() -> Unit)?,
) {
    Icon(
        Icons.Default.Search,
        contentDescription = null,
        modifier = Modifier.size(48.dp),
        tint = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Text(
        stringResource(R.string.board_ble_scan_permission_title),
        style = MaterialTheme.typography.bodyLarge,
        fontWeight = FontWeight.Bold
    )
    Text(
        stringResource(
            when {
                blocked && isLegacyAndroid -> R.string.board_ble_permission_blocked_legacy
                blocked -> R.string.board_ble_permission_blocked_modern
                isLegacyAndroid -> R.string.board_ble_scan_permission_message_legacy
                else -> R.string.board_ble_scan_permission_message_modern
            }
        ),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Button(
        // Android no longer shows the dialog: only the app settings can grant it.
        onClick = if (blocked) onOpenAppSettings else onRequestPermissions,
        modifier = Modifier
            .fillMaxWidth()
            .testTag(if (blocked) "ble_open_app_settings" else "ble_request_permissions"),
        colors = ButtonDefaults.buttonColors(containerColor = OrangeAccent),
        shape = RoundedCornerShape(12.dp)
    ) {
        Text(
            stringResource(if (blocked) R.string.board_ble_open_app_settings else R.string.board_ble_allow_search),
            fontWeight = FontWeight.Bold,
        )
    }
    if (onUseRememberedBoard != null) {
        TextButton(
            onClick = onUseRememberedBoard,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.board_ble_use_remembered_instead))
        }
    }
}

@Composable
private fun BluetoothDisabledContent(onRequestEnable: () -> Unit) {
    Icon(
        Icons.Default.BluetoothDisabled,
        contentDescription = null,
        modifier = Modifier.size(48.dp),
        tint = ErrorRed
    )
    Text(
        stringResource(R.string.board_ble_bt_disabled_title),
        style = MaterialTheme.typography.bodyLarge,
        fontWeight = FontWeight.Bold
    )
    Text(
        stringResource(R.string.board_ble_bt_disabled_message),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Button(
        onClick = onRequestEnable,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(containerColor = OrangeAccent),
    ) {
        Text(
            stringResource(R.string.board_ble_bt_enable_button),
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun LocationDisabledContent(onUseRememberedBoard: (() -> Unit)?) {
    val context = LocalContext.current
    Icon(
        Icons.Default.LocationOff,
        contentDescription = null,
        modifier = Modifier.size(48.dp),
        tint = WarningYellow
    )
    Text(
        stringResource(R.string.board_ble_location_disabled_title),
        style = MaterialTheme.typography.bodyLarge,
        fontWeight = FontWeight.Bold
    )
    Text(
        stringResource(R.string.board_ble_location_disabled_message),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    // Dead-end fixed: jump straight to the system toggle instead of making
    // the user find it themselves.
    OutlinedButton(
        onClick = {
            context.startActivity(Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS))
        },
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = WarningYellow)
    ) {
        Text(stringResource(R.string.board_ble_open_location_settings), fontWeight = FontWeight.Bold)
    }
    if (onUseRememberedBoard != null) {
        TextButton(
            onClick = onUseRememberedBoard,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.board_ble_use_remembered_instead))
        }
    }
}

@Composable
private fun SessionParticipantContent() {
    Icon(
        Icons.Default.BluetoothConnected,
        contentDescription = null,
        modifier = Modifier.size(48.dp),
        tint = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Text(
        stringResource(R.string.board_ble_session_active_title),
        style = MaterialTheme.typography.bodyLarge,
        fontWeight = FontWeight.Bold
    )
    Text(
        stringResource(R.string.board_ble_session_active_message),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
internal fun ConnectedContent(
    boardName: String,
    board: DiscoveredBoard?,
    isSending: Boolean,
    /** Climbs this phone has lit on a Quantum board: "Disconnect" turns them off first. */
    ownClimbsLit: Int = 0,
    turningOff: Boolean = false,
    /** Null for another phone's relay, which is not remembered. */
    onEditName: (() -> Unit)? = null,
    onDisconnect: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(
            Icons.Default.BluetoothConnected,
            contentDescription = null,
            modifier = Modifier.size(32.dp),
            tint = SuccessGreen
        )
        Column(Modifier.weight(1f)) {
            Text(
                stringResource(R.string.board_ble_connected),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Bold,
                color = SuccessGreen
            )
            // See [boardRowText]: the climber's name, else layout and size, else
            // the advertised name, which carries the brand on its own.
            Text(
                boardName,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            // Two answers, never a third: physical controllers are treated as
            // exclusive; CruxRelay is multi-client by construction.
            val connectionMode = when {
                board?.isCruxRelay == true -> R.string.board_ble_connection_via_relay
                BoardControllerProfiles.forBoard(board).connectionCapacity ==
                    BoardConnectionCapacity.MULTIPLE ->
                    R.string.board_ble_connection_multi
                else -> R.string.board_ble_connection_single
            }
            Text(
                stringResource(connectionMode),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (board?.boardBrand == BoardBrand.QUANTUM) {
                Text(
                    stringResource(R.string.board_quantum_experimental_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (onEditName != null) EditBoardNameButton(boardName, onClick = onEditName)
    }

    if (isSending) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                color = OrangeAccent,
                strokeWidth = 2.dp
            )
            Text(
                stringResource(R.string.board_ble_sending),
                style = MaterialTheme.typography.bodySmall,
                color = OrangeAccent
            )
        }
    }

    OutlinedButton(
        onClick = onDisconnect,
        enabled = !turningOff,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("ble_disconnect"),
        shape = RoundedCornerShape(12.dp)
    ) {
        if (turningOff) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
            )
            Spacer(Modifier.width(8.dp))
        }
        Text(stringResource(R.string.board_ble_disconnect))
    }
    // Said before the tap: leaving takes the own route off the wall, so its
    // holds are free for whoever climbs next.
    if (ownClimbsLit > 0) {
        Text(
            pluralStringResource(R.plurals.board_ble_disconnect_turns_off, ownClimbsLit),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("ble_disconnect_turns_off"),
        )
    }
}

@Composable
private fun ConnectingContent(
    boardName: String?,
    /** Present while this is the speculative attempt at the remembered board —
     *  it may well not be here, so the way out must be visible immediately. */
    onSearchInstead: (() -> Unit)? = null,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(32.dp),
                color = OrangeAccent,
                strokeWidth = 3.dp
            )
            Text(
                if (boardName != null) stringResource(R.string.board_ble_connecting_to, isolated(boardName)) else stringResource(R.string.board_ble_connecting),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Bold
            )
        }
        if (onSearchInstead != null) {
            TextButton(
                onClick = onSearchInstead,
                modifier = Modifier.testTag("ble_search_instead"),
            ) {
                Text(stringResource(R.string.board_ble_search_instead), color = OrangeAccent)
            }
        }
    }
}

@Composable
internal fun ScanContent(
    isScanning: Boolean,
    boards: List<DiscoveredBoard>,
    /** Of the active family, last used first. */
    rememberedBoards: List<RememberedBoardController>,
    allRememberedBoards: List<RememberedBoardController>,
    nearbySessions: List<NearbySession>,
    lastUsedBoardAddresses: Map<BoardBrand, String>,
    bleShareState: com.cruxcoach.android.data.BleShareUiState,
    isRequestingDisconnect: Boolean,
    climbSharingEnabled: Boolean,
    onStartScan: () -> Unit,
    onStopScan: () -> Unit,
    onConnectBoard: (DiscoveredBoard) -> Unit,
    onReconnectRemembered: (RememberedBoardController) -> Unit,
    onEditBoard: (RememberedBoardController) -> Unit,
    onSessionTapped: (NearbySession) -> Unit,
    onRequestDisconnect: () -> Unit,
    onClimbTapped: ((uuid: String, angle: Int) -> Unit)? = null,
    setupOf: (DiscoveredBoard) -> BoardSetup? = { allRememberedBoards.recordOf(it)?.setup },
    rememberedSetupOf: (RememberedBoardController) -> BoardSetup? = { it.setup },
    matchOf: (DiscoveredBoard) -> SetupMatch = { SetupMatch.UNKNOWN },
    rememberedMatchOf: (RememberedBoardController) -> SetupMatch = { SetupMatch.UNKNOWN },
) {
    // Show on-board climb from BleShareManager (remote active climb or board occupied)
    val onBoard = bleShareState.onBoardClimb
    if (onBoard != null && onBoard.source == com.cruxcoach.android.data.OnBoardSource.REMOTE_ACTIVE) {
        NearbyActiveClimbCard(
            climbName = onBoard.name,
            grade = onBoard.grade,
            angle = onBoard.angle,
            connectedOnly = false,
            isRequestingDisconnect = isRequestingDisconnect,
            climbSharingEnabled = climbSharingEnabled,
            canRequestDisconnect = bleShareState.canRequestDisconnect,
            onRequestDisconnect = onRequestDisconnect,
            onClimbTapped = if (onClimbTapped != null) {
                { onClimbTapped(onBoard.climbUuid, onBoard.angle) }
            } else null
        )
    } else if (bleShareState.boardOccupiedCount > 0) {
        NearbyActiveClimbCard(
            climbName = null,
            grade = null,
            angle = 0,
            connectedOnly = true,
            isRequestingDisconnect = isRequestingDisconnect,
            climbSharingEnabled = climbSharingEnabled,
            canRequestDisconnect = bleShareState.canRequestDisconnect,
            onRequestDisconnect = onRequestDisconnect,
            onClimbTapped = null
        )
    }

    if (isScanning) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(20.dp),
                color = OrangeAccent,
                strokeWidth = 2.dp
            )
            Text(stringResource(R.string.board_ble_scanning), style = MaterialTheme.typography.bodyMedium)
        }
        NoBoardYetHint(noBoardsFound = boards.isEmpty())
    }

    // A remembered board in range is in the list above already.
    val outOfSight = rememberedBoards.filter { known ->
        boards.none { !it.isCruxRelay && known.isBoard(it.boardBrand, it.serial, it.address) }
    }
    if (!isScanning && boards.isEmpty() && nearbySessions.isEmpty()) {
        Text(
            stringResource(R.string.board_ble_no_boards),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    val textOf = { board: DiscoveredBoard -> boardRowText(board, allRememberedBoards.recordOf(board), setupOf(board)) }
    // A relay reads like the board behind it and has its badge.
    val twins = (boards.filterNot { it.isCruxRelay }.map(textOf) + outOfSight.map { boardRowText(it, rememberedSetupOf(it)) }).twins()
    if (boards.isNotEmpty() || nearbySessions.isNotEmpty() || outOfSight.isNotEmpty()) {
        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.heightIn(max = 300.dp)
        ) {
            items(boards, key = { it.listKey }) { board ->
                val known = allRememberedBoards.recordOf(board)
                BoardItem(
                    board = board,
                    text = textOf(board).toldApart(if (board.isCruxRelay) emptySet() else twins, board.serial),
                    setup = setupOf(board),
                    match = matchOf(board),
                    // The remembered address first: the board may answer from a new one.
                    isLastUsed = lastUsedBoardAddresses[board.boardBrand] == (known?.address ?: board.address),
                    onClick = { onConnectBoard(board) },
                    onEdit = known?.let { { onEditBoard(it) } },
                )
            }
            items(nearbySessions, key = { it.deviceAddress }) { session ->
                SessionHostItem(
                    session = session,
                    onClick = { onSessionTapped(session) },
                )
            }
            if (outOfSight.isNotEmpty()) {
                item(key = "remembered") {
                    Text(
                        stringResource(R.string.board_name_remembered),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.semantics { heading() },
                    )
                }
                items(outOfSight, key = { "remembered ${it.address}" }) { board ->
                    RememberedBoardRow(
                        board = board,
                        setup = rememberedSetupOf(board),
                        text = boardRowText(board, rememberedSetupOf(board)).toldApart(twins, board.serial),
                        match = rememberedMatchOf(board),
                        isLastUsed = board == rememberedBoards.first(),
                        onConnect = { onReconnectRemembered(board) },
                        onEdit = { onEditBoard(board) },
                    )
                }
            }
        }
    }

    Button(
        onClick = if (isScanning) onStopScan else onStartScan,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("ble_scan_button"),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (isScanning) MaterialTheme.colorScheme.secondaryContainer else OrangeAccent,
            contentColor = if (isScanning) {
                MaterialTheme.colorScheme.onSecondaryContainer
            } else {
                MaterialTheme.colorScheme.onPrimary
            },
        ),
        shape = RoundedCornerShape(12.dp)
    ) {
        Icon(
            Icons.Default.Bluetooth,
            contentDescription = null,
            modifier = Modifier.size(18.dp)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            stringResource(if (isScanning) R.string.board_ble_stop_scan else R.string.board_ble_start_scan),
            fontWeight = FontWeight.Bold
        )
    }
}

/**
 * The scan does not end on its own. Once it has found nothing for
 * [NO_BOARD_HINT_DELAY_MS], say what usually helps instead of leaving only the
 * spinner. Shown under the spinner, so it leaves with it when the scan stops.
 */
@Composable
internal fun NoBoardYetHint(noBoardsFound: Boolean) {
    var show by remember { mutableStateOf(false) }
    LaunchedEffect(noBoardsFound) {
        show = false
        if (noBoardsFound) {
            kotlinx.coroutines.delay(NO_BOARD_HINT_DELAY_MS)
            show = true
        }
    }
    if (show && noBoardsFound) {
        Text(
            stringResource(R.string.board_ble_no_board_yet_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("ble_no_board_yet_hint"),
        )
    }
}

@Composable
private fun NearbyActiveClimbCard(
    climbName: String?,
    grade: String?,
    angle: Int,
    connectedOnly: Boolean = false,
    isRequestingDisconnect: Boolean,
    climbSharingEnabled: Boolean,
    canRequestDisconnect: Boolean,
    onRequestDisconnect: () -> Unit,
    onClimbTapped: (() -> Unit)? = null
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("ble_nearby_climb_card"),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)
        ),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    Icons.Default.CellTower,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = OrangeAccent
                )
                Text(
                    stringResource(if (connectedOnly) R.string.board_ble_board_occupied else R.string.board_ble_someone_climbing),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            if (!connectedOnly) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(
                            if (onClimbTapped != null) Modifier.clickable { onClimbTapped() }
                            else Modifier
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        climbName ?: stringResource(R.string.board_ble_unknown_climb),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Bold,
                        color = if (onClimbTapped != null) OrangeAccent
                                else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Text(
                        gradeAndAngle(grade, angle),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (onClimbTapped != null) {
                        Icon(
                            Icons.Default.ChevronRight,
                            contentDescription = stringResource(R.string.cd_open),
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            if (!climbSharingEnabled) {
                Text(
                    stringResource(R.string.board_ble_enable_sharing_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else if (canRequestDisconnect) {
                OutlinedButton(
                    onClick = onRequestDisconnect,
                    enabled = !isRequestingDisconnect,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = OrangeAccent)
                ) {
                    if (isRequestingDisconnect) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = OrangeAccent
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.board_ble_request_sent))
                    } else {
                        Icon(
                            Icons.Default.CellTower,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.board_ble_request_disconnect))
                    }
                }
            }
        }
    }
}

@Composable
private fun SessionHostItem(session: NearbySession, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("ble_session_host_item"),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)
        ),
        shape = RoundedCornerShape(12.dp)
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Default.CellTower,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    session.hostName.ifBlank { stringResource(R.string.relay_host_title) },
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    stringResource(R.string.relay_host_join_subtitle, session.participantCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Icon(
                Icons.Default.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BoardItem(
    board: DiscoveredBoard,
    text: BoardRowText,
    setup: BoardSetup?,
    match: SetupMatch,
    isLastUsed: Boolean,
    onClick: () -> Unit,
    onEdit: (() -> Unit)?,
) {
    Card(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("ble_board_item"),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
        ),
        shape = RoundedCornerShape(12.dp)
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, top = 4.dp, bottom = 4.dp, end = if (onEdit == null) 12.dp else 0.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Default.Bluetooth,
                contentDescription = null,
                tint = OrangeAccent,
                modifier = Modifier.size(24.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f).padding(vertical = 8.dp)) {
                BoardNameText(text.title)
                // A bare MoonBoard name contains no reliable setup, angle or
                // venue information. What stands here is what the climber chose
                // on this board before or what Kilter's gym list says about its
                // serial, not controller metadata.
                val detail = if (board.boardBrand == BoardBrand.QUANTUM) {
                    stringResource(R.string.board_quantum_experimental_label, board.boardBrand.displayName)
                } else null
                (listOfNotNull(detail, text.detailLine(board.boardBrand, setup)).joinToString(" · ").ifEmpty { null })
                    ?.let { BoardDetailText(it) }
                FlowRow(
                    itemVerticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (isLastUsed) LastUsedBadge()
                    if (board.isCruxRelay) {
                        Badge(containerColor = MaterialTheme.colorScheme.primary) {
                            Text(stringResource(R.string.board_ble_via_cruxcoach))
                        }
                    }
                    SetupMatchMark(match)
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
            SignalBars(board.rssi)
            if (onEdit != null) EditBoardNameButton(text.title, onClick = onEdit)
        }
    }
}
