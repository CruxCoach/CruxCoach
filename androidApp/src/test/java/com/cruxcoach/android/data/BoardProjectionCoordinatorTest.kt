package com.cruxcoach.android.data

import com.cruxcoach.android.ble.ClimbBleAdvertiser
import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.domain.relay.CompleteClimb
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Test

class BoardProjectionCoordinatorTest {

    @Test
    fun `identified relay write updates local and nearby projection`() = runTest {
        val queue = mockk<SessionQueueManager>(relaxed = true)
        every { queue.state } returns MutableStateFlow(
            SessionQueueState(role = SessionRole.HOST),
        )
        val boardState = mockk<BoardStateManager>(relaxed = true)
        val identifier = mockk<RelayClimbIdentifier>()
        coEvery { identifier.identify(any()) } returns
            RelayClimbIdentifier.Identified("external-climb", 35)
        val advertiser = mockk<ClimbBleAdvertiser>(relaxed = true)
        every {
            advertiser.advertiseClimb("external-climb", 35, true, true, KILTER_ORIGINAL)
        } returns "started"
        val preferences = mockk<UserPreferences>()
        every { preferences.nearbyClimbSharing } returns flowOf(true)
        every { preferences.boardBrand } returns flowOf("kilter")
        every { preferences.boardLayoutId } returns flowOf(1)
        val coordinator = BoardProjectionCoordinator(
            queue,
            boardState,
            identifier,
            advertiser,
            preferences,
        )
        val climb = CompleteClimb(
            rawBytes = byteArrayOf(1, 2, 3),
            chunks = listOf(byteArrayOf(1, 2, 3)),
            framesHash = 42L,
            holdCount = 1,
        )

        coordinator.onExternalBoardWrite(climb)

        verify(exactly = 1) { queue.markExternalBoardWrite(null, 0, true) }
        verify(exactly = 1) { queue.markExternalBoardWrite("external-climb", 35, true) }
        // Identified against the selected board's catalogue, so recorded on it.
        coVerify(exactly = 1) { boardState.setLastClimb("external-climb", 35, true, KILTER_ORIGINAL) }
        verify(exactly = 1) {
            advertiser.advertiseClimb("external-climb", 35, true, true, KILTER_ORIGINAL)
        }
    }

    @Test
    fun `nearby sharing off keeps identified external climb local`() = runTest {
        val queue = mockk<SessionQueueManager>(relaxed = true)
        every { queue.state } returns MutableStateFlow(
            SessionQueueState(role = SessionRole.HOST),
        )
        val boardState = mockk<BoardStateManager>(relaxed = true)
        val identifier = mockk<RelayClimbIdentifier>()
        coEvery { identifier.identify(any()) } returns
            RelayClimbIdentifier.Identified("private-climb", 40)
        val advertiser = mockk<ClimbBleAdvertiser>(relaxed = true)
        val preferences = mockk<UserPreferences>()
        every { preferences.nearbyClimbSharing } returns flowOf(false)
        every { preferences.boardBrand } returns flowOf("kilter")
        every { preferences.boardLayoutId } returns flowOf(1)
        val coordinator = BoardProjectionCoordinator(
            queue,
            boardState,
            identifier,
            advertiser,
            preferences,
        )

        coordinator.onExternalBoardWrite(
            CompleteClimb(byteArrayOf(1), listOf(byteArrayOf(1)), 7L, 1),
        )

        verify(exactly = 1) { queue.markExternalBoardWrite(null, 0, true) }
        // The own banner names it; the session keeps it from phones nearby.
        verify(exactly = 1) { queue.markExternalBoardWrite("private-climb", 40, shared = false) }
        coVerify(exactly = 1) { boardState.setLastClimb("private-climb", 40, true, KILTER_ORIGINAL) }
        verify(exactly = 1) {
            advertiser.advertiseClimb("private-climb", 40, false, true, KILTER_ORIGINAL)
        }
    }

    private companion object {
        val KILTER_ORIGINAL = ProjectedBoard(BoardBrand.KILTER, 1L)
    }
}
