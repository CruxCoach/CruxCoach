package com.cruxcoach.android.communityclient

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.cruxcoach.android.data.UserPreferences
import com.cruxcoach.communityclient.CommunityException
import com.cruxcoach.communityclient.CommunityProfile
import com.cruxcoach.communityclient.LeaveOutcome
import com.cruxcoach.communityclient.SignerNoAnswerException
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Why leaving the community did not happen; the screen shows it as one line with "Retry". */
enum class LeaveProblem { OFFLINE, RATE_LIMITED, SIGN_REFUSED, SIGN_NO_ANSWER, REFUSED }

/** The account screen: nickname, removing the community from the device, leaving it, and "Advanced". */
data class CommunityAccountState(
    val npub: String = "",
    val pubkey: String = "",
    val mode: CommunityAccountMode = CommunityAccountMode.OWN,
    val usesAmber: Boolean = false,
    val myName: String? = null,
    val name: NameEdit = NameEdit(),
    /** `owner`, `admin` or `member` from the relay's member list, once loaded. */
    val role: String? = null,
    val leaving: Boolean = false,
    val leaveProblem: LeaveProblem? = null,
    /** "Remove from device" (and leaving, which ends with it) loses no key; else only a backup keeps it. */
    val keyComesBack: Boolean = true,
    /** An own key exists, whatever the mode: it can be backed up. */
    val hasOwnKey: Boolean = false,
    /** Nothing but a backup brings the key in use back, and there is none yet. */
    val notBackedUp: Boolean = false,
    val account: AccountEdit = AccountEdit(),
    /** People hidden on this device, with the profiles loaded for their names. */
    val hidden: List<String> = emptyList(),
    val profiles: Map<String, CommunityProfile> = emptyMap(),
    /** The row "Benachrichtigungen". */
    val notify: NotifyRowState = NotifyRowState(),
) {
    /** The relay refuses the owner's leave (`relay owner cannot leave`), so it is not offered. */
    val canLeave: Boolean get() = role != ROLE_OWNER
    val isAdmin: Boolean get() = role == ROLE_ADMIN

    companion object {
        const val ROLE_OWNER = "owner"
        const val ROLE_ADMIN = "admin"
    }
}

private data class AccountLocal(val role: String? = null, val leaving: Boolean = false, val problem: LeaveProblem? = null)

/**
 * The account of a member. "Community verlassen" sends the NIP-43 leave (kind 28936) and then
 * forgets the community on this device; "Vom Gerät entfernen" only forgets it here.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class CommunityAccountViewModel internal constructor(private val port: CommunityHomePort) : ViewModel() {
    @Inject
    constructor(holder: CommunityClientHolder, preferences: UserPreferences) : this(HolderHomePort(holder, preferences))

    private val local = MutableStateFlow(AccountLocal())
    private val nameEdit = MutableStateFlow(NameEdit())
    private val account = MutableStateFlow(AccountEdit())
    private val permission = MutableStateFlow(port.notifyPermission())

    val state: StateFlow<CommunityAccountState> = port.setup.flatMapLatest { setup ->
        val member = if (setup.enabled && setup.joined != null) port.member() else null
        val base = CommunityAccountState(
            npub = port.npub,
            pubkey = setup.pubkey.orEmpty(),
            mode = setup.mode,
            usesAmber = port.usesAmber,
            keyComesBack = port.keyComesBack(),
            hasOwnKey = setup.hasOwnKey,
            notBackedUp = setup.backup != CommunityKeyBackup.NOT_NEEDED,
        )
        member?.requestProfiles(listOf(member.me))
        val hidden = if (member == null) flowOf(emptyList()) else port.hidden.onEach { member.requestProfiles(it) }
        val profiles = member?.profiles ?: flowOf(emptyMap())
        val notify = combine(port.notifyOn, permission) { on, allowed -> NotifyRowState(on = on, amber = base.usesAmber, permission = allowed) }
        combine(profiles, hidden, combine(local, notify, ::Pair), nameEdit, account) { people, hiddenPeople, (l, n), name, edit ->
            base.copy(
                myName = member?.let { people[it.me]?.label }, name = name, role = l.role, leaving = l.leaving,
                leaveProblem = l.problem, account = edit, hidden = hiddenPeople, profiles = people, notify = n,
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CommunityAccountState())

    /** Loads the role from the relay's member list (once per opening of the screen). */
    fun loadRole() {
        val member = port.member() ?: return
        viewModelScope.launch {
            val role = try {
                member.relayRole()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (role != null) local.update { it.copy(role = role) }
        }
    }

    /** Leaves the community on the server, then forgets it here. A key the relay no longer knows is just forgotten. */
    fun leave() {
        if (local.value.leaving) return
        local.update { it.copy(leaving = true, problem = null) }
        viewModelScope.launch {
            val outcome = port.member()?.let { member ->
                try {
                    member.leave()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: java.io.IOException) {
                    LeaveOutcome.OFFLINE
                } catch (e: CommunityException) {
                    LeaveOutcome.OFFLINE
                } catch (e: SignerNoAnswerException) {
                    LeaveOutcome.SIGN_NO_ANSWER
                } catch (e: Exception) {
                    // Anything else comes from the signer, e.g. a refusal in Amber.
                    LeaveOutcome.SIGN_REFUSED
                }
            } ?: LeaveOutcome.NOT_MEMBER
            when (outcome) {
                LeaveOutcome.LEFT, LeaveOutcome.NOT_MEMBER -> {
                    local.update { it.copy(leaving = false) }
                    removeFromDevice()
                }
                // The relay keeps its owner: no leave to offer.
                LeaveOutcome.OWNER -> local.update { it.copy(leaving = false, role = CommunityAccountState.ROLE_OWNER) }
                LeaveOutcome.OFFLINE -> fail(LeaveProblem.OFFLINE)
                LeaveOutcome.RATE_LIMITED -> fail(LeaveProblem.RATE_LIMITED)
                LeaveOutcome.SIGN_REFUSED -> fail(LeaveProblem.SIGN_REFUSED)
                LeaveOutcome.SIGN_NO_ANSWER -> fail(LeaveProblem.SIGN_NO_ANSWER)
                LeaveOutcome.REFUSED -> fail(LeaveProblem.REFUSED)
            }
        }
    }

    private fun fail(problem: LeaveProblem) = local.update { it.copy(leaving = false, problem = problem) }

    /** Forgets the community on this device; the account on the server stays. */
    fun removeFromDevice() {
        // Fails only if the key store cannot be written; then the screen stays as it is.
        runCatching { port.removeFromDevice() }
    }

    fun saveName(name: String) {
        val member = port.member() ?: return
        if (nameEdit.value.saving) return
        nameEdit.update { it.copy(saving = true, error = null) }
        viewModelScope.launch {
            val error = publishError { member.setDisplayName(name) }
            nameEdit.update { it.copy(saving = false, error = error, savedCount = it.savedCount + if (error == null) 1 else 0) }
        }
    }

    fun clearNameError() {
        nameEdit.update { it.copy(error = null) }
    }

    /** Encrypts the own community key with [password] for the export dialog. */
    fun exportAccount(password: String) {
        if (account.value.exporting) return
        account.update { it.copy(exporting = true, exported = null) }
        viewModelScope.launch {
            val text = port.exportKey(password)
            account.update { it.copy(exporting = false, exported = text) }
        }
    }

    /** Shows the own key as a plain nsec, the only form the Buzz app reads. */
    fun showNsec() {
        viewModelScope.launch {
            val nsec = port.exportNsec()
            account.update { it.copy(exportedNsec = nsec) }
        }
    }

    fun closeExport() {
        account.update { it.copy(exporting = false, exported = null, exportedNsec = null) }
    }

    fun backupMade() = port.backupMade()

    /** Uses the CruxCoach identity instead of the own community account, or back. */
    fun setUseAppIdentity(use: Boolean) = port.setAccountMode(if (use) CommunityAccountMode.APP_IDENTITY else CommunityAccountMode.OWN)

    /** Shows a hidden person's messages again. */
    fun showPerson(pubkey: String) = port.setHidden(pubkey, false)

    /** The switch "Benachrichtigungen". */
    fun setNotify(on: Boolean) = port.setNotify(on)

    /** Back on screen (maybe from the system settings): what the phone allows now. */
    fun refreshNotify() {
        permission.value = port.notifyPermission()
    }
}
