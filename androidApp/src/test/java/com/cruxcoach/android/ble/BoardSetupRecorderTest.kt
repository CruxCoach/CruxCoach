package com.cruxcoach.android.ble

import com.cruxcoach.android.data.BoardSetup
import com.cruxcoach.android.data.UserPreferences
import com.cruxcoach.android.data.setup
import com.cruxcoach.android.data.toRemembered
import com.cruxcoach.android.fakes.createTestUserPreferences
import com.cruxcoach.domain.board.BoardBrand
import io.mockk.every
import io.mockk.mockk
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class BoardSetupRecorderTest {
    private val link = MutableStateFlow(ConnectionState.DISCONNECTED)
    private val descriptor = MutableStateFlow<DiscoveredBoard?>(null)
    private val connection = mockk<BoardBleConnection> {
        every { connectionState } returns link
        every { connectedBoardDescriptor } returns descriptor
    }
    private val wall = DiscoveredBoard("Tension Board", "", 3, "AA:01", -50, BoardBrand.TENSION)
    private val mirror = BoardSetup(BoardBrand.TENSION, 10, 6)
    private val spray = BoardSetup(BoardBrand.TENSION, 11, 6)

    private fun TestScope.settle() {
        runCurrent()
        advanceTimeBy(BoardSetupRecorder.SETTLE_MS + 1)
        runCurrent()
    }

    private suspend fun TestScope.connect(preferences: UserPreferences, board: DiscoveredBoard = wall) {
        descriptor.value = board
        link.value = ConnectionState.CONNECTED
        if (!board.isCruxRelay) preferences.setRememberedBoardController(board.toRemembered())
        settle()
    }

    private suspend fun UserPreferences.stored() = rememberedBoards.first().single().setup

    @Test
    fun `a layout changed while connected is remembered, also after sending`() = runTest {
        val preferences = createTestUserPreferences(backgroundScope)
        preferences.applyBoardSetup(mirror)
        BoardSetupRecorder(connection, preferences, backgroundScope).apply { install(); install() }
        connect(preferences)
        assertNull(preferences.stored())

        link.value = ConnectionState.SENDING
        descriptor.value = wall.copy(advertisesWhileConnected = true)
        preferences.applyBoardSetup(spray)
        settle()
        assertEquals(spray, preferences.stored())
        preferences.applyBoardSetup(mirror)
        settle()
        assertEquals(mirror, preferences.stored())
    }

    @Test
    fun `connecting with another layout set does not overwrite the remembered one`() = runTest {
        val preferences = createTestUserPreferences(backgroundScope)
        preferences.applyBoardSetup(mirror)
        preferences.setRememberedBoardController(wall.toRemembered())
        preferences.setRememberedBoardSetup(wall.toRemembered(), mirror)
        preferences.applyBoardSetup(spray)
        BoardSetupRecorder(connection, preferences, backgroundScope).install()
        connect(preferences)
        assertEquals(mirror, preferences.stored())
    }

    @Test
    fun `a change after disconnecting or for another family is not about this board`() = runTest {
        val preferences = createTestUserPreferences(backgroundScope)
        preferences.applyBoardSetup(mirror)
        BoardSetupRecorder(connection, preferences, backgroundScope).install()
        connect(preferences)
        preferences.setRememberedBoardSetup(wall.toRemembered(), mirror)

        // As the Kilter pickers write it: layout and size first, the brand last.
        preferences.setBoardLayoutId(1)
        preferences.setBoardProductSizeId(10)
        preferences.setBoardBrand("kilter")
        settle()
        assertEquals(mirror, preferences.stored())

        link.value = ConnectionState.DISCONNECTED
        descriptor.value = null
        settle()
        preferences.applyBoardSetup(spray)
        settle()
        assertEquals(mirror, preferences.stored())
    }

    @Test
    fun `a relay of another phone records nothing`() = runTest {
        val preferences = createTestUserPreferences(backgroundScope)
        preferences.applyBoardSetup(mirror)
        preferences.setRememberedBoardController(wall.toRemembered())
        preferences.setRememberedBoardSetup(wall.toRemembered(), mirror)
        BoardSetupRecorder(connection, preferences, backgroundScope).install()
        connect(preferences, wall.copy(isCruxRelay = true))
        preferences.applyBoardSetup(spray)
        settle()
        assertEquals(mirror, preferences.stored())
    }
}
