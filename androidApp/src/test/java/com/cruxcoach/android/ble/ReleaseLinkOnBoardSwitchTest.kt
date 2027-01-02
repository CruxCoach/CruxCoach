package com.cruxcoach.android.ble

import com.cruxcoach.android.data.BoardSetup
import com.cruxcoach.android.data.UserPreferences
import com.cruxcoach.android.data.recordOf
import com.cruxcoach.android.data.setup
import com.cruxcoach.android.data.toRemembered
import com.cruxcoach.android.fakes.createTestDataStore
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/** The remembered layout together with what the app does to the link when the layout changes. */
@OptIn(ExperimentalCoroutinesApi::class)
class ReleaseLinkOnBoardSwitchTest {
    private val link = MutableStateFlow(ConnectionState.DISCONNECTED)
    private val descriptor = MutableStateFlow<DiscoveredBoard?>(null)
    private val brand = MutableStateFlow<BoardBrand?>(null)
    private var accepted: ActiveBoardSelection? = null
    private var releases = 0
    private val connection = mockk<BoardBleConnection> {
        every { connectionState } returns link
        every { connectedBoardDescriptor } returns descriptor
        every { connectedBoardBrand } returns brand
        every { sizeConfirmedOnBoard } returns null
        every { setupAcceptedForBoard } answers { accepted }
        every { disconnect() } answers {
            releases++
            drop()
        }
    }
    private val mirrorWall = DiscoveredBoard("Tension Board", "", 3, "AA:01", -50, BoardBrand.TENSION)
    private val sprayWall = mirrorWall.copy(address = "AA:02")
    private val mirror = BoardSetup(BoardBrand.TENSION, 10, 6)
    private val spray = BoardSetup(BoardBrand.TENSION, 11, 8)

    private fun drop() {
        link.value = ConnectionState.DISCONNECTED
        descriptor.value = null
        brand.value = null
        accepted = null
    }

    private fun TestScope.settle() {
        runCurrent()
        advanceTimeBy(BoardSetupRecorder.SETTLE_MS + 1)
        runCurrent()
    }

    /** As the connection sheet does it: the link comes up, then the board is remembered. */
    private suspend fun TestScope.connect(preferences: UserPreferences, board: DiscoveredBoard) {
        descriptor.value = board
        brand.value = board.boardBrand
        link.value = ConnectionState.CONNECTED
        preferences.setRememberedBoardController(board.toRemembered())
        settle()
    }

    private suspend fun TestScope.app(): UserPreferences {
        val preferences = createTestUserPreferences(backgroundScope)
        preferences.setOnboardingCompleted(true)
        return start(preferences)
    }

    private suspend fun TestScope.start(preferences: UserPreferences): UserPreferences {
        preferences.applyBoardSetup(mirror)
        BoardSetupRecorder(connection, preferences, backgroundScope).install()
        backgroundScope.launch { releaseLinkOnBoardSwitch(connection, preferences) }
        settle()
        return preferences
    }

    private suspend fun UserPreferences.setupOf(board: DiscoveredBoard) = rememberedBoards.first().recordOf(board)?.setup

    @Test
    fun `accepting the remembered layout keeps the board connected`() = runTest {
        val preferences = app()
        connect(preferences, mirrorWall)
        accepted = ActiveBoardSelection(BoardBrand.TENSION, 11, 8)
        // Layout and size change together; a half-changed state would release the link.
        preferences.applyBoardSetup(spray)
        settle()
        assertEquals(0, releases)
        assertEquals(ConnectionState.CONNECTED, link.value)
        assertEquals(spray, preferences.setupOf(mirrorWall))
    }

    @Test
    fun `a layout corrected in the settings releases the link and is stored at the next connect`() = runTest {
        val preferences = app()
        connect(preferences, mirrorWall)
        preferences.applyBoardSetup(spray)
        settle()
        assertEquals(1, releases)

        connect(preferences, mirrorWall)
        assertEquals(spray, preferences.setupOf(mirrorWall))
        assertEquals(false, preferences.rememberedBoards.first().recordOf(mirrorWall)?.setupChanged)
    }

    @Test
    fun `a layout changed to walk to the other board leaves the first one alone`() = runTest {
        val preferences = app()
        connect(preferences, mirrorWall)
        preferences.setRememberedBoardSetup(mirrorWall.toRemembered(), mirror)
        preferences.applyBoardSetup(spray)
        settle()
        assertEquals(1, releases)

        connect(preferences, sprayWall)
        assertNull(preferences.setupOf(sprayWall))
        assertEquals(mirror, preferences.setupOf(mirrorWall))
        drop()
        settle()
        connect(preferences, mirrorWall)
        assertEquals(mirror, preferences.setupOf(mirrorWall))
    }

    @Test
    fun `switching to another family says nothing about the board that was connected`() = runTest {
        val preferences = app()
        connect(preferences, mirrorWall)
        preferences.setRememberedBoardSetup(mirrorWall.toRemembered(), mirror)
        preferences.applyBoardSetup(BoardSetup(BoardBrand.KILTER, 1, 10))
        settle()
        assertEquals(1, releases)
        assertEquals(false, preferences.rememberedBoards.first().recordOf(mirrorWall)?.setupChanged)
        assertEquals(mirror, preferences.setupOf(mirrorWall))
    }

    @Test
    fun `the link is released also after the key was changed`() = runTest {
        val device = createTestDataStore(backgroundScope)
        UserPreferences(device, createTestDataStore(backgroundScope)).setOnboardingCompleted(true)
        // Connecting Amber or importing a key starts the app again with that key's own store.
        val preferences = start(UserPreferences(device, createTestDataStore(backgroundScope)))
        assertEquals(false, preferences.isOnboardingCompleted())
        assertEquals(true, preferences.isAppSetUp())

        connect(preferences, mirrorWall)
        preferences.applyBoardSetup(spray)
        settle()
        assertEquals(1, releases)
    }

    @Test
    fun `during set-up the link stays while the board is chosen`() = runTest {
        val preferences = start(createTestUserPreferences(backgroundScope))
        connect(preferences, mirrorWall)
        preferences.applyBoardSetup(spray)
        settle()
        assertEquals(0, releases)
    }
}
