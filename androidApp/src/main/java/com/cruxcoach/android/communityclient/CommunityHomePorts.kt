package com.cruxcoach.android.communityclient

import com.cruxcoach.android.data.UserPreferences
import com.cruxcoach.communityclient.ClaimResult
import com.cruxcoach.communityclient.CommunityClient
import com.cruxcoach.communityclient.CommunityEndpoint
import com.cruxcoach.communityclient.CommunityInvite
import com.cruxcoach.communityclient.CommunityProfile
import com.cruxcoach.communityclient.JoinPolicy
import com.cruxcoach.communityclient.JoinRedirect
import com.cruxcoach.communityclient.LeaveOutcome
import com.cruxcoach.communityclient.ProfileBase
import com.cruxcoach.communityclient.PublishResult
import com.cruxcoach.communityclient.SessionState
import com.cruxcoach.communityclient.leaveCommunity
import com.cruxcoach.communityclient.relayRole
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** A running client, as far as the start and account screens use it. */
internal interface CommunityMember {
    val me: String
    val session: StateFlow<SessionState>
    val profiles: StateFlow<Map<String, CommunityProfile>>
    fun requestProfiles(pubkeys: Collection<String>)
    suspend fun setDisplayName(name: String): PublishResult

    /** `owner`, `admin` or `member` from the relay's member list; null if unknown. */
    suspend fun relayRole(): String?
    suspend fun leave(): LeaveOutcome
}

/**
 * What the start, join and account screens need from the app. The view models see only this, so
 * their tests fake it, and no Quartz type is named here (Quartz does not load in unit tests).
 */
internal interface CommunityHomePort {
    val setup: StateFlow<CommunitySetup>

    /** The user chose "Already a member" in the hint after a bug report. */
    val saidAlreadyMember: Flow<Boolean>

    /** People hidden on this device, sorted. */
    val hidden: Flow<List<String>>

    /** An invite link opened from outside, waiting in memory ([CommunityInviteInbox]). */
    val outsideInvite: StateFlow<CommunityInvite?>

    /** Takes the waiting link, once. */
    fun takeOutsideInvite(): CommunityInvite?

    /** The community whose public invite `/join` hands out. */
    val defaultCommunity: CommunityEndpoint
    val npub: String
    val usesAmber: Boolean

    /** The running client for the joined community (started here); null when none is joined. */
    fun member(): CommunityMember?
    fun setEnabled(enabled: Boolean)

    suspend fun publicInvite(endpoint: CommunityEndpoint): JoinRedirect
    suspend fun rules(endpoint: CommunityEndpoint): JoinPolicy?
    suspend fun accept(invite: CommunityInvite, policy: JoinPolicy, ageConfirmed: Boolean): String
    suspend fun claim(invite: CommunityInvite, receipt: String?): ClaimResult

    /** The server let the key in; [askName] for a new member. */
    fun markJoined(endpoint: CommunityEndpoint, askName: Boolean)
    /** "Already a member?" with this device's key; may make the own key, so off the main thread. */
    suspend fun connectAsMember()
    fun nameAsked()
    fun forgetCommunity()
    fun useEarlierAccount()

    /** "Already a member?": takes a pasted key; null when it was taken. */
    suspend fun importKey(input: String, password: String?): AccountImportError?
    suspend fun exportKey(password: String): String?
    suspend fun exportNsec(): String?

    /** The encrypted key was shown or copied: this key is backed up. */
    fun backupMade()

    /** The reminder to back it up was closed. */
    fun closeBackupHint()
    fun setAccountMode(mode: CommunityAccountMode)
    fun setHidden(pubkey: String, on: Boolean)

    /** "Remove from device" (also after a leave) loses no key: the own key is derived and there is no earlier one. */
    fun keyComesBack(): Boolean
    fun removeFromDevice()

    /** The switch "Benachrichtigungen" (on by default); "Remove from device" resets it. */
    val notifyOn: Flow<Boolean>
    fun setNotify(on: Boolean)

    /** What the phone lets the app show now. */
    fun notifyPermission(): NotifyPermission
}

/** The port over the app's holder, its preferences and the `/join` client. */
internal class HolderHomePort(
    private val holder: CommunityClientHolder,
    preferences: UserPreferences,
    private val fetcher: CommunityInviteFetcher = CommunityInviteFetcher(),
) : CommunityHomePort {
    override val setup: StateFlow<CommunitySetup> get() = holder.setup
    override val saidAlreadyMember: Flow<Boolean> = preferences.communityReportHintOff
    override val hidden: Flow<List<String>> = holder.roomPrefs.map { it.hidden.sorted() }.distinctUntilChanged()
    override val outsideInvite: StateFlow<CommunityInvite?> get() = CommunityInviteInbox.waiting
    override fun takeOutsideInvite(): CommunityInvite? = CommunityInviteInbox.take()
    override val defaultCommunity: CommunityEndpoint get() = CommunityClientHolder.DEFAULT_COMMUNITY
    override val npub: String get() = holder.npub
    override val usesAmber: Boolean get() = holder.usesAmber

    override fun member(): CommunityMember? = holder.client()?.let { ClientMember(it, holder) }
    override fun setEnabled(enabled: Boolean) = holder.setEnabled(enabled)

    override suspend fun publicInvite(endpoint: CommunityEndpoint): JoinRedirect = fetcher.fetch(endpoint)
    override suspend fun rules(endpoint: CommunityEndpoint): JoinPolicy? =
        withContext(Dispatchers.IO) { holder.joinSteps(endpoint).rules() }
    override suspend fun accept(invite: CommunityInvite, policy: JoinPolicy, ageConfirmed: Boolean): String =
        withContext(Dispatchers.IO) { holder.inviteSteps(invite.endpoint).accept(invite, policy, ageConfirmed) }
    override suspend fun claim(invite: CommunityInvite, receipt: String?): ClaimResult =
        withContext(Dispatchers.IO) { holder.inviteSteps(invite.endpoint).claim(invite, receipt) }

    override fun markJoined(endpoint: CommunityEndpoint, askName: Boolean) = holder.markJoined(endpoint, askName = askName, confirmed = true)
    override suspend fun connectAsMember() = withContext(Dispatchers.Default) { holder.markJoined(CommunityClientHolder.DEFAULT_COMMUNITY) }
    override fun nameAsked() = holder.nameAsked()
    override fun forgetCommunity() = holder.forgetCommunity()
    override fun useEarlierAccount() = holder.useEarlierAccount()

    override suspend fun importKey(input: String, password: String?): AccountImportError? = withContext(Dispatchers.Default) {
        when (val pasted = parsePastedKey(input, password)) {
            is PastedKey.Secret -> runCatching { holder.importAccount(pasted.secret) }.fold({ null }, { AccountImportError.FAILED })
            PastedKey.NeedsPassword -> AccountImportError.NEEDS_PASSWORD
            PastedKey.WrongPassword -> AccountImportError.WRONG_PASSWORD
            PastedKey.Invalid -> AccountImportError.INVALID
        }
    }

    override suspend fun exportKey(password: String): String? =
        withContext(Dispatchers.Default) { runCatching { holder.exportAccount(password) }.getOrNull() }
    override fun backupMade() = holder.backupMade()
    override fun closeBackupHint() = holder.closeBackupHint()
    override suspend fun exportNsec(): String? =
        withContext(Dispatchers.Default) { runCatching { holder.exportAccountNsec() }.getOrNull() }
    override fun setAccountMode(mode: CommunityAccountMode) = holder.setAccountMode(mode)
    override fun setHidden(pubkey: String, on: Boolean) = holder.setHidden(pubkey, on)
    override fun keyComesBack(): Boolean = holder.keyComesBack()
    override fun removeFromDevice() = holder.removeFromDevice()
    override val notifyOn: Flow<Boolean> get() = holder.notices.switchOn
    override fun setNotify(on: Boolean) = holder.setNotify(on)
    override fun notifyPermission(): NotifyPermission = holder.notices.permission()
}

private class ClientMember(private val client: CommunityClient, private val holder: CommunityClientHolder) : CommunityMember {
    override val me: String get() = client.me
    override val session: StateFlow<SessionState> get() = client.session.state
    override val profiles: StateFlow<Map<String, CommunityProfile>> get() = client.profiles
    override fun requestProfiles(pubkeys: Collection<String>) = client.requestProfiles(pubkeys)
    override suspend fun setDisplayName(name: String): PublishResult = client.setDisplayName(name, firstBase = ::firstProfileBase)
    override suspend fun relayRole(): String? = client.relayRole()
    override suspend fun leave(): LeaveOutcome = client.leaveCommunity(System.currentTimeMillis() / 1000)

    /** The first community profile starts from the public one, so it loses nothing if it travels. */
    private suspend fun firstProfileBase(): ProfileBase? = when (val profile = holder.publicProfile()) {
        is PublicProfile.Found -> profile.base
        PublicProfile.None -> null
        PublicProfile.Unavailable -> throw PublicProfileUnavailableException()
    }
}
