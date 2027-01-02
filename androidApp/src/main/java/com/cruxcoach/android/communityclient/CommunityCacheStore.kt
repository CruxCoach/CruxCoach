package com.cruxcoach.android.communityclient

import android.content.Context
import android.database.sqlite.SQLiteCantOpenDatabaseException
import android.database.sqlite.SQLiteDatabaseLockedException
import android.database.sqlite.SQLiteDiskIOException
import android.database.sqlite.SQLiteFullException
import android.util.Log
import app.cash.sqldelight.db.SqlDriver
import com.cruxcoach.communityclient.CacheView
import com.cruxcoach.communityclient.CachePolicy
import com.cruxcoach.communityclient.CachedViewInfo
import com.cruxcoach.communityclient.CommunityCache
import com.cruxcoach.communityclient.CommunityEvent
import com.cruxcoach.communityclient.UnixClock
import com.cruxcoach.db.community.CommunityCacheQueries
import com.cruxcoach.db.community.CommunityDatabase
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The cache files on this phone, one per community key, and the queue all their disk work runs on. */
internal object CommunityCacheFiles {
    private const val PREFIX = "cruxcoach_community_"

    /**
     * Every cache file's disk work, one task at a time and in the order asked, never on the main
     * thread: a file is closed and deleted before a client opens it again.
     */
    val io: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1)

    /** The file of [pubkeyHex], the community key (never the app's identity, unless the user chose it). */
    fun fileName(pubkeyHex: String): String = "$PREFIX${pubkeyHex.take(16)}.db"

    /** Deletes the cache files of every community key on this phone, with their journals. Run it on [io]. */
    fun deleteAll(context: Context) {
        val names = context.databaseList().filter { it.startsWith(PREFIX) }
        names.filter { it.endsWith(".db") }.forEach { context.deleteDatabase(it) }
        // Journals left without their file.
        names.filterNot { it.endsWith(".db") }.forEach { context.getDatabasePath(it).delete() }
    }

    /** [deleteAll] on [io], after the work asked before (a file being closed). */
    fun deleteAllLater(context: Context, scope: CoroutineScope) {
        scope.launch(io) { deleteAll(context.applicationContext) }
    }
}

/**
 * What the opener of a cache file measured of its own steps, for the one line each open logs: the
 * key (the key store and its derivation) and, of the file's opening, its first statement (where
 * SQLCipher reads the file and derives its page key from the passphrase). -1 where not measured.
 */
internal class CacheOpenTimes {
    var keyMs = -1L
    var firstStatementMs = -1L
}

/** The cache file's key cannot be had now (the Keystore does not answer): it says nothing about the file. */
internal class CacheKeyException(cause: Throwable) : Exception(cause)

/**
 * The community cache (#73) of one community key, in an SQLCipher file of its own
 * ([CommunityCacheFiles.fileName]), keyed from the app's database master key with its own HKDF
 * label and the key as salt ([open]). The file opens on first use; all its work runs on
 * [CommunityCacheFiles.io]. A file that does not open, is corrupt or has another schema is deleted
 * and made again; if that fails too, the cache stays empty for this client. One that only does not
 * open now (full storage, no key from the Keystore) stays as it is, and the cache is empty for this
 * client. It only saves time: losing it loses nothing but the composer drafts it also keeps ([DraftStore]). Logs say only
 * what happened, never what the file holds.
 */
internal class SqlCommunityCache(
    private val context: Context,
    private val pubkeyHex: String,
    private val host: String,
    private val clock: UnixClock,
    private val io: CoroutineDispatcher = CommunityCacheFiles.io,
    /** Opens the file with its key: SQLCipher in the app, plain SQLite in JVM tests. It may tell its steps' times. */
    private val open: CacheOpenTimes.(fileName: String) -> SqlDriver,
) : CommunityCache, DraftStore {
    private var driver: SqlDriver? = null
    private var queries: CommunityCacheQueries? = null
    private var unusable = false

    @Volatile
    private var closed = false

    /**
     * Told on [io] after [keepMemberRooms] with the rooms the user is in: the other rooms' drafts
     * left the file, and [CommunityDrafts.keepMemberRooms] drops them from memory.
     */
    @Volatile
    var onMemberRooms: ((Set<String>) -> Unit)? = null

    /** The file's queries, opened (or made again) on first use; null when it cannot be had. */
    private fun queries(): CommunityCacheQueries? {
        check(!closed) { "community cache closed" }
        queries?.let { return it }
        if (unusable) return null
        val name = CommunityCacheFiles.fileName(pubkeyHex)
        for (attempt in 1..2) {
            var opened: SqlDriver? = null
            try {
                val times = CacheOpenTimes()
                val began = System.nanoTime()
                opened = times.open(name)
                val openedAt = System.nanoTime()
                val q = CommunityDatabase(opened).communityCacheQueries
                prepare(q)
                val preparedAt = System.nanoTime()
                // Where a cold start's seconds go: key, file (its first statement apart), prepare.
                val openMs = ((openedAt - began) / NANOS_PER_MS - maxOf(times.keyMs, 0)).coerceAtLeast(0)
                Log.i(
                    TAG,
                    "event=cache_open attempt=$attempt key_ms=${times.keyMs} open_ms=$openMs " +
                        "first_statement_ms=${times.firstStatementMs} prepare_ms=${(preparedAt - openedAt) / NANOS_PER_MS} " +
                        "total_ms=${(preparedAt - began) / NANOS_PER_MS}",
                )
                driver = opened
                queries = q
                return q
            } catch (e: Exception) {
                runCatching { opened?.close() }
                if (mayOpenLater(e)) {
                    // Nothing is wrong with the file: it keeps the drafts for the next start.
                    Log.w(TAG, "event=cache_kept error=${e.javaClass.simpleName}")
                    break
                }
                // Corrupt, another key, or a schema it cannot take: a cache starts again.
                context.deleteDatabase(name)
                Log.w(TAG, "event=cache_recreated attempt=$attempt error=${e.javaClass.simpleName}")
            }
        }
        unusable = true
        return null
    }

    /** The phone's storage is full or busy, or the file's key is not there yet: the file itself may be fine. */
    private fun mayOpenLater(e: Exception): Boolean =
        e is CacheKeyException || e is SQLiteFullException || e is SQLiteDiskIOException ||
            e is SQLiteCantOpenDatabaseException || e is SQLiteDatabaseLockedException

    /**
     * Empties a file of another key or community, drafts included, and drops what is past the
     * limits ([CachePolicy.viewsToDrop], [DraftLimits.toDrop]).
     */
    private fun prepare(q: CommunityCacheQueries) {
        val now = clock.nowSeconds()
        q.transaction {
            if (q.meta(META_KEY).executeAsOneOrNull() != pubkeyHex || q.meta(META_HOST).executeAsOneOrNull() != host) {
                q.clearAll()
                q.setMeta(META_KEY, pubkeyHex)
                q.setMeta(META_HOST, host)
            }
            val views = q.viewSummary().executeAsList().map { CachedViewInfo(it.view_key, it.newest ?: 0, it.saved ?: 0) }
            CachePolicy.viewsToDrop(views, now).forEach { q.clearView(it) }
            val drafts = q.draftSizes { room, root, at, chars -> DraftLimits.Size(DraftKey(room, root), at, chars) }.executeAsList()
            DraftLimits.toDrop(drafts, now).forEach { q.deleteDraft(it.room, it.root) }
        }
    }

    override suspend fun load(view: CacheView): List<CommunityEvent> = withContext(io) {
        val q = queries() ?: return@withContext emptyList()
        q.eventsOf(view.key, CachePolicy.MAX_LOAD.toLong()).executeAsList().mapNotNull { CommunityEvent.fromJson(it) }
    }

    /** One task on [io] for all [views], each read only as far as [limit]. */
    override suspend fun newest(views: List<CacheView>, limit: Int): Map<String, List<CommunityEvent>> = withContext(io) {
        val q = queries() ?: return@withContext emptyMap()
        views.associate { view -> view.key to q.eventsOf(view.key, limit.toLong()).executeAsList().mapNotNull { CommunityEvent.fromJson(it) } }
    }

    override suspend fun replace(view: CacheView, events: List<CommunityEvent>) {
        withContext<Unit>(io) {
            val q = queries() ?: return@withContext
            val now = clock.nowSeconds()
            q.transaction {
                q.clearView(view.key)
                events.forEach { q.put(view.key, view.slot(it), view.room, it.createdAt, now, it.toJson()) }
            }
        }
    }

    override suspend fun add(view: CacheView, events: List<CommunityEvent>, keep: Int) {
        if (events.isEmpty()) return
        withContext<Unit>(io) {
            val q = queries() ?: return@withContext
            val now = clock.nowSeconds()
            q.transaction {
                for (event in events) {
                    val slot = view.slot(event)
                    val held = q.createdAtOf(view.key, slot).executeAsOneOrNull()
                    if (held == null || event.createdAt >= held) q.put(view.key, slot, view.room, event.createdAt, now, event.toJson())
                }
                q.trimView(view.key, keep.toLong())
            }
        }
    }

    override suspend fun viewsMatching(pattern: String, room: String?, limit: Int): List<CacheView> = withContext(io) {
        val q = queries() ?: return@withContext emptyList()
        q.viewsMatching(room = room.orEmpty(), pattern = pattern, limit = limit.toLong()) { key, inRoom -> CacheView(key, inRoom) }.executeAsList()
    }

    /**
     * Opens the file now, on [io] like all its work, unless it is open: false when it cannot be had
     * (it stays empty for this instance then, as at first use) or was closed. For [CacheAhead].
     */
    suspend fun openNow(): Boolean = withContext(io) { !closed && queries() != null }

    override suspend fun keepRooms(rooms: Set<String>) {
        withContext<Unit>(io) {
            val q = queries() ?: return@withContext
            val gone = q.cachedRooms().executeAsList().filter { it !in rooms }
            if (gone.isNotEmpty()) q.transaction { gone.forEach { q.clearRoom(it) } }
        }
    }

    /**
     * The relay's room list has the user in [rooms] only: the drafts of every other room and DM go,
     * with those of their threads and topics (a room left on another device, or one the user was
     * removed from, also while it stays listed as an open room).
     */
    override suspend fun keepMemberRooms(rooms: Set<String>) {
        withContext<Unit>(io) {
            val q = queries()
            if (q != null) {
                val gone = q.draftRooms().executeAsList().filter { it !in rooms }
                if (gone.isNotEmpty()) q.transaction { gone.forEach { q.clearRoomDrafts(it) } }
            }
            onMemberRooms?.invoke(rooms)
        }
    }

    override suspend fun drafts(): Map<DraftKey, ComposerDraft> = withContext(io) {
        val q = queries() ?: return@withContext emptyMap()
        q.allDrafts { room, root, text, mentions, at -> DraftKey(room, root) to ComposerDraft(text, DraftMentions.decode(mentions), at) }
            .executeAsList()
            .toMap()
    }

    override suspend fun putDraft(key: DraftKey, draft: ComposerDraft) {
        withContext<Unit>(io) {
            val q = queries() ?: return@withContext
            if (draft.text.length > DraftLimits.MAX_CHARS) {
                q.deleteDraft(key.room, key.root)
            } else {
                q.putDraft(key.room, key.root, draft.text, DraftMentions.encode(draft.mentions), draft.updatedAt)
            }
        }
    }

    override suspend fun deleteDraft(key: DraftKey) {
        withContext<Unit>(io) { queries()?.deleteDraft(key.room, key.root) }
    }

    override suspend fun clearRoomDrafts(room: String) {
        withContext<Unit>(io) { queries()?.clearRoomDrafts(room) }
    }

    /**
     * Closes the file once the work asked before is done (a draft written on the way out among it);
     * work asked later fails, and the client reads that as an empty cache. Never opens the file again.
     */
    fun close(scope: CoroutineScope) {
        scope.launch(io) { closeNow() }
    }

    /** [close] on the caller's coroutine, for tests that wait for it. */
    suspend fun closeAndWait() {
        withContext(io) { closeNow() }
    }

    /** On [io], after the work asked before: work asked later finds it closed. */
    private fun closeNow() {
        closed = true
        runCatching { driver?.close() }
        driver = null
        queries = null
    }

    private companion object {
        const val TAG = "CommunityCache"
        const val NANOS_PER_MS = 1_000_000L
        const val META_KEY = "pubkey"
        const val META_HOST = "host"
    }
}
