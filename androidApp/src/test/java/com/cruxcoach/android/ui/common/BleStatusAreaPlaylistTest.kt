package com.cruxcoach.android.ui.common

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import com.cruxcoach.android.R
import com.cruxcoach.android.ble.BoardCleaningState
import com.cruxcoach.android.ble.QueueItem
import com.cruxcoach.android.data.BleShareManager
import com.cruxcoach.android.data.BleShareUiState
import com.cruxcoach.android.data.BoardMismatch
import com.cruxcoach.android.data.PlaylistPlaybackCoordinator
import com.cruxcoach.android.data.PlaylistPlaybackState
import com.cruxcoach.android.data.SessionGattBridge
import com.cruxcoach.android.data.SessionQueueManager
import com.cruxcoach.android.data.SessionQueueState
import com.cruxcoach.android.data.SessionRole
import com.cruxcoach.android.ui.board.BoardCleaningViewModel
import com.cruxcoach.android.ui.theme.CruxCoachTheme
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Under the banner of the own playlist, the area says when the wall shows something else. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "en-w360dp-h800dp-xhdpi")
class BleStatusAreaPlaylistTest {
    @get:Rule val compose = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication()

    private val shared = MutableStateFlow(BleShareUiState())
    private val queue = MutableStateFlow(
        SessionQueueState(
            role = SessionRole.HOST, isPlaylist = true, currentIndex = 0,
            queue = listOf(QueueItem("own", 40), QueueItem("next", 40)),
        ),
    )
    private val playback = MutableStateFlow(
        PlaylistPlaybackState(isActive = true, role = SessionRole.HOST, boardConnected = true),
    )

    private fun show() {
        val cleaning = mockk<BoardCleaningViewModel>(relaxed = true) {
            every { state } returns MutableStateFlow(BoardCleaningState())
        }
        // Without a default factory the view model comes from the store as it is, not from Hilt.
        val owner = object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() }
        ViewModelProvider(owner, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>) = cleaning as T
        })[BoardCleaningViewModel::class.java]
        val share = mockk<BleShareManager>(relaxed = true) { every { uiState } returns shared }
        val queues = mockk<SessionQueueManager>(relaxed = true) { every { state } returns queue }
        val bridge = mockk<SessionGattBridge>(relaxed = true) {
            every { pendingSuccessorJoin } returns MutableStateFlow(null)
        }
        val player = mockk<PlaylistPlaybackCoordinator>(relaxed = true) { every { state } returns playback }
        compose.setContent {
            CompositionLocalProvider(
                LocalViewModelStoreOwner provides owner,
                LocalBleShareManager provides share,
                LocalSessionQueueManager provides queues,
                LocalSessionGattBridge provides bridge,
                LocalPlaylistPlayback provides player,
            ) { CruxCoachTheme { BleStatusArea() } }
        }
        compose.waitForIdle()
    }

    private fun wallLine() = compose.onNodeWithTag("ble_wall_shows_instead", useUnmergedTree = true)

    @Test fun `while the playlist's climb is on the wall there is nothing to say`() {
        show()
        wallLine().assertDoesNotExist()
    }

    @Test fun `a climb another app lit is named, and only while it is on the wall`() {
        show()
        queue.value = queue.value.copy(externalBoardOverride = true)
        compose.waitForIdle()
        // Not recognised (yet): it still says that the wall shows something else.
        compose.onNodeWithText(app.getString(R.string.ble_external_board_override), useUnmergedTree = true).assertIsDisplayed()

        shared.value = BleShareUiState(boardShowsInstead = BoardMismatch("other", 45, "Drop Flop", "7c+"))
        compose.waitForIdle()
        compose.onNodeWithText(app.getString(R.string.ble_board_shows_instead, "Drop Flop"), useUnmergedTree = true).assertIsDisplayed()

        queue.value = queue.value.copy(externalBoardOverride = false)
        compose.waitForIdle()
        wallLine().assertDoesNotExist()
    }

    @Test fun `a climb too big for the board says why the wall shows another one`() {
        show()
        playback.value = playback.value.copy(currentClimbTooBig = true)
        compose.waitForIdle()
        compose.onNodeWithText(app.getString(R.string.ble_queue_too_big), useUnmergedTree = true).assertIsDisplayed()
    }
}
