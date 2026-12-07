package com.cruxcoach.communityclient

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.flow.transformLatest

/** What the user asks for: the text typed, what and where to search, and whether the client is connected. */
data class SearchQuery(
    val input: String = "",
    val scope: SearchScope = SearchScope.MESSAGES,
    /** Messages in this room only. */
    val room: String? = null,
    val online: Boolean = true,
    /** Raised by "Retry": the same query once more. */
    val attempt: Int = 0,
)

/** What a query found so far. [offline]: searched on this phone (the cache, the known profiles). */
data class SearchResults(
    val term: SearchTerm? = null,
    val scope: SearchScope = SearchScope.MESSAGES,
    val room: String? = null,
    val loading: Boolean = false,
    val failed: Boolean = false,
    val offline: Boolean = false,
    val messages: List<CommunityMessage> = emptyList(),
    val rooms: List<RoomListItem> = emptyList(),
    val people: List<CommunityProfile> = emptyList(),
    /** Older messages may be found: ask with the "more" flow. */
    val hasMore: Boolean = false,
    val loadingMore: Boolean = false,
    /** The last older page failed; the next request tries again. */
    val moreFailed: Boolean = false,
)

/** How long typing has to pause before the search goes out. */
const val SEARCH_DEBOUNCE_MS = 300L

/**
 * The results of [queries], one search at a time: a new query cancels the one running (and its
 * request). A changed text waits [debounceMs] first, so typing sends nothing until it pauses; a
 * new scope, room, connection or "Retry" searches at once. Less than [SearchTerm.MIN_LENGTH]
 * characters search nothing. Online, messages come a page at a time: each [more] signal loads the
 * next page of the query on screen (one at a time). What a query showed stays, marked loading,
 * until the next one answers, if scope and room are the same.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun searchResults(
    queries: Flow<SearchQuery>,
    more: SharedFlow<Unit>,
    source: SearchSource,
    debounceMs: Long = SEARCH_DEBOUNCE_MS,
): Flow<SearchResults> = flow {
    // What the screen shows; searches run one after the other (a new one waits for the last to end).
    var shown = SearchResults()
    val results = queries.distinctUntilChanged()
        .runningFold(null as Pair<SearchQuery, Boolean>?) { last, q -> q to (last != null && last.first.input != q.input) }
        .filterNotNull()
        .transformLatest { (q, typed) ->
            val out = FlowCollector<SearchResults> { shown = it; this@transformLatest.emit(it) }
            val term = SearchTerm.of(q.input)
            if (term == null) {
                out.emit(SearchResults(scope = q.scope, room = q.room))
                return@transformLatest
            }
            if (typed) delay(debounceMs)
            val same = shown.scope == q.scope && shown.room == q.room
            out.emit(if (same) shown.copy(term = term, loading = true, failed = false, loadingMore = false, moreFailed = false) else SearchResults(term, q.scope, q.room, loading = true))
            val first = SearchResults(term, q.scope, q.room)
            try {
                when (q.scope) {
                    SearchScope.ROOMS -> out.emit(first.copy(rooms = source.rooms(term)))
                    SearchScope.PEOPLE -> out.emit(first.copy(people = source.people(term, q.online), offline = !q.online))
                    SearchScope.MESSAGES ->
                        if (!q.online) out.emit(first.copy(messages = source.cachedMessages(term, q.room), offline = true))
                        else pages(out, first, term, q.room, more, source)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                out.emit(first.copy(failed = true))
            }
        }
    emitAll(results)
}

/** Pages loaded at most for one step when their messages are all left out (deleted, hidden, rooms not in the list). */
private const val PAGES_PER_STEP = 4

/**
 * The first page of messages on the server, then the next one per [more] signal while this query
 * stands. The first state goes out once [more] is listened to, so a signal the screen sends on
 * seeing it is not lost.
 */
private suspend fun pages(out: FlowCollector<SearchResults>, first: SearchResults, term: SearchTerm, room: String?, more: SharedFlow<Unit>, source: SearchSource) {
    val seen = HashSet<String>()
    var cursor: Long? = null
    var started = false

    // Pages from the cursor on, until one adds a message to show, the relay has no more, or PAGES_PER_STEP came.
    suspend fun step(from: SearchResults): SearchResults {
        var next = from
        for (i in 0 until PAGES_PER_STEP) {
            val page = source.messages(term, room, cursor)
            // The relay's bound is inclusive: a page repeats the last second. One with nothing new ends the search.
            val progressed = !started || page.ids.any { it !in seen }
            started = true
            seen += page.ids
            cursor = page.until
            val known = next.messages.mapTo(HashSet()) { it.id }
            val added = page.messages.filter { it.id !in known }
            next = next.copy(messages = next.messages + added, hasMore = page.hasMore && progressed && page.until != null)
            if (added.isNotEmpty() || !next.hasMore) break
        }
        return next
    }

    var state = step(first)
    more.onSubscription { out.emit(state) }.collect {
        if (!state.hasMore || state.loadingMore) return@collect
        state = state.copy(loadingMore = true, moreFailed = false)
        out.emit(state)
        state = try {
            step(state).copy(loadingMore = false)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            state.copy(loadingMore = false, moreFailed = true)
        }
        out.emit(state)
    }
}
