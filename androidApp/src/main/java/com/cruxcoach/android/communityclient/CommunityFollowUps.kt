package com.cruxcoach.android.communityclient

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.util.concurrent.TimeUnit

/** The checks shortly after the app left the screen, as they are planned; tests fake it. */
internal interface FollowUpScheduler {
    /** Replaces the follow-ups that still wait with new ones from now. */
    fun schedule()

    /** The follow-ups that still wait go. */
    fun cancel()
}

/**
 * Three checks for notifications shortly after the app left the screen, at about 1, 3 and 8
 * minutes ([DELAYS_MINUTES]): a reply that comes while the user may still wait for one notifies
 * within a few minutes, not only with the next 15-minute run. One-time work that needs a network,
 * under one name: each time the app leaves the screen the three replace those that still wait,
 * and coming back cancels them ([CommunityForeground]).
 */
internal class CommunityFollowUps(private val work: () -> WorkManager) : FollowUpScheduler {
    constructor(context: Context) : this({ WorkManager.getInstance(context) })

    override fun schedule() {
        work().enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.REPLACE, requests())
    }

    override fun cancel() {
        work().cancelUniqueWork(WORK_NAME)
    }

    companion object {
        const val WORK_NAME = "community_notify_follow_up"

        /** After the app left the screen; the session itself stays for the first minute. */
        val DELAYS_MINUTES = listOf(1L, 3L, 8L)

        fun requests(): List<OneTimeWorkRequest> = DELAYS_MINUTES.map { minutes ->
            OneTimeWorkRequestBuilder<CommunityFollowUpWorker>()
                .setInitialDelay(minutes, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
        }
    }
}

/**
 * One of the follow-ups ([CommunityFollowUps]): the community check alone, with its one exception
 * to the 10-minute gap ([CommunityNotifier.FOLLOW_UP_GAP_SECONDS]). It never fails and never retries.
 */
@HiltWorker
class CommunityFollowUpWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val notifier: CommunityNotifier,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        notifier.run(followUp = true)
        return Result.success()
    }
}
