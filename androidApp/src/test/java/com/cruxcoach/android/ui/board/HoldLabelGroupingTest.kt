package com.cruxcoach.android.ui.board

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Test

class HoldLabelGroupingTest {

    private fun hold(id: Int, word: String, x: Float, y: Float) = Triple(id, word, Offset(x, y))

    @Test
    fun `two start holds side by side share one word`() {
        val groups = groupNeighbouringLabels(
            listOf(hold(1, "START", 100f, 500f), hold(2, "START", 140f, 500f)),
            reach = 60f,
        )

        assertEquals(listOf(listOf(1, 2)), groups)
    }

    @Test
    fun `start holds far apart each keep their word`() {
        val groups = groupNeighbouringLabels(
            listOf(hold(1, "START", 100f, 500f), hold(2, "START", 400f, 480f)),
            reach = 60f,
        )

        assertEquals(listOf(listOf(1), listOf(2)), groups)
    }

    @Test
    fun `a start next to a top is not the same word`() {
        val groups = groupNeighbouringLabels(
            listOf(hold(1, "START", 100f, 500f), hold(2, "TOP", 130f, 500f)),
            reach = 60f,
        )

        assertEquals(listOf(listOf(1), listOf(2)), groups)
    }

    @Test
    fun `a hold between two groups joins them`() {
        // 1 and 3 are out of each other's reach; 2 lies between them.
        val groups = groupNeighbouringLabels(
            listOf(hold(1, "TOP", 100f, 100f), hold(3, "TOP", 200f, 100f), hold(2, "TOP", 150f, 100f)),
            reach = 60f,
        )

        assertEquals(listOf(listOf(1, 3, 2)), groups)
    }
}
