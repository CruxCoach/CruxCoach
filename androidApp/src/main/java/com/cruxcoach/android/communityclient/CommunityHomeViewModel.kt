package com.cruxcoach.android.communityclient

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.cruxcoach.android.data.UserPreferences
import com.cruxcoach.communityclient.ClaimRefusal
import com.cruxcoach.communityclient.ClaimResult
import com.cruxcoach.communityclient.CommunityException
import com.cruxcoach.communityclient.CommunityInvite
import com.cruxcoach.communityclient.JoinPolicy
import com.cruxcoach.communityclient.JoinRedirect
import com.cruxcoach.communityclient.SessionState
import com.cruxcoach.communityclient.SignerNoAnswerException
import com.cruxcoach.communityclient.SignerProblem
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Why joining stopped; the screen shows each as one line with the button that fixes it. */
enum class JoinProblem { FULL, PAUSED, OFFLINE, RATE_LIMITED, POLICY_CHANGED, INVALID, SIGN_REFUSED, SIGN_NO_ANSWER, SERVER }

/** The rules sheet: the community's policy (null when it has none), the claim running, its problem. */
data class RulesStep(val policy: JoinPolicy?, val working: Boolean = false, val problem: JoinProblem? = null)

/** The start screen, the join pass and the name step. The room list and the account have their own. */
data class CommunityHomeState(
    val enabled: Boolean = false,
    val joined: Boolean = false,
    val session: SessionState = SessionState.Idle,
    /** Just joined: ask for the nickname, once. */
    val askName: Boolean = false,
    /** "Join" fetches the invite and the rules. */
    val busy: Boolean = false,
    val rules: RulesStep? = null,
    /** A problem before the rules sheet opened, on the start screen. */
    val problem: JoinProblem? = null,
    /** Seconds until the next try, after too many. */
    val waitSeconds: Int = 0,
    /** An invite link opened from outside waits for "Join" (the code itself stays in the view model). */
    val hasInvite: Boolean = false,
    /** The user said "Already a member" after a bug report: "Already a member?" comes first. */
    val memberFirst: Boolean = false,
    val ownIsMember: Boolean = false,
    val earlierKeys: Int = 0,
    val mode: CommunityAccountMode = CommunityAccountMode.OWN,
    /** CruxCoach signs with Amber: that account can join too. */
    val amber: Boolean = false,
    /** This device's key may be a member: "Already a member?" connects with it before asking for a Buzz key. */
    val canConnect: Boolean = false,
    val account: AccountEdit = AccountEdit(),
    val name: NameEdit = NameEdit(),
    /** A connect from this screen was refused; its joined state is gone, the line stays here. */
    val refusedProbe: Boolean = false,
    /** The room list reminds of the backup only the user can make. */
    val askBackup: Boolean = false,
) {
    /** The relay refused this key as no member: the start screen shows again. */
    val notMember: Boolean get() = session is SessionState.NotMember || refusedProbe

    /** There are two accounts to join with. Also with the CruxCoach identity chosen before, so there is a way back. */
    val choosesAccount: Boolean get() = amber || mode == CommunityAccountMode.APP_IDENTITY
}

/** "Already a member?" and the export, while their dialogs are open. */
data class AccountEdit(
    val importing: Boolean = false,
    val importError: AccountImportError? = null,
    /** Keys brought in from this screen; the import dialog closes when this goes up. */
    val importedCount: Int = 0,
    /**
     * The key brought in last (hex), confirmed on the start screen until the user joins or picks
     * another key, and only while it is the key in use. Public, and only in memory.
     */
    val importedKey: String? = null,
    val exporting: Boolean = false,
    /** The own key as ncryptsec while the export dialog shows it (encrypted with the user's password). */
    val exported: String? = null,
    /** The own key as a plain nsec, after the extra tap "for the Buzz app". */
    val exportedNsec: String? = null,
)

/** Why a pasted key was not taken; the screen maps them to strings. */
enum class AccountImportError { INVALID, NEEDS_PASSWORD, WRONG_PASSWORD, FAILED }

/** Saving the nickname. */
data class NameEdit(
    val saving: Boolean = false,
    val error: PublishError? = null,
    /** Names saved from this screen; a name dialog closes when this goes up. */
    val savedCount: Int = 0,
)

/** What the join pass keeps besides the invite: shown as part of [CommunityHomeState]. */
private data class PassState(
    val busy: Boolean = false,
    val rules: RulesStep? = null,
    val problem: JoinProblem? = null,
    val waitSeconds: Int = 0,
    val hasInvite: Boolean = false,
    val refusedProbe: Boolean = false,
    /** [problem] ended "Already a member?", not "Join": "Retry" connects again. */
    val connecting: Boolean = false,
)

/**
 * The start screen and joining in one pass: "Join" fetches the community's public invite (or uses
 * a link opened from outside), shows the rules, and claims the invite once they are accepted; a
 * new member then picks a nickname. Nothing is sent before the tap.
 *
 * The invite code lives in this view model's memory only: not in saved state, a preference, a
 * log or an error text. An invite that ran out is fetched again once; then the user hears that
 * joining is full right now.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class CommunityHomeViewModel internal constructor(private val port: CommunityHomePort) : ViewModel() {
    @Inject
    constructor(holder: CommunityClientHolder, preferences: UserPreferences) : this(HolderHomePort(holder, preferences))

    private val pass = MutableStateFlow(PassState())
    private val nameEdit = MutableStateFlow(NameEdit())
    private val account = MutableStateFlow(AccountEdit())

    /** The invite of the open rules sheet. */
    private var invite: CommunityInvite? = null

    /** An invite link opened from outside, until it is used or fails. */
    private var outsideInvite: CommunityInvite? = null
    private var lastAgeConfirmed = false

    /**
     * A claim of this pass failed after it was sent (no answer, or a refused signature that may be
     * a replay): the server may have let the key in. A later "already a member" still asks for the
     * nickname then.
     */
    private var claimMayHaveLanded = false
    private var job: Job? = null
    private var waitJob: Job? = null
    private var probeJob: Job? = null

    val state: StateFlow<CommunityHomeState> = port.setup.flatMapLatest { setup ->
        val member = if (setup.enabled && setup.joined != null) port.member() else null
        val base = CommunityHomeState(
            enabled = setup.enabled,
            joined = member != null,
            askName = setup.askName,
            ownIsMember = setup.ownIsMember,
            earlierKeys = setup.earlierKeys,
            mode = setup.mode,
            amber = setup.amber,
            canConnect = setup.canConnect,
            askBackup = setup.backup == CommunityKeyBackup.MISSING,
        )
        combine(member?.session ?: flowOf(SessionState.Idle), pass, nameEdit, account, port.saidAlreadyMember) { session, p, name, edit, first ->
            base.copy(
                session = session, busy = p.busy, rules = p.rules, problem = p.problem, waitSeconds = p.waitSeconds,
                hasInvite = p.hasInvite, memberFirst = first, name = name, account = edit, refusedProbe = p.refusedProbe,
            )
        }
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        // Start from the stored setup, so a member does not see the start screen flash by.
        port.setup.value.let {
            CommunityHomeState(
                enabled = it.enabled, joined = it.enabled && it.joined != null, askBackup = it.backup == CommunityKeyBackup.MISSING,
                mode = it.mode, amber = it.amber,
            )
        },
    )

    init {
        // A link opened from outside, now or while this screen is open: kept for "Join". Sends nothing.
        viewModelScope.launch {
            port.outsideInvite.collect { waiting -> if (waiting != null) port.takeOutsideInvite()?.let(::useInvite) }
        }
        // An own key joined without ever being let in (a connect left before the relay answered).
        port.setup.value.let { if (it.joined != null && it.mode == CommunityAccountMode.OWN && !it.ownIsMember) watchProbe() }
        // The key brought in is confirmed only while it is the one in use: removed from the device
        // (leaving does that too) or the CruxCoach identity used instead, its confirmation goes.
        viewModelScope.launch {
            port.setup.collect { setup ->
                account.update { edit ->
                    val key = edit.importedKey
                    if (key != null && (key != setup.pubkey || setup.mode != CommunityAccountMode.OWN)) edit.copy(importedKey = null) else edit
                }
            }
        }
    }

    /**
     * A connect with a key this device never saw as a member ("Already a member?", a Buzz key, an
     * earlier key) is a probe. If the relay refuses it, its joined state goes (keys, read state and
     * the identity choice stay), so nothing signs in on its own later; the "not a member" line
     * stays on this screen. A confirmed member that lost its membership keeps the joined state:
     * that loss shows wherever Community opens. A sign-in the user did not sign in Amber ends the
     * probe the same way, with its own line and "Retry".
     */
    private fun watchProbe() {
        val setup = port.setup.value
        if (setup.joined == null || (setup.mode == CommunityAccountMode.OWN && setup.ownIsMember)) return
        probeJob?.cancel()
        probeJob = viewModelScope.launch {
            val member = port.member() ?: return@launch
            val answer = member.session.first {
                it == SessionState.Ready || it is SessionState.NotMember || (it is SessionState.Offline && it.signer != null)
            }
            if (answer is SessionState.NotMember) {
                pass.update { it.copy(refusedProbe = true) }
                port.forgetCommunity()
            } else if (answer is SessionState.Offline) {
                val problem = if (answer.signer == SignerProblem.NO_ANSWER) JoinProblem.SIGN_NO_ANSWER else JoinProblem.SIGN_REFUSED
                pass.update { it.copy(problem = problem, connecting = true) }
                port.forgetCommunity()
            }
        }
    }

    /** A new try with another key or an invite: the line of the probe before goes. */
    private fun clearRefusedProbe() {
        pass.update { it.copy(refusedProbe = false, problem = it.problem.takeUnless { _ -> it.connecting }, connecting = false) }
    }

    /**
     * The account to join with: the own community account, or the CruxCoach identity (Amber's
     * account when that signs). Only the choice, here on the phone: no key is made and nothing sent.
     */
    fun useAccount(mode: CommunityAccountMode) {
        if (mode == port.setup.value.mode || job?.isActive == true || pass.value.rules != null) return
        probeJob?.cancel()
        claimMayHaveLanded = false
        clearRefusedProbe()
        forgetImportedKey()
        pass.update { if (it.waitSeconds > 0) it else it.copy(problem = null) }
        port.setAccountMode(mode)
    }

    /** "Already a member?" → "With Amber": the member is Amber's account. */
    fun connectWithAmber() {
        if (job?.isActive == true || pass.value.rules != null) return
        useAccount(CommunityAccountMode.APP_IDENTITY)
        connectAsMember()
    }

    /** An invite link opened from outside: kept for "Join", which then skips fetching one. */
    private fun useInvite(invite: CommunityInvite) {
        if (invite.endpoint != port.defaultCommunity) return
        outsideInvite = invite
        pass.update { it.copy(hasInvite = true) }
    }

    /** "Join": the invite, then the rules sheet. A key that is joined but switched off just connects. */
    fun join() {
        if (job?.isActive == true || pass.value.waitSeconds > 0) return
        clearRefusedProbe()
        forgetImportedKey()
        pass.update { it.copy(busy = true, problem = null) }
        job = viewModelScope.launch {
            if (!port.setup.value.enabled) port.setEnabled(true)
            if (port.setup.value.joined != null) {
                if (port.member()?.session?.value !is SessionState.NotMember) return@launch pass.update { it.copy(busy = false) }
                // The relay does not know this key as a member (any more): join again.
                port.forgetCommunity()
            }
            val found = outsideInvite ?: fetchInvite() ?: return@launch
            val policy = try {
                port.rules(found.endpoint)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return@launch stop(problemOf(e, signing = false))
            }
            invite = found
            pass.update { it.copy(busy = false, rules = RulesStep(policy)) }
        }
    }

    /** "Accept" in the rules sheet: accepts the rules and claims the invite. */
    fun accept(ageConfirmed: Boolean) {
        val step = pass.value.rules ?: return
        val target = invite ?: return
        if (job?.isActive == true || pass.value.waitSeconds > 0) return
        lastAgeConfirmed = ageConfirmed
        pass.update { it.copy(rules = step.copy(working = true, problem = null)) }
        job = viewModelScope.launch { claim(target, step.policy, ageConfirmed, mayRenew = true) }
    }

    /** The button next to a problem line. */
    fun retry() {
        val current = pass.value
        val problem = current.rules?.problem ?: current.problem
        when {
            current.connecting -> connectAsMember()
            // A link from outside that does not work: join with the public invite instead.
            problem == JoinProblem.INVALID -> {
                outsideInvite = null
                closeRules()
                join()
            }
            problem == JoinProblem.FULL && current.rules != null -> renewAndClaim()
            current.rules != null && invite != null -> accept(lastAgeConfirmed)
            else -> join()
        }
    }

    /** The rules sheet was closed without accepting. A running wait stays visible next to "Join". */
    fun closeRules() {
        job?.cancel()
        invite = null
        pass.update {
            PassState(
                waitSeconds = it.waitSeconds,
                hasInvite = outsideInvite != null,
                problem = if (it.waitSeconds > 0) JoinProblem.RATE_LIMITED else null,
            )
        }
    }

    private fun renewAndClaim() {
        val step = pass.value.rules ?: return
        if (job?.isActive == true || pass.value.waitSeconds > 0) return
        pass.update { it.copy(rules = step.copy(working = true, problem = null)) }
        job = viewModelScope.launch {
            val fresh = fetchInvite() ?: return@launch
            invite = fresh
            claim(fresh, step.policy, lastAgeConfirmed, mayRenew = false)
        }
    }

    private suspend fun claim(target: CommunityInvite, policy: JoinPolicy?, ageConfirmed: Boolean, mayRenew: Boolean) {
        val result = try {
            val receipt = policy?.let {
                try {
                    port.accept(target, it, ageConfirmed)
                } catch (e: CommunityException) {
                    // Refused: most likely the rules changed since they were shown.
                    return rulesChanged(target, policy, sure = false)
                }
            }
            try {
                port.claim(target, receipt)
            } catch (e: java.io.IOException) {
                claimMayHaveLanded = true
                throw e
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return stop(problemOf(e, signing = true))
        }
        when (result) {
            is ClaimResult.Joined -> {
                invite = null
                outsideInvite = null
                pass.value = PassState()
                // A key that was a member already has its name; asking again would overwrite it. Unless
                // an earlier claim of this pass may have let it in without the answer arriving.
                port.markJoined(target.endpoint, askName = !result.alreadyMember || claimMayHaveLanded)
                claimMayHaveLanded = false
            }
            is ClaimResult.Refused -> when (result.reason) {
                ClaimRefusal.EXHAUSTED, ClaimRefusal.EXPIRED -> {
                    outsideInvite = null
                    pass.update { it.copy(hasInvite = false) }
                    if (!mayRenew) return stop(JoinProblem.FULL)
                    // The hourly renewal may not have run yet: fetch the current invite once more.
                    val fresh = fetchInvite() ?: return
                    invite = fresh
                    claim(fresh, policy, ageConfirmed, mayRenew = false)
                }
                ClaimRefusal.RATE_LIMITED -> stop(JoinProblem.RATE_LIMITED)
                ClaimRefusal.POLICY_REQUIRED -> rulesChanged(target, policy, sure = true)
                ClaimRefusal.INVALID, ClaimRefusal.RESTRICTED -> stop(JoinProblem.INVALID)
                ClaimRefusal.AUTH_FAILED, ClaimRefusal.OTHER -> {
                    // A refused signature may be a replay of a claim that went through.
                    if (result.reason == ClaimRefusal.AUTH_FAILED) claimMayHaveLanded = true
                    stop(if (result.status == HTTP_UNAVAILABLE) JoinProblem.PAUSED else JoinProblem.SERVER)
                }
            }
        }
    }

    /** Loads the rules again; new ones go into the sheet to accept again. */
    private suspend fun rulesChanged(target: CommunityInvite, shown: JoinPolicy?, sure: Boolean) {
        val now = try {
            port.rules(target.endpoint)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return stop(problemOf(e, signing = false))
        }
        if (!sure && now?.version == shown?.version && now?.ageAttestationRequired == shown?.ageAttestationRequired) {
            return stop(JoinProblem.SERVER)
        }
        pass.update { it.copy(busy = false, rules = RulesStep(now, problem = JoinProblem.POLICY_CHANGED)) }
    }

    /** `/join`: the current public invite, or the problem shown instead. */
    private suspend fun fetchInvite(): CommunityInvite? {
        val answer = try {
            port.publicInvite(port.defaultCommunity)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            stop(problemOf(e, signing = false))
            return null
        }
        return when (answer) {
            is JoinRedirect.Invite -> answer.invite
            JoinRedirect.Paused -> null.also { stop(JoinProblem.PAUSED) }
            is JoinRedirect.Refused -> null.also { stop(if (answer.status == HTTP_TOO_MANY) JoinProblem.RATE_LIMITED else JoinProblem.SERVER) }
        }
    }

    /** Ends the running step with [problem]: in the sheet while it is open, else on the start screen. */
    private fun stop(problem: JoinProblem) {
        pass.update { p ->
            if (p.rules != null) p.copy(busy = false, rules = p.rules.copy(working = false, problem = problem)) else p.copy(busy = false, problem = problem)
        }
        if (problem == JoinProblem.RATE_LIMITED) startWait()
    }

    /** The relay counts claims per minute and key: the next try waits that minute out. */
    private fun startWait() {
        waitJob?.cancel()
        waitJob = viewModelScope.launch {
            for (left in RATE_LIMIT_WAIT_SECONDS downTo 1) {
                pass.update { it.copy(waitSeconds = left) }
                delay(1_000)
            }
            pass.update { it.copy(waitSeconds = 0) }
        }
    }

    private fun problemOf(e: Exception, signing: Boolean): JoinProblem = when (e) {
        is java.io.IOException -> JoinProblem.OFFLINE
        is CommunityException -> JoinProblem.SERVER
        is SignerNoAnswerException -> JoinProblem.SIGN_NO_ANSWER
        // Anything else while claiming comes from the signer (NIP-98), e.g. a refusal in Amber.
        else -> if (signing) JoinProblem.SIGN_REFUSED else JoinProblem.SERVER
    }

    /**
     * "Already a member?" with a key this device may be a member with: connect with it. When the
     * relay does not know it, the start screen offers the Buzz key and earlier keys.
     */
    fun connectAsMember() {
        claimMayHaveLanded = false
        clearRefusedProbe()
        forgetImportedKey()
        if (!port.setup.value.enabled) port.setEnabled(true)
        viewModelScope.launch {
            // Fails only if the stored community key cannot be read; then the screen stays as it is.
            val connected = try {
                port.connectAsMember()
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                false
            }
            if (connected) watchProbe()
        }
    }

    /** "Already a member?": takes the key from the Buzz app as the own community account and connects. */
    fun importAccount(input: String, password: String?) {
        if (account.value.importing) return
        account.update { it.copy(importing = true, importError = null) }
        claimMayHaveLanded = false
        viewModelScope.launch {
            if (!port.setup.value.enabled) port.setEnabled(true)
            // A key the relay refused as no member makes way for the one brought in.
            if (port.setup.value.joined != null && state.value.notMember) port.forgetCommunity()
            val error = port.importKey(input, password)
            val key = if (error == null) port.setup.value.pubkey else null
            account.update {
                if (error != null) it.copy(importing = false, importError = error)
                else it.copy(importing = false, importError = null, importedCount = it.importedCount + 1, importedKey = key)
            }
            if (error == null) {
                clearRefusedProbe()
                watchProbe()
            }
        }
    }

    fun clearImportError() {
        account.update { it.copy(importError = null) }
    }

    /** Another key or joining: the confirmation of the key brought in goes. */
    private fun forgetImportedKey() {
        account.update { it.copy(importedKey = null) }
    }

    /** "Not a member": tries the community key this device used before. */
    fun useEarlierAccount() {
        claimMayHaveLanded = false
        // Fails only if a stored key cannot be read; then the screen stays as it is.
        if (runCatching { port.useEarlierAccount() }.isSuccess) {
            clearRefusedProbe()
            forgetImportedKey()
            watchProbe()
        }
    }

    /** Publishes [name] as the user's nickname on the community. */
    fun saveName(name: String) {
        val member = port.member() ?: return
        if (nameEdit.value.saving) return
        nameEdit.update { it.copy(saving = true, error = null) }
        viewModelScope.launch {
            val error = publishError { member.setDisplayName(name) }
            nameEdit.update { it.copy(saving = false, error = error, savedCount = it.savedCount + if (error == null) 1 else 0) }
            if (error == null) port.nameAsked()
        }
    }

    fun skipName() = port.nameAsked()

    fun closeBackupHint() = port.closeBackupHint()

    fun clearNameError() {
        nameEdit.update { it.copy(error = null) }
    }

    private companion object {
        const val RATE_LIMIT_WAIT_SECONDS = 60
        const val HTTP_TOO_MANY = 429
        const val HTTP_UNAVAILABLE = 503
    }
}
