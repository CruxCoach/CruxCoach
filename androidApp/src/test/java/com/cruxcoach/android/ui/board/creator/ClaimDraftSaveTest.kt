package com.cruxcoach.android.ui.board.creator

import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "Save as draft" can wait minutes for a catalogue import. Every further tap in that time
 * used to start its own save, and each one wrote the climb again.
 */
class ClaimDraftSaveTest {
    @Test
    fun `a second tap while the first save waits starts nothing`() {
        val state = MutableStateFlow(ClimbEditorUiState())

        assertTrue(state.claimDraftSave())
        assertFalse(state.claimDraftSave())
        assertTrue(state.value.isSavingDraft)
    }

    @Test
    fun `no draft save while a publish is in flight`() {
        val state = MutableStateFlow(ClimbEditorUiState(isPublishing = true))

        assertFalse(state.claimDraftSave())
        assertFalse(state.value.isSavingDraft)
    }

    @Test
    fun `the next save is free once the first is through`() {
        val state = MutableStateFlow(ClimbEditorUiState())
        state.claimDraftSave()
        state.value = state.value.copy(isSavingDraft = false)

        assertTrue(state.claimDraftSave())
    }
}
