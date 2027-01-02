package com.cruxcoach.android.ui.board

import com.cruxcoach.android.R
import com.cruxcoach.android.ble.BoardClimbLayer
import com.cruxcoach.android.ble.BoardLayerManager
import com.cruxcoach.android.ble.BoardLayerState
import com.cruxcoach.android.ble.BoardLayerStatus
import com.cruxcoach.android.ble.ConnectionState
import com.cruxcoach.android.ble.ExternalBoardLayer
import com.cruxcoach.android.ble.QuantumControllerSyncStatus
import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.domain.board.BoardHold
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A wall for a waiting climb that does what the test tells it. */
internal class FakeQuantumWall(
    initial: BoardLayerState = BoardLayerState(
        brand = BoardBrand.QUANTUM,
        layers = emptyList(),
        externalLayers = emptyList(),
        quantumSyncStatus = QuantumControllerSyncStatus.LIVE,
    ),
) : QuantumWaitingWall {
    data class Sent(val climbUuid: String, val slot: Int, val color: Int?)

    override val layers = MutableStateFlow(initial)
    override val connection = MutableStateFlow(ConnectionState.CONNECTED)
    override val localControl = MutableStateFlow(true)
    override val paused = MutableStateFlow(false)
    override var lastError: Int? = null

    val sent = mutableListOf<Sent>()
    val reverted = mutableListOf<Int>()
    val held = mutableListOf<Boolean>()
    val history = mutableListOf<String>()

    /** What a send does to the wall; the job it returns is the send. A lost send by default. */
    var onLight: (QuantumWaitingClimb, Int, Int?) -> Job? = { _, _, _ -> Job().apply { complete() } }

    override fun canLight(): Boolean = true

    override fun light(request: QuantumWaitingClimb, slot: Int, color: Int?): Job? {
        sent += Sent(request.climbUuid, slot, color)
        return onLight(request, slot, color)
    }

    override fun revertToWall(slot: Int) {
        reverted += slot
    }

    override fun holdConnection(hold: Boolean) {
        held += hold
    }

    override fun lit(request: QuantumWaitingClimb) {
        history += request.climbUuid
    }
}

/** A wait that nothing ever happens to, for tests of pages that only need one to exist. */
internal fun idleQuantumWaitingClimbs(): QuantumWaitingClimbs =
    QuantumWaitingClimbs(FakeQuantumWall(), CoroutineScope(Dispatchers.Unconfined))

@OptIn(ExperimentalCoroutinesApi::class)
class QuantumWaitingClimbsTest {
    private val green = BoardLayerManager.LAYER_COLORS[0]
    private val cyan = BoardLayerManager.LAYER_COLORS[1]
    private val magenta = BoardLayerManager.LAYER_COLORS[2]

    private fun holds(vararg placements: Int) = placements.map { BoardHold(it, 1) }

    private fun lit(slot: Int, climb: String, vararg placements: Int) = BoardClimbLayer(
        slot = slot,
        climbUuid = climb,
        routeUuid = "route-$slot",
        climbName = climb,
        angle = 40,
        userUuid = "user-$slot",
        color = cyan,
        holds = holds(*placements),
        status = BoardLayerStatus.CONFIRMED,
        confirmedRouteUuid = "route-$slot",
        confirmedColor = cyan,
        confirmedClimbUuid = climb,
        confirmedClimbName = climb,
        confirmedHolds = holds(*placements),
        confirmedRemainingSeconds = 300,
        wallCountsDown = true,
    )

    /** A plan in the rack that is not on the wall. */
    private fun planned(slot: Int, climb: String, vararg placements: Int) = BoardClimbLayer(
        slot = slot,
        climbUuid = climb,
        routeUuid = "route-$slot",
        climbName = climb,
        angle = 40,
        userUuid = "user-$slot",
        color = magenta,
        holds = holds(*placements),
        status = BoardLayerStatus.PREVIEW,
    )

    private fun theirs(vararg placements: Int) = ExternalBoardLayer(
        routeUuid = "their-route",
        userUuid = "their-user",
        color = green,
        remainingSeconds = 600,
        countsDown = true,
        climbUuid = "theirs",
        climbName = "Their climb",
        holds = holds(*placements),
    )

    private fun wallOf(vararg layers: BoardClimbLayer, others: List<ExternalBoardLayer> = emptyList()) =
        BoardLayerState(
            brand = BoardBrand.QUANTUM,
            layers = layers.toList(),
            externalLayers = others,
            quantumSyncStatus = QuantumControllerSyncStatus.LIVE,
        )

    /** Their route holds a hold the climb needs. */
    private fun blocked() = wallOf(others = listOf(theirs(5, 9)))

    /** Their route is somewhere else by now: another wall, and nothing in the way. */
    private fun free() = wallOf(others = listOf(theirs(20, 21)))

    private val climb = QuantumWaitingClimb(
        climbUuid = "mine",
        climbName = "Mine",
        angle = 40,
        holds = holds(5, 6),
        newColour = true,
        slot = null,
        color = cyan,
    )

    /** The send lights the climb: the wall shows it afterwards. */
    private fun FakeQuantumWall.lights() {
        onLight = { request, slot, _ ->
            layers.value = wallOf(lit(slot, request.climbUuid, 5, 6), others = layers.value.externalLayers)
            Job().apply { complete() }
        }
    }

    /** The wait on [wall], on the test's clock; it runs on by [slept] while the phone was asleep and no timer did. */
    private fun TestScope.waitingOn(wall: FakeQuantumWall, slept: () -> Long = { 0L }) =
        QuantumWaitingClimbs(wall, backgroundScope) { testScheduler.currentTime + slept() }

    private fun TestScope.pass(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    private fun TestScope.givenUp(waiting: QuantumWaitingClimbs): List<QuantumWaitingClimbs.GivenUp> {
        val seen = mutableListOf<QuantumWaitingClimbs.GivenUp>()
        backgroundScope.launch { waiting.gaveUp.collect { seen += it } }
        return seen
    }

    @Test
    fun `a waiting climb lights once its holds are free, with no page open`() = runTest {
        val wall = FakeQuantumWall(blocked()).apply { lights() }
        val waiting = waitingOn(wall)
        val litOn = mutableListOf<Int>()
        backgroundScope.launch { waiting.lit.collect { litOn += it } }
        runCurrent()

        assertTrue(waiting.wait(climb))
        runCurrent()
        assertTrue(wall.sent.isEmpty())
        assertEquals(climb, waiting.waiting.value)
        assertEquals(listOf(true), wall.held)

        wall.layers.value = free()
        runCurrent()

        assertEquals(1, wall.sent.size)
        assertEquals("mine", wall.sent.single().climbUuid)
        assertEquals(cyan, wall.sent.single().color)
        assertNull(waiting.waiting.value)
        assertEquals(listOf(wall.sent.single().slot), litOn)
        assertEquals(listOf("mine"), wall.history)
        assertEquals(listOf(true, false), wall.held)
    }

    @Test
    fun `a send that got lost is tried again by the clock, and after three the page is told`() = runTest {
        val wall = FakeQuantumWall(blocked())
        val waiting = waitingOn(wall)
        val gone = givenUp(waiting)
        runCurrent()
        waiting.wait(climb)

        wall.layers.value = free()
        runCurrent()
        assertEquals(1, wall.sent.size)
        assertNotNull(waiting.waiting.value)

        pass(QuantumWaitingClimbs.FAILED_RETRY_MS)
        assertEquals(2, wall.sent.size)
        assertNotNull(waiting.waiting.value)

        pass(QuantumWaitingClimbs.FAILED_RETRY_MS)
        assertEquals(3, wall.sent.size)
        assertNull(waiting.waiting.value)
        assertEquals(
            listOf(QuantumWaitingClimbs.GivenUp("mine", R.string.board_send_error_send_failed)),
            gone,
        )

        pass(10 * QuantumWaitingClimbs.FAILED_RETRY_MS)
        assertEquals(3, wall.sent.size)
        assertTrue(wall.history.isEmpty())
        assertEquals(listOf(true, false), wall.held)
    }

    @Test
    fun `a climb the wall refused is tried again on a different wall, and by the clock on the same`() = runTest {
        val wall = FakeQuantumWall(blocked())
        wall.lastError = R.string.board_layer_error_shared_hold
        val waiting = waitingOn(wall)
        runCurrent()
        waiting.wait(climb)

        wall.layers.value = free()
        runCurrent()
        assertEquals(1, wall.sent.size)

        // The same routes, their time has run on: a route list alone starts nothing.
        wall.layers.value = wallOf(others = listOf(theirs(20, 21).copy(remainingSeconds = 590)))
        pass(QuantumWaitingClimbs.REFUSED_RETRY_MS - 1_000)
        assertEquals(1, wall.sent.size)

        // What was in the way may have gone off without the list showing it.
        pass(1_000)
        assertEquals(2, wall.sent.size)
        assertNotNull(waiting.waiting.value)

        wall.layers.value = wallOf()
        runCurrent()
        assertEquals(3, wall.sent.size)
    }

    @Test
    fun `a climb the lamp has just been refused is not sent again with the next route list`() = runTest {
        val wall = FakeQuantumWall(free())
        val waiting = waitingOn(wall)
        runCurrent()

        assertTrue(waiting.wait(climb, refused = true))
        wall.layers.value = wallOf(others = listOf(theirs(20, 21).copy(remainingSeconds = 590)))
        pass(10_000)
        assertTrue(wall.sent.isEmpty())

        wall.layers.value = wallOf()
        runCurrent()
        assertEquals(1, wall.sent.size)
    }

    @Test
    fun `a climb that cannot light ends its wait after half an hour`() = runTest {
        val wall = FakeQuantumWall(blocked())
        val waiting = waitingOn(wall)
        val gone = givenUp(waiting)
        runCurrent()
        waiting.wait(climb)

        pass(QuantumWaitingClimbs.MAX_WAIT_MS - 1_000)
        assertNotNull(waiting.waiting.value)

        pass(1_000)
        assertNull(waiting.waiting.value)
        assertEquals(listOf(QuantumWaitingClimbs.GivenUp("mine", null)), gone)
        assertTrue(wall.sent.isEmpty())
        assertEquals(listOf(true, false), wall.held)
    }

    @Test
    fun `the wait ends with the connection and lights nothing after a reconnect`() = runTest {
        val wall = FakeQuantumWall(blocked()).apply { lights() }
        val waiting = waitingOn(wall)
        runCurrent()
        waiting.wait(climb)

        wall.connection.value = ConnectionState.DISCONNECTED
        runCurrent()
        assertNull(waiting.waiting.value)
        assertEquals(listOf(true, false), wall.held)

        wall.connection.value = ConnectionState.CONNECTED
        wall.layers.value = free()
        pass(60_000)
        assertTrue(wall.sent.isEmpty())
    }

    @Test
    fun `nothing waits without a connection`() = runTest {
        val wall = FakeQuantumWall(blocked())
        wall.connection.value = ConnectionState.DISCONNECTED
        val waiting = waitingOn(wall)
        runCurrent()

        assertFalse(waiting.wait(climb))
        assertNull(waiting.waiting.value)
        assertTrue(wall.held.isEmpty())
    }

    @Test
    fun `a send of an open page goes first`() = runTest {
        val wall = FakeQuantumWall(blocked()).apply { lights() }
        val waiting = waitingOn(wall)
        var pageSends = true
        val page = { pageSends }
        waiting.attachPage(page)
        runCurrent()
        waiting.wait(climb)

        wall.layers.value = free()
        pass(QuantumWaitingClimbs.RETRY_MS)
        assertTrue(wall.sent.isEmpty())

        pageSends = false
        pass(QuantumWaitingClimbs.RETRY_MS)
        assertEquals(1, wall.sent.size)
        assertNull(waiting.waiting.value)
    }

    @Test
    fun `a page that is gone does not hold the waiting climb back`() = runTest {
        val wall = FakeQuantumWall(blocked()).apply { lights() }
        val waiting = waitingOn(wall)
        val page = { true }
        waiting.attachPage(page)
        runCurrent()
        waiting.wait(climb)
        waiting.detachPage(page)

        wall.layers.value = free()
        runCurrent()
        assertEquals(1, wall.sent.size)
    }

    @Test
    fun `a plan somebody else is preparing goes first, however often the wall is looked at`() = runTest {
        val wall = FakeQuantumWall(blocked()).apply { lights() }
        val waiting = waitingOn(wall)
        runCurrent()
        waiting.wait(climb)

        // The route list comes in again and again meanwhile; each is a look at the wall.
        repeat(12) { tick ->
            wall.layers.value = wallOf(
                planned(2, "playlist", 30, 31),
                others = listOf(theirs(20, 21).copy(remainingSeconds = 590 - tick)),
            )
            pass(500)
        }
        assertTrue(wall.sent.isEmpty())
        assertTrue(wall.reverted.isEmpty())

        // It went to the wall: nothing of it is touched, and the climb lights next to it.
        wall.layers.value = wallOf(lit(2, "playlist", 30, 31), others = listOf(theirs(20, 21)))
        runCurrent()
        assertEquals(1, wall.sent.size)
        assertTrue(wall.reverted.isEmpty())
        assertNull(waiting.waiting.value)
    }

    @Test
    fun `a plan that was left behind is taken away after a while`() = runTest {
        val wall = FakeQuantumWall(blocked())
        val waiting = waitingOn(wall)
        runCurrent()
        waiting.wait(climb)

        wall.layers.value = wallOf(planned(2, "left over", 30, 31), others = listOf(theirs(20, 21)))
        pass(QuantumWaitingClimbs.PLANNED_GRACE_MS - QuantumWaitingClimbs.RETRY_MS)
        assertTrue(wall.sent.isEmpty())
        assertTrue(wall.reverted.isEmpty())

        pass(2 * QuantumWaitingClimbs.RETRY_MS)
        assertEquals(listOf(2), wall.reverted)
        assertEquals(1, wall.sent.size)
    }

    @Test
    fun `a new plan in the place of an old one gets its own time`() = runTest {
        val wall = FakeQuantumWall(blocked())
        val waiting = waitingOn(wall)
        runCurrent()
        waiting.wait(climb)

        wall.layers.value = wallOf(planned(2, "first", 30, 31), others = listOf(theirs(20, 21)))
        pass(QuantumWaitingClimbs.PLANNED_GRACE_MS - QuantumWaitingClimbs.RETRY_MS)
        wall.layers.value = wallOf(planned(2, "second", 32, 33), others = listOf(theirs(20, 21)))
        pass(QuantumWaitingClimbs.PLANNED_GRACE_MS - QuantumWaitingClimbs.RETRY_MS)
        assertTrue(wall.sent.isEmpty())
        assertTrue(wall.reverted.isEmpty())

        pass(2 * QuantumWaitingClimbs.RETRY_MS)
        assertEquals(listOf(2), wall.reverted)
        assertEquals(1, wall.sent.size)
    }

    @Test
    fun `a command of the climber stops the send and the climb keeps waiting`() = runTest {
        val wall = FakeQuantumWall(blocked())
        val send = Job()
        wall.onLight = { _, _, _ -> send }
        val waiting = waitingOn(wall)
        runCurrent()
        waiting.wait(climb)
        wall.layers.value = free()
        runCurrent()
        assertTrue(waiting.sending)

        waiting.yieldToCommand()
        runCurrent()
        assertTrue(send.isCancelled)
        assertFalse(waiting.sending)
        assertEquals(climb, waiting.waiting.value)

        wall.lights()
        pass(QuantumWaitingClimbs.RETRY_MS)
        assertEquals(2, wall.sent.size)
        assertNull(waiting.waiting.value)
    }

    @Test
    fun `giving the wait up stops a send that is on its way`() = runTest {
        val wall = FakeQuantumWall(blocked())
        val send = Job()
        wall.onLight = { _, _, _ -> send }
        val waiting = waitingOn(wall)
        val gone = givenUp(waiting)
        runCurrent()
        waiting.wait(climb)
        wall.layers.value = free()
        runCurrent()

        waiting.stop()
        runCurrent()
        assertTrue(send.isCancelled)
        assertNull(waiting.waiting.value)
        assertEquals(listOf(true, false), wall.held)

        wall.layers.value = wallOf()
        pass(QuantumWaitingClimbs.MAX_WAIT_MS)
        assertEquals(1, wall.sent.size)
        assertTrue(gone.isEmpty())
    }

    @Test
    fun `a session that takes the wall over ends the wait at once`() = runTest {
        val wall = FakeQuantumWall(blocked()).apply { lights() }
        val waiting = waitingOn(wall)
        runCurrent()
        waiting.wait(climb)

        wall.localControl.value = false
        runCurrent()

        assertNull(waiting.waiting.value)
        assertEquals(listOf(true, false), wall.held)
        assertFalse(waiting.wait(climb))

        wall.layers.value = free()
        pass(60_000)
        assertTrue(wall.sent.isEmpty())
    }

    @Test
    fun `opening the PaintBox editor ends the wait at once`() = runTest {
        val wall = FakeQuantumWall(blocked()).apply { lights() }
        val waiting = waitingOn(wall)
        runCurrent()
        waiting.wait(climb)

        wall.paused.value = true
        runCurrent()

        assertNull(waiting.waiting.value)
        assertEquals(listOf(true, false), wall.held)

        wall.paused.value = false
        wall.layers.value = free()
        pass(60_000)
        assertTrue(wall.sent.isEmpty())
    }

    @Test
    fun `opening the PaintBox editor stops a send that is on its way`() = runTest {
        val wall = FakeQuantumWall(blocked())
        val send = Job()
        wall.onLight = { _, _, _ -> send }
        val waiting = waitingOn(wall)
        runCurrent()
        waiting.wait(climb)
        wall.layers.value = free()
        runCurrent()
        assertTrue(waiting.sending)

        wall.paused.value = true
        runCurrent()

        assertTrue(send.isCancelled)
        assertNull(waiting.waiting.value)
        assertEquals(listOf(true, false), wall.held)
    }

    @Test
    fun `a phone that slept through the half hour lights nothing when it wakes`() = runTest {
        val wall = FakeQuantumWall(blocked()).apply { lights() }
        var slept = 0L
        val waiting = waitingOn(wall) { slept }
        val gone = givenUp(waiting)
        runCurrent()
        waiting.wait(climb)

        // In a pocket no timer runs, and the route that was in the way runs out meanwhile.
        slept = QuantumWaitingClimbs.MAX_WAIT_MS
        wall.layers.value = free()
        runCurrent()

        assertTrue(wall.sent.isEmpty())
        assertNull(waiting.waiting.value)
        assertEquals(listOf(QuantumWaitingClimbs.GivenUp("mine", null)), gone)
        assertEquals(listOf(true, false), wall.held)
    }

    @Test
    fun `one climb waits at a time and the connection is held once`() = runTest {
        val wall = FakeQuantumWall(blocked())
        val waiting = waitingOn(wall)
        runCurrent()

        waiting.wait(climb)
        val other = climb.copy(climbUuid = "other", climbName = "Other")
        waiting.wait(other)

        assertEquals(other, waiting.waiting.value)
        assertEquals(listOf(true), wall.held)

        waiting.stopIfWaiting("mine")
        assertEquals(other, waiting.waiting.value)
        waiting.stopIfWaiting("other")
        assertNull(waiting.waiting.value)
    }
}
