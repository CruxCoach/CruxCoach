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

    @Test
    fun `not climbed for long always opens on the never climbed and the longest ago`() {
        // From a field read from the top, and from a name list the climber had turned to Z.
        assertEquals(
            SortDirection.ASC,
            sortDirectionAfterFieldChange(ClimbSortField.ASCENSIONISTS, ClimbSortField.LAST_CLIMBED, SortDirection.DESC),
        )
        assertEquals(
            SortDirection.ASC,
            sortDirectionAfterFieldChange(ClimbSortField.NAME, ClimbSortField.LAST_CLIMBED, SortDirection.DESC),
        )
        assertEquals(
            SortDirection.ASC,
            sortDirectionAfterFieldChange(ClimbSortField.DIFFICULTY, ClimbSortField.LAST_CLIMBED, SortDirection.ASC),
        )
    }

    @Test
    fun `not climbed for long stays turned round when it is chosen again`() {
        assertEquals(
            SortDirection.DESC,
            sortDirectionAfterFieldChange(ClimbSortField.LAST_CLIMBED, ClimbSortField.LAST_CLIMBED, SortDirection.DESC),
        )
    }

    @Test
    fun `leaving not climbed for long returns to the top first order`() {
        assertEquals(
            SortDirection.DESC,
            sortDirectionAfterFieldChange(ClimbSortField.LAST_CLIMBED, ClimbSortField.ASCENSIONISTS, SortDirection.ASC),
        )
        assertEquals(
            SortDirection.ASC,
            sortDirectionAfterFieldChange(ClimbSortField.LAST_CLIMBED, ClimbSortField.NAME, SortDirection.ASC),
        )
    }

    @Test
    fun `leaving not climbed for long turned round starts the next field from its own end`() {
        // Its "last climbed" end is no Z and no hardest grade: a name or a grade chosen next opens ascending.
        assertEquals(
            SortDirection.ASC,
            sortDirectionAfterFieldChange(ClimbSortField.LAST_CLIMBED, ClimbSortField.NAME, SortDirection.DESC),
        )
        assertEquals(
            SortDirection.ASC,
            sortDirectionAfterFieldChange(ClimbSortField.LAST_CLIMBED, ClimbSortField.DIFFICULTY, SortDirection.DESC),
        )
        assertEquals(
            SortDirection.DESC,
            sortDirectionAfterFieldChange(ClimbSortField.LAST_CLIMBED, ClimbSortField.ASCENSIONISTS, SortDirection.DESC),
        )
    }
}
