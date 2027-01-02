package com.cruxcoach.android.data

import androidx.lifecycle.Lifecycle
import com.cruxcoach.android.ble.ConnectionState
import com.cruxcoach.android.ble.NearbyClimb
import com.cruxcoach.android.ble.NearbyClimbScanner
import com.cruxcoach.android.ble.NearbyScanUse
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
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

    private val scanner = mockk<NearbyClimbScanner>(relaxed = true) {
        every { nearbyClimbs } returns this@NearbyPresenceManagerTest.nearbyClimbs
        every { nearbySessions } returns MutableStateFlow(emptyList())
        every { setUse(any()) } answers { uses += firstArg<NearbyScanUse>() }
    }
    private val uses = mutableListOf<NearbyScanUse>()
    private val queue = MutableStateFlow(SessionQueueState())
    private val app = MutableStateFlow(Lifecycle.State.RESUMED)
    private val link = MutableStateFlow(ConnectionState.DISCONNECTED)

    private fun TestScope.manager() = NearbyPresenceManager(
        scanner,
        resolver,
        mockk { every { lastClimb } returns MutableStateFlow(null) },
        mockk { every { state } returns queue },
        revision, changes, backgroundScope, UnconfinedTestDispatcher(testScheduler), app, link,
    )

    private fun TestScope.use(): NearbyScanUse? {
        testScheduler.advanceTimeBy(6_000)
        return uses.lastOrNull()
    }

    @Test fun `off screen nobody is looked for, unless a board or a shared session needs it`() = runTest(UnconfinedTestDispatcher()) {
        manager()
        assertNull("on screen the scan runs as asked for", use())

        // A glance at another app costs no scan.
        app.value = Lifecycle.State.CREATED
        testScheduler.advanceTimeBy(1_000)
        app.value = Lifecycle.State.RESUMED
        assertNull(use())

        app.value = Lifecycle.State.CREATED
        assertEquals(NearbyScanUse.OFF, use())
        link.value = ConnectionState.CONNECTED
        assertEquals(NearbyScanUse.LOW, use())
        // A playlist of one's own is not on the air.
        queue.value = SessionQueueState(role = SessionRole.HOST, isPlaylist = true)
        assertEquals(NearbyScanUse.LOW, use())
        queue.value = SessionQueueState(role = SessionRole.HOST, visibility = SessionVisibility.JOINABLE)
        assertEquals(NearbyScanUse.FULL, use())
        queue.value = SessionQueueState()
        link.value = ConnectionState.DISCONNECTED
        assertEquals(NearbyScanUse.OFF, use())
        app.value = Lifecycle.State.STARTED
        assertEquals(NearbyScanUse.FULL, use())
    }

    @Test fun `an app that Android starts off screen does not look around`() = runTest(UnconfinedTestDispatcher()) {
        app.value = Lifecycle.State.INITIALIZED
        manager()
        verifyOrder {
            scanner.setUse(NearbyScanUse.OFF)
            scanner.startScan(any())
        }
    }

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
