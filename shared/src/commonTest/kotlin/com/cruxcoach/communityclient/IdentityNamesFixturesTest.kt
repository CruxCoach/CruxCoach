package com.cruxcoach.communityclient

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * All cases of the Buzz identity-naming fixtures v1 at d676c7b
 * (mobile/test/shared/identity_names/identity-names.fixtures.json), ported literally, through
 * [IdentityNames] with real npubs ([Npub]; the suffixes are the npub's last characters).
 */
class IdentityNamesFixturesTest {
    private class Case(val name: String, val identities: List<NamingIdentity>, val viewer: String?, val candidates: List<String>?, val expected: Map<String, ResolvedName>)

    private fun k(c: String) = c.repeat(64)

    private fun id(pubkey: String, name: String, agent: Boolean = false, owner: String? = null) = NamingIdentity(pubkey, name, agent, owner)

    @Test
    fun theSuffix_isTheEndOfTheRealNpub() {
        assertEquals("npub1424242424242424242424242424242424242424242424242424qamrcaj", Npub.of("a".repeat(64)))
        assertEquals("npub1hwamhwamhwamhwamhwamhwamhwamhwamhwamhwamhwamhwamhwasxw04hu", Npub.of("B".repeat(64)))
        // A NIP-19 test vector (nostr-protocol/nips 19.md).
        assertEquals("npub10elfcs4fr0l0r8af98jlmgdh9c8tcxjvz9qkw038js35mp4dma8qzvjptg", Npub.of("7e7e9c42a91bfef19fa929e5fda1b72e0ebc1a4c1141673e2794234d86addf4e"))
        assertEquals("not a key", Npub.of("not a key"))
    }

    @Test
    fun everyBuzzFixture_givesTheBuzzNames() {
        val failures = CASES.mapNotNull { case ->
            val actual = IdentityNames.resolve(case.identities, case.viewer, case.candidates, Npub::of)
            // The fixtures compare a key-indexed map of lower-case keys.
            val expected = case.expected.mapKeys { it.key.lowercase() }
            if (actual == expected) null else "${case.name}: expected $expected, got $actual"
        }
        assertEquals(0, failures.size, failures.joinToString("\n"))
        assertEquals(31, CASES.size)
    }

    private val CASES = listOf(
        Case(
            "unique_foreign_agent",
            listOf(
                id(k("1"), "Logan"),
                id(k("2"), "Wes"),
                id(k("a"), "Honey", agent = true, owner = k("2")),
            ),
            viewer = k("1"),
            candidates = listOf(k("a")),
            expected = mapOf(
                k("a") to ResolvedName("Honey", null),
            ),
        ),
        Case(
            "human_before_mine_before_others",
            listOf(
                id(k("1"), "Logan"),
                id(k("2"), "Wes"),
                id(k("c"), "Honey"),
                id(k("a"), "Honey", agent = true, owner = k("1")),
                id(k("b"), "Honey", agent = true, owner = k("2")),
            ),
            viewer = k("1"),
            candidates = listOf(k("c"), k("a"), k("b")),
            expected = mapOf(
                k("c") to ResolvedName("Honey", null),
                k("a") to ResolvedName("Honey (agent)", null),
                k("b") to ResolvedName("Wes\u2019s Honey", null),
            ),
        ),
        Case(
            "mine_before_other_agent",
            listOf(
                id(k("1"), "Logan"),
                id(k("2"), "Wes"),
                id(k("a"), "Honey", agent = true, owner = k("1")),
                id(k("b"), "Honey", agent = true, owner = k("2")),
            ),
            viewer = k("1"),
            candidates = listOf(k("a"), k("b")),
            expected = mapOf(
                k("a") to ResolvedName("Honey", null),
                k("b") to ResolvedName("Wes\u2019s Honey", null),
            ),
        ),
        Case(
            "viewer_changes_labels",
            listOf(
                id(k("1"), "Logan"),
                id(k("2"), "Wes"),
                id(k("a"), "Honey", agent = true, owner = k("1")),
                id(k("b"), "Honey", agent = true, owner = k("2")),
            ),
            viewer = k("2"),
            candidates = listOf(k("a"), k("b")),
            expected = mapOf(
                k("a") to ResolvedName("Logan\u2019s Honey", null),
                k("b") to ResolvedName("Honey", null),
            ),
        ),
        Case(
            "my_same_owner_duplicates",
            listOf(
                id(k("1"), "Logan"),
                id(k("2"), "Wes"),
                id(k("a"), "Honey", agent = true, owner = k("1")),
                id(k("b"), "Honey", agent = true, owner = k("1")),
            ),
            viewer = k("1"),
            candidates = listOf(k("a"), k("b")),
            expected = mapOf(
                k("a") to ResolvedName("Honey \u00b7 rcaj", "rcaj"),
                k("b") to ResolvedName("Honey \u00b7 04hu", "04hu"),
            ),
        ),
        Case(
            "other_same_owner_duplicates",
            listOf(
                id(k("1"), "Logan"),
                id(k("2"), "Wes"),
                id(k("a"), "Honey", agent = true, owner = k("2")),
                id(k("b"), "Honey", agent = true, owner = k("2")),
            ),
            viewer = k("1"),
            candidates = listOf(k("a"), k("b")),
            expected = mapOf(
                k("a") to ResolvedName("Wes\u2019s Honey \u00b7 rcaj", "rcaj"),
                k("b") to ResolvedName("Wes\u2019s Honey \u00b7 04hu", "04hu"),
            ),
        ),
        Case(
            "human_and_my_duplicates",
            listOf(
                id(k("1"), "Logan"),
                id(k("2"), "Wes"),
                id(k("c"), "Honey"),
                id(k("a"), "Honey", agent = true, owner = k("1")),
                id(k("b"), "Honey", agent = true, owner = k("1")),
            ),
            viewer = k("1"),
            candidates = listOf(k("c"), k("a"), k("b")),
            expected = mapOf(
                k("c") to ResolvedName("Honey", null),
                k("a") to ResolvedName("Honey (agent) \u00b7 rcaj", "rcaj"),
                k("b") to ResolvedName("Honey (agent) \u00b7 04hu", "04hu"),
            ),
        ),
        Case(
            "viewer_wins_human_collision",
            listOf(
                id(k("1"), "Logan"),
                id(k("2"), "Wes"),
                id(k("1"), "Honey"),
                id(k("b"), "Honey"),
            ),
            viewer = k("1"),
            candidates = listOf(k("1"), k("b")),
            expected = mapOf(
                k("1") to ResolvedName("Honey", null),
                k("b") to ResolvedName("Honey \u00b7 04hu", "04hu"),
            ),
        ),
        Case(
            "equal_priority_humans",
            listOf(
                id(k("1"), "Logan"),
                id(k("2"), "Wes"),
                id(k("a"), "Honey"),
                id(k("b"), "Honey"),
            ),
            viewer = k("1"),
            candidates = listOf(k("a"), k("b")),
            expected = mapOf(
                k("a") to ResolvedName("Honey \u00b7 rcaj", "rcaj"),
                k("b") to ResolvedName("Honey \u00b7 04hu", "04hu"),
            ),
        ),
        Case(
            "literal_owner_prefix",
            listOf(
                id(k("1"), "Logan"),
                id(k("2"), "Wes"),
                id(k("a"), "Honey", agent = true, owner = k("1")),
                id(k("b"), "Honey", agent = true, owner = k("2")),
                id(k("c"), "Wes\u2019s Honey"),
            ),
            viewer = k("1"),
            candidates = listOf(k("a"), k("b"), k("c")),
            expected = mapOf(
                k("a") to ResolvedName("Honey", null),
                k("b") to ResolvedName("Wes\u2019s Honey \u00b7 04hu", "04hu"),
                k("c") to ResolvedName("Wes\u2019s Honey", null),
            ),
        ),
        Case(
            "literal_agent_marker",
            listOf(
                id(k("1"), "Logan"),
                id(k("2"), "Wes"),
                id(k("c"), "Honey"),
                id(k("a"), "Honey", agent = true, owner = k("1")),
                id(k("b"), "Honey (agent)"),
            ),
            viewer = k("1"),
            candidates = listOf(k("c"), k("a"), k("b")),
            expected = mapOf(
                k("c") to ResolvedName("Honey", null),
                k("a") to ResolvedName("Honey (agent) \u00b7 rcaj", "rcaj"),
                k("b") to ResolvedName("Honey (agent)", null),
            ),
        ),
        Case(
            "defer_suffix_when_another_row_qualifies",
            listOf(
                id(k("1"), "Logan"),
                id(k("2"), "Wes"),
                id(k("a"), "Honey", agent = true),
                id(k("b"), "Honey", agent = true, owner = k("2")),
            ),
            viewer = k("1"),
            candidates = listOf(k("a"), k("b")),
            expected = mapOf(
                k("a") to ResolvedName("Honey", null),
                k("b") to ResolvedName("Wes\u2019s Honey", null),
            ),
        ),
        Case(
            "unknown_owners",
            listOf(
                id(k("1"), "Logan"),
                id(k("2"), "Wes"),
                id(k("a"), "Honey", agent = true),
                id(k("b"), "Honey", agent = true),
            ),
            viewer = k("1"),
            candidates = listOf(k("a"), k("b")),
            expected = mapOf(
                k("a") to ResolvedName("Honey \u00b7 rcaj", "rcaj"),
                k("b") to ResolvedName("Honey \u00b7 04hu", "04hu"),
            ),
        ),
        Case(
            "unknown_viewer_is_not_mine",
            listOf(
                id(k("1"), "Logan"),
                id(k("2"), "Wes"),
                id(k("a"), "Honey", agent = true),
                id(k("b"), "Honey", agent = true, owner = k("2")),
            ),
            viewer = null,
            candidates = listOf(k("a"), k("b")),
            expected = mapOf(
                k("a") to ResolvedName("Honey", null),
                k("b") to ResolvedName("Wes\u2019s Honey", null),
            ),
        ),
        Case(
            "missing_owner_name",
            listOf(
                id(k("1"), "Logan"),
                id(k("2"), "Wes"),
                id(k("a"), "Honey", agent = true, owner = k("3")),
                id(k("b"), "Honey", agent = true, owner = k("3")),
            ),
            viewer = k("1"),
            candidates = listOf(k("a"), k("b")),
            expected = mapOf(
                k("a") to ResolvedName("Honey \u00b7 rcaj", "rcaj"),
                k("b") to ResolvedName("Honey \u00b7 04hu", "04hu"),
            ),
        ),
        Case(
            "duplicate_owner_names",
            listOf(
                id(k("1"), "Logan"),
                id(k("2"), "Wes"),
                id(k("3"), "Wes"),
                id(k("a"), "Honey", agent = true, owner = k("2")),
                id(k("b"), "Honey", agent = true, owner = k("3")),
            ),
            viewer = k("1"),
            candidates = listOf(k("a"), k("b")),
            expected = mapOf(
                k("a") to ResolvedName("Wes\u2019s Honey \u00b7 rcaj", "rcaj"),
                k("b") to ResolvedName("Wes\u2019s Honey \u00b7 04hu", "04hu"),
            ),
        ),
        Case(
            "extend_only_colliding_suffixes",
            listOf(
                id(k("1"), "Logan"),
                id(k("2"), "Wes"),
                id("3ee51d04715939ef0e492f7b87bf1dcaf2c0b4a16b753f19d7a92e96ba01b8db", "Honey", agent = true, owner = k("1")),
                id("55e2be15c0fb4ba8231701c4ba65d545715b7c79761952fd8a7cc75cf6afb602", "Honey", agent = true, owner = k("1")),
                id(k("a"), "Honey", agent = true, owner = k("1")),
            ),
            viewer = k("1"),
            candidates = listOf("3ee51d04715939ef0e492f7b87bf1dcaf2c0b4a16b753f19d7a92e96ba01b8db", "55e2be15c0fb4ba8231701c4ba65d545715b7c79761952fd8a7cc75cf6afb602", k("a")),
            expected = mapOf(
                "3ee51d04715939ef0e492f7b87bf1dcaf2c0b4a16b753f19d7a92e96ba01b8db" to ResolvedName("Honey \u00b7 suscycq", "suscycq"),
                "55e2be15c0fb4ba8231701c4ba65d545715b7c79761952fd8a7cc75cf6afb602" to ResolvedName("Honey \u00b7 quscycq", "quscycq"),
                k("a") to ResolvedName("Honey \u00b7 rcaj", "rcaj"),
            ),
        ),
        Case(
            "literal_suffix_keeps_human_priority",
            listOf(
                id(k("1"), "Logan"),
                id(k("2"), "Wes"),
                id(k("a"), "Honey", agent = true, owner = k("1")),
                id(k("b"), "Honey", agent = true, owner = k("1")),
                id(k("c"), "Honey \u00b7 rcaj"),
            ),
            viewer = k("1"),
            candidates = listOf(k("a"), k("b"), k("c")),
            expected = mapOf(
                k("a") to ResolvedName("Honey \u00b7 mrcaj", "mrcaj"),
                k("b") to ResolvedName("Honey \u00b7 04hu", "04hu"),
                k("c") to ResolvedName("Honey \u00b7 rcaj", null),
            ),
        ),
        Case(
            "trim_but_no_case_fold",
            listOf(
                id(k("a"), "\ufeff Honey\u00a0"),
                id(k("b"), "honey"),
            ),
            viewer = k("1"),
            candidates = listOf(k("a"), k("b")),
            expected = mapOf(
                k("a") to ResolvedName("Honey", null),
                k("b") to ResolvedName("honey", null),
            ),
        ),
        Case(
            "trim_creates_collision",
            listOf(
                id(k("a"), " Honey "),
                id(k("b"), "Honey"),
            ),
            viewer = k("1"),
            candidates = listOf(k("a"), k("b")),
            expected = mapOf(
                k("a") to ResolvedName("Honey \u00b7 rcaj", "rcaj"),
                k("b") to ResolvedName("Honey \u00b7 04hu", "04hu"),
            ),
        ),
        Case(
            "no_unicode_normalization",
            listOf(
                id(k("a"), "\u00e9"),
                id(k("b"), "e\u0301"),
            ),
            viewer = k("1"),
            candidates = listOf(k("a"), k("b")),
            expected = mapOf(
                k("a") to ResolvedName("\u00e9", null),
                k("b") to ResolvedName("e\u0301", null),
            ),
        ),
        Case(
            "normalize_keys_and_deduplicate",
            listOf(
                id(k("1"), "Logan"),
                id(k("2"), "Wes"),
                id(k("c"), "Viewer"),
                id(k("a"), "Honey", agent = true, owner = k("C")),
                id(k("A"), "Honey", agent = true, owner = k("c")),
                id(k("b"), "Honey", agent = true, owner = k("2")),
            ),
            viewer = k("C"),
            candidates = listOf(k("A"), k("B")),
            expected = mapOf(
                k("a") to ResolvedName("Honey", null),
                k("b") to ResolvedName("Wes\u2019s Honey", null),
            ),
        ),
        Case(
            "unselected_namesake_does_not_compete",
            listOf(
                id(k("1"), "Logan"),
                id(k("2"), "Wes"),
                id(k("a"), "Honey", agent = true, owner = k("1")),
                id(k("b"), "Honey", agent = true, owner = k("1")),
            ),
            viewer = k("1"),
            candidates = listOf(k("a")),
            expected = mapOf(
                k("a") to ResolvedName("Honey", null),
            ),
        ),
        Case(
            "empty_candidate_set",
            listOf(
                id(k("1"), "Logan"),
                id(k("2"), "Wes"),
                id(k("a"), "Honey", agent = true, owner = k("1")),
            ),
            viewer = k("1"),
            candidates = listOf(),
            expected = mapOf(),
        ),
        Case(
            "absent_candidate_fact",
            listOf(
                id(k("1"), "Logan"),
                id(k("2"), "Wes"),
                id(k("a"), "Honey", agent = true, owner = k("1")),
            ),
            viewer = k("1"),
            candidates = listOf(k("b")),
            expected = mapOf(),
        ),
        Case(
            "omitted_candidates_selects_all",
            listOf(
                id(k("a"), "Honey"),
                id(k("b"), "Honey"),
            ),
            viewer = k("1"),
            candidates = null,
            expected = mapOf(
                k("a") to ResolvedName("Honey \u00b7 rcaj", "rcaj"),
                k("b") to ResolvedName("Honey \u00b7 04hu", "04hu"),
            ),
        ),
        Case(
            "all_aliases_compete_last_alias_returned",
            listOf(
                id(k("1"), "Logan"),
                id(k("2"), "Wes"),
                id(k("a"), "Honey", agent = true, owner = k("1")),
                id(k("b"), "Honey", agent = true, owner = k("1")),
                id(k("a"), "Juniper", agent = true, owner = k("1")),
                id(k("b"), "Juniper", agent = true, owner = k("1")),
            ),
            viewer = k("1"),
            candidates = listOf(k("a"), k("b")),
            expected = mapOf(
                k("a") to ResolvedName("Juniper \u00b7 rcaj", "rcaj"),
                k("b") to ResolvedName("Juniper \u00b7 04hu", "04hu"),
            ),
        ),
        Case(
            "one_key_aliases_are_not_competitors",
            listOf(
                id(k("1"), "Logan"),
                id(k("2"), "Wes"),
                id(k("a"), "Honey", agent = true, owner = k("1")),
                id(k("a"), "Juniper", agent = true, owner = k("1")),
                id(k("a"), "Honey", agent = true, owner = k("1")),
            ),
            viewer = k("1"),
            candidates = listOf(k("a")),
            expected = mapOf(
                k("a") to ResolvedName("Honey", null),
            ),
        ),
        Case(
            "nonreturned_literal_alias_still_competes",
            listOf(
                id(k("1"), "Logan"),
                id(k("2"), "Wes"),
                id(k("a"), "Honey", agent = true, owner = k("1")),
                id(k("b"), "Honey", agent = true, owner = k("1")),
                id(k("c"), "Honey \u00b7 rcaj"),
                id(k("c"), "Juniper"),
            ),
            viewer = k("1"),
            candidates = listOf(k("a"), k("b"), k("c")),
            expected = mapOf(
                k("a") to ResolvedName("Honey \u00b7 mrcaj", "mrcaj"),
                k("b") to ResolvedName("Honey \u00b7 04hu", "04hu"),
                k("c") to ResolvedName("Juniper", null),
            ),
        ),
        Case(
            "preferred_owner_alias_is_raw",
            listOf(
                id(k("1"), "Logan"),
                id(k("2"), "Wes"),
                id(k("2"), "James"),
                id(k("a"), "Honey", agent = true, owner = k("1")),
                id(k("b"), "Honey", agent = true, owner = k("2")),
            ),
            viewer = k("1"),
            candidates = listOf(k("a"), k("b")),
            expected = mapOf(
                k("a") to ResolvedName("Honey", null),
                k("b") to ResolvedName("James\u2019s Honey", null),
            ),
        ),
        Case(
            "full_key_and_counters_occupied",
            listOf(
                id(k("1"), "Logan"),
                id(k("2"), "Wes"),
                id(k("a"), "Honey", agent = true, owner = k("1")),
                id(k("b"), "Honey", agent = true, owner = k("1")),
                id("0000000000000000000000000000000000000000000000000000000000000010", "Honey \u00b7 rcaj"),
                id("0000000000000000000000000000000000000000000000000000000000000011", "Honey \u00b7 mrcaj"),
                id("0000000000000000000000000000000000000000000000000000000000000012", "Honey \u00b7 amrcaj"),
                id("0000000000000000000000000000000000000000000000000000000000000013", "Honey \u00b7 qamrcaj"),
                id("0000000000000000000000000000000000000000000000000000000000000014", "Honey \u00b7 4qamrcaj"),
                id("0000000000000000000000000000000000000000000000000000000000000015", "Honey \u00b7 24qamrcaj"),
                id("0000000000000000000000000000000000000000000000000000000000000016", "Honey \u00b7 424qamrcaj"),
                id("0000000000000000000000000000000000000000000000000000000000000017", "Honey \u00b7 2424qamrcaj"),
                id("0000000000000000000000000000000000000000000000000000000000000018", "Honey \u00b7 42424qamrcaj"),
                id("0000000000000000000000000000000000000000000000000000000000000019", "Honey \u00b7 242424qamrcaj"),
                id("000000000000000000000000000000000000000000000000000000000000001a", "Honey \u00b7 4242424qamrcaj"),
                id("000000000000000000000000000000000000000000000000000000000000001b", "Honey \u00b7 24242424qamrcaj"),
                id("000000000000000000000000000000000000000000000000000000000000001c", "Honey \u00b7 424242424qamrcaj"),
                id("000000000000000000000000000000000000000000000000000000000000001d", "Honey \u00b7 2424242424qamrcaj"),
                id("000000000000000000000000000000000000000000000000000000000000001e", "Honey \u00b7 42424242424qamrcaj"),
                id("000000000000000000000000000000000000000000000000000000000000001f", "Honey \u00b7 242424242424qamrcaj"),
                id("0000000000000000000000000000000000000000000000000000000000000020", "Honey \u00b7 4242424242424qamrcaj"),
                id("0000000000000000000000000000000000000000000000000000000000000021", "Honey \u00b7 24242424242424qamrcaj"),
                id("0000000000000000000000000000000000000000000000000000000000000022", "Honey \u00b7 424242424242424qamrcaj"),
                id("0000000000000000000000000000000000000000000000000000000000000023", "Honey \u00b7 2424242424242424qamrcaj"),
                id("0000000000000000000000000000000000000000000000000000000000000024", "Honey \u00b7 42424242424242424qamrcaj"),
                id("0000000000000000000000000000000000000000000000000000000000000025", "Honey \u00b7 242424242424242424qamrcaj"),
                id("0000000000000000000000000000000000000000000000000000000000000026", "Honey \u00b7 4242424242424242424qamrcaj"),
                id("0000000000000000000000000000000000000000000000000000000000000027", "Honey \u00b7 24242424242424242424qamrcaj"),
                id("0000000000000000000000000000000000000000000000000000000000000028", "Honey \u00b7 424242424242424242424qamrcaj"),
                id("0000000000000000000000000000000000000000000000000000000000000029", "Honey \u00b7 2424242424242424242424qamrcaj"),
                id("000000000000000000000000000000000000000000000000000000000000002a", "Honey \u00b7 42424242424242424242424qamrcaj"),
                id("000000000000000000000000000000000000000000000000000000000000002b", "Honey \u00b7 242424242424242424242424qamrcaj"),
                id("000000000000000000000000000000000000000000000000000000000000002c", "Honey \u00b7 4242424242424242424242424qamrcaj"),
                id("000000000000000000000000000000000000000000000000000000000000002d", "Honey \u00b7 24242424242424242424242424qamrcaj"),
                id("000000000000000000000000000000000000000000000000000000000000002e", "Honey \u00b7 424242424242424242424242424qamrcaj"),
                id("000000000000000000000000000000000000000000000000000000000000002f", "Honey \u00b7 2424242424242424242424242424qamrcaj"),
                id("0000000000000000000000000000000000000000000000000000000000000030", "Honey \u00b7 42424242424242424242424242424qamrcaj"),
                id("0000000000000000000000000000000000000000000000000000000000000031", "Honey \u00b7 242424242424242424242424242424qamrcaj"),
                id("0000000000000000000000000000000000000000000000000000000000000032", "Honey \u00b7 4242424242424242424242424242424qamrcaj"),
                id("0000000000000000000000000000000000000000000000000000000000000033", "Honey \u00b7 24242424242424242424242424242424qamrcaj"),
                id("0000000000000000000000000000000000000000000000000000000000000034", "Honey \u00b7 424242424242424242424242424242424qamrcaj"),
                id("0000000000000000000000000000000000000000000000000000000000000035", "Honey \u00b7 2424242424242424242424242424242424qamrcaj"),
                id("0000000000000000000000000000000000000000000000000000000000000036", "Honey \u00b7 42424242424242424242424242424242424qamrcaj"),
                id("0000000000000000000000000000000000000000000000000000000000000037", "Honey \u00b7 242424242424242424242424242424242424qamrcaj"),
                id("0000000000000000000000000000000000000000000000000000000000000038", "Honey \u00b7 4242424242424242424242424242424242424qamrcaj"),
                id("0000000000000000000000000000000000000000000000000000000000000039", "Honey \u00b7 24242424242424242424242424242424242424qamrcaj"),
                id("000000000000000000000000000000000000000000000000000000000000003a", "Honey \u00b7 424242424242424242424242424242424242424qamrcaj"),
                id("000000000000000000000000000000000000000000000000000000000000003b", "Honey \u00b7 2424242424242424242424242424242424242424qamrcaj"),
                id("000000000000000000000000000000000000000000000000000000000000003c", "Honey \u00b7 42424242424242424242424242424242424242424qamrcaj"),
                id("000000000000000000000000000000000000000000000000000000000000003d", "Honey \u00b7 242424242424242424242424242424242424242424qamrcaj"),
                id("000000000000000000000000000000000000000000000000000000000000003e", "Honey \u00b7 4242424242424242424242424242424242424242424qamrcaj"),
                id("000000000000000000000000000000000000000000000000000000000000003f", "Honey \u00b7 24242424242424242424242424242424242424242424qamrcaj"),
                id("0000000000000000000000000000000000000000000000000000000000000040", "Honey \u00b7 424242424242424242424242424242424242424242424qamrcaj"),
                id("0000000000000000000000000000000000000000000000000000000000000041", "Honey \u00b7 2424242424242424242424242424242424242424242424qamrcaj"),
                id("0000000000000000000000000000000000000000000000000000000000000042", "Honey \u00b7 42424242424242424242424242424242424242424242424qamrcaj"),
                id("0000000000000000000000000000000000000000000000000000000000000043", "Honey \u00b7 242424242424242424242424242424242424242424242424qamrcaj"),
                id("0000000000000000000000000000000000000000000000000000000000000044", "Honey \u00b7 4242424242424242424242424242424242424242424242424qamrcaj"),
                id("0000000000000000000000000000000000000000000000000000000000000045", "Honey \u00b7 24242424242424242424242424242424242424242424242424qamrcaj"),
                id("0000000000000000000000000000000000000000000000000000000000000046", "Honey \u00b7 424242424242424242424242424242424242424242424242424qamrcaj"),
                id("0000000000000000000000000000000000000000000000000000000000000047", "Honey \u00b7 1424242424242424242424242424242424242424242424242424qamrcaj"),
                id("0000000000000000000000000000000000000000000000000000000000000048", "Honey \u00b7 b1424242424242424242424242424242424242424242424242424qamrcaj"),
                id("0000000000000000000000000000000000000000000000000000000000000049", "Honey \u00b7 ub1424242424242424242424242424242424242424242424242424qamrcaj"),
                id("000000000000000000000000000000000000000000000000000000000000004a", "Honey \u00b7 pub1424242424242424242424242424242424242424242424242424qamrcaj"),
                id("000000000000000000000000000000000000000000000000000000000000004b", "Honey \u00b7 npub1424242424242424242424242424242424242424242424242424qamrcaj"),
                id("000000000000000000000000000000000000000000000000000000000000004c", "Honey \u00b7 npub1424242424242424242424242424242424242424242424242424qamrcaj \u00b7 1"),
                id("000000000000000000000000000000000000000000000000000000000000004d", "Honey \u00b7 npub1424242424242424242424242424242424242424242424242424qamrcaj \u00b7 2"),
            ),
            viewer = k("1"),
            candidates = listOf(k("a"), k("b"), "0000000000000000000000000000000000000000000000000000000000000010", "0000000000000000000000000000000000000000000000000000000000000011", "0000000000000000000000000000000000000000000000000000000000000012", "0000000000000000000000000000000000000000000000000000000000000013", "0000000000000000000000000000000000000000000000000000000000000014", "0000000000000000000000000000000000000000000000000000000000000015", "0000000000000000000000000000000000000000000000000000000000000016", "0000000000000000000000000000000000000000000000000000000000000017", "0000000000000000000000000000000000000000000000000000000000000018", "0000000000000000000000000000000000000000000000000000000000000019", "000000000000000000000000000000000000000000000000000000000000001a", "000000000000000000000000000000000000000000000000000000000000001b", "000000000000000000000000000000000000000000000000000000000000001c", "000000000000000000000000000000000000000000000000000000000000001d", "000000000000000000000000000000000000000000000000000000000000001e", "000000000000000000000000000000000000000000000000000000000000001f", "0000000000000000000000000000000000000000000000000000000000000020", "0000000000000000000000000000000000000000000000000000000000000021", "0000000000000000000000000000000000000000000000000000000000000022", "0000000000000000000000000000000000000000000000000000000000000023", "0000000000000000000000000000000000000000000000000000000000000024", "0000000000000000000000000000000000000000000000000000000000000025", "0000000000000000000000000000000000000000000000000000000000000026", "0000000000000000000000000000000000000000000000000000000000000027", "0000000000000000000000000000000000000000000000000000000000000028", "0000000000000000000000000000000000000000000000000000000000000029", "000000000000000000000000000000000000000000000000000000000000002a", "000000000000000000000000000000000000000000000000000000000000002b", "000000000000000000000000000000000000000000000000000000000000002c", "000000000000000000000000000000000000000000000000000000000000002d", "000000000000000000000000000000000000000000000000000000000000002e", "000000000000000000000000000000000000000000000000000000000000002f", "0000000000000000000000000000000000000000000000000000000000000030", "0000000000000000000000000000000000000000000000000000000000000031", "0000000000000000000000000000000000000000000000000000000000000032", "0000000000000000000000000000000000000000000000000000000000000033", "0000000000000000000000000000000000000000000000000000000000000034", "0000000000000000000000000000000000000000000000000000000000000035", "0000000000000000000000000000000000000000000000000000000000000036", "0000000000000000000000000000000000000000000000000000000000000037", "0000000000000000000000000000000000000000000000000000000000000038", "0000000000000000000000000000000000000000000000000000000000000039", "000000000000000000000000000000000000000000000000000000000000003a", "000000000000000000000000000000000000000000000000000000000000003b", "000000000000000000000000000000000000000000000000000000000000003c", "000000000000000000000000000000000000000000000000000000000000003d", "000000000000000000000000000000000000000000000000000000000000003e", "000000000000000000000000000000000000000000000000000000000000003f", "0000000000000000000000000000000000000000000000000000000000000040", "0000000000000000000000000000000000000000000000000000000000000041", "0000000000000000000000000000000000000000000000000000000000000042", "0000000000000000000000000000000000000000000000000000000000000043", "0000000000000000000000000000000000000000000000000000000000000044", "0000000000000000000000000000000000000000000000000000000000000045", "0000000000000000000000000000000000000000000000000000000000000046", "0000000000000000000000000000000000000000000000000000000000000047", "0000000000000000000000000000000000000000000000000000000000000048", "0000000000000000000000000000000000000000000000000000000000000049", "000000000000000000000000000000000000000000000000000000000000004a", "000000000000000000000000000000000000000000000000000000000000004b", "000000000000000000000000000000000000000000000000000000000000004c", "000000000000000000000000000000000000000000000000000000000000004d"),
            expected = mapOf(
                k("a") to ResolvedName("Honey \u00b7 npub1424242424242424242424242424242424242424242424242424qamrcaj \u00b7 3", "npub1424242424242424242424242424242424242424242424242424qamrcaj \u00b7 3"),
                k("b") to ResolvedName("Honey \u00b7 04hu", "04hu"),
                "0000000000000000000000000000000000000000000000000000000000000010" to ResolvedName("Honey \u00b7 rcaj", null),
                "0000000000000000000000000000000000000000000000000000000000000011" to ResolvedName("Honey \u00b7 mrcaj", null),
                "0000000000000000000000000000000000000000000000000000000000000012" to ResolvedName("Honey \u00b7 amrcaj", null),
                "0000000000000000000000000000000000000000000000000000000000000013" to ResolvedName("Honey \u00b7 qamrcaj", null),
                "0000000000000000000000000000000000000000000000000000000000000014" to ResolvedName("Honey \u00b7 4qamrcaj", null),
                "0000000000000000000000000000000000000000000000000000000000000015" to ResolvedName("Honey \u00b7 24qamrcaj", null),
                "0000000000000000000000000000000000000000000000000000000000000016" to ResolvedName("Honey \u00b7 424qamrcaj", null),
                "0000000000000000000000000000000000000000000000000000000000000017" to ResolvedName("Honey \u00b7 2424qamrcaj", null),
                "0000000000000000000000000000000000000000000000000000000000000018" to ResolvedName("Honey \u00b7 42424qamrcaj", null),
                "0000000000000000000000000000000000000000000000000000000000000019" to ResolvedName("Honey \u00b7 242424qamrcaj", null),
                "000000000000000000000000000000000000000000000000000000000000001a" to ResolvedName("Honey \u00b7 4242424qamrcaj", null),
                "000000000000000000000000000000000000000000000000000000000000001b" to ResolvedName("Honey \u00b7 24242424qamrcaj", null),
                "000000000000000000000000000000000000000000000000000000000000001c" to ResolvedName("Honey \u00b7 424242424qamrcaj", null),
                "000000000000000000000000000000000000000000000000000000000000001d" to ResolvedName("Honey \u00b7 2424242424qamrcaj", null),
                "000000000000000000000000000000000000000000000000000000000000001e" to ResolvedName("Honey \u00b7 42424242424qamrcaj", null),
                "000000000000000000000000000000000000000000000000000000000000001f" to ResolvedName("Honey \u00b7 242424242424qamrcaj", null),
                "0000000000000000000000000000000000000000000000000000000000000020" to ResolvedName("Honey \u00b7 4242424242424qamrcaj", null),
                "0000000000000000000000000000000000000000000000000000000000000021" to ResolvedName("Honey \u00b7 24242424242424qamrcaj", null),
                "0000000000000000000000000000000000000000000000000000000000000022" to ResolvedName("Honey \u00b7 424242424242424qamrcaj", null),
                "0000000000000000000000000000000000000000000000000000000000000023" to ResolvedName("Honey \u00b7 2424242424242424qamrcaj", null),
                "0000000000000000000000000000000000000000000000000000000000000024" to ResolvedName("Honey \u00b7 42424242424242424qamrcaj", null),
                "0000000000000000000000000000000000000000000000000000000000000025" to ResolvedName("Honey \u00b7 242424242424242424qamrcaj", null),
                "0000000000000000000000000000000000000000000000000000000000000026" to ResolvedName("Honey \u00b7 4242424242424242424qamrcaj", null),
                "0000000000000000000000000000000000000000000000000000000000000027" to ResolvedName("Honey \u00b7 24242424242424242424qamrcaj", null),
                "0000000000000000000000000000000000000000000000000000000000000028" to ResolvedName("Honey \u00b7 424242424242424242424qamrcaj", null),
                "0000000000000000000000000000000000000000000000000000000000000029" to ResolvedName("Honey \u00b7 2424242424242424242424qamrcaj", null),
                "000000000000000000000000000000000000000000000000000000000000002a" to ResolvedName("Honey \u00b7 42424242424242424242424qamrcaj", null),
                "000000000000000000000000000000000000000000000000000000000000002b" to ResolvedName("Honey \u00b7 242424242424242424242424qamrcaj", null),
                "000000000000000000000000000000000000000000000000000000000000002c" to ResolvedName("Honey \u00b7 4242424242424242424242424qamrcaj", null),
                "000000000000000000000000000000000000000000000000000000000000002d" to ResolvedName("Honey \u00b7 24242424242424242424242424qamrcaj", null),
                "000000000000000000000000000000000000000000000000000000000000002e" to ResolvedName("Honey \u00b7 424242424242424242424242424qamrcaj", null),
                "000000000000000000000000000000000000000000000000000000000000002f" to ResolvedName("Honey \u00b7 2424242424242424242424242424qamrcaj", null),
                "0000000000000000000000000000000000000000000000000000000000000030" to ResolvedName("Honey \u00b7 42424242424242424242424242424qamrcaj", null),
                "0000000000000000000000000000000000000000000000000000000000000031" to ResolvedName("Honey \u00b7 242424242424242424242424242424qamrcaj", null),
                "0000000000000000000000000000000000000000000000000000000000000032" to ResolvedName("Honey \u00b7 4242424242424242424242424242424qamrcaj", null),
                "0000000000000000000000000000000000000000000000000000000000000033" to ResolvedName("Honey \u00b7 24242424242424242424242424242424qamrcaj", null),
                "0000000000000000000000000000000000000000000000000000000000000034" to ResolvedName("Honey \u00b7 424242424242424242424242424242424qamrcaj", null),
                "0000000000000000000000000000000000000000000000000000000000000035" to ResolvedName("Honey \u00b7 2424242424242424242424242424242424qamrcaj", null),
                "0000000000000000000000000000000000000000000000000000000000000036" to ResolvedName("Honey \u00b7 42424242424242424242424242424242424qamrcaj", null),
                "0000000000000000000000000000000000000000000000000000000000000037" to ResolvedName("Honey \u00b7 242424242424242424242424242424242424qamrcaj", null),
                "0000000000000000000000000000000000000000000000000000000000000038" to ResolvedName("Honey \u00b7 4242424242424242424242424242424242424qamrcaj", null),
                "0000000000000000000000000000000000000000000000000000000000000039" to ResolvedName("Honey \u00b7 24242424242424242424242424242424242424qamrcaj", null),
                "000000000000000000000000000000000000000000000000000000000000003a" to ResolvedName("Honey \u00b7 424242424242424242424242424242424242424qamrcaj", null),
                "000000000000000000000000000000000000000000000000000000000000003b" to ResolvedName("Honey \u00b7 2424242424242424242424242424242424242424qamrcaj", null),
                "000000000000000000000000000000000000000000000000000000000000003c" to ResolvedName("Honey \u00b7 42424242424242424242424242424242424242424qamrcaj", null),
                "000000000000000000000000000000000000000000000000000000000000003d" to ResolvedName("Honey \u00b7 242424242424242424242424242424242424242424qamrcaj", null),
                "000000000000000000000000000000000000000000000000000000000000003e" to ResolvedName("Honey \u00b7 4242424242424242424242424242424242424242424qamrcaj", null),
                "000000000000000000000000000000000000000000000000000000000000003f" to ResolvedName("Honey \u00b7 24242424242424242424242424242424242424242424qamrcaj", null),
                "0000000000000000000000000000000000000000000000000000000000000040" to ResolvedName("Honey \u00b7 424242424242424242424242424242424242424242424qamrcaj", null),
                "0000000000000000000000000000000000000000000000000000000000000041" to ResolvedName("Honey \u00b7 2424242424242424242424242424242424242424242424qamrcaj", null),
                "0000000000000000000000000000000000000000000000000000000000000042" to ResolvedName("Honey \u00b7 42424242424242424242424242424242424242424242424qamrcaj", null),
                "0000000000000000000000000000000000000000000000000000000000000043" to ResolvedName("Honey \u00b7 242424242424242424242424242424242424242424242424qamrcaj", null),
                "0000000000000000000000000000000000000000000000000000000000000044" to ResolvedName("Honey \u00b7 4242424242424242424242424242424242424242424242424qamrcaj", null),
                "0000000000000000000000000000000000000000000000000000000000000045" to ResolvedName("Honey \u00b7 24242424242424242424242424242424242424242424242424qamrcaj", null),
                "0000000000000000000000000000000000000000000000000000000000000046" to ResolvedName("Honey \u00b7 424242424242424242424242424242424242424242424242424qamrcaj", null),
                "0000000000000000000000000000000000000000000000000000000000000047" to ResolvedName("Honey \u00b7 1424242424242424242424242424242424242424242424242424qamrcaj", null),
                "0000000000000000000000000000000000000000000000000000000000000048" to ResolvedName("Honey \u00b7 b1424242424242424242424242424242424242424242424242424qamrcaj", null),
                "0000000000000000000000000000000000000000000000000000000000000049" to ResolvedName("Honey \u00b7 ub1424242424242424242424242424242424242424242424242424qamrcaj", null),
                "000000000000000000000000000000000000000000000000000000000000004a" to ResolvedName("Honey \u00b7 pub1424242424242424242424242424242424242424242424242424qamrcaj", null),
                "000000000000000000000000000000000000000000000000000000000000004b" to ResolvedName("Honey \u00b7 npub1424242424242424242424242424242424242424242424242424qamrcaj", null),
                "000000000000000000000000000000000000000000000000000000000000004c" to ResolvedName("Honey \u00b7 npub1424242424242424242424242424242424242424242424242424qamrcaj \u00b7 1", null),
                "000000000000000000000000000000000000000000000000000000000000004d" to ResolvedName("Honey \u00b7 npub1424242424242424242424242424242424242424242424242424qamrcaj \u00b7 2", null),
            ),
        ),
    )
}
