package com.cruxcoach.android.ui.board

import com.cruxcoach.data.repository.ClimbSortField
import com.cruxcoach.data.repository.SortDirection
import org.junit.Assert.assertEquals
import org.junit.Test

class SortDirectionAfterFieldChangeTest {

    @Test
    fun `a name or a grade starts at the low end`() {
        assertEquals(
            SortDirection.ASC,
            sortDirectionAfterFieldChange(ClimbSortField.ASCENSIONISTS, ClimbSortField.NAME, SortDirection.DESC),
        )
        assertEquals(
            SortDirection.ASC,
            sortDirectionAfterFieldChange(ClimbSortField.QUALITY, ClimbSortField.DIFFICULTY, SortDirection.DESC),
        )
    }

    @Test
    fun `leaving name or grade returns to the top first order`() {
        assertEquals(
            SortDirection.DESC,
            sortDirectionAfterFieldChange(ClimbSortField.NAME, ClimbSortField.ASCENSIONISTS, SortDirection.ASC),
        )
        assertEquals(
            SortDirection.DESC,
            sortDirectionAfterFieldChange(ClimbSortField.DIFFICULTY, ClimbSortField.NEWEST, SortDirection.ASC),
        )
    }

    @Test
    fun `a direction the climber turned round is kept within the same kind of field`() {
        assertEquals(
            SortDirection.ASC,
            sortDirectionAfterFieldChange(ClimbSortField.ASCENSIONISTS, ClimbSortField.QUALITY, SortDirection.ASC),
        )
        assertEquals(
            SortDirection.DESC,
            sortDirectionAfterFieldChange(ClimbSortField.NAME, ClimbSortField.DIFFICULTY, SortDirection.DESC),
        )
    }

    @Test
    fun `choosing the field that is already chosen changes nothing`() {
        assertEquals(
            SortDirection.DESC,
            sortDirectionAfterFieldChange(ClimbSortField.NAME, ClimbSortField.NAME, SortDirection.DESC),
        )
    }
}
