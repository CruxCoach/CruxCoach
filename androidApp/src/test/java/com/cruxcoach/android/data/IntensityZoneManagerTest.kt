package com.cruxcoach.android.data

import com.cruxcoach.data.repository.PersonalBoardRepository
import com.cruxcoach.domain.board.IntensityZoneEngine
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

class IntensityZoneManagerTest {
    private val difficulties = listOf(10.0, 12.0, 14.0, 16.0, 18.0, 20.0)

    @Test
    fun `personal zones are there without any page asking for them`() = runBlocking {
        val repo = mockk<PersonalBoardRepository> {
            every { getUserSendDifficulties(any(), any()) } returns difficulties.take(3)
            every { getUserBidDifficulties(any(), any()) } returns difficulties.drop(3)
        }

        val zones = withTimeout(5_000) { IntensityZoneManager(repo).zones.first { it.isPersonalized } }

        assertEquals(IntensityZoneEngine.computeZones(difficulties), zones)
    }

    @Test
    fun `a failed first read keeps the fallback and a later one still works`() = runBlocking {
        var locked = true
        val repo = mockk<PersonalBoardRepository> {
            every { getUserSendDifficulties(any(), any()) } answers {
                if (locked) throw IllegalStateException("locked") else difficulties
            }
            every { getUserBidDifficulties(any(), any()) } returns emptyList()
        }
        val firstRead = Job()
        val manager = IntensityZoneManager(repo, CoroutineScope(firstRead + Dispatchers.IO))
        firstRead.children.forEach { it.join() }
        assertEquals(IntensityZoneEngine.computeFallbackZones(null), manager.zones.value)

        locked = false
        manager.recompute()

        assertEquals(IntensityZoneEngine.computeZones(difficulties), manager.zones.value)
    }
}
