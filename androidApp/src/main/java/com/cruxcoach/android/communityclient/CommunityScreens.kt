package com.cruxcoach.android.communityclient

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.cruxcoach.android.nostr.AmberIntegration

// ── Home: start, join, nickname, room list, account ─────────────────────────

/**
 * The community: the start screen until the key is a member (joining runs in one pass from it),
 * the nickname right after joining, then the room list. The account opens from the end of the
 * list, in place of it.
 */
@Composable
fun CommunityHomeScreen(
    onNavigateBack: () -> Unit,
    onOpenRoom: (channelId: String, type: String) -> Unit,
    onOpenSearch: () -> Unit = {},
    onSetUpAmber: () -> Unit = {},
    viewModel: CommunityHomeViewModel = hiltViewModel(),
    listViewModel: CommunityListViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    // Above the branches: the room list keeps its place while the account shows instead.
    val listState = rememberLazyListState()
    ClearCopiedKeyOnFocus()
    val member = state.enabled && state.joined && !state.notMember
    val showList = member && !state.askName
    var accountOpen by rememberSaveable { mutableStateOf(false) }
    // Not in the reminder: that goes as soon as the key is shown, its dialog when the user is done.
    var backingUp by remember { mutableStateOf(false) }
    LaunchedEffect(showList) {
        if (!showList) {
            accountOpen = false
            backingUp = false
        }
    }
    // The account replaces the list in place; the timing marks see that as a move of its own.
    val closeAccount = {
        CommunityPerf.nav.inPlace(CommunityView.ACCOUNT, CommunityView.LIST)
        accountOpen = false
    }
    BackHandler(enabled = accountOpen, onBack = closeAccount)
    when {
        showList && accountOpen -> {
            val accountViewModel: CommunityAccountViewModel = hiltViewModel()
            val account by accountViewModel.state.collectAsStateWithLifecycle()
            CommunityShownMark(CommunityView.Surface.ACCOUNT, ready = account.npub.isNotEmpty())
            CommunityAccountScreen(account, rememberAccountActions(accountViewModel, onBack = closeAccount))
        }
        showList -> {
            // The first frame already shows the rooms of a client that runs, with DM names in the user's words.
            val words = rememberPeopleWording()
            val list by remember(listViewModel) { listViewModel.stateWith(words) }.collectAsStateWithLifecycle()
            CommunityShownMark(CommunityView.Surface.LIST, ready = list.listLoaded || !list.isEmpty)
            CommunityListScreen(
                state = list,
                actions = rememberListActions(
                    listViewModel,
                    onOpenRoom,
                    onOpenAccount = {
                        CommunityPerf.nav.inPlace(CommunityView.LIST, CommunityView.ACCOUNT)
                        accountOpen = true
                    },
                    onSearch = onOpenSearch,
                ),
                onNavigateBack = onNavigateBack,
                listState = listState,
                reminder = if (state.askBackup) { { BackupCard(onBackUp = { backingUp = true }, onClose = viewModel::closeBackupHint) } } else null,
            )
            if (backingUp) {
                val accountViewModel: CommunityAccountViewModel = hiltViewModel()
                val account by accountViewModel.state.collectAsStateWithLifecycle()
                ExportAccountDialog(account.account, remember(accountViewModel) { keyActions(accountViewModel) }, onDismiss = { backingUp = false })
            }
        }
        member -> CommunityNameScreen(state.name, onSave = viewModel::saveName, onSkip = viewModel::skipName, onBack = onNavigateBack)
        else -> CommunityStartScreen(state, rememberStartActions(viewModel, onNavigateBack, onSetUpAmber))
    }
}

@Composable
private fun rememberStartActions(viewModel: CommunityHomeViewModel, onBack: () -> Unit, onSetUpAmber: () -> Unit): StartActions {
    val context = LocalContext.current
    return remember(viewModel, onBack, onSetUpAmber) {
        startActions(viewModel, onBack, onSetUpAmber.takeIf { AmberIntegration.isInstalled(context) })
    }
}

private fun startActions(viewModel: CommunityHomeViewModel, onBack: () -> Unit, onSetUpAmber: (() -> Unit)?) =
    StartActions(
        onBack = onBack,
        onJoin = viewModel::join,
        onRetry = viewModel::retry,
        onAccept = viewModel::accept,
        onCloseRules = viewModel::closeRules,
        onConnectAsMember = viewModel::connectAsMember,
        onImport = viewModel::importAccount,
        onClearImportError = viewModel::clearImportError,
        onTryEarlier = viewModel::useEarlierAccount,
        onUseAccount = viewModel::useAccount,
        onConnectWithAmber = viewModel::connectWithAmber,
        onSetUpAmber = onSetUpAmber,
    )

@Composable
private fun rememberAccountActions(viewModel: CommunityAccountViewModel, onBack: () -> Unit): AccountActions {
    val notify = rememberNotifyActions(onSwitch = viewModel::setNotify, onChanged = viewModel::refreshNotify)
    return remember(viewModel, notify) { accountActions(viewModel, onBack, notify) }
}

private fun accountActions(viewModel: CommunityAccountViewModel, onBack: () -> Unit, notify: NotifyActions) =
    AccountActions(
        onBack = onBack,
        onShown = viewModel::loadRole,
        onSaveName = viewModel::saveName,
        onClearNameError = viewModel::clearNameError,
        onRemove = viewModel::removeFromDevice,
        onLeave = viewModel::leave,
        onShowPerson = viewModel::showPerson,
        keys = keyActions(viewModel),
        notify = notify,
    )

private fun keyActions(viewModel: CommunityAccountViewModel) =
    AccountKeyActions(viewModel::exportAccount, viewModel::showNsec, viewModel::closeExport, viewModel::setUseAppIdentity, viewModel::backupMade)
