package com.cruxcoach.android.communityclient

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.WorkspacePremium
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cruxcoach.android.R
import com.cruxcoach.communityclient.AgentWording
import com.cruxcoach.communityclient.CommunityProfile
import com.cruxcoach.communityclient.ThreadSummary
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.ui.res.pluralStringResource
import com.cruxcoach.android.ui.theme.OrangeAccent

/** The person's chips: owner or admin, then agent or bot. A tap on the agent chip says what that means. */
@Composable
internal fun PersonChips(pubkey: String, people: RoomPeople, agentInfoOpen: Boolean = false) {
    people.chips(pubkey).forEach { chip ->
        if (chip == PersonChip.AGENT) AgentChip(people.ownerName(pubkey), agentInfoOpen) else PersonChipView(chip)
    }
}

@Composable
private fun PersonChipView(chip: PersonChip, onClick: (() -> Unit)? = null) {
    val (icon, label) = chipLook(chip)
    // At a large font only the symbol: the label would push the name out (it stays the description).
    val withLabel = LocalDensity.current.fontScale < LARGE_FONT
    val agent = chip == PersonChip.AGENT || chip == PersonChip.BOT
    val container = if (agent) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.secondaryContainer
    val content = if (agent) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onSecondaryContainer
    val shape = RoundedCornerShape(50)
    val body: @Composable () -> Unit = {
        Row(Modifier.padding(horizontal = 6.dp, vertical = 1.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            Icon(icon, null, modifier = Modifier.size(if (withLabel) 12.dp else 16.dp))
            if (withLabel) Text(label, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
        }
    }
    // A small target on purpose: a 48 dp one would make every name line taller.
    val modifier = Modifier.clip(shape).then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
        .semantics { contentDescription = label }.testTag("community_chip_${chip.name.lowercase()}")
    Surface(shape = shape, color = container, contentColor = content, modifier = modifier) { body() }
}

@Composable
private fun chipLook(chip: PersonChip): Pair<ImageVector, String> = when (chip) {
    PersonChip.OWNER -> Icons.Outlined.WorkspacePremium to stringResource(R.string.community_chip_owner)
    PersonChip.ADMIN -> Icons.Outlined.Shield to stringResource(R.string.community_chip_admin)
    PersonChip.AGENT -> Icons.Outlined.SmartToy to stringResource(R.string.community_chip_agent)
    PersonChip.BOT -> Icons.Outlined.SmartToy to stringResource(R.string.community_chip_bot)
}

/** "Agent"; a tap shows one line: an external AI service processes messages to it, and whose agent it is if known. */
@Composable
private fun AgentChip(owner: String?, startOpen: Boolean) {
    var open by remember { mutableStateOf(startOpen) }
    Box {
        PersonChipView(PersonChip.AGENT) { open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Text(
                owner?.let { stringResource(R.string.community_agent_info_owner, it) } ?: stringResource(R.string.community_agent_info),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.widthIn(max = 280.dp).padding(horizontal = 12.dp, vertical = 6.dp).testTag("community_agent_info"),
            )
        }
    }
}

/**
 * A run of messages by a hidden person: the crossed-out eye where the initials would be, "Hidden"
 * where the text would start, and "Show", which shows the person again, in one quiet line. A run
 * that ends at a message with replies shows that [thread]'s chip below, which opens it.
 */
@Composable
internal fun HiddenRow(onShow: () -> Unit, indent: Boolean = false, thread: ThreadSummary? = null, onOpenThread: (() -> Unit)? = null) {
    // The same columns as a message row: 12 dp (thread replies 32), the 32 dp avatar, 10 dp.
    val start = if (indent) 32.dp else 12.dp
    Column(Modifier.fillMaxWidth().testTag("community_hidden")) {
        HiddenLine(start, onShow)
        val replies = thread?.let { maxOf(it.replyCount, it.descendantCount) } ?: 0
        if (replies > 0 && onOpenThread != null) {
            Box(Modifier.padding(start = start + 42.dp, bottom = 4.dp)) { ThreadChip(replies, onOpenThread) }
        }
    }
}

@Composable
private fun HiddenLine(start: Dp, onShow: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(start = start, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) { Icon(Icons.Outlined.VisibilityOff, null, tint = muted, modifier = Modifier.size(16.dp)) }
        Text(
            stringResource(R.string.community_hidden_run),
            style = MaterialTheme.typography.labelSmall,
            color = muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 10.dp).weight(1f, fill = false),
        )
        TextButton(onClick = onShow, contentPadding = PaddingValues(horizontal = 8.dp), modifier = Modifier.testTag("community_hidden_show")) {
            Text(stringResource(R.string.community_hidden_show), style = MaterialTheme.typography.labelMedium, maxLines = 1)
        }
    }
}

/**
 * A forum topic by a hidden person: no title and no name, only the crossed-out eye, "Hidden",
 * "Show" and the number of comments. A tap still opens it, so comments by others stay reachable.
 */
@Composable
internal fun HiddenTopicCard(comments: Int, onOpen: () -> Unit, onShow: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val label = pluralStringResource(R.plurals.community_client_comments, comments, comments)
    val hidden = stringResource(R.string.community_hidden_run)
    // At a large font the card has no room for the word: the eye says it (and tells TalkBack).
    val withLabel = LocalDensity.current.fontScale < LARGE_FONT
    Card(
        Modifier.fillMaxWidth().clickable(onClick = onOpen).testTag("community_hidden_topic"),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
    ) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 12.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.VisibilityOff, hidden.takeUnless { withLabel }, tint = muted, modifier = Modifier.size(16.dp))
            if (withLabel) {
                Text(hidden, style = MaterialTheme.typography.labelSmall, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 8.dp).weight(1f))
            } else {
                Spacer(Modifier.weight(1f))
            }
            TextButton(onClick = onShow, contentPadding = PaddingValues(horizontal = 8.dp), modifier = Modifier.testTag("community_hidden_show")) {
                Text(stringResource(R.string.community_hidden_show), style = MaterialTheme.typography.labelMedium, maxLines = 1)
            }
            Row(Modifier.semantics(mergeDescendants = true) { contentDescription = label }, verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.ChatBubbleOutline, null, tint = OrangeAccent, modifier = Modifier.size(16.dp))
                Text(comments.toString(), style = MaterialTheme.typography.labelMedium, color = OrangeAccent, maxLines = 1, modifier = Modifier.padding(start = 4.dp))
            }
        }
    }
}

/** A name whose short key ([suffix], "rcaj" in "Tom · rcaj") stays visible: the part before it shortens first. */
@Composable
internal fun NameText(name: String, suffix: String?, style: TextStyle, color: Color, modifier: Modifier = Modifier, fontWeight: FontWeight? = null) {
    val tail = suffix?.let { " \u00b7 $it" }?.takeIf { name.length > it.length && name.endsWith(it) }
    if (tail == null) {
        Text(name, style = style, color = color, fontWeight = fontWeight, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = modifier)
        return
    }
    Row(modifier) {
        Text(name.removeSuffix(tail), style = style, color = color, fontWeight = fontWeight, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        Text(tail, style = style, color = color, fontWeight = fontWeight, maxLines = 1, softWrap = false)
    }
}

/** Font scales from which chips show only their symbol. */
private const val LARGE_FONT = 1.5f

/**
 * "Hidden people" in the account: one row with the count while anyone is hidden; it opens the
 * list, each with "Show". [profiles]: names as loaded.
 */
@Composable
internal fun HiddenPeopleRow(hidden: List<String>, profiles: Map<String, CommunityProfile>, onShow: (String) -> Unit) {
    if (hidden.isEmpty()) return
    var open by rememberSaveable { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clickable { open = true }.heightIn(min = 48.dp).testTag("community_hidden_people"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(Icons.Outlined.VisibilityOff, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
        Text(stringResource(R.string.community_hidden_people), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Text(hidden.size.toString(), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (open) HiddenPeopleDialog(hidden, profiles, onShow, onDismiss = { open = false })
}

/**
 * The hidden people, each with "Show" (the eye). There is no room around them to tell two of one
 * name apart, so the short npub stands under every name; long names wrap.
 */
@Composable
internal fun HiddenPeopleDialog(hidden: List<String>, profiles: Map<String, CommunityProfile>, onShow: (String) -> Unit, onDismiss: () -> Unit) {
    val people = remember(profiles) { RoomPeople(profiles) }
    AlertDialog(
        modifier = Modifier.testTag("community_hidden_people_dialog"),
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.community_hidden_people)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                hidden.forEach { key ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("community_person_line"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Avatar(key, people)
                        Column(Modifier.weight(1f)) {
                            people.plain(key)?.let {
                                Text(it, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                            Text(shortNpubOf(key), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                        }
                        IconButton(onClick = { onShow(key) }, modifier = Modifier.testTag("community_hidden_people_show")) {
                            Icon(Icons.Outlined.Visibility, stringResource(R.string.community_hidden_show), tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) } },
    )
}

/** How names read in the app's language: an agent next to someone else's ("Honey von Wes"), and "Du" without a name. */
@Composable
internal fun rememberPeopleWording(): PeopleWording {
    val ofOwner = stringResource(R.string.community_agent_name_of_owner)
    val marked = stringResource(R.string.community_agent_name_marked)
    val you = stringResource(R.string.community_client_you)
    val more = stringResource(R.string.community_dm_more)
    return remember(ofOwner, marked, you, more) {
        PeopleWording(AgentWording({ owner, name -> String.format(ofOwner, owner, name) }, { name -> String.format(marked, name) }), you) { n -> String.format(more, n) }
    }
}
