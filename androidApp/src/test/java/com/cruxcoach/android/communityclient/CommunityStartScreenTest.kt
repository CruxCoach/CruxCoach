package com.cruxcoach.android.communityclient

import android.app.Application
import android.content.ClipboardManager
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.cruxcoach.android.R
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The start screen and the account after the first device test: the key just brought in, "not a
 * member", "Join" and "Already a member?" always on screen, "Copy npub" and the info text. German
 * unless named; invented keys, no network.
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

    /** The info's last part names both buttons by their labels: either one is the first thing that sends. */
    private fun infoNamesBothButtons() {
        val last = app.getString(R.string.community_start_info).substringAfterLast("\n")
        assertTrue(app.getString(R.string.community_client_join) in last, last)
        assertTrue(app.getString(R.string.community_client_already_member) in last, last)
    }
}
