package com.cruxcoach.android.ui.theme

import com.cruxcoach.android.data.GradeScale
import com.cruxcoach.android.util.GradeDisplayHelper
import com.cruxcoach.domain.board.IntensityZones
import org.junit.Assert.assertEquals
import org.junit.Test

class GradeColourTest {

    /** Two climbs shown as 6a, one green and one orange: their exact averages were on two sides of a zone's end. */
    @Test
    fun `climbs with the same grade have the same colour`() {
        val zones = IntensityZones(warmUpCeiling = 16.1, optimalCeiling = 20.6, isPersonalized = true)
        for (scale in GradeScale.entries) {
            val colours = (100..340).map { it / 10.0 }
                .groupBy { GradeDisplayHelper.formatDifficulty(it, scale) }
                .mapValues { (_, same) -> same.map { zoneColorForDifficulty(it, zones) }.distinct().size }
            assertEquals(emptyMap<String, Int>(), colours.filterValues { it != 1 })
        }
    }
}
