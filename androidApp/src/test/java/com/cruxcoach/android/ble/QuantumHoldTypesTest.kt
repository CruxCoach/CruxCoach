package com.cruxcoach.android.ble

import com.cruxcoach.domain.board.BoardHold
import com.cruxcoach.domain.board.HoldRole
import com.cruxcoach.domain.board.QuantumActivePlayer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The single-mode decisions behind start/finish hold types, without a board. */
class QuantumHoldTypesTest {

    private val board = BoardLayerBoardIdentity("quantum:serial:a1b2c3d4e5f6", 9201)
    private val otherBoard = BoardLayerBoardIdentity("quantum:serial:ffffffffffff", 9201)
    private val route = "d44b3cc3-ab86-4ed5-8509-640b252a17c2"
    private val user = "3f2a9c1e-7b4d-4e8a-9c21-5d6e7f8a9b0c"
    private val otherUser = "11111111-2222-4333-8444-555555555555"
    private val own = QuantumActivePlayer(route, user, 600, 0x00ffff)
    private val foreign = QuantumActivePlayer("99999999-8888-4777-8666-555555555555", otherUser, 600, 0xff00ff)
    private val marked = QuantumMarkedRoute(board, route, user, 0x00ffff, listOf(2010, 3012, 6131))

    private fun hex(text: String): ByteArray = text.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test fun `start and finish diodes follow the role classes the picture uses`() {
        val holds = listOf(
            BoardHold(1, HoldRole.START),
            BoardHold(2, HoldRole.HAND),
            BoardHold(3, HoldRole.FINISH),
            BoardHold(4, HoldRole.ROUTE_START),
            BoardHold(5, HoldRole.ROUTE_FINISH),
            BoardHold(6, 1), // Aurora start
            BoardHold(7, 3), // Aurora finish
            BoardHold(8, HoldRole.FOOT),
            BoardHold(9, HoldRole.START), // no diode
        )
        val map = (1..8).associateWith { it * 100 }
        val diodes = QuantumHoldTypePolicy.diodes(holds, map)
        assertEquals(listOf(100, 400, 600), diodes.start)
        assertEquals(listOf(300, 500, 700), diodes.finish)
    }

    @Test fun `starts go white and the finish red, an empty type left out`() {
        val frames = QuantumHoldTypeDiodes(start = listOf(0x07da, 0x0bc4), finish = listOf(0x17f3)).frames()
        assertEquals(2, frames.size)
        // eWalls' captured start frame with white (ffffff) instead of its green, CRC recomputed.
        assertArrayEquals(hex("0165ffffff03e80407da0bc4cbba"), frames[0])
        // The finish frame is eWalls' captured one.
        assertArrayEquals(hex("0167ff000003e80217f3217f"), frames[1])

        val finishOnly = QuantumHoldTypeDiodes(start = emptyList(), finish = listOf(0x17f3)).frames()
        assertArrayEquals(hex("0167ff000003e80217f3217f"), finishOnly.single())
        assertTrue(QuantumHoldTypeDiodes(emptyList(), emptyList()).isEmpty)
        assertTrue(QuantumHoldTypeDiodes(emptyList(), emptyList()).frames().isEmpty())
    }

    @Test fun `single mode is exactly this route of this user in this colour`() {
        assertTrue(QuantumHoldTypePolicy.isSingleMode(listOf(own), route, user, 0x00ffff))
        assertTrue(QuantumHoldTypePolicy.isSingleMode(listOf(own), route.uppercase(), user.uppercase(), 0xff00ffff.toInt()))
        assertFalse("another app is on the board", QuantumHoldTypePolicy.isSingleMode(listOf(own, foreign), route, user, 0x00ffff))
        assertFalse("not listed", QuantumHoldTypePolicy.isSingleMode(emptyList(), route, user, 0x00ffff))
        assertFalse("someone else's route", QuantumHoldTypePolicy.isSingleMode(listOf(foreign), route, user, 0x00ffff))
        assertFalse("another colour", QuantumHoldTypePolicy.isSingleMode(listOf(own), route, user, 0x00ff00))
        assertFalse("another own layer", QuantumHoldTypePolicy.isSingleMode(listOf(own.copy(userId = otherUser)), route, user, 0x00ffff))
    }

    @Test fun `a second layer repaints the marked route first, the same layer does not`() {
        assertEquals(QuantumHoldTypeStep.REPAINT, QuantumHoldTypePolicy.beforePlay(marked, board, otherUser, listOf(own)))
        assertEquals(QuantumHoldTypeStep.KEEP, QuantumHoldTypePolicy.beforePlay(marked, board, user.uppercase(), listOf(own)))
        assertEquals(QuantumHoldTypeStep.KEEP, QuantumHoldTypePolicy.beforePlay(null, board, otherUser, listOf(own)))
        assertEquals("another board's route", QuantumHoldTypeStep.KEEP,
            QuantumHoldTypePolicy.beforePlay(marked, otherBoard, otherUser, listOf(own)))
        assertEquals("gone: never lit again", QuantumHoldTypeStep.FORGET,
            QuantumHoldTypePolicy.beforePlay(marked, board, otherUser, listOf(foreign)))
        assertEquals("another colour is another route", QuantumHoldTypeStep.FORGET,
            QuantumHoldTypePolicy.beforePlay(marked, board, otherUser, listOf(own.copy(color = 0x00ff00))))
    }

    @Test fun `another player in the roster makes the marked route repaint`() {
        assertEquals(QuantumHoldTypeStep.REPAINT, QuantumHoldTypePolicy.afterRoster(marked, listOf(own, foreign), true))
        assertEquals(QuantumHoldTypeStep.KEEP, QuantumHoldTypePolicy.afterRoster(marked, listOf(own), true))
        assertEquals(QuantumHoldTypeStep.FORGET, QuantumHoldTypePolicy.afterRoster(marked, listOf(foreign), true))
        assertEquals(QuantumHoldTypeStep.FORGET, QuantumHoldTypePolicy.afterRoster(marked, emptyList(), true))
        assertEquals("another board's roster", QuantumHoldTypeStep.KEEP,
            QuantumHoldTypePolicy.afterRoster(marked, listOf(own, foreign), false))
        assertEquals(QuantumHoldTypeStep.KEEP, QuantumHoldTypePolicy.afterRoster(null, listOf(own, foreign), true))
    }

    @Test fun `a marked route survives as text, and anything else is no route`() {
        assertEquals(marked, quantumMarkedRouteFromStoredText(marked.toStoredText()))
        assertNull(quantumMarkedRouteFromStoredText(null))
        assertNull(quantumMarkedRouteFromStoredText(""))
        assertNull("a field short", quantumMarkedRouteFromStoredText(marked.toStoredText().substringBeforeLast("\n")))
        assertNull("no diodes", quantumMarkedRouteFromStoredText(marked.copy(diodes = emptyList()).toStoredText()))
        assertNull("a diode that is no number",
            quantumMarkedRouteFromStoredText(marked.toStoredText().replace("2010", "x")))
    }

    @Test fun `the picture draws a marked layer's start white and finish red, like the wall`() {
        val green = 0xff00ff00.toInt()
        assertEquals(0xffffffff.toInt(), quantumLayerHoldArgb(green, HoldRole.START, marked = true))
        assertEquals(0xffff0000.toInt(), quantumLayerHoldArgb(green, HoldRole.FINISH, marked = true))
        assertEquals(0xffffffff.toInt(), quantumLayerHoldArgb(green, HoldRole.ROUTE_START, marked = true))
        assertEquals(green, quantumLayerHoldArgb(green, HoldRole.HAND, marked = true))
        assertEquals(green, quantumLayerHoldArgb(green, HoldRole.FOOT, marked = true))
        // Next to a second route the wall shows the whole route in its layer colour.
        assertEquals(green, quantumLayerHoldArgb(green, HoldRole.START, marked = false))
        assertEquals(green, quantumLayerHoldArgb(green, HoldRole.FINISH, marked = false))
    }

    @Test fun `only the confirmed marked route of this board is drawn with hold types`() {
        assertTrue(layer(0, confirmed = true).showsQuantumHoldTypes(route))
        assertTrue(layer(0, confirmed = true).showsQuantumHoldTypes(route.uppercase()))
        assertFalse("nothing is marked", layer(0, confirmed = true).showsQuantumHoldTypes(null))
        assertFalse("another route is marked", layer(0, confirmed = true).showsQuantumHoldTypes("other-route"))
        assertFalse("only planned", layer(0, confirmed = false).showsQuantumHoldTypes(route))
        // A new climb staged over the lit one: the picture shows the plan, not the wall.
        assertFalse(
            layer(0, confirmed = true).copy(status = BoardLayerStatus.PREVIEW).showsQuantumHoldTypes(route),
        )

        assertEquals(route, marked.ref().routeOn(board))
        assertNull("the mark is on another board", marked.ref().routeOn(otherBoard))
        assertNull(marked.ref().routeOn(null))
        assertNull((null as QuantumMarkedRouteRef?).routeOn(board))
    }

    private fun layer(slot: Int, confirmed: Boolean, unlistedUntil: Long? = null) = BoardClimbLayer(
        slot = slot,
        climbUuid = "climb-$slot",
        routeUuid = route,
        climbName = "Climb $slot",
        angle = 40,
        userUuid = "user-$slot",
        color = BoardLayerManager.LAYER_COLORS[slot],
        holds = listOf(BoardHold(slot, HoldRole.START)),
        status = if (confirmed) BoardLayerStatus.CONFIRMED else BoardLayerStatus.PREVIEW,
        confirmedRouteUuid = route.takeIf { confirmed },
        unlistedUntilElapsedMs = unlistedUntil,
    )

    @Test fun `the rack allows hold types only when nothing else is lit`() {
        assertTrue(BoardLayerState(layers = listOf(layer(0, confirmed = false))).quantumHoldTypesAllowed(0))
        assertTrue("its own earlier route", BoardLayerState(layers = listOf(layer(0, confirmed = true))).quantumHoldTypesAllowed(0))
        assertTrue("an unsent plan lights nothing",
            BoardLayerState(layers = listOf(layer(0, false), layer(1, false))).quantumHoldTypesAllowed(0))
        assertFalse("another own layer is lit",
            BoardLayerState(layers = listOf(layer(0, false), layer(1, true))).quantumHoldTypesAllowed(0))
        assertFalse("another own layer lit without being listed",
            BoardLayerState(layers = listOf(layer(0, false), layer(1, true, unlistedUntil = 5_000))).quantumHoldTypesAllowed(0))
        assertFalse("another app",
            BoardLayerState(
                layers = listOf(layer(0, false)),
                externalLayers = listOf(ExternalBoardLayer(foreign.routeId, foreign.userId, 0xffff00ff.toInt(), 600)),
            ).quantumHoldTypesAllowed(0))
        assertFalse("a PaintBox picture",
            BoardLayerState(layers = listOf(layer(0, false)), litPaintUsers = setOf("paint")).quantumHoldTypesAllowed(0))
    }
}
