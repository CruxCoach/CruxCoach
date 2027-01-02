package com.cruxcoach.android.ui.board

import com.cruxcoach.android.ble.QueueItem
import com.cruxcoach.android.data.ClimbAtAngle
import com.cruxcoach.android.data.ClimbDisplayInfo
import com.cruxcoach.android.data.ClimbNameResolver
import com.cruxcoach.android.data.GradeScale
import com.cruxcoach.android.data.SessionQueueManager
import com.cruxcoach.android.data.SessionQueueState
import com.cruxcoach.android.data.UserPreferences
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/** The rows of the queue sheet: the grade follows the row's angle and the scale set now. */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionQueueViewModelTest {
    private val scale = MutableStateFlow(GradeScale.FRENCH)
    private val queue = MutableStateFlow(
        SessionQueueState(queue = listOf(QueueItem("a", 40), QueueItem("a", 25), QueueItem("gone", 40)), currentIndex = 0),
    )

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    @Test fun `a climb queued at two angles has two grades, and both follow the scale`() = runBlocking {
        val resolver = mockk<ClimbNameResolver> {
            every { resolveInfo("a", 40) } returns ClimbDisplayInfo("Alpha", 20.0)
            every { resolveInfo("a", 25) } returns ClimbDisplayInfo("Alpha", 16.0)
            every { resolveInfo("gone", 40) } returns null
        }
        val viewModel = SessionQueueViewModel(
            queueManager = mockk<SessionQueueManager>(relaxed = true) { every { state } returns queue },
            gattBridge = mockk(relaxed = true),
            climbNameResolver = resolver,
            playback = mockk(relaxed = true),
            userPreferences = mockk<UserPreferences>(relaxed = true) { every { gradeScale } returns scale },
            climbNavState = mockk(relaxed = true),
        )
        suspend fun rows(ready: (Map<ClimbAtAngle, QueueRowInfo>) -> Boolean) =
            withTimeout(5_000) { viewModel.climbInfos.first(ready) }

        val french = rows { it.size == 2 }
        assertEquals("6c", french[ClimbAtAngle("a", 40)]?.gradeLabel)
        assertEquals("6a", french[ClimbAtAngle("a", 25)]?.gradeLabel)

        scale.value = GradeScale.V_SCALE
        val v = rows { it[ClimbAtAngle("a", 40)]?.gradeLabel?.startsWith("V") == true }
        assertEquals("V5", v[ClimbAtAngle("a", 40)]?.gradeLabel)
        assertEquals("V3", v[ClimbAtAngle("a", 25)]?.gradeLabel)
    }
}
