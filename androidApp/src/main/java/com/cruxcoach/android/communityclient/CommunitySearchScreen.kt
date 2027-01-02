package com.cruxcoach.android.communityclient

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material.icons.outlined.Tag
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.InputChipDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.common.searchIsCramped
import com.cruxcoach.android.ui.theme.CruxCoachDesign
import com.cruxcoach.communityclient.ChannelType
import com.cruxcoach.communityclient.SearchScope

/** Everything the search screen can ask for. Each does nothing by default (design previews, tests). */
data class SearchActions(
    val onBack: () -> Unit = {},
    val onInput: (String) -> Unit = {},
    val onScope: (SearchScope) -> Unit = {},
    /** The room chip's "x": search everywhere. */
    val onClearRoom: () -> Unit = {},
    val onRetry: () -> Unit = {},
    /** The end of the message results is on screen. */
    val onMore: () -> Unit = {},
    val onOpenMessage: (MessageResult) -> Unit = {},
    val onOpenRoom: (RoomResult) -> Unit = {},
    val onOpenPerson: (String) -> Unit = {},
    val onClosePerson: () -> Unit = {},
    /** The person sheet's "Hide person" or "Show": on this device only. */
    val onHidePerson: (String, Boolean) -> Unit = { _, _ -> },
    /** The person sheet's "Message": the DM with them. */
    val onMessage: (String) -> Unit = {},
    /** "OK" on the sheet's line saying why "Message" failed. */
    val onDismissMessageFailure: () -> Unit = {},
)

/** The magnifier in the room list's and a room's app bar. */
@Composable
internal fun SearchButton(onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.testTag("community_search_button")) {
        Icon(Icons.Outlined.Search, stringResource(R.string.community_search))
    }
}

/** The search screen with its view model; a result opens its room, thread or person sheet. */
@Composable
fun CommunitySearchScreen(
    onNavigateBack: () -> Unit,
    onOpenRoom: (channelId: String, type: String, focus: String?) -> Unit,
    onOpenThread: (channelId: String, type: String, rootId: String) -> Unit,
    viewModel: CommunitySearchViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    // The field's text lives here and changes as the user types, never through the state the view
    // model builds off the main thread (that would lose or reorder letters). The view model only
    // hears it and hands it back when the screen returns (from a result, after a rotation); not
    // saveable, so the term stays out of saved state.
    val input = remember(viewModel) { mutableStateOf(viewModel.input) }
    val wording = rememberPeopleWording()
    LaunchedEffect(wording) { viewModel.setWording(wording) }
    val actions = remember(viewModel, onNavigateBack, onOpenRoom, onOpenThread) {
        SearchActions(
            onBack = onNavigateBack,
            onInput = { text ->
                input.value = text
                viewModel.onInput(text)
            },
            onScope = viewModel::setScope,
            onClearRoom = viewModel::clearRoom,
            onRetry = viewModel::retry,
            onMore = viewModel::loadMore,
            onOpenMessage = { result -> openResult(result, onOpenRoom, onOpenThread) },
            onOpenRoom = { room -> onOpenRoom(room.id, room.type, null) },
            onOpenPerson = viewModel::openPerson,
            onClosePerson = viewModel::closePerson,
            onHidePerson = viewModel::setHidden,
            onMessage = viewModel::message,
            onDismissMessageFailure = viewModel::clearDmError,
        )
    }
    // "Message" opened the DM: there, as from a room (why not: one line on the sheet).
    val openedDm by viewModel.openedDm.collectAsStateWithLifecycle()
    openedDm?.let { id ->
        LaunchedEffect(id) {
            viewModel.openedDmShown()
            onOpenRoom(id, ChannelType.DM.wire, null)
        }
    }
    CommunitySearchContent(state.copy(input = input.value), actions)
}

/** A message found opens where it is: its thread, or its room at it ([searchTarget]). */
internal fun openResult(
    result: MessageResult,
    onOpenRoom: (String, String, String?) -> Unit,
    onOpenThread: (String, String, String) -> Unit,
) {
    when (val target = searchTarget(result)) {
        is LinkTarget.OpenThread -> onOpenThread(target.channelId, target.type, target.rootId)
        is LinkTarget.OpenRoom -> onOpenRoom(target.channelId, target.type, target.focus)
        else -> Unit
    }
}

/**
 * Search: the field in the app bar, the chips for messages, rooms and people (and the room the
 * search is limited to), then one line where nothing is searched yet (where the search runs), a
 * spinner, the results, "Nothing found", or "Search failed" with "Retry".
 */
@Composable
fun CommunitySearchContent(
    state: SearchScreenState,
    actions: SearchActions,
    listState: LazyListState = rememberLazyListState(),
) {
    NewResultsAtTheTop(state, listState)
    Scaffold(
        topBar = {
            Column {
                SearchField(state.input, actions)
                ScopeChips(state, actions)
                // A new search while results show: a thin bar, the results stay.
                if (state.refreshing) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp).testTag("community_search_refreshing"))
                else Spacer(Modifier.height(2.dp))
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (state.phase) {
                SearchPhase.IDLE -> CenterLine(
                    if (state.onPhone) Icons.Outlined.Smartphone else Icons.Outlined.Cloud,
                    stringResource(if (state.onPhone) R.string.community_search_on_phone else R.string.community_search_on_server),
                    "community_search_where",
                )
                SearchPhase.LOADING -> Box(Modifier.fillMaxWidth().padding(top = 48.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.testTag("community_search_loading"))
                }
                SearchPhase.FAILED -> SearchFailedLine(actions.onRetry, "community_search_failed")
                SearchPhase.NOTHING -> Column {
                    if (state.offline) OfflineChip()
                    CenterLine(Icons.Outlined.SearchOff, stringResource(R.string.community_search_nothing), "community_search_nothing")
                }
                SearchPhase.RESULTS -> Results(state, actions, listState)
            }
        }
    }
    state.person?.let { PersonSheet(it, state.names, actions, state.messaging, state.messageFailure) }
}

/**
 * A new query's results start at the top: the list would keep the last query's place, open the new
 * results in the middle or at their end and page on unasked. Once they are in, not while the last
 * results still show. The query seen last is kept across a result opened on top and rotation, so
 * coming back does not jump; with the view model that counted it, so after Android ended the app,
 * the new view model's results (counted from 1 again) start at the top too. Runs in composition, so
 * the next measure applies it.
 */
@Composable
private fun NewResultsAtTheTop(state: SearchScreenState, listState: LazyListState) {
    val seen = rememberSaveable(saver = SeenQuery.Saver) { SeenQuery(state.counter, state.query) }
    if (state.phase == SearchPhase.RESULTS && !state.refreshing && (state.counter != seen.counter || state.query != seen.query)) {
        listState.requestScrollToItem(0)
        seen.counter = state.counter
        seen.query = state.query
    }
}

private class SeenQuery(var counter: Long, var query: Int) {
    companion object {
        val Saver = Saver<SeenQuery, LongArray>(
            save = { longArrayOf(it.counter, it.query.toLong()) },
            restore = { SeenQuery(it[0], it[1].toInt()) },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchField(input: String, actions: SearchActions) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    Surface(color = MaterialTheme.colorScheme.surface) {
        Row(
            Modifier.fillMaxWidth().windowInsetsPadding(TopAppBarDefaults.windowInsets).heightIn(min = 64.dp).padding(start = 4.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = actions.onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back)) }
            val clear = stringResource(R.string.community_search_clear)
            TextField(
                value = input,
                onValueChange = actions.onInput,
                singleLine = true,
                placeholder = { Text(stringResource(R.string.community_search), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                trailingIcon = if (input.isEmpty()) null else {
                    {
                        IconButton(onClick = { actions.onInput(""); focus.requestFocus() }, modifier = Modifier.testTag("community_search_clear")) {
                            Icon(Icons.Outlined.Close, clear)
                        }
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                textStyle = MaterialTheme.typography.titleMedium,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
                modifier = Modifier.weight(1f).focusRequester(focus).testTag("community_search_field"),
            )
        }
    }
    // Opened empty: the keyboard comes up at once.
    LaunchedEffect(Unit) { if (input.isEmpty()) runCatching { focus.requestFocus() } }
}

/** The room the search is limited to (with its "x"), then messages, rooms and people. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ScopeChips(state: SearchScreenState, actions: SearchActions) {
    val colors = FilterChipDefaults.filterChipColors(
        selectedContainerColor = CruxCoachDesign.colors.brandAccentContainer,
        selectedLabelColor = CruxCoachDesign.colors.onBrandAccentContainer,
        selectedLeadingIconColor = CruxCoachDesign.colors.onBrandAccentContainer,
    )
    // At a large font the chips fill up to three lines. While one types they stand in one that scrolls sideways, so a
    // result has room above the keyboard.
    val cramped = searchIsCramped(state.input)
    val sideways = rememberScrollState(if (state.scope == SearchScope.PEOPLE) Int.MAX_VALUE else 0)
    FlowRow(
        Modifier.fillMaxWidth().then(if (cramped) Modifier.horizontalScroll(sideways) else Modifier)
            .padding(horizontal = 16.dp, vertical = 4.dp).selectableGroup().testTag("community_search_chips"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        state.room?.takeIf { state.scope == SearchScope.MESSAGES }?.let { room ->
            InputChip(
                selected = true,
                onClick = actions.onClearRoom,
                // A DM by the name the list gives it, with the list's symbol instead of "#".
                label = { Text(roomLabel(room), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 180.dp)) },
                leadingIcon = if (!room.dm) null else ({ Icon(if (room.group) Icons.Outlined.Group else Icons.Outlined.Person, null, Modifier.size(18.dp)) }),
                trailingIcon = { Icon(Icons.Outlined.Close, stringResource(R.string.community_search_everywhere), Modifier.size(18.dp)) },
                colors = InputChipDefaults.inputChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                    selectedLabelColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    selectedLeadingIconColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    selectedTrailingIconColor = MaterialTheme.colorScheme.onSecondaryContainer,
                ),
                modifier = Modifier.heightIn(min = 48.dp).align(Alignment.CenterVertically).testTag("community_search_room_chip"),
            )
        }
        ScopeChip(SearchScope.MESSAGES, R.string.community_search_messages, Icons.AutoMirrored.Outlined.Chat, state.scope, actions, colors)
        ScopeChip(SearchScope.ROOMS, R.string.community_search_rooms, Icons.Outlined.Tag, state.scope, actions, colors)
        ScopeChip(SearchScope.PEOPLE, R.string.community_search_people, Icons.Outlined.Person, state.scope, actions, colors)
    }
}

@Composable
private fun roomLabel(room: SearchRoom): String =
    if (room.dm) room.name.ifEmpty { stringResource(R.string.community_dm_untitled) } else "#" + room.name

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun androidx.compose.foundation.layout.FlowRowScope.ScopeChip(
    scope: SearchScope,
    label: Int,
    icon: ImageVector,
    chosen: SearchScope,
    actions: SearchActions,
    colors: androidx.compose.material3.SelectableChipColors,
) {
    FilterChip(
        selected = scope == chosen,
        onClick = { actions.onScope(scope) },
        label = { Text(stringResource(label), maxLines = 1) },
        // At a large font the symbol goes, so two chips share a line at 320 dp; the colour still marks the choice.
        leadingIcon = if (LocalDensity.current.fontScale > COMPACT_FONT_SCALE) null else ({ Icon(icon, null, Modifier.size(18.dp)) }),
        colors = colors,
        modifier = Modifier.heightIn(min = 48.dp).align(Alignment.CenterVertically).testTag("community_search_scope_${scope.name.lowercase()}"),
    )
}

@Composable
private fun Results(state: SearchScreenState, actions: SearchActions, listState: LazyListState) {
    // Once for all rows.
    val ago = rememberAgo(state.now)
    LazyColumn(Modifier.fillMaxSize().testTag("community_search_results"), state = listState, contentPadding = PaddingValues(bottom = 24.dp)) {
        if (state.offline) item(key = "offline") { OfflineChip() }
        when (state.scope) {
            SearchScope.MESSAGES -> {
                items(state.messages, key = { "m" + it.id }) { MessageResultRow(it, state.names, state.room?.id == it.roomId, ago, actions) }
                if (state.hasMore || state.moreFailed) item(key = "more") { MoreRow(state, actions) }
            }
            SearchScope.ROOMS -> items(state.rooms, key = { "r" + it.id }) { RoomResultRow(it, actions) }
            SearchScope.PEOPLE -> items(state.people, key = { "p" + it.pubkey }) { PersonResultRow(it, state.names, actions) }
        }
    }
}

/**
 * The end of the messages: the next page loads while it shows (also as the only row, when the pages
 * so far had nothing to show); failed, one line with "Retry".
 */
@Composable
private fun MoreRow(state: SearchScreenState, actions: SearchActions) {
    if (state.moreFailed) {
        SearchFailedLine(actions.onMore, "community_search_more_failed")
        return
    }
    // Again after each page, while this row is still on screen.
    LaunchedEffect(state.messages.size, state.loadingMore) { if (!state.loadingMore) actions.onMore() }
    Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(Modifier.size(24.dp).testTag("community_search_more"), strokeWidth = 2.dp)
    }
}

/** One quiet line in the middle: where the search runs, or that it found nothing. */
@Composable
private fun CenterLine(icon: ImageVector, text: String, tag: String) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 32.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f, fill = false))
    }
}
