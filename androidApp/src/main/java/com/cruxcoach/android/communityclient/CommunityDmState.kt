package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.ChannelMember
import com.cruxcoach.communityclient.ChannelType
import com.cruxcoach.communityclient.CommunityKinds
import com.cruxcoach.communityclient.CommunityProfile
import com.cruxcoach.communityclient.DirectMessages
import com.cruxcoach.communityclient.DmPreview
import com.cruxcoach.communityclient.NotifyRoom
import com.cruxcoach.communityclient.NotifyText
import com.cruxcoach.communityclient.Npub
import com.cruxcoach.communityclient.OutgoingMessage
import com.cruxcoach.communityclient.OutgoingState
import com.cruxcoach.communityclient.RoomListItem
import com.cruxcoach.communityclient.SessionState
import java.text.Collator
import java.text.Normalizer
import java.util.Locale

/**
 * How a DM shows in the list and on its screen: its name ([DirectMessages.title] with the names
 * the room screens show, a short key for someone without one; empty when nobody else is left),
 * whether it is a group, and for a 1:1 DM the other person for the avatar.
 */
data class DmLook(
    val title: String,
    val group: Boolean,
    val person: String? = null,
    /** The other person's plain profile name, for the initials. */
    val personLabel: String? = null,
    /** Someone else opened it and the user never wrote there: "New". */
    val stranger: Boolean = false,
    /** Its newest message for the list's second line; null while none is known. */
    val last: DmLastLine? = null,
    /** When it was last written in as far as known (else opened; unix seconds): the list's order. */
    val activityAt: Long = 0,
)

/**
 * The user's newest message to a DM still in the outbox: the DM's line until the relay's copy of it
 * (or a newer message) is the DM's newest message there.
 */
data class OwnOnItsWay(
    /** As the line shows it: "You:", its words, the clock or the warning sign, when it was written. */
    val line: DmLastLine,
    /** The event ids it went out as: a newest message with one of them is its relay copy. */
    val sentAs: List<String>,
)

/**
 * Per room id, the user's newest message there in [items] (messages and thread replies), from the
 * outbox as it is, with the [session] as it is now.
 */
internal fun ownOnItsWay(items: List<OutgoingMessage>, session: SessionState): Map<String, OwnOnItsWay> {
    // The rule of the message's row on the DM's screen: "offline" while not connected, else "not sent".
    val connected = connectionProblem(session) == null
    return items.filter { it.kind == CommunityKinds.STREAM_MESSAGE }.groupBy { it.channelId }.mapValues { (_, mine) ->
        val newest = mine.maxBy { it.createdAt }
        val line = DmLastLine(
            at = newest.createdAt,
            mine = true,
            text = NotifyText.plain(newest.text),
            attachment = newest.attachments.firstOrNull()?.kind,
            // Gone out: no symbol while the relay's copy is on its way here. Failed for want of a
            // connection, it goes by itself once the session is back: the clock until then. Failed
            // so while connected (no answer from the relay, the media server down), nothing sends it
            // until the session signs in again: the warning sign, as its row says "not sent".
            sending = when {
                newest.state == OutgoingState.SENT -> null
                newest.waitsForConnection && !connected -> OutgoingState.SENDING
                else -> newest.state
            },
        )
        OwnOnItsWay(line, newest.sentAs)
    }
}

/**
 * The looks of the DMs in [rooms], by id, with the profiles loaded so far and each DM's newest
 * message as far as known ([previews]; nothing of a message by someone in [hidden]). An own message
 * still on its way ([outgoing], [ownOnItsWay]) is the newest until the relay's copy of it, or a
 * newer message, is the preview.
 */
fun dmLooks(
    rooms: List<RoomListItem>,
    profiles: Map<String, CommunityProfile>,
    me: String,
    wording: PeopleWording = PeopleWording(),
    npubOf: (String) -> String = Npub::of,
    previews: Map<String, DmPreview> = emptyMap(),
    hidden: Set<String> = emptySet(),
    outgoing: Map<String, OwnOnItsWay> = emptyMap(),
): Map<String, DmLook> {
    val dms = rooms.filter { it.channel.type == ChannelType.DM }
    if (dms.isEmpty()) return emptyMap()
    val everyone = dms.flatMap { it.channel.participants }.distinct()
    val people = roomPeople(profiles, everyone.map { ChannelMember(it, "member") }, emptyList(), me, wording, npubOf)
    return dms.associate { item ->
        val group = DirectMessages.isGroup(item.channel)
        val title = DirectMessages.title(item.channel.participants, me, wording.more) { people.name(it) ?: shortNpub(npubOf(it)) }
        val person = DirectMessages.others(item.channel, me).singleOrNull()?.takeIf { !group }
        // In a group the sender before the words: the first name is enough there.
        val preview = previews[item.channel.id]
        val own = outgoing[item.channel.id]?.takeIf { own -> preview == null || (preview.messageId !in own.sentAs && preview.createdAt <= own.line.at) }
        val last = own?.line ?: preview?.let {
            lastLineOf(it, me, group, hidden) { key ->
                people.plain(key)?.trim()?.substringBefore(' ')?.takeIf { it.isNotEmpty() } ?: people.name(key) ?: shortNpub(npubOf(key))
            }
        }
        val activity = maxOf(last?.at ?: 0L, item.channel.createdAt ?: 0L)
        item.channel.id to DmLook(title, group, person, person?.let(people::plain), item.dmStranger, last, activity)
    }
}

/** One person the picker offers: the name the room screens show, the plain one for initials, and a short key where two share a name. */
data class PickPerson(val pubkey: String, val name: String, val label: String?, val suffix: String? = null)

/** What the user chose in the people picker; the view model keeps it. [addTo]: adding to this group DM, else a new DM. */
data class PickerChoices(
    val query: String = "",
    val picked: List<String> = emptyList(),
    val addTo: String? = null,
    val limit: Int = DirectMessages.MAX_OTHERS,
    val busy: Boolean = false,
    val error: PublishError? = null,
) {
    /** [pubkey] picked, or taken out again; nothing past [limit]. */
    fun toggle(pubkey: String): PickerChoices = when {
        pubkey in picked -> copy(picked = picked - pubkey, error = null)
        picked.size >= limit -> this
        else -> copy(picked = picked + pubkey, error = null)
    }
}

/** The people picker as it shows: the people found for [query], the picks as chips (at most [limit]). */
data class PeoplePicker(
    val query: String = "",
    val people: List<PickPerson> = emptyList(),
    val picked: List<PickPerson> = emptyList(),
    val limit: Int = DirectMessages.MAX_OTHERS,
    val addTo: String? = null,
    val busy: Boolean = false,
    val error: PublishError? = null,
) {
    val full: Boolean get() = picked.size >= limit
}

/**
 * Everyone the user can write to: [people], the members of their rooms and DMs, never the user,
 * nobody they hid, nobody in [exclude] (a group's members when adding). Named as the room screens
 * name them ([roomPeople]), so two with one name stay apart; people with a name first, by name.
 */
fun pickablePeople(
    people: Set<String>,
    profiles: Map<String, CommunityProfile>,
    me: String,
    hidden: Set<String>,
    exclude: Set<String> = emptySet(),
    wording: PeopleWording = PeopleWording(),
    npubOf: (String) -> String = Npub::of,
): List<PickPerson> {
    val keys = people.filter { it != me && it !in hidden && it !in exclude }
    val names = roomPeople(profiles, keys.map { ChannelMember(it, "member") }, emptyList(), me, wording, npubOf)
    val collator = Collator.getInstance(Locale.ROOT).apply { strength = Collator.SECONDARY }
    return keys.map { PickPerson(it, names.name(it) ?: shortNpub(npubOf(it)), names.plain(it), names.suffix(it)) }
        .sortedWith(compareBy<PickPerson> { it.label == null }.thenComparator { a, b -> collator.compare(a.name, b.name) }.thenBy { it.pubkey })
}

/** The picker for [choices]: [all] filtered by the query over names (case and accents aside), the picks in the order chosen. */
fun buildPicker(all: List<PickPerson>, choices: PickerChoices): PeoplePicker {
    val byKey = all.associateBy { it.pubkey }
    val query = fold(choices.query.trim())
    val shown = if (query.isEmpty()) all else all.filter { query in fold(it.name) }
    return PeoplePicker(choices.query, shown, choices.picked.mapNotNull(byKey::get), choices.limit, choices.addTo, choices.busy, choices.error)
}

private val MARKS = Regex("\\p{Mn}+")

private fun fold(text: String): String = MARKS.replace(Normalizer.normalize(text, Normalizer.Form.NFD), "").lowercase(Locale.ROOT)

/** What a DM's screen shows besides a room's: its look, the stranger line, its menu and sheets, the picker to add people. */
data class DmInfo(
    val look: DmLook,
    /** Who opened it, while the user never wrote there: the line on top offers to hide the DM or them. */
    val stranger: String? = null,
    val menuOpen: Boolean = false,
    val honestyOpen: Boolean = false,
    /** A group DM with room for more: "Add person". */
    val canAdd: Boolean = false,
    val picker: PeoplePicker? = null,
    val busy: Boolean = false,
    /** Hidden: the screen goes back. */
    val gone: Boolean = false,
)

/** What the user did on a DM's screen; the view model keeps it. */
data class DmChoices(
    val menuOpen: Boolean = false,
    val honestyOpen: Boolean = false,
    val picker: PickerChoices? = null,
    val busy: Boolean = false,
    val gone: Boolean = false,
)

/** The DM screen's part for [room] (null when it is no DM), its [look], and whom the picker may add ([pickable]). */
fun buildDmInfo(room: RoomListItem?, look: DmLook?, choices: DmChoices, pickable: List<PickPerson>): DmInfo? {
    if (room == null || look == null || room.channel.type != ChannelType.DM) return null
    val people = room.channel.participants.distinct().size
    return DmInfo(
        look = look,
        stranger = room.channel.creator?.takeIf { room.dmStranger },
        menuOpen = choices.menuOpen,
        honestyOpen = choices.honestyOpen,
        canAdd = look.group && people < DirectMessages.MAX_PEOPLE,
        picker = choices.picker?.let { buildPicker(pickable, it) },
        busy = choices.busy,
        gone = choices.gone,
    )
}

/**
 * The rooms the background check asks about: every room and DM the user is in, hidden DMs too
 * (a message brings one back). A DM goes without a name: the relay's says nothing, and the check
 * keeps no person's name.
 */
internal fun notifyRoomsOf(rooms: List<RoomListItem>): List<NotifyRoom> =
    rooms.filter { it.isMember }.map { room ->
        val dm = room.channel.type == ChannelType.DM
        NotifyRoom(room.channel.id, if (dm) "" else room.channel.name, room.channel.type.wire)
    }
