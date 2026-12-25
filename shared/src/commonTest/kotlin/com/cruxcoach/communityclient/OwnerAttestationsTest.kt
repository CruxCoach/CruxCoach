package com.cruxcoach.communityclient

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The shape of NIP-OA `auth` tags and conditions as Buzz's nip_oa.dart accepts them. The
 * signatures here are stand-ins; OwnerAttestationVectorsTest (androidApp) checks real ones.
 */
class OwnerAttestationsTest {
    private val agent = "c6047f9441ed7d6d3045406e95c07cd85c778e4b8cef3ca7abac09b95c709ee5"
    private val owner = "79be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798"
    private val sig = "8b".repeat(64)

    @Test
    fun conditions_mustBeCanonical() {
        assertEquals(emptyList(), OwnerAttestations.clauses(""))
        assertEquals(
            listOf(
                OwnerAttestations.Clause(OwnerAttestations.Clause.Field.KIND, 0),
                OwnerAttestations.Clause(OwnerAttestations.Clause.Field.BEFORE, 4_294_967_295),
                OwnerAttestations.Clause(OwnerAttestations.Clause.Field.AFTER, 1),
            ),
            OwnerAttestations.clauses("kind=0&created_at<4294967295&created_at>1"),
        )
        listOf(
            "kind=1&", "&kind=1", "kind=1&&kind=1", "kind=01", "kind=65536", "created_at<4294967296", "kind = 1",
            "kind=1 ", "Kind=1", "created_at=5", "kind=-1", "kind=+1", "kind=", "content=x", "kind=\uff11",
        ).forEach { assertNull(OwnerAttestations.clauses(it), it) }
    }

    @Test
    fun theOwnerSigns_theSpecsPreimage() {
        var signed: Pair<String, String>? = null
        val owners = OwnerAttestations({ key, digest, s -> signed = key to digest.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }; s == sig }, { true })
        assertEquals(owner, owners.verifiedTagOwner(listOf(listOf("auth", owner, "kind=1&created_at<1713957000", sig)), agent))
        assertEquals(owner to "08cdecd55af4c28d3801fd69615dcf5cc04fab3bc134b38a840bf157197069a6", signed)
    }

    @Test
    fun aTagOutOfShape_isNeverChecked() {
        var checks = 0
        val owners = OwnerAttestations({ _, _, _ -> checks++; true }, { true })
        val tag = listOf("auth", owner, "", sig)
        listOf(
            listOf(tag, tag),
            listOf(tag, listOf("auth")),
            listOf(tag.take(3)),
            listOf(tag + "x"),
            listOf(listOf("auth", owner.uppercase(), "", sig)),
            listOf(listOf("auth", owner, "", sig.dropLast(2))),
            listOf(listOf("auth", agent, "", sig)),
            listOf(listOf("auth", owner, "kind=1&", sig)),
        ).forEach { tags -> assertNull(owners.verifiedTagOwner(tags, agent), tags.toString()) }
        assertEquals(0, checks)
        assertNull(OwnerAttestations(null, { true }).verifiedTagOwner(listOf(tag), agent), "without a verifier nothing verifies")
    }

    @Test
    fun aProfile_mustMeetItsConditions_andVerifyItself() {
        val owners = OwnerAttestations({ _, _, _ -> true }, { true })
        fun profile(conditions: String, kind: Int = CommunityKinds.PROFILE, createdAt: Long = 1_000) =
            CommunityEvent(conditions.hashCode().toString(16).padStart(64, '0'), agent, createdAt, kind, listOf(listOf("auth", owner, conditions, sig)), "{}", sig)
        assertEquals(owner, owners.verifiedOwner(profile("kind=0&created_at>999&created_at<1001")))
        assertNull(owners.verifiedOwner(profile("kind=1")))
        assertNull(owners.verifiedOwner(profile("created_at<1000")))
        assertNull(owners.verifiedOwner(profile("created_at>1000")))
        assertNull(owners.verifiedOwner(profile("", kind = 1)), "owners come from profiles only")
        assertNull(OwnerAttestations({ _, _, _ -> true }, { false }).verifiedOwner(profile("")), "an event that does not verify")
    }
}
