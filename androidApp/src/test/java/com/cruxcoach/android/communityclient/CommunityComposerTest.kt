package com.cruxcoach.android.communityclient

import android.app.Application
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.cruxcoach.android.data.DarkModeSetting
import com.cruxcoach.android.ui.theme.CruxCoachTheme
import com.cruxcoach.communityclient.MentionCandidate
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

/**
 * The composer's Send: the field empties on the tap, once, and keeps what is written after it; a
 * message the view model does not take keeps its text; the text outlives process death.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "en")
class CommunityComposerTest {
    @get:Rule
    val compose = createComposeRule()

    private val text = "Hat jemand Chalk übrig?"

    private fun composer(onSend: (String, List<MentionCandidate>) -> Boolean) = compose.setContent {
        CruxCoachTheme(DarkModeSetting.LIGHT) { Composer(hint = "Message", sending = false, error = null, onSend = onSend) }
    }

    /**
     * Device test: the field emptied only when the sent message came back through the screen's
     * state, so a second tap in between sent the text again, and what was typed right after Send
     * went with the late clearing.
     */
    @Test
    fun send_emptiesTheFieldOnTheTap_aSecondTapSendsNothing_andWhatFollowsStays() {
        val sent = mutableListOf<String>()
        composer { message, _ -> sent += message; true }
        compose.onNodeWithTag("community_composer").performTextInput(text)
        compose.onNodeWithTag("community_send").performClick()
        compose.onNodeWithTag("community_composer").assert(!hasText("Chalk", substring = true))
        compose.onNodeWithTag("community_send").performClick()
        assertEquals(listOf(text), sent)

        compose.onNodeWithTag("community_composer").performTextInput("Danke!")
        compose.waitForIdle()
        compose.onNodeWithTag("community_composer").assert(hasText("Danke!"))
    }

    /** A message the view model does not take (more attachments than one takes, no community) keeps its text. */
    @Test
    fun aMessageNotTaken_keepsItsText() {
        var tries = 0
        composer { _, _ -> tries++; false }
        compose.onNodeWithTag("community_composer").performTextInput(text)
        compose.onNodeWithTag("community_send").performClick()
        compose.onNodeWithTag("community_composer").assert(hasText(text))
        assertEquals(1, tries)
    }

    /** After process death the text is still there, and Send empties the field as before. */
    @Test
    fun afterProcessDeath_theTextIsStillThere() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            CruxCoachTheme(DarkModeSetting.LIGHT) { Composer(hint = "Message", sending = false, error = null, onSend = { _, _ -> true }) }
        }
        compose.onNodeWithTag("community_composer").performTextInput(text)
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("community_composer").assert(hasText(text))
        compose.onNodeWithTag("community_send").performClick()
        compose.onNodeWithTag("community_composer").assert(!hasText(text, substring = true))
    }
}
