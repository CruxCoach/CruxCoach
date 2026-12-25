package com.cruxcoach.android.ui.common

import android.app.Application
import android.view.Window
import android.view.WindowManager
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DisplayMode
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.cruxcoach.android.ui.theme.CruxCoachTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File
import androidx.compose.material3.AlertDialog as MaterialAlertDialog

/**
 * The app's dialog keeps its buttons in sight: above the keyboard and where little height is left. 320 x 400 dp at the
 * largest font is about what a small phone has above its keyboard; real text sizes need native graphics.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "en-w320dp-h400dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AlertDialogTest {
    @get:Rule val compose = createComposeRule()

    @After fun normalFont() = RuntimeEnvironment.setFontScale(1f)

    private fun show(content: @Composable () -> Unit) {
        compose.setContent { CruxCoachTheme { content() } }
        compose.waitForIdle()
    }

    private val softInputAdjust: Int
        get() = ShadowDialog.getLatestDialog().window!!.attributes.softInputMode and WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST

    @Composable
    private fun Buttons(tag: String) = TextButton(onClick = {}, modifier = Modifier.testTag(tag)) { Text("Save") }

    @Test
    @Suppress("DEPRECATION")
    fun `the window makes room for the keyboard, also after a change`() {
        var name by mutableStateOf("")
        show {
            AlertDialog(
                onDismissRequest = {},
                title = { Text("New list") },
                text = { OutlinedTextField(name, { name = it }, isError = name == "taken") },
                confirmButton = { Buttons("save") },
            )
        }
        assertEquals(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE, softInputAdjust)
        name = "taken"
        compose.waitForIdle()
        assertEquals(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE, softInputAdjust)
    }

    /**
     * Tells the open dialog that the keyboard covers its lowest [covered] pixels, as Android does, and counts how often
     * the dialog then asks for its place. Where Android puts it only a phone can show.
     */
    private fun asksForPlace(covered: Int, visible: Boolean = true): Int {
        val window = ShadowDialog.getLatestDialog().window!!
        val callback = window.callback
        var asked = 0
        window.callback = object : Window.Callback by callback {
            override fun onWindowAttributesChanged(attrs: WindowManager.LayoutParams) {
                asked++
                callback.onWindowAttributesChanged(attrs)
            }
        }
        val keyboard = WindowInsetsCompat.Type.ime()
        ViewCompat.dispatchApplyWindowInsets(
            window.decorView,
            WindowInsetsCompat.Builder().setInsets(keyboard, Insets.of(0, 0, 0, covered)).setVisible(keyboard, visible).build(),
        )
        window.callback = callback
        return asked
    }

    /** Android may only announce the keyboard; a dialog that waits to be moved then stays behind it. */
    private fun assertFollowsTheKeyboard() {
        assertTrue("the keyboard comes", asksForPlace(covered = 200) > 0)
        assertEquals("nothing new", 0, asksForPlace(covered = 200))
        assertTrue("it grows", asksForPlace(covered = 240) > 0)
        assertTrue("the dialog now ends above it", asksForPlace(covered = 0) > 0)
        assertEquals("and stays there", 0, asksForPlace(covered = 0))
        assertTrue("the keyboard goes", asksForPlace(covered = 0, visible = false) > 0)
    }

    @Test
    fun `the window asks for its place again when the keyboard comes, changes and goes`() {
        show { AlertDialog({}, { Buttons("save") }, title = { Text("New list") }, text = { OutlinedTextField("", {}) }) }
        assertFollowsTheKeyboard()
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    @Suppress("DEPRECATION")
    fun `so does the dialog a date is typed into`() {
        show {
            DatePickerDialog({}, { Buttons("save") }) { DatePicker(rememberDatePickerState(initialDisplayMode = DisplayMode.Input)) }
        }
        assertEquals(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE, softInputAdjust)
        assertFollowsTheKeyboard()
    }

    @Test
    fun `with little height the buttons stay and every field can be reached`() {
        RuntimeEnvironment.setFontScale(2f)
        show {
            AlertDialog(
                onDismissRequest = {},
                title = { Text("Finish this training now?", Modifier.testTag("title")) },
                text = {
                    Column {
                        Text("Sets that are not ticked off are not saved.")
                        listOf("first", "second", "third", "last").forEach { OutlinedTextField("", {}, Modifier.testTag(it)) }
                    }
                },
                confirmButton = { Buttons("save") },
                dismissButton = { Buttons("cancel") },
            )
        }
        compose.onNodeWithTag("title").assertIsDisplayed()
        compose.onNodeWithTag("last").assertIsNotDisplayed()
        for (field in listOf("first", "last")) {
            val shown = compose.onNodeWithTag(field).performScrollTo().assertIsDisplayed().getBoundsInRoot()
            val whole = compose.onNodeWithTag(field).fetchSemanticsNode().size.height
            assertEquals("$field is shown whole", whole.toFloat(), with(compose.density) { (shown.bottom - shown.top).toPx() }, 1f)
            compose.onNodeWithTag("save").assertIsDisplayed()
            compose.onNodeWithTag("cancel").assertIsDisplayed()
        }
    }

    @Test
    fun `a text with its own list keeps what is pinned beside it`() {
        show {
            AlertDialog(
                onDismissRequest = {},
                title = { Text("Choose", Modifier.testTag("title")) },
                textScrolls = false,
                text = {
                    Column {
                        LazyColumn(Modifier.weight(1f, fill = false)) { items(40) { Text("Row $it") } }
                        OutlinedTextField("", {}, Modifier.testTag("pinned"))
                    }
                },
                confirmButton = { Buttons("save") },
            )
        }
        for (tag in listOf("title", "pinned", "save")) compose.onNodeWithTag(tag).assertIsDisplayed()
    }

    /** At a large font they step aside: `SearchDialogLargeFontTest`. */
    @Test
    fun `a search keeps title and buttons at a normal font`() {
        show {
            AlertDialog(
                onDismissRequest = {},
                title = { Text("Choose", Modifier.testTag("title")) },
                textScrolls = false,
                searching = true,
                text = { Text("What it found") },
                confirmButton = { Buttons("save") },
                dismissButton = { Buttons("cancel") },
            )
        }
        asksForPlace(covered = 200)
        compose.waitForIdle()
        for (tag in listOf("title", "save", "cancel")) compose.onNodeWithTag(tag).assertIsDisplayed()
    }

    @Test
    fun `a text that scrolls on its own scrolls with the dialog`() {
        show {
            AlertDialog(
                onDismissRequest = {},
                text = {
                    Column {
                        Column(Modifier.verticalScroll(rememberScrollState())) { repeat(40) { Text("Row $it") } }
                        LazyColumn(Modifier.heightIn(max = 100.dp)) { items(40) { Text("Entry $it") } }
                        Text("End", Modifier.testTag("end"))
                    }
                },
                confirmButton = { Buttons("save") },
            )
        }
        compose.onNodeWithTag("end").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("save").assertIsDisplayed()
    }

    @Test
    fun `a dialog that fits looks like Material's`() {
        var ours by mutableStateOf(false)
        val title = @Composable { Text("Delete this list?", Modifier.testTag("title")) }
        val text = @Composable { Text("Its climbs stay in the catalogue and in your logbook.", Modifier.testTag("text")) }
        show {
            if (ours) AlertDialog({}, { Buttons("save") }, title = title, text = text, dismissButton = { Buttons("cancel") })
            else MaterialAlertDialog({}, { Buttons("save") }, title = title, text = text, dismissButton = { Buttons("cancel") })
        }
        fun places() = listOf("title", "text", "save", "cancel").map { compose.onNodeWithTag(it).getBoundsInRoot() }
        val material = places()
        ours = true
        compose.waitForIdle()
        assertEquals(material, places())
    }

    /** Material's own dialog cuts a long text off and may leave its buttons behind the keyboard. */
    @Test
    fun `every dialog of the app is this one`() {
        val sources = File("src/main/java").walk().filter { it.extension == "kt" && it.name != "AlertDialog.kt" }.toList()
        val dialogs = sources.filter { Regex("""(?<!\w)AlertDialog\(""").containsMatchIn(it.readText()) }
        assertEquals("the sources were found", true, dialogs.size > 50)
        val others = dialogs.filter { file ->
            val source = file.readText()
            "material3.AlertDialog" in source ||
                ("import com.cruxcoach.android.ui.common.AlertDialog" !in source && "package com.cruxcoach.android.ui.common\n" !in source)
        }
        assertEquals("dialogs of Material's own", emptyList<String>(), others.map { it.name })
        val dates = sources.filter { it.name != "DatePickerDialog.kt" && Regex("""(?<!\w)DatePickerDialog\(""").containsMatchIn(it.readText()) }
        assertEquals("the date dialogs were found", true, dates.isNotEmpty())
        val otherDates = dates.filter { "import com.cruxcoach.android.ui.common.DatePickerDialog" !in it.readText() }
        assertEquals("date dialogs of Material's own", emptyList<String>(), otherDates.map { it.name })
    }
}
