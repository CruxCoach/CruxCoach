package com.cruxcoach.android.ui.board

import com.cruxcoach.android.ble.BoardClimbLayer
import com.cruxcoach.android.ble.BoardLayerManager
import com.cruxcoach.android.ble.BoardLayerState
import com.cruxcoach.android.ble.BoardLayerStatus
import com.cruxcoach.android.ble.ExternalBoardLayer
import com.cruxcoach.android.ble.QuantumControllerSyncStatus
import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.domain.board.BoardHold
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rules of "colour instead of layers": what the lamp does, which colour it shows, when it waits. */
class QuantumWallColourPolicyTest {
    private val green = BoardLayerManager.LAYER_COLORS[0]
    private val cyan = BoardLayerManager.LAYER_COLORS[1]
    private val magenta = BoardLayerManager.LAYER_COLORS[2]
    private val yellow = BoardLayerManager.LAYER_COLORS[3]

    private fun holds(vararg placements: Int) = placements.map { BoardHold(it, 1) }

    private fun own(slot: Int, vararg placements: Int, remaining: Int? = 1800) = BoardClimbLayer(
        slot = slot,
        climbUuid = "climb-$slot",
        routeUuid = "route-$slot",
        climbName = "Climb $slot",
        angle = 40,
        userUuid = "user-$slot",
        color = BoardLayerManager.LAYER_COLORS[slot],
        holds = holds(*placements),
        status = BoardLayerStatus.CONFIRMED,
        confirmedRouteUuid = "route-$slot",
        confirmedColor = BoardLayerManager.LAYER_COLORS[slot],
        confirmedClimbUuid = "climb-$slot",
        confirmedClimbName = "Climb $slot",
        confirmedHolds = holds(*placements),
        confirmedRemainingSeconds = remaining,
        wallCountsDown = remaining != null,
    )

    private fun other(color: Int, vararg placements: Int, remaining: Int = 600, climb: String? = "theirs-$color") =
        ExternalBoardLayer(
            routeUuid = "their-route-$color",
            userUuid = "their-user-$color",
            color = color,
            remainingSeconds = remaining,
            countsDown = true,
            climbUuid = climb,
            climbName = climb?.let { "Their climb" },
            holds = holds(*placements).takeIf { climb != null },
        )

    private fun wall(vararg layers: BoardClimbLayer, others: List<ExternalBoardLayer> = emptyList()) = BoardLayerState(
        brand = BoardBrand.QUANTUM,
        layers = layers.toList(),
        externalLayers = others,
        quantumSyncStatus = QuantumControllerSyncStatus.LIVE,
    )

    private fun plan(
        state: BoardLayerState,
        climb: String = "page",
        placements: Set<Int> = setOf(50, 51),
        newColour: Boolean = false,
        lampSlot: Int? = null,
        waiting: QuantumWaitingClimb? = null,
    ) = QuantumWallColourPolicy.lampPlan(state, climb, placements, newColour, lampSlot, waiting, nowElapsedMs = 0)

    @Test fun `dark wall - the lamp lights in the first colour`() {
        val light = plan(wall()) as QuantumLampPlan.Light
        assertFalse(light.move)
        assertEquals(0, light.slot)
        assertEquals(green, light.color)
        assertFalse(light.later)
        assertFalse(QuantumWallColourPolicy.plusOffered(wall(), light))
    }

    @Test fun `on the page of this phone's lit climb the lamp turns it off`() {
        val state = wall(own(0, 10, 11))
        assertEquals(QuantumLampPlan.Off(0, green), plan(state, climb = "climb-0", placements = setOf(10, 11)))
    }

    @Test fun `one route lit - the lamp of another page takes its place and its colour`() {
        val state = wall(own(1, 10, 11))
        val light = plan(state) as QuantumLampPlan.Light
        assertTrue(light.move)
        assertEquals(1, light.slot)
        assertEquals(cyan, light.color)
        assertFalse(light.later)
        // A second colour is on offer next to it.
        assertTrue(QuantumWallColourPolicy.plusOffered(state, light))
    }

    @Test fun `the replaced route's own holds are free for the climb that takes its place`() {
        val state = wall(own(0, 10, 11))
        val light = plan(state, placements = setOf(11, 12)) as QuantumLampPlan.Light
        assertTrue(light.move)
        assertTrue(light.blockers.isEmpty())
    }

    @Test fun `plus armed - the lamp adds with the next free colour and place`() {
        val state = wall(own(0, 10, 11), others = listOf(other(cyan, 30)))
        val light = plan(state, newColour = true) as QuantumLampPlan.Light
        assertFalse(light.move)
        assertEquals(1, light.slot)
        // Cyan is another climber's: the next one is magenta.
        assertEquals(magenta, light.color)
        assertFalse(light.later)
    }

    @Test fun `plus armed - a hold of this phone's lit route is taken too`() {
        val state = wall(own(0, 10, 11))
        val light = plan(state, placements = setOf(11, 12), newColour = true) as QuantumLampPlan.Light
        assertTrue(light.later)
        assertEquals(listOf(QuantumWallBlocker(green, own = true, slot = 0, placements = setOf(11), remainingSeconds = 1800)), light.blockers)
    }

    @Test fun `two routes lit - the lamp takes the chosen one, by default the first`() {
        val state = wall(own(0, 10), own(2, 20))
        assertEquals(0, (plan(state) as QuantumLampPlan.Light).slot)
        val chosen = plan(state, lampSlot = 2) as QuantumLampPlan.Light
        assertEquals(2, chosen.slot)
        assertEquals(magenta, chosen.color)
        // The chosen route went off meanwhile: the lamp falls back to what is lit.
        assertEquals(0, (plan(wall(own(0, 10)), lampSlot = 2) as QuantumLampPlan.Light).slot)
    }

    @Test fun `two routes lit - the other own route's hold is not taken silently`() {
        val state = wall(own(0, 10), own(1, 20, 21))
        val light = plan(state, placements = setOf(21, 22), lampSlot = 0) as QuantumLampPlan.Light
        assertTrue(light.move)
        assertTrue(light.later)
        assertEquals(1, light.blockers.single().slot)
        assertTrue(light.blockers.single().own)
    }

    @Test fun `another climber's hold - the lamp will wait and says for how long`() {
        val state = wall(others = listOf(other(yellow, 50, 60, remaining = 420)))
        val light = plan(state) as QuantumLampPlan.Light
        assertTrue(light.later)
        assertFalse(light.noRoom)
        val blocker = light.blockers.single()
        assertFalse(blocker.own)
        assertEquals(yellow, blocker.color)
        assertEquals(setOf(50), blocker.placements)
        assertEquals(420, QuantumWallColourPolicy.etaSeconds(state, light, nowElapsedMs = 0))
        assertEquals(mapOf(50 to yellow), QuantumWallColourPolicy.blockedPlacements(light.blockers))
    }

    @Test fun `another climber lit this very climb - a state, no button`() {
        val state = wall(others = listOf(other(yellow, 50, 51, climb = "page")))
        assertEquals(QuantumLampPlan.Theirs(yellow), plan(state))
    }

    @Test fun `full wall - the first light waits for the first route to run out`() {
        val state = wall(
            others = listOf(other(green, 1, remaining = 900), other(cyan, 2, remaining = 300), other(magenta, 3), other(yellow, 4)),
        )
        val light = plan(state) as QuantumLampPlan.Light
        assertTrue(light.noRoom)
        assertTrue(light.later)
        assertNull(light.color)
        assertEquals(300, QuantumWallColourPolicy.etaSeconds(state, light, nowElapsedMs = 0))
    }

    @Test fun `full wall with a route of this phone - the lamp still moves it, plus is gone`() {
        val state = wall(own(0, 10), others = listOf(other(cyan, 2), other(magenta, 3), other(yellow, 4)))
        val light = plan(state) as QuantumLampPlan.Light
        assertTrue(light.move)
        assertFalse(light.later)
        assertFalse(QuantumWallColourPolicy.plusOffered(state, light))
    }

    @Test fun `a route that is not in the catalogue blocks nothing and shows as unknown`() {
        val state = wall(others = listOf(other(cyan, climb = null)))
        val light = plan(state) as QuantumLampPlan.Light
        assertFalse(light.later)
        val dot = QuantumWallColourPolicy.dots(state, "page", lampSlot = null, nowElapsedMs = 0).single()
        assertTrue(dot.unknown)
        assertFalse(dot.own)
        assertEquals(cyan, dot.color)
    }

    @Test fun `a waiting climb's lamp cancels, and names colour and time`() {
        val state = wall(own(0, 10), others = listOf(other(yellow, 50, remaining = 240)))
        val waiting = QuantumWaitingClimb("page", "Page", 40, holds(50, 51), newColour = false, slot = 0)
        val result = plan(state, waiting = waiting) as QuantumLampPlan.Waiting
        assertEquals(green, result.color)
        assertEquals(240, result.etaSeconds)
        assertEquals(yellow, result.blockers.single().color)
        // On every other page the lamp is an ordinary one.
        assertTrue(plan(state, climb = "elsewhere", placements = setOf(70), waiting = waiting) is QuantumLampPlan.Light)
    }

    @Test fun `plus is offered next to an own lit route, on that route's page too`() {
        val one = wall(own(0, 10))
        assertTrue(QuantumWallColourPolicy.plusOffered(one, plan(one)))
        // The climber stands on the lit climb when the next one is to be added.
        assertTrue(QuantumWallColourPolicy.plusOffered(one, plan(one, climb = "climb-0", placements = setOf(10))))
        val four = wall(own(0, 10), own(1, 20), own(2, 30), own(3, 40))
        assertFalse(QuantumWallColourPolicy.plusOffered(four, plan(four)))
        // Nothing of this phone on the wall: the first climb gets a colour anyway.
        val theirs = wall(others = listOf(other(yellow, 50)))
        assertFalse(QuantumWallColourPolicy.plusOffered(theirs, plan(theirs, placements = setOf(70))))
        // A climb somebody else has lit, or one that waits, is not added a second time.
        val both = wall(own(0, 10), others = listOf(other(yellow, 50, climb = "page")))
        assertFalse(QuantumWallColourPolicy.plusOffered(both, plan(both)))
    }

    @Test fun `the page - plus armed shows the next colour as a dashed dot and marks no route`() {
        val two = wall(own(0, 10), own(1, 20))
        val armed = QuantumWallColourPolicy.page(two, "page", setOf(50), newColour = true, lampSlot = 1, waiting = null, nowElapsedMs = 0)
        assertTrue(armed.ghostShown)
        assertFalse(armed.ghostWaiting)
        assertEquals(magenta, armed.ghostColor)
        assertTrue(armed.dots.none { it.lampTarget })
        assertEquals(magenta, (armed.plan as QuantumLampPlan.Light).color)
        val plain = QuantumWallColourPolicy.page(two, "page", setOf(50), newColour = false, lampSlot = 1, waiting = null, nowElapsedMs = 0)
        assertFalse(plain.ghostShown)
        assertEquals(listOf(false, true), plain.dots.map { it.lampTarget })
        assertEquals(listOf(magenta, yellow), plain.freeColors)
    }

    @Test fun `a waiting climb whose route went off takes a place of its own, not another route's`() {
        // It waited to replace the route on layer 0; that one ran out, layer 1 is still lit.
        val state = wall(own(1, 20))
        val waiting = QuantumWaitingClimb("page", "Page", 40, holds(50, 51), newColour = false, slot = 0)
        val light = QuantumWallColourPolicy.waitingPlan(state, waiting, nowElapsedMs = 0)
        assertFalse(light.move)
        assertEquals(0, light.slot)
        assertEquals(green, light.color)
        assertFalse(light.later)
        assertTrue(QuantumWallColourPolicy.isLit(state, "climb-1"))
        assertFalse(QuantumWallColourPolicy.isLit(state, "page"))
    }

    @Test fun `a waiting climb leaves a climb alone that was lit in its place meanwhile`() {
        // Pressed against climb-0. The climber then lit another climb there: that one is not what it asked for.
        val waiting = QuantumWaitingClimb(
            "page", "Page", 40, holds(50, 51), newColour = false, slot = 0, replaces = "climb-0",
        )
        val later = own(0, 10).copy(confirmedClimbUuid = "later", confirmedRouteUuid = "route-later")
        val beside = QuantumWallColourPolicy.waitingPlan(wall(later), waiting, nowElapsedMs = 0)
        assertFalse(beside.move)
        assertEquals(1, beside.slot)
        assertEquals(cyan, beside.color)

        // Still the route it was pressed against, sent again or not: it takes its place.
        val same = QuantumWallColourPolicy.waitingPlan(
            wall(own(0, 10).copy(confirmedRouteUuid = "route-0-again")), waiting, nowElapsedMs = 0,
        )
        assertTrue(same.move)
        assertEquals(0, same.slot)
        assertEquals(green, same.color)
        assertEquals("climb-0", QuantumWallColourPolicy.replaceKey(wall(own(0, 10)), 0))
        assertNull(QuantumWallColourPolicy.replaceKey(wall(own(0, 10)), 1))
    }

    @Test fun `no room for another route ends an armed plus`() {
        assertTrue(QuantumWallColourPolicy.roomForNewColour(wall(own(0, 10))))
        // Nothing of this phone lit: the first climb gets its colour without a plus.
        assertFalse(QuantumWallColourPolicy.roomForNewColour(wall()))
        val full = wall(own(0, 10), others = listOf(other(cyan, 2), other(magenta, 3), other(yellow, 4)))
        assertFalse(QuantumWallColourPolicy.roomForNewColour(full))
    }

    @Test fun `a send that did not light - refused waits for the wall, lost is tried again, then given up`() {
        val policy = QuantumWallColourPolicy
        val max = QuantumWallColourPolicy.MAX_WAIT_FAILURES
        assertEquals(QuantumWallColourPolicy.AfterFailure.WAIT_FOR_WALL, policy.afterFailure(refused = true, wasWaiting = false, failures = 1))
        assertEquals(QuantumWallColourPolicy.AfterFailure.WAIT_FOR_WALL, policy.afterFailure(refused = true, wasWaiting = true, failures = max))
        assertEquals(QuantumWallColourPolicy.AfterFailure.REPORT, policy.afterFailure(refused = false, wasWaiting = false, failures = 1))
        assertEquals(QuantumWallColourPolicy.AfterFailure.TRY_AGAIN, policy.afterFailure(refused = false, wasWaiting = true, failures = 1))
        assertEquals(QuantumWallColourPolicy.AfterFailure.TRY_AGAIN, policy.afterFailure(refused = false, wasWaiting = true, failures = max - 1))
        assertEquals(QuantumWallColourPolicy.AfterFailure.GIVE_UP, policy.afterFailure(refused = false, wasWaiting = true, failures = max))
    }

    @Test fun `only a route whose climb and holds this phone has can be sent again`() {
        val bare = own(1, 20).copy(confirmedClimbUuid = null, confirmedHolds = null)
        val dots = QuantumWallColourPolicy.dots(
            wall(own(0, 10), bare, others = listOf(other(magenta, 30))), "page", lampSlot = null, nowElapsedMs = 0,
        )
        assertEquals(listOf(true, false, false), dots.map { it.resendable })
    }

    @Test fun `dots - own routes first, the lamp's route is marked only among several`() {
        val one = wall(own(0, 10), others = listOf(other(yellow, 50)))
        val single = QuantumWallColourPolicy.dots(one, "climb-0", lampSlot = null, nowElapsedMs = 0)
        assertEquals(listOf(green, yellow), single.map { it.color })
        assertTrue(single[0].onPage)
        assertFalse(single[0].lampTarget)
        assertEquals(600, single[1].remainingSeconds)

        val two = wall(own(0, 10), own(1, 20))
        val several = QuantumWallColourPolicy.dots(two, "page", lampSlot = 1, nowElapsedMs = 0)
        assertEquals(listOf(false, true), several.map { it.lampTarget })
    }

    @Test fun `dots - the route in the way is marked`() {
        val state = wall(own(0, 10), others = listOf(other(yellow, 50)))
        val light = plan(state) as QuantumLampPlan.Light
        val dots = QuantumWallColourPolicy.dots(state, "page", lampSlot = null, blockers = light.blockers, nowElapsedMs = 0)
        assertEquals(listOf(false, true), dots.map { it.blocking })
    }

    @Test fun `a route the board accepted without listing counts down to its play time`() {
        val unlisted = own(0, 10, remaining = null).copy(unlistedUntilElapsedMs = 90_000)
        val dot = QuantumWallColourPolicy.dots(wall(unlisted), "page", lampSlot = null, nowElapsedMs = 30_000).single()
        assertEquals(60, dot.remainingSeconds)
    }

    @Test fun `a wall value that never fell is no countdown - this phone's own clock counts`() {
        // The route list repeats the play time it was given (5): no countdown.
        val lit = own(0, 10, remaining = 5).copy(wallCountsDown = false, litUntilElapsedMs = 300_000)
        val state = wall(lit)
        val dot = QuantumWallColourPolicy.dots(state, "page", lampSlot = null, nowElapsedMs = 60_000).single()
        assertEquals(240, dot.remainingSeconds)
        // A climb that waits for one of its holds knows how long.
        val light = QuantumWallColourPolicy.lightPlan(state, setOf(10, 20), newColour = true, lampSlot = null, nowElapsedMs = 60_000)
        assertTrue(light.later)
        assertEquals(240, QuantumWallColourPolicy.etaSeconds(state, light, nowElapsedMs = 60_000))
        // Once the wall's value falls, the wall is the clock.
        val counting = wall(lit.copy(confirmedRemainingSeconds = 200, wallCountsDown = true))
        assertEquals(200, QuantumWallColourPolicy.dots(counting, "page", lampSlot = null, nowElapsedMs = 60_000).single().remainingSeconds)
    }

    @Test fun `someone else's route has a time only when the wall counts it down`() {
        val still = other(yellow, 10).copy(countsDown = false)
        val state = wall(own(0, 30), others = listOf(still))
        val dot = QuantumWallColourPolicy.dots(state, "page", lampSlot = null, nowElapsedMs = 0).last()
        assertNull(dot.remainingSeconds)
        val light = QuantumWallColourPolicy.lightPlan(state, setOf(10, 20), newColour = true, lampSlot = null, nowElapsedMs = 0)
        assertTrue(light.later)
        assertNull(QuantumWallColourPolicy.etaSeconds(state, light, nowElapsedMs = 0))
    }

    @Test fun `a waiting climb lights in the colour it was promised`() {
        // Cyan was shown next to the green route; green ran out and is free again.
        val waiting = QuantumWaitingClimb("page", "Page", 40, holds(10, 20), newColour = true, slot = null, color = cyan)
        val free = QuantumWallColourPolicy.waitingPlan(wall(), waiting, nowElapsedMs = 0)
        assertFalse(free.later)
        assertEquals(cyan, free.color)
        assertEquals(0, free.slot)
        // Someone else took cyan meanwhile: the next free colour.
        val taken = QuantumWallColourPolicy.waitingPlan(wall(others = listOf(other(cyan, 90))), waiting, nowElapsedMs = 0)
        assertEquals(green, taken.color)
    }

    @Test fun `the colour promised to a waiting climb is left alone while another is free`() {
        // Green is lit; a climb that needs one of its holds waits and was shown cyan.
        val state = wall(own(0, 10, 11))
        val waiting = QuantumWaitingClimb("waits", "Waits", 40, holds(10, 20), newColour = true, slot = null, color = cyan)
        assertEquals(cyan, QuantumWallColourPolicy.promisedColor(state, waiting, nowElapsedMs = 0))
        // Another climb, added with the plus: magenta, and the pictures say so beforehand.
        val added = plan(state, climb = "elsewhere", placements = setOf(70), newColour = true, waiting = waiting) as QuantumLampPlan.Light
        assertEquals(magenta, added.color)
        val page = QuantumWallColourPolicy.page(state, "elsewhere", setOf(70), newColour = false, lampSlot = null, waiting = waiting, nowElapsedMs = 0)
        assertEquals(magenta, page.plusColor)
        assertEquals(cyan, page.ghostColor)
        assertEquals(listOf(magenta, yellow), page.freeColors)
        // The waiting climb itself still gets cyan.
        assertEquals(cyan, (plan(state, climb = "waits", placements = setOf(10, 20), waiting = waiting) as QuantumLampPlan.Waiting).color)
    }

    @Test fun `the promised colour is the last one left - lighting now comes first`() {
        val state = wall(own(0, 10, 11), own(1, 30), own(2, 40))
        val waiting = QuantumWaitingClimb("waits", "Waits", 40, holds(10, 20), newColour = true, slot = null, color = yellow)
        val added = plan(state, climb = "elsewhere", placements = setOf(70), newColour = true, waiting = waiting) as QuantumLampPlan.Light
        assertEquals(yellow, added.color)
        assertFalse(added.later)
    }

    @Test fun `a climb that waits for a lit route's place promises no colour of its own`() {
        // It takes the green route's place once the yellow route frees its hold: cyan stays free for the plus.
        val state = wall(own(0, 10), others = listOf(other(yellow, 50, remaining = 240)))
        val waiting = QuantumWaitingClimb("waits", "Waits", 40, holds(50, 51), newColour = false, slot = 0, color = green)
        assertNull(QuantumWallColourPolicy.promisedColor(state, waiting, nowElapsedMs = 0))
        val page = QuantumWallColourPolicy.page(state, "elsewhere", setOf(70), newColour = false, lampSlot = null, waiting = waiting, nowElapsedMs = 0)
        assertEquals(cyan, page.plusColor)
    }

    @Test fun `without a live route list the lamp is the ordinary one`() {
        val stale = wall(own(0, 10)).copy(quantumSyncStatus = QuantumControllerSyncStatus.STALE)
        assertNull(plan(stale))
    }

    @Test fun `a swipe takes the route along only while one route of this phone is lit`() {
        val one = wall(own(0, 10))
        assertEquals(0, QuantumLayerUiPolicy.followSlotAfterLeaving(one, "climb-0", armedSlot = null))
        val two = wall(own(0, 10), own(1, 20))
        assertNull(QuantumLayerUiPolicy.followSlotAfterLeaving(two, "climb-0", armedSlot = null))
        assertNull(QuantumLayerUiPolicy.followSlotAfterLeaving(two, "elsewhere", armedSlot = 0))
        // Another climber's route next to it changes nothing.
        val withOther = wall(own(0, 10), others = listOf(other(yellow, 50)))
        assertEquals(0, QuantumLayerUiPolicy.followSlotAfterLeaving(withOther, "climb-0", armedSlot = null))
    }
}
