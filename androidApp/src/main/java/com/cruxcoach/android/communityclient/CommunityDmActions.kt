package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.ChannelType
import com.cruxcoach.communityclient.CommunityClient
import com.cruxcoach.communityclient.CommunityProfile
import com.cruxcoach.communityclient.DirectMessages
import com.cruxcoach.communityclient.DmOpened
import com.cruxcoach.communityclient.PublishResult
import com.cruxcoach.communityclient.RoomsState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The DM [block] opens: its id, or why not (refused, or an answer that named none). */
internal suspend fun openDmOrError(block: suspend () -> DmOpened): Pair<String?, PublishError?> {
    var opened: DmOpened? = null
    val error = publishError { block().also { opened = it }.result }
    val id = opened?.channelId
    return when {
        error != null -> null to error
        id == null -> null to PublishError.REFUSED
        else -> id to null
    }
}

/**
 * What a room screen does with DMs: "Message" on a person's sheet in any room, and on a DM's own
 * screen its menu (hide, add people to a group), the honesty sheet and the stranger line.
 * [hidePerson] is the room screen's "Hide person".
 */
internal class DmControls(
    private val holder: CommunityRoomHost,
    private val client: CommunityClient?,
    private val channelId: String,
    private val scope: CoroutineScope,
    /** The route says this is a DM: its chip shows before the list knows the DM (one just opened). */
    private val routeDm: Boolean = false,
    /** Words for names in the user's language, from the screen. */
    private val wording: Flow<PeopleWording> = flowOf(PeopleWording()),
) {
    private val choices = MutableStateFlow(DmChoices())
    private val _opened = MutableStateFlow<String?>(null)
    private val _failure = MutableStateFlow<PublishError?>(null)

    /** Why the last hide or "Message" did not go through, until it was shown (a room's screen has it too). */
    val failure: StateFlow<PublishError?> = _failure.asStateFlow()

    /** A DM opened from here ("Message", "Add person"), until the screen went there. */
    val opened: StateFlow<String?> = _opened.asStateFlow()

    /** The DM screen's part of the state; null in a room. */
    val info: Flow<DmInfo?> = client?.let { c ->
        val hidden = holder.roomPrefs.map { it.hidden }.distinctUntilChanged()
        combine(c.rooms, c.profiles, hidden, choices, wording) { rooms, profiles, gone, chosen, words -> infoOf(c, rooms, profiles, gone, chosen, words) }
    } ?: flowOf(null)

    /** [info] as it is now, from what is in memory: for the screen's first frame, with [words] as the screen has them then. */
    fun infoNow(words: PeopleWording): DmInfo? = client?.let { c ->
        infoOf(c, c.rooms.value, c.profiles.value, holder.roomPrefsFor(holder.setup.value).hidden, choices.value, words)
    }

    private fun infoOf(c: CommunityClient, rooms: RoomsState, profiles: Map<String, CommunityProfile>, gone: Set<String>, chosen: DmChoices, words: PeopleWording): DmInfo? {
        val known = rooms.rooms.firstOrNull { it.channel.id == channelId }
        val room = known?.takeIf { it.channel.type == ChannelType.DM }
        return when {
            room != null -> {
                val look = dmLooks(listOf(room), profiles, c.me, words)[channelId]
                val pickable = if (chosen.picker == null) emptyList() else pickablePeople(rooms.people, profiles, c.me, gone, exclude = room.channel.participants.toSet(), wording = words)
                buildDmInfo(room, look, chosen, pickable)
            }
            // Not in the list yet (just opened): the user's taps still count until it comes.
            known == null && routeDm -> DmInfo(
                DmLook("", group = false),
                menuOpen = chosen.menuOpen,
                honestyOpen = chosen.honestyOpen,
                busy = chosen.busy,
                gone = chosen.gone,
            )
            else -> null
        }
    }

    fun setMenu(open: Boolean) = choices.update { it.copy(menuOpen = open) }

    fun setHonesty(open: Boolean) = choices.update { it.copy(honestyOpen = open, menuOpen = false) }

    fun clearError() {
        _failure.value = null
    }

    /** Out of the list for the user (kind:41012) until someone writes; the screen goes back. */
    fun hide() = act { c -> c.hideDm(channelId) }

    /** "Hide person" on the stranger line: the person who opened it, in every room on this device. */
    fun hidePerson(pubkey: String) {
        if (pubkey != client?.me) holder.setHidden(pubkey, true)
    }

    private fun act(block: suspend (CommunityClient) -> PublishResult) {
        val c = client ?: return
        if (choices.value.busy) return
        _failure.value = null
        choices.update { it.copy(busy = true, menuOpen = false) }
        scope.launch {
            val error = publishError { block(c) }
            _failure.value = error
            choices.update { it.copy(busy = false, gone = error == null) }
        }
    }

    /** "Add person" in a group DM: the picker, for as many as still fit. */
    fun startAdd() {
        val c = client ?: return
        val room = c.rooms.value.rooms.firstOrNull { it.channel.id == channelId } ?: return
        c.requestProfiles(c.rooms.value.people)
        val size = room.channel.participants.distinct().size
        choices.update { it.copy(menuOpen = false, picker = PickerChoices(addTo = channelId, limit = (DirectMessages.MAX_PEOPLE - size).coerceAtLeast(1))) }
    }

    fun pickerQuery(query: String) = choices.update { it.copy(picker = it.picker?.copy(query = query)) }

    fun togglePick(pubkey: String) = choices.update { it.copy(picker = it.picker?.toggle(pubkey)) }

    fun closePicker() = choices.update { if (it.picker?.busy == true) it else it.copy(picker = null) }

    /**
     * Everyone here and the people picked (kind:41011): the relay opens the DM of all of them, a
     * new one with its own messages; the screen goes there.
     */
    fun addPicked() {
        val c = client ?: return
        val chosen = choices.value.picker?.takeIf { !it.busy && it.picked.isNotEmpty() } ?: return
        choices.update { it.copy(picker = chosen.copy(busy = true, error = null)) }
        scope.launch {
            val (found, failed) = openDmOrError { c.addToDm(channelId, chosen.picked) }
            // The same DM back: the relay finds a DM by everyone it started with, and someone picked
            // was in it before (left or removed); it adds nobody. Nothing to go to.
            val id = found?.takeIf { it != channelId }
            val error = failed ?: if (id == null) PublishError.REFUSED else null
            choices.update { it.copy(picker = if (id != null) null else it.picker?.copy(busy = false, error = error)) }
            if (id != null) _opened.value = id
        }
    }

    /** "Message" on someone's sheet: the DM with them, an existing one or a new one; the screen goes there. */
    fun message(pubkey: String) {
        val c = client ?: return
        if (pubkey == c.me || choices.value.busy) return
        _failure.value = null
        choices.update { it.copy(busy = true) }
        scope.launch {
            val (id, error) = openDmOrError { c.openDm(listOf(pubkey)) }
            _failure.value = error
            choices.update { it.copy(busy = false) }
            if (id != null) _opened.value = id
        }
    }

    /** The screen went to the DM opened from here. */
    fun openedShown() {
        _opened.value = null
    }
}
