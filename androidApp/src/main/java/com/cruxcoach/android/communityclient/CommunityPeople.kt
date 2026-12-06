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
 * for an agent (NIP-OA `auth` tag) its owner. Display only: actions use the key.
 */
data class RoomPeople(
    val profiles: Map<String, CommunityProfile> = emptyMap(),
    /** The names to show, for everyone with a profile name in the room's data. */
    val names: Map<String, String> = emptyMap(),
    /** Role per key from the relay's member list (kind:39002): owner, admin, member, guest, bot. */
    val roles: Map<String, String?> = emptyMap(),
    /** The short key at the end of [names] where one was added ("rcaj" in "Tom · rcaj"). */
    val suffixes: Map<String, String> = emptyMap(),
) {
    /** The name to show, or null without a profile name (rows then show "You" or a short key). */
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
 * The people of one room: everyone in the member list and everyone the loaded messages and
 * reactions show ([shown]), plus the user. Two of them with one name get a short key suffix;
 * owners of agents outside that set only lend their names ("Wes’s Honey", in [wording]).
 */
fun roomPeople(
    profiles: Map<String, CommunityProfile>,
    members: List<ChannelMember>,
    shown: Collection<String>,
    me: String,
    wording: AgentWording = AgentWording.BUZZ,
    npubOf: (String) -> String = Npub::of,
): RoomPeople {
    val candidates = (members.map { it.pubkey } + shown + me).filterTo(LinkedHashSet(), ::isKey)
    val bots = members.filter { it.role == "bot" }.mapTo(HashSet()) { it.pubkey }
    val facts = candidates.mapNotNull { key ->
        val profile = profiles[key] ?: return@mapNotNull null
        profile.label?.let { NamingIdentity(key, it, isAgent = profile.isAgent || key in bots, owner = profile.owner) }
    }
    val ownerFacts = facts.mapNotNull { it.owner }.filter { it !in candidates }.distinct()
        .mapNotNull { owner -> profiles[owner]?.label?.let { NamingIdentity(owner, it) } }
    val names = IdentityNames.resolve(ownerFacts + facts, viewer = me.takeIf(::isKey), candidates = candidates, npubOf = npubOf, wording = wording)
    return RoomPeople(
        profiles,
        names.mapValues { it.value.name },
        members.associate { it.pubkey to it.role },
        names.mapNotNull { (key, resolved) -> resolved.qualifier?.let { key to it } }.toMap(),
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
enum class MessageAction { REPLY, COPY, EDIT, DELETE, REPORT, HIDE, REMOVE }

/**
 * The actions for [message]: reply where a thread opens ([canReply]) and copy for every
 * message; edit and delete for the user's own; report and hide for others'; remove (kind:9005)
 * for room owners and admins on others'. A deleted message offers nothing.
 */
fun messageActions(message: CommunityMessage, me: String, myRole: String?, canReply: Boolean): List<MessageAction> {
    if (message.isDeleted) return emptyList()
    val own = message.author == me
    return buildList {
        if (canReply) add(MessageAction.REPLY)
        add(MessageAction.COPY)
        if (own) {
            add(MessageAction.EDIT)
            add(MessageAction.DELETE)
        } else {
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

    data class Hidden(val author: String, val firstId: String, val count: Int) : ThreadRow {
        override val key: String get() = "hidden-$firstId"
    }
}

/** [messages] (oldest first) with each run of one [hidden] person folded into a [ThreadRow.Hidden]; the user is never hidden. */
fun foldHidden(messages: List<CommunityMessage>, hidden: Set<String>, me: String): List<ThreadRow> {
    val rows = ArrayList<ThreadRow>(messages.size)
    for (message in messages) {
        val last = rows.lastOrNull()
        when {
            message.author == me || message.author !in hidden -> rows += ThreadRow.Shown(message)
            last is ThreadRow.Hidden && last.author == message.author -> rows[rows.lastIndex] = last.copy(count = last.count + 1)
            else -> rows += ThreadRow.Hidden(message.author, message.id, 1)
        }
    }
    return rows
}

private fun isKey(value: String) = value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' }
