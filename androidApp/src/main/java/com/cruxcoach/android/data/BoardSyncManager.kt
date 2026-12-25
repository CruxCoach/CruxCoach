package com.cruxcoach.android.data

import com.cruxcoach.android.util.LocalTransferLimits
import android.content.Context
import android.net.Network
import android.util.Log
import com.cruxcoach.android.BuildConfig
import com.cruxcoach.android.R
import com.cruxcoach.android.data.BoardDatabaseImporter.ImportStep
import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.android.data.blossom.BlossomSyncException
import com.cruxcoach.android.data.blossom.BlossomSyncManager
import com.cruxcoach.android.notification.BoardSyncWorker
import com.cruxcoach.android.notification.LocalShareKeepAliveWorker
import com.cruxcoach.android.moonboard.MoonBoardCsvImporter
import com.cruxcoach.android.util.isNetworkAvailable
import com.cruxcoach.android.util.isNetworkPermissionGranted
import com.cruxcoach.android.util.isWifiConnected
import com.cruxcoach.android.util.observeNetworkStatus
import com.cruxcoach.android.util.safeLaunch
import com.cruxcoach.android.util.LocalShareClient
import com.cruxcoach.android.util.LocalShareDiscovery
import com.cruxcoach.android.util.LocalShareNetwork
import com.cruxcoach.android.util.LocalShareProtocol
import com.cruxcoach.android.util.LocalShareResumeStore
import com.cruxcoach.android.util.ShareCompression
import com.cruxcoach.android.util.withBackgroundThreadPriority
import com.cruxcoach.android.updater.IntegrityVerifier
import com.cruxcoach.util.DateTimeUtil
import com.cruxcoach.data.repository.getClimbsByUuidAnySpelling
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Clock
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant

/**
 * Application-scoped sync manager that survives ViewModel lifecycle.
 * The sync continues running when the user navigates away from
 * BoardSyncScreen or backgrounds the app (as long as the process lives).
 */
class BoardSyncManager(
    private val importer: BoardDatabaseImporter,
    private val blossomSyncManager: BlossomSyncManager,
    private val userPreferences: UserPreferences,
    private val appContext: Context,
    private val boardRepository: com.cruxcoach.data.repository.BoardRepository,
    private val personalBoardRepo: com.cruxcoach.data.repository.PersonalBoardRepository,
    private val boardLocationRepository: com.cruxcoach.data.repository.BoardLocationRepository,
    private val moonBoardCatalogueSync: MoonBoardCatalogueSync,
    private val auroraCatalogueSync: AuroraCatalogueSync,
    private val quantumCatalogueSync: QuantumCatalogueSync,
    private val integrityVerifier: IntegrityVerifier,
    private val moonBoardCsvImporter: MoonBoardCsvImporter? = null,
    private val moonBoardBetaSync: MoonBoardBetaSync? = null,
    private val boardBetaMediaSync: BoardBetaMediaSync? = null,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val discoverInitialShare: suspend () -> LocalShareDiscovery.Found? = {
        LocalShareDiscovery(appContext).discover()
    },
    private val discoverConnectedShare: suspend (String) -> LocalShareDiscovery.Found? = { baseUrl ->
        LocalShareDiscovery(appContext).discoverAt(baseUrl)
    },
    /** Narrow deterministic test seam; production uses [startApiSync]. */
    private val initialOnlineFallback: ((BoardSyncManager) -> Unit)? = null,
    /** Narrow deterministic test seam; production runs the real bound peer. */
    private val initialShareRunner: (suspend (LocalShareDiscovery.Found) -> Unit)? = null,
    /** Narrow deterministic test seam; production enqueues [LocalShareKeepAliveWorker]. */
    private val startLocalTransferKeepAlive: (Context) -> Unit = { LocalShareKeepAliveWorker.start(it) },
    private val shinyWallCatalogueSync: ShinyWallCatalogueSync? = null,
) : CatalogueRevisionSource {
    private companion object {
        const val TAG = "BoardSyncManager"
        const val BUNDLED_GEOMETRY_PREFS = "bundled_geometry"
        /** How long a requested sync may take to actually start before the
         *  user is told the system is holding it back. Long enough for a cold
         *  WorkManager handover, short enough to still read as feedback. */
        const val SYNC_START_GRACE_MS = 8_000L
        /** Missed automatic cycles before the card says so. One skipped run is
         *  ordinary (no unmetered network, battery low); three is a fault. */
        const val MISSED_CYCLES_BEFORE_WARNING = 3
        /** Max concurrent chunk downloads. On mobile links 4 streams
         *  hit the bandwidth-delay-product without each stream
         *  perpetually competing for TCP slow-start window; the 3
         *  Blossom mirrors per chunk also frequently resolve to the
         *  same provider, where 4 concurrent connections stay below
         *  per-IP rate-limit thresholds. */
        const val PARALLEL_DOWNLOADS = 4
        /** Denormalized-field refresh batch size — keeps per-transaction
         *  write-lock hold time short so user writes can interleave. */
        const val REFRESH_BATCH_SIZE = 100
        /** Wall-clock cap on locations backfill — stalled chunk downloads
         *  (captive portal, dead TCP socket) would otherwise pin the
         *  in-app "Standorte werden geladen" snackbar indefinitely. */
        const val BACKFILL_TIMEOUT_MS = 120_000L
        /** How long the local-share receiver keeps polling a 503-answering
         *  sender for its board-DB snapshot. Generous on purpose — the
         *  sender's copy + scrub + VACUUM may run minutes on a slow phone,
         *  and every 503 poll proves the sender is alive (a dead one fails
         *  the connect within [CONNECT_MAX_RETRIES] instead). */
        const val SNAPSHOT_WAIT_MAX_MS = 15 * 60_000L
        /** Consecutive connect failures before the local import gives up —
         *  distinguishes "sender gone" (fail fast) from "sender busy
         *  preparing" (503, keep polling). */
        const val CONNECT_MAX_RETRIES = 3
        const val MAX_LOCAL_SHARE_DB_BYTES = 1_024L * 1_024L * 1_024L
        /** Lets Android finish dropping the local-only hotspot before the
         *  status banners re-check which normal network became active. */
        const val LOCAL_SHARE_NETWORK_RECHECK_MS = 2_500L
    }

    /** Serializes the invitation shown in the trusted app UI with the exact
     *  invitation consumed after Android's asynchronous permission result. */
    private val offlineShareConsentLock = Any()

    private val catalogueOperationLock = Any()

    private var deferralWatchdog: Job? = null
    /** True only for the onboarding fallback. Dismissing its mobile-data
     * consent queues the catalogue for Wi-Fi instead of cancelling it. */
    private var queueAfterMeteredDismiss = false
    private val localShareResumeStore = LocalShareResumeStore(appContext)

    private val _state = MutableStateFlow(BoardSyncState())
    val state: StateFlow<BoardSyncState> = _state.asStateFlow()

    private val _locationsBackfilling = MutableStateFlow(false)
    /** True only while [backfillLocationsIfMissing] is actively fetching /
     *  importing the locations chunk — lets the Map show a real progress
     *  state instead of the misleading "sync the board DB" prompt. */
    val locationsBackfilling: StateFlow<Boolean> = _locationsBackfilling.asStateFlow()

    /**
     * FEAT-049 §3.7. Kept as a projection of [state] so there is exactly one
     * counter and no way for the two to drift; see [CatalogueRevisionSource]
     * for why [BoardSyncState.syncGeneration] cannot serve this purpose.
     */
    override val catalogueRevision: Flow<Int> =
        state.map { it.catalogueRevision }.distinctUntilChanged()

    private val _boardDataDeletion = MutableStateFlow(BoardDataDeletionState())
    /** Progress of the board-catalogue deletion (Settings → "Delete board
     *  data"). App-scoped here so the Settings UI can observe a run that
     *  outlives its own ViewModel — see [deleteBoardData]. */
    val boardDataDeletion: StateFlow<BoardDataDeletionState> = _boardDataDeletion.asStateFlow()

    init {
        scope.safeLaunch(TAG) {
            observeNetworkStatus(appContext).collect { network ->
                _state.update { it.copy(
                    networkAvailable = network.available,
                    wifiConnected = network.wifiConnected,
                ) }
            }
        }
        scope.safeLaunch(TAG) {
            val imported = importer.isImported()
            val lastSync = userPreferences.lastSyncTimestamp.first()
            _state.update { it.copy(
                alreadyImported = imported,
                syncComplete = imported,
                lastSyncTimestamp = lastSync
            ) }
            resumePendingOfflineShareIfPossible()
        }
    }

    /**
     * Notices when automatic syncing has quietly stopped happening.
     *
     * A background sync has nowhere to report to: the periodic worker runs,
     * every download fails (no network permission, a dead mirror, a captive
     * portal), it returns retry, and the app looks exactly as it does when
     * everything is fine. That is how a catalogue went a month without an
     * update while "daily" was configured and nobody was told.
     *
     * So the age of the last SUCCESSFUL sync is checked against the interval
     * the user chose. Three missed cycles is the threshold — one skipped run
     * is normal (no unmetered network, low battery), three in a row is not.
     */
    fun refreshAutoSyncHealth() {
        scope.safeLaunch(TAG) {
            val interval = userPreferences.syncInterval.first()
            if (interval == SyncInterval.MANUAL) {
                _state.update { it.copy(autoSyncOverdueDays = null) }
                return@safeLaunch
            }
            val last = userPreferences.lastSyncTimestamp.first()
            val lastMillis = last?.let {
                runCatching { java.time.Instant.parse(it).toEpochMilli() }.getOrNull()
            }
            // Never synced at all is a different story — the card already
            // shows the first-run download prompt for that.
            if (lastMillis == null) {
                _state.update { it.copy(autoSyncOverdueDays = null) }
                return@safeLaunch
            }
            val ageDays = ((System.currentTimeMillis() - lastMillis) / 86_400_000L).toInt()
            val cycleDays = if (interval == SyncInterval.WEEKLY) 7 else 1
            val overdue = ageDays >= cycleDays * MISSED_CYCLES_BEFORE_WARNING
            if (overdue) Log.w(TAG, "auto-sync overdue: last success ${ageDays}d ago, interval=$interval")
            _state.update { it.copy(autoSyncOverdueDays = if (overdue) ageDays else null) }
        }
    }

    fun checkNetwork() {
        _state.update { it.copy(
            networkAvailable = isNetworkAvailable(appContext),
            wifiConnected = isWifiConnected(appContext)
        ) }
    }

    /**
     * Recovers from a partial-import state left by a previous run that was
     * killed mid-sync — e.g. [com.cruxcoach.android.ui.settings.restartApp]
     * during an identity switch, OOM kill, force-stop, or system reboot
     * while [BoardDatabaseImporter.importFromChunks] was still running.
     *
     * Detection: a successful import always populates both `climb` and
     * `placement` (climbs are imported first; the meta chunk that owns
     * placements is imported last). If climb rows exist but the placement
     * table is empty, the import was interrupted before its meta phase.
     * In that state [isImported] still returns true (so [syncIfStale] does
     * nothing) and the BoardBrowser shows zero holds — the user is stuck
     * unless they manually find "Sync now" in Settings.
     *
     * Recovery semantics differ from [syncIfStale]: a broken DB is always
     * worth fixing, so we bypass the WiFi-only gate (cellular is fine) and
     * the [SyncInterval.MANUAL] gate. We still require *some* network — no
     * connectivity at all means we'll retry on the next app start.
     */
    fun recoverPartialImportIfNeeded() {
        scope.safeLaunch(TAG) {
            // Photo-based MoonBoard catalogues legitimately have no placements.
            if (BoardBrand.KILTER !in userPreferences.boardDownloadBrands.first()) return@safeLaunch
            // EXISTS-based fast path: getClimbCount() blocks tens of
            // seconds during an active import, and this hook fires at
            // app-start where the user is already waiting on UI render.
            // Geometry is no longer evidence of a finished import — every board
            // gets the bundled geometry seeded. The meta chunk, imported last,
            // is the only source of the catalogue's sync states. Community
            // climbs alone are not an interrupted Kilter import either.
            if (!boardRepository.hasClimbsForBrand(BoardBrand.KILTER.wireValue)) return@safeLaunch
            if (boardRepository.hasCatalogueSyncState()) return@safeLaunch

            Log.w(TAG, "Partial board DB detected (catalogue climbs, no meta sync state) — interrupted import; triggering recovery sync")

            if (!isNetworkAvailable(appContext)) {
                Log.w(TAG, "Recovery needed but no network — will retry on next app start")
                return@safeLaunch
            }

            startBackgroundSync()
        }
    }

    /**
     * Seeds the geometry bundled in the APK for every board that has none, so
     * community climbs of boards without a catalogue can be drawn, fitted and
     * lit ([BundledBoardGeometry]). After the first run it costs one EXISTS
     * probe per board.
     */
    fun seedBundledGeometry() {
        scope.safeLaunch(TAG) {
            seedBundledGeometryNow()
            withContext(Dispatchers.IO) { importDevCatalogueSnapshotNow() }
        }
    }

    private suspend fun seedBundledGeometryNow() = withContext(Dispatchers.IO) {
        val bundled = appContext.assets.list(BundledBoardGeometry.ASSET_DIR)?.toSet().orEmpty()
        val geometryPrefs = appContext.getSharedPreferences(BUNDLED_GEOMETRY_PREFS, Context.MODE_PRIVATE)
        for (brand in BoardBrand.entries) {
            val name = BundledBoardGeometry.assetFileName(brand.wireValue)
            if (name !in bundled) continue
            val bundleOwned = brand in BundledBoardGeometry.BUNDLE_OWNED
            if (!bundleOwned && boardRepository.hasPlacementsForBrand(brand.wireValue)) continue
            val file = File(appContext.cacheDir, "bundled_geometry_$name")
            try {
                appContext.assets.open("${BundledBoardGeometry.ASSET_DIR}/$name").use { input ->
                    file.outputStream().use { input.copyTo(it) }
                }
                if (bundleOwned) {
                    // The APK is this board's only geometry source: replace the
                    // stored rows whenever an update ships a different bundle.
                    val hash = BundledBoardGeometry.sha256(file)
                    val key = "${brand.wireValue}_sha256"
                    if (geometryPrefs.getString(key, null) == hash &&
                        boardRepository.hasPlacementsForBrand(brand.wireValue)
                    ) continue
                    val replaced = importer.replaceBundledGeometry(file, brand.wireValue)
                    geometryPrefs.edit().putString(key, hash).apply()
                    Log.i(TAG, "Replaced bundled geometry for ${brand.wireValue}: $replaced placements")
                    continue
                }
                val seeded = importer.seedBundledGeometry(file, brand.wireValue)
                if (seeded > 0) Log.i(TAG, "Seeded bundled geometry for ${brand.wireValue}: $seeded placements")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // A busy catalogue import can hold the database; the next app
                // start seeds again.
                Log.w(TAG, "Bundled geometry for ${brand.wireValue} not seeded yet", e)
            } finally {
                file.delete()
            }
        }
    }

    /**
     * Test builds only: imports a catalogue snapshot dropped into the app's own
     * storage (`files/dev-import/<chunk>.sqlite3`, reachable only through
     * `adb shell run-as`) before its signed manifest is published. A release
     * build is never debuggable, so this path does not exist there; the file
     * is renamed after a successful import so it runs once.
     */
    private suspend fun importDevCatalogueSnapshotNow() {
        if ((appContext.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) == 0) return
        val file = File(appContext.filesDir, "dev-import/${ShinyWallCatalogueSync.CHUNK_NAME}.sqlite3")
        if (!file.isFile) return
        Log.w(TAG, "Debuggable build: importing the unsigned Shiny Wall snapshot ${file.name}")
        try {
            importer.importShinyWallSnapshot(file)
            runCatching { ShinyWallCatalogueStore.keep(appContext, file) }
            file.renameTo(File(file.parentFile, "${file.name}.imported"))
            bumpCatalogueRevision()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Unsigned Shiny Wall snapshot not imported", e)
        }
    }

    /**
     * Handles the post-7.sqm forced re-sync. The migration wipes Kilter-
     * side rows from the local board DB to escape the NOCASE-dedup
     * mismatch (see 7.sqm header). Without coordinated chunk-hash +
     * lastSyncTimestamp invalidation, [syncIfStale] would see "all
     * chunks up to date" and "data fresh" and the user would land on
     * an empty browser until they manually triggered a sync.
     *
     * 7.sqm leaves a `post_v8_force_resync` marker in `sync_states`;
     * this method consumes it on app start, clears the dependent state,
     * and triggers a background sync. The actual sync runs async and
     * will redownload every chunk fresh.
     */
    fun handlePostMigrationResync() {
        scope.safeLaunch(TAG) {
            if (BoardBrand.KILTER !in userPreferences.boardDownloadBrands.first()) return@safeLaunch
            val v8 = boardRepository.hasPostV8ResyncMarker()
            val homewall = boardRepository.hasHomewallResyncMarker()
            if (!v8 && !homewall) return@safeLaunch
            val reason = listOfNotNull(
                "post-v8".takeIf { v8 },
                "homewall".takeIf { homewall },
            ).joinToString("+")
            // Defer the actual wipe + marker-clear until we have a
            // network path: the resync needs the network anyway, and
            // wiping the chunk-hash cache + lastSyncTimestamp offline
            // would just leave the user staring at a "never synced"
            // state with no way to recover until they go online. Their
            // existing local board DB stays fully usable in the
            // meantime — they'd only miss the *new* Homewall data
            // until the actual resync runs. The marker stays in
            // sync_states so the next app-start with network re-enters
            // this branch.
            if (!isNetworkAvailable(appContext)) {
                Log.i(TAG, "$reason resync: no network at app start; marker kept, retry on next launch")
                return@safeLaunch
            }
            Log.i(TAG, "$reason migration: forcing chunk-hash + timestamp reset for clean re-sync")
            // Wipe the cron-derived catalog rows so the resync runs
            // through the fresh-install fast path inside
            // [BoardDatabaseImporter.importFromChunks] (skips the per-
            // chunk UPDATE pass — without this an ~5min resync drags
            // through 174k+20k correlated subqueries that are mostly
            // no-ops). Cruxcoach-authored climbs (source='local' /
            // 'nostr') are preserved. Browse goes empty during the
            // ~30-60s of resync; the import progress UI is up the
            // whole time so it's framed as "syncing", not "broken".
            boardRepository.deleteKilterCatalogData()
            // Deletes every source='kilter' row, MoonBoard's catalogue
            // included — a content change like any other (FEAT-049 §3.7).
            bumpCatalogueRevision()
            blossomSyncManager.clearStoredHashes()
            userPreferences.setLastSyncTimestamp(null)
            // Clear markers now (not after sync completes) so a sync
            // failure doesn't trap the user in a perpetual re-clear
            // loop on every app start. Worst case: sync fails, user
            // manually triggers one — chunk hashes are already gone,
            // so the manual retry is itself a full re-sync.
            if (v8) boardRepository.clearPostV8ResyncMarker()
            if (homewall) boardRepository.clearHomewallResyncMarker()
            startBackgroundSync()
        }
    }

    /**
     * Locations-only backfill for the 0.1.4 → 0.1.5 upgrade path.
     *
     * Pre-0.1.5 had no `locations` import branch, but [performBlossomSync]
     * still saved the `locations` chunk's SHA after download, so
     * [BlossomSyncManager.getChangedChunks] now reports it as up-to-date
     * and the normal sync never fills `kilter_board_location`.
     *
     * Runs only on the upgrade case: board DB already imported but the
     * locations table empty. Fresh installs are skipped on purpose —
     * their first sync has no stored hashes, so [performBlossomSync]
     * pulls the locations chunk like any other. Fetches ONLY the
     * locations chunk (never forces a full resync), is idempotent
     * (stops once count > 0, self-heals if a run failed offline), and
     * swallows errors since the chunk is non-essential.
     */
    fun backfillLocationsIfMissing() {
        scope.launch {
            if (BoardBrand.KILTER !in userPreferences.boardDownloadBrands.first()) return@launch
            // Track cache files outside the timeout block so finally can clean
            // them up regardless of which path exits.
            val backfillFiles = mutableListOf<File>()
            try {
                if (!importer.isImported()) return@launch           // fresh install → full sync handles locations
                if (_state.value.isSyncing) return@launch            // a full sync is already importing everything
                if (boardLocationRepository.count() > 0L) return@launch  // already populated → nothing to do
                _locationsBackfilling.value = true
                val completed = withTimeoutOrNull(BACKFILL_TIMEOUT_MS) {
                    val manifest = blossomSyncManager.fetchManifest()
                    if (!blossomSyncManager.canApplyManifest(manifest)) {
                        Log.w(TAG, "Locations backfill: stale manifest rejected — keeping current data")
                        return@withTimeoutOrNull true
                    }
                    val locationChunks = manifest.chunks.filter { chunk ->
                        val type = chunk.type.takeIf { it != "unknown" && it.isNotEmpty() }
                            ?: inferType(chunk.name)
                        type == "locations"
                    }
                    if (locationChunks.isEmpty()) {
                        Log.d(TAG, "Locations backfill: manifest has no locations chunk yet — skipping")
                        return@withTimeoutOrNull true
                    }
                    Log.i(TAG, "Locations backfill: board present, table empty — fetching ${locationChunks.size} locations chunk(s)")
                    for (chunk in locationChunks) {
                        // Disambiguating prefix: a concurrent full sync writes
                        // its chunk cache to `blossom_${chunk.name}.sqlite3`
                        // (BlossomSyncManager-side). The backfill path now
                        // routes through `blossom_backfill_${chunk.name}.sqlite3`
                        // so the two coroutines cannot collide on the same
                        // chunk-cache file during the FEAT-015 upgrade window.
                        val out = File(appContext.cacheDir, "blossom_backfill_${chunk.name}.sqlite3")
                        blossomSyncManager.downloadAndDecompressChunk(chunk = chunk, outputFile = out)
                        backfillFiles.add(out)
                    }
                    withBackgroundThreadPriority {
                        importer.importFromChunks(
                            metaDbFiles = emptyList(),
                            climbsDbFiles = emptyList(),
                            statsDbFiles = emptyList(),
                            locationsDbFiles = backfillFiles
                        )
                    }
                    locationChunks.forEach { blossomSyncManager.saveChunkHash(it.name, it.sha256) }
                    Log.i(TAG, "Locations backfill: imported ${boardLocationRepository.count()} locations")
                    true
                }
                if (completed == null) {
                    Log.w(TAG, "Locations backfill timed out after ${BACKFILL_TIMEOUT_MS}ms — will retry on next app start")
                }
            } catch (e: Exception) {
                Log.w(TAG, "Locations backfill failed — will retry on next app start", e)
            } finally {
                // Always cleanup the backfill-prefixed cache files so they
                // don't accumulate across retries.
                backfillFiles.forEach { file ->
                    runCatching { if (file.exists()) file.delete() }
                        .onFailure { Log.w(TAG, "Failed to delete backfill cache file ${file.name}", it) }
                }
                _locationsBackfilling.value = false
            }
        }
    }

    fun dismissMeteredConfirm() {
        val queueForWifi = queueAfterMeteredDismiss
        queueAfterMeteredDismiss = false
        _state.update {
            it.copy(
                showMeteredConfirmDialog = false,
                waitingForUnmeteredNetwork = queueForWifi,
            )
        }
        if (queueForWifi) BoardSyncWorker.enqueueExpedited(appContext, allowMetered = false)
    }

    /** Consent action of the metered-download dialog: the user explicitly
     *  chose to pull the full catalogue over mobile data (one-time consent;
     *  the background auto-sync paths stay WiFi-only). */
    fun confirmMeteredSync() {
        queueAfterMeteredDismiss = false
        _state.update { it.copy(showMeteredConfirmDialog = false) }
        startApiSync(bypassWifi = true)
    }

    fun dismissNetworkDialog() {
        _state.update { it.copy(showNetworkDialog = false) }
    }

    /**
     * Called on app start. Checks if data is stale based on user's sync interval
     * and silently starts a Blossom sync if WiFi is available.
     */
    fun syncIfStale() {
        scope.safeLaunch(TAG) {
            val imported = importer.isImported()
            if (!imported) {
                Log.d(TAG, "No data yet — skipping auto-sync")
                return@safeLaunch
            }

            // One-time backfill after v1→v2 migration added move_count column.
            // Bumped to _v2 for FEAT-031: the original backfill counted moves
            // with Kilter's fixed role IDs, leaving every Aurora climb at 0.
            // Re-running once recomputes those with each board's placement_roles
            // (the WHERE move_count = 0 filter skips already-counted climbs).
            if (boardRepository.getSyncState("move_count_backfill_v2") == null) {
                Log.d(TAG, "Running one-time move_count backfill (v2, role-aware)...")
                withBackgroundThreadPriority { importer.backfillMoveCounts() }
                boardRepository.upsertSyncState("move_count_backfill_v2", "done")
                Log.d(TAG, "Move count backfill complete")
            }

            // FEAT-031: make sure the active non-Kilter board's catalogue is
            // present before the Kilter-gated staleness logic below — otherwise
            // an Aurora/MoonBoard board whose first download failed never gets
            // retried while Kilter stays unchanged (empty-browser bug).
            ensureActiveBoardCatalogue()

            if (_state.value.isSyncing) return@safeLaunch

            val interval = userPreferences.syncInterval.first()
            if (interval == SyncInterval.MANUAL) return@safeLaunch

            val lastSync = userPreferences.lastSyncTimestamp.first()
            if (!isStale(lastSync, interval)) {
                Log.d(TAG, "Data fresh — no sync needed")
                return@safeLaunch
            }

            if (!isWifiConnected(appContext)) {
                Log.d(TAG, "Data stale but no WiFi — skipping auto-sync")
                return@safeLaunch
            }

            // Each selected catalogue owns its manifest and freshness. A Kilter
            // no-op must neither suppress other boards nor fetch an excluded board.
            if (userPreferences.boardDownloadBrands.first().isNotEmpty()) {
                BoardSyncWorker.enqueueExpedited(appContext)
            }
        }
    }

    /**
     * Atomically claim the sync slot. Returns true if this caller flipped
     * isSyncing from false to true (i.e. wins the race and must proceed);
     * returns false if another sync is already running.
     *
     * Fixes the check-then-set race where two concurrent sync triggers
     * (user tap + auto-sync, Blossom + local share, etc.) could both
     * observe isSyncing=false and start duplicate imports.
     */
    private fun claimSyncSlot(initialStep: ImportStep, localShare: Boolean = false): Boolean = synchronized(catalogueOperationLock) {
        if (_boardDataDeletion.value.running) return@synchronized false
        var claimed = false
        _state.update { current ->
            if (current.isSyncing) {
                claimed = false
                current
            } else {
                claimed = true
                current.copy(
                    isSyncing = true,
                    syncComplete = false,
                    errorMessage = null,
                    importStep = initialStep,
                    localShareInProgress = localShare,
                    // Which boards a share brings is known once its manifest is; until then
                    // the summary carries the progress and no board row claims it.
                    localShareBoardSteps = emptyMap(),
                    // Drop the previous run's per-board terminal steps so a
                    // fresh sync doesn't render stale Done rows (and their
                    // old counts) for boards whose lane hasn't started yet.
                    auroraSteps = emptyMap(),
                    auroraErrors = emptyMap(),
                    waitingForUnmeteredNetwork = false,
                    syncGeneration = current.syncGeneration + 1
                )
            }
        }
        claimed
    }

    /**
     * A download runs inside [BoardSyncWorker]; a local transfer runs right here, where its
     * Wi-Fi request and trust checks live. Hold it in the foreground for as long as it keeps
     * the sync slot, or a switched-off screen suspends the phone mid-import.
     */
    private fun holdLocalTransferInForeground() {
        runCatching { startLocalTransferKeepAlive(appContext) }
            .onFailure { Log.w(TAG, "Local transfer keep-alive not started", it) }
    }

    /**
     * First-onboarding entry point. A newly installed receiver is already on
     * the sender's Wi-Fi after downloading the APK in its browser, so probe
     * that network first. Only when no valid CruxCoach manifest is present do
     * we fall back to the normal online Blossom sync.
     */
    /**
     * Onboarding's first screen looks for the sender BEFORE asking which catalogues to load.
     *
     * A receiver who installed the APK from a friend's hotspot used to tick board families
     * blind — all of them offered, with a note about Wi-Fi and data volume, on a network that
     * has no internet — and only after confirming was told that a device nearby could supply
     * some of them, and asked again. Probing first lets that screen show what this sender
     * really has, so the question is asked once and with the facts on the table.
     *
     * Only a probe: nothing is transferred and nothing is staged as a dialog. The offer sits
     * in [BoardSyncState.pendingDiscoveredShare] marked inline, for the screen to present.
     */
    fun probeOnboardingShare() {
        val current = _state.value
        // Not again once the climber chose the internet over this offer (a rotation recreates
        // the screen and would otherwise put the declined offer straight back).
        if (current.alreadyImported || current.isSyncing || current.pendingDiscoveredShare != null ||
            onboardingShareProbe?.isActive == true || initialShareDeclined
        ) return
        onboardingShareProbe = scope.launch {
            val found = runCatching { discoverInitialShare() }
                .onFailure { Log.w(TAG, "Onboarding share probe failed", it) }
                .getOrNull() ?: return@launch
            _state.update { state ->
                if (state.isSyncing || state.alreadyImported || state.pendingDiscoveredShare != null) state
                else state.copy(
                    pendingDiscoveredShare = found,
                    pendingDiscoveredShareFallsBackOnline = false,
                    discoveredShareInline = true,
                )
            }
        }
    }

    /** The first setup screen could not present the offer (the sender named no catalogues):
     *  fall back to the dialog, with its ordinary "use the internet" answer. */
    fun presentDiscoveredShareAsDialog() {
        _state.update { state ->
            if (state.pendingDiscoveredShare == null || !state.discoveredShareInline) state
            else state.copy(discoveredShareInline = false, pendingDiscoveredShareFallsBackOnline = true)
        }
    }

    @Volatile private var onboardingShareProbe: kotlinx.coroutines.Job? = null

    /** Set when the receiver chose the internet over an inline offer: do not find and offer
     *  the same sender again a moment later. */
    @Volatile private var initialShareDeclined = false

    fun startInitialSyncIfNeeded() {
        val current = _state.value
        if (current.alreadyImported || current.isSyncing || current.pendingDiscoveredShare != null) return
        if (initialShareDeclined) {
            startInitialOnlineFallback()
            return
        }
        // Discovery is only a probe at this point. Do not advertise a nearby
        // transfer in the UI until a valid peer manifest has actually been
        // found; on an ordinary fresh install this probe simply falls through
        // to the online catalogue sync.
        if (!claimSyncSlot(ImportStep.CheckingUpdate)) return

        scope.launch {
            val found = runCatching { discoverInitialShare() }
                .onFailure { Log.w(TAG, "Local-share onboarding discovery failed", it) }
                .getOrNull()
            if (found == null) {
                _state.update {
                    it.copy(
                        isSyncing = false,
                        importStep = null,
                        localShareInProgress = false,
                        localShareBoardSteps = emptyMap(),
                    )
                }
                startInitialOnlineFallback()
                return@launch
            }
            // Discovery proves only that a peer answered on this LAN. It is
            // not user consent to transfer or parse that peer's artifacts.
            // Release the probe slot and stage the exact manifest/network;
            // confirmation below reclaims the slot atomically.
            _state.update { currentState ->
                currentState.copy(
                    isSyncing = false,
                    importStep = null,
                    localShareInProgress = false,
                    localShareBoardSteps = emptyMap(),
                    pendingDiscoveredShare = found,
                    pendingDiscoveredShareFallsBackOnline = true,
                )
            }
        }
    }

    private fun startInitialOnlineFallback() {
        initialOnlineFallback?.invoke(this) ?: startApiSync(queueWhenOffline = true)
    }

    /** Accept the exact peer/session the user saw. Consuming the offer and
     * claiming the sync slot happen in one StateFlow update, so another sync
     * cannot slip between those decisions. */
    /**
     * @param shareBrands the sender's catalogues the receiver wants; null takes the default
     *   (see [resolveShareBrands]). Everything else in the snapshot is cut before the import.
     * @param onlineBrands families the sender does not have, to be fetched the ordinary way
     *   once the share has finished.
     */
    fun confirmDiscoveredShare(
        shareBrands: Set<BoardBrand>? = null,
        onlineBrands: Set<BoardBrand> = emptySet(),
    ) {
        chosenShareBrands = shareBrands
        var claimed: LocalShareDiscovery.Found? = null
        _state.update { current ->
            val found = current.pendingDiscoveredShare
            if (found == null || current.isSyncing) {
                current
            } else {
                claimed = found
                current.copy(
                    isSyncing = true,
                    syncComplete = false,
                    errorMessage = null,
                    importStep = ImportStep.FetchingManifest,
                    localShareInProgress = true,
                    localShareOffered = found.manifest.declaredCatalogues,
                    localShareBoardSteps = sharedBoardBrands(found.manifest)
                        .filter { shareBrands == null || it in shareBrands }
                        .associateWith { ImportStep.FetchingManifest },
                    auroraSteps = emptyMap(),
                    syncGeneration = current.syncGeneration + 1,
                    pendingDiscoveredShare = null,
                    pendingDiscoveredShareFallsBackOnline = false,
                    discoveredShareInline = false,
                )
            }
        }
        val found = claimed ?: return
        holdLocalTransferInForeground()
        scope.launch {
            if (shareBrands != null) {
                // The dialog showed every family — the sender's and the rest — so what was
                // ticked there IS the download selection from now on.
                userPreferences.setBoardDownloadBrands(shareBrands + onlineBrands)
            }
            try {
                initialShareRunner?.invoke(found) ?: runOfflineShare(
                        network = found.network,
                        baseUrl = found.baseUrl,
                        initialManifest = found.manifest,
                        releaseNetwork = {},
                    )
            } catch (error: Exception) {
                failOfflineShare(error)
            }
        }
    }

    /** Onboarding decline continues with the ordinary Internet catalogue;
     * dismissing an explicit landing-page request is only cancellation. */
    fun dismissDiscoveredShare() {
        var fallBackOnline = false
        _state.update { current ->
            if (current.pendingDiscoveredShare == null) current
            else {
                fallBackOnline = current.pendingDiscoveredShareFallsBackOnline
                if (current.discoveredShareInline) initialShareDeclined = true
                current.copy(
                    pendingDiscoveredShare = null,
                    pendingDiscoveredShareFallsBackOnline = false,
                    discoveredShareInline = false,
                )
            }
        }
        if (fallBackOnline) startInitialOnlineFallback()
    }

    /**
     * A selection changed while the share is still on its way: the boards taken from the
     * sender follow the new choice as long as the snapshot has not been read yet.
     */
    fun updateShareSelection(selected: Set<BoardBrand>) {
        val state = _state.value
        if (!state.localShareSelectionEditable) return
        val offered = catalogueBrands(state.localShareOffered, LocalShareProtocol.VERSION_V2)
        val share = offered.filter { it in selected }.toSet()
        chosenShareBrands = share
        _state.update { s ->
            s.copy(localShareBoardSteps = share.associateWith { s.importStep ?: ImportStep.FetchingManifest })
        }
    }

    /** What the receiver ticked in the share dialog; null on the lanes that show no choice. */
    @Volatile private var chosenShareBrands: Set<BoardBrand>? = null

    /**
     * Which of the sender's families to keep.
     *
     * The dialog's choice wins. Without one — a QR invitation is accepted before the manifest
     * is known — an existing download selection decides, because somebody who set up for
     * Kilter only did not ask for the sender's MoonBoard. If that leaves nothing, or there is
     * no selection yet, the whole share is taken: better everything than an empty import.
     */
    private suspend fun resolveShareBrands(offered: List<BoardBrand>): List<BoardBrand> {
        chosenShareBrands?.let { chosen -> return offered.filter { it in chosen }.ifEmpty { offered } }
        if (!userPreferences.hasBoardDownloadSelection()) return offered
        val saved = userPreferences.boardDownloadBrands.first()
        return offered.filter { it in saved }.ifEmpty { offered }
    }

    /**
     * The board families a share carries, from what its manifest declares — the snapshot's
     * contents once it is ready, the sender's live catalogues while it is still preparing.
     * A current sender declares only families it holds catalogue climbs of; a v1 artifact
     * carries no Quantum. Nothing is assumed for a sender that declares nothing:
     * the transfer summary shows its progress, and no board row claims a board it may not
     * contain. (Every family used to be listed then — eight rows "wird vorbereitet" for a
     * share of one board.)
     */
    private fun sharedBoardBrands(manifest: LocalShareProtocol.Manifest): List<BoardBrand> =
        catalogueBrands(manifest.declaredCatalogues, manifest.protocolVersion)

    private fun catalogueBrands(
        catalogues: List<LocalShareProtocol.BoardCatalogue>,
        protocolVersion: Int,
    ): List<BoardBrand> =
        catalogues
            .filter { it.climbCount > 0 }
            .mapNotNull { BoardBrand.fromWireOrNull(it.boardBrand) }
            .filter { it.isInteractive && (protocolVersion == LocalShareProtocol.VERSION_V2 || it != BoardBrand.QUANTUM) }
            // Shiny Wall is declared only next to its own artifact (parseManifest).
            .filter { protocolVersion == LocalShareProtocol.VERSION_V2 || it.wireValue !in LocalShareSchema.NON_SHAREABLE_BRANDS }
            .distinct()

    private fun updateLocalShareProgress(step: ImportStep, brands: List<BoardBrand>) {
        _state.update {
            it.copy(
                importStep = step,
                localShareInProgress = true,
                localShareBoardSteps = brands.associateWith { step },
            )
        }
    }

    private fun completedLocalShareSteps(brands: List<BoardBrand>): Map<BoardBrand, ImportStep> {
        val counts = boardRepository.getClimbCountsByBrand()
        return brands.associateWith { brand ->
            ImportStep.Done(
                climbs = (counts[brand.wireValue] ?: 0L)
                    .coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                stats = 0,
                placements = 0,
            )
        }
    }

    /**
     * Record that catalogue contents changed (FEAT-049 §3.7): a chunk was
     * committed, or catalogue rows were deleted.
     *
     * Called at the commit/delete points of every catalogue lane, not only
     * MoonBoard's: "the catalogue changed" is what the counter claims, and a
     * consumer that only cares about MoonBoard re-asks its own cheap question
     * one extra time rather than being told a different lie. Additive to those
     * lanes — nothing in the Kilter or Aurora flow reads it or branches on it.
     *
     * Reviewed and kept global on purpose. A MoonBoard-scoped counter would not
     * actually be narrower: the local-share import writes whatever brands its
     * snapshot carries, and both deletion paths remove `source='kilter'` rows
     * across every brand — so MoonBoard's own consumers would still have to be
     * woken from those non-MoonBoard call sites, and the "only MoonBoard moves
     * this" rule would be false the first time someone imported a shared DB.
     * The price of staying global is that a live hold-set picker re-runs its
     * gate probe and two scoped counts on a Kilter or Aurora commit that cannot
     * have changed either. That is bounded (the picker exists only while its
     * settings screen is open) and it buys correctness in the cases above; no
     * regression has been measured from it.
     *
     * @param clearShareMemo false only for a family the board snapshot never carries
     *   (Shiny Wall, [LocalShareSchema.NON_SHAREABLE_BRANDS]): its import changes nothing
     *   a remembered snapshot holds, and clearing the memo there made every later share
     *   from the same sender send the whole board database again.
     */
    private suspend fun bumpCatalogueRevision(clearShareMemo: Boolean = true) {
        _state.update { it.copy(catalogueRevision = it.catalogueRevision + 1) }
        // The remembered peer snapshot is a valid no-download gate only while
        // the catalogue has not changed through any other path.
        if (clearShareMemo) userPreferences.setLastLocalShareSnapshotSha256(null)
    }

    private fun isStale(lastSync: String?, interval: SyncInterval): Boolean {
        if (lastSync == null) return true
        return try {
            val last = LocalDateTime.parse(lastSync).toInstant(TimeZone.currentSystemDefault())
            val hours = (Clock.System.now() - last).inWholeHours
            when (interval) {
                SyncInterval.DAILY -> hours >= 24
                SyncInterval.WEEKLY -> hours >= 168
                SyncInterval.MANUAL -> false
            }
        } catch (e: Exception) { Log.w(TAG, "Stale check failed", e); false }
    }

    /**
     * Stage a local-share import URL for user confirmation.
     *
     * The deep-link handler (cruxcoach://import-board-db) calls this after
     * MainActivity.isAllowedLocalImportUrl has validated the URL is on an
     * RFC1918 / loopback range. The actual download only starts once the
     * user taps confirm on the dialog shown by BoardSyncScreen.
     *
     * The tap on the hotspot's landing page happens in a browser whose
     * contents are controlled by whoever runs the AP — so that tap is not
     * a trustworthy consent signal. The in-app dialog is the real consent
     * moment: it runs in CruxCoach's own UI and shows the source host so
     * the user can refuse an unexpected import.
     */
    fun stageLocalImport(url: String) {
        if (_state.value.isSyncing) return
        _state.update { it.copy(pendingLocalImportUrl = url) }
    }

    fun stageOfflineShare(invitation: LocalShareProtocol.Invitation) {
        synchronized(offlineShareConsentLock) {
            val current = _state.value
            if (current.isSyncing || current.pendingOfflineShare != null) return
            _state.update { state ->
                if (state.isSyncing || state.pendingOfflineShare != null) state
                else state.copy(pendingOfflineShare = invitation)
            }
        }
    }

    /**
     * The browser landing page carries no hotspot credential. It can only
     * name the exact private origin on the Wi-Fi the device already joined.
     * Probe that origin through Wi-Fi, then stage the same authenticated-by-
     * user (not by peer) manifest dialog used by onboarding. Existing installs
     * are intentionally eligible; dismissing this explicit request is cancel,
     * never permission to start an unrelated Internet sync.
     */
    fun stageConnectedShare(invitation: LocalShareProtocol.ConnectedInvitation) {
        val current = _state.value
        if (current.pendingDiscoveredShare != null || current.pendingOfflineShare != null) return
        if (!claimSyncSlot(ImportStep.CheckingUpdate, localShare = true)) return

        scope.launch {
            val found = runCatching { discoverConnectedShare(invitation.baseUrl) }
                .onFailure { Log.w(TAG, "Connected local-share probe failed", it) }
                .getOrNull()
            if (found == null) {
                failOfflineShare(java.io.IOException("Connected local share unavailable"))
                return@launch
            }
            _state.update { state ->
                state.copy(
                    isSyncing = false,
                    importStep = null,
                    localShareInProgress = false,
                    localShareBoardSteps = emptyMap(),
                    pendingDiscoveredShare = found,
                    pendingDiscoveredShareFallsBackOnline = false,
                )
            }
        }
    }

    fun confirmOfflineShare(approved: LocalShareProtocol.Invitation) {
        synchronized(offlineShareConsentLock) {
            val current = _state.value
            if (current.isSyncing || current.pendingOfflineShare != approved) return
            _state.update { state ->
                if (!state.isSyncing && state.pendingOfflineShare == approved) {
                    state.copy(pendingOfflineShare = null)
                } else {
                    state
                }
            }
            if (_state.value.pendingOfflineShare == approved) return
            performOfflineShare(approved)
        }
    }

    fun dismissOfflineShare() {
        synchronized(offlineShareConsentLock) {
            _state.update { it.copy(pendingOfflineShare = null) }
        }
    }

    fun dismissLocalShareUpdate() {
        _state.update { it.copy(localShareUpdate = null) }
    }

    fun confirmLocalImport() {
        val url = _state.value.pendingLocalImportUrl ?: return
        _state.update { it.copy(pendingLocalImportUrl = null) }
        performLocalImport(url)
    }

    fun dismissLocalImport() {
        _state.update { it.copy(pendingLocalImportUrl = null) }
    }

    private var selectedSyncFollowUp: Job? = null

    /** Confirmed additions share one follow-up using the latest saved selection.
     * The application owns this job, so leaving setup does not cancel it. */
    @Synchronized
    fun startSelectedSyncAfterCurrent() {
        if (selectedSyncFollowUp?.isActive == true) return
        selectedSyncFollowUp = scope.safeLaunch(TAG) {
            _state.first { !it.isSyncing }
            if (userPreferences.boardDownloadBrands.first().isNotEmpty()) {
                startApiSync(queueWhenOffline = true)
            }
        }
    }

    fun startApiSync(bypassWifi: Boolean = false, queueWhenOffline: Boolean = false) {
        Log.d(TAG, "startApiSync() called, isSyncing=${_state.value.isSyncing}, bypassWifi=$bypassWifi")
        if (_state.value.isSyncing) return

        // Before connectivity: a revoked INTERNET permission (GrapheneOS makes
        // it revocable) leaves every connectivity check green while our own
        // sockets are refused, so the sync would start and fail on every
        // download with nothing to point at.
        if (!isNetworkPermissionGranted(appContext)) {
            Log.w(TAG, "startApiSync: no INTERNET permission for this app")
            _state.update {
                it.copy(errorMessage = appContext.getString(R.string.board_sync_no_network_permission))
            }
            return
        }

        checkNetwork()
        Log.d(TAG, "network=${_state.value.networkAvailable}, wifi=${_state.value.wifiConnected}")
        if (!_state.value.networkAvailable) {
            if (queueWhenOffline) {
                BoardSyncWorker.enqueueExpedited(appContext, allowMetered = false)
                _state.update {
                    it.copy(
                        showNetworkDialog = false,
                        waitingForUnmeteredNetwork = true,
                        errorMessage = null,
                    )
                }
            } else {
                _state.update { it.copy(showNetworkDialog = true) }
            }
            return
        }
        // Not on WiFi: no hard block anymore — ask instead. The consent dialog
        // warns about the ~85 MB mobile-data download; its confirm re-enters
        // via confirmMeteredSync() with bypassWifi=true (the same path the
        // explicit per-board Kilter reload from the sync-status list already
        // uses). Background auto-sync (syncIfStale / periodic worker /
        // missing-catalogue autoload) never reaches this prompt — WiFi-only.
        if (!bypassWifi && !_state.value.wifiConnected) {
            queueAfterMeteredDismiss = queueWhenOffline
            _state.update { it.copy(showMeteredConfirmDialog = true) }
            return
        }

        // Execute under a foreground-service worker so the sync
        // survives the app being backgrounded mid-download.
        BoardSyncWorker.enqueueExpedited(appContext, allowMetered = bypassWifi)
        watchForSilentDeferral()
    }

    /**
     * Says something when the system keeps a requested sync waiting.
     *
     * Handing work to WorkManager can end in nothing happening at all — Doze,
     * an aggressive battery-optimisation setting, an exhausted expedited quota
     * — and the app has no callback for "the platform has not run this yet".
     * A tap that produces no sync, no progress and no error reads as a dead
     * button, which is exactly how this surfaced in the field. If the worker
     * has not taken over within a few seconds, say so.
     */
    private fun watchForSilentDeferral() {
        deferralWatchdog?.cancel()
        // A delta sync can be done inside the grace period, and "finished"
        // looks exactly like "never started" from isSyncing alone — so the
        // completion stamp is what tells them apart.
        val completedBefore = _state.value.lastSyncCompletedAtMillis
        deferralWatchdog = scope.launch {
            delay(SYNC_START_GRACE_MS)
            if (!_state.value.isSyncing &&
                _state.value.lastSyncCompletedAtMillis == completedBefore &&
                _state.value.errorMessage == null
            ) {
                // Offline the worker is only waiting for a network, and the
                // page already says "No network available". Blaming battery
                // optimisation sent people into system settings for nothing.
                if (!isNetworkAvailable(appContext)) {
                    Log.i(TAG, "sync waits for a network — not a system deferral")
                    return@launch
                }
                Log.w(TAG, "sync did not start within ${SYNC_START_GRACE_MS}ms — deferred by the system")
                _state.update {
                    it.copy(errorMessage = appContext.getString(R.string.board_sync_deferred))
                }
            }
        }
    }

    /**
     * Starts a Blossom-based sync: fetches manifest, downloads changed chunks,
     * decompresses, and imports into the board database.
     */
    private fun startBlossomSync(requestedBoard: BoardBrand? = null) {
        // Atomic check-and-claim: only the caller that flips isSyncing
        // from false to true is allowed to proceed.
        if (!claimSyncSlot(ImportStep.FetchingManifest)) return

        scope.launch {
            try {
                // Snapshot once: a settings change applies to the next run,
                // including optional media, never to half of an in-flight run.
                val awaitingFirstChoice = !userPreferences.hasBoardDownloadSelection() &&
                    !importer.isImported() && !userPreferences.isOnboardingCompleted()
                val savedSelection = if (awaitingFirstChoice) emptySet()
                    else userPreferences.boardDownloadBrands.first()
                // A queued single-board request must honor a later exclusion or
                // deletion; opting in happens at the explicit UI action, not here.
                val selectedBrands = if (requestedBoard != null) {
                    savedSelection.intersect(setOf(requestedBoard))
                } else savedSelection
                val catalogueChanged = performBlossomSync(selectedBrands, recordFullSync = requestedBoard == null)
                // Refresh SQLite query-planner stats now the catalogue may
                // have grown substantially (Kilter + MoonBoard imports both
                // skip ANALYZE inline to keep the "finalizing" phase short).
                // Runs detached, after performBlossomSync already signalled
                // syncComplete, so it never extends the visible sync.
                if (catalogueChanged) {
                    runCatching { withBackgroundThreadPriority { importer.analyzeDatabase() } }
                        .onFailure { Log.w(TAG, "Post-sync ANALYZE failed", it) }
                }
                // Optional media starts only after every catalogue writer and
                // planner maintenance have released the database. Starting it
                // from the MoonBoard step made its short replacement writer
                // contend with later board imports/ANALYZE and could stall
                // first-browse queries even though the visible sync was done.
                for (board in boardRepository.getClimbCountsByBrand().filter { (wire, count) ->
                    count > 0 && BoardBrand.fromWireOrNull(wire) in selectedBrands
                }.keys) {
                    // A deletion queued behind this catalogue run takes priority
                    // over optional media for data that is about to be removed.
                    if (_boardDataDeletion.value.running) break
                    if (BoardBrand.fromWireOrNull(board) !in userPreferences.boardDownloadBrands.first()) continue
                    val mediaAvailable = boardBetaMediaSync?.sync(board, forceImport = catalogueChanged) == true
                    if (board == "moonboard" && !mediaAvailable && _state.value.moonBoardError == null) {
                        moonBoardBetaSync?.sync()
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Blossom sync failed", e)
                // Distinguish network failures (where the "prüfe Internet"
                // hint is actually useful) from local-side import errors
                // (SQLite, parsing, disk) where it's misleading.
                val isNetworkError = e is java.net.UnknownHostException ||
                    e is java.net.ConnectException ||
                    e is java.net.SocketTimeoutException ||
                    (e is java.io.IOException && e !is java.io.FileNotFoundException)
                // Localized (en/de) + no raw exception text in the UI: the
                // ErrorCard renders this verbatim, so a hardcoded German string
                // or an interpolated e.message (SQLite/IO text, cache paths)
                // would leak to every user. The raw exception is logged above.
                val msg = when {
                    isNetworkError && !importer.isImported() ->
                        appContext.getString(R.string.board_sync_error_download)
                    isNetworkError ->
                        appContext.getString(R.string.board_sync_error_update_offline)
                    !importer.isImported() ->
                        appContext.getString(R.string.board_sync_error_import)
                    else ->
                        appContext.getString(R.string.board_sync_error_update_failed)
                }
                _state.update { it.copy(
                    isSyncing = false,
                    importStep = null,
                    errorMessage = msg
                ) }
            }
        }
    }

    private suspend fun performBlossomSync(
        selectedBrands: Set<BoardBrand>,
        recordFullSync: Boolean,
    ): Boolean {
        val activeBrand = BoardBrand.fromWire(userPreferences.boardBrand.first())
        _state.update { it.copy(importStep = null, kilterSyncing = false, moonBoardStep = null, moonBoardError = null,
            auroraSteps = emptyMap(), auroraErrors = emptyMap()) }
        var changed = false
        var othersChanged = false
        for (brand in catalogueSyncOrder(activeBrand, selectedBrands)) {
            if (brand == BoardBrand.KILTER) {
                _state.update { it.copy(kilterSyncing = true) }
                try {
                    if (syncKilterCatalogue()) changed = true
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Kilter catalogue download failed", e)
                    val message = appContext.getString(R.string.board_sync_error_download)
                    _state.update { it.copy(importStep = null, errorMessage = message,
                        auroraErrors = it.auroraErrors + (BoardBrand.KILTER to message)) }
                }
            } else if (syncCatalogue(brand)) othersChanged = true
        }
        // Kilter's import refreshes the logbook itself; once for all the others.
        if (othersChanged) {
            changed = true
            withBackgroundThreadPriority { refreshDenormalizedData() }
        }
        val failed = _state.value.errorMessage != null || _state.value.boardErrors.isNotEmpty()
        val timestamp = if (recordFullSync && selectedBrands.isNotEmpty() && !failed) DateTimeUtil.nowIso()
            else userPreferences.lastSyncTimestamp.first()
        userPreferences.setLastSyncTimestamp(timestamp)
        _state.update { it.copy(
            isSyncing = false,
            syncComplete = selectedBrands.isNotEmpty() && !failed,
            alreadyImported = importer.isImported(),
            lastSyncTimestamp = timestamp,
            errorMessage = if (failed) _state.value.errorMessage
                ?: appContext.getString(R.string.board_sync_error_download) else null,
            importStep = null,
            kilterSyncing = false,
            lastSyncCompletedAtMillis = System.currentTimeMillis(),
        ) }
        return changed
    }

    private suspend fun syncKilterCatalogue(): Boolean {
        _state.update { it.copy(importStep = ImportStep.FetchingManifest) }
        Log.d(TAG, "Fetching Blossom manifest...")
        val manifest = blossomSyncManager.fetchManifest()
        val manifestAcceptable = blossomSyncManager.canApplyManifest(manifest)
        if (manifestAcceptable) {
            // Persist manifest timestamp so CommunityClimbSubscriber can seed
            // its cursor on first run — avoids pulling the entire historical
            // Nostr tail when the cron has already merged it into the blob.
            // A rejected rollback must not move this separate cursor seed.
            userPreferences.setBlossomManifestCreatedAt(manifest.createdAt)
        }
        Log.d(TAG, "Manifest fetched: ${manifest.chunks.size} chunks")

        // 2. Determine which chunks need downloading
        val chunksToDownload = if (manifestAcceptable) {
            blossomSyncManager.getChangedChunks(
                manifest,
                requiredImportVersion = BlossomSyncManager.BETA_IMPORT_VERSION,
                requiresImportVersion = { BlossomSyncManager.isBetaChunk(it) },
            )
        } else {
            emptyList()
        }
        if (chunksToDownload.isEmpty()) {
            if (manifestAcceptable) {
                // Existing installs seed the new per-track watermark without
                // re-downloading chunks whose hashes already match.
                blossomSyncManager.saveAcceptedManifestTimestamp(manifest)
            }
            Log.d(TAG, "All Kilter Blossom chunks are up to date")
            // Kilter catalogue unchanged — mark its checklist section
            // complete so the MoonBoard section is the only one still
            // showing progress while it re-checks.
            _state.update { it.copy(importStep = ImportStep.Done(
                (boardRepository.getClimbCountsByBrand()["kilter"] ?: 0L).toInt(),
                boardRepository.getStatCount().toInt(),
                0,
            )) }
            return false
        }

        // 3. Download and decompress changed chunks (semaphore-bounded parallel).
        //    Chunked-batch + awaitAll() would stall each wave on its slowest
        //    download; a semaphore keeps PARALLEL_DOWNLOADS workers busy with
        //    whichever chunk is next in line.
        val chunkFiles = mutableMapOf<String, File>()
        // Chunks whose every mirror failed this pass. Recorded (not thrown) so a
        // single unreachable chunk can no longer sink the entire Kilter sync — we
        // import the chunks that DID arrive, save only their hashes, and let the
        // next sync re-fetch just the missing ones via getChangedChunks.
        val failedChunks = mutableListOf<String>()
        try {
            val totalAllBytes = chunksToDownload.sumOf { it.size }
            val completedBytes = AtomicLong(0)
            val permits = Semaphore(PARALLEL_DOWNLOADS)

            coroutineScope {
                chunksToDownload.mapIndexed { idx, chunk ->
                    async {
                        permits.withPermit {
                            val outputFile = File(appContext.cacheDir, "blossom_${chunk.name}.sqlite3")
                            try {
                                blossomSyncManager.downloadAndDecompressChunk(
                                    chunk = chunk,
                                    outputFile = outputFile,
                                    onProgress = { bytesRead, totalBytes ->
                                        val cumulative = completedBytes.get() + bytesRead
                                        _state.update { it.copy(
                                            importStep = ImportStep.DownloadChunk(
                                                chunkName = chunk.name,
                                                chunkIndex = idx,
                                                totalChunks = chunksToDownload.size,
                                                bytesRead = bytesRead,
                                                totalBytes = totalBytes,
                                                cumulativeBytesRead = cumulative,
                                                cumulativeTotalBytes = totalAllBytes
                                            )
                                        ) }
                                    }
                                )
                                synchronized(chunkFiles) {
                                    chunkFiles[chunk.name] = outputFile
                                }
                                Log.d(TAG, "Chunk ${chunk.name} downloaded+decompressed: ${outputFile.length()} bytes")
                            } catch (e: Exception) {
                                // Every mirror for this chunk failed (downloadAndVerifyChunk
                                // already retried all mirrors twice). Drop the partial temp
                                // file and record the miss instead of propagating — one bad
                                // chunk must not abort the whole sync and throw away the
                                // ~200-chunk download. Its hash stays unsaved so the next
                                // sync re-fetches only this chunk.
                                outputFile.delete()
                                synchronized(failedChunks) { failedChunks.add(chunk.name) }
                                Log.w(TAG, "Chunk ${chunk.name} failed all mirrors — skipping this pass", e)
                            } finally {
                                // Advance the cumulative counter regardless so the progress
                                // bar still reaches 100% when some chunks were skipped.
                                completedBytes.addAndGet(chunk.size)
                            }
                        }
                    }
                }.awaitAll()
            }

            if (chunkFiles.isEmpty()) {
                // Every chunk failed every mirror — a real failure, not partial
                // progress. Throw so the run is marked failed and BoardSyncWorker
                // retries, instead of importing nothing and marking the sync
                // complete (which on a fresh install would leave an empty catalogue
                // flagged as "already imported").
                throw BlossomSyncException(
                    "Kilter sync failed: all ${chunksToDownload.size} chunk(s) failed every mirror"
                )
            }

            // 4. Group chunks by type and import
            // v2 manifests have type field; v1 fallback uses name matching
            val metaFiles = mutableListOf<File>()
            val climbFiles = mutableListOf<File>()
            val statFiles = mutableListOf<File>()
            val locationFiles = mutableListOf<File>()
            val betaFiles = mutableListOf<File>()
            for (chunk in chunksToDownload) {
                val file = chunkFiles[chunk.name] ?: continue
                val resolvedType = chunk.type.takeIf { it != "unknown" && it.isNotEmpty() } ?: inferType(chunk.name)
                when (resolvedType) {
                    "meta" -> metaFiles.add(file)
                    "climbs" -> climbFiles.add(file)
                    "stats" -> statFiles.add(file)
                    "locations" -> locationFiles.add(file)
                    "beta" -> betaFiles.add(file)
                }
            }

            Log.d(TAG, "Importing chunks: meta=${metaFiles.size}, climbs=${climbFiles.size}, stats=${statFiles.size}, locations=${locationFiles.size}, beta=${betaFiles.size}")
            var kilterDone: ImportStep.Done? = null
            retryBoardImport {
                withBackgroundThreadPriority {
                    importer.importFromChunks(
                        metaDbFiles = metaFiles,
                        climbsDbFiles = climbFiles,
                        statsDbFiles = statFiles,
                        locationsDbFiles = locationFiles,
                        betaDbFiles = betaFiles,
                        onProgress = { step ->
                            if (step is ImportStep.Done) kilterDone = step
                            _state.update { it.copy(importStep = step) }
                        }
                    )
                }
            }
            Log.d(TAG, "Import completed successfully")
            bumpCatalogueRevision()

            // 5. Refresh denormalized data in SecureDB. UI is already showing
            // Finalizing from the importer's index-rebuild callback, so we
            // just keep that state.
            _state.update { it.copy(
                importStep = com.cruxcoach.android.data.BoardDatabaseImporter.ImportStep.Finalizing
            ) }
            refreshDenormalizedData()

            if (failedChunks.isNotEmpty()) {
                // Partial success: the imported chunks + their saved hashes are
                // durable, but the sync must report the incomplete download (the user sees the
                // data that arrived). getChangedChunks will re-report the skipped
                // chunks on the next sync and the catalogue converges — no full
                // re-download, no hard failure.
                val message = appContext.getString(R.string.board_sync_error_download)
                _state.update { it.copy(errorMessage = message,
                    auroraErrors = it.auroraErrors + (BoardBrand.KILTER to message)) }
                chunksToDownload.forEach { chunk ->
                    if (chunkFiles.containsKey(chunk.name)) {
                        blossomSyncManager.saveChunkHash(
                            chunk.name, chunk.sha256,
                            importVersion = if (BlossomSyncManager.isBetaChunk(chunk)) {
                                BlossomSyncManager.BETA_IMPORT_VERSION
                            } else null,
                        )
                    }
                }
                Log.w(
                    TAG,
                    "Kilter sync imported ${chunkFiles.size}/${chunksToDownload.size} chunks; " +
                        "${failedChunks.size} failed all mirrors, will retry next sync: " +
                        failedChunks.take(8).joinToString()
                )
            } else {
                // Persist all hashes and advance their manifest watermark in
                // one preferences edit only after every changed chunk imported.
                // A partial run above remains resumable from the same manifest.
                blossomSyncManager.saveCompletedManifest(
                    manifest, chunksToDownload, BlossomSyncManager.BETA_IMPORT_VERSION,
                )
            }

            // 7. MoonBoard catalogue — synced as part of the board-data sync.
            //    Mark the Kilter section complete first so the card shows
            //    Kilter done + MoonBoard in progress as two distinct sections.
            _state.update { it.copy(
                importStep = kilterDone ?: ImportStep.Done(
                    (boardRepository.getClimbCountsByBrand()["kilter"] ?: 0L).toInt(),
                    boardRepository.getStatCount().toInt(),
                    0,
                )
            ) }
            return true
        } finally {
            chunkFiles.values.forEach { it.delete() }
        }
    }

    /**
     * Sync the MoonBoard catalogue as part of the board-data sync (FEAT-027).
     * Idempotent — when the published MoonBoard manifest is unchanged it
     * short-circuits to AlreadyCurrent, so periodic re-checks are cheap.
     * Progress is forwarded to [BoardSyncState.moonBoardStep] so the
     * MoonBoard download shows as its own section in the sync card,
     * separate from the Kilter [BoardSyncState.importStep]. Failures are
     * logged + surfaced via [BoardSyncState.moonBoardError] — a MoonBoard
     * hiccup must never fail the Kilter board sync.
     */
    private suspend fun syncMoonBoardCatalogue(): Boolean {
        return try {
            when (val result = moonBoardCatalogueSync.sync(
                onProgress = { step -> _state.update { it.copy(moonBoardStep = step) } }
            )) {
                is MoonBoardCatalogueSync.Result.AlreadyCurrent -> {
                    Log.d(TAG, "MoonBoard catalogue already current")
                    moonBoardCsvImporter?.finalizePendingIfCatalogueReady(catalogueReady = true)
                    // No import ran — mark the section complete anyway so
                    // the user sees the MoonBoard catalogue is accounted for.
                    _state.update { it.copy(moonBoardStep = ImportStep.Done(0, 0, 0)) }
                    false
                }
                is MoonBoardCatalogueSync.Result.Imported -> {
                    Log.i(TAG, "MoonBoard catalogue imported (total catalogue climbs=${result.climbCount})")
                    moonBoardCsvImporter?.finalizePendingIfCatalogueReady(catalogueReady = true)
                    // The commit that can flip the FEAT-049 presence gate, and
                    // the moment the browser's mask cache must re-ask it. Still
                    // inside the same sync run, so syncGeneration says nothing.
                    bumpCatalogueRevision()
                    true
                }
                is MoonBoardCatalogueSync.Result.Failed -> {
                    Log.w(TAG, "MoonBoard catalogue sync failed: ${result.message}")
                    _state.update { it.copy(moonBoardStep = null, moonBoardError = result.message) }
                    false
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "MoonBoard catalogue sync threw — Kilter board sync unaffected", e)
            _state.update { it.copy(
                moonBoardStep = null,
                moonBoardError = e.message ?: e.javaClass.simpleName,
            ) }
            false
        }
    }

    private suspend fun syncCatalogue(brand: BoardBrand): Boolean {
        return when {
            brand == BoardBrand.MOONBOARD -> syncMoonBoardCatalogue()
            brand == BoardBrand.QUANTUM -> syncQuantumBoard()
            brand == BoardBrand.SHINYWALL -> syncShinyWallBoard()
            brand.usesAuroraProtocol && brand != BoardBrand.KILTER -> syncAuroraBoard(brand)
            else -> false
        }
    }

    private suspend fun syncQuantumBoard(): Boolean = try {
        when (val result = quantumCatalogueSync.sync { step -> reportBoardStep(BoardBrand.QUANTUM, step) }) {
            QuantumCatalogueSync.Result.AlreadyCurrent -> {
                reportBoardStep(BoardBrand.QUANTUM, ImportStep.Done(0, 0, 0)); false
            }
            is QuantumCatalogueSync.Result.Imported -> {
                bumpCatalogueRevision(); true
            }
            is QuantumCatalogueSync.Result.Failed -> {
                reportBoardStep(BoardBrand.QUANTUM, null)
                reportBoardError(BoardBrand.QUANTUM, result.message)
                false
            }
        }
    } catch (e: Exception) {
        Log.w(TAG, "Quantum catalogue sync threw; other boards unaffected", e)
        reportBoardStep(BoardBrand.QUANTUM, null)
        reportBoardError(BoardBrand.QUANTUM, e.message ?: e.javaClass.simpleName)
        false
    }

    private suspend fun syncShinyWallBoard(): Boolean {
        val sync = shinyWallCatalogueSync ?: return false
        return try {
            when (val result = sync.sync { step -> reportBoardStep(BoardBrand.SHINYWALL, step) }) {
                ShinyWallCatalogueSync.Result.AlreadyCurrent -> {
                    reportBoardStep(BoardBrand.SHINYWALL, ImportStep.Done(0, 0, 0)); false
                }
                is ShinyWallCatalogueSync.Result.Imported -> {
                    // Not in any board snapshot: a remembered share snapshot stays current.
                    bumpCatalogueRevision(clearShareMemo = false); true
                }
                is ShinyWallCatalogueSync.Result.Failed -> {
                    reportBoardStep(BoardBrand.SHINYWALL, null)
                    reportBoardError(BoardBrand.SHINYWALL, result.message)
                    false
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Shiny Wall catalogue sync threw; other boards unaffected", e)
            reportBoardStep(BoardBrand.SHINYWALL, null)
            reportBoardError(BoardBrand.SHINYWALL, e.message ?: e.javaClass.simpleName)
            false
        }
    }

    /**
     * Sync one specific Aurora board's catalogue — not necessarily the active
     * one, so the sync status list (FEAT-031) can load/retry any board on
     * demand. Reports into the per-board progress/error map; isolated — never
     * throws into the caller, a failure never fails the Kilter sync.
     */
    private suspend fun syncAuroraBoard(brand: BoardBrand): Boolean {
        return try {
            when (val result = auroraCatalogueSync.sync(brand) { step -> reportBoardStep(brand, step) }) {
                is AuroraCatalogueSync.Result.AlreadyCurrent -> {
                    reportBoardStep(brand, ImportStep.Done(0, 0, 0))
                    false
                }
                is AuroraCatalogueSync.Result.Imported -> {
                    Log.i(TAG, "${brand.wireValue} catalogue imported (total catalogue climbs=${result.climbCount})")
                    bumpCatalogueRevision()
                    true
                }
                is AuroraCatalogueSync.Result.Failed -> {
                    Log.w(TAG, "${brand.wireValue} catalogue sync failed: ${result.message}")
                    reportBoardStep(brand, null)
                    reportBoardError(brand, result.message)
                    false
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Aurora catalogue sync threw — Kilter board sync unaffected", e)
            reportBoardStep(brand, null)
            reportBoardError(brand, e.message ?: e.javaClass.simpleName)
            false
        }
    }

    /**
     * FEAT-031: guarantee the *active* non-Kilter board's catalogue is present,
     * independent of the Kilter manifest/staleness gate that drives the rest of
     * [syncIfStale]. Kilter has its own lane; MoonBoard + Aurora catalogues were
     * otherwise only synced when the Kilter manifest happened to change, so an
     * active board whose first download failed (transient network) stayed empty
     * indefinitely — the empty-browser symptom. Runs only when that board has
     * zero local climbs, and only on WiFi (a manual load from the status list
     * can override the WiFi gate).
     */
    private suspend fun ensureActiveBoardCatalogue() {
        val brand = BoardBrand.fromWire(userPreferences.boardBrand.first())
        if (brand !in userPreferences.boardDownloadBrands.first()) return
        if (brand == BoardBrand.KILTER) return  // Kilter handled by the main lane
        val loaded = withContext(Dispatchers.IO) {
            // Presence needs one indexed row, not totals for every loaded board.
            boardRepository.hasClimbsForBrand(brand.wireValue) &&
                (!brand.usesAuroraProtocol ||
                    (boardRepository.getDefaultProductSizeForBrand(brand.wireValue) != null &&
                        boardRepository.getAllPlacements(brand.wireValue).isNotEmpty()))
        }
        if (loaded) return
        if (!isWifiConnected(appContext)) {
            Log.d(TAG, "${brand.wireValue} catalogue missing but no WiFi — deferring to manual load")
            return
        }
        Log.i(TAG, "Active board ${brand.wireValue} has no catalogue — auto-loading")
        if (!claimSyncSlot(ImportStep.FetchingManifest)) return
        // Board-specific load: clear the Kilter importStep the slot-claim set so
        // only this board's row shows progress (not a phantom Kilter row).
        _state.update { it.copy(importStep = null) }
        var imported = false
        try {
            imported = when (brand) {
                BoardBrand.MOONBOARD -> syncMoonBoardCatalogue()
                BoardBrand.QUANTUM -> syncQuantumBoard()
                BoardBrand.SHINYWALL -> syncShinyWallBoard()
                else -> syncAuroraBoard(brand)
            }
            if (imported) withBackgroundThreadPriority { refreshDenormalizedData() }
        } finally {
            finishSyncSlot()
        }
        // FEAT-037B: refresh planner stats for the freshly-imported single
        // board. The full Blossom sync analyzes via startBlossomSync; this
        // on-demand path otherwise left stale stats → slow first browse.
        runPostSingleBoardImportTasks(brand, imported)
    }

    /**
     * Load (or retry) a specific board's catalogue on demand from the sync
     * status list (FEAT-031), without changing the active board. Unlike the
     * auto path it's explicit user intent, so it bypasses the WiFi gate.
     * Reports into the per-board map so the row shows the same step checklist.
     */
    fun loadBoardCatalogue(brand: BoardBrand) {
        if (!brand.isInteractive) return
        // Carry the exact board through WorkManager so even a long Kilter
        // download survives backgrounding without expanding to other boards.
        scope.safeLaunch(TAG) {
            userPreferences.includeBoardDownload(brand)
            // A picker confirmation during onboarding must survive the current
            // catalogue import instead of silently dropping the new request.
            _state.first { !it.isSyncing }
            if (brand !in userPreferences.boardDownloadBrands.first()) return@safeLaunch
            BoardSyncWorker.enqueueExpedited(appContext, allowMetered = true, board = brand)
            watchForSilentDeferral()
        }
    }

    /** Release the sync slot after a board-scoped catalogue load, flipping the
     *  card back to the idle status list (the per-board Done step persists). */
    private fun finishSyncSlot() {
        _state.update { it.copy(
            isSyncing = false,
            syncComplete = true,
            alreadyImported = importer.isImported(),
            importStep = null,
            lastSyncCompletedAtMillis = System.currentTimeMillis(),
        ) }
    }

    /**
     * Run database maintenance and optional MoonBoard media after a scoped
     * catalogue load has released the visible sync slot. ANALYZE remains
     * import-gated; MoonBoard beta still checks for changes when the catalogue
     * itself was already current. Keeping both operations in one coroutine
     * guarantees that their writers cannot contend with each other.
     */
    private fun runPostSingleBoardImportTasks(brand: BoardBrand, imported: Boolean) {
        scope.safeLaunch(TAG) {
            if (imported) {
                runCatching { withBackgroundThreadPriority { importer.analyzeDatabase() } }
                    .onFailure { Log.w(TAG, "Post single-board import ANALYZE failed", it) }
            }
            val mediaAvailable = boardBetaMediaSync?.sync(brand.wireValue, forceImport = imported) == true
            if (brand == BoardBrand.MOONBOARD && !mediaAvailable) {
                moonBoardBetaSync?.sync()
            }
        }
    }

    /** Infer chunk type from name for v1 manifests without type field. */
    private fun inferType(name: String): String = when {
        name == "meta" -> "meta"
        name.startsWith("climbs") -> "climbs"
        name.startsWith("stats") -> "stats"
        name.startsWith("locations") -> "locations"
        name.startsWith("beta") -> "beta"
        else -> "unknown"
    }

    /**
     * Report an Aurora-family board's catalogue-sync progress into the shared
     * per-board state map (FEAT-031). Lets a sync triggered elsewhere (e.g. the
     * Settings board picker via AuroraCatalogueSync) surface in the same sync
     * card as the Kilter + MoonBoard streams. Pass null to clear it.
     */
    fun reportBoardStep(brand: BoardBrand, step: ImportStep?) {
        _state.update {
            it.copy(auroraSteps = if (step == null) it.auroraSteps - brand else it.auroraSteps + (brand to step))
        }
    }

    /** Report (or clear, with null) an Aurora board's non-fatal sync error. */
    fun reportBoardError(brand: BoardBrand, error: String?) {
        _state.update {
            it.copy(auroraErrors = if (error == null) it.auroraErrors - brand else it.auroraErrors + (brand to error))
        }
    }

    /** Continue the board import after PackageInstaller replaced the app. */
    private suspend fun resumePendingOfflineShareIfPossible() {
        val pending = localShareResumeStore.load() ?: return
        if (pending.requiredVersionCode > BuildConfig.VERSION_CODE.toLong()) {
            val apk = pending.apkPath?.let(::File)?.takeIf { it.isFile }
            if (apk == null) {
                localShareResumeStore.clear()
                return
            }
            _state.update {
                it.copy(
                    localShareUpdate = LocalShareUpdate(
                        apkPath = apk.absolutePath,
                        versionName = pending.apkVersionName ?: "",
                    ),
                )
            }
            return
        }

        val compressed = pending.boardPath?.let(::File)?.takeIf { it.isFile }
        val board = pending.board
        // The Shiny Wall catalogue received next to the board. Its file may be gone (the
        // system can clear the cache): the catalogue then follows over the internet.
        val shinyWall = pending.shinyWall
        val shinyWallFile = pending.shinyWallPath?.let(::File)?.takeIf { it.isFile }
        val resumeBoard = compressed != null && board != null
        if (!resumeBoard && shinyWall == null) {
            pending.apkPath?.let(::File)?.delete()
            localShareResumeStore.clear()
            return
        }
        if (!claimSyncSlot(ImportStep.Extract, localShare = true)) return
        holdLocalTransferInForeground()
        try {
            if (compressed != null && board != null) {
                importDownloadedBoard(
                    compressed, board, pending.protocolVersion,
                    offeredBrands = catalogueBrands(board.catalogues, pending.protocolVersion),
                )
            }
            // After the board, as in the share itself.
            val shinyWallImported = shinyWall != null && shinyWallFile != null &&
                importSharedShinyWallCatalogue(shinyWallFile, shinyWall)
            if (shinyWallImported) {
                val shinyWallStep = completedLocalShareSteps(listOf(BoardBrand.SHINYWALL))
                _state.update { it.copy(localShareBoardSteps = it.localShareBoardSteps + shinyWallStep) }
            } else if (shinyWall != null) {
                // Handed over but not imported (file gone or broken): as in the share itself.
                reportShinyWallNotReceived()
                loadBoardCatalogue(BoardBrand.SHINYWALL)
            }
            pending.apkPath?.let(::File)?.delete()
            localShareResumeStore.clear()
            val timestamp = DateTimeUtil.nowIso()
            if (resumeBoard) userPreferences.setLastSyncTimestamp(timestamp)
            val imported = resumeBoard || importer.isImported()
            _state.update {
                it.copy(
                    isSyncing = false,
                    syncComplete = imported,
                    alreadyImported = imported,
                    lastSyncTimestamp = if (resumeBoard) timestamp else it.lastSyncTimestamp,
                    importStep = null,
                    errorMessage = null,
                    localShareInProgress = false,
                    lastSyncCompletedAtMillis = System.currentTimeMillis(),
                )
            }
        } catch (error: Exception) {
            Log.e(TAG, "Resuming board import after local APK update failed", error)
            _state.update {
                it.copy(
                    isSyncing = false,
                    importStep = null,
                    localShareInProgress = false,
                    localShareBoardSteps = emptyMap(),
                    errorMessage = appContext.getString(R.string.board_sync_error_import),
                )
            }
        }
    }

    private suspend fun importDownloadedBoard(
        compressed: File,
        board: LocalShareProtocol.BoardArtifact,
        protocolVersion: Int,
        offeredBrands: List<BoardBrand>,
    ) {
        val brands = resolveShareBrands(offeredBrands)
        require(board.uncompressedSizeBytes in 1..MAX_LOCAL_SHARE_DB_BYTES) {
            "Shared board snapshot exceeds size limit"
        }
        if (compressed.length() != board.artifact.sizeBytes ||
            LocalShareProtocol.sha256(compressed) != board.artifact.sha256
        ) {
            throw java.io.IOException("Compressed board snapshot failed verification")
        }
        val raw = File(
            appContext.cacheDir,
            "local_board_${board.uncompressedSha256.take(16)}.sqlite3",
        )
        // Phase durations, so a slow share says where its time went (a peer snapshot is
        // ~600 MB; one quadratic statement once ran for most of an hour, like a hang).
        // Both clocks, because the phases (nanoTime) stop while the phone sleeps: their
        // difference is time the import stood still in suspend.
        val wallStarted = android.os.SystemClock.elapsedRealtime()
        val awakeStarted = android.os.SystemClock.uptimeMillis()
        var phaseStarted = System.nanoTime()
        fun phaseMillis(): Long = ((System.nanoTime() - phaseStarted) / 1_000_000).also {
            phaseStarted = System.nanoTime()
        }
        try {
            updateLocalShareProgress(ImportStep.VerifyingSnapshot, brands)
            // With its journal: SQLite must never see a stale one next to a fresh copy.
            deleteTemporaryDatabase(raw)
            LocalTransferLimits.requireSpace(appContext.cacheDir, board.uncompressedSizeBytes)
            require(board.compression == "gzip") { "Unsupported share compression" }
            ShareCompression.gunzip(
                inputFile = compressed,
                outputFile = raw,
                maxOutputBytes = board.uncompressedSizeBytes,
            ) { outputBytes ->
                updateLocalShareProgress(
                    ImportStep.Decompress(outputBytes, board.uncompressedSizeBytes),
                    brands,
                )
            }
            updateLocalShareProgress(ImportStep.VerifyingSnapshot, brands)
            if (raw.length() != board.uncompressedSizeBytes ||
                LocalShareProtocol.sha256(raw) != board.uncompressedSha256
            ) {
                throw java.io.IOException("Shared board snapshot failed verification")
            }
            // Verified first, cut second: the hash vouches for what the sender sent, and the
            // cut is ours. The import then only ever sees the chosen families.
            // Always, not only when a family was unticked: a snapshot carries whatever the
            // sender has, including a handful of rows of families it never declared — five
            // Kilter climbs next to a MoonBoard catalogue landed on a receiver that chose
            // MoonBoard alone and gave its default Kilter board a five-climb "catalogue".
            // A cut, not a gate: the importer below is the trust boundary and judges the file
            // itself. A snapshot the pruner cannot open is left for it to accept or refuse.
            val verifiedMs = phaseMillis()
            val removed = withBackgroundThreadPriority {
                runCatching { LocalShareSnapshotPruner.prune(raw, brands.toSet()) }
                    .onFailure { Log.w(TAG, "Local share snapshot not pruned", it) }
                    .getOrDefault(0L)
            }
            val prunedMs = phaseMillis()
            Log.i(TAG, "Local share cut to ${brands.map { it.wireValue }}: $removed climbs left out")
            // Families left out are what the same sender must still be able to supply later.
            // Only families this snapshot can carry count: Shiny Wall travels as its own
            // artifact, so taking it or leaving it out cuts nothing from the snapshot.
            fun inSnapshot(brand: BoardBrand) = brand.wireValue !in LocalShareSchema.NON_SHAREABLE_BRANDS
            val cutToSelection = brands.count(::inSnapshot) < offeredBrands.count(::inSnapshot)
            withBackgroundThreadPriority {
                importer.importFromLocalDb(
                    raw,
                    includeQuantum = protocolVersion == LocalShareProtocol.VERSION_V2,
                ) { step ->
                    // ImportStep.Done is emitted before the manager's own
                    // denormalized refresh and durable hash bookkeeping. Keep the
                    // visible run in Finalizing until all of that is actually done.
                    updateLocalShareProgress(
                        if (step is ImportStep.Done) ImportStep.Finalizing else step,
                        brands,
                    )
                }
            }
            val importedMs = phaseMillis()
            updateLocalShareProgress(ImportStep.Finalizing, brands)
            bumpCatalogueRevision()
            // "Already have this snapshot" is only true of a snapshot taken whole. After a cut
            // the same sender must still be able to supply the families left out this time.
            userPreferences.setLastLocalShareSnapshotSha256(
                if (cutToSelection) null else board.uncompressedSha256,
            )
            refreshDenormalizedData()
            val completedSteps = completedLocalShareSteps(brands)
            _state.update { current ->
                current.copy(
                    localShareBoardSteps = completedSteps,
                )
            }
            compressed.delete()
            val finalizedMs = phaseMillis()
            val asleepMs = ((android.os.SystemClock.elapsedRealtime() - wallStarted) -
                (android.os.SystemClock.uptimeMillis() - awakeStarted)).coerceAtLeast(0)
            Log.i(
                TAG,
                "Local share timings: verify+extract=${verifiedMs}ms prune=${prunedMs}ms " +
                    "import=${importedMs}ms finalize=${finalizedMs}ms asleep=${asleepMs}ms",
            )
            // The same detached planner refresh a Blossom sync gets once it has released
            // the sync slot. Without it a board filled by a share had no sqlite_stat1 and
            // browsed on guessed index costs until some later download ran ANALYZE.
            scope.safeLaunch(TAG) {
                runCatching { withBackgroundThreadPriority { importer.analyzeDatabase() } }
                    .onFailure { Log.w(TAG, "Post-share ANALYZE failed", it) }
            }
        } finally {
            // The pruner opened the copy read-write: an empty -journal was left each time.
            deleteTemporaryDatabase(raw)
        }
    }

    /**
     * Runs the v1 one-scan offline-share flow. The sender always advertises
     * APK + board artifacts; this receiver compares the manifest first and
     * transfers only a newer APK and/or a board snapshot it has not already
     * imported. All HTTP connections are opened on the explicitly requested
     * share Wi-Fi. Closing that scoped request immediately after the last byte
     * lets Android restore the receiver's previous Wi-Fi before decompression
     * and SQLite import begin.
     */
    private fun performOfflineShare(invitation: LocalShareProtocol.Invitation) {
        if (!claimSyncSlot(ImportStep.FetchingManifest, localShare = true)) return
        holdLocalTransferInForeground()

        scope.launch {
            try {
                val networkSession = LocalShareNetwork(appContext).connect(invitation)
                runOfflineShare(
                    network = networkSession.network,
                    baseUrl = invitation.baseUrl,
                    initialManifest = null,
                    releaseNetwork = networkSession::close,
                )
            } catch (error: Exception) {
                failOfflineShare(error)
            }
        }
    }

    private suspend fun runOfflineShare(
        network: Network,
        baseUrl: String,
        initialManifest: LocalShareProtocol.Manifest?,
        releaseNetwork: () -> Unit,
    ) {
        val client = LocalShareClient()
        var boardDownload: File? = null
        var apkDownload: File? = null
        var boardArtifact: LocalShareProtocol.BoardArtifact? = null
        var shinyWallDownload: File? = null
        var shinyWallArtifact: LocalShareProtocol.FamilyArtifact? = null
        var shinyWallCurrent = false
        // Shiny Wall chosen by this receiver and offered by the sender.
        var shinyWallWanted = false
        val receivedManifest: LocalShareProtocol.Manifest
        try {
            updateLocalShareProgress(ImportStep.FetchingManifest, emptyList())
            val firstManifest = initialManifest ?: client.fetchManifest(network, baseUrl)
            val initialBrands = resolveShareBrands(sharedBoardBrands(firstManifest))

            // The APK is the bootstrapping artifact: transfer it before any
            // 500 MB snapshot copy/VACUUM/gzip work starts on the sender.
            if (firstManifest.apkVersionCode > BuildConfig.VERSION_CODE.toLong()) {
                val safeVersion = firstManifest.apkVersionName
                    .replace(Regex("[^0-9A-Za-z._-]"), "_")
                val target = File(
                    appContext.cacheDir,
                    "local_share_update_${safeVersion}_${firstManifest.apk.sha256.take(16)}.apk",
                )
                apkDownload = client.downloadResumable(
                    network = network,
                    baseUrl = baseUrl,
                    artifact = firstManifest.apk,
                    target = target,
                    protocolVersion = firstManifest.protocolVersion,
                    expectedSessionId = firstManifest.sessionId,
                    onVerifying = {
                        updateLocalShareProgress(ImportStep.VerifyingApk, initialBrands)
                    },
                ) { downloaded, total ->
                    updateLocalShareProgress(ImportStep.DownloadApk(downloaded, total), initialBrands)
                }
            }

            receivedManifest = if (firstManifest.boardStatus == "preparing") {
                // Explicitly arm the expensive sender-side work only after the
                // APK is complete (or when no APK update was required).
                client.requestSnapshotBuild(
                    network,
                    baseUrl,
                    firstManifest.protocolVersion,
                    firstManifest.sessionId,
                )
                updateLocalShareProgress(
                    ImportStep.PreparingSnapshot,
                    initialBrands,
                )
                client.awaitReadyManifest(
                    network = network,
                    baseUrl = baseUrl,
                    timeoutMs = SNAPSHOT_WAIT_MAX_MS,
                    protocolVersion = firstManifest.protocolVersion,
                    expectedSessionId = firstManifest.sessionId,
                    onPreparing = {
                        updateLocalShareProgress(
                            ImportStep.PreparingSnapshot,
                            initialBrands,
                        )
                    },
                )
            } else firstManifest
            _state.update { it.copy(localShareOffered = receivedManifest.declaredCatalogues) }

            val offeredBoard = receivedManifest.board
            val brands = resolveShareBrands(sharedBoardBrands(receivedManifest))
            updateLocalShareProgress(ImportStep.CheckingUpdate, brands)
            val lastSnapshotHash = userPreferences.lastLocalShareSnapshotSha256.first()
            val needsBoard = offeredBoard != null &&
                offeredBoard.uncompressedSha256 != lastSnapshotHash
            if (needsBoard) {
                boardArtifact = offeredBoard
                val target = File(
                    appContext.cacheDir,
                    "local_board_${offeredBoard.artifact.sha256.take(20)}.gz",
                )
                boardDownload = client.downloadResumable(
                    network = network,
                    baseUrl = baseUrl,
                    artifact = offeredBoard.artifact,
                    target = target,
                    protocolVersion = receivedManifest.protocolVersion,
                    expectedSessionId = firstManifest.sessionId,
                    onVerifying = {
                        updateLocalShareProgress(ImportStep.VerifyingSnapshot, brands)
                    },
                ) { downloaded, total ->
                    updateLocalShareProgress(ImportStep.Download(downloaded, total), brands)
                }
            } else if (offeredBoard == null && !importer.isImported()) {
                throw java.io.IOException("Sender has no board snapshot")
            } else if (offeredBoard == null && firstManifest.boardStatus == "preparing" && apkDownload == null) {
                // It had catalogues and could not prepare them: nothing came over, so this is no success.
                throw java.io.IOException("Sender could not prepare its board snapshot")
            }

            // The Shiny Wall catalogue travels as its own artifact (never in the board
            // snapshot, see LocalShareProtocol.V2_SHINYWALL_PATH). Skipped only when this
            // phone already holds the same snapshot. While an APK update is pending it is
            // downloaded too and handed over with the board (LocalShareResumeStore): the
            // updated app imports it on its first start, as it does the board.
            val shinyWallOffer = receivedManifest.families
                .firstOrNull { it.boardBrand == BoardBrand.SHINYWALL.wireValue }
                ?.takeIf { BoardBrand.SHINYWALL in brands }
            shinyWallWanted = shinyWallOffer != null
            shinyWallCurrent = shinyWallOffer != null && shinyWallOffer.uncompressedSha256 == keptShinyWallSha256()
            if (shinyWallOffer != null && !shinyWallCurrent) {
                shinyWallArtifact = shinyWallOffer
                shinyWallDownload = try {
                    client.downloadResumable(
                        network = network,
                        baseUrl = baseUrl,
                        artifact = shinyWallOffer.artifact,
                        target = File(appContext.cacheDir, "local_shinywall_${shinyWallOffer.artifact.sha256.take(20)}.gz"),
                        protocolVersion = receivedManifest.protocolVersion,
                        expectedSessionId = firstManifest.sessionId,
                        onVerifying = { updateLocalShareProgress(ImportStep.VerifyingSnapshot, brands) },
                    ) { downloaded, total ->
                        updateLocalShareProgress(ImportStep.Download(downloaded, total), brands)
                    }
                } catch (error: kotlinx.coroutines.CancellationException) {
                    throw error
                } catch (error: Exception) {
                    // The board share stands on its own; Shiny Wall then follows online.
                    Log.w(TAG, "Shiny Wall catalogue not received from the share", error)
                    null
                }
            }

            runCatching {
                client.notifyDownloadComplete(network, baseUrl, firstManifest.sessionId)
            }
                .onFailure { Log.w(TAG, "Could not notify sender that downloads completed", it) }
        } finally {
            // The explicit one-scan path releases its scoped Wi-Fi request at
            // this exact boundary, before decompression/import. Android can
            // immediately restore the receiver's previous Wi-Fi. The fresh-
            // install discovery path did not create the connection, so its
            // callback is intentionally a no-op.
            releaseNetwork()
        }

        val downloadedApk = apkDownload
        val readyUpdate = if (downloadedApk != null) {
            when (integrityVerifier.verify(downloadedApk, receivedManifest.apk.sha256)) {
                IntegrityVerifier.Result.Ok -> LocalShareUpdate(
                    apkPath = downloadedApk.absolutePath,
                    versionName = receivedManifest.apkVersionName,
                )
                else -> {
                    downloadedApk.delete()
                    throw SecurityException("Shared APK failed integrity verification")
                }
            }
        } else {
            null
        }

        val offeredBoard = boardArtifact
        val compressedBoard = boardDownload
        val receivedShinyWall = shinyWallDownload
        val receivedShinyWallArtifact = shinyWallArtifact.takeIf { receivedShinyWall != null }
        var boardImported = false
        if (readyUpdate != null) {
            // The running (older) app must not parse a snapshot from a newer
            // schema. Persist the verified downloads; the new APK resumes the
            // local import on its first launch.
            localShareResumeStore.save(
                LocalShareResumeStore.Pending(
                    requiredVersionCode = receivedManifest.apkVersionCode,
                    protocolVersion = receivedManifest.protocolVersion,
                    apkPath = readyUpdate.apkPath,
                    apkVersionName = readyUpdate.versionName,
                    boardPath = compressedBoard?.absolutePath,
                    board = offeredBoard,
                    shinyWallPath = receivedShinyWall?.absolutePath,
                    shinyWall = receivedShinyWallArtifact,
                ),
            )
        } else if (offeredBoard != null && compressedBoard != null) {
            importDownloadedBoard(
                compressedBoard,
                offeredBoard,
                receivedManifest.protocolVersion,
                offeredBrands = sharedBoardBrands(receivedManifest),
            )
            boardImported = true
        }
        // Handed over to the updated app next to the board, see above.
        val shinyWallDeferred = readyUpdate != null && receivedShinyWallArtifact != null
        val shinyWallImported = readyUpdate == null && receivedShinyWall != null &&
            receivedShinyWallArtifact != null &&
            importSharedShinyWallCatalogue(receivedShinyWall, receivedShinyWallArtifact)
        val shinyWallMissing = !shinyWallImported && !shinyWallCurrent && !shinyWallDeferred

        val timestamp = DateTimeUtil.nowIso()
        if (boardImported) userPreferences.setLastSyncTimestamp(timestamp)
        val imported = importer.isImported()
        val terminalBoardSteps = if (readyUpdate != null && (compressedBoard != null || shinyWallDeferred)) {
            // A newer app will resume these downloaded catalogues. Do not
            // leave non-terminal spinners behind in the old process.
            emptyMap()
        } else {
            completedLocalShareSteps(
                resolveShareBrands(sharedBoardBrands(receivedManifest))
                    .filterNot { it == BoardBrand.SHINYWALL && shinyWallMissing },
            )
        }
        // The families the sender does not have follow the ordinary way, one after the
        // other, as soon as the share has released the sync slot.
        val followUps = linkedSetOf<BoardBrand>()
        if (chosenShareBrands != null) {
            val savedSelection = userPreferences.boardDownloadBrands.first()
            // A Shiny Wall catalogue the share did not deliver follows the ordinary way.
            val fromShare = sharedBoardBrands(receivedManifest).toSet() -
                setOfNotNull(BoardBrand.SHINYWALL.takeIf { shinyWallMissing })
            // Only what is still missing: a family this install already has is kept current
            // by the regular sync and needs no download of its own here.
            val present = boardRepository.getClimbCountsByBrand()
                .filterValues { it > 0 }.keys.mapNotNull { BoardBrand.fromWireOrNull(it) }.toSet()
            followUps += savedSelection - fromShare - present
        }
        // Chosen and offered, and still not here (transfer or import failed): its row says
        // so, as a failed board snapshot does, and it follows over the internet on every
        // route, a QR scan included, not only after the dialog's choice.
        if (shinyWallWanted && shinyWallMissing) {
            reportShinyWallNotReceived()
            followUps += BoardBrand.SHINYWALL
        } else if (shinyWallWanted) {
            // Here now (or handed over to the update): an earlier share's failure is over.
            reportBoardError(BoardBrand.SHINYWALL, null)
        }
        followUps.forEach(::loadBoardCatalogue)
        chosenShareBrands = null
        val networkAvailable = isNetworkAvailable(appContext)
        val wifiConnected = isWifiConnected(appContext)
        _state.update {
            it.copy(
                isSyncing = false,
                syncComplete = imported,
                alreadyImported = imported,
                lastSyncTimestamp = if (boardImported) timestamp else it.lastSyncTimestamp,
                errorMessage = null,
                importStep = null,
                localShareInProgress = false,
                localShareOffered = emptyList(),
                localShareBoardSteps = terminalBoardSteps,
                localShareUpdate = readyUpdate,
                networkAvailable = networkAvailable,
                wifiConnected = wifiConnected,
                lastSyncCompletedAtMillis = System.currentTimeMillis(),
            )
        }
        refreshNetworkAfterLocalShare()
    }

    private fun failOfflineShare(error: Throwable) {
        Log.e(TAG, "Offline share failed", error)
        chosenShareBrands = null
        _state.update {
            it.copy(
                isSyncing = false,
                importStep = null,
                localShareInProgress = false,
                localShareOffered = emptyList(),
                localShareBoardSteps = emptyMap(),
                errorMessage = appContext.getString(R.string.board_sync_error_import),
            )
        }
        refreshNetworkAfterLocalShare()
    }

    /** The Shiny Wall row of a share that was to bring it shows the failure (see [reportBoardError]). */
    private fun reportShinyWallNotReceived() {
        Log.w(TAG, "Shiny Wall catalogue chosen in a share but not received; loading it online")
        reportBoardError(BoardBrand.SHINYWALL, appContext.getString(R.string.board_sync_error_import))
    }

    /** sha256 of the Shiny Wall snapshot this phone holds, null without one. */
    private fun keptShinyWallSha256(): String? =
        ShinyWallCatalogueStore.file(appContext).takeIf { it.isFile }
            ?.let { runCatching { LocalShareProtocol.sha256(it) }.getOrNull() }

    /**
     * Verifies and imports a Shiny Wall catalogue received from a share through
     * the same importer as the Blossom chunk (variants, categories; the
     * geometry stays this APK's own), then keeps it to pass on. A peer's copy
     * is not signed: the next online sync replaces it with the published one.
     * Any failure leaves the current catalogue untouched and returns false.
     */
    private suspend fun importSharedShinyWallCatalogue(
        compressed: File,
        family: LocalShareProtocol.FamilyArtifact,
    ): Boolean {
        val raw = File(appContext.cacheDir, "local_shinywall_${family.uncompressedSha256.take(16)}.sqlite3")
        return try {
            if (compressed.length() != family.artifact.sizeBytes ||
                LocalShareProtocol.sha256(compressed) != family.artifact.sha256
            ) throw java.io.IOException("Compressed Shiny Wall catalogue failed verification")
            LocalTransferLimits.requireSpace(appContext.cacheDir, family.uncompressedSizeBytes)
            ShareCompression.gunzip(compressed, raw, maxOutputBytes = family.uncompressedSizeBytes) {}
            if (raw.length() != family.uncompressedSizeBytes ||
                LocalShareProtocol.sha256(raw) != family.uncompressedSha256
            ) throw java.io.IOException("Shiny Wall catalogue failed verification")
            withBackgroundThreadPriority { importer.importShinyWallSnapshot(raw) }
            runCatching { ShinyWallCatalogueStore.keep(appContext, raw) }
                .onFailure { Log.w(TAG, "Shared Shiny Wall snapshot not kept", it) }
            // Not in the board snapshot: the memo of the received snapshot stays true.
            bumpCatalogueRevision(clearShareMemo = false)
            refreshDenormalizedData()
            true
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w(TAG, "Shared Shiny Wall catalogue not imported", error)
            false
        } finally {
            deleteTemporaryDatabase(raw)
            compressed.delete()
        }
    }

    private fun refreshNetworkAfterLocalShare() {
        scope.launch {
            delay(LOCAL_SHARE_NETWORK_RECHECK_MS)
            checkNetwork()
        }
    }

    /**
     * Import board DB from a local URL (e.g., WiFi Direct share).
     * Downloads the full uncompressed SQLite file and imports it.
     *
     * Private because callers must go through [stageLocalImport] +
     * [confirmLocalImport] so the user sees a consent dialog before
     * untrusted bytes hit the SQLite parser.
     */
    private fun performLocalImport(url: String) {
        if (!claimSyncSlot(ImportStep.Download(0, 0))) return
        holdLocalTransferInForeground()

        scope.launch {
            val tempFile = File(appContext.cacheDir, "local_board.sqlite3")
            try {
                // Poll the sender until its scrubbed board-DB snapshot is
                // ready. The sender answers every request instantly: 200 +
                // stream once the snapshot exists, 503 + Retry-After while it
                // is still building (copy + scrub + VACUUM can take a while
                // on a slow phone). Polling instead of one long silent wait
                // means no read-timeout can ever race the snapshot build —
                // the failure mode that surfaced as "timeout". Each poll also
                // re-arms the sender's idle auto-shutdown and (on failure)
                // re-triggers the build, so transient causes heal themselves.
                val deadlineMs = System.currentTimeMillis() + SNAPSHOT_WAIT_MAX_MS
                var connectFailures = 0
                var connection: java.net.HttpURLConnection
                while (true) {
                    connection = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                    connection.connectTimeout = 10_000
                    connection.readTimeout = 60_000
                    val code = try {
                        connection.responseCode
                    } catch (e: java.io.IOException) {
                        // Connect-level hiccup (WiFi-Direct renegotiation,
                        // sender busy). A dead sender fails all retries fast.
                        connection.disconnect()
                        if (++connectFailures > CONNECT_MAX_RETRIES) throw e
                        Log.w(TAG, "Local import: connect failed (${e.message}), retry $connectFailures/$CONNECT_MAX_RETRIES")
                        kotlinx.coroutines.delay(3_000)
                        continue
                    }
                    connectFailures = 0
                    if (code == java.net.HttpURLConnection.HTTP_OK) break
                    val retryAfterSec = parseRetryAfterSeconds(connection.getHeaderField("Retry-After"))
                    connection.errorStream?.close()
                    connection.disconnect()
                    if (code != java.net.HttpURLConnection.HTTP_UNAVAILABLE ||
                        System.currentTimeMillis() >= deadlineMs
                    ) {
                        throw java.io.IOException("HTTP $code")
                    }
                    Log.i(TAG, "Local import: sender still preparing snapshot — retrying in ${retryAfterSec}s")
                    kotlinx.coroutines.delay(retryAfterSec * 1000)
                }
                val totalBytes = connection.contentLengthLong
                if (totalBytes >= 0) LocalTransferLimits.requireSize(totalBytes, LocalTransferLimits.MAX_DB_BYTES)
                LocalTransferLimits.requireSpace(appContext.cacheDir, totalBytes.coerceAtLeast(0))
                val transferStarted = System.nanoTime()
                var bytesRead = 0L
                connection.inputStream.use { input ->
                    java.io.FileOutputStream(tempFile).use { output ->
                        val buffer = ByteArray(65536)
                        var read: Int
                        while (input.read(buffer).also { read = it } != -1) {
                            LocalTransferLimits.requireTime(transferStarted)
                            LocalTransferLimits.requireSize(bytesRead + read, LocalTransferLimits.MAX_DB_BYTES)
                            if (bytesRead % (4 * 1024 * 1024) < buffer.size) {
                                LocalTransferLimits.requireSpace(appContext.cacheDir, read.toLong())
                            }
                            output.write(buffer, 0, read)
                            bytesRead += read
                            _state.update { it.copy(
                                importStep = ImportStep.Download(bytesRead, totalBytes)
                            ) }
                        }
                    }
                }

                // Import the full DB file
                withBackgroundThreadPriority {
                    importer.importFromLocalDb(tempFile) { step ->
                        _state.update { it.copy(importStep = step) }
                    }
                }
                bumpCatalogueRevision()

                // Refresh denormalized data in SecureDB
                refreshDenormalizedData()

                val timestamp = DateTimeUtil.nowIso()
                userPreferences.setLastSyncTimestamp(timestamp)
                _state.update { it.copy(
                    isSyncing = false,
                    syncComplete = true,
                    alreadyImported = true,
                    lastSyncTimestamp = timestamp,
                    errorMessage = null,
                    importStep = null,
                    lastSyncCompletedAtMillis = System.currentTimeMillis()
                ) }
            } catch (e: Exception) {
                Log.e(TAG, "Local import failed", e)
                _state.update { it.copy(
                    isSyncing = false,
                    importStep = null,
                    // Same rule as the sync path above: the ErrorCard renders
                    // this verbatim, so no German literal and no e.message.
                    errorMessage = appContext.getString(R.string.board_sync_error_import)
                ) }
            } finally {
                deleteTemporaryDatabase(tempFile)
            }
        }
    }

    /**
     * Starts a background Blossom sync. Called by [BoardSyncWorker] and
     * auto-sync on stale data.
     */
    fun startBackgroundSync(requestedBoard: BoardBrand? = null) {
        startBlossomSync(requestedBoard)
    }

    /**
     * Delete the board catalogue of the selected [brands] in the
     * application-level [scope]. SettingsViewModel used to run this in
     * viewModelScope: the delete takes ~20s on a full multi-board
     * catalogue, so leaving the Settings screen — or killing the app —
     * cancelled the coroutine and SQLite silently rolled the transaction
     * back, leaving the user with a "deleted" confirmation flow but an
     * intact catalogue. Progress is observable via [boardDataDeletion];
     * start / end / duration / selected brands are logged so a field
     * report can be diagnosed from logcat.
     *
     * Selecting every interactive board routes through the historical
     * [BoardRepository.deleteAllBoardData] full wipe (which now shares
     * the same local/nostr-climb protection); any subset takes the
     * per-brand scoped path.
     */
    fun deleteBoardData(brands: Set<BoardBrand>) {
        if (brands.isEmpty()) return
        // Atomic check-and-claim, mirrors claimSyncSlot: only the caller
        // that flips running from false to true starts the delete.
        val claimed = synchronized(catalogueOperationLock) {
            if (_boardDataDeletion.value.running) {
                false
            } else {
                _boardDataDeletion.update { it.copy(running = true) }
                true
            }
        }
        if (!claimed) return
        scope.launch {
            val startMs = System.currentTimeMillis()
            val brandNames = brands.map { it.wireValue }.sorted().joinToString(",")
            val allBoards = brands.containsAll(BoardBrand.entries.filter { it.isInteractive })
            Log.i(TAG, "destructive: deleteBoardData(brands=[$brandNames], allBoards=$allBoards) started")
            try {
                // An in-flight snapshot can include these boards. Wait for it
                // before deleting, and keep new syncs out while deletion waits.
                _state.first { !it.isSyncing }
                if (allBoards) {
                    boardRepository.deleteAllBoardData()
                    resetAfterDataDeletion()
                } else {
                    boardRepository.deleteBoardDataForBrands(brands.map { it.wireValue }.toSet())
                    resetSyncStateForBrands(brands)
                }
                // Deleting a catalogue also opts it out of future downloads;
                // otherwise the next worker would silently undo the deletion.
                userPreferences.excludeBoardDownloads(brands)
                // The geometry went with the catalogue; community climbs of
                // these boards keep their holds from the bundled copy.
                seedBundledGeometryNow()
                // Catalogue contents changed in the other direction: a gate
                // that was true is now false, and anything holding a mask
                // derived from it has to re-ask (FEAT-049 §3.7).
                bumpCatalogueRevision()
                Log.i(TAG, "destructive: deleteBoardData(brands=[$brandNames]) done in ${System.currentTimeMillis() - startMs}ms")
                _boardDataDeletion.update { it.copy(running = false, completions = it.completions + 1) }
            } catch (e: Exception) {
                Log.e(TAG, "destructive: deleteBoardData(brands=[$brandNames]) failed after ${System.currentTimeMillis() - startMs}ms", e)
                _boardDataDeletion.update { it.copy(running = false) }
            }
        }
    }

    fun resetAfterDataDeletion() {
        resetSyncStateForBrands(BoardBrand.entries.filter { it.isInteractive }.toSet())
    }

    /**
     * Per-board freshness reset after a catalogue deletion: each selected
     * board's chunk-hash store must go with its data. Without this the
     * next sync's `getChangedChunks` matches every chunk against its
     * pre-deletion hash, returns an empty diff list, and the import
     * pipeline never runs — leaving the user with an empty board DB and a
     * no-op "Sync abgeschlossen" message (mirror of
     * `handlePostMigrationResync`, which clears the Kilter hashes for the
     * same reason). Kilter's store is the injected [blossomSyncManager]
     * ("blossom_sync" prefs); every other interactive board keeps its
     * hashes in its own "blossom_sync_<wire>" prefs file (see
     * MoonBoardCatalogueSync / AuroraCatalogueSync). UNSELECTED boards'
     * stores stay intact so their incremental sync state survives.
     *
     * Recompute availability and discard terminal steps for deleted boards so
     * a stale Done cannot resurrect their counts in the UI.
     */
    private fun resetSyncStateForBrands(brands: Set<BoardBrand>) {
        val imported = importer.isImported()
        _state.update { it.copy(
            alreadyImported = imported,
            syncComplete = false,
            importStep = if (BoardBrand.KILTER in brands) null else it.importStep,
            moonBoardStep = if (BoardBrand.MOONBOARD in brands) null else it.moonBoardStep,
            moonBoardError = if (BoardBrand.MOONBOARD in brands) null else it.moonBoardError,
            auroraSteps = it.auroraSteps - brands,
            auroraErrors = it.auroraErrors - brands,
            localShareBoardSteps = it.localShareBoardSteps - brands,
        ) }
        if (BoardBrand.KILTER in brands) {
            _state.update { it.copy(
                lastSyncTimestamp = null
            ) }
            blossomSyncManager.clearStoredHashes()
            scope.launch { userPreferences.setLastSyncTimestamp(null) }
        }
        if (BoardBrand.MOONBOARD in brands) {
            appContext.getSharedPreferences(
                BlossomSyncManager.MOONBOARD_PREFS_NAME, Context.MODE_PRIVATE
            ).edit().clear().apply()
        }
        if (BoardBrand.QUANTUM in brands) {
            appContext.getSharedPreferences(
                QuantumCatalogueSync.PREFS_NAME, Context.MODE_PRIVATE
            ).edit().clear().apply()
        }
        if (BoardBrand.SHINYWALL in brands) {
            appContext.getSharedPreferences(
                ShinyWallCatalogueSync.PREFS_NAME, Context.MODE_PRIVATE
            ).edit().clear().apply()
            // A deleted catalogue is no longer offered to share receivers.
            ShinyWallCatalogueStore.clear(appContext)
        }
        brands
            .filter { it.usesAuroraProtocol && it != BoardBrand.KILTER }
            .forEach { board ->
                appContext.getSharedPreferences(
                    "blossom_sync_${board.wireValue}", Context.MODE_PRIVATE
                ).edit().clear().apply()
            }
    }

    fun clearError() {
        _state.update { it.copy(errorMessage = null) }
    }

    /** Re-links logbook entries to the board DB after an import ([PendingImports]). */
    suspend fun refreshLogbookLinks() = withContext(Dispatchers.IO) { refreshDenormalizedData() }

    /**
     * After a board sync updates climb names/difficulties in BoardDB,
     * refresh the denormalized fields (climb_name, difficulty_average, etc.)
     * in the per-key SecureDB so logbook/list entries stay current.
     */
    private fun refreshDenormalizedData() {
        try {
            val keys = personalBoardRepo.getAllClimbKeys()
            if (keys.isEmpty()) return
            Log.d(TAG, "Refreshing denormalized data for ${keys.size} climb keys")
            refreshLogbookDenormalized(keys, boardRepository, personalBoardRepo, REFRESH_BATCH_SIZE)
            Log.d(TAG, "Denormalized data refresh complete")
        } catch (e: Exception) {
            Log.w(TAG, "Denormalized data refresh failed (non-fatal)", e)
        }
    }
}

/**
 * Copies the catalogue's name, grade, frames, brand and layout onto the logbook
 * entries of [keys] (climb uuid, angle) in the per-key SecureDB.
 *
 * The catalogue is read before each batch's SecureDB transaction, not inside it:
 * the SecureDB has one connection, and every logbook read waits while a
 * transaction holds it. A climb the catalogue lacks (a board whose catalogue is
 * not downloaded, a deleted climb) costs a scan of the whole catalogue; a batch
 * shares one scan for all its misses.
 */
internal fun refreshLogbookDenormalized(
    keys: List<Pair<String, Long>>,
    boardRepository: com.cruxcoach.data.repository.BoardRepository,
    personalBoardRepo: com.cruxcoach.data.repository.PersonalBoardRepository,
    batchSize: Int,
) {
    // Batches release the secure-DB write lock periodically, letting concurrent
    // user writes (log ascent, favorites toggle, comment edit) interleave instead
    // of blocking for the whole loop on users with many ascents.
    keys.chunked(batchSize).forEach { batch ->
        // A log keeps the spelling of whatever wrote it — the Kilter API, an
        // Aurora export, or a restore that lowercased it — while the catalogue
        // stores the climb in one of three forms. Try the indexed spellings, then
        // the normalized scan, so a row is never missed for its hyphens or its
        // case alone.
        val climbs = boardRepository.getClimbsByUuidAnySpelling(
            batch.map { (climbUuid, angle) -> climbUuid to angle.toInt() }
        )
        if (climbs.isEmpty()) return@forEach
        personalBoardRepo.runInTransaction {
            for ((climbUuid, angle) in batch) {
                val climb = climbs[climbUuid to angle.toInt()] ?: continue
                // Also back-fills board_brand + layout_id, self-healing
                // legacy / restored rows that defaulted to kilter/NULL.
                personalBoardRepo.updateAscentDenormalized(
                    climbUuid, angle, climb.name, climb.difficultyAverage,
                    climb.frames, climb.framesCount,
                    climb.boardBrand, climb.layoutId
                )
                personalBoardRepo.updateBidDenormalized(
                    climbUuid, angle, climb.name, climb.difficultyAverage,
                    climb.boardBrand, climb.layoutId
                )
            }
        }
    }
}

/**
 * Deletes a temporary SQLite copy together with the journal files SQLite keeps next to it.
 * Android's default rollback journal is truncated, not deleted, so opening a copy read-write
 * left an empty `-journal` in the cache after every import.
 */
internal fun deleteTemporaryDatabase(file: File) {
    file.delete()
    for (suffix in listOf("-journal", "-wal", "-shm")) File(file.path + suffix).delete()
}

/**
 * Parses a `Retry-After` header (seconds form) for the local-share snapshot
 * poll, clamped to a sane [2s, 15s] window: never hammer the sender faster
 * than every 2s, never let a bogus header stall a poll for minutes. The
 * HTTP-date form and garbage both fall back to 5s.
 */
internal fun parseRetryAfterSeconds(header: String?): Long =
    (header?.trim()?.toLongOrNull() ?: 5L).coerceIn(2L, 15L)

/** Stable all-catalogue order with the user's current board moved to the
 * front. Map-only brands are deliberately absent. Keeping this pure makes
 * onboarding priority independent of the transport implementations. */
internal fun catalogueSyncOrder(
    activeBrand: BoardBrand,
    selectedBrands: Set<BoardBrand> = BoardBrand.entries.filter { it.isInteractive }.toSet(),
): List<BoardBrand> {
    val supported = BoardBrand.entries.filter { it.isInteractive && it in selectedBrands }
    if (activeBrand !in supported) return supported
    return listOf(activeBrand) + supported.filterNot { it == activeBrand }
}

/**
 * Observable progress of the board-catalogue deletion. [completions] is a
 * monotonic success counter so the Settings UI can show the success banner
 * exactly once per finished run — a plain running-flag transition could not
 * distinguish success from failure.
 */
data class BoardDataDeletionState(
    val running: Boolean = false,
    val completions: Int = 0,
)

data class LocalShareUpdate(
    val apkPath: String,
    val versionName: String,
)

data class BoardSyncState(
    val isSyncing: Boolean = false,
    val syncComplete: Boolean = false,
    val errorMessage: String? = null,
    val networkAvailable: Boolean = true,
    val wifiConnected: Boolean = false,
    val showNetworkDialog: Boolean = false,
    /** Metered-download consent: set when a user-triggered full sync starts
     *  without WiFi; confirm proceeds over mobile data, dismiss cancels. */
    val showMeteredConfirmDialog: Boolean = false,
    /** An onboarding request is safely parked in WorkManager until an
     * unmetered network exists; navigation remains completely independent. */
    val waitingForUnmeteredNetwork: Boolean = false,
    val importStep: ImportStep? = null,
    /**
     * Progress of the MoonBoard catalogue sync (FEAT-027), tracked
     * separately from [importStep] so the sync card can show the Kilter
     * and MoonBoard catalogues as two distinct sections. Null until the
     * MoonBoard phase starts.
     */
    val moonBoardStep: ImportStep? = null,
    /**
     * True while the Kilter catalogue is the one being synced. [importStep] is the run's
     * global step and, for the Kilter lane, also its per-board step; without this flag it was
     * shown as Kilter's whenever ANY board loaded — a MoonBoard-only download, or a share of
     * MoonBoard alone, put a Kilter row in the overview and "Kilter · …" in the banner.
     */
    val kilterSyncing: Boolean = false,
    /** Set when the MoonBoard catalogue sync failed — surfaced as a
     *  non-fatal note; the Kilter sync is never failed by a MoonBoard
     *  hiccup. */
    val moonBoardError: String? = null,
    val alreadyImported: Boolean = false,
    val lastSyncTimestamp: String? = null,
    /**
     * A local-share import URL awaiting user confirmation. Set by
     * [BoardSyncManager.stageLocalImport]; cleared on confirm/dismiss.
     * Non-null means the BoardSyncScreen should show the consent dialog.
     */
    val pendingLocalImportUrl: String? = null,
    /** One-scan invitation awaiting the in-app trust confirmation. */
    val pendingOfflineShare: LocalShareProtocol.Invitation? = null,
    /** A bounded first-run LAN probe awaiting explicit in-app consent. No
     * artifact request has been made while this is non-null. */
    val pendingDiscoveredShare: LocalShareDiscovery.Found? = null,
    /** True only for first-run discovery, where decline means ordinary sync. */
    val pendingDiscoveredShareFallsBackOnline: Boolean = false,
    /** The offer is presented by onboarding's first screen, not as a dialog. */
    val discoveredShareInline: Boolean = false,
    /** A newer, hash- and signer-verified APK downloaded from the peer. */
    val localShareUpdate: LocalShareUpdate? = null,
    /** True from local sender discovery through the final local DB refresh. */
    val localShareInProgress: Boolean = false,
    /**
     * What the nearby device offers, for the run in progress — so a selection dialog opened
     * meanwhile can tell its boards from those that need the internet. Empty outside a share.
     */
    val localShareOffered: List<LocalShareProtocol.BoardCatalogue> = emptyList(),
    /** Per-catalogue projection of the shared full-DB import. A local snapshot
     *  contains all brands in shared tables; mapping the common ingest phase
     *  onto every advertised brand prevents the old Kilter-only spinner. */
    val localShareBoardSteps: Map<BoardBrand, ImportStep> = emptyMap(),
    /** Incremented each time a real sync starts. Banner uses this to ignore initial state. */
    val syncGeneration: Int = 0,
    /**
     * Incremented each time catalogue CONTENTS changed: after a catalogue
     * commit and after a catalogue deletion. Deliberately not [syncGeneration],
     * which marks a run being claimed *before* any import — see
     * [CatalogueRevisionSource] for what keying a cached fact on the wrong one
     * costs. Observed through [BoardSyncManager.catalogueRevision].
     */
    val catalogueRevision: Int = 0,
    /**
     * Wall-clock millis when the most recent successful sync finished.
     * Used by [SyncStatusBannerSlot] to render the success banner for a
     * fixed window across screens (not per-screen restart).
     */
    val lastSyncCompletedAtMillis: Long? = null,
    /**
     * Days since the last successful sync, but only once automatic syncing
     * has plainly stopped working (see
     * [BoardSyncManager.refreshAutoSyncHealth]). Null while it is doing its
     * job — this exists to break the silence, not to nag.
     */
    val autoSyncOverdueDays: Int? = null,
    /**
     * FEAT-031: per-Aurora-board catalogue-sync progress + non-fatal errors,
     * keyed by board family (Tension / Grasshopper / Decoy / So iLL /
     * Touchstone). Kilter + MoonBoard keep their dedicated [importStep] /
     * [moonBoardStep] / [moonBoardError] fields above; [boardSteps] /
     * [boardErrors] unify all of them into one per-board map for the sync card.
     */
    val auroraSteps: Map<BoardBrand, ImportStep> = emptyMap(),
    val auroraErrors: Map<BoardBrand, String> = emptyMap(),
) {
    /** Unified per-board sync progress (FEAT-031): the Kilter + MoonBoard
     *  streams plus every Aurora board, keyed by brand and ordered
     *  Kilter → MoonBoard → Aurora. Drives the per-board sync-card sections so
     *  the UI is map-driven rather than two hardcoded streams. */
    /**
     * The share's own boards can still be changed until its snapshot is being read: what is
     * cut from it is decided then. Afterwards only the internet boards remain a choice.
     */
    val localShareSelectionEditable: Boolean
        get() = localShareInProgress && when (importStep) {
            null, is ImportStep.FetchingManifest, is ImportStep.PreparingSnapshot,
            is ImportStep.DownloadApk, is ImportStep.VerifyingApk,
            is ImportStep.CheckingUpdate, is ImportStep.Download -> true
            else -> false
        }

    val boardSteps: Map<BoardBrand, ImportStep>
        get() = buildMap {
            if (kilterSyncing) importStep?.let { put(BoardBrand.KILTER, it) }
            moonBoardStep?.let { put(BoardBrand.MOONBOARD, it) }
            putAll(auroraSteps)
            // Local share is a multi-brand full-DB path. Put it last so its
            // truthful per-catalogue state overrides the legacy Kilter-only
            // projection of importStep while this run is active/completing.
            putAll(localShareBoardSteps)
        }

    /** Unified per-board non-fatal sync errors (FEAT-031). */
    val boardErrors: Map<BoardBrand, String>
        get() = buildMap {
            moonBoardError?.let { put(BoardBrand.MOONBOARD, it) }
            putAll(auroraErrors)
        }
}
