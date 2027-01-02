package com.cruxcoach.android.communityclient

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.MailOutline
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cruxcoach.android.R
import com.cruxcoach.communityclient.ChannelMember
import com.cruxcoach.communityclient.CommunityClient
import com.cruxcoach.communityclient.Npub
import com.cruxcoach.communityclient.SessionState
import com.cruxcoach.communityclient.StreamTimeline
import com.cruxcoach.communityclient.SystemNotice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest

/** Which sheet about a room's people is open: its member list, and on top of it (or alone, from a name in a message) one person. */
@Stable
internal class PeopleSheets(members: Boolean, person: String?) {
    var membersOpen by mutableStateOf(members)
    var person by mutableStateOf(person)

    fun openMembers() {
        membersOpen = true
    }

    fun openPerson(pubkey: String) {
        person = pubkey
    }

    fun close() {
        membersOpen = false
        person = null
    }

    companion object {
        val SAVER = listSaver<PeopleSheets, Any?>({ listOf(it.membersOpen, it.person) }, { PeopleSheets(it[0] as Boolean, it[1] as String?) })
    }
}

@Composable
internal fun rememberPeopleSheets(): PeopleSheets = rememberSaveable(saver = PeopleSheets.SAVER) { PeopleSheets(members = false, person = null) }

/**
 * The sheets [sheets] has open. [onMessage]: the DM with a person, null where it makes no sense (a
 * 1:1 DM). [onSetHidden]: hides a person on this phone, or shows them again.
 */
@Composable
internal fun PeopleSheetsHost(sheets: PeopleSheets, state: RoomScreenState, onMessage: ((String) -> Unit)?, onSetHidden: (String, Boolean) -> Unit) {
    if (sheets.membersOpen) MembersSheet(state.members, state.people, state.me, onOpen = sheets::openPerson, onDismiss = { sheets.membersOpen = false })
    sheets.person?.let { key ->
        PersonSheet(
            key, state.people, state.me, hidden = key in state.hidden,
            onMessage = onMessage?.let { open -> { sheets.close(); open(key) } },
            onSetHidden = { onSetHidden(key, it) },
            onDismiss = { sheets.person = null },
        )
    }
}

/**
 * [members] as the list shows them: owners, admins, then everyone by name, people without one
 * after them, and agents and bots last.
 */
internal fun memberOrder(members: List<String>, people: RoomPeople): List<String> {
    fun rank(key: String): Int {
        val chips = people.chips(key)
        return when {
            PersonChip.OWNER in chips -> 0
            PersonChip.ADMIN in chips -> 1
            PersonChip.AGENT in chips || PersonChip.BOT in chips -> 4
            people.name(key) != null -> 2
            else -> 3
        }
    }
    return members.distinct().sortedWith(compareBy({ rank(it) }, { (people.name(it) ?: shortNpubOf(it)).lowercase() }, { it }))
}

/** Those of [members] whose name has [query] in it, or whose npub starts with it. */
internal fun findMembers(members: List<String>, people: RoomPeople, query: String): List<String> {
    val q = query.trim()
    if (q.isEmpty()) return members
    return members.filter { people.name(it)?.contains(q, ignoreCase = true) == true || Npub.of(it).startsWith(q, ignoreCase = true) }
}

/** Who is in the room, by name or short npub, with their role; a tap opens the person. Search from [SEARCH_FROM] members on. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MembersSheet(members: List<String>, people: RoomPeople, me: String, onOpen: (String) -> Unit, onDismiss: () -> Unit) {
    val ordered = remember(members, people) { memberOrder(members, people) }
    var query by rememberSaveable { mutableStateOf("") }
    val shown = remember(ordered, people, query) { findMembers(ordered, people, query) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        modifier = Modifier.testTag("community_members"),
    ) {
        Column(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
            Text(
                pluralStringResource(R.plurals.community_room_members, ordered.size, ordered.size),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp).semantics { heading() },
            )
            if (ordered.size >= SEARCH_FROM) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    leadingIcon = { Icon(Icons.Outlined.Search, null) },
                    placeholder = { Text(stringResource(R.string.community_dm_search), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).testTag("community_members_search"),
                )
            }
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).testTag("community_members_list")) {
                if (shown.isEmpty()) item(key = "nobody") { EmptyLine(stringResource(R.string.community_dm_nobody), Icons.Outlined.SearchOff) }
                items(shown, key = { it }) { key -> MemberRow(key, people, me) { onOpen(key) } }
            }
        }
    }
}

@Composable
private fun MemberRow(pubkey: String, people: RoomPeople, me: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 56.dp).padding(horizontal = 24.dp, vertical = 8.dp)
            .testTag("community_member_${pubkey.take(8)}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Avatar(pubkey, people)
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            NameText(
                authorName(pubkey, people, me), people.suffix(pubkey), MaterialTheme.typography.bodyLarge, MaterialTheme.colorScheme.onSurface,
                Modifier.weight(1f, fill = false),
            )
            PersonChips(pubkey, people)
        }
        // Without a name the row says "You" already.
        if (pubkey == me && people.name(pubkey) != null) {
            Text(stringResource(R.string.community_client_you), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
    }
}

/**
 * One person: who it is, their npub (a tap copies all of it), and for someone else "Message" and
 * "Hide person" or, hidden, "Show person".
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PersonSheet(
    pubkey: String,
    people: RoomPeople,
    me: String,
    hidden: Boolean,
    onMessage: (() -> Unit)?,
    onSetHidden: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        modifier = Modifier.testTag("community_person"),
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            Row(
                Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Avatar(pubkey, people.plain(pubkey), size = 48.dp)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        authorName(pubkey, people, me),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics { heading() }.testTag("community_person_name"),
                    )
                    if (people.chips(pubkey).isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { PersonChips(pubkey, people) }
                }
            }
            val copy = stringResource(R.string.community_person_copy)
            PersonAction(Icons.Outlined.ContentCopy, copy, "community_person_copy", detail = shortNpubOf(pubkey)) {
                context.getSystemService(Context.CLIPBOARD_SERVICE).let { it as ClipboardManager }.setPrimaryClip(ClipData.newPlainText("npub", Npub.of(pubkey)))
                onDismiss()
            }
            if (pubkey != me) {
                onMessage?.let { PersonAction(Icons.Outlined.MailOutline, stringResource(R.string.community_dm_message), "community_person_message", onClick = it) }
                if (hidden) {
                    PersonAction(Icons.Outlined.Visibility, stringResource(R.string.community_person_show), "community_person_show") { onSetHidden(false) }
                } else {
                    PersonAction(Icons.Outlined.VisibilityOff, stringResource(R.string.community_client_action_hide), "community_person_hide") { onSetHidden(true) }
                }
            }
        }
    }
}

@Composable
private fun PersonAction(icon: ImageVector, label: String, tag: String, detail: String? = null, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(label) },
        supportingContent = detail?.let { { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
        leadingContent = { Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp)) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.clickable(role = Role.Button, onClick = onClick).testTag(tag),
    )
}

/** From this many members on the list has a search field: below it everyone is in sight or a short scroll away. */
private const val SEARCH_FROM = 15

/**
 * The room's member list as the relay has it: read once the client is signed in, again after a
 * reconnect and a moment after [changes] counts up (someone came or went, the user joined): the
 * relay writes the new list about then. A read that fails is tried again until it works; nothing
 * comes for it meanwhile, so the list a screen has stays.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun CommunityClient.memberLists(channelId: String, changes: Flow<Int> = flowOf(0)): Flow<List<ChannelMember>> {
    val ready = session.state.map { it == SessionState.Ready }.distinctUntilChanged()
    return combine(ready, changes.distinctUntilChanged()) { up, change -> up to change }.transformLatest { (up, change) ->
        if (!up) return@transformLatest
        if (change > 0) delay(MEMBERS_SETTLE_MS)
        emit(retryingMembers { roomMembers(channelId) })
    }
}

/** [read] until it answers, with longer and longer waits between the tries. */
internal suspend fun retryingMembers(read: suspend () -> List<ChannelMember>): List<ChannelMember> {
    var wait = MEMBERS_RETRY_MS
    while (true) {
        try {
            return read()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            delay(wait)
            wait = minOf(wait * 2, MEMBERS_RETRY_MAX_MS)
        }
    }
}

/** The newest notice of [stream] that someone came or went: another one means another member list. */
internal fun newestMemberChange(stream: StreamTimeline): String? =
    stream.messages.lastOrNull { it.notice?.type in MEMBER_CHANGES }?.id

private val MEMBER_CHANGES = setOf(SystemNotice.Type.MEMBER_JOINED, SystemNotice.Type.MEMBER_LEFT, SystemNotice.Type.MEMBER_REMOVED)
private const val MEMBERS_SETTLE_MS = 1_000L
private const val MEMBERS_RETRY_MS = 3_000L
private const val MEMBERS_RETRY_MAX_MS = 60_000L
