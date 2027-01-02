package com.cruxcoach.android.ui.board.creator

import android.annotation.SuppressLint
import android.app.Application
import android.os.Bundle
import android.os.Parcel
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.cruxcoach.android.community.ClimbCreatorRepository
import com.cruxcoach.android.community.EditorAutosave
import com.cruxcoach.android.community.EditorSaves
import com.cruxcoach.android.community.sameClimbAs
import com.cruxcoach.android.data.BoardSyncManager
import com.cruxcoach.android.data.BoardSyncState
import com.cruxcoach.android.data.LedHoldColors
import com.cruxcoach.android.data.UserPreferences
import com.cruxcoach.android.nostr.NostrIdentity
import com.cruxcoach.android.ui.board.endScope
import com.cruxcoach.android.ui.board.endViewModels
import com.cruxcoach.android.ui.navigation.ClimbNavigationState
import com.cruxcoach.data.repository.BoardRepository
import com.cruxcoach.data.repository.ClimbWithStats
import com.cruxcoach.data.repository.CommunityClimbRow
import com.cruxcoach.data.repository.KilterPublishState
import com.cruxcoach.data.repository.LocalClimbDraft
import com.cruxcoach.domain.community.ClimbEditorState
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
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
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** No work in the climb editor goes away without a question, and a question only where something would. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ClimbEditorUnsavedTest {
    private val main = UnconfinedTestDispatcher()
    private val file = File.createTempFile("editor_unsaved_test_", ".preferences_pb").also { it.delete() }
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val autosave = EditorAutosave(PreferenceDataStoreFactory.create(scope = io) { file })
    private val sync = MutableStateFlow(BoardSyncState(isSyncing = false))
    private val built = mutableListOf<ViewModel>()
    /** Per editor what Android keeps for it, and the app's scope in which its saves run. */
    private val opened = mutableMapOf<ViewModel, Pair<SavedStateHandle, CoroutineScope>>()
    private val kilterStatus = ConcurrentHashMap<String, String>()

    /** The board database: climbs by uuid. */
    private val rows = ConcurrentHashMap<String, CommunityClimbRow>()
    /** Brand and layout of every write. */
    private val writtenTo = CopyOnWriteArrayList<Pair<String?, Long>>()
    /** The active board, which the user can change while an editor is open. */
    private val activeBrand = MutableStateFlow("moonboard")
    private val activeLayout = MutableStateFlow(2)
    private val boards = mockk<BoardRepository> {
        every { getMyClimbs(OWN) } answers { rows.values.toList() }
        every { getCommunityClimbs() } returns emptyList()
        every { getDraftClimbs(any(), any()) } answers { rows.values.filter { it.syncStatus == "draft" } }
        every { getClimbStatsForUuid(any()) } returns (40 to 18)
        every { getKilterPublishState(any()) } answers { kilterStatus[firstArg<String>()]?.let { KilterPublishState(it, null) } }
        every { getClimbByUuid(any(), any()) } answers {
            rows[firstArg<String>()]?.let {
                ClimbWithStats(
                    uuid = it.uuid, layoutId = it.layoutId, setterUsername = null, name = it.name, frames = it.framesText,
                    framesCount = 1, difficultyAverage = null, qualityAverage = null, ascensionistCount = null,
                    description = it.description, syncStatus = it.syncStatus, nostrEventId = it.nostrEventId,
                )
            }
        }
        every { insertLocalDraft(any(), any(), any(), any(), any(), any()) } answers {
            val draft = firstArg<LocalClimbDraft>()
            writtenTo += arg<String?>(5) to secondArg<Long>()
            rows[draft.uuid] = row(draft.uuid, draft.name, frames = draft.framesText)
        }
    }
    private val preferences = mockk<UserPreferences> {
        every { boardProductSizeId } returns flowOf(1)
        every { boardLayoutId } returns activeLayout
        every { boardAngle } returns flowOf(40)
        every { boardBrand } returns activeBrand
        every { ledHoldColors } returns flowOf(LedHoldColors())
        every { autoNoteEnabled } returns flowOf(false)
    }
    private val identity = mockk<NostrIdentity> { every { getPublicKeyHex() } returns OWN }
    private val syncManager = mockk<BoardSyncManager> { every { state } returns sync }
    private val navigation = ClimbNavigationState()
    private val repository = ClimbCreatorRepository(
        boardRepository = boards, publisher = mockk(), nostrSigner = identity,
        nostrProfileManager = mockk { every { getProfileFromCache(any()) } returns null }, boardSyncManager = syncManager,
    )

    /** A climb started in the "new climb" editor and never saved. */
    private val unfinished = ClimbEditorState(selectedHolds = mapOf(7 to 42), name = "Unfinished", angle = 40)

    @Before fun setUp() = Dispatchers.setMain(main)

    @After fun tearDown() {
        endViewModels(built)
        endScope(io)
        Dispatchers.resetMain()
        file.delete()
    }

    private fun row(uuid: String, name: String, status: String = "draft", frames: String = "p1r42p2r43p3r44") = CommunityClimbRow(
        uuid = uuid, name = name, setterUsername = null, description = "", framesText = frames, source = "local",
        syncStatus = status, createdByPubkey = OWN, nostrEventId = if (status == "draft") null else "event", nostrDTag = null,
        framesHash = null, createdAt = null, moveCount = 1, kilterSyncedAt = null, layoutId = 2, boardBrand = "moonboard",
    )

    private fun editor(vararg arguments: Pair<String, String>) = open(SavedStateHandle(mapOf(*arguments)))

    private fun open(handle: SavedStateHandle): ClimbEditorViewModel {
        val app = CoroutineScope(io.coroutineContext + SupervisorJob(io.coroutineContext.job))
        val viewModel = ClimbEditorViewModel(
            appContext = RuntimeEnvironment.getApplication(), repository = repository, boardRepository = boards,
            userPreferences = preferences, bleConnection = mockk(relaxed = true), autosave = autosave,
            saves = EditorSaves(repository, autosave, navigation, app) {}, savedStateHandle = handle,
            nostrSigner = identity, nostrProfileManager = mockk(relaxed = true), climbNavState = navigation, boardSyncManager = syncManager,
        ).also { built += it; opened[it] = handle to app }
        return viewModel.settled()
    }

    /** What Android keeps of the screen, by the way it takes to another process. */
    @SuppressLint("RestrictedApi")
    private fun ClimbEditorViewModel.kept(): Bundle {
        val parcel = Parcel.obtain()
        parcel.writeBundle(opened.getValue(this).first.savedStateProvider().saveState())
        parcel.setDataPosition(0)
        return parcel.readBundle(javaClass.classLoader)!!.also { parcel.recycle() }
    }

    /** Android ends the app in the background, a save under way included, and the user comes back to the screen. */
    @SuppressLint("RestrictedApi")
    private fun ClimbEditorViewModel.endedAndBack(meanwhile: () -> Unit = {}): ClimbEditorViewModel {
        val kept = kept()
        endScope(opened.getValue(this).second)
        endViewModels(listOf(this))
        meanwhile()
        return open(SavedStateHandle.createHandle(kept, null))
    }

    @SuppressLint("RestrictedApi")
    private fun ClimbEditorViewModel.unsavedWork(): SavedEditor? =
        SavedEditor.from(SavedStateHandle.createHandle(kept(), null)["unsaved_editor"])

    /** Once nothing is under way any more, the delayed autosave included. */
    private fun ClimbEditorViewModel.settled() = apply {
        await("the editor") {
            main.scheduler.advanceTimeBy(1_000)
            viewModelScope.coroutineContext.job.children.none()
        }
    }

    private fun startedEditor() = editor().apply {
        toggleHold(7)
        setName("Started")
        toggleBrush(43); toggleHold(8)
        toggleBrush(44); toggleHold(9)
        assertTrue(state.value.validationIssues.isEmpty())
    }

    private fun slot(): ClimbEditorState? = runBlocking { autosave.load(SLOT) }?.state

    private fun keepUnfinished() = runBlocking { autosave.save(SLOT, unfinished) }

    @Test fun `an own draft is saved into the same draft and another unfinished climb stays`() {
        rows["d1"] = row("d1", "Draft")
        keepUnfinished()
        val vm = editor("editUuid" to "d1")
        assertEquals("d1", vm.state.value.loadedDraftUuid)
        assertFalse("has \"Save as draft\"", vm.state.value.isEditingExisting)
        assertFalse("nothing changed, nothing to ask", vm.state.value.asksBeforeLeaving)

        vm.clearEditor()
        vm.undo()
        vm.setName("Better")
        assertTrue(vm.state.value.asksBeforeLeaving)
        assertTrue(vm.saveAsDraft {})
        vm.settled()

        assertFalse(vm.state.value.asksBeforeLeaving)
        assertEquals(listOf("d1" to "Better"), rows.values.map { it.uuid to it.name })
        assertTrue("the unfinished climb is still there", slot()!!.sameClimbAs(unfinished))
    }

    @Test fun `leaving a changed published climb asks and has no draft to offer`() {
        rows["p1"] = row("p1", "Published", status = "published_nostr")
        val vm = editor("editUuid" to "p1")
        assertTrue(vm.state.value.isEditingExisting)
        assertFalse(vm.state.value.asksBeforeLeaving)

        vm.setName("Other")
        assertTrue(vm.state.value.asksBeforeLeaving)
        vm.askToLeave()
        vm.cancelQuestion()
        assertFalse(vm.state.value.leave)
        assertEquals("Other", vm.state.value.editor.name)

        vm.askToLeave()
        vm.discardAndGoOn()
        assertTrue(vm.state.value.leave)
        assertEquals("Published", rows.getValue("p1").name)
    }

    @Test fun `a changed draft can be saved while leaving, but not while something is missing`() {
        rows["d1"] = row("d1", "Draft")
        val vm = editor("editUuid" to "d1")

        vm.setName("")
        vm.askToLeave()
        vm.saveAndGoOn()
        assertEquals("still asked", EditorQuestion.Leave, vm.state.value.question)
        assertFalse(vm.state.value.leave)
        assertEquals("Draft", rows.getValue("d1").name)

        vm.setName("Better")
        vm.saveAndGoOn()
        vm.settled()
        assertTrue(vm.state.value.leave)
        assertNull(vm.state.value.question)
        assertEquals("Better", rows.getValue("d1").name)
    }

    @Test fun `a new climb is autosaved and leaves without a question`() {
        val vm = startedEditor()
        assertTrue(vm.state.value.unsaved)
        assertFalse(vm.state.value.asksBeforeLeaving)
    }

    @Test fun `a new climb emptied hold by hold does not come back`() {
        val first = editor()
        first.toggleHold(7)
        first.settled()
        assertEquals(setOf(7), slot()?.selectedHolds?.keys)

        first.toggleHold(7)
        // Still the emptied climb: another angle right after it must not call the clearing off.
        first.setAngle(25)
        first.settled()
        assertNull("nothing set, nothing to bring back", slot())
        assertTrue(editor().state.value.editor.selectedHolds.isEmpty())

        first.undo(); first.undo()
        first.settled()
        assertEquals("undone, it is kept again", setOf(7), slot()?.selectedHolds?.keys)
    }

    @Test fun `a new climb without holds keeps its name`() {
        val first = editor()
        first.toggleHold(7)
        first.setName("Named")
        first.toggleHold(7)
        first.settled()
        assertEquals("Named", editor().state.value.editor.name)
    }

    @Test fun `an editor that never held a climb leaves the stored one alone`() {
        val vm = editor()
        // As if the slot could not be read, or not yet.
        keepUnfinished()
        vm.setAngle(25)
        vm.settled()
        assertTrue(slot()!!.sameClimbAs(unfinished))
    }

    @Test fun `a draft from the list does not replace a started climb unasked`() {
        val draft = row("d1", "Draft").also { rows["d1"] = it }
        val vm = startedEditor()

        vm.loadDraft(draft)
        assertEquals(EditorQuestion.Open(draft, remix = false), vm.state.value.question)
        vm.cancelQuestion()
        assertEquals("Started", vm.state.value.editor.name)

        vm.loadDraft(draft)
        vm.saveAndGoOn()
        vm.settled()
        assertEquals("d1", vm.state.value.loadedDraftUuid)
        assertEquals("Draft", vm.state.value.editor.name)
        assertEquals(setOf("Draft", "Started"), rows.values.map { it.name }.toSet())
        assertNull("saved, nothing to bring back", slot())
    }

    @Test fun `a started climb given up is gone, also from the autosave`() {
        val draft = row("d1", "Draft").also { rows["d1"] = it }
        keepUnfinished()
        val vm = editor()
        assertEquals("Unfinished", vm.state.value.editor.name)

        vm.loadDraft(draft)
        assertNotNull(vm.state.value.question)
        vm.discardAndGoOn()
        vm.settled()
        assertEquals("d1", vm.state.value.loadedDraftUuid)
        assertEquals(1, rows.size)
        assertNull(slot())
    }

    @Test fun `without anything started or changed a draft opens at once`() {
        val first = row("d1", "First").also { rows["d1"] = it }
        val second = row("d2", "Second").also { rows["d2"] = it }
        val vm = editor()
        vm.loadDraft(first)
        assertEquals("First", vm.settled().state.value.editor.name)
        vm.loadDraft(second)
        assertEquals("Second", vm.settled().state.value.editor.name)
        assertNull(vm.state.value.question)
    }

    @Test fun `picking the open draft again after saving it shows what was saved`() {
        val old = row("d1", "Old").also { rows["d1"] = it }
        val vm = editor()
        vm.loadDraft(old)
        vm.settled().setName("New")

        vm.loadDraft(old)
        vm.saveAndGoOn()
        vm.settled()
        assertEquals("New", vm.state.value.editor.name)
        assertEquals("New", rows.getValue("d1").name)
    }

    @Test fun `a save waiting for a catalogue counts as saved, later changes do not`() {
        rows["d1"] = row("d1", "Draft")
        val vm = editor("editUuid" to "d1")
        sync.value = BoardSyncState(isSyncing = true)
        vm.setName("Better")
        vm.askToLeave()
        vm.saveAndGoOn()
        assertTrue(vm.state.value.isSavingDraft)
        assertFalse("the save goes on without the editor", vm.state.value.asksBeforeLeaving)

        vm.setName("Better still")
        assertTrue(vm.state.value.asksBeforeLeaving)
        sync.value = BoardSyncState(isSyncing = false)
        vm.settled()
        assertEquals("Better", rows.getValue("d1").name)
        assertFalse("does not leave with the later change", vm.state.value.leave)
    }

    @Test fun `a save that ends late does not close the editor on the next climb`() {
        rows["d1"] = row("d1", "First")
        val second = row("d2", "Second").also { rows["d2"] = it }
        val vm = editor("editUuid" to "d1")
        sync.value = BoardSyncState(isSyncing = true)
        vm.setName("Better")
        vm.askToLeave()
        vm.saveAndGoOn()
        vm.loadDraft(second)
        await("the second") { vm.state.value.loadedDraftUuid == "d2" }

        sync.value = BoardSyncState(isSyncing = false)
        vm.settled()
        assertEquals("Better", rows.getValue("d1").name)
        assertFalse(vm.state.value.leave)
        assertEquals("d2" to "Second", vm.state.value.run { loadedDraftUuid to editor.name })
    }

    @Test fun `another board waits until the edited climb is saved, and the save goes to its own board`() {
        rows["d1"] = row("d1", "Draft")
        val vm = editor("editUuid" to "d1")
        assertFalse("nothing changed, nothing to wait for", vm.state.value.holdsBoard)
        vm.askToChangeBoard()
        assertNull(vm.state.value.question)

        vm.setName("Better")
        assertTrue(vm.state.value.holdsBoard)
        vm.askToChangeBoard()
        vm.cancelQuestion()
        assertEquals("Better", vm.state.value.editor.name)
        assertTrue("cancelled, so the board stays", vm.state.value.holdsBoard)

        sync.value = BoardSyncState(isSyncing = true)
        vm.askToChangeBoard()
        vm.saveAndGoOn()
        assertTrue("not before it is stored", vm.state.value.holdsBoard)
        // Changed all the same, somewhere else in the app.
        activeBrand.value = "kilter"
        activeLayout.value = 1
        sync.value = BoardSyncState(isSyncing = false)
        vm.settled()

        assertFalse(vm.state.value.holdsBoard)
        assertEquals("Better", rows.getValue("d1").name)
        assertEquals(listOf("moonboard" to 2L), writtenTo.toList())
    }

    @Test fun `given up for another board, the climb is what it was`() {
        rows["p1"] = row("p1", "Published", status = "published_nostr")
        val vm = editor("editUuid" to "p1")
        vm.setName("Other")
        vm.askToChangeBoard()
        vm.discardAndGoOn()
        vm.settled()
        assertFalse(vm.state.value.holdsBoard)
        assertFalse(vm.state.value.leave)
        assertEquals("Published", vm.state.value.editor.name)
        assertTrue(writtenTo.isEmpty())
    }

    @Test fun `a new climb is saved to the board it was started on and does not hold it`() {
        val vm = startedEditor()
        assertFalse("autosaved for its board", vm.state.value.holdsBoard)
        activeBrand.value = "kilter"
        activeLayout.value = 1
        assertTrue(vm.saveAsDraft {})
        vm.settled()
        assertEquals(listOf("moonboard" to 2L), writtenTo.toList())
    }

    @Test fun `a remix does not replace an unfinished climb unasked`() {
        rows["p1"] = row("p1", "Published", status = "published_nostr")
        keepUnfinished()
        val vm = editor("forkUuid" to "p1")
        assertTrue(vm.state.value.question is EditorQuestion.Open)
        assertEquals("Unfinished", vm.state.value.editor.name)
        assertTrue(slot()!!.sameClimbAs(unfinished))

        vm.discardAndGoOn()
        assertEquals("Published Remix", vm.settled().state.value.editor.name)
        assertNull("a new climb of its own", vm.state.value.loadedDraftUuid)
    }

    @Test fun `an untouched remix is not kept, a changed one is`() {
        rows["p1"] = row("p1", "Published", status = "published_nostr")
        val vm = editor("forkUuid" to "p1")
        assertEquals("Published Remix", vm.state.value.editor.name)
        assertNull(vm.state.value.question)
        assertNull(slot())

        vm.setName("Mine")
        vm.settled()
        assertEquals("Mine", slot()?.name)
    }

    @Test fun `an edit outlives the app and still belongs to its draft`() {
        rows["d1"] = row("d1", "Draft")
        keepUnfinished()
        val first = editor("editUuid" to "d1")
        assertNull("nothing changed, nothing to keep", first.unsavedWork())
        first.setName("Better")

        val vm = first.endedAndBack()
        assertEquals("Better", vm.state.value.editor.name)
        assertEquals("moonboard", vm.state.value.editor.boardBrand)
        assertTrue("still asks", vm.state.value.asksBeforeLeaving)
        assertFalse("still a draft", vm.state.value.isEditingExisting)
        assertTrue(vm.saveAsDraft {})
        vm.settled()

        assertEquals(listOf("d1" to "Better"), rows.values.map { it.uuid to it.name })
        assertNull("saved, nothing left to keep", vm.unsavedWork())
        assertFalse(vm.endedAndBack().state.value.asksBeforeLeaving)
        assertTrue("another unfinished climb stays", slot()!!.sameClimbAs(unfinished))
    }

    @Test fun `an edit given up does not come back`() {
        rows["p1"] = row("p1", "Published", status = "published_nostr")
        val first = editor("editUuid" to "p1")
        first.setName("Other")
        val vm = first.endedAndBack()
        assertTrue("still published", vm.state.value.isEditingExisting)
        assertNotNull(vm.unsavedWork())
        vm.askToLeave()
        vm.discardAndGoOn()
        assertTrue(vm.settled().state.value.leave)
        assertNull(vm.unsavedWork())
    }

    @Test fun `an old edit never replaces what was stored since`() {
        rows["d1"] = row("d1", "Draft")
        val first = editor("editUuid" to "d1")
        first.setName("Mine")

        val vm = first.endedAndBack { rows["d1"] = row("d1", "Newer") }
        assertEquals("Mine", vm.state.value.editor.name)
        assertNull("a climb of its own now", vm.state.value.loadedDraftUuid)
        assertNotNull("and it says so", vm.state.value.infoMessage)
        assertTrue(vm.saveAsDraft {})
        vm.settled()
        assertEquals("Newer", rows.getValue("d1").name)
        assertEquals(setOf("Newer", "Mine"), rows.values.map { it.name }.toSet())
    }

    @Test fun `an edit of a climb that Kilter closed meanwhile goes on as a new one`() {
        rows["p1"] = row("p1", "Published", status = "published_nostr")
        val first = editor("editUuid" to "p1")
        first.setName("Mine")
        val vm = first.endedAndBack { kilterStatus["p1"] = "synced" }
        assertEquals("Mine", vm.state.value.editor.name)
        assertNull(vm.state.value.loadedDraftUuid)
        assertFalse(vm.state.value.isEditingExisting)
    }

    @Test fun `a save cut off by the end of the app is unsaved again, one that got through is not`() {
        rows["d1"] = row("d1", "Draft")
        val first = editor("editUuid" to "d1")
        first.setName("Better")
        sync.value = BoardSyncState(isSyncing = true)
        assertTrue(first.saveAsDraft {})
        val vm = first.endedAndBack()
        assertEquals("Draft", rows.getValue("d1").name)
        assertEquals("Better", vm.state.value.editor.name)
        assertEquals("d1", vm.state.value.loadedDraftUuid)
        assertTrue(vm.state.value.asksBeforeLeaving)

        assertTrue(vm.saveAsDraft {})
        val later = vm.endedAndBack { rows["d1"] = row("d1", "Better") }
        assertEquals("Better", later.state.value.editor.name)
        assertEquals("d1", later.state.value.loadedDraftUuid)
        assertFalse(later.state.value.asksBeforeLeaving)
    }

    @Test fun `a draft from the list comes back as that draft`() {
        val draft = row("d1", "Draft").also { rows["d1"] = it }
        val first = editor()
        first.loadDraft(draft)
        first.settled().setName("Better")

        val vm = first.settled().endedAndBack()
        assertEquals("Better", vm.state.value.editor.name)
        assertTrue(vm.saveAsDraft {})
        vm.settled()
        assertEquals("no second one", listOf("d1" to "Better"), rows.values.map { it.uuid to it.name })
        assertNull(slot())
    }

    @Test fun `a draft that was published before the app ended comes back as published`() {
        val draft = row("d1", "Draft").also { rows["d1"] = it }
        val first = editor()
        first.loadDraft(draft)
        first.settled().setName("Better")
        val vm = first.settled().endedAndBack { rows["d1"] = row("d1", "Better", status = "published_nostr") }
        assertEquals("d1", vm.state.value.loadedDraftUuid)
        assertTrue("cannot become a draft again", vm.state.value.isEditingExisting)
        assertFalse(vm.state.value.unsaved)
        assertNull(slot())
    }

    @Test fun `a new climb is not saved twice when its first save got through`() {
        val first = startedEditor()
        first.setSetterGradeId(18)
        first.settled()
        sync.value = BoardSyncState(isSyncing = true)
        assertTrue(first.saveAsDraft {})
        val uuid = first.unsavedWork()!!.newUuid!!

        val cutOff = first.endedAndBack()
        assertNull("never stored", cutOff.state.value.loadedDraftUuid)
        assertNull("nothing to say about it", cutOff.state.value.infoMessage)
        assertTrue(cutOff.state.value.unsaved)
        assertEquals("Started", cutOff.state.value.editor.name)

        assertTrue(cutOff.saveAsDraft {})
        val second = cutOff.unsavedWork()!!.newUuid!!
        assertFalse(second == uuid)
        val vm = cutOff.endedAndBack { rows[second] = row(second, "Started", frames = "p7r42p8r43p9r44") }
        assertEquals(second, vm.state.value.loadedDraftUuid)
        assertFalse(vm.state.value.unsaved)
        assertNull(slot())
    }

    @Test fun `what is kept stays small and holds are complete`() {
        val climb = ClimbEditorState(
            selectedHolds = (1..500).associateWith { 42 }, name = "Long", description = "x".repeat(1_000_000), angle = 40,
        )
        val kept = SavedEditor(
            climb, original = climb, writing = climb, uuid = "d1", newUuid = null, published = false,
            brand = "moonboard", layoutId = 2, sizeId = 1,
        ).toBundle()
        val parcel = Parcel.obtain()
        parcel.writeBundle(kept)
        assertTrue("${parcel.dataSize()} bytes", parcel.dataSize() < 100_000)
        parcel.recycle()
        assertEquals(climb.selectedHolds, SavedEditor.from(kept)!!.climb.selectedHolds)
    }

    @Test fun `a changed remix comes back without a question`() {
        rows["p1"] = row("p1", "Published", status = "published_nostr")
        val first = editor("forkUuid" to "p1")
        first.setName("Mine")
        val vm = first.settled().endedAndBack()
        assertNull(vm.state.value.question)
        assertEquals("Mine", vm.state.value.editor.name)
        assertTrue(vm.state.value.unsaved)
        assertNull(vm.state.value.loadedDraftUuid)
    }

    @Test fun `an edit comes back on its own board`() {
        rows["d1"] = row("d1", "Draft")
        val first = editor("editUuid" to "d1")
        first.setName("Better")
        val vm = first.endedAndBack { activeBrand.value = "kilter"; activeLayout.value = 1 }
        assertEquals("moonboard" to 2L, vm.state.value.run { editor.boardBrand to layoutId })
        assertTrue(vm.saveAsDraft {})
        vm.settled()
        assertEquals(listOf("moonboard" to 2L), writtenTo.toList())
    }

    /** The editor reads and writes on the IO dispatcher. */
    private fun await(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!condition()) {
            check(System.currentTimeMillis() < end) { "timed out waiting for $what" }
            Thread.sleep(10)
        }
    }

    private companion object {
        val OWN = "ab".repeat(32)
        const val SLOT = "moonboard_2_1"
    }
}
