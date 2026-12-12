package com.cruxcoach.android.communityclient

import android.app.Application
import android.content.Context
import com.cruxcoach.communityclient.CacheView
import com.cruxcoach.communityclient.CommunityEndpoint
import com.cruxcoach.communityclient.CommunityEvent
import com.cruxcoach.communityclient.CommunityKinds
import com.cruxcoach.data.CommunityDriverFactory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The cache file opened ahead of its client ([CacheAhead], [cacheAheadKey]), with real cache files
 * (plain SQLite here, as in CommunityCacheStoreTest): opened only for a joined community with the
 * feature on and a community key while no client runs, and only when the file is on the phone;
 * handed to the client for that key only, once; a file that does not open is said so, closes and
 * never reaches the client, which opens its own; it closes when the app leaves the screen, when
 * another key is in use and when the community goes. Invented hosts and keys.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CommunityCacheAheadTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val now = 1_800_000_000L
    private val community = CommunityEndpoint("community.example.org")
    private val me = "a1".repeat(32)
    private val other = "b2".repeat(32)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val made = mutableListOf<SqlCommunityCache>()
    private val closed = mutableListOf<SqlCommunityCache>()
    private val logs = mutableListOf<String>()

    /** The key store or the file's key does not open. */
    private var keyStoreDown = false

    @Before
    fun clean() = CommunityCacheFiles.deleteAll(context)

    @After
    fun cleanUp() {
        scope.cancel()
        CommunityCacheFiles.deleteAll(context)
    }

    private fun cacheOf(key: String, host: String = community.host) = SqlCommunityCache(context, key, host, { now }) { name ->
        if (keyStoreDown) error("key store not ready")
        CommunityDriverFactory.unencryptedForTests(context).createDriver(name)
    }

    private fun ahead(open: suspend (SqlCommunityCache) -> Boolean = { it.openNow() }) =
        CacheAhead<Pair<CommunityEndpoint, String>, SqlCommunityCache>(
            scope = scope,
            exists = { (_, key) -> file(key).exists() },
            make = { (endpoint, key) -> cacheOf(key, endpoint.host).also { made += it } },
            open = open,
            close = { closed += it; it.close(scope) },
            elapsedMillis = { 0 },
            log = { synchronized(logs) { logs += it } },
        )

    private val room = CommunityEvent("01".repeat(32), "aa".repeat(32), now - 60, CommunityKinds.GROUP_METADATA, listOf(listOf("d", "raum")), "", "5a".repeat(64))

    private fun file(key: String) = context.getDatabasePath(CommunityCacheFiles.fileName(key))

    /** The file the client of [key] saved last time. */
    private fun saved(key: String) = runBlocking {
        cacheOf(key).run { replace(CacheView.ROOMS, listOf(room)); closeAndWait() }
    }

    @Test
    fun noKey_noCommunityOrTheFeatureOff_opensNothing() {
        assertNull(cacheAheadKey(CommunitySetup(enabled = true, joined = community, pubkey = null)), "no community key: nothing")
        assertNull(cacheAheadKey(CommunitySetup(enabled = true, joined = null, pubkey = me)), "no community joined")
        assertNull(cacheAheadKey(CommunitySetup(enabled = false, joined = community, pubkey = me)), "the feature off")
        assertNull(cacheAheadKey(CommunitySetup(enabled = false, joined = null)), "never used")
        assertEquals(community to me, cacheAheadKey(CommunitySetup(enabled = true, joined = community, pubkey = me)))
    }

    @Test
    fun aRunningClient_orNoKey_opensNothing() {
        saved(me)
        val ahead = ahead()

        assertNull(ahead.prebuild(running = true, key = community to me), "the client has its file already")
        assertNull(ahead.prebuild(running = false, key = null))
        assertEquals(emptyList(), made)
    }

    @Test
    fun withoutAFileOnThePhone_nothingIsOpenedOrMade() {
        val ahead = ahead()

        assertNull(ahead.prebuild(running = false, key = community to me), "never saved: nothing ahead")
        assertEquals(emptyList(), made)
        assertTrue(!file(me).exists(), "and no file is made")
    }

    @Test
    fun anotherKeyOrNoneInUse_closesTheFileNotTaken() = runBlocking {
        saved(me)
        val ahead = ahead()
        assertNotNull(ahead.prebuild(running = false, key = community to me)).join()

        ahead.keyInUse(community to me)
        assertEquals(emptyList(), closed, "the same key: it stays")
        ahead.keyInUse(community to other)
        assertEquals(listOf(made.first()), closed, "the identity or the community account was switched")

        assertNotNull(ahead.prebuild(running = false, key = community to me)).join()
        ahead.keyInUse(null)
        assertEquals(made, closed, "turned off, or the community is no longer joined with this key")

        assertNotNull(ahead.prebuild(running = false, key = community to me)).join()
        assertNotNull(ahead.prebuild(running = false, key = CommunityEndpoint("other.example.org") to me)).join()
        assertEquals(made.take(3), closed, "a start with another community in use closes the old file first")
    }

    @Test
    fun leavingTheScreen_closesTheFileNotTaken_andTheNextStartOpensItAgain() = runBlocking {
        saved(me)
        val ahead = ahead()
        assertNotNull(ahead.prebuild(running = false, key = community to me)).join()

        ahead.drop()
        assertEquals(made, closed)
        assertNotNull(ahead.prebuild(running = false, key = community to me), "back on screen").join()
        assertEquals(2, made.size)
    }

    @Test
    fun theClientForTheKey_takesTheFileOpenedAhead_once_withWhatItHolds() = runBlocking {
        saved(me)
        val ahead = ahead()

        assertNotNull(ahead.prebuild(running = false, key = community to me)).join()
        assertEquals(listOf("event=cache_ahead ms=0"), logs)
        assertNull(ahead.prebuild(running = false, key = community to me), "back on screen: it is open already")

        val taken = ahead.forClient(community to me)
        assertSame(made.single(), taken)
        assertEquals(listOf(room), taken.load(CacheView.ROOMS))
        assertNotSame(taken, ahead.forClient(community to me), "handed over: the next client makes its own")
        assertEquals(emptyList(), closed, "the client closes it from now on")
    }

    @Test
    fun aFileThatDoesNotOpen_isLoggedAsSuch_closes_andNeverReachesTheClient() = runBlocking {
        saved(me)
        val ahead = ahead()
        keyStoreDown = true

        assertNotNull(ahead.prebuild(running = false, key = community to me)).join()
        assertEquals(listOf("event=cache_ahead_error type=unusable"), logs, "no success line")
        assertEquals(made, closed)

        keyStoreDown = false
        val own = ahead.forClient(community to me)
        assertNotSame(made.first(), own, "the client makes its own")
        assertTrue(own.openNow(), "and opens it at first use")
    }

    @Test
    fun theFileOfAnotherKey_neverReachesItsClient_andCloses() = runBlocking {
        saved(me)
        val ahead = ahead()
        assertNotNull(ahead.prebuild(running = false, key = community to me)).join()

        val theirs = ahead.forClient(community to other)
        assertEquals(listOf(made.first()), closed)
        assertNotSame(made.first(), theirs)
        assertNotSame(made.first(), ahead.forClient(community to me), "gone")
    }

    @Test
    fun forgottenOrRemoved_theFileNotTakenCloses_oneTakenStaysWithItsClient() = runBlocking {
        saved(me)
        val ahead = ahead()
        assertNotNull(ahead.prebuild(running = false, key = community to me)).join()
        ahead.drop()
        ahead.drop()
        assertEquals(listOf(made.first()), closed, "closed once")

        assertNotNull(ahead.prebuild(running = false, key = community to me)).join()
        val taken = ahead.forClient(community to me)
        ahead.drop()
        assertEquals(listOf(made.first()), closed, "the client's file is the client's")
        assertSame(made[1], taken)
    }

    @Test
    fun closedWhileItOpened_saysNothing() = runBlocking {
        saved(me)
        val gate = CompletableDeferred<Unit>()
        val ahead = ahead(open = { gate.await(); it.openNow() })

        val opening = assertNotNull(ahead.prebuild(running = false, key = community to me))
        ahead.drop()
        gate.complete(Unit)
        opening.join()

        assertEquals(emptyList(), logs, "neither opened nor failed: closed")
        assertEquals(made, closed)
    }
}
