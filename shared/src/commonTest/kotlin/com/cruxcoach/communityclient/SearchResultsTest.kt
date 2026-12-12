package com.cruxcoach.communityclient

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** One search at a time: typing waits for a pause, a new query cancels the running one, pages come on request. */
@OptIn(ExperimentalCoroutinesApi::class)
class SearchResultsTest {
    private fun message(n: Int, at: Long = 1_000L - n) = CommunityMessage(
        CommunityTestEvents.id(n), CommunityTestEvents.CHANNEL, CommunityTestEvents.ALICE, at, CommunityKinds.STREAM_MESSAGE, "tape $n",
        thread = null, isBroadcast = false, mentions = emptyList(),
    )

    private class FakeSource : SearchSource {
        val calls = mutableListOf<String>()
        var gate: CompletableDeferred<Unit>? = null
        var cancelled = 0
        var fail = false
        var page: (until: Long?) -> MessagePage = { MessagePage(emptyList(), null, false) }

        override suspend fun messages(term: SearchTerm, room: String?, until: Long?): MessagePage {
            calls += "messages:${term.text}:$room:$until"
            gate?.let {
                try {
                    it.await()
                } catch (e: CancellationException) {
                    cancelled++
                    throw e
                }
            }
            if (fail) throw CommunityException("query: HTTP 503")
            return page(until)
        }

        override suspend fun cachedMessages(term: SearchTerm, room: String?): List<CommunityMessage> {
            calls += "cached:${term.text}:$room"
            return emptyList()
        }

        override suspend fun people(term: SearchTerm, online: Boolean): List<CommunityProfile> {
            calls += "people:${term.text}:$online"
            if (fail) throw CommunityException("people search: HTTP 429")
            return listOf(CommunityProfile(CommunityTestEvents.ALICE, "Mira", null, null, 1))
        }

        override fun rooms(term: SearchTerm): List<RoomListItem> {
            calls += "rooms:${term.text}"
            return emptyList()
        }
    }

    private val queries = MutableStateFlow(SearchQuery())
    private val more = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val source = FakeSource()
    private val seen = mutableListOf<SearchResults>()
    private val last: SearchResults get() = seen.last()

    private fun TestScope.start() {
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { searchResults(queries, more, source).collect { seen += it } }
        runCurrent()
    }

    private fun TestScope.ask(query: SearchQuery, wait: Long = 0) {
        queries.value = query
        runCurrent()
        if (wait > 0) {
            advanceTimeBy(wait)
            runCurrent()
        }
    }

    @Test
    fun typing_waitsForAPause_thenSearchesTheLastTextOnce() = runTest {
        source.page = { MessagePage(listOf(message(1)), 999, false, setOf(CommunityTestEvents.id(1))) }
        start()
        ask(SearchQuery("ta"), wait = 100)
        ask(SearchQuery("tap"), wait = 299)
        assertTrue(source.calls.isEmpty(), "nothing goes out while typing")
        advanceTimeBy(2)
        runCurrent()
        assertEquals(listOf("messages:tap:null:null"), source.calls)
        assertEquals(listOf(CommunityTestEvents.id(1)), last.messages.map { it.id })
        assertFalse(last.loading)
        assertEquals("tap", last.term?.text)
    }

    @Test
    fun aShortTerm_searchesNothing() = runTest {
        start()
        ask(SearchQuery("t"), wait = 1_000)
        ask(SearchQuery("  t  "), wait = 1_000)
        assertTrue(source.calls.isEmpty())
        assertNull(last.term)
        assertFalse(last.loading)
    }

    @Test
    fun aNewQuery_cancelsTheRunningSearch() = runTest {
        source.gate = CompletableDeferred()
        start()
        ask(SearchQuery("tape"), wait = SEARCH_DEBOUNCE_MS + 1)
        assertTrue(last.loading)
        ask(SearchQuery("tapes"))
        assertEquals(1, source.cancelled, "the old request is cancelled at once")
        advanceTimeBy(SEARCH_DEBOUNCE_MS + 1)
        runCurrent()
        source.gate!!.complete(Unit)
        runCurrent()
        assertEquals(listOf("messages:tape:null:null", "messages:tapes:null:null"), source.calls)
        assertEquals("tapes", last.term?.text)
        assertFalse(last.loading)
    }

    @Test
    fun anotherScopeOrRoom_searchesAtOnce_withoutTheOldResults() = runTest {
        source.page = { MessagePage(listOf(message(1)), 999, false) }
        start()
        ask(SearchQuery("tape"), wait = SEARCH_DEBOUNCE_MS + 1)
        ask(SearchQuery("tape", SearchScope.ROOMS))
        assertEquals("rooms:tape", source.calls.last())
        assertTrue(last.messages.isEmpty())
        ask(SearchQuery("tape", SearchScope.PEOPLE))
        assertEquals("people:tape:true", source.calls.last())
        assertEquals(listOf(CommunityTestEvents.ALICE), last.people.map { it.pubkey })
        ask(SearchQuery("tape", SearchScope.MESSAGES, room = CommunityTestEvents.CHANNEL))
        assertEquals("messages:tape:${CommunityTestEvents.CHANNEL}:null", source.calls.last())
    }

    @Test
    fun theSameScope_keepsWhatItShowed_whileTheNextTextLoads() = runTest {
        source.page = { MessagePage(listOf(message(1)), 999, false) }
        start()
        ask(SearchQuery("tape"), wait = SEARCH_DEBOUNCE_MS + 1)
        source.gate = CompletableDeferred()
        ask(SearchQuery("taper"), wait = SEARCH_DEBOUNCE_MS + 1)
        assertTrue(last.loading)
        assertEquals(1, last.messages.size, "the last results stay until the new ones come")
    }

    @Test
    fun offline_searchesThePhone_andComesBackOnlineAtOnce() = runTest {
        start()
        ask(SearchQuery("tape", online = false), wait = SEARCH_DEBOUNCE_MS + 1)
        assertEquals("cached:tape:null", source.calls.last())
        assertTrue(last.offline)
        ask(SearchQuery("tape", SearchScope.PEOPLE, online = false))
        assertEquals("people:tape:false", source.calls.last())
        assertTrue(last.offline)
        ask(SearchQuery("tape", SearchScope.PEOPLE, online = true))
        assertEquals("people:tape:true", source.calls.last())
        assertFalse(last.offline)
    }

    @Test
    fun aFailedSearch_showsFailed_andRetryAsksAgainAtOnce() = runTest {
        source.fail = true
        start()
        ask(SearchQuery("tape"), wait = SEARCH_DEBOUNCE_MS + 1)
        assertTrue(last.failed)
        assertFalse(last.loading)
        source.fail = false
        ask(SearchQuery("tape", attempt = 1))
        assertFalse(last.failed)
        assertEquals(2, source.calls.size)
    }

    @Test
    fun olderPages_comeOnRequest_oneAtATime_untilNothingNewComes() = runTest {
        val ids = (1..6).map { CommunityTestEvents.id(it) }
        source.page = { until ->
            when (until) {
                null -> MessagePage(listOf(message(1), message(2)), 900, true, setOf(ids[0], ids[1]))
                900L -> MessagePage(listOf(message(2), message(3)), 800, true, setOf(ids[1], ids[2]))
                else -> MessagePage(emptyList(), 800, true, setOf(ids[2]))
            }
        }
        start()
        ask(SearchQuery("tape"), wait = SEARCH_DEBOUNCE_MS + 1)
        assertTrue(last.hasMore)
        more.tryEmit(Unit)
        runCurrent()
        assertEquals(ids.take(3), last.messages.map { it.id }, "the repeated message shows once")
        assertTrue(last.hasMore)
        more.tryEmit(Unit)
        runCurrent()
        assertFalse(last.hasMore, "a page with nothing new ends the search")
        more.tryEmit(Unit)
        runCurrent()
        assertEquals(listOf("messages:tape:null:null", "messages:tape:null:900", "messages:tape:null:800"), source.calls)
    }

    @Test
    fun aFailedOlderPage_keepsTheResults_andTheNextRequestTriesAgain() = runTest {
        source.page = { until -> MessagePage(listOf(message(if (until == null) 1 else 2)), 900, until == null, setOf("x$until")) }
        start()
        ask(SearchQuery("tape"), wait = SEARCH_DEBOUNCE_MS + 1)
        source.fail = true
        more.tryEmit(Unit)
        runCurrent()
        assertTrue(last.moreFailed)
        assertEquals(1, last.messages.size)
        assertTrue(last.hasMore)
        source.fail = false
        more.tryEmit(Unit)
        runCurrent()
        assertFalse(last.moreFailed)
        assertEquals(2, last.messages.size)
        assertFalse(last.hasMore)
    }

    @Test
    fun aPageWithNothingToShow_loadsTheNextAtOnce() = runTest {
        // The relay's first page held only messages the phone leaves out (deleted, hidden people).
        source.page = { until ->
            if (until == null) MessagePage(emptyList(), 900, true, setOf("left-out"))
            else MessagePage(listOf(message(1)), 800, false, setOf(CommunityTestEvents.id(1)))
        }
        start()
        ask(SearchQuery("tape"), wait = SEARCH_DEBOUNCE_MS + 1)
        assertEquals(listOf("messages:tape:null:null", "messages:tape:null:900"), source.calls)
        assertEquals(1, last.messages.size)
        assertFalse(last.hasMore)
    }
}
