package com.cruxcoach.android.ui.bodystat

import android.content.Context
import androidx.lifecycle.viewModelScope
import com.cruxcoach.android.data.BoardSyncManager
import com.cruxcoach.android.data.BoardSyncState
import com.cruxcoach.android.data.PendingImports
import com.cruxcoach.data.CruxCoachBackup
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import io.mockk.verify
import java.io.ByteArrayInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** A logbook read from a file takes what the file lacks from the catalogues, also when they were here first. */
@OptIn(ExperimentalCoroutinesApi::class)
class DataExchangeImportLinksTest {
    private val pending = mockk<PendingImports>(relaxed = true)
    private val sync = mockk<BoardSyncManager>(relaxed = true) {
        every { state } returns MutableStateFlow(BoardSyncState())
    }

    /** Hands out the picked file; its content is up to [CruxCoachBackup], which is replaced here. */
    private val context = mockk<Context>(relaxed = true) {
        every { contentResolver.openInputStream(any()) } answers { ByteArrayInputStream("""{"app":"CruxCoach"}""".toByteArray()) }
    }

    /** What the view model turned into a message for the user, so that a red run names it. */
    @Volatile private var failure: Throwable? = null

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        mockkObject(CruxCoachBackup)
        mockkStatic(::safeImportErrorReason)
        every { safeImportErrorReason(any(), any()) } answers { secondArg<Exception>().also { failure = it }.toString() }
        every { CruxCoachBackup.preview(any()) } returns CruxCoachBackup.ImportPreview(boardAscents = 3)
    }

    @After fun tearDown() {
        unmockkStatic(::safeImportErrorReason)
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
            mockk(relaxed = true), sync, pending, mockk(relaxed = true), context,
        )
        viewModel.loadImportPreview(mockk())
        await("the preview") { viewModel.state.value.importPreview != null || viewModel.state.value.error != null }
        failure?.let { throw AssertionError("The import failed", it) }
        viewModel.confirmImport()
        await("the import") { viewModel.state.value.message != null || viewModel.state.value.error != null }
        viewModel.viewModelScope.cancel()
        failure?.let { throw AssertionError("The import failed", it) }
    }

    private fun await(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (!condition()) {
            assertTrue("Timed out waiting for $what", System.nanoTime() < deadline)
            Thread.sleep(10)
        }
    }
}
