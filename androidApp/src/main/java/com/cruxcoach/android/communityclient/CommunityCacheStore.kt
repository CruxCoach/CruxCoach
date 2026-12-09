package com.cruxcoach.android.communityclient

import android.content.Context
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
 * The community cache (#73) of one community key, in an SQLCipher file of its own
 * ([CommunityCacheFiles.fileName]), keyed from the app's database master key with its own HKDF
 * label and the key as salt ([open]). The file opens on first use; all its work runs on
 * [CommunityCacheFiles.io]. A file that does not open, is corrupt or has another schema is deleted
 * and made again; if that fails too, the cache stays empty for this client. It only saves time:
 * losing it loses nothing. Logs say only what happened, never what the file holds.
 */
internal class SqlCommunityCache(
    private val context: Context,
    private val pubkeyHex: String,
    private val host: String,
    private val clock: UnixClock,
    private val io: CoroutineDispatcher = CommunityCacheFiles.io,
    /** Opens the file with its key: SQLCipher in the app, plain SQLite in JVM tests. */
    private val open: (fileName: String) -> SqlDriver,
) : CommunityCache {
    private var driver: SqlDriver? = null
    private var queries: CommunityCacheQueries? = null
    private var unusable = false

    @Volatile
    private var closed = false

    /** The file's queries, opened (or made again) on first use; null when it cannot be had. */
    private fun queries(): CommunityCacheQueries? {
        check(!closed) { "community cache closed" }
        queries?.let { return it }
        if (unusable) return null
        val name = CommunityCacheFiles.fileName(pubkeyHex)
        for (attempt in 1..2) {
            var opened: SqlDriver? = null
            try {
                opened = open(name)
                val q = CommunityDatabase(opened).communityCacheQueries
                prepare(q)
                driver = opened
                queries = q
                return q
            } catch (e: Exception) {
                // Corrupt, another key, or a schema it cannot take: a cache starts again.
                runCatching { opened?.close() }
                context.deleteDatabase(name)
                Log.w(TAG, "event=cache_recreated attempt=$attempt error=${e.javaClass.simpleName}")
            }
        }
        unusable = true
        return null
    }

    /** Empties a file of another key or community, and drops what is past the limits ([CachePolicy.viewsToDrop]). */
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

    override suspend fun keepRooms(rooms: Set<String>) {
        withContext<Unit>(io) {
            val q = queries() ?: return@withContext
            val gone = q.cachedRooms().executeAsList().filter { it !in rooms }
            if (gone.isNotEmpty()) q.transaction { gone.forEach { q.clearRoom(it) } }
        }
    }

    /**
     * Closes the file once the work asked before is done; work asked later fails, and the client
     * reads that as an empty cache. Never opens the file again.
     */
    fun close(scope: CoroutineScope) {
        closed = true
        scope.launch(io) { closeNow() }
    }

    /** [close] on the caller's coroutine, for tests that wait for it. */
    suspend fun closeAndWait() {
        closed = true
        withContext(io) { closeNow() }
    }

    private fun closeNow() {
        runCatching { driver?.close() }
        driver = null
        queries = null
    }

    private companion object {
        const val TAG = "CommunityCache"
        const val META_KEY = "pubkey"
        const val META_HOST = "host"
    }
}
