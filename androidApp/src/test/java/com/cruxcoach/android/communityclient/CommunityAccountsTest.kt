package com.cruxcoach.android.communityclient

import com.cruxcoach.android.nostr.backup.HkdfSha256
import fr.acinq.secp256k1.Secp256k1
import org.junit.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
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

    /** Import, switch to Amber, another key, no key: the community account stays as it was made. */
    @Test
    fun ownKey_isMadeOnce_andSurvivesEveryChangeOfTheAppKey() {
        val app = FakeApp(secret = "01".repeat(32).hexToBytes())
        val vault = FakeVault()
        val accounts = accounts(app, vault)

        assertNull(accounts.currentPubkey(), "showing the screen makes no key")
        val made = accounts.ensureOwn()
        assertEquals(CommunityKeySource.DERIVED, made.source)
        assertEquals("35eb79fb0a85ff726f8f608e2ccb67ae314cbc6bb098de7e0e1bfca61b062cca", made.pubkey)

        app.usesAmber = true
        app.secret = null
        app.pubkey = "a".repeat(64)
        assertEquals(made.pubkey, accounts.currentPubkey())
        app.usesAmber = false
        app.secret = "02".repeat(32).hexToBytes()
        assertEquals(made.pubkey, accounts.ensureOwn().pubkey)
        assertEquals(made.pubkey, accounts(app, vault).currentPubkey(), "after a restart, too")
        assertEquals(1, vault.saves)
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
    ) : AppIdentity {
        override fun localSecret(): ByteArray? = secret
    }

    private class FakeVault(var stored: StoredCommunityKey? = null) : CommunityKeyVault {
        var saves = 0
        override fun load(): StoredCommunityKey? = stored
        override fun save(key: StoredCommunityKey) {
            saves++
            stored = key
        }
    }

    private class FakeModes(var legacy: String? = null) : AccountModeStore {
        private var mode: String? = null
        override fun loadMode(): String? = mode
        override fun saveMode(mode: String) {
            this.mode = mode
        }
        override fun legacyJoinedPubkey(): String? = legacy
    }

    private companion object {
        const val ORDER = "fffffffffffffffffffffffffffffffebaaedce6af48a03bbfd25e8cd0364141"
        const val ORDER_MINUS_ONE = "fffffffffffffffffffffffffffffffebaaedce6af48a03bbfd25e8cd0364140"

        fun xOnly(secret: ByteArray): String = Secp256k1.get().pubkeyCreate(secret).copyOfRange(1, 33).toHex()
    }
}
