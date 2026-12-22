package com.cruxcoach.android.ui.board

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.inspector.WindowInspector
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTouchHeightIsEqualTo
import androidx.compose.ui.test.assertTouchWidthIsEqualTo
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import com.cruxcoach.android.R
import com.cruxcoach.android.ble.DiscoveredBoard
import com.cruxcoach.android.data.BleShareUiState
import com.cruxcoach.android.data.BoardSetup
import com.cruxcoach.android.data.DarkModeSetting
import com.cruxcoach.android.data.MAX_BOARD_NAME_LENGTH
import com.cruxcoach.android.data.RememberedBoardController
import com.cruxcoach.android.ui.theme.CruxCoachTheme
import com.cruxcoach.domain.board.BoardBrand
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The pencil, the one-field dialog, the remembered rows and the layout question.
 * With `CRUXCOACH_UI_REVIEW_DIR` set, every state is also saved as a picture.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "en-w360dp-h800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BoardNameUiTest {
    @get:Rule val compose = createComposeRule()

    private var dark by mutableStateOf(false)

    private val mirror = RememberedBoardController(
        "Tension Board", "", 3, "AA:01", BoardBrand.TENSION, customName = "Mirror 🪞", layoutId = 10, productSizeId = 6,
    )
    private val spray = mirror.copy(address = "AA:02", customName = null, layoutId = 11)
    private val hebrew = mirror.copy(address = "AA:03", customName = "קיר ימין")
    private val long = mirror.copy(address = "AA:04", customName = "W".repeat(MAX_BOARD_NAME_LENGTH), serial = "751737")

    @After fun resetFont() = RuntimeEnvironment.setFontScale(1f)

    private fun show(content: @Composable () -> Unit) = compose.setContent {
        CruxCoachTheme(if (dark) DarkModeSetting.DARK else DarkModeSetting.LIGHT) {
            Surface {
                Column(
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) { content() }
            }
        }
    }

    private fun string(id: Int, vararg args: Any) = RuntimeEnvironment.getApplication().getString(id, *args)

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

    @Composable
    private fun Dialog(board: RememberedBoardController, onSave: (String) -> Unit = {}, onForget: (() -> Unit)? = {}, onDismiss: () -> Unit = {}) =
        BoardNameDialog(board, onSave, onForget, onDismiss)

    @Test fun `typing a name and saving hands it over once`() {
        val saved = mutableListOf<String>()
        var closed = 0
        show { Dialog(spray, onSave = { saved += it }, onDismiss = { closed++ }) }
        // The Bluetooth name stands in the empty field.
        compose.onNodeWithText("Tension Board").assertExists()
        compose.onNodeWithTag("board_name_clear").assertDoesNotExist()
        compose.onNodeWithTag("board_name_field").performTextReplacement("Spray")
        compose.onNodeWithTag("board_name_save").performClick()
        assertEquals(listOf("Spray"), saved)
        assertEquals(1, closed)
    }

    @Test fun `clearing the field and pressing done resets the name`() {
        var saved: String? = null
        show { Dialog(mirror, onSave = { saved = it }) }
        compose.onNodeWithTag("board_name_field").assertTextContains("Mirror 🪞")
        compose.onNodeWithTag("board_name_clear").performClick()
        compose.onNodeWithTag("board_name_field").performImeAction()
        assertEquals("", saved)
    }

    @Test fun `the field stops at the limit without splitting an emoji`() {
        var saved: String? = null
        show { Dialog(spray, onSave = { saved = it }) }
        val fits = "a".repeat(MAX_BOARD_NAME_LENGTH - 1)
        compose.onNodeWithTag("board_name_field").performTextReplacement("$fits🧗🧗")
        compose.onNodeWithTag("board_name_save").performClick()
        assertEquals(fits, saved)
    }

    @Test fun `forgetting is offered for a remembered board, not for the connected one`() {
        var forgotten = 0
        var allowed by mutableStateOf(true)
        show { Dialog(mirror, onForget = if (allowed) ({ forgotten++ }) else null) }
        compose.onNodeWithTag("board_name_forget").performClick()
        assertEquals(1, forgotten)
        allowed = false
        compose.onNodeWithTag("board_name_forget").assertDoesNotExist()
    }

    @Test fun `the pencil names its board and is large enough to hit`() {
        var edited: RememberedBoardController? = null
        var connected: RememberedBoardController? = null
        show { RememberedBoardRow(mirror, isLastUsed = true, onConnect = { connected = mirror }, onEdit = { edited = mirror }) }
        compose.onNode(hasContentDescription(string(R.string.board_name_edit_or_forget_cd, isolated("Mirror 🪞"))))
            .assertTouchWidthIsEqualTo(48.dp).assertTouchHeightIsEqualTo(48.dp).performClick()
        assertEquals(mirror, edited)
        assertNull("the pencil must not connect", connected)
        compose.onNodeWithTag("ble_remembered_board_card").performClick()
        assertEquals(mirror, connected)
    }

    @Test fun `two boards with one Bluetooth name are told apart by layout even without a name`() {
        show {
            RememberedBoardRow(mirror.copy(customName = null), true, {}, {})
            RememberedBoardRow(spray, false, {}, {})
        }
        compose.onNodeWithText("Tension Board 2 (Mirror) · 12 high x 12 wide").assertIsDisplayed()
        compose.onNodeWithText("Tension Board 2 (Spray) · 12 high x 12 wide").assertIsDisplayed()
    }

    @Test fun `a renamed board keeps its Bluetooth name in sight, but not twice`() {
        val layout = "Tension Board 2 (Mirror) · 12 high x 12 wide"
        assertEquals(layout, mirror.detailLine())
        assertEquals("751737 · $layout", long.detailLine())
        assertEquals("Gym wall · $layout", mirror.copy(displayName = "Gym wall").detailLine())
        assertEquals("Tension Board", mirror.copy(layoutId = null, productSizeId = null).detailLine())
        assertNull(spray.copy(layoutId = null, productSizeId = null).detailLine())
    }

    @Test fun `found boards show the own name and only remembered ones a pencil`() {
        var edited: RememberedBoardController? = null
        show { Scan(found = listOf(found("AA:01"), found("BB:01")), remembered = listOf(mirror, spray), onEdit = { edited = it }) }
        compose.onNodeWithText("Mirror 🪞").assertIsDisplayed()
        // One pencil for the found Mirror, one for the Spray that is out of range, none for the stranger.
        assertEquals(2, compose.onAllNodesWithTag("board_name_edit").fetchSemanticsNodes().size)
        compose.onNodeWithText(string(R.string.board_name_remembered)).assertExists()
        compose.onAllNodesWithTag("board_name_edit").onFirst().performClick()
        assertEquals(mirror, edited)
    }

    @Test fun `without remembered boards the search looks as before`() {
        show { Scan(found = listOf(found("BB:01")), remembered = emptyList()) }
        compose.onNodeWithTag("board_name_edit").assertDoesNotExist()
        compose.onNodeWithText(string(R.string.board_name_remembered)).assertDoesNotExist()
        compose.onNodeWithText("-52 dBm").assertIsDisplayed()
    }

    @Test fun `the layout question shows both layouts and each answer acts once`() {
        var switched = 0
        var kept = 0
        show { Question({ switched++ }, { kept++ }) }
        compose.onNodeWithText("Tension Board 2 (Spray) · 12 high x 12 wide").assertIsDisplayed()
        compose.onNodeWithText("Tension Board 2 (Mirror) · 12 high x 12 wide").assertIsDisplayed()
        compose.onNodeWithTag("board_setup_switch").performClick()
        compose.onNodeWithTag("board_setup_keep").performClick()
        assertEquals(1 to 1, switched to kept)
    }

    @Test fun `a relay of another phone has no pencil`() {
        show { ConnectedContent(boardName = "Kilter Board", board = found("CC:01").copy(isCruxRelay = true), isSending = false, onDisconnect = {}) }
        compose.onNodeWithTag("board_name_edit").assertDoesNotExist()
    }

    @Test fun `english at normal size`() = review("en-1.0")

    @Config(qualifiers = "de-w360dp-h800dp-xhdpi")
    @Test fun `german at normal size`() = review("de-1.0")

    @Config(qualifiers = "de-w320dp-h700dp-xhdpi")
    @Test fun `german on a small phone at the largest font`() {
        RuntimeEnvironment.setFontScale(2f)
        review("de-320-2.0")
    }

    @Config(qualifiers = "en-w320dp-h700dp-xhdpi")
    @Test fun `english on a small phone at the largest font`() {
        RuntimeEnvironment.setFontScale(2f)
        review("en-320-2.0")
    }

    private var page by mutableStateOf(0)

    /** Every state in one composition; each must keep its actions reachable. */
    private fun review(name: String) {
        show {
            when (page) {
                0 -> {
                    ConnectedContent(boardName = "Mirror 🪞", board = found("AA:01"), isSending = false, onEditName = {}, onDisconnect = {})
                    Question({}, {})
                }
                1 -> Scan(found = listOf(found("AA:01"), found("BB:01")), remembered = listOf(mirror, spray))
                2 -> Scan(found = emptyList(), remembered = listOf(long, hebrew, spray), scanning = true)
                3 -> RememberedBoardContent(listOf(mirror, spray), {}, {}, {})
                4 -> Dialog(mirror)
                5 -> Dialog(spray, onForget = null)
            }
        }
        val reachable = listOf(
            listOf("board_name_edit", "board_setup_switch", "board_setup_keep"),
            listOf("ble_scan_button"),
            listOf("ble_scan_button"),
            listOf("ble_reconnect_button", "ble_search_other_boards_button"),
            listOf("board_name_field", "board_name_forget", "board_name_save"),
            listOf("board_name_field", "board_name_save"),
        )
        reachable.forEachIndexed { index, tags ->
            page = index
            compose.waitForIdle()
            capture("board-names-$name-$index")
            tags.forEach { tag ->
                val node = compose.onNodeWithTag(tag)
                if (index < 4) node.performScrollTo()
                node.assertIsDisplayed()
            }
        }
    }

    private fun found(address: String) = DiscoveredBoard("Tension Board", "", 3, address, -52, BoardBrand.TENSION)

    @Composable
    private fun Question(onSwitch: () -> Unit, onKeep: () -> Unit) = RememberedSetupCard(
        remembered = BoardSetup(BoardBrand.TENSION, 11, 6), active = BoardSetup(BoardBrand.TENSION, 10, 6),
        onSwitch = onSwitch, onKeep = onKeep,
    )

    @Composable
    private fun Scan(
        found: List<DiscoveredBoard>,
        remembered: List<RememberedBoardController>,
        scanning: Boolean = false,
        onEdit: (RememberedBoardController) -> Unit = {},
    ) = ScanContent(
        isScanning = scanning, boards = found, rememberedBoards = remembered, allRememberedBoards = remembered,
        nearbySessions = emptyList(), lastUsedBoardAddresses = remembered.firstOrNull()?.let { mapOf(it.boardBrand to it.address) }.orEmpty(),
        bleShareState = BleShareUiState(), isRequestingDisconnect = false, climbSharingEnabled = false,
        onStartScan = {}, onStopScan = {}, onConnectBoard = {}, onReconnectRemembered = {}, onEditBoard = onEdit,
        onSessionTapped = {}, onRequestDisconnect = {},
    )
}
