package com.cruxcoach.android.communityclient

/**
 * Whom the session runs for. Started only for notifications, on the app's way back to the screen
 * ([CommunityForeground]), it signs in again on a later return only while they may come
 * ([maySignIn]): otherwise it stays paused. Once a screen asks for it, it is the app's again and
 * resumes on every return, as a session a screen started always did. The holder keeps it under its
 * own lock.
 */
internal class CommunitySessionUse(private val maySignIn: () -> Boolean) {
    /** Started for notifications, and no screen asked for it since. */
    private var forNotificationsOnly = false

    /** A return left it paused: whoever asks next resumes it. */
    private var heldBack = false

    /** A screen asks for the session; true: resume it (a return held it back). */
    fun forScreen(): Boolean {
        forNotificationsOnly = false
        return takeHeldBack()
    }

    /** Notifications ask for it, their gates open; [created]: it was started just now. True: resume it. */
    fun forNotifications(created: Boolean): Boolean {
        if (created) forNotificationsOnly = true
        return takeHeldBack()
    }

    /** The app is back on screen; true: the session resumes, false: it stays paused. */
    fun onReturn(): Boolean {
        heldBack = forNotificationsOnly && !maySignIn()
        return !heldBack
    }

    /** The session was closed: the next one starts afresh. */
    fun closed() {
        forNotificationsOnly = false
        heldBack = false
    }

    private fun takeHeldBack(): Boolean = heldBack.also { heldBack = false }
}
