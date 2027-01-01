package com.cruxcoach.android.ui.board

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.cruxcoach.android.ble.BoardLayerManager
import com.cruxcoach.android.data.DarkModeSetting
import com.cruxcoach.android.ui.theme.CruxCoachTheme
import java.io.File
import org.junit.Assume
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * Design review of "colour instead of layers": the dots and the plus above the
 * dock in every state of its lamp seat, and the wall overview, into `CRUXCOACH_UI_REVIEW_DIR`, one folder per language,
 * width and font size, dark and light. Skipped unless that variable is set.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "en-w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class QuantumWallColourUiReviewTest {

    @get:Rule val compose = createComposeRule()

    private val dir: String? = System.getenv("CRUXCOACH_UI_REVIEW_DIR")

    @Before
    fun onlyOnRequest() = Assume.assumeTrue(dir != null)

    private val green = BoardLayerManager.LAYER_COLORS[0]
    private val cyan = BoardLayerManager.LAYER_COLORS[1]
    private val magenta = BoardLayerManager.LAYER_COLORS[2]
    private val yellow = BoardLayerManager.LAYER_COLORS[3]

    private fun own(slot: Int, name: String, seconds: Int? = 1500, onPage: Boolean = false, target: Boolean = false) =
        QuantumWallDot(
            color = BoardLayerManager.LAYER_COLORS[slot], own = true, slot = slot, name = name, climbUuid = "own-$slot",
            remainingSeconds = seconds, onPage = onPage, lampTarget = target, blocking = false,
        )

    private fun other(color: Int, name: String?, seconds: Int = 700, blocking: Boolean = false, onPage: Boolean = false) =
        QuantumWallDot(
            color = color, own = false, slot = null, name = name, climbUuid = name?.let { "their-$color" },
            remainingSeconds = seconds, onPage = onPage, lampTarget = false, blocking = blocking,
        )

    private var shown: @Composable () -> Unit by mutableStateOf({})
    private var theme: DarkModeSetting by mutableStateOf(DarkModeSetting.DARK)
    private var view: android.view.View? = null
    private var folder = ""

    private fun start(fontScale: Float) {
        RuntimeEnvironment.setFontScale(fontScale)
        // Dots pulse and countdowns tick: the clock never idles, so it is stepped by hand.
        compose.mainClock.autoAdvance = false
        compose.setContent {
            view = LocalView.current
            CruxCoachTheme(theme) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { shown() }
            }
        }
        frames(3)
    }

    private fun frames(count: Int) = repeat(count) {
        compose.mainClock.advanceTimeByFrame()
        ShadowLooper.idleMainLooper()
    }

    private fun shoot(name: String, dark: Boolean, content: @Composable () -> Unit) {
        theme = if (dark) DarkModeSetting.DARK else DarkModeSetting.LIGHT
        shown = content
        frames(4)
        val root = requireNotNull(view).rootView
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        val out = File(dir!!, folder).apply { mkdirs() }
        File(out, "$name-${if (dark) "dark" else "light"}.png").outputStream().use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        bitmap.recycle()
        shown = {}
        frames(2)
    }

    /** The bottom of the climb page as it is: what is lit and the plus, and under them the three buttons. */
    @Composable
    private fun Dock(
        plan: QuantumLampPlan,
        dots: List<QuantumWallDot> = emptyList(),
        plus: Int? = null,
        armed: Boolean = false,
        waiting: WaitingDot? = null,
        live: Boolean = true,
        sending: Boolean = false,
    ) {
        val row = WallRow(
            dots = dots, onOpen = {}, plus = plus?.let { WallPlus(armed, it) {} }, waiting = waiting,
            playSeconds = 1860, live = live, waitingOnPage = waiting != null,
        )
        Surface(tonalElevation = 8.dp) {
            Column(Modifier.padding(start = 14.dp, end = 14.dp, top = if (row.isEmpty) 10.dp else 0.dp, bottom = 10.dp)) {
                if (!row.isEmpty) WallDotRow(row, plusEnabled = true)
                BoardDetailActionDock(
                    loggingEnabled = true,
                    counts = ClimbLogCounts(triesAtAngle = 2, topsAtAngle = 0, tries = 5, tops = 1),
                    lamp = BoardDetailLampMode.LIGHT,
                    lightEnabled = true,
                    lightInProgress = sending,
                    onAttempt = {},
                    onLight = {},
                    onConnectBoard = {},
                    onSend = {},
                    quantum = QuantumDockLamp(plan, onStopWaiting = {}),
                )
            }
        }
    }

    private fun light(color: Int?, move: Boolean = false, later: Boolean = false, noRoom: Boolean = false) = QuantumLampPlan.Light(
        move = move, slot = 0, color = color,
        blockers = if (later) listOf(QuantumWallBlocker(yellow, own = false, slot = null, placements = setOf(1), remainingSeconds = 300)) else emptyList(),
        noRoom = noRoom,
    )

    @Composable
    private fun Docks() {
        val vector = own(0, "Vector 1")
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Dock(light(green))
            Dock(QuantumLampPlan.Off(0, green), listOf(own(0, "Vector 1", onPage = true)), plus = cyan)
            Dock(light(cyan), listOf(own(0, "Vector 1", seconds = 80)), plus = cyan, armed = true)
            Dock(light(green, move = true), listOf(vector, own(1, "First Easy", seconds = 900, target = true)), plus = magenta)
            Dock(
                QuantumLampPlan.Off(2, magenta),
                listOf(vector, own(1, "B"), own(2, "C", onPage = true), other(yellow, null)),
            )
        }
    }

    @Composable
    private fun MoreDocks() {
        val vector = own(0, "Vector 1")
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            // Will wait, waits, wall full, lit by someone else, last known wall.
            Dock(light(green, move = true, later = true), listOf(vector, other(yellow, "Overhang Dyno", blocking = true)), plus = magenta)
            Dock(
                QuantumLampPlan.Waiting(green, emptyList(), etaSeconds = 754),
                listOf(vector, other(yellow, "Overhang Dyno", blocking = true)), waiting = WaitingDot(cyan),
            )
            Dock(
                light(null, noRoom = true),
                listOf(own(0, "A"), own(1, "B", target = true), other(magenta, "C"), other(yellow, null)), waiting = WaitingDot(null),
            )
            Dock(QuantumLampPlan.Theirs(yellow), listOf(vector, other(yellow, "Overhang Dyno", onPage = true)))
            Dock(light(green), listOf(vector, other(yellow, "Overhang Dyno")), live = false)
        }
    }

    @Composable
    private fun Overview(focus: Int?, waiting: Boolean) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            QuantumWallOverview(
                dots = listOf(
                    own(0, "Vector 1", onPage = true),
                    own(1, "First Easy with a rather long name", seconds = 95),
                    other(yellow, "Overhang Dyno"),
                    other(magenta, null, seconds = 1200),
                ).take(if (waiting) 2 else 4),
                waiting = if (waiting) QuantumWaitingRow("Slab Master", magenta, etaSeconds = 420, onPage = false) else null,
                focusSlot = focus,
                // Magenta is promised to the climb that waits: only yellow is on offer.
                freeColors = if (waiting) listOf(yellow) else emptyList(),
                enabled = true,
                onOpenClimb = {}, onFocus = {}, onColor = { _, _ -> }, onExtend = {}, onOff = {},
                onOpenWaiting = {}, onStopWaiting = {}, onClearWall = {},
            )
        }
    }

    private fun everything(language: String, width: Int, fontScale: Float) {
        folder = "$language-$width-${if (fontScale > 1f) "large" else "normal"}"
        start(fontScale)
        for (dark in listOf(true, false)) {
            shoot("wall-01-docks", dark) { Docks() }
            shoot("wall-02-more-docks", dark) { MoreDocks() }
            shoot("wall-03-overview", dark) { Overview(focus = null, waiting = false) }
            shoot("wall-04-overview-open", dark) { Overview(focus = 1, waiting = true) }
        }
    }

    @Test
    fun english() = everything("en", 411, 1f)

    @Test
    @Config(qualifiers = "de-w411dp-h891dp-xhdpi")
    fun german() = everything("de", 411, 1f)

    @Test
    @Config(qualifiers = "de-w411dp-h891dp-xhdpi")
    fun germanLargestFont() = everything("de", 411, 2f)

    @Test
    @Config(qualifiers = "de-w360dp-h740dp-xhdpi")
    fun germanCommonSmall() = everything("de", 360, 1f)

    @Test
    @Config(qualifiers = "de-w320dp-h640dp-xhdpi")
    fun germanNarrow() = everything("de", 320, 1f)

    @Test
    @Config(qualifiers = "de-w320dp-h640dp-xhdpi")
    fun germanNarrowLargestFont() = everything("de", 320, 2f)
}
