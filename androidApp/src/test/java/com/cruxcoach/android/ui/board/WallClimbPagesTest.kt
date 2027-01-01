package com.cruxcoach.android.ui.board

import androidx.compose.ui.graphics.Color
import com.cruxcoach.android.ble.WallChoice
import com.cruxcoach.android.ble.WallClimb
import com.cruxcoach.data.repository.ClimbWithStats
import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.domain.board.BoardHold
import com.cruxcoach.domain.board.HoldRole
import com.cruxcoach.domain.board.WallClimbColor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a climb page offers while climbs are lit on a board that shows one picture. */
class WallClimbPagesTest {

    private fun climb(uuid: String, vararg holds: Int, color: WallClimbColor = WallClimbColor.CYAN, angle: Int = 40) = WallClimb(
        uuid = uuid, name = uuid, angle = angle, difficultyAverage = 16.0, brand = BoardBrand.KILTER, layoutId = 1,
        productSizeId = 10, holds = holds.map { BoardHold(it, HoldRole.HAND) }, frames = "f-$uuid", color = color,
        leds = holds.toSet(),
    )

    private fun candidate(climb: WallClimb, onePicture: Boolean = true) =
        WallCandidate(climb, climb.holds.associate { it.placementId to setOf(it.placementId) }, onePicture)

    private fun page(
        lit: List<WallClimb>,
        climb: WallClimb,
        plus: Boolean = false,
        replaces: String? = null,
        max: Int = 3,
        turnsOffAlone: Boolean = true,
        onePicture: Boolean = true,
        takes: (List<WallClimb>) -> Boolean = { true },
    ) = WallClimbPages.page(
        lit, WallChoice(plus, replaces), candidate(climb, onePicture),
        WallLimits(max, turnsOffAlone, takes = takes),
    )

    private fun stats(climb: WallClimb) = ClimbWithStats(
        uuid = climb.uuid, layoutId = climb.layoutId, setterUsername = null, name = climb.name, frames = climb.frames,
        framesCount = 1, difficultyAverage = null, qualityAverage = null, ascensionistCount = null,
    )

    private val unlit = Color.White
    private val a = climb("a", 1, 2)
    private val b = climb("b", 3, 4, color = WallClimbColor.MAGENTA)
    private val c = climb("c", 5, 6)

    @Test fun `with nothing lit the page is the ordinary one`() = assertNull(page(emptyList(), a))

    @Test fun `without the plus one climb replaces the other as ever`() {
        val page = requireNotNull(page(listOf(a), c))
        assertEquals(WallLampAction.Alone, page.action)
        assertTrue(page.plusOffered)
        assertFalse(page.plusArmed)
        assertFalse("role colours", page.oneColour)
        assertEquals("the dot of a climb lit alone has no colour of its own", WallClimbPages.ALONE, page.dots.single().color)
        assertNull("the lamp promises no colour", (page.lamp as QuantumLampPlan.Light).color)
    }

    @Test fun `the plus adds the next climb in a colour of its own`() {
        val page = requireNotNull(page(listOf(a), c, plus = true))
        val light = page.action as WallLampAction.Light
        assertEquals(listOf("a", "c"), light.target.map { it.uuid })
        assertEquals(listOf(WallClimbColor.CYAN, WallClimbColor.MAGENTA), light.target.map { it.color })
        assertEquals(WallClimbColor.MAGENTA.argb, (page.lamp as QuantumLampPlan.Light).color)
        assertTrue(page.plusArmed)
        assertEquals(WallClimbColor.MAGENTA.argb, page.plusColor)
        assertTrue(page.oneColour)
    }

    @Test fun `the picture shows what the wall shows`() {
        assertNull("role colours while it is alone", page(listOf(a), a)?.picture(stats(a), a.holds, unlit))
        assertNull("also with the plus on", page(listOf(a), a, plus = true)?.picture(stats(a), a.holds, unlit))
        val next = requireNotNull(page(listOf(a), c, plus = true)?.picture(stats(c), c.holds, unlit))
        assertEquals("not lit yet", unlit, next.ownColor)
        assertEquals(setOf(1, 2), next.otherHolds.keys)
        val both = requireNotNull(page(listOf(a, b), a)?.picture(stats(a), a.holds, unlit))
        assertEquals(Color(WallClimbColor.CYAN.argb), both.ownColor)
        assertEquals(mapOf(3 to Color(WallClimbColor.MAGENTA.argb), 4 to Color(WallClimbColor.MAGENTA.argb)), both.otherHolds)
        assertNull("another board's climb", page(listOf(a, b), a)?.picture(stats(a).copy(layoutId = 8), a.holds, unlit))
    }

    @Test fun `a climb lit alone keeps the white dot on its own page, and its colour beside the next one`() {
        assertEquals(WallClimbPages.ALONE, page(listOf(a), a, plus = true)?.dots?.single()?.color)
        assertEquals(WallClimbColor.CYAN.argb, page(listOf(a), c, plus = true)?.dots?.single()?.color)
    }

    @Test fun `start and top have the colour they have on the wall, for every lit climb`() {
        fun startAndTop(climb: WallClimb) = climb.copy(
            holds = climb.holds.mapIndexed { i, hold -> hold.copy(roleId = if (i == 0) HoldRole.START else HoldRole.FINISH) },
        )
        val first = startAndTop(a)
        val second = startAndTop(b)
        val white = Color(0xFFFFFFFF)
        val red = Color(0xFFFF3B3B)
        val lit = requireNotNull(page(listOf(first, second), first)?.picture(stats(first), first.holds, unlit))
        assertEquals(mapOf(1 to white, 2 to red, 3 to white, 4 to red), lit.marks)
        assertEquals("whose they are", setOf(3, 4), lit.otherHolds.keys)
        // Not lit yet, this climb has no marks. A hold it shares with a lit one is drawn as its own.
        val next = climb("c", 4, 6)
        val picture = requireNotNull(page(listOf(first, second), next)?.picture(stats(next), startAndTop(next).holds, unlit))
        assertEquals(mapOf(1 to white, 2 to red, 3 to white), picture.marks)
        val alone = requireNotNull(page(listOf(first), c, plus = true)?.picture(stats(c), c.holds, unlit))
        assertEquals("one is lit: the next send colours both", mapOf(1 to white, 2 to red), alone.marks)
    }

    @Test fun `a MoonBoard shows start and top green`() {
        fun moon(uuid: String, frames: String, color: WallClimbColor) = WallClimb(
            uuid = uuid, name = uuid, angle = 40, difficultyAverage = 16.0, brand = BoardBrand.MOONBOARD, layoutId = 2,
            productSizeId = null, holds = emptyList(), frames = frames, color = color, leds = setOf(uuid.hashCode()),
        )
        val one = moon("one", "p5r42p27r43p190r44", WallClimbColor.BLUE)
        val two = moon("two", "p7r42p29r43p192r44", WallClimbColor.RED)
        val page = requireNotNull(
            WallClimbPages.page(listOf(one, two), WallChoice(), WallCandidate(one, mapOf(5 to setOf(1)), true), WallLimits(2, true)),
        )
        val picture = requireNotNull(page.picture(stats(one).copy(boardBrand = "moonboard"), emptyList(), unlit))
        assertEquals(setOf(5, 190, 7, 192), picture.marks.keys)
        assertEquals(setOf(Color(0xFF00FF00)), picture.marks.values.toSet())
    }

    @Test fun `the feet of the other climbs are told apart in the picture`() {
        val withFoot = a.copy(holds = listOf(BoardHold(1, HoldRole.HAND), BoardHold(2, HoldRole.FOOT)))
        val picture = page(listOf(withFoot, b), c)?.picture(stats(c), c.holds, unlit)
        assertEquals(setOf(2), picture?.otherFeet)
    }

    @Test fun `the other side of a lit climb is not lit`() {
        val otherSide = a.copy(holds = listOf(BoardHold(8, HoldRole.HAND)), leds = setOf(8))
        val stats = ClimbWithStats(
            uuid = "a", layoutId = 1, setterUsername = null, name = "a", frames = "f-a", framesCount = 1,
            difficultyAverage = null, qualityAverage = null, ascensionistCount = null,
        )
        val picture = requireNotNull(page(listOf(a, b), otherSide)?.picture(stats, otherSide.holds, Color.White))
        assertEquals(Color.White, picture.ownColor)
        assertEquals("the lit side stays in the picture", setOf(1, 2, 3, 4), picture.otherHolds.keys)
    }

    @Test fun `a climb with a hold that has no LED here does not join`() {
        val climb = climb("d", 7, 9)
        val page = WallClimbPages.page(
            listOf(a), WallChoice(plus = true), WallCandidate(climb, mapOf(7 to setOf(7)), true), WallLimits(3, true),
        )
        assertEquals(WallLampAction.No(WallMisfit.BOARD), page?.action)
    }

    @Test fun `the climb that goes off with the next press is named and fades in the picture`() {
        val swap = requireNotNull(page(listOf(a, b), c, replaces = "b"))
        assertEquals("b", swap.leaving?.uuid)
        val rings = requireNotNull(swap.picture(stats(c), c.holds, unlit)).otherHolds
        assertEquals(1f, rings.getValue(1).alpha)
        assertTrue(rings.getValue(3).alpha < 0.5f)
        assertNull("the plus adds", page(listOf(a, b), c, plus = true)?.leaving)
        assertNull("one climb is replaced as ever", page(listOf(a), c)?.leaving)
        assertNull("the page of a lit climb turns it off", page(listOf(a, b), a)?.leaving)
        val neighbour = requireNotNull(swap.picture(stats(climb("d", 7, 8)), climb("d", 7, 8).holds, unlit)).otherHolds
        assertEquals("nothing is decided for the next page yet", 1f, neighbour.getValue(3).alpha)
    }

    @Test fun `the lamp of a lit climb turns only that one off`() {
        assertEquals(listOf(b), (page(listOf(a, b), a)?.action as WallLampAction.Off).rest)
        assertEquals(emptyList<WallClimb>(), (page(listOf(a), a)?.action as WallLampAction.Off).rest)
    }

    @Test fun `where another phone may write a single climb is sent again`() {
        assertEquals(WallLampAction.Alone, page(listOf(a), a, turnsOffAlone = false)?.action)
        assertEquals("several are known to be ours", listOf(b), (page(listOf(a, b), a, turnsOffAlone = false)?.action as WallLampAction.Off).rest)
    }

    @Test fun `with several lit the lamp replaces the marked climb, else the first`() {
        val first = page(listOf(a, b), c)?.action as WallLampAction.Light
        assertEquals(listOf("c", "b"), first.target.map { it.uuid })
        assertEquals("it takes over the colour", WallClimbColor.CYAN, first.added.color)
        val marked = requireNotNull(page(listOf(a, b), c, replaces = "b"))
        assertEquals(listOf("a", "c"), (marked.action as WallLampAction.Light).target.map { it.uuid })
        assertEquals(listOf(false, true), marked.dots.map { it.lampTarget })
        assertEquals("a climb that is gone is no target", listOf("c", "b"),
            (page(listOf(a, b), c, replaces = "gone")?.action as WallLampAction.Light).target.map { it.uuid })
    }

    @Test fun `a taken hold is shown and nothing is sent`() {
        val page = requireNotNull(page(listOf(a), climb("d", 2, 7), plus = true))
        assertEquals(WallLampAction.No(WallMisfit.HOLDS), page.action)
        assertEquals(mapOf(2 to WallClimbColor.CYAN.argb), page.blocked)
        assertTrue(page.lamp is QuantumLampPlan.NoFit)
    }

    @Test fun `holds of the climb that makes room do not count`() {
        val page = requireNotNull(page(listOf(a, b), climb("d", 2, 7)))
        assertEquals(listOf("d", "b"), (page.action as WallLampAction.Light).target.map { it.uuid })
        assertEquals(WallLampAction.No(WallMisfit.HOLDS), page(listOf(a, b), climb("d", 2, 7), replaces = "b")?.action)
    }

    @Test fun `another angle, size, layout or a route does not join`() {
        fun why(climb: WallClimb, onePicture: Boolean = true) =
            (page(listOf(a), climb, plus = true, onePicture = onePicture)?.action as WallLampAction.No).why
        assertEquals(WallMisfit.ANGLE, why(climb("d", 7, angle = 45)))
        assertEquals(WallMisfit.BOARD, why(climb("d", 7).copy(productSizeId = 14)))
        assertEquals(WallMisfit.BOARD, why(climb("d", 7).copy(layoutId = 8)))
        assertEquals("no hold of it on this wall", WallMisfit.BOARD, why(climb("d")))
        assertEquals(WallMisfit.ROUTE, why(climb("d", 7), onePicture = false))
    }

    @Test fun `the controller's limit is known before the press`() {
        val page = requireNotNull(page(listOf(a), c, plus = true, takes = { climbs -> climbs.sumOf { it.leds.size } < 4 }))
        assertEquals(WallLampAction.No(WallMisfit.TOO_MANY), page.action)
        assertEquals(emptyMap<Int, Int>(), page.blocked)
    }

    @Test fun `a mirrored lit climb replaces itself and must fit beside the others`() {
        val mirrored = a.copy(holds = listOf(BoardHold(8, HoldRole.HAND)), leds = setOf(8))
        val light = page(listOf(a, b), mirrored)?.action as WallLampAction.Light
        assertEquals(listOf("a", "b"), light.target.map { it.uuid })
        assertEquals(setOf(8), light.target.first().leds)
        val onB = a.copy(holds = listOf(BoardHold(3, HoldRole.HAND)), leds = setOf(3))
        assertEquals(WallLampAction.No(WallMisfit.HOLDS), page(listOf(a, b), onB)?.action)
        assertEquals("alone it is the ordinary send", WallLampAction.Alone, page(listOf(a), mirrored)?.action)
    }

    @Test fun `no plus once the wall is full`() {
        assertTrue(requireNotNull(page(listOf(a, b), c, max = 3)).plusOffered)
        val full = requireNotNull(page(listOf(a, b), c, plus = true, max = 2))
        assertFalse(full.plusOffered)
        assertFalse(full.plusArmed)
        assertEquals(WallLampAction.No(WallMisfit.TOO_MANY), full.action)
    }

    @Test fun `a list climb fits by the same rule as the lamp`() {
        val limits = WallLimits(3, true)
        val plus = WallChoice(plus = true)
        assertTrue(WallClimbPages.fits(listOf(a, b), plus, candidate(c), limits))
        assertFalse(WallClimbPages.fits(listOf(a, b), plus, candidate(climb("d", 4)), limits))
        assertFalse(WallClimbPages.fits(listOf(a, b), plus, candidate(c), limits.copy(maxClimbs = 2)))
        assertEquals(WallClimbColor.YELLOW, WallClimbPages.nextColor(listOf(a, b), plus))
    }

    @Test fun `with the plus off and several lit a climb fits that can take the place of the last one`() {
        val limits = WallLimits(2, true)
        val onB = climb("d", 4, 7)
        assertTrue(WallClimbPages.fits(listOf(a, b), WallChoice(replaces = "b"), candidate(onB), limits))
        assertFalse(WallClimbPages.fits(listOf(a, b), WallChoice(replaces = "a"), candidate(onB), limits))
        assertEquals(WallClimbColor.MAGENTA, WallClimbPages.nextColor(listOf(a, b), WallChoice(replaces = "b")))
        assertFalse("one lit, no plus: every climb replaces it", WallClimbPages.several(listOf(a), WallChoice()))
        assertTrue(WallClimbPages.several(listOf(a), WallChoice(plus = true)))
        assertTrue(WallClimbPages.several(listOf(a, b), WallChoice()))
        assertFalse(WallClimbPages.several(emptyList(), WallChoice(plus = true)))
    }

    @Test fun `a swipe keeps the order of the list and the page on screen`() {
        val swipe = WallSwipe(listOf("a", "b", "c", "d", "e"), shown = setOf("b", "e"), angle = 40)
        assertEquals(listOf("b", "e"), swipe.pages(null))
        assertEquals(listOf("b", "d", "e"), swipe.pages("d"))
        assertEquals("opened from elsewhere", listOf("b", "e", "x"), swipe.pages("x"))
    }
}
