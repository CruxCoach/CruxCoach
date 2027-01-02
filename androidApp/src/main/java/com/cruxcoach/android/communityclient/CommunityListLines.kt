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
import androidx.compose.material.icons.outlined.VisibilityOff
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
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

/**
 * Only while not connected: "Offline" with "Retry", or "Connecting…" (the list and the room screen).
 * A sign-in Amber did not sign says so instead of "Offline": nothing goes on until "Retry".
 * "Connecting…" keeps the button's place (unseen, inert, not read), so both are as high and
 * "Retry" turning one into the other moves nothing.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ConnectionLine(problem: ConnectionProblem, onRetry: () -> Unit) {
    val offline = problem != ConnectionProblem.CONNECTING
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
                when (problem) {
                    ConnectionProblem.CONNECTING -> CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    ConnectionProblem.OFFLINE -> Icon(Icons.Outlined.CloudOff, null, Modifier.size(18.dp))
                    ConnectionProblem.SIGN_REFUSED, ConnectionProblem.SIGN_NO_ANSWER -> Icon(Icons.Outlined.ErrorOutline, null, Modifier.size(18.dp))
                }
                Text(
                    stringResource(
                        when (problem) {
                            ConnectionProblem.CONNECTING -> R.string.community_client_connecting
                            ConnectionProblem.OFFLINE -> R.string.community_client_offline
                            ConnectionProblem.SIGN_REFUSED -> R.string.community_join_sign_refused
                            ConnectionProblem.SIGN_NO_ANSWER -> R.string.community_join_sign_no_answer
                        },
                    ),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
        LineButton(
            stringResource(R.string.community_list_retry),
            Icons.Outlined.Refresh,
            if (offline) onRetry else ({}),
            Modifier.align(Alignment.CenterVertically).then(
                if (offline) Modifier.testTag("community_connection_retry")
                else Modifier.alpha(0f).focusProperties { canFocus = false }.clearAndSetSemantics {},
            ),
        )
    }
}

/**
 * A join or leave of the room named [room] that did not go through: the action's symbol (as in
 * the menu and on the Join chip), "#room: reason", and "Retry" where trying again can help.
 */
@Composable
internal fun FailureLine(failure: RoomActionFailure, room: String, onRetry: () -> Unit, onDismiss: () -> Unit, dm: Boolean = false) {
    val reason = shortReason(failure.error)
    val retryHelps = failure.error.retryHelps
    // A DM is named after its people, without "#".
    val text = stringResource(if (dm) R.string.community_dm_failed else R.string.community_list_room_failed, room.ifEmpty { stringResource(R.string.community_dm_untitled) }, reason)
    // Where it does not fit, the room's name gets short before the reason does.
    val split = text.endsWith(reason) && text.length > reason.length
    MessageLine(
        text = if (split) text.removeSuffix(reason).trimEnd() else text,
        trailing = reason.takeIf { split },
        icon = when (failure.action) {
            RoomAction.LEAVE -> Icons.AutoMirrored.Outlined.Logout
            RoomAction.HIDE -> Icons.Outlined.VisibilityOff
            RoomAction.JOIN -> Icons.Filled.Add
        },
        iconDescription = stringResource(
            when (failure.action) {
                RoomAction.LEAVE -> R.string.community_list_leave_failed
                RoomAction.HIDE -> R.string.community_dm_hide_failed
                RoomAction.JOIN -> R.string.community_list_join_failed
            },
        ),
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
internal fun MessageLine(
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
internal fun LineButton(label: String, icon: ImageVector, onClick: () -> Unit, modifier: Modifier = Modifier) {
    if (LocalDensity.current.fontScale > COMPACT_FONT_SCALE) {
        IconButton(onClick = onClick, modifier = modifier) { Icon(icon, contentDescription = label) }
    } else {
        TextButton(onClick = onClick, modifier = modifier) { Text(label, maxLines = 1) }
    }
}

@Composable
internal fun EmptyLine(text: String, icon: ImageVector?) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 32.dp).testTag("community_rooms_empty"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        icon?.let { Icon(it, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) }
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
