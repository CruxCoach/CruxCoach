package com.cruxcoach.android.data

import com.cruxcoach.android.ble.NearbyClimb
import com.cruxcoach.android.ble.NearbyClimbScanner
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A climb the catalogue lacks costs a scan of the whole table, so it must not be looked up over and over. */
@OptIn(ExperimentalCoroutinesApi::class)
class NearbyPresenceManagerTest {
    private val nearbyClimbs = MutableStateFlow<List<NearbyClimb>>(emptyList())
    private val revision = MutableStateFlow(0)
    private val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 100)
    private val resolver = mockk<ClimbNameResolver> { every { resolveInfo(any(), any()) } returns null }

    private fun TestScope.manager() = NearbyPresenceManager(
        mockk<NearbyClimbScanner>(relaxed = true) {
            every { nearbyClimbs } returns this@NearbyPresenceManagerTest.nearbyClimbs
            every { nearbySessions } returns MutableStateFlow(emptyList())
        },
        resolver,
        mockk { every { lastClimb } returns MutableStateFlow(null) },
        mockk { every { state } returns MutableStateFlow(SessionQueueState()) },
        revision, changes, backgroundScope, UnconfinedTestDispatcher(testScheduler),
    )

    private fun nearby(uuid: String, rssi: Int = -50) = NearbyClimb(uuid, 40, rssi, 0L, "AA:01", false)
    private fun lookups(uuid: String, times: Int) = verify(exactly = times) { resolver.resolveInfo(uuid, 40) }

    @Test fun `an unknown climb waits for new data`() = runTest(UnconfinedTestDispatcher()) {
        val manager = manager()
        nearbyClimbs.value = listOf(nearby("x"))
        lookups("x", 1)
        // Seen again and again, gone and back: nothing new to find.
        repeat(5) { nearbyClimbs.value = listOf(nearby("x", rssi = -60 - it)) }
        nearbyClimbs.value = emptyList()
        nearbyClimbs.value = listOf(nearby("x"))
        lookups("x", 1)

        // A sync writes a climb every 100 ms for a minute: at once, then every 30 s.
        repeat(600) { changes.tryEmit(Unit); testScheduler.advanceTimeBy(100) }
        lookups("x", 3)
        assertNull(manager.climbInfos.value[ClimbAtAngle("x", 40)])

        every { resolver.resolveInfo("x", 40) } returns ClimbDisplayInfo("X", 20.0)
        revision.value++
        lookups("x", 4)
        assertEquals("X", manager.climbInfos.value[ClimbAtAngle("x", 40)]?.name)
    }

    @Test fun `a known climb is looked at again at most once a second`() = runTest(UnconfinedTestDispatcher()) {
        every { resolver.resolveInfo("a", 40) } returns ClimbDisplayInfo("A", null)
        val manager = manager()
        nearbyClimbs.value = listOf(nearby("a"))
        lookups("a", 1)
        repeat(100) { changes.tryEmit(Unit); testScheduler.advanceTimeBy(100) }
        lookups("a", 11)
        every { resolver.resolveInfo("a", 40) } returns ClimbDisplayInfo("A", 20.0)
        changes.tryEmit(Unit)
        testScheduler.advanceTimeBy(1_001)
        assertEquals(20.0, manager.climbInfos.value[ClimbAtAngle("a", 40)]?.difficultyAverage)
    }
}
