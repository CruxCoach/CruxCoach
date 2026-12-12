package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.ChannelType
import com.cruxcoach.communityclient.CommunityChannel
import com.cruxcoach.communityclient.CommunityProfile
import com.cruxcoach.communityclient.RoomListItem
import com.cruxcoach.communityclient.RoomUnread
import com.cruxcoach.communityclient.RoomsState

/** DMs for the Android tests and the design review. Invented names and keys only. */
internal object DmFixtures {
    val ME = "b0".repeat(32)
    val MIRA = "a1".repeat(32)
    val JONAS = "c2".repeat(32)
    val LENA = "d3".repeat(32)
    val TOBI = "e4".repeat(32)
    val PAUL = "f6".repeat(32)
    val SANNE = "a7".repeat(32)
    val RELAY = "99".repeat(32)

    const val MIRA_DM = "1f2e3d4c-5b6a-4978-8a1b-2c3d4e5f6071"
    const val TEAM_DM = "2a3b4c5d-6e7f-4801-9a2b-3c4d5e6f7182"
    const val PAUL_DM = "3b4c5d6e-7f80-4912-ab3c-4d5e6f708193"
    const val ROOM = "6d0f3a52-1c7e-4b9a-9f20-3e5a7c1b2d40"

    val PROFILES: Map<String, CommunityProfile> = listOf(
        ME to "Kai Weber", MIRA to "Mira Stein", JONAS to "Jonas Berg", LENA to "Léna Kraft", TOBI to "Tobi Hahn", PAUL to "Paul Fink",
        SANNE to "Sanne Ost",
    ).associate { (key, name) -> key to CommunityProfile(key, name, null, null, 1) }

    fun dm(id: String, people: List<String>, creator: String, name: String = if (people.size == 2) "DM" else "Group DM (${people.size})") =
        CommunityChannel(
            id = id, name = name, type = ChannelType.DM, about = "", topic = null, isPrivate = true, isHidden = true,
            isArchived = false, joinRole = null, labels = emptyList(), creator = creator, createdAt = 1_800_000_000L, revisionAt = 1,
            participants = people,
        )

    fun room(id: String, name: String, type: ChannelType = ChannelType.STREAM) = RoomListItem(
        CommunityChannel(
            id = id, name = name, type = type, about = "", topic = null, isPrivate = false, isHidden = false,
            isArchived = false, joinRole = null, labels = emptyList(), creator = null, createdAt = null, revisionAt = 1,
        ),
        isMember = true,
        lastActivityAt = null,
        myRole = "member",
    )

    /** The user's DM with Mira, one with Jonas, Léna, Tobi and Sanne, and one Paul opened and the user never wrote in. */
    val miraDm = RoomListItem(dm(MIRA_DM, listOf(ME, MIRA), creator = ME), isMember = true, lastActivityAt = null, myRole = "member")
    val teamDm = RoomListItem(dm(TEAM_DM, listOf(ME, JONAS, LENA, TOBI, SANNE), creator = JONAS), isMember = true, lastActivityAt = null, myRole = "member")
    val paulDm = RoomListItem(dm(PAUL_DM, listOf(PAUL, ME), creator = PAUL), isMember = true, lastActivityAt = null, myRole = "member", dmStranger = true)

    val ROOMS = RoomsState(
        loading = false,
        firstListAfterSeconds = 1.2,
        rooms = listOf(
            room(ROOM, "boulder-treff"),
            room("training", "Training"),
            room("ideas", "Ideen", type = ChannelType.FORUM),
            miraDm,
            teamDm,
            paulDm,
        ),
        people = setOf(ME, MIRA, JONAS, LENA, TOBI, PAUL, SANNE),
    )

    val UNREAD = mapOf(
        MIRA_DM to RoomUnread(2, mentioned = false),
        TEAM_DM to RoomUnread(5, mentioned = true),
        PAUL_DM to RoomUnread(1, mentioned = false),
        "training" to RoomUnread(3, mentioned = false),
    )

    /** Names as the room screens show them: German wording. */
    fun looks(rooms: List<RoomListItem> = ROOMS.rooms, wording: PeopleWording = PeopleWording()) = dmLooks(rooms, PROFILES, ME, wording)
}
