package com.cruxcoach.domain.board

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WallClimbPolicyTest {

    private fun max(brand: BoardBrand, width: Long? = null, api: Int? = 3, layout: Long? = null) =
        WallClimbPolicy.maxClimbs(brand, width, api, layout)

    @Test
    fun theWidthOfTheWallSaysHowManyClimbs() {
        assertEquals(4, max(BoardBrand.KILTER, 192), "Kilter 16x12")
        assertEquals(3, max(BoardBrand.KILTER, 144), "Kilter 12x12")
        assertEquals(3, max(BoardBrand.TENSION, 136), "Tension 2, 12 wide")
        assertEquals(2, max(BoardBrand.KILTER, 96), "Kilter 8x12")
        assertEquals(2, max(BoardBrand.KILTER, 112), "Homewall 10x12")
        assertEquals(2, max(BoardBrand.TENSION, 64), "the smallest Tension")
        assertEquals(2, max(BoardBrand.KILTER, null), "size not known")
    }

    @Test
    fun controllersWithLessRoomGetTwo() {
        assertEquals(2, max(BoardBrand.KILTER, 192, api = 2))
        assertEquals(2, max(BoardBrand.KILTER, 192, api = null))
        MoonBoardVariant.entries.forEach { assertEquals(2, max(BoardBrand.MOONBOARD, layout = it.layoutId)) }
        assertEquals(2, max(BoardBrand.SHINYWALL, layout = ShinyWallVariant.ST1.layoutId))
        assertEquals(3, max(BoardBrand.SHINYWALL, layout = ShinyWallVariant.ST5.layoutId))
        assertEquals(1, max(BoardBrand.QUANTUM), "Quantum has its own layers")
    }

    @Test
    fun everyClimbGetsItsOwnColour() {
        BoardBrand.entries.filter { it.isInteractive && it != BoardBrand.QUANTUM }.forEach { brand ->
            val most = listOf(64L, 144L, 192L).maxOf { max(brand, it, layout = ShinyWallVariant.ST5.layoutId) }
            val taken = mutableListOf<WallClimbColor>()
            repeat(most) { taken += requireNotNull(WallClimbPolicy.nextColor(brand, taken)) { "$brand: ${taken.size}" } }
            assertEquals(most, taken.distinct().size, "$brand")
        }
        assertEquals(
            WallClimbColor.CYAN,
            WallClimbPolicy.nextColor(BoardBrand.KILTER, listOf(WallClimbColor.MAGENTA)),
            "a colour that is free again is used first",
        )
        assertNull(WallClimbPolicy.nextColor(BoardBrand.MOONBOARD, listOf(WallClimbColor.BLUE, WallClimbColor.RED)))
    }

    @Test
    fun footHoldsAreDarkerOnlyWhereTheControllerCanShowIt() {
        WallClimbPolicy.palette(BoardBrand.KILTER).forEach { color ->
            assertEquals(color.led, WallClimbPolicy.ledColor(color, HoldRole.HAND, apiLevel = 3))
            assertEquals(color.footLed, WallClimbPolicy.ledColor(color, HoldRole.FOOT, apiLevel = 3))
            assertEquals(color.footLed, WallClimbPolicy.ledColor(color, 4, apiLevel = 3), "a Tension foot")
            assertEquals(color.led, WallClimbPolicy.ledColor(color, HoldRole.FOOT, apiLevel = 2))
            assertTrue(color.footLed in 1 until color.led)
        }
    }

    @Test
    fun aHoldIsBlockedByItsLed() {
        val climb = mapOf(1 to setOf(10), 2 to setOf(20, 21), 3 to setOf(30))
        assertEquals(setOf(2), WallClimbPolicy.blockedHolds(climb, taken = setOf(21, 99)))
        assertEquals(emptySet(), WallClimbPolicy.blockedHolds(climb, taken = setOf(99)))
    }

    @Test
    fun onAMoonBoardTheLedAboveIsTheOneBelowTheNextHold() {
        val variant = MoonBoardVariant.MOONBOARD_2016
        // B5 and B6: one hold over the other, none in common.
        val lower = "p${4 * 11 + 2}r43"
        val upper = "p${5 * 11 + 2}r43"
        fun blocked(mode: MoonBoardLedMode) = WallClimbPolicy.blockedHolds(
            MoonBoardFrameEncoder.ledsByHold(upper, variant, mode),
            MoonBoardFrameEncoder.ledsByHold(lower, variant, mode).values.flatten().toSet(),
        )
        assertEquals(emptySet(), blocked(MoonBoardLedMode.BELOW))
        assertEquals(setOf(5 * 11 + 2), blocked(MoonBoardLedMode.BOTH))
        // Above alone both move up by one, unless the upper one is a finish, which stays below.
        assertEquals(emptySet(), blocked(MoonBoardLedMode.ABOVE))
        assertEquals(
            MoonBoardFrameEncoder.ledsByHold(lower, variant, MoonBoardLedMode.ABOVE).values.single(),
            MoonBoardFrameEncoder.ledsByHold("p${5 * 11 + 2}r44", variant, MoonBoardLedMode.ABOVE).values.single(),
        )
    }

    @Test
    fun severalMoonBoardClimbsKeepTheirLedsAndChangeOnlyTheColour() {
        val variant = MoonBoardVariant.MOONBOARD_2024
        val frames = "p5r42p27r43p60r43p190r44"
        MoonBoardLedMode.entries.forEach { mode ->
            fun leds(frame: ByteArray) = frame.decodeToString().removePrefix("l#").removeSuffix("#")
                .split(',').map { it.drop(1).toInt() }
            val alone = MoonBoardFrameEncoder.encode(frames, variant, mode)
            val colored = requireNotNull(
                MoonBoardFrameEncoder.encodeClimbs(listOf(frames to WallClimbColor.RED), variant, mode),
            )
            assertContentEquals(leds(alone), leds(colored), "$mode")
            assertTrue(colored.decodeToString().removePrefix("l#").split(',').all { it.startsWith("E") })
        }
        assertNull(MoonBoardFrameEncoder.encodeClimbs(listOf(frames to WallClimbColor.CYAN), variant))
    }

    @Test
    fun aShinyWallShowsAClimbInOneOfItsFixedColours() {
        val variant = ShinyWallVariant.ST1
        val holds = listOf(BoardHold(variant.placementId(0), HoldRole.START), BoardHold(variant.placementId(3), HoldRole.FINISH))
        val codes = listOf(WallClimbColor.CYAN to 2, WallClimbColor.MAGENTA to 3, WallClimbColor.YELLOW to 4)
        codes.forEach { (color, code) ->
            val vector = ShinyWallFrameEncoder.stateVector(
                requireNotNull(WallClimbPolicy.shinyWallHolds(holds, color)), variant,
            )
            assertEquals(listOf(code, 0, 0, code), requireNotNull(vector).take(4))
        }
        assertNull(WallClimbPolicy.shinyWallHolds(holds, WallClimbColor.RED))
    }
}
