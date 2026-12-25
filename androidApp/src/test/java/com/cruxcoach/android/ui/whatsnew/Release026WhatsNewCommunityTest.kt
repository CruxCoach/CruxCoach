package com.cruxcoach.android.ui.whatsnew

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

/** The 0.2.6 dialog opens the community in one tap, and "OK" only closes it. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class Release026WhatsNewCommunityTest {
    @get:Rule val compose = createComposeRule()

    private val calls = mutableListOf<String>()

    private fun tap(button: String) {
        compose.setContent {
            MaterialTheme {
                Release026WhatsNewDialog(
                    onDismiss = { calls += "dismiss" },
                    onNavigateToCommunity = { calls += "community" },
                )
            }
        }
        compose.onNodeWithText(button).performClick()
        compose.waitForIdle()
    }

    /** Dismissed first: the dialog is marked as seen and does not lie over the community. */
    @Test fun `the community button closes the dialog and opens the community`() {
        tap("Open community")
        assertEquals(listOf("dismiss", "community"), calls)
    }

    @Test @Config(qualifiers = "de")
    fun `the German community button closes the dialog and opens the community`() {
        tap("Zur Community")
        assertEquals(listOf("dismiss", "community"), calls)
    }

    @Test fun `OK only closes the dialog`() {
        tap("OK")
        assertEquals(listOf("dismiss"), calls)
    }
}
