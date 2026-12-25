package com.cruxcoach.android.ui.board.creator

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.cruxcoach.android.R
import com.cruxcoach.domain.community.ClimbValidation
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The editor's question before unsaved changes go away: which answers it has, and why one is missing. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "de-w360dp-h800dp")
class UnsavedChangesDialogTest {
    @get:Rule val compose = createComposeRule()

    private val app: Application = RuntimeEnvironment.getApplication()
    private val answers = mutableListOf<String>()
    private val issues = mutableStateOf(emptyList<ClimbValidation.Issue>())

    private fun ask(question: EditorQuestion, savesDraft: Boolean) = compose.setContent {
        MaterialTheme {
            UnsavedChangesDialog(
                question = question, savesDraft = savesDraft, issues = issues.value, busy = false,
                onSave = { answers += "save" }, onDiscard = { answers += "discard" }, onKeep = { answers += "keep" },
            )
        }
    }

    private fun button(answer: String) = compose.onNodeWithTag("climb_creator_unsaved_$answer")

    @Test fun `a draft can be saved, dropped or edited on, and what is missing is named`() {
        ask(EditorQuestion.Leave, savesDraft = true)
        listOf("save", "discard", "keep").forEach { button(it).assertIsDisplayed().performClick() }
        assertEquals(listOf("save", "discard", "keep"), answers)
        button("save").assertIsEnabled().assertTextEquals(app.getString(R.string.action_save))

        issues.value = listOf(ClimbValidation.Issue.NameMissing)
        button("save").assertIsNotEnabled()
        compose.onNodeWithText(app.getString(R.string.climb_creator_issue_name_missing), substring = true).assertIsDisplayed()
        button("discard").assertIsEnabled()
    }

    @Test fun `for another board it says that the editor closes`() {
        ask(EditorQuestion.ChangeBoard, savesDraft = true)
        compose.onNodeWithText(app.getString(R.string.climb_creator_unsaved_board_text)).assertIsDisplayed()
        button("save").assertIsEnabled()
        button("keep").assertTextEquals(app.getString(R.string.action_cancel))
    }

    @Test fun `a published climb is not offered as a draft`() {
        issues.value = listOf(ClimbValidation.Issue.NameMissing)
        ask(EditorQuestion.Leave, savesDraft = false)
        compose.onAllNodesWithTag("climb_creator_unsaved_save").assertCountEquals(0)
        compose.onNodeWithText(app.getString(R.string.climb_creator_issue_name_missing), substring = true).assertDoesNotExist()
        button("discard").assertIsDisplayed()
        button("keep").assertIsDisplayed()
    }
}
