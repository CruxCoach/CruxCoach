package com.cruxcoach.android.ui

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cruxcoach.android.data.GradeScale
import com.cruxcoach.android.data.HistoryRetention
import com.cruxcoach.android.data.LedHoldColors
import com.cruxcoach.android.payment.ui.PaymentBottomSheet
import com.cruxcoach.android.payment.ui.ZapAmountDialog
import com.cruxcoach.android.ui.board.AtAGlance
import com.cruxcoach.android.ui.board.ClimbCard
import com.cruxcoach.android.ui.board.ClimbDetailState
import com.cruxcoach.android.ui.board.CompactClimbOverview
import com.cruxcoach.android.ui.board.HistoryEntryCard
import com.cruxcoach.android.ui.board.LogbookOverviewCard
import com.cruxcoach.android.ui.board.RetentionSelectorRow
import com.cruxcoach.android.ui.board.SentGrade
import com.cruxcoach.android.ui.bodystat.CategoryCheckboxRow
import com.cruxcoach.android.ui.settings.LedColorSection
import com.cruxcoach.android.ui.settings.SettingsDestinationRow
import com.cruxcoach.android.ui.settings.StorageRow
import com.cruxcoach.android.ui.theme.CruxCoachTheme
import com.cruxcoach.android.ui.theme.Typography
import com.cruxcoach.data.repository.ClimbHistoryEntry
import com.cruxcoach.data.repository.ClimbWithStats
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
 * Text at a font scale of 2.0 on a 320 dp screen: words stay whole and nothing leaves the screen. There are no
 * hyphenation patterns off a device, so the words here break at their own hyphen or not at all.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "de-w320dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LargeFontLayoutTest {
    @get:Rule val compose = createComposeRule()

    private fun show(fontScale: Float = 2f, width: Dp = 320.dp, content: @Composable () -> Unit) {
        RuntimeEnvironment.setFontScale(fontScale)
        compose.setContent { CruxCoachTheme { Surface { Box(Modifier.width(width)) { content() } } } }
    }

    private fun text(text: String) = compose.onNodeWithText(text, useUnmergedTree = true)

    private fun SemanticsNodeInteraction.layout(): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        fetchSemanticsNode().config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
        return results.single()
    }

    /** What each line of a text shows. */
    private fun SemanticsNodeInteraction.lines(): List<String> = layout().let { layout ->
        (0 until layout.lineCount).map {
            layout.layoutInput.text.text.substring(layout.getLineStart(it), layout.getLineEnd(it))
        }
    }

    private fun assertWholeWords(node: SemanticsNodeInteraction) {
        val lines = node.lines()
        lines.dropLast(1).forEach { assertTrue("breaks inside a word: $lines", it.endsWith(" ") || it.endsWith("-")) }
        assertFalse("cut off with an ellipsis: $lines", node.layout().isLineEllipsized(lines.lastIndex))
    }

    /** What is visible of a text: parents that clip or scroll cut it off at their edge. */
    private fun bounds(text: String) = text(text).fetchSemanticsNode().boundsInRoot

    /** Where a text ends, also when that is beyond the edge of what clips it. */
    private fun end(text: String) = text(text).fetchSemanticsNode().let { it.positionInRoot.x + it.size.width }

    @Test fun `every text style hyphenates`() {
        val styles = with(Typography) {
            listOf(
                displayLarge, displayMedium, displaySmall, headlineLarge, headlineMedium, headlineSmall, titleLarge, titleMedium,
                titleSmall, bodyLarge, bodyMedium, bodySmall, labelLarge, labelMedium, labelSmall,
            )
        }
        styles.forEach { assertEquals(Hyphens.Auto, it.hyphens) }
    }

    @Test fun `a word too long for its line breaks at its own hyphen`() {
        show { SettingsDestinationRow("Open-Source-Lizenzen", "Info", Icons.Default.Info, onClick = {}) }
        assertEquals(listOf("Open-Source-", "Lizenzen"), text("Open-Source-Lizenzen").lines())
    }

    @Test fun `the storage label keeps its width and its button goes below`() {
        show { StorageRow("Produktdatenbank: 95\u00A0MB", "Wird neu angelegt", enabled = true, tag = "remove", onRemove = {}) }
        assertWholeWords(text("Produktdatenbank: 95\u00A0MB"))
        assertTrue(compose.onNodeWithTag("remove").fetchSemanticsNode().boundsInRoot.top >= bounds("Wird neu angelegt").bottom)
    }

    @Test fun `a count beside an import category does not break the category's words`() {
        show(fontScale = 1f, width = 288.dp) {
            CategoryCheckboxRow("Board-Begehungen und -Versuche", checked = true, onCheckedChange = {}, count = "3550 Begehungen, 1651 Versuche")
        }
        assertWholeWords(text("Board-Begehungen und -Versuche"))
    }

    @Test fun `the logbook overview names its link at a large font`() {
        val send = SentGrade("7a", 20.0, "kilter", "Boulder", null)
        show { LogbookOverviewCard(AtAGlance(hardestSend = send), emptyList(), listOf("kilter"), zones = null, onOpenStats = {}) }
        text("Statistiken").assertIsDisplayed()
        assertWholeWords(text("Statistiken"))
    }

    @Test fun `the climb page shows the ascents of a climb without scrolling`() {
        val climb = ClimbWithStats(
            uuid = "c", layoutId = 1, setterUsername = "setter", name = "Moon girl", frames = "", framesCount = 1,
            difficultyAverage = 15.0, qualityAverage = 2.9, ascensionistCount = 5656, storedMoveCount = 8, benchmarkDifficulty = 15.0,
        )
        show { CompactClimbOverview(ClimbDetailState(isLoading = false, climb = climb), {}, {}, {}, {}, isSharingEnabled = false) }
        text("5656").assertIsDisplayed()
        val card = compose.onNodeWithTag("boarddetail_compact_overview").fetchSemanticsNode().boundsInRoot
        assertTrue("${end("5656")} $card", end("5656") <= card.right)
    }

    @Test fun `the history gives the climb's name the width the date took`() {
        val entry = ClimbHistoryEntry(1, "c", "Kleine Traverse", 40, 15.0, "kilter", 1, "2026-12-01T10:00:00Z", "2026-12-01T10:00:00Z")
        show { HistoryEntryCard(entry, GradeScale.FRENCH, isSelected = false, onClick = {}, onToggleSelect = {}) }
        assertWholeWords(text("Kleine Traverse"))
        assertTrue(bounds("01.12.2026").top >= bounds("Kleine Traverse").bottom)
    }

    @Test
    @Config(qualifiers = "en-w320dp-h640dp")
    fun `how long the history is kept reads in the app's language`() {
        show(fontScale = 1f) { RetentionSelectorRow(HistoryRetention.DAYS_30, onSelect = {}) }
        listOf("Off", "30 days", "90 days", "365 days").forEach { text(it).assertIsDisplayed() }
    }

    @Test fun `the gift sheet scrolls to the note at its end`() {
        show { PaymentBottomSheet({}, {}, {}, {}, isSending = false) }
        compose.onNodeWithText("CruxCoach ist und bleibt", substring = true).performScrollTo().assertIsDisplayed()
    }

    @Test fun `the gift dialog says below the field who can read the message`() {
        show { ZapAmountDialog(`private` = true, isSending = false, onSend = { _, _ -> }, onDismiss = {}) }
        assertWholeWords(text("Optional, verschlüsselt"))
    }

    /** In a dialog that does not scroll the last field was pressed to half its height. */
    @Test fun `the gift dialog keeps its fields and their labels whole`() {
        show { ZapAmountDialog(`private` = true, isSending = false, onSend = { _, _ -> }, onDismiss = {}) }
        assertWholeWords(text("Eigener Betrag"))
        fun field(label: String) = compose.onNodeWithText(label).fetchSemanticsNode()
        fun top(node: SemanticsNode) = node.positionInRoot.y
        val amount = field("Eigener Betrag")
        val label = text("Eigener Betrag").fetchSemanticsNode()
        assertTrue(top(label) >= top(amount) && top(label) + label.size.height <= top(amount) + amount.size.height)
        val message = top(text("Optional, verschlüsselt").fetchSemanticsNode()) - top(field("Nachricht"))
        assertTrue("$message", message >= 56f)

        // An amount of money never stands without its unit.
        compose.onNodeWithText("Eigener Betrag").performTextInput("21000")
        text("sats").performScrollTo().assertIsDisplayed()
        assertEquals(listOf("sats"), text("sats").lines())
        assertWholeWords(text("sats"))
        val filled = field("Eigener Betrag")
        assertTrue("${end("sats")}", end("sats") <= filled.positionInRoot.x + filled.size.width)
    }

    @Test fun `a hold role and its LED colour both stay whole`() {
        show(width = 288.dp) { Column { LedColorSection(LedHoldColors(hand = 0x57), { _, _ -> }, {}, {}) } }
        assertEquals(1, text("Zwischengriffe").lines().size)
        assertEquals(1, text("Himmelblau").lines().size)
    }

    /** Beside each other only from 360 dp on; below that the ascents have their own line. */
    @Test
    @Config(qualifiers = "de-w411dp-h891dp")
    fun `a long setter keeps its distance from the ascents`() {
        val climb = ClimbWithStats(
            uuid = "c", layoutId = 1, setterUsername = "a setter with a name far longer than the line has room for it", name = "BITTER",
            frames = "", framesCount = 1, difficultyAverage = 15.0, qualityAverage = 3.0, ascensionistCount = 60532, storedMoveCount = 6,
        )
        show(fontScale = 1f, width = 411.dp) { ClimbCard(climb, onClimbClick = {}) }
        val moves = bounds("6 Züge")
        val sends = bounds("60532 Begehungen")
        assertTrue("$moves $sends", sends.left - moves.right >= 8f)
    }
}
