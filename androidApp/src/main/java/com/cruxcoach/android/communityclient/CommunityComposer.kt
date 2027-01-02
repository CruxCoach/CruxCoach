package com.cruxcoach.android.communityclient

import android.os.SystemClock
import android.util.Log
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.theme.CruxCoachDesign
import com.cruxcoach.android.ui.theme.OrangeAccent
import com.cruxcoach.communityclient.MentionCandidate
import com.cruxcoach.communityclient.Mentions
import kotlinx.coroutines.launch

/**
 * The text field with `@` suggestions and the send button. Send empties the field on the tap
 * when [onSend] takes the message (it waits in the timeline, with its text, until the relay has
 * it); one it does not take (nothing to send, more attachments than a message takes) keeps its
 * text and mentions. [sending] and [error] are the forum's: a topic waits here.
 * [restored] is a failed message taken back from the timeline: its text goes in once, after
 * what is already written (a blank line between), with its mentions. [attach]: "+" for pictures
 * and files, shown above the field; a message may then go without text.
 * [draft]: the text and mentions kept unsent for this room, DM, thread or topic. They go in once,
 * only while the field is empty, and never again once the user changed the field (also to empty);
 * every change of the field after that is reported, so the draft follows it. Until the drafts were
 * read (a cold start) the field shows, read-only, and Send and a message taken back wait: input
 * then would hide the kept draft. A tap meanwhile focuses it; the keyboard comes with the draft.
 * Not [ready] (nothing of the timeline came yet): the field takes text, the send button waits.
 */
@Composable
internal fun Composer(
    hint: String,
    sending: Boolean,
    error: PublishError?,
    /** True if the message was taken. */
    onSend: (String, List<MentionCandidate>) -> Boolean,
    /** Room members the user can mention with `@`, without the user. */
    mentionable: List<MentionCandidate> = emptyList(),
    restored: RestoredDraft? = null,
    attach: AttachUi? = null,
    draft: ComposerDraftUi? = null,
    ready: Boolean = true,
) {
    // A draft known as the composer first shows is its start: no frame with an empty field.
    val start = remember { draft?.takeIf { it.ready }?.current() }
    var value by rememberSaveable(stateSaver = LongTexts.FieldSaver) {
        mutableStateOf(start?.let { TextFieldValue(it.text, selection = TextRange(it.text.length)) } ?: TextFieldValue(""))
    }
    // People picked from the suggestions; only those still named in the text are tagged.
    // Saved like the text, so a rotation does not send "@Name" without its tag.
    var chosen by rememberSaveable(stateSaver = mentionsSaver) { mutableStateOf(start?.mentions.orEmpty()) }
    var restoredId by rememberSaveable { mutableStateOf<String?>(null) }
    // The draft went in, or the user changed the field: no draft goes in after that. Not so for a text
    // too long to be saved ([LongTexts]): where it is gone, the draft kept of it comes back.
    var draftTaken by rememberSaveable(stateSaver = Saver<Boolean, Boolean>({ it && LongTexts.fits(value.text) }, { it })) { mutableStateOf(start != null) }
    // The drafts were read (warm: at once): the field takes input.
    var settled by remember { mutableStateOf(draft?.ready != false) }
    val shownAt = remember { SystemClock.elapsedRealtime() }

    /** Every change of the text or the people picked goes to the draft; the cursor alone does not. */
    fun change(next: TextFieldValue, mentions: List<MentionCandidate> = chosen) {
        val changed = next.text != value.text || mentions != chosen
        value = next
        chosen = mentions
        if (changed) {
            draftTaken = true
            draft?.onChange?.invoke(next.text, mentions)
        }
    }

    // The drafts were read after the composer showed, or it came back with a field never written
    // (back stack, process death; the draft may have changed meanwhile): the draft goes in now, if
    // nothing was written, and with it the field takes input, so no key comes before it.
    LaunchedEffect(draft?.ready) {
        if (draft?.ready == false) return@LaunchedEffect
        val kept = draft?.current()
        if (kept != null && !draftTaken && value.text.isEmpty()) {
            draftTaken = true
            value = TextFieldValue(kept.text, selection = TextRange(kept.text.length))
            chosen = kept.mentions
        }
        if (!settled) {
            settled = true
            Log.i(LOG_TAG, "event=composer_editable waited_ms=${SystemClock.elapsedRealtime() - shownAt}")
        }
    }
    // A failed message taken back goes in after the kept draft.
    LaunchedEffect(restored?.id, settled) {
        val back = restored ?: return@LaunchedEffect
        if (!settled || back.id == restoredId) return@LaunchedEffect
        restoredId = back.id
        val text = if (value.text.isBlank()) back.text else value.text.trimEnd() + "\n\n" + back.text
        change(TextFieldValue(text, selection = TextRange(text.length)), (chosen + back.mentions).distinct())
    }
    val labels = remember(mentionable) { mentionable.map { it.label } }
    val query = if (settled && value.selection.collapsed) Mentions.queryAt(value.text, value.selection.start, labels) else null
    val suggestions = query?.let { Mentions.candidates(mentionable, it.query) }.orEmpty()
    Surface(tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth().imePadding()) {
        Column(Modifier.fillMaxWidth()) {
            error?.let { ErrorLine(stringResource(R.string.community_client_send_failed, shortReason(it))) }
            attach?.let { AttachStrip(it) }
            if (query != null && suggestions.isNotEmpty()) {
                // What the field and the strip leave of the space above the keyboard, so the field never shrinks for them.
                MentionSuggestions(suggestions, query.query, Modifier.weight(1f, fill = false)) { picked ->
                    val before = value.text.substring(0, query.start)
                    val after = value.text.substring(value.selection.start)
                    val inserted = "@${picked.label} "
                    change(TextFieldValue(before + inserted + after, selection = TextRange(before.length + inserted.length)), chosen + picked)
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(start = if (attach != null) 0.dp else 8.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (attach != null) 2.dp else 6.dp),
            ) {
                attach?.let { AttachButton(it, enabled = !sending) }
                TextField(
                    value = value,
                    onValueChange = { change(it) },
                    modifier = Modifier.weight(1f).testTag("community_composer"),
                    // Read-only, not disabled, while sending or until the drafts were read: disabling would
                    // drop the focus and close the keyboard (a tap before the drafts keeps it for them).
                    readOnly = sending || !settled,
                    visualTransformation = rememberMentionHighlight(chosen, mentionable),
                    placeholder = { Text(hint, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    shape = RoundedCornerShape(24.dp),
                    colors = TextFieldDefaults.colors(
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                        disabledIndicatorColor = Color.Transparent,
                    ),
                    maxLines = 5,
                )
                if (sending) {
                    CircularProgressIndicator(Modifier.padding(8.dp).size(24.dp), color = OrangeAccent, strokeWidth = 2.dp)
                } else {
                    val text = value.text
                    // Pictures still being prepared hold the send; prepared ones may go without text.
                    val canSend = attach?.state?.preparing != true && (text.isNotBlank() || attach?.canSend == true)
                    FilledIconButton(
                        // The text as it is at the tap, not as the button was drawn: a second tap
                        // before the next frame finds the field empty and sends nothing again.
                        onClick = {
                            if (onSend(value.text.trim(), chosen)) change(TextFieldValue(""), emptyList())
                        },
                        enabled = canSend && ready && settled,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = OrangeAccent,
                            contentColor = CruxCoachDesign.colors.onBrandAccent,
                        ),
                        modifier = Modifier.size(48.dp).testTag("community_send"),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.action_send))
                    }
                }
            }
        }
    }
}

private const val LOG_TAG = "CommunityClient"

private val mentionsSaver = androidx.compose.runtime.saveable.listSaver<List<MentionCandidate>, String>(
    save = { list -> list.flatMap { listOf(it.pubkey, it.label) } },
    restore = { flat -> flat.chunked(2).map { (pubkey, label) -> MentionCandidate(pubkey, label) } },
)

/**
 * Members matching the `@` [query] the user is typing, in a list that scrolls and is at most a few
 * rows high; tapping one puts the name into the text. Two with one name show the short key in it.
 */
@Composable
internal fun MentionSuggestions(suggestions: List<MentionCandidate>, query: String, modifier: Modifier = Modifier, onPick: (MentionCandidate) -> Unit) {
    val list = rememberLazyListState()
    // Another letter: the best match is on top again.
    LaunchedEffect(query) { list.scrollToItem(0) }
    Card(
        modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).testTag("community_mention_suggestions"),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = SUGGESTIONS_HEIGHT), state = list) {
            items(suggestions, key = { it.pubkey }) { candidate ->
                Row(
                    Modifier.fillMaxWidth().clickable { onPick(candidate) }.heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    // Initials only for a name: someone without one shows the person symbol, as in the timeline.
                    val named = candidate.label != shortNpubOf(candidate.pubkey)
                    Avatar(candidate.pubkey, candidate.label.takeIf { named }, size = 28.dp)
                    // The text gets the plain name.
                    val key = candidate.pickerLabel.removePrefix(candidate.label + " \u00b7 ").takeIf { it != candidate.pickerLabel }
                    NameText(
                        candidate.pickerLabel, key, MaterialTheme.typography.bodyMedium, MaterialTheme.colorScheme.onSurface,
                        Modifier.weight(1f), FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

/** Four and a half rows: the half one says that there are more. */
private val SUGGESTIONS_HEIGHT = 216.dp

/** Not a member of an open room: one button to join and write. */
@Composable
internal fun JoinBar(onJoin: () -> Unit, joining: Boolean, error: PublishError?) {
    Surface(tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            error?.let { ErrorLine(stringResource(R.string.community_client_join_failed, shortReason(it))) }
            Button(onClick = onJoin, enabled = !joining, modifier = Modifier.fillMaxWidth().testTag("community_join_room")) {
                Text(stringResource(R.string.community_client_join_to_write), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** An announce room or a guest: a lock and one line; [onJoin] adds the room to the user's rooms. */
@Composable
internal fun ReadOnlyBar(onJoin: (() -> Unit)?, joining: Boolean = false, error: PublishError? = null) {
    Surface(tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth().testTag("community_read_only_bar")) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            error?.let { ErrorLine(stringResource(R.string.community_client_join_failed, shortReason(it))) }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Outlined.Lock, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                Text(
                    stringResource(R.string.community_client_read_only),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (onJoin != null) {
                    OutlinedButton(onClick = onJoin, enabled = !joining) { Text(stringResource(R.string.community_room_follow), maxLines = 1) }
                }
            }
        }
    }
}

@Composable
private fun ErrorLine(text: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(Icons.Outlined.ErrorOutline, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
        Text(text, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** The reason in two or three words, for one-line messages. */
@Composable
internal fun shortReason(error: PublishError): String = stringResource(
    when (error) {
        PublishError.NETWORK -> R.string.community_list_reason_network
        PublishError.RATE_LIMITED -> R.string.community_list_reason_rate_limited
        PublishError.SIGN_REFUSED -> R.string.community_list_reason_sign_refused
        PublishError.SIGN_NO_ANSWER -> R.string.community_list_reason_sign_no_answer
        PublishError.NOT_ALLOWED -> R.string.community_list_reason_not_allowed
        PublishError.ONLY_OWNER -> R.string.community_list_reason_only_owner
        PublishError.REFUSED, PublishError.PROFILE_UNAVAILABLE -> R.string.community_list_reason_refused
    },
)

@Composable
internal fun publishErrorText(error: PublishError): String = stringResource(
    when (error) {
        PublishError.SIGN_REFUSED -> R.string.community_client_publish_sign_refused
        PublishError.SIGN_NO_ANSWER -> R.string.community_client_publish_sign_no_answer
        PublishError.NETWORK -> R.string.community_client_error_network
        PublishError.RATE_LIMITED -> R.string.community_client_error_rate_limited
        PublishError.NOT_ALLOWED -> R.string.community_client_publish_not_allowed
        PublishError.REFUSED, PublishError.ONLY_OWNER -> R.string.community_client_publish_refused
        PublishError.PROFILE_UNAVAILABLE -> R.string.community_client_publish_profile_unavailable
    },
)

/** Shows the outcome of a message action once, then clears it. */
@Composable
internal fun ActionFeedbackEffect(feedback: ActionFeedback?, snackbar: SnackbarHostState, onShown: () -> Unit) {
    val text = when (feedback) {
        null -> null
        is ActionFeedback.Failed -> stringResource(R.string.community_client_action_failed, publishErrorText(feedback.reason))
        ActionFeedback.Reported -> stringResource(R.string.community_client_report_sent)
        is ActionFeedback.ReactionNotSent -> stringResource(R.string.community_reaction_not_sent, shortReason(feedback.reason))
    }
    // The snackbar outlives the key: clearing the feedback must not cancel it.
    val scope = rememberCoroutineScope()
    LaunchedEffect(feedback) {
        if (text != null) {
            onShown()
            scope.launch { snackbar.showSnackbar(text) }
        }
    }
}

/**
 * Room members as mention suggestions: the list shows the name the timeline shows (with a short
 * key where two share one), the text gets the plain name minus what Markdown would read.
 */
internal fun mentionCandidates(members: List<String>, people: RoomPeople, me: String): List<MentionCandidate> =
    members.filter { it != me }.map { key ->
        val plain = Mentions.safeLabel(people.plain(key) ?: shortNpubOf(key)).ifEmpty { shortNpubOf(key) }
        MentionCandidate(key, plain, people.name(key) ?: plain)
    }
