package com.cruxcoach.communityclient

import com.cruxcoach.communityclient.CommunityTestEvents.ALICE
import com.cruxcoach.communityclient.CommunityTestEvents.BOB
import com.cruxcoach.communityclient.CommunityTestEvents.RELAY
import com.cruxcoach.communityclient.CommunityTestEvents.id
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Names for a notification while the app is open (device round 3b, D3-3): a sender the relay
 * answered without a profile is not waited for (it was a full second for every notification), a
 * name the relay has comes as soon as it answers, and an open query is waited for at most the
 * given time. Made-up keys and names.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CommunityProfileWaitTest {
    private val factory = FakeSocketFactory()
    private val signer = FakeSigner(BOB)
    private val carol = "c3".repeat(32)
    private val answered = HashSet<String>()

    private val http = object : CommunityHttp {
        override suspend fun get(url: String, headers: Map<String, String>) = HttpResult(200, """{"self":"$RELAY"}""")
        override suspend fun post(url: String, body: String, headers: Map<String, String>) = HttpResult(200, "[]")
    }

    private fun TestScope.signedIn(): Pair<CommunityClient, CoroutineScope> {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val client = CommunityClient(CommunityEndpoint("community.example"), factory, http, signer, { true }, { 1_800_000_000L }, scope)
        client.start()
        runCurrent()
        factory.last.listener.onOpen()
        factory.last.listener.onMessage("""["AUTH","c"]""")
        runCurrent()
        factory.last.listener.onMessage("""["OK","${signer.signed.last { it.kind == CommunityKinds.AUTH }.id}",true,""]""")
        runCurrent()
        return client to scope
    }

    /** The profile queries sent so far: subscription id → the keys asked for. */
    private fun profileQueries(): Map<String, List<String>> = factory.last.frames("REQ").associate { frame ->
        val parts = CommunityJson.parseToJsonElement(frame).jsonArray
        val filter = parts[2].jsonObject
        val kinds = filter["kinds"]?.jsonArray?.map { it.jsonPrimitive.int }.orEmpty()
        parts[1].jsonPrimitive.content to if (kinds == listOf(CommunityKinds.PROFILE)) filter["authors"]!!.jsonArray.map { it.jsonPrimitive.content } else emptyList()
    }.filterValues { it.isNotEmpty() }

    /** Answers the profile queries not answered yet with the [profiles] of the keys they ask for. */
    private fun TestScope.answerProfiles(vararg profiles: CommunityEvent) {
        for ((sub, keys) in profileQueries()) {
            if (!answered.add(sub)) continue
            profiles.filter { it.pubkey in keys }.forEach { factory.last.listener.onMessage("""["EVENT","$sub",${it.toJson()}]""") }
            factory.last.listener.onMessage("""["EOSE","$sub"]""")
        }
        runCurrent()
    }

    private fun profile(of: String, name: String) =
        CommunityTestEvents.event(CommunityKinds.PROFILE, emptyList(), """{"name":"$name"}""", pubkey = of, id = id(500))

    @Test
    fun aSenderTheRelayHasNoProfileFor_isNotWaitedFor_andNotAskedAgain() = runTest {
        val (client, scope) = signedIn()
        val started = currentTime
        val first = async { client.awaitProfiles(setOf(ALICE), WAIT_MS) }
        runCurrent()
        answerProfiles()
        assertTrue(first.isCompleted, "the answer came: nothing left to wait for")
        assertEquals(emptyMap(), first.await())
        assertEquals(started, currentTime)

        val asked = profileQueries().size
        val again = async { client.awaitProfiles(setOf(ALICE), WAIT_MS) }
        runCurrent()
        assertTrue(again.isCompleted, "known to have no profile: no wait at all")
        assertEquals(emptyMap(), again.await())
        assertEquals(asked, profileQueries().size, "and no second query")
        client.stop()
        scope.cancel()
    }

    @Test
    fun aName_comesAsSoonAsTheRelayAnswers() = runTest {
        val (client, scope) = signedIn()
        val started = currentTime
        val names = async { client.awaitProfiles(setOf(ALICE, carol), WAIT_MS) }
        runCurrent()
        answerProfiles(profile(carol, "Leiste"))
        assertTrue(names.isCompleted)
        assertEquals(mapOf(carol to "Leiste"), names.await().mapValues { it.value.label })
        assertEquals(started, currentTime)
        client.stop()
        scope.cancel()
    }

    @Test
    fun aQueryAnotherScreenStarted_isWaitedFor_untilItsAnswer() = runTest {
        val (client, scope) = signedIn()
        client.requestProfiles(listOf(ALICE))
        runCurrent()
        val names = async { client.awaitProfiles(setOf(ALICE), WAIT_MS) }
        runCurrent()
        assertFalse(names.isCompleted, "the query is still open")
        advanceTimeBy(WAIT_MS / 2)
        answerProfiles(profile(ALICE, "Sloper"))
        assertTrue(names.isCompleted)
        assertEquals("Sloper", names.await()[ALICE]?.label)
        client.stop()
        scope.cancel()
    }

    @Test
    fun noAnswer_isWaitedForAtMostTheGivenTime() = runTest {
        val (client, scope) = signedIn()
        val names = async { client.awaitProfiles(setOf(ALICE), WAIT_MS) }
        runCurrent()
        advanceTimeBy(WAIT_MS - 1)
        assertFalse(names.isCompleted)
        advanceTimeBy(2)
        assertTrue(names.isCompleted)
        assertEquals(emptyMap(), names.await())
        client.stop()
        scope.cancel()
    }

    private companion object {
        const val WAIT_MS = 1_000L
    }
}
