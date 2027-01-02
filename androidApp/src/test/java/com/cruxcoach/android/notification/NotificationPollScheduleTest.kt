package com.cruxcoach.android.notification

import android.app.Application
import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.Operation
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The 15-minute poll is planned in every Application.onCreate, also when JobScheduler starts the
 * process cold for that very poll. UPDATE on an unchanged request cancels that job needlessly
 * (WorkerUpdater: the work is not enqueued in the new process yet, so scheduler.cancel) and puts
 * a new generation in its place. That one is scheduled again at once, but the swap opens a race in
 * which the in-process scheduler starts the new generation and Android's background block stops
 * it before the replacement job binds. App start therefore keeps the poll (KEEP) and replaces the
 * request (UPDATE) only once after [NotificationPollWorker.SPEC_VERSION] changed.
 *
 * WorkManager applies an enqueue later on its own executor and reports a failure only in the
 * returned [Operation], so the version is stored once that operation has succeeded.
 *
 * Callers and cancellations as of this change: the only caller of schedule() is
 * CruxCoachApp.onCreate, and nothing cancels [NotificationPollWorker.WORK_NAME] (no
 * cancelUniqueWork, cancelAllWork or pruneWork in the app). Should a switch ever cancel the poll
 * and plan it again through schedule(), KEEP still plans it: WorkManager's KEEP does nothing only
 * while work of that name is ENQUEUED or RUNNING, and otherwise (none, or cancelled) enqueues the
 * new request (EnqueueRunnable in 2.11.2). The stored version says which request was last put in
 * place, not that one is scheduled, so a cancellation never has to reset it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class NotificationPollScheduleTest {

    private val context: Context get() = RuntimeEnvironment.getApplication()

    /** What escaped the scope's coroutines; in the app that would crash the process. */
    private val uncaught = mutableListOf<Throwable>()

    /** Waits for the operation in the thread that completes it, so the outcome shows at once. */
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Unconfined + CoroutineExceptionHandler { _, e -> uncaught += e },
    )

    @Before
    fun setUp() {
        ShadowLog.clear()
        ShadowLog.stream = null
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun storedVersion(): Int? {
        val prefs = context.getSharedPreferences("notification_poll_schedule", Context.MODE_PRIVATE)
        return if (prefs.contains("spec")) prefs.getInt("spec", 0) else null
    }

    private fun succeeded(): ListenableFuture<Operation.State.SUCCESS> =
        SettableFuture.create<Operation.State.SUCCESS>().apply { set(Operation.SUCCESS) }

    /**
     * A WorkManager that records the policies and requests it is handed and answers with an
     * operation whose result is [result].
     */
    private fun recordingWorkManager(
        policies: MutableList<ExistingPeriodicWorkPolicy>,
        requests: MutableList<PeriodicWorkRequest> = mutableListOf(),
        result: ListenableFuture<Operation.State.SUCCESS> = succeeded(),
    ): WorkManager {
        val operation = mockk<Operation> { every { this@mockk.result } returns result }
        val wm = mockk<WorkManager>(relaxed = true)
        every {
            wm.enqueueUniquePeriodicWork(NotificationPollWorker.WORK_NAME, capture(policies), capture(requests))
        } returns operation
        return wm
    }

    @Test
    fun `policy keeps the current version and updates any other once`() {
        assertEquals(ExistingPeriodicWorkPolicy.UPDATE, NotificationPollWorker.pollSchedulePolicy(0, 1))
        assertEquals(ExistingPeriodicWorkPolicy.KEEP, NotificationPollWorker.pollSchedulePolicy(1, 1))
        assertEquals(ExistingPeriodicWorkPolicy.UPDATE, NotificationPollWorker.pollSchedulePolicy(2, 1))
    }

    @Test
    fun `the first start updates, every later start keeps the scheduled poll`() {
        val policies = mutableListOf<ExistingPeriodicWorkPolicy>()
        val wm = recordingWorkManager(policies)

        NotificationPollWorker.schedule(context, wm, scope)
        NotificationPollWorker.schedule(context, wm, scope)
        NotificationPollWorker.schedule(context, wm, scope)

        assertEquals(
            listOf(ExistingPeriodicWorkPolicy.UPDATE, ExistingPeriodicWorkPolicy.KEEP, ExistingPeriodicWorkPolicy.KEEP),
            policies,
        )
    }

    @Test
    fun `a request stored under another version is replaced once`() {
        context.getSharedPreferences("notification_poll_schedule", Context.MODE_PRIVATE).edit()
            .putInt("spec", NotificationPollWorker.SPEC_VERSION + 1)
            .commit()
        val policies = mutableListOf<ExistingPeriodicWorkPolicy>()
        val wm = recordingWorkManager(policies)

        NotificationPollWorker.schedule(context, wm, scope)
        NotificationPollWorker.schedule(context, wm, scope)

        assertEquals(listOf(ExistingPeriodicWorkPolicy.UPDATE, ExistingPeriodicWorkPolicy.KEEP), policies)
    }

    @Test
    fun `the request itself is unchanged`() {
        val requests = mutableListOf<PeriodicWorkRequest>()
        val wm = recordingWorkManager(mutableListOf(), requests)

        NotificationPollWorker.schedule(context, wm, scope) // UPDATE
        NotificationPollWorker.schedule(context, wm, scope) // KEEP

        assertEquals(2, requests.size)
        for (request in requests) {
            val spec = request.workSpec
            assertEquals(NotificationPollWorker::class.java.name, spec.workerClassName)
            assertEquals(TimeUnit.MINUTES.toMillis(15), spec.intervalDuration)
            assertEquals(TimeUnit.MINUTES.toMillis(15), spec.flexDuration)
            assertEquals(NetworkType.CONNECTED, spec.constraints.requiredNetworkType)
            assertEquals(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build(), spec.constraints)
            assertEquals(BackoffPolicy.EXPONENTIAL, spec.backoffPolicy)
            assertEquals(TimeUnit.MINUTES.toMillis(5), spec.backoffDelayDuration)
            assertEquals(TimeUnit.MINUTES.toMillis(1), spec.initialDelay)
        }
    }

    @Test
    fun `the version is stored once the update succeeded, then the next start keeps`() {
        val result = SettableFuture.create<Operation.State.SUCCESS>()
        val policies = mutableListOf<ExistingPeriodicWorkPolicy>()

        NotificationPollWorker.schedule(context, recordingWorkManager(policies, result = result), scope)
        assertNull(storedVersion())

        result.set(Operation.SUCCESS)
        assertEquals(NotificationPollWorker.SPEC_VERSION, storedVersion())

        NotificationPollWorker.schedule(context, recordingWorkManager(policies), scope)
        assertEquals(listOf(ExistingPeriodicWorkPolicy.UPDATE, ExistingPeriodicWorkPolicy.KEEP), policies)
    }

    @Test
    fun `a failed update stores no version, so the next start updates again`() {
        val result = SettableFuture.create<Operation.State.SUCCESS>()
        val policies = mutableListOf<ExistingPeriodicWorkPolicy>()

        NotificationPollWorker.schedule(context, recordingWorkManager(policies, result = result), scope)
        result.setException(IllegalStateException("database unavailable"))

        assertNull(storedVersion())
        assertEquals(
            listOf("event=notification_poll_schedule outcome=failed type=IllegalStateException"),
            ShadowLog.getLogsForTag("NotificationPollWorker").map { it.msg },
        )

        NotificationPollWorker.schedule(context, recordingWorkManager(policies), scope)
        assertEquals(listOf(ExistingPeriodicWorkPolicy.UPDATE, ExistingPeriodicWorkPolicy.UPDATE), policies)
        assertEquals(NotificationPollWorker.SPEC_VERSION, storedVersion())
    }

    @Test
    fun `an update that fails with an Error stores no version and does not crash`() {
        // WorkManager's launchOperation catches Throwable, so an Error ends up in the operation too.
        val result = SettableFuture.create<Operation.State.SUCCESS>()
        val policies = mutableListOf<ExistingPeriodicWorkPolicy>()

        NotificationPollWorker.schedule(context, recordingWorkManager(policies, result = result), scope)
        result.setException(LinkageError("update failed"))

        assertEquals(emptyList<Throwable>(), uncaught)
        assertNull(storedVersion())
        assertEquals(
            listOf("event=notification_poll_schedule outcome=failed type=LinkageError"),
            ShadowLog.getLogsForTag("NotificationPollWorker").map { it.msg },
        )

        NotificationPollWorker.schedule(context, recordingWorkManager(policies), scope)
        assertEquals(listOf(ExistingPeriodicWorkPolicy.UPDATE, ExistingPeriodicWorkPolicy.UPDATE), policies)
    }

    @Test
    fun `an update that never completes stores no version`() {
        // The process died before WorkManager applied the update.
        val policies = mutableListOf<ExistingPeriodicWorkPolicy>()

        NotificationPollWorker.schedule(
            context,
            recordingWorkManager(policies, result = SettableFuture.create<Operation.State.SUCCESS>()),
            scope,
        )
        assertNull(storedVersion())

        NotificationPollWorker.schedule(context, recordingWorkManager(policies), scope)
        assertEquals(listOf(ExistingPeriodicWorkPolicy.UPDATE, ExistingPeriodicWorkPolicy.UPDATE), policies)
    }
}
