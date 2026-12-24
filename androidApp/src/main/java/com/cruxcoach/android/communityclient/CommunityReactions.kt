package com.cruxcoach.android.communityclient

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.theme.CruxCoachDesign
import com.cruxcoach.android.ui.theme.OrangeAccent
import com.cruxcoach.communityclient.CommunityMessage
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState

/** The kinds of reaction drawn under a message at most; the others are behind one "+n". */
internal const val MAX_REACTION_CHIPS = 12

/** The kinds of reaction the who-reacted sheet offers at most. */
internal const val MAX_REACTION_TABS = 60

/** At most [max] of the kinds of reaction [all], most used first; the user's own ([me]) go before others. */
internal fun shownReactions(all: Map<String, Set<String>>, me: String, max: Int): List<Map.Entry<String, Set<String>>> {
    val byUse = all.entries.sortedByDescending { it.value.size }
    if (byUse.size <= max) return byUse
    return byUse.sortedByDescending { me in it.value }.take(max).sortedByDescending { it.value.size }
}

/**
 * The reactions under a message: a tap adds or takes back the user's own ([onToggle], null where
 * the user may not write), a long press shows who reacted ([onShowReactors]). Kinds beyond
 * [MAX_REACTION_CHIPS] are one "+n", which opens that list too.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReactionChips(message: CommunityMessage, me: String, onToggle: ((String) -> Unit)?, onShowReactors: ((String) -> Unit)?) {
    if (message.reactions.isEmpty()) return
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.padding(top = 2.dp),
    ) {
        val shown = remember(message.reactions, me) { shownReactions(message.reactions, me, MAX_REACTION_CHIPS) }
        shown.forEach { (emoji, authors) ->
            ReactionChip(
                emoji, authors.size, selected = me in authors,
                onClick = onToggle?.let { { it(emoji) } },
                onLongClick = onShowReactors?.let { { it(emoji) } },
            )
        }
        val more = message.reactions.size - shown.size
        if (more > 0) MoreReactions(more, onShowReactors?.let { { it(shown.first().key) } })
    }
}

/** "+[count]" for the kinds of reaction not drawn; a tap opens the list of who reacted. */
@Composable
private fun MoreReactions(count: Int, onClick: (() -> Unit)?) {
    val label = stringResource(R.string.community_reactors_title)
    Box(
        Modifier.heightIn(min = 32.dp)
            .clip(RoundedCornerShape(50))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(enabled = onClick != null, onClickLabel = label, role = Role.Button) { onClick?.invoke() }
            .padding(horizontal = 10.dp, vertical = 4.dp)
            .testTag("community_reaction_more"),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            "+$count",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

/**
 * One reaction: [selected] is the user's own. Under a message it is a checkbox (a tap gives or takes
 * back the reaction); in the who-reacted sheet ([role] Tab) it picks the emoji whose people show.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ReactionChip(emoji: String, count: Int, selected: Boolean, onClick: (() -> Unit)?, onLongClick: (() -> Unit)?, role: Role = Role.Checkbox) {
    val shape = RoundedCornerShape(50)
    val colors = CruxCoachDesign.colors
    Row(
        Modifier.heightIn(min = 32.dp)
            .clip(shape)
            .background(if (selected) colors.brandAccentContainer else MaterialTheme.colorScheme.surfaceVariant)
            .then(if (selected) Modifier.border(1.dp, OrangeAccent, shape) else Modifier)
            .semantics { if (role == Role.Tab) this.selected = selected else toggleableState = ToggleableState(selected) }
            .combinedClickable(
                enabled = onClick != null || onLongClick != null,
                role = role,
                onLongClickLabel = stringResource(R.string.community_reactors_title),
                onClick = { onClick?.invoke() },
                onLongClick = onLongClick,
            )
            .padding(horizontal = 10.dp, vertical = 4.dp)
            .testTag("community_reaction_chip"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "$emoji $count",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) colors.onBrandAccentContainer else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

/**
 * Who reacted to [message]: its emoji on top (the long-pressed one, [start], chosen), below the
 * names with that emoji, the user first ([whoReacted]). From the reactions the timeline holds.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun WhoReactedSheet(message: CommunityMessage, start: String, people: RoomPeople, me: String, onDismiss: () -> Unit) {
    val emojis = remember(message.reactions, me, start) {
        val shown = shownReactions(message.reactions, me, MAX_REACTION_TABS).map { it.key }
        if (start in shown || start !in message.reactions) shown else shown + start
    }
    var chosen by rememberSaveable(message.id) { mutableStateOf(start) }
    if (emojis.isEmpty()) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }
    val emoji = chosen.takeIf { it in message.reactions } ?: emojis.first()
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp).testTag("community_reactors")) {
            FlowRow(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                emojis.forEach { e ->
                    ReactionChip(e, message.reactions[e].orEmpty().size, selected = e == emoji, onClick = { chosen = e }, onLongClick = null, role = Role.Tab)
                }
            }
            whoReacted(message, emoji, people, me).forEach { key -> PersonLine(key, people, me) }
        }
    }
}

/** Initials, the name the room shows and the person's chips, in one line. */
@Composable
internal fun PersonLine(pubkey: String, people: RoomPeople, me: String, horizontal: Dp = 16.dp, trailing: @Composable () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = horizontal, vertical = 4.dp).testTag("community_person_line"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Avatar(pubkey, people)
        NameText(
            authorName(pubkey, people, me),
            people.suffix(pubkey),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
        )
        PersonChips(pubkey, people)
        trailing()
    }
}
