package com.cruxcoach.android.ui.common

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.inspector.WindowInspector
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import com.cruxcoach.android.R
import com.cruxcoach.android.ble.NearbySession
import com.cruxcoach.android.ble.QueueItem
import com.cruxcoach.android.data.BleShareUiState
import com.cruxcoach.android.data.BoardMismatch
import com.cruxcoach.android.data.BoardSessionManager
import com.cruxcoach.android.data.BoardSessionState
import com.cruxcoach.android.data.DarkModeSetting
import com.cruxcoach.android.data.OnBoardClimbEntry
import com.cruxcoach.android.data.OnBoardSource
import com.cruxcoach.android.data.OwnSessionState
import com.cruxcoach.android.data.PlaylistPlaybackCoordinator
import com.cruxcoach.android.data.PlaylistPlaybackState
import com.cruxcoach.android.data.SessionRole
import com.cruxcoach.android.data.SessionVisibility
import com.cruxcoach.android.ui.board.LocalPlaylistBrowserCard
import com.cruxcoach.android.ui.board.ScanContent
import com.cruxcoach.android.ui.theme.CruxCoachTheme
import io.mockk.every
import io.mockk.mockk
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Grade and angle stay whole in every banner; the name gives way.
 * With `CRUXCOACH_UI_REVIEW_DIR` set, every state is also saved as a picture.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "en-w360dp-h800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NearbyBannerLayoutTest {
    @get:Rule val compose = createComposeRule()
    private var dark by mutableStateOf(false)

    private val playback = mockk<PlaylistPlaybackCoordinator>(relaxed = true) {
        every { state } returns MutableStateFlow(
            PlaylistPlaybackState(isActive = true, role = SessionRole.HOST, boardConnected = true),
        )
    }
    private val timer = mockk<BoardSessionManager>(relaxed = true) {
        every { state } returns MutableStateFlow(BoardSessionState(isActive = true, elapsedSeconds = 754))
    }

    @After fun resetFont() = RuntimeEnvironment.setFontScale(1f)

    private fun show(content: @Composable () -> Unit) = compose.setContent {
        CompositionLocalProvider(LocalPlaylistPlayback provides playback, LocalBoardSessionManager provides timer) {
            CruxCoachTheme(if (dark) DarkModeSetting.DARK else DarkModeSetting.LIGHT) {
                Surface { Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) { content() } }
            }
        }
    }

    private fun capture(name: String) {
        val directory = System.getenv("CRUXCOACH_UI_REVIEW_DIR") ?: return
        for (theme in listOf("light", "dark")) {
            dark = theme == "dark"
            compose.waitForIdle()
            compose.runOnIdle {
                val root = WindowInspector.getGlobalWindowViews().last()
                val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
                root.draw(Canvas(bitmap))
                File(directory).mkdirs()
                File(directory, "$name-$theme.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bitmap.recycle()
            }
        }
        dark = false
    }

    private fun string(id: Int) = RuntimeEnvironment.getApplication().getString(id)

    private fun entry(name: String?, grade: String? = "7a+", source: OnBoardSource = OnBoardSource.LOCAL_MANAGER) =
        OnBoardClimbEntry("uuid", 40, name, grade, source)

    @Composable
    private fun Chip(entry: OnBoardClimbEntry, session: OwnSessionState? = null) =
        BleStatusChip(BleShareUiState(onBoardClimb = entry, ownSession = session), entry, {}, null)

    private fun session(name: String) = OwnSessionState(
        isHost = true, visibility = SessionVisibility.JOINABLE, participantCount = 2,
        queue = listOf(QueueItem("other", 40), QueueItem("next", 40)), currentIndex = 0,
        currentClimbName = name, currentClimbGrade = "6b+", isPaused = false, elapsedSeconds = 0,
    )

    private fun text(text: String) = compose.onNodeWithText(text, useUnmergedTree = true)

    private fun SemanticsNodeInteraction.layout(): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
        return results.single()
    }

    /** On screen, on one line and complete. */
    private fun assertWhole(text: String) {
        val node = text(text).assertIsDisplayed()
        val layout = node.layout()
        assertEquals("lines of '$text'", 1, layout.lineCount)
        assertFalse("'$text' is cut", layout.isLineEllipsized(0))
        val needed = layout.multiParagraph.maxIntrinsicWidth
        assertTrue("'$text' needs $needed px, has ${layout.size.width}", layout.size.width + 1 >= needed)
        assertTrue("'$text' leaves the screen", node.getUnclippedBoundsInRoot().right <= compose.onRoot().getUnclippedBoundsInRoot().right)
    }

    /** Every word is there, on as many lines as it takes. */
    private fun assertNothingCut(text: String) {
        val layout = text(text).assertIsDisplayed().layout()
        assertFalse("'$text' is cut", layout.hasVisualOverflow || layout.isLineEllipsized(layout.lineCount - 1))
    }

    /** A shortened name still has the room to tell which climb it is. */
    private fun assertNameHasRoom(name: String) {
        val width = text(name).assertIsDisplayed().getUnclippedBoundsInRoot().width
        assertTrue("'$name' has only $width", width >= 160.dp)
    }

    private fun assertAbsent(text: String) = assertTrue(
        "'$text' is shown", compose.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().none { it.size.width > 0 && it.layoutInfo.isPlaced },
    )

    @Test fun `a short name leaves room for everything`() {
        show { Chip(entry("Alpha")) }
        listOf("\"Alpha\"", "7a+ 40°", "· Still visible").forEach(::assertWhole)
        capture("chip-short-en-360")
    }

    @Test fun `a long name is shortened, grade and angle stay`() {
        show { Chip(entry(LONG)) }
        assertTrue(text("\"$LONG\"").assertIsDisplayed().layout().isLineEllipsized(0))
        assertWhole("7a+ 40°")
        assertWhole("· Still visible")
        capture("chip-long-en-360")
    }

    @Test @Config(qualifiers = "de-w320dp-h640dp-xhdpi")
    fun `at twice the font size on a small phone the status goes, not the grade`() {
        RuntimeEnvironment.setFontScale(2f)
        show { Chip(entry(LONG, source = OnBoardSource.REMOTE_ACTIVE)) }
        assertWhole("7a+ 40°")
        text("\"$LONG\"").assertIsDisplayed()
        assertAbsent("· " + string(R.string.ble_climbing_now))
        capture("chip-long-de-320-large")
    }

    @Test fun `no grade reads as in the climb list, an unknown climb has no grade sign`() {
        show {
            Chip(entry("Ungraded", grade = "?"))
            Chip(entry(null, grade = null).copy(angle = 25))
        }
        assertWhole("? 40°")
        assertWhole("25°")
        text("\"${string(R.string.ble_unknown_climb)}\"").assertIsDisplayed()
        capture("chip-no-grade-en-360")
    }

    @Test fun `the session line keeps the grade beside its buttons`() {
        show { Chip(entry(LONG), session(LONG)) }
        assertWhole("6b+")
        assertWhole("7a+ 40°")
        capture("session-en-360")
    }

    @Test @Config(qualifiers = "de-w320dp-h640dp-xhdpi")
    fun `the session line keeps the grade on a small phone with a large font`() {
        RuntimeEnvironment.setFontScale(2f)
        show { Chip(entry(LONG), session(LONG)) }
        assertWhole("6b+")
        assertWhole("7a+ 40°")
        text(LONG).assertIsDisplayed()
        capture("session-de-320-large")
    }

    @Test fun `what another app put on the wall is named under the session line`() {
        val other = session("Alpha").copy(externalBoardOverride = true)
        show {
            BleStatusChip(
                BleShareUiState(ownSession = other, boardShowsInstead = BoardMismatch("uuid", 40, LONG, "7a+")), null, {}, null,
            )
            BleStatusChip(BleShareUiState(ownSession = other), null, {}, null)
        }
        assertWhole("7a+ 40°")
        text(string(R.string.ble_external_board_override)).assertIsDisplayed()
        capture("session-other-app-en-360")
    }

    @Composable
    private fun PlaylistCard(name: String) = LocalPlaylistBrowserCard(
        currentClimbName = name, currentClimbGrade = "6b+", currentIndex = 0, totalCount = 12, hasPrevious = false,
        hasNext = true, canLight = true, onPrevious = {}, onLight = {}, onNext = {}, onOpen = {},
    )

    @Test fun `the own playlist's banner shows the grade`() {
        show {
            PlaylistCard("Alpha")
            PlaylistCard(LONG)
            WallShowsInstead(BoardMismatch("uuid", 40, LONG, "7a+"), tooBig = false)
            WallShowsInstead(null, tooBig = true)
        }
        assertEquals(2, compose.onAllNodesWithText("6b+", useUnmergedTree = true).fetchSemanticsNodes().size)
        assertWhole("7a+ 40°")
        capture("playlist-en-360")
    }

    @Test @Config(qualifiers = "de-w320dp-h640dp-xhdpi")
    fun `the own playlist's banner keeps the grade on a small phone with a large font`() {
        RuntimeEnvironment.setFontScale(2f)
        show {
            PlaylistCard(LONG)
            WallShowsInstead(BoardMismatch("uuid", 40, LONG, "7a+"), tooBig = false)
            WallShowsInstead(null, tooBig = false)
            WallShowsInstead(null, tooBig = true)
        }
        assertWhole("6b+")
        assertNameHasRoom(LONG)
        assertWhole("7a+ 40°")
        assertNothingCut(string(R.string.ble_external_board_override))
        assertNothingCut(string(R.string.ble_queue_too_big))
        capture("playlist-de-320-large")
    }

    @Test fun `the opened banner names the session climb's grade too`() {
        val state = BleShareUiState(
            boardShowsInstead = BoardMismatch("uuid", 40, LONG, "7a+"),
            ownSession = session(LONG),
        )
        show { BleStatusExpanded(state, null, {}, { _, _ -> }, null, null, null) }
        assertWhole("6b+ · 1/2")
        assertWhole("7a+ 40°")
        capture("expanded-en-360")
    }

    @Test fun `the connection sheet shows the grade of the climb someone is on`() {
        show {
            ScanContent(
                isScanning = false, boards = emptyList(), rememberedBoards = emptyList(), allRememberedBoards = emptyList(),
                nearbySessions = emptyList<NearbySession>(), lastUsedBoardAddresses = emptyMap(),
                bleShareState = BleShareUiState(onBoardClimb = entry(LONG, source = OnBoardSource.REMOTE_ACTIVE)),
                isRequestingDisconnect = false, climbSharingEnabled = true, onStartScan = {}, onStopScan = {},
                onConnectBoard = {}, onReconnectRemembered = {}, onEditBoard = {}, onSessionTapped = {},
                onRequestDisconnect = {}, onClimbTapped = { _, _ -> },
            )
        }
        assertWhole("7a+ 40°")
        capture("sheet-en-360")
    }

    private companion object {
        const val LONG = "The Extraordinarily Long Name Of A Boulder Nobody Remembers"
    }
}
