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

class QuantumLayerUiPolicyTest {
    @Test fun `foreign palette color occupies its matching read only visual layer`() {
        val cyan = foreign(holds = listOf(BoardHold(10, 1))).copy(
            color = BoardLayerManager.LAYER_COLORS[1],
            climbName = "The Board",
        )

        val result = QuantumLayerUiPolicy.summarize(
            BoardLayerState(brand = BoardBrand.QUANTUM, externalLayers = listOf(cyan)),
            currentClimbUuid = "candidate",
            currentPlacements = setOf(20),
        )

        assertEquals(QuantumLayerVisualState.FOREIGN, result.slots[1].visualState)
        assertEquals(cyan, result.slots[1].externalLayer)
        assertEquals("The Board", result.slots[1].climbName)
        assertEquals(0, result.suggestedSlot)
        assertEquals(BoardLayerManager.LAYER_COLORS[0], result.suggestedColor)
        assertTrue(result.unplacedExternalLayers.isEmpty())
    }

    @Test fun `known foreign overlap blocks the one-answer suggestion`() {
        val state = BoardLayerState(
            brand = BoardBrand.QUANTUM,
            externalLayers = listOf(foreign(holds = listOf(BoardHold(10, 1)))),
        )

        val result = QuantumLayerUiPolicy.summarize(
            state, currentClimbUuid = "candidate", currentPlacements = setOf(10, 20),
        )

        assertNull(result.suggestedSlot)
        assertNull(result.suggestedColor)
        // Another app's route cannot be removed in the rack: its own reason and text.
        assertEquals(QuantumLayerSuggestionBlock.HOLD_CONFLICT_OTHER_APP, result.suggestionBlock)
        assertEquals(
            com.cruxcoach.android.R.string.board_layer_error_shared_hold_other_app,
            quantumLayerSuggestionBlockResource(result.suggestionBlock!!),
        )
    }

    @Test fun `staged local preview overlap blocks the one-answer suggestion`() {
        val preview = layer(slot = 0).copy(
            holds = listOf(BoardHold(10, 1)),
            status = BoardLayerStatus.PREVIEW,
        )

        val result = QuantumLayerUiPolicy.summarize(
            BoardLayerState(brand = BoardBrand.QUANTUM, layers = listOf(preview)),
            currentClimbUuid = "candidate",
            currentPlacements = setOf(10, 20),
        )

        assertNull(result.suggestedSlot)
        assertNull(result.suggestedColor)
        assertEquals(QuantumLayerSuggestionBlock.HOLD_CONFLICT, result.suggestionBlock)
        assertEquals(
            1,
            QuantumLayerUiPolicy.knownSharedHoldCount(
                state = BoardLayerState(brand = BoardBrand.QUANTUM, layers = listOf(preview)),
                candidate = setOf(10, 20),
                replacingSlot = 1,
            ),
        )
    }

    @Test fun `next climb replaces this phone's own on-board climb it overlaps`() {
        // Lighting "personal stretch" after "Espresso": they share hold 10, and
        // Espresso is this phone's own confirmed layer, so it is replaced.
        val espresso = onBoard(slot = 0, holds = listOf(BoardHold(10, 1), BoardHold(11, 1)))
        val state = BoardLayerState(brand = BoardBrand.QUANTUM, layers = listOf(espresso))

        val result = QuantumLayerUiPolicy.summarize(
            state, currentClimbUuid = "candidate", currentPlacements = setOf(10, 30),
        )

        assertEquals(0, result.suggestedSlot)
        assertEquals(espresso.color, result.suggestedColor)
        assertTrue(result.suggestionReplacesOwnLayer)
        assertFalse(result.suggestionUsesExistingSlot)
        assertNull(result.suggestionBlock)
    }

    @Test fun `own replacement is refused when another app's route also overlaps`() {
        val espresso = onBoard(slot = 0, holds = listOf(BoardHold(10, 1)))
        val state = BoardLayerState(
            brand = BoardBrand.QUANTUM,
            layers = listOf(espresso),
            externalLayers = listOf(foreign(holds = listOf(BoardHold(30, 1)))),
        )

        val result = QuantumLayerUiPolicy.summarize(
            state, currentClimbUuid = "candidate", currentPlacements = setOf(10, 30),
        )

        assertNull(result.suggestedSlot)
        assertFalse(result.suggestionReplacesOwnLayer)
        // Removing the own layer would not be enough: the other app's route decides.
        assertEquals(QuantumLayerSuggestionBlock.HOLD_CONFLICT_OTHER_APP, result.suggestionBlock)
    }

    @Test fun `own replacement needs exactly one overlapping layer`() {
        val first = onBoard(slot = 0, holds = listOf(BoardHold(10, 1)))
        val second = onBoard(slot = 1, holds = listOf(BoardHold(30, 1)))
        val state = BoardLayerState(brand = BoardBrand.QUANTUM, layers = listOf(first, second))

        assertNull(QuantumLayerUiPolicy.ownReplacementSlot(state, setOf(10, 30)))
        assertEquals(0, QuantumLayerUiPolicy.ownReplacementSlot(state, setOf(10, 40)))
        assertNull(QuantumLayerUiPolicy.ownReplacementSlot(state, emptySet()))
    }

    @Test fun `unknown foreign route fails closed instead of suggesting a layer`() {
        // Pins the rule of 0.2.6. It is switched off while the colour model is tried out
        // (BoardLayerConflictPolicy.UNKNOWN_OTHER_ROUTE_BLOCKS); the owner decides which way it goes.
        org.junit.Assume.assumeTrue(com.cruxcoach.android.ble.BoardLayerConflictPolicy.UNKNOWN_OTHER_ROUTE_BLOCKS)
        val state = BoardLayerState(
            brand = BoardBrand.QUANTUM,
            externalLayers = listOf(foreign(holds = null)),
        )

        val result = QuantumLayerUiPolicy.summarize(
            state, currentClimbUuid = "candidate", currentPlacements = setOf(20),
        )

        assertNull(result.suggestedSlot)
        assertEquals(QuantumLayerSuggestionBlock.UNKNOWN_LAYER, result.suggestionBlock)
    }

    @Test fun `safe suggestion chooses one free slot and one unreserved color`() {
        // Two layers of this phone: the climber is arranging several routes,
        // so a third climb takes a free place instead of replacing one.
        val first = onBoard(slot = 0, holds = listOf(BoardHold(10, 1)))
        val second = onBoard(slot = 1, holds = listOf(BoardHold(11, 1)))

        val result = QuantumLayerUiPolicy.summarize(
            BoardLayerState(brand = BoardBrand.QUANTUM, layers = listOf(first, second)),
            currentClimbUuid = "candidate",
            currentPlacements = setOf(20),
        )

        assertEquals(2, result.suggestedSlot)
        assertEquals(BoardLayerManager.LAYER_COLORS[2], result.suggestedColor)
        assertFalse(result.suggestionUsesExistingSlot)
        assertFalse(result.suggestionReplacesOwnLayer)
        assertNull(result.suggestionBlock)
    }

    @Test fun `one climber has one route - the next climb takes the place of the only lit one`() {
        // No shared hold at all: before 0.2.6 this lit a second route next to
        // the first, and four climbs later the wall was full.
        val espresso = onBoard(slot = 0, holds = listOf(BoardHold(10, 1)))

        val result = QuantumLayerUiPolicy.summarize(
            BoardLayerState(brand = BoardBrand.QUANTUM, layers = listOf(espresso)),
            currentClimbUuid = "candidate",
            currentPlacements = setOf(20, 21),
        )

        assertEquals(0, result.suggestedSlot)
        assertEquals(espresso.color, result.suggestedColor)
        assertTrue(result.suggestionReplacesOwnLayer)
        assertNull(result.suggestionBlock)
    }

    @Test fun `the only lit route is replaced next to another climber's route too`() {
        val espresso = onBoard(slot = 0, holds = listOf(BoardHold(10, 1)))
        val state = BoardLayerState(
            brand = BoardBrand.QUANTUM,
            layers = listOf(espresso),
            externalLayers = listOf(foreign(holds = listOf(BoardHold(30, 1)))),
        )

        val result = QuantumLayerUiPolicy.summarize(
            state, currentClimbUuid = "candidate", currentPlacements = setOf(20),
        )

        assertEquals(0, result.suggestedSlot)
        assertTrue(result.suggestionReplacesOwnLayer)
    }

    @Test fun `a plan staged in the rack is never replaced silently`() {
        val staged = layer(slot = 0)
        assertNull(QuantumLayerUiPolicy.soleOwnLiveSlot(BoardLayerState(layers = listOf(staged))))
        // A replacement the climber planned over a lit route: PREVIEW with a confirmed route.
        val replacementPlanned = onBoard(slot = 0, holds = listOf(BoardHold(10, 1)))
            .copy(status = BoardLayerStatus.PREVIEW, routeUuid = "route-planned")
        assertNull(QuantumLayerUiPolicy.soleOwnLiveSlot(BoardLayerState(layers = listOf(replacementPlanned))))
        // A climb that could not replace the lit route leaves that route lit: it still gives way.
        val failed = replacementPlanned.copy(status = BoardLayerStatus.FAILED)
        assertEquals(0, QuantumLayerUiPolicy.soleOwnLiveSlot(BoardLayerState(layers = listOf(failed))))
    }

    @Test fun `the lamp turns off only this phone's climb that the live list shows`() {
        val lit = onBoard(slot = 1, holds = listOf(BoardHold(10, 1)))
        val live = BoardLayerState(
            brand = BoardBrand.QUANTUM,
            layers = listOf(lit),
            quantumSyncStatus = QuantumControllerSyncStatus.LIVE,
        )

        assertEquals(lit, QuantumLayerUiPolicy.litLayerFor(live, lit.climbUuid))
        assertNull(QuantumLayerUiPolicy.litLayerFor(live, "another-climb"))
        assertNull(QuantumLayerUiPolicy.litLayerFor(live, null))
        // Across a disconnect the layer is last-known state, not a lit route.
        assertNull(
            QuantumLayerUiPolicy.litLayerFor(
                live.copy(quantumSyncStatus = QuantumControllerSyncStatus.STALE), lit.climbUuid,
            ),
        )
        // On its way, failed, or with another climb planned over it: the lamp lights.
        listOf(BoardLayerStatus.PREVIEW, BoardLayerStatus.SENDING, BoardLayerStatus.FAILED).forEach { status ->
            assertNull(
                status.name,
                QuantumLayerUiPolicy.litLayerFor(live.copy(layers = listOf(lit.copy(status = status))), lit.climbUuid),
            )
        }
    }

    @Test fun `the wall is named only when it shows more than the climb on the page`() {
        val lit = onBoard(slot = 0, holds = listOf(BoardHold(10, 1))).copy(
            confirmedClimbUuid = "climb-0", confirmedClimbName = "Espresso",
        )
        val alone = BoardLayerState(brand = BoardBrand.QUANTUM, layers = listOf(lit))

        // A dark wall, and a wall that shows the page's own climb: the lamp says it.
        assertTrue(QuantumLayerUiPolicy.wallRoutesToName(BoardLayerState(), "climb-0").isEmpty())
        assertTrue(QuantumLayerUiPolicy.wallRoutesToName(alone, "climb-0").isEmpty())
        // The page shows another climb: the lit one is named.
        val named = QuantumLayerUiPolicy.wallRoutesToName(alone, "another-climb").single()
        assertEquals("Espresso", named.name)
        assertEquals(lit.color, named.color)
        assertTrue(named.own)
        assertFalse(named.current)
        assertEquals(0, named.slot)
        // The next climb on its way over the lit one: still the lit one, by name.
        val replacing = lit.copy(
            climbUuid = "another-climb", routeUuid = "route-next", status = BoardLayerStatus.SENDING,
        )
        assertEquals(
            listOf("Espresso"),
            QuantumLayerUiPolicy.wallRoutesToName(alone.copy(layers = listOf(replacing)), "another-climb")
                .map { it.name },
        )
        // A plan that was never sent is not on the wall.
        assertTrue(
            QuantumLayerUiPolicy.wallRoutesToName(alone.copy(layers = listOf(layer(slot = 0))), "another-climb")
                .isEmpty(),
        )
    }

    @Test fun `every lit route is named when more than one is in play`() {
        val mine = onBoard(slot = 0, holds = listOf(BoardHold(10, 1))).copy(
            confirmedClimbUuid = "climb-0", confirmedClimbName = "Espresso",
        )
        val other = foreign(holds = listOf(BoardHold(30, 1))).copy(climbName = "Vector 1")
        val unknown = foreign(holds = null)

        val routes = QuantumLayerUiPolicy.wallRoutesToName(
            BoardLayerState(layers = listOf(mine), externalLayers = listOf(other, unknown)), "climb-0",
        )

        // This phone's first, marked as the page's climb; then the others, read-only.
        assertEquals(listOf("Espresso", "Vector 1", null), routes.map { it.name })
        assertEquals(listOf(true, false, false), routes.map { it.own })
        assertEquals(listOf(true, false, false), routes.map { it.current })
        assertEquals(listOf(0, null, null), routes.map { it.slot })
    }

    @Test fun `a climb asked for next to the lit one takes a free place`() {
        val espresso = onBoard(slot = 0, holds = listOf(BoardHold(10, 1)))
        val state = BoardLayerState(brand = BoardBrand.QUANTUM, layers = listOf(espresso))

        val result = QuantumLayerUiPolicy.summarize(
            state, currentClimbUuid = "candidate", currentPlacements = setOf(20), additional = true,
        )

        assertEquals(1, result.suggestedSlot)
        assertEquals(BoardLayerManager.LAYER_COLORS[1], result.suggestedColor)
        assertFalse(result.suggestionReplacesOwnLayer)
        // Next to it means next to it: a shared hold refuses instead of replacing.
        val overlapping = QuantumLayerUiPolicy.summarize(
            state, currentClimbUuid = "candidate", currentPlacements = setOf(10, 20), additional = true,
        )
        assertNull(overlapping.suggestedSlot)
        assertEquals(QuantumLayerSuggestionBlock.HOLD_CONFLICT, overlapping.suggestionBlock)
    }

    @Test fun `swiping on follows only a route this phone has lit`() {
        val lit = onBoard(slot = 2, holds = listOf(BoardHold(10, 1))).copy(confirmedClimbUuid = "climb-2")
        val live = BoardLayerState(
            brand = BoardBrand.QUANTUM,
            layers = listOf(lit),
            quantumSyncStatus = QuantumControllerSyncStatus.LIVE,
        )

        // Leaving the lit climb: the next page takes its layer.
        assertEquals(2, QuantumLayerUiPolicy.followSlotAfterLeaving(live, "climb-2", armedSlot = null))
        // Leaving a climb that was never lit: a swipe claims no place on the wall.
        assertNull(QuantumLayerUiPolicy.followSlotAfterLeaving(live, "another-climb", armedSlot = null))
        // A climb in between could not be lit: the swipe keeps following the lit route.
        assertEquals(2, QuantumLayerUiPolicy.followSlotAfterLeaving(live, "another-climb", armedSlot = 2))
        // Turned off, or gone by itself: nothing left to follow.
        assertNull(
            QuantumLayerUiPolicy.followSlotAfterLeaving(live.copy(layers = emptyList()), "climb-2", armedSlot = 2),
        )
        // Without a live list nothing is known to be lit.
        assertNull(
            QuantumLayerUiPolicy.followSlotAfterLeaving(
                live.copy(quantumSyncStatus = QuantumControllerSyncStatus.STALE), "climb-2", armedSlot = 2,
            ),
        )
    }

    @Test fun `existing climb suggestion is marked and keeps its layer`() {
        val existing = layer(slot = 2).copy(status = BoardLayerStatus.CONFIRMED)

        val result = QuantumLayerUiPolicy.summarize(
            BoardLayerState(brand = BoardBrand.QUANTUM, layers = listOf(existing)),
            currentClimbUuid = existing.climbUuid,
            currentPlacements = existing.holds.mapTo(mutableSetOf()) { it.placementId },
        )

        assertEquals(existing.slot, result.suggestedSlot)
        assertEquals(existing.color, result.suggestedColor)
        assertTrue(result.suggestionUsesExistingSlot)
        assertNull(result.suggestionBlock)
    }

    @Test fun `empty climb produces an explicit no holds answer`() {
        val result = QuantumLayerUiPolicy.summarize(
            BoardLayerState(brand = BoardBrand.QUANTUM),
            currentClimbUuid = "candidate",
            currentPlacements = emptySet(),
        )

        assertNull(result.suggestedSlot)
        assertEquals(QuantumLayerSuggestionBlock.NO_HOLDS, result.suggestionBlock)
    }

    @Test fun `route above one confirmable activation frame is never suggested`() {
        val result = QuantumLayerUiPolicy.summarize(
            BoardLayerState(brand = BoardBrand.QUANTUM),
            currentClimbUuid = "candidate",
            currentPlacements = (1..93).toSet(),
        )

        assertNull(result.suggestedSlot)
        assertNull(result.suggestedColor)
        assertEquals(
            QuantumLayerSuggestionBlock.MULTI_FRAME_UNVERIFIED,
            result.suggestionBlock,
        )
    }

    @Test fun `foreign occupancy produces an explicit board full answer`() {
        val foreignLayers = (0 until BoardLayerManager.MAX_LAYER_IDENTITIES).map { index ->
            foreign(holds = listOf(BoardHold(100 + index, 1))).copy(
                routeUuid = "foreign-route-$index",
                userUuid = "foreign-user-$index",
                color = 0xff000000.toInt() or (index + 1),
            )
        }
        val result = QuantumLayerUiPolicy.summarize(
            BoardLayerState(brand = BoardBrand.QUANTUM, externalLayers = foreignLayers),
            currentClimbUuid = "candidate",
            currentPlacements = setOf(20),
        )

        assertNull(result.suggestedSlot)
        assertEquals(QuantumLayerSuggestionBlock.BOARD_FULL, result.suggestionBlock)
    }

    @Test fun `a full local rack produces an explicit no slot answer`() {
        val result = QuantumLayerUiPolicy.summarize(
            BoardLayerState(
                brand = BoardBrand.QUANTUM,
                layers = (0 until BoardLayerManager.MAX_LAYER_IDENTITIES).map(::layer),
            ),
            currentClimbUuid = "different-climb",
            currentPlacements = setOf(99),
        )

        assertNull(result.suggestedSlot)
        assertEquals(QuantumLayerSuggestionBlock.NO_SLOT, result.suggestionBlock)
    }

    @Test fun `all reserved colors produce an explicit no color answer`() {
        val planned = (0 until BoardLayerManager.MAX_LAYER_IDENTITIES).map { slot ->
            layer(slot).copy(
                holds = listOf(BoardHold(100 + slot, 1)),
            )
        }
        val result = QuantumLayerUiPolicy.summarize(
            BoardLayerState(brand = BoardBrand.QUANTUM, layers = planned),
            currentClimbUuid = "different-climb",
            currentPlacements = setOf(99),
            maxLayers = BoardLayerManager.MAX_LAYER_IDENTITIES + 1,
        )

        assertNull(result.suggestedSlot)
        assertEquals(QuantumLayerSuggestionBlock.NO_COLOR, result.suggestionBlock)
    }

    @Test fun `staged and controller truth have distinct visual states`() {
        val planned = layer(0)
        val replacing = layer(1).copy(
            confirmedRouteUuid = "previous-route",
            confirmedColor = BoardLayerManager.LAYER_COLORS[0],
            confirmedClimbName = "Previous",
            confirmedHolds = listOf(BoardHold(30, 1)),
        )
        val unknown = layer(2).copy(
            routeUuid = "unknown-route",
            confirmedRouteUuid = "unknown-route",
            confirmedColor = BoardLayerManager.LAYER_COLORS[2],
            status = BoardLayerStatus.CONFIRMED,
            controllerDetailsKnown = false,
        )
        val confirmed = layer(3).copy(
            confirmedRouteUuid = "route-3",
            confirmedColor = BoardLayerManager.LAYER_COLORS[3],
            confirmedHolds = listOf(BoardHold(40, 1)),
            status = BoardLayerStatus.CONFIRMED,
        )

        val slots = QuantumLayerUiPolicy.summarize(
            BoardLayerState(
                brand = BoardBrand.QUANTUM,
                layers = listOf(planned, replacing, unknown, confirmed),
            ),
            currentClimbUuid = null,
        ).slots

        assertEquals(QuantumLayerVisualState.PLANNED, slots[0].visualState)
        assertEquals(QuantumLayerVisualState.REPLACING, slots[1].visualState)
        assertEquals(BoardLayerManager.LAYER_COLORS[1], slots[1].plannedColor)
        assertEquals(BoardLayerManager.LAYER_COLORS[0], slots[1].confirmedColor)
        assertEquals("Previous", slots[1].confirmedClimbName)
        assertEquals(QuantumLayerVisualState.UNKNOWN, slots[2].visualState)
        assertEquals(QuantumLayerVisualState.ON_BOARD, slots[3].visualState)
    }

    @Test fun `send all preflight includes a known foreign route not shown on detail`() {
        val planned = layer(0).copy(holds = listOf(BoardHold(10, 1)))
        val state = BoardLayerState(
            brand = BoardBrand.QUANTUM,
            layers = listOf(planned),
            externalLayers = listOf(foreign(holds = listOf(BoardHold(10, 2)))),
        )

        val result = QuantumLayerUiPolicy.summarize(
            state,
            currentClimbUuid = "different-detail-climb",
            currentPlacements = setOf(999),
        )

        assertEquals(QuantumLayerSuggestionBlock.HOLD_CONFLICT_OTHER_APP, result.sendAllBlock)
    }

    @Test fun `send all preflight fails closed for unknown foreign geometry`() {
        // Pins the rule of 0.2.6. It is switched off while the colour model is tried out
        // (BoardLayerConflictPolicy.UNKNOWN_OTHER_ROUTE_BLOCKS); the owner decides which way it goes.
        org.junit.Assume.assumeTrue(com.cruxcoach.android.ble.BoardLayerConflictPolicy.UNKNOWN_OTHER_ROUTE_BLOCKS)
        val state = BoardLayerState(
            brand = BoardBrand.QUANTUM,
            layers = listOf(layer(0)),
            externalLayers = listOf(foreign(holds = null)),
        )

        assertEquals(
            QuantumLayerSuggestionBlock.UNKNOWN_LAYER,
            QuantumLayerUiPolicy.summarize(state, null).sendAllBlock,
        )
    }

    @Test fun `an own lit layer in the way keeps the advice to remove it in the rack`() {
        // Two own layers overlap the candidate, so neither is replaced silently.
        val state = BoardLayerState(
            brand = BoardBrand.QUANTUM,
            layers = listOf(
                onBoard(slot = 0, holds = listOf(BoardHold(10, 1))),
                onBoard(slot = 1, holds = listOf(BoardHold(11, 1))),
            ),
        )

        val result = QuantumLayerUiPolicy.summarize(
            state, currentClimbUuid = "candidate", currentPlacements = setOf(10, 11),
        )

        assertEquals(QuantumLayerSuggestionBlock.HOLD_CONFLICT, result.suggestionBlock)
        assertEquals(
            com.cruxcoach.android.R.string.board_layer_error_shared_hold_local,
            quantumLayerSuggestionBlockResource(result.suggestionBlock!!),
        )
    }

    @Test fun `a route the controller turned off is no longer sent to the board`() {
        val lit = live(onBoard(0, listOf(BoardHold(20, 1))))

        assertTrue(QuantumLayerUiPolicy.controllerStoppedShowing(lit, live(), "climb-0"))
        // Back as a plan only: the wall is dark all the same.
        assertTrue(QuantumLayerUiPolicy.controllerStoppedShowing(lit, live(layer(0)), "climb-0"))
    }

    @Test fun `a route that is still lit, being sent or of unknown state stays sent`() {
        val lit = live(onBoard(0, listOf(BoardHold(20, 1))))

        assertFalse(QuantumLayerUiPolicy.controllerStoppedShowing(lit, lit, "climb-0"))
        assertFalse(
            QuantumLayerUiPolicy.controllerStoppedShowing(
                lit, live(layer(0).copy(status = BoardLayerStatus.SENDING)), "climb-0",
            ),
        )
        // Disconnected: the roster is last-known state and proves nothing.
        assertFalse(
            QuantumLayerUiPolicy.controllerStoppedShowing(
                lit, BoardLayerState(brand = BoardBrand.QUANTUM), "climb-0",
            ),
        )
        // Another climb left the wall, or this one never was on it.
        assertFalse(QuantumLayerUiPolicy.controllerStoppedShowing(lit, live(), "climb-1"))
        assertFalse(QuantumLayerUiPolicy.controllerStoppedShowing(live(layer(0)), live(), "climb-0"))
        // Only Quantum reports what it is showing.
        assertFalse(
            QuantumLayerUiPolicy.controllerStoppedShowing(
                lit.copy(brand = BoardBrand.KILTER), live().copy(brand = BoardBrand.KILTER), "climb-0",
            ),
        )
    }

    @Test fun `the replaced route counts by what the wall shows, not by the new plan`() {
        // Slot 0 still shows climb-0 while climb-9 is staged over it.
        val replacing = live(
            onBoard(0, listOf(BoardHold(20, 1))).copy(
                climbUuid = "climb-9",
                confirmedClimbUuid = "climb-0",
            ),
        )

        assertTrue(QuantumLayerUiPolicy.controllerStoppedShowing(replacing, live(), "climb-0"))
        assertFalse(QuantumLayerUiPolicy.controllerStoppedShowing(replacing, live(), "climb-9"))
    }

    private fun live(vararg layers: BoardClimbLayer) = BoardLayerState(
        brand = BoardBrand.QUANTUM,
        layers = layers.toList(),
        quantumSyncStatus = QuantumControllerSyncStatus.LIVE,
    )

    private fun layer(slot: Int) = BoardClimbLayer(
        slot = slot,
        climbUuid = "climb-$slot",
        routeUuid = "route-$slot",
        climbName = "Climb $slot",
        angle = 40,
        userUuid = "user-$slot",
        color = BoardLayerManager.LAYER_COLORS[slot],
        holds = listOf(BoardHold(20 + slot, 1)),
        status = BoardLayerStatus.PREVIEW,
    )

    private fun onBoard(slot: Int, holds: List<BoardHold>) = layer(slot).copy(
        holds = holds,
        status = BoardLayerStatus.CONFIRMED,
        confirmedRouteUuid = "route-$slot",
        confirmedColor = BoardLayerManager.LAYER_COLORS[slot],
        confirmedHolds = holds,
    )

    private fun foreign(holds: List<BoardHold>?) = ExternalBoardLayer(
        routeUuid = "foreign-route",
        userUuid = "foreign-user",
        color = 0xff123456.toInt(),
        remainingSeconds = 10,
        holds = holds,
    )
}
