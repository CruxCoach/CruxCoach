package com.cruxcoach.android.ui.board

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.cruxcoach.android.data.BoardSizeCheckPoint
import com.cruxcoach.data.repository.BoardSize
import com.cruxcoach.domain.board.BoardBrand
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "de")
class BoardSizeCheckContentTest {
    @get:Rule val compose = createComposeRule()

    private val s10 = BoardSize(10, 1, "12 x 12 with kickboard", 0, 144, 0, 156, null)
    private val s7 = BoardSize(7, 1, "12 x 14", 0, 144, 0, 180, null)
    private val points = listOf(BoardSizeCheckPoint(1, 4, 4, 33), BoardSizeCheckPoint(2, 136, 152, 476))

    private fun ask(lit: Boolean = true, lookAlikesOf7: Set<Int> = emptySet()) = BoardSizeCheckState(
        brand = BoardBrand.KILTER, currentSizeId = 10, sizes = listOf(s10, s7),
        plans = mapOf(
            10 to BoardSizeCheckSizePlan(s10, 1, points, emptySet()),
            7 to BoardSizeCheckSizePlan(s7, 1, points, lookAlikesOf7),
        ),
        size = s10, layoutId = 1, points = points, step = BoardSizeCheckStep.ASK, lit = lit,
    )

    private fun show(
        state: BoardSizeCheckState,
        connected: Boolean = true,
        ready: Boolean = true,
        otherBoard: Boolean = false,
        apply: Boolean = true,
        connecting: Boolean = false,
        events: MutableList<String> = mutableListOf(),
    ) = compose.setContent {
        MaterialTheme {
            BoardSizeCheckContent(
                state = state, brand = BoardBrand.KILTER, connected = connected, ready = ready,
                otherBoardConnected = otherBoard, applyOnConfirm = apply, connecting = connecting,
                onConnect = { events += "connect" }, onLight = { events += "light" },
                onYes = { events += "yes" }, onNo = { events += "no" },
                onTest = { events += "test $it" }, onClose = { events += "close" },
            )
        }
    }

    @Test fun `without a board it offers the existing connect flow, not an answer`() {
        val events = mutableListOf<String>()
        show(ask(lit = false), connected = false, ready = false, events = events)
        compose.onNodeWithTag("board_size_check_yes").assertDoesNotExist()
        compose.onNodeWithTag("board_size_check_connect").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf("connect"), events) }
    }

    @Test fun `another brand connected asks for the right board`() {
        show(ask(lit = false), connected = true, ready = false, otherBoard = true)
        compose.onNodeWithTag("board_size_check_connect").assertExists()
        compose.onNodeWithTag("board_size_check_yes").assertDoesNotExist()
    }

    @Test fun `until the holds are lit there is nothing to answer`() {
        show(ask(lit = false))
        compose.onNodeWithTag("board_size_check_yes").assertDoesNotExist()
        compose.onNodeWithTag("board_size_check_no").assertDoesNotExist()
        compose.onNodeWithTag("board_size_check_lighting").assertExists()
        compose.onNodeWithTag("board_size_check_relight").assertIsEnabled()
    }

    @Test fun `holds replaced by another frame ask to be lit again`() {
        val events = mutableListOf<String>()
        show(ask(lit = false).copy(replaced = true), events = events)
        compose.onNodeWithTag("board_size_check_replaced").performScrollTo().assertExists()
        compose.onNodeWithTag("board_size_check_no").assertDoesNotExist()
        compose.onNodeWithTag("board_size_check_relight").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf("light"), events) }
    }

    @Test fun `back after a long time away one tap takes the board again`() {
        val events = mutableListOf<String>()
        show(ask(lit = false).copy(away = true), connected = false, ready = false, events = events)
        compose.onNodeWithTag("board_size_check_away").performScrollTo().assertExists()
        compose.onNodeWithTag("board_size_check_connect").assertDoesNotExist()
        compose.onNodeWithTag("board_size_check_relight").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf("light"), events) }
    }

    @Test fun `while it connects the tap waits`() {
        show(ask(lit = false).copy(away = true), connected = false, ready = false, connecting = true)
        compose.onNodeWithTag("board_size_check_relight").performScrollTo().assertIsNotEnabled()
    }

    @Test fun `lit again, the button says for a moment that the holds went out`() {
        val state = mutableStateOf(ask())
        compose.setContent {
            MaterialTheme {
                BoardSizeCheckContent(
                    state = state.value, brand = BoardBrand.KILTER, connected = true, ready = true,
                    otherBoardConnected = false, applyOnConfirm = true, onConnect = {},
                    onLight = { state.value = state.value.copy(sends = state.value.sends + 1) },
                    onYes = {}, onNo = {}, onTest = {}, onClose = {},
                )
            }
        }
        compose.onNodeWithTag("board_size_check_relight").performScrollTo()
        compose.onNodeWithText("Nochmal leuchten lassen").assertExists()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("board_size_check_relight").performClick()
        pass(500)
        compose.onNodeWithText("An Board gesendet").assertExists()
        pass(2_500)
        compose.onNodeWithText("Nochmal leuchten lassen").assertExists()
    }

    /** [ms] go by, with a frame at each end: a change reaches the composition only once the looper is idle. */
    private fun pass(ms: Long) {
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(ms)
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
    }

    @Test fun `lit holds can be answered yes or no`() {
        val events = mutableListOf<String>()
        show(ask(), events = events)
        compose.onNodeWithTag("board_size_check_yes").performScrollTo().performClick()
        compose.onNodeWithTag("board_size_check_no").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf("yes", "no"), events) }
    }

    @Test fun `no offers the other sizes, each one testable`() {
        val events = mutableListOf<String>()
        show(ask().copy(step = BoardSizeCheckStep.PICK_OTHER, tried = setOf(10)), events = events)
        compose.onNodeWithTag("board_size_check_option_10").assertDoesNotExist()
        compose.onNodeWithTag("board_size_check_option_7").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf("test 7"), events) }
    }

    @Test fun `after no the other sizes take the rejected size's place`() {
        show(ask().copy(step = BoardSizeCheckStep.PICK_OTHER, tried = setOf(10)))
        compose.onNodeWithTag("board_size_check_image").assertDoesNotExist()
        compose.onNodeWithTag("board_size_check_size").assertDoesNotExist()
        compose.onNodeWithTag("board_size_check_option_7").assertExists()
    }

    @Test fun `a size its holds cannot tell from an open one is listed after it, not testable`() {
        val s8 = BoardSize(8, 1, "16 x 12", 0, 192, 0, 156, null)
        val waiting = ask().copy(
            sizes = listOf(s10, s8, s7),
            plans = mapOf(
                10 to BoardSizeCheckSizePlan(s10, 1, points, emptySet()),
                8 to BoardSizeCheckSizePlan(s8, 1, points, emptySet()),
                7 to BoardSizeCheckSizePlan(s7, 1, points, setOf(8)),
            ),
            step = BoardSizeCheckStep.PICK_OTHER, tried = setOf(10), rejected = setOf(10),
        )
        val events = mutableListOf<String>()
        show(waiting, events = events)
        compose.onNodeWithTag("board_size_check_option_7").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText("probieren", substring = true).assertExists()
        compose.onNodeWithTag("board_size_check_option_7").performClick()
        compose.onNodeWithTag("board_size_check_option_8").performScrollTo().assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(listOf("test 8"), events) }
    }

    @Test fun `yes stays off for a size with an open look-alike`() {
        show(ask(lookAlikesOf7 = setOf(10)).copy(size = s7, currentSizeId = 7))
        compose.onNodeWithTag("board_size_check_yes").assertIsNotEnabled()
    }

    @Test fun `a check that starts with the larger kit says why`() {
        show(ask().copy(currentSizeId = 7))
        compose.onNodeWithText("zu unterscheiden", substring = true).assertExists()
        compose.onNodeWithTag("board_size_check_yes").assertIsEnabled()
    }

    @Test fun `a changed size reads saved in the climb view and selected in the picker`() {
        val confirmed = ask().copy(size = s7, step = BoardSizeCheckStep.CONFIRMED, confirmedSizeId = 7)
        show(confirmed, apply = true)
        compose.onNodeWithText("Gespeichert", substring = true).assertExists()
    }

    @Test fun `a changed size in the picker still needs Confirm`() {
        val confirmed = ask().copy(size = s7, step = BoardSizeCheckStep.CONFIRMED, confirmedSizeId = 7)
        show(confirmed, apply = false)
        compose.onNodeWithText("Bestätigen", substring = true).assertExists()
    }

    @Test fun `the size the picker had selected is not called saved either`() {
        val confirmed = ask().copy(step = BoardSizeCheckStep.CONFIRMED, confirmedSizeId = 10)
        show(confirmed, apply = false)
        compose.onNodeWithText("Bestätigen", substring = true).assertExists()
        compose.onNodeWithText("Passt", substring = true).assertDoesNotExist()
    }

    @Test fun `the saved size reads fits in the climb view`() {
        val confirmed = ask().copy(step = BoardSizeCheckStep.CONFIRMED, confirmedSizeId = 10)
        show(confirmed, apply = true)
        compose.onNodeWithText("Passt", substring = true).assertExists()
    }
}
