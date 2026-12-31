package com.cruxcoach.android.communityclient

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import com.cruxcoach.android.communityclient.HomeFixtures.HOST
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.security.GeneralSecurityException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A phone that never joined the community: opening Settings (the Community dot) and the background
 * check read the feature's plain preferences only, and reading the setup creates nothing (no
 * community key store, no Android Keystore key, no mode, no read of the app key). Also: a key store
 * that does not open is not tried again for a short cooldown, then heals on its own, and a step the
 * user starts tries at once. Made-up keys and hosts.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CommunityNeverJoinedTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val prefs: SharedPreferences get() = app.getSharedPreferences(CommunityClientHolder.PREFS, Context.MODE_PRIVATE)

    /** As [CommunityClientHolder.markJoined] and the switch write them. */
    private fun join(enabled: Boolean = true) {
        prefs.edit().putBoolean(CommunityClientHolder.KEY_ENABLED, enabled).putString(CommunityClientHolder.KEY_HOST, "community.example")
            .putString(CommunityClientHolder.KEY_JOINED_PUBKEY, "b0".repeat(32)).commit()
    }

    private fun neverUsed(vaultExists: Boolean = false, amber: Boolean = false) =
        neverUsedSetup(prefs, vaultExists) { amber }

    @Test
    fun presence_isJoinedOnlyWithACommunityAndTheFeatureOn() {
        val presence = CommunityPresence(app)
        assertFalse(presence.joined())
        join(enabled = false)
        assertFalse(presence.joined(), "the feature is off")
        join()
        assertTrue(presence.joined())
        prefs.edit().remove(CommunityClientHolder.KEY_HOST).commit()
        assertFalse(presence.joined())
        assertFalse(EncryptedCommunityKeyVault.exists(app), "asking opens no key store")
    }

    @Test
    fun theDot_ofAPhoneThatNeverJoined_isOff_andBuildsNoHolder() = runBlocking {
        var built = 0
        val dot = communityDot(CommunityPresence(app)::joined) { built++; flowOf(true) }.toList()
        assertEquals(listOf(false), dot)
        assertEquals(0, built, "no holder: it would open the community key store and read the app key")
        assertFalse(EncryptedCommunityKeyVault.exists(app))
        assertTrue(prefs.all.isEmpty(), "nothing written")
    }

    @Test
    fun theDot_ofAJoinedPhone_comesFromTheHolder_builtOffTheMainThread() = runBlocking {
        join()
        var thread = ""
        val dot = communityDot(CommunityPresence(app)::joined) {
            thread = Thread.currentThread().name
            flowOf(false, true)
        }.toList()
        assertEquals(listOf(false, true), dot)
        assertTrue(thread.startsWith("DefaultDispatcher"), thread)
    }

    @Test
    fun theSettingsDot_buildsNoHolderWhenItIsMade() {
        var built = 0
        CommunityDotViewModel(CommunityPresence(app), dagger.Lazy<CommunityClientHolder> { built++; error("no holder here") })
        assertEquals(0, built)
    }

    @Test
    fun theSetupOfAPhoneThatNeverJoined_comesFromThePlainPreferences_andWritesNothing() {
        val setup = assertNotNull(neverUsed())
        assertEquals(CommunitySetup(enabled = false, joined = null, mode = CommunityAccountMode.OWN, canConnect = true), setup)
        assertFalse(setup.accountStaysOnKeyChange(), "no community account: the key dialogs say nothing")
        assertTrue(prefs.all.isEmpty(), "no mode written")
        // The user turned the feature on, still without a key: the start screen.
        prefs.edit().putBoolean(CommunityClientHolder.KEY_ENABLED, true).commit()
        assertEquals(true, neverUsed()?.enabled)
        // With Amber the own key would be a random one, no member anywhere yet.
        assertEquals(false, neverUsed(amber = true)?.canConnect)
        assertEquals(listOf(true, false), listOf(neverUsed(amber = true)?.amber, neverUsed()?.amber), "the start screen offers Amber's account")
        prefs.edit().putString(PrefsAccountModeStore.KEY_MODE, CommunityAccountMode.OWN.name).commit()
        assertNotNull(neverUsed(), "the own account chosen, none made yet")
    }

    @Test
    fun theFullSetupIsRead_onceThereIsACommunityAccountOrAJoinedCommunity() {
        assertNull(neverUsed(vaultExists = true), "a key store: it may hold an own key")
        prefs.edit().putString(PrefsAccountModeStore.KEY_MODE, CommunityAccountMode.APP_IDENTITY.name).commit()
        assertNull(neverUsed(), "the CruxCoach identity: its key is the app key")
        prefs.edit().clear().putString(PrefsAccountModeStore.KEY_OWN_MEMBER, "b0".repeat(32)).commit()
        assertNull(neverUsed(), "a confirmed member")
        prefs.edit().clear().commit()
        join()
        assertNull(neverUsed(), "a joined community")
        prefs.edit().clear().putString(CommunityClientHolder.KEY_JOINED_PUBKEY, "b0".repeat(32)).commit()
        assertNull(neverUsed(), "joined in a build before the own account")
    }

    /** A key store whose Keystore fails while [broken], with a clock the test moves; counts tries and waits. */
    private inner class FlakyKeyStore {
        var broken = true
        var tries = 0
        var waited = 0L
        var clock = 1_000_000L
        var interruptWaits = false
        private val file = app.getSharedPreferences("community-vault-test", Context.MODE_PRIVATE)
        val vault = EncryptedCommunityKeyVault(
            app,
            create = {
                tries++
                if (broken) throw GeneralSecurityException("made-up Keystore failure") else file
            },
            pause = {
                if (interruptWaits) throw InterruptedException("made-up")
                waited += it
            },
            now = { clock },
        )

        /** What the own key is when the store opens: imported, so it never follows the app key. */
        fun storeKey(secretHex: String) {
            file.edit().putString("secret", secretHex).putString("source", CommunityKeySource.IMPORTED.name).commit()
        }
    }

    private fun accountsOn(vault: CommunityKeyVault, ownPubkey: String) = CommunityAccounts(
        vault = vault,
        app = object : AppIdentity {
            override val pubkey = "a1".repeat(32)
            override val usesAmber = true
            override fun localSecret(): ByteArray? = null
        },
        modes = PrefsAccountModeStore(prefs, CommunityClientHolder.KEY_JOINED_PUBKEY),
        pubkeyOf = { ownPubkey },
        randomSecret = { ByteArray(32) { 7 } },
    )

    @Test
    fun aKeyStoreThatDoesNotOpen_isNotTriedAgainWithinTheCooldown() {
        val store = FlakyKeyStore()
        assertFailsWith<GeneralSecurityException> { store.vault.load() }
        val first = store.tries
        assertTrue(first >= 3, "$first")
        assertEquals(400L, store.waited, "two waits of 200 ms between three tries")
        assertTrue(store.vault.failing())
        store.clock += EncryptedCommunityKeyVault.COOLDOWN_MS - 1
        repeat(3) {
            assertFailsWith<IllegalStateException> { store.vault.load() }
            assertFailsWith<IllegalStateException> { store.vault.loadEarlier() }
        }
        assertEquals(first, store.tries, "no new tries")
        assertEquals(400L, store.waited, "no new waits")
    }

    @Test
    fun afterTheCooldown_aKeyStoreThatOpensNow_bringsTheKeyAndTheJoinedSetupBack() {
        // The key the plain preferences name as the one that joined ([join]).
        val member = "b0".repeat(32)
        val store = FlakyKeyStore().apply { storeKey("ab".repeat(32)) }
        val accounts = accountsOn(store.vault, member)
        join()
        prefs.edit().putString(PrefsAccountModeStore.KEY_MODE, CommunityAccountMode.OWN.name).commit()
        // The Keystore is not up yet: no key, so the phone does not count as joined.
        assertNull(storedSetup(prefs, accounts).joined)
        assertTrue(store.vault.failing())
        assertTrue(joinedIn(prefs), "the plain preferences still say joined: the holder reads the setup again later")
        store.broken = false
        store.clock += EncryptedCommunityKeyVault.COOLDOWN_MS - 1
        assertNull(storedSetup(prefs, accounts).joined, "within the cooldown nothing is tried")
        store.clock += 1
        val setup = storedSetup(prefs, accounts)
        assertEquals(HOST, setup.joined)
        assertEquals(member, setup.pubkey)
        assertEquals("ab".repeat(32), store.vault.load()?.secretHex)
        assertFalse(store.vault.failing())
    }

    @Test
    fun retryNow_opensAgainAtOnce() {
        val store = FlakyKeyStore()
        assertFailsWith<GeneralSecurityException> { store.vault.load() }
        val first = store.tries
        store.vault.retryNow()
        assertFailsWith<GeneralSecurityException> { store.vault.load() }
        assertTrue(store.tries > first, "a step the user started tries again")
        store.vault.retryNow()
        store.broken = false
        assertNull(store.vault.load())
        assertFalse(store.vault.failing())
    }

    @Test
    fun anInterruptedOpen_isNoFailure_andTheNextReadTriesAgain() {
        val store = FlakyKeyStore().apply { interruptWaits = true }
        assertFailsWith<InterruptedException> { store.vault.load() }
        assertFalse(store.vault.failing(), "a stopped thread says nothing about the key store")
        val first = store.tries
        store.interruptWaits = false
        store.broken = false
        assertNull(store.vault.load())
        assertTrue(store.tries > first)
    }

    @Test
    fun aKeyStoreThatOpens_isOpenedOnce() {
        var tries = 0
        val vault = EncryptedCommunityKeyVault(app, create = { tries++; app.getSharedPreferences("community-vault-test", Context.MODE_PRIVATE) })
        assertNull(vault.load())
        vault.save(StoredCommunityKey("ab".repeat(32), CommunityKeySource.DERIVED))
        assertEquals("ab".repeat(32), vault.load()?.secretHex)
        assertTrue(vault.loadEarlier().isEmpty())
        assertEquals(1, tries)
    }
}
