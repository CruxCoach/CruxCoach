package com.cruxcoach.android.nostr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ManifestRelayConfigTest {
    @Test
    fun `0_2_2 reads the operator controlled manifest relay`() {
        assertTrue(
            NostrConfig.MANIFEST_RELAYS.contains(
                "wss://blossom.cruxcoach.org/nostr",
            ),
        )
        assertEquals(6, NostrConfig.MANIFEST_RELAYS.distinct().size)
    }

    @Test
    fun `the relay that is gone made room for one that holds the catalogues`() {
        assertFalse("wss://nostr-pub.wellorder.net" in NostrConfig.MANIFEST_RELAYS)
        assertTrue("wss://relay.ditto.pub" in NostrConfig.MANIFEST_RELAYS)
    }
}
