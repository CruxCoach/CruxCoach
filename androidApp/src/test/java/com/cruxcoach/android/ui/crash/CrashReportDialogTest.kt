package com.cruxcoach.android.ui.crash

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** "Dismiss" deletes the saved report, so only the user's "No, thanks" may lead there. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "en")
class CrashReportDialogTest {
    @get:Rule val compose = createComposeRule()

    private val results = mutableListOf<Boolean>()
    private var deleted = 0

    private fun show(onSend: suspend () -> Boolean) = compose.setContent {
        MaterialTheme {
            CrashReportDialog(
                reportText = "stack", onSend = onSend, onDismiss = { deleted++ },
                onSendResult = { results += it }, onRememberChoice = {},
            )
        }
    }

    @Test fun `a report that could not be sent is kept for the next launch`() {
        show { false }
        compose.onNodeWithText("Send").performClick()
        compose.waitForIdle()
        assertEquals(listOf(false), results)
        assertEquals("the saved report", 0, deleted)
    }

    @Test fun `an error while sending counts as not sent`() {
        show { error("no signer") }
        compose.onNodeWithText("Send").performClick()
        compose.waitForIdle()
        assertEquals(listOf(false), results)
        assertEquals(0, deleted)
    }

    @Test fun `no thanks deletes the report`() {
        show { true }
        compose.onNodeWithText("No, thanks").performClick()
        compose.waitForIdle()
        assertEquals(1, deleted)
        assertEquals(emptyList<Boolean>(), results)
    }
}
