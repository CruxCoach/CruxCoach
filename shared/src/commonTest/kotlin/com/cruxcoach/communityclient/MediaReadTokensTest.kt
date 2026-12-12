package com.cruxcoach.communityclient

import kotlinx.coroutines.test.runTest
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The media read token: one signature an hour, in memory only, never without a tap where Amber signs. */
class MediaReadTokensTest {
    private class Clock(var now: Long = 1_765_000_000) : UnixClock {
        override fun nowSeconds() = now
    }

    private class RefusingSigner : CommunitySigner {
        var count = 0
        override val pubkey = CommunityTestEvents.BOB
        override suspend fun sign(event: UnsignedEvent): CommunityEvent {
            count++
            throw IllegalStateException("refused")
        }
    }

    private val host = "community.cruxcoach.org"

    @Test
    fun token_isAGetTokenForTheHost_withoutX_anHourLong() = runTest {
        val clock = Clock()
        val signer = FakeSigner()
        val tokens = MediaReadTokens(host, signer, clock) { false }
        val header = assertNotNull(tokens.header())
        assertTrue(header.startsWith("Nostr "))
        val event = signer.signed.single()
        assertEquals(24242, event.kind)
        assertEquals(clock.now - MediaReadTokens.BACKDATE_SECONDS, event.createdAt)
        assertEquals(listOf("get"), event.tags.filter { it[0] == "t" }.map { it[1] })
        assertEquals(listOf(host), event.tags.filter { it[0] == "server" }.map { it[1] })
        assertEquals((event.createdAt + 3600).toString(), event.tags.single { it[0] == "expiration" }[1])
        assertTrue(event.tags.none { it[0] == "x" })
        assertTrue(event.content.isNotBlank())
        // The header carries exactly the signed event, base64 of its JSON (as NIP-98 and the relay's extractor read it).
        assertEquals(event, CommunityJson.decodeFromString(CommunityEvent.serializer(), Base64.decode(header.removePrefix("Nostr ")).decodeToString()))
    }

    @Test
    fun oneSignature_servesManyImages_andIsRenewedBeforeTheHour() = runTest {
        val clock = Clock()
        val signer = FakeSigner()
        val tokens = MediaReadTokens(host, signer, clock) { false }
        val first = tokens.header()
        repeat(50) { assertEquals(first, tokens.header()) }
        assertEquals(1, signer.count)
        val created = signer.signed.single().createdAt
        clock.now = created + MediaReadTokens.RESIGN_AFTER_SECONDS - 1
        assertEquals(first, tokens.header())
        assertEquals(first, tokens.currentHeader())
        clock.now = created + MediaReadTokens.RESIGN_AFTER_SECONDS
        // Five minutes before the relay's hour runs out, the next load signs a new one.
        assertNull(tokens.currentHeader())
        val second = tokens.header()
        assertNotEquals(first, second)
        assertEquals(2, signer.count)
        assertTrue(MediaReadTokens.RESIGN_AFTER_SECONDS + MediaReadTokens.BACKDATE_SECONDS < 3600)
    }

    @Test
    fun amber_neverSignsBeforeTheTap_thenOnceForTheHour() = runTest {
        val clock = Clock()
        val signer = FakeSigner()
        val tokens = MediaReadTokens(host, signer, clock) { true }
        repeat(5) { assertNull(tokens.header()) }
        assertEquals(0, signer.count)
        assertEquals(ReadTokenState.NEEDS_APPROVAL, tokens.state.value)
        assertTrue(tokens.approve())
        assertEquals(1, signer.count)
        assertEquals(ReadTokenState.READY, tokens.state.value)
        assertEquals(1, tokens.approvals.value)
        val header = assertNotNull(tokens.header())
        repeat(20) { assertEquals(header, tokens.header()) }
        // A second tap while the token is fresh asks nothing.
        assertTrue(tokens.approve())
        assertEquals(1, signer.count)
        // An hour later, images wait for the next tap again.
        clock.now += MediaReadTokens.RESIGN_AFTER_SECONDS + 1
        assertNull(tokens.header())
        assertEquals(1, signer.count)
        assertEquals(ReadTokenState.NEEDS_APPROVAL, tokens.state.value)
    }

    @Test
    fun refusedSignature_leavesNoToken_andSaysSo() = runTest {
        val signer = RefusingSigner()
        val tokens = MediaReadTokens(host, signer, Clock()) { true }
        assertFalse(tokens.approve())
        assertEquals(ReadTokenState.REFUSED, tokens.state.value)
        assertNull(tokens.header())
        assertEquals(0, tokens.approvals.value)
        // The key on the phone failing: no token, no exception for the image.
        val local = MediaReadTokens(host, RefusingSigner(), Clock()) { false }
        assertNull(local.header())
    }

    @Test
    fun aRefusedToken_isDropped_andTheTokenNeverShowsInText() = runTest {
        val signer = FakeSigner()
        val tokens = MediaReadTokens(host, signer, Clock()) { false }
        val header = assertNotNull(tokens.header())
        val encoded = header.removePrefix("Nostr ")
        assertFalse(tokens.toString().contains(encoded))
        assertFalse(tokens.toString().contains("Nostr"))
        tokens.invalidate("Nostr something-else")
        assertEquals(header, tokens.currentHeader())
        tokens.invalidate(header)
        assertNull(tokens.currentHeader())
        assertNotEquals(header, tokens.header())
        assertEquals(2, signer.count)
        tokens.clear()
        assertNull(tokens.currentHeader())
    }
}
