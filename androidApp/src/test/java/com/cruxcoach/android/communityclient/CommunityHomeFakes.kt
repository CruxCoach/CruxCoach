package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.ClaimResult
import com.cruxcoach.communityclient.CommunityEndpoint
import com.cruxcoach.communityclient.CommunityEvent
import com.cruxcoach.communityclient.CommunityInvite
import com.cruxcoach.communityclient.CommunityProfile
import com.cruxcoach.communityclient.JoinPolicy
import com.cruxcoach.communityclient.JoinRedirect
import com.cruxcoach.communityclient.LeaveOutcome
import com.cruxcoach.communityclient.PublishResult
import com.cruxcoach.communityclient.SessionState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** Made-up values only: no real key, code or receipt. */
internal object HomeFixtures {
    val HOST = CommunityEndpoint("community.example")
    val ME = "b0".repeat(32)
    val CODE_A = "v2." + "A".repeat(43)
    val CODE_B = "v2." + "B".repeat(43)
    val POLICY = JoinPolicy("Be kind.", "We keep your key.", ageAttestationRequired = true, version = "v1")
    fun invite(code: String) = JoinRedirect.Invite(CommunityInvite(HOST, code))
}

/**
 * The app as the start, join and account screens see it, with a log of what was asked of it.
 * Queued answers ([invites], [claims]) may be exceptions, which are thrown.
 */
internal class FakeHomePort : CommunityHomePort {
    override val setup = MutableStateFlow(CommunitySetup(enabled = false, joined = null))
    override val saidAlreadyMember = MutableStateFlow(false)
    override val hidden = MutableStateFlow<List<String>>(emptyList())
    override val outsideInvite = MutableStateFlow<CommunityInvite?>(null)
    override fun takeOutsideInvite(): CommunityInvite? = outsideInvite.value.also { outsideInvite.value = null }
    override val defaultCommunity: CommunityEndpoint = HomeFixtures.HOST
    override val npub: String = "npub1made-up"
    override val usesAmber: Boolean = false
    override val notifyOn = MutableStateFlow(true)
    var permission = NotifyPermission.ALLOWED

    override fun setNotify(on: Boolean) {
        calls += "notify=$on"
        notifyOn.value = on
    }

    override fun notifyPermission(): NotifyPermission = permission

    val calls = mutableListOf<String>()
    val invites = ArrayDeque<Any>()
    val claims = ArrayDeque<Any>()
    val policies = ArrayDeque<JoinPolicy?>()
    var policy: JoinPolicy? = HomeFixtures.POLICY
    var acceptError: Exception? = null
    var importResult: AccountImportError? = null
    var comesBack = true
    var member = FakeMember()

    override fun member(): CommunityMember? = member.takeIf { setup.value.enabled && setup.value.joined != null }

    override fun setEnabled(enabled: Boolean) {
        calls += "enabled=$enabled"
        setup.update { it.copy(enabled = enabled) }
    }

    override suspend fun publicInvite(endpoint: CommunityEndpoint): JoinRedirect {
        calls += "fetch"
        return when (val next = invites.removeFirst()) {
            is Exception -> throw next
            else -> next as JoinRedirect
        }
    }

    override suspend fun rules(endpoint: CommunityEndpoint): JoinPolicy? {
        calls += "rules"
        return if (policies.isEmpty()) policy else policies.removeFirst()
    }

    override suspend fun accept(invite: CommunityInvite, policy: JoinPolicy, ageConfirmed: Boolean): String {
        calls += "accept ${tail(invite)} ${policy.version} age=$ageConfirmed"
        acceptError?.let { acceptError = null; throw it }
        return "receipt-${tail(invite)}"
    }

    override suspend fun claim(invite: CommunityInvite, receipt: String?): ClaimResult {
        calls += "claim ${tail(invite)} $receipt"
        return when (val next = claims.removeFirst()) {
            is Exception -> throw next
            else -> next as ClaimResult
        }
    }

    override fun markJoined(endpoint: CommunityEndpoint, askName: Boolean) {
        calls += "joined askName=$askName"
        setup.update { it.copy(joined = endpoint, askName = askName, pubkey = HomeFixtures.ME) }
    }

    override suspend fun connectAsMember() {
        calls += "connect"
        setup.update { it.copy(joined = defaultCommunity, pubkey = HomeFixtures.ME) }
    }

    override fun nameAsked() {
        calls += "nameAsked"
        setup.update { it.copy(askName = false) }
    }

    override fun forgetCommunity() {
        calls += "forget"
        setup.update { it.copy(joined = null, askName = false) }
    }

    /** Like the holder: the earlier key is joined at the community joined last. */
    override fun useEarlierAccount() {
        calls += "earlier"
        setup.update { it.copy(joined = it.joined ?: defaultCommunity, pubkey = HomeFixtures.ME) }
    }

    /** Like the holder: a taken key is joined at the CruxCoach community. */
    override suspend fun importKey(input: String, password: String?): AccountImportError? {
        calls += "import"
        if (importResult == null) setup.update { it.copy(joined = defaultCommunity, pubkey = HomeFixtures.ME) }
        return importResult
    }

    override suspend fun exportKey(password: String): String = "ncryptsec1made-up"
    override suspend fun exportNsec(): String = "nsec1made-up"

    override fun backupMade() {
        calls += "backup made"
        setup.update { it.copy(backup = CommunityKeyBackup.NOT_NEEDED) }
    }

    override fun closeBackupHint() {
        calls += "backup hint closed"
        setup.update { it.copy(backup = CommunityKeyBackup.MISSING_HINT_CLOSED) }
    }

    override fun setAccountMode(mode: CommunityAccountMode) {
        calls += "mode=$mode"
        setup.update { it.copy(mode = mode) }
    }

    override fun setHidden(pubkey: String, on: Boolean) {
        calls += "hidden ${pubkey.take(4)}=$on"
    }

    override fun keyComesBack(): Boolean = comesBack

    override fun removeFromDevice() {
        calls += "remove"
        setup.value = CommunitySetup(enabled = false, joined = null)
    }

    private fun tail(invite: CommunityInvite) = invite.code.takeLast(2)
}

internal class FakeMember(override val me: String = HomeFixtures.ME) : CommunityMember {
    override val session = MutableStateFlow<SessionState>(SessionState.Ready)
    override val profiles = MutableStateFlow<Map<String, CommunityProfile>>(emptyMap())
    val requested = mutableListOf<String>()
    val names = mutableListOf<String>()
    var nameAccepted = true
    var role: String? = "member"
    var leaveOutcome = LeaveOutcome.LEFT
    var leaveError: Exception? = null
    var leaves = 0

    override fun requestProfiles(pubkeys: Collection<String>) {
        requested += pubkeys
    }

    override suspend fun setDisplayName(name: String): PublishResult {
        names += name
        val event = CommunityEvent("0".repeat(64), me, 1, 0, emptyList(), "{}", "5a".repeat(64))
        return PublishResult(event, nameAccepted, if (nameAccepted) "" else "rate-limited: slow down")
    }

    override suspend fun relayRole(): String? = role

    override suspend fun leave(): LeaveOutcome {
        leaves++
        leaveError?.let { throw it }
        return leaveOutcome
    }
}
