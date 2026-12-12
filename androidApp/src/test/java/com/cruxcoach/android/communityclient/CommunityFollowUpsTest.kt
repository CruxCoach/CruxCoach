package com.cruxcoach.android.communityclient

import android.app.Application
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkManager
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The follow-up checks after the app left the screen (3.1d): three one-time checks at 1, 3 and 8
 * minutes that need a network, under one name, so each leave replaces those that wait and coming
 * back cancels them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class CommunityFollowUpsTest {
    @Test
    fun threeChecks_atOneThreeAndEightMinutes_withANetwork() {
        val requests = CommunityFollowUps.requests()
        assertEquals(listOf(1L, 3L, 8L).map(TimeUnit.MINUTES::toMillis), requests.map { it.workSpec.initialDelay })
        assertTrue(requests.all { it.workSpec.workerClassName == CommunityFollowUpWorker::class.java.name })
        assertTrue(requests.all { it.workSpec.constraints.requiredNetworkType == NetworkType.CONNECTED })
        assertEquals(3, requests.map { it.id }.toSet().size)
    }

    @Test
    fun eachLeave_replacesTheThreeThatWait_andComingBackCancelsThem() {
        val work = mockk<WorkManager>(relaxed = true)
        val followUps = CommunityFollowUps { work }

        followUps.schedule()
        followUps.schedule()
        followUps.cancel()

        val planned = mutableListOf<List<OneTimeWorkRequest>>()
        verifyOrder {
            work.enqueueUniqueWork(CommunityFollowUps.WORK_NAME, ExistingWorkPolicy.REPLACE, capture(planned))
            work.enqueueUniqueWork(CommunityFollowUps.WORK_NAME, ExistingWorkPolicy.REPLACE, capture(planned))
            work.cancelUniqueWork(CommunityFollowUps.WORK_NAME)
        }
        assertEquals(listOf(3, 3), planned.map { it.size })
        verify(exactly = 2) { work.enqueueUniqueWork(any(), any(), any<List<OneTimeWorkRequest>>()) }
    }
}
