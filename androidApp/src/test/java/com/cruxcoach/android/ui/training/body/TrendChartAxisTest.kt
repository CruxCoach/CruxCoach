package com.cruxcoach.android.ui.training.body

import org.junit.Assert.assertEquals
import org.junit.Test

class TrendChartAxisTest {
    @Test fun `a single day sits in the middle, where its trend is drawn`() {
        // The reading was drawn at the left edge and the trend in the middle: two dots for one weighing.
        assertEquals(0.5f, dayFraction(20_000, 20_000, 20_000), 0f)
    }

    @Test fun `several days keep their distances in time`() {
        assertEquals(0f, dayFraction(100, 100, 110), 0f)
        assertEquals(0.3f, dayFraction(103, 100, 110), 1e-6f)
        assertEquals(1f, dayFraction(110, 100, 110), 0f)
    }
}
