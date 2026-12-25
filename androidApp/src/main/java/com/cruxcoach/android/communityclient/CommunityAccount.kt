package com.cruxcoach.android.communityclient

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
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

/**
 * Where the own community key came from. [EARLIER]: an earlier key the user took back ("Try an
 * earlier key"); it stays until the app key changes, then follows it again like [DERIVED].
 */
enum class CommunityKeySource { DERIVED, RANDOM, IMPORTED, EARLIER }

/** Whether a member still has to back up the community key in use. Only a random one (Amber): no app key brings it back. */
enum class CommunityKeyBackup {
    /** It comes back by itself, the user brought it along, or it is backed up. */
    NOT_NEEDED,

    /** Not backed up: the room list reminds the user. */
    MISSING,

    /** Not backed up and the reminder closed: only the account page still says so. */
    MISSING_HINT_CLOSED,
}

/**
 * The own community key as stored: the secret key as hex, and where it came from. [pinnedApp]: for
 * [CommunityKeySource.EARLIER], the app's public key when it was taken back.
 */
internal data class StoredCommunityKey(val secretHex: String, val source: CommunityKeySource, val pinnedApp: String? = null)

/** The own community key with its public key, ready to sign. */
internal class OwnCommunityKey(val secret: ByteArray, val pubkey: String, val source: CommunityKeySource, val pinnedApp: String? = null)

/**
 * Keeps the own community key, and every key that was the own key before ([loadEarlier], newest
 * last): a key is never deleted, because it may be a member this device does not know of. Only
 * the user's "Remove from device" deletes them ([clear]).
 */
internal interface CommunityKeyVault {
    fun load(): StoredCommunityKey?
    fun save(key: StoredCommunityKey)
    fun loadEarlier(): List<StoredCommunityKey>

    /** Writes the own key and the earlier keys together, in one step, so no key is lost between two writes. */
    fun replace(own: StoredCommunityKey, earlier: List<StoredCommunityKey>)

    /** Deletes the own key and every earlier key ("Remove from device"). */
    fun clear()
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

    /** What the user did about a backup of the own key with this public key; null for nothing yet. */
    fun loadBackup(pubkey: String): String?
    fun saveBackup(pubkey: String, done: String)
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
        return OwnCommunityKey(secret, pubkeyOf(secret), stored.source, stored.pinnedApp)
    }

    /**
     * A derived key that is no member yet, derived again from the app key of now; the old one is
     * kept. A key taken back follows too, once the app key is another than when it was taken back.
     */
    private fun followAppKey(current: OwnCommunityKey): OwnCommunityKey {
        if (modes.loadOwnMember() == current.pubkey) return current
        val follows = when (current.source) {
            CommunityKeySource.DERIVED -> true
            CommunityKeySource.EARLIER -> runCatching { app.pubkey }.getOrNull()?.let { it != current.pinnedApp } == true
            else -> false
        }
        if (!follows) return current
        // An app key store that does not open keeps the community key as it is.
        val local = runCatching { if (app.usesAmber) null else app.localSecret() }.getOrNull() ?: return current
        val again = runCatching { CommunityKeyDerivation.derive(local) }.getOrNull() ?: return current
        if (again.contentEquals(current.secret) && current.source == CommunityKeySource.DERIVED) return current
        val next = StoredCommunityKey(again.toLowerHex(), CommunityKeySource.DERIVED)
        vault.replace(next, earlierWith(current.stored(), next.secretHex))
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
        val next = StoredCommunityKey(secret.toLowerHex(), CommunityKeySource.IMPORTED)
        cached = null
        vault.replace(next, earlierWith(own()?.stored(), next.secretHex))
        cached = null
        return own() ?: error("the community key was not saved")
    }

    /** How many keys were the own key before. */
    @Synchronized
    fun earlierCount(): Int = vault.loadEarlier().size

    /**
     * Before an invite is claimed: a key taken back ([CommunityKeySource.EARLIER]) that is no
     * member gives way to the key derived from the app key of now, so the new membership belongs
     * to the key a restored app key brings back. The taken-back key stays among the earlier keys.
     * Imported and random keys stay: an imported Buzz key is the user's choice, and a random key
     * is the one for Amber, which has no key to derive from.
     */
    @Synchronized
    fun prepareForInvite() {
        val current = own() ?: return
        if (current.source != CommunityKeySource.EARLIER || ownIsMember()) return
        val local = runCatching { if (app.usesAmber) null else app.localSecret() }.getOrNull() ?: return
        val derived = runCatching { CommunityKeyDerivation.derive(local) }.getOrNull() ?: return
        val next = StoredCommunityKey(derived.toLowerHex(), CommunityKeySource.DERIVED)
        cached = null
        vault.replace(next, earlierWith(current.stored(), next.secretHex))
        cached = null
    }

    /**
     * Takes the newest earlier key back as the own key, for an own key the server does not know.
     * The current key goes to the front of the earlier keys, so trying again goes through all of
     * them. The key derived from the app key of now stays derived; any other key taken back stays
     * until the app key changes ([CommunityKeySource.EARLIER]). Own key and earlier keys are
     * written in one step.
     */
    @Synchronized
    fun useEarlier(): OwnCommunityKey? {
        check(!ownIsMember()) { "the community account is a member; it is not replaced" }
        // own() first: following the app key may add to the earlier keys, read after it.
        val current = own()?.stored()
        val earlier = vault.loadEarlier()
        val next = earlier.lastOrNull { it.secretHex != current?.secretHex } ?: return null
        val local = runCatching { if (app.usesAmber) null else app.localSecret() }.getOrNull()
        val derivedNow = local?.let { runCatching { CommunityKeyDerivation.derive(it).toLowerHex() }.getOrNull() }
        val taken = when {
            next.secretHex == derivedNow -> StoredCommunityKey(next.secretHex, CommunityKeySource.DERIVED)
            next.source == CommunityKeySource.DERIVED || next.source == CommunityKeySource.EARLIER ->
                StoredCommunityKey(next.secretHex, CommunityKeySource.EARLIER, pinnedApp = runCatching { app.pubkey }.getOrNull())
            else -> StoredCommunityKey(next.secretHex, next.source)
        }
        val rest = earlier.filter { it.secretHex != next.secretHex && it.secretHex != current?.secretHex }
        cached = null
        vault.replace(taken, listOfNotNull(current) + rest)
        cached = null
        return own()
    }

    /** The earlier keys with [old] added as the newest, and without the key that becomes the own key. */
    private fun earlierWith(old: StoredCommunityKey?, newOwn: String): List<StoredCommunityKey> =
        vault.loadEarlier().filter { it.secretHex != old?.secretHex && it.secretHex != newOwn } +
            listOfNotNull(old?.takeIf { it.secretHex != newOwn })

    private fun OwnCommunityKey.stored() = StoredCommunityKey(secret.toLowerHex(), source)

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

    /** The own key if nothing but a backup brings it back. */
    private fun randomOwn(): OwnCommunityKey? = own()?.takeIf { it.source == CommunityKeySource.RANDOM }

    /** Kept per key, so a new key is asked for again. */
    @Synchronized
    fun backup(): CommunityKeyBackup {
        if (mode() != CommunityAccountMode.OWN || !ownIsMember()) return CommunityKeyBackup.NOT_NEEDED
        val own = randomOwn() ?: return CommunityKeyBackup.NOT_NEEDED
        return when (modes.loadBackup(own.pubkey)) {
            BACKUP_MADE -> CommunityKeyBackup.NOT_NEEDED
            BACKUP_HINT_CLOSED -> CommunityKeyBackup.MISSING_HINT_CLOSED
            else -> CommunityKeyBackup.MISSING
        }
    }

    /** The own key was shown or copied, encrypted, in its backup dialog. */
    @Synchronized
    fun backupMade() {
        randomOwn()?.let { modes.saveBackup(it.pubkey, BACKUP_MADE) }
    }

    /** The user closed the reminder. */
    @Synchronized
    fun closeBackupHint() {
        if (backup() == CommunityKeyBackup.MISSING) randomOwn()?.let { modes.saveBackup(it.pubkey, BACKUP_HINT_CLOSED) }
    }

    /**
     * Whether a join after "Remove from device" brings the own key back: it is the key the app
     * key derives (or none was made yet). A random key (Amber), an imported or an earlier key is
     * gone with the removal unless the user backed it up.
     */
    @Synchronized
    fun ownComesBack(): Boolean = own() == null || ownIsDerived()

    /** The own key is the one the app key derives, or would be once it is made (never with Amber). */
    @Synchronized
    fun ownIsDerived(): Boolean {
        val local = runCatching { if (app.usesAmber) null else app.localSecret() }.getOrNull() ?: return false
        val derived = runCatching { CommunityKeyDerivation.derive(local) }.getOrNull() ?: return false
        return own()?.secret?.contentEquals(derived) ?: true
    }

    /**
     * Whether "Remove from device" loses no key: [forgetAll] deletes the own key and every earlier
     * key, whatever the mode, so only a derived own key and no earlier one are safe without a backup.
     */
    @Synchronized
    fun removalKeepsKeys(): Boolean = ownComesBack() && earlierCount() == 0

    /**
     * "Remove from device": the own key and every earlier key go. The confirmed member goes with
     * the feature's preferences; the mode stays there ([CommunityLocalData]).
     */
    @Synchronized
    fun forgetAll() {
        cached = null
        vault.clear()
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
        const val BACKUP_MADE = "made"
        const val BACKUP_HINT_CLOSED = "hint_closed"
    }
}

/**
 * The own community key in its own encrypted preferences file, apart from the app key's file.
 * A file that did not open is not tried again for [COOLDOWN_MS]: reads in that time fail at once
 * with the same error instead of going through the tries and their waits again ([open]). After
 * it, the next read tries again, so a Keystore that comes up late (at boot, after an update)
 * heals on its own; a step the user starts tries at once ([retryNow]).
 */
internal class EncryptedCommunityKeyVault(
    private val context: Context,
    private val create: () -> SharedPreferences = { createEncrypted(context) },
    private val pause: (Long) -> Unit = { Thread.sleep(it) },
    private val now: () -> Long = { SystemClock.elapsedRealtime() },
) : CommunityKeyVault {
    private var opened: SharedPreferences? = null
    private var failedAt: Long? = null
    private var lastError: Exception? = null

    private val prefs: SharedPreferences
        get() = synchronized(this) {
            opened?.let { return it }
            val at = failedAt
            if (at != null && now() - at < COOLDOWN_MS) throw IllegalStateException("community key store unreadable", lastError)
            try {
                open().also {
                    opened = it
                    failedAt = null
                    lastError = null
                }
            } catch (e: InterruptedException) {
                // The thread was stopped (a cancelled worker): no verdict on the key store.
                throw e
            } catch (e: Exception) {
                failedAt = now()
                lastError = e
                throw e
            }
        }

    /** The last open failed, and the file is not open yet. */
    @Synchronized
    fun failing(): Boolean = opened == null && failedAt != null

    /** A step the user started: the next read opens the file again, also within the cooldown. */
    @Synchronized
    fun retryNow() {
        failedAt = null
    }

    override fun load(): StoredCommunityKey? {
        val secret = prefs.getString(KEY_SECRET, null) ?: return null
        val source = prefs.getString(KEY_SOURCE, null)
            ?.let { stored -> CommunityKeySource.entries.firstOrNull { it.name == stored } }
            ?: CommunityKeySource.IMPORTED
        return StoredCommunityKey(secret, source, prefs.getString(KEY_PINNED, null))
    }

    override fun save(key: StoredCommunityKey) {
        // commit, not apply: the key is on disk before anything signs with it.
        check(prefs.edit().putString(KEY_SECRET, key.secretHex).putString(KEY_SOURCE, key.source.name).commit()) {
            "the community key was not saved"
        }
    }

    override fun loadEarlier(): List<StoredCommunityKey> =
        prefs.getString(KEY_EARLIER, null).orEmpty().lines().mapNotNull { line ->
            // A source this build does not know still keeps the key.
            val source = CommunityKeySource.entries.firstOrNull { it.name == line.substringBefore(':') } ?: CommunityKeySource.IMPORTED
            line.substringAfter(':', "").takeIf { it.isNotEmpty() }?.let { StoredCommunityKey(it, source) }
        }

    override fun replace(own: StoredCommunityKey, earlier: List<StoredCommunityKey>) {
        // One commit writes the whole file (with backup and rename): both slots or neither.
        val edit = prefs.edit()
            .putString(KEY_SECRET, own.secretHex)
            .putString(KEY_SOURCE, own.source.name)
            .putString(KEY_EARLIER, earlier.joinToString("\n") { "${it.source.name}:${it.secretHex}" })
        if (own.pinnedApp != null) edit.putString(KEY_PINNED, own.pinnedApp) else edit.remove(KEY_PINNED)
        check(edit.commit()) { "the community keys were not saved" }
    }

    override fun clear() {
        check(prefs.edit().clear().commit()) { "the community keys were not removed" }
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
            } catch (e: InterruptedException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                Log.w(TAG, "event=vault_open_failed attempt=${attempt + 1}")
                if (attempt < OPEN_TRIES - 1) pause(RETRY_MS)
            }
        }
        val stored = fileOf(context)
        if (stored.exists() && stored.length() > 0) throw IllegalStateException("community key store unreadable", lastError)
        context.deleteSharedPreferences(FILE)
        return create()
    }

    companion object {
        /** Excluded from cloud backup and device transfer (backup_rules.xml, data_extraction_rules.xml). */
        const val FILE = "community_account_secure"

        /** How long a file that did not open is not tried again, unless the user starts a step. */
        const val COOLDOWN_MS = 30_000L

        /** Whether the file exists, without opening it: no Keystore, nothing created. */
        fun exists(context: Context): Boolean = fileOf(context).exists()

        private fun fileOf(context: Context) = File(context.dataDir, "shared_prefs/$FILE.xml")

        private fun createEncrypted(context: Context): SharedPreferences = EncryptedSharedPreferences.create(
            context,
            FILE,
            MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
        private const val TAG = "CommunityAccount"
        private const val KEY_SECRET = "secret"
        private const val KEY_SOURCE = "source"
        private const val KEY_EARLIER = "earlier"
        private const val KEY_PINNED = "pinned_app"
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

    override fun loadBackup(pubkey: String): String? = prefs.getString(KEY_BACKUP_PREFIX + pubkey, null)

    override fun saveBackup(pubkey: String, done: String) {
        prefs.edit().putString(KEY_BACKUP_PREFIX + pubkey, done).apply()
    }

    companion object {
        /** Kept by "Remove from device": the next join uses the identity the user chose. */
        const val KEY_MODE = "account_mode"
        /** The own key the server confirmed as a member; read without the key store too ([neverUsedSetup]). */
        internal const val KEY_OWN_MEMBER = "own_member_pubkey"
        /** With the public key; the key itself is only in its encrypted file. */
        private const val KEY_BACKUP_PREFIX = "backup:"
    }
}

private fun String.hexToBytesOrNull(): ByteArray? {
    if (length % 2 != 0 || any { Character.digit(it, 16) < 0 }) return null
    return ByteArray(length / 2) { i -> ((Character.digit(this[2 * i], 16) shl 4) + Character.digit(this[2 * i + 1], 16)).toByte() }
}

private fun ByteArray.toLowerHex(): String = joinToString("") { "%02x".format(it) }
