package com.cruxcoach.android.notification

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.util.Log
import androidx.core.content.edit
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import com.cruxcoach.android.communityclient.CommunityNotifier
import com.cruxcoach.android.data.AnnouncementRepository
import com.cruxcoach.android.data.NostrMessageRepository
import com.cruxcoach.android.data.UserPreferences
import com.cruxcoach.android.nostr.NostrConfig
import com.cruxcoach.android.nostr.NostrEventDecryptor
import com.cruxcoach.android.nostr.NostrEventPolicy
import com.cruxcoach.android.nostr.NostrRelayPool
import com.cruxcoach.android.nostr.NostrSigner
import com.cruxcoach.android.nostr.OfflineQueueManager
import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip01Core.crypto.verifyId
import com.vitorpamplona.quartz.nip01Core.crypto.verifySignature
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit

@HiltWorker
class NotificationPollWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val relayPool: NostrRelayPool,
    private val decryptor: NostrEventDecryptor,
    private val signer: NostrSigner,
    private val announcementRepository: AnnouncementRepository,
    private val messageRepository: NostrMessageRepository,
    private val messageIngestor: NostrMessageIngestor,
    private val notificationHelper: NotificationHelper,
    private val userPreferences: UserPreferences,
    private val queueManager: OfflineQueueManager,
    private val communityNotifier: CommunityNotifier,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        logPollStart(network, applicationContext.getSystemService(ConnectivityManager::class.java), runAttemptCount)
        // Community mentions and replies: their own short leg next to the Nostr legs, so they never
        // wait for the Nostr relays; it never changes the result.
        return withCommunityLeg(
            legs = {
                try {
                    queueManager.cleanupExpired()
                    queueManager.drainQueue()
                    pollAnnouncements()
                    pollDmReplies()
                    Result.success()
                } catch (e: Exception) {
                    Log.e(TAG, "Poll failed", e)
                    Result.retry()
                }
            },
            leg = { communityNotifier.run() },
        )
    }

    private suspend fun pollAnnouncements() {
        // This preference is the privacy boundary for unattended announcement traffic, not merely
        // a notification-display preference. The shared worker must still run for user DMs, so we
        // gate this leg here instead of cancelling the whole worker.
        if (!AnnouncementPollingPolicy.allowsBackgroundFetch(
                userPreferences.announcementsEnabled.first(),
            )
        ) {
            Log.d(TAG, "Announcement background fetch disabled by user")
            return
        }

        val lastCheck = userPreferences.lastAnnouncementCheck.first()
        val sinceTimestamp = lastCheck ?: (System.currentTimeMillis() / 1000 - 86400) // default: last 24h

        val filter = buildString {
            append("""{"kinds":[1],"authors":["${NostrConfig.DEV_PUBKEY}"]""")
            append(""","since":$sinceTimestamp}""")
        }

        val enabledCategories = buildSet {
            if (userPreferences.announcementCatRelease.first()) add(AnnouncementTagParser.CATEGORY_RELEASE)
            if (userPreferences.announcementCatIssue.first()) add(AnnouncementTagParser.CATEGORY_ISSUE)
            if (userPreferences.announcementCatTip.first()) add(AnnouncementTagParser.CATEGORY_TIP)
            if (userPreferences.announcementCatGeneral.first()) add(AnnouncementTagParser.CATEGORY_GENERAL)
        }
        val events = collectEventsWithTimeout(filter)
        var latestTimestamp = sinceTimestamp
        val appLang = getCurrentAppLanguage()

        for (json in events) {
            try {
                val event = Event.fromJson(json)

                val signatureValid = event.verifySignature()
                val idValid = signatureValid && event.verifyId()
                if (!NostrEventPolicy.accepts(
                        actualPubkey = event.pubKey,
                        actualKind = event.kind,
                        expectedPubkey = NostrConfig.DEV_PUBKEY,
                        expectedKind = 1,
                        signatureValid = signatureValid,
                        idValid = idValid,
                    )
                ) continue

                if (!AnnouncementTagParser.isAnnouncement(event.tags)) continue

                val category = AnnouncementTagParser.extractCategory(event.tags)
                val priority = AnnouncementTagParser.extractPriority(category)

                if (announcementRepository.getById(event.id) != null) {
                    if (event.createdAt > latestTimestamp) latestTimestamp = event.createdAt
                    continue
                }

                announcementRepository.insert(
                    id = event.id,
                    content = event.content,
                    category = category,
                    priority = priority,
                    createdAt = event.createdAt * 1000
                )

                if (category in enabledCategories) {
                    // Extract localized content for the notification text
                    val localizedContent = AnnouncementTagParser.extractLocalizedContent(
                        event.content, appLang
                    )
                    notificationHelper.showAnnouncementNotification(
                        eventId = event.id,
                        category = category,
                        content = localizedContent
                    )
                }

                if (event.createdAt > latestTimestamp) {
                    latestTimestamp = event.createdAt
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to process announcement event", e)
            }
        }

        userPreferences.setLastAnnouncementCheck(latestTimestamp)
    }

    private suspend fun pollDmReplies() {
        val ownPubkey = signer.getPublicKeyHex()
        val now = System.currentTimeMillis() / 1000
        // Resume from the same persistent cursor that NostrRelaySubscription
        // uses, capped at 365 days back so a fresh install / cursor reset
        // re-fetches up to a year of history.
        //
        // Subtract NIP59_RANDOM_WINDOW so backdated gift wraps (NIP-59 may
        // randomize created_at up to 2 days in the past for privacy) still
        // satisfy the relay `since` filter. Duplicates dedupe via the
        // getById guard below.
        val cursor = userPreferences.getNostrSyncCursor() ?: 0L
        val initialWindow = now - 365L * 24 * 60 * 60
        val sinceTimestamp = maxOf(cursor - NIP59_RANDOM_WINDOW_SECONDS, initialWindow)

        val filter = """{"kinds":[1059],"#p":["$ownPubkey"],"since":$sinceTimestamp}"""

        val events = collectEventsWithTimeout(filter)
        // Initialize from the previously saved cursor (NOT sinceTimestamp,
        // which is buffered 2 days backwards for the NIP-59 random window
        // and would otherwise let the cursor regress on a quiet poll).
        var latestTimestamp = cursor

        for (json in events) {
            try {
                val msg = decryptor.decrypt(json) ?: continue

                // NIP-17 self-wraps echo our sent messages back. Store them
                // as "sent" so sent history is recoverable; don't notify.
                val isSelfWrap = msg.senderPubkey == ownPubkey
                val isFromDev = msg.senderPubkey == NostrConfig.DEV_PUBKEY
                // Dev↔user DMs are the only legitimate source for this app;
                // drop anything else *before* touching the DB or posting a
                // notification so attackers can't impersonate the developer
                // via a crafted NIP-17 gift wrap.
                if (!isSelfWrap && !isFromDev) {
                    Log.w(
                        TAG,
                        "Dropping DM from unauthorized sender: " +
                            "${msg.senderPubkey.take(8)}…"
                    )
                    continue
                }

                val existingRow = messageRepository.getById(msg.id)
                // Seeing our own wrap echoed by a relay proves the relay has
                // the event, so flip any pre-existing queued row to delivered
                // even if we skip the duplicate insert below.
                if (isSelfWrap && existingRow != null) {
                    messageRepository.clearQueued(msg.id)
                }
                if (existingRow != null) continue

                // Shared ingest (also used by NostrPushCoordinator): thread-id
                // normalization, anchor re-learning, idempotent insert,
                // queued → delivered bookkeeping. Returns the notification
                // deep-link route.
                val threadRoute = messageIngestor.ingest(msg, isSelfWrap)

                if (!isSelfWrap) {
                    notificationHelper.showMessageNotification(
                        eventId = msg.id,
                        type = msg.type,
                        preview = msg.content.take(100),
                        threadRoute = threadRoute
                    )
                }

                // Cursor MUST track the OUTER wrap's created_at (matches the
                // relay `since` filter domain). msg.timestamp is the inner
                // rumor's real send time — that's for UI display, not cursor.
                val wrapTimestampSec = msg.wrapTimestamp / 1000
                if (wrapTimestampSec > latestTimestamp) {
                    latestTimestamp = wrapTimestampSec
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to process DM event", e)
            }
        }

        // Advance the shared cursor with a 60s back-off for safety against
        // out-of-order delivery from multiple relays. Go through the
        // atomic advance helper so foreground subscription advances
        // during the 30s collect window are not overwritten by our
        // stale `cursor` snapshot.
        val newCursor = (latestTimestamp - 60).coerceAtLeast(0L)
        userPreferences.advanceNostrSyncCursor(newCursor)
    }

    private suspend fun collectEventsWithTimeout(filter: String): List<String> {
        val collected = mutableListOf<String>()
        withTimeoutOrNull(30_000L) {
            // skipDedup: poll worker must see events even if foreground subscription
            // already added them to the relay pool's seenEventIds cache.
            // closeOnEose: complete as soon as all relays have sent their stored
            // events, instead of blocking for the full timeout.
            relayPool.subscribe(filter, skipDedup = true, closeOnEose = true).collect { json ->
                collected.add(json)
            }
        }
        return collected
    }

    // Reads from "locale_prefs" (same store as LanguageSection) — must not use
    // AppCompatDelegate.getApplicationLocales() which requires the main thread.
    private fun getCurrentAppLanguage(): String {
        val prefs = applicationContext.getSharedPreferences("locale_prefs", Context.MODE_PRIVATE)
        val userChoice = prefs.getString("user_language_choice", "system") ?: "system"
        return when (userChoice) {
            "de" -> "de"
            "en" -> "en"
            else -> {
                val sysLang = java.util.Locale.getDefault().language
                if (sysLang == "de") "de" else "en"
            }
        }
    }



    companion object {
        private const val TAG = "NotificationPollWorker"
        const val WORK_NAME = "notification_poll_periodic"
        // NIP-59 §"Wrapping": gift wrap created_at MAY be tweaked up to 2
        // days in either direction. Compensate when computing `since`.
        private const val NIP59_RANDOM_WINDOW_SECONDS = 2L * 24 * 60 * 60

        /**
         * Version of the periodic request built in [schedule]. Raise it whenever that request
         * changes (interval, constraints, backoff, initial delay): the next app start then
         * replaces the scheduled request once.
         */
        internal const val SPEC_VERSION = 1
        private const val SCHEDULE_PREFS = "notification_poll_schedule"
        private const val SCHEDULE_SPEC_KEY = "spec"

        /** Waits for WorkManager to apply an UPDATE; never blocks the caller. */
        private val scheduleScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        fun schedule(context: Context) {
            schedule(context, WorkManager.getInstance(context), scheduleScope)
        }

        /**
         * Runs in every Application.onCreate, also when JobScheduler starts the process cold for
         * this very poll. UPDATE on an unchanged request cancels that job needlessly (the work is
         * not running in the new process yet) and replaces it with a new generation; that is
         * scheduled again at once, but it opens a race in which the in-process scheduler starts
         * the new generation and Android's background block stops it before the replacement job
         * binds. KEEP leaves a scheduled or running poll alone and still enqueues one when none
         * exists (first start, or the work was cancelled). So UPDATE runs only when
         * [SPEC_VERSION] differs from the stored version.
         *
         * WorkManager applies the enqueue later on its own executor and reports a failure only in
         * the returned operation, so the version is stored once that operation has succeeded:
         * after a failure, or a process that died first, the next start updates again.
         */
        internal fun schedule(context: Context, workManager: WorkManager, scope: CoroutineScope) {
            val prefs = context.getSharedPreferences(SCHEDULE_PREFS, Context.MODE_PRIVATE)
            val policy = pollSchedulePolicy(prefs.getInt(SCHEDULE_SPEC_KEY, 0), SPEC_VERSION)

            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request = PeriodicWorkRequestBuilder<NotificationPollWorker>(
                15, TimeUnit.MINUTES
            )
                .setConstraints(constraints)
                .setInitialDelay(1, TimeUnit.MINUTES)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 5, TimeUnit.MINUTES)
                .build()

            val operation = workManager.enqueueUniquePeriodicWork(WORK_NAME, policy, request)
            if (policy != ExistingPeriodicWorkPolicy.UPDATE) return
            scope.launch {
                try {
                    operation.await()
                } catch (e: Throwable) {
                    // Also a cancelled operation or an Error, which WorkManager keeps in the
                    // operation too: nothing escapes here, nothing is stored, the next start updates.
                    Log.w(TAG, "event=notification_poll_schedule outcome=failed type=${e.javaClass.simpleName}")
                    return@launch
                }
                prefs.edit { putInt(SCHEDULE_SPEC_KEY, SPEC_VERSION) }
            }
        }

        /** KEEP while the scheduled request is the current version, UPDATE once after a change. */
        internal fun pollSchedulePolicy(stored: Int, current: Int): ExistingPeriodicWorkPolicy =
            if (stored == current) ExistingPeriodicWorkPolicy.KEEP else ExistingPeriodicWorkPolicy.UPDATE

        /**
         * One line per run for device tests: whether JobScheduler started it with a network
         * ("job") or the app's own scheduler did ("app"), what network the process sees, and the
         * attempt. No ids, no content.
         */
        internal fun logPollStart(jobNetwork: Network?, cm: ConnectivityManager?, attempt: Int) {
            val path = if (jobNetwork != null) "job" else "app"
            Log.i(TAG, "event=notification_poll path=$path net=${appNetwork(cm)} attempt=$attempt")
        }
    }
}

/**
 * Runs the community [leg] next to the worker's own [legs] and returns what [legs] decided: the
 * community leg never waits for them (their relays connect one after another and may take 30 s
 * each), never fails the worker and never asks WorkManager for a retry. A worker that is stopped
 * cancels both; the call ends once both have.
 */
internal suspend fun withCommunityLeg(
    legs: suspend () -> ListenableWorker.Result,
    leg: suspend () -> Unit,
): ListenableWorker.Result = coroutineScope {
    val community = launch {
        try {
            leg()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("NotificationPollWorker", "event=community_leg_error type=${e.javaClass.simpleName}")
        }
    }
    val result = legs()
    community.join()
    result
}

internal object AnnouncementPollingPolicy {
    fun allowsBackgroundFetch(enabled: Boolean): Boolean = enabled
}

/**
 * What this process sees of the network: "blocked" (the app's NetworkInfo reads BLOCKED: Android
 * holds its network back, e.g. its background block), "ok" (an active network) or "none". The
 * block is checked first: with a VPN that covers the app, the active network is the VPN's even
 * while the app is blocked. A SecurityException counts as "ok": it says nothing about a block.
 */
@Suppress("DEPRECATION") // NetworkInfo is the only place the blocked state shows for the app itself.
internal fun appNetwork(cm: ConnectivityManager?): String {
    if (cm == null) return "none"
    return try {
        when {
            cm.activeNetworkInfo?.detailedState == android.net.NetworkInfo.DetailedState.BLOCKED -> "blocked"
            cm.activeNetwork != null -> "ok"
            else -> "none"
        }
    } catch (e: SecurityException) {
        "ok"
    }
}
