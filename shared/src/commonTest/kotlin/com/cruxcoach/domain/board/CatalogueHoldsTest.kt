package com.cruxcoach.domain.board

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

class CatalogueHoldsTest {

    private val random = Random(5)
    private val roles = listOf(12, 13, 14, 15, 1, 2, 3, 4, 42, 43, 44, 45)
    private val climbs = (1..3_000).associate { number ->
        "climb-$number" to (0 until random.nextInt(0, 9)).joinToString("") { "p${random.nextInt(1, 40)}r${roles.random(random)}" }
    }
    private val holds = CatalogueHolds.Builder().apply { climbs.forEach { (uuid, frames) -> add(uuid, frames) } }.build()

    @Test
    fun `finds the climbs a look at every frames string finds`() {
        val low = BoardZone(minX = 0, maxX = 30, minY = 0, maxY = 0)
        // Hold 39 is not on this board.
        val places = (1..38).associateWith { it.toLong() to 0L }
        for (selected in listOf(emptySet(), setOf(7), setOf(3, 12), setOf(3, 12, 30), setOf(99))) {
            for (zone in listOf(null, low)) {
                if (selected.isEmpty() && zone == null) continue
                val expected = climbs.filterValues { frames ->
                    selected.all { HoldHeatmapComputer.holdLikePattern(it) in frames } &&
                        (zone == null || BoardZoneFilter.climbInZone(frames, places, zone)) && frames.isNotEmpty()
                }.keys
                val found = holds.matching(
                    selected,
                    inside = zone?.let { area -> { id: Int -> places[id]?.let { (x, y) -> area.contains(x, y) } == true } },
                )
                assertEquals(expected, found, "$selected in $zone")
            }
        }
    }

    @Test
    fun `counts the uses of a hold like the heat map of all frames`() {
        val frames = climbs.values.toList()
        assertEquals(HoldHeatmapComputer.computeGlobalHeatmap(frames), holds.usage())
        for (role in listOf(HoldRole.START, HoldRole.HAND, HoldRole.FINISH, HoldRole.FOOT)) {
            assertEquals(HoldHeatmapComputer.computeHeatmapByRole(frames, role), holds.usage(role))
        }
    }
}
