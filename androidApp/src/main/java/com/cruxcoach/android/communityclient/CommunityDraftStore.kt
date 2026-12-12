package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.MentionCandidate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Which composer a draft belongs to: a room's or DM's own ([root] empty), or that of a thread or
 * forum topic in [room] ([root] is its first message).
 */
internal data class DraftKey(val room: String, val root: String = "")

/**
 * What the user wrote in a composer and has not sent: the text and the people picked by `@`
 * (key and name, as the composer keeps them). Never attachments. [updatedAt] is when it was
 * written last, in unix seconds.
 */
data class ComposerDraft(val text: String, val mentions: List<MentionCandidate> = emptyList(), val updatedAt: Long = 0)

/**
 * Where drafts are kept between runs: the encrypted cache file of the community key in use
 * ([SqlCommunityCache]), so they go wherever that file goes.
 */
internal interface DraftStore {
    /** Every draft in the file. */
    suspend fun drafts(): Map<DraftKey, ComposerDraft>

    /** Keeps [draft] as [key]'s. One longer than [DraftLimits.MAX_CHARS] is not kept, and removes what [key] had. */
    suspend fun putDraft(key: DraftKey, draft: ComposerDraft)

    suspend fun deleteDraft(key: DraftKey)

    /** The drafts of [room], with those of its threads and topics. */
    suspend fun clearRoomDrafts(room: String)
}

/**
 * How many drafts are kept, and for how long. The newest count first: a draft goes once it is
 * older than [MAX_AGE_SECONDS], or once the newer ones are [MAX_DRAFTS] or would pass
 * [MAX_TOTAL_CHARS] of text with it. A draft longer than [MAX_CHARS] is kept in memory only,
 * while the app runs; the file never holds one.
 */
internal object DraftLimits {
    const val MAX_DRAFTS = 100
    const val MAX_AGE_SECONDS = 30L * 24 * 60 * 60
    const val MAX_CHARS = 100_000
    const val MAX_TOTAL_CHARS = 1_000_000L

    /** A draft as the limits see it: when it was written last and how long its text is. */
    data class Size(val key: DraftKey, val updatedAt: Long, val chars: Long)

    /** The drafts of [drafts] that go at [now] (unix seconds), the too long ones among them. */
    fun toDrop(drafts: Collection<Size>, now: Long): List<DraftKey> {
        val drop = ArrayList<DraftKey>()
        var kept = 0
        var chars = 0L
        var full = false
        val newestFirst = drafts.sortedWith(compareByDescending<Size> { it.updatedAt }.thenBy { it.key.room }.thenBy { it.key.root })
        for (draft in newestFirst) {
            when {
                draft.chars > MAX_CHARS || draft.updatedAt < now - MAX_AGE_SECONDS -> drop += draft.key
                full || kept == MAX_DRAFTS || chars + draft.chars > MAX_TOTAL_CHARS -> {
                    full = true
                    drop += draft.key
                }
                else -> {
                    kept++
                    chars += draft.chars
                }
            }
        }
        return drop
    }
}

/** The people picked by `@` in the file: a JSON array of `[pubkey, name]`. */
internal object DraftMentions {
    fun encode(mentions: List<MentionCandidate>): String =
        JsonArray(mentions.map { JsonArray(listOf(JsonPrimitive(it.pubkey), JsonPrimitive(it.label))) }).toString()

    /** The mentions back; anything that is not a pair of strings is left out. */
    fun decode(json: String): List<MentionCandidate> {
        val all = runCatching { Json.parseToJsonElement(json) as? JsonArray }.getOrNull() ?: return emptyList()
        return all.mapNotNull { entry ->
            val pair = (entry as? JsonArray)?.takeIf { it.size == 2 } ?: return@mapNotNull null
            val pubkey = runCatching { pair[0].jsonPrimitive.contentOrNull }.getOrNull() ?: return@mapNotNull null
            val label = runCatching { pair[1].jsonPrimitive.contentOrNull }.getOrNull() ?: return@mapNotNull null
            MentionCandidate(pubkey, label)
        }
    }
}
