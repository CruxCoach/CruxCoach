package com.cruxcoach.android.ui.devcontact

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A reply in a bug or feature thread that no relay has yet says so, as it does in the chat. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "en")
class ThreadQueuedMarkTest {
    @get:Rule val compose = createComposeRule()

    private fun reply(queued: Boolean) = UiMessage(
        id = "1", content = "It happens again", subject = null, isSent = true, timestamp = 1_800_000_000_000L,
        isRead = true, replyToId = "0", type = "bug", isQueued = queued, isDelivered = !queued,
    )

    @Test fun `a waiting reply says that it is being sent`() {
        compose.setContent { MaterialTheme { ThreadBubble(reply(queued = true)) } }
        compose.onNodeWithText("Sending…").assertIsDisplayed()
    }

    @Test fun `a delivered reply shows its time`() {
        compose.setContent { MaterialTheme { ThreadBubble(reply(queued = false)) } }
        compose.onNodeWithText("Sending…").assertDoesNotExist()
    }
}
