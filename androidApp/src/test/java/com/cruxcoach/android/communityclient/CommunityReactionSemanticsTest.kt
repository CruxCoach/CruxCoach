package com.cruxcoach.android.communityclient

import android.app.Application
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.cruxcoach.android.data.DarkModeSetting
import com.cruxcoach.android.ui.theme.CruxCoachTheme
import com.cruxcoach.communityclient.CommunityMessage
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The user's own reaction shows by colour and border; a screen reader must hear it too, or a
 * double tap silently takes the reaction back (slice 2's FilterChips said so, 6b's chips must).
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CommunityReactionSemanticsTest {
    @get:Rule
    val compose = createComposeRule()

    private val me = "b0".repeat(32)
    private val lena = "d3".repeat(32)
    private val message = CommunityMessage(
        "1".padStart(64, '0'), "room", lena, 1_000, 9, "Hallo", thread = null, isBroadcast = false, mentions = emptyList(),
        reactions = mapOf("👍" to setOf(me, lena), "🔥" to setOf(lena)),
    )

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) =
        compose.setContent { CruxCoachTheme(DarkModeSetting.LIGHT) { content() } }

    @Test
    fun underAMessage_theUsersOwnReactionIsChecked() {
        show { ReactionChips(message, me, onToggle = {}, onShowReactors = {}) }
        val chips = compose.onAllNodesWithTag("community_reaction_chip")
        chips[0].assertIsOn()
        chips[1].assertIsOff()
    }

    @Test
    fun manyKindsOfReaction_areAFewChips_andOneForTheRest() {
        val kinds = (0 until 500).associate { ":e$it:" to if (it < 20) setOf(lena, "c1".repeat(32)) else setOf(lena) } + (":mine:" to setOf(me))
        var opened: String? = null
        show { ReactionChips(message.copy(reactions = kinds), me, onToggle = {}, onShowReactors = { opened = it }) }
        compose.onAllNodesWithTag("community_reaction_chip").assertCountEquals(MAX_REACTION_CHIPS)
        compose.onNodeWithText(":mine: 1").assertIsOn()
        compose.onNodeWithText("+${kinds.size - MAX_REACTION_CHIPS}").performClick()
        compose.runOnIdle { assertEquals(":e0:", opened) }
    }

    @Test
    fun theQuickReactions_markTheUsersOwn() {
        show { QuickReactions(mine = setOf(QUICK_REACTIONS[0]), onReact = {}) }
        compose.onNodeWithContentDescription(QUICK_REACTIONS[0]).assertIsSelected()
        compose.onNodeWithContentDescription(QUICK_REACTIONS[1]).assertIsNotSelected()
    }

    @Test
    fun whoReacted_saysWhichEmojiIsChosen() {
        show { WhoReactedSheet(message, "🔥", RoomPeople(), me, onDismiss = {}) }
        compose.waitForIdle()
        val chips = compose.onAllNodesWithTag("community_reaction_chip")
        chips[0].assertIsNotSelected()
        chips[1].assertIsSelected()
    }
}
