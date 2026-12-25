package com.cruxcoach.android.ui.bodystat

import android.app.Application
import android.net.Uri
import androidx.lifecycle.viewModelScope
import com.cruxcoach.android.data.BoardSyncManager
import com.cruxcoach.android.data.BoardSyncState
import com.cruxcoach.android.data.PendingImports
import com.cruxcoach.data.CruxCoachBackup
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A logbook read from a file takes what the file lacks from the catalogues, also when they were here first. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class DataExchangeImportLinksTest {
    @get:Rule val folder = TemporaryFolder()

    private val pending = mockk<PendingImports>(relaxed = true)
    private val sync = mockk<BoardSyncManager>(relaxed = true) {
        every { state } returns MutableStateFlow(BoardSyncState())
    }

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        mockkObject(CruxCoachBackup)
        every { CruxCoachBackup.preview(any()) } returns CruxCoachBackup.ImportPreview(boardAscents = 3)
    }

    @After fun tearDown() {
        unmockkObject(CruxCoachBackup)
        Dispatchers.resetMain()
    }

    @Test fun `new logs of a file are filled from the catalogues`() {
        importing(CruxCoachBackup.ImportResult(boardAscents = 3))
        verify(exactly = 1) { pending.linkImportedLogs() }
    }

    @Test fun `a file without new logs asks for nothing`() {
        importing(CruxCoachBackup.ImportResult(skippedDuplicates = 3))
        verify(exactly = 0) { pending.linkImportedLogs() }
    }

    private fun importing(result: CruxCoachBackup.ImportResult) {
        every {
            CruxCoachBackup.import(
                jsonString = any(), selectedCategories = any(), userRepository = any(), bodyStatRepository = any(),
                workoutRepository = any(), climbRepository = any(), planRepository = any(), personalBoardRepo = any(),
                boardRepository = any(), transactionRunner = any(), expectedNostrPubkey = any(),
                adoptLocalDraftsForPubkey = any(), restoreOwnClimbsNow = any(), athleteRestore = any(),
                athleteLegacyBodyStats = any(), runningSession = any(),
            )
        } returns result
        val viewModel = DataExchangeViewModel(
            mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
            mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
            mockk(relaxed = true), sync, pending, mockk(relaxed = true), RuntimeEnvironment.getApplication(),
        )
        val file = folder.newFile("backup.json").apply { writeText("""{"app":"CruxCoach"}""") }
        viewModel.loadImportPreview(Uri.fromFile(file))
        await("the preview") { viewModel.state.value.importPreview != null || viewModel.state.value.error != null }
        assertNull(viewModel.state.value.error)
        viewModel.confirmImport()
        await("the import") { viewModel.state.value.message != null || viewModel.state.value.error != null }
        viewModel.viewModelScope.cancel()
        assertNull(viewModel.state.value.error)
    }

    private fun await(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (!condition()) {
            assertTrue("Timed out waiting for $what", System.nanoTime() < deadline)
            Thread.sleep(10)
        }
    }
}
