package com.cruxcoach.communityclient

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.random.Random

/**
 * Cross-device read state as NIP-RS defines it: one encrypted kind:30078 per installation, a
 * map from context to "read up to" time.
 *
 * It follows the Buzz frontier-only retention profile (docs/nips/NIP-RS.md upstream, f6ed6aeec):
 * - it writes only the room mark (`<room>`) and `thread:<root>`, the marks every Buzz app reads;
 * - it never creates `msg:<id>` or the legacy catch-up marks (`activity:<room>`,
 *   `thread-activity:<root>`), but reads them with their old meaning, because older Buzz phone
 *   apps still write them;
 * - every mark counts at least up to the 30-day retention floor;
 * - it publishes its own reads only, never what it learned from the user's other devices.
 * It neither reads nor writes the manual-unread override layer (`ov_*`).
 */
data class ReadStateBlob(val clientId: String, val contexts: Map<String, Long>) {

    /** The plaintext to encrypt, NIP-RS schema version 1. */
    fun toJson(): String = buildJsonObject {
        put("v", 1)
        put("client_id", clientId)
        putJsonObject("contexts") { contexts.forEach { (key, at) -> put(escapeKey(key), at) } }
    }.toString()

    companion object {
        const val D_PREFIX = "read-state:"
        const val T_TAG = "read-state"
        /** The semantic retention floor of the Buzz profile: older messages count as read. */
        const val RETENTION_SECONDS = 30L * 24 * 60 * 60

        /** Plaintext bytes for the entries of one blob: the profile allows 40 KiB including the envelope. */
        const val MAX_ENTRY_BYTES = 40 * 1024 - 256
        private const val MAX_CONTEXTS = 10_000
        private const val MAX_CONTEXT_BYTES = 256
        private const val MAX_TIMESTAMP = 4_294_967_295L

        /**
         * The blob in a decrypted plaintext, or null if NIP-RS says to discard or ignore it.
         * Bad single entries are dropped; `ov_*` override entries are left out (this client
         * does not use that layer) and one leading `esc:` is stripped from frontier keys.
         */
        fun parse(plaintext: String): ReadStateBlob? {
            val obj = runCatching { CommunityJson.parseToJsonElement(plaintext).jsonObject }.getOrNull() ?: return null
            val version = (obj["v"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull ?: return null
            if (version != 1) return null
            val clientId = (obj["client_id"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
            if (clientId.isEmpty() || clientId.codePointCount() > 64) return null
            val contexts = obj["contexts"] as? JsonObject ?: return null
            if (contexts.size > MAX_CONTEXTS) return null
            val out = LinkedHashMap<String, Long>()
            for ((key, value) in contexts) {
                if (key.encodeToByteArray().size > MAX_CONTEXT_BYTES) continue
                if (key.startsWith("ov_")) continue
                val at = (value as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull ?: continue
                if (at !in 0..MAX_TIMESTAMP) continue
                out[unescapeKey(key)] = at
            }
            return ReadStateBlob(clientId, out)
        }

        /** Everything at or before this time is read, whatever the marks say. */
        fun floor(now: Long): Long = maxOf(0L, now - RETENTION_SECONDS)

        /** Legacy catch-up mark of older Buzz phone apps for a room's ordinary top-level messages. Read only. */
        fun legacyActivityKey(channelId: String): String = "activity:$channelId"

        /** Legacy catch-up mark of older Buzz phone apps for a thread's replies. Read only. */
        fun legacyThreadActivityKey(rootId: String): String = "thread-activity:$rootId"

        /** NIP-RS thread context. */
        fun threadKey(rootId: String): String = "thread:$rootId"

        /** NIP-RS per-message context. */
        fun msgKey(eventId: String): String = "msg:$eventId"

        /**
         * The contexts this client reads: room marks, NIP-RS thread and message marks (only
         * with a 64-hex id, as NIP-RS says), and the two legacy catch-up marks.
         */
        fun isUsedContext(key: String): Boolean =
            !key.contains(':') || key.startsWith("activity:") || key.startsWith("thread-activity:") ||
                (key.startsWith("thread:") && key.removePrefix("thread:").isHex(64)) ||
                (key.startsWith("msg:") && key.removePrefix("msg:").isHex(64))

        /**
         * What this device keeps: marks above the retention floor (below it, the floor reads the
         * same messages). Legacy message marks from other devices: the newest [maxMessageMarks].
         */
        fun prune(contexts: Map<String, Long>, now: Long, maxMessageMarks: Int = 1_000): Map<String, Long> {
            val floor = floor(now)
            val (messages, kept) = contexts.entries.filter { it.value > floor }.partition { it.key.startsWith("msg:") }
            val newestMessages = messages.sortedByDescending { it.value }.take(maxMessageMarks)
            return (kept + newestMessages).associate { it.key to it.value }
        }

        /**
         * The marks to publish from this installation's own reads, within [maxEntryBytes] of
         * plaintext: never message marks; room marks first, then the most recent of the rest.
         * What does not fit stays on this device (the profile wants extra coordinates for it,
         * which this client does not use yet).
         */
        fun forPublishing(own: Map<String, Long>, maxEntryBytes: Int = MAX_ENTRY_BYTES): Map<String, Long> {
            val ordered = own.entries.filter { !it.key.startsWith("msg:") }
                .sortedWith(compareBy<Map.Entry<String, Long>> { if (it.key.contains(':')) 1 else 0 }.thenByDescending { it.value }.thenBy { it.key })
            val out = LinkedHashMap<String, Long>()
            var bytes = 0
            for ((key, at) in ordered) {
                // "key":123, as compact JSON writes it.
                bytes += JsonPrimitive(escapeKey(key)).toString().encodeToByteArray().size + at.toString().length + 2
                if (bytes > maxEntryBytes) break
                out[key] = at
            }
            return out
        }

        /** NIP-RS escapes raw ids that start with the reserved `ov_` or `esc:`. */
        fun escapeKey(raw: String): String = if (raw.startsWith("ov_") || raw.startsWith("esc:")) "esc:$raw" else raw

        fun unescapeKey(wire: String): String = if (wire.startsWith("esc:")) wire.removePrefix("esc:") else wire

        /** A new primary coordinate id: exactly 32 lowercase hex characters. */
        fun newSlotId(random: Random = Random.Default): String =
            random.nextBytes(16).joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

        fun isSlotId(value: String): Boolean = value.length == 32 && value.all { it in '0'..'9' || it in 'a'..'f' }

        /** The slot id of a read-state event, or null if NIP-RS says to ignore the event. */
        fun slotOf(event: CommunityEvent): String? {
            if (event.kind != CommunityKinds.APP_DATA) return null
            val d = event.tags.filter { it.size >= 2 && it[0] == "d" }.singleOrNull()?.get(1) ?: return null
            if (event.tags.count { it.size >= 2 && it[0] == "t" && it[1] == T_TAG } != 1) return null
            if (!d.startsWith(D_PREFIX)) return null
            return d.removePrefix(D_PREFIX).takeIf { isSlotId(it) }
        }
    }
}

/** The grow-only merge: for each context the newest "read up to" time wins. */
fun mergeReadState(a: Map<String, Long>, b: Map<String, Long>): Map<String, Long> {
    if (b.isEmpty()) return a
    val out = HashMap(a)
    b.forEach { (key, at) -> if ((out[key] ?: -1) < at) out[key] = at }
    return out
}

/** The read-state event for one slot (kind:30078, NIP-78 app data). */
fun CommunityEventTemplates.readState(slotId: String, ciphertext: String, createdAt: Long): UnsignedEvent {
    require(ReadStateBlob.isSlotId(slotId)) { "not a slot id: $slotId" }
    return UnsignedEvent(
        createdAt = createdAt,
        kind = CommunityKinds.APP_DATA,
        tags = listOf(listOf("d", ReadStateBlob.D_PREFIX + slotId), listOf("t", ReadStateBlob.T_TAG)),
        content = ciphertext,
    )
}

/**
 * Every read-state blob of [me], of any age: an old blob can carry a newer frontier (Buzz
 * frontier-only profile, Retrieval). Narrowed with `#t` as NIP-RS asks of clients without the
 * override layer; the tag is checked again on what arrives.
 */
fun CommunityFilters.readStates(me: String): RelayFilter = RelayFilter(
    kinds = listOf(CommunityKinds.APP_DATA),
    authors = listOf(me),
    tags = mapOf('t' to listOf(ReadStateBlob.T_TAG)),
)

/** This installation's own blob, for read-before-write. */
fun CommunityFilters.ownReadState(me: String, slotId: String): RelayFilter = RelayFilter(
    kinds = listOf(CommunityKinds.APP_DATA),
    authors = listOf(me),
    tags = mapOf('d' to listOf(ReadStateBlob.D_PREFIX + slotId)),
)

private fun String.codePointCount(): Int {
    var count = 0
    var i = 0
    while (i < length) {
        i += if (this[i].isHighSurrogate() && i + 1 < length && this[i + 1].isLowSurrogate()) 2 else 1
        count++
    }
    return count
}

/**
 * A room's unread messages as the room list shows them: the count, and `@` when one names the
 * user. [oldestAt]: the oldest one's `created_at`; while that is ahead of the device's clock,
 * "Mark all read" has nothing it may read there yet.
 */
data class RoomUnread(val count: Long, val mentioned: Boolean, val oldestAt: Long = 0)

/**
 * Which messages make a room unread, and which read marks cover them, as the Buzz phone app
 * decides it at the pinned version (mobile/lib/features/channels/unread_badge/).
 */
object UnreadRules {
    /** The kinds that count: stream messages, forum topics and comments. */
    val KINDS = listOf(CommunityKinds.STREAM_MESSAGE, CommunityKinds.STREAM_MESSAGE_V2, CommunityKinds.FORUM_POST, CommunityKinds.FORUM_COMMENT)

    /**
     * One unread message, with what is needed to check it against later read marks. [inThread]:
     * a reply that shows only inside its thread, not in the room's timeline. [mentionsMe]: it
     * names the user with a `p` tag (the room list marks the room with `@`). [author]: who wrote
     * it, so people the user hid on this device can be left out ([visible]).
     */
    data class Item(
        val id: String,
        val createdAt: Long,
        val rootId: String?,
        val channelCatchUp: Boolean,
        val inThread: Boolean,
        val mentionsMe: Boolean = false,
        val author: String = "",
    )

    /**
     * The unread item for [event], or null if it does not count: it must be by someone other
     * than [me] and be a broadcast, name [me], be top-level (a message or a topic), or answer
     * in a thread [me] started or answered ([myThreads]).
     */
    fun item(event: CommunityEvent, me: String, myThreads: Set<String>): Item? {
        if (event.kind !in KINDS || event.pubkey == me) return null
        val thread = ThreadRef.of(event)
        val broadcast = event.tags.any { it.size >= 2 && it[0] == "broadcast" && it[1] == "1" }
        val namesMe = event.tags.any { it.size >= 2 && it[0] == "p" && it[1] == me }
        val highPriority = broadcast || namesMe
        if (!highPriority && thread != null && thread.rootId !in myThreads) return null
        // The catch-up mark reads ordinary top-level messages only, never mentions or broadcasts.
        // A broadcast reply shows in the room, so like the phone app it is not read with its thread.
        return Item(
            id = event.id,
            createdAt = event.createdAt,
            rootId = thread?.rootId?.takeIf { !broadcast },
            channelCatchUp = thread == null && !highPriority,
            inThread = thread != null && !broadcast,
            mentionsMe = namesMe,
            author = event.pubkey,
        )
    }

    /**
     * [items] without the messages of [hidden] people ("Hide person" on this device): those
     * neither count nor light the dot, mentions included. They stay in the counted set, so
     * showing the person again brings their unread messages back.
     */
    fun visible(items: Collection<Item>, hidden: Set<String>): Collection<Item> =
        if (hidden.isEmpty()) items else items.filter { it.author !in hidden }

    /**
     * [items] without the replies in threads the user keeps [quiet] on this device: they neither
     * count nor light the dot. One that names the user stays, so the room keeps its `@`, and so
     * does one that also shows in the room (a broadcast carries no thread here). They stay in the
     * counted set, so a thread followed again brings its unread replies back.
     */
    fun withoutQuiet(items: Collection<Item>, quiet: Set<String>): Collection<Item> =
        if (quiet.isEmpty()) items else items.filter { it.rootId == null || it.rootId !in quiet || it.mentionsMe }

    /** What the room list shows for a room's unread [items]: how many, whether one names the user, the oldest. */
    fun summary(items: Collection<Item>): RoomUnread =
        RoomUnread(items.size.toLong(), items.any { it.mentionsMe }, items.minOfOrNull { it.createdAt } ?: 0)

    /**
     * Where "Mark all read" puts each room's mark, from the rooms' unread items: at the newest
     * unread message not dated after [now]. A message time, as NIP-RS marks are, never the device
     * clock: a clock that runs ahead would mark messages read on every device before they came.
     * A message dated after [now] stays unread (no mark goes past now), and a room with only such
     * messages is left out.
     */
    fun markAllTargets(unread: Map<String, Collection<Item>>, now: Long): Map<String, Long> =
        unread.mapNotNull { (room, items) ->
            items.filter { it.createdAt <= now }.maxOfOrNull { it.createdAt }?.let { room to it }
        }.toMap()

    /** The threads [me] started or answered, as far as [events] show. */
    fun threadsOf(events: Collection<CommunityEvent>, me: String): Set<String> =
        events.filter { it.pubkey == me && it.kind in KINDS }.mapTo(HashSet()) { ThreadRef.of(it)?.rootId ?: it.id }

    /**
     * How far [item] in [channelId] is read: the newest of the room mark, its own, its thread's,
     * the legacy catch-up marks, and the retention [floor].
     */
    fun readAt(item: Item, channelId: String, marks: Map<String, Long>, floor: Long = 0): Long = listOfNotNull(
        floor,
        marks[channelId],
        marks[ReadStateBlob.msgKey(item.id)],
        item.rootId?.let { marks[ReadStateBlob.threadKey(it)] },
        item.rootId?.let { marks[ReadStateBlob.legacyThreadActivityKey(it)] },
        if (item.channelCatchUp) marks[ReadStateBlob.legacyActivityKey(channelId)] else null,
    ).max()

    fun isUnread(item: Item, channelId: String, marks: Map<String, Long>, floor: Long = 0): Boolean =
        item.createdAt > readAt(item, channelId, marks, floor)
}
