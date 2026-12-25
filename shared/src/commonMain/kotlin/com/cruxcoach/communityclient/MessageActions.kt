package com.cruxcoach.communityclient

/** Why a message or a person is reported: the NIP-56 types the relay accepts at the pinned version. */
enum class ReportType(val wire: String) {
    SPAM("spam"),
    PROFANITY("profanity"),
    IMPERSONATION("impersonation"),
    NUDITY("nudity"),
    ILLEGAL("illegal"),
    MALWARE("malware"),
    OTHER("other"),
}

/** What a report is about. */
sealed interface ReportTarget {
    data class Message(val eventId: String, val author: String) : ReportTarget
    data class Person(val pubkey: String) : ReportTarget
}

/** The longest emoji (or shortcode) the relay takes as a reaction. */
const val MAX_REACTION_LENGTH = 64

/** The longest reason the client sends with a report. */
const val MAX_REPORT_REASON_LENGTH = 500

/**
 * Templates for acting on messages, in the tag shapes the Buzz apps write at the pinned
 * version (mobile/lib/features/channels/channel_management_actions.dart).
 */

/**
 * A reaction (kind:7). Only the target is tagged; the relay derives the room from it. No NIP-25
 * `p` tag of the author: the Buzz phone app, desktop and buzz-sdk (`build_reaction`) send none at
 * d676c7b, and the client writes what they write. Who reacted is read from the reaction events,
 * with or without a `p` tag.
 */
fun CommunityEventTemplates.reaction(targetId: String, emoji: String, createdAt: Long): UnsignedEvent {
    requireEventId(targetId)
    val content = emoji.trim()
    require(content.isNotEmpty() && content.length <= MAX_REACTION_LENGTH) { "not a reaction: $emoji" }
    return UnsignedEvent(createdAt, CommunityKinds.REACTION, listOf(listOf("e", targetId)), content)
}

/** Takes back one of your reactions (NIP-09 kind:5 on the reaction event). */
fun CommunityEventTemplates.removeReaction(reactionId: String, createdAt: Long): UnsignedEvent {
    requireEventId(reactionId)
    return UnsignedEvent(createdAt, CommunityKinds.DELETION, listOf(listOf("e", reactionId)), "")
}

/** Tags an edit takes over from the version it replaces: attachments, reference-only mentions, custom emoji. */
internal val EDIT_CARRIED_TAGS = setOf("imeta", "mention", "emoji")

/**
 * Marks an edit's `mention` tags as the full set of names in its text (Buzz desktop). With it,
 * desktop binds names only to two-field `mention` tags, not to `p` tags; without it, desktop
 * keeps the original's `mention` tags next to the edit's, and a name taken out comes back.
 */
internal const val MENTION_SNAPSHOT_TAG = "buzz:mention-snapshot"

/** Third field of a `mention` tag from Buzz desktop's agent address tray: send-time metadata, not a name in the text. */
internal const val AGENT_ADDRESS_MENTION = "agent-address"

/**
 * The tags an edit repeats, after [edit] replaced the version before ([previous]), as Buzz desktop
 * reads them (applyEditTagOverlay at d676c7b): attachments come from the edit only; custom emoji
 * from the edit if it has any; names (two-field `mention` tags) from the edit alone if it carries
 * [MENTION_SNAPSHOT_TAG], else from both; agent-address mentions stay from the original.
 */
internal fun overlayCarriedTags(previous: List<List<String>>, edit: List<List<String>>): List<List<String>> {
    val fromEdit = edit.filter { it.firstOrNull() in EDIT_CARRIED_TAGS && !it.isAgentAddressMention() }
    val snapshot = edit.any { it.firstOrNull() == MENTION_SNAPSHOT_TAG }
    val editHasEmoji = fromEdit.any { it[0] == "emoji" }
    val kept = previous.filter { tag ->
        when (tag.firstOrNull()) {
            "imeta" -> false
            "emoji" -> !editHasEmoji
            "mention" -> !snapshot || tag.isAgentAddressMention()
            else -> true
        }
    }
    return (kept + fromEdit).distinct()
}

private fun List<String>.isAgentAddressMention(): Boolean = getOrNull(0) == "mention" && getOrNull(2) == AGENT_ADDRESS_MENTION

/**
 * New text for your own message (kind:40003). The Buzz apps read the newest edit's tags as the
 * message's (the phone app all of them, the desktop app its `imeta`), and a relay with
 * `BUZZ_MEDIA_READ_MODE=enforce` takes a message's attachments from its newest edit only. So the
 * edit repeats the message's [mentions] as `p` tags, its [broadcast] mark, and the [carried]
 * `imeta` and `emoji` tags of the version it replaces. Like Buzz desktop's edits it names every
 * person as a two-field `mention` tag (the [mentions] and the carried names) and marks that as
 * the full set with [MENTION_SNAPSHOT_TAG]; agent-address mentions stay on the original.
 */
fun CommunityEventTemplates.edit(
    channelId: String,
    messageId: String,
    content: String,
    createdAt: Long,
    mentions: List<String> = emptyList(),
    broadcast: Boolean = false,
    carried: List<List<String>> = emptyList(),
): UnsignedEvent {
    requireEventId(messageId)
    require(content.isNotBlank()) { "an edit needs text" }
    val repeated = carried.filter { it.firstOrNull() in EDIT_CARRIED_TAGS }
    val names = (mentions + repeated.filter { it[0] == "mention" && it.size == 2 }.map { it[1] })
        .map { it.lowercase() }
        .distinct()
    val tags = listOf(listOf("h", channelId), listOf("e", messageId)) +
        mentions.distinct().map { listOf("p", it) } +
        listOfNotNull(listOf("broadcast", "1").takeIf { broadcast }) +
        repeated.filter { it[0] != "mention" } +
        names.map { listOf("mention", it) } +
        listOf(listOf(MENTION_SNAPSHOT_TAG))
    return UnsignedEvent(createdAt, CommunityKinds.STREAM_MESSAGE_EDIT, tags, content)
}

/** Deletes your own message (NIP-09 kind:5 with the room). */
fun CommunityEventTemplates.deleteOwn(channelId: String, messageId: String, createdAt: Long): UnsignedEvent {
    requireEventId(messageId)
    return UnsignedEvent(createdAt, CommunityKinds.DELETION, listOf(listOf("h", channelId), listOf("e", messageId)), "")
}

/** An admin removes someone's message (NIP-29 kind:9005). The relay checks the role. */
fun CommunityEventTemplates.removeMessage(channelId: String, messageId: String, createdAt: Long): UnsignedEvent {
    requireEventId(messageId)
    return UnsignedEvent(createdAt, CommunityKinds.GROUP_DELETE_EVENT, listOf(listOf("h", channelId), listOf("e", messageId)), "")
}

/**
 * A NIP-56 report (kind:1984). The relay wants exactly one `p` tag, the type on the
 * target tag, and keeps reports for the moderators instead of showing them to anyone.
 */
fun CommunityEventTemplates.report(target: ReportTarget, type: ReportType, reason: String, createdAt: Long): UnsignedEvent {
    val tags = when (target) {
        is ReportTarget.Message -> {
            requireEventId(target.eventId)
            require(target.author.isHex(64)) { "not a pubkey: ${target.author}" }
            listOf(listOf("e", target.eventId, type.wire), listOf("p", target.author))
        }
        is ReportTarget.Person -> {
            require(target.pubkey.isHex(64)) { "not a pubkey: ${target.pubkey}" }
            listOf(listOf("p", target.pubkey, type.wire))
        }
    }
    return UnsignedEvent(createdAt, CommunityKinds.REPORT, tags, reason.trim().take(MAX_REPORT_REASON_LENGTH))
}

private fun requireEventId(id: String) = require(id.isHex(64)) { "not an event id: $id" }
