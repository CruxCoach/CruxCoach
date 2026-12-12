package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.CommunityEndpoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/**
 * The cache file opened ahead of its client ([CommunityClientHolder.prebuild]): at most one, for
 * one key and community [K], while the app is on screen, until the client for them takes it
 * ([forClient]) or it closes. Only a file that is on the phone already is opened, and only while
 * no client runs; it is handed over while it opens or once it opened, never after it did not open:
 * then it closes and the client makes its own, which tries again at first use. It closes when the
 * app leaves the screen, when another key or community is in use and when the community is
 * forgotten, removed or turned off. The holder only passes its events on; what happens on each is
 * decided here.
 */
internal class CacheAhead<K : Any, C : Any>(
    /** Where the file is opened; never the main thread. */
    private val scope: CoroutineScope,
    /** The file of a key and community is on this phone: one the client saved before. */
    private val exists: (K) -> Boolean,
    /** A cache for the file of a key and community; opens nothing yet. */
    private val make: (K) -> C,
    /** Opens it now, on its own disk thread: false when it cannot be had. */
    private val open: suspend (C) -> Boolean,
    /** Closes it once the work asked before is done. */
    private val close: (C) -> Unit,
    private val elapsedMillis: () -> Long,
    /** One line of what happened, never what the file holds. */
    private val log: (String) -> Unit,
) {
    private enum class State { OPENING, OPEN, TAKEN, CLOSED }

    private class Ahead<K, C>(val key: K, val file: C) {
        var state = State.OPENING
    }

    /** The file opened ahead and not taken yet. */
    private var waiting: Ahead<K, C>? = null

    /**
     * The app came to the screen: with [key] in use (the key and community a client would run for,
     * null without one), no client [running] and its file on the phone, the file is opened in the
     * background. Nothing when one waits already; a file never saved is not made here. The job
     * opening it, if any.
     */
    @Synchronized
    fun prebuild(running: Boolean, key: K?): Job? {
        keyInUse(key)
        if (running || key == null || waiting != null || !exists(key)) return null
        val ahead = Ahead(key, make(key))
        waiting = ahead
        val began = elapsedMillis()
        return scope.launch {
            val opened = try {
                open(ahead.file)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                false
            }
            settle(ahead, opened, elapsedMillis() - began)
        }
    }

    @Synchronized
    private fun settle(ahead: Ahead<K, C>, opened: Boolean, millis: Long) {
        when {
            // Closed meanwhile (the app left, the key changed, the community went): nothing to say.
            ahead.state == State.CLOSED -> Unit
            opened -> {
                if (ahead.state == State.OPENING) ahead.state = State.OPEN
                log("event=cache_ahead ms=$millis")
            }
            else -> {
                log("event=cache_ahead_error type=unusable")
                // Never handed over from now on: the client makes its own and tries at first use.
                // One taken while it opened stays with its client, as if the client had opened it.
                if (waiting === ahead) shut(ahead)
            }
        }
    }

    /** The cache for the client of [key]: the one opened ahead for it, else a new one. One for another key closes. */
    @Synchronized
    fun forClient(key: K): C {
        val ahead = waiting
        if (ahead != null && ahead.key == key) {
            waiting = null
            ahead.state = State.TAKEN
            return ahead.file
        }
        ahead?.let(::shut)
        return make(key)
    }

    /**
     * The setup was read: [key] is in use now, null for none (the feature off, the community gone,
     * another key chosen, the app key changed). A file for another key or community closes.
     */
    @Synchronized
    fun keyInUse(key: K?) {
        waiting?.takeIf { it.key != key }?.let(::shut)
    }

    /**
     * The app left the screen, or the community is forgotten or removed: the file not taken closes
     * (before the files are deleted). One taken is its client's.
     */
    @Synchronized
    fun drop() {
        waiting?.let(::shut)
    }

    private fun shut(ahead: Ahead<K, C>) {
        if (waiting === ahead) waiting = null
        ahead.state = State.CLOSED
        close(ahead.file)
    }
}

/**
 * The key and community a client would run for with [setup], as [CommunityClientHolder.client]
 * makes it: the feature on, a community joined and a community key known. Null otherwise; then no
 * file is opened ahead.
 */
internal fun cacheAheadKey(setup: CommunitySetup): Pair<CommunityEndpoint, String>? {
    val endpoint = setup.joined?.takeIf { setup.enabled } ?: return null
    return endpoint to (setup.pubkey ?: return null)
}
