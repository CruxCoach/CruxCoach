package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.CommunityEvent
import com.cruxcoach.communityclient.CommunityKinds
import com.cruxcoach.communityclient.CommunityProfile
import com.cruxcoach.communityclient.OwnerAttestations
import com.cruxcoach.communityclient.UnsignedEvent
import com.cruxcoach.communityclient.sha256Hex
import fr.acinq.secp256k1.Secp256k1
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NIP-OA at Buzz d676c7b, with real BIP-340 signatures: the spec's vectors, and a profile is an
 * agent's only when its one `auth` tag verifies (Buzz nip_oa.dart verifiedProfileOaOwnerPubkey).
 * The keys are the spec's (secrets 1 and 2), no real ones.
 */
class OwnerAttestationVectorsTest {
    private val owners = OwnerAttestations(JvmSchnorrVerifier, JvmTestVerifier)
    private val agentSigner = JvmTestSigner.fromHex(AGENT_SECRET)

    private fun authTag(conditions: String, signer: String = OWNER_SECRET, owner: String = OWNER, agent: String = AGENT): List<String> {
        val digest = sha256Hex(OwnerAttestations.preimage(agent, conditions).toByteArray()).hexToBytes()
        return listOf("auth", owner, conditions, Secp256k1.get().signSchnorr(digest, signer.hexToBytes(), ByteArray(32)).toHex())
    }

    private fun profile(vararg tags: List<String>, kind: Int = CommunityKinds.PROFILE, createdAt: Long = CREATED_AT): CommunityEvent = runBlocking {
        agentSigner.sign(UnsignedEvent(createdAt = createdAt, kind = kind, tags = tags.toList(), content = """{"name":"Routenhelfer"}"""))
    }

    @Test
    fun theSpecVector_verifies() {
        assertEquals(AGENT, agentSigner.pubkey)
        assertEquals(
            "08cdecd55af4c28d3801fd69615dcf5cc04fab3bc134b38a840bf157197069a6",
            sha256Hex(OwnerAttestations.preimage(AGENT, SPEC_CONDITIONS).toByteArray()),
        )
        assertEquals(OWNER, owners.verifiedTagOwner(listOf(SPEC_TAG), AGENT))
        val example = CommunityEvent(
            "d892a65e7677e0554ebb70ee16deeb6a0727dba46450fb4bc001291d7bff971b", AGENT, 1_713_956_400, 1, listOf(SPEC_TAG),
            "owner-attested agent event",
            "7fd38992b70b5e9e113644e51b4c8ee2227f3bdd402b1855f8786c0600394ab3ec2621742a7bad0b0000b93d4d1ae6e39525f286a3c1029f43f46c3359a6c76f",
        )
        assertTrue("the spec's signed event is valid", JvmTestVerifier.verify(example))
        assertNull("owners come from profiles only", owners.verifiedOwner(example))
        assertNull("kind=1 does not hold for a kind:0", owners.verifiedOwner(profile(SPEC_TAG)))
    }

    @Test
    fun aProfileWithAValidTag_namesItsOwner() {
        assertEquals(OWNER, owners.verifiedOwner(profile(authTag(""))))
        assertEquals(OWNER, owners.verifiedOwner(profile(authTag("kind=0&created_at>1700000000&created_at<1800000000"))))
        val parsed = CommunityProfile.fromEvent(profile(authTag("kind=0")), owners)!!
        assertTrue(parsed.isAgent)
        assertEquals(OWNER, parsed.owner)
    }

    @Test
    fun theSpecsInvalidVectors_andForgedTags_nameNoOwner() {
        val valid = authTag("kind=0")
        assertNull("two auth tags", owners.verifiedOwner(profile(valid, valid)))
        assertNull("two auth tags, one malformed", owners.verifiedOwner(profile(valid, listOf("auth"))))
        assertNull("three elements", owners.verifiedOwner(profile(valid.take(3))))
        assertNull("five elements", owners.verifiedOwner(profile(valid + "x")))
        assertNull("trailing delimiter", owners.verifiedOwner(profile(authTag("kind=1&"))))
        assertNull("leading zero", owners.verifiedOwner(profile(authTag("kind=01"))))
        assertNull("self-attestation", owners.verifiedOwner(profile(authTag("", signer = AGENT_SECRET, owner = AGENT))))
        val good = profile(valid)
        // Fresh checkers: results are kept per event id, and these copies keep the good event's id.
        assertNull("the event's id is wrong", OwnerAttestations(JvmSchnorrVerifier, JvmTestVerifier).verifiedOwner(good.copy(content = """{"name":"Anna"}""")))
        assertNull("the event's sig is wrong", OwnerAttestations(JvmSchnorrVerifier, JvmTestVerifier).verifiedOwner(good.copy(sig = good.sig.reversed())))
        assertNull("the review's forgery: an admin's key and 128 zeros", owners.verifiedOwner(profile(listOf("auth", OWNER, "", "0".repeat(128)))))
        assertNull("signed for another agent", owners.verifiedOwner(profile(authTag("", agent = OWNER_AS_AGENT))))
        assertNull("signed for other conditions", owners.verifiedOwner(profile(authTag("kind=0").let { it.take(2) + "" + it[3] })))
        assertNull("the window has passed", owners.verifiedOwner(profile(authTag("created_at<$CREATED_AT"))))
        assertNull("not yet in the window", owners.verifiedOwner(profile(authTag("created_at>$CREATED_AT"))))
        assertNull("uppercase owner", owners.verifiedOwner(profile(valid.toMutableList().also { it[1] = OWNER.uppercase() })))
        val forged = CommunityProfile.fromEvent(profile(listOf("auth", OWNER, "", "0".repeat(128))), owners)!!
        assertFalse("a forged tag never makes an agent", forged.isAgent)
        assertNull(forged.owner)
        assertFalse("without a verifier no tag counts", CommunityProfile.fromEvent(good)!!.isAgent)
        assertNull(OwnerAttestations(null, JvmTestVerifier).verifiedOwner(good))
    }

    @Test
    fun aProfileIsCheckedOncePerEvent() {
        var checks = 0
        val counted = OwnerAttestations({ pubkey, digest, sig -> checks++; JvmSchnorrVerifier.verify(pubkey, digest, sig) }, JvmTestVerifier)
        val event = profile(authTag("kind=0"))
        repeat(3) { assertEquals(OWNER, counted.verifiedOwner(event)) }
        assertEquals(1, checks)
    }

    private companion object {
        const val OWNER_SECRET = "0000000000000000000000000000000000000000000000000000000000000001"
        const val AGENT_SECRET = "0000000000000000000000000000000000000000000000000000000000000002"
        const val OWNER = "79be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798"
        const val AGENT = "c6047f9441ed7d6d3045406e95c07cd85c778e4b8cef3ca7abac09b95c709ee5"
        const val OWNER_AS_AGENT = "f9308a019258c31049344f85f89d5229b531c845836f99b08601f113bce036f9"
        const val SPEC_CONDITIONS = "kind=1&created_at<1713957000"
        val SPEC_TAG = listOf(
            "auth", OWNER, SPEC_CONDITIONS,
            "8b7df2575caf0a108374f8471722b233c53f9ff827a8b0f91861966c3b9dd5cb2e189eae9f49d72187674c2f5bd244145e10ff86c9f257ffe65a1ee5f108b369",
        )
        const val CREATED_AT = 1_713_956_400L
    }
}
