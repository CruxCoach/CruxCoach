package com.cruxcoach.android.communityclient

import com.cruxcoach.android.nostr.backup.HkdfSha256
import fr.acinq.secp256k1.Secp256k1
import org.junit.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CommunityAccountsTest {
    /** Vectors computed outside the app (Python hmac/hashlib, own secp256k1 point multiplication). */
    @Test
    fun derive_matchesIndependentlyComputedVectors() {
        val vectors = mapOf(
            "01".repeat(32) to "3a3c71f86ce380d1dbc15e7b548fbf0a24ec0e26ef7af609add1bf7b9c1aa8e6",
            "00".repeat(31) + "03" to "7542e353c519812ff19403b97e0af69773da8859a7109d435c92ce3e4d88e550",
            ORDER_MINUS_ONE to "29144a3abce482598ba41776b7dc6550f832aa45a5db8f1aa3b3c3f06c792046",
        )
        for ((appSecret, expected) in vectors) {
            assertEquals(expected, CommunityKeyDerivation.derive(appSecret.hexToBytes()).toHex(), appSecret)
        }
        assertEquals("35eb79fb0a85ff726f8f608e2ccb67ae314cbc6bb098de7e0e1bfca61b062cca", xOnly("3a3c71f86ce380d1dbc15e7b548fbf0a24ec0e26ef7af609add1bf7b9c1aa8e6".hexToBytes()))
    }

    /** An output that is no key is not reduced; the next try uses info "v1|1", then "v1|2". */
    @Test
    fun derive_triesTheNextInfo_whenTheOutputIsNoKey() {
        val appSecret = "01".repeat(32).hexToBytes()
        val asked = mutableListOf<String>()
        val real = { info: String -> HkdfSha256.derive(appSecret, CommunityKeyDerivation.SALT.encodeToByteArray(), info.encodeToByteArray(), 32) }
        val key = CommunityKeyDerivation.derive(appSecret) { info ->
            asked += info
            when (info) {
                "v1" -> ByteArray(32)
                "v1|1" -> ORDER.hexToBytes()
                else -> real(info)
            }
        }
        assertEquals(listOf("v1", "v1|1", "v1|2"), asked)
        assertContentEquals(real("v1|2"), key)
        // The info string really is "v1|1" (computed outside the app).
        assertEquals("6451dc089a4d9032cf72ae2bb02bdd461e1f578a1d01daaff56f7a96d0a06c38", real("v1|1").toHex())
    }

    @Test
    fun isValidSecret_acceptsExactlyOneToOrderMinusOne() {
        assertFalse(CommunityKeyDerivation.isValidSecret(ByteArray(32)))
        assertTrue(CommunityKeyDerivation.isValidSecret(("00".repeat(31) + "01").hexToBytes()))
        assertTrue(CommunityKeyDerivation.isValidSecret(ORDER_MINUS_ONE.hexToBytes()))
        assertFalse(CommunityKeyDerivation.isValidSecret(ORDER.hexToBytes()))
        assertFalse(CommunityKeyDerivation.isValidSecret("ff".repeat(32).hexToBytes()))
        assertFalse(CommunityKeyDerivation.isValidSecret("01".repeat(31).hexToBytes()))
        assertFailsWith<IllegalArgumentException> { CommunityKeyDerivation.derive(ByteArray(32)) }
    }

    /**
     * The first community step can come before the user restored their real app key: until the
     * server confirmed a membership, the derived key follows the app key. Then it stays, whatever
     * happens to the app key (Amber, another key, a restart).
     */
    @Test
    fun derivedKey_followsTheAppKey_untilItIsAMember_thenStays() {
        val app = FakeApp(secret = "01".repeat(32).hexToBytes())
        val vault = FakeVault()
        val modes = FakeModes()
        val accounts = accounts(app, vault, modes)

        assertNull(accounts.currentPubkey(), "showing the screen makes no key")
        val made = accounts.ensureOwn()
        assertEquals(CommunityKeySource.DERIVED, made.source)
        assertEquals("35eb79fb0a85ff726f8f608e2ccb67ae314cbc6bb098de7e0e1bfca61b062cca", made.pubkey)
        assertEquals(made.pubkey, accounts.ensureOwn().pubkey, "same app key, same community key")

        app.secret = "02".repeat(32).hexToBytes()
        // The screen shows the key the next step signs with, before any step.
        assertEquals(xOnly(CommunityKeyDerivation.derive("02".repeat(32).hexToBytes())), accounts.currentPubkey())
        val restored = accounts.ensureOwn()
        assertEquals(xOnly(CommunityKeyDerivation.derive("02".repeat(32).hexToBytes())), restored.pubkey)
        assertEquals(listOf(made.pubkey), vault.earlier.map { xOnly(it.secretHex.hexToBytes()) }, "the replaced key is kept")
        assertFalse(accounts.ownIsMember())
        accounts.confirmMember("e".repeat(64))
        assertFalse(accounts.ownIsMember(), "another key's membership says nothing about this one")
        accounts.confirmMember(restored.pubkey)
        assertTrue(accounts.ownIsMember())

        app.usesAmber = true
        app.secret = null
        app.pubkey = "a".repeat(64)
        assertEquals(restored.pubkey, accounts.currentPubkey())
        app.usesAmber = false
        app.secret = "03".repeat(32).hexToBytes()
        assertEquals(restored.pubkey, accounts.ensureOwn().pubkey)
        assertEquals(restored.pubkey, accounts(app, vault, modes).currentPubkey(), "after a restart, too")
        assertEquals(2, vault.saves)
    }

    /**
     * An admin may have added a replaced key as a member without this device seeing it: it is kept,
     * and "try an earlier key" goes through the earlier keys, one per try, without losing one.
     */
    @Test
    fun earlierKeys_areKept_andTakenBackOneByOne() {
        val app = FakeApp(secret = "01".repeat(32).hexToBytes())
        val vault = FakeVault()
        val accounts = accounts(app, vault)
        val first = accounts.ensureOwn()
        app.secret = "02".repeat(32).hexToBytes()
        val second = accounts.ensureOwn()
        assertEquals(1, accounts.earlierCount())

        val back = assertNotNull(accounts.useEarlier())
        assertEquals(first.pubkey, back.pubkey)
        assertEquals(CommunityKeySource.EARLIER, back.source, "taken back on purpose: it stays while the app key stays")
        assertEquals(first.pubkey, accounts.ensureOwn().pubkey)
        val again = assertNotNull(accounts.useEarlier())
        assertEquals(second.pubkey, again.pubkey)
        assertEquals(CommunityKeySource.DERIVED, again.source, "the key of the app key of now stays derived")
        assertEquals(listOf(first.pubkey), vault.earlier.map { xOnly(it.secretHex.hexToBytes()) })

        // An import keeps the key it replaces, too.
        accounts.importOwn("05".repeat(32).hexToBytes())
        assertEquals(setOf(first.pubkey, second.pubkey), vault.earlier.map { xOnly(it.secretHex.hexToBytes()) }.toSet())
    }

    /** A key taken back follows the app key again once the app key changes. */
    @Test
    fun aKeyTakenBack_followsTheAppKey_afterTheAppKeyChanged() {
        val app = FakeApp(secret = "01".repeat(32).hexToBytes())
        val vault = FakeVault()
        val accounts = accounts(app, vault)
        val first = accounts.ensureOwn()
        app.secret = "02".repeat(32).hexToBytes()
        accounts.ensureOwn()
        assertEquals(first.pubkey, assertNotNull(accounts.useEarlier()).pubkey)

        app.secret = "03".repeat(32).hexToBytes()
        app.pubkey = "c".repeat(64)
        val followed = accounts.ensureOwn()
        assertEquals(xOnly(CommunityKeyDerivation.derive("03".repeat(32).hexToBytes())), followed.pubkey)
        assertTrue(first.pubkey in vault.earlier.map { xOnly(it.secretHex.hexToBytes()) }, "the taken-back key is kept")
    }

    /** An invite joins with the key a restored app key brings back, not with a key taken back. */
    @Test
    fun anInvite_usesTheDerivedKey_notOneTakenBack() {
        val app = FakeApp(secret = "01".repeat(32).hexToBytes())
        val vault = FakeVault()
        val accounts = accounts(app, vault)
        val first = accounts.ensureOwn()
        app.secret = "02".repeat(32).hexToBytes()
        val second = accounts.ensureOwn()
        assertEquals(first.pubkey, assertNotNull(accounts.useEarlier()).pubkey)

        accounts.prepareForInvite()
        val own = accounts.ensureOwn()
        assertEquals(second.pubkey, own.pubkey)
        assertEquals(CommunityKeySource.DERIVED, own.source)
        assertTrue(first.pubkey in vault.earlier.map { xOnly(it.secretHex.hexToBytes()) }, "the taken-back key is kept")
    }

    /** An imported key stays for an invite: it is the user's own Buzz identity. */
    @Test
    fun anInvite_keepsAnImportedKey() {
        val app = FakeApp(secret = "01".repeat(32).hexToBytes())
        val vault = FakeVault()
        val accounts = accounts(app, vault)
        accounts.ensureOwn()
        val imported = accounts.importOwn("07".repeat(32).hexToBytes())
        accounts.prepareForInvite()
        assertEquals(imported.pubkey, accounts.ensureOwn().pubkey)
    }

    /** Own key and earlier keys change together: a write that fails loses neither. */
    @Test
    fun aFailedWrite_losesNoKey() {
        val app = FakeApp(secret = "01".repeat(32).hexToBytes())
        val vault = FakeVault()
        val accounts = accounts(app, vault)
        val first = accounts.ensureOwn()
        app.secret = "02".repeat(32).hexToBytes()
        val second = accounts.ensureOwn()
        vault.failWrites = true
        assertFailsWith<IllegalStateException> { accounts.useEarlier() }
        val stored = (listOfNotNull(vault.stored) + vault.earlier).map { xOnly(it.secretHex.hexToBytes()) }
        assertEquals(setOf(first.pubkey, second.pubkey), stored.toSet())
        assertEquals(second.pubkey, xOnly(assertNotNull(vault.stored).secretHex.hexToBytes()))
    }

    /** No earlier key is ever dropped, however many there are, and none is kept twice. */
    @Test
    fun earlierKeys_haveNoLimit_andNoDuplicates() {
        val app = FakeApp(secret = "01".repeat(32).hexToBytes())
        val vault = FakeVault()
        val accounts = accounts(app, vault)
        val made = (1..12).map { n ->
            app.secret = n.toString(16).padStart(2, '0').repeat(32).hexToBytes()
            accounts.ensureOwn().pubkey
        }
        app.secret = "01".repeat(32).hexToBytes()
        accounts.ensureOwn()
        val earlier = vault.earlier.map { xOnly(it.secretHex.hexToBytes()) }
        assertEquals(made.drop(1).toSet(), earlier.toSet(), "the key of the app key of now is the own key, not an earlier one")
        assertEquals(earlier.size, earlier.toSet().size)
    }

    /** An app key store that does not open never blocks an imported key, nor replaces a derived one. */
    @Test
    fun brokenAppKeyStore_keepsTheCommunityKey() {
        val app = FakeApp(secret = "01".repeat(32).hexToBytes())
        val vault = FakeVault()
        val accounts = accounts(app, vault)
        val derived = accounts.ensureOwn()
        app.broken = true
        assertEquals(derived.pubkey, accounts.ensureOwn().pubkey)
        accounts.importOwn("06".repeat(32).hexToBytes())
        assertEquals(xOnly("06".repeat(32).hexToBytes()), accounts.ensureOwn().pubkey)
    }

    /** "Already a member?" never replaces an own key that is a member, whichever mode is on. */
    @Test
    fun import_neverReplacesAMemberKey() {
        val vault = FakeVault()
        val modes = FakeModes()
        val accounts = accounts(FakeApp(secret = null, usesAmber = true), vault, modes, random = { "04".repeat(32).hexToBytes() })
        val member = accounts.ensureOwn()
        accounts.confirmMember(member.pubkey)
        accounts.setMode(CommunityAccountMode.APP_IDENTITY)
        assertFailsWith<IllegalStateException> { accounts.importOwn("05".repeat(32).hexToBytes()) }
        assertEquals("04".repeat(32), vault.stored?.secretHex)
        assertEquals(member.pubkey, accounts.own()?.pubkey)
    }

    @Test
    fun amberUsers_getARandomKey_andBytesThatAreNoKeyAreSkipped() {
        val app = FakeApp(secret = null, usesAmber = true)
        val draws = ArrayDeque(listOf(ByteArray(32), ORDER.hexToBytes(), "02".repeat(32).hexToBytes()))
        val made = accounts(app, FakeVault(), random = { draws.removeFirst() }).ensureOwn()
        assertEquals(CommunityKeySource.RANDOM, made.source)
        assertEquals(xOnly("02".repeat(32).hexToBytes()), made.pubkey)
    }

    @Test
    fun import_replacesTheOwnKey_andRefusesWhatIsNoKey() {
        val vault = FakeVault()
        val accounts = accounts(FakeApp(secret = "01".repeat(32).hexToBytes()), vault)
        accounts.ensureOwn()
        val brought = accounts.importOwn("03".repeat(32).hexToBytes())
        assertEquals(CommunityKeySource.IMPORTED, brought.source)
        assertEquals(xOnly("03".repeat(32).hexToBytes()), accounts.currentPubkey())

        assertFailsWith<IllegalArgumentException> { accounts.importOwn(ByteArray(32)) }
        assertEquals(brought.pubkey, accounts.currentPubkey())
        assertEquals("03".repeat(32), vault.stored?.secretHex)
    }

    /** A stored key that does not read back is an error, and nothing writes over it. */
    @Test
    fun unreadableStoredKey_isNeverReplaced() {
        val vault = FakeVault(StoredCommunityKey("not hex", CommunityKeySource.DERIVED))
        val accounts = accounts(FakeApp(secret = "01".repeat(32).hexToBytes()), vault)
        assertFailsWith<IllegalStateException> { accounts.ensureOwn() }
        assertEquals(0, vault.saves)
        assertEquals("not hex", vault.stored?.secretHex)
    }

    /** Builds that joined with the CruxCoach identity keep that membership; everyone else starts with the own account. */
    @Test
    fun mode_isOwnByDefault_andKeepsAMembershipFromBefore() {
        val app = FakeApp(secret = "01".repeat(32).hexToBytes(), pubkey = "b".repeat(64))
        assertEquals(CommunityAccountMode.OWN, accounts(app, FakeVault(), FakeModes()).mode())
        assertEquals(CommunityAccountMode.OWN, accounts(app, FakeVault(), FakeModes(legacy = "c".repeat(64))).mode())

        val modes = FakeModes(legacy = "b".repeat(64))
        val accounts = accounts(app, FakeVault(), modes)
        assertEquals(CommunityAccountMode.APP_IDENTITY, accounts.mode())
        assertEquals("b".repeat(64), accounts.currentPubkey())
        // Decided once: forgetting that membership later does not flip the mode.
        modes.legacy = null
        assertEquals(CommunityAccountMode.APP_IDENTITY, accounts.mode())
        accounts.setMode(CommunityAccountMode.OWN)
        assertEquals(CommunityAccountMode.OWN, accounts.mode())
    }

    /** Public relays may hear of the community key only when it is the public identity anyway. */
    @Test
    fun publicRelays_neverHearOfTheOwnAccount() {
        val accounts = accounts(FakeApp(secret = "01".repeat(32).hexToBytes()), FakeVault())
        accounts.ensureOwn()
        assertFalse(accounts.mayAskPublicRelays())
        accounts.setMode(CommunityAccountMode.APP_IDENTITY)
        assertTrue(accounts.mayAskPublicRelays())
    }

    /**
     * "Remove from device" tells honestly whether the key comes back: only the key the app key
     * derives does. Afterwards no key is left, not even an earlier one.
     */
    @Test
    fun removal_forgetsEveryKey_andOnlyTheDerivedKeyComesBack() {
        val app = FakeApp(secret = "01".repeat(32).hexToBytes())
        val vault = FakeVault()
        val accounts = accounts(app, vault)
        assertTrue(accounts.ownComesBack(), "no key made yet")
        val derived = accounts.ensureOwn()
        assertTrue(accounts.ownComesBack())

        accounts.importOwn("03".repeat(32).hexToBytes())
        assertFalse(accounts.ownComesBack(), "an imported key does not come back")
        assertEquals(1, accounts.earlierCount())
        app.usesAmber = true
        assertFalse(accounts.ownComesBack())

        assertFalse(accounts.removalKeepsKeys())

        accounts.forgetAll()
        assertNull(vault.stored)
        assertEquals(0, accounts.earlierCount())
        assertNull(accounts.own())
        app.usesAmber = false
        assertEquals(derived.pubkey, accounts.ensureOwn().pubkey, "a later join derives the same key again")
    }

    @Test
    fun removalKeepsKeys_onlyForADerivedOwnKey_withoutEarlierOnes_whateverTheMode() {
        val app = FakeApp(secret = "01".repeat(32).hexToBytes())
        val modes = FakeModes()
        val accounts = accounts(app, FakeVault(), modes)
        assertTrue(accounts.removalKeepsKeys(), "nothing made yet")
        assertTrue(accounts.ownIsDerived(), "a join would derive it")
        accounts.ensureOwn()
        accounts.setMode(CommunityAccountMode.APP_IDENTITY)
        assertTrue(accounts.removalKeepsKeys(), "the derived key comes back, also with the identity in use")

        // An imported key replaced the derived one: both would go with the removal.
        accounts.importOwn("03".repeat(32).hexToBytes())
        assertFalse(accounts.ownIsDerived())
        assertFalse(accounts.removalKeepsKeys(), "also while the identity is in use")
        accounts.setMode(CommunityAccountMode.OWN)
        assertFalse(accounts.removalKeepsKeys())
    }

    @Test
    fun amber_aRandomOwnKey_isLostWithTheRemoval_evenWithTheIdentityInUse() {
        val modes = FakeModes()
        val accounts = accounts(FakeApp(secret = null, usesAmber = true), FakeVault(), modes, random = { "04".repeat(32).hexToBytes() })
        assertFalse(accounts.ownIsDerived(), "Amber hands out no key to derive from")
        assertTrue(accounts.removalKeepsKeys(), "no own key yet: nothing to lose")
        accounts.ensureOwn()
        accounts.setMode(CommunityAccountMode.APP_IDENTITY)
        assertFalse(accounts.removalKeepsKeys())
    }

    @Test
    fun amber_aRandomKeyAsksForABackup_onceAMember_andEachNewKeyAgain() {
        val secrets = ArrayDeque(listOf("04".repeat(32), "05".repeat(32)))
        val accounts = accounts(FakeApp(secret = null, usesAmber = true), FakeVault(), random = { secrets.removeFirst().hexToBytes() })
        assertEquals(CommunityKeyBackup.NOT_NEEDED, accounts.backup(), "no key yet")
        val first = accounts.ensureOwn().pubkey
        assertEquals(CommunityKeyBackup.NOT_NEEDED, accounts.backup(), "not let in yet")
        accounts.confirmMember(first)
        assertEquals(CommunityKeyBackup.MISSING, accounts.backup())

        accounts.closeBackupHint()
        assertEquals(CommunityKeyBackup.MISSING_HINT_CLOSED, accounts.backup())
        accounts.setMode(CommunityAccountMode.APP_IDENTITY)
        assertEquals(CommunityKeyBackup.NOT_NEEDED, accounts.backup(), "the CruxCoach identity is in use")
        accounts.setMode(CommunityAccountMode.OWN)
        accounts.backupMade()
        assertEquals(CommunityKeyBackup.NOT_NEEDED, accounts.backup())
        accounts.closeBackupHint()
        assertEquals(CommunityKeyBackup.NOT_NEEDED, accounts.backup(), "a backup made stays made")

        accounts.forgetAll()
        accounts.confirmMember(accounts.ensureOwn().pubkey)
        assertEquals(CommunityKeyBackup.MISSING, accounts.backup(), "another key, another backup")
    }

    @Test
    fun aKeyTheAppKeyBringsBack_orTheUserBrought_asksForNoBackup() {
        val derived = accounts(FakeApp(secret = "01".repeat(32).hexToBytes()), FakeVault())
        derived.confirmMember(derived.ensureOwn().pubkey)
        assertTrue(derived.ownIsMember())
        assertEquals(CommunityKeyBackup.NOT_NEEDED, derived.backup())

        val brought = accounts(FakeApp(secret = null, usesAmber = true), FakeVault())
        brought.confirmMember(brought.importOwn("06".repeat(32).hexToBytes()).pubkey)
        assertTrue(brought.ownIsMember())
        assertEquals(CommunityKeyBackup.NOT_NEEDED, brought.backup())
    }

    private fun accounts(
        app: FakeApp,
        vault: FakeVault,
        modes: FakeModes = FakeModes(),
        random: () -> ByteArray = { error("no random key expected") },
    ) = CommunityAccounts(vault, app, modes, pubkeyOf = ::xOnly, randomSecret = random)

    private class FakeApp(
        var secret: ByteArray?,
        override var usesAmber: Boolean = false,
        override var pubkey: String = "f".repeat(64),
        var broken: Boolean = false,
    ) : AppIdentity {
        override fun localSecret(): ByteArray? = if (broken) error("key store unreadable") else secret
    }

    private class FakeVault(var stored: StoredCommunityKey? = null) : CommunityKeyVault {
        var saves = 0
        var earlier: List<StoredCommunityKey> = emptyList()
        var failWrites = false
        override fun load(): StoredCommunityKey? = stored
        override fun save(key: StoredCommunityKey) {
            check(!failWrites) { "the community key was not saved" }
            saves++
            stored = key
        }
        override fun loadEarlier(): List<StoredCommunityKey> = earlier
        override fun replace(own: StoredCommunityKey, earlier: List<StoredCommunityKey>) {
            check(!failWrites) { "the community keys were not saved" }
            saves++
            stored = own
            this.earlier = earlier
        }
        override fun clear() {
            check(!failWrites) { "the community keys were not removed" }
            stored = null
            earlier = emptyList()
        }
    }

    private class FakeModes(var legacy: String? = null) : AccountModeStore {
        private var mode: String? = null
        private var ownMember: String? = null
        override fun loadMode(): String? = mode
        override fun saveMode(mode: String) {
            this.mode = mode
        }
        override fun legacyJoinedPubkey(): String? = legacy
        override fun loadOwnMember(): String? = ownMember
        override fun saveOwnMember(pubkey: String) {
            ownMember = pubkey
        }
        private val backups = mutableMapOf<String, String>()
        override fun loadBackup(pubkey: String): String? = backups[pubkey]
        override fun saveBackup(pubkey: String, done: String) {
            backups[pubkey] = done
        }
    }

    private companion object {
        const val ORDER = "fffffffffffffffffffffffffffffffebaaedce6af48a03bbfd25e8cd0364141"
        const val ORDER_MINUS_ONE = "fffffffffffffffffffffffffffffffebaaedce6af48a03bbfd25e8cd0364140"

        fun xOnly(secret: ByteArray): String = Secp256k1.get().pubkeyCreate(secret).copyOfRange(1, 33).toHex()
    }
}
