package com.cruxcoach.android.ui.devcontact

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.whatsnew.Release025WhatsNewDialog
import com.cruxcoach.android.ui.whatsnew.WhatsNewItems
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/** The hint after a sent bug report or feature request: it leads to the in-app Community. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CommunityReportHintTest {
    @get:Rule val compose = createComposeRule()

    private val hint = "Follow your report and test the fix early in the community (Settings → Community)."

    /** What the hint did, in order: "back" when the form left, "community" when Community opened. */
    private val steps = mutableListOf<String>()
    private val sendSuccess = mutableStateOf<Boolean?>(null)
    private var offers = true
    private var consumed = 0
    private var hidden = 0
    private val backs get() = steps.count { it == "back" }

    private fun renderForm(hideForGood: suspend () -> Unit = { hidden++ }): StateRestorationTester {
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            MaterialTheme {
                ReportSentHandler(
                    sendSuccess = sendSuccess.value,
                    sentTitle = "Bug report sent",
                    hintText = hint,
                    offersCommunity = { offers },
                    hideForGood = hideForGood,
                    onResultConsumed = { consumed++; sendSuccess.value = null },
                    onNavigateBack = { steps += "back" },
                    onOpenCommunity = { steps += "community" },
                )
            }
        }
        return restoration
    }

    private fun send() {
        compose.runOnIdle { sendSuccess.value = true }
        compose.waitForIdle()
    }

    @Test fun `both hints point to Community in the app, never to the Buzz app`() {
        val app = RuntimeEnvironment.getApplication()
        for (id in listOf(R.string.community_report_hint, R.string.community_report_hint_feature)) {
            val text = app.getString(id)
            // The arrow stays with the word before it, never starting a line.
            assertTrue(text, text.contains("Settings\u00A0→ Community"))
            assertFalse(text, text.contains("Buzz"))
        }
    }

    @Config(qualifiers = "de")
    @Test fun `the hint reads in German and names the way in the app`() {
        val app = RuntimeEnvironment.getApplication()
        for (id in listOf(R.string.community_report_hint, R.string.community_report_hint_feature)) {
            val text = app.getString(id)
            assertTrue(text, text.contains("Einstellungen\u00A0→ Community"))
            assertFalse(text, text.contains("Buzz"))
        }
        compose.setContent {
            MaterialTheme {
                CommunityReportHintDialog(
                    title = "Fehlerbericht gesendet",
                    text = app.getString(R.string.community_report_hint),
                    onJoin = {}, onAlreadyMember = {}, onClose = {},
                )
            }
        }
        compose.onNodeWithText("Beitreten").assertIsDisplayed()
        compose.onNodeWithText("Bereits Mitglied").assertIsDisplayed()
        compose.onNodeWithText("Später").assertIsDisplayed()
    }

    @Test fun `the hint text scrolls when the dialog fills the screen`() {
        compose.setContent {
            MaterialTheme {
                CommunityReportHintDialog(
                    title = "Bug report sent", text = hint,
                    onJoin = {}, onAlreadyMember = {}, onClose = {},
                )
            }
        }
        compose.onNode(hasText(hint) and hasScrollAction()).assertExists()
    }

    @Test fun `a sent report shows the hint instead of leaving, and the hint survives recreation`() {
        val restoration = renderForm()
        send()
        compose.onNodeWithText("Bug report sent").assertIsDisplayed()
        compose.onNodeWithText(hint).assertIsDisplayed()
        compose.onNodeWithText("Not now").assertIsDisplayed()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("community_report_hint").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(1, consumed)
            assertEquals(emptyList<String>(), steps)
        }
    }

    @Test fun `closing hides the hint for this report only and leaves once`() {
        renderForm()
        send()
        compose.onNodeWithTag("community_report_hint_close").performClick()
        compose.onNodeWithTag("community_report_hint").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(listOf("back"), steps)
            assertEquals(0, hidden)
        }
    }

    @Test fun `join leaves the form, then opens Community in the app`() {
        renderForm()
        send()
        compose.onNodeWithTag("community_report_hint_join").performClick()
        compose.onNodeWithTag("community_report_hint").assertDoesNotExist()
        compose.runOnIdle {
            // The form goes first, so back from Community returns to where the report was started.
            assertEquals(listOf("back", "community"), steps)
            assertEquals(0, hidden)
            assertEquals(null, ShadowToast.getTextOfLatestToast())
        }
    }

    @Test fun `already a member is stored before the form leaves`() {
        val stored = CompletableDeferred<Unit>()
        renderForm(hideForGood = { hidden++; stored.await() })
        send()
        compose.onNodeWithTag("community_report_hint_member").performClick()
        compose.onNodeWithTag("community_report_hint").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(1, hidden)
            assertEquals(0, backs)
            stored.complete(Unit)
        }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(listOf("back"), steps) }
    }

    @Test fun `a member gets the toast and the way back as before`() {
        offers = false
        renderForm()
        send()
        compose.onNodeWithTag("community_report_hint").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(listOf("back"), steps)
            assertEquals("Bug report sent", ShadowToast.getTextOfLatestToast())
        }
    }

    @Test fun `a failed send stays on the form without the hint`() {
        renderForm()
        compose.runOnIdle { sendSuccess.value = false }
        compose.waitForIdle()
        compose.onNodeWithTag("community_report_hint").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(0, backs)
            assertEquals(1, consumed)
        }
    }

    @Test fun `the 0_2_5 what's new carries the community line and is registered for the upgrade`() {
        compose.setContent { MaterialTheme { Release025WhatsNewDialog(onDismiss = {}) } }
        compose.onNodeWithText("New in 0.2.5").assertIsDisplayed()
        // One line of several: the 0.2.5 dialog collects a line per feature. It names Settings →
        // Community, which now opens the community in the app.
        compose.onNodeWithText(
            "• Community on Buzz\u00A0– talk to the developers and test new builds first (Settings → Community).",
            substring = true,
        ).assertIsDisplayed()
        assertTrue(WhatsNewItems.RELEASE_025 in WhatsNewItems.registry)
    }
}
