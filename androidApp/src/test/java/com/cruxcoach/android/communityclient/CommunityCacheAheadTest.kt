package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.CommunityEndpoint
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

/**
 * The cache file opened ahead of its client ([CacheAhead], [cacheAheadKey]): only for a joined
 * community with the feature on and a community key; the client for that key takes it, any other
 * key's client never sees it, and it closes when the community goes. Invented hosts and keys.
 */
class CommunityCacheAheadTest {
    private val community = CommunityEndpoint("community.example.org")
    private val me = "a1".repeat(32)
    private val other = "b2".repeat(32)

    private class File(val name: String)

    private val closed = mutableListOf<String>()
    private val ahead = CacheAhead<Pair<CommunityEndpoint, String>, File> { closed += it.name }

    @Test
    fun noKey_noCommunityOrTheFeatureOff_opensNothing() {
        assertNull(cacheAheadKey(CommunitySetup(enabled = true, joined = community, pubkey = null)), "no community key: nothing")
        assertNull(cacheAheadKey(CommunitySetup(enabled = true, joined = null, pubkey = me)), "no community joined")
        assertNull(cacheAheadKey(CommunitySetup(enabled = false, joined = community, pubkey = me)), "the feature off")
        assertNull(cacheAheadKey(CommunitySetup(enabled = false, joined = null)), "never used")
        assertEquals(community to me, cacheAheadKey(CommunitySetup(enabled = true, joined = community, pubkey = me)))
    }

    @Test
    fun theClientForTheKey_takesTheFileOpenedAhead_once() {
        val file = ahead.offer(community to me) { File("mine") }

        assertSame(file, ahead.take(community to me))
        assertNull(ahead.take(community to me), "handed over: the next client opens its own")
        assertEquals(emptyList(), closed, "the client closes it from now on")
    }

    @Test
    fun aSecondOfferForTheSameKey_opensNothing() {
        var opened = 0
        ahead.offer(community to me) { opened++; File("mine") }
        assertNull(ahead.offer(community to me) { opened++; File("again") })

        assertEquals(1, opened, "back on screen again: the file is open already")
    }

    @Test
    fun aClientForAnotherKey_neverGetsIt_andItCloses() {
        ahead.offer(community to me) { File("mine") }

        assertNull(ahead.take(community to other))
        assertEquals(listOf("mine"), closed)
        assertNull(ahead.take(community to me), "gone")
    }

    @Test
    fun anOfferForAnotherKeyOrCommunity_closesTheOldFileFirst() {
        ahead.offer(community to me) { File("mine") }
        ahead.offer(CommunityEndpoint("other.example.org") to me) { File("there") }

        assertEquals(listOf("mine"), closed)
    }

    @Test
    fun forgottenRemovedOrTurnedOff_theFileCloses() {
        ahead.offer(community to me) { File("mine") }
        ahead.drop()
        ahead.drop()

        assertEquals(listOf("mine"), closed, "closed once")
        assertNull(ahead.take(community to me))
    }
}
