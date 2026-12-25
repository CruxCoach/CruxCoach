package com.cruxcoach.android.communityclient

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.cruxcoach.communityclient.ChannelType
import com.cruxcoach.communityclient.CommunityChannel
import com.cruxcoach.communityclient.RoomListItem
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

/**
 * Where the user chooses what notifies: the bell chip under a room's title and the bell in a
 * thread's app bar, in German. Invented names only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "de")
class CommunityNotifyLevelUiTest {
    @get:Rule val compose = createComposeRule()

    private val room = RoomListItem(
        CommunityChannel(
            id = "general", name = "allgemein", type = ChannelType.STREAM, about = "", topic = null, isPrivate = false, isHidden = false,
            isArchived = false, joinRole = null, labels = emptyList(), creator = null, createdAt = null, revisionAt = 1,
        ),
        isMember = true,
        lastActivityAt = null,
    )

    private fun screen(level: RoomNotifyLevel?) =
        RoomScreenState(channelId = "general", room = room, header = RoomHeader(name = "allgemein"), loading = false, notifyLevel = level)

    /** The chip says the room's level, opens the three levels with that one ticked, and a tap chooses another. */
    @Test
    fun theRoomsChip_saysTheLevel_andATapChoosesAnother() {
        var picked: RoomNotifyLevel? = null
        var level by mutableStateOf(RoomNotifyLevel.MENTIONS)
        compose.setContent {
            MaterialTheme { CommunityRoomContent(screen(level), RoomActions(onNotifyLevel = { picked = it; level = it })) }
        }
        compose.onNodeWithTag("community_chip_notify").assertIsDisplayed()
            .assert(hasContentDescription("Benachrichtigungen: Erwähnungen und Antworten"))
            .performClick()
        compose.onNodeWithTag("community_menu_notify_mentions").assertIsSelected()
        compose.onNodeWithTag("community_menu_notify_all").performClick()
        assertEquals(RoomNotifyLevel.ALL, picked)
        compose.onNodeWithTag("community_notify_menu").assertDoesNotExist()
        compose.onNodeWithTag("community_chip_notify").assert(hasContentDescription("Benachrichtigungen: Alle Nachrichten"))
    }

    /** No chip where there is no choice (a room the user is not in, a DM). */
    @Test
    fun withoutALevel_thereIsNoChip() {
        compose.setContent { MaterialTheme { CommunityRoomContent(screen(null), RoomActions()) } }
        compose.onNodeWithTag("community_room_title").assertIsDisplayed()
        compose.onNodeWithTag("community_chip_notify").assertDoesNotExist()
    }

    /** The bell says whether the user follows the thread, a tap asks for the other, and without a choice there is none. */
    @Test
    fun theThreadsBell_saysWhetherTheUserFollows_andATapAsksForTheOther() {
        var asked: Boolean? = null
        var following: Boolean? by mutableStateOf(true)
        compose.setContent {
            MaterialTheme {
                CommunityThreadContent(
                    ThreadScreenState(screen(null), "ab".repeat(32), isTopic = false, following = following),
                    RoomActions(onFollowThread = { asked = it; following = it }),
                )
            }
        }
        compose.onNodeWithTag("community_thread_follow").assertIsDisplayed().assertIsOn().assert(hasContentDescription("Folgen")).performClick()
        assertEquals(false, asked)
        compose.onNodeWithTag("community_thread_follow").assertIsOff().performClick()
        assertEquals(true, asked)
        compose.runOnIdle { following = null }
        compose.onNodeWithTag("community_thread_follow").assertDoesNotExist()
    }
}
