package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.CommunityEndpoint

/**
 * The cache file the holder opened ahead of its client ([CommunityClientHolder.prebuild]), for one
 * key and community [K], until the client for them takes it or it closes. At most one: a file for
 * another key or community closes as soon as anything asks for another.
 */
internal class CacheAhead<K : Any, C : Any>(private val close: (C) -> Unit) {
    private var entry: Pair<K, C>? = null

    /**
     * Opens one for [key] with [open] and keeps it; null when one for [key] waits already (nothing
     * is opened then). One for another key closes first.
     */
    @Synchronized
    fun offer(key: K, open: () -> C): C? {
        entry?.let { (kept, file) ->
            if (kept == key) return null
            close(file)
        }
        entry = null
        return open().also { entry = key to it }
    }

    /** The one for [key], handed over: it is no longer kept here. One for another key closes. */
    @Synchronized
    fun take(key: K): C? {
        val (kept, file) = entry ?: return null
        entry = null
        if (kept == key) return file
        close(file)
        return null
    }

    /** Closes the one kept, if any (the community forgotten, removed or turned off). */
    @Synchronized
    fun drop() {
        entry?.let { close(it.second) }
        entry = null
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
