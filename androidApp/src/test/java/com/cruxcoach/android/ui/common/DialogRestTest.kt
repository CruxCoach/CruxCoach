package com.cruxcoach.android.ui.common

import android.app.Application
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.layout.layout
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.window.Dialog
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.util.concurrent.TimeUnit
import androidx.compose.material3.AlertDialog as MaterialAlertDialog

/** Temporary: a text field in a dialog keeps the layout pending under Robolectric. In which dialog, and is it a loop? */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "de-w360dp-h800dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DialogRestTest {
    @get:Rule val compose = createComposeRule()

    private var passes = 0

    private fun timeout(seconds: Long) {
        Class.forName("androidx.test.espresso.IdlingPolicies")
            .getMethod("setMasterPolicyTimeout", Long::class.javaPrimitiveType, TimeUnit::class.java).invoke(null, seconds, TimeUnit.SECONDS)
    }

    @Before fun shortTimeout() = timeout(8)
    @After fun usualTimeout() = timeout(60)

    /** Whether some view of the dialog waits for a layout its window does not know of. */
    private fun View.waits(): Boolean = isLayoutRequested || (this is ViewGroup && (0 until childCount).any { getChildAt(it).waits() })

    private fun assertRests(content: @Composable () -> Unit) {
        try {
            compose.setContent { MaterialTheme { content() } }
            compose.waitForIdle()
        } catch (e: Exception) {
            if (e.javaClass.simpleName != "AppNotIdleException") throw e
            val before = passes
            timeout(2)
            runCatching { compose.waitForIdle() }
            val more = passes - before
            val decor = ShadowDialog.getLatestDialog().window!!.decorView
            when {
                more > 20 -> throw IllegalStateException("measured $more times in 2 s", e)
                more > 0 -> throw IllegalArgumentException("measured $more times in 2 s", e)
                decor.isLayoutRequested -> throw UnsupportedOperationException("not measured, the window waits for its layout", e)
                decor.waits() -> throw IndexOutOfBoundsException("not measured, a view inside waits and the window does not know")
                else -> throw ArithmeticException("not measured, no view waits")
            }
        }
    }

    /** Counts how often its content is measured. */
    @Composable
    private fun Counted(content: @Composable () -> Unit) = Box(
        Modifier.layout { measurable, constraints ->
            passes++
            val placeable = measurable.measure(constraints)
            layout(placeable.width, placeable.height) { placeable.place(0, 0) }
        },
    ) { content() }

    @Composable private fun Field() = Counted { OutlinedTextField("", {}) }

    @Test fun `a field in no dialog`() = assertRests { Field() }

    @Test fun `b field in a bare dialog`() = assertRests { Dialog({}) { Field() } }

    @Test fun `c field in the Material dialog`() = assertRests { MaterialAlertDialog({}, {}, text = { Field() }) }

    @Test fun `d field in the shared dialog that scrolls`() = assertRests { AlertDialog({}, {}, text = { Field() }) }

    @Test fun `e field in the shared dialog that does not scroll`() = assertRests { AlertDialog({}, {}, text = { Field() }, textScrolls = false) }

    @Test fun `f the same with a title and a button`() =
        assertRests { AlertDialog({}, { Text("OK") }, title = { Text("Title") }, text = { Field() }, textScrolls = false) }

    @Test
    @Config(qualifiers = "de-w320dp-h400dp")
    fun `g the same on a small screen`() = assertRests { AlertDialog({}, {}, text = { Field() }, textScrolls = false) }

    @Test fun `h a field that takes no focus`() = assertRests {
        AlertDialog({}, {}, text = { Counted { OutlinedTextField("", {}, Modifier.focusProperties { canFocus = false }) } }, textScrolls = false)
    }

    @Test fun `i a plain field without decoration`() =
        assertRests { AlertDialog({}, {}, text = { Counted { BasicTextField("", {}) } }, textScrolls = false) }
}
