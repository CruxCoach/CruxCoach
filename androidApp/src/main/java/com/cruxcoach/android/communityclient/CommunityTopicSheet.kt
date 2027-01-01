package com.cruxcoach.android.communityclient

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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

/**
 * What the new-topic sheet holds: open or not, the title line, the body and the people picked
 * with `@`. It outlives the sheet and a rotation, so closing the sheet loses nothing written;
 * [sentCount] is the count of topics sent when the text was last cleared.
 */
@Stable
class TopicDraft(open: Boolean = false, title: String = "", body: String = "", mentions: List<MentionCandidate> = emptyList(), sentCount: Int = 0, restoredId: String? = null) {
    var open by mutableStateOf(open)
    var title by mutableStateOf(TextFieldValue(title, TextRange(title.length)))
    var body by mutableStateOf(TextFieldValue(body, TextRange(body.length)))
    var mentions by mutableStateOf(mentions)
    var sentCount by mutableIntStateOf(sentCount)
    var restoredId by mutableStateOf(restoredId)

    fun clear() {
        title = TextFieldValue("")
        body = TextFieldValue("")
        mentions = emptyList()
    }

    companion object {
        val Saver = listSaver<TopicDraft, String>(
            save = { d -> listOf(d.open.toString(), LongTexts.save(d.title.text), LongTexts.save(d.body.text), d.sentCount.toString(), d.restoredId.orEmpty()) + d.mentions.flatMap { listOf(it.pubkey, it.label) } },
            restore = { s ->
                TopicDraft(
                    open = s[0].toBoolean(), title = LongTexts.restore(s[1]), body = LongTexts.restore(s[2]), sentCount = s[3].toIntOrNull() ?: 0, restoredId = s[4].ifEmpty { null },
                    mentions = s.drop(5).chunked(2).filter { it.size == 2 }.map { (pubkey, label) -> MentionCandidate(pubkey, label) },
                )
            },
        )
    }
}

@Composable
fun rememberTopicDraft(): TopicDraft = rememberSaveable(saver = TopicDraft.Saver) { TopicDraft() }

/**
 * Keeps [draft] in step with the forum: a failed topic taken back ([restored]) goes into the
 * sheet once (after what is written, a blank line between) and opens it; the text clears when
 * [sentCount] goes up (a topic went into the list, where it waits until the relay has it).
 * [limitReached]: the picks show the line about the limit (a failed topic whose attachments do
 * not fit next to them stayed in the list): the sheet opens on it.
 */
@Composable
internal fun TopicDraftEffects(draft: TopicDraft, restored: RestoredDraft?, sentCount: Int, limitReached: Boolean = false) {
    LaunchedEffect(restored?.id) {
        val back = restored ?: return@LaunchedEffect
        if (back.id == draft.restoredId) return@LaunchedEffect
        draft.restoredId = back.id
        val (title, body) = splitTopicText(back.text)
        if (draft.title.text.isBlank() && draft.body.text.isBlank()) {
            draft.title = TextFieldValue(title, TextRange(title.length))
            draft.body = TextFieldValue(body, TextRange(body.length))
        } else {
            val text = draft.body.text.trimEnd() + "\n\n" + back.text
            draft.body = TextFieldValue(text, TextRange(text.length))
        }
        draft.mentions = (draft.mentions + back.mentions).distinct()
        draft.open = true
    }
    LaunchedEffect(limitReached) {
        if (limitReached) draft.open = true
    }
    // After process death the view model starts again at 0 while the draft is restored: keep it.
    LaunchedEffect(sentCount) {
        if (sentCount > draft.sentCount) draft.clear()
        draft.sentCount = sentCount
    }
}

/**
 * The new-topic sheet: a title line (the topic's first line, its card's title), the body with
 * `@` suggestions, "+" for pictures and files ([attach], shown under the body), and send.
 * Sending closes it; the topic shows at once in the list. Closing it takes the line about the
 * picks with it, so the next one opens it again.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TopicSheet(draft: TopicDraft, mentionable: List<MentionCandidate>, onSend: (String, List<MentionCandidate>) -> Unit, attach: AttachUi? = null) {
    if (!draft.open) return
    ModalBottomSheet(
        onDismissRequest = {
            draft.open = false
            attach?.onDismissNotice?.invoke()
        },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        modifier = Modifier.testTag("community_topic_sheet"),
    ) {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp).imePadding(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    stringResource(R.string.community_forum_new_topic),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                attach?.let { AttachButton(it) }
                FilledIconButton(
                    onClick = {
                        onSend(topicText(draft.title.text, draft.body.text), draft.mentions)
                        // More picks than a topic takes: nothing went, the sheet stays on the line about the limit.
                        if (attach?.withinLimit != false) draft.open = false
                    },
                    enabled = draft.title.text.isNotBlank() && attach?.state?.preparing != true,
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = OrangeAccent, contentColor = CruxCoachDesign.colors.onBrandAccent),
                    modifier = Modifier.size(48.dp).testTag("community_topic_send"),
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.action_send))
                }
            }
            OutlinedTextField(
                value = draft.title,
                onValueChange = { draft.title = it.copy(text = it.text.replace('\n', ' ')) },
                placeholder = { Text(stringResource(R.string.community_forum_topic_title_hint), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                maxLines = 3,
                textStyle = MaterialTheme.typography.titleSmall,
                modifier = Modifier.fillMaxWidth().testTag("community_topic_title"),
            )
            val body = draft.body
            val labels = remember(mentionable) { mentionable.map { it.label } }
            val query = if (body.selection.collapsed) Mentions.queryAt(body.text, body.selection.start, labels) else null
            val suggestions = query?.let { Mentions.candidates(mentionable, it.query) }.orEmpty()
            if (query != null && suggestions.isNotEmpty()) {
                // What the fields leave, as in the composer.
                MentionSuggestions(suggestions, query.query, Modifier.weight(1f, fill = false)) { picked ->
                    val before = body.text.substring(0, query.start)
                    val after = body.text.substring(body.selection.start)
                    val inserted = "@${picked.label} "
                    draft.body = TextFieldValue(before + inserted + after, selection = TextRange(before.length + inserted.length))
                    draft.mentions = draft.mentions + picked
                }
            }
            OutlinedTextField(
                value = body,
                onValueChange = { draft.body = it },
                visualTransformation = rememberMentionHighlight(draft.mentions, mentionable),
                placeholder = { Text(stringResource(R.string.community_forum_topic_body_hint), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                minLines = 3,
                maxLines = 8,
                modifier = Modifier.fillMaxWidth().testTag("community_topic_body"),
            )
            attach?.let { AttachStrip(it, inset = 0.dp) }
        }
    }
}
