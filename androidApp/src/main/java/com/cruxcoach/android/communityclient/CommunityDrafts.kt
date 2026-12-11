package com.cruxcoach.android.communityclient

import android.util.Log
import com.cruxcoach.communityclient.MentionCandidate
import com.cruxcoach.communityclient.UnixClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The composer drafts of one community client (one key and community): what the user wrote in a
 * room, DM, thread or forum topic and has not sent. They are read from [store] once ([load]) and
 * then live in memory. A change is there at once and reaches the file [WRITE_DELAY_MS] later, the
 * changes of that time in one write, on [io] (the cache file's own queue). A draft that is cleared
 * (sent, emptied, its room left or gone) is deleted from the file at once and its waiting write is
 * dropped, so a late write never brings it back. [flush] writes what waits at once, when the app
 * goes to the background; [close] does too, before the client closes its file.
 *
 * Changes made before the drafts loaded win over what the file had. The limits of [DraftLimits]
 * hold here as in the file. Logs never hold a draft's text.
 */
internal class CommunityDrafts(
    private val store: DraftStore,
    private val scope: CoroutineScope,
    private val clock: UnixClock,
    private val io: CoroutineDispatcher = CommunityCacheFiles.io,
    private val log: (String) -> Unit = { Log.w(TAG, it) },
) {
    private val lock = Any()
    private val memory = HashMap<DraftKey, ComposerDraft>()

    /** Changed in memory and not written yet; the write takes what memory holds then (or deletes). */
    private val dirty = LinkedHashSet<DraftKey>()

    /** The write waiting [WRITE_DELAY_MS] for [dirty]. */
    private var writer: Job? = null

    /** Before the load: drafts changed or cleared, and rooms left, here; the file's older rows do not replace them. */
    private val touched = HashSet<DraftKey>()
    private val leftRooms = HashSet<String>()
    private var closed = false

    private val _loaded = MutableStateFlow(false)

    /** The drafts were read from the file (or it could not be read): [get] knows them now. */
    val loaded: StateFlow<Boolean> = _loaded.asStateFlow()

    private val _rooms = MutableStateFlow<Set<String>>(emptySet())

    /**
     * The rooms and DMs whose own composer (not a thread's or topic's) has a draft, for the room
     * list; it changes when one gains or loses its draft, not with every keystroke.
     */
    val rooms: StateFlow<Set<String>> = _rooms.asStateFlow()

    /** Reads the file's drafts, once, on [io]. */
    fun load() {
        scope.launch(io) {
            val stored = try {
                store.drafts()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("event=drafts_load_failed error=${e.javaClass.simpleName}")
                emptyMap()
            }
            synchronized(lock) {
                for ((key, draft) in stored) {
                    if (key !in touched && key.room !in leftRooms) memory[key] = draft
                }
                touched.clear()
                leftRooms.clear()
                publish()
                _loaded.value = true
            }
        }
    }

    /** The draft of [key] now; none before [loaded]. */
    fun get(key: DraftKey): ComposerDraft? = synchronized(lock) { memory[key] }

    /** The composer of [key] holds [text] and [mentions] now. A blank text clears the draft. */
    fun put(key: DraftKey, text: String, mentions: List<MentionCandidate>) {
        if (text.isBlank()) return clear(key)
        synchronized(lock) {
            if (!_loaded.value) touched += key
            val now = clock.nowSeconds()
            memory[key] = ComposerDraft(text, mentions.map { MentionCandidate(it.pubkey, it.label) }, now)
            // Past the limits, the oldest go, here and from the file; one too long for the file stays here only.
            val sizes = memory.mapNotNull { (k, d) -> DraftLimits.Size(k, d.updatedAt, d.text.length.toLong()).takeIf { d.text.length <= DraftLimits.MAX_CHARS } }
            for (gone in DraftLimits.toDrop(sizes, now)) {
                memory.remove(gone)
                dirty += gone
            }
            dirty += key
            publish()
            if (!closed && writer == null) {
                writer = scope.launch(io) {
                    delay(WRITE_DELAY_MS)
                    val me = coroutineContext[Job]
                    synchronized(lock) { if (writer === me) writer = null }
                    writeDirty()
                }
            }
        }
    }

    /** The draft of [key] goes (sent, or the field emptied): from the file at once, with its waiting write. */
    fun clear(key: DraftKey) {
        synchronized(lock) {
            if (!_loaded.value) touched += key
            memory.remove(key)
            dirty.remove(key)
            publish()
            dropWriterIfIdle()
            if (!closed) scope.launch(io) { write { store.deleteDraft(key) } }
        }
    }

    /** The user left [room]: its drafts go, with those of its threads and topics. */
    fun forgetRoom(room: String) {
        synchronized(lock) {
            if (!_loaded.value) leftRooms += room
            memory.keys.removeAll { it.room == room }
            dirty.removeAll { it.room == room }
            publish()
            dropWriterIfIdle()
            if (!closed) scope.launch(io) { write { store.clearRoomDrafts(room) } }
        }
    }

    /**
     * The relay's room list has the user in [rooms] only, and [SqlCommunityCache.keepMemberRooms]
     * deleted the other rooms' drafts from the file (a room left on another device, or one the
     * user was removed from): here they go too.
     */
    fun keepMemberRooms(rooms: Set<String>) {
        synchronized(lock) {
            memory.keys.removeAll { it.room !in rooms }
            dirty.removeAll { it.room !in rooms }
            publish()
            dropWriterIfIdle()
        }
    }

    /**
     * Writes what waits now, as it is now, not [WRITE_DELAY_MS] later. A draft that leaves memory
     * before the write runs (its room no longer the user's, sent, emptied) is not written back.
     */
    fun flush() {
        synchronized(lock) {
            writer?.cancel()
            writer = null
            if (closed || dirty.isEmpty()) return
            val work = takeDirty()
            scope.launch(io) { writeAll(work) }
        }
    }

    /**
     * The client ends: what waits is written (asked for on [io] before the file's close, which the
     * holder asks for next), and nothing after. Memory keeps the drafts for screens still open.
     */
    fun close() {
        synchronized(lock) {
            flush()
            closed = true
        }
    }

    /** [rooms] after a change of memory. Under [lock]. */
    private fun publish() {
        _rooms.value = memory.keys.mapNotNullTo(HashSet()) { key -> key.room.takeIf { key.root.isEmpty() } }
    }

    private fun dropWriterIfIdle() {
        if (dirty.isNotEmpty()) return
        writer?.cancel()
        writer = null
    }

    private suspend fun writeDirty() = writeAll(synchronized(lock) { takeDirty() })

    /** What waits, with what memory holds for it now (null: delete). Under [lock]. */
    private fun takeDirty(): List<Pair<DraftKey, ComposerDraft?>> = dirty.map { it to memory[it] }.also { dirty.clear() }

    private suspend fun writeAll(work: List<Pair<DraftKey, ComposerDraft?>>) {
        for ((key, draft) in work) {
            // Taken before ([flush]): work on the file's queue ahead of this one may have dropped it.
            if (draft != null && synchronized(lock) { key !in memory }) continue
            write { if (draft == null || draft.text.length > DraftLimits.MAX_CHARS) store.deleteDraft(key) else store.putDraft(key, draft) }
        }
    }

    /** A file that is closed or broken loses the draft, never the app. */
    private suspend fun write(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("event=draft_write_failed error=${e.javaClass.simpleName}")
        }
    }

    companion object {
        /** How long a change waits for the next before it is written. */
        const val WRITE_DELAY_MS = 500L
        private const val TAG = "CommunityDrafts"
    }
}
