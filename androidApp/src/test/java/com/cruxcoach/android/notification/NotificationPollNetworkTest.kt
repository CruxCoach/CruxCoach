package com.cruxcoach.android.notification

import android.app.Application
import android.net.ConnectivityManager
import android.util.Log
import io.mockk.every
import io.mockk.mockk
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowNetworkInfo
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The poll's diagnostic line: how the run was started and what network the process sees. Under
 * Android's background block the app's NetworkInfo reads BLOCKED; its active network reads null,
 * unless a VPN covers the app.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class NotificationPollNetworkTest {

    private val cm: ConnectivityManager
        get() = RuntimeEnvironment.getApplication().getSystemService(ConnectivityManager::class.java)

    @Before
    fun setUp() {
        ShadowLog.clear()
        ShadowLog.stream = null
    }

    @Suppress("DEPRECATION")
    private fun blockedInfo(type: Int) = ShadowNetworkInfo.newInstance(
        android.net.NetworkInfo.DetailedState.BLOCKED,
        type,
        0,
        true,
        android.net.NetworkInfo.State.DISCONNECTED,
    )

    @Suppress("DEPRECATION")
    private fun blockNetwork() {
        shadowOf(cm).setDefaultNetworkActive(false)
        shadowOf(cm).setActiveNetworkInfo(blockedInfo(ConnectivityManager.TYPE_WIFI))
    }

    @Test
    fun `an active network reads ok`() {
        assertNotNull(cm.activeNetwork)
        assertEquals("ok", appNetwork(cm))
    }

    @Test
    fun `no active network with a blocked network info reads blocked`() {
        blockNetwork()
        assertNull(cm.activeNetwork)
        assertEquals("blocked", appNetwork(cm))
    }

    @Suppress("DEPRECATION")
    @Test
    fun `an active VPN network with a blocked network info reads blocked`() {
        // A VPN that covers the app is its active network even while the app is blocked.
        shadowOf(cm).setActiveNetworkInfo(blockedInfo(ConnectivityManager.TYPE_VPN))
        assertNotNull(cm.activeNetwork)
        assertEquals("blocked", appNetwork(cm))
    }

    @Test
    fun `no network at all reads none`() {
        shadowOf(cm).setDefaultNetworkActive(false)
        shadowOf(cm).setActiveNetworkInfo(null)
        assertEquals("none", appNetwork(cm))
        assertEquals("none", appNetwork(null))
    }

    @Suppress("DEPRECATION")
    @Test
    fun `a SecurityException reads ok`() {
        val denied = mockk<ConnectivityManager>()
        every { denied.activeNetworkInfo } throws SecurityException("no ACCESS_NETWORK_STATE")
        every { denied.activeNetwork } throws SecurityException("no ACCESS_NETWORK_STATE")
        assertEquals("ok", appNetwork(denied))
    }

    @Test
    fun `the poll line carries only path, net and attempt`() {
        NotificationPollWorker.logPollStart(cm.activeNetwork, cm, 0)
        blockNetwork()
        NotificationPollWorker.logPollStart(null, cm, 2)
        NotificationPollWorker.logPollStart(null, null, 1)

        val logs = ShadowLog.getLogsForTag("NotificationPollWorker")
        assertEquals(
            listOf(
                "event=notification_poll path=job net=ok attempt=0",
                "event=notification_poll path=app net=blocked attempt=2",
                "event=notification_poll path=app net=none attempt=1",
            ),
            logs.map { it.msg },
        )
        val line = Regex("""^event=notification_poll path=(job|app) net=(ok|blocked|none) attempt=\d+$""")
        for (log in logs) {
            assertEquals(Log.INFO, log.type)
            assertTrue(line.matches(log.msg), log.msg)
        }
    }
}
