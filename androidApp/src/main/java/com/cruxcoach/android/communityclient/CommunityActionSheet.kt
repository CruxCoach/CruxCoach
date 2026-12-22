package com.cruxcoach.android.communityclient

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.MailOutline
import androidx.compose.material.icons.outlined.RemoveCircleOutline
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.theme.CruxCoachDesign
import com.cruxcoach.android.ui.theme.OrangeAccent
import com.cruxcoach.communityclient.CommunityMessage
import com.cruxcoach.communityclient.MAX_REPORT_REASON_LENGTH
import com.cruxcoach.communityclient.ReportTarget
import com.cruxcoach.communityclient.ReportType

/**
 * Which message's action sheet or who-reacted list a screen shows; the ids survive rotation, so
 * a half-written edit or report stays open.
 */
@Stable
internal class MessageSheets(menu: String?, reactors: String?) {
    var menuFor by mutableStateOf(menu)
    /** "<message id> <emoji>". */
    var reactorsFor by mutableStateOf(reactors)

    fun openMenu(message: CommunityMessage) {
        menuFor = message.id
    }

    fun openReactors(message: CommunityMessage, emoji: String) {
        reactorsFor = message.id + " " + emoji
    }

    companion object {
        val SAVER = listSaver<MessageSheets, String?>({ listOf(it.menuFor, it.reactorsFor) }, { MessageSheets(it[0], it[1]) })
    }
}

@Composable
internal fun rememberMessageSheets(): MessageSheets = rememberSaveable(saver = MessageSheets.SAVER) { MessageSheets(null, null) }

/**
 * The sheet [sheets] has open for a message [find] knows: the action sheet ([MessageActionsHost])
 * or who reacted ([WhoReactedSheet]). [onReply]: opens the message's thread, null where the
 * composer is the reply (in a thread). Also passes the app's wording for agents' names on.
 */
@Composable
internal fun MessageSheetsHost(
    sheets: MessageSheets,
    find: (String) -> CommunityMessage?,
    me: String,
    myRole: String?,
    canReact: Boolean,
    people: RoomPeople,
    actions: CommunityMessageActions,
    onReply: ((CommunityMessage) -> Unit)?,
    onHide: (String) -> Unit,
    onWording: (PeopleWording) -> Unit,
    /** "Message": the DM with the author; null where it makes no sense (a 1:1 DM). */
    onMessage: ((String) -> Unit)? = null,
) {
    val wording = rememberPeopleWording()
    LaunchedEffect(wording) { onWording(wording) }
    sheets.menuFor?.let(find)?.let { message ->
        MessageActionsHost(
            message, me, myRole, canReact, actions,
            onReply = onReply?.let { reply -> { reply(message) } },
            onHide = onHide,
            onDismiss = { sheets.menuFor = null },
            onMessage = onMessage,
        )
    }
    sheets.reactorsFor?.split(' ', limit = 2)?.takeIf { it.size == 2 }?.let { (id, emoji) ->
        find(id)?.let { WhoReactedSheet(it, emoji, people, me, onDismiss = { sheets.reactorsFor = null }) }
    }
}

/** The quick reactions at the top of the action sheet, as in slice 2. */
internal val QUICK_REACTIONS = listOf("👍", "❤️", "😂", "🎉", "🙏", "👀")

/** Which dialog the action sheet opened. */
private sealed interface ActionDialog {
    data object Edit : ActionDialog
    data object Delete : ActionDialog
    data object Remove : ActionDialog
    data object Report : ActionDialog
}

/**
 * The action sheet for one message and the dialogs it opens: quick reactions, then reply, copy,
 * edit and delete (own), report and hide the person (others'), remove (admins), as
 * [messageActions] decides. [canReact]: the user may write here. [onReply] opens the thread,
 * [onHide] hides the author on this device.
 */
@Composable
internal fun MessageActionsHost(
    message: CommunityMessage,
    me: String,
    myRole: String?,
    canReact: Boolean,
    actions: CommunityMessageActions,
    onReply: (() -> Unit)?,
    onHide: (String) -> Unit,
    onDismiss: () -> Unit,
    onMessage: ((String) -> Unit)? = null,
) {
    val clipboard = LocalClipboardManager.current
    var dialog by rememberSaveable(stateSaver = dialogSaver) { mutableStateOf<ActionDialog?>(null) }
    // "Save" for a message with exactly one attachment on the community's server.
    val media = LocalCommunityMedia.current
    val single = remember(media, message.displayContent, message.carriedTags) {
        media?.store?.media(message.displayContent, message.carriedTags)?.attachments?.singleOrNull()
    }
    // A deleted row offers nothing: no copy of text someone took back, no reaction or report the relay would refuse.
    if (message.isDeleted && dialog == null) {
        LaunchedEffect(message.id) { onDismiss() }
        return
    }
    when (dialog) {
        null -> MessageActionSheet(
            actions = messageActions(message, me, myRole, canReply = onReply != null, canSave = single != null, canMessage = onMessage != null),
            reacted = if (canReact) QUICK_REACTIONS.filterTo(HashSet()) { message.reactionId(it, me) != null } else null,
            onReact = { emoji -> actions.toggleReaction(message, emoji); onDismiss() },
            onAction = { action ->
                when (action) {
                    MessageAction.REPLY -> { onDismiss(); onReply?.invoke() }
                    MessageAction.COPY -> { clipboard.setText(AnnotatedString(message.displayContent)); onDismiss() }
                    MessageAction.SAVE -> { onDismiss(); single?.let { media?.save?.invoke(it) } }
                    MessageAction.EDIT -> { actions.editOpened(message.id); dialog = ActionDialog.Edit }
                    MessageAction.DELETE -> dialog = ActionDialog.Delete
                    MessageAction.REPORT -> dialog = ActionDialog.Report
                    MessageAction.HIDE -> { onHide(message.author); onDismiss() }
                    MessageAction.MESSAGE -> { onDismiss(); onMessage?.invoke(message.author) }
                    MessageAction.REMOVE -> dialog = ActionDialog.Remove
                }
            },
            onDismiss = onDismiss,
        )
        ActionDialog.Edit -> {
            val status by actions.editStatus.collectAsState()
            val mine = status[message.id]
            // The dialog stays open until the relay took the edit, so a refused one keeps its text.
            LaunchedEffect(mine?.saved) {
                if (mine?.saved == true) {
                    actions.editClosed(message.id)
                    onDismiss()
                }
            }
            // The text without the attachments' links: they stay as they are (S10 adds or removes none in an edit).
            val editable = remember(message.displayContent, message.carriedTags) { actions.editableText(message) }
            EditDialog(
                original = editable,
                start = mine?.text ?: editable,
                saving = mine?.saving == true,
                error = mine?.error?.let { publishErrorText(it) },
                onSave = { text -> actions.edit(message, text) },
                onDismiss = { actions.editClosed(message.id); onDismiss() },
            )
        }
        ActionDialog.Delete -> DeleteDialog(remove = false, onConfirm = { actions.delete(message); onDismiss() }, onDismiss = onDismiss)
        ActionDialog.Remove -> DeleteDialog(remove = true, onConfirm = { actions.remove(message); onDismiss() }, onDismiss = onDismiss)
        ActionDialog.Report -> ReportDialog(
            onSend = { person, type, reason ->
                val target = if (person) ReportTarget.Person(message.author) else ReportTarget.Message(message.id, message.author)
                actions.report(target, type, reason)
                onDismiss()
            },
            onDismiss = onDismiss,
        )
    }
}

/**
 * The bottom sheet itself: the six quick reactions in one row ([reacted]: the ones the user
 * already gave; null when the user may not react here), then one line per action with its symbol.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MessageActionSheet(
    actions: List<MessageAction>,
    reacted: Set<String>?,
    onReact: (String) -> Unit,
    onAction: (MessageAction) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp).testTag("community_message_menu")) {
            reacted?.let { mine -> QuickReactions(mine, onReact) }
            actions.forEach { action -> ActionRow(action) { onAction(action) } }
        }
    }
}

/** Six emoji in one row; the size is in dp, so a large font does not push them onto two lines. */
@Composable
internal fun QuickReactions(mine: Set<String>, onReact: (String) -> Unit) {
    val emojiSize = with(LocalDensity.current) { 24.dp.toSp() }
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).testTag("community_quick_reactions")) {
        QUICK_REACTIONS.forEach { emoji ->
            val selected = emoji in mine
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                // Selected: the user's own reaction, which a tap takes back.
                Surface(
                    selected = selected,
                    onClick = { onReact(emoji) },
                    shape = CircleShape,
                    color = if (selected) CruxCoachDesign.colors.brandAccentContainer else Color.Transparent,
                    border = if (selected) BorderStroke(2.dp, OrangeAccent) else null,
                    modifier = Modifier.size(48.dp).semantics { contentDescription = emoji },
                ) {
                    Box(contentAlignment = Alignment.Center) { Text(emoji, style = TextStyle(fontSize = emojiSize, lineHeight = emojiSize), maxLines = 1) }
                }
            }
        }
    }
}

@Composable
private fun ActionRow(action: MessageAction, onClick: () -> Unit) {
    val (icon, label) = actionLook(action)
    val danger = action == MessageAction.DELETE || action == MessageAction.REMOVE
    val color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    ListItem(
        headlineContent = { Text(label) },
        leadingContent = { Icon(icon, contentDescription = null) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent, headlineColor = color, leadingIconColor = color),
        modifier = Modifier.clickable(role = Role.Button, onClick = onClick).testTag("community_action_${action.name.lowercase()}"),
    )
}

@Composable
private fun actionLook(action: MessageAction): Pair<ImageVector, String> = when (action) {
    MessageAction.REPLY -> Icons.AutoMirrored.Outlined.Reply to stringResource(R.string.community_client_reply_action)
    MessageAction.COPY -> Icons.Outlined.ContentCopy to stringResource(R.string.community_client_action_copy)
    MessageAction.SAVE -> Icons.Outlined.Save to stringResource(R.string.community_media_save)
    MessageAction.EDIT -> Icons.Outlined.Edit to stringResource(R.string.community_client_action_edit)
    MessageAction.DELETE -> Icons.Outlined.Delete to stringResource(R.string.community_client_action_delete)
    MessageAction.REPORT -> Icons.Outlined.Flag to stringResource(R.string.community_client_action_report)
    MessageAction.HIDE -> Icons.Outlined.VisibilityOff to stringResource(R.string.community_client_action_hide)
    MessageAction.MESSAGE -> Icons.Outlined.MailOutline to stringResource(R.string.community_dm_message)
    MessageAction.REMOVE -> Icons.Outlined.RemoveCircleOutline to stringResource(R.string.community_client_action_remove)
}

@Composable
internal fun EditDialog(original: String, start: String, saving: Boolean, error: String?, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    // The cursor behind the text: a field of a plain String has it before, and the first tap only focuses.
    var value by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue(start, TextRange(start.length))) }
    val text = value.text
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.community_client_edit_title)) },
        text = {
            Column {
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    maxLines = 8,
                    enabled = !saving,
                    modifier = Modifier.fillMaxWidth().testTag("community_edit_field"),
                )
                error?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, maxLines = 1, modifier = Modifier.padding(top = 4.dp))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(text) }, enabled = !saving && text.isNotBlank() && text.trim() != original.trim()) {
                Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/**
 * Delete (own, kind:5) or remove (admin, kind:9005), with what really happens at the pinned relay:
 * it marks the message deleted for everyone, keeps it stored, and keeps serving its attachments.
 */
@Composable
internal fun DeleteDialog(remove: Boolean, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        modifier = Modifier.testTag("community_delete_dialog"),
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (remove) R.string.community_client_remove_title else R.string.community_client_delete_title)) },
        text = { Text(stringResource(R.string.community_client_delete_effect)) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(if (remove) R.string.community_client_action_remove else R.string.community_client_action_delete), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** Report the message or its author (kind:1984): the choice on top, then why, then an optional note. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReportDialog(onSend: (person: Boolean, ReportType, String) -> Unit, onDismiss: () -> Unit) {
    var person by rememberSaveable { mutableStateOf(false) }
    var type by rememberSaveable { mutableStateOf<ReportType?>(null) }
    var reason by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (person) R.string.community_client_report_person_title else R.string.community_client_report_message_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = !person, onClick = { person = false }, label = { Text(stringResource(R.string.community_client_report_target_message)) })
                    FilterChip(selected = person, onClick = { person = true }, label = { Text(stringResource(R.string.community_client_report_target_person)) })
                }
                Text(stringResource(R.string.community_client_report_body), style = MaterialTheme.typography.bodyMedium)
                ReportType.entries.forEach { option ->
                    Row(
                        Modifier.fillMaxWidth().selectable(selected = type == option, onClick = { type = option }, role = Role.RadioButton).padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = type == option, onClick = null)
                        Text(reportTypeLabel(option), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = 8.dp))
                    }
                }
                OutlinedTextField(
                    value = reason,
                    onValueChange = { if (it.length <= MAX_REPORT_REASON_LENGTH) reason = it },
                    placeholder = { Text(stringResource(R.string.community_client_report_reason_hint)) },
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth().testTag("community_report_reason"),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { type?.let { onSend(person, it, reason) } }, enabled = type != null) {
                Text(stringResource(R.string.community_client_report_send))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun reportTypeLabel(type: ReportType): String = stringResource(
    when (type) {
        ReportType.SPAM -> R.string.community_client_report_spam
        ReportType.PROFANITY -> R.string.community_client_report_profanity
        ReportType.IMPERSONATION -> R.string.community_client_report_impersonation
        ReportType.NUDITY -> R.string.community_client_report_nudity
        ReportType.ILLEGAL -> R.string.community_client_report_illegal
        ReportType.MALWARE -> R.string.community_client_report_malware
        ReportType.OTHER -> R.string.community_client_report_other
    },
)

/** Keeps the open dialog across rotation. */
private val dialogSaver = Saver<ActionDialog?, String>(
    save = {
        when (it) {
            null -> ""
            ActionDialog.Edit -> "edit"
            ActionDialog.Delete -> "delete"
            ActionDialog.Remove -> "remove"
            ActionDialog.Report -> "report"
        }
    },
    restore = {
        when (it) {
            "edit" -> ActionDialog.Edit
            "delete" -> ActionDialog.Delete
            "remove" -> ActionDialog.Remove
            "report" -> ActionDialog.Report
            else -> null
        }
    },
)
