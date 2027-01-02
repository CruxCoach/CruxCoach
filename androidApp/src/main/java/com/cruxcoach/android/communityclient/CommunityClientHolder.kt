package com.cruxcoach.android.communityclient

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import app.cash.sqldelight.db.SqlDriver
import com.cruxcoach.android.data.SqlCipherKeyManager
import com.cruxcoach.android.nostr.NostrSigner
import com.cruxcoach.android.nostr.SignerMode
import com.cruxcoach.android.payment.NostrProfileManager
import com.cruxcoach.android.payment.PublishedProfileLookup
import com.cruxcoach.communityclient.CommunityApi
import com.cruxcoach.communityclient.CommunityClient
import com.cruxcoach.communityclient.CommunityEndpoint
import com.cruxcoach.communityclient.CommunityEvent
import com.cruxcoach.communityclient.CommunityJoin
import com.cruxcoach.communityclient.CommunityNotifyCheck
import com.cruxcoach.communityclient.CommunityProfile
import com.cruxcoach.communityclient.ProfileBase
import com.cruxcoach.communityclient.ReadStateBlob
import com.cruxcoach.communityclient.ReadStateStore
import com.cruxcoach.communityclient.SessionState
import com.cruxcoach.communityclient.StoredReadState
import com.cruxcoach.communityclient.UnixClock
import com.cruxcoach.communityclient.CommunitySigner
import com.cruxcoach.data.CommunityDriverFactory
import com.vitorpamplona.quartz.nip01Core.core.hexToByteArray
import com.vitorpamplona.quartz.nip01Core.core.toHexKey
import com.vitorpamplona.quartz.nip01Core.crypto.KeyPair
import com.vitorpamplona.quartz.nip01Core.signers.NostrSignerInternal
import com.vitorpamplona.quartz.nip19Bech32.toNpub
import com.vitorpamplona.quartz.nip01Core.signers.NostrSigner as QuartzSigner
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.security.SecureRandom
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

/** What the community screens need to know before a client exists. */
data class CommunitySetup(
    /** The user turned the feature on. Nothing reaches the server before that. */
    val enabled: Boolean,
    /** The community this key joined, if any. */
    val joined: CommunityEndpoint?,
    /** Just joined with an invite: ask for the name people see, once. */
    val askName: Boolean = false,
    /** Which key the community sees. */
    val mode: CommunityAccountMode = CommunityAccountMode.OWN,
    /** That key, once it exists (the own key is made at the first join step). */
    val pubkey: String? = null,
    /** The own key is a member: "Already a member?" may not replace it. */
    val ownIsMember: Boolean = false,
    /** Keys that were the own key before, to try when the server does not know the current one. */
    val earlierKeys: Int = 0,
    /** An own key exists (whatever the mode): it can be backed up. */
    val hasOwnKey: Boolean = false,
    /**
     * This device's key may be a member already: the CruxCoach identity, a confirmed own key, or
     * the own key the app key derives. "Already a member?" then connects with it first.
     */
    val canConnect: Boolean = false,
    /** Whether a member still has to back up the key in use. */
    val backup: CommunityKeyBackup = CommunityKeyBackup.NOT_NEEDED,
    /** CruxCoach signs with Amber (whichever account the community sees): joining offers that account too. */
    val amber: Boolean = false,
)

/**
 * Whether the community account on this phone stays when the app's own key changes (importing
 * a key, switching between Amber and the key in the app, deleting the local key): the own
 * community account, once the server confirmed it as a member. A derived key that is no member
 * yet follows the app key, and with the CruxCoach identity the community sees the app key itself.
 */
internal fun CommunitySetup.accountStaysOnKeyChange(): Boolean = mode == CommunityAccountMode.OWN && ownIsMember

/** The user's public profile, as the app's relays hold it. */
sealed interface PublicProfile {
    /** Its newest signed kind:0, and the name it shows (empty if none). */
    data class Found(val base: ProfileBase, val name: String) : PublicProfile

    /** The relays answered without one: a first write starts empty. */
    data object None : PublicProfile

    /** No relay answered: a first write must wait, it might wipe a profile that exists. */
    data object Unavailable : PublicProfile
}

/** The first community profile would start without the public one. */
class PublicProfileUnavailableException : Exception("public profile unavailable")

/**
 * Owns the one [CommunityClient] of the app and the feature's own small settings
 * file. The client exists only while the feature is on and a community is joined,
 * and it is rebuilt when the key the community sees changes.
 *
 * That key is the own community account by default ([CommunityAccounts]); the
 * CruxCoach identity only if the user chose it.
 */
@Singleton
class CommunityClientHolder @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val nostrSigner: NostrSigner,
    private val profileManager: NostrProfileManager,
    private val keyManager: dagger.Lazy<SqlCipherKeyManager>,
    @param:Named("nostr") private val okHttpClient: OkHttpClient,
) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val clock = UnixClock { System.currentTimeMillis() / 1000 }
    private val http by lazy { OkHttpCommunityHttp(okHttpClient) }
    private val sockets by lazy { OkHttpCommunitySocketFactory(okHttpClient) }
    private val vault = EncryptedCommunityKeyVault(context)
    private val accounts = CommunityAccounts(
        vault = vault,
        app = NostrAppIdentity(nostrSigner),
        modes = PrefsAccountModeStore(prefs, KEY_JOINED_PUBKEY),
        pubkeyOf = { KeyPair(privKey = it).pubKey.toHexKey() },
        randomSecret = { ByteArray(CommunityKeyDerivation.SECRET_BYTES).also(SecureRandom()::nextBytes) },
    )

    /**
     * The cache file [prebuild] opened, until the client for its key and community takes it; before
     * [_setup], as each read of the setup closes one of another key ([readSetup]).
     */
    private val ahead = CacheAhead<Pair<CommunityEndpoint, String>, SqlCommunityCache>(
        scope = scope,
        exists = { (_, pubkey) -> context.getDatabasePath(CommunityCacheFiles.fileName(pubkey)).exists() },
        // This key's own encrypted file, as the client opens it.
        make = { (endpoint, pubkey) -> SqlCommunityCache(context, pubkey, endpoint.host, clock) { name -> openCacheFile(pubkey, name) } },
        open = { it.openNow() },
        close = { it.close(scope) },
        elapsedMillis = { SystemClock.elapsedRealtime() },
        log = { Log.i(TAG, it) },
    )

    /** The signer for the own key, made once per key. */
    private var ownSigner: Pair<String, QuartzSigner>? = null

    /** The setup was read again once after the key store did not open ([retrySetupOnce]); before [_setup], which reads it. */
    private var setupRetried = false

    private val _setup = MutableStateFlow(readSetup())
    val setup: StateFlow<CommunitySetup> = _setup.asStateFlow()

    private val roomPrefsStore = RoomPrefsStore(prefs)

    /** The switch "Benachrichtigungen", the background check's state and the notifications on show. */
    internal val notices = CommunityNotices(prefs, CommunityNotifications(context), clock)
    internal val unixClock: UnixClock get() = clock
    internal val notifyPort: CommunityNotifyPort by lazy { HolderNotifyPort(this) }

    /** Favourites, muted rooms and hidden people of the key and community in use, on this device. */
    val roomPrefs: Flow<RoomPrefs> = combine(setup, roomPrefsStore.changes) { current, _ -> roomPrefsFor(current) }.distinctUntilChanged()

    /** What [roomPrefs] gives for [setup], read now: for a first state made before the flow ran. */
    internal fun roomPrefsFor(setup: CommunitySetup): RoomPrefs = RoomPrefsStore.scopeOf(setup)?.let(roomPrefsStore::load) ?: RoomPrefs()

    fun setFavorite(channelId: String, on: Boolean) {
        RoomPrefsStore.scopeOf(_setup.value)?.let { roomPrefsStore.setFavorite(it, channelId, on) }
    }

    fun setMuted(channelId: String, on: Boolean) {
        RoomPrefsStore.scopeOf(_setup.value)?.let { roomPrefsStore.setMuted(it, channelId, on) }
    }

    /** What the room [channelId] notifies for, on this device. */
    fun setNotifyLevel(channelId: String, level: RoomNotifyLevel) {
        RoomPrefsStore.scopeOf(_setup.value)?.let { roomPrefsStore.setLevel(it, channelId, level) }
    }

    /** Follows the thread or forum topic [rootId] on this device, or stops ([RoomPrefsStore.setThreadFollowed]). */
    fun setThreadFollowed(rootId: String, follow: Boolean, mine: Boolean) {
        RoomPrefsStore.scopeOf(_setup.value)?.let { roomPrefsStore.setThreadFollowed(it, rootId, follow, mine) }
    }

    /** Hides [pubkey]'s messages in every room on this device ("Hide person"), or shows them again. */
    fun setHidden(pubkey: String, on: Boolean) {
        RoomPrefsStore.scopeOf(_setup.value)?.let { roomPrefsStore.setHidden(it, pubkey, on) }
    }

    /** The user left [channelId]: its favourite and mute go, so a rejoin starts plain; so does where it was left. */
    fun forgetRoom(channelId: String) {
        // Its composer drafts go too, with those of its threads and topics.
        drafts?.forgetRoom(channelId)
        RoomPrefsStore.scopeOf(_setup.value)?.let { roomPrefsStore.forgetRoom(it, channelId) }
        places?.forgetRoom(channelId)
    }

    /** Rooms whose screen shows (the room, one of its threads or topics), once per screen. */
    private val roomsOnScreen = MutableStateFlow<List<String>>(emptyList())

    /**
     * A screen of [channelId] (the room, one of its threads or topics) shows, or no longer does:
     * while one shows, the room's messages notify nothing ([CommunityLiveNotices]).
     */
    fun roomOnScreen(channelId: String, shown: Boolean) {
        roomsOnScreen.update { if (shown) it + channelId else it - channelId }
    }

    private val topicMarks = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** A forum topic is opened from its card: [mark] is what its dot counted from ([takeTopicMark]). */
    fun handTopicMark(rootId: String, mark: Long) {
        topicMarks[rootId] = mark
    }

    /** The mark [handTopicMark] left for the topic [rootId], once; null when it was opened another way. */
    fun takeTopicMark(rootId: String): Long? = topicMarks.remove(rootId)

    private val _running = MutableStateFlow<CommunityClient?>(null)

    /** The client while one runs ([client] starts it, a switch of key or community ends it). */
    val running: StateFlow<CommunityClient?> = _running.asStateFlow()

    // While the app is on screen, Android's network reaches the running client's session at once.
    init { scope.followPhoneNetwork(context, running) }

    /**
     * The dot at Community in the main menu and in Settings: a room the user is in has unread messages, and it is
     * not muted or one of them mentions the user ([hasUnreadForDot]). Opening either starts the
     * client only when the community key signs without the user: the own community account, or
     * the CruxCoach identity with its key on this phone, never Amber. It connects then and, as
     * after a visit to the community, stays connected while the app is in the foreground. With
     * Amber the dot follows a client that already runs.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val unreadDot: Flow<Boolean> = setup
        .flatMapLatest { current ->
            if (current.enabled && current.joined != null && !usesAmber) client()
            running
        }
        .flatMapLatest { live ->
            if (live == null) {
                flowOf(false)
            } else {
                combine(live.rooms, live.unreadRooms, roomPrefs) { rooms, unread, chosen -> hasUnreadForDot(rooms.rooms, unread, chosen.muted) }
            }
        }
        .distinctUntilChanged()
        // Reading the setup and building the client stay off the main thread.
        .flowOn(Dispatchers.Default)

    private var client: CommunityClient? = null

    /** The read marks of [client]. */
    private var readStore: PrefsReadStateStore? = null
    private var media: CommunityMediaStore? = null
    private var clientScope: CoroutineScope? = null
    private var clientCache: SqlCommunityCache? = null
    private var clientKey: Pair<CommunityEndpoint, String>? = null

    /** Where the running client's timelines were left; made with the client and gone with it. */
    @Volatile
    private var places: TimelinePlaces? = null

    /**
     * Where the timelines of [running] were left, while it is the running client; null for one that
     * ended, so no place of one key or community reaches another's.
     */
    @Synchronized
    internal fun placesOf(running: CommunityClient?): TimelinePlaces? = places.takeIf { running != null && running === client }

    /**
     * The app is on screen. A minute after it left the screen the session disconnects (the
     * background check brings notifications). With Amber it stays as long as Amber's window waits
     * for the user, so a signature given there still finds the connection it was asked on.
     */
    private var foreground = true
    private var pauseJob: Job? = null

    /** Whom the session runs for: one started only for notifications signs in again only while they may come. */
    private val use = CommunitySessionUse { notifyPort.maySignIn() }

    init {
        scope.launch(Dispatchers.Main) {
            ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) = setForeground(true)
                override fun onStop(owner: LifecycleOwner) = setForeground(false)
            })
        }
    }

    @Synchronized
    private fun setForeground(value: Boolean) {
        foreground = value
        pauseJob?.cancel()
        pauseJob = null
        // Drafts still waiting for their write go to the file now: Android may end the app in the background.
        if (!value) drafts?.flush()
        val current = client ?: return
        if (value) {
            if (use.onReturn()) current.resume()
        } else {
            schedulePause(current)
        }
    }

    private fun schedulePause(target: CommunityClient) {
        pauseJob = scope.launch {
            delay(if (usesAmber) AMBER_GRACE_MS else BACKGROUND_GRACE_MS)
            synchronized(this@CommunityClientHolder) { if (!foreground && client === target) target.pause() }
        }
    }

    /** The key the community sees, for display; empty until the own key is made. */
    val pubkey: String get() = runCatching { accounts.currentPubkey() }.getOrNull().orEmpty()

    /** The same key as an npub, which people can give to a community admin. */
    val npub: String get() = pubkey.takeIf { it.isNotEmpty() }?.let { runCatching { it.hexToByteArray().toNpub() }.getOrDefault(it) }.orEmpty()

    /** Signatures go through Amber only with the CruxCoach identity and Amber as its signer. */
    val usesAmber: Boolean get() = runCatching { accounts.mode() }.getOrNull() == CommunityAccountMode.APP_IDENTITY &&
        nostrSigner.getStoredSignerMode().name == "AMBER"

    /** The signer for the key the community sees now; makes the own key on first use. */
    private fun currentSigner(): CommunitySigner {
        val signer = when (accounts.mode()) {
            CommunityAccountMode.OWN -> {
                val own = accounts.ensureOwn()
                QuartzCommunitySigner(signer = { ownQuartzSigner(own) }, publicKey = { own.pubkey })
            }
            CommunityAccountMode.APP_IDENTITY ->
                QuartzCommunitySigner(signer = { nostrSigner.signer }, publicKey = { nostrSigner.getPublicKeyHex() })
        }
        // The own key may just have been made: the screens show it from the setup.
        _setup.value = readSetup()
        return signer
    }

    @Synchronized
    private fun ownQuartzSigner(own: OwnCommunityKey): QuartzSigner =
        ownSigner?.takeIf { it.first == own.pubkey }?.second
            ?: NostrSignerInternal(KeyPair(privKey = own.secret)).also { ownSigner = own.pubkey to it }

    /** The Quartz signer for the key the community sees now, without making one. */
    private fun currentQuartzSigner(): QuartzSigner = when (accounts.mode()) {
        CommunityAccountMode.OWN -> ownQuartzSigner(accounts.own() ?: error("no community key"))
        CommunityAccountMode.APP_IDENTITY -> nostrSigner.signer
    }

    /**
     * Uses the CruxCoach identity instead of the own community account, or back. Membership
     * belongs to one key, so the user joins again with the other one.
     */
    fun setAccountMode(mode: CommunityAccountMode) {
        notices.clear(notifyTarget())
        accounts.setMode(mode)
        closeClient()
        _setup.value = readSetup()
    }

    /**
     * "Already a member?": makes a key from the Buzz app the own community account and
     * connects as a member. Never over an own key that is a member, in either mode, so no
     * membership is lost.
     */
    fun importAccount(secret: ByteArray) {
        vault.retryNow()
        check(readSetup().joined == null) { "leave the joined community first" }
        accounts.importOwn(secret)
        accounts.setMode(CommunityAccountMode.OWN)
        closeClient()
        markJoined(DEFAULT_COMMUNITY)
    }

    /**
     * The server does not know the own key: takes the key this device used before back and connects
     * with it, at the community joined last (or the CruxCoach community).
     */
    @Synchronized
    fun useEarlierAccount() {
        vault.retryNow()
        val endpoint = prefs.getString(KEY_HOST, null)?.let { CommunityEndpoint(it, prefs.getBoolean(KEY_SECURE, true)) } ?: DEFAULT_COMMUNITY
        accounts.useEarlier() ?: return
        accounts.setMode(CommunityAccountMode.OWN)
        closeClient()
        markJoined(endpoint)
    }

    /** The own community key as ncryptsec with [password]; null without an own key. */
    fun exportAccount(password: String): String? {
        vault.retryNow()
        return accounts.own()?.let { exportCommunityKey(it.secret, password) }
    }

    /** The own community key as a plain nsec for the Buzz app; null without an own key. */
    fun exportAccountNsec(): String? {
        vault.retryNow()
        return accounts.own()?.let { nsecOf(it.secret) }
    }

    /** The own key was shown or copied in its backup dialog: no reminder for this key any more. */
    fun backupMade() {
        runCatching { accounts.backupMade() }
        _setup.value = readSetup()
    }

    fun closeBackupHint() {
        runCatching { accounts.closeBackupHint() }
        _setup.value = readSetup()
    }

    fun setEnabled(enabled: Boolean) {
        if (!enabled) notices.clear(notifyTarget())
        prefs.edit().putBoolean(KEY_ENABLED, enabled).apply()
        if (!enabled) closeClient()
        _setup.value = readSetup()
    }

    /**
     * Remembers that this key is a member of [endpoint]; [askName] after a fresh invite.
     * [confirmed]: the server said so (an accepted invite); otherwise the first sign-in confirms it.
     */
    fun markJoined(endpoint: CommunityEndpoint, askName: Boolean = false, confirmed: Boolean = false) {
        vault.retryNow()
        val who = currentSigner().pubkey
        if (confirmed) accounts.confirmMember(who)
        val edit = prefs.edit()
            .putString(KEY_HOST, endpoint.host)
            .putBoolean(KEY_SECURE, endpoint.secure)
            .putString(KEY_JOINED_PUBKEY, who)
        if (askName) edit.putString(KEY_ASK_NAME_PUBKEY, who) else edit.remove(KEY_ASK_NAME_PUBKEY)
        edit.apply()
        _setup.value = readSetup()
    }

    /** The name step is done (saved or skipped). */
    fun nameAsked() {
        prefs.edit().remove(KEY_ASK_NAME_PUBKEY).apply()
        _setup.value = readSetup()
    }

    /**
     * The user's public profile from the app's relays, as signed. Fields saved only on
     * this device never come from here, so nothing private reaches the community.
     * With the own community account there is none: public relays never hear of that key,
     * and its first profile holds only the name the user types.
     */
    suspend fun publicProfile(): PublicProfile = withContext(Dispatchers.IO) {
        if (!accounts.mayAskPublicRelays()) return@withContext PublicProfile.None
        when (val lookup = profileManager.fetchPublishedProfile(nostrSigner.getPublicKeyHex())) {
            is PublishedProfileLookup.Found -> {
                val event = lookup.event
                val tags = event.tags.map { it.toList() }
                val asCommunityEvent = CommunityEvent(event.id, event.pubKey, event.createdAt, event.kind, tags, event.content, event.sig)
                PublicProfile.Found(
                    base = ProfileBase(event.content, tags, event.createdAt),
                    name = CommunityProfile.fromEvent(asCommunityEvent)?.label.orEmpty(),
                )
            }
            PublishedProfileLookup.None -> PublicProfile.None
            PublishedProfileLookup.Unreachable -> PublicProfile.Unavailable
        }
    }

    /** Forgets the joined community on this device (membership on the server stays). */
    fun forgetCommunity() {
        // Favourites and muted rooms of this key and community go with it.
        RoomPrefsStore.scopeOf(readSetup())?.let(roomPrefsStore::clear)
        // So do its images and files: memory, disk cache, downloads, read token.
        wipeMedia()
        // And its notifications.
        notices.clear(notifyTarget(fresh = true))
        prefs.edit().remove(KEY_HOST).remove(KEY_SECURE).remove(KEY_JOINED_PUBKEY).remove(KEY_ASK_NAME_PUBKEY).apply()
        // And the offline cache of every community key, once the open file closed.
        synchronized(this) {
            closeClient()
            ahead.drop()
            CommunityLocalData.wipeCaches(context, scope)
        }
        _setup.value = readSetup()
    }

    /**
     * Whether [removeFromDevice] (also after a leave) loses no key: it deletes the own key and every
     * earlier key whatever the mode, so only a derived own key and no earlier one are safe.
     */
    fun keyComesBack(): Boolean = runCatching { accounts.removalKeepsKeys() }.getOrDefault(false)

    /**
     * "Remove from device": the community keys, read state, favourites, muted rooms, hidden people,
     * the joined community and the switch go from this phone ([CommunityLocalData]); the identity
     * choice stays, so the next join does not make a second account. The account on the server
     * stays. Media of every community go first (they are only a cache: images in memory, the disk
     * cache, downloads in progress, the read token), and so does the offline cache of every key.
     * Throws when the key store cannot be written; then nothing else is removed.
     */
    @Synchronized
    fun removeFromDevice() {
        vault.retryNow()
        CommunityLocalData.wipeMedia(context, media)
        readStore?.end()
        closeClient()
        ahead.drop()
        // The offline cache of every community key goes too, once the open files closed.
        CommunityLocalData.wipeCaches(context, scope)
        // A mode that only follows from the legacy marker is saved first, so the wipe keeps it.
        runCatching { accounts.mode() }
        try {
            accounts.forgetAll()
            ownSigner = null
            CommunityLocalData.wipe(prefs)
            // The switch went with the file (back to on); the notifications on show go too.
            notices.wiped()
        } finally {
            _setup.value = readSetup()
        }
    }

    /**
     * The app came to the screen (MainActivity started): with a community joined and no client
     * yet, its cache file opens now, off the main thread, so the client a screen or a notification
     * makes next starts from an open file ([CacheAhead]). Local work only: the setup is read and the
     * file opened with its key; nothing is signed (so never Amber), no session starts and nothing is
     * sent. Never on the main thread: the key store and the file's key take 70 to 250 ms.
     */
    @Synchronized
    internal fun prebuild() {
        ahead.prebuild(running = client != null, key = cacheAheadKey(readSetup()))
    }

    /** The app left the screen ([CommunityAhead]): a cache file opened ahead and not taken closes. */
    internal fun offScreen() = ahead.drop()

    /**
     * The joined community's media on this phone (read token, own media client and image loader,
     * cache), made with its client and gone with it.
     */
    @Synchronized
    fun media(): CommunityMediaStore? {
        client()
        return media
    }

    /**
     * Wipes the joined community's images and files from this phone: memory, disk cache,
     * downloads and the read token. [forgetCommunity] calls it, also when the relay no longer
     * lets the key in: the media are only a cache, and the community's server refuses them now.
     */
    @Synchronized
    fun wipeMedia() {
        media?.wipe()
        prefs.getString(KEY_HOST, null)?.let { CommunityMediaStore.wipeDisk(context, CommunityEndpoint(it, prefs.getBoolean(KEY_SECURE, true))) }
    }

    /** The composer drafts of the running client ([CommunityDrafts]), in its cache file; made with it and gone with it. */
    @Volatile
    private var drafts: CommunityDrafts? = null

    /**
     * The composer drafts of [running], while it is the running client; null for one that ended,
     * so no draft of one key or community reaches another's.
     */
    @Synchronized
    internal fun draftsOf(running: CommunityClient?): CommunityDrafts? = drafts.takeIf { running != null && running === client }

    /**
     * The running client for the joined community, created and started on first use, for a screen
     * (or the dot): from now on it resumes on every return to the screen ([CommunitySessionUse]).
     */
    @Synchronized
    fun client(): CommunityClient? {
        val resume = use.forScreen()
        return open()?.also { if (resume) it.resume() }
    }

    /**
     * The session for notifications while the app is open, with no screen asking for it
     * ([CommunityForeground], only while they may come): started, or resumed when a return left it
     * paused. One started here signs in again on later returns only while they may come.
     */
    @Synchronized
    internal fun signInForNotifications() {
        val before = client
        val current = open() ?: return
        if (use.forNotifications(created = current !== before)) current.resume()
    }

    /** The client, created and started on first use, and built again when the key or community changed. */
    private fun open(): CommunityClient? {
        val setup = readSetup()
        val endpoint = setup.joined?.takeIf { setup.enabled } ?: return null.also { closeClient() }
        val key = endpoint to (setup.pubkey ?: return null.also { closeClient() })
        if (clientKey != key) {
            closeClient()
            // Signing and decrypting stay with the key the client is for: after a switch it refuses
            // until client() builds the next one, so nothing this device keeps for one key
            // reaches another key's events or files.
            val pubkey = key.second
            val boundSigner = {
                currentQuartzSigner().also { check(it.pubKey == pubkey) { "the signing key changed" } }
            }
            // Its own scope, so closing the client ends everything it started.
            val ownScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            clientScope = ownScope
            val communitySigner = QuartzCommunitySigner(signer = boundSigner, publicKey = { pubkey })
            // Media go through a client of their own, never the app's: see CommunityMediaStore.
            val store = CommunityMediaStore.create(context, endpoint, communitySigner, clock, needsUser = { usesAmber }, scope = ownScope)
            media = store
            // The room list, profiles and messages seen last: this key's own encrypted file, opened
            // on first use off the main thread. Another key never opens it.
            val cache = ahead.forClient(key)
            clientCache = cache
            // The composer drafts in the same file, read before the client's first work on it; the
            // rooms the user is no longer in take their drafts along.
            drafts = CommunityDrafts(cache, scope, clock).also { kept ->
                cache.onMemberRooms = kept::keepMemberRooms
                val began = SystemClock.elapsedRealtime()
                kept.load()
                // Until then a composer shown takes no input (logcat only, no content).
                scope.launch {
                    kept.loaded.first { it }
                    Log.i(TAG, "event=drafts_loaded ms=${SystemClock.elapsedRealtime() - began}")
                }
            }
            client = CommunityClient(
                endpoint = endpoint,
                socketFactory = sockets,
                http = http,
                signer = communitySigner,
                verifier = QuartzEventVerifier,
                clock = clock,
                scope = ownScope,
                elapsedMillis = { SystemClock.elapsedRealtime() },
                onTiming = { step, millis -> Log.i(TAG, "event=timing step=$step ms=$millis") },
                cipher = QuartzSelfCipher(signer = boundSigner, publicKey = { pubkey }),
                readStore = PrefsReadStateStore(prefs, "$KEY_READ_STATE_PREFIX${key.second}@${endpoint.host}").also { readStore = it },
                ownerSignatures = QuartzSchnorrVerifier,
                // Uploads go through their own client too, to this community's /upload only.
                uploader = CommunityMediaUpload(endpoint, communitySigner, clock, store.outgoing),
                cache = cache,
                // Pages are read and their signatures checked here, never on the main thread.
                work = Dispatchers.Default,
            ).also { started ->
                // Whose choices apply: this client's key on this host, whatever the setup says meanwhile.
                val prefsScope = "${key.second}@${endpoint.host}"
                // Before the first count: replies in followed threads count from the start.
                roomPrefsStore.load(prefsScope).let { started.setThreadChoices(it.followed, it.quietThreads) }
                started.start()
                // Signed in means let in as a member (the relay refuses others): the own key stays from now on.
                ownScope.launch {
                    started.session.state.first { it == SessionState.Ready }
                    runCatching { accounts.confirmMember(pubkey) }
                    _setup.value = readSetup()
                }
                // Hidden people never count as unread, in the list and at the dot alike; nor do quiet threads.
                ownScope.launch {
                    roomPrefsStore.changes.collect {
                        val chosen = roomPrefsStore.load(prefsScope)
                        started.setHiddenAuthors(chosen.hidden)
                        started.setThreadChoices(chosen.followed, chosen.quietThreads)
                    }
                }
                if (!foreground) schedulePause(started)
                // Notifications: the rooms they name, and the ones that go once read here or on another device.
                val notifyTarget = NotifyTarget(endpoint, pubkey)
                // What this client's session writes for them: nothing once they are cleared or wiped or it closes.
                val notifySession = notices.session(notifyTarget)
                ownScope.launch(Dispatchers.IO) {
                    val loaded = started.rooms.filter { it.firstListAfterSeconds != null && it.error == null }.map { list -> notifyRoomsOf(list.rooms) }
                    // With the relay's key: the check trusts its notices of new DMs by it. Refused as a
                    // member (left or removed), nothing signs in for notifications until the session is
                    // let in again, with the same list or another.
                    notices.followSession(notifyTarget, started.session.state, loaded, started.relayPubkey, notifySession)
                }
                ownScope.launch(Dispatchers.IO) { started.readState.readAt.collect { notices.marksMoved(notifyTarget, it, notifySession) } }
                // While it runs: messages for rooms not on screen notify at once, as the background check would.
                val live = CommunityLiveNotices(notifyTarget, notifyPort, notices.sink, clock, notifySession) { roomsOnScreen.value.toSet() }
                ownScope.launch(Dispatchers.IO) { live.follow(ClientLiveSource(started)) }
                // Time to the first room list, for the spike report (logcat only, no content).
                ownScope.launch {
                    val seconds = started.rooms.first { it.firstListAfterSeconds != null }.firstListAfterSeconds
                    Log.i(TAG, "event=first_room_list seconds=$seconds")
                }
            }
            clientKey = key
            places = TimelinePlaces()
            _running.value = client
        }
        return client
    }

    /** The community and key notifications are for: the feature on and a community joined. [fresh]: read the file again. */
    internal fun notifyTarget(fresh: Boolean = false): NotifyTarget? {
        val current = if (fresh) readSetup() else _setup.value
        val endpoint = current.joined?.takeIf { current.enabled } ?: return null
        return NotifyTarget(endpoint, current.pubkey ?: return null)
    }

    /** Turns community notifications on or off for this key and community. */
    fun setNotify(on: Boolean) = notices.setSwitch(on, notifyTarget())

    /**
     * The name the background check knows [channelId] by ([roomNameIn]): a room opened before the
     * client has its room list (a cold start from a notification) shows its title at once.
     */
    internal fun knownRoomName(channelId: String): String? {
        val target = notifyTarget() ?: return null
        return roomNameIn(notices.store(target).load(), channelId)
    }

    /** A room (or a thread in it) is on screen: its notification goes. */
    fun roomOpened(channelId: String) {
        val target = notifyTarget() ?: return
        scope.launch(Dispatchers.IO) { notices.roomOpened(target, channelId) }
    }

    internal fun roomPrefsOf(target: NotifyTarget): RoomPrefs = roomPrefsStore.load(target.scope)

    /** The read marks this device keeps for [target], without making read state where there is none. */
    internal fun localMarks(target: NotifyTarget): Map<String, Long> {
        val key = "$KEY_READ_STATE_PREFIX${target.scope}"
        return if (prefs.contains(key)) PrefsReadStateStore(prefs, key).load().contexts else emptyMap()
    }

    /**
     * One background check for [target], signed with its key on this phone; refuses to sign once
     * the key in use is another. Never with Amber: the notifier asks [usesAmber] first.
     */
    internal fun notifyCheck(target: NotifyTarget): CommunityNotifyCheck {
        val signer = { currentQuartzSigner().also { check(it.pubKey == target.pubkey) { "the signing key changed" } } }
        return CommunityNotifyCheck(
            endpoint = target.endpoint,
            socketFactory = sockets,
            signer = QuartzCommunitySigner(signer = signer, publicKey = { target.pubkey }),
            verifier = QuartzEventVerifier,
            clock = clock,
            cipher = QuartzSelfCipher(signer = signer, publicKey = { target.pubkey }),
        )
    }

    /** For the app's key dialogs: the community account stays ([accountStaysOnKeyChange]). */
    internal fun accountStaysOnKeyChange(): Boolean = _setup.value.accountStaysOnKeyChange()

    /** The pre-membership API for the join steps. */
    fun joinSteps(endpoint: CommunityEndpoint): CommunityJoin {
        vault.retryNow()
        return CommunityJoin(CommunityApi(endpoint, http, currentSigner(), QuartzEventVerifier, clock))
    }

    /**
     * The steps for claiming an invite. A key taken back with "Try an earlier key" gives way to
     * the derived key first ([CommunityAccounts.prepareForInvite]), so the new membership belongs
     * to the key a restored app key brings back.
     */
    fun inviteSteps(endpoint: CommunityEndpoint): CommunityJoin {
        vault.retryNow()
        if (accounts.mode() == CommunityAccountMode.OWN) accounts.prepareForInvite()
        return joinSteps(endpoint)
    }

    @Synchronized
    private fun closeClient() {
        // From here, what the closing client still runs writes no notification state.
        notices.endSessions()
        media?.close()
        media = null
        client?.stop()
        readStore = null
        // Drafts still waiting for their write are asked for first, so they land before the file closes.
        drafts?.close()
        drafts = null
        // The cache file closes once its pending work is done; nothing writes to it after.
        clientCache?.close(scope)
        // Give the session a moment to close its socket, then end whatever the client still runs.
        val closing = clientScope
        closing?.launch { delay(CLOSE_GRACE_MS); closing.cancel() }
        client = null
        use.closed()
        clientScope = null
        clientCache = null
        clientKey = null
        places = null
        _running.value = null
    }

    /**
     * Opens [pubkey]'s cache file with its key: the database master key, its own HKDF label and the
     * community key as salt ([SqlCipherKeyManager.getDerivedCommunityKeyForPubkey]). Runs on the
     * cache's own queue, never on the main thread. Tells how long the key and the file's first
     * statement took ([CacheOpenTimes]).
     */
    private fun CacheOpenTimes.openCacheFile(pubkey: String, name: String): SqlDriver {
        val began = SystemClock.elapsedRealtime()
        val key = try {
            keyManager.get().getDerivedCommunityKeyForPubkey(pubkey)
        } catch (e: Exception) {
            throw CacheKeyException(e)
        }
        keyMs = SystemClock.elapsedRealtime() - began
        try {
            val factory = CommunityDriverFactory(context, key)
            return factory.createDriver(name).also { firstStatementMs = factory.firstStatementMs }
        } finally {
            key.fill(0)
        }
    }

    /** The setup as stored now. A cache file opened ahead for another key or community closes. */
    private fun readSetup(): CommunitySetup = storedSetupNow().also { ahead.keyInUse(cacheAheadKey(it)) }

    private fun storedSetupNow(): CommunitySetup {
        // Never used on this phone: nothing more to read, and nothing is made by reading.
        val amber = { nostrSigner.getStoredSignerMode() == SignerMode.AMBER }
        neverUsedSetup(prefs, EncryptedCommunityKeyVault.exists(context), amber)?.let { return it }
        val setup = storedSetup(prefs, accounts, amber)
        if (vault.failing()) retrySetupOnce() else setupRetried = false
        return setup
    }

    /**
     * The key store did not open (a Keystore that comes up late, at boot or after an update) on a
     * phone that joined: the setup is read once more after the cooldown, off the main thread, so
     * the rooms and the dot come back without a tap.
     */
    @Synchronized
    private fun retrySetupOnce() {
        if (setupRetried || !joinedIn(prefs)) return
        setupRetried = true
        scope.launch {
            delay(EncryptedCommunityKeyVault.COOLDOWN_MS)
            _setup.value = readSetup()
        }
    }

    companion object {
        /** The CruxCoach community. Invites name their own host; this is the default for members. */
        val DEFAULT_COMMUNITY = CommunityEndpoint("community.cruxcoach.org")

        private const val TAG = "CommunityClient"
        private const val CLOSE_GRACE_MS = 2_000L
        private const val BACKGROUND_GRACE_MS = 60_000L
        private const val AMBER_GRACE_MS = 150_000L
        /** The feature's preferences file, excluded from backup and device transfer. */
        internal const val PREFS = "community_client"
        // Read without the holder too ([CommunityPresence], [neverUsedSetup], [storedSetup]).
        internal const val KEY_ENABLED = "enabled"
        internal const val KEY_HOST = "host"
        internal const val KEY_SECURE = "secure"
        internal const val KEY_JOINED_PUBKEY = "joined_pubkey"
        internal const val KEY_ASK_NAME_PUBKEY = "ask_name_pubkey"
        private const val KEY_READ_STATE_PREFIX = "read_state:"
    }
}

/**
 * Read state in the feature's own preferences file, one entry per key and community: the
 * NIP-RS installation ids and the read time per room. No database migration.
 */
internal class PrefsReadStateStore(private val prefs: SharedPreferences, private val key: String) : ReadStateStore {
    private var ended = false

    /** "Remove from device" wipes the file next: a save the ending client still has on its way writes nothing. */
    @Synchronized
    fun end() {
        ended = true
    }

    override fun load(): StoredReadState {
        val obj = prefs.getString(key, null)?.let { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() }
        val clientId = obj?.get("client_id")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() }
        val slotId = obj?.get("slot_id")?.jsonPrimitive?.contentOrNull?.takeIf { ReadStateBlob.isSlotId(it) }
        fun marks(name: String) = (obj?.get(name) as? JsonObject)?.mapNotNull { (k, v) -> v.jsonPrimitive.longOrNull?.let { k to it } }?.toMap()
        val contexts = marks("contexts").orEmpty()
        // Saved before "own" existed: those marks count as this installation's own, once.
        val own = marks("own") ?: contexts
        val unpublished = obj?.get("unpublished")?.jsonPrimitive?.booleanOrNull ?: false
        val state = StoredReadState(clientId ?: ReadStateBlob.newSlotId(), slotId ?: ReadStateBlob.newSlotId(), contexts, own, unpublished)
        if (clientId == null || slotId == null) save(state)
        return state
    }

    @Synchronized
    override fun save(state: StoredReadState) {
        if (ended) return
        val json = buildJsonObject {
            put("client_id", state.clientId)
            put("slot_id", state.slotId)
            putJsonObject("contexts") { state.contexts.forEach { (k, v) -> put(k, v) } }
            putJsonObject("own") { state.own.forEach { (k, v) -> put(k, v) } }
            put("unpublished", state.unpublished)
        }
        prefs.edit().putString(key, json.toString()).apply()
    }
}
