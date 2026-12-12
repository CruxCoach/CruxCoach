package com.cruxcoach.android.communityclient

import org.junit.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A session started only for notifications signs in again on a return only while they may come;
 * one a screen asked for resumes as always.
 */
class CommunitySessionUseTest {
    private var mayNotify = true
    private val use = CommunitySessionUse { mayNotify }

    @Test
    fun startedForNotifications_staysPausedOnReturn_onceTheyMayNotCome() {
        assertFalse(use.forNotifications(created = true))
        assertTrue(use.onReturn())

        // Turned off, blocked in the system settings, Amber, or the key refused.
        mayNotify = false
        assertFalse(use.onReturn(), "no sign-in for nothing")
        assertFalse(use.onReturn())

        // Allowed again: the next sign-in for notifications resumes it.
        mayNotify = true
        assertTrue(use.forNotifications(created = false))
        assertFalse(use.forNotifications(created = false), "once")
    }

    @Test
    fun aScreenAskingForIt_makesItTheAppsAgain_andResumesWhatAReturnHeldBack() {
        use.forNotifications(created = true)
        mayNotify = false
        assertFalse(use.onReturn())

        assertTrue(use.forScreen(), "Community opened: the session it uses runs")
        assertTrue(use.onReturn(), "and resumes on every return, as before")
        assertFalse(use.forScreen())
    }

    @Test
    fun startedByAScreen_resumesOnEveryReturn_whateverTheGates() {
        use.forScreen()
        mayNotify = false
        assertTrue(use.onReturn())
        assertFalse(use.forNotifications(created = false), "notifications do not take it over")
        assertTrue(use.onReturn())
    }

    @Test
    fun aClosedSession_leavesNothingForTheNextOne() {
        use.forNotifications(created = true)
        mayNotify = false
        assertFalse(use.onReturn())
        use.closed()
        assertTrue(use.onReturn(), "a session a screen starts next resumes as always")
        assertFalse(use.forScreen(), "nothing held back")
    }
}
