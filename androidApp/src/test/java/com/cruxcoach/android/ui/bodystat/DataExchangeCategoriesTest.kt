package com.cruxcoach.android.ui.bodystat

import com.cruxcoach.data.CruxCoachBackup.Category
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class DataExchangeCategoriesTest {
    @Test
    fun `manual backup exposes only released user-facing data`() {
        assertEquals(
            setOf(
                Category.BOARD_LOGBOOK,
                Category.CLIMB_LISTS,
                Category.OWN_CLIMBS,
                // 0.2.4: training, body measurements and fueling have real screens.
                Category.TRAINING,
                Category.BODY_STATS,
                Category.FUEL,
                // FEAT-072: injuries and the comeback diary, health data that is exported only when ticked.
                Category.HEALTH,
            ),
            VISIBLE_CATEGORIES,
        )
        assertEquals(setOf(Category.HEALTH), OPT_IN_CATEGORIES)
        assertFalse(Category.HEALTH in DataExchangeState().exportCategories)
        assertFalse(Category.HEALTH in Category.DEFAULTS)
    }

    @Test
    fun `an export counts only what its format can write`() {
        val all = DataExchangeState()
        assertEquals(6, all.writtenCategories.size)
        listOf(DataExchangeFormat.CSV_ZIP, DataExchangeFormat.EXCEL).forEach { format ->
            assertEquals(
                setOf(Category.BOARD_LOGBOOK, Category.CLIMB_LISTS, Category.OWN_CLIMBS),
                all.copy(exportFormat = format).writtenCategories,
            )
        }
    }

    @Test
    fun `manual board logbook selection includes private climb notes and timed sessions on the wire`() {
        assertEquals(
            setOf(Category.BOARD_LOGBOOK, Category.CLIMB_NOTES, Category.BOARD_SESSIONS),
            setOf(Category.BOARD_LOGBOOK).withLogbookParts(),
        )
        assertEquals(setOf(Category.CLIMB_LISTS), setOf(Category.CLIMB_LISTS).withLogbookParts())
    }

    @Test
    fun `wire-format climb notes and sessions appear as board logbook in manual import`() {
        listOf(Category.CLIMB_NOTES, Category.BOARD_SESSIONS).forEach {
            assertEquals(setOf(Category.BOARD_LOGBOOK), setOf(it).toManualCategories())
        }
    }
}
