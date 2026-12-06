package com.cruxcoach.android.communityclient

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.cruxcoach.android.nostr.NostrSigner
import com.cruxcoach.android.nostr.SignerMode
import com.cruxcoach.android.nostr.backup.HkdfSha256
import java.io.File

/** Which key the community sees. */
enum class CommunityAccountMode {
    /** A community account of its own, apart from the user's public CruxCoach identity. The default. */
    OWN,

    /** The CruxCoach identity (app key or Amber). Links the public profile to the community for good. */
    APP_IDENTITY,
}

/** Where the own community key came from. */
enum class CommunityKeySource { DERIVED, RANDOM, IMPORTED }

/** The own community key as stored: the secret key as hex, and where it came from. */
internal data class StoredCommunityKey(val secretHex: String, val source: CommunityKeySource)

/** The own community key with its public key, ready to sign. */
internal class OwnCommunityKey(val secret: ByteArray, val pubkey: String, val source: CommunityKeySource)

/**
 * Keeps the own community key, and every key that was the own key before ([loadEarlier], newest
 * last): a key is never deleted, because it may be a member this device does not know of.
 */
internal interface CommunityKeyVault {
    fun load(): StoredCommunityKey?
    fun save(key: StoredCommunityKey)
    fun loadEarlier(): List<StoredCommunityKey>
    fun saveEarlier(keys: List<StoredCommunityKey>)
}

/** The user's CruxCoach identity, as far as the community account needs it. */
internal interface AppIdentity {
    val pubkey: String
    val usesAmber: Boolean

    /** The app's own secret key; null while Amber holds the key. */
    fun localSecret(): ByteArray?
}

/** Where the chosen mode is kept, and the membership saved before the own account existed. */
internal interface AccountModeStore {
    fun loadMode(): String?
    fun saveMode(mode: String)

    /** The key that joined in builds before the own account (it was always the CruxCoach identity). */
    fun legacyJoinedPubkey(): String?

    /** The own key the server confirmed as a member, if any. Kept when the device forgets the community. */
    fun loadOwnMember(): String?
    fun saveOwnMember(pubkey: String)
}

/**
 * The own community key for users with the app's own key, derived from that key so that restoring
 * the app key brings the same community account back:
 * `HKDF-SHA256(ikm = app secret key, salt = "cruxcoach-community-key", info = "v1")`, 32 bytes.
 * An output that is no valid secp256k1 secret key (0 or ≥ n) is not reduced; the next try uses
 * info `v1|1`, then `v1|2`, and so on. No host name goes in: one community account per app key.
 */
internal object CommunityKeyDerivation {
    const val SALT = "cruxcoach-community-key"
    const val INFO = "v1"
    private const val MAX_TRIES = 64

    fun derive(
        appSecret: ByteArray,
        hkdf: (info: String) -> ByteArray = { info ->
            HkdfSha256.derive(appSecret, SALT.encodeToByteArray(), info.encodeToByteArray(), SECRET_BYTES)
        },
    ): ByteArray {
        require(isValidSecret(appSecret)) { "not a secret key" }
        repeat(MAX_TRIES) { n ->
            val candidate = hkdf(if (n == 0) INFO else "$INFO|$n")
            if (isValidSecret(candidate)) return candidate
        }
        // Each try fails with a chance of about 2^-128.
        error("no valid community key")
    }

    /** 32 bytes with 0 < k < n, n being the order of secp256k1. */
    fun isValidSecret(key: ByteArray): Boolean {
        if (key.size != SECRET_BYTES || key.all { it == 0.toByte() }) return false
        for (i in 0 until SECRET_BYTES) {
            val a = key[i].toInt() and 0xff
            val b = ORDER[i].toInt() and 0xff
            if (a != b) return a < b
        }
        return false
    }

    const val SECRET_BYTES = 32
    private val ORDER = "fffffffffffffffffffffffffffffffebaaedce6af48a03bbfd25e8cd0364141".hexToBytesOrNull()!!
}

/**
 * Which key the community sees, and the own community key.
 *
 * - The own key is made when a community step first needs it: derived from the app's key, or
 *   random with Amber, which cannot hand out key material.
 * - Until the server confirmed it as a member, a derived key follows the app key: the first step
 *   may come before the user restored their real key, and restoring it must bring the account
 *   back. Once it is a member it is only read, so an app key import, a switch to Amber or
 *   deleting the app key changes nothing here.
 * - A key that is replaced (by following the app key, or by an import) is kept among the earlier
 *   keys, never deleted: an admin may have added it as a member without this device seeing it.
 *   [useEarlier] takes it back.
 * - "Already a member?" replaces it with a key brought from the Buzz app, never a member key.
 * - With [CommunityAccountMode.OWN] nothing asks public relays about the community key.
 */
internal class CommunityAccounts(
    private val vault: CommunityKeyVault,
    private val app: AppIdentity,
    private val modes: AccountModeStore,
    private val pubkeyOf: (ByteArray) -> String,
    private val randomSecret: () -> ByteArray,
) {
    private var cached: OwnCommunityKey? = null

    /** The chosen mode. Builds before the own account joined with the CruxCoach identity, so that stays. */
    @Synchronized
    fun mode(): CommunityAccountMode {
        modes.loadMode()?.let { stored -> CommunityAccountMode.entries.firstOrNull { it.name == stored }?.let { return it } }
        val legacy = modes.legacyJoinedPubkey()
        val mode = if (legacy != null && legacy == runCatching { app.pubkey }.getOrNull()) {
            CommunityAccountMode.APP_IDENTITY
        } else {
            CommunityAccountMode.OWN
        }
        modes.saveMode(mode.name)
        return mode
    }

    @Synchronized
    fun setMode(mode: CommunityAccountMode) = modes.saveMode(mode.name)

    /**
     * The own key, if it was made, as the next step would use it: a derived key that is no member
     * yet follows the app key here already, so the key the screen shows is the one that signs.
     * A stored key that does not read back is an error, never replaced.
     */
    @Synchronized
    fun own(): OwnCommunityKey? {
        val current = cached ?: readStored() ?: return null
        cached = current
        return followAppKey(current)
    }

    private fun readStored(): OwnCommunityKey? {
        val stored = vault.load() ?: return null
        val secret = stored.secretHex.hexToBytesOrNull()?.takeIf(CommunityKeyDerivation::isValidSecret)
            ?: error("the stored community key is not readable")
        return OwnCommunityKey(secret, pubkeyOf(secret), stored.source)
    }

    /** A derived key that is no member yet, derived again from the app key of now; the old one is kept. */
    private fun followAppKey(current: OwnCommunityKey): OwnCommunityKey {
        if (current.source != CommunityKeySource.DERIVED || modes.loadOwnMember() == current.pubkey) return current
        // An app key store that does not open keeps the community key as it is.
        val local = runCatching { if (app.usesAmber) null else app.localSecret() }.getOrNull() ?: return current
        val again = runCatching { CommunityKeyDerivation.derive(local) }.getOrNull() ?: return current
        if (again.contentEquals(current.secret)) return current
        keepEarlier(StoredCommunityKey(current.secret.toLowerHex(), current.source))
        vault.save(StoredCommunityKey(again.toLowerHex(), CommunityKeySource.DERIVED))
        return OwnCommunityKey(again, pubkeyOf(again), CommunityKeySource.DERIVED).also { cached = it }
    }

    /** The own key, made now if it is missing. */
    @Synchronized
    fun ensureOwn(): OwnCommunityKey {
        own()?.let { return it }
        val local = if (app.usesAmber) null else app.localSecret()
        val made = if (local != null) {
            StoredCommunityKey(CommunityKeyDerivation.derive(local).toLowerHex(), CommunityKeySource.DERIVED)
        } else {
            StoredCommunityKey(newRandomSecret().toLowerHex(), CommunityKeySource.RANDOM)
        }
        vault.save(made)
        cached = null
        return own() ?: error("the community key was not saved")
    }

    /**
     * Replaces the own key with [secret] ("already a member?"). Never a key the server confirmed as
     * a member; the replaced key is kept among the earlier keys.
     */
    @Synchronized
    fun importOwn(secret: ByteArray): OwnCommunityKey {
        require(CommunityKeyDerivation.isValidSecret(secret)) { "not a secret key" }
        check(!ownIsMember()) { "the community account is a member; it is not replaced" }
        own()?.let { keepEarlier(StoredCommunityKey(it.secret.toLowerHex(), it.source)) }
        vault.save(StoredCommunityKey(secret.toLowerHex(), CommunityKeySource.IMPORTED))
        cached = null
        return own() ?: error("the community key was not saved")
    }

    /** How many keys were the own key before. */
    @Synchronized
    fun earlierCount(): Int = vault.loadEarlier().size

    /**
     * Takes the newest earlier key back as the own key, for an own key the server does not know.
     * The current key goes to the front of the earlier keys, so trying again goes through all of
     * them. A key taken back no longer follows the app key.
     */
    @Synchronized
    fun useEarlier(): OwnCommunityKey? {
        check(!ownIsMember()) { "the community account is a member; it is not replaced" }
        // own() first: following the app key may add to the earlier keys, read after it.
        val current = own()
        val earlier = vault.loadEarlier().toMutableList()
        val next = earlier.removeLastOrNull() ?: return null
        current?.let { earlier.add(0, StoredCommunityKey(it.secret.toLowerHex(), it.source)) }
        vault.saveEarlier(earlier)
        val source = if (next.source == CommunityKeySource.DERIVED) CommunityKeySource.IMPORTED else next.source
        vault.save(StoredCommunityKey(next.secretHex, source))
        cached = null
        return own()
    }

    private fun keepEarlier(key: StoredCommunityKey) {
        val earlier = vault.loadEarlier().filter { it.secretHex != key.secretHex } + key
        vault.saveEarlier(earlier.takeLast(MAX_EARLIER_KEYS))
    }

    /** The server let [pubkey] in as a member; if it is the own key, that key stays from now on. */
    @Synchronized
    fun confirmMember(pubkey: String) {
        if (own()?.pubkey == pubkey && modes.loadOwnMember() != pubkey) modes.saveOwnMember(pubkey)
    }

    /** Whether the own key is a member, as far as this device saw. */
    @Synchronized
    fun ownIsMember(): Boolean = own()?.pubkey?.let { it == modes.loadOwnMember() } ?: false

    /** The key the community sees now, without making one. */
    @Synchronized
    fun currentPubkey(): String? = when (mode()) {
        CommunityAccountMode.OWN -> own()?.pubkey
        CommunityAccountMode.APP_IDENTITY -> runCatching { app.pubkey }.getOrNull()
    }

    /** Public relays may hear of the community key only when it is the public identity anyway. */
    fun mayAskPublicRelays(): Boolean = mode() == CommunityAccountMode.APP_IDENTITY

    private fun newRandomSecret(): ByteArray {
        repeat(MAX_RANDOM_TRIES) {
            val candidate = randomSecret()
            if (CommunityKeyDerivation.isValidSecret(candidate)) return candidate
        }
        error("no valid random key")
    }

    private companion object {
        const val MAX_RANDOM_TRIES = 64
        const val MAX_EARLIER_KEYS = 8
    }
}

/** The own community key in its own encrypted preferences file, apart from the app key's file. */
internal class EncryptedCommunityKeyVault(private val context: Context) : CommunityKeyVault {
    private val prefs: SharedPreferences by lazy { open() }

    override fun load(): StoredCommunityKey? {
        val secret = prefs.getString(KEY_SECRET, null) ?: return null
        val source = prefs.getString(KEY_SOURCE, null)
            ?.let { stored -> CommunityKeySource.entries.firstOrNull { it.name == stored } }
            ?: CommunityKeySource.IMPORTED
        return StoredCommunityKey(secret, source)
    }

    override fun save(key: StoredCommunityKey) {
        // commit, not apply: the key is on disk before anything signs with it.
        check(prefs.edit().putString(KEY_SECRET, key.secretHex).putString(KEY_SOURCE, key.source.name).commit()) {
            "the community key was not saved"
        }
    }

    override fun loadEarlier(): List<StoredCommunityKey> =
        prefs.getString(KEY_EARLIER, null).orEmpty().lines().mapNotNull { line ->
            val source = CommunityKeySource.entries.firstOrNull { it.name == line.substringBefore(':') } ?: return@mapNotNull null
            line.substringAfter(':', "").takeIf { it.isNotEmpty() }?.let { StoredCommunityKey(it, source) }
        }

    override fun saveEarlier(keys: List<StoredCommunityKey>) {
        check(prefs.edit().putString(KEY_EARLIER, keys.joinToString("\n") { "${it.source.name}:${it.secretHex}" }).commit()) {
            "the earlier community keys were not saved"
        }
    }

    /**
     * Opens the file, with a few tries for the Keystore hiccups the app key store also sees. A file
     * that exists but does not open is never wiped: that would lose the community account.
     */
    private fun open(): SharedPreferences {
        var lastError: Exception? = null
        repeat(OPEN_TRIES) { attempt ->
            try {
                return create()
            } catch (e: Exception) {
                lastError = e
                Log.w(TAG, "event=vault_open_failed attempt=${attempt + 1}")
                if (attempt < OPEN_TRIES - 1) Thread.sleep(RETRY_MS)
            }
        }
        val file = File(context.dataDir, "shared_prefs/$FILE.xml")
        if (file.exists() && file.length() > 0) throw IllegalStateException("community key store unreadable", lastError)
        context.deleteSharedPreferences(FILE)
        return create()
    }

    private fun create(): SharedPreferences = EncryptedSharedPreferences.create(
        context,
        FILE,
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
    )

    companion object {
        /** Excluded from cloud backup and device transfer (backup_rules.xml, data_extraction_rules.xml). */
        const val FILE = "community_account_secure"
        private const val TAG = "CommunityAccount"
        private const val KEY_SECRET = "secret"
        private const val KEY_SOURCE = "source"
        private const val KEY_EARLIER = "earlier"
        private const val OPEN_TRIES = 3
        private const val RETRY_MS = 200L
    }
}

/** The CruxCoach identity from the app's signer. Reading the local key never creates one with Amber. */
internal class NostrAppIdentity(private val nostrSigner: NostrSigner) : AppIdentity {
    override val pubkey: String get() = nostrSigner.getPublicKeyHex()
    override val usesAmber: Boolean get() = nostrSigner.getStoredSignerMode() == SignerMode.AMBER
    override fun localSecret(): ByteArray? = if (usesAmber) null else nostrSigner.keyPair.privKey
}

/** The mode next to the feature's other small settings; the legacy membership is the one saved there. */
internal class PrefsAccountModeStore(
    private val prefs: SharedPreferences,
    private val joinedPubkeyKey: String,
) : AccountModeStore {
    override fun loadMode(): String? = prefs.getString(KEY_MODE, null)
    override fun saveMode(mode: String) {
        prefs.edit().putString(KEY_MODE, mode).apply()
    }

    override fun legacyJoinedPubkey(): String? = prefs.getString(joinedPubkeyKey, null)

    override fun loadOwnMember(): String? = prefs.getString(KEY_OWN_MEMBER, null)

    override fun saveOwnMember(pubkey: String) {
        // commit: this decides whether the key may still be replaced.
        prefs.edit().putString(KEY_OWN_MEMBER, pubkey).commit()
    }

    private companion object {
        const val KEY_MODE = "account_mode"
        const val KEY_OWN_MEMBER = "own_member_pubkey"
    }
}

private fun String.hexToBytesOrNull(): ByteArray? {
    if (length % 2 != 0 || any { Character.digit(it, 16) < 0 }) return null
    return ByteArray(length / 2) { i -> ((Character.digit(this[2 * i], 16) shl 4) + Character.digit(this[2 * i + 1], 16)).toByte() }
}

private fun ByteArray.toLowerHex(): String = joinToString("") { "%02x".format(it) }
