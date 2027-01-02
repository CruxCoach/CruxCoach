package com.cruxcoach.android.ui.board

import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import com.cruxcoach.android.R
import com.cruxcoach.android.data.BoardSetup
import com.cruxcoach.android.data.DarkModeSetting
import com.cruxcoach.android.data.MAX_BOARD_NAME_LENGTH
import com.cruxcoach.android.data.RememberedBoardController
import com.cruxcoach.android.ui.theme.CruxCoachTheme
import com.cruxcoach.domain.board.BoardBrand
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Typing, clearing and forgetting in the name dialog. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class BoardNameDialogTest {
    @get:Rule val compose = createComposeRule()

    private val mirror = RememberedBoardController(
        "Tension Board", "", 3, "AA:01", BoardBrand.TENSION, customName = "Mirror 🪞", layoutId = 10, productSizeId = 6,
    )
    private val spray = mirror.copy(address = "AA:02", customName = null, layoutId = 11)

    @Composable
    private fun Dialog(board: RememberedBoardController, onSave: (String, BoardSetup?) -> Unit = { _, _ -> }, onForget: (() -> Unit)? = {}, onDismiss: () -> Unit = {}) =
        CruxCoachTheme(DarkModeSetting.LIGHT) { BoardNameDialog(board, onSave, onForget, onDismiss) }

    @Test fun `typing a name and saving hands it over once`() {
        val saved = mutableListOf<String>()
        var closed = 0
        compose.setContent { Dialog(spray, onSave = { name, _ -> saved += name }, onDismiss = { closed++ }) }
        // What the app calls the board by itself stands in the empty name and as its kind.
        compose.onAllNodesWithText("Tension Board 2 (Spray) · 12 high x 12 wide").assertCountEquals(2)
        compose.onNodeWithTag("board_name_clear").assertDoesNotExist()
        compose.onNodeWithTag("board_name_field").performTextReplacement("Spray")
        compose.onNodeWithTag("board_name_save").performClick()
        assertEquals(listOf("Spray"), saved)
        assertEquals(1, closed)
    }

    @Test fun `clearing the field and pressing done resets the name`() {
        var saved: String? = null
        compose.setContent { Dialog(mirror, onSave = { name, _ -> saved = name }) }
        compose.onNodeWithTag("board_name_field").assertTextContains("Mirror 🪞")
        compose.onNodeWithTag("board_name_clear").performClick()
        compose.onNodeWithTag("board_name_field").performImeAction()
        assertEquals("", saved)
    }

    @Test fun `the field stops at the limit without splitting an emoji`() {
        var saved: String? = null
        compose.setContent { Dialog(spray, onSave = { name, _ -> saved = name }) }
        val fits = "a".repeat(MAX_BOARD_NAME_LENGTH - 1)
        compose.onNodeWithTag("board_name_field").performTextReplacement("$fits🧗🧗")
        compose.onNodeWithTag("board_name_save").performClick()
        assertEquals(fits, saved)
    }

    @Test fun `forgetting is offered for a remembered board, not for the connected one`() {
        var forgotten = 0
        var allowed by mutableStateOf(true)
        compose.setContent { Dialog(mirror, onForget = if (allowed) ({ forgotten++ }) else null) }
        compose.onNodeWithTag("board_name_forget").performClick()
        assertEquals(1, forgotten)
        allowed = false
        compose.onNodeWithTag("board_name_forget").assertDoesNotExist()
    }

    @Test fun `the kind can be chosen and is handed over only then`() {
        val saved = mutableListOf<Pair<String, BoardSetup?>>()
        compose.setContent { Dialog(spray.copy(layoutId = null, productSizeId = null), onSave = { name, kind -> saved += name to kind }) }
        val application = RuntimeEnvironment.getApplication()
        compose.onNodeWithTag("board_kind_field").assertTextContains(application.getString(R.string.board_kind_unknown))
        compose.onNodeWithTag("board_name_save").performClick()

        compose.onNodeWithTag("board_kind_field").performClick()
        compose.onNodeWithText("Tension Board 2 (Mirror) · 10 high x 8 wide").performScrollTo().performClick()
        compose.onNodeWithTag("board_kind_field").assertTextContains("Tension Board 2 (Mirror) · 10 high x 8 wide")
        compose.onNodeWithTag("board_name_save").performClick()
        assertEquals(listOf("" to null, "" to BoardSetup(BoardBrand.TENSION, 10, 9)), saved)
    }

    @Test fun `a board of one kind, or one that says it itself, has nothing to choose`() {
        var board by mutableStateOf(mirror.copy(displayName = "QB_020000000001", boardBrand = BoardBrand.QUANTUM, layoutId = 9101, productSizeId = 9201))
        compose.setContent { Dialog(board) }
        compose.onNodeWithTag("board_name_field").assertExists()
        compose.onNodeWithTag("board_kind_field").assertDoesNotExist()
        board = mirror.copy(displayName = "Touchstone Board", boardBrand = BoardBrand.TOUCHSTONE, layoutId = null, productSizeId = null)
        compose.onNodeWithTag("board_kind_field").assertDoesNotExist()
    }
}
