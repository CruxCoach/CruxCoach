package com.cruxcoach.android.ui.board

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.cruxcoach.android.R
import com.cruxcoach.android.ble.DiscoveredBoard
import com.cruxcoach.android.data.CruxRelayManager
import com.cruxcoach.android.data.CruxRelayState
import com.cruxcoach.android.ui.common.effectsOnTestThread
import com.cruxcoach.domain.board.BoardBrand
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class RelaySharingOwnNameTest {
    @get:Rule val compose = createComposeRule(effectsOnTestThread())

    @Test fun `the card says the climber's name, the advertised name stays the Bluetooth name`() {
        val relay = mockk<CruxRelayManager>(relaxed = true)
        every { relay.state } returns MutableStateFlow(
            CruxRelayState(enabled = true, clientCount = 1, advertisedName = "Kilter Board@3", boardName = "Kilter Board #123"),
        )
        every { relay.disclosureSeen } returns MutableStateFlow(true)
        every { relay.manualStart } returns MutableStateFlow(false)
        val board = DiscoveredBoard(
            "Kilter Board", "123", 3, "00:11:22:33:44:55", -50, BoardBrand.KILTER, advertisesWhileConnected = false,
        )
        compose.setContent {
            MaterialTheme { RelaySharingSection(board, RelayShareViewModel(relay), ownName = "Cave") }
        }
        val app = RuntimeEnvironment.getApplication()
        compose.onNodeWithText(app.getString(R.string.relay_chip_text, isolated("Cave"), 1)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.relay_advertised_as, "Kilter Board@3")).assertIsDisplayed()
    }
}
