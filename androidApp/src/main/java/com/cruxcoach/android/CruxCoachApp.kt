package com.cruxcoach.android

import android.app.Application
import android.util.Log
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.cruxcoach.android.data.BoardSyncManager
import com.cruxcoach.android.data.UserPreferences
import com.cruxcoach.android.data.deleteOldBetaPreviews
import com.cruxcoach.android.ble.BoardBleConnection
import com.cruxcoach.android.ble.releaseLinkOnBoardSwitch
import com.cruxcoach.android.led.LedAnimationService
import com.cruxcoach.android.notification.BoardSyncWorker
import com.cruxcoach.android.notification.NostrPushCoordinator
import com.cruxcoach.android.notification.NotificationPollWorker
import com.cruxcoach.android.notification.TrainingReminderWorker
import com.cruxcoach.android.nostr.NostrRelayConnectivityObserver
import com.cruxcoach.android.crash.CruxCoachCrashHandler
import com.cruxcoach.android.util.ApkShareHelper
import com.cruxcoach.android.util.PerfLogger
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

private const val OLD_BETA_PREVIEWS_DELAY_MS = 15_000L

@HiltAndroidApp
class CruxCoachApp : Application(), Configuration.Provider {

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    @Inject
    lateinit var userPreferencesLazy: dagger.Lazy<UserPreferences>

    /** Lazy so the photo model's process never builds it: that would open the account key store. */
    private val userPreferences: UserPreferences get() = userPreferencesLazy.get()

    @Inject
    lateinit var syncManager: dagger.Lazy<BoardSyncManager>

    @Inject
    lateinit var kilterSyncEngine: dagger.Lazy<com.cruxcoach.android.data.kilter.KilterSyncEngine>

    @Inject
    lateinit var pendingImports: dagger.Lazy<com.cruxcoach.android.data.PendingImports>

    @Inject
    lateinit var connectivityObserver: dagger.Lazy<NostrRelayConnectivityObserver>

    @Inject
    lateinit var nostrRelayPool: dagger.Lazy<com.cruxcoach.android.nostr.NostrRelayPool>

    @Inject
    lateinit var pushCoordinator: dagger.Lazy<NostrPushCoordinator>

    @Inject
    lateinit var updaterCoordinator: dagger.Lazy<com.cruxcoach.android.updater.UpdaterCoordinator>

    @Inject
    lateinit var relayListResolver: dagger.Lazy<com.cruxcoach.android.nostr.relaydiscovery.RelayListResolver>

    @Inject
    lateinit var backupPreferences: dagger.Lazy<com.cruxcoach.android.nostr.backup.BackupPreferences>

    @Inject
    lateinit var communityClimbSubscriber: dagger.Lazy<com.cruxcoach.android.community.CommunityClimbSubscriber>

    @Inject
    lateinit var boardBleConnection: dagger.Lazy<BoardBleConnection>

    @Inject
    lateinit var ledAnimationEngine: dagger.Lazy<com.cruxcoach.android.led.LedAnimationEngine>

    @Inject
    lateinit var relayAdapterNameGuard: dagger.Lazy<com.cruxcoach.android.data.RelayAdapterNameGuard>

    @Inject
    lateinit var communityForeground: dagger.Lazy<com.cruxcoach.android.communityclient.CommunityForeground>

    @Inject
    lateinit var intensityZoneManager: dagger.Lazy<com.cruxcoach.android.data.IntensityZoneManager>

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)


    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    @Volatile
    private var languageResources: android.content.res.Resources? = null

    /** Texts of notifications, workers and services come from here: in the app's language, also before Android 13. */
    override fun getResources(): android.content.res.Resources = languageResources ?: super.getResources()

    /** Takes the language chosen in the app (again): at the start, when it changes, when the phone's does. */
    internal fun followAppLanguage() {
        languageResources = com.cruxcoach.android.ui.settings.appLanguageResources(baseContext)
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (languageResources != null) followAppLanguage()
    }

    /** Re-evaluate locale when user preference is "system". */
    private fun applySystemLocaleIfNeeded() {
        val prefs = getSharedPreferences(
            com.cruxcoach.android.ui.settings.LOCALE_PREFS, MODE_PRIVATE
        )
        val choice = prefs.getString(
            com.cruxcoach.android.ui.settings.KEY_USER_CHOICE, "system"
        ) ?: "system"
        if (choice == "system") {
            com.cruxcoach.android.ui.settings.applyLocaleChoice(this, choice)
        }
    }

    override fun onCreate() {
        if (Application.getProcessName().endsWith(com.cruxcoach.android.foodvision.VisionProtocol.PROCESS_SUFFIX)) {
            // FEAT-069: the food photo process only runs FoodVisionService. It
            // must not open databases, connect to relays or schedule work.
            // super.onCreate() still injects the fields above; they are Lazy
            // (or, for the worker factory, only providers), so nothing opens.
            super.onCreate()
            return
        }
        PerfLogger.milestone("CruxCoachApp.onCreate START")
        PerfLogger.logMemory("app-create-start")

        // Preload SQLCipher native lib in background — overlaps with app init.
        // When SecureDatabase is eventually needed (lazy), the lib is already loaded.
        Thread({ try { System.loadLibrary("sqlcipher") } catch (_: UnsatisfiedLinkError) {} }, "sqlcipher-preload").start()

        // Before anything makes a notification channel.
        followAppLanguage()
        PerfLogger.trace("super.onCreate") { super.onCreate() }

        // Per-app locale: apply on cold start
        applySystemLocaleIfNeeded()

        PerfLogger.trace("CrashHandler setup") {
            val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler(CruxCoachCrashHandler(this, defaultHandler))
        }
        // Board sharing borrows the phone's Bluetooth name. A run that ended
        // abruptly (killed, crashed, updated, phone restarted) may have left it
        // renamed; every process start gives it back, also one for background
        // work, so this never waits for the user to open the app.
        PerfLogger.trace("RelayAdapterNameGuard.restoreIfStale") {
            relayAdapterNameGuard.get().restoreIfStale()
        }
        PerfLogger.trace("ApkShareHelper.cleanupCache") { ApkShareHelper.cleanupCache(this) }
        PerfLogger.trace("TrainingReminderWorker.schedule") { TrainingReminderWorker.schedule(this) }
        PerfLogger.trace("BodyReminders.ensureScheduled") { com.cruxcoach.android.athlete.BodyReminders.ensureScheduled(this) }
        PerfLogger.trace("TrainingReminders.ensureScheduled") { com.cruxcoach.android.athlete.TrainingReminders.ensureScheduled(this) }
        PerfLogger.trace("NotificationPollWorker.schedule") { NotificationPollWorker.schedule(this) }

        // FEAT-001: NIP-65 relay discovery — opportunistic refresh on app
        // start so the next sendEvent/subscribe can see the resolved pool.
        // Never blocks: refreshAsync returns immediately and the background
        // coroutine populates the pool once the cache read / bootstrap fetch
        // completes. This must run BEFORE NostrPushCoordinator.start so the
        // initial subscription lands on the resolved relays when discovery
        // wins the race, or DEFAULT_RELAYS otherwise.
        PerfLogger.trace("RelayListResolver.refreshAsync") {
            relayListResolver.get().refreshAsync()
        }

        // Persistent relay subscription (app-scoped, no foreground service).
        // Delivers gift-wrapped DMs with sub-3-second latency while the
        // process is alive; NotificationPollWorker (15 min) remains the
        // backstop for when the process gets killed.
        // Constructing the message graph opens SQLCipher. On older phones that
        // can take seconds; only lifecycle registration belongs on the UI thread.
        appScope.launch {
            val coordinator = PerfLogger.trace("NostrPushCoordinator.create") { pushCoordinator.get() }
            withContext(Dispatchers.Main.immediate) {
                PerfLogger.trace("NostrPushCoordinator.start") { coordinator.start() }
            }
        }

        // Auto-recovery from "reconnect attempts exhausted" after long
        // offline periods — re-triggers reconnect on every new Network.
        PerfLogger.trace("NostrRelayConnectivityObserver.start") {
            connectivityObserver.get().start()
        }

        // FEAT-004: in-app updater. Opportunistic checks on app start,
        // network regain, and a 24 h WorkManager backstop. Hard-disabled
        // when installed via Zapstore (§6.6).
        PerfLogger.trace("UpdaterCoordinator.start") { updaterCoordinator.get().start() }

        // LED effects: follow the lit board and the "LED effects" settings.
        // Silent until the user picks one and a Kilter climb is lit.
        PerfLogger.trace("LedAnimationEngine.start") { ledAnimationEngine.get().start() }

        // LED effect keep-alive, only when the user turned on "Keep running in
        // other apps" and the notification with Stop can be seen. This observer
        // is added AFTER the engine registers itself with `start()`, so on the way
        // out of the foreground (lifecycle down events run in reverse registration
        // order) it claims the engine's background half before the engine sees the
        // foreground loss: not a beat is skipped, and a connectedDevice foreground
        // service is then what keeps the process allowed to write. Coming back
        // releases the claim; the service ends itself when it sees that. If Android
        // still freezes or kills the app, the effect stops with it: no wake lock.
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                ledAnimationEngine.get().releaseBackground()
            }

            override fun onStop(owner: LifecycleOwner) {
                val engine = ledAnimationEngine.get()
                if (!engine.shouldKeepRunningInBackground()) return
                if (!LedAnimationService.notificationsVisible(this@CruxCoachApp)) {
                    Log.i("CruxCoachApp", "LED effect not kept running: its notification could not be seen")
                    return
                }
                engine.claimBackground()
                runCatching { LedAnimationService.start(this@CruxCoachApp) }
                    .onFailure {
                        engine.releaseBackground()
                        Log.w(
                            "CruxCoachApp",
                            "LED effect keep-alive refused; the effect stops with the background",
                            it,
                        )
                    }
            }
        })

        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            private var lastForegroundPoll = 0L
            private var lastForegroundDay: java.time.LocalDate? = null

            override fun onStart(owner: LifecycleOwner) {
                // The grade colours follow the climbs of the days before. Not at the app's start: they are
                // read then anyway, and this would open the logbook ahead of the first page.
                val today = java.time.LocalDate.now()
                if (lastForegroundDay != null && lastForegroundDay != today) {
                    appScope.launch {
                        runCatching { intensityZoneManager.get().startDay() }
                            .onFailure { Log.w("CruxCoachApp", "Grade colours of the new day not read", it) }
                    }
                }
                lastForegroundDay = today
                // Re-evaluate "system" locale on every foreground — picks up
                // changes to the device's primary language without a full restart.
                applySystemLocaleIfNeeded()
                boardBleConnection.get().refreshQuantumStateOnForeground()
                // A give-back that Android refused earlier (other user profile
                // active, permission missing) gets another chance.
                relayAdapterNameGuard.get().restoreIfStale()

                // Kick the Nostr relay pool back to life on every
                // foreground. Pre-fix, the pool only auto-reconnected on
                // OS network-availability events (NostrRelayConnectivityObserver):
                // a stable Wi-Fi connection that didn't generate an
                // onAvailable event between two foregrounds left a stalled
                // sub silent until the next network-state change. Concretely:
                // user backgrounds CruxCoach for 5 min, a friend publishes a
                // climb, user foregrounds — the new climb wouldn't appear
                // until WLAN flapped or the app restarted. reconnectAll()
                // is idempotent (no-op if every relay is already healthy)
                // and clears the per-relay reconnectExhausted flag so the
                // pool tries again even after 5 prior failures.
                runCatching { nostrRelayPool.get().reconnectAll() }
                    .onFailure { Log.w("CruxCoachApp", "foreground reconnectAll failed", it) }

                val now = System.currentTimeMillis()
                if (now - lastForegroundPoll > 30_000) {
                    lastForegroundPoll = now
                    WorkManager.getInstance(this@CruxCoachApp)
                        .enqueueUniqueWork(
                            "notification_poll_foreground",
                            ExistingWorkPolicy.KEEP,
                            OneTimeWorkRequestBuilder<NotificationPollWorker>()
                                .setConstraints(
                                    Constraints.Builder()
                                        .setRequiredNetworkType(NetworkType.CONNECTED)
                                        .build()
                                )
                                .build()
                        )
                }
            }
        })

        // Community: back on screen its session signs in at once, so messages for other rooms
        // notify while the app is open. Nothing on a phone that never joined.
        ProcessLifecycleOwner.get().lifecycle.addObserver(communityForeground.get())

        // A send uses the ACTIVE board's LED map. Switching to another board
        // while connected must release the old wall, or the next climb lights
        // the wrong holds there (the Kilter app does the same since 2.11.3).
        appScope.launch(Dispatchers.Main) {
            // Set up before the flag was kept per device, and the key changed since.
            val setUpBefore = getSharedPreferences("app_cache", MODE_PRIVATE).getBoolean("has_user_profile", false)
            if (setUpBefore) userPreferences.noteAppSetUp()
            releaseLinkOnBoardSwitch(boardBleConnection.get(), userPreferences)
        }

        // Pre-warm board bitmap cache in background — ready before first navigation
        appScope.launch {
            PerfLogger.trace("BoardImageCache.prewarm") {
                // Pre-warm with default 12×12 board image; replaced when user's
                // preferred board type is loaded from preferences
                // default Kilter 12×12 (product_size 10); path per boardImageAssetPath(KILTER, 10)
                com.cruxcoach.android.ui.board.BoardImageCache.getOrDecode(listOf("board_images/board_10.webp"), assets)
            }
        }

        appScope.launch {
            PerfLogger.logCoroutine("appScope", "singleton-init + sync START")
            // Each step is independently fenced: a transient failure in
            // syncIfStale or kilterSyncEngine must NOT skip the
            // BoardSyncWorker / BackupSyncWorker reconciliation that
            // follows. Pre-fix, this was a single chain — one upstream
            // throw silently abandoned every later step, leaving the
            // user with stale schedules until the next app start that
            // happened not to throw on the way through.
            runCatching {
                // 0.1.x → 0.2.0: the CruxCoach default LED colors changed.
                // Move users still sitting on a previous default preset onto
                // the new default; custom colors and the Kilter preset are
                // left untouched. One-shot + idempotent (self-guards via a
                // persisted flag). See UserPreferences.
                userPreferences.migrateLegacyLedDefaultsIfNeeded()
            }.onFailure { PerfLogger.warn("[appScope] migrateLegacyLedDefaults failed", it) }
            runCatching {
                // 0.2.1 → 0.2.2: sending is manual by default now, for single-
                // and multi-connection boards alike. Existing installs carry a
                // value written under the old meaning (or none, which used to
                // read as AUTOMATIC), so they are moved across exactly once.
                // Self-guarding; a later deliberate AUTOMATIC survives.
                userPreferences.migrateToManualSendDefaultIfNeeded()
            }.onFailure { PerfLogger.warn("[appScope] migrateToManualSendDefault failed", it) }
            runCatching {
                // Recover from a partial-import state left by a previous run
                // that was killed mid-sync (restartApp during identity-switch,
                // OOM, force-stop). Must run before syncIfStale because the
                // partial state still reports isImported=true, so syncIfStale
                // would not otherwise touch it.
                syncManager.get().recoverPartialImportIfNeeded()
            }.onFailure { PerfLogger.warn("[appScope] recoverPartialImport failed", it) }
            runCatching {
                // Community climbs of boards without a catalogue need hold
                // geometry to be drawn, fitted and lit: seed the bundled copy
                // for every board that has none.
                syncManager.get().seedBundledGeometry()
            }.onFailure { PerfLogger.warn("[appScope] seedBundledGeometry failed", it) }
            runCatching {
                // One-shot consumer of the 7.sqm post-migration marker:
                // wipes chunk hashes + lastSyncTimestamp and triggers a
                // background sync so the user doesn't land on an empty
                // browser after the Kilter-side wipe. No-op when the
                // marker is absent (i.e. on every subsequent start).
                syncManager.get().handlePostMigrationResync()
            }.onFailure { PerfLogger.warn("[appScope] handlePostMigrationResync failed", it) }
            runCatching {
                // 0.1.4 → 0.1.5 upgrade: pre-0.1.5 saved the `locations`
                // chunk hash without importing it, so the normal sync now
                // treats it as up-to-date and never fills the map. Fetch
                // just the locations chunk when the board DB exists but the
                // locations table is empty. No-op on fresh installs (the
                // full sync handles it) and once locations are present.
                syncManager.get().backfillLocationsIfMissing()
            }.onFailure { PerfLogger.warn("[appScope] backfillLocationsIfMissing failed", it) }
            runCatching {
                // Note: no startup probe of the WiFi-Direct-share endpoint. The
                // legitimate receive flow is deep-link driven (cruxcoach://import-board-db
                // from the hotspot's landing page), gated by a user-visible consent
                // dialog in BoardSyncScreen. A bare "server exists on 192.168.49.1:4949"
                // is not a trustworthy import signal — any attacker-controlled AP
                // can synthesise it.
                syncManager.get().syncIfStale()
            }.onFailure { PerfLogger.warn("[appScope] syncIfStale failed", it) }
            runCatching {
                // Kilter account: sync (download + upload unsynced) if persistent sync is enabled
                kilterSyncEngine.get().syncOnAppStartIfEnabled()
            }.onFailure { PerfLogger.warn("[appScope] kilterSync failed", it) }
            runCatching {
                // Imports that finished while a catalogue was loading left
                // what needs it staged; apply it now and after every sync.
                // Last on purpose: it opens the secure DB, whose unlock must
                // not compete with the first frame (M-055).
                pendingImports.get().start()
            }.onFailure { PerfLogger.warn("[appScope] pendingImports start failed", it) }

            // Reading the interval is the only step that can plausibly
            // fail before the schedule calls (DataStore I/O); fall back
            // to MANUAL so reconciliation still runs.
            val interval = runCatching { userPreferences.syncInterval.first() }
                .getOrDefault(com.cruxcoach.android.data.SyncInterval.MANUAL)

            runCatching {
                BoardSyncWorker.schedule(this@CruxCoachApp, interval)
            }.onFailure { PerfLogger.warn("[appScope] BoardSyncWorker.schedule failed", it) }

            // Kilter publish retry — drains rows where the direct push
            // failed (network blip, server hiccup, token expiry). Idempotent;
            // safe to schedule unconditionally, the worker self-skips when
            // the user has no Kilter token or disabled climb publishing.
            runCatching {
                com.cruxcoach.android.data.kilter.KilterPublishRetryWorker.schedule(this@CruxCoachApp)
            }.onFailure { PerfLogger.warn("[appScope] KilterPublishRetryWorker.schedule failed", it) }

            // Sibling retry worker for the Nostr-side of community publish.
            // Drains rows the editor sent to relays where zero relays
            // accepted (transient failure, captive portal, etc.). Same
            // 6h cadence; idempotent; self-skips when no failed rows.
            runCatching {
                com.cruxcoach.android.community.CommunityPublishRetryWorker.schedule(this@CruxCoachApp)
            }.onFailure { PerfLogger.warn("[appScope] CommunityPublishRetryWorker.schedule failed", it) }

            // One-shot drain on every cold start: covers the crash window
            // between the publisher's pre-send `markClimbPublishInFlight`
            // and the post-send `markClimbPublishedNostr`. Without this,
            // a 'failed' row left by such a crash would have to wait up
            // to 6h for the next periodic tick. WorkManager's
            // APPEND_OR_REPLACE under the same WORK_NAME dedupes against
            // the periodic, so this is safe to call unconditionally.
            runCatching {
                com.cruxcoach.android.community.CommunityPublishRetryWorker.runOnce(this@CruxCoachApp)
            }.onFailure { PerfLogger.warn("[appScope] CommunityPublishRetryWorker.runOnce failed", it) }

            // Channel B: live Nostr subscription for community climbs.
            // Closes the latency gap between two daily Blossom snapshots —
            // climbs other users publish appear in the local DB within
            // seconds of being relayed, not on the next blob refresh.
            // Idempotent; the subscriber re-uses the existing relay pool
            // and self-restarts on connection drops.
            runCatching {
                communityClimbSubscriber.get().start(appScope)
            }.onFailure { PerfLogger.warn("[appScope] CommunityClimbSubscriber.start failed", it) }

            runCatching {
                // FEAT-002: reconcile the backup worker with persisted prefs on
                // every app start — catches cases where the user flipped the
                // toggle + killed the app before WorkManager committed the
                // schedule change.
                //
                // FEAT-021: read the BACKUP-specific interval, not the
                // board-sync `interval` from above. Pre-fix the same
                // board-sync value drove both schedules — users with
                // board-sync=MANUAL silently had their periodic backup
                // cancelled on every cold start. The two prefs are
                // wholly unrelated user-facing options that happen to
                // share the SyncInterval enum type.
                val backupPrefs = backupPreferences.get()
                val backupEnabled = backupPrefs.isBackupEnabled() && backupPrefs.isBackupFeatureEnabled()
                val backupInterval = runCatching { backupPrefs.backupInterval.first() }
                    .getOrDefault(com.cruxcoach.android.data.SyncInterval.DAILY)
                com.cruxcoach.android.nostr.backup.BackupSyncWorker.schedule(
                    this@CruxCoachApp,
                    enabled = backupEnabled,
                    interval = backupInterval,
                )
            }.onFailure { PerfLogger.warn("[appScope] BackupSyncWorker.schedule failed", it) }
            PerfLogger.logCoroutine("appScope", "singleton-init + sync DONE")
        }

        // Well after the start, so that it does not compete for the disk with it.
        appScope.launch {
            delay(OLD_BETA_PREVIEWS_DELAY_MS)
            runCatching { deleteOldBetaPreviews(cacheDir) }
                .onFailure { PerfLogger.warn("[appScope] deleteOldBetaPreviews failed", it) }
        }

        PerfLogger.logMemory("app-create-end")
        PerfLogger.milestone("CruxCoachApp.onCreate END")
    }
}
