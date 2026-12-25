package com.cruxcoach.android.community

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.cruxcoach.android.data.BoardSyncManager
import com.cruxcoach.android.data.BoardSyncState
import com.cruxcoach.android.ui.navigation.ClimbNavigationState
import com.cruxcoach.data.repository.BoardRepository
import com.cruxcoach.data.repository.LocalClimbDraft
import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.domain.community.ClimbEditorState
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Save as draft" while a catalogue loads, then Back: the draft has to be in the list once the loading is done. */
@OptIn(ExperimentalCoroutinesApi::class)
class EditorSavesTest {
    private val file = File.createTempFile("editor_saves_test_", ".preferences_pb").also { it.delete() }

    private val written = mutableListOf<Pair<LocalClimbDraft, Long>>()
    private val boards = mockk<BoardRepository> {
        every { getAllPlacements(any()) } returns emptyList()
        every { insertLocalDraft(any(), any(), any(), any(), any(), any()) } answers {
            written += firstArg<LocalClimbDraft>() to secondArg<Long>(); Unit
        }
    }
    private val sync = MutableStateFlow(BoardSyncState(isSyncing = true))
    private val publisher = mockk<CommunityClimbPublisher>()
    private val navigation = ClimbNavigationState()
    private var retries = 0

    private val climb = ClimbEditorState(
        selectedHolds = mapOf(1 to 12, 2 to 14), boardBrand = "tension", name = "Saved in time", angle = 40,
    )

    @After fun tearDown() { file.delete() }

    private fun TestScope.autosave() = EditorAutosave(PreferenceDataStoreFactory.create(scope = backgroundScope) { file })

    private fun TestScope.saves(autosave: EditorAutosave) = EditorSaves(
        repository = ClimbCreatorRepository(
            boardRepository = boards,
            publisher = publisher,
            nostrSigner = mockk { every { getPublicKeyHex() } returns "ab".repeat(32) },
            nostrProfileManager = mockk { every { getProfileFromCache(any()) } returns null },
            boardSyncManager = mockk<BoardSyncManager> { every { state } returns sync },
        ),
        autosave = autosave, navigation = navigation, scope = likeTheApps(), retryPublishing = { retries++ },
    )

    /** With a supervisor of its own, as in the app: backgroundScope itself reports a failed publish as a failed test. */
    private fun TestScope.likeTheApps() =
        CoroutineScope(backgroundScope.coroutineContext + SupervisorJob(backgroundScope.coroutineContext.job))

    @Test fun `a draft saved during a catalogue load is written after the editor closed`() = runTest {
        val autosave = autosave()
        autosave.save(SLOT, climb)
        val saves = saves(autosave)

        val editor = launch { saves.saveDraft(climb, LAYOUT, null, SLOT) }
        testScheduler.runCurrent()
        editor.cancel()
        testScheduler.runCurrent()
        assertTrue("waits for the catalogue", written.isEmpty())
        assertNotNull("a killed app still has the climb", autosave.load(SLOT))

        sync.value = BoardSyncState(isSyncing = false)
        testScheduler.runCurrent()

        assertEquals(listOf("Saved in time" to LAYOUT), written.map { it.first.name to it.second })
        assertNull("the draft is saved, nothing to recover", autosave.load(SLOT))
        assertTrue("the browser reads its list again", navigation.creatorDataChanged)
    }

    @Test fun `a climb emptied right before the editor closed is gone from the autosave`() = runTest {
        val autosave = autosave()
        autosave.save(SLOT, climb)
        saves(autosave).autosaveOnClose(ClimbEditorState(angle = 40), SLOT)
        testScheduler.runCurrent()
        assertNull(autosave.load(SLOT))
    }

    @Test fun `an editor opened again meanwhile goes on with the same draft`() = runTest {
        val saves = saves(autosave())
        val editor = launch { saves.saveDraft(climb, LAYOUT, null, SLOT) }
        testScheduler.runCurrent()
        editor.cancel()

        val uuid = saves.uuidOfWaiting(climb.copy(activeBrush = null), SLOT)
        assertNotNull(uuid)
        assertNull("another climb", saves.uuidOfWaiting(climb.copy(name = "Other"), SLOT))
        launch { saves.saveDraft(climb.copy(description = "better"), LAYOUT, uuid, SLOT) }
        testScheduler.runCurrent()
        sync.value = BoardSyncState(isSyncing = false)
        testScheduler.runCurrent()

        assertEquals("one climb, the later text last", listOf("", "better"), written.map { it.first.description })
        assertEquals(1, written.map { it.first.uuid }.distinct().size)
        assertNull(saves.uuidOfWaiting(climb, SLOT))
    }

    @Test fun `a publish goes on after the editor closed and is retried when no relay took it`() = runTest {
        coEvery {
            publisher.publish(any(), any(), any(), any(), any(), any(), any(), any())
        } throws IllegalStateException("no relay")
        val saves = saves(autosave())

        val editor = launch { runCatching { saves.publish(climb, LAYOUT, SIZE, "12x12", null, null, SLOT) } }
        testScheduler.runCurrent()
        editor.cancel()
        sync.value = BoardSyncState(isSyncing = false)
        testScheduler.runCurrent()

        assertEquals(1, written.size)
        assertEquals(1, retries)
    }

    /** The active board can change while the write waits; nothing here reads it. */
    @Test fun `a publish goes out for the board the editor opened on`() = runTest {
        coEvery {
            publisher.publish(any(), any(), any(), any(), any(), any(), any(), any())
        } returns CommunityClimbPublisher.Result(nostrEventId = "event", nudgeToConnectKilter = false)

        val editor = launch { saves(autosave()).publish(climb, LAYOUT, SIZE, "12x12", null, null, SLOT) }
        testScheduler.runCurrent()
        sync.value = BoardSyncState(isSyncing = false)
        testScheduler.runCurrent()
        editor.join()

        assertEquals(listOf(LAYOUT), written.map { it.second })
        coVerify(exactly = 1) {
            publisher.publish(any(), LAYOUT, BoardBrand.TENSION, climb, any(), any(), any(), productSizeId = SIZE)
        }
    }

    @Test fun `a publish says when the climb could not even be stored`() = runTest {
        sync.value = BoardSyncState(isSyncing = false)
        every { boards.insertLocalDraft(any(), any(), any(), any(), any(), any()) } throws IllegalStateException("disk full")
        val failure = runCatching { saves(autosave()).publish(climb, LAYOUT, SIZE, "12x12", null, null, SLOT) }.exceptionOrNull()
        assertTrue("$failure", failure is ClimbCreatorRepository.NotStoredException)
    }

    @Test fun `edits newer than the saved climb stay in the autosave`() = runTest {
        sync.value = BoardSyncState(isSyncing = false)
        val autosave = autosave()
        val newer = climb.copy(name = "Newer")
        autosave.save(SLOT, newer)

        saves(autosave).saveDraft(climb, LAYOUT, null, SLOT)

        assertEquals("Newer", autosave.load(SLOT)?.state?.name)
    }

    @Test fun `the last edits before closing are kept, a climb already saved is not brought back`() = runTest {
        sync.value = BoardSyncState(isSyncing = false)
        val autosave = autosave()
        val saves = saves(autosave)

        saves.autosaveOnClose(climb, SLOT)
        testScheduler.runCurrent()
        assertEquals("Saved in time", autosave.load(SLOT)?.state?.name)

        saves.saveDraft(climb, LAYOUT, null, SLOT)
        saves.autosaveOnClose(climb, SLOT)
        testScheduler.runCurrent()
        assertNull(autosave.load(SLOT))
    }

    private companion object {
        const val SLOT = "tension_10_6"
        const val LAYOUT = 10L
        const val SIZE = 6
    }
}
