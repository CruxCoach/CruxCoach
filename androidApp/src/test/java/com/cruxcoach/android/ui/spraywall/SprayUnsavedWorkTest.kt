package com.cruxcoach.android.ui.spraywall

import android.annotation.SuppressLint
import android.app.Application
import android.os.Bundle
import android.os.Parcel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.cruxcoach.android.data.GradeScale
import com.cruxcoach.android.data.UserPreferences
import com.cruxcoach.android.spraywall.HoldModelStore
import com.cruxcoach.android.spraywall.SprayWallPhotoStore
import com.cruxcoach.android.spraywall.SprayWallPublisher
import com.cruxcoach.android.spraywall.SprayWallRepository
import com.cruxcoach.android.ui.board.endViewModels
import com.cruxcoach.db.secure.SecureDatabase
import com.cruxcoach.domain.spraywall.EditableHold
import com.cruxcoach.domain.spraywall.HoldOutline
import com.cruxcoach.domain.spraywall.SprayGym
import com.cruxcoach.domain.spraywall.SprayHoldEditorState
import com.cruxcoach.domain.spraywall.SprayHoldRole
import com.cruxcoach.domain.spraywall.SprayWallVisibility
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What was marked or set on a spray wall and not saved yet is still there when Android ended the app in the background. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SprayUnsavedWorkTest {
    /** Robolectric loads the SQLite driver a second time, and the first connection does not find that one by itself. */
    private val driver = Class.forName("org.sqlite.JDBC").let { JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY) }
    private lateinit var repository: SprayWallRepository
    private val photo = SprayWallPhotoStore.StoredPhoto("0b1c2d3e-photo.jpg", 3000, 2000)
    private val photos = mockk<SprayWallPhotoStore>(relaxed = true) { coEvery { load(any(), any()) } returns null }
    private val preferences = mockk<UserPreferences>(relaxed = true) { every { gradeScale } returns flowOf(GradeScale.FRENCH) }
    private val publisher = mockk<SprayWallPublisher>(relaxed = true) { every { withdrawing } returns MutableStateFlow(emptyMap()) }
    private val models = mockk<HoldModelStore>(relaxed = true) {
        every { state } returns MutableStateFlow(HoldModelStore.State.Missing)
        every { isReady() } returns false
    }
    private val viewModels = mutableListOf<ViewModel>()

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        SecureDatabase.Schema.create(driver)
        repository = SprayWallRepository(SecureDatabase(driver), mockk(relaxed = true))
    }

    @After fun tearDown() {
        endViewModels(viewModels)
        Dispatchers.resetMain()
        driver.close()
    }

    private fun SavedStateHandle.afterTheAppEnded(): SavedStateHandle {
        endViewModels(viewModels)
        return kept()
    }

    /** What Android keeps of a screen, by the way it takes to another process. */
    @SuppressLint("RestrictedApi")
    private fun SavedStateHandle.kept(): SavedStateHandle {
        val parcel = Parcel.obtain()
        parcel.writeBundle(savedStateProvider().saveState())
        parcel.setDataPosition(0)
        val bundle: Bundle = parcel.readBundle(SprayUnsavedWorkTest::class.java.classLoader)!!
        parcel.recycle()
        return SavedStateHandle.createHandle(bundle, null)
    }

    private fun <T> Flow<T>.await(condition: (T) -> Boolean): T = runBlocking { withTimeout(15_000) { first(condition) } }

    private fun wall(holds: Int = 3): String = runBlocking {
        repository.createWall(
            "Wall", 40, SprayWallVisibility.PRIVATE, null, photo,
            List(holds) { EditableHold(-1L - it, 0.1f + it * 0.2f, 0.5f, 0.02f, SHAPE) },
        )
    }

    private fun holds(handle: SavedStateHandle) = SprayHoldEditorViewModel(handle, repository, photos, models)
        .also { viewModels += it; it.state.await { s -> !s.loading } }

    private fun climb(handle: SavedStateHandle) = SprayClimbEditorViewModel(handle, repository, photos, preferences, publisher)
        .also { viewModels += it; it.state.await { s -> !s.loading } }

    private fun details(handle: SavedStateHandle) = SprayWallDetailsViewModel(handle, repository, publisher, mockk(relaxed = true))
        .also { viewModels += it; it.state.await { s -> !s.loading } }

    @Test fun `holds marked and not saved come back`() {
        val id = wall()
        val handle = SavedStateHandle(mapOf(SprayWallRoutes.ARG_WALL to id))
        val before = holds(handle)
        assertFalse(before.state.value.dirty)
        assertNull("nothing changed, nothing to keep", handle.kept().unsaved())
        before.setAddMode(true)
        before.onTap(0.9f, 0.9f, null)
        val marked = before.state.value.editor.holds

        val again = handle.afterTheAppEnded()
        val vm = holds(again)
        assertEquals("shapes too", marked, vm.state.value.editor.holds)
        assertTrue("still asks before leaving", vm.state.value.dirty)
        vm.setAddMode(true)
        vm.onTap(0.9f, 0.1f, null)
        assertEquals("every hold its own id", 5, vm.state.value.editor.holds.map { it.id }.toSet().size)
        vm.save()
        vm.state.await { !it.saving }
        assertEquals(5, vm.state.value.saved.size)
        assertNull("saved, nothing left to keep", again.kept().unsaved())
    }

    @Test fun `old marks never replace holds saved since`() {
        val id = wall()
        val handle = SavedStateHandle(mapOf(SprayWallRoutes.ARG_WALL to id))
        val before = holds(handle)
        before.onTap(0.1f, 0.5f, before.state.value.editor.holds.first().id)
        before.deleteSelected()
        assertEquals(2, before.state.value.editor.holds.size)

        val again = handle.afterTheAppEnded()
        runBlocking { repository.saveHolds(id, before.state.value.saved + EditableHold(-1, 0.8f, 0.8f, 0.02f)) }
        val vm = holds(again)
        assertEquals(4, vm.state.value.editor.holds.size)
        assertFalse(vm.state.value.dirty)
    }

    @Test fun `a full wall stays small enough to keep`() {
        val largest = List(HoldOutline.STORED_POINTS * 2) { (it % 62 - 31) / 31f }
        val holds = List(SprayHoldEditorState.MAX_HOLDS) { EditableHold(-1L - it, 0.5f, 0.5f, 0.02f, largest) }
        val bytes = EditedHolds.encode(holds)
        assertTrue("${bytes.size} bytes", bytes.size < 200_000)
        assertEquals(holds, EditedHolds.decode(bytes))
    }

    @Test fun `a new climb and an edited one come back`() {
        val id = wall()
        val handle = SavedStateHandle(mapOf(SprayWallRoutes.ARG_WALL to id))
        val new = climb(handle)
        new.onTap(1)
        new.setName("Line")
        new.setDescription("Left side")
        new.setGraded(false)
        val back = climb(handle.afterTheAppEnded())
        assertEquals(new.state.value.copy(photo = null), back.state.value.copy(photo = null))
        assertTrue(back.state.value.dirty)

        val uuid = runBlocking {
            repository.saveClimb(null, id, "Old", "", 20, mapOf(1L to SprayHoldRole.START, 2L to SprayHoldRole.FINISH))
        }
        val edit = SavedStateHandle(mapOf(SprayWallRoutes.ARG_WALL to id, SprayWallRoutes.ARG_CLIMB to uuid))
        climb(edit).setName("New")
        val edited = climb(edit.afterTheAppEnded())
        assertEquals("New", edited.state.value.name)
        assertEquals("Old", edited.state.value.original?.name)
        assertTrue(edited.state.value.dirty)
    }

    @Test fun `an old edit never replaces a climb saved since`() {
        val id = wall()
        val holds = mapOf(1L to SprayHoldRole.START, 2L to SprayHoldRole.FINISH)
        val uuid = runBlocking { repository.saveClimb(null, id, "Old", "", 20, holds) }
        val handle = SavedStateHandle(mapOf(SprayWallRoutes.ARG_WALL to id, SprayWallRoutes.ARG_CLIMB to uuid))
        climb(handle).setName("Mine")
        val again = handle.afterTheAppEnded()
        runBlocking { repository.saveClimb(uuid, id, "Newer", "", 20, holds) }
        val vm = climb(again)
        assertEquals("Newer", vm.state.value.name)
        assertFalse(vm.state.value.dirty)
    }

    @Test fun `name, angle and gym of a wall come back, who sees it does not`() {
        val id = wall()
        val handle = SavedStateHandle(mapOf(SprayWallRoutes.ARG_WALL to id))
        val before = details(handle)
        assertNotNull(before.state.value.stored)
        before.setName("Garage")
        before.setAngle(30)
        before.pickGym(SprayGym("osm:1", "Gym"))
        val vm = details(handle.afterTheAppEnded())
        assertEquals("Garage", vm.state.value.name)
        assertEquals(30, vm.state.value.angle)
        assertEquals(SprayGym("osm:1", "Gym"), vm.state.value.gym)
        assertEquals(SprayWallVisibility.PRIVATE, vm.state.value.visibility)
        assertTrue(vm.state.value.dirty)
    }

    private companion object {
        /** A ring as it is stored: steps of 1/31 radius. */
        val SHAPE = listOf(31, 0, 0, 31, -31, 0, 0, -31).map { it / 31f }
    }
}
