package com.cruxcoach.android.communityclient

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.DoneAll
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.ManageAccounts
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.common.InfoButton
import com.cruxcoach.android.ui.theme.CruxCoachDesign
import com.cruxcoach.communityclient.ChannelType

/** Everything the room list can ask for. Each does nothing by default (design previews, tests). */
data class CommunityListActions(
    val onOpenRoom: (channelId: String, type: String) -> Unit = { _, _ -> },
    val onJoin: (String) -> Unit = {},
    val onFilter: (RoomFilter) -> Unit = {},
    val onMarkAllRead: () -> Unit = {},
    val onToggleMore: () -> Unit = {},
    val onRetryConnection: () -> Unit = {},
    val onRefresh: () -> Unit = {},
    val onOpenMenu: (String) -> Unit = {},
    val onCloseMenu: () -> Unit = {},
    val onFavorite: (String, Boolean) -> Unit = { _, _ -> },
    val onMute: (String, Boolean) -> Unit = { _, _ -> },
    /** What a room notifies for: all messages, mentions and replies, or muted. */
    val onNotifyLevel: (String, RoomNotifyLevel) -> Unit = { _, _ -> },
    val onAskLeave: (String) -> Unit = {},
    val onCancelLeave: () -> Unit = {},
    val onLeave: (String) -> Unit = {},
    val onRetryFailed: () -> Unit = {},
    val onDismissFailure: () -> Unit = {},
    val onOpenAccount: () -> Unit = {},
    /** A DM out of the list (kind:41012). */
    val onHideDm: (String) -> Unit = {},
    /** "+" at "Direct": the people picker. */
    val onNewDm: () -> Unit = {},
    val picker: PickerActions = PickerActions(),
    /** The screen went to the DM the picker opened. */
    val onDmOpened: () -> Unit = {},
    /** The magnifier: the community search. */
    val onSearch: () -> Unit = {},
)

/** The list's callbacks into [viewModel], made once per screen. */
@Composable
internal fun rememberListActions(
    viewModel: CommunityListViewModel,
    onOpenRoom: (String, String) -> Unit,
    onOpenAccount: () -> Unit,
    onSearch: () -> Unit = {},
): CommunityListActions {
    // DM names in the user's language ("+2 more").
    val wording = rememberPeopleWording()
    LaunchedEffect(viewModel, wording) { viewModel.setWording(wording) }
    return remember(viewModel, onOpenRoom, onOpenAccount, onSearch) {
        CommunityListActions(
            onOpenRoom = onOpenRoom,
            onJoin = viewModel::join,
            onFilter = viewModel::setFilter,
            onMarkAllRead = viewModel::markAllRead,
            onToggleMore = viewModel::toggleMore,
            onRetryConnection = viewModel::retryConnection,
            onRefresh = viewModel::refresh,
            onOpenMenu = viewModel::openMenu,
            onCloseMenu = viewModel::closeMenu,
            onFavorite = viewModel::setFavorite,
            onMute = viewModel::setMuted,
            onNotifyLevel = viewModel::setNotifyLevel,
            onAskLeave = viewModel::askLeave,
            onCancelLeave = viewModel::cancelLeave,
            onLeave = viewModel::leave,
            onRetryFailed = viewModel::retryFailed,
            onDismissFailure = viewModel::dismissFailure,
            onOpenAccount = onOpenAccount,
            onHideDm = viewModel::hideDm,
            onNewDm = viewModel::startDm,
            picker = PickerActions(viewModel::pickerQuery, viewModel::togglePick, viewModel::openPicked, viewModel::closePicker),
            onDmOpened = viewModel::dmOpened,
            onSearch = onSearch,
        )
    }
}

/**
 * The community's room list: favourites, rooms, forums and the open rooms to join, with the
 * unread filter on top and the account at the end. The app bar has the search and the info
 * button with the legend of its marks (the title shortens first at 320 dp and twice the font
 * size); pulling the list down loads the rooms again (for switch and keyboard users, the list's
 * "Reload" action does). [listState] is where the list is scrolled to: the home screen keeps it
 * while the account shows in place of the list. [reminder] scrolls with the rooms, above the filters.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CommunityListScreen(
    state: CommunityListState,
    actions: CommunityListActions,
    onNavigateBack: () -> Unit,
    listState: LazyListState = rememberLazyListState(),
    reminder: (@Composable () -> Unit)? = null,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.community_client_title), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back))
                    }
                },
                actions = {
                    SearchButton(actions.onSearch)
                    InfoButton(stringResource(R.string.community_client_title), stringResource(R.string.community_list_info))
                },
            )
        },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = state.refreshing,
            onRefresh = actions.onRefresh,
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            CommunityListPane(state, actions, Modifier.fillMaxSize(), listState, reminder)
        }
    }
}

/**
 * The list itself, below the app bar. The messages stay on top, wherever the list is scrolled to;
 * the rooms scroll under them. The connection line lies over the list's foot instead of pushing
 * the list down: coming, changing to "Connecting…" and going, it leaves every room where it is,
 * also in a list too short to scroll, and the filters stay free. The list's end keeps room for it.
 */
@Composable
fun CommunityListPane(
    state: CommunityListState,
    actions: CommunityListActions,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
    reminder: (@Composable () -> Unit)? = null,
) {
    Column(modifier) {
        StatusLines(state, actions)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            RoomList(state, actions, Modifier.fillMaxSize(), listState, reminder)
            state.connection?.let { problem ->
                // Opaque, and taps on it do not reach the rows under it; read before the list.
                Column(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(MaterialTheme.colorScheme.background)
                        .pointerInput(Unit) {}.semantics { traversalIndex = -1f },
                ) {
                    HorizontalDivider()
                    ConnectionLine(problem, actions.onRetryConnection)
                }
            }
        }
    }
    state.confirmLeave?.let { LeaveDialog(it, actions) }
    state.picker?.let { PeoplePickerSheet(it, actions.picker) }
    // The DM the picker opened, once.
    state.openDm?.let { id ->
        LaunchedEffect(id) {
            actions.onDmOpened()
            actions.onOpenRoom(id, ChannelType.DM.wire)
        }
    }
}

/** A join or leave that failed, rooms not loaded: one line each, with its button. */
@Composable
private fun StatusLines(state: CommunityListState, actions: CommunityListActions) {
    state.failure?.let { FailureLine(it, state.failureRoom, actions.onRetryFailed, actions.onDismissFailure, dm = state.failureIsDm) }
    if (state.loadFailed) {
        MessageLine(
            text = stringResource(R.string.community_list_rooms_failed),
            icon = Icons.Outlined.ErrorOutline,
            iconDescription = null,
            button = stringResource(R.string.community_list_retry),
            buttonIcon = Icons.Outlined.Refresh,
            onClick = actions.onRefresh,
            tag = "community_rooms_failed",
        )
    }
}

/** The connection line's height (with its divider) at the normal font size. */
private val CONNECTION_LINE_ROOM = 57.dp

@Composable
private fun RoomList(
    state: CommunityListState,
    actions: CommunityListActions,
    modifier: Modifier,
    listState: LazyListState,
    reminder: (@Composable () -> Unit)?,
) {
    val reload = stringResource(R.string.community_list_reload)
    LazyColumn(
        modifier
            .testTag("community_room_list")
            // Pulling down is a gesture only: switch and keyboard users reload with this action.
            .semantics { customActions = listOf(CustomAccessibilityAction(reload) { actions.onRefresh(); true }) },
        state = listState,
        // Below the last row, room for the connection line: its coming and going moves nothing.
        contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp + CONNECTION_LINE_ROOM),
    ) {
        // One item: a reminder that comes later is on screen too, not scrolled off above the filters.
        item(key = "filters") {
            Column {
                reminder?.invoke()
                FilterLine(state.filter, state.anyUnread, actions)
            }
        }
        when {
            state.loading && state.isEmpty -> item(key = "loading") {
                Box(Modifier.fillMaxWidth().padding(vertical = 48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            }
            // Before the first list, or when loading failed, the connection line at the foot or the line on top says why.
            !state.listLoaded || state.loadFailed -> Unit
            state.isEmpty && state.filter == RoomFilter.UNREAD -> item(key = "nothing_unread") {
                EmptyLine(stringResource(R.string.community_list_nothing_unread), Icons.Outlined.DoneAll)
            }
            state.isEmpty -> item(key = "no_rooms") { EmptyLine(stringResource(R.string.community_client_no_rooms), null) }
        }
        section("favorites", R.string.community_list_favorites, state.favorites, state, actions)
        section("rooms", R.string.community_client_section_rooms, state.rooms, state, actions)
        section("forums", R.string.community_client_section_forums, state.forums, state, actions)
        dmSection(state, actions)
        if (state.more.isNotEmpty()) {
            item(key = "more") { MoreHeader(state.more.size, state.moreOpen, actions.onToggleMore) }
            if (state.moreOpen) {
                items(state.more, key = { it.id }) { row -> RoomRowItem(row, busy = row.id in state.busy, menuOpen = false, actions) }
            }
        }
        item(key = "account") { AccountRow(actions.onOpenAccount) }
    }
}

private fun LazyListScope.section(key: String, title: Int, rows: List<RoomRow>, state: CommunityListState, actions: CommunityListActions) {
    if (rows.isEmpty()) return
    item(key = "section_$key") { SectionTitle(stringResource(title)) }
    items(rows, key = { it.id }) { row -> RoomRowItem(row, busy = row.id in state.busy, menuOpen = state.menuFor == row.id, actions) }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp).semantics { heading() },
    )
}

/** "More rooms", folded away: the open rooms the user may join. */
@Composable
private fun MoreHeader(count: Int, open: Boolean, onToggle: () -> Unit) {
    val action = stringResource(if (open) R.string.cd_collapse else R.string.cd_expand)
    Row(
        Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 48.dp)
            .clickable(onClickLabel = action, onClick = onToggle)
            .padding(start = 16.dp, end = 16.dp)
            .semantics { heading() }
            .testTag("community_more_rooms"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stringResource(R.string.community_list_more),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f, fill = false),
            )
            CountPill(count.toLong(), muted = true, description = null)
        }
        Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, contentDescription = null)
    }
}

/** The account at the end of the list: name, key, backup, turning the community off. */
@Composable
private fun AccountRow(onOpen: () -> Unit) {
    HorizontalDivider(Modifier.padding(top = 16.dp))
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(onClick = onOpen)
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .testTag("community_list_account"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(Icons.Outlined.ManageAccounts, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(24.dp))
        Text(stringResource(R.string.community_account_section), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** "All" · "Unread", and "Mark all read" next to them (below them where they do not fit). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FilterLine(filter: RoomFilter, anyUnread: Boolean, actions: CommunityListActions) {
    val colors = FilterChipDefaults.filterChipColors(
        selectedContainerColor = CruxCoachDesign.colors.brandAccentContainer,
        selectedLabelColor = CruxCoachDesign.colors.onBrandAccentContainer,
    )
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        // Wrapped at large font sizes: "Mark all read" keeps its distance from the chips.
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.align(Alignment.CenterVertically).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = filter == RoomFilter.ALL,
                onClick = { actions.onFilter(RoomFilter.ALL) },
                label = { Text(stringResource(R.string.community_list_filter_all), maxLines = 1) },
                colors = colors,
                modifier = Modifier.heightIn(min = 48.dp).testTag("community_filter_all"),
            )
            FilterChip(
                selected = filter == RoomFilter.UNREAD,
                onClick = { actions.onFilter(RoomFilter.UNREAD) },
                label = { Text(stringResource(R.string.community_list_filter_unread), maxLines = 1) },
                colors = colors,
                modifier = Modifier.heightIn(min = 48.dp).testTag("community_filter_unread"),
            )
        }
        Spacer(Modifier.weight(1f))
        TextButton(
            onClick = actions.onMarkAllRead,
            enabled = anyUnread,
            modifier = Modifier.align(Alignment.CenterVertically).testTag("community_mark_all_read"),
        ) {
            Icon(Icons.Outlined.DoneAll, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.community_list_mark_all_read), maxLines = 1)
        }
    }
}
