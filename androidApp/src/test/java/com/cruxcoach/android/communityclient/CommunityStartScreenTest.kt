package com.cruxcoach.android.communityclient

import android.app.Application
import android.content.ClipboardManager
import android.view.View
import android.view.WindowManager
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import com.cruxcoach.android.R
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The start screen and the account after the first device test: the key just brought in, "not a
 * member", "Join" and "Already a member?" always on screen, the password's Done in the import
 * dialog, "Copy npub" and the info text. German unless named; invented keys, no network.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "de")
class CommunityStartScreenTest {
    @get:Rule val compose = createComposeRule()

    private val me = "b0".repeat(32)
    private val app get() = RuntimeEnvironment.getApplication()

    /** Device test picture 08: an invite link waiting, a key brought in that the relay does not know, an earlier key to try. */
    private val afterImport = CommunityHomeState(
        enabled = true, hasInvite = true, refusedProbe = true, earlierKeys = 1, account = AccountEdit(importedCount = 1, importedKey = me),
    )

    private fun start(state: CommunityHomeState, actions: StartActions = StartActions()) =
        compose.setContent { MaterialTheme { CommunityStartScreen(state, actions) } }

    @Test
    fun afterAnImport_theKeyIsConfirmed_andTheLineSaysNotAMember() {
        var state by mutableStateOf(afterImport)
        compose.setContent { MaterialTheme { CommunityStartScreen(state, StartActions()) } }
        compose.onNodeWithTag("community_key_imported").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Schlüssel übernommen", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText(shortNpubOf(me), useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Kein Mitglied.", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        compose.onAllNodes(hasText("mehr", substring = true), useUnmergedTree = true).assertCountEquals(0)
        // The line keeps both its fixes.
        compose.onNodeWithText(app.getString(R.string.community_account_member_import), useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.community_account_try_earlier), useUnmergedTree = true).performScrollTo().assertIsDisplayed()

        // Joined or another key: the confirmation goes.
        state = afterImport.copy(account = AccountEdit(importedCount = 1))
        compose.onNodeWithTag("community_key_imported").assertDoesNotExist()
    }

    /** The smallest width and twice the font, with both chips and the line with its two fixes: the bar still shows all of it. */
    @Test
    @Config(qualifiers = "de-w320dp-h640dp", fontScale = 2.0f)
    fun joinAndAlreadyMember_stayOnScreen_atTheSmallestWidthAndLargestFont() {
        var joins = 0
        start(afterImport, StartActions(onJoin = { joins++ }))
        compose.onNodeWithTag("community_start_visible", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("community_already_member").assertIsDisplayed()
        compose.onNodeWithTag("community_join").assertIsDisplayed().performClick()
        assertEquals(1, joins)
        // The rest scrolls above the bar.
        compose.onNodeWithTag("community_key_imported").performScrollTo().assertIsDisplayed()
    }

    /**
     * At the smallest width and twice the font the key takes a second line rather than losing its
     * end (its 19 characters need more than the chip's 246 dp there), the part people compare with
     * the Buzz app.
     */
    @Test
    @Config(qualifiers = "de-w320dp-h640dp", fontScale = 2.0f)
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theKeyBroughtIn_keepsItsEnd_atTheSmallestWidthAndLargestFont() {
        start(afterImport)
        val key = compose.onNodeWithText(shortNpubOf(me), useUnmergedTree = true).performScrollTo().assertIsDisplayed().fetchSemanticsNode()
        val layouts = mutableListOf<TextLayoutResult>()
        key.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        val layout = layouts.single()
        assertFalse(layout.hasVisualOverflow, "the key is cut (${layout.lineCount} lines)")
    }

    /** The password's Done takes the key as „Übernehmen“ does, and nothing while that button is off. */
    @Test
    fun thePasswordsDone_takesTheKey_likeTheButton() {
        val taken = mutableListOf<Pair<String, String?>>()
        start(afterImport, StartActions(onImport = { key, password -> taken += key to password }))
        compose.onNodeWithTag("community_already_member").performClick()
        compose.onNodeWithTag("community_account_import_field").performTextInput("ncryptsec1made-up")
        compose.onNodeWithTag("community_account_import_password").performClick().performImeAction()
        assertEquals(emptyList(), taken, "no password yet")

        compose.onNodeWithTag("community_account_import_password").performTextInput("made-up-password")
        compose.onNodeWithTag("community_account_import_password").performImeAction()
        assertEquals(listOf<Pair<String, String?>>("ncryptsec1made-up" to "made-up-password"), taken)
    }

    /** The dialog's window shrinks above the keyboard (the fields scroll), so „Abbrechen“ and „Übernehmen“ stay reachable. */
    @Test
    fun theImportDialog_makesRoomForTheKeyboard() {
        start(afterImport)
        compose.onNodeWithTag("community_already_member").performClick()
        compose.onNodeWithTag("community_account_import_field").assertIsDisplayed()
        compose.runOnIdle {
            @Suppress("DEPRECATION")
            assertEquals(listOf(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE), dialogWindows().map { it.softInputMode and WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST })
        }
    }

    /** Next to the npub: „npub kopieren“, and it copies the npub (public), nothing else. */
    @Test
    fun theButtonNextToTheNpub_saysNpub_andCopiesIt() {
        val npub = "npub1kq2w9x7v3m8s4h6j0t5c2n9r7y4u1e3a8d6f0g2l5p9z7b4x2qy7r3k"
        val state = CommunityAccountState(npub = npub, pubkey = me, myName = "Kai Weber", role = "member", hasOwnKey = true)
        compose.setContent { MaterialTheme { CommunityAccountScreen(state, AccountActions(), startAdvanced = true) } }
        compose.onNodeWithTag("community_copy_npub").performScrollTo().assertTextEquals("npub kopieren").performClick()
        compose.onAllNodesWithText("Schlüssel kopieren").assertCountEquals(0)
        val clip = app.getSystemService(ClipboardManager::class.java).primaryClip
        assertEquals(npub, clip?.getItemAt(0)?.text?.toString())
    }

    @Test
    fun theInfo_saysNothingIsSent_beforeJoinOrAlreadyAMember() = infoNamesBothButtons()

    @Test
    @Config(qualifiers = "en")
    fun theInfo_saysNothingIsSent_beforeJoinOrAlreadyAMember_english() {
        infoNamesBothButtons()
        assertEquals("Copy npub", app.getString(R.string.community_client_copy_key))
        assertEquals("Not a member.", app.getString(R.string.community_start_not_member))
    }

    /** The info says when notifications contact the server: while open, after leaving, then every 15 minutes. */
    @Test
    fun theInfo_saysWhenNotificationsContactTheServer() {
        val info = app.getString(R.string.community_start_info)
        for (part in listOf("solange CruxCoach offen ist", "1, 3 und 8 Minuten nach dem Verlassen", "alle 15 Minuten", "signiert")) {
            assertTrue(part in info, part)
        }
    }

    @Test
    @Config(qualifiers = "en")
    fun theInfo_saysWhenNotificationsContactTheServer_english() {
        val info = app.getString(R.string.community_start_info)
        for (part in listOf("while CruxCoach is open", "1, 3 and 8 minutes after you leave it", "every 15 minutes", "signed")) {
            assertTrue(part in info, part)
        }
    }

    /** The info's last part names both buttons by their labels: either one is the first thing that sends. */
    private fun infoNamesBothButtons() {
        val last = app.getString(R.string.community_start_info).substringAfterLast("\n")
        assertTrue(app.getString(R.string.community_client_join) in last, last)
        assertTrue(app.getString(R.string.community_client_already_member) in last, last)
    }

    /** The layout of every dialog window on screen (an activity's own window is of another type). */
    @Suppress("UNCHECKED_CAST")
    private fun dialogWindows(): List<WindowManager.LayoutParams> {
        val global = Class.forName("android.view.WindowManagerGlobal")
        val instance = global.getMethod("getInstance").invoke(null)
        val views = global.getDeclaredField("mViews").apply { isAccessible = true }.get(instance) as List<View>
        return views.mapNotNull { it.layoutParams as? WindowManager.LayoutParams }.filter { it.type == WindowManager.LayoutParams.TYPE_APPLICATION }
    }
}
