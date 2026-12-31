package com.cruxcoach.android.nostr

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select

/**
 * The requests waiting for an answer in Amber's window. Android tells when that window closed
 * without one (Back), but not which request it was, and Quartz then keeps waiting until its time
 * is up. Here every request the user can no longer answer ends moments later, so what waits behind
 * it (the next message, a backup) goes on. No Quartz type is named: it does not load in unit tests.
 */
internal class AmberRequests(private val scope: CoroutineScope, private val graceMs: Long = LEFT_GRACE_MS) {
    private var asked = 0L

    /** Requests up to this number got no answer and never will. */
    private val abandoned = MutableStateFlow(0L)

    /** What [ask] brings, or null once the user left Amber without answering it. */
    suspend fun <T : Any> untilLeft(ask: suspend () -> T): T? {
        val mine = synchronized(this) { ++asked }
        return coroutineScope {
            val left = launch { abandoned.first { it >= mine } }
            val answer = async { ask() }
            select<T?> {
                answer.onAwait { it }
                left.onJoin { null }
            }.also {
                left.cancel()
                answer.cancel()
            }
        }
    }

    /**
     * Amber's window closed without an answer (or did not open). A moment later, if the app is
     * [back] on screen, no Amber window is left to answer in: every request made until now ends.
     * Otherwise Amber still shows one, and the requests keep their time.
     */
    fun leftWithoutAnswer(back: () -> Boolean) {
        val upTo = synchronized(this) { asked }
        scope.launch {
            delay(graceMs)
            if (back()) abandoned.update { maxOf(it, upTo) }
        }
    }

    companion object {
        /** An answer on its way, and an Amber window about to open, come first. */
        const val LEFT_GRACE_MS = 1_000L
    }
}
