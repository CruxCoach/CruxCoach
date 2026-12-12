package com.cruxcoach.communityclient

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * Direct messages as the Buzz relay has them at d676c7b. A DM is a private channel of type `dm`:
 * its kind:39000 carries `hidden` and one `p` per member (buzz-db `store/channel.rs`
 * `group_metadata_tags`), every member has the role `member`, and its messages, threads,
 * reactions, read marks and unread counts are those of any room. Not end-to-end encrypted: the
 * relay stores the plain kind:9 events, and its operator can read them.
 */
object DirectMessages {
    /** Others in one DM at most: nine people in all (`command_executor.rs` `handle_dm_open`). */
    const val MAX_OTHERS = 8

    /** People in one DM at most, the user included. */
    const val MAX_PEOPLE = MAX_OTHERS + 1

    /**
     * Opens the DM with [others] (kind:41010): one `p` per person and empty content, as buzz-sdk's
     * `build_dm_open` and the phone app's `openDm` send it. The relay creates the DM, or returns
     * the one these people already have (and shows it to the user again if they had hidden it),
     * and answers in its OK message: `response:{"channel_id":…,"created":…}` ([responseOf]).
     */
    fun openRequest(others: Collection<String>, createdAt: Long): UnsignedEvent {
        val keys = others.distinct()
        require(keys.size in 1..MAX_OTHERS) { "a DM has 1 to $MAX_OTHERS others" }
        require(keys.all { it.isHex(64) }) { "not a key" }
        return UnsignedEvent(createdAt, CommunityKinds.DM_OPEN, keys.map { listOf("p", it) }, "")
    }

    /**
     * Adds [pubkeys] (kind:41011: the DM's `h`, then one `p` per new person, as buzz-sdk's
     * `build_dm_add_member`). The members of a DM never change at the pinned relay: it opens (or
     * reuses) the DM of everyone together and answers with that one's id
     * (`response:{"channel_id":…}`, `handle_dm_add_member`); the old DM keeps its messages.
     */
    fun addRequest(channelId: String, pubkeys: Collection<String>, createdAt: Long): UnsignedEvent {
        val keys = pubkeys.distinct()
        require(keys.isNotEmpty() && keys.all { it.isHex(64) }) { "not a key" }
        return UnsignedEvent(createdAt, CommunityKinds.DM_ADD_MEMBER, listOf(listOf("h", channelId)) + keys.map { listOf("p", it) }, "")
    }

    /**
     * Hides the DM for the user only (kind:41012, the DM's `h`). The relay answers `{}` and sends
     * the user a new snapshot of their hidden DMs (kind:30622, [visibilityOf]); the membership stays.
     */
    fun hideRequest(channelId: String, createdAt: Long): UnsignedEvent =
        UnsignedEvent(createdAt, CommunityKinds.DM_HIDE, listOf(listOf("h", channelId)), "")

    /**
     * The DM a 41010 or 41011 answer names: `response:` and a JSON object with `channel_id` (and
     * `created` from 41010). Null without one, e.g. `duplicate: already processed` for an event
     * the relay had already taken.
     */
    fun responseOf(message: String): DmResponse? {
        if (!message.startsWith(RESPONSE_PREFIX)) return null
        val obj = runCatching { CommunityJson.parseToJsonElement(message.removePrefix(RESPONSE_PREFIX)) as? JsonObject }.getOrNull() ?: return null
        val id = (obj["channel_id"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { CHANNEL_ID.matches(it) } ?: return null
        return DmResponse(id, (obj["created"] as? JsonPrimitive)?.booleanOrNull)
    }

    /**
     * The user's hidden DMs from the newest snapshot the relay signed (kind:30622, `d` and `p` the
     * user, one `h` per hidden DM; `side_effects.rs` `publish_dm_visibility_snapshot`). [relay]:
     * only its events count; null for events the client took in before (the cache).
     */
    fun visibilityOf(events: Collection<CommunityEvent>, relay: String?, me: String): DmVisibility? =
        events.asSequence()
            .filter { it.kind == CommunityKinds.DM_VISIBILITY && (relay == null || it.pubkey == relay) }
            .filter { it.tagValue("d") == me && it.tagValue("p") == me }
            .maxByOrNull { it.createdAt }
            ?.let { DmVisibility(it.tagValues("h").toSet(), it.createdAt) }

    /** The others in [channel], in the relay's order. */
    fun others(channel: CommunityChannel, me: String): List<String> = channel.participants.filter { it != me }.distinct()

    /**
     * How many people the DM had when it was made: the relay names it `DM` for two and
     * `Group DM (n)` for more (`store/dm.rs` `create_dm`). Null for any other name.
     */
    fun peopleAtStart(channel: CommunityChannel): Int? = when {
        channel.name == "DM" -> 2
        else -> GROUP_NAME.matchEntire(channel.name)?.groupValues?.get(1)?.toIntOrNull()
    }

    /** More than two people when it was made (a group DM stays one when people leave it). */
    fun isGroup(channel: CommunityChannel): Boolean = (peopleAtStart(channel) ?: channel.participants.distinct().size) > 2

    /**
     * Whether a hidden DM can be shown again everywhere with [openRequest] to its others: only
     * while it still has everyone it started with, since the relay finds a DM by its whole set of
     * people and would otherwise make a new one (the phone app's `_resurfaceHiddenDm` does the same).
     */
    fun canReopen(channel: CommunityChannel, me: String): Boolean {
        val people = channel.participants.distinct()
        return me in people && people.size >= 2 && people.size == peopleAtStart(channel)
    }

    /**
     * The DM's name: the other person, or for a group up to three of the others by name and the
     * rest counted, as the Buzz apps write it ("Anna, Ben, Carla, +2 more", dm_channel_labels.dart
     * at d676c7b). [nameOf] gives a person's name as the app shows it, [more] the count in the
     * app's language. Empty when nobody else is left.
     */
    fun title(participants: Collection<String>, me: String, more: (Int) -> String = { "+$it more" }, nameOf: (String) -> String): String {
        val names = participants.filter { it != me }.distinct().map(nameOf).sortedWith(compareBy({ it.lowercase() }, { it }))
        return when {
            names.size <= SHOWN_NAMES -> names.joinToString(", ")
            else -> (names.take(SHOWN_NAMES) + more(names.size - SHOWN_NAMES)).joinToString(", ")
        }
    }

    /**
     * A DM someone else opened and the user never wrote in ([wrote], null while not known): the
     * list marks it "New", the DM offers to hide it or its opener. Not one the relay opened itself
     * (its moderation notices).
     */
    fun isStranger(channel: CommunityChannel, me: String, relay: String?, wrote: Boolean?): Boolean {
        if (channel.type != ChannelType.DM || wrote != false) return false
        val opener = channel.creator ?: return false
        return opener != me && opener != relay
    }

    /** The DM in [rooms] whose people are exactly [people], if the list has one. */
    fun find(rooms: Collection<RoomListItem>, people: Set<String>): String? =
        rooms.firstOrNull { it.channel.type == ChannelType.DM && it.channel.participants.toSet() == people }?.channel?.id

    private const val RESPONSE_PREFIX = "response:"
    private const val SHOWN_NAMES = 3
    private val GROUP_NAME = Regex("Group DM \\((\\d{1,2})\\)")
    private val CHANNEL_ID = Regex("[0-9a-fA-F-]{1,64}")
}

/** What the relay answered to opening a DM: its id, and whether it is new (41010 only). */
data class DmResponse(val channelId: String, val created: Boolean?)

/** The relay's answer to opening a DM: [channelId] null when it refused or named none. */
data class DmOpened(val result: PublishResult, val channelId: String?, val created: Boolean?)

/** The DMs the relay lists as hidden for the user, and when it signed that list. */
data class DmVisibility(val hidden: Set<String>, val at: Long)

/**
 * Which DMs are hidden for the user: the relay's snapshots ([DmVisibility]), and what this device
 * did since ([hiddenHere], [shownHere], unix seconds). The relay does not show a hidden DM again
 * when someone writes in it; as in the Buzz phone app, the client does ([written]).
 *
 * The relay signs its whole list anew whenever the user hides or opens a DM (side_effects.rs at
 * d676c7b), so a snapshot's time is the hide time only of the DMs it lists first; one listed
 * before keeps its earlier time ([listedSince]). That holds only for snapshots seen one after
 * another on one connection ([signIn]): the relay keeps just the newest, so across a gap a DM
 * listed in both may have been shown and hidden again meanwhile.
 */
data class DmHides(
    val snapshot: DmVisibility? = null,
    /** Since when each DM of [snapshot] is listed, as far as this device saw the snapshots come. */
    val listedSince: Map<String, Long> = emptyMap(),
    val hiddenHere: Map<String, Long> = emptyMap(),
    val shownHere: Map<String, Long> = emptyMap(),
    /** The session's sign-in ([CommunitySession.signIns]) [snapshot] came on; null for one from the cache. */
    val signIn: Int? = null,
) {
    /** Since when [id] is hidden; null while it shows. */
    fun hiddenSince(id: String): Long? {
        val listed = listedSince[id]
        val here = hiddenHere[id]
        // Hidden on this device: its own time, not the snapshot's, which the relay may date a second or two on.
        val since = if (here != null && (listed == null || listed - here <= LOCAL_HIDE_SLACK_SECONDS)) here else listed ?: return null
        return since.takeIf { (shownHere[id] ?: Long.MIN_VALUE) < it }
    }

    fun hide(id: String, at: Long): DmHides = copy(hiddenHere = hiddenHere + (id to at), shownHere = shownHere - id)

    fun show(id: String, at: Long): DmHides = copy(shownHere = shownHere + (id to at), hiddenHere = hiddenHere - id)

    /**
     * A newer snapshot replaces the one known; an older one (from the cache, say) changes nothing.
     * [signIn]: the session's sign-in it came on, null from the cache. A DM it lists first is hidden
     * from its time on, also if it showed here. One it lists again keeps its earlier time if the two
     * came one after another on the same sign-in, or if it shows here, so a DM that came back stays
     * back when another is hidden; after a gap it is hidden from the new time. One hidden here that a
     * clearly later snapshot no longer lists was opened again elsewhere.
     */
    fun withSnapshot(next: DmVisibility?, signIn: Int? = null): DmHides {
        if (next == null) return this
        if (snapshot != null && next.at <= snapshot.at) {
            // The same list again on a new connection: nothing changed in the gap, the next one follows on.
            return if (signIn != null && next.at == snapshot.at && next.hidden == snapshot.hidden) copy(signIn = signIn) else this
        }
        val inSequence = signIn != null && signIn == this.signIn
        val first = next.hidden - listedSince.keys
        return copy(
            snapshot = next,
            listedSince = next.hidden.associateWith { id -> listedSince[id]?.takeIf { inSequence || id in shownHere } ?: next.at },
            hiddenHere = hiddenHere.filter { (id, at) -> id in next.hidden || next.at - at <= LOCAL_HIDE_SLACK_SECONDS },
            shownHere = shownHere - first,
            signIn = signIn,
        )
    }

    /** Whether the relay's newest snapshot lists [id] as hidden. */
    fun listed(id: String): Boolean = id in listedSince

    /**
     * The hidden DMs someone wrote in after they were hidden, each with the time of the newest
     * such message, from the unread messages by others per room ([unread]).
     */
    fun written(unread: Map<String, Collection<UnreadRules.Item>>): Map<String, Long> =
        unread.mapNotNull { (id, items) ->
            val since = hiddenSince(id) ?: return@mapNotNull null
            items.filter { it.createdAt > since }.maxOfOrNull { it.createdAt }?.let { id to it }
        }.toMap()

    private companion object {
        /** How far the relay may date a snapshot past a hide: it signs each at (previous + 1) or later. */
        const val LOCAL_HIDE_SLACK_SECONDS = 5L
    }
}
