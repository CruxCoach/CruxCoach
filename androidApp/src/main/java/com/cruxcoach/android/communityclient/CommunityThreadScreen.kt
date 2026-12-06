package com.cruxcoach.android.communityclient

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.cruxcoach.android.R
import com.cruxcoach.communityclient.CommunityMessage

/**
 * A thread: the head, older replies on demand, the replies, and the reply composer. A long press
 * opens the action sheet (reply is the composer here), a long press on a reaction who reacted;
 * a hidden person's replies fold into one line per run.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CommunityThreadScreen(
    onNavigateBack: () -> Unit,
    viewModel: CommunityThreadViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val room = state.room
    val snackbar = remember { SnackbarHostState() }
    ActionFeedbackEffect(state.feedback, snackbar, viewModel.actions::clearFeedback)
    val sheets = rememberMessageSheets()
    MessageSheetsHost(
        sheets, { id -> (listOfNotNull(state.thread.root) + state.thread.replies).firstOrNull { it.id == id } },
        state.me, room?.myRole, canReact = room?.canWrite == true, state.people, viewModel.actions,
        onReply = null, onHide = { viewModel.setHidden(it, true) }, onWording = viewModel::setWording,
    )
    val rowActions = ThreadRowActions(
        onMenu = { message: CommunityMessage -> sheets.openMenu(message) }.takeIf { room?.isMember == true },
        onToggle = { message: CommunityMessage, emoji: String -> viewModel.actions.toggleReaction(message, emoji) }.takeIf { room?.canWrite == true },
        onReactors = sheets::openReactors,
        onShow = { viewModel.setHidden(it, false) },
    )
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(if (state.isForum) R.string.community_client_post_title else R.string.community_client_thread_title)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back)) }
                },
            )
        },
        bottomBar = {
            if (room?.canWrite == true) {
                Composer(
                    hint = stringResource(if (state.isForum) R.string.community_client_comment_hint else R.string.community_client_reply_hint),
                    sending = state.sending,
                    error = state.sendError,
                    sentCount = state.sentCount,
                    onSend = viewModel::reply,
                    mentionable = mentionCandidates(state.members, state.people, state.me),
                )
            }
        },
    ) { padding ->
        val thread = state.thread
        LazyColumn(Modifier.fillMaxSize().padding(padding).testTag("community_thread"), contentPadding = PaddingValues(vertical = 8.dp)) {
            thread.root?.let { root ->
                threadRows(listOf(root), state, indent = false, rowActions)
                item { HorizontalDivider(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) }
            }
            if (thread.hasOlder || thread.loadingOlder) {
                item(key = "older") {
                    Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                        if (thread.loadingOlder) {
                            CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        } else {
                            TextButton(onClick = viewModel::loadOlder, modifier = Modifier.testTag("community_older_replies")) {
                                Text(stringResource(R.string.community_client_older_replies))
                            }
                        }
                    }
                }
            }
            if (thread.loading && thread.replies.isEmpty()) {
                item { Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(24.dp)) } }
            }
            threadRows(thread.replies, state, indent = true, rowActions)
            thread.error?.let { item { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp)) } }
        }
    }
}

/** What a thread row can do; null where the user may not (not a member, cannot write). */
private class ThreadRowActions(
    val onMenu: ((CommunityMessage) -> Unit)?,
    val onToggle: ((CommunityMessage, String) -> Unit)?,
    val onReactors: (CommunityMessage, String) -> Unit,
    val onShow: (String) -> Unit,
)

private fun LazyListScope.threadRows(messages: List<CommunityMessage>, state: CommunityThreadState, indent: Boolean, actions: ThreadRowActions) {
    items(foldHidden(messages, state.hidden, state.me), key = { it.key }) { row ->
        when (row) {
            is ThreadRow.Hidden -> HiddenRow(onShow = { actions.onShow(row.author) }, indent = indent)
            is ThreadRow.Shown -> {
                val message = row.message
                MessageRow(
                    message, state.people, state.me, thread = null, onOpenThread = null, indent = indent, withDate = true,
                    onMenu = actions.onMenu?.let { { it(message) } },
                    onToggleReaction = actions.onToggle?.let { toggle -> { emoji: String -> toggle(message, emoji) } },
                    onShowReactors = { emoji -> actions.onReactors(message, emoji) },
                )
            }
        }
    }
}
