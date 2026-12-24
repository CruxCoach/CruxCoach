package com.cruxcoach.android.ui.board

import app.cash.turbine.test
import com.cruxcoach.android.ble.ConnectionState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The mirror button, the picture and the holds that go to the wall show the same
 * side of the board, also after the climb is read again for another angle.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BoardClimbDetailMirrorTest : BoardClimbDetailTestBase() {

    @Test
    fun anotherAngle_keepsTheClimbMirrored() = runTest {
        val vm = buildViewModel()
        vm.state.test {
            var s = awaitItem()
            while (s.isLoading) s = awaitItem()
            assertEquals(listOf(1, 3), s.placements())

            vm.toggleMirror()
            while (!s.isMirrored) s = awaitItem()
            assertEquals(listOf(2, 4), s.placements())

            vm.onAngleSelected(45)
            while (s.angle != 45 || s.isLoading) s = awaitItem()
            assertTrue(s.isMirrored)
            assertEquals(listOf(2, 4), s.placements())
            assertEquals(listOf(listOf(2, 4)), s.playback.allFrames.map { frame -> frame.map { it.placementId } })

            // And back: the button still leads to the side the climb was set on.
            vm.toggleMirror()
            while (s.isMirrored) s = awaitItem()
            assertEquals(listOf(1, 3), s.placements())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun anotherAngle_sendsTheMirroredHolds() = runTest {
        connection.value = ConnectionState.CONNECTED
        val vm = buildViewModel()
        awaitSends(1)
        vm.toggleMirror()
        awaitSends(2)
        vm.onAngleSelected(45)
        awaitSends(3)
        assertEquals(listOf(listOf(1, 3), listOf(2, 4), listOf(2, 4)), sent.toList())
    }

    @Test
    fun swipingAwayAndBack_opensTheClimbUnmirrored_withMatchingHolds() = runTest {
        val vm = buildViewModel()
        vm.state.test {
            var s = awaitItem()
            while (s.isLoading) s = awaitItem()
            vm.toggleMirror()
            vm.onAngleSelected(45)
            while (s.angle != 45 || s.isLoading) s = awaitItem()
            assertTrue(s.isMirrored)

            val cached = vm.pageCache.value.getValue(climbUuid)
            assertFalse(cached.isMirrored)
            assertEquals(listOf(1, 3), cached.placements())

            vm.switchClimb(otherUuid, 45)
            while (s.climb?.uuid != otherUuid || s.isLoading) s = awaitItem()
            assertFalse(s.isMirrored)

            vm.switchClimb(climbUuid, 45)
            while (s.climb?.uuid != climbUuid || s.isLoading) s = awaitItem()
            assertFalse(s.isMirrored)
            assertEquals(listOf(1, 3), s.placements())
            cancelAndIgnoreRemainingEvents()
        }
    }
}
