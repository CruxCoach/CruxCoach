package com.cruxcoach.android.ble

import android.app.Application
import android.os.Looper
import com.cruxcoach.android.R
import com.cruxcoach.domain.board.BoardBrand
import java.time.Duration
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The watchdog lets a dead link go, but does not cut a connect attempt short. No radio is claimed. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
class BoardLinkWatchdogTest {
    private val connection = BoardBleConnection(RuntimeEnvironment.getApplication())
    private val board = DiscoveredBoard("Tension Board", "", 3, "00:11:22:33:44:55", -50, BoardBrand.TENSION)

    private fun pass(seconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))

    private fun field(name: String) = BoardBleConnection::class.java.getDeclaredField(name).apply { isAccessible = true }

    @Test fun `a board that does not answer gets both attempts, then a reason`() {
        connection.connect(board, maxAttempts = 2)
        // The second attempt runs from about 12 s to 22 s; the watchdog would strike at 16 s.
        pass(20)
        assertEquals(ConnectionState.CONNECTING, connection.connectionState.value)
        assertNull(connection.connectFailureReason.value)
        pass(5)
        assertEquals(ConnectionState.DISCONNECTED, connection.connectionState.value)
        assertEquals(R.string.board_ble_connect_failed_hint, connection.connectFailureReason.value)
    }

    @Test fun `a link the system no longer knows is still let go`() {
        field("currentBoard").set(connection, board)
        @Suppress("UNCHECKED_CAST")
        (field("_connectionState").get(connection) as MutableStateFlow<ConnectionState>).value = ConnectionState.CONNECTED
        pass(10)
        assertEquals("one miss is not enough", ConnectionState.CONNECTED, connection.connectionState.value)
        pass(10)
        assertEquals(ConnectionState.DISCONNECTED, connection.connectionState.value)
    }
}
