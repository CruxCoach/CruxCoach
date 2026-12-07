package com.cruxcoach.android.communityclient

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.cruxcoach.communityclient.ClaimRefusal
import com.cruxcoach.communityclient.ClaimResult
import com.cruxcoach.communityclient.CommunityClient
import com.cruxcoach.communityclient.CommunityException
import com.cruxcoach.communityclient.CommunityInvite
import com.cruxcoach.communityclient.CommunityProfile
import com.cruxcoach.communityclient.JoinPolicy
import com.cruxcoach.communityclient.MAX_DISPLAY_NAME_LENGTH
import com.cruxcoach.communityclient.ProfileBase
import com.cruxcoach.communityclient.PublishResult
import com.cruxcoach.communityclient.SessionState
import com.cruxcoach.communityclient.relayReasonPrefix
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import javax.inject.Inject

/** The join steps the home screen walks through. */
sealed interface JoinStep {
    /** Waiting for an invite link. */
    data class EnterInvite(val error: JoinError? = null) : JoinStep
    data object LoadingRules : JoinStep

    /** Showing the community rules for [invite]. */
    data class Rules(val invite: CommunityInvite, val policy: JoinPolicy?, val error: JoinError? = null) : JoinStep
    data object Joining : JoinStep
}

/** User-facing join problems; the screen maps them to strings. */
enum class JoinError { BAD_LINK, EXPIRED, USED_UP, INVALID, RATE_LIMITED, SIGN_REFUSED, NETWORK, SERVER, NOT_MEMBER }

/**
 * Why a message, a room join or a name was not saved; the screen maps them to strings.
 * [ONLY_OWNER]: a leave the relay refused because the user is the room's only owner.
 */
enum class PublishError { SIGN_REFUSED, NETWORK, RATE_LIMITED, NOT_ALLOWED, REFUSED, PROFILE_UNAVAILABLE, ONLY_OWNER }

/** State of the community home: off, joining, the account. The room list has its own ([CommunityListViewModel]). */
data class CommunityHomeState(
    val enabled: Boolean,
    val joined: Boolean,
    val join: JoinStep = JoinStep.EnterInvite(),
    val session: SessionState = SessionState.Idle,
    val pubkey: String = "",
    val npub: String = "",
    val usesAmber: Boolean = false,
    /** Just joined: ask for the name people see. */
    val askName: Boolean = false,
    /** The user's display name on the community, if set. */
    val myName: String? = null,
    val name: NameEdit = NameEdit(),
    /** Which key the community sees. */
    val mode: CommunityAccountMode = CommunityAccountMode.OWN,
    /** The own key is a member, so "Already a member?" does not offer to replace it. */
    val ownIsMember: Boolean = false,
    /** Keys this device used before, to try when the server does not know the current one. */
    val earlierKeys: Int = 0,
    val account: AccountEdit = AccountEdit(),
    /** People hidden on this device ("Hide person"), with the profiles loaded for their names. */
    val hidden: List<String> = emptyList(),
    val profiles: Map<String, CommunityProfile> = emptyMap(),
)

/** "Already a member?" and the export, while their dialogs are open. */
data class AccountEdit(
    val importing: Boolean = false,
    val importError: AccountImportError? = null,
    /** Keys brought in from this screen; the import dialog closes when this goes up. */
    val importedCount: Int = 0,
    val exporting: Boolean = false,
    /** The own key as ncryptsec while the export dialog shows it (encrypted with the user's password). */
    val exported: String? = null,
    /** The own key as a plain nsec, after the extra tap "for the Buzz app". */
    val exportedNsec: String? = null,
)

/** Why a pasted key was not taken; the screen maps them to strings. */
enum class AccountImportError { INVALID, NEEDS_PASSWORD, WRONG_PASSWORD, FAILED }

/** Setting the display name: the suggestion from the public profile, and the save in progress. */
data class NameEdit(
    val suggested: String = "",
    val saving: Boolean = false,
    val error: PublishError? = null,
    /** Names saved from this screen; a name dialog closes when this goes up. */
    val savedCount: Int = 0,
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class CommunityHomeViewModel @Inject constructor(
    private val holder: CommunityClientHolder,
) : ViewModel() {
    private val join = MutableStateFlow<JoinStep>(JoinStep.EnterInvite())
    private val nameEdit = MutableStateFlow(NameEdit())
    private val account = MutableStateFlow(AccountEdit())
    private var suggestionJob: Job? = null

    val state: StateFlow<CommunityHomeState> = holder.setup.flatMapLatest { setup ->
        val client = holder.client()
        val base = CommunityHomeState(
            enabled = setup.enabled,
            joined = client != null,
            pubkey = setup.pubkey.orEmpty(),
            npub = holder.npub,
            usesAmber = holder.usesAmber,
            askName = setup.askName,
            mode = setup.mode,
            ownIsMember = setup.ownIsMember,
            earlierKeys = setup.earlierKeys,
        )
        if (client == null) {
            combine(join, nameEdit, account) { step, name, edit -> base.copy(join = step, name = name, account = edit) }
        } else {
            client.requestProfiles(listOf(client.me))
            val hidden = holder.roomPrefs.map { it.hidden.sorted() }.distinctUntilChanged().onEach { client.requestProfiles(it) }
            combine(client.session.state, client.profiles, nameEdit, account, hidden) { session, profiles, name, edit, people ->
                base.copy(session = session, myName = profiles[client.me]?.label, name = name, account = edit, hidden = people, profiles = profiles)
            }
        }
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        // Start from the stored setup, so a member does not see the intro flash by.
        holder.setup.value.let { CommunityHomeState(enabled = it.enabled, joined = it.enabled && it.joined != null) },
    )

    fun setEnabled(enabled: Boolean) = holder.setEnabled(enabled)

    /** Reads the rules for a pasted or opened invite link. */
    fun useInvite(text: String) {
        val invite = CommunityInvite.parse(text)
        if (invite == null) {
            join.value = JoinStep.EnterInvite(JoinError.BAD_LINK)
            return
        }
        join.value = JoinStep.LoadingRules
        viewModelScope.launch {
            join.value = runCatching { holder.joinSteps(invite.endpoint).rules() }
                .fold({ JoinStep.Rules(invite, it) }, { JoinStep.EnterInvite(JoinError.NETWORK) })
        }
    }

    /** Accepts the rules shown and claims the invite. */
    fun acceptAndJoin(ageConfirmed: Boolean) {
        val step = join.value as? JoinStep.Rules ?: return
        join.value = JoinStep.Joining
        viewModelScope.launch {
            val result = runCatching { holder.inviteSteps(step.invite.endpoint).join(step.invite, step.policy, ageConfirmed) }
            val error = result.fold(
                onSuccess = { claim ->
                    when (claim) {
                        is ClaimResult.Joined -> null
                        is ClaimResult.Refused -> when (claim.reason) {
                            ClaimRefusal.EXPIRED -> JoinError.EXPIRED
                            ClaimRefusal.EXHAUSTED -> JoinError.USED_UP
                            ClaimRefusal.RATE_LIMITED -> JoinError.RATE_LIMITED
                            else -> JoinError.INVALID
                        }
                    }
                },
                onFailure = {
                    when (it) {
                        is java.io.IOException -> JoinError.NETWORK
                        // The server answered but refused (e.g. the rules changed meanwhile).
                        is CommunityException -> JoinError.SERVER
                        else -> JoinError.SIGN_REFUSED
                    }
                },
            )
            if (error == null) {
                join.value = JoinStep.EnterInvite()
                // A key that was a member already has its name here; asking again would overwrite it.
                val newMember = (result.getOrNull() as? ClaimResult.Joined)?.alreadyMember == false
                holder.markJoined(step.invite.endpoint, askName = newMember, confirmed = result.getOrNull() is ClaimResult.Joined)
            } else {
                join.value = step.copy(error = error)
            }
        }
    }

    /** For keys that are already members: connect to the CruxCoach community directly. */
    fun connectAsMember() {
        // Fails only if the stored community key cannot be read; then the screen stays as it is.
        runCatching { holder.markJoined(CommunityClientHolder.DEFAULT_COMMUNITY) }
    }

    /** "Already a member?": takes the key from the Buzz app as the own community account and connects. */
    fun importAccount(input: String, password: String?) {
        if (account.value.importing) return
        account.update { it.copy(importing = true, importError = null) }
        viewModelScope.launch {
            val error = withContext(Dispatchers.Default) {
                when (val pasted = parsePastedKey(input, password)) {
                    is PastedKey.Secret -> runCatching { holder.importAccount(pasted.secret) }.fold({ null }, { AccountImportError.FAILED })
                    PastedKey.NeedsPassword -> AccountImportError.NEEDS_PASSWORD
                    PastedKey.WrongPassword -> AccountImportError.WRONG_PASSWORD
                    PastedKey.Invalid -> AccountImportError.INVALID
                }
            }
            account.update { it.copy(importing = false, importError = error, importedCount = it.importedCount + if (error == null) 1 else 0) }
        }
    }

    fun clearImportError() {
        account.update { it.copy(importError = null) }
    }

    /** Encrypts the own community key with [password] for the export dialog (scrypt, so off the main thread). */
    fun exportAccount(password: String) {
        if (account.value.exporting) return
        account.update { it.copy(exporting = true, exported = null) }
        viewModelScope.launch {
            val text = withContext(Dispatchers.Default) { runCatching { holder.exportAccount(password) }.getOrNull() }
            account.update { it.copy(exporting = false, exported = text) }
        }
    }

    /** Shows the own key as a plain nsec, the only form the Buzz app reads. */
    fun showNsec() {
        viewModelScope.launch {
            val nsec = withContext(Dispatchers.Default) { runCatching { holder.exportAccountNsec() }.getOrNull() }
            account.update { it.copy(exportedNsec = nsec) }
        }
    }

    fun closeExport() {
        account.update { it.copy(exporting = false, exported = null, exportedNsec = null) }
    }

    /** Uses the CruxCoach identity instead of the own community account, or back. */
    fun setUseAppIdentity(use: Boolean) =
        holder.setAccountMode(if (use) CommunityAccountMode.APP_IDENTITY else CommunityAccountMode.OWN)

    fun backToInvite() {
        join.value = JoinStep.EnterInvite()
    }

    /** Leaves the joined state on this device, e.g. after "not a member". */
    fun forgetCommunity() = holder.forgetCommunity()

    /** "Not a member": tries the community key this device used before. */
    fun useEarlierAccount() {
        // Fails only if a stored key cannot be read; then the screen stays as it is.
        runCatching { holder.useEarlierAccount() }
    }

    /** Looks up the name to suggest in the public profile, once per screen (again after a miss). */
    fun loadSuggestion() {
        if (suggestionJob?.isActive == true || nameEdit.value.suggested.isNotEmpty()) return
        suggestionJob = viewModelScope.launch {
            val found = runCatching { holder.publicProfile() }.getOrNull() as? PublicProfile.Found
            nameEdit.update { it.copy(suggested = found?.name.orEmpty().take(MAX_DISPLAY_NAME_LENGTH)) }
        }
    }

    /** Publishes [name] as the user's display name on the community. */
    fun saveName(name: String) {
        val client = holder.client() ?: return
        if (nameEdit.value.saving) return
        nameEdit.update { it.copy(saving = true, error = null) }
        viewModelScope.launch {
            val error = publishError { client.setDisplayName(name, firstBase = ::firstProfileBase) }
            nameEdit.update { it.copy(saving = false, error = error, savedCount = it.savedCount + if (error == null) 1 else 0) }
            if (error == null) holder.nameAsked()
        }
    }

    /** The first community profile starts from the public one, so it loses nothing if it travels. */
    private suspend fun firstProfileBase(): ProfileBase? = when (val profile = holder.publicProfile()) {
        is PublicProfile.Found -> profile.base
        PublicProfile.None -> null
        PublicProfile.Unavailable -> throw PublicProfileUnavailableException()
    }

    fun skipName() = holder.nameAsked()

    /** Shows a hidden person's messages again, from the account's list. */
    fun showPerson(pubkey: String) = holder.setHidden(pubkey, false)

    fun clearNameError() {
        nameEdit.update { it.copy(error = null) }
    }
}

/** Null when the relay accepted the event, else why not (relay refusal, connection, or signer). */
internal suspend fun publishError(block: suspend () -> PublishResult): PublishError? =
    try {
        block().let { if (it.accepted) null else publishErrorOf(it.message) }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: PublicProfileUnavailableException) {
        PublishError.PROFILE_UNAVAILABLE
    } catch (e: CommunityException) {
        // offline, timeout, or a query the relay closed ("closed: <reason>")
        publishErrorOf(e.message.orEmpty().removePrefix("closed:").trim())
    } catch (e: java.io.IOException) {
        PublishError.NETWORK
    } catch (e: Exception) {
        // As in the join flow: anything else comes from the signer, e.g. a refusal in Amber.
        PublishError.SIGN_REFUSED
    }

/** The relay's machine-readable prefix (NIP-01) decides which text the user sees. */
internal fun publishErrorOf(message: String): PublishError = when {
    // The Buzz relay's answer to a leave by a room's only owner (`invalid: cannot remove the last owner`).
    relayReasonPrefix(message) == "invalid" && LAST_OWNER_REASON in message -> PublishError.ONLY_OWNER
    else -> when (relayReasonPrefix(message)) {
        "offline", "timeout", "auth-required" -> PublishError.NETWORK
        "rate-limited" -> PublishError.RATE_LIMITED
        "restricted", "blocked" -> PublishError.NOT_ALLOWED
        else -> PublishError.REFUSED
    }
}

/** What the Buzz relay says when the last owner tries to leave (at d676c7b). */
private const val LAST_OWNER_REASON = "cannot remove the last owner"
