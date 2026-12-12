package com.cruxcoach.android.communityclient

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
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
 * message the view model does not take keeps its text; the text outlives process death. Its kept
 * draft: shown at once, or once read if nothing was written; every change reported, none before;
 * never shown again once the user changed the field; a failed message still goes in after it.
 * Until the drafts were read the field takes nothing, and a failed message taken back waits. A
 * composer back with a field never written (back stack, process death) takes the draft as it is then.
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

    private val anna = MentionCandidate("a7".repeat(32), "Anna")

    /** The drafts as the screen hands them over: [kept] is what memory holds, [ready] once read. */
    private class Drafts(kept: ComposerDraft? = null, ready: Boolean = true, private val follows: Boolean = true) {
        var kept: ComposerDraft? = kept
        var ready by mutableStateOf(ready)
        val changes = mutableListOf<Pair<String, List<MentionCandidate>>>()
        val ui: ComposerDraftUi
            get() = ComposerDraftUi(ready, { kept }) { text, mentions ->
                changes += text to mentions
                if (follows) kept = ComposerDraft(text, mentions).takeIf { text.isNotBlank() }
            }
    }

    private fun composer(drafts: Drafts, restored: () -> RestoredDraft? = { null }, onSend: (String, List<MentionCandidate>) -> Boolean = { _, _ -> true }) =
        compose.setContent {
            CruxCoachTheme(DarkModeSetting.LIGHT) {
                Composer(hint = "Message", sending = false, error = null, onSend = onSend, mentionable = listOf(anna), restored = restored(), draft = drafts.ui)
            }
        }

    @Test
    fun theDraft_showsAtOnce_withItsMentions_andATakenSendClearsIt() {
        val drafts = Drafts(ComposerDraft("Hallo @Anna ", listOf(anna)))
        val sent = mutableListOf<Pair<String, List<MentionCandidate>>>()
        composer(drafts) { message, chosen -> sent += message to chosen; true }
        compose.onNodeWithTag("community_composer").assert(hasText("Hallo @Anna "))
        assertEquals(emptyList(), drafts.changes, "showing the draft reports nothing")

        compose.onNodeWithTag("community_send").performClick()
        assertEquals(listOf("Hallo @Anna" to listOf(anna)), sent, "its mentions went with it")
        assertEquals(listOf("" to emptyList<MentionCandidate>()), drafts.changes)
        compose.onNodeWithTag("community_composer").assert(!hasText("Hallo", substring = true))
    }

    @Test
    fun aRefusedSend_keepsTheDraft() {
        val drafts = Drafts(ComposerDraft("Hat jemand Chalk?"))
        composer(drafts) { _, _ -> false }
        compose.onNodeWithTag("community_send").performClick()
        compose.onNodeWithTag("community_composer").assert(hasText("Hat jemand Chalk?"))
        assertEquals(emptyList(), drafts.changes)
        assertEquals("Hat jemand Chalk?", drafts.kept?.text)
    }

    @Test
    fun everyChange_isReported_typingAndAPersonPicked() {
        val drafts = Drafts()
        composer(drafts)
        compose.waitForIdle()
        assertEquals(emptyList(), drafts.changes, "an empty field reports nothing as it shows")
        compose.onNodeWithTag("community_composer").performTextInput("Hi @An")
        assertEquals("Hi @An" to emptyList<MentionCandidate>(), drafts.changes.last())
        compose.onNodeWithText("@Anna").performClick()
        assertEquals("Hi @Anna " to listOf(anna), drafts.changes.last())
        compose.onNodeWithTag("community_composer").performTextClearance()
        assertEquals("", drafts.changes.last().first)
    }

    @Test
    fun aDraftReadLater_goesIn_onlyIfNothingWasWritten() {
        val late = Drafts(ComposerDraft("später gelesen"), ready = false)
        composer(late)
        compose.onNodeWithTag("community_composer").assert(!hasText("später", substring = true))
        late.ready = true
        compose.waitForIdle()
        compose.onNodeWithTag("community_composer").assert(hasText("später gelesen"))
        assertEquals(emptyList(), late.changes)
    }

    /**
     * Device round 3c, G3c-4: on a cold start the field showed before the drafts were read; what
     * was typed then replaced the stored draft for good. Now the field is there, read-only, until
     * they are; then the draft goes in, a message taken back after it, and typing after both.
     */
    @Test
    fun beforeTheDraftsAreRead_theFieldTakesNothing_thenShowsTheDraft_andTypingGoesAfterIt() {
        val late = Drafts(ComposerDraft("aus der Datei"), ready = false)
        var restored by mutableStateOf<RestoredDraft?>(null)
        composer(late, restored = { restored })
        val field = compose.onNodeWithTag("community_composer")
        field.assertIsDisplayed()
        field.assert(SemanticsMatcher.expectValue(SemanticsProperties.IsEditable, false))
        // A tap meanwhile focuses the field; the keyboard comes once it takes input.
        field.performClick()
        restored = RestoredDraft("local-1", "Zurück", emptyList())
        compose.waitForIdle()
        field.assert(!hasText("Zurück", substring = true))
        assertEquals(emptyList(), late.changes)

        late.ready = true
        compose.waitForIdle()
        field.assert(SemanticsMatcher.expectValue(SemanticsProperties.IsEditable, true))
        field.assertIsFocused()
        field.assert(hasText("aus der Datei\n\nZurück"))
        field.performTextInput(" und mehr")
        field.assert(hasText("aus der Datei\n\nZurück und mehr"))
        assertEquals("aus der Datei\n\nZurück und mehr", late.changes.last().first)
    }

    @Test
    fun aFailedMessageTakenBack_stillGoesInAfterTheDraft_andIsReported() {
        val drafts = Drafts(ComposerDraft("Erst"))
        var restored by mutableStateOf<RestoredDraft?>(null)
        composer(drafts, restored = { restored })
        restored = RestoredDraft("local-1", "Zurück @Anna", listOf(anna))
        compose.waitForIdle()
        compose.onNodeWithTag("community_composer").assert(hasText("Erst\n\nZurück @Anna"))
        assertEquals(listOf("Erst\n\nZurück @Anna" to listOf(anna)), drafts.changes)
    }

    /** The draft stays where memory has it (another screen of the room); the field the user emptied stays empty. */
    @Test
    fun theDraftDoesNotComeBack_afterTheUserClearedTheField_alsoAfterProcessDeath() {
        val drafts = Drafts(ComposerDraft("alt"), follows = false)
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            CruxCoachTheme(DarkModeSetting.LIGHT) { Composer(hint = "Message", sending = false, error = null, onSend = { _, _ -> true }, draft = drafts.ui) }
        }
        compose.onNodeWithTag("community_composer").assert(hasText("alt"))
        compose.onNodeWithTag("community_composer").performTextClearance()
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        compose.onNodeWithTag("community_composer").assert(!hasText("alt", substring = true))
    }

    @Test
    fun afterProcessDeath_theEditedTextStays_andTheOlderDraftDoesNotReplaceIt() {
        val drafts = Drafts(ComposerDraft("alt", listOf(anna)), follows = false)
        val sent = mutableListOf<List<MentionCandidate>>()
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            CruxCoachTheme(DarkModeSetting.LIGHT) {
                Composer(hint = "Message", sending = false, error = null, onSend = { _, chosen -> sent += chosen; true }, draft = drafts.ui)
            }
        }
        compose.onNodeWithTag("community_composer").performTextInput(" neu")
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        compose.onNodeWithTag("community_composer").assert(hasText("alt neu"))
        compose.onNodeWithTag("community_send").performClick()
        assertEquals(listOf(listOf(anna)), sent, "the draft's mentions were saved with the text")
    }

    /**
     * Review of round 3c: a composer back from the saved state with a field never written (the back
     * stack, process death) showed it empty while another screen of the room had kept a draft, and
     * the next key replaced that draft. It takes the draft as it is now; typing goes after it.
     */
    @Test
    fun aComposerBack_withAFieldNeverWritten_takesTheDraftKeptMeanwhile() {
        val drafts = Drafts()
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            CruxCoachTheme(DarkModeSetting.LIGHT) { Composer(hint = "Message", sending = false, error = null, onSend = { _, _ -> true }, draft = drafts.ui) }
        }
        compose.waitForIdle()
        drafts.kept = ComposerDraft("von Bildschirm 2")
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        val field = compose.onNodeWithTag("community_composer")
        field.assert(hasText("von Bildschirm 2"))
        assertEquals(emptyList(), drafts.changes, "showing the draft reports nothing")
        field.performTextInput(" und mehr")
        assertEquals("von Bildschirm 2 und mehr", drafts.changes.last().first)
    }

    /**
     * Review of round 3c: cold, the user left the room before the drafts were read (a thread, the
     * search) and came back after; the field never written takes the draft, not the next key.
     */
    @Test
    fun leftBeforeTheDraftsWereRead_andBackAfter_theDraftGoesIn() {
        val late = Drafts(ComposerDraft("aus der Datei"), ready = false)
        var shown by mutableStateOf(true)
        compose.setContent {
            val entries = rememberSaveableStateHolder()
            CruxCoachTheme(DarkModeSetting.LIGHT) {
                if (shown) {
                    entries.SaveableStateProvider("room") {
                        Composer(hint = "Message", sending = false, error = null, onSend = { _, _ -> true }, draft = late.ui)
                    }
                }
            }
        }
        compose.onNodeWithTag("community_composer").assert(SemanticsMatcher.expectValue(SemanticsProperties.IsEditable, false))
        shown = false
        compose.waitForIdle()
        late.ready = true
        compose.waitForIdle()
        shown = true
        compose.waitForIdle()
        val field = compose.onNodeWithTag("community_composer")
        field.assert(hasText("aus der Datei"))
        assertEquals(emptyList(), late.changes, "showing the draft reports nothing")
        field.performTextInput(" und mehr")
        assertEquals("aus der Datei und mehr", late.changes.last().first)
    }
}
