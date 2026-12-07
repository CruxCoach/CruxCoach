package com.cruxcoach.android.ui.board

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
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
 * Design review of "colour instead of layers": the dots in the title row (next
 * to the page's real five icons), every state of the lamp seat in the dock, and
 * the wall overview, into `CRUXCOACH_UI_REVIEW_DIR`, one folder per language,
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

    /** The climb page's title row as it is: back, the strip, and the page's five icons. */
    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun TitleRow(dots: List<QuantumWallDot>, ghost: QuantumWallGhost? = null, live: Boolean = true, waiting: Boolean = false) {
        TopAppBar(
            title = {
                QuantumWallDotStrip(dots, playSeconds = 1860, ghost = ghost, live = live, waitingOnPage = waiting, onOpen = {})
            },
            navigationIcon = { IconButton(onClick = {}) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) } },
            actions = {
                listOf(Icons.Default.Star, Icons.AutoMirrored.Filled.PlaylistAdd, Icons.Default.Bluetooth, Icons.Default.Timer, Icons.Default.MoreVert)
                    .forEach { icon -> IconButton(onClick = {}) { Icon(icon, null) } }
            },
        )
    }

    @Composable
    private fun TitleRows() {
        Column {
            TitleRow(listOf(own(0, "Vector 1", onPage = true)))
            HorizontalDivider()
            TitleRow(listOf(own(0, "Vector 1"), own(1, "First Easy", seconds = 900, target = true)))
            HorizontalDivider()
            TitleRow(listOf(own(0, "Vector 1"), other(yellow, "Overhang Dyno"), other(magenta, null, seconds = 1200)))
            HorizontalDivider()
            TitleRow(listOf(own(0, "Vector 1", seconds = 80)), ghost = QuantumWallGhost(cyan, waiting = false))
            HorizontalDivider()
            TitleRow(
                listOf(own(0, "Vector 1"), other(yellow, "Overhang Dyno", blocking = true)),
                ghost = QuantumWallGhost(green, waiting = true),
                waiting = true,
            )
            HorizontalDivider()
            TitleRow(
                listOf(own(0, "A"), own(1, "B", target = true), other(magenta, "C", onPage = true), other(yellow, null)),
                ghost = QuantumWallGhost(null, waiting = true),
            )
            HorizontalDivider()
            TitleRow(listOf(own(0, "Vector 1"), other(yellow, "Overhang Dyno")), live = false)
        }
    }

    @Composable
    private fun Dock(plan: QuantumLampPlan, plus: Boolean = false, armed: Boolean = false, plusColor: Int? = cyan, sending: Boolean = false) {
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
            quantum = QuantumDockLamp(plan, plusOffered = plus, plusArmed = armed, plusColor = plusColor, onPlus = {}, onStopWaiting = {}),
        )
    }

    private fun light(color: Int?, move: Boolean = false, later: Boolean = false, noRoom: Boolean = false) = QuantumLampPlan.Light(
        move = move, slot = 0, color = color,
        blockers = if (later) listOf(QuantumWallBlocker(yellow, own = false, slot = null, placements = setOf(1), remainingSeconds = 300)) else emptyList(),
        noRoom = noRoom,
    )

    @Composable
    private fun Docks() {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("dark wall · route lit elsewhere + plus · plus armed", style = MaterialTheme.typography.labelSmall)
            Dock(light(green))
            Dock(light(green, move = true), plus = true)
            Dock(light(cyan), plus = true, armed = true)
            Text("will wait · wall full · waits · lit here · lit by someone else", style = MaterialTheme.typography.labelSmall)
            Dock(light(green, move = true, later = true), plus = true)
            Dock(light(null, noRoom = true))
            Dock(QuantumLampPlan.Waiting(green, emptyList(), etaSeconds = 754))
            Dock(QuantumLampPlan.Off(2, magenta), plus = true, plusColor = yellow)
            Dock(QuantumLampPlan.Theirs(yellow))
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
            shoot("wall-01-title-rows", dark) { TitleRows() }
            shoot("wall-02-docks", dark) { Docks() }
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
