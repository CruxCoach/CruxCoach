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
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle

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
    LaunchedEffect(showList) { if (!showList) accountOpen = false }
    BackHandler(enabled = accountOpen) { accountOpen = false }
    when {
        showList && accountOpen -> {
            val accountViewModel: CommunityAccountViewModel = hiltViewModel()
            val account by accountViewModel.state.collectAsStateWithLifecycle()
            CommunityAccountScreen(account, rememberAccountActions(accountViewModel, onBack = { accountOpen = false }))
        }
        showList -> {
            // The first frame already shows the rooms of a client that runs, with DM names in the user's words.
            val words = rememberPeopleWording()
            val list by remember(listViewModel) { listViewModel.stateWith(words) }.collectAsStateWithLifecycle()
            CommunityListScreen(
                state = list,
                actions = rememberListActions(listViewModel, onOpenRoom, onOpenAccount = { accountOpen = true }, onSearch = onOpenSearch),
                onNavigateBack = onNavigateBack,
                listState = listState,
            )
        }
        member -> CommunityNameScreen(state.name, onSave = viewModel::saveName, onSkip = viewModel::skipName, onBack = onNavigateBack)
        else -> CommunityStartScreen(state, rememberStartActions(viewModel, onNavigateBack))
    }
}

@Composable
private fun rememberStartActions(viewModel: CommunityHomeViewModel, onBack: () -> Unit): StartActions = remember(viewModel, onBack) {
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
    )
}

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
        keys = AccountKeyActions(viewModel::exportAccount, viewModel::showNsec, viewModel::closeExport, viewModel::setUseAppIdentity),
        notify = notify,
    )
