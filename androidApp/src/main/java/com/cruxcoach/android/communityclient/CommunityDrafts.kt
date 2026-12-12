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
 * Before the load nothing replaces or deletes a draft of the file, which the user has not seen yet:
 * a change goes in after it ([merged]), a clear leaves it, and nothing is written until it was
 * read. The limits of [DraftLimits] hold here as in the file. Logs never hold a draft's text.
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

    /** Before the load: rooms left here; the file's rows of them do not come back. */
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
                    if (key.room in leftRooms) continue
                    // Memory holds only what changed since the start: the file's draft stays with it.
                    val here = memory[key]
                    memory[key] = if (here == null) draft else merged(draft, here).also { dirty += key }
                }
                leftRooms.clear()
                publish()
                _loaded.value = true
                // What changed before the load reaches the file now, after the file's drafts were read.
                if (dirty.isNotEmpty()) startWriter()
            }
        }
    }

    /** The draft of [key] now; none before [loaded]. */
    fun get(key: DraftKey): ComposerDraft? = synchronized(lock) { memory[key] }

    /** The composer of [key] holds [text] and [mentions] now. A blank text clears the draft. */
    fun put(key: DraftKey, text: String, mentions: List<MentionCandidate>) {
        if (text.isBlank()) return clear(key)
        synchronized(lock) {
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
            // Before the load nothing is written: the file's draft is read first ([load]).
            if (_loaded.value) startWriter()
        }
    }

    /**
     * The draft of [key] goes (sent, or the field emptied): from the file at once, with its waiting
     * write. Before the load the file's draft stays and comes with the load: the user has not seen it.
     */
    fun clear(key: DraftKey) {
        synchronized(lock) {
            memory.remove(key)
            dirty.remove(key)
            publish()
            dropWriterIfIdle()
            if (!closed && _loaded.value) scope.launch(io) { write { store.deleteDraft(key) } }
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
            // Before the load what waits stays for it ([load] writes it once the file's drafts were read).
            if (closed || dirty.isEmpty() || !_loaded.value) return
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

    /** The write of [dirty], [WRITE_DELAY_MS] from now, unless one waits already. Under [lock]. */
    private fun startWriter() {
        if (closed || writer != null) return
        writer = scope.launch(io) {
            delay(WRITE_DELAY_MS)
            val me = coroutineContext[Job]
            synchronized(lock) { if (writer === me) writer = null }
            writeDirty()
        }
    }

    /**
     * The file's draft of a composer and what was written there before the file was read: the new
     * text keeps the old one if it goes on from it, else comes after it (a blank line between).
     */
    private fun merged(stored: ComposerDraft, here: ComposerDraft): ComposerDraft =
        if (here.text.startsWith(stored.text)) here
        else ComposerDraft(stored.text.trimEnd() + "\n\n" + here.text, (stored.mentions + here.mentions).distinct(), here.updatedAt)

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
