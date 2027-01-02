package com.cruxcoach.android.ui.spraywall

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import androidx.lifecycle.viewModelScope
import com.cruxcoach.android.spraywall.SprayWallFetcher
import com.cruxcoach.android.spraywall.SprayWallPhotoStore
import com.cruxcoach.android.spraywall.SprayWallRepository
import com.cruxcoach.db.secure.SecureDatabase
import com.cruxcoach.domain.spraywall.EditableHold
import com.cruxcoach.domain.spraywall.SprayWallVisibility
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The map keeps a place's list of walls while one of them is open: what happens to the wall there shows in the list. */
@OptIn(ExperimentalCoroutinesApi::class)
class SprayVenueWallsTest {
    private lateinit var driver: SqlDriver
    private lateinit var repository: SprayWallRepository
    private lateinit var viewModel: SprayVenueWallsViewModel
    private val fetcher = mockk<SprayWallFetcher>()
    private val other = SprayWallFetcher.Listing("b7".repeat(32), "other", "Gym wall", 45, "Gym", alreadyHere = false)

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        SecureDatabase.Schema.create(driver)
        repository = SprayWallRepository(SecureDatabase(driver), mockk(relaxed = true))
        viewModel = SprayVenueWallsViewModel(fetcher, mockk(relaxed = true), repository)
    }

    @AfterTest
    fun tearDown() {
        try {
            runBlocking { viewModel.viewModelScope.coroutineContext.job.cancelAndJoin() }
        } finally {
            Dispatchers.resetMain()
            driver.close()
        }
    }

    /** My public wall, listed at the place with [other]. */
    private suspend fun listed(): String {
        val id = repository.createWall(
            "Mine", 40, SprayWallVisibility.PUBLIC, null, SprayWallPhotoStore.StoredPhoto("0b1c2d3e-photo.jpg", 3000, 2000),
            listOf(EditableHold(-1, 0.5f, 0.5f, 0.02f)),
        )
        coEvery { fetcher.wallsAt("gym") } returns
            listOf(SprayWallFetcher.Listing("a1".repeat(32), id, "Mine", 40, "Gym", alreadyHere = true, mine = true), other)
        viewModel.select("gym")
        viewModel.load()
        viewModel.state.first { it.loaded }
        return id
    }

    @Test
    fun `a wall deleted while the list is open leaves it`() = runTest {
        val id = listed()
        repository.deleteWall(id)
        assertEquals(listOf(other), viewModel.state.first { it.walls.size == 1 }.walls)
    }

    @Test
    fun `a wall made private while the list is open leaves it`() = runTest {
        val id = listed()
        repository.updateWallDetails(id, "Mine", 40, SprayWallVisibility.PRIVATE, null)
        assertEquals(listOf(other), viewModel.state.first { it.walls.size == 1 }.walls)
    }
}
