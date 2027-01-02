package com.cruxcoach.android.ui.board

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.cruxcoach.android.R
import com.cruxcoach.android.ble.DiscoveredBoard
import com.cruxcoach.android.data.CruxRelayManager
import com.cruxcoach.android.data.CruxRelayState
import com.cruxcoach.android.fakes.createTestUserPreferences
import com.cruxcoach.android.ui.common.effectsOnTestThread
import com.cruxcoach.domain.board.BoardBrand
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "de")
class RelaySharingSectionTest {
    @get:Rule val compose = createComposeRule(effectsOnTestThread())

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val preferences = createTestUserPreferences(scope)
    private val relay = mockk<CruxRelayManager>(relaxed = true)

    @After fun tearDown() {
        scope.cancel()
    }

    @Test fun `before the first share the switch is off and the card shows the disclosure`() {
        // A fresh install: neither relay_disclosure_seen nor relay_manual_start_v022 is stored.
        render()

        compose.onNodeWithTag("relay_share_switch").assertIsOff()
        compose.onNodeWithText(string(R.string.relay_disclosure_text)).assertIsDisplayed()
        compose.onNodeWithText(string(R.string.relay_status_waiting)).assertDoesNotExist()

        compose.onNodeWithTag("relay_share_switch").performClick()
        verify(exactly = 1) { relay.setSharingEnabled(true) }
    }

    @Test fun `after the first share the switch is on and waits for the board`() {
        // What switching it on stores (CruxRelayManager.setSharingEnabled).
        runBlocking {
            preferences.setRelayDisclosureSeen()
            preferences.setRelayManualStart(false)
        }
        render()

        compose.onNodeWithTag("relay_share_switch").assertIsOn()
        compose.onNodeWithText(string(R.string.relay_status_waiting)).assertIsDisplayed()
    }

    @Test fun `after a stop from the notification the card says the next connection shares and offers share again`() {
        runBlocking {
            preferences.setRelayDisclosureSeen()
            preferences.setRelayManualStart(false)
        }
        render(CruxRelayState(stoppedForConnection = true))

        compose.onNodeWithTag("relay_share_switch").assertIsOn()
        compose.onNodeWithText(string(R.string.relay_status_stopped_for_car)).assertIsDisplayed()
        compose.onNodeWithText(string(R.string.relay_status_waiting)).assertDoesNotExist()
        compose.onNodeWithTag("relay_share_again").performClick()
        verify(exactly = 1) { relay.requestEnable() }
    }

    private fun render(state: CruxRelayState = CruxRelayState()) {
        // The card gets the stored answers as state flows, read before it starts. With the DataStore flows
        // themselves every collector read on an IO thread of its own, and the switch combines manualStart with a
        // second read of disclosureSeen: waiting until each flow was read once could still assert on the
        // switch's "not read yet" off (CI 2026-12-12, assertIsOn). State flows reach the card on the test's
        // thread with its first frame, and waitForIdle runs that frame and the recomposition.
        val (seen, manualStart) = runBlocking {
            preferences.relayDisclosureSeen.first() to preferences.relayManualStart.first()
        }
        every { relay.state } returns MutableStateFlow(state)
        every { relay.disclosureSeen } returns MutableStateFlow(seen)
        every { relay.manualStart } returns MutableStateFlow(manualStart)
        compose.setContent {
            MaterialTheme { RelaySharingSection(singleConnectBoard(), RelayShareViewModel(relay)) }
        }
        compose.waitForIdle()
    }

    private fun singleConnectBoard() = DiscoveredBoard(
        displayName = "Kilter Board",
        serial = "123",
        apiLevel = 3,
        address = "00:11:22:33:44:55",
        rssi = -40,
        boardBrand = BoardBrand.KILTER,
        advertisesWhileConnected = false,
    )

    private fun string(id: Int) = RuntimeEnvironment.getApplication().getString(id)
}
