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
import androidx.compose.ui.test.assertTouchHeightIsEqualTo
import androidx.compose.ui.test.assertTouchWidthIsEqualTo
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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
 * The pencil, the remembered rows, the layout question and how the name dialog looks.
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
    private fun Dialog(board: RememberedBoardController, onSave: (String, BoardSetup?) -> Unit = { _, _ -> }, onForget: (() -> Unit)? = {}, onDismiss: () -> Unit = {}) =
        BoardNameDialog(board, onSave, onForget, onDismiss)

    @Test fun `the pencil names its board and is large enough to hit`() {
        var edited: RememberedBoardController? = null
        var connected: RememberedBoardController? = null
        show { RememberedBoardRow(mirror, isLastUsed = true, onConnect = { connected = mirror }, onEdit = { edited = mirror }) }
        compose.onNode(hasContentDescription(string(R.string.board_name_edit_cd, isolated("Mirror 🪞"))))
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

    @Test fun `a board is called by its own name, else by layout and size, else by its Bluetooth name`() {
        val layout = "Tension Board 2 (Mirror) · 12 high x 12 wide"
        val nameless = mirror.copy(customName = null)
        assertEquals(BoardRowText("Mirror 🪞", layout), boardRowText(mirror))
        assertEquals(BoardRowText(layout, null), boardRowText(nameless))
        assertEquals(BoardRowText("Mirror 🪞", "Gym wall · $layout"), boardRowText(mirror.copy(displayName = "Gym wall")))
        assertEquals(BoardRowText(layout, "Gym wall"), boardRowText(nameless.copy(displayName = "Gym wall")))
        assertEquals(BoardRowText("Mirror 🪞", "Tension Board"), boardRowText(mirror, setup = null))
        assertEquals(BoardRowText("Tension Board", null), boardRowText(nameless, setup = null))
        // Their Bluetooth names are a code with the serial in it.
        assertEquals("Quantum Board", boardRowText("QB_L_0123456789AB", BoardBrand.QUANTUM, null, null).title)
        assertEquals("Shiny Wall", boardRowText("ShinyWall_STP_000123", BoardBrand.SHINYWALL, null, null).title)
        assertEquals(
            BoardRowText("Quantum Board · XL", null),
            boardRowText("QB_0123456789AB", BoardBrand.QUANTUM, null, BoardSetup(BoardBrand.QUANTUM, 9101, 9201)),
        )
        assertEquals(
            BoardRowText("Shiny Wall · Standard", null),
            boardRowText("ShinyWall_STP_000123", BoardBrand.SHINYWALL, null, BoardSetup(BoardBrand.SHINYWALL, 9302, 9402)),
        )
    }

    @Test fun `the serial shows only where two boards would read the same`() {
        val homewall = BoardRowText("Kilter Homewall · 10x12 — Full Ride", null)
        val original = BoardRowText("Kilter Original · 12 x 12", null)
        val twins = listOf(homewall, original, homewall).twins()
        assertEquals("75778", homewall.toldApart(twins, "75778").detail)
        assertNull(original.toldApart(twins, "751256").detail)
        assertEquals("Kilter Board · 1", BoardRowText("Cave", "Kilter Board").let { it.toldApart(setOf(it), "1") }.detail)
        assertNull(homewall.toldApart(twins, "").detail)
    }

    @Test fun `found boards show the own name and only remembered ones a pencil`() {
        var edited: RememberedBoardController? = null
        show { Scan(found = listOf(found("AA:01"), found("BB:01")), remembered = listOf(mirror, spray), onEdit = { edited = it }) }
        compose.onNodeWithText("Mirror 🪞").assertIsDisplayed()
        compose.onNodeWithText("Tension Board 2 (Mirror) · 12 high x 12 wide").assertIsDisplayed()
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
        compose.onNodeWithText("dBm", substring = true).assertDoesNotExist()
        compose.onNode(hasContentDescription(string(R.string.board_signal_strong))).assertIsDisplayed()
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

    /** Three Kilter boards of one gym, none connected before, the app set to the first. */
    private fun showGym() {
        val homewall = DiscoveredBoard("Kilter Board", "75778", 3, "KK:01", -50, BoardBrand.KILTER)
        val original = homewall.copy(serial = "751594", address = "KK:03", rssi = -70)
        val unlisted = homewall.copy(serial = "99999", address = "KK:02", rssi = -82)
        val setups = mapOf("75778" to BoardSetup(BoardBrand.KILTER, 8, 25), "751594" to BoardSetup(BoardBrand.KILTER, 1, 28))
        val matches = mapOf("75778" to SetupMatch.SAME, "751594" to SetupMatch.OTHER)
        show {
            ScanContent(
                isScanning = false, boards = listOf(homewall, original, unlisted), rememberedBoards = emptyList(), allRememberedBoards = emptyList(),
                nearbySessions = emptyList(), lastUsedBoardAddresses = emptyMap(), bleShareState = BleShareUiState(),
                isRequestingDisconnect = false, climbSharingEnabled = false, onStartScan = {}, onStopScan = {}, onConnectBoard = {},
                onReconnectRemembered = {}, onEditBoard = {}, onSessionTapped = {}, onRequestDisconnect = {},
                setupOf = { setups[it.serial] },
                matchOf = { matches[it.serial] ?: SetupMatch.UNKNOWN },
            )
        }
    }

    @Test fun `Kilter boards never connected before are told apart by what the gym list says`() {
        showGym()
        compose.onNodeWithText("Kilter Homewall · 10x12 — Full Ride").assertIsDisplayed()
        compose.onNodeWithText("Kilter Original", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Kilter Board").assertIsDisplayed()
        compose.onNodeWithText(string(R.string.board_kind_unknown)).assertIsDisplayed()
        // The serial says nothing to a climber, and here nothing reads the same.
        for (serial in listOf("75778", "751594", "99999")) compose.onNodeWithText(serial, substring = true).assertDoesNotExist()
        compose.onNodeWithTag("board_setup_same", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("board_setup_other", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText(string(R.string.board_setup_differs)).assertIsDisplayed()
        capture("kilter-listed-scan")
    }

    @Config(qualifiers = "de-w360dp-h800dp-xhdpi")
    @Test fun `the boards of a gym in german`() {
        showGym()
        compose.onNodeWithText(string(R.string.board_setup_matches)).assertIsDisplayed()
        capture("kilter-listed-scan-de")
    }

    @Config(qualifiers = "de-w360dp-h800dp-xhdpi")
    @Test fun `the warning in german`() {
        show {
            WrongBoardBar("Kilter Original · 12x16 Super Wide, with Kickboard") {}
            RememberedSetupCard(BoardSetup(BoardBrand.KILTER, 1, 28), SetupSource.LISTED, BoardSetup(BoardBrand.KILTER, 8, 25), {}, {}, {})
        }
        compose.onNodeWithTag("board_setup_switch").assertIsDisplayed()
        capture("kilter-warning-de")
    }

    @Config(qualifiers = "de-w320dp-h700dp-xhdpi")
    @Test fun `the boards of a gym on a small phone at the largest font`() {
        RuntimeEnvironment.setFontScale(2f)
        showGym()
        // The kind is what the climber looks for: it must not end in an ellipsis.
        compose.onNodeWithText("Kilter Homewall · 10x12 — Full Ride").assertIsDisplayed()
        compose.onNodeWithTag("ble_scan_button").performScrollTo().assertIsDisplayed()
        capture("kilter-listed-scan-de-320-2.0")
    }

    @Test fun `the signal shows as bars`() {
        assertEquals(listOf(3, 3, 2, 2, 1, 1), listOf(-40, -60, -61, -75, -76, -95).map(::signalBars))
    }

    @Test fun `the bar above the climb list names what is connected`() {
        var opened = 0
        show { WrongBoardBar("Kilter Homewall · 10x12 — Full Ride") { opened++ } }
        compose.onNodeWithText(string(R.string.board_setup_warning)).assertIsDisplayed()
        compose.onNodeWithText("Kilter Homewall · 10x12 — Full Ride", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("wrong_board_bar").performClick()
        assertEquals(1, opened)
        capture("kilter-wrong-board-bar")
    }

    @Test fun `while something is edited or played the card warns without a switch`() {
        var kept = 0
        var closed = 0
        show { RememberedSetupCard(BoardSetup(BoardBrand.KILTER, 8, 25), SetupSource.LISTED, BoardSetup(BoardBrand.KILTER, 1, 10), null, { kept++ }) { closed++ } }
        compose.onNodeWithText(string(R.string.board_setup_warning)).assertIsDisplayed()
        compose.onNodeWithTag("board_setup_switch").assertDoesNotExist()
        // "Keep" as the only way on would store the wrong setting for the board.
        compose.onNodeWithTag("board_setup_keep").assertDoesNotExist()
        compose.onNodeWithTag("board_setup_understood").performClick()
        assertEquals(0 to 1, kept to closed)
    }

    @Test fun `a board that knows what it is leaves nothing to insist on`() {
        var switched = 0
        show {
            RememberedSetupCard(
                BoardSetup(BoardBrand.QUANTUM, 9101, 9201), SetupSource.REPORTED, BoardSetup(BoardBrand.QUANTUM, 9102, 9202),
                onSwitch = { switched++ }, onKeep = null, onClose = {},
            )
        }
        compose.onNodeWithText(string(R.string.board_setup_reported)).assertIsDisplayed()
        compose.onNodeWithText("Quantum Board · XL").assertIsDisplayed()
        compose.onNodeWithTag("board_setup_keep").assertDoesNotExist()
        compose.onNodeWithTag("board_setup_switch").performClick()
        assertEquals(1, switched)
        capture("quantum-question")
    }

    @Test fun `the bar waits until the wrong board is certain and leaves at once`() {
        var connected by mutableStateOf<String?>(null)
        compose.mainClock.autoAdvance = false
        // With the clock stopped a change reaches the composition through the looper, then a frame shows it.
        fun frames() = repeat(3) {
            compose.waitForIdle()
            compose.mainClock.advanceTimeByFrame()
        }
        fun pass(ms: Long) {
            compose.mainClock.advanceTimeBy(ms)
            frames()
        }
        show { WrongBoardNotice(connected) {} }
        frames()
        connected = "Kilter Homewall"
        frames()
        pass(WRONG_BOARD_SETTLE_MS / 2)
        compose.onNodeWithTag("wrong_board_bar").assertDoesNotExist()
        // Set right meanwhile: nothing moved.
        connected = null
        frames()
        pass(WRONG_BOARD_SETTLE_MS * 2)
        compose.onNodeWithTag("wrong_board_bar").assertDoesNotExist()
        connected = "Kilter Homewall"
        frames()
        pass(WRONG_BOARD_SETTLE_MS)
        compose.onNodeWithTag("wrong_board_bar").assertIsDisplayed()
        connected = null
        frames()
        compose.onNodeWithTag("wrong_board_bar").assertDoesNotExist()
    }

    @Test fun `back from a climb the bar is there at once`() {
        val screen = StateRestorationTester(compose)
        screen.setContent { CruxCoachTheme(DarkModeSetting.LIGHT) { WrongBoardNotice("Kilter Homewall") {} } }
        compose.onNodeWithTag("wrong_board_bar").assertDoesNotExist()
        compose.mainClock.advanceTimeBy(WRONG_BOARD_SETTLE_MS + 100)
        compose.onNodeWithTag("wrong_board_bar").assertIsDisplayed()
        // What the navigation keeps of a screen while another one is open.
        screen.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("wrong_board_bar").assertIsDisplayed()
    }

    @Test fun `a layout from the gym list says where it comes from`() {
        show {
            RememberedSetupCard(BoardSetup(BoardBrand.KILTER, 8, 25), SetupSource.LISTED, BoardSetup(BoardBrand.KILTER, 1, 10), {}, {}, {})
        }
        compose.onNodeWithText(string(R.string.board_setup_listed)).assertIsDisplayed()
        compose.onNodeWithText("Kilter Homewall · 10x12 — Full Ride").assertIsDisplayed()
        capture("kilter-listed-question")
    }

    @Test fun `a relay of another phone has no pencil`() {
        show { ConnectedContent(boardName = "Kilter Board", board = found("CC:01").copy(isCruxRelay = true), isSending = false, onDisconnect = {}) }
        compose.onNodeWithTag("board_name_edit").assertDoesNotExist()
    }

    @Test fun `english at normal size`() = review("en-1.0", 0..3)

    @Config(qualifiers = "de-w360dp-h800dp-xhdpi")
    @Test fun `german at normal size`() = review("de-1.0", 0..3)

    // On a screen wider than 320 dp the test never comes to rest once a field in any dialog has the focus.
    @Config(qualifiers = "en-w320dp-h700dp-xhdpi")
    @Test fun `the name dialog in english at normal size`() = review("en-320-1.0", 4..5)

    @Config(qualifiers = "de-w320dp-h700dp-xhdpi")
    @Test fun `the name dialog in german at normal size`() = review("de-320-1.0", 4..5)

    @Config(qualifiers = "de-w320dp-h700dp-xhdpi")
    @Test fun `german on a small phone at the largest font`() {
        RuntimeEnvironment.setFontScale(2f)
        review("de-320-2.0", 0..5)
    }

    @Config(qualifiers = "en-w320dp-h700dp-xhdpi")
    @Test fun `english on a small phone at the largest font`() {
        RuntimeEnvironment.setFontScale(2f)
        review("en-320-2.0", 0..5)
    }

    private var page by mutableStateOf(0)

    /** The states in one composition; each must keep its actions reachable. */
    private fun review(name: String, pages: IntRange) {
        page = pages.first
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
            listOf("board_name_field", "board_kind_field", "board_name_forget", "board_name_save"),
            listOf("board_name_field", "board_kind_field", "board_name_save"),
        )
        for (index in pages) {
            page = index
            compose.waitForIdle()
            capture("board-names-$name-$index")
            reachable[index].forEach { tag ->
                val node = compose.onNodeWithTag(tag)
                if (index < 4) node.performScrollTo()
                node.assertIsDisplayed()
            }
        }
    }

    private fun found(address: String) = DiscoveredBoard("Tension Board", "", 3, address, -52, BoardBrand.TENSION)

    @Composable
    private fun Question(onSwitch: () -> Unit, onKeep: () -> Unit) = RememberedSetupCard(
        here = BoardSetup(BoardBrand.TENSION, 11, 6), source = SetupSource.CHOSEN, active = BoardSetup(BoardBrand.TENSION, 10, 6),
        onSwitch = onSwitch, onKeep = onKeep, onClose = {},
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
