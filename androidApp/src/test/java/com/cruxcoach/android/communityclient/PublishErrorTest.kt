package com.cruxcoach.android.communityclient

import org.junit.Test
import kotlin.test.assertEquals

class PublishErrorTest {
    /** The relay's NIP-01 prefix picks the text; the rest of its message never reaches the screen. */
    @Test
    fun relayMessages_mapToTheTextsTheScreenShows() {
        assertEquals(PublishError.NETWORK, publishErrorOf("offline: not connected to the community"))
        assertEquals(PublishError.NETWORK, publishErrorOf("timeout: no answer from the relay"))
        assertEquals(PublishError.NETWORK, publishErrorOf("auth-required: sign in first"))
        assertEquals(PublishError.RATE_LIMITED, publishErrorOf("rate-limited: quota exceeded; retry in 3s"))
        assertEquals(PublishError.NOT_ALLOWED, publishErrorOf("restricted: not a member of this channel"))
        assertEquals(PublishError.NOT_ALLOWED, publishErrorOf("blocked: banned"))
        assertEquals(PublishError.REFUSED, publishErrorOf("invalid: bad tags"))
        assertEquals(PublishError.REFUSED, publishErrorOf(""))
        assertEquals(PublishError.REFUSED, publishErrorOf("something without a prefix"))
        // The one reason with a text of its own: a room's only owner cannot leave it.
        assertEquals(PublishError.ONLY_OWNER, publishErrorOf("invalid: cannot remove the last owner"))
        assertEquals(PublishError.NOT_ALLOWED, publishErrorOf("blocked: cannot remove the last owner"))
    }

    /** Amber's silence is told from a refusal, thrown now or kept on a message, and both can be tried again. */
    @Test
    fun noAnswerFromAmber_isNoRefusal() = kotlinx.coroutines.runBlocking {
        assertEquals(PublishError.SIGN_NO_ANSWER, publishErrorOf(com.cruxcoach.communityclient.SIGNER_NO_ANSWER))
        assertEquals(PublishError.SIGN_NO_ANSWER, publishError { throw com.cruxcoach.communityclient.SignerNoAnswerException() })
        assertEquals(PublishError.SIGN_REFUSED, publishError { throw com.cruxcoach.communityclient.SignerRefusedException() })
        assertEquals(
            setOf(PublishError.SIGN_NO_ANSWER, PublishError.SIGN_REFUSED, PublishError.NETWORK, PublishError.RATE_LIMITED),
            PublishError.entries.filter { it.retryHelps }.toSet(),
        )
    }
}
