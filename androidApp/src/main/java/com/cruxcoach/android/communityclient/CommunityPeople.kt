package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.AgentWording
import com.cruxcoach.communityclient.ChannelMember
import com.cruxcoach.communityclient.CommunityClient
import com.cruxcoach.communityclient.CommunityMessage
import com.cruxcoach.communityclient.CommunityProfile
import com.cruxcoach.communityclient.IdentityNames
import com.cruxcoach.communityclient.NamingIdentity
import com.cruxcoach.communityclient.Npub
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** A chip next to a name: the person's role in the room, or that an agent or a bot writes. */
enum class PersonChip { OWNER, ADMIN, AGENT, BOT }

/**
 * Who is who in one room: the name each person shows, with a short key where two share one
 * (Buzz's identity-naming rule, [IdentityNames]), their role from the relay's member list, and
 * for an agent (a verified NIP-OA `auth` tag) its owner. Display only: actions use the key.
 */
data class RoomPeople(
    val profiles: Map<String, CommunityProfile> = emptyMap(),
    /**
     * The names to show: for everyone with a profile name in the room's data, for owners of
     * agents outside it, and for a key without a name whose short key or "You" had to change.
     */
    val names: Map<String, String> = emptyMap(),
    /** Role per key from the relay's member list (kind:39002): owner, admin, member, guest, bot. */
    val roles: Map<String, String?> = emptyMap(),
    /** The short key at the end of [names] where one was added ("rcaj" in "Tom · rcaj"). */
    val suffixes: Map<String, String> = emptyMap(),
) {
    /** The name to show, or null for a key without a name (rows then show "You" or its short key). */
    fun name(pubkey: String): String? = names[pubkey] ?: profiles[pubkey]?.label

    /** The short key [name] ends with, if two share the name; it stays visible when the name shortens. */
    fun suffix(pubkey: String): String? = suffixes[pubkey]

    /** The plain profile name, for initials. */
    fun plain(pubkey: String): String? = profiles[pubkey]?.label

    /** Role first (owner or admin), then agent or bot: at most two chips. */
    fun chips(pubkey: String): List<PersonChip> = listOfNotNull(
        when (roles[pubkey]) {
            "owner" -> PersonChip.OWNER
            "admin" -> PersonChip.ADMIN
            else -> null
        },
        when {
            profiles[pubkey]?.isAgent == true -> PersonChip.AGENT
            roles[pubkey] == "bot" -> PersonChip.BOT
            else -> null
        },
    )

    /** An agent's owner as the room names them, if its profile names one and theirs is loaded. */
    fun ownerName(pubkey: String): String? = profiles[pubkey]?.owner?.let { name(it) }
}

/**
 * How names read in the app's language, kept as its format strings, so wordings with the same
 * words are equal (a screen coming back changes no state): an agent next to its owner's name
 * ([ofOwner]: owner, then agent, "Wes’s Honey") or marked as one ([marked]), the user without a
 * name ([you]), and the rest of a group DM's people after three names ([moreOf], "+2 more").
 */
data class PeopleWording(
    val ofOwner: String = "%1\$s’s %2\$s",
    val marked: String = "%1\$s (agent)",
    val you: String = "You",
    val moreOf: String = "+%1\$d more",
) {
    /** Agents meeting others' names, from [ofOwner] and [marked]. */
    val agents: AgentWording = AgentWording({ owner, name -> String.format(ofOwner, owner, name) }, { name -> String.format(marked, name) })

    /** "+2 more", from [moreOf]. */
    val more: (Int) -> String = { n -> String.format(moreOf, n) }
}

/**
 * The people of one room: everyone in the member list and everyone the loaded messages and
 * reactions show ([shown]), plus the user. Two of them with one name get a short key suffix.
 * As in Buzz (identity_names.dart `factFor`), a key without a name takes part with what its row
 * shows, its short npub or "You", so nobody can pass as them by taking that text as a name.
 * Owners of agents outside that set lend their names ("Wes’s Honey", in [wording]) and are
 * named against the room plus themselves (Buzz `labelFor`), for the agent line.
 */
fun roomPeople(
    profiles: Map<String, CommunityProfile>,
    members: List<ChannelMember>,
    shown: Collection<String>,
    me: String,
    wording: PeopleWording = PeopleWording(),
    npubOf: (String) -> String = Npub::of,
): RoomPeople {
    val candidates = (members.map { it.pubkey } + shown + me).filterTo(LinkedHashSet(), ::isKey)
    val bots = members.filter { it.role == "bot" }.mapTo(HashSet()) { it.pubkey }
    fun fallback(key: String) = if (key == me) wording.you else shortNpub(npubOf(key))
    val facts = candidates.map { key ->
        val profile = profiles[key]
        NamingIdentity(key, profile?.label ?: fallback(key), isAgent = profile?.isAgent == true || key in bots, owner = profile?.owner)
    }
    val ownerFacts = facts.mapNotNull { it.owner }.filter { it !in candidates }.distinct()
        .mapNotNull { owner -> profiles[owner]?.label?.let { NamingIdentity(owner, it) } }
    val all = ownerFacts + facts
    val viewer = me.takeIf(::isKey)
    val names = IdentityNames.resolve(all, viewer = viewer, candidates = candidates, npubOf = npubOf, wording = wording.agents)
    val owners = ownerFacts.mapNotNull { owner ->
        IdentityNames.resolve(all, viewer = viewer, candidates = candidates + owner.pubkey, npubOf = npubOf, wording = wording.agents)[owner.pubkey]?.let { owner.pubkey to it }
    }
    // A key without a name keeps showing its own text unless that had to change.
    val named = (names + owners).filter { (key, resolved) -> profiles[key]?.label != null || resolved.name != fallback(key) }
    return RoomPeople(
        profiles,
        named.mapValues { it.value.name },
        members.associate { it.pubkey to it.role },
        named.mapNotNull { (key, resolved) -> resolved.qualifier?.let { key to it } }.toMap(),
    )
}

/** Loads agents' owners' profiles as agents appear, so "Wes’s Honey" can name Wes (the client asks once per key). */
internal fun CommunityClient.loadAgentOwners(scope: CoroutineScope) {
    scope.launch { profiles.collect { all -> requestProfiles(all.values.mapNotNull { it.owner }) } }
}

/** The keys a timeline shows: authors, the people notices name, and who reacted. */
fun shownPeople(messages: List<CommunityMessage>): Set<String> = buildSet {
    for (message in messages) {
        message.notice?.let { addAll(it.pubkeys) } ?: add(message.author)
        message.reactions.values.forEach(::addAll)
    }
}

/** Who reacted to [message] with [emoji], from the reactions the timeline holds: the user first, then by name. */
fun whoReacted(message: CommunityMessage, emoji: String, people: RoomPeople, me: String): List<String> =
    message.reactions[emoji].orEmpty().sortedWith(compareBy<String> { it != me }.thenBy { (people.name(it) ?: "\uFFFF$it").lowercase() })

/** What the action sheet offers below the quick reactions, in this order. */
enum class MessageAction { REPLY, COPY, SAVE, EDIT, DELETE, MESSAGE, REPORT, HIDE, REMOVE }

/**
 * The actions for [message]: reply where a thread opens ([canReply]) and copy for every
 * message, save where it has exactly one attachment ([canSave]); edit and delete for the user's own; a DM with the author
 * where one can open ([canMessage]), report and hide for others'; remove (kind:9005)
 * for room owners and admins on others'. A deleted message offers nothing.
 */
fun messageActions(message: CommunityMessage, me: String, myRole: String?, canReply: Boolean, canSave: Boolean = false, canMessage: Boolean = false): List<MessageAction> {
    if (message.isDeleted) return emptyList()
    val own = message.author == me
    return buildList {
        if (canReply) add(MessageAction.REPLY)
        add(MessageAction.COPY)
        if (canSave) add(MessageAction.SAVE)
        if (own) {
            add(MessageAction.EDIT)
            add(MessageAction.DELETE)
        } else {
            if (canMessage) add(MessageAction.MESSAGE)
            add(MessageAction.REPORT)
            add(MessageAction.HIDE)
            if (canModerate(myRole)) add(MessageAction.REMOVE)
        }
    }
}

/** A thread's message, or a run of messages by a hidden person folded into one line. */
sealed interface ThreadRow {
    val key: String

    data class Shown(val message: CommunityMessage) : ThreadRow {
        override val key: String get() = message.id
    }

    /** Keyed by the run's newest message, so older replies coming in above keep its key. */
    data class Hidden(val author: String, val lastId: String, val count: Int) : ThreadRow {
        override val key: String get() = "hidden-$lastId"
    }
}

/** [messages] (oldest first) with each run of one [hidden] person folded into a [ThreadRow.Hidden]; the user is never hidden. */
fun foldHidden(messages: List<CommunityMessage>, hidden: Set<String>, me: String): List<ThreadRow> {
    val rows = ArrayList<ThreadRow>(messages.size)
    for (message in messages) {
        val last = rows.lastOrNull()
        when {
            message.author == me || message.author !in hidden -> rows += ThreadRow.Shown(message)
            last is ThreadRow.Hidden && last.author == message.author -> rows[rows.lastIndex] = last.copy(lastId = message.id, count = last.count + 1)
            else -> rows += ThreadRow.Hidden(message.author, message.id, 1)
        }
    }
    return rows
}

private fun isKey(value: String) = value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' }
