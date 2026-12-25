package com.cruxcoach.android.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.cruxcoach.domain.board.BoardBrand
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest

class UserPreferencesRememberedBoardsTest {
    private fun store(scope: CoroutineScope): DataStore<Preferences> {
        val file = File.createTempFile("remembered_boards_", ".preferences_pb").apply { delete(); deleteOnExit() }
        return PreferenceDataStoreFactory.create(scope = scope) { file }
    }

    /** The keys as 0.2.5 wrote them, spelled out: renaming one in code must fail here. */
    private suspend fun DataStore<Preferences>.writeAs025(brand: String, name: String, address: String, serial: String, multi: Boolean?) {
        edit {
            it[stringPreferencesKey("last_used_board_address_$brand")] = address
            it[stringPreferencesKey("last_used_board_display_name_$brand")] = name
            it[stringPreferencesKey("last_used_board_serial_$brand")] = serial
            it[intPreferencesKey("last_used_board_api_level_$brand")] = 3
            if (multi != null) it[booleanPreferencesKey("last_used_board_multi_client_$brand")] = multi
        }
    }

    private fun board(address: String, brand: BoardBrand = BoardBrand.TENSION, name: String = "Tension Board") =
        RememberedBoardController(name, "", 3, address, brand)

    @Test
    fun `boards remembered by 0_2_5 are taken over and stay after the first change`() = runTest {
        val store = store(backgroundScope)
        store.writeAs025("tension", "Tension Board", "AA:01", "77", multi = true)
        store.writeAs025("kilter", "Kilter Board", "KK:01", "12", multi = null)
        val preferences = UserPreferences(store, store(backgroundScope))

        val taken = preferences.rememberedBoardControllers.first()
        assertEquals(setOf(BoardBrand.TENSION, BoardBrand.KILTER), taken.keys)
        assertEquals("77", taken.getValue(BoardBrand.TENSION).serial)
        assertEquals(true, taken.getValue(BoardBrand.TENSION).advertisesWhileConnected)
        assertNull(taken.getValue(BoardBrand.TENSION).customName)

        preferences.renameRememberedBoard(taken.getValue(BoardBrand.TENSION), "Mirror")
        val after = preferences.rememberedBoardControllers.first()
        assertEquals("Mirror", after.getValue(BoardBrand.TENSION).customName)
        assertEquals("Kilter Board", after.getValue(BoardBrand.KILTER).displayName)
        assertEquals(mapOf(BoardBrand.TENSION to "AA:01", BoardBrand.KILTER to "KK:01"), preferences.lastUsedBoardAddresses.first())
    }

    @Test
    fun `a forgotten board does not come back from the old keys`() = runTest {
        val store = store(backgroundScope)
        store.writeAs025("tension", "Tension Board", "AA:01", "77", multi = null)
        val preferences = UserPreferences(store, store(backgroundScope))
        preferences.forgetRememberedBoard(preferences.rememberedBoards.first().single())

        assertTrue(preferences.rememberedBoards.first().isEmpty())
        assertTrue(preferences.lastUsedBoardAddresses.first().isEmpty())
        assertTrue(store.data.first().asMap().keys.none { it.name.startsWith("last_used_board") })
    }

    @Test
    fun `the name survives a new instance on the same file and the next connect`() = runTest {
        val store = store(backgroundScope)
        UserPreferences(store, store(backgroundScope)).apply {
            setRememberedBoardController(board("AA:01"))
            renameRememberedBoard(board("AA:01"), "Mirror")
        }
        val restarted = UserPreferences(store, store(backgroundScope))
        restarted.setRememberedBoardController(board("AA:02"))
        restarted.setRememberedBoardController(board("AA:01"))
        assertEquals(listOf("Mirror", null), restarted.rememberedBoards.first().map { it.customName })
    }

    @Test
    fun `a new board gets the active layout, a known one keeps its own`() = runTest {
        val preferences = UserPreferences(store(backgroundScope), store(backgroundScope))
        // Nobody chose a board yet: the default is not a choice for this wall.
        preferences.setRememberedBoardController(board("KK:01", BoardBrand.KILTER, "Kilter Board"))
        assertNull(preferences.rememberedBoards.first().single().setup)

        preferences.setBoardSelection("tension", 10, 6)
        preferences.setRememberedBoardController(board("AA:01"))
        preferences.setBoardSelection("tension", 11, 7)
        preferences.setRememberedBoardController(board("AA:02"))
        preferences.setRememberedBoardController(board("AA:01"))
        val byAddress = preferences.rememberedBoards.first().associateBy { it.address }
        assertEquals(BoardSetup(BoardBrand.TENSION, 10, 6), byAddress.getValue("AA:01").setup)
        assertEquals(BoardSetup(BoardBrand.TENSION, 11, 7), byAddress.getValue("AA:02").setup)
    }

    @Test
    fun `applying a remembered layout sets the board like the picker does`() = runTest {
        val preferences = UserPreferences(store(backgroundScope), store(backgroundScope))
        preferences.setBoardSelection("tension", 10, 6)
        preferences.applyBoardSetup(BoardSetup(BoardBrand.TENSION, 11, 8))
        assertEquals(BoardSetup(BoardBrand.TENSION, 11, 8), preferences.activeBoardSetup.first())

        preferences.applyBoardSetup(BoardSetup(BoardBrand.MOONBOARD, 5, null))
        assertEquals("moonboard", preferences.boardBrand.first())
        assertEquals(BoardSetup(BoardBrand.MOONBOARD, 5, null), preferences.activeBoardSetup.first())
    }

    @Test
    fun `deleting personal data forgets only the chosen families`() = runTest {
        val preferences = UserPreferences(store(backgroundScope), store(backgroundScope))
        preferences.setRememberedBoardController(board("AA:01"))
        preferences.setRememberedBoardController(board("KK:01", BoardBrand.KILTER, "Kilter Board"))
        preferences.forgetRememberedBoards(setOf(BoardBrand.TENSION))
        assertEquals(listOf("KK:01"), preferences.rememberedBoards.first().map { it.address })
    }
}
