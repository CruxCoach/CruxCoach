package com.cruxcoach.android.communityclient

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.cruxcoach.communityclient.CommunityProfile
import com.cruxcoach.communityclient.RoomListItem
import com.cruxcoach.communityclient.SearchQuery
import com.cruxcoach.communityclient.SearchResults
import com.cruxcoach.communityclient.SearchScope
import com.cruxcoach.communityclient.SearchSource
import com.cruxcoach.communityclient.SessionState
import com.cruxcoach.communityclient.searchResults
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.random.Random

/** What the search screen needs from the running client; tests fake it. No Quartz type here. */
internal interface SearchPort {
    val me: String

    /** Null without a running client: the screen then shows nothing to search with. */
    val source: SearchSource?
    val online: Flow<Boolean>
    val rooms: Flow<List<RoomListItem>>
    val profiles: Flow<Map<String, CommunityProfile>>
    val hidden: Flow<Set<String>>
    fun requestProfiles(pubkeys: Collection<String>)
    fun setHidden(pubkey: String, on: Boolean)

    /** The DM with [pubkey], an existing one or a new one (kind:41010): its id, or why not. */
    suspend fun openDm(pubkey: String): Pair<String?, PublishError?>
}

private class HolderSearchPort(private val holder: CommunityClientHolder) : SearchPort {
    private val client = holder.client()
    override val me: String = client?.me.orEmpty()
    override val source: SearchSource? = client?.search
    override val online: Flow<Boolean> = client?.session?.state?.map { it == SessionState.Ready } ?: flowOf(false)
    override val rooms: Flow<List<RoomListItem>> = client?.rooms?.map { it.rooms } ?: flowOf(emptyList())
    override val profiles: Flow<Map<String, CommunityProfile>> = client?.profiles ?: flowOf(emptyMap())
    override val hidden: Flow<Set<String>> = holder.roomPrefs.map { it.hidden }
    override fun requestProfiles(pubkeys: Collection<String>) {
        client?.requestProfiles(pubkeys)
    }
    override fun setHidden(pubkey: String, on: Boolean) = holder.setHidden(pubkey, on)
    override suspend fun openDm(pubkey: String): Pair<String?, PublishError?> =
        client?.let { c -> openDmOrError { c.openDm(listOf(pubkey)) } } ?: (null to PublishError.REFUSED)
}

/** The scope chosen last, for this run of the app only. */
internal object LastSearchScope {
    @Volatile
    var scope: SearchScope = SearchScope.MESSAGES
}

/** What the user set on the search screen. */
private data class SearchChoices(
    val scope: SearchScope,
    val room: String?,
    val attempt: Int = 0,
    val person: String? = null,
    /** "Message" is opening a DM. */
    val messaging: Boolean = false,
    /** Why "Message" did not open the DM of the person whose sheet is open. */
    val failure: PublishError? = null,
)

/** What a search found, and the number of the query it answers. */
private class Answer(val found: SearchResults, val query: Int)

/** The same query: the same words, scope and room (a page more or "Retry" is not a new one). */
private fun SearchResults.sameQuery(other: SearchResults) = term?.text == other.term?.text && scope == other.scope && room == other.room

/**
 * The community search: messages (on the server, offline in the cache), rooms and people, with
 * the room from the route as a removable limit. The text field's text lives in the screen, which
 * tells [onInput]; the search waits for a pause and runs one at a time ([searchResults]), and the
 * screen state is built from its answers, both on [work], not the main thread.
 */
@HiltViewModel
class CommunitySearchViewModel internal constructor(
    private val port: SearchPort,
    savedState: SavedStateHandle,
    work: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {
    @Inject
    constructor(holder: CommunityClientHolder, savedState: SavedStateHandle) : this(HolderSearchPort(holder), savedState)

    private val startRoom: String? = savedState.get<String>("room")?.takeIf { it.isNotBlank() }

    private val typed = MutableStateFlow("")

    /** The text typed last: the field starts from it when the screen comes back (from a result, after a rotation). */
    val input: String get() = typed.value
    private val choices = MutableStateFlow(
        // From a room, its messages; from the list, what the user searched last.
        SearchChoices(if (startRoom != null) SearchScope.MESSAGES else LastSearchScope.scope, startRoom),
    )
    private val more = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val wording = MutableStateFlow(PeopleWording())

    /**
     * Marks this view model's query numbers ([SearchScreenState.counter]). The screen saves the number
     * it showed from the top; after Android ended the app, a new view model counts from 1 again, and
     * its numbers must not pass for that one.
     */
    private val counter = Random.nextLong(1, Long.MAX_VALUE)

    private val results: Flow<Answer> = port.source?.let { source ->
        val queries = combine(typed, choices, port.online.distinctUntilChanged()) { text, c, online ->
            SearchQuery(text, c.scope, c.room.takeIf { c.scope == SearchScope.MESSAGES }, online, c.attempt)
        }
        // Kept while the screen is in the back stack: back from a result, the results are still there.
        searchResults(queries, more, source)
            // Offline it builds and folds the cached timelines, online it reads and checks each page.
            .flowOn(work)
            // Names for what the server found. Not for the offline cache's results: the request would
            // wait for the connection and then tell the server who matched an offline search; the
            // search on reconnect asks for its own results' names.
            .onEach { r -> if (!r.offline) port.requestProfiles(r.messages.map { it.author }.distinct()) }
            // A new text, scope or room counts on, so the screen shows its results from the top.
            .runningFold(null as Answer?) { last, r -> Answer(r, if (last != null && last.found.sameQuery(r)) last.query else (last?.query ?: 0) + 1) }
            .filterNotNull()
            .shareIn(viewModelScope, SharingStarted.Lazily, replay = 1)
    } ?: emptyFlow()

    val state: StateFlow<SearchScreenState> = combine(
        combine(results, choices, port.online, ::Triple),
        port.rooms,
        port.profiles,
        port.hidden,
        wording,
    ) { (answer, chosen, online), rooms, profiles, hidden, words ->
        val now = System.currentTimeMillis() / 1000
        buildSearchState(answer.found, chosen.scope, chosen.room, chosen.person, online, rooms, profiles, hidden, port.me, words, now, answer.query)
            .copy(messaging = chosen.messaging, messageFailure = chosen.failure, counter = counter)
    }
        // Names, snippets and DM titles for every result, again for each batch of names that comes in.
        .flowOn(work)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SearchScreenState(scope = choices.value.scope, room = startRoom?.let { SearchRoom(it, "") }, counter = counter))

    private val _openedDm = MutableStateFlow<String?>(null)

    /** The DM "Message" opened, until the screen went there. */
    val openedDm: StateFlow<String?> = _openedDm.asStateFlow()
    fun onInput(text: String) {
        typed.value = text
    }

    fun setScope(scope: SearchScope) {
        LastSearchScope.scope = scope
        choices.update { it.copy(scope = scope) }
    }

    /** The room chip's "x": the same text everywhere. */
    fun clearRoom() = choices.update { it.copy(room = null) }

    fun retry() = choices.update { it.copy(attempt = it.attempt + 1) }

    /** The end of the message results is on screen: the next page, if there is one. */
    fun loadMore() {
        more.tryEmit(Unit)
    }

    fun openPerson(pubkey: String) = choices.update { it.copy(person = pubkey, failure = null) }

    fun closePerson() = choices.update { it.copy(person = null, failure = null) }

    /**
     * "Message" on a person's sheet, as in a room: the DM with them, an existing one or a new one;
     * the sheet closes and the screen goes there. Never with the user (the sheet does not offer it
     * for the user or a hidden person either). When it fails, the sheet stays and says why
     * ([SearchScreenState.messageFailure]): a snackbar would be under the sheet.
     */
    fun message(pubkey: String) {
        if (pubkey == port.me || choices.value.messaging) return
        choices.update { it.copy(messaging = true, failure = null) }
        viewModelScope.launch {
            val (id, error) = port.openDm(pubkey)
            choices.update { c ->
                // Only on this person's sheet: not on one opened since, nor after it was closed.
                c.copy(messaging = false, person = if (id != null) null else c.person, failure = error.takeIf { c.person == pubkey })
            }
            if (id != null) _openedDm.value = id
        }
    }

    /** The screen went to the DM "Message" opened. */
    fun openedDmShown() {
        _openedDm.value = null
    }

    /** The failure line's "OK", where trying again does not help. */
    fun clearDmError() = choices.update { it.copy(failure = null) }

    /** On this device only, as in the room ("Hide person"). */
    fun setHidden(pubkey: String, on: Boolean) = port.setHidden(pubkey, on)

    fun setWording(words: PeopleWording) {
        wording.value = words
    }
}
