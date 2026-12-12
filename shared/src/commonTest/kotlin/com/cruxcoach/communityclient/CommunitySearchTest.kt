package com.cruxcoach.communityclient

import com.cruxcoach.communityclient.CommunityTestEvents.ALICE
import com.cruxcoach.communityclient.CommunityTestEvents.BOB
import kotlinx.coroutines.test.runTest
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The search's requests as the Buzz relay takes them at the pinned version (crates/buzz-relay/src/api/
 * bridge.rs `handle_bridge_search`, `extract_search_sort`, `extract_search_mode`; api/profiles.rs),
 * and what the phone does with the answers: edits and deletions applied, hidden people and rooms
 * not in the list left out, rooms and known people matched without case and accents.
 */
class CommunitySearchTest {
    private val room = CommunityTestEvents.CHANNEL
    private val other = "1f2e3d4c-0000-4000-8000-000000000001"
    private val gone = "2f2e3d4c-0000-4000-8000-000000000002"
    private val carol = "c2".repeat(32)

    private fun term(text: String) = assertNotNull(SearchTerm.of(text))

    private fun msg(n: Int, text: String, at: Long, channel: String = room, author: String = ALICE, kind: Int = CommunityKinds.STREAM_MESSAGE, tags: List<List<String>> = emptyList()) =
        CommunityTestEvents.event(kind, listOf(listOf("h", channel)) + tags, text, pubkey = author, createdAt = at, id = CommunityTestEvents.id(n))

    private fun channel(id: String, name: String, topic: String? = null, member: Boolean = true) = RoomListItem(
        CommunityChannel(id, name, ChannelType.STREAM, "", topic, isPrivate = false, isHidden = false, isArchived = false, joinRole = null, labels = emptyList(), creator = null, createdAt = null, revisionAt = 1),
        isMember = member,
        lastActivityAt = null,
    )

    private val rooms = listOf(channel(room, "boulder-treff"), channel(other, "Kilterboard"))

    private fun search(
        answer: List<CommunityEvent> = emptyList(),
        changes: suspend (RelayFilter) -> List<CommunityEvent> = { emptyList() },
        hidden: Set<String> = emptySet(),
        cache: CommunityCache? = null,
        people: suspend (String, Int) -> List<CommunityEvent> = { _, _ -> emptyList() },
        profiles: Map<String, CommunityProfile> = emptyMap(),
        asked: MutableList<RelayFilter> = mutableListOf(),
        roomList: List<RoomListItem> = rooms,
    ) = CommunitySearch(
        find = { asked += it; answer },
        changes = changes,
        findPeople = people,
        cache = cache,
        roomList = { roomList },
        hidden = { hidden },
        profiles = { profiles },
        profileOf = { CommunityProfile.fromEvent(it) },
        me = BOB,
    )

    @Test
    fun theFilter_everywhere_newestFirst_withPrefixMatching() {
        assertEquals(
            """{"kinds":[9,40002,45001,45003],"limit":50,"search":"kilter board","search_sort":"newest","search_mode":"prefix"}""",
            SearchFilters.messages(term("  kilter   board ")).toJson(),
        )
    }

    @Test
    fun theFilter_inOneRoom_andThePageBeforeATime() {
        assertEquals(
            """{"kinds":[9,40002,45001,45003],"#h":["$room"],"until":1760000000,"limit":50,"search":"tape","search_sort":"newest","search_mode":"prefix"}""",
            SearchFilters.messages(term("tape"), room, until = 1_760_000_000).toJson(),
        )
    }

    @Test
    fun theChangesFilter_asksForEditsAndDeletionsOfThoseMessagesInTheirRooms() {
        val found = listOf(msg(1, "a", 10), msg(2, "b", 20, channel = other)).mapNotNull { CommunityMessage.fromEvent(it) }
        assertEquals(
            """{"kinds":[5,9005,40003],"#h":["$room","$other"],"#e":["${CommunityTestEvents.id(1)}","${CommunityTestEvents.id(2)}"],"limit":1000}""",
            SearchFilters.changes(found).toJson(),
        )
    }

    @Test
    fun aPage_isFilteredLikeTheTimeline_newestFirst() = runTest {
        val shown = msg(1, "Kilter heute?", 100)
        val newer = msg(2, "Kilter morgen", 200, channel = other, kind = CommunityKinds.FORUM_POST)
        val byHidden = msg(3, "kilter spam", 300, author = carol)
        val elsewhere = msg(4, "kilter archived", 400, channel = gone)
        val deleted = msg(5, "kilter typo", 500)
        val editedAway = msg(6, "kilter old", 600)
        val editedKept = msg(7, "kilter first", 700)
        val reaction = CommunityTestEvents.event(CommunityKinds.REACTION, listOf(listOf("h", room), listOf("e", shown.id)), "+", id = CommunityTestEvents.id(8), createdAt = 800)
        val answer = listOf(editedKept, editedAway, deleted, elsewhere, byHidden, newer, shown, reaction)
        val aux = listOf(
            CommunityTestEvents.event(CommunityKinds.DELETION, listOf(listOf("h", room), listOf("e", deleted.id)), id = CommunityTestEvents.id(20)),
            CommunityTestEvents.event(CommunityKinds.STREAM_MESSAGE_EDIT, listOf(listOf("h", room), listOf("e", editedAway.id)), "other words", id = CommunityTestEvents.id(21), createdAt = 650),
            CommunityTestEvents.event(CommunityKinds.STREAM_MESSAGE_EDIT, listOf(listOf("h", room), listOf("e", editedKept.id)), "kilter second", id = CommunityTestEvents.id(22), createdAt = 750),
        )
        var changesAsked: RelayFilter? = null
        val page = search(answer, changes = { changesAsked = it; aux }, hidden = setOf(carol)).messages(term("kilter"), null, null)

        assertEquals(listOf(editedKept.id, newer.id, shown.id), page.messages.map { it.id })
        assertEquals("kilter second", page.messages.first().displayContent)
        assertEquals(100L, page.until, "the next page starts at the oldest event the relay sent")
        assertFalse(page.hasMore, "fewer than a page")
        assertEquals(answer.mapTo(HashSet()) { it.id }, page.ids)
        assertEquals(listOf(CommunityKinds.DELETION, CommunityKinds.GROUP_DELETE_EVENT, CommunityKinds.STREAM_MESSAGE_EDIT), changesAsked?.kinds)
    }

    @Test
    fun aFullPage_hasMore_andChangesThatFail_leaveTheTextTheRelayFound() = runTest {
        val answer = (1..SearchFilters.PAGE).map { msg(it, "tape $it", 1_000L + it) }
        val page = search(answer, changes = { throw CommunityException("timeout: no answer from the relay") }).messages(term("tape"), room, 2_000)
        assertTrue(page.hasMore)
        assertEquals(SearchFilters.PAGE, page.messages.size)
        assertEquals(1_001L, page.until)
    }

    @Test
    fun aRoomSearch_keepsOnlyThatRoom_andAnEmptyAnswerAsksForNoChanges() = runTest {
        var changes = 0
        val asked = mutableListOf<RelayFilter>()
        val page = search(listOf(msg(1, "tape", 10, channel = other)), changes = { changes++; emptyList() }, asked = asked).messages(term("tape"), room, null)
        assertTrue(page.messages.isEmpty())
        assertEquals(listOf(room), asked.single().tags['h'])
        assertEquals(0, changes)
        assertTrue(search().messages(term("tape"), null, null).let { it.messages.isEmpty() && !it.hasMore && it.until == null })
    }

    @Test
    fun rooms_matchNameAndTopic_withoutCaseAndAccents_nameFirst() {
        val list = listOf(
            channel("r1", "Café Kletterbär"),
            channel("r2", "allgemein", topic = "Alles rund ums Klettern im CAFÉ"),
            channel("r3", "Training"),
            channel("r4", "cafe-offen", member = false),
        )
        assertEquals(listOf("r1", "r4", "r2"), CommunitySearch.matchRooms(list, term("cafe")).map { it.channel.id })
        assertEquals(listOf("r1"), CommunitySearch.matchRooms(list, term("KLETTERBAR")).map { it.channel.id })
        assertEquals(listOf("r2"), CommunitySearch.matchRooms(list, term("allgemein klettern")).map { it.channel.id })
        assertTrue(CommunitySearch.matchRooms(list, term("bouldern")).isEmpty())
    }

    private fun dm(id: String, name: String, hidden: Boolean) = RoomListItem(
        CommunityChannel(
            id, name, ChannelType.DM, "", null, isPrivate = true, isHidden = true, isArchived = false, joinRole = null, labels = emptyList(),
            creator = ALICE, createdAt = null, revisionAt = 1, participants = listOf(ALICE, BOB),
        ),
        isMember = true,
        lastActivityAt = null,
        dmHidden = hidden,
    )

    @Test
    fun dms_areSearchedLikeRooms_unlessTheUserHidThem_andAreNoRoomResult() = runTest {
        val open = "3f2e3d4c-0000-4000-8000-000000000003"
        val hiddenDm = "4f2e3d4c-0000-4000-8000-000000000004"
        val list = rooms + dm(open, "Kilter DM", hidden = false) + dm(hiddenDm, "Kilter DM", hidden = true)
        val inDm = msg(1, "Kilter morgen?", 100, channel = open)
        val inHidden = msg(2, "Kilter heute?", 200, channel = hiddenDm)
        val page = search(listOf(inHidden, inDm), roomList = list).messages(term("kilter"), null, null)
        assertEquals(listOf(inDm.id), page.messages.map { it.id }, "a hidden DM stays out, as in the list")
        assertEquals(listOf(other), CommunitySearch.matchRooms(list, term("kilter")).map { it.channel.id })
    }

    @Test
    fun terms_needTwoCharacters_andMatchWordsInAnyOrder() {
        assertNull(SearchTerm.of(" a "))
        assertNull(SearchTerm.of(""))
        val t = term("Board  KILTER")
        assertEquals("Board KILTER", t.text)
        assertTrue(t.matches("Kilter-Board heute"))
        assertFalse(t.matches("Kilter heute"))
        assertEquals(listOf(0..3, 5..10), term("über kilter").ranges("Über Kilter"))
        assertEquals(listOf(0..5), term("kil kilter").ranges("Kilterboard"))
    }

    @Test
    fun aSnippet_startsNearTheFirstMatch_onOneLine() {
        val long = "Erst kommt ein langer Satz über das Wetter und die Anfahrt zur Halle,\nund dann geht es um das Kilterboard."
        val s = SearchSnippet.of(long, term("kilterboard"))
        assertTrue(s.text.startsWith("…"), s.text)
        assertFalse('\n' in s.text)
        assertEquals("Kilterboard", s.text.substring(s.bold.single()))
        assertEquals(listOf(0..3), SearchSnippet.of("Tape mitbringen", term("tape")).bold)
    }

    @Test
    fun people_areFoundOnTheServer_withoutTheUser_orAmongTheKnownOnesOffline() = runTest {
        val mira = CommunityTestEvents.event(CommunityKinds.PROFILE, emptyList(), """{"display_name":"Mira Stein"}""", pubkey = ALICE, id = CommunityTestEvents.id(40))
        val me = CommunityTestEvents.event(CommunityKinds.PROFILE, emptyList(), """{"display_name":"Mirko"}""", pubkey = BOB, id = CommunityTestEvents.id(41))
        var asked: Pair<String, Int>? = null
        val online = search(people = { q, n -> asked = q to n; listOf(mira, me, mira) }).people(term("Mi"), online = true)
        assertEquals(listOf(ALICE), online.map { it.pubkey })
        assertEquals("Mi" to CommunitySearch.PEOPLE_LIMIT, asked)

        val known = mapOf(
            ALICE to CommunityProfile(ALICE, "Mira Stein", null, null, 1),
            carol to CommunityProfile(carol, null, "jörg", null, 1),
            BOB to CommunityProfile(BOB, "Mirko", null, null, 1),
        )
        val offline = search(profiles = known, people = { _, _ -> error("offline: no request") })
        assertEquals(listOf(ALICE), offline.people(term("mi"), online = false).map { it.pubkey })
        assertEquals(listOf(carol), offline.people(term("JORG"), online = false).map { it.pubkey })
    }

    @Test
    fun theLikePattern_isTheLongestWord_withAnythingButLettersAndDigitsAsWildcards_inTheText() {
        assertEquals(inText("Kilterboard"), CommunitySearch.likePattern(term("Über Kilterboard")))
        assertEquals(inText("bung"), CommunitySearch.likePattern(term("Übung")))
        assertEquals(inText("40%Wand"), CommunitySearch.likePattern(term("40°-Wand")))
        assertEquals(inText(""), CommunitySearch.likePattern(term("ää")))
    }

    /** What [CommunitySearch.likePattern] builds around [word]: from the text's start to the signature. */
    private fun inText(word: String) = "%\"content\":\"%$word%\",\"sig\":\"%"

    @Test
    fun theLikePattern_matchesTheTextOnly_notTheHexOrTheJsonsOwnNames() {
        fun like(word: String) = Regex(CommunitySearch.likePattern(term(word)).split('%').joinToString(".*") { Regex.escape(it) }, RegexOption.IGNORE_CASE)
        val hex = msg(1, "Projekt", 100, channel = "6a6a6a6a-0000-4000-8000-000000000001")
            .copy(id = "6a".repeat(32), pubkey = "6a".repeat(32), sig = "6a".repeat(64))
        assertTrue("6a" in hex.toJson() && "kind" in hex.toJson() && "tags" in hex.toJson())
        assertFalse(like("6a").matches(hex.toJson()))
        assertFalse(like("Kind").matches(hex.toJson()))
        assertFalse(like("Tag").matches(hex.toJson()))
        assertTrue(like("6a").matches(msg(2, "Heute 6A+ geschafft", 100).toJson()))
        assertTrue(like("Tag").matches(msg(3, "Zwei Tage frei", 100).toJson()))
        // Quotes in a tag or in the text are escaped, so they cannot pass for the text's start or end.
        val forged = msg(4, "Projekt", 100, tags = listOf(listOf("t", """"content":"6a","sig":"""")))
        assertFalse(like("6a").matches(forged.toJson()))
        val quoted = msg(5, """Er sagt ","sig":" dazu""", 100)
        assertTrue(like("dazu").matches(quoted.toJson()))
    }

    /** [MemoryCache] with the SQL query's rules: room views only, LIKE over the stored JSON, newest views first. */
    private class LikeCache(val inner: MemoryCache = MemoryCache()) : CommunityCache by inner {
        val patterns = mutableListOf<String>()
        override suspend fun viewsMatching(pattern: String, room: String?, limit: Int): List<CacheView> {
            patterns += pattern
            val regex = Regex(pattern.split('%').joinToString(".*") { Regex.escape(it) }, RegexOption.IGNORE_CASE)
            return inner.views.filter { (view, rows) -> view.room.isNotEmpty() && (room == null || view.room == room) && rows.values.any { regex.matches(it.toJson()) } }
                .entries.sortedByDescending { (_, rows) -> rows.values.maxOf { it.createdAt } }
                .map { it.key }
                .take(limit)
        }
    }

    @Test
    fun offline_searchesTheCache_withTheSameFilters() = runTest {
        val cache = LikeCache()
        val found = msg(1, "Wer ist heute am Kilterboard?", 100)
        val deleted = msg(2, "kilterboard kaputt", 200)
        val byHidden = msg(3, "kilterboard spam", 300, author = carol)
        val edited = msg(4, "Ich bringe Tape mit", 400)
        val reply = msg(5, "Kilterboard ab 19 Uhr", 500, tags = listOf(listOf("e", found.id, "", "reply")))
        val notInList = msg(6, "kilterboard alt", 600, channel = gone)
        cache.inner.put(
            CacheView.stream(room), found, deleted, byHidden, edited,
            CommunityTestEvents.event(CommunityKinds.DELETION, listOf(listOf("h", room), listOf("e", deleted.id)), id = CommunityTestEvents.id(20)),
            CommunityTestEvents.event(CommunityKinds.STREAM_MESSAGE_EDIT, listOf(listOf("h", room), listOf("e", edited.id)), "Tape fürs Kilterboard", id = CommunityTestEvents.id(21), createdAt = 450),
        )
        cache.inner.put(CacheView.thread(room, found.id), found, reply)
        cache.inner.put(CacheView.stream(gone), notInList)
        cache.inner.put(CacheView.PROFILES, CommunityTestEvents.event(CommunityKinds.PROFILE, emptyList(), """{"name":"kilterboard"}""", id = CommunityTestEvents.id(30)))

        val s = search(cache = cache, hidden = setOf(carol))
        assertEquals(listOf(reply.id, edited.id, found.id), s.cachedMessages(term("KILTERBOARD"), null).map { it.id })
        assertEquals(inText("KILTERBOARD"), cache.patterns.last())
        assertEquals(listOf(reply.id, edited.id, found.id), s.cachedMessages(term("kilterboard"), room).map { it.id })
        assertTrue(s.cachedMessages(term("kilterboard"), other).isEmpty())
        assertTrue(search(cache = null).cachedMessages(term("kilterboard"), null).isEmpty())
    }

    @Test
    fun offline_aBrokenCacheFindsNothing() = runTest {
        val broken = object : CommunityCache by MemoryCache() {
            override suspend fun viewsMatching(pattern: String, room: String?, limit: Int): List<CacheView> = error("disk broken")
        }
        assertTrue(search(cache = broken).cachedMessages(term("tape"), null).isEmpty())
    }

    @Test
    fun peopleSearch_postsTheRelaysBody_signedForThatUrlAndBody() = runTest {
        val mira = CommunityTestEvents.event(CommunityKinds.PROFILE, emptyList(), """{"display_name":"Mira"}""", pubkey = ALICE, id = CommunityTestEvents.id(40))
        val note = msg(41, "not a profile", 10)
        val forged = mira.copy(id = CommunityTestEvents.id(42))
        val http = RecordingHttp(HttpResult(200, "[" + listOf(mira, note, forged).joinToString(",") { it.toJson() } + "]"))
        val signer = FakeSigner()
        val api = CommunityApi(CommunityEndpoint("community.example"), http, signer, { it.id != forged.id }, { 1_800_000_000 })

        assertEquals(listOf(mira), api.searchProfiles("Mi", 20))
        assertEquals("https://community.example/profiles/search", http.url)
        assertEquals("""{"query":"Mi","limit":20}""", http.body)
        assertEquals("application/json", http.headers["Content-Type"])
        val auth = CommunityEvent.fromJson(Base64.decode(http.headers.getValue("Authorization").removePrefix("Nostr ")).decodeToString())
        assertNotNull(auth)
        assertEquals(CommunityKinds.HTTP_AUTH, auth.kind)
        assertEquals("https://community.example/profiles/search", auth.tagValue("u"))
        assertEquals("POST", auth.tagValue("method"))
        assertEquals(sha256Hex(http.body!!.encodeToByteArray()), auth.tagValue("payload"))
    }

    @Test
    fun peopleSearch_failsOnAnErrorOrAnAnswerThatIsNoList() = runTest {
        for (answer in listOf(HttpResult(403, """{"error":"relay_membership_required"}"""), HttpResult(429, """{"error":"rate-limited"}"""), HttpResult(200, """{"error":"x"}"""))) {
            val api = CommunityApi(CommunityEndpoint("community.example"), RecordingHttp(answer), FakeSigner(), { true }, { 1_800_000_000 })
            val e = assertFailsWith<CommunityException> { api.searchProfiles("Mira", 20) }
            assertFalse("Mira" in e.message.orEmpty(), "the error does not repeat the query")
        }
    }

    private class RecordingHttp(private val answer: HttpResult) : CommunityHttp {
        var url: String? = null
        var body: String? = null
        var headers: Map<String, String> = emptyMap()
        override suspend fun get(url: String, headers: Map<String, String>): HttpResult = error("no GET")
        override suspend fun post(url: String, body: String, headers: Map<String, String>): HttpResult {
            this.url = url
            this.body = body
            this.headers = headers
            return answer
        }
    }
}
