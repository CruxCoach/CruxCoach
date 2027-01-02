package com.cruxcoach.communityclient

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The Buzz identity-naming rule (contract v1), with cases from the Buzz fixtures at d676c7b
 * (mobile/test/shared/identity_names/identity-names.fixtures.json). The npub here is a stand-in
 * that ends in the key's last characters; the real suffixes are checked in the app's people test.
 */
class IdentityNamesTest {
    private val logan = "1".repeat(64)
    private val wes = "2".repeat(64)
    private val a = "a".repeat(64)
    private val b = "b".repeat(64)
    private val c = "c".repeat(64)

    /** "npub1" + the key: the suffix is the key's end, so `…aaaa` gives "aaaa". */
    private fun npub(key: String) = "npub1$key"

    private fun resolve(vararg ids: NamingIdentity, viewer: String? = logan, candidates: Collection<String>? = null) =
        IdentityNames.resolve(ids.toList(), viewer, candidates, ::npub).mapValues { it.value.name }

    private val owners = arrayOf(NamingIdentity(logan, "Logan"), NamingIdentity(wes, "Wes"))

    @Test
    fun twoPeopleWithOneName_bothGetAKeySuffix() {
        assertEquals(mapOf(a to "Honey · aaaa", b to "Honey · bbbb"), resolve(*owners, NamingIdentity(a, "Honey"), NamingIdentity(b, "Honey"), candidates = listOf(a, b)))
    }

    @Test
    fun theViewerKeepsTheirName_againstAnotherPerson() {
        assertEquals(
            mapOf(logan to "Honey", b to "Honey · bbbb"),
            resolve(NamingIdentity(logan, "Honey"), NamingIdentity(b, "Honey"), candidates = listOf(logan, b)),
        )
    }

    @Test
    fun aPersonBeforeMyAgent_beforeOthersAgents() {
        val names = resolve(
            *owners,
            NamingIdentity(c, "Honey"),
            NamingIdentity(a, "Honey", isAgent = true, owner = logan),
            NamingIdentity(b, "Honey", isAgent = true, owner = wes),
            candidates = listOf(c, a, b),
        )
        assertEquals(mapOf(c to "Honey", a to "Honey (agent)", b to "Wes’s Honey"), names)
    }

    @Test
    fun agentsOfOneOwner_getTheOwnerAndASuffix() {
        val names = resolve(
            *owners,
            NamingIdentity(a, "Honey", isAgent = true, owner = wes),
            NamingIdentity(b, "Honey", isAgent = true, owner = wes),
            candidates = listOf(a, b),
        )
        assertEquals(mapOf(a to "Wes’s Honey · aaaa", b to "Wes’s Honey · bbbb"), names)
    }

    @Test
    fun aSuffixGrows_onlyWhereItStillCollides() {
        val x = "0".repeat(59) + "1bbbb"
        val y = "0".repeat(59) + "2bbbb"
        val names = IdentityNames.resolve(
            listOf(NamingIdentity(x, "Tom"), NamingIdentity(y, "Tom"), NamingIdentity(a, "Tom")), viewer = null, candidates = null, npubOf = ::npub,
        )
        assertEquals(ResolvedName("Tom · 1bbbb", "1bbbb"), names[x])
        assertEquals(ResolvedName("Tom · 2bbbb", "2bbbb"), names[y])
        assertEquals(ResolvedName("Tom · aaaa", "aaaa"), names[a], "unique after the first round")
    }

    @Test
    fun namesAreTrimmed_butNotCaseFolded() {
        assertEquals(mapOf(a to "Honey", b to "honey"), resolve(NamingIdentity(a, "\ufeff Honey\u00a0"), NamingIdentity(b, "honey")))
        assertEquals(mapOf(a to "Honey · aaaa", b to "Honey · bbbb"), resolve(NamingIdentity(a, " Honey "), NamingIdentity(b, "Honey")))
        assertEquals("\u0085x", IdentityNames.trim("\u0085x "), "U+0085 is no contract space")
    }

    @Test
    fun aUniqueName_staysPlain_andOwnersOnlyLendTheirNames() {
        val names = IdentityNames.resolve(listOf(*owners, NamingIdentity(a, "Honey", isAgent = true, owner = wes)), logan, listOf(a), ::npub)
        assertEquals(mapOf(a to ResolvedName("Honey")), names)
        assertNull(names[wes])
    }

    @Test
    fun theWording_isTheCallers() {
        val german = AgentWording({ owner, name -> "$name von $owner" }, { name -> "$name (Agent)" })
        val names = IdentityNames.resolve(
            listOf(*owners, NamingIdentity(c, "Honey"), NamingIdentity(b, "Honey", isAgent = true, owner = wes)), logan, listOf(c, b), ::npub, german,
        )
        assertEquals("Honey von Wes", names[b]?.name)
        assertEquals("Honey", names[c]?.name)
    }
}
