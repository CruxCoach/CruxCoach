package com.cruxcoach.android.communityclient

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
import androidx.compose.foundation.lazy.items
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.common.InfoButton
import com.cruxcoach.android.ui.theme.CruxCoachDesign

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
    val onAskLeave: (String) -> Unit = {},
    val onCancelLeave: () -> Unit = {},
    val onLeave: (String) -> Unit = {},
    val onRetryFailed: () -> Unit = {},
    val onDismissFailure: () -> Unit = {},
    val onOpenAccount: () -> Unit = {},
)

/** The list's callbacks into [viewModel], made once per screen. */
@Composable
internal fun rememberListActions(
    viewModel: CommunityListViewModel,
    onOpenRoom: (String, String) -> Unit,
    onOpenAccount: () -> Unit,
): CommunityListActions =
    remember(viewModel, onOpenRoom, onOpenAccount) {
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
            onAskLeave = viewModel::askLeave,
            onCancelLeave = viewModel::cancelLeave,
            onLeave = viewModel::leave,
            onRetryFailed = viewModel::retryFailed,
            onDismissFailure = viewModel::dismissFailure,
            onOpenAccount = onOpenAccount,
        )
    }

/**
 * The community's room list: favourites, rooms, forums and the open rooms to join, with the
 * unread filter on top and the account at the end. The legend of its marks sits at the info
 * button in the app bar (the only action there, so the title fits at 320 dp and twice the font
 * size); pulling the list down loads the rooms again (for switch and keyboard users, the list's
 * "Reload" action does).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CommunityListScreen(state: CommunityListState, actions: CommunityListActions, onNavigateBack: () -> Unit) {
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
            CommunityListPane(state, actions, Modifier.fillMaxSize())
        }
    }
}

/**
 * The list itself, below the app bar. The connection chip and the messages stay on top, wherever
 * the list is scrolled to; the rooms scroll under them.
 */
@Composable
fun CommunityListPane(state: CommunityListState, actions: CommunityListActions, modifier: Modifier = Modifier) {
    Column(modifier) {
        StatusLines(state, actions)
        RoomList(state, actions, Modifier.weight(1f).fillMaxWidth())
    }
    state.confirmLeave?.let { LeaveDialog(it, actions) }
}

/** Not connected, a join or leave that failed, rooms not loaded: one line each, with its button. */
@Composable
private fun StatusLines(state: CommunityListState, actions: CommunityListActions) {
    state.connection?.let { ConnectionLine(it, actions.onRetryConnection) }
    state.failure?.let { FailureLine(it, state.failureRoom, actions.onRetryFailed, actions.onDismissFailure) }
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

@Composable
private fun RoomList(state: CommunityListState, actions: CommunityListActions, modifier: Modifier) {
    val reload = stringResource(R.string.community_list_reload)
    LazyColumn(
        modifier
            .testTag("community_room_list")
            // Pulling down is a gesture only: switch and keyboard users reload with this action.
            .semantics { customActions = listOf(CustomAccessibilityAction(reload) { actions.onRefresh(); true }) },
        contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp),
    ) {
        item(key = "filters") { FilterLine(state.filter, state.anyUnread, actions) }
        when {
            state.loading && state.isEmpty -> item(key = "loading") {
                Box(Modifier.fillMaxWidth().padding(vertical = 48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            }
            // Before the first list, or when loading failed, the chip or the line on top says why.
            !state.listLoaded || state.loadFailed -> Unit
            state.isEmpty && state.filter == RoomFilter.UNREAD -> item(key = "nothing_unread") {
                EmptyLine(stringResource(R.string.community_list_nothing_unread), Icons.Outlined.DoneAll)
            }
            state.isEmpty -> item(key = "no_rooms") { EmptyLine(stringResource(R.string.community_client_no_rooms), null) }
        }
        section("favorites", R.string.community_list_favorites, state.favorites, state, actions)
        section("rooms", R.string.community_client_section_rooms, state.rooms, state, actions)
        section("forums", R.string.community_client_section_forums, state.forums, state, actions)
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

/** Only while not connected: "Offline" with "Retry", or "Connecting…" (the list and the room screen). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ConnectionLine(problem: ConnectionProblem, onRetry: () -> Unit) {
    val offline = problem == ConnectionProblem.OFFLINE
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).testTag("community_connection"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = if (offline) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceVariant,
            contentColor = if (offline) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.align(Alignment.CenterVertically),
        ) {
            Row(
                Modifier.heightIn(min = 32.dp).padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (offline) Icon(Icons.Outlined.CloudOff, null, Modifier.size(18.dp))
                else CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Text(
                    stringResource(if (offline) R.string.community_client_offline else R.string.community_client_connecting),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
        if (offline) {
            LineButton(
                stringResource(R.string.community_list_retry),
                Icons.Outlined.Refresh,
                onRetry,
                Modifier.align(Alignment.CenterVertically).testTag("community_connection_retry"),
            )
        }
    }
}

/**
 * A join or leave of the room named [room] that did not go through: the action's symbol (as in
 * the menu and on the Join chip), "#room: reason", and "Retry" where trying again can help.
 */
@Composable
private fun FailureLine(failure: RoomActionFailure, room: String, onRetry: () -> Unit, onDismiss: () -> Unit) {
    val reason = stringResource(
        when (failure.error) {
            PublishError.NETWORK -> R.string.community_list_reason_network
            PublishError.RATE_LIMITED -> R.string.community_list_reason_rate_limited
            PublishError.SIGN_REFUSED -> R.string.community_list_reason_sign_refused
            PublishError.NOT_ALLOWED -> R.string.community_list_reason_not_allowed
            PublishError.ONLY_OWNER -> R.string.community_list_reason_only_owner
            PublishError.REFUSED, PublishError.PROFILE_UNAVAILABLE -> R.string.community_list_reason_refused
        },
    )
    val leave = failure.action == RoomAction.LEAVE
    val retryHelps = failure.error == PublishError.NETWORK || failure.error == PublishError.RATE_LIMITED || failure.error == PublishError.SIGN_REFUSED
    val text = stringResource(R.string.community_list_room_failed, room, reason)
    // Where it does not fit, the room's name gets short before the reason does.
    val split = text.endsWith(reason) && text.length > reason.length
    MessageLine(
        text = if (split) text.removeSuffix(reason).trimEnd() else text,
        trailing = reason.takeIf { split },
        icon = if (leave) Icons.AutoMirrored.Outlined.Logout else Icons.Filled.Add,
        iconDescription = stringResource(if (leave) R.string.community_list_leave_failed else R.string.community_list_join_failed),
        button = stringResource(if (retryHelps) R.string.community_list_retry else R.string.action_ok),
        buttonIcon = if (retryHelps) Icons.Outlined.Refresh else Icons.Outlined.Close,
        onClick = if (retryHelps) onRetry else onDismiss,
        tag = "community_room_failure",
    )
}

/**
 * One message in one line (cut short with "…" where it does not fit), with the button that deals
 * with it next to it. [trailing], the message's end, keeps up to two thirds of the line, so it
 * stays readable where [text] has to be cut. TalkBack reads it when it appears or changes.
 */
@Composable
private fun MessageLine(
    text: String,
    trailing: String? = null,
    icon: ImageVector,
    iconDescription: String?,
    button: String,
    buttonIcon: ImageVector,
    onClick: () -> Unit,
    tag: String,
) {
    Row(
        Modifier.fillMaxWidth()
            .padding(start = 16.dp, end = 8.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(icon, iconDescription, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(20.dp))
        if (trailing == null) {
            LineText(text, Modifier.weight(1f))
        } else {
            BoxWithConstraints(Modifier.weight(1f)) {
                val most = maxWidth * 2 / 3
                // Measured first (it has no weight), so the start gets what is left.
                Row(verticalAlignment = Alignment.CenterVertically) {
                    LineText(text, Modifier.weight(1f, fill = false))
                    LineText(trailing, Modifier.padding(start = 4.dp).widthIn(max = most))
                }
            }
        }
        LineButton(button, buttonIcon, onClick)
    }
}

@Composable
private fun LineText(text: String, modifier: Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.error,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

/** The button of a status line: its word, or at large font sizes its symbol alone, so the line keeps room for its text. */
@Composable
private fun LineButton(label: String, icon: ImageVector, onClick: () -> Unit, modifier: Modifier = Modifier) {
    if (LocalDensity.current.fontScale > COMPACT_FONT_SCALE) {
        IconButton(onClick = onClick, modifier = modifier) { Icon(icon, contentDescription = label) }
    } else {
        TextButton(onClick = onClick, modifier = modifier) { Text(label, maxLines = 1) }
    }
}

@Composable
private fun EmptyLine(text: String, icon: ImageVector?) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 32.dp).testTag("community_rooms_empty"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        icon?.let { Icon(it, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) }
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
